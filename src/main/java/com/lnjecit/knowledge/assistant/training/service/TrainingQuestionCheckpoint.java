package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class TrainingQuestionCheckpoint {
    public record Confirmation(long stateVersion, int planVersion, long draftRevision, long moduleId, long pointId) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingPlanRepository plans;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingAssessmentAllowance assessmentAllowance;

    TrainingQuestionCheckpoint(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingDispatch dispatch,
            TrainingAssessmentAllowance assessmentAllowance) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.plans = plans;
        this.turns = turns;
        this.executions = executions;
        this.dispatch = dispatch;
        this.assessmentAllowance = assessmentAllowance;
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
        plans.confirm(owner, taskId, request.planVersion(), request.draftRevision());
        tasks.activateFirstPlan(task, request.planVersion(), request.moduleId(), request.pointId());
        OffsetDateTime now = executions.databaseTime();
        TrainingContinuation continuation =
                new TrainingContinuation(request.planVersion(), request.moduleId(), request.pointId(), null, null);
        tools.jackson.databind.node.ObjectNode result = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()));
        result.set("continuation", JSON.valueToTree(continuation));
        long executionId = tasks.nextId();
        TrainingExecution row = new TrainingExecution(
                executionId,
                taskId,
                owner,
                null,
                requestId,
                identity.fingerprint(),
                "CONFIRM_PLAN",
                TrainingExecutionStatus.PENDING,
                task.stateVersion() + 1,
                "GENERATING_FIRST_QUESTION",
                0L,
                null,
                task.sourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(executionId),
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
        dispatch.afterCommit(row.id());
        return row;
    }

    public TrainingWorker.StepResult result(TrainingExecution generation, TrainingTurn question) {
        String patch =
                JSON.createObjectNode().put("deliveredTurnId", question.id()).toString();
        return new TrainingWorker.StepResult("FINISHED", patch, true, task -> {
            boolean parentMatches =
                    switch (generation.currentStep()) {
                        case "GENERATING_FIRST_QUESTION" -> task.currentTurnId() == null
                                && question.parentTurnId() == null;
                        case "GENERATING_FOLLOW_UP" -> Objects.equals(task.currentTurnId(), question.parentTurnId())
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
            assessmentAllowance.require(task, question.pointKey());
            turns.insertQuestion(task.ownerUserId(), question);
            tasks.moveToQuestion(task, question.id());
        });
    }
}
