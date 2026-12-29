package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingMasteryMapper;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
public class TrainingMasteryRepository {
    private final TrainingMasteryMapper masteryMapper;

    public TrainingMasteryRepository(TrainingMasteryMapper masteryMapper) {
        this.masteryMapper = masteryMapper;
    }

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void saveAssessment(TrainingMastery row, TrainingMastery previous) {
        TrainingWrites.requireWrite(
                previous == null
                        ? masteryMapper.insertMastery(row)
                        : masteryMapper.updateAssessment(row, previous.assessmentCount()));
    }

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void rebuild(long owner, TrainingMastery row, TrainingMastery previous) {
        TrainingWrites.requireWrite(masteryMapper.rebuild(owner, row, previous));
    }

    public void updateWeaknesses(TrainingMastery previous, String weaknesses) {
        TrainingWrites.requireWrite(masteryMapper.updateWeaknesses(previous, weaknesses));
    }

    public void addAllowance(long owner, long taskId, UUID key, long delta) {
        TrainingWrites.requireWrite(masteryMapper.addAllowance(owner, taskId, key, delta));
    }

    public Optional<TrainingMastery> findMastery(long owner, Long taskId, UUID pointKey) {
        return Optional.ofNullable(masteryMapper.findMastery(owner, taskId, pointKey));
    }

    public void markCompleted(long owner, long taskId, UUID pointKey) {
        TrainingWrites.requireWrite(masteryMapper.markCompleted(owner, taskId, pointKey));
    }

    public void markSkipped(long owner, long taskId, UUID pointKey) {
        TrainingWrites.requireWrite(masteryMapper.markSkipped(owner, taskId, pointKey));
    }
}
