package com.lnjecit.knowledge.assistant.training.entity;

import java.util.UUID;

/** 计划中的模块快照，对应 training_module。 */
public record TrainingModule(
        Long id,
        Long taskId,
        Integer planVersion,
        // 模块的稳定标识，用于跨计划版本识别同一模块。
        UUID moduleKey,
        String title,
        String description,
        // 可选的模块优先级。
        String priority,
        // 可选的模块目标深度。
        String targetDepth,
        Integer sortOrder) {}
