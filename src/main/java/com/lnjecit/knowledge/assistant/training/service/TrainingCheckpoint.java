package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingCheckpoint {
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingPendingQueue queue;
    private final TrainingAssessmentAllowance assessmentAllowance;

    TrainingCheckpoint(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingPendingQueue queue,
            TrainingAssessmentAllowance assessmentAllowance) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.queue = queue;
        this.assessmentAllowance = assessmentAllowance;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean eligible(TrainingExecution generation) {
        Optional<Locked> locked = lock(generation);
        if (locked.isPresent()
                && ("GENERATING_FIRST_QUESTION".equals(generation.currentStep())
                        || "GENERATING_FOLLOW_UP".equals(generation.currentStep()))) {
            assessmentAllowance.requireCurrentPoint(locked.get().task());
        }
        return locked.isPresent();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<TrainingExecution> commit(TrainingExecution generation, TrainingWorker.StepResult result) {
        Optional<Locked> locked = lock(generation);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        TrainingTask task = locked.get().task();
        // 业务成果及其交互序号与续步 CAS 共用短事务。
        TrainingCallBudget.retire(tasks, executions, task, locked.get().execution());
        result.write().accept(task);
        long version =
                tasks.findTask(task.ownerUserId(), task.id()).orElseThrow().stateVersion();
        executions.commitStep(generation, version, result.nextStep(), result.patch(), result.finished());
        return executions.findExecution(task.ownerUserId(), generation.id());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(TrainingExecution generation, String reason) {
        lock(generation).ifPresent(locked -> {
            TrainingCallBudget.retire(tasks, executions, locked.task(), locked.execution());
            executions.fail(generation, reason);
        });
    }

    record Locked(TrainingTask task, TrainingExecution execution, boolean localSourceAvailable) {}

    Optional<Locked> lock(TrainingExecution generation) {
        long owner = generation.ownerUserId();
        long taskId = generation.taskId();
        // 按知识库、任务、执行的顺序加锁，重新校验来源及代次。
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElse(null);
        if (source == null) {
            return Optional.empty();
        }
        TrainingTask task = source.task();
        return executions
                .lockOwned(owner, taskId, generation.id())
                .filter(source::permits)
                .filter(row -> !"LOCAL".equals(task.sourceMode())
                        || TrainingLocalAccess.sameDependency(row.result(), generation.result()))
                .filter(row -> queue.eligible(task, row))
                .filter(row -> TrainingStateRules.canWriteWorkerResult(
                        task,
                        row,
                        generation.runVersion(),
                        generation.expectedStateVersion(),
                        generation.currentStep(),
                        executions.databaseTime()))
                .map(row -> new Locked(task, row, source.sourceAvailable()));
    }
}
