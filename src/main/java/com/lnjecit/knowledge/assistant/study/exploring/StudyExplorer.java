package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog.TaskContext;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.SnapshotInvalidException;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyQuery;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.DynamicSummary;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.Status;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult.Hit;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class StudyExplorer {
    private static final int MAX_PARALLEL = 3;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();

    private final KnowledgeBaseService knowledgeBases;
    private final RetrievalService retrieval;
    private final RetrievalStrategy strategy;

    private final PublishedVersionSnapshotService snapshots;
    private final StudyDynamicExploration dynamicExploration;

    public StudyExplorer(KnowledgeBaseService knowledgeBases, RetrievalService retrieval, RetrievalStrategy strategy) {
        this(knowledgeBases, retrieval, strategy, null, null);
    }

    @Autowired
    public StudyExplorer(
            KnowledgeBaseService knowledgeBases,
            RetrievalService retrieval,
            @Value("${assistant.retrieval.default-strategy:HYBRID_RRF}") RetrievalStrategy strategy,
            PublishedVersionSnapshotService snapshots,
            StudyDynamicExploration dynamicExploration) {
        this.snapshots = snapshots;
        this.dynamicExploration = dynamicExploration;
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

        return retrieve(knowledgeBaseId, queries, started, null);
    }

    public ExplorationResult exploreDynamic(StudyRequest request, StudyPlan plan, StudyChatBudget budget) {
        return exploreDynamicSources(request, plan, budget, null);
    }

    public void requireDynamic(StudyRequest request, StudyChatBudget budget) {
        StudyRequest.validate(request);
        if (request.explorationMode() != StudyExplorationMode.DYNAMIC || budget.exploringTotalLimit() == 0)
            throw new IllegalArgumentException("EXPLORATION_BUDGET_MODE_MISMATCH");
        if (request.sourceMode() != StudySourceMode.LOCAL) {
            if (dynamicExploration == null) throw new ExplorationException("STUDY_WEB_UNAVAILABLE");
            dynamicExploration.requireWebTools();
        }
    }

    public ExplorationResult exploreDynamicSources(
            StudyRequest request, StudyPlan plan, StudyChatBudget budget, StudyWebState web) {
        requireDynamic(request, budget);
        long started = System.nanoTime();
        ModelCallCancellation.checkpoint();
        checkInterrupted();
        StudySourceMode source = request.sourceMode();
        if (source == StudySourceMode.HYBRID && (web == null || web.source() != source)) {
            throw new ExplorationException("STUDY_WEB_AUTHORIZATION_MISSING");
        }
        if (source == StudySourceMode.WEB) {
            if (plan == null) throw new IllegalArgumentException("INVALID_EXPLORATION_INPUT");
            ExplorationContext context =
                    ExplorationContext.webOnly(request.ownerUserId(), web == null ? new StudyWebState() : web);
            ExplorationResult initial = new ExplorationResult(List.of(), List.of(), null, 0, Status.EMPTY_RESULT);
            return dynamicExploration.run(request, plan, initial, context, budget, started);
        }
        Long knowledgeBaseId = request.knowledgeBaseId();
        if (request.ownerUserId() <= 0 || knowledgeBaseId == null || knowledgeBaseId <= 0 || plan == null) {
            throw new IllegalArgumentException("INVALID_EXPLORATION_INPUT");
        }
        knowledgeBases.requireOwned(knowledgeBaseId, request.ownerUserId());
        PublishedVersionSnapshot snapshot = snapshots.read(knowledgeBaseId);
        ExplorationContext context = source == StudySourceMode.HYBRID
                ? new ExplorationContext(request.ownerUserId(), knowledgeBaseId, snapshot, web)
                : new ExplorationContext(request.ownerUserId(), knowledgeBaseId, snapshot);
        ExplorationResult initial = snapshot.documents().isEmpty()
                ? new ExplorationResult(
                        List.of(), List.of(), snapshot.snapshotHash(), elapsed(started), Status.EMPTY_RESULT)
                : retrieve(knowledgeBaseId, queries(plan), started, context);
        // 正文交给探索模型前，以及探索结束交给大纲节点前，复核同一任务快照。
        requireCurrent(context);
        if (source == StudySourceMode.LOCAL && (snapshot.documents().isEmpty() || initial.status() == Status.FAILED)) {
            Stop stop = snapshot.documents().isEmpty() ? Stop.EMPTY_SNAPSHOT : Stop.INITIAL_RETRIEVAL_FAILED;
            return new ExplorationResult(
                    initial.evidence(),
                    initial.queries(),
                    snapshot.snapshotHash(),
                    elapsed(started),
                    initial.status(),
                    new DynamicSummary(
                            stop,
                            0,
                            0,
                            0,
                            0,
                            null,
                            List.of(),
                            List.of(),
                            List.of(),
                            0,
                            initial.evidence().stream().map(Evidence::id).toList(),
                            List.of(),
                            List.of(),
                            null));
        }
        ExplorationResult result = dynamicExploration.run(request, plan, initial, context, budget, started);
        try {
            requireCurrent(context);
        } catch (RuntimeException failure) {
            // 快照复核失败时，仅将已发生的探索诊断交给 Trace。
            budget.recordFailedExploration(new ExplorationResult(
                    List.of(),
                    result.queries(),
                    result.snapshotHash(),
                    result.elapsedMillis(),
                    Status.FAILED,
                    result.dynamic()));
            throw failure;
        }
        return result;
    }

    private void requireCurrent(ExplorationContext context) {
        ModelCallCancellation.checkpoint();
        checkInterrupted();
        knowledgeBases.requireOwned(context.knowledgeBaseId(), context.ownerUserId());
        try {
            snapshots.requireCurrent(context.snapshot());
        } catch (SnapshotInvalidException | PublishedVersionSnapshotService.SnapshotChangedException failure) {
            throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
        }
        ModelCallCancellation.checkpoint();
        checkInterrupted();
    }

    private ExplorationResult retrieve(
            Long knowledgeBaseId, List<Query> queries, long started, ExplorationContext context) {
        PublishedVersionSnapshot snapshot = context == null ? null : context.snapshot();
        List<SearchResult> results = new ArrayList<>();
        // 每个任务独立检索，调用线程按提交顺序读取结果。
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_PARALLEL, queries.size()))) {
            List<Future<SearchResult>> futures = new ArrayList<>();
            TaskContext logContext = TaskContext.capture();
            for (Query query : queries) {
                futures.add(
                        executor.submit(() -> logContext.run(() -> search(knowledgeBaseId, query.text(), snapshot))));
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
                if (failure.getCause() instanceof ExplorationException fatal) throw fatal;
                if (failure.getCause() instanceof BusinessException business) throw business;
                if (failure.getCause() instanceof Error error) throw error;
                throw new ExplorationException("EXPLORATION_EXECUTION_FAILED");
            }
        }
        checkInterrupted();
        return aggregate(
                queries,
                results,
                started,
                context == null ? new StudyEvidenceCollector(knowledgeBaseId) : context.collector(),
                snapshot == null ? null : snapshot.snapshotHash());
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

    private SearchResult search(Long knowledgeBaseId, String query, PublishedVersionSnapshot snapshot) {
        long started = System.nanoTime();
        RetrievalResult result;
        try {
            result = (snapshot == null
                            ? retrieval.search(knowledgeBaseId, query, List.of(strategy), PARAMETERS)
                            : retrieval.searchWithSnapshot(
                                    knowledgeBaseId, query, List.of(strategy), PARAMETERS, snapshot))
                    .getFirst();
        } catch (SnapshotInvalidException | PublishedVersionSnapshotService.SnapshotChangedException failure) {
            if (snapshot == null) return failedSearch(started);
            throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
        } catch (CancellationException failure) {
            if (snapshot == null) return failedSearch(started);
            throw failure;
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            if (snapshot != null) {
                if (failure instanceof ExplorationException fatal) throw fatal;
                ModelFailures.restoreInterrupt(failure);
                checkInterrupted();
            }
            return failedSearch(started);
        }
        return new SearchResult(result, elapsed(started));
    }

    private SearchResult failedSearch(long started) {
        RetrievalResult result = new RetrievalResult(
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
        return new SearchResult(result, elapsed(started));
    }

    private static ExplorationResult aggregate(
            List<Query> queries,
            List<SearchResult> results,
            long started,
            StudyEvidenceCollector collector,
            String snapshotHash) {
        boolean sharedSnapshot = snapshotHash != null;
        boolean failed = false;
        List<List<RankedChunk>> ranked = new ArrayList<>();
        List<List<Hit>> hits = new ArrayList<>();
        int depth = 0;
        // 有快照的失败查询也参与比较，避免忽略检索期间的发布变更。
        for (SearchResult search : results) {
            RetrievalResult result = search.result();
            if (sharedSnapshot && result.diagnostics().error() == RetrievalDiagnostics.Failure.SNAPSHOT_INVALID) {
                throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
            }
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

        // 每轮从各查询取一条候选，首次出现时分配编号。重复命中仍保留本查询的排名。
        for (int rankIndex = 0; rankIndex < depth; rankIndex++) {
            for (int queryIndex = 0; queryIndex < queries.size(); queryIndex++) {
                List<RankedChunk> chunks = ranked.get(queryIndex);
                if (rankIndex >= chunks.size()) continue;
                RankedChunk chunk = chunks.get(rankIndex);
                String id = collector.add(chunk);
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
        List<Evidence> evidence = collector.evidence();
        Status status = evidence.isEmpty()
                ? (failed ? Status.FAILED : Status.EMPTY_RESULT)
                : (failed ? Status.PARTIAL : Status.SUCCESS);
        return new ExplorationResult(evidence, queryResults, snapshotHash, elapsed(started), status);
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
