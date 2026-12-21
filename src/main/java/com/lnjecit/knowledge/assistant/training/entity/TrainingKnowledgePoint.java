package com.lnjecit.knowledge.assistant.training.entity;

import java.util.UUID;

/** 计划版本内的知识点快照，对应 training_knowledge_point。 */
public record TrainingKnowledgePoint(
        Long id,
        Long taskId,
        Integer planVersion,
        Long moduleId,
        // 知识点的稳定标识，用于跨计划版本关联历史轮次与掌握成果。
        UUID pointKey,
        String title,
        String objective,
        // 该知识点建议采用的出题难度。
        String recommendedDifficulty,
        Integer sortOrder,
        Boolean isKeyPoint) {
    public TrainingKnowledgePoint(
            Long id,
            Long taskId,
            Integer planVersion,
            Long moduleId,
            UUID pointKey,
            String title,
            String objective,
            String recommendedDifficulty,
            Integer sortOrder) {
        this(id, taskId, planVersion, moduleId, pointKey, title, objective, recommendedDifficulty, sortOrder, false);
    }
}
