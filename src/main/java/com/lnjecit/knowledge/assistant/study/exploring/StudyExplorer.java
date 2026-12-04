package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.study.StudyQuery;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.Status;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult.Hit;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class StudyExplorer {
    private static final int MAX_PARALLEL = 3;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();

    private final KnowledgeBaseService knowledgeBases;
    private final RetrievalService retrieval;
    private final RetrievalStrategy strategy;

    public StudyExplorer(
            KnowledgeBaseService knowledgeBases,
            RetrievalService retrieval,
            @Value("${assistant.retrieval.default-strategy:HYBRID_RRF}") RetrievalStrategy strategy) {
        this.knowledgeBases = knowledgeBases;
        this.retrieval = retrieval;
        this.strategy = strategy;
    }

    private record Query(String text, Set<Integer> subtopicIndexes) {}

    private record SearchResult(RetrievalResult result, long elapsedMillis) {}

    public ExplorationResult explore(long ownerUserId, Long knowledgeBaseId, StudyPlan plan) {
        long started = System.nanoTime();
        checkInterrupted();
        if (ownerUserId <= 0 || knowledgeBaseId == null || knowledgeBaseId <= 0 || plan == null) {
            throw new IllegalArgumentException("INVALID_EXPLORATION_INPUT");
        }
        List<Query> queries = queries(plan);
        knowledgeBases.requireOwned(knowledgeBaseId, ownerUserId);
        checkInterrupted();

        List<SearchResult> results = new ArrayList<>();
        // 每个任务独立检索，调用线程按提交顺序读取结果。
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_PARALLEL, queries.size()))) {
            List<Future<SearchResult>> futures = new ArrayList<>();
            for (Query query : queries) {
                futures.add(executor.submit(() -> search(knowledgeBaseId, query.text())));
            }
            try {
                for (Future<SearchResult> future : futures) {
                    results.add(future.get());
                }
            } catch (InterruptedException failure) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
                throw new ExplorationException("EXPLORATION_INTERRUPTED");
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof BusinessException business) throw business;
                if (failure.getCause() instanceof Error error) throw error;
                throw new ExplorationException("EXPLORATION_EXECUTION_FAILED");
            }
        }
        checkInterrupted();
        return aggregate(knowledgeBaseId, queries, results, started);
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ExplorationException("EXPLORATION_INTERRUPTED");
        }
    }

    private static List<Query> queries(StudyPlan plan) {
        if (plan.subtopics().isEmpty()) throw new IllegalArgumentException("INVALID_STUDY_PLAN");
        Map<String, Query> unique = new LinkedHashMap<>();
        for (int index = 0; index < plan.subtopics().size(); index++) {
            List<String> texts = plan.subtopics().get(index).queries();
            if (texts.isEmpty()) throw new IllegalArgumentException("INVALID_STUDY_PLAN");
            for (String text : texts) {
                String key = StudyQuery.key(text);
                if (key.isEmpty() || text.codePointCount(0, text.length()) > 200) {
                    throw new IllegalArgumentException("INVALID_STUDY_QUERY");
                }
                unique.computeIfAbsent(key, unused -> new Query(text.strip(), new LinkedHashSet<>()))
                        .subtopicIndexes()
                        .add(index);
            }
        }
        return List.copyOf(unique.values());
    }

    private SearchResult search(Long knowledgeBaseId, String query) {
        long started = System.nanoTime();
        RetrievalResult result;
        try {
            result = retrieval
                    .search(knowledgeBaseId, query, List.of(strategy), PARAMETERS)
                    .getFirst();
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            result = new RetrievalResult(
                    List.of(),
                    new RetrievalDiagnostics(
                            strategy,
                            null,
                            false,
                            RetrievalStatus.FAILED,
                            null,
                            PARAMETERS,
                            List.of(),
                            RetrievalDiagnostics.Failure.INTERNAL_ERROR));
        }
        return new SearchResult(result, elapsed(started));
    }

    private static ExplorationResult aggregate(
            Long knowledgeBaseId, List<Query> queries, List<SearchResult> results, long started) {
        String snapshotHash = null;
        boolean failed = false;
        List<List<RankedChunk>> ranked = new ArrayList<>();
        List<List<Hit>> hits = new ArrayList<>();
        int depth = 0;
        // 有快照的失败查询也参与比较，避免忽略检索期间的发布变更。
        for (SearchResult search : results) {
            RetrievalResult result = search.result();
            String hash = result.diagnostics().snapshotHash();
            if (hash != null && !hash.isBlank()) {
                if (snapshotHash != null && !snapshotHash.equals(hash)) {
                    throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
                }
                snapshotHash = hash;
            }
            failed |= result.diagnostics().status() == RetrievalStatus.FAILED;
            List<RankedChunk> chunks = result.chunks();
            if (chunks.stream().anyMatch(chunk -> chunk.finalRank() == null)) {
                throw new ExplorationException("EXPLORATION_RANK_MISSING");
            }
            ranked.add(chunks.stream()
                    .sorted(Comparator.comparing(RankedChunk::finalRank))
                    .toList());
            hits.add(new ArrayList<>());
            depth = Math.max(depth, chunks.size());
        }

        Map<Long, Evidence> evidence = new LinkedHashMap<>();
        // 每轮从各查询取一条候选，首次出现时分配编号。重复命中仍保留本查询的排名。
        for (int rankIndex = 0; rankIndex < depth; rankIndex++) {
            for (int queryIndex = 0; queryIndex < queries.size(); queryIndex++) {
                List<RankedChunk> chunks = ranked.get(queryIndex);
                if (rankIndex >= chunks.size()) continue;
                RankedChunk chunk = chunks.get(rankIndex);
                if (!knowledgeBaseId.equals(chunk.knowledgeBaseId())) {
                    throw new ExplorationException("EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");
                }
                Evidence previous = evidence.get(chunk.chunkId());
                String id = previous == null ? "E" + (evidence.size() + 1) : previous.id();
                Evidence candidate = new Evidence(
                        id,
                        Evidence.Source.LOCAL_KNOWLEDGE,
                        chunk.knowledgeBaseId(),
                        chunk.documentId(),
                        chunk.indexVersionId(),
                        chunk.chunkId(),
                        chunk.headingPath(),
                        chunk.sourceStart(),
                        chunk.sourceEnd(),
                        chunk.content());
                if (previous != null && !previous.equals(candidate)) {
                    throw new ExplorationException("EXPLORATION_EVIDENCE_CONFLICT");
                }
                evidence.putIfAbsent(chunk.chunkId(), candidate);
                hits.get(queryIndex).add(new Hit(id, chunk.finalRank()));
            }
        }

        List<QueryRetrievalResult> queryResults = new ArrayList<>();
        for (int index = 0; index < queries.size(); index++) {
            Query query = queries.get(index);
            SearchResult search = results.get(index);
            queryResults.add(new QueryRetrievalResult(
                    query.text(),
                    List.copyOf(query.subtopicIndexes()),
                    hits.get(index),
                    search.result().diagnostics(),
                    search.elapsedMillis()));
        }
        Status status = evidence.isEmpty()
                ? (failed ? Status.FAILED : Status.EMPTY_RESULT)
                : (failed ? Status.PARTIAL : Status.SUCCESS);
        return new ExplorationResult(
                List.copyOf(evidence.values()), queryResults, snapshotHash, elapsed(started), status);
    }

    private static long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    public static final class ExplorationException extends RuntimeException {
        public ExplorationException(String code) {
            super(code);
        }
    }
}
