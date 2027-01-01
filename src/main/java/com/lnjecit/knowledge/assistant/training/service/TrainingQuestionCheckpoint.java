package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class TrainingQuestionCheckpoint {
    /** continuedKey 为空表示确认新的考察目标，否则声明延续对应旧身份。 */
    public record IdentityDecision(
            UUID candidateKey,
            UUID continuedKey,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    TrainingPlanService.IdentityKind kind) {
        public IdentityDecision(UUID candidateKey, UUID continuedKey) {
            this(candidateKey, continuedKey, null);
        }

        TrainingPlanService.IdentityKind effectiveKind() {
            return kind == null ? TrainingPlanService.IdentityKind.POINT : kind;
        }
    }

    public record Confirmation(
            long stateVersion,
            int planVersion,
            long draftRevision,
            long moduleId,
            long pointId,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                    List<IdentityDecision> identityDecisions) {
        public Confirmation {
            identityDecisions = normalizeDecisions(identityDecisions);
        }

        public Confirmation(long stateVersion, int planVersion, long draftRevision, long moduleId, long pointId) {
            this(stateVersion, planVersion, draftRevision, moduleId, pointId, List.of());
        }

        public Confirmation(long stateVersion, int planVersion, long draftRevision) {
            this(stateVersion, planVersion, draftRevision, 0, 0);
        }
    }

    public record RevisionConfirmation(
            long stateVersion,
            int activePlanVersion,
            int planVersion,
            long draftRevision,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                    List<IdentityDecision> identityDecisions) {
        public RevisionConfirmation {
            identityDecisions = normalizeDecisions(identityDecisions);
        }

        public RevisionConfirmation(long stateVersion, int activePlanVersion, int planVersion, long draftRevision) {
            this(stateVersion, activePlanVersion, planVersion, draftRevision, List.of());
        }
    }

    private static List<IdentityDecision> normalizeDecisions(List<IdentityDecision> decisions) {
        if (decisions == null) return List.of();
        if (decisions.size() > 92
                || decisions.stream().anyMatch(decision -> decision == null || decision.candidateKey() == null))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_PLAN);
        return List.copyOf(decisions);
    }

    public record Restart(long stateVersion, long sourceExecutionId) {}

    record Position(TrainingPlan plan, TrainingModule module, TrainingKnowledgePoint point, String difficulty) {}

    public record Source(String id, long knowledgeBaseId, long documentId, long indexVersionId, long chunkId) {}

    public record QuestionView(
            long turnId,
            String question,
            String questionType,
            String difficulty,
            String generationMode,
            String actualSourceMode,
            List<Source> sources) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingPlanService planService;
    private final TrainingPlanRepository plans;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingAssessmentAllowance assessmentAllowance;
    private final Optional<TrainingLocalContext> local;

    TrainingQuestionCheckpoint(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingDispatch dispatch,
            TrainingAssessmentAllowance assessmentAllowance,
            Optional<TrainingLocalContext> local) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.plans = plans;
        this.planService = planService;
        this.turns = turns;
        this.executions = executions;
        this.dispatch = dispatch;
        this.assessmentAllowance = assessmentAllowance;
        this.local = local;
    }

    static boolean isFirstQuestion(TrainingExecution row) {
        return supportsFirstQuestion(row.action(), row.currentStep());
    }

    static boolean supportsFirstQuestion(String action, String step) {
        return "GENERATING_FIRST_QUESTION".equals(step)
                && ("CONFIRM_PLAN".equals(action)
                        || "CONFIRM_PLAN_REVISION".equals(action)
                        || "RESTART_FIRST_QUESTION".equals(action));
    }

    Position position(TrainingTask task) {
        if (!TrainingStateRules.canTrain(task, null)) throw TrainingPlanService.ineligible();
        TrainingPlan plan = plans.findPlan(task.ownerUserId(), task.id(), task.activePlanVersion())
                .filter(row -> row.status() == TrainingPlanStatus.CONFIRMED)
                .orElseThrow(TrainingPlanService::ineligible);
        TrainingModule module = plans.findModule(task.ownerUserId(), task.currentModuleId())
                .filter(row ->
                        row.taskId().equals(task.id()) && row.planVersion().equals(plan.version()))
                .orElseThrow(TrainingPlanService::ineligible);
        TrainingKnowledgePoint point = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                .filter(row -> row.taskId().equals(task.id())
                        && row.planVersion().equals(plan.version())
                        && row.moduleId().equals(module.id()))
                .orElseThrow(TrainingPlanService::ineligible);
        if (!assessmentAllowance.canSelectTrainingPoint(task, point.pointKey()))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.ASSESSMENT_LIMIT);
        return position(task, plan, module, point);
    }

    boolean general(TrainingTask task, TrainingKnowledgePoint point) {
        return planService.general(task, point);
    }

    private static Position position(
            TrainingTask task, TrainingPlan plan, TrainingModule module, TrainingKnowledgePoint point) {
        String difficulty = TrainingInput.difficulty(
                task.initialDifficulty() == null ? point.recommendedDifficulty() : task.initialDifficulty());
        return new Position(plan, module, point, difficulty);
    }

    @Transactional
    public TrainingExecution restartFirstQuestion(long owner, long taskId, UUID requestId, Restart request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked source =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = source.task();
        String action = "RESTART_FIRST_QUESTION";
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical(action, request);
        TrainingExecution replay = executions.findRequest(owner, taskId, requestId);
        if (replay != null) {
            if (!identity.fingerprint().equals(replay.requestFingerprint()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            return replay;
        }
        if (!source.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || !TrainingStateRules.canTrain(task, null)
                || turns.currentTurnId(task) != null
                || turns.hasUnprocessedAnswer(owner, taskId)
                || executions.findActive(owner, taskId).isPresent()) throw TrainingPlanService.ineligible();
        TrainingExecution prior = firstQuestionSource(task);
        if (prior == null || prior.id() != request.sourceExecutionId()) throw TrainingPlanService.ineligible();
        OffsetDateTime now = executions.databaseTime();
        Position position = position(task);
        long minimumTokens = TrainingQuestioningNode.minimumRequestTokens(task, position);
        // 原链仍有固定期限及必要调用额度时，必须继续使用原链。
        if (canRetryFirst(task, prior, now, minimumTokens)) throw TrainingPlanService.ineligible();
        assessmentAllowance.require(task, position.point().pointKey());
        planService.requirePlanSource(task, task.activePlanVersion(), true);
        requireQuestionBudget(task, minimumTokens);
        TrainingCallBudget.retire(tasks, executions, task, prior);
        long id = tasks.nextId();
        ObjectNode result = (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task));
        result.put("sourceExecutionId", prior.id()).put("continuationSchemaVersion", 2);
        result.set(
                "continuation",
                JSON.valueToTree(new TrainingContinuation(
                        task.activePlanVersion(), task.currentModuleId(), task.currentPointId(), null, null)));
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                null,
                requestId,
                identity.fingerprint(),
                action,
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "GENERATING_FIRST_QUESTION",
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

    TrainingExecution firstQuestionSource(TrainingTask task) {
        return TrainingDraftContinuation.resolve(task, executions, plans, turns);
    }

    private boolean canContinueChain(TrainingTask task, TrainingExecution source) {
        long minimumTokens = TrainingBudget.hasLedger(task.budget())
                ? TrainingQuestioningNode.minimumRequestTokens(task, position(task))
                : TrainingBudget.Node.QUESTIONING.output + 1L;
        return executions.databaseTime().isBefore(source.deadlineAt())
                && permitsQuestionBudget(task, source.budget(), false, minimumTokens, source.budget());
    }

    boolean canRetry(TrainingTask task, TrainingExecution source) {
        try {
            long minimumTokens = TrainingBudget.hasLedger(task.budget())
                    ? TrainingQuestioningNode.minimumRequestTokens(task, position(task))
                    : TrainingBudget.Node.QUESTIONING.output + 1L;
            if (!permitsQuestionBudget(task, source.budget(), false, minimumTokens, source.budget())
                    || !permitsQuestionBudget(task, task.budget(), true, minimumTokens, source.budget())) return false;
            assessmentAllowance.requireCurrentPoint(task);
            planService.requirePlanSource(task, task.activePlanVersion(), true);
            return true;
        } catch (TrainingAdmission.Rejected ineligible) {
            return false;
        }
    }

    @Transactional
    public TrainingExecution confirm(long owner, long taskId, UUID requestId, Confirmation request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = source.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("CONFIRM_PLAN", request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return existing;
        }
        if (!source.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || executions.findActive(owner, taskId).isPresent()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingPlanRepository.Aggregate draft = plans.currentDraft(owner, taskId)
                .filter(candidate -> candidate.plan().version() == request.planVersion()
                        && candidate.plan().draftRevision() == request.draftRevision())
                .orElseThrow(TrainingPlanService::ineligible);
        if (task.status() != TrainingTaskStatus.PLAN_REVIEW || task.activePlanVersion() != null)
            throw TrainingPlanService.ineligible();
        planService.requirePlanSource(task, request.planVersion(), true);
        validate(draft);
        draft = planService.adjudicate(task, draft, request.identityDecisions());
        TrainingKnowledgePoint firstPoint = firstEligible(task, draft, false);
        if ((request.moduleId() != 0 || request.pointId() != 0)
                && (firstPoint.moduleId() != request.moduleId() || firstPoint.id() != request.pointId())) {
            throw TrainingPlanService.ineligible();
        }
        requireQuestionBudget(task, draft, firstPoint, null);
        plans.confirm(owner, taskId, request.planVersion(), request.draftRevision());
        tasks.activateFirstPlan(task, request.planVersion(), firstPoint.moduleId(), firstPoint.id());
        return confirmation(task, requestId, identity, "CONFIRM_PLAN", firstPoint, null, null, null);
    }

    @Transactional
    public TrainingExecution confirmRevision(long owner, long taskId, UUID requestId, RevisionConfirmation request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked source =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = source.task();
        String action = "CONFIRM_PLAN_REVISION";
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical(action, request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return existing;
        }
        if (!source.sourceAvailable()
                || !TrainingStateRules.canTrain(task, null)
                || task.stateVersion() != request.stateVersion()
                || !Objects.equals(task.activePlanVersion(), request.activePlanVersion())
                || executions.findActive(owner, taskId).isPresent()
                || turns.hasUnprocessedAnswer(owner, taskId)) throw TrainingPlanService.ineligible();

        TrainingPlanRepository.Aggregate draft = plans.currentDraft(owner, taskId)
                .filter(candidate -> candidate.plan().version() == request.planVersion()
                        && candidate.plan().draftRevision() == request.draftRevision())
                .orElseThrow(TrainingPlanService::ineligible);
        planService.requirePlanSource(task, request.planVersion(), true);
        validate(draft);
        draft = planService.adjudicate(task, draft, request.identityDecisions());

        planService.requirePlanSource(task, task.activePlanVersion(), true);
        TrainingKnowledgePoint current =
                plans.findKnowledgePoint(owner, task.currentPointId()).orElseThrow(TrainingPlanService::ineligible);
        Long currentId = turns.currentTurnId(task);
        TrainingTurn turn = currentId == null
                ? null
                : turns.lockOwned(owner, taskId, currentId).orElseThrow(TrainingPlanService::ineligible);
        if (turn != null && turns.isPendingAssessment(owner, turn)) throw TrainingPlanService.ineligible();
        TrainingKnowledgePoint target = draft.points().stream()
                .filter(point -> point.pointKey().equals(current.pointKey()))
                .findFirst()
                .orElse(null);
        boolean waiting = turn != null && turn.status() == TrainingTurnStatus.WAITING_ANSWER;
        TrainingTurn retained = target != null && waiting ? turn : null;
        if (target == null
                || (retained == null && !assessmentAllowance.canSelectTrainingPoint(task, target.pointKey()))) {
            target = firstEligible(task, draft, true);
        }
        TrainingExecution inherited = null;
        if (retained == null) {
            if (target.pointKey().equals(current.pointKey())) {
                TrainingExecution prior = firstQuestionSource(task);
                if (prior != null && canContinueChain(task, prior)) inherited = prior;
            }
            requireQuestionBudget(task, draft, target, inherited == null ? null : inherited.budget());
        }
        Long priorBinding =
                turns.currentBinding(task).map(TrainingExecution::id).orElse(null);
        if (retained != null && "LOCAL".equals(task.sourceMode())) {
            planService.requirePlanSource(task, retained.planVersion(), true);
            local.orElseThrow(TrainingPlanService::ineligible).questionDependencies(task, retained);
        }
        if (waiting && retained == null) turns.finishUnanswered(owner, taskId, turn.id(), TrainingTurnStatus.CLOSED);
        plans.confirm(owner, taskId, request.planVersion(), request.draftRevision());
        executions.supersedeAssessmentContinuations(task);
        tasks.activateRevision(task, request.planVersion(), target.moduleId(), target.id());
        return confirmation(task, requestId, identity, action, target, retained, priorBinding, inherited);
    }

    private static void validate(TrainingPlanRepository.Aggregate draft) {
        candidate(draft);
    }

    static TrainingPlanCandidate candidate(TrainingPlanRepository.Aggregate draft) {
        return TrainingPlanCandidate.validate(new TrainingPlanCandidate(
                draft.plan().schemaVersion(),
                draft.plan().objective(),
                draft.modules().stream()
                        .map(module -> new TrainingPlanCandidate.Module(
                                module.title(),
                                module.description(),
                                module.priority(),
                                module.targetDepth(),
                                draft.points().stream()
                                        .filter(point -> point.moduleId().equals(module.id()))
                                        .map(point -> new TrainingPlanCandidate.Point(
                                                point.title(),
                                                point.objective(),
                                                point.recommendedDifficulty(),
                                                point.isKeyPoint()))
                                        .toList()))
                        .toList()));
    }

    private TrainingKnowledgePoint firstEligible(
            TrainingTask task, TrainingPlanRepository.Aggregate draft, boolean revision) {
        return draft.modules().stream()
                .flatMap(module ->
                        draft.points().stream().filter(point -> point.moduleId().equals(module.id())))
                .filter(point -> revision
                        ? assessmentAllowance.canSelectTrainingPoint(task, point.pointKey())
                        : assessmentAllowance.canAssess(task, point.pointKey()))
                .findFirst()
                .orElseThrow(() -> new TrainingAdmission.Rejected(TrainingAdmission.Rejection.ASSESSMENT_LIMIT));
    }

    boolean canRetryFirst(TrainingTask task, TrainingExecution prior, OffsetDateTime now, long minimumTokens) {
        return now.isBefore(prior.deadlineAt())
                && permitsQuestionBudget(task, prior.budget(), false, minimumTokens, prior.budget());
    }

    private boolean permitsQuestionBudget(
            TrainingTask task, String stored, boolean taskLedger, long minimumTokens, String chainBudget) {
        if (stored == null || !TrainingBudget.hasLedger(stored)) return true;
        TrainingBudget budget = taskLedger ? TrainingBudget.readTask(stored) : TrainingBudget.readExecution(stored);
        TrainingBudget chain = chainBudget == null || !TrainingBudget.hasLedger(chainBudget)
                ? null
                : TrainingBudget.readExecution(chainBudget);
        return "LOCAL".equals(task.sourceMode())
                ? local.map(context -> context.permitsQuestioning(budget, chain, minimumTokens))
                        .orElseGet(() -> budget.permitsQuestioning(true, minimumTokens))
                : budget.permitsQuestioning(false, minimumTokens);
    }

    private void requireQuestionBudget(
            TrainingTask task,
            TrainingPlanRepository.Aggregate draft,
            TrainingKnowledgePoint point,
            String inheritedBudget) {
        if (!TrainingBudget.hasLedger(task.budget())) return;
        TrainingModule module = draft.modules().stream()
                .filter(item -> point.moduleId().equals(item.id()))
                .findFirst()
                .orElseThrow(TrainingPlanService::ineligible);
        long minimum = TrainingQuestioningNode.minimumRequestTokens(task, position(task, draft.plan(), module, point));
        // 换版不能借新请求重置仍可继续的原链，也沿用原链已固定的 LOCAL 检索策略。
        if (!permitsQuestionBudget(task, task.budget(), true, minimum, inheritedBudget)
                || (inheritedBudget != null
                        && !permitsQuestionBudget(task, inheritedBudget, false, minimum, inheritedBudget)))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
    }

    private void requireQuestionBudget(TrainingTask task, long minimumTokens) {
        if (!permitsQuestionBudget(task, task.budget(), true, minimumTokens, null))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
    }

    private TrainingExecution confirmation(
            TrainingTask task,
            UUID requestId,
            TrainingRequestIdentity.Canonical identity,
            String action,
            TrainingKnowledgePoint point,
            TrainingTurn retained,
            Long priorBinding,
            TrainingExecution inherited) {
        OffsetDateTime now = executions.databaseTime();
        long version = task.stateVersion() + 1;
        boolean revision = "CONFIRM_PLAN_REVISION".equals(action);
        tools.jackson.databind.node.ObjectNode result = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()));
        if (retained == null) {
            TrainingContinuation continuation =
                    new TrainingContinuation(point.planVersion(), point.moduleId(), point.id(), null, null);
            result.set("continuation", JSON.valueToTree(continuation));
            if (revision) result.put("continuationSchemaVersion", 2);
        } else {
            result.putObject("binding")
                    .put("schemaVersion", 1)
                    .put("planVersion", point.planVersion())
                    .put("moduleId", point.moduleId())
                    .put("pointId", point.id())
                    .put("pointKey", point.pointKey().toString())
                    .put("stateVersion", version);
        }
        if (revision || retained == null) {
            TrainingPositionChange.record(
                    result, task, point.planVersion(), point.moduleId(), point.id(), null, version, priorBinding);
        }
        long executionId = tasks.nextId();
        if (inherited != null) result.put("sourceExecutionId", inherited.id());
        String budget = inherited == null
                ? TrainingBudget.initialExecution(executionId)
                : TrainingCallBudget.retire(tasks, executions, task, inherited);
        TrainingExecution row = new TrainingExecution(
                executionId,
                task.id(),
                task.ownerUserId(),
                retained == null ? null : retained.id(),
                requestId,
                identity.fingerprint(),
                action,
                retained == null ? TrainingExecutionStatus.PENDING : TrainingExecutionStatus.SUCCESS,
                version,
                retained == null ? "GENERATING_FIRST_QUESTION" : "FINISHED",
                0L,
                inherited == null ? null : inherited.id(),
                task.sourceMode(),
                identity.input(),
                result.toString(),
                inherited == null ? null : inherited.modelUsage(),
                budget,
                0,
                inherited == null ? 0 : inherited.recoveryCount(),
                inherited == null ? now.plusSeconds(900) : inherited.deadlineAt(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                retained == null ? null : now,
                retained == null ? null : now);
        if (retained == null) TrainingAdmission.insertContinuation(executions, row);
        else executions.insertSynchronousResult(row);
        tools.jackson.databind.node.ObjectNode event = JSON.createObjectNode();
        event.putArray("events").addObject().put("type", "PLAN_CONFIRMED").put("planVersion", point.planVersion());
        executions.saveExecutionEvent(task.ownerUserId(), task.id(), row.id(), 0, event.toString(), false);
        if (retained == null) {
            dispatch.afterCommit(row.id());
            return row;
        }
        return executions.findExecution(task.ownerUserId(), row.id()).orElseThrow();
    }

    public TrainingWorker.StepResult result(TrainingExecution generation, TrainingTurn question) {
        String patch = JSON.createObjectNode()
                .put("deliveredTurnId", question.id())
                .put("deliveredSourceMode", question.actualSourceMode())
                .toString();
        return new TrainingWorker.StepResult(
                "FINISHED", patch, true, task -> writeQuestion(generation, task, question));
    }

    TrainingWorker.StepResult result(
            TrainingExecution generation,
            Position expected,
            TrainingQuestionCandidate candidate,
            TrainingLocalContext.Context sources,
            TrainingContextBuilder.Prepared prepared) {
        long id = tasks.nextId();
        String patch = JSON.createObjectNode()
                .put("deliveredTurnId", id)
                .put("deliveredSourceMode", sources == null ? "GENERAL" : "LOCAL")
                .toString();
        return new TrainingWorker.StepResult("FINISHED", patch, true, task -> {
            Position current = position(task);
            if (!isFirstQuestion(generation)
                    || !current.equals(expected)
                    || !TrainingContinuation.matches(task, generation, turns.currentTurnId(task))
                    || !task.sourceMode().equals(generation.actualSourceMode())
                    || ("LOCAL".equals(task.sourceMode()) && sources == null && !general(task, current.point()))
                    || ("GENERAL".equals(task.sourceMode()) && sources != null)) throw TrainingPlanService.ineligible();
            List<TrainingLocalContext.Evidence> inherited =
                    new java.util.ArrayList<>(planService.requirePlanSource(task, task.activePlanVersion(), true));
            inherited.addAll(prepared.sources());
            inherited = TrainingLocalContext.distinctDependencies(inherited);
            candidate.requireEvidence(sources);
            ObjectNode evidence = JSON.createObjectNode().put("schemaVersion", 1);
            if (sources != null) {
                local.orElseThrow().verifyEvidence(sources.snapshot(), sources.evidence());
                evidence.put("snapshotHash", sources.snapshot().snapshotHash());
                List<TrainingLocalContext.Evidence> actual =
                        TrainingLocalContext.distinctDependencies(sources.evidence());
                evidence.set(
                        "derivedDependencies",
                        JSON.valueToTree(inherited.stream()
                                .filter(item -> !actual.contains(item))
                                .toList()));
            }
            evidence.set("actualEvidence", JSON.valueToTree(sources == null ? List.of() : sources.evidence()));
            if (sources == null && "LOCAL".equals(task.sourceMode())) {
                evidence.put("actualSourceMode", "GENERAL");
                evidence.set("sourceDependencies", JSON.valueToTree(inherited));
            }
            evidence.set("citedEvidenceIds", JSON.valueToTree(candidate.evidenceIds()));
            if (sources != null) evidence.set("matchedEvidence", JSON.valueToTree(sources.matched()));
            prepared.record(evidence);
            if (candidate.claims() != null) evidence.set("claims", candidate.claims());
            ObjectNode question = JSON.createObjectNode()
                    .put("schemaVersion", 1)
                    .put("question", candidate.question())
                    .put("questionType", "OPEN_ENDED")
                    .put("difficulty", current.difficulty())
                    .put("generationMode", "INITIAL")
                    .put("referenceExplanation", candidate.referenceExplanation());
            question.set("expectedKeyPoints", JSON.valueToTree(candidate.expectedKeyPoints()));
            question.set("commonMisconceptions", JSON.valueToTree(candidate.commonMisconceptions()));
            question.set("evidenceIds", JSON.valueToTree(candidate.evidenceIds()));
            TrainingTurn turn = new TrainingTurn(
                    id,
                    task.id(),
                    turns.nextSequence(task.ownerUserId(), task.id()),
                    current.plan().version(),
                    current.module().id(),
                    current.point().id(),
                    current.point().pointKey(),
                    null,
                    null,
                    TrainingTurnStatus.WAITING_ANSWER,
                    1,
                    sources == null ? "GENERAL" : "LOCAL",
                    question.toString(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    evidence.toString(),
                    null,
                    null,
                    null,
                    executions.databaseTime(),
                    null,
                    null);
            writeQuestion(generation, task, turn);
        });
    }

    private void writeQuestion(TrainingExecution generation, TrainingTask task, TrainingTurn question) {
        if ("LOCAL".equals(task.sourceMode()) && "GENERAL".equals(question.actualSourceMode())) {
            TrainingGeneralAuthorization.require(
                    executions, task, position(task).point());
            local.orElseThrow().questionDependencies(task, question);
        }
        boolean parentMatches =
                switch (generation.currentStep()) {
                    case "GENERATING_FIRST_QUESTION" -> turns.currentTurnId(task) == null
                            && question.parentTurnId() == null;
                    case "GENERATING_QUESTION" -> question.parentTurnId() == null
                            && TrainingContinuation.matches(task, generation, turns.currentTurnId(task));
                    case "GENERATING_FOLLOW_UP" -> Objects.equals(turns.currentTurnId(task), question.parentTurnId())
                            && question.parentTurnId() != null;
                    default -> false;
                };
        if (!parentMatches
                || !task.id().equals(question.taskId())
                || !Objects.equals(task.activePlanVersion(), question.planVersion())
                || !Objects.equals(task.currentModuleId(), question.moduleId())
                || !Objects.equals(task.currentPointId(), question.pointId())
                || question.status() != TrainingTurnStatus.WAITING_ANSWER
                || question.userAnswer() != null
                || question.assessment() != null) {
            throw new IllegalStateException("Training question position has changed");
        }
        JsonNode continuation = generation.result() == null
                ? null
                : JSON.readTree(generation.result()).path("decisionContinuation");
        if (continuation != null && continuation.isObject()) {
            if (!"PENDING".equals(continuation.path("status").asText())
                    || !question.pointKey()
                            .toString()
                            .equals(continuation.path("targetPointKey").asText())
                    || question.schemaVersion() != 2) throw TrainingPlanService.ineligible();
            int count = 0;
            Long parent = question.parentTurnId();
            while (parent != null) {
                if (++count > 3) throw TrainingPlanService.ineligible();
                TrainingTurn previous =
                        turns.findTurn(task.ownerUserId(), parent).orElseThrow(TrainingPlanService::ineligible);
                if (!task.id().equals(previous.taskId())
                        || !question.pointKey().equals(previous.pointKey())
                        || previous.sequence() >= question.sequence()) throw TrainingPlanService.ineligible();
                parent = previous.parentTurnId();
            }
        }
        assessmentAllowance.require(task, question.pointKey());
        turns.insertQuestion(task.ownerUserId(), question);
        tasks.moveToQuestion(task, question.id());
    }

    public record EvidenceView(
            Source source, String content, String headingPath, Integer sourceStart, Integer sourceEnd) {}

    /** 短引用仅在指定题目或评价修订的交付快照内有效。 */
    @Transactional
    public Optional<EvidenceView> turnEvidence(
            long owner, long taskId, long turnId, String revisionId, String citation) {
        TrainingLocalAccess.Locked locked =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTurn turn = turns.lockOwned(owner, taskId, turnId).orElseThrow(TrainingPlanService::ineligible);
        if (!locked.sourceAvailable() || !"LOCAL".equals(turn.actualSourceMode())) return Optional.empty();
        try {
            TrainingTask task = locked.task();
            planService.requireHistoricalPlanSource(task, turn.planVersion());
            local.orElseThrow().verifyQuestionHistory(task, turn.evidence());
            if (revisionId == null)
                return cited(
                        task,
                        JSON.readTree(turn.evidence()),
                        JSON.readTree(turn.question()).path("evidenceIds"),
                        citation);
            if (turn.assessment() == null) return Optional.empty();
            for (JsonNode revision : JSON.readTree(turn.assessment()).path("revisions")) {
                if (!revisionId.equals(revision.path("revisionId").asText())) continue;
                local.orElseThrow().historicalRevisionDependencies(task, revision);
                return cited(
                        task,
                        revision.path("evidenceAudit"),
                        revision.path("grounding").path("evidenceIds"),
                        citation);
            }
        } catch (TrainingAdmission.Rejected failure) {
            if (failure.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw failure;
        }
        return Optional.empty();
    }

    @Transactional
    public Optional<EvidenceView> explanationEvidence(long owner, long taskId, long executionId, String citation) {
        TrainingLocalAccess.Locked locked =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingExecution execution =
                executions.lockOwned(owner, taskId, executionId).orElseThrow(TrainingPlanService::ineligible);
        if (!locked.sourceAvailable()
                || !"LOCAL".equals(execution.actualSourceMode())
                || execution.status() != TrainingExecutionStatus.SUCCESS
                || execution.result() == null) return Optional.empty();
        JsonNode result = JSON.readTree(execution.result());
        JsonNode audit = result.path("explanationEvidence");
        if ((!result.has("explanation") && result.path("events").isEmpty())
                || !currentExplanation(locked.task(), audit)) return Optional.empty();
        try {
            return cited(locked.task(), audit, audit.path("citedEvidenceIds"), citation);
        } catch (TrainingAdmission.Rejected failure) {
            if (failure.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw failure;
            return Optional.empty();
        }
    }

    private boolean currentExplanation(TrainingTask task, JsonNode audit) {
        return TrainingHistory.currentRevisions(
                audit, (turnId, revisionId) -> turns.lockOwned(task.ownerUserId(), task.id(), turnId)
                        .filter(turn -> turn.assessment() != null)
                        .map(turn -> TrainingAssessmentOutcome.effective(JSON.readTree(turn.assessment())))
                        .filter(revision ->
                                revisionId.equals(revision.path("revisionId").asText()))
                        .isPresent());
    }

    private Optional<EvidenceView> cited(TrainingTask task, JsonNode audit, JsonNode refs, String citation) {
        if (citation == null || !refs.isArray() || !audit.isObject()) return Optional.empty();
        List<TrainingLocalContext.Evidence> actual = local.orElseThrow().verifyQuestionHistory(task, audit.toString());
        if (audit.has("citedEvidenceIds") && !audit.path("citedEvidenceIds").equals(refs)) return Optional.empty();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonNode ref : refs) {
            if (!ref.isTextual()
                    || !ids.add(ref.asText())
                    || actual.stream().filter(e -> e.id().equals(ref.asText())).count() != 1) return Optional.empty();
        }
        if (!ids.contains(citation)) return Optional.empty();
        return actual.stream()
                .filter(e -> e.id().equals(citation))
                .findFirst()
                .map(e -> new EvidenceView(
                        new Source(e.id(), e.knowledgeBaseId(), e.documentId(), e.indexVersionId(), e.chunkId()),
                        e.content(),
                        e.headingPath(),
                        e.sourceStart(),
                        e.sourceEnd()));
    }

    /** 历史成果仍保留；只有授权来源可访问时才投影模型生成正文。 */
    @Transactional
    public Optional<JsonNode> assessmentContent(long owner, long taskId, long turnId, String revisionId) {
        TrainingLocalAccess.Locked locked =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = locked.task();
        TrainingTurn turn = turns.lockOwned(owner, taskId, turnId).orElseThrow(TrainingPlanService::ineligible);
        if (turn.assessment() == null) return Optional.empty();
        for (JsonNode revision : JSON.readTree(turn.assessment()).path("revisions")) {
            if (!revisionId.equals(revision.path("revisionId").asText())) continue;
            if ("LOCAL".equals(task.sourceMode())) {
                if (!locked.sourceAvailable()) return Optional.empty();
                try {
                    local.orElseThrow().historicalRevisionDependencies(task, revision);
                    planService.requireHistoricalPlanSource(task, turn.planVersion());
                    local.orElseThrow().verifyQuestionHistory(task, turn.evidence());
                } catch (TrainingAdmission.Rejected unavailable) {
                    if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
                    return Optional.empty();
                }
            }
            ObjectNode content = ((ObjectNode) revision).deepCopy();
            content.remove(java.util.List.of("sourceDependencies", "evidenceAudit"));
            return Optional.of(content);
        }
        return Optional.empty();
    }

    @Transactional
    public List<JsonNode> assistanceContent(long owner, long taskId, long executionId) {
        TrainingLocalAccess.Locked locked =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = locked.task();
        TrainingExecution execution =
                executions.lockOwned(owner, taskId, executionId).orElseThrow(TrainingPlanService::ineligible);
        if (execution.result() == null || !locked.sourceAvailable()) return List.of();
        JsonNode result = JSON.readTree(execution.result());
        List<JsonNode> content = new java.util.ArrayList<>();
        for (JsonNode event : result.path("events")) {
            if (!"ASSISTANCE".equals(event.path("type").asText())
                    || !currentExplanation(task, event.path("evidenceAudit"))) continue;
            if ("LOCAL".equals(task.sourceMode())) {
                try {
                    local.orElseThrow()
                            .verifyQuestionHistory(
                                    task, event.path("evidenceAudit").toString());
                } catch (TrainingAdmission.Rejected unavailable) {
                    if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
                    continue;
                }
            }
            ObjectNode item = ((ObjectNode) event).deepCopy();
            item.remove("evidenceAudit");
            content.add(item);
        }
        if (result.path("explanation").isObject() && currentExplanation(task, result.path("explanationEvidence"))) {
            try {
                if ("LOCAL".equals(task.sourceMode()))
                    local.orElseThrow()
                            .verifyQuestionHistory(
                                    task, result.path("explanationEvidence").toString());
                content.add(result.path("explanation"));
            } catch (TrainingAdmission.Rejected unavailable) {
                if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
            }
        }
        return List.copyOf(content);
    }

    @Transactional
    public Optional<QuestionView> currentQuestion(long owner, long taskId) {
        TrainingLocalAccess.Locked locked =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = locked.task();
        if (!locked.sourceAvailable()) throw TrainingPlanService.ineligible();
        Long turnId = turns.currentTurnId(task);
        if (turnId == null) return Optional.empty();
        TrainingTurn turn = turns.lockOwned(owner, taskId, turnId).orElseThrow(TrainingPlanService::ineligible);
        if (!turns.isCurrent(task, turn, turn.status())
                || (turn.status() != TrainingTurnStatus.WAITING_ANSWER
                        && turn.status() != TrainingTurnStatus.ANSWERED
                        && turn.status() != TrainingTurnStatus.ASSESSED)) throw TrainingPlanService.ineligible();
        JsonNode question = JSON.readTree(turn.question());
        if (turn.evidence() != null && !currentExplanation(task, JSON.readTree(turn.evidence())))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        if (!question.path("schemaVersion").isIntegralNumber()
                || !question.path("schemaVersion").canConvertToInt()
                || !java.util.Set.of(1, 2)
                        .contains(question.path("schemaVersion").asInt(-1))
                || (question.path("schemaVersion").asInt() == 2
                        && !question.path("verificationTargets").isArray())
                || !question.path("question").isTextual()
                || !question.path("questionType").isTextual()
                || !question.path("difficulty").isTextual()
                || !question.path("generationMode").isTextual()
                || !question.path("evidenceIds").isArray()) throw TrainingPlanService.ineligible();
        List<Source> sources = List.of();
        if ("LOCAL".equals(turn.actualSourceMode())) {
            planService.requireHistoricalPlanSource(task, turn.planVersion());
            sources =
                    local
                            .orElseThrow(TrainingPlanService::ineligible)
                            .verifyQuestionHistory(task, turn.evidence())
                            .stream()
                            .filter(item -> {
                                for (JsonNode id : question.path("evidenceIds"))
                                    if (item.id().equals(id.asText())) return true;
                                return false;
                            })
                            .map(item -> new Source(
                                    item.id(),
                                    item.knowledgeBaseId(),
                                    item.documentId(),
                                    item.indexVersionId(),
                                    item.chunkId()))
                            .toList();
            if (sources.isEmpty()
                    || sources.size() != question.path("evidenceIds").size())
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        } else if (!"GENERAL".equals(turn.actualSourceMode())
                || !question.path("evidenceIds").isEmpty()) {
            throw TrainingPlanService.ineligible();
        } else if ("LOCAL".equals(task.sourceMode())) {
            planService.requireHistoricalPlanSource(task, turn.planVersion());
            local.orElseThrow().verifyQuestionHistory(task, turn.evidence());
        }
        // 用户题目只投影公开字段及经过复核的来源标识。
        return Optional.of(new QuestionView(
                turn.id(),
                question.path("question").asText(),
                question.path("questionType").asText(),
                question.path("difficulty").asText(),
                question.path("generationMode").asText(),
                turn.actualSourceMode(),
                sources));
    }
}
