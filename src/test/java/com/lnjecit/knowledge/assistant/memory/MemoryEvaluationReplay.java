package com.lnjecit.knowledge.assistant.memory;

import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.auth.entity.User;
import com.lnjecit.knowledge.assistant.auth.repository.UserRepository;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryRecallRequest;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.dto.SemanticMemoryCandidate;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository;
import com.lnjecit.knowledge.assistant.memory.service.MemoryQueryBuilder;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallProperties;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToDoubleBiFunction;
import tools.jackson.databind.json.JsonMapper;

final class MemoryEvaluationReplay {
    enum Strategy {
        S0,
        S1,
        S2,
        S3,
        S4
    }

    record Stages(List<RecalledMemory> candidates, List<RecalledMemory> selected) {}

    private static final Comparator<UserMemory> RECENCY = Comparator.comparing(UserMemory::getUpdatedAt)
            .thenComparing(UserMemory::getId)
            .reversed();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TokenEstimator ESTIMATOR = new TokenEstimator(0);

    static String query(Strategy strategy, String question, List<String> recent) {
        if (strategy == Strategy.S3 || strategy == Strategy.S4) {
            return MemoryQueryBuilder.build(new MemoryRecallRequest(1, question, recent));
        }
        int length = Math.min(800, question.codePointCount(0, question.length()));
        StringBuilder input = new StringBuilder(question.substring(0, question.offsetByCodePoints(0, length)));
        if (strategy == Strategy.S2) {
            Set<String> seen = new HashSet<>();
            seen.add(question.strip().toLowerCase(Locale.ROOT));
            int included = 0;
            for (String entry : recent) {
                String text = entry.strip();
                if (text.isEmpty() || !seen.add(text.toLowerCase(Locale.ROOT))) continue;
                if (input.codePointCount(0, input.length()) + 1 + text.codePointCount(0, text.length()) > 800) break;
                input.append('\n').append(text);
                if (++included == 2) break;
            }
        }
        return input.toString();
    }

    static String memoryInput(UserMemory memory) {
        String keywords = memory.getKeywords() == null ? "" : memory.getKeywords();
        String normalized = String.join(
                ",",
                Arrays.stream(keywords.split(","))
                        .map(String::strip)
                        .filter(part -> !part.isEmpty())
                        .toList());
        return normalized.isEmpty()
                ? memory.getContent().strip()
                : memory.getContent().strip() + "\n关键词：" + normalized;
    }

    static Stages baseline(List<UserMemory> memories, String question) {
        // V1 以 40d1f0a 的主题优先和组内时间/ID 倒序为准，使用原整数组预算。
        String lower = question.toLowerCase(Locale.ROOT);
        List<UserMemory> ordered =
                memories.stream().filter(UserMemory::getEnabled).sorted(RECENCY).toList();
        List<RecalledMemory> candidates = new ArrayList<>();
        ordered.stream()
                .filter(memory -> !memory.getType().isGlobal() && memory.getKeywords() != null)
                .filter(memory -> Arrays.stream(memory.getKeywords().split(","))
                        .map(String::strip)
                        .filter(word -> !word.isEmpty())
                        .anyMatch(word -> lower.contains(word.toLowerCase(Locale.ROOT))))
                .map(MemoryEvaluationReplay::recalled)
                .forEach(candidates::add);
        ordered.stream()
                .filter(memory -> memory.getType().isGlobal())
                .map(MemoryEvaluationReplay::recalled)
                .forEach(candidates::add);
        List<RecalledMemory> selected = new ArrayList<>();
        for (RecalledMemory candidate : candidates) {
            selected.add(candidate);
            if (tokens(selected) > 1000) selected.removeLast();
            if (selected.size() == 10) break;
        }
        return new Stages(candidates, selected);
    }

    static Stages semantic(
            List<UserMemory> memories,
            String question,
            List<String> recent,
            float[] vector,
            Map<Long, float[]> ready,
            double threshold) {
        return semantic(memories, question, recent, vector, ready, threshold, MemoryEvaluationReplay::similarity);
    }

    static Stages semantic(
            List<UserMemory> memories,
            String question,
            List<String> recent,
            float[] vector,
            Map<Long, float[]> ready,
            double threshold,
            ToDoubleBiFunction<float[], float[]> scorer) {
        UserRepository users = mock(UserRepository.class);
        UserMemoryRepository repository = mock(UserMemoryRepository.class);
        SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
        User user = new User();
        user.setMemoryEnabled(true);
        when(users.find(1L)).thenReturn(user);
        List<UserMemory> enabled =
                memories.stream().filter(UserMemory::getEnabled).toList();
        enabled.forEach(memory -> memory.setUserId(1L));
        when(repository.listEnabledOwned(1L)).thenReturn(enabled);
        List<UserMemory> ranked = enabled.stream()
                .filter(memory -> !memory.getType().isGlobal())
                .filter(memory -> ready.containsKey(memory.getId()))
                .sorted(Comparator.<UserMemory>comparingDouble(
                                memory -> scorer.applyAsDouble(vector, ready.get(memory.getId())))
                        .reversed()
                        .thenComparing(RECENCY))
                .toList();
        when(repository.listEligibleEmbeddingIds(1L, SharedEmbeddingService.MODEL_ID))
                .thenReturn(ranked.stream().map(UserMemory::getId).toList());
        when(repository.searchEligibleEmbeddingCandidates(
                        eq(1L), eq(SharedEmbeddingService.MODEL_ID), eq(vector), anyDouble()))
                .thenReturn(ranked.stream()
                        .map(memory -> new SemanticMemoryCandidate(
                                memory.getId(), scorer.applyAsDouble(vector, ready.get(memory.getId())) >= threshold))
                        .toList());
        when(embedding.embed(MemoryQueryBuilder.build(new MemoryRecallRequest(1, question, recent))))
                .thenReturn(vector);
        when(repository.checkRecallCandidates(eq(1L), anyList(), anyList(), eq(SharedEmbeddingService.MODEL_ID)))
                .thenAnswer(call -> {
                    List<Long> ids = call.getArgument(1);
                    return enabled.stream()
                            .filter(memory -> ids.contains(memory.getId()))
                            .toList();
                });
        MemoryRecallRequest request = new MemoryRecallRequest(1, question, recent);
        MemoryRecallProperties actual = new MemoryRecallProperties();
        actual.setSimilarityThreshold(threshold);
        // 在不可变仓储快照上用无裁剪预算再跑一次生产入口，得到预算前候选集合。
        MemoryRecallProperties unbounded = new MemoryRecallProperties() {
            @Override
            public int getMaxMemories() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getGlobalMaxMemories() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getEstimatedTokenBudget() {
                return Integer.MAX_VALUE;
            }

            @Override
            public int getGlobalEstimatedTokenBudget() {
                return Integer.MAX_VALUE;
            }
        };
        unbounded.setSimilarityThreshold(threshold);
        return new Stages(
                new MemoryRecallService(repository, users, unbounded, Optional.of(embedding)).recall(request),
                new MemoryRecallService(repository, users, actual, Optional.of(embedding)).recall(request));
    }

    static long tokens(List<RecalledMemory> memories) {
        return memories.isEmpty()
                ? 0
                : ESTIMATOR.estimate(JSON.writeValueAsString(memories)).estimatedTokens();
    }

    private static RecalledMemory recalled(UserMemory memory) {
        return new RecalledMemory(memory.getId(), memory.getType(), memory.getContent());
    }

    static double similarity(float[] left, float[] right) {
        double dot = 0;
        double leftSquared = 0;
        double rightSquared = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftSquared += (double) left[i] * left[i];
            rightSquared += (double) right[i] * right[i];
        }
        return Math.clamp(dot / Math.sqrt(leftSquared * rightSquared), -1.0, 1.0);
    }
}
