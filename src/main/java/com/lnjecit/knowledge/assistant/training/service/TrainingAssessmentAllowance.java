package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class TrainingAssessmentAllowance {
    private static final long DEFAULT_LIMIT = 8;
    private final TrainingTurnRepository turns;
    private final TrainingMasteryRepository mastery;
    private final TrainingPlanRepository plans;

    TrainingAssessmentAllowance(
            TrainingTurnRepository turns, TrainingMasteryRepository mastery, TrainingPlanRepository plans) {
        this.turns = turns;
        this.mastery = mastery;
        this.plans = plans;
    }

    // 在持有 Task 锁的受理或出题事务内，以稳定知识点汇总历史答题事实。
    public boolean canAssess(TrainingTask task, UUID pointKey) {
        return turns.countFormalAssessments(task.ownerUserId(), task.id(), pointKey) < limit(task, pointKey);
    }

    boolean canSelectTrainingPoint(TrainingTask task, UUID pointKey) {
        return mastery.findMastery(task.ownerUserId(), task.id(), pointKey)
                        .map(row ->
                                !"COMPLETED".equals(row.trainingStatus()) && !"SKIPPED".equals(row.trainingStatus()))
                        .orElse(true)
                && canAssess(task, pointKey);
    }

    void require(TrainingTask task, UUID pointKey) {
        if (!canAssess(task, pointKey)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.ASSESSMENT_LIMIT);
        }
    }

    void requireCurrentPoint(TrainingTask task) {
        if (task.currentPointId() == null) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        UUID key = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                .filter(point -> task.id().equals(point.taskId())
                        && Objects.equals(task.activePlanVersion(), point.planVersion())
                        && Objects.equals(task.currentModuleId(), point.moduleId()))
                .orElseThrow(() -> new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE))
                .pointKey();
        require(task, key);
    }

    void add(TrainingTask task, UUID pointKey, long delta) {
        Math.addExact(limit(task, pointKey), delta);
        mastery.addAllowance(task.ownerUserId(), task.id(), pointKey, delta);
    }

    private long limit(TrainingTask task, UUID pointKey) {
        long extra = mastery.findMastery(task.ownerUserId(), task.id(), pointKey)
                .map(row -> row.additionalAssessmentAllowance())
                .orElse(0L);
        return Math.addExact(DEFAULT_LIMIT, extra);
    }
}
