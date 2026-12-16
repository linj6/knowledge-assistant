package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;

/** 训练计划版本，对应 training_plan，以任务 ID 和计划版本组成主键。 */
public record TrainingPlan(
        Long taskId,
        Integer version,
        Integer schemaVersion,
        TrainingPlanStatus status,
        // 同一计划版本内的草稿修订号，用于检测并发编辑。
        Long draftRevision,
        String objective,
        String changeReason,
        OffsetDateTime createdAt,
        OffsetDateTime confirmedAt) {}
