package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTurnMapper;
import java.util.List;
import java.util.Objects;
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

    public Optional<TrainingExecution> currentBinding(TrainingTask task) {
        if (task.currentTurnId() != null
                || task.activePlanVersion() == null
                || task.currentModuleId() == null
                || task.currentPointId() == null) return Optional.empty();
        return Optional.ofNullable(turnMapper.findCurrentBinding(task));
    }

    public Long currentTurnId(TrainingTask task) {
        return task.currentTurnId() != null
                ? task.currentTurnId()
                : currentBinding(task)
                        .map(row -> {
                            tools.jackson.databind.JsonNode bound = tools.jackson.databind.json.JsonMapper.builder()
                                    .build()
                                    .readTree(row.result())
                                    .path("binding")
                                    .path("turnId");
                            return bound.isIntegralNumber() && bound.canConvertToLong()
                                    ? bound.longValue()
                                    : row.turnId();
                        })
                        .orElse(null);
    }

    public boolean isCurrent(TrainingTask task, TrainingTurn turn, TrainingTurnStatus required) {
        return turn.status() == required
                && task.id().equals(turn.taskId())
                && turn.id().equals(currentTurnId(task))
                && (task.currentTurnId() == null
                        || Objects.equals(task.activePlanVersion(), turn.planVersion())
                                && Objects.equals(task.currentModuleId(), turn.moduleId())
                                && Objects.equals(task.currentPointId(), turn.pointId()));
    }

    public long nextSequence(long owner, long taskId) {
        return turnMapper.nextSequence(owner, taskId);
    }

    public enum AssessmentDisposition {
        PENDING,
        ABANDONED
    }

    public Optional<AssessmentDisposition> assessmentDisposition(long owner, long taskId, long turnId) {
        return Optional.ofNullable(turnMapper.assessmentDisposition(owner, taskId, turnId))
                .map(AssessmentDisposition::valueOf);
    }

    public boolean isPendingAssessment(long owner, TrainingTurn turn) {
        return turn.status() == TrainingTurnStatus.ANSWERED
                && assessmentDisposition(owner, turn.taskId(), turn.id()).orElse(null) == AssessmentDisposition.PENDING;
    }

    public boolean canEvaluatePending(long owner, TrainingTurn turn) {
        return turn.status() == TrainingTurnStatus.ANSWERED
                && turnMapper.canEvaluatePending(owner, turn.taskId(), turn.id());
    }

    public boolean isAbandonedAssessment(long owner, TrainingTurn turn) {
        return turn.status() == TrainingTurnStatus.ANSWERED
                && assessmentDisposition(owner, turn.taskId(), turn.id()).orElse(null)
                        == AssessmentDisposition.ABANDONED;
    }

    public boolean hasUnprocessedAnswer(long owner, long taskId) {
        return turnMapper.hasUnprocessedAnswer(owner, taskId);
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

    @Transactional(propagation = Propagation.MANDATORY)
    public void invalidate(long owner, TrainingTurn row, String revision) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, row.taskId());
        TrainingWrites.requireWrite(turnMapper.invalidate(owner, row, revision, sequence));
    }

    public List<TrainingTurn> findRecentIntentTurns(long owner, long taskId, List<UUID> pointKeys, Long currentTurnId) {
        return pointKeys.isEmpty()
                ? List.of()
                : turnMapper.findRecentIntentTurns(owner, taskId, pointKeys, currentTurnId);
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
