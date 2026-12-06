package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.evaluation.metrics.EvidenceMetrics;
import com.lnjecit.knowledge.assistant.rag.RagService.RagExecutionResult;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.SelectedEvidence;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class P3BaselineRunnerTests {
    @Test
    void goldEvidenceMatchesFrozenSource() throws Exception {
        Path root = Path.of("evaluation/p3-baseline-01a");
        P3BaselineRunner.Dataset dataset = P3BaselineRunner.load(root.resolve("gold.json"));
        assertThat(dataset.questions()).hasSize(10);
        assertThat(dataset.questions())
                .extracting(P3BaselineRunner.Question::questionId)
                .doesNotHaveDuplicates();
        for (P3BaselineRunner.Question question : dataset.questions()) {
            assertThat(question.reviewStatus()).isEqualTo("FROZEN");
            assertThat(question.evidence()).isNotEmpty();
            for (P3BaselineRunner.Span span : question.evidence()) {
                Path file = root.resolve("corpus").resolve(span.path());
                byte[] bytes = Files.readAllBytes(file);
                assertThat(HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                        .isEqualTo(span.sourceSha256());
                String source = Files.readString(file);
                assertThat(source.substring(
                                source.offsetByCodePoints(0, Math.toIntExact(span.sourceStart())),
                                source.offsetByCodePoints(0, Math.toIntExact(span.sourceEnd()))))
                        .isEqualTo(span.quote());
            }
        }
    }

    @Test
    void scoresRrfAndEachInjectedContextIndependently() {
        RetrievalStrategy strategy = RetrievalStrategy.HYBRID_RRF;
        RankedChunk original =
                new RankedChunk(1L, 1L, 1L, 1L, "miss", 0, 4, null, null, null, null, null, null, null, 1);
        RetrievalResult retrieval = new RetrievalResult(
                List.of(original),
                new RetrievalDiagnostics(
                        strategy,
                        strategy,
                        false,
                        RetrievalStatus.SUCCESS,
                        "snapshot",
                        RetrievalParameters.defaults(),
                        List.of(),
                        null));
        AssembledContext first = context(1, 0);
        AssembledContext second = context(2, 4);
        P3BaselineRunner.Question question = new P3BaselineRunner.Question(
                "Q", "query", "FROZEN", List.of(new P3BaselineRunner.Span("source", "hash", 4, 8, "gold")));
        List<EvidenceMetrics.Source> sources = List.of(new EvidenceMetrics.Source(1L, 1L, "source", "hash"));
        P3BaselineRunner.QuestionScores off = P3BaselineRunner.scoreQuestion(
                new RagExecutionResult(retrieval, first, null, null), question, sources, 1);
        P3BaselineRunner.QuestionScores on = P3BaselineRunner.scoreQuestion(
                new RagExecutionResult(retrieval, second, null, null, null, first, second, List.of()),
                question,
                sources,
                1);
        assertThat(off.finalRecall()).isEqualTo(0.0);
        assertThat(on.finalRecall()).isEqualTo(off.finalRecall());
        assertThat(on.firstContextRecall()).isEqualTo(0.0);
        assertThat(off.fallbackContextRecall()).isNull();
        assertThat(on.fallbackContextRecall()).isEqualTo(1.0);
        assertThat(on.contextRecall()).isEqualTo(1.0);

        RagTrace.Fallback skipped = new RagTrace.Fallback(
                List.of(2L), null, Map.of(), 0, null, null, "NO_NEW_EVIDENCE_IN_CONTEXT", 1, 1L, List.of(), null);
        RagTrace trace = new RagTrace(
                2,
                RagTrace.Mode.BASIC,
                Map.of(),
                java.util.Set.of(),
                null,
                null,
                null,
                List.of(),
                null,
                Map.of(),
                null,
                skipped);
        P3BaselineRunner.QuestionScores withoutInjection = P3BaselineRunner.scoreQuestion(
                new RagExecutionResult(retrieval, first, null, null, trace, first, second, null), question, sources, 1);
        assertThat(withoutInjection.fallbackContextRecall()).isNull();
        assertThat(withoutInjection.firstContextRecall()).isNull();
        P3BaselineRunner.FallbackSummary summary = P3BaselineRunner.summarizeFallback(true, List.of(withoutInjection));
        assertThat(summary.triggered()).isEqualTo(1);
        assertThat(summary.skipped()).isEqualTo(1);
        assertThat(summary.extraModelCalls()).isZero();
    }

    private static AssembledContext context(long id, int start) {
        SelectedEvidence e = new SelectedEvidence("E1", id, 1L, 1L, 1L, "text", start, start + 4, null, null);
        return new AssembledContext("", List.of(e), Map.of("E1", e), null, 0, 0, 0);
    }

    @Test
    void captureRequiresAuthorizationAndSnapshotBeforeUsingRagService() {
        assertThatThrownBy(() -> P3BaselineRunner.capture(null, 1L, "query", "snapshot", false))
                .hasMessage("P3_MODEL_AUTHORIZATION_REQUIRED");
        assertThatThrownBy(() -> P3BaselineRunner.capture(null, 1L, "query", null, true))
                .hasMessage("P3_SNAPSHOT_REQUIRED");
    }
}
