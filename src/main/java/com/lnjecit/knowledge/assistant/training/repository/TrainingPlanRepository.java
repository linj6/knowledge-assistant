package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingKnowledgePointMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingModuleMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingPlanMapper;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class TrainingPlanRepository {
    private final TrainingPlanMapper planMapper;
    private final TrainingModuleMapper moduleMapper;
    private final TrainingKnowledgePointMapper knowledgePointMapper;

    public TrainingPlanRepository(
            TrainingPlanMapper planMapper,
            TrainingModuleMapper moduleMapper,
            TrainingKnowledgePointMapper knowledgePointMapper) {
        this.planMapper = planMapper;
        this.moduleMapper = moduleMapper;
        this.knowledgePointMapper = knowledgePointMapper;
    }

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void confirm(long owner, long taskId, int version, long revision) {
        TrainingWrites.requireWrite(planMapper.confirm(owner, taskId, version, revision));
    }

    public Optional<TrainingPlan> findPlan(long owner, Long taskId, Integer version) {
        return Optional.ofNullable(planMapper.findPlan(owner, taskId, version));
    }

    public Optional<TrainingModule> findModule(long owner, Long id) {
        return Optional.ofNullable(moduleMapper.findModule(owner, id));
    }

    public Optional<TrainingKnowledgePoint> findKnowledgePoint(long owner, Long id) {
        return Optional.ofNullable(knowledgePointMapper.findKnowledgePoint(owner, id));
    }

    public int editDraft(long owner, long taskId, int version, long revision, String objective) {
        return planMapper.editDraft(owner, taskId, version, revision, objective);
    }
}
