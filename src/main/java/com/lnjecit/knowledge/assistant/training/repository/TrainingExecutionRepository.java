package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingExecutionRepository {
    private final TrainingExecutionMapper executionMapper;
    private final TrainingTaskMapper taskMapper;

    public TrainingExecutionRepository(TrainingExecutionMapper executionMapper, TrainingTaskMapper taskMapper) {
        this.executionMapper = executionMapper;
        this.taskMapper = taskMapper;
    }

    public Optional<TrainingExecution> findExecution(long owner, Long id) {
        return Optional.ofNullable(executionMapper.findExecution(owner, id));
    }

    public int saveCheckpoint(
            long owner,
            long taskId,
            long executionId,
            long runVersion,
            long expectedStateVersion,
            String step,
            String result) {
        return executionMapper.saveCheckpoint(
                owner, taskId, executionId, runVersion, expectedStateVersion, step, result);
    }

    public TrainingExecution findRequest(long owner, long taskId, UUID requestId) {
        return executionMapper.findRequest(owner, taskId, requestId);
    }

    @Transactional
    public void saveExecutionEvent(
            long owner, long taskId, long executionId, long runVersion, String result, boolean inputEvent) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, taskId);
        TrainingWrites.requireWrite(executionMapper.saveExecutionEvents(
                owner, taskId, executionId, runVersion, sequence, result, inputEvent));
    }

    public List<TrainingExecution> findExecutionCandidates(long owner, long taskId, long after, long upper) {
        return executionMapper.findExecutionCandidates(owner, taskId, after, upper);
    }
}
