package com.lnjecit.knowledge.assistant.training.repository;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingRepository {
    private final TrainingMapper mapper;

    public TrainingRepository(TrainingMapper mapper) {
        this.mapper = mapper;
    }

    public long nextId() {
        return IdWorker.getId();
    }

    public Optional<TrainingTask> findTask(long owner, Long id) {
        return Optional.ofNullable(mapper.findTask(owner, id));
    }

    public Optional<TrainingPlan> findPlan(long owner, Long taskId, Integer version) {
        return Optional.ofNullable(mapper.findPlan(owner, taskId, version));
    }

    public Optional<TrainingModule> findModule(long owner, Long id) {
        return Optional.ofNullable(mapper.findModule(owner, id));
    }

    public Optional<TrainingKnowledgePoint> findKnowledgePoint(long owner, Long id) {
        return Optional.ofNullable(mapper.findKnowledgePoint(owner, id));
    }

    public Optional<TrainingTurn> findTurn(long owner, Long id) {
        return Optional.ofNullable(mapper.findTurn(owner, id));
    }

    public Optional<TrainingExecution> findExecution(long owner, Long id) {
        return Optional.ofNullable(mapper.findExecution(owner, id));
    }

    public Optional<TrainingMastery> findMastery(long owner, Long taskId, UUID pointKey) {
        return Optional.ofNullable(mapper.findMastery(owner, taskId, pointKey));
    }

    public Optional<TrainingReport> findReport(long owner, Long taskId) {
        return Optional.ofNullable(mapper.findReport(owner, taskId));
    }

    public int editDraft(long owner, long taskId, int version, long revision, String objective) {
        return mapper.editDraft(owner, taskId, version, revision, objective);
    }

    public int saveCheckpoint(
            long owner,
            long taskId,
            long executionId,
            long runVersion,
            long expectedStateVersion,
            String step,
            String result) {
        return mapper.saveCheckpoint(owner, taskId, executionId, runVersion, expectedStateVersion, step, result);
    }

    public long countFormalAssessments(long owner, long taskId, UUID pointKey) {
        return mapper.countFormalAssessments(owner, taskId, pointKey);
    }

    public TrainingExecution findRequest(long owner, long taskId, UUID requestId) {
        return mapper.findRequest(owner, taskId, requestId);
    }

    public List<TrainingTurn> findTurnCandidates(long owner, long taskId, long after, long upper) {
        return mapper.findTurnCandidates(owner, taskId, after, upper);
    }

    public List<TrainingExecution> findExecutionCandidates(long owner, long taskId, long after, long upper) {
        return mapper.findExecutionCandidates(owner, taskId, after, upper);
    }

    public int deleteTask(long owner, long taskId) {
        return mapper.deleteTask(owner, taskId);
    }

    @Transactional
    public void insertTask(TrainingTask task) {
        // LOCAL 任务创建和知识库软删除通过同一行锁协调。
        if (task.knowledgeBaseId() != null
                && mapper.lockOwnedKnowledgeBase(task.ownerUserId(), task.knowledgeBaseId()) == null) {
            throw new IllegalStateException("知识库不可用于创建训练任务");
        }
        requireWrite(mapper.insertTask(task));
    }

    @Transactional
    public void insertQuestion(long owner, TrainingTurn turn) {
        long sequence = allocateInteraction(owner, turn.taskId());
        requireWrite(mapper.insertTurn(turn, sequence));
    }

    @Transactional
    public void acceptAnswer(long owner, long taskId, long turnId, long executionId, String answer, String snapshot) {
        long sequence = allocateInteraction(owner, taskId);
        requireWrite(mapper.acceptAnswer(owner, taskId, turnId, executionId, answer, snapshot, sequence));
    }

    @Transactional
    public void saveAssessment(long owner, long taskId, long turnId, long previous, String assessment) {
        long sequence = allocateInteraction(owner, taskId);
        requireWrite(mapper.saveAssessment(owner, taskId, turnId, previous, sequence, assessment));
    }

    @Transactional
    public void saveExecutionEvent(
            long owner, long taskId, long executionId, long runVersion, String result, boolean inputEvent) {
        long sequence = allocateInteraction(owner, taskId);
        requireWrite(mapper.saveExecutionEvents(owner, taskId, executionId, runVersion, sequence, result, inputEvent));
    }

    // 序号和事件在同一事务提交，写入冲突时一同回滚。
    private long allocateInteraction(long owner, long taskId) {
        Long sequence = mapper.allocateInteraction(owner, taskId);
        if (sequence == null) {
            throw new IllegalStateException("训练任务不可写入");
        }
        return sequence;
    }

    private void requireWrite(int rows) {
        if (rows != 1) {
            throw new IllegalStateException("训练记录已变化");
        }
    }
}
