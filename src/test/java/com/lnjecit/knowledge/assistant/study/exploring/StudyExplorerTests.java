package com.lnjecit.knowledge.assistant.study.exploring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.Status;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult.Hit;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StudyExplorerTests {
    private static final RetrievalStrategy STRATEGY = RetrievalStrategy.BM25;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();
    private final KnowledgeBaseService knowledgeBases = mock(KnowledgeBaseService.class);
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final StudyExplorer explorer = new StudyExplorer(knowledgeBases, retrieval, STRATEGY);

    @Test
    void validatesInputAndOwnershipBeforeSearching() {
        assertThatThrownBy(() -> explorer.explore(0, 7L, plan("a"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explorer.explore(1, null, plan("a"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explorer.explore(1, 7L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explore("\u00a0")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(knowledgeBases, retrieval);

        BusinessException missing = new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        doThrow(missing).when(knowledgeBases).requireOwned(7L, 1);
        assertThatThrownBy(() -> explore("a")).isSameAs(missing);
        verifyNoInteractions(retrieval);
    }

    @Test
    void preservesExistingInterruptAndDoesNotStartSearches() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> explore("a")).hasMessage("EXPLORATION_INTERRUPTED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(knowledgeBases, retrieval);
    }

    @Test
    void deduplicatesAcrossSubtopicsAndAggregatesInRankRounds() {
        CountDownLatch firstThree = new CountDownLatch(3);
        CountDownLatch laterCandidates = new CountDownLatch(2);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        when(retrieval.search(
                        org.mockito.ArgumentMatchers.eq(7L),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.eq(List.of(STRATEGY)),
                        org.mockito.ArgumentMatchers.eq(PARAMETERS)))
                .thenAnswer(call -> {
                    String query = call.getArgument(1);
                    calls.incrementAndGet();
                    peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                    try {
                        firstThree.countDown();
                        assertThat(firstThree.await(5, TimeUnit.SECONDS)).isTrue();
                        return switch (query) {
                            case "Ａ  B" -> {
                                assertThat(laterCandidates.await(5, TimeUnit.SECONDS))
                                        .isTrue();
                                yield List.of(success("same", chunk(3, 7, "three", 2), chunk(1, 7, "one", 1)));
                            }
                            case "second" -> List.of(success("same", chunk(2, 7, "two", 1), chunk(1, 7, "one", 2)));
                            case "third", "fourth" -> List.of(result(RetrievalStatus.EMPTY_RESULT, "same"));
                            default -> throw new AssertionError("Unexpected query");
                        };
                    } finally {
                        active.decrementAndGet();
                        if (query.equals("second") || query.equals("third")) laterCandidates.countDown();
                    }
                });

        ExplorationResult result = explorer.explore(
                1,
                7L,
                new StudyPlan(
                        "objective",
                        List.of(topic("Ａ  B", "second", "third"), topic("a\u00a0b", "fourth", " SECOND "))));
        assertThat(calls.get()).isEqualTo(4);
        assertThat(peak.get()).isEqualTo(3);
        assertThat(PARAMETERS.finalTopK()).isEqualTo(5);
        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        assertThat(result.snapshotHash()).isEqualTo("same");
        assertThat(result.elapsedMillis()).isNotNegative();
        assertThat(result.evidence()).extracting(Evidence::chunkId).containsExactly(1L, 2L, 3L);
        assertThat(result.evidence().getFirst())
                .isEqualTo(
                        new Evidence("E1", Evidence.Source.LOCAL_KNOWLEDGE, 7L, 11L, 12L, 1L, "heading", 3, 9, "one"));
        assertThat(result.queries().get(0).subtopicIndexes()).containsExactly(0, 1);
        assertThat(result.queries().get(1).subtopicIndexes()).containsExactly(0, 1);
        assertThat(result.queries().get(0).hits()).containsExactly(new Hit("E1", 1), new Hit("E3", 2));
        assertThat(result.queries().get(1).hits()).containsExactly(new Hit("E2", 1), new Hit("E1", 2));
    }

    @Test
    void distinguishesPartialFailureTotalFailureAndEmptyResults() {
        RetrievalResult failed = result(RetrievalStatus.FAILED, null);
        stub("failed", failed);
        stub("empty", result(RetrievalStatus.EMPTY_RESULT, "same"));
        stub("found", success("same", chunk(1, 7, "one", 1)));
        when(retrieval.search(7L, "throws", List.of(STRATEGY), PARAMETERS)).thenThrow(new IllegalStateException());
        ExplorationResult partial = explore("failed", "found");
        assertThat(partial.status()).isEqualTo(Status.PARTIAL);
        assertThat(partial.evidence()).hasSize(1);
        assertThat(partial.queries().getFirst().diagnostics()).isEqualTo(failed.diagnostics());
        ExplorationResult allFailed = explore("failed", "throws");
        assertThat(allFailed.status()).isEqualTo(Status.FAILED);
        assertThat(allFailed.queries().get(1).diagnostics().error())
                .isEqualTo(RetrievalDiagnostics.Failure.INTERNAL_ERROR);
        assertThat(explore("failed", "empty").status()).isEqualTo(Status.FAILED);
        assertThat(explore("empty").status()).isEqualTo(Status.EMPTY_RESULT);
    }

    @Test
    void rejectsConflictingEvidenceSnapshotsAndMissingKnowledgeBase() {
        stub("a", success("same", chunk(1, 7, "one", 1)));
        stub("conflict", success("same", chunk(1, 7, "changed", 1)));
        stub("foreign", success("same", chunk(2, 8, "foreign", 1)));
        stub("otherSnapshot", result(RetrievalStatus.FAILED, "different"));
        assertThatThrownBy(() -> explore("a", "conflict")).hasMessage("EXPLORATION_EVIDENCE_CONFLICT");
        assertThatThrownBy(() -> explore("a", "foreign")).hasMessage("EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");
        assertThatThrownBy(() -> explore("a", "otherSnapshot")).hasMessage("EXPLORATION_SNAPSHOT_MISMATCH");

        BusinessException missing = new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        when(retrieval.search(7L, "missing", List.of(STRATEGY), PARAMETERS)).thenThrow(missing);
        assertThatThrownBy(() -> explore("a", "missing")).isSameAs(missing);
    }

    @Test
    void collectsBothChunkTypesWithinOnePublishedSnapshot() {
        StudyEvidenceCollector collector = new StudyEvidenceCollector(
                7L, PublishedVersionSnapshot.of(7L, List.of(new PublishedDocument(11L, 12L))));
        DocumentChunk stored = new DocumentChunk();
        stored.setId(1L);
        stored.setKnowledgeBaseId(7L);
        stored.setDocumentId(11L);
        stored.setIndexVersionId(12L);
        stored.setContent("one");
        stored.setSourceStart(3);
        stored.setSourceEnd(9);
        stored.setHeadingPath("heading");

        assertThat(collector.add(chunk(1, 7, "one", 1))).isEqualTo("E1");
        assertThat(collector.add(stored)).isEqualTo("E1");
        List<Evidence> first = collector.evidence();
        stored.setSourceEnd(10);
        assertThatThrownBy(() -> collector.add(stored)).hasMessage("EXPLORATION_EVIDENCE_CONFLICT");
        stored.setIndexVersionId(13L);
        assertThatThrownBy(() -> collector.add(stored)).hasMessage("EXPLORATION_EVIDENCE_SNAPSHOT_MISMATCH");
        stored.setIndexVersionId(12L);
        stored.setDocumentId(99L);
        assertThatThrownBy(() -> collector.add(stored)).hasMessage("EXPLORATION_EVIDENCE_SNAPSHOT_MISMATCH");
        StudyEvidenceCollector fixed = new StudyEvidenceCollector(7L);
        fixed.add(chunk(1, 7, "one", 1));
        assertThatThrownBy(() -> fixed.add(stored)).hasMessage("EXPLORATION_EVIDENCE_CONFLICT");
        assertThat(collector.add(chunk(2, 7, "two", 1))).isEqualTo("E2");
        assertThat(first).hasSize(1);
        assertThatThrownBy(first::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    private static StudyPlan plan(String... queries) {
        return new StudyPlan("objective", List.of(topic(queries)));
    }

    private static Subtopic topic(String... queries) {
        return new Subtopic("topic", "objective", List.of(queries));
    }

    private ExplorationResult explore(String... queries) {
        return explorer.explore(1, 7L, plan(queries));
    }

    private void stub(String query, RetrievalResult result) {
        when(retrieval.search(7L, query, List.of(STRATEGY), PARAMETERS)).thenReturn(List.of(result));
    }

    private static RankedChunk chunk(long id, long kb, String content, int rank) {
        return new RankedChunk(id, 11L, 12L, kb, content, 3, 9, "heading", null, null, null, null, null, null, rank);
    }

    private static RetrievalResult success(String hash, RankedChunk... chunks) {
        return result(RetrievalStatus.SUCCESS, hash, chunks);
    }

    private static RetrievalResult result(RetrievalStatus status, String hash, RankedChunk... chunks) {
        boolean failed = status == RetrievalStatus.FAILED;
        return new RetrievalResult(
                List.of(chunks),
                new RetrievalDiagnostics(
                        STRATEGY,
                        failed ? null : STRATEGY,
                        false,
                        status,
                        hash,
                        PARAMETERS,
                        List.of(),
                        failed ? RetrievalDiagnostics.Failure.BM25_FAILED : null));
    }
}
