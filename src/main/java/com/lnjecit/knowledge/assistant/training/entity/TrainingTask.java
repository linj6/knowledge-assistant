package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 训练任务，对应 training_task，保存创建配置、当前训练位置和任务级状态。 */
public record TrainingTask(
        Long id,
        Long ownerUserId,
        String topic,
        String trainingGoal,
        // 用户自报的初始知识水平，与出题难度和目标掌握等级分别记录。
        String initialKnowledgeLevel,
        String supplementalRequirements,
        String initialDifficulty,
        String sourceMode,
        Long knowledgeBaseId,
        String knowledgeBaseName,
        TrainingTaskStatus status,
        Integer activePlanVersion,
        Long currentModuleId,
        Long currentPointId,
        Long currentTurnId,
        // 任务业务状态版本，用于检测请求或执行所依据的状态是否过期。
        Long stateVersion,
        // 创建请求标识，在同一账号内唯一。
        UUID createRequestId,
        String createRequestFingerprint,
        String targetMasteryLevel,
        String completionReason,
        // 成果版本，用于判断已有报告是否基于当前成果。
        Long outcomeVersion,
        // 任务内已分配的最大交互序号。
        Long lastInteractionSequence,
        // 版本化上下文摘要，连续覆盖水位记录在摘要内部。
        String contextSummary,
        // 版本化任务级预算，记录跨执行累计的资源使用。
        String budget,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime completedAt) {}
