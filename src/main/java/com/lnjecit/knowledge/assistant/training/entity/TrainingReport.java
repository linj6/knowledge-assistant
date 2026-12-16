package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;

/** 训练任务当前保存的报告，对应 training_report，每个任务最多一份。 */
public record TrainingReport(
        Long taskId,
        Integer schemaVersion,
        // 生成报告所使用的计划版本。
        Integer planVersion,
        // 生成报告时采用的成果版本，用于判断报告是否过时。
        Long sourceOutcomeVersion,
        String completionReason,
        String reportQuality,
        String statistics,
        String content,
        // 报告降级时记录的原因。
        String degradationReason,
        OffsetDateTime generatedAt) {}
