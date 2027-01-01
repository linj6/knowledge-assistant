package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository.Aggregate;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class TrainingPlanService {
    public enum IdentityKind {
        MODULE,
        POINT
    }

    public record IdentityReview(IdentityKind kind, UUID candidateKey, List<UUID> possibleContinuations) {
        public IdentityReview(UUID candidateKey, List<UUID> possibleContinuations) {
            this(IdentityKind.POINT, candidateKey, possibleContinuations);
        }
    }

    public record IdentityOrigin(IdentityKind kind, UUID key, int planVersion, String title, String objective) {
        public IdentityOrigin(UUID key, int planVersion, String title, String objective) {
            this(IdentityKind.POINT, key, planVersion, title, objective);
        }
    }

    public record View(
            Aggregate aggregate,
            long stateVersion,
            Integer activePlanVersion,
            String sourceMode,
            Long knowledgeBaseId,
            List<IdentityReview> identityReview,
            List<IdentityOrigin> identityOrigins,
            boolean identityRequiresRebuild) {}

    public record Revision(long stateVersion, int planVersion, long draftRevision) {}

    public record Regeneration(
            long stateVersion, Integer planVersion, Long draftRevision, UUID rejectionRequestId, String adjustment) {}

    public record Replanning(long stateVersion, int activePlanVersion, String adjustment) {}

    record Basis(
            Integer version,
            Long revision,
            boolean rejected,
            String adjustment,
            Integer draftVersion,
            Long draftRevision,
            Integer latestVersion) {
        Basis(Integer version, Long revision, boolean rejected, String adjustment) {
            this(version, revision, rejected, adjustment, null, null, null);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository plans;
    private final TrainingLocalAccess access;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final KnowledgeBaseRepository bases;
    private final Optional<TrainingLocalContext> local;
    private final RetrievalStrategy strategy;

    public TrainingPlanService(
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingLocalAccess access,
            TrainingExecutionRepository executions,
            TrainingDispatch dispatch,
            KnowledgeBaseRepository bases,
            Optional<TrainingLocalContext> local,
            @org.springframework.beans.factory.annotation.Value("${assistant.training.retrieval.strategy:HYBRID_RRF}")
                    RetrievalStrategy strategy) {
        this.tasks = tasks;
        this.turns = turns;
        this.plans = plans;
        this.access = access;
        this.executions = executions;
        this.dispatch = dispatch;
        this.bases = bases;
        this.local = local;
        this.strategy = TrainingBudget.requireTrainingStrategy(strategy);
    }

    @Transactional(
            readOnly = true,
            isolation = Isolation.REPEATABLE_READ,
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Optional<View> read(long owner, long taskId, int version) {
        TrainingTask task = owned(owner, taskId);
        return plans.aggregate(owner, taskId, version).map(aggregate -> project(task, aggregate));
    }

    @Transactional(
            readOnly = true,
            isolation = Isolation.REPEATABLE_READ,
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Optional<View> currentDraft(long owner, long taskId) {
        TrainingTask task = owned(owner, taskId);
        return plans.currentDraft(owner, taskId).map(aggregate -> project(task, aggregate));
    }

    @Transactional(
            readOnly = true,
            isolation = Isolation.REPEATABLE_READ,
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Optional<View> active(long owner, long taskId) {
        TrainingTask task = owned(owner, taskId);
        return Optional.ofNullable(task.activePlanVersion())
                .flatMap(version -> plans.aggregate(owner, taskId, version))
                .map(aggregate -> project(task, aggregate));
    }

    private TrainingTask owned(long owner, long id) {
        TrainingTask task = tasks.findTask(owner, id).orElseThrow(TrainingPlanService::ineligible);
        if ("LOCAL".equals(task.sourceMode()) && bases.findByIdAndOwner(task.knowledgeBaseId(), owner) == null) {
            throw ineligible();
        }
        return task;
    }

    View project(TrainingTask task, Aggregate aggregate) {
        requirePlanSource(
                task, aggregate.plan().version(), false, aggregate.plan().status() == TrainingPlanStatus.DRAFT);
        if (aggregate.plan().status() != TrainingPlanStatus.DRAFT) {
            return new View(
                    aggregate,
                    task.stateVersion(),
                    task.activePlanVersion(),
                    task.sourceMode(),
                    task.knowledgeBaseId(),
                    List.of(),
                    List.of(),
                    false);
        }
        TrainingIdentity.Review review = review(task, aggregate);
        requireIdentitySources(task, aggregate, review, false);
        TrainingIdentity.Validation validation = identity(task, null, review).validateDraft(aggregate, review);
        List<IdentityReview> pending = validation.pending().stream()
                .map(item -> new IdentityReview(item.kind(), item.candidateKey(), item.possibleContinuations()))
                .toList();
        List<IdentityOrigin> origins = review.origins().stream()
                .filter(origin -> pending.stream()
                        .anyMatch(item -> item.kind() == origin.kind()
                                && item.possibleContinuations().contains(origin.key())))
                .map(origin -> new IdentityOrigin(
                        origin.kind(), origin.key(), origin.planVersion(), origin.title(), origin.objective()))
                .toList();
        return new View(
                aggregate,
                task.stateVersion(),
                task.activePlanVersion(),
                task.sourceMode(),
                task.knowledgeBaseId(),
                pending,
                origins,
                validation.requiresRebuild());
    }

    private void requireIdentitySources(
            TrainingTask task, Aggregate draft, TrainingIdentity.Review review, boolean lock) {
        // 原始内容也受来源读取及确认资格保护。
        for (TrainingIdentity.Member origin : review.origins()) {
            if (origin.planVersion() != draft.plan().version()) requirePlanSource(task, origin.planVersion(), lock);
        }
    }

    TrainingIdentity identity(TrainingTask task, Aggregate baseline) {
        TrainingIdentity.Review prior = baseline == null || baseline.plan().status() != TrainingPlanStatus.DRAFT
                ? TrainingIdentity.Review.empty()
                : review(task, baseline);
        if (baseline != null) requireIdentitySources(task, baseline, prior, true);
        return identity(task, baseline, prior);
    }

    private TrainingIdentity identity(TrainingTask task, Aggregate baseline, TrainingIdentity.Review prior) {
        Aggregate active = task.activePlanVersion() == null
                ? null
                : plans.aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                        .orElseThrow(TrainingPlanService::ineligible);
        return new TrainingIdentity(
                baseline,
                active,
                plans.confirmedModules(task.ownerUserId(), task.id()),
                plans.confirmedPoints(task.ownerUserId(), task.id()),
                prior,
                baseline != null && baseline.plan().status() == TrainingPlanStatus.DRAFT && prior.schemaVersion() == 1);
    }

    TrainingIdentity.Review review(TrainingTask task, Aggregate draft) {
        return executions
                .findDraftIdentity(
                        task.ownerUserId(),
                        task.id(),
                        draft.plan().version(),
                        draft.plan().draftRevision())
                .map(row -> {
                    JsonNode node = JSON.readTree(row.result()).path("identityReview");
                    if (node.isMissingNode())
                        return legacyModuleBasis(task, draft, row, TrainingIdentity.Review.empty());
                    if (!node.path("schemaVersion").isIntegralNumber()
                            || !node.path("pending").isArray()
                            || !node.path("origins").isArray()) throw ineligible();
                    if (node.path("schemaVersion").asInt() == 2) {
                        if (!node.path("taskId").isIntegralNumber()
                                || !node.path("planVersion").isIntegralNumber()
                                || !node.path("draftRevision").isIntegralNumber()
                                || !node.path("candidates").isArray()) throw ineligible();
                        List<TrainingIdentity.Member> candidates = new ArrayList<>();
                        node.path("candidates")
                                .forEach(item -> candidates.add(JSON.treeToValue(item, TrainingIdentity.Member.class)));
                        List<TrainingIdentity.Member> origins = new ArrayList<>();
                        node.path("origins")
                                .forEach(item -> origins.add(JSON.treeToValue(item, TrainingIdentity.Member.class)));
                        List<TrainingIdentity.Pending> pending = new ArrayList<>();
                        node.path("pending")
                                .forEach(item -> pending.add(JSON.treeToValue(item, TrainingIdentity.Pending.class)));
                        TrainingIdentity.Review review = new TrainingIdentity.Review(
                                2,
                                node.path("taskId").asLong(),
                                node.path("planVersion").asInt(),
                                node.path("draftRevision").asLong(),
                                List.copyOf(candidates),
                                List.copyOf(origins),
                                List.copyOf(pending),
                                false);
                        review.requireBinding(draft);
                        return review;
                    }
                    if (node.path("schemaVersion").asInt() != 1) throw ineligible();
                    List<TrainingIdentity.Pending> pending = new ArrayList<>();
                    node.path("pending").forEach(item -> {
                        LegacyPending old = JSON.treeToValue(item, LegacyPending.class);
                        pending.add(new TrainingIdentity.Pending(
                                IdentityKind.POINT, old.candidateKey(), old.possibleContinuations()));
                    });
                    List<TrainingIdentity.Member> origins = new ArrayList<>();
                    node.path("origins").forEach(item -> {
                        LegacyOrigin old = JSON.treeToValue(item, LegacyOrigin.class);
                        origins.add(new TrainingIdentity.Member(
                                IdentityKind.POINT, old.pointKey(), old.planVersion(), old.title(), old.objective()));
                    });
                    return legacyModuleBasis(
                            task,
                            draft,
                            row,
                            TrainingIdentity.Review.legacy(List.copyOf(origins), List.copyOf(pending)));
                })
                .orElseGet(() -> legacyModuleBasis(task, draft, null, TrainingIdentity.Review.empty()));
    }

    private TrainingIdentity.Review legacyModuleBasis(
            TrainingTask task, Aggregate draft, TrainingExecution source, TrainingIdentity.Review review) {
        // V1 只有仍可核验的生成基准可以补全模块原始身份，直接编辑已覆盖的内容不能猜测。
        TrainingExecution generation = source != null && isPlanning(source)
                ? source
                : executions
                        .findPlanSource(
                                task.ownerUserId(), task.id(), draft.plan().version())
                        .orElse(null);
        if (generation == null
                || "GENERATE_PLAN".equals(generation.action())
                || !JSON.readTree(generation.result()).path("planningBasis").isObject()) return review;
        Basis basis = basis(generation);
        boolean replan = "REPLAN".equals(generation.action());
        Integer version = replan ? basis.draftVersion() : basis.version();
        Long revision = replan ? basis.draftRevision() : basis.revision();
        if (version == null || revision == null || version >= draft.plan().version()) return review;
        Aggregate previous = plans.aggregate(task.ownerUserId(), task.id(), version)
                .filter(item -> item.plan().status() == TrainingPlanStatus.REJECTED
                        && item.plan().draftRevision().equals(revision))
                .orElse(null);
        if (previous == null) return review;
        if (basis.rejected()) {
            // C 路径明确从原始创建输入新建计划，无继承基准。
            return task.activePlanVersion() == null && !replan && draft.plan().draftRevision() == 0
                    ? new TrainingIdentity.Review(
                            1, null, null, null, List.of(), review.origins(), review.pending(), true)
                    : review;
        }
        List<TrainingIdentity.Member> origins = new ArrayList<>(review.origins());
        previous.modules()
                .forEach(module -> origins.add(new TrainingIdentity.Member(
                        IdentityKind.MODULE,
                        module.moduleKey(),
                        module.planVersion(),
                        module.title(),
                        module.description())));
        return TrainingIdentity.Review.legacy(List.copyOf(origins), review.pending());
    }

    private record LegacyPending(UUID candidateKey, List<UUID> possibleContinuations) {}

    private record LegacyOrigin(UUID pointKey, int planVersion, String title, String objective) {}

    static void recordIdentityReview(ObjectNode result, TrainingIdentity.Review review) {
        if (review == null) return;
        ObjectNode node = result.putObject("identityReview")
                .put("schemaVersion", 2)
                .put("taskId", review.taskId())
                .put("planVersion", review.planVersion())
                .put("draftRevision", review.draftRevision());
        node.set("candidates", JSON.valueToTree(review.candidates()));
        node.set("origins", JSON.valueToTree(review.origins()));
        node.set("pending", JSON.valueToTree(review.pending()));
    }

    Aggregate adjudicate(
            TrainingTask task, Aggregate draft, List<TrainingQuestionCheckpoint.IdentityDecision> decisions) {
        TrainingIdentity.Review review = review(task, draft);
        requireIdentitySources(task, draft, review, true);
        Aggregate resolved = identity(task, null, review).adjudicate(draft, review, decisions);
        if (!resolved.modules().equals(draft.modules()) || !resolved.points().equals(draft.points())) {
            plans.replaceMembers(draft, resolved.modules(), resolved.points());
        }
        return resolved;
    }

    boolean sameScope(TrainingTask task, TrainingTurn turn, TrainingKnowledgePoint point) {
        var original = plans.findKnowledgePoint(task.ownerUserId(), turn.pointId())
                .orElseThrow(TrainingPlanService::ineligible);
        return original.planVersion().equals(turn.planVersion()) && sameScope(task, original, point);
    }

    boolean sameScope(TrainingTask task, TrainingKnowledgePoint original, TrainingKnowledgePoint point) {
        return task.id().equals(original.taskId())
                && original.pointKey().equals(point.pointKey())
                && original.title().equals(point.title())
                && original.objective().equals(point.objective());
    }

    TrainingKnowledgePoint activePoint(TrainingTask task, UUID pointKey) {
        return plans
                .aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                .orElseThrow(TrainingPlanService::ineligible)
                .points()
                .stream()
                .filter(point -> pointKey.equals(point.pointKey()))
                .findFirst()
                .orElseThrow(TrainingPlanService::ineligible);
    }

    TrainingKnowledgePoint explanationTarget(TrainingTask task, JsonNode explanation, TrainingTurn targetTurn) {
        String type = explanation.path("targetType").asText();
        if (!"KNOWLEDGE_POINT".equals(type) && !"TURN".equals(type)) return null;
        if ("TURN".equals(type) && targetTurn == null) return null;
        long id = "TURN".equals(type)
                ? targetTurn.pointId()
                : explanation.path("targetId").asLong();
        return plans.findKnowledgePoint(task.ownerUserId(), id)
                .filter(point -> task.id().equals(point.taskId())
                        && (targetTurn == null || targetTurn.planVersion().equals(point.planVersion()))
                        && (!explanation.has("planVersion")
                                || explanation.path("planVersion").asInt() == point.planVersion())
                        && (!explanation.has("pointKey")
                                || point.pointKey()
                                        .toString()
                                        .equals(explanation.path("pointKey").asText())))
                .orElse(null);
    }

    boolean general(TrainingTask task, TrainingKnowledgePoint point) {
        return TrainingGeneralAuthorization.authorized(executions, task, point);
    }

    List<TrainingLocalContext.Evidence> requirePlanSource(TrainingTask task, int version, boolean lock) {
        return requirePlanSource(task, version, lock, true);
    }

    List<TrainingLocalContext.Evidence> requireHistoricalPlanSource(TrainingTask task, int version) {
        return requirePlanSource(task, version, true, false);
    }

    private List<TrainingLocalContext.Evidence> requirePlanSource(
            TrainingTask task, int version, boolean lock, boolean current) {
        if (!"LOCAL".equals(task.sourceMode())) return List.of();
        TrainingExecution source = executions
                .findPlanSource(task.ownerUserId(), task.id(), version)
                .orElseThrow(TrainingPlanService::ineligible);
        List<TrainingLocalContext.Evidence> dependencies =
                local.orElseThrow(TrainingPlanService::ineligible).verifyPlanSource(task, source, lock, current);
        // 旧版来源记录尚未保存派生并集时，通过持久化实际基准回溯。
        if (!JSON.readTree(source.result()).path("planningEvidence").has("derivedDependencies")) {
            Basis original = basis(source);
            if (original.version() != null && !original.rejected()) {
                int parent = original.draftVersion() == null ? original.version() : original.draftVersion();
                if (parent >= version) throw ineligible();
                java.util.ArrayList<TrainingLocalContext.Evidence> union = new java.util.ArrayList<>(dependencies);
                union.addAll(requirePlanSource(task, parent, lock, current));
                return TrainingLocalContext.distinctDependencies(union);
            }
        }
        return dependencies;
    }

    List<TrainingLocalContext.Evidence> requireBasisSource(
            TrainingTask task, Basis basis, boolean revision, boolean lock) {
        if (revision) {
            if (!Objects.equals(task.activePlanVersion(), basis.version())) throw ineligible();
            requirePlanSource(task, basis.version(), lock);
        }
        if (basis.version() == null || basis.rejected()) return List.of();
        Aggregate baseline = loadBasis(task, basis, revision);
        return requirePlanSource(task, baseline.plan().version(), lock);
    }

    @Transactional
    public TrainingExecution edit(long owner, long taskId, UUID requestId, Revision revision, String candidate) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = lock(owner, taskId);
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical(
                "EDIT_PLAN_DRAFT", java.util.Map.of("revision", revision, "candidate", candidate));
        TrainingExecution replay = replay(owner, taskId, requestId, identity);
        if (replay != null) return replay;
        TrainingTask task = eligible(locked, revision.stateVersion());
        Aggregate draft = requireDraft(task, revision);
        requirePlanSource(task, revision.planVersion(), true);
        TrainingDraftContent content;
        try {
            content = TrainingDraftContent.parse(candidate, false);
        } catch (IllegalArgumentException malformed) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_PLAN);
        }
        TrainingDraftContent.Members members =
                content.materialize(tasks, taskId, revision.planVersion(), draft, true, identity(task, draft));
        if (plans.editDraft(
                        owner,
                        taskId,
                        revision.planVersion(),
                        revision.draftRevision(),
                        content.plan().objective())
                != 1) throw ineligible();
        plans.replaceMembers(draft, members.modules(), members.points());
        tasks.advanceStateVersion(task);
        return receipt(
                task, requestId, "EDIT_PLAN_DRAFT", identity, revision, revision.draftRevision() + 1, members.review());
    }

    @Transactional
    public TrainingExecution reject(long owner, long taskId, UUID requestId, Revision revision) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = lock(owner, taskId);
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("REJECT_PLAN_DRAFT", revision);
        TrainingExecution replay = replay(owner, taskId, requestId, identity);
        if (replay != null) return replay;
        TrainingTask task = eligible(locked, revision.stateVersion());
        Aggregate draft = requireDraft(task, revision);
        plans.reject(draft.plan());
        tasks.advanceStateVersion(task);
        return receipt(task, requestId, "REJECT_PLAN_DRAFT", identity, revision, revision.draftRevision(), null);
    }

    @Transactional
    public TrainingExecution regenerate(long owner, long taskId, UUID requestId, Regeneration input) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = lock(owner, taskId);
        String adjustment = TrainingInput.text(input.adjustment(), 2000, false, false);
        Regeneration request = new Regeneration(
                input.stateVersion(),
                input.planVersion(),
                input.draftRevision(),
                input.rejectionRequestId(),
                adjustment);
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("REGENERATE_PLAN", request);
        TrainingExecution replay = replay(owner, taskId, requestId, identity);
        if (replay != null) return replay;
        TrainingTask task = eligible(locked, request.stateVersion());
        if (task.activePlanVersion() != null) throw ineligible();
        TrainingExecution latest = executions.findLatest(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        OffsetDateTime now = executions.databaseTime();
        Basis basis;
        if (task.status() == TrainingTaskStatus.PLANNING) {
            if (request.planVersion() != null
                    || request.draftRevision() != null
                    || request.rejectionRequestId() != null
                    || adjustment != null
                    || plans.latestVersion(taskId) != 0
                    || !isPlanning(latest)
                    || !exhausted(latest, task, now)) throw ineligible();
            basis = new Basis(null, null, false, null);
        } else if (request.rejectionRequestId() != null) {
            TrainingExecution rejection = executions.findRequest(owner, taskId, request.rejectionRequestId());
            if (rejection == null
                    || !"REJECT_PLAN_DRAFT".equals(rejection.action())
                    || rejection.status() != TrainingExecutionStatus.SUCCESS
                    || !rejection.expectedStateVersion().equals(task.stateVersion())
                    || request.planVersion() == null
                    || request.draftRevision() == null
                    || request.planVersion() != plans.latestVersion(taskId)
                    || plans.currentDraft(owner, taskId).isPresent()
                    || adjustment != null) throw ineligible();
            JsonNode receipt = JSON.readTree(rejection.result());
            if (receipt.path("planVersion").asInt(-1) != request.planVersion()
                    || receipt.path("draftRevision").asLong(-1) != request.draftRevision()) throw ineligible();
            TrainingPlan rejected =
                    plans.findPlan(owner, taskId, request.planVersion()).orElseThrow(TrainingPlanService::ineligible);
            if (rejected.status() != TrainingPlanStatus.REJECTED
                    || !rejected.draftRevision().equals(request.draftRevision())
                    || (!latest.id().equals(rejection.id())
                            && (!isPlanning(latest) || !exhausted(latest, task, now)))) {
                throw ineligible();
            }
            basis = new Basis(request.planVersion(), request.draftRevision(), true, null);
        } else {
            if (request.planVersion() == null || request.draftRevision() == null) throw ineligible();
            requireDraft(task, new Revision(task.stateVersion(), request.planVersion(), request.draftRevision()));
            requirePlanSource(task, request.planVersion(), true);
            if (isPlanning(latest)
                    && latest.expectedStateVersion().equals(task.stateVersion())
                    && latest.status() != TrainingExecutionStatus.SUCCESS
                    && !exhausted(latest, task, now)) throw ineligible();
            basis = new Basis(request.planVersion(), request.draftRevision(), false, adjustment);
        }
        return enqueueCandidate(task, requestId, identity, "REGENERATE_PLAN", basis, latest.id(), now);
    }

    @Transactional
    public TrainingExecution replan(long owner, long taskId, UUID requestId, Replanning input) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = lock(owner, taskId);
        Replanning request = new Replanning(
                input.stateVersion(),
                input.activePlanVersion(),
                TrainingInput.text(input.adjustment(), 2000, false, false));
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("REPLAN", request);
        TrainingExecution replay = replay(owner, taskId, requestId, identity);
        if (replay != null) return replay;
        TrainingTask task = eligible(locked, request.stateVersion());
        if (task.status() != TrainingTaskStatus.TRAINING
                || !Objects.equals(task.activePlanVersion(), request.activePlanVersion())) throw ineligible();
        requirePlanSource(task, request.activePlanVersion(), true);
        TrainingPlan draft =
                plans.currentDraft(owner, taskId).map(Aggregate::plan).orElse(null);
        if (draft != null) requirePlanSource(task, draft.version(), true);
        Basis basis = new Basis(
                request.activePlanVersion(),
                null,
                false,
                request.adjustment(),
                draft == null ? null : draft.version(),
                draft == null ? null : draft.draftRevision(),
                plans.latestVersion(taskId));
        TrainingExecution latest = executions.findLatest(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        OffsetDateTime now = executions.databaseTime();
        if ("REPLAN".equals(latest.action()) && latest.status() != TrainingExecutionStatus.SUCCESS) {
            // 暂停恢复后仍是最新且基准有效的原链，只能在原逻辑期限或必要额度耗尽时另建新链。
            if (!matchesReplanContinuation(task, latest)
                    || executions.hasRetry(latest)
                    || !chainEnded(latest, task, now)) throw ineligible();
        }
        return enqueueCandidate(task, requestId, identity, "REPLAN", basis, latest.id(), now);
    }

    private TrainingExecution enqueueCandidate(
            TrainingTask task,
            UUID requestId,
            TrainingRequestIdentity.Canonical identity,
            String action,
            Basis basis,
            long sourceId,
            OffsetDateTime now) {
        requirePlanningBudget(task, null, planningRequest(task, basis, "REPLAN".equals(action)));
        long id = tasks.nextId();
        ObjectNode result = (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task));
        if ("REPLAN".equals(action)) TrainingDraftContinuation.record(result, task, executions, plans, turns);
        result.put("sourceExecutionId", sourceId);
        result.set("planningBasis", JSON.valueToTree(basis));
        TrainingExecution row = new TrainingExecution(
                id,
                task.id(),
                task.ownerUserId(),
                null,
                requestId,
                identity.fingerprint(),
                action,
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "GENERATING_PLAN_CANDIDATE",
                0L,
                null,
                task.sourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(id),
                0,
                0,
                now.plusSeconds(900),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                null,
                null);
        TrainingAdmission.insertContinuation(executions, row);
        dispatch.afterCommit(id);
        return row;
    }

    Aggregate loadBasis(TrainingTask task, Basis basis, boolean revision) {
        if (revision && basis.draftVersion() == null) {
            return plans.aggregate(task.ownerUserId(), task.id(), basis.version())
                    .orElseThrow(TrainingPlanService::ineligible);
        }
        Integer version = revision ? basis.draftVersion() : basis.version();
        Long draftRevision = revision ? basis.draftRevision() : basis.revision();
        return plans.currentDraft(task.ownerUserId(), task.id())
                .filter(draft -> draft.plan().version().equals(version)
                        && draft.plan().draftRevision().equals(draftRevision))
                .orElseThrow(TrainingPlanService::ineligible);
    }

    static boolean isPlanning(TrainingExecution row) {
        return "GENERATE_PLAN".equals(row.action())
                || "REGENERATE_PLAN".equals(row.action())
                || "REPLAN".equals(row.action());
    }

    boolean exhausted(TrainingExecution row, TrainingTask task, OffsetDateTime now) {
        return row.expectedStateVersion().equals(task.stateVersion()) && chainEnded(row, task, now);
    }

    private boolean chainEnded(TrainingExecution row, TrainingTask task, OffsetDateTime now) {
        return (row.status() == TrainingExecutionStatus.FAILED || row.status() == TrainingExecutionStatus.CANCELLED)
                && (!now.isBefore(row.deadlineAt())
                        || (TrainingBudget.hasLedger(row.budget())
                                && chainExhausted(
                                        row, planningRequest(task, basis(row), "REPLAN".equals(row.action())))));
    }

    // 调用方仍须保证原执行是全局最新业务事实。当前状态机中，未产生新业务事实的
    // TRAINING → PAUSED → TRAINING 仅成对增加状态版本；额度追加不增加状态版本。
    boolean matchesReplanContinuation(TrainingTask task, TrainingExecution row) {
        if (!"REPLAN".equals(row.action())
                || !"GENERATING_PLAN_CANDIDATE".equals(row.currentStep())
                || !TrainingStateRules.canTrain(task, null)
                || !task.id().equals(row.taskId())
                || !task.ownerUserId().equals(row.ownerUserId())
                || !task.sourceMode().equals(row.actualSourceMode())
                || row.expectedStateVersion() > task.stateVersion()
                || (task.stateVersion() - row.expectedStateVersion()) % 2 != 0
                || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())) return false;
        Basis original = basis(row);
        if (original.rejected()
                || !Objects.equals(task.activePlanVersion(), original.version())
                || !Objects.equals(plans.latestVersion(task.id()), original.latestVersion())
                || plans.findPlan(task.ownerUserId(), task.id(), original.version())
                        .filter(plan -> plan.status() == TrainingPlanStatus.CONFIRMED)
                        .isEmpty()) return false;
        // 确认后的生效版本不可编辑，草稿则必须仍是原输入的版本与修订。
        TrainingPlan draft = plans.currentDraft(task.ownerUserId(), task.id())
                .map(Aggregate::plan)
                .orElse(null);
        return Objects.equals(draft == null ? null : draft.version(), original.draftVersion())
                && Objects.equals(draft == null ? null : draft.draftRevision(), original.draftRevision());
    }

    private TrainingPlanningNode.Request planningRequest(TrainingTask task, Basis basis, boolean revision) {
        Aggregate baseline = basis.version() == null || basis.rejected() ? null : loadBasis(task, basis, revision);
        TrainingExecution original = executions.findRequest(task.ownerUserId(), task.id(), task.createRequestId());
        if (original == null) throw ineligible();
        return TrainingPlanningNode.request(task, original, basis, baseline);
    }

    private boolean chainExhausted(TrainingExecution row, TrainingPlanningNode.Request request) {
        TrainingBudget chain = TrainingBudget.readExecution(row.budget());
        return chain.planningExhausted(
                request, request.local() ? chain.effectiveRetrievalStrategy(strategy) : strategy);
    }

    void requirePlanningBudget(TrainingTask task, TrainingExecution row, TrainingPlanningNode.Request request) {
        TrainingBudget chain =
                TrainingBudget.readExecution(row == null ? TrainingBudget.initialExecution(1) : row.budget());
        RetrievalStrategy effective = request.local() ? chain.effectiveRetrievalStrategy(strategy) : strategy;
        if (request.minimumTokens() > request.node().total
                || !TrainingBudget.readTask(task.budget()).permitsPlanning(request, effective)
                || !chain.permitsPlanning(request, effective)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        }
    }

    boolean canRetryPlanning(TrainingTask task, TrainingExecution row) {
        try {
            Basis basis = basis(row);
            boolean revision = "REPLAN".equals(row.action());
            requireBasisSource(task, basis, revision, true);
            requirePlanningBudget(task, row, planningRequest(task, basis, revision));
            return true;
        } catch (TrainingAdmission.Rejected rejected) {
            return false;
        }
    }

    static Basis basis(TrainingExecution row) {
        if (!"REGENERATE_PLAN".equals(row.action()) && !"REPLAN".equals(row.action()))
            return new Basis(null, null, false, null);
        JsonNode node = JSON.readTree(row.result()).path("planningBasis");
        if (!node.isObject()) throw ineligible();
        return JSON.treeToValue(node, Basis.class);
    }

    private TrainingLocalAccess.Locked lock(long owner, long task) {
        return access.lock(owner, task).orElseThrow(TrainingPlanService::ineligible);
    }

    private TrainingTask eligible(TrainingLocalAccess.Locked locked, long version) {
        TrainingTask task = locked.task();
        if (!locked.sourceAvailable()
                || task.stateVersion() != version
                || (task.status() != TrainingTaskStatus.PLAN_REVIEW
                        && task.status() != TrainingTaskStatus.PLANNING
                        && task.status() != TrainingTaskStatus.TRAINING)
                || executions.findActive(task.ownerUserId(), task.id()).isPresent()
                || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())) throw ineligible();
        return task;
    }

    private Aggregate requireDraft(TrainingTask task, Revision revision) {
        if (task.status() != TrainingTaskStatus.PLAN_REVIEW && task.status() != TrainingTaskStatus.TRAINING)
            throw ineligible();
        return plans.currentDraft(task.ownerUserId(), task.id())
                .filter(d -> d.plan().version() == revision.planVersion()
                        && d.plan().draftRevision() == revision.draftRevision())
                .orElseThrow(TrainingPlanService::ineligible);
    }

    private TrainingExecution replay(long owner, long task, UUID key, TrainingRequestIdentity.Canonical identity) {
        TrainingExecution row = executions.findRequest(owner, task, key);
        if (row != null && !identity.fingerprint().equals(row.requestFingerprint())) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
        }
        return row;
    }

    private TrainingExecution receipt(
            TrainingTask task,
            UUID key,
            String action,
            TrainingRequestIdentity.Canonical identity,
            Revision revision,
            long draftRevision,
            TrainingIdentity.Review review) {
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        ObjectNode result = (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task));
        TrainingDraftContinuation.record(result, task, executions, plans, turns);
        result.put("planVersion", revision.planVersion()).put("draftRevision", draftRevision);
        recordIdentityReview(result, review);
        TrainingExecution row = new TrainingExecution(
                id,
                task.id(),
                task.ownerUserId(),
                null,
                key,
                identity.fingerprint(),
                action,
                TrainingExecutionStatus.SUCCESS,
                task.stateVersion() + 1,
                "FINISHED",
                0L,
                null,
                task.sourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(id),
                0,
                0,
                now.plusSeconds(900),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                now,
                now);
        executions.insertSynchronousResult(row);
        ObjectNode event = JSON.createObjectNode();
        event.putArray("events").addObject().put("type", action).put("planVersion", revision.planVersion());
        executions.saveExecutionEvent(task.ownerUserId(), task.id(), id, 0, event.toString(), false);
        return executions.findExecution(task.ownerUserId(), id).orElseThrow();
    }

    static TrainingAdmission.Rejected ineligible() {
        return new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
    }
}
