package com.lnjecit.knowledge.assistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.auth.entity.User;
import com.lnjecit.knowledge.assistant.auth.repository.UserRepository;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryRecallRequest;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.dto.SemanticMemoryCandidate;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository;
import com.lnjecit.knowledge.assistant.memory.service.MemoryQueryBuilder;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallProperties;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

class MemoryRecallServiceTests {
    private final UserRepository users = mock(UserRepository.class);
    private final UserMemoryRepository memories = mock(UserMemoryRepository.class);
    private final MemoryRecallProperties properties = new MemoryRecallProperties();
    private final MemoryRecallService service = new MemoryRecallService(memories, users, properties, Optional.empty());

    @Test
    void cancellationBeforeOrDuringEmbeddingPreventsKeywordFallback() {
        enableUser();
        SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
        MemoryRecallService semantic = new MemoryRecallService(memories, users, properties, Optional.of(embedding));
        when(memories.listEnabledOwned(1L)).thenReturn(List.of(memory(1, MemoryType.OTHER, "match", "java")));
        when(memories.listEligibleEmbeddingIds(1L, SharedEmbeddingService.MODEL_ID))
                .thenReturn(List.of(1L));

        ModelCallCancellation beforeCall = new ModelCallCancellation();
        when(users.find(1L)).thenAnswer(call -> {
            beforeCall.cancel();
            User user = new User();
            user.setMemoryEnabled(true);
            return user;
        });
        assertThatThrownBy(() -> beforeCall.run(() -> semantic.recall(1L, "Java")))
                .isInstanceOf(CancellationException.class);
        verifyNoInteractions(embedding);

        enableUser();
        ModelCallCancellation duringCall = new ModelCallCancellation();
        when(embedding.embed("Java")).thenAnswer(call -> {
            duringCall.cancel();
            throw ModelFailures.safe("EMBEDDING_SINGLE", new TimeoutException());
        });
        assertThatThrownBy(() -> duringCall.run(() -> semantic.recall(1L, "Java")))
                .isInstanceOf(CancellationException.class);
        verify(embedding).embed("Java");
    }

    @Test
    void semanticHitsPrecedeFallbackAndEligibleMissDoesNotMatchKeywords() {
        enableUser();
        SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
        MemoryRecallService semantic = new MemoryRecallService(memories, users, properties, Optional.of(embedding));
        String model = SharedEmbeddingService.MODEL_ID;
        when(memories.listEnabledOwned(1L))
                .thenReturn(List.of(
                        memory(1, MemoryType.OTHER, "eligible miss", "java"),
                        memory(2, MemoryType.OTHER, "fallback", "java"),
                        memory(3, MemoryType.OTHER, "hit", "java"),
                        memory(4, MemoryType.OTHER, "newer fallback by ID", "java"),
                        memory(5, MemoryType.ANSWER_PREFERENCE, "answer", null),
                        memory(6, MemoryType.BACKGROUND, "background", null)));
        when(memories.listEligibleEmbeddingIds(1L, model)).thenReturn(List.of(1L, 3L));
        float[] vector = new float[1024];
        vector[0] = 1;
        when(embedding.embed("Java")).thenReturn(vector);
        when(memories.searchEligibleEmbeddingCandidates(1L, model, vector, 0.60))
                .thenReturn(List.of(new SemanticMemoryCandidate(3L, true), new SemanticMemoryCandidate(1L, false)));

        assertThat(semantic.recall(1L, "Java")).extracting(RecalledMemory::id).containsExactly(5L, 3L, 4L, 2L, 6L);
        org.mockito.Mockito.verify(embedding).embed("Java");

        when(memories.searchEligibleEmbeddingCandidates(1L, model, vector, 0.60))
                .thenReturn(List.of(new SemanticMemoryCandidate(1L, false), new SemanticMemoryCandidate(3L, false)));
        assertThat(semantic.recall(1L, "Java")).extracting(RecalledMemory::id).containsExactly(5L, 4L, 2L, 6L);

        when(memories.searchEligibleEmbeddingCandidates(1L, model, vector, 0.60))
                .thenThrow(new DataAccessResourceFailureException("fixture"));
        assertThat(semantic.recall(1L, "Java")).extracting(RecalledMemory::id).containsExactly(5L, 4L, 3L, 2L, 1L, 6L);
    }

    @Test
    void skipsEmbeddingWithoutEligibleTopicsAndFallsBackOnlyForRecognizedFaults() {
        enableUser();
        SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
        MemoryRecallService semantic = new MemoryRecallService(memories, users, properties, Optional.of(embedding));
        String model = SharedEmbeddingService.MODEL_ID;
        when(memories.listEnabledOwned(1L))
                .thenReturn(List.of(
                        memory(1, MemoryType.OTHER, "match original", "这个"),
                        memory(2, MemoryType.OTHER, "match history only", "java")));
        MemoryRecallRequest request = new MemoryRecallRequest(1L, "这个怎么用？", List.of("Java"));
        assertThat(semantic.recall(request)).extracting(RecalledMemory::id).containsExactly(1L);
        verifyNoInteractions(embedding);

        when(memories.listEligibleEmbeddingIds(1L, model)).thenReturn(List.of(1L, 2L));
        String query = MemoryQueryBuilder.build(request);
        when(embedding.embed(query))
                .thenThrow(ModelFailures.safe("EMBEDDING_SINGLE", new java.util.concurrent.TimeoutException()))
                .thenThrow(new java.util.concurrent.CancellationException())
                .thenThrow(new NullPointerException())
                .thenThrow(ModelFailures.rerankFailure(ModelFailures.Kind.AUTHENTICATION));
        assertThat(semantic.recall(request)).extracting(RecalledMemory::id).containsExactly(1L);
        org.mockito.Mockito.verify(embedding).embed(query);
        assertThatThrownBy(() -> semantic.recall(request))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThatThrownBy(() -> semantic.recall(request)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> semantic.recall(request)).isInstanceOf(ModelFailures.SafeModelException.class);
        org.mockito.Mockito.verify(memories, org.mockito.Mockito.never())
                .searchEligibleEmbeddingCandidates(
                        org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.any(float[].class), org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    void disabledOrMissingUserDoesNotQueryMemories() {
        User user = new User();
        user.setMemoryEnabled(false);
        when(users.find(1L)).thenReturn(user);

        assertThat(service.recall(1L, "Java")).isEmpty();
        assertThatThrownBy(() -> service.recall(2L, "Java")).isInstanceOf(BusinessException.class);
        verifyNoInteractions(memories);
    }

    @Test
    void emptyStoreReturnsEmptyAndReadFailurePropagates() {
        enableUser();
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("unavailable");
        when(memories.listEnabledOwned(1L))
                .thenReturn(List.of())
                .thenThrow(failure)
                .thenThrow(new IllegalStateException("defect"));

        assertThat(service.recall(1L, "Java")).isEmpty();
        assertThatThrownBy(() -> service.recall(1L, "Java"))
                .isInstanceOf(MemoryRecallService.StorageUnavailableException.class)
                .hasCause(failure);
        assertThatThrownBy(() -> service.recall(1L, "Java")).isInstanceOf(IllegalStateException.class);
        when(users.find(1L)).thenThrow(failure);
        assertThatThrownBy(() -> service.recall(1L, "Java")).isSameAs(failure);
    }

    @Test
    void sharesUnusedGlobalSlotsWithTopicsOnly() {
        enableUser();
        UserMemory olderPreference = memory(14, MemoryType.ANSWER_PREFERENCE, "older", null);
        olderPreference.setUpdatedAt(Instant.EPOCH.minusSeconds(1));
        when(memories.listEnabledOwned(1L))
                .thenReturn(List.of(
                        memory(9, MemoryType.BACKGROUND, "background", null),
                        memory(8, MemoryType.LEARNING_GOAL, "goal", " ,  JAVA , spring, "),
                        memory(7, MemoryType.TECH_PREFERENCE, "tech", "Spring"),
                        memory(6, MemoryType.LEARNING_STATUS, "status", " , "),
                        memory(5, MemoryType.OTHER, "other", "SQL"),
                        memory(4, MemoryType.ANSWER_PREFERENCE, "answer", "unrelated"),
                        olderPreference,
                        memory(11, MemoryType.ANSWER_PREFERENCE, "same timestamp", null),
                        memory(3, MemoryType.LEARNING_STATUS, "status without keywords", null)));

        assertThat(service.recall(1L, "Java + SPRING?"))
                .extracting(RecalledMemory::id)
                .containsExactly(11L, 4L, 14L, 8L, 7L);
        assertThat(service.recall(1L, "unrelated"))
                .extracting(RecalledMemory::id)
                .containsExactly(11L, 4L, 14L);

        properties.setMaxMemories(2);
        properties.setGlobalMaxMemories(1);
        assertThat(service.recall(1L, "Java + SPRING?"))
                .extracting(RecalledMemory::id)
                .containsExactly(11L, 8L);
    }

    @Test
    void requestKeepsHistoryOutOfKeywordMatching() {
        enableUser();
        when(memories.listEnabledOwned(1L)).thenReturn(List.of(memory(1, MemoryType.OTHER, "Java", "java")));
        MemoryRecallRequest request = new MemoryRecallRequest(1L, "怎么做？", List.of("Java 怎么入门？"));
        assertThat(service.recall(request))
                .isEqualTo(service.recall(1L, request.query()))
                .isEmpty();
    }

    @Test
    void buildsContextOnlyForDependentQuestionsAndDeduplicatesNearestFirst() {
        for (String query : List.of(" 这个怎么用？ ", "怎么做？", "继续讲下一步")) {
            MemoryRecallRequest request = new MemoryRecallRequest(
                    1L, query, Arrays.asList(" ", null, query.strip(), " Java ", "java", "Spring", "SQL"));
            assertThat(MemoryQueryBuilder.build(request)).isEqualTo(query + "\nJava\nSpring");
            assertThat(request.query()).isEqualTo(query);
        }
        for (String query : List.of("Redis 如何持久化？", "换个话题，这个 Redis 配置怎么用？")) {
            assertThat(MemoryQueryBuilder.build(new MemoryRecallRequest(1L, query, List.of("Java"))))
                    .isEqualTo(query);
        }
    }

    @Test
    void enforcesUnicodeCodePointBudgetWithoutTruncatingHistory() {
        String prefix = "这个";
        String exact = prefix + "😀".repeat(798);
        assertThat(MemoryQueryBuilder.build(new MemoryRecallRequest(1L, exact + "😀", List.of("旧问题"))))
                .isEqualTo(exact);
        String nearLimit = prefix + "😀".repeat(796);
        assertThat(MemoryQueryBuilder.build(new MemoryRecallRequest(1L, nearLimit, List.of("近", "远"))))
                .isEqualTo(nearLimit + "\n近");
        assertThat(MemoryQueryBuilder.build(new MemoryRecallRequest(1L, nearLimit, List.of("近问题", "远"))))
                .isEqualTo(nearLimit);
    }

    @Test
    void estimatesSerializedArrayAndSkipsOversizedMemoryAtExactBoundary() {
        enableUser();
        String content = "a\"\n";
        when(memories.listEnabledOwned(1L))
                .thenReturn(List.of(
                        memory(5, MemoryType.OTHER, "x".repeat(500), "java"),
                        memory(4, MemoryType.BACKGROUND, content, null)));
        RecalledMemory expected = new RecalledMemory(4, MemoryType.BACKGROUND, content);
        String modelJson = "[{\"type\":\"BACKGROUND\",\"content\":\"a\\\"\\n\"}]";
        assertThat(JsonMapper.builder().build().writeValueAsString(List.of(expected)))
                .isEqualTo(modelJson);
        int boundary = Math.toIntExact(new TokenEstimator(0).estimate(modelJson).estimatedTokens());

        properties.setEstimatedTokenBudget(boundary);
        properties.setGlobalEstimatedTokenBudget(boundary);
        assertThat(service.recall(1L, "Java")).containsExactly(expected);

        properties.setGlobalEstimatedTokenBudget(boundary - 1);
        assertThat(service.recall(1L, "Java")).isEmpty();
    }

    @Test
    void validatesConfiguredLimits() {
        assertThat(properties.getMaxMemories()).isEqualTo(10);
        assertThat(properties.getEstimatedTokenBudget()).isEqualTo(1000);
        assertThat(properties.getGlobalMaxMemories()).isEqualTo(3);
        assertThat(properties.getGlobalEstimatedTokenBudget()).isEqualTo(300);
        assertThatThrownBy(() -> properties.setMaxMemories(11)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setEstimatedTokenBudget(1001)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setGlobalMaxMemories(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setGlobalEstimatedTokenBudget(-1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setSimilarityThreshold(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxMemories(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setEstimatedTokenBudget(0)).isInstanceOf(IllegalArgumentException.class);
        properties.setGlobalMaxMemories(11);
        assertThatThrownBy(properties::validateBudgets).isInstanceOf(IllegalArgumentException.class);
        properties.setGlobalMaxMemories(10);
        properties.setGlobalEstimatedTokenBudget(1001);
        assertThatThrownBy(properties::validateBudgets).isInstanceOf(IllegalArgumentException.class);
        properties.setGlobalEstimatedTokenBudget(1000);
        properties.validateBudgets();
    }

    @Test
    void enforcesSharedTokenBudgetAndSkipsOversizedTopics() {
        enableUser();
        UserMemory global = memory(1, MemoryType.BACKGROUND, "small", null);
        UserMemory small = memory(2, MemoryType.OTHER, "small", "java");
        UserMemory large = memory(3, MemoryType.OTHER, "x".repeat(50), "java");
        UserMemory oversizedGlobal = memory(4, MemoryType.ANSWER_PREFERENCE, "x".repeat(50), null);
        when(memories.listEnabledOwned(1L)).thenReturn(List.of(global, small, large, oversizedGlobal));
        properties.setGlobalEstimatedTokenBudget(65);
        properties.setEstimatedTokenBudget(105);
        assertThat(service.recall(1L, "java")).extracting(RecalledMemory::id).containsExactly(2L, 1L);

        properties.setGlobalMaxMemories(0);
        assertThat(service.recall(1L, "java")).extracting(RecalledMemory::id).containsExactly(3L);
    }

    @Test
    void finalCheckDiscardsChangedFieldsWithoutBackfill() {
        enableUser();
        UserMemory kept = memory(11, MemoryType.OTHER, "kept", "java");
        UserMemory overflow = memory(1, MemoryType.OTHER, "overflow", "java");
        List<UserMemory> initial = java.util.stream.LongStream.rangeClosed(1, 11)
                .mapToObj(id -> id == 1 ? overflow : id == 11 ? kept : memory(id, MemoryType.OTHER, "original", "java"))
                .toList();
        when(memories.listEnabledOwned(1L)).thenReturn(initial);
        UserMemory edited = memory(10, MemoryType.OTHER, "edited", "java");
        UserMemory keywords = memory(9, MemoryType.OTHER, "original", "sql");
        UserMemory type = memory(8, MemoryType.LEARNING_GOAL, "original", "java");
        UserMemory revision = memory(7, MemoryType.OTHER, "original", "java");
        revision.setEmbeddingRevision(1L);
        UserMemory disabled = memory(6, MemoryType.OTHER, "original", "java");
        disabled.setEnabled(false);
        UserMemory otherOwner = memory(5, MemoryType.OTHER, "original", "java");
        otherOwner.setUserId(2L);
        List<Long> selected = List.of(11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L);
        String model = SharedEmbeddingService.MODEL_ID;
        doReturn(List.of(edited, keywords, type, revision, disabled, otherOwner, kept))
                .when(memories)
                .checkRecallCandidates(1L, selected, List.of(), model);

        assertThat(service.recall(1L, "java")).extracting(RecalledMemory::id).containsExactly(11L);
        verify(memories).checkRecallCandidates(1L, selected, List.of(), model);
    }

    @Test
    void finalCheckDistinguishesClosedAccountStorageFailureAndUnexpectedErrors() {
        enableUser();
        when(memories.listEnabledOwned(1L)).thenReturn(List.of(memory(1, MemoryType.OTHER, "original", "java")));
        String model = SharedEmbeddingService.MODEL_ID;
        UserMemory closed = new UserMemory();
        closed.setUserId(1L);
        doReturn(List.of(closed), List.of())
                .doThrow(new DataAccessResourceFailureException("fixture"))
                .doThrow(new org.springframework.dao.PermissionDeniedDataAccessException("fixture", null))
                .doThrow(new IllegalStateException("fixture"))
                .doThrow(new DataAccessResourceFailureException(
                        "fixture", new java.util.concurrent.CancellationException()))
                .when(memories)
                .checkRecallCandidates(1L, List.of(1L), List.of(), model);

        assertThat(service.recall(1L, "java")).isEmpty();
        assertThatThrownBy(() -> service.recall(1L, "java")).isInstanceOf(BusinessException.class);
        assertThat(service.recall(1L, "java")).isEmpty();
        assertThatThrownBy(() -> service.recall(1L, "java"))
                .isInstanceOf(org.springframework.dao.PermissionDeniedDataAccessException.class);
        assertThatThrownBy(() -> service.recall(1L, "java")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.recall(1L, "java"))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
    }

    private void enableUser() {
        User user = new User();
        user.setMemoryEnabled(true);
        when(users.find(1L)).thenReturn(user);
        org.mockito.Mockito.doAnswer(call -> {
                    List<Long> ids = call.getArgument(1);
                    return memories.listEnabledOwned(1L).stream()
                            .filter(memory -> ids.contains(memory.getId()))
                            .toList();
                })
                .when(memories)
                .checkRecallCandidates(eq(1L), anyList(), anyList(), eq(SharedEmbeddingService.MODEL_ID));
    }

    private static UserMemory memory(long id, MemoryType type, String content, String keywords) {
        UserMemory memory = new UserMemory();
        memory.setId(id);
        memory.setUserId(1L);
        memory.setEnabled(true);
        memory.setEmbeddingRevision(0L);
        memory.setType(type);
        memory.setContent(content);
        memory.setUpdatedAt(Instant.EPOCH);
        memory.setKeywords(keywords);
        return memory;
    }
}
