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
    public record Aggregate(
            TrainingPlan plan, java.util.List<TrainingModule> modules, java.util.List<TrainingKnowledgePoint> points) {}

    public Optional<Aggregate> aggregate(long owner, long taskId, int version) {
        return findPlan(owner, taskId, version)
                .map(plan -> new Aggregate(
                        plan, moduleMapper.list(taskId, version), knowledgePointMapper.list(taskId, version)));
    }

    public Optional<Aggregate> currentDraft(long owner, long taskId) {
        java.util.List<TrainingPlan> drafts = planMapper.drafts(owner, taskId);
        if (drafts.size() > 1) throw new IllegalStateException("MULTIPLE_CURRENT_DRAFTS");
        return drafts.isEmpty()
                ? Optional.empty()
                : aggregate(owner, taskId, drafts.getFirst().version());
    }

    public java.util.List<TrainingModule> confirmedModules(long owner, long taskId) {
        return planMapper.confirmed(owner, taskId).stream()
                .flatMap(plan -> moduleMapper.list(taskId, plan.version()).stream())
                .toList();
    }

    public java.util.List<TrainingKnowledgePoint> confirmedPoints(long owner, long taskId) {
        return planMapper.confirmed(owner, taskId).stream()
                .flatMap(plan -> knowledgePointMapper.list(taskId, plan.version()).stream())
                .toList();
    }

    public int latestVersion(long taskId) {
        return planMapper.latestVersion(taskId);
    }

    public void reject(TrainingPlan draft) {
        TrainingWrites.requireWrite(planMapper.reject(draft.taskId(), draft.version(), draft.draftRevision()));
    }

    public void replaceMembers(
            Aggregate previous, java.util.List<TrainingModule> modules, java.util.List<TrainingKnowledgePoint> points) {
        TrainingPlan plan = previous.plan();
        // 先腾出正式排序值，移动点后才删除原模块。
        moduleMapper.shiftOrders(plan.taskId(), plan.version());
        knowledgePointMapper.shiftOrders(plan.taskId(), plan.version());
        java.util.Set<Long> oldModules =
                previous.modules().stream().map(TrainingModule::id).collect(java.util.stream.Collectors.toSet());
        java.util.Set<Long> oldPoints =
                previous.points().stream().map(TrainingKnowledgePoint::id).collect(java.util.stream.Collectors.toSet());
        // 确认时人工裁决可能改变草稿行的稳定身份，先腾出旧 key，避免交换身份时中间状态冲突。
        java.util.Map<Long, java.util.UUID> newKeys = points.stream()
                .collect(java.util.stream.Collectors.toMap(
                        TrainingKnowledgePoint::id, TrainingKnowledgePoint::pointKey));
        for (TrainingKnowledgePoint point : previous.points()) {
            if (newKeys.containsKey(point.id()) && !newKeys.get(point.id()).equals(point.pointKey())) {
                TrainingWrites.requireWrite(knowledgePointMapper.delete(point));
                oldPoints.remove(point.id());
            }
        }
        for (TrainingModule module : modules) {
            if (oldModules.remove(module.id())) TrainingWrites.requireWrite(moduleMapper.update(module));
            else insertModule(module);
        }
        for (TrainingKnowledgePoint point : points) {
            if (oldPoints.remove(point.id())) TrainingWrites.requireWrite(knowledgePointMapper.update(point));
            else insertPoint(point);
        }
        for (TrainingKnowledgePoint point : previous.points()) {
            if (oldPoints.contains(point.id())) TrainingWrites.requireWrite(knowledgePointMapper.delete(point));
        }
        for (TrainingModule module : previous.modules()) {
            if (oldModules.contains(module.id())) TrainingWrites.requireWrite(moduleMapper.delete(module));
        }
    }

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

    public void insertPlan(TrainingPlan plan) {
        TrainingWrites.requireWrite(planMapper.insertPlan(plan));
    }

    public void insertModule(TrainingModule module) {
        TrainingWrites.requireWrite(moduleMapper.insertModule(module));
    }

    public void insertPoint(TrainingKnowledgePoint point) {
        TrainingWrites.requireWrite(knowledgePointMapper.insertKnowledgePoint(point));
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
