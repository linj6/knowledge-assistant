package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTurnMapper;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingTurnRepository {
    private final TrainingTurnMapper turnMapper;
    private final TrainingTaskMapper taskMapper;

    public TrainingTurnRepository(TrainingTurnMapper turnMapper, TrainingTaskMapper taskMapper) {
        this.turnMapper = turnMapper;
        this.taskMapper = taskMapper;
    }

    public Optional<TrainingTurn> findTurn(long owner, Long id) {
        return Optional.ofNullable(turnMapper.findTurn(owner, id));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<TrainingTurn> lockOwned(long owner, long taskId, long id) {
        return Optional.ofNullable(turnMapper.lockOwned(owner, taskId, id));
    }

    public long countFormalAssessments(long owner, long taskId, UUID pointKey) {
        return turnMapper.countFormalAssessments(owner, taskId, pointKey);
    }

    @Transactional
    public void insertQuestion(long owner, TrainingTurn turn) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, turn.taskId());
        TrainingWrites.requireWrite(turnMapper.insertTurn(turn, sequence));
    }

    @Transactional
    public void acceptAnswer(long owner, long taskId, long turnId, long executionId, String answer, String snapshot) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, taskId);
        TrainingWrites.requireWrite(
                turnMapper.acceptAnswer(owner, taskId, turnId, executionId, answer, snapshot, sequence));
    }

    @Transactional
    public void saveAssessment(long owner, long taskId, long turnId, long previous, String assessment) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, taskId);
        TrainingWrites.requireWrite(turnMapper.saveAssessment(owner, taskId, turnId, previous, sequence, assessment));
    }

    public List<TrainingTurn> findTurnCandidates(long owner, long taskId, long after, long upper) {
        return turnMapper.findTurnCandidates(owner, taskId, after, upper);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void finishUnanswered(long owner, long taskId, long turnId, TrainingTurnStatus next) {
        if (next != TrainingTurnStatus.SKIPPED && next != TrainingTurnStatus.CLOSED) {
            throw new IllegalStateException("Illegal training turn closure");
        }
        TrainingWrites.requireWrite(turnMapper.finishUnanswered(owner, taskId, turnId, next));
    }
}
