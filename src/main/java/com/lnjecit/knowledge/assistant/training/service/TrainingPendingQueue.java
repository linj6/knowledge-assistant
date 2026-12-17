package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper.ScanPosition;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingPendingQueue {
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;

    public TrainingPendingQueue(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.turns = turns;
    }

    List<Long> expiredCandidates() {
        return executions.pendingIds(true, 32);
    }

    List<TrainingExecution> candidates(ScanPosition after) {
        return executions.scanCandidates(false, after);
    }

    @Transactional
    public void expire(long id) {
        TrainingExecution locked = lockPending(id);
        if (locked != null) {
            executions.expirePending(locked);
        }
    }

    @Transactional
    public Optional<TrainingExecution> claim(long id, Predicate<TrainingExecution> supports) {
        TrainingExecution candidate = executions.findPending(id);
        if (candidate == null) {
            return Optional.empty();
        }
        TrainingLocalAccess.Locked source =
                localAccess.lock(candidate.ownerUserId(), candidate.taskId()).orElse(null);
        if (source == null) {
            return Optional.empty();
        }
        TrainingExecution locked = executions
                .lockOwned(candidate.ownerUserId(), candidate.taskId(), id)
                .filter(row -> row.status() == TrainingExecutionStatus.PENDING)
                .orElse(null);
        if (locked == null || executions.expirePending(locked)) {
            return Optional.empty();
        }
        TrainingTask task = source.task();
        if (!source.permits(locked)) {
            executions.fail(locked, "LOCAL_SOURCE_UNAVAILABLE");
            return Optional.empty();
        }
        if (task.stateVersion().equals(locked.expectedStateVersion())
                && eligible(task, locked)
                && supports.test(locked)
                && executions.tryClaimPending(locked)) {
            return executions.findExecution(locked.ownerUserId(), id);
        }
        // 领取 SQL 执行前可能刚好越过期限。
        executions.expirePending(locked);
        return Optional.empty();
    }

    private TrainingExecution lockPending(long id) {
        TrainingExecution candidate = executions.findPending(id);
        if (candidate == null
                || tasks.lockOwned(candidate.ownerUserId(), candidate.taskId()).isEmpty()) {
            return null;
        }
        return executions
                .lockOwned(candidate.ownerUserId(), candidate.taskId(), id)
                .filter(row -> row.status() == TrainingExecutionStatus.PENDING)
                .orElse(null);
    }

    boolean eligible(TrainingTask task, TrainingExecution row) {
        return switch (row.currentStep()) {
            case "GENERATING_FIRST_QUESTION" -> "CONFIRM_PLAN".equals(row.action())
                    && TrainingStateRules.canTrain(task, null)
                    && task.currentTurnId() == null
                    && TrainingContinuation.matches(task, row);
            case "ASSESSING_FORMAL_ANSWER" -> "FREE_TEXT".equals(row.action())
                    && currentAnswer(task, row, TrainingTurnStatus.ANSWERED);
            case "GENERATING_FOLLOW_UP" -> ("ANSWER".equals(row.action()) || "FREE_TEXT".equals(row.action()))
                    && TrainingContinuation.matches(task, row)
                    && currentAnswer(task, row, TrainingTurnStatus.ASSESSED);
            case "REPORTING" -> TrainingStateRules.canGenerateReport(task, null)
                    && TrainingContinuation.matches(task, row);
            default -> eligibleAdmission(task, row);
        };
    }

    private boolean eligibleAdmission(TrainingTask task, TrainingExecution row) {
        return switch (row.action()) {
            case "GENERATE_PLAN" -> task.status() == TrainingTaskStatus.PLANNING;
            case "FREE_TEXT" -> TrainingStateRules.canTrain(task, null)
                    && Objects.equals(task.currentTurnId(), row.turnId());
            case "ANSWER" -> currentAnswer(task, row, TrainingTurnStatus.ANSWERED);
            default -> false;
        };
    }

    private boolean currentAnswer(TrainingTask task, TrainingExecution row, TrainingTurnStatus required) {
        return row.turnId() != null
                && turns.lockOwned(task.ownerUserId(), task.id(), row.turnId())
                        .filter(turn -> TrainingStateRules.canOperateOnCurrentTurn(task, null, turn, required))
                        .filter(turn -> executions.continuesAnswer(row, turn.answerExecutionId()))
                        .isPresent();
    }
}
