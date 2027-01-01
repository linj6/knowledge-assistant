package com.lnjecit.knowledge.assistant.training.repository;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import com.lnjecit.knowledge.assistant.training.service.TrainingStateRules;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingTaskRepository {

    public void writeBudget(TrainingTask row, String budget) {
        TrainingWrites.requireWrite(taskMapper.writeBudget(row, budget));
    }

    private final TrainingTaskMapper taskMapper;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    public TrainingTaskRepository(TrainingTaskMapper taskMapper, KnowledgeBaseRepository knowledgeBaseRepository) {
        this.taskMapper = taskMapper;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
    }

    public TrainingTask findCreateRequest(long owner, java.util.UUID key) {
        return taskMapper.findCreateRequest(owner, key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void advanceStateVersion(TrainingTask locked) {
        TrainingWrites.requireWrite(taskMapper.advanceStateVersion(locked));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void activateRevision(TrainingTask locked, int version, long module, long point) {
        TrainingWrites.requireWrite(taskMapper.activateRevision(locked, version, module, point));
    }

    public void activateFirstPlan(TrainingTask locked, int version, long module, long point) {
        TrainingWrites.requireWrite(taskMapper.activateFirstPlan(locked, version, module, point));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void abandonAssessment(TrainingTask locked, long turnId, long answerId) {
        TrainingWrites.requireWrite(taskMapper.abandonAssessment(locked, turnId, answerId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void writeSummary(TrainingTask task, String summary) {
        TrainingWrites.requireWrite(taskMapper.writeSummary(task, summary));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void correctOutcome(TrainingTask task, boolean invalidateSummary) {
        TrainingWrites.requireWrite(taskMapper.correctOutcome(task, invalidateSummary));
    }

    public void advanceOutcome(TrainingTask locked) {
        TrainingWrites.requireWrite(taskMapper.advanceOutcome(locked));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void advanceTrainingOutcome(TrainingTask row, long module, long point, Long turn) {
        moveTrainingPosition(row, module, point, turn, true);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void moveTrainingPosition(TrainingTask row, long module, long point, Long turn, boolean outcomeChanged) {
        TrainingWrites.requireWrite(taskMapper.advanceTrainingOutcome(row, module, point, turn, outcomeChanged));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void moveToQuestion(TrainingTask locked, long turnId) {
        TrainingWrites.requireWrite(taskMapper.moveToQuestion(locked, turnId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void beginReport(TrainingTask locked, String reason) {
        TrainingWrites.requireWrite(taskMapper.beginReport(locked, reason));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeReport(TrainingTask locked, long executionId) {
        TrainingWrites.requireWrite(taskMapper.completeReport(locked, executionId));
    }

    public long nextId() {
        return IdWorker.getId();
    }

    public Optional<TrainingTask> findTask(long owner, Long id) {
        return Optional.ofNullable(taskMapper.findTask(owner, id));
    }

    public java.util.List<TrainingTask> list(
            long owner, String keyword, TrainingTaskStatus status, String source, long offset, int size) {
        return taskMapper.listTasks(owner, keyword, status, source, offset, size);
    }

    public long count(long owner, String keyword, TrainingTaskStatus status, String source) {
        return taskMapper.countTasks(owner, keyword, status, source);
    }

    public int deleteTask(long owner, long taskId) {
        return taskMapper.deleteTask(owner, taskId);
    }

    @Transactional
    public void insertTask(TrainingTask task) {
        // LOCAL 任务创建和知识库软删除通过同一行锁协调。
        if (task.knowledgeBaseId() != null
                && !knowledgeBaseRepository.lockOwnedActive(task.knowledgeBaseId(), task.ownerUserId())) {
            throw new IllegalStateException("知识库不可用于创建训练任务");
        }
        TrainingWrites.requireWrite(taskMapper.insertTask(task));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<TrainingTask> lockOwned(long owner, long id) {
        return Optional.ofNullable(taskMapper.lockOwned(owner, id));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeInitialPlan(TrainingTask locked, long executionId, long runVersion) {
        TrainingWrites.requireWrite(taskMapper.completeInitialPlan(locked, executionId, runVersion));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void transition(TrainingTask locked, TrainingTaskStatus next) {
        if (!TrainingStateRules.canTransitionTask(locked.status(), next)) {
            throw new IllegalStateException("Illegal training task transition");
        }
        TrainingWrites.requireWrite(taskMapper.compareAndSetStatus(locked, next));
    }
}
