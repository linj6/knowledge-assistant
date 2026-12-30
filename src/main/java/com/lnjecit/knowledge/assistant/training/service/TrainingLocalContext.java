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
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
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
            String id,
            long knowledgeBaseId,
            long documentId,
            long indexVersionId,
            long chunkId,
            String content,
            String headingPath,
            Integer sourceStart,
            Integer sourceEnd) {
        Evidence(String id, long kb, long document, long version, long chunk, String content) {
            this(id, kb, document, version, chunk, content, null, null, null);
        }

        Evidence withId(String shortId) {
            return new Evidence(
                    shortId,
                    knowledgeBaseId,
                    documentId,
                    indexVersionId,
                    chunkId,
                    content,
                    headingPath,
                    sourceStart,
                    sourceEnd);
        }

        static Evidence from(RankedChunk chunk, String body) {
            return new Evidence(
                    "",
                    chunk.knowledgeBaseId(),
                    chunk.documentId(),
                    chunk.indexVersionId(),
                    chunk.chunkId(),
                    body,
                    chunk.headingPath(),
                    chunk.sourceStart(),
                    chunk.sourceEnd());
        }
    }

    record Matched(long knowledgeBaseId, long documentId, long indexVersionId, long chunkId) {}

    record Context(PublishedVersionSnapshot snapshot, List<Evidence> evidence, String input, List<Matched> matched) {
        Context(PublishedVersionSnapshot snapshot, List<Evidence> evidence, String input) {
            this(snapshot, evidence, input, List.of());
        }
    }

    PublishedVersionSnapshot snapshot(TrainingExecution row) {
        return transaction.execute(status -> snapshots.read(requireLocal(row).knowledgeBaseId()));
    }

    // 动态节点优先使用当前点已验证的片段，补查共享原链资源账本。
    Context dynamic(
            TrainingWorker.ExecutionContext context,
            TrainingTask task,
            String system,
            String input,
            TrainingModelGateway model,
            TrainingBudget.Node node,
            List<Evidence> reuse,
            List<Evidence> dependencies,
            String scope,
            boolean supplement,
            java.util.function.Consumer<TrainingTask> basisCheck) {
        if (!model.fits(node, system, input)) throw rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        TrainingExecution row = context.generation();
        PublishedVersionSnapshot snapshot = transaction.execute(status -> {
            TrainingTask current = requireLocal(row);
            basisCheck.accept(current);
            PublishedVersionSnapshot value = snapshots.read(task.knowledgeBaseId());
            verifyEvidence(value, dependencies);
            return value;
        });
        List<Evidence> matched = new ArrayList<>(reuse);
        List<Matched> retrievalMatches = new ArrayList<>();
        if (matched.isEmpty() || supplement) {
            String primary = query(task.topic(), scope);
            String fallback = query(task.topic(), limit(scope, 200));
            RetrievalResult found = search(
                    context,
                    snapshot,
                    primary,
                    supplement,
                    node,
                    () -> verify(row, snapshot, dependencies, basisCheck));
            if (!supplement && found.chunks().isEmpty() && !snapshot.documents().isEmpty() && !primary.equals(fallback))
                found = search(
                        context, snapshot, fallback, true, node, () -> verify(row, snapshot, dependencies, basisCheck));
            if (supplement && found.chunks().isEmpty())
                throw rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
            for (RankedChunk chunk : found.chunks()) {
                retrievalMatches.add(new Matched(
                        chunk.knowledgeBaseId(), chunk.documentId(), chunk.indexVersionId(), chunk.chunkId()));
                String body = limit(chunk.content().strip(), 1200);
                if (!body.isBlank()) matched.add(Evidence.from(chunk, body));
            }
        }
        ObjectNode payload = (ObjectNode) JSON.readTree(input);
        List<Evidence> injected = fitEvidence(
                payload, selectEvidence(matched, reuse, supplement), reuse, supplement, model, node, system);
        verify(row, snapshot, injected, basisCheck);
        return new Context(
                snapshot,
                List.copyOf(injected),
                payload.toString(),
                retrievalMatches.stream().distinct().toList());
    }

    // 仅复用同一稳定点且目标仍匹配的已交付片段。版本变化后先核对原始语义和现行发布资格。
    List<Evidence> relatedEvidence(
            TrainingExecution generation,
            TrainingTask task,
            TrainingKnowledgePoint point,
            List<TrainingTurn> history,
            TrainingPlanService plans) {
        return transaction.execute(status -> {
            requireLocal(generation);
            for (TrainingTurn turn : history.stream()
                    .filter(row -> point.pointKey().equals(row.pointKey()) && "LOCAL".equals(row.actualSourceMode()))
                    .sorted(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence)
                            .reversed())
                    .limit(5)
                    .toList()) {
                if (!plans.sameScope(task, turn, point)) continue;
                try {
                    plans.requirePlanSource(task, turn.planVersion(), true);
                    List<Evidence> evidence = reusableQuestion(task, turn);
                    if (!evidence.isEmpty()) return evidence;
                } catch (TrainingAdmission.Rejected unavailable) {
                    if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
                }
            }
            return List.of();
        });
    }

    List<Evidence> reusableQuestion(TrainingTask task, TrainingTurn turn) {
        try {
            return verifyQuestionSource(task, turn.evidence());
        } catch (TrainingAdmission.Rejected unavailable) {
            if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
            return List.of();
        }
    }

    List<Evidence> questionDependencies(TrainingTask task, TrainingTurn turn) {
        List<Evidence> result = new ArrayList<>(verifyQuestionSource(task, turn.evidence()));
        for (JsonNode item : JSON.readTree(turn.evidence()).path("derivedDependencies"))
            result.add(JSON.treeToValue(item, Evidence.class));
        return distinctDependencies(result);
    }

    List<Evidence> revisionEvidence(TrainingTask task, JsonNode revision) {
        JsonNode audit = revision.path("evidenceAudit");
        if (!audit.isObject()) return List.of();
        if ("GENERAL".equals(revision.path("actualSourceMode").asText())
                && audit.path("actualEvidence").isArray()
                && audit.path("actualEvidence").isEmpty()) return List.of();
        return verifyQuestionSource(task, audit.toString());
    }

    List<Evidence> revisionDependencies(TrainingTask task, JsonNode revision) {
        return revisionDependencies(task, revision, true);
    }

    List<Evidence> historicalRevisionDependencies(TrainingTask task, JsonNode revision) {
        return revisionDependencies(task, revision, false);
    }

    private List<Evidence> revisionDependencies(TrainingTask task, JsonNode revision, boolean current) {
        JsonNode raw = revision.path("sourceDependencies");
        if (!raw.isArray()) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        List<Evidence> result = new ArrayList<>();
        for (JsonNode item : raw) result.add(JSON.treeToValue(item, Evidence.class));
        verifyEvidence(snapshots.read(task.knowledgeBaseId()), result, true, current);
        return result;
    }

    static JsonNode effectiveRevision(TrainingTurn turn) {
        if (turn.assessment() == null) return JSON.createObjectNode();
        JsonNode assessment = JSON.readTree(turn.assessment());
        JsonNode effective = TrainingAssessmentOutcome.effective(assessment);
        if (effective != null) return effective;
        if (assessment.path("revisions").size() == 1
                && !assessment.hasNonNull("effectiveRevisionId")
                && !assessment.path("revisions").get(0).path("valid").isBoolean())
            return assessment.path("revisions").get(0);
        throw rejected(TrainingAdmission.Rejection.INELIGIBLE);
    }

    static ObjectNode audit(Context sources, List<Evidence> inherited, List<String> cited) {
        ObjectNode audit = JSON.createObjectNode().put("schemaVersion", 1);
        audit.set("actualEvidence", JSON.valueToTree(sources.evidence()));
        audit.set("matchedEvidence", JSON.valueToTree(sources.matched()));
        audit.put("snapshotHash", sources.snapshot().snapshotHash());
        audit.set("derivedDependencies", JSON.valueToTree(distinctDependencies(inherited)));
        audit.set("citedEvidenceIds", JSON.valueToTree(cited));
        return audit;
    }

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
            Evidence item = Evidence.from(chunk, content).withId("E" + (evidence.size() + 1));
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
        Context result = new Context(
                snapshot,
                List.copyOf(evidence),
                payload,
                found.chunks().stream()
                        .map(chunk -> new Matched(
                                chunk.knowledgeBaseId(), chunk.documentId(), chunk.indexVersionId(), chunk.chunkId()))
                        .distinct()
                        .toList());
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
                                timeout, context, transaction, jdbc, supplement ? 100 : 0, node, () -> {
                                    context.verifyContext();
                                    verifyBasis.run();
                                });
                        Search result;
                        try {
                            result = new Search(
                                    AiCallControl.Scope.run(control, () -> {
                                        control.remaining();
                                        context.verifyContext();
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
        if (search.failure() != null
                || search.result() == null
                || search.result().diagnostics().status() == RetrievalStatus.FAILED) {
            if (search.failure() != null) {
                com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog.error(
                        LOG, "TRAINING_RETRIEVAL", search.failure());
            } else if (search.result() != null) {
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
        return verifyPlanSource(task, source, lock, true);
    }

    List<Evidence> verifyPlanSource(TrainingTask task, TrainingExecution source, boolean lock, boolean current) {
        JsonNode audit = JSON.readTree(source.result()).path("planningEvidence");
        PublishedVersionSnapshot snapshot = snapshots.read(task.knowledgeBaseId());
        if (audit == null
                || audit.path("schemaVersion").asInt(-1) != 1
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
        verifyEvidence(snapshot, dependencies, lock, current);
        return dependencies;
    }

    // 短引用仅在单次调用内有意义；按真实发布片段身份去重，同一身份正文冲突时拒绝。
    static List<Evidence> distinctDependencies(List<Evidence> evidence) {
        java.util.Map<Matched, Evidence> unique = new java.util.LinkedHashMap<>();
        for (Evidence item : evidence) {
            Evidence normalized = item.withId("");
            Evidence previous = unique.putIfAbsent(identity(item), normalized);
            if (previous != null && !Objects.equals(previous.content(), item.content()))
                throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
        return List.copyOf(unique.values());
    }

    private static Matched identity(Evidence item) {
        return new Matched(item.knowledgeBaseId(), item.documentId(), item.indexVersionId(), item.chunkId());
    }

    static List<Evidence> fitEvidence(
            ObjectNode payload,
            List<Evidence> selected,
            List<Evidence> reuse,
            boolean supplement,
            TrainingModelGateway model,
            TrainingBudget.Node node,
            String system) {
        if (selected.isEmpty()) throw rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
        java.util.Set<Matched> prior =
                reuse.stream().map(TrainingLocalContext::identity).collect(java.util.stream.Collectors.toSet());
        List<Evidence> injected = new ArrayList<>();
        for (Evidence item : selected) {
            injected.add(item);
            if (!fitsEvidence(payload, injected, model, node, system)) injected.removeLast();
        }
        // 保留原排序。旧片占满预算时，从末尾逐片让出空间，直到新片能完整注入。
        if (supplement && injected.stream().allMatch(item -> prior.contains(identity(item)))) {
            List<Evidence> fresh = selected.stream()
                    .filter(item -> !prior.contains(identity(item)))
                    .toList();
            while (true) {
                for (Evidence item : fresh) {
                    injected.add(item);
                    if (fitsEvidence(payload, injected, model, node, system)) return List.copyOf(injected);
                    injected.removeLast();
                }
                if (injected.isEmpty()) throw rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
                injected.removeLast();
            }
        }
        if (injected.isEmpty()) throw rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        fitsEvidence(payload, injected, model, node, system);
        return List.copyOf(injected);
    }

    private static boolean fitsEvidence(
            ObjectNode payload,
            List<Evidence> injected,
            TrainingModelGateway model,
            TrainingBudget.Node node,
            String system) {
        var evidence = payload.putArray("evidence");
        for (int index = 0; index < injected.size(); index++) {
            Evidence item = injected.get(index).withId("E" + (index + 1));
            injected.set(index, item);
            evidence.addObject().put("id", item.id()).put("content", item.content());
        }
        return model.fits(node, system, payload.toString());
    }

    static List<Evidence> selectEvidence(List<Evidence> matched, List<Evidence> reuse, boolean supplement) {
        List<Evidence> ordered = distinctDependencies(matched);
        List<Evidence> selected = new ArrayList<>(ordered.stream().limit(8).toList());
        if (supplement) {
            java.util.Set<Matched> prior =
                    reuse.stream().map(TrainingLocalContext::identity).collect(java.util.stream.Collectors.toSet());
            // 前八片已有新增证据则保留原顺序，只有完全被旧证据占满时才替换最后一片。
            if (selected.stream().allMatch(item -> prior.contains(identity(item)))) {
                Evidence fresh = ordered.stream()
                        .filter(item -> !prior.contains(identity(item)))
                        .findFirst()
                        .orElseThrow(() -> rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE));
                if (selected.size() == 8) selected.set(7, fresh);
                else selected.add(fresh);
            }
        }
        return List.copyOf(selected);
    }

    // FREE_TEXT 后继实际承接本链已提交的意图裁决。依赖参与来源保护，不进入 Evidence 引用集合。
    List<Evidence> intentDependencies(TrainingTask task, TrainingExecution execution) {
        if (!"FREE_TEXT".equals(execution.action())
                && !(java.util.Set.of("RESUME_ASSESSMENT", "RESUME_CONTINUATION")
                                .contains(execution.action())
                        && execution.result() != null
                        && JSON.readTree(execution.result()).has("intentRecognition"))) return List.of();
        if (execution.result() == null) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        JsonNode intent = JSON.readTree(execution.result()).path("intentRecognition");
        if (intent.path("schemaVersion").asInt(-1) != 1
                || !java.util.Set.of("ANSWER_ACCEPTED", "RECOGNIZED")
                        .contains(intent.path("status").asText()))
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        return revisionDependencies(task, intent);
    }

    List<Evidence> verifyQuestionSource(TrainingTask task, String stored) {
        return verifyQuestionSource(task, stored, true);
    }

    List<Evidence> verifyQuestionHistory(TrainingTask task, String stored) {
        return verifyQuestionSource(task, stored, false);
    }

    private List<Evidence> verifyQuestionSource(TrainingTask task, String stored, boolean current) {
        if (stored == null || stored.isBlank()) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        JsonNode audit;
        try {
            audit = JSON.readTree(stored);
        } catch (tools.jackson.core.JacksonException malformed) {
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
        if (audit == null
                || audit.path("schemaVersion").asInt(-1) != 1
                || !audit.path("snapshotHash").isTextual()
                || !audit.path("actualEvidence").isArray()
                || audit.path("actualEvidence").isEmpty()
                || audit.path("actualEvidence").size() > 8)
            throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        List<Evidence> evidence = new ArrayList<>();
        for (JsonNode item : audit.path("actualEvidence")) evidence.add(JSON.treeToValue(item, Evidence.class));
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Evidence item : evidence)
            if (item.id() == null || item.id().isBlank() || !ids.add(item.id()))
                throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        List<Evidence> dependencies = new ArrayList<>(evidence);
        JsonNode inherited = audit.get("derivedDependencies");
        if (inherited != null) {
            if (!inherited.isArray()) throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            for (JsonNode item : inherited) dependencies.add(JSON.treeToValue(item, Evidence.class));
        }
        verifyEvidence(snapshots.read(task.knowledgeBaseId()), distinctDependencies(dependencies), true, current);
        return List.copyOf(evidence);
    }

    void verifyEvidence(PublishedVersionSnapshot snapshot, List<Evidence> evidence) {
        verifyEvidence(snapshot, evidence, true);
    }

    private void verifyEvidence(PublishedVersionSnapshot snapshot, List<Evidence> evidence, boolean lock) {
        verifyEvidence(snapshot, evidence, lock, true);
    }

    private void verifyEvidence(
            PublishedVersionSnapshot snapshot, List<Evidence> evidence, boolean lock, boolean current) {
        // 锁住被注入的发布文档及片段，直至本次资格检查或成果提交完成。
        for (Evidence item : evidence.stream()
                .sorted(java.util.Comparator.comparingLong(Evidence::documentId).thenComparingLong(Evidence::chunkId))
                .toList()) {
            List<Evidence> bodies = jdbc.query(
                    """
                    SELECT c.content,c.heading_path,c.source_start,c.source_end FROM document_chunk c
                    JOIN document d ON d.id=c.document_id
                    JOIN document_index_version v ON v.id=c.index_version_id AND v.document_id=d.id
                    WHERE c.id=? AND c.document_id=? AND d.knowledge_base_id=?
                      AND c.knowledge_base_id=d.knowledge_base_id AND c.index_version_id=? AND d.deleted_at IS NULL
                      AND v.published_at IS NOT NULL
                    """
                            + (current ? " AND d.active_version_id=v.id AND v.status='PUBLISHED'" : "")
                            + (lock ? " FOR SHARE OF d,v,c" : ""),
                    (rs, index) -> new Evidence(
                            item.id(),
                            item.knowledgeBaseId(),
                            item.documentId(),
                            item.indexVersionId(),
                            item.chunkId(),
                            limit(rs.getString(1).strip(), 1200),
                            rs.getString(2),
                            rs.getInt(3),
                            rs.getInt(4)),
                    item.chunkId(),
                    item.documentId(),
                    item.knowledgeBaseId(),
                    item.indexVersionId());
            if (item.knowledgeBaseId() != snapshot.knowledgeBaseId()
                    || bodies.size() != 1
                    || !item.content().equals(bodies.getFirst().content())
                    || ((item.sourceStart() != null || item.sourceEnd() != null || item.headingPath() != null)
                            && !item.equals(bodies.getFirst()))) {
                throw rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            }
        }
        try {
            if (current) snapshots.requireCurrent(snapshot);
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
