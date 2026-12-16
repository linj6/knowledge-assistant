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

    public Optional<TrainingMastery> findMastery(long owner, Long taskId, UUID pointKey) {
        return Optional.ofNullable(masteryMapper.findMastery(owner, taskId, pointKey));
    }
}
