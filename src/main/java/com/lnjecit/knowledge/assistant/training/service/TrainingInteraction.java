package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 内部训练交互，持久化用户主动操作回执。 */
public final class TrainingInteraction {
    public enum Action {
        CONTINUE,
        SKIP,
        NAVIGATE,
        REANSWER,
        CHALLENGE,
        HINT,
        EXPLAIN,
        QUESTION,
        AUTHORIZE_GENERAL,
        REVOKE_GENERAL
    }

    public record Command(
            long taskId, long stateVersion, Action action, Long pointId, Long turnId, String revisionId, String text) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionRepository executions;
    private final TrainingPlanRepository plans;
    private final TrainingPlanService planService;
    private final java.util.Optional<TrainingLocalContext> local;
    private final TrainingLocalAccess access;
    private final TrainingAssessmentAllowance allowance;
    private final TrainingMasteryRepository mastery;
    private final TrainingDispatch dispatch;
    private final TransactionTemplate transaction;

    TrainingInteraction(
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            java.util.Optional<TrainingLocalContext> local,
            TrainingLocalAccess access,
            TrainingAssessmentAllowance allowance,
            TrainingMasteryRepository mastery,
            TrainingDispatch dispatch,
            org.springframework.transaction.PlatformTransactionManager manager) {
        this.tasks = tasks;
        this.turns = turns;
        this.executions = executions;
        this.plans = plans;
        this.planService = planService;
        this.local = local;
        this.access = access;
        this.allowance = allowance;
        this.mastery = mastery;
        this.dispatch = dispatch;
        this.transaction = new TransactionTemplate(manager);
    }

    public TrainingExecution accept(long owner, UUID requestId, Command command) {
        return transaction.execute(status -> {
            TrainingLocalAccess.Locked locked =
                    access.lock(owner, command.taskId()).orElseThrow(TrainingPlanService::ineligible);
            TrainingTask task = locked.task();
            TrainingRequestIdentity.Canonical identity =
                    TrainingRequestIdentity.canonical(command.action().name(), command);
            TrainingExecution prior = executions.findRequest(owner, task.id(), requestId);
            if (prior != null) {
                if (!prior.requestFingerprint().equals(identity.fingerprint()))
                    throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
                return prior;
            }
            dispatch.requireDynamicOperation();
            if (java.util.Set.of(Action.AUTHORIZE_GENERAL, Action.REVOKE_GENERAL)
                    .contains(command.action())) {
                if (!"LOCAL".equals(task.sourceMode())
                        || task.stateVersion() != command.stateVersion()
                        || executions.findActive(owner, task.id()).isPresent()
                        || !TrainingStateRules.canTrain(task, null)
                        || command.pointId() == null) throw TrainingPlanService.ineligible();
                TrainingKnowledgePoint point = plans.findKnowledgePoint(owner, command.pointId())
                        .filter(item -> task.id().equals(item.taskId())
                                && task.activePlanVersion().equals(item.planVersion()))
                        .orElseThrow(TrainingPlanService::ineligible);
                ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1);
                if (command.action() == Action.AUTHORIZE_GENERAL && !locked.sourceAvailable())
                    throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
                if (command.action() == Action.AUTHORIZE_GENERAL)
                    planService.requirePlanSource(task, task.activePlanVersion(), true);
                TrainingDraftContinuation.record(result, task, executions, plans, turns);
                result.set(
                        "generalAuthorization",
                        TrainingGeneralAuthorization.receipt(point, command.action() == Action.AUTHORIZE_GENERAL));
                tasks.advanceStateVersion(task);
                return receipt(task, requestId, command.action(), null, identity, result, task.stateVersion() + 1);
            }
            if (!locked.sourceAvailable()
                    || task.stateVersion() != command.stateVersion()
                    || executions.findActive(owner, task.id()).isPresent()) throw TrainingPlanService.ineligible();
            if (command.action() == Action.CHALLENGE) return challenge(task, requestId, command, identity);
            if (!TrainingStateRules.canTrain(task, null) || turns.hasUnprocessedAnswer(owner, task.id()))
                throw TrainingPlanService.ineligible();
            if (java.util.Set.of(Action.HINT, Action.EXPLAIN, Action.QUESTION).contains(command.action())) {
                Long currentId = turns.currentTurnId(task);
                boolean hint = command.action() == Action.HINT;
                if (hint && (currentId == null || !Objects.equals(command.turnId(), currentId)))
                    throw TrainingPlanService.ineligible();
                if (command.turnId() != null
                        && command.pointId() != null
                        && !Objects.equals(command.turnId(), currentId)) throw TrainingPlanService.ineligible();
                if (!hasModelBudget(task, TrainingBudget.Node.EXPLAINING))
                    throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
                TrainingTurn turn = currentId == null
                        ? null
                        : turns.lockOwned(owner, task.id(), currentId).orElseThrow(TrainingPlanService::ineligible);
                TrainingTurn targetTurn = command.turnId() == null
                        ? null
                        : turns.lockOwned(owner, task.id(), command.turnId())
                                .orElseThrow(TrainingPlanService::ineligible);
                if (turn != null) requireAssistanceTurn(task, turn);
                if (targetTurn != null && !Objects.equals(currentId, targetTurn.id())) {
                    if (!task.sourceMode().equals(targetTurn.actualSourceMode()))
                        throw TrainingPlanService.ineligible();
                    requireQuestion(task, targetTurn);
                }
                if ("LOCAL".equals(task.sourceMode()))
                    planService.requirePlanSource(task, task.activePlanVersion(), true);
                if (task.currentPointId() == null && command.pointId() == null && targetTurn == null)
                    throw TrainingPlanService.ineligible();
                ObjectNode pending =
                        JSON.createObjectNode().put("schemaVersion", 1).put("continuationSchemaVersion", 2);
                pending.put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()));
                pending.set(
                        "continuation",
                        JSON.valueToTree(new TrainingContinuation(
                                task.activePlanVersion(),
                                task.currentModuleId(),
                                task.currentPointId(),
                                currentId,
                                task.outcomeVersion())));
                ObjectNode explanation = pending.putObject("decisionContinuation")
                        .put("schemaVersion", 1)
                        .put("status", "PENDING")
                        .put("action", command.action().name())
                        .put("focus", command.text());
                if (command.pointId() != null) {
                    TrainingKnowledgePoint target = plans.findKnowledgePoint(owner, command.pointId())
                            .filter(item -> task.id().equals(item.taskId())
                                    && task.activePlanVersion().equals(item.planVersion()))
                            .orElseThrow(TrainingPlanService::ineligible);
                    if (hint && (turn == null || !target.pointKey().equals(turn.pointKey())))
                        throw TrainingPlanService.ineligible();
                    explanation.put("targetType", "KNOWLEDGE_POINT").put("targetId", target.id());
                } else if (targetTurn != null) {
                    explanation.put("targetType", "TURN").put("targetId", targetTurn.id());
                }
                long id = tasks.nextId();
                OffsetDateTime now = executions.databaseTime();
                TrainingExecution run = new TrainingExecution(
                        id,
                        task.id(),
                        owner,
                        currentId,
                        requestId,
                        identity.fingerprint(),
                        command.action().name(),
                        TrainingExecutionStatus.PENDING,
                        task.stateVersion(),
                        "EXPLAINING",
                        0L,
                        null,
                        task.sourceMode(),
                        identity.input(),
                        pending.toString(),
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
                // 用户显式请求新的辅助动作，替代旧的未交付评价续步。
                executions.supersedeAssessmentContinuations(task);
                dispatch.requireSupported(run);
                TrainingAdmission.insertContinuation(executions, run);
                executions.recordInteraction(run, "REQUEST", true);
                dispatch.afterCommit(id);
                return run;
            }
            Movement movement = prepareMovement(task, command);
            movement.result().write().accept(task);
            ObjectNode result = (ObjectNode) JSON.readTree(movement.result().patch());
            if (movement.result().finished())
                return receipt(
                        task,
                        requestId,
                        command.action(),
                        movement.turnId(),
                        identity,
                        result,
                        task.stateVersion() + 1);
            long id = tasks.nextId();
            OffsetDateTime now = executions.databaseTime();
            TrainingExecution run = new TrainingExecution(
                    id,
                    task.id(),
                    owner,
                    null,
                    requestId,
                    identity.fingerprint(),
                    command.action().name(),
                    TrainingExecutionStatus.PENDING,
                    task.stateVersion() + 1,
                    movement.result().nextStep(),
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
            dispatch.requireSupported(run);
            TrainingAdmission.insertContinuation(executions, run);
            executions.recordInteraction(run, "REQUEST", true);
            dispatch.afterCommit(id);
            return run;
        });
    }

    private record Movement(Long turnId, TrainingWorker.StepResult result) {}

    TrainingWorker.StepResult intentMovement(
            TrainingExecution execution, TrainingIntentCandidate.Intent intent, TrainingIntentTargets.Entry target) {
        TrainingTask task = tasks.findTask(execution.ownerUserId(), execution.taskId())
                .orElseThrow(TrainingPlanService::ineligible);
        Long pointId = null;
        Long turnId = null;
        if (target != null) {
            switch (target.type()) {
                case KNOWLEDGE_POINT -> pointId = target.id();
                case MODULE -> pointId = plans
                        .aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                        .orElseThrow(TrainingPlanService::ineligible)
                        .points()
                        .stream()
                        .filter(point -> point.moduleId().equals(target.id()))
                        .findFirst()
                        .orElseThrow(TrainingPlanService::ineligible)
                        .id();
                case TURN -> {
                    TrainingTurn turn = turns.findTurn(task.ownerUserId(), target.turnId())
                            .orElseThrow(TrainingPlanService::ineligible);
                    turnId = turn.id();
                    pointId = plans
                            .aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                            .orElseThrow(TrainingPlanService::ineligible)
                            .points()
                            .stream()
                            .filter(point -> point.pointKey().equals(turn.pointKey()))
                            .findFirst()
                            .orElseThrow(TrainingPlanService::ineligible)
                            .id();
                }
                default -> throw TrainingPlanService.ineligible();
            }
        }
        return prepareMovement(
                        task,
                        new Command(
                                task.id(),
                                task.stateVersion(),
                                Action.valueOf(intent.name()),
                                pointId,
                                turnId,
                                null,
                                null))
                .result();
    }

    private Movement prepareMovement(TrainingTask task, Command command) {
        long owner = task.ownerUserId();
        TrainingExecution first = TrainingDraftContinuation.resolve(task, executions, plans, turns);
        if (!TrainingStateRules.canTrain(task, null)
                || turns.hasUnprocessedAnswer(owner, task.id())
                || (first != null
                        && (command.action() != Action.SKIP
                                || !"LOCAL_INSUFFICIENT_EVIDENCE".equals(first.errorCode()))))
            throw TrainingPlanService.ineligible();
        planService.requirePlanSource(task, task.activePlanVersion(), true);
        TrainingPlanRepository.Aggregate plan = plans.aggregate(owner, task.id(), task.activePlanVersion())
                .orElseThrow(TrainingPlanService::ineligible);
        if (plan.plan().status() != TrainingPlanStatus.CONFIRMED) throw TrainingPlanService.ineligible();
        TrainingKnowledgePoint current = plan.points().stream()
                .filter(p -> p.id().equals(task.currentPointId()))
                .findFirst()
                .orElseThrow(TrainingPlanService::ineligible);
        Long requestedPointId = command.pointId();
        if (requestedPointId == null && command.action() == Action.REANSWER && command.turnId() != null) {
            TrainingTurn historical =
                    turns.findTurn(owner, command.turnId()).orElseThrow(TrainingPlanService::ineligible);
            if (!historical.taskId().equals(task.id())) throw TrainingPlanService.ineligible();
            requestedPointId = plan.points().stream()
                    .filter(point -> point.pointKey().equals(historical.pointKey()))
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible)
                    .id();
        }
        Long pointId = requestedPointId;
        TrainingKnowledgePoint requested = pointId == null
                ? current
                : plan.points().stream()
                        .filter(p -> p.id().equals(pointId))
                        .findFirst()
                        .orElseThrow(TrainingPlanService::ineligible);
        List<TrainingTurn> history = turns.findTurnCandidates(owner, task.id(), 0, task.lastInteractionSequence());
        Long priorBinding =
                turns.currentBinding(task).map(TrainingExecution::id).orElse(null);
        Long currentId = turns.currentTurnId(task);
        boolean skip = command.action() == Action.SKIP;
        boolean repeat = command.action() == Action.REANSWER;
        if (skip && !requested.pointKey().equals(current.pointKey())) throw TrainingPlanService.ineligible();
        int index = plan.points().indexOf(current);
        TrainingKnowledgePoint following = skip
                ? plan.points().stream()
                        .skip(index + 1L)
                        .filter(point -> !processed(task, point))
                        .findFirst()
                        .orElse(null)
                : null;
        boolean lastSkip = skip && following == null;
        TrainingKnowledgePoint target = skip && !lastSkip ? following : requested;
        if ((skip && processed(task, current)) || (!lastSkip && processed(task, target)))
            throw TrainingPlanService.ineligible();
        TrainingTurn selected;
        if (repeat) {
            TrainingTurn source = history.stream()
                    .filter(turn -> Objects.equals(command.turnId(), turn.id()))
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!source.pointKey().equals(target.pointKey())
                    || source.status() != TrainingTurnStatus.ASSESSED
                    || !task.sourceMode().equals(source.actualSourceMode())) throw TrainingPlanService.ineligible();
            requireQuestion(task, source);
            allowance.require(task, target.pointKey());
            ObjectNode question = (ObjectNode) JSON.readTree(source.question());
            question.put("generationMode", "REANSWER");
            if (question.path("schemaVersion").asInt() == 2) question.putArray("verificationTargets");
            String selectedEvidence = source.evidence();
            if ("LOCAL".equals(task.sourceMode())) {
                java.util.List<TrainingLocalContext.Evidence> inherited =
                        new java.util.ArrayList<>(planService.requirePlanSource(task, source.planVersion(), true));
                inherited.addAll(local.orElseThrow().questionDependencies(task, source));
                ObjectNode audit = (ObjectNode) JSON.readTree(selectedEvidence);
                audit.set(
                        "derivedDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(inherited)));
                selectedEvidence = audit.toString();
            }
            selected = new TrainingTurn(
                    tasks.nextId(),
                    task.id(),
                    turns.nextSequence(owner, task.id()),
                    task.activePlanVersion(),
                    target.moduleId(),
                    target.id(),
                    target.pointKey(),
                    null,
                    source.id(),
                    TrainingTurnStatus.WAITING_ANSWER,
                    source.schemaVersion(),
                    source.actualSourceMode(),
                    question.toString(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    selectedEvidence,
                    null,
                    null,
                    null,
                    executions.databaseTime(),
                    null,
                    null);
        } else {
            selected = lastSkip
                    ? null
                    : history.stream()
                            .filter(turn -> turn.pointKey().equals(target.pointKey())
                                    && turn.status() == TrainingTurnStatus.WAITING_ANSWER
                                    && (task.sourceMode().equals(turn.actualSourceMode())
                                            || "LOCAL".equals(task.sourceMode())
                                                    && "GENERAL".equals(turn.actualSourceMode())))
                            .max(java.util.Comparator.comparing(TrainingTurn::sequence))
                            .orElse(null);
        }
        if (selected != null) requireQuestion(task, selected);
        boolean needsQuestion = selected == null && !lastSkip;
        boolean canGenerate =
                allowance.canAssess(task, target.pointKey()) && hasModelBudget(task, TrainingBudget.Node.QUESTIONING);
        if (needsQuestion && !canGenerate && !skip) {
            allowance.require(task, target.pointKey());
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        }
        boolean generate = needsQuestion && canGenerate;
        Long delivered = selected == null ? null : selected.id();
        Long physical =
                selected != null && selected.planVersion().equals(task.activePlanVersion()) ? selected.id() : null;
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1);
        if (skip) result.put("skippedPointKey", current.pointKey().toString());
        if (needsQuestion && !generate) result.put("nextAction", "WAIT_USER");
        if (generate) {
            result.put("continuationSchemaVersion", 2);
            result.set(
                    "continuation",
                    JSON.valueToTree(new TrainingContinuation(
                            task.activePlanVersion(),
                            target.moduleId(),
                            target.id(),
                            null,
                            task.outcomeVersion() + (skip ? 1 : 0))));
            result.putObject("decisionContinuation")
                    .put("schemaVersion", 1)
                    .put("status", "PENDING")
                    .put("action", "NEW_QUESTION")
                    .put("targetPointKey", target.pointKey().toString())
                    .put("difficulty", currentDifficulty(task, target, history))
                    .put("focus", target.objective());
        } else if (selected != null) {
            result.put("deliveredTurnId", delivered);
            if (physical == null)
                result.putObject("binding")
                        .put("schemaVersion", 1)
                        .put("planVersion", task.activePlanVersion())
                        .put("moduleId", target.moduleId())
                        .put("pointId", target.id())
                        .put("pointKey", target.pointKey().toString())
                        .put("stateVersion", task.stateVersion() + 1)
                        .put("turnId", delivered);
        }
        TrainingPositionChange.record(
                result,
                task,
                task.activePlanVersion(),
                target.moduleId(),
                target.id(),
                physical,
                task.stateVersion() + 1,
                priorBinding);
        return new Movement(
                delivered,
                new TrainingWorker.StepResult(
                        generate ? "GENERATING_QUESTION" : "FINISHED", result.toString(), !generate, locked -> {
                            if (!Objects.equals(locked.stateVersion(), task.stateVersion())
                                    || !history.equals(turns.findTurnCandidates(
                                            owner, task.id(), 0, locked.lastInteractionSequence()))
                                    || turns.hasUnprocessedAnswer(owner, task.id()))
                                throw TrainingPlanService.ineligible();
                            planService.requirePlanSource(locked, locked.activePlanVersion(), true);
                            if (selected != null) requireQuestion(locked, selected);
                            if (skip) {
                                if (currentId != null)
                                    turns.findTurn(owner, currentId)
                                            .filter(t -> t.status() == TrainingTurnStatus.WAITING_ANSWER)
                                            .ifPresent(t -> turns.finishUnanswered(
                                                    owner, task.id(), t.id(), TrainingTurnStatus.SKIPPED));
                                mastery.markSkipped(owner, task.id(), current.pointKey());
                            }
                            if (repeat) turns.insertQuestion(owner, selected);
                            // 合法位置操作取代尚未交付的评价续步，与位置变更一并提交。
                            executions.supersedeAssessmentContinuations(locked);
                            tasks.moveTrainingPosition(locked, target.moduleId(), target.id(), physical, skip);
                        }));
    }

    private void requireAssistanceTurn(TrainingTask task, TrainingTurn turn) {
        if ((!java.util.Set.of(TrainingTurnStatus.WAITING_ANSWER, TrainingTurnStatus.ASSESSED)
                        .contains(turn.status())
                && !turns.isAbandonedAssessment(task.ownerUserId(), turn))) throw TrainingPlanService.ineligible();
        requireQuestion(task, turn);
    }

    private void requireQuestion(TrainingTask task, TrainingTurn turn) {
        if ("LOCAL".equals(task.sourceMode())) {
            planService.requirePlanSource(task, turn.planVersion(), true);
            local.orElseThrow().questionDependencies(task, turn);
        }
    }

    private boolean processed(TrainingTask task, TrainingKnowledgePoint point) {
        return mastery.findMastery(task.ownerUserId(), task.id(), point.pointKey())
                .map(row -> java.util.Set.of("COMPLETED", "SKIPPED").contains(row.trainingStatus()))
                .orElse(false);
    }

    private static boolean hasModelBudget(TrainingTask task, TrainingBudget.Node node) {
        if (task.budget() == null || !TrainingBudget.hasLedger(task.budget())) return false;
        TrainingBudget budget = TrainingBudget.readTask(task.budget());
        return budget.remaining(TrainingBudget.Resource.CHAT) > 0
                && budget.remaining(TrainingBudget.Resource.TOKENS) > node.output;
    }

    private static String currentDifficulty(
            TrainingTask task, TrainingKnowledgePoint target, List<TrainingTurn> history) {
        TrainingTurn latest = history.stream()
                .filter(turn -> target.pointKey().equals(turn.pointKey()))
                .max(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence))
                .orElse(null);
        if (latest != null) {
            if (latest.assessment() != null) {
                JsonNode revisions = JSON.readTree(latest.assessment()).path("revisions");
                if (revisions.isArray() && !revisions.isEmpty()) {
                    JsonNode difficulty =
                            revisions.get(revisions.size() - 1).path("decision").path("difficulty");
                    if (difficulty.isTextual()) return TrainingInput.difficulty(difficulty.asText());
                }
            }
            JsonNode difficulty = JSON.readTree(latest.question()).path("difficulty");
            if (difficulty.isTextual()) return TrainingInput.difficulty(difficulty.asText());
        }
        return TrainingInput.difficulty(
                task.initialDifficulty() == null ? target.recommendedDifficulty() : task.initialDifficulty());
    }

    private TrainingExecution challenge(
            TrainingTask task, UUID requestId, Command command, TrainingRequestIdentity.Canonical identity) {
        TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), Objects.requireNonNull(command.turnId()))
                .orElseThrow(TrainingPlanService::ineligible);
        if (!TrainingStateRules.canCorrectHistory(task, null, turn)
                || !task.sourceMode().equals(turn.actualSourceMode())
                || turn.assessment() == null
                || command.revisionId() == null) throw TrainingPlanService.ineligible();
        requireQuestion(task, turn);
        JsonNode current = TrainingAssessmentOutcome.effective(JSON.readTree(turn.assessment()));
        if (current == null
                || !command.revisionId().equals(current.path("revisionId").asText()))
            throw TrainingPlanService.ineligible();
        boolean found = false;
        for (JsonNode revision : JSON.readTree(turn.assessment()).path("revisions")) {
            if (command.revisionId().equals(revision.path("revisionId").asText())) {
                if ("LOCAL".equals(task.sourceMode())) local.orElseThrow().revisionDependencies(task, revision);
                found = true;
            }
        }
        if (!found) throw TrainingPlanService.ineligible();
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1);
        result.putObject("challenge")
                .put("schemaVersion", 1)
                .put("status", "PENDING_REVIEW")
                .put("turnId", turn.id().toString())
                .put("revisionId", command.revisionId())
                .put("text", TrainingInput.text(command.text(), 8000, true, false));
        return receipt(task, requestId, command.action(), turn.id(), identity, result, task.stateVersion());
    }

    private TrainingExecution receipt(
            TrainingTask task,
            UUID requestId,
            Action action,
            Long turn,
            TrainingRequestIdentity.Canonical identity,
            ObjectNode result,
            long version) {
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        TrainingExecution row = new TrainingExecution(
                id,
                task.id(),
                task.ownerUserId(),
                turn,
                requestId,
                identity.fingerprint(),
                action.name(),
                TrainingExecutionStatus.SUCCESS,
                version,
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
        executions.recordInteraction(row, action.name(), true);
        return executions.findExecution(task.ownerUserId(), id).orElseThrow();
    }
}
