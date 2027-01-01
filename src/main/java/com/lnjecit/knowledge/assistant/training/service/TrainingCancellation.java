package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class TrainingCancellation {
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingCancellationSignals signals;
    private final TrainingRetry retry;

    TrainingCancellation(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingCancellationSignals signals,
            TrainingRetry retry) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.signals = signals;
        this.retry = retry;
    }

    @Transactional
    public void cancel(long owner, long taskId, long executionId) {
        tasks.lockOwned(owner, taskId).orElseThrow();
        request(executions.lockOwned(owner, taskId, executionId).orElseThrow());
    }

    @Transactional
    public void cancel(long owner, long taskId, long executionId, long version) {
        lock(owner, taskId, version);
        TrainingExecution row = executions.lockOwned(owner, taskId, executionId).orElseThrow();
        if (row.status() != TrainingExecutionStatus.PENDING && row.status() != TrainingExecutionStatus.RUNNING)
            throw TrainingPlanService.ineligible();
        request(row);
    }

    @Transactional
    public void acknowledge(TrainingExecution generation) {
        long owner = generation.ownerUserId();
        long taskId = generation.taskId();
        TrainingTask task = tasks.lockOwned(owner, taskId).orElseThrow();
        executions
                .lockOwned(owner, taskId, generation.id())
                .filter(row -> row.status() == TrainingExecutionStatus.CANCEL_REQUESTED
                        && row.runVersion().equals(generation.runVersion()))
                .ifPresent(row -> {
                    TrainingCallBudget.retire(tasks, executions, task, row);
                    executions.transition(row, TrainingExecutionStatus.CANCELLED);
                });
    }

    @Transactional
    public void pause(long owner, long taskId, long version) {
        stop(owner, taskId, version, TrainingTaskStatus.PAUSED);
    }

    @Transactional
    public void cancelTask(long owner, long taskId, long version) {
        stop(owner, taskId, version, TrainingTaskStatus.CANCELLED);
    }

    @Transactional
    public void resume(long owner, long taskId, long version) {
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        resumeLocked(owner, taskId, version);
        retry.continueIfEligibleAfterResume(tasks.findTask(owner, taskId).orElseThrow(), source.sourceAvailable());
    }

    @Transactional
    public TrainingExecution resumeAndRetry(
            long owner, long taskId, long version, java.util.UUID requestId, long executionId) {
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = source.task();
        TrainingRetry.Request request = new TrainingRetry.Request(executionId, version + 1);
        if (executions.findRequest(owner, taskId, requestId) != null) {
            return retry.retryLocked(task, requestId, request, true, source.sourceAvailable());
        }
        resumeLocked(owner, taskId, version);
        return retry.retryLocked(
                tasks.findTask(owner, taskId).orElseThrow(), requestId, request, true, source.sourceAvailable());
    }

    private void resumeLocked(long owner, long taskId, long version) {
        TrainingTask task = lock(owner, taskId, version);
        if (task.status() != TrainingTaskStatus.PAUSED
                || executions.findActive(owner, taskId).isPresent()) {
            throw TrainingPlanService.ineligible();
        }
        // 保留持久位置、原答及旧执行中的续步。
        tasks.transition(task, TrainingTaskStatus.TRAINING);
    }

    private void stop(long owner, long taskId, long version, TrainingTaskStatus next) {
        TrainingTask task = lock(owner, taskId, version);
        executions
                .findActive(owner, taskId)
                .flatMap(row -> executions.lockOwned(owner, taskId, row.id()))
                .ifPresent(this::request);
        tasks.transition(task, next);
    }

    private TrainingTask lock(long owner, long taskId, long version) {
        TrainingTask task = tasks.lockOwned(owner, taskId).orElseThrow();
        if (task.stateVersion() != version) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.STALE_STATE);
        }
        return task;
    }

    private void request(TrainingExecution row) {
        switch (row.status()) {
            case PENDING -> executions.transition(row, TrainingExecutionStatus.CANCELLED);
            case RUNNING -> {
                executions.transition(row, TrainingExecutionStatus.CANCEL_REQUESTED);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        signals.publish(row);
                    }
                });
            }
            default -> {}
        }
    }
}
