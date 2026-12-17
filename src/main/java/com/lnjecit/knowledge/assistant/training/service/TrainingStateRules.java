package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.time.OffsetDateTime;
import java.util.Objects;

public final class TrainingStateRules {
    private TrainingStateRules() {}

    public static boolean canTransitionTask(TrainingTaskStatus from, TrainingTaskStatus to) {
        return switch (from) {
            case PLANNING -> to == TrainingTaskStatus.PLAN_REVIEW || to == TrainingTaskStatus.CANCELLED;
            case PLAN_REVIEW -> to == TrainingTaskStatus.TRAINING || to == TrainingTaskStatus.CANCELLED;
            case TRAINING -> to == TrainingTaskStatus.PAUSED || to == TrainingTaskStatus.FINISHING;
            case PAUSED -> to == TrainingTaskStatus.TRAINING || to == TrainingTaskStatus.FINISHING;
            case FINISHING -> to == TrainingTaskStatus.COMPLETED;
            case COMPLETED, CANCELLED -> false;
        };
    }

    public static boolean canTransitionTurn(TrainingTurnStatus from, TrainingTurnStatus to) {
        return switch (from) {
            case WAITING_ANSWER -> to == TrainingTurnStatus.ANSWERED
                    || to == TrainingTurnStatus.SKIPPED
                    || to == TrainingTurnStatus.CLOSED;
            case ANSWERED -> to == TrainingTurnStatus.ASSESSED;
            case ASSESSED, SKIPPED, CLOSED -> false;
        };
    }

    public static boolean canTransitionExecution(TrainingExecutionStatus from, TrainingExecutionStatus to) {
        return switch (from) {
            case PENDING -> to == TrainingExecutionStatus.RUNNING
                    || to == TrainingExecutionStatus.FAILED
                    || to == TrainingExecutionStatus.CANCELLED;
            case RUNNING -> to == TrainingExecutionStatus.SUCCESS
                    || to == TrainingExecutionStatus.FAILED
                    || to == TrainingExecutionStatus.CANCEL_REQUESTED;
            case CANCEL_REQUESTED -> to == TrainingExecutionStatus.CANCELLED;
            case SUCCESS, FAILED, CANCELLED -> false;
        };
    }

    public static boolean permitsActiveExecution(TrainingTaskStatus task, TrainingExecutionStatus execution) {
        return switch (execution) {
            case PENDING, RUNNING -> task != TrainingTaskStatus.PAUSED && task != TrainingTaskStatus.CANCELLED;
            case CANCEL_REQUESTED, SUCCESS, FAILED, CANCELLED -> true;
        };
    }

    public static boolean canTrain(TrainingTask task, TrainingExecution active) {
        return active == null
                && task.status() == TrainingTaskStatus.TRAINING
                && task.activePlanVersion() != null
                && task.currentModuleId() != null
                && task.currentPointId() != null;
    }

    public static boolean canOperateOnCurrentTurn(
            TrainingTask task, TrainingExecution active, TrainingTurn turn, TrainingTurnStatus required) {
        return canTrain(task, active)
                && turn.status() == required
                && task.id().equals(turn.taskId())
                && task.activePlanVersion().equals(turn.planVersion())
                && task.currentModuleId().equals(turn.moduleId())
                && task.currentPointId().equals(turn.pointId())
                && Objects.equals(task.currentTurnId(), turn.id());
    }

    public static boolean canAdjustPlan(TrainingTask task, TrainingExecution active) {
        return active == null
                && (task.status() == TrainingTaskStatus.PLAN_REVIEW
                        || (task.status() == TrainingTaskStatus.TRAINING && task.activePlanVersion() != null));
    }

    public static boolean canCorrectHistory(TrainingTask task, TrainingExecution active, TrainingTurn turn) {
        return active == null
                && (task.status() == TrainingTaskStatus.TRAINING || task.status() == TrainingTaskStatus.COMPLETED)
                && task.id().equals(turn.taskId())
                && turn.status() == TrainingTurnStatus.ASSESSED;
    }

    public static boolean canGenerateReport(TrainingTask task, TrainingExecution active) {
        return active == null
                && (task.status() == TrainingTaskStatus.FINISHING || task.status() == TrainingTaskStatus.COMPLETED);
    }

    public static boolean canWriteWorkerResult(
            TrainingTask task,
            TrainingExecution execution,
            long runVersion,
            long stateVersion,
            String step,
            OffsetDateTime now) {
        return execution.status() == TrainingExecutionStatus.RUNNING
                && permitsActiveExecution(task.status(), execution.status())
                && task.id().equals(execution.taskId())
                && task.ownerUserId().equals(execution.ownerUserId())
                && task.stateVersion() == stateVersion
                && execution.expectedStateVersion() == stateVersion
                && execution.runVersion() == runVersion
                && execution.currentStep().equals(step)
                && execution.runDeadlineAt() != null
                && now.isBefore(execution.runDeadlineAt())
                && now.isBefore(execution.deadlineAt());
    }
}
