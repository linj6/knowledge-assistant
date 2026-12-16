package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 按任务和稳定知识点保存的训练成果，对应 training_mastery。 */
public record TrainingMastery(
        Long taskId,
        UUID pointKey,
        String trainingStatus,
        String masteryLevel,
        // 有效评估次数，与正式作答次数独立记录。
        Long assessmentCount,
        Long additionalAssessmentAllowance,
        Long latestAssessmentTurnId,
        // 最近采用的有效评估修订标识，与对应轮次标识成对保存。
        UUID latestAssessmentRevisionId,
        // 版本化有效依据，记录当前成果采用的评估修订。
        String effectiveBasis,
        String strengths,
        String weaknesses,
        String assessmentSummary,
        OffsetDateTime firstTrainedAt,
        OffsetDateTime lastAssessedAt,
        OffsetDateTime updatedAt) {}
