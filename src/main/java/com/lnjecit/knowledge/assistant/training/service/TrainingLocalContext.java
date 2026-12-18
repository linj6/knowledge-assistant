package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.AiCallControl;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingLocalContext {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TrainingLocalContext.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingCheckpoint checkpoint;
    private final PublishedVersionSnapshotService snapshots;
    private final RetrievalService retrieval;
    private final RetrievalStrategy strategy;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public TrainingLocalContext(
            TrainingCheckpoint checkpoint,
            PublishedVersionSnapshotService snapshots,
            RetrievalService retrieval,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            @Value("${assistant.training.retrieval.strategy:HYBRID_RRF}") RetrievalStrategy strategy) {
        this.checkpoint = checkpoint;
        this.snapshots = snapshots;
        this.retrieval = retrieval;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setTimeout(30);
        this.strategy = TrainingBudget.requireTrainingStrategy(strategy);
    }

    record Evidence(
            String id, long knowledgeBaseId, long documentId, long indexVersionId, long chunkId, String content) {}

    record Context(PublishedVersionSnapshot snapshot, List<Evidence> evidence, String input) {}

    private record PromptEvidence(String id, String content) {}

    private record Search(RetrievalResult result, RuntimeException failure) {}

    Context planning(
            TrainingWorker.ExecutionContext context,
            TrainingTask task,
            String system,
            String input,
            TrainingModelGateway model,
            TrainingBudget.Node node,
            String adjustment,
            java.util.function.Consumer<TrainingTask> basisCheck) {
        return collect(
                context,
                task,
                system,
                input,
                model,
                node,
                query(task.topic(), adjustment, task.trainingGoal(), task.supplementalRequirements()),
                task.topic(),
                basisCheck);
    }

    Context questioning(
            TrainingWorker.ExecutionContext context,
            TrainingTask task,
            String system,
            String input,
            TrainingModelGateway model,
            String point,
            String objective,
            java.util.function.Consumer<TrainingTask> basisCheck) {
        return collect(
                context,
                task,
                system,
                input,
                model,
                TrainingBudget.Node.QUESTIONING,
                query(task.topic(), point, objective, task.trainingGoal()),
                query(task.topic(), point),
                basisCheck);
    }

    boolean permitsQuestioning(TrainingBudget budget, TrainingBudget chain, long minimumTokens) {
        return budget.permitsQuestioning(true, minimumTokens)
                && ((chain == null ? strategy : chain.effectiveRetrievalStrategy(strategy))
                                != RetrievalStrategy.HYBRID_RERANK
                        || budget.remaining(TrainingBudget.Resource.RERANK) > 0);
    }

    private Context collect(
            TrainingWorker.ExecutionContext context,
            TrainingTask task,
            String system,
            String input,
            TrainingModelGateway model,
            TrainingBudget.Node node,
            String primary,
            String fallback,
            java.util.function.Consumer<TrainingTask> basisCheck) {
        if (!model.fits(node, system, input)) {
            throw rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        }
        context.updateLocalDependency(TrainingLocalDependency.RemainingWork.CONSUMES_LOCAL_CONTENT);
        TrainingExecution row = context.generation();
        PublishedVersionSnapshot snapshot = transaction.execute(status -> {
            basisCheck.accept(requireLocal(row));
            return snapshots.read(task.knowledgeBaseId());
        });
        Runnable verifyBasis = () -> verify(row, snapshot, List.of(), basisCheck);
        RetrievalResult found = search(context, snapshot, primary, false, node, verifyBasis);
        verify(row, snapshot, List.of());
        if (found.chunks().isEmpty()
                && !primary.equals(fallback)
                && !snapshot.documents().isEmpty()) {
            // 首轮召回为空时，仅尝试一次缩短后的查询。
            found = search(context, snapshot, fallback, true, node, verifyBasis);
            verify(row, snapshot, List.of());
        }
        List<Evidence> evidence = new ArrayList<>();
        ObjectNode user = (ObjectNode) JSON.readTree(input);
        String payload = input;
        boolean nonemptySource = false;
        for (RankedChunk chunk : found.chunks()) {
            if (evidence.size() == 8) break;
            String content = limit(chunk.content().strip(), 1200);
            if (content.isBlank()) continue;
            nonemptySource = true;
            Evidence item = new Evidence(
                    "E" + (evidence.size() + 1),
                    chunk.knowledgeBaseId(),
                    chunk.documentId(),
                    chunk.indexVersionId(),
                    chunk.chunkId(),
                    content);
            List<Evidence> candidate = new ArrayList<>(evidence);
            candidate.add(item);
            // 供应商只接收短引用和裁剪后的正文，持久化来源标识由 Java 保管。
            user.set(
                    "evidence",
                    JSON.valueToTree(candidate.stream()
                            .map(slice -> new PromptEvidence(slice.id(), slice.content()))
                            .toList()));
            String proposed = user.toString();
            if (model.fits(node, system, proposed)) {
                evidence.add(item);
                payload = proposed;
            }
        }
        if (evidence.isEmpty())
            throw rejected(
                    nonemptySource
                            ? TrainingAdmission.Rejection.BUDGET_EXCEEDED
                            : TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
        Context result = new Context(snapshot, List.copyOf(evidence), payload);
        verify(row, snapshot, result.evidence());
        return result;
    }

    private RetrievalResult search(
            TrainingWorker.ExecutionContext context,
            PublishedVersionSnapshot snapshot,
            String query,
            boolean supplement,
            TrainingBudget.Node node,
            Runnable verifyBasis) {
        TrainingBudget chain = TrainingBudget.readExecution(context.generation().budget());
        if (!chain.data.has("retrievalStrategy")) throw rejected(TrainingAdmission.Rejection.INELIGIBLE);
        RetrievalStrategy effective = chain.effectiveRetrievalStrategy(strategy);
        TrainingBudget.Call request = new TrainingBudget.Call(
                TrainingBudget.Resource.RETRIEVAL,
                node,
                supplement ? TrainingBudget.Attempt.SUPPLEMENT : TrainingBudget.Attempt.NORMAL,
                supplement ? 1 : 0,
                0,
                0);
        Search search;
        try {
            search = context.call(request, timeout -> {
                        TrainingRetrievalControl control = new TrainingRetrievalControl(
                                timeout, context, transaction, jdbc, supplement ? 100 : 0, node, verifyBasis);
                        Search result;
                        try {
                            result = new Search(
                                    AiCallControl.Scope.run(control, () -> {
                                        control.remaining();
                                        RetrievalResult value = retrieval
                                                .searchWithSnapshot(
                                                        snapshot.knowledgeBaseId(),
                                                        query,
                                                        List.of(effective),
                                                        RetrievalParameters.defaults(),
                                                        snapshot)
                                                .getFirst();
                                        control.remaining();
                                        return value;
                                    }),
                                    null);
                        } catch (RuntimeException failure) {
                            result = new Search(null, failure);
                        }
                        return new TrainingBudgetedCall.Result<>(
                                result,
                                TrainingBudget.Outcome.KNOWN,
                                new TrainingCallBudget.Usage(
                                        0, 0, new TrainingCallBudget.Fee(TrainingCallBudget.FeeKind.UNKNOWN, null)));
                    })
                    .orElseThrow(CancellationException::new);
        } catch (TrainingBudget.Exhausted exhausted) {
            throw rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        }
        if (search.failure() instanceof CancellationException cancelled) throw cancelled;
        if (search.failure() instanceof AiCallControl.Stopped stopped) {
            throw rejected(
                    switch (stopped.getMessage()) {
                        case "BUDGET_EXCEEDED" -> TrainingAdmission.Rejection.BUDGET_EXCEEDED;
                        case "LOCAL_SOURCE_UNAVAILABLE" -> TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE;
                        default -> TrainingAdmission.Rejection.LOCAL_RETRIEVAL_TIMEOUT;
                    });
        }
        // 先区分失权和检索失败，通道故障不能触发补查或降级。
        verify(context.generation(), snapshot, List.of());
        if (search.failure() != null || search.result().diagnostics().status() == RetrievalStatus.FAILED) {
            if (search.failure() != null) {
                com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog.error(
                        LOG, "TRAINING_RETRIEVAL", search.failure());
            } else {
                LOG.warn(
                        "Training retrieval failed, executionId={}, classification={}",
                        context.generation().id(),
                        search.result().diagnostics().error());
            }
            throw rejected(TrainingAdmission.Rejection.LOCAL_RETRIEVAL_FAILED);
        }
        return search.result();
    }

    void verify(TrainingExecution row, PublishedVersionSnapshot snapshot, List<Evidence> evidence) {
        verify(row, snapshot, evidence, task -> {});
    }

    void verify(
            TrainingExecution row,
            PublishedVersionSnapshot snapshot,
            List<Evidence> evidence,
            java.util.function.Consumer<TrainingTask> additionalChecks) {
        transaction.executeWithoutResult(status -> {
            TrainingTask task = requireLocal(row);
            verifyEvidence(snapshot, evidence);
            additionalChecks.accept(task);
        });
    }

    List<Evidence> verifyPlanSource(TrainingTask task, TrainingExecution source, boolean lock) {
        JsonNode audit = JSON.readTree(source.result()).path("planningEvidence");
        PublishedVersionSnapshot snapshot = snapshots.read(task.knowledgeBaseId());
        if (audit.path("schemaVersion").asInt(-1) != 1
                || !audit.path("snapshotHash").isTextual()
                || !audit.path("actualEvidence").isArray()
                || audit.path("actualEvidence").isEmpty()) {
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
        List<Evidence> evidence = new ArrayList<>();
        for (JsonNode item : audit.path("actualEvidence")) evidence.add(JSON.treeToValue(item, Evidence.class));
        JsonNode inherited = audit.get("derivedDependencies");
        if (inherited != null) {
            if (!inherited.isArray()) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            for (JsonNode item : inherited) evidence.add(JSON.treeToValue(item, Evidence.class));
        }
        List<Evidence> dependencies = distinctDependencies(evidence);
        verifyEvidence(snapshot, dependencies, lock);
        return dependencies;
    }

    // 短引用仅在单次调用内有意义；历史依赖按实际发布片段去重。
    static List<Evidence> distinctDependencies(List<Evidence> evidence) {
        return evidence.stream()
                .map(item -> new Evidence(
                        "",
                        item.knowledgeBaseId(),
                        item.documentId(),
                        item.indexVersionId(),
                        item.chunkId(),
                        item.content()))
                .distinct()
                .toList();
    }

    List<Evidence> verifyQuestionSource(TrainingTask task, String stored) {
        if (stored == null) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        JsonNode audit = JSON.readTree(stored);
        if (audit.path("schemaVersion").asInt(-1) != 1
                || !audit.path("snapshotHash").isTextual()
                || !audit.path("actualEvidence").isArray()
                || audit.path("actualEvidence").isEmpty())
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        List<Evidence> evidence = new ArrayList<>();
        for (JsonNode item : audit.path("actualEvidence")) evidence.add(JSON.treeToValue(item, Evidence.class));
        List<Evidence> dependencies = new ArrayList<>(evidence);
        JsonNode inherited = audit.get("derivedDependencies");
        if (inherited != null) {
            if (!inherited.isArray()) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            for (JsonNode item : inherited) dependencies.add(JSON.treeToValue(item, Evidence.class));
        }
        verifyEvidence(snapshots.read(task.knowledgeBaseId()), distinctDependencies(dependencies));
        return List.copyOf(evidence);
    }

    void verifyEvidence(PublishedVersionSnapshot snapshot, List<Evidence> evidence) {
        verifyEvidence(snapshot, evidence, true);
    }

    private void verifyEvidence(PublishedVersionSnapshot snapshot, List<Evidence> evidence, boolean lock) {
        // 锁住被注入的发布文档及片段，直至本次资格检查或成果提交完成。
        for (Evidence item : evidence.stream()
                .sorted(java.util.Comparator.comparingLong(Evidence::documentId).thenComparingLong(Evidence::chunkId))
                .toList()) {
            List<String> bodies = jdbc.queryForList(
                    """
                    SELECT c.content FROM document_chunk c
                    JOIN document d ON d.id=c.document_id
                    JOIN document_index_version v ON v.id=c.index_version_id AND v.document_id=d.id
                    WHERE c.id=? AND c.document_id=? AND d.knowledge_base_id=?
                      AND c.knowledge_base_id=d.knowledge_base_id AND c.index_version_id=? AND d.active_version_id=v.id AND d.deleted_at IS NULL
                      AND v.status='PUBLISHED'
                    """
                            + (lock ? " FOR SHARE OF d,v,c" : ""),
                    String.class,
                    item.chunkId(),
                    item.documentId(),
                    item.knowledgeBaseId(),
                    item.indexVersionId());
            if (item.knowledgeBaseId() != snapshot.knowledgeBaseId()
                    || bodies.size() != 1
                    || !item.content().equals(limit(bodies.getFirst().strip(), 1200))) {
                throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            }
        }
        try {
            snapshots.requireCurrent(snapshot);
        } catch (PublishedVersionSnapshotService.SnapshotChangedException failure) {
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
    }

    private TrainingTask requireLocal(TrainingExecution row) {
        TrainingCheckpoint.Locked locked =
                checkpoint.lock(row).orElseThrow(() -> rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE));
        if (!locked.localSourceAvailable()
                || !"LOCAL".equals(locked.task().sourceMode())
                || TrainingLocalAccess.explicitlyIndependent(locked.execution().result())) {
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
        return locked.task();
    }

    private static TrainingAdmission.Rejected rejected(TrainingAdmission.Rejection reason) {
        return new TrainingAdmission.Rejected(reason);
    }

    private static String query(String... terms) {
        return limit(
                String.join(
                        " ",
                        java.util.Arrays.stream(terms)
                                .filter(Objects::nonNull)
                                .map(value -> value.replaceAll("(?U)\\s+", " ").strip())
                                .filter(value -> !value.isEmpty())
                                .toList()),
                1000);
    }

    private static String limit(String value, int size) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(size, value.codePointCount(0, value.length()))));
    }
}
