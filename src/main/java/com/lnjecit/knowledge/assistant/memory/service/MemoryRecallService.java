package com.lnjecit.knowledge.assistant.memory.service;

import com.lnjecit.knowledge.assistant.auth.entity.User;
import com.lnjecit.knowledge.assistant.auth.repository.UserRepository;
import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class MemoryRecallService {
    private static final Logger LOG = LoggerFactory.getLogger(MemoryRecallService.class);

    private static final Comparator<UserMemory> RECENCY = Comparator.comparing(
                    UserMemory::getUpdatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(UserMemory::getId, Comparator.reverseOrder());

    private final UserMemoryRepository memories;
    private final Optional<SharedEmbeddingService> embedding;
    private final UserRepository users;
    private final MemoryRecallProperties properties;
    private final TokenEstimator estimator = new TokenEstimator(0);
    private final JsonMapper json = JsonMapper.builder().build();

    public MemoryRecallService(
            UserMemoryRepository memories,
            UserRepository users,
            MemoryRecallProperties properties,
            Optional<SharedEmbeddingService> embedding) {
        this.embedding = embedding;
        this.memories = memories;
        this.users = users;
        this.properties = properties;
    }

    public List<RecalledMemory> recall(long userId, String question) {
        return recall(new MemoryRecallRequest(userId, question, List.of()));
    }

    public List<RecalledMemory> recall(MemoryRecallRequest request) {
        long userId = request.userId();
        long start = System.nanoTime();
        Boolean memoryEnabled = null;
        int enabledCount = 0;
        int candidateCount = 0;
        long estimatedTokens = 0;
        String error = null;
        int selectedCount = 0;
        try {
            checkCancellation(null);
            User user = users.find(userId);
            if (user == null) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND);
            }
            memoryEnabled = user.getMemoryEnabled();
            if (!memoryEnabled) {
                return List.of();
            }

            List<UserMemory> enabled;
            try {
                enabled = memories.listEnabledOwned(userId);
            } catch (DataAccessResourceFailureException
                    | QueryTimeoutException
                    | RecoverableDataAccessException
                    | TransientDataAccessResourceException failure) {
                // 仅标记记忆查询的存储故障，身份查询及其他错误仍按原路径失败。
                checkCancellation(failure);
                throw new StorageUnavailableException(failure);
            }
            enabledCount = enabled.size();
            List<Candidate> candidates = candidates(enabled, request);
            candidateCount = candidates.size();

            List<Candidate> selected = new ArrayList<>();
            selectWithinBudget(
                    candidates,
                    selected,
                    true,
                    properties.getGlobalMaxMemories(),
                    properties.getGlobalEstimatedTokenBudget());
            selectWithinBudget(
                    candidates, selected, false, properties.getMaxMemories(), properties.getEstimatedTokenBudget());
            selected.sort(Comparator.comparingInt(Candidate::injectionOrder));
            selectedCount = selected.size();
            estimatedTokens = selected.isEmpty() ? 0 : estimate(selected);

            checkCancellation(null);
            List<RecalledMemory> result = selected.isEmpty() ? List.of() : recheck(userId, selected);
            checkCancellation(null);
            return result;
        } catch (RuntimeException exception) {
            // 仅记录异常类型，异常消息可能带有原始数据。
            error = exception.getClass().getSimpleName();
            throw exception;
        } finally {
            LOG.info(
                    "requestId={} stage=MEMORY_RECALL userId={} memoryEnabled={} enabledCount={} candidateCount={} selectedCount={} estimatedTokens={} elapsedMillis={} error={}",
                    RequestIdContext.current(),
                    userId,
                    memoryEnabled,
                    enabledCount,
                    candidateCount,
                    selectedCount,
                    estimatedTokens,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                    error);
        }
    }

    public static final class StorageUnavailableException extends RuntimeException {
        private StorageUnavailableException(RuntimeException cause) {
            super(cause);
        }
    }

    private List<Candidate> candidates(List<UserMemory> enabled, MemoryRecallRequest request) {
        Map<Long, UserMemory> topics = new LinkedHashMap<>();
        List<UserMemory> global = new ArrayList<>();
        for (UserMemory memory : enabled) {
            if (memory.getType().isGlobal()) {
                global.add(memory);
            } else {
                topics.put(memory.getId(), memory);
            }
        }

        List<SemanticMemoryCandidate> semantic = List.of();
        if (embedding.isPresent() && !topics.isEmpty() && !request.query().isBlank()) {
            long userId = request.userId();
            String model = SharedEmbeddingService.MODEL_ID;
            try {
                List<Long> readyBeforeEmbedding = vectorRead(() -> memories.listEligibleEmbeddingIds(userId, model));
                if (readyBeforeEmbedding.stream().anyMatch(topics::containsKey)) {
                    User current = users.find(userId);
                    if (current == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
                    if (!current.getMemoryEnabled()) return List.of();
                    float[] queryVector = embedQuery(request);
                    semantic = vectorRead(() -> memories.searchEligibleEmbeddingCandidates(
                            userId, model, queryVector, properties.getSimilarityThreshold()));
                }
            } catch (SemanticUnavailable failure) {
                checkCancellation(failure);
            }
        }

        // 语义结果优先。有效向量即使未达到阈值，也不参加关键词补偿。
        Map<Long, Candidate> merged = new LinkedHashMap<>();
        for (SemanticMemoryCandidate result : semantic) {
            UserMemory memory = topics.get(result.id());
            if (result.matched() && memory != null) {
                merged.putIfAbsent(result.id(), new Candidate(memory, Source.SEMANTIC));
            }
        }
        String question = request.query().toLowerCase(Locale.ROOT);
        // 预查只决定是否发请求。关键词排除与语义命中使用本次 SQL 的同一快照。
        Set<Long> semanticEligible =
                semantic.stream().map(SemanticMemoryCandidate::id).collect(Collectors.toSet());
        topics.values().stream()
                .filter(memory -> !semanticEligible.contains(memory.getId()) && matches(memory.getKeywords(), question))
                .sorted(RECENCY)
                .forEach(memory -> merged.putIfAbsent(memory.getId(), new Candidate(memory, Source.KEYWORD_FALLBACK)));

        // 全局候选按类别、业务时间和 ID 排序。
        global.sort(
                Comparator.<UserMemory, Boolean>comparing(memory -> memory.getType() != MemoryType.ANSWER_PREFERENCE)
                        .thenComparing(RECENCY));
        global.forEach(memory -> merged.putIfAbsent(memory.getId(), new Candidate(memory, Source.GLOBAL_RULE)));
        LOG.debug(
                "stage=MEMORY_CANDIDATES eligible={} sources={}",
                semanticEligible.size(),
                merged.values().stream().collect(Collectors.groupingBy(Candidate::source, Collectors.counting())));
        return List.copyOf(merged.values());
    }

    private enum Source {
        GLOBAL_RULE,
        SEMANTIC,
        KEYWORD_FALLBACK
    }

    private record Candidate(UserMemory memory, Source source) {
        RecalledMemory recalled() {
            return new RecalledMemory(memory.getId(), memory.getType(), memory.getContent());
        }

        int injectionOrder() {
            return switch (source) {
                case GLOBAL_RULE -> memory.getType() == MemoryType.ANSWER_PREFERENCE ? 0 : 3;
                case SEMANTIC -> 1;
                case KEYWORD_FALLBACK -> 2;
            };
        }
    }

    private void selectWithinBudget(
            List<Candidate> candidates, List<Candidate> selected, boolean global, int limit, int tokenBudget) {
        // 两次选择共用同一列表。主题可以使用全局选择后的全部剩余额度。
        for (Candidate candidate : candidates) {
            if (selected.size() >= limit || tokenBudget == 0) break;
            if ((candidate.source() == Source.GLOBAL_RULE) != global) continue;
            selected.add(candidate);
            if (estimate(selected) > tokenBudget) selected.removeLast();
        }
    }

    private long estimate(List<Candidate> selected) {
        // 使用模型可见的完整 JSON 数组，计入字段名、分隔符和转义。
        return estimator
                .estimate(json.writeValueAsString(
                        selected.stream().map(Candidate::recalled).toList()))
                .estimatedTokens();
    }

    private List<RecalledMemory> recheck(long userId, List<Candidate> selected) {
        List<Long> ids =
                selected.stream().map(candidate -> candidate.memory().getId()).toList();
        List<Long> semanticIds = selected.stream()
                .filter(candidate -> candidate.source() == Source.SEMANTIC)
                .map(candidate -> candidate.memory().getId())
                .toList();
        List<UserMemory> current;
        try {
            current = memories.checkRecallCandidates(userId, ids, semanticIds, SharedEmbeddingService.MODEL_ID);
        } catch (DataAccessResourceFailureException
                | QueryTimeoutException
                | RecoverableDataAccessException
                | TransientDataAccessResourceException failure) {
            checkCancellation(failure);
            LOG.warn(
                    "stage=MEMORY_FINAL_CHECK fallback=true error={}",
                    failure.getClass().getSimpleName());
            return List.of();
        }
        checkCancellation(null);
        if (current.isEmpty()) throw new BusinessException(CommonErrorCode.NOT_FOUND);

        // 同一 SQL 快照过滤关闭、停用及不可用向量，再比较未必会改变代次的业务字段。
        Map<Long, UserMemory> byId = current.stream()
                .filter(memory -> memory.getId() != null)
                .collect(Collectors.toMap(UserMemory::getId, memory -> memory));
        List<RecalledMemory> valid = selected.stream()
                .filter(candidate -> {
                    UserMemory before = candidate.memory();
                    UserMemory after = byId.get(before.getId());
                    return after != null
                            && Objects.equals(before.getUserId(), userId)
                            && Objects.equals(after.getUserId(), userId)
                            && Boolean.TRUE.equals(after.getEnabled())
                            && before.getType() == after.getType()
                            && Objects.equals(before.getContent(), after.getContent())
                            && Objects.equals(before.getKeywords(), after.getKeywords())
                            && Objects.equals(before.getEmbeddingRevision(), after.getEmbeddingRevision());
                })
                .map(Candidate::recalled)
                .toList();
        LOG.debug("stage=MEMORY_FINAL_CHECK selected={} valid={}", selected.size(), valid.size());
        return valid;
    }

    private static <T> List<T> vectorRead(Supplier<List<T>> query) {
        try {
            return query.get();
        } catch (DataAccessResourceFailureException
                | QueryTimeoutException
                | RecoverableDataAccessException
                | TransientDataAccessResourceException failure) {
            checkCancellation(failure);
            LOG.warn(
                    "stage=MEMORY_VECTOR_QUERY fallback=true error={}",
                    failure.getClass().getSimpleName());
            throw new SemanticUnavailable(failure);
        }
    }

    private float[] embedQuery(MemoryRecallRequest request) {
        checkCancellation(null);
        long start = System.nanoTime();
        try {
            String query = MemoryQueryBuilder.build(request);
            float[] vector = ModelCallCancellation.duringModelCall(
                    () -> embedding.orElseThrow().embed(query));
            checkCancellation(null);
            return vector;
        } catch (ModelFailures.SafeModelException | RejectedExecutionException failure) {
            checkCancellation(failure);
            ModelFailures.Kind kind = ModelFailures.classify(failure);
            if (!(failure instanceof RejectedExecutionException)
                    && (kind == ModelFailures.Kind.AUTHENTICATION || kind == ModelFailures.Kind.OTHER)
                    && !(failure.getCause() instanceof RejectedExecutionException && kind == ModelFailures.Kind.OTHER))
                throw failure;
            LOG.warn(
                    "stage=MEMORY_QUERY_EMBEDDING fallback=true kind={} error={}",
                    kind,
                    failure.getClass().getSimpleName());
            throw new SemanticUnavailable(failure);
        } finally {
            LOG.debug(
                    "stage=MEMORY_QUERY_EMBEDDING calls=1 model={} elapsedMillis={}",
                    SharedEmbeddingService.MODEL_ID,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
    }

    private static void checkCancellation(Throwable failure) {
        ModelFailures.restoreInterrupt(failure);
        ModelCallCancellation.checkpoint();
        for (int depth = 0; failure != null && depth < 16; depth++, failure = failure.getCause()) {
            if (failure instanceof CancellationException cancelled) throw cancelled;
        }
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("MEMORY_RECALL_INTERRUPTED");
    }

    private static final class SemanticUnavailable extends RuntimeException {
        private SemanticUnavailable(RuntimeException cause) {
            super(cause);
        }
    }

    private static boolean matches(String keywords, String question) {
        if (keywords == null) {
            return false;
        }
        for (String keyword : keywords.split(",")) {
            String normalized = keyword.strip().toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty() && question.contains(normalized)) {
                return true;
            }
        }
        return false;
    }
}
