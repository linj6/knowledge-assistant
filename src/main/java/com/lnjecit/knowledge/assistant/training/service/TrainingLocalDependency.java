package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingLocalDependency {
    public enum RemainingWork {
        CONSUMES_LOCAL_CONTENT,
        INDEPENDENT_OF_LOCAL_CONTENT
    }

    private final TrainingCheckpoint checkpoint;
    private final TrainingExecutionRepository executions;

    TrainingLocalDependency(TrainingCheckpoint checkpoint, TrainingExecutionRepository executions) {
        this.checkpoint = checkpoint;
        this.executions = executions;
    }

    /** 仅供服务端在确定剩余步骤及实际输入后调用。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<TrainingExecution> update(TrainingExecution generation, RemainingWork remainingWork) {
        Objects.requireNonNull(remainingWork);
        TrainingCheckpoint.Locked locked = checkpoint.lock(generation).orElse(null);
        if (locked == null || !"LOCAL".equals(locked.task().sourceMode())) {
            return Optional.empty();
        }
        boolean requiresLocal = remainingWork == RemainingWork.CONSUMES_LOCAL_CONTENT;
        if (requiresLocal && !locked.localSourceAvailable()) {
            return Optional.empty();
        }
        TrainingExecution row = locked.execution();
        if (!requiresLocal
                && TrainingBudget.hasLedger(row.budget())
                && TrainingBudget.readExecution(row.budget()).hasPendingCalls()) {
            return Optional.empty();
        }
        // 修订号隔离 true → false → true 等往返变化前的旧快照。
        long revision = Math.incrementExact(TrainingLocalAccess.dependencyRevision(row.result()));
        executions.writeLocalDependency(row, requiresLocal, revision);
        return executions.findExecution(row.ownerUserId(), row.id());
    }
}
