package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingRecovery {
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingPendingQueue queue;

    TrainingRecovery(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingPendingQueue queue) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.queue = queue;
    }

    @Transactional
    public boolean maintain(long id) {
        return inspect(id, false, row -> true).isPresent();
    }

    @Transactional
    public Optional<TrainingExecution> recover(long id, Predicate<TrainingExecution> supports) {
        return inspect(id, true, supports);
    }

    private Optional<TrainingExecution> inspect(long id, boolean claim, Predicate<TrainingExecution> supports) {
        TrainingExecution candidate = executions.findMaintenanceCandidate(id);
        if (candidate == null) {
            return Optional.empty();
        }
        long owner = candidate.ownerUserId();
        long taskId = candidate.taskId();
        // 换代重新获取来源资格，不沿用旧代次的验证结果。
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElse(null);
        if (source == null) {
            return Optional.empty();
        }
        TrainingTask task = source.task();
        TrainingExecution row = executions.lockOwned(owner, taskId, id).orElse(null);
        if (row == null) {
            return Optional.empty();
        }
        OffsetDateTime now = executions.databaseTime();
        if (row.status() == TrainingExecutionStatus.CANCEL_REQUESTED) {
            if (!now.isBefore(row.cancelRequestedAt().plusSeconds(60))) {
                // 取消清理期限结束时保守结转未决消耗。
                TrainingCallBudget.retire(tasks, executions, task, row);
                executions.transition(row, TrainingExecutionStatus.CANCELLED);
            }
            return Optional.empty();
        }
        if (row.status() != TrainingExecutionStatus.RUNNING
                || row.runDeadlineAt() == null
                || now.isBefore(row.runDeadlineAt())) {
            return Optional.empty();
        }
        if (!now.isBefore(row.deadlineAt())) {
            TrainingCallBudget.retire(tasks, executions, task, row);
            executions.fail(row, "DEADLINE_EXCEEDED");
        } else if (row.recoveryCount() >= 1) {
            TrainingCallBudget.retire(tasks, executions, task, row);
            executions.fail(row, "RECOVERY_EXHAUSTED");
        } else if (!queue.permitsExecution(row)) {
            // 无处理器的历史组合不消耗恢复次数，沿原固定期限收敛。
            return Optional.empty();
        } else if (!row.expectedStateVersion().equals(task.stateVersion()) || !queue.eligible(task, row)) {
            TrainingCallBudget.retire(tasks, executions, task, row);
            executions.fail(row, "CONTINUATION_INVALID");
        } else if (!source.permits(row)) {
            TrainingCallBudget.retire(tasks, executions, task, row);
            executions.fail(row, "LOCAL_SOURCE_UNAVAILABLE");
        } else if (claim) {
            if (!supports.test(row)) {
                return Optional.empty();
            }
            executions.claim(row);
            return queue.pinRetrievalStrategy(
                    task, executions.findExecution(owner, id).orElseThrow());
        } else {
            return Optional.of(row);
        }
        return Optional.empty();
    }
}
