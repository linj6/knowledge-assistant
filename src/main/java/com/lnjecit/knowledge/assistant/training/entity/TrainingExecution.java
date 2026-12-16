package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 一次有限的训练操作，对应 training_execution，保存请求、执行进度和交互结果。 */
public record TrainingExecution(
        Long id,
        Long taskId,
        Long ownerUserId,
        Long turnId,
        // 请求标识，在同一任务内唯一。
        UUID requestId,
        // 原始请求指纹，用于识别同一请求标识对应的内容。
        String requestFingerprint,
        String action,
        TrainingExecutionStatus status,
        // 执行依据的任务状态版本，可随已提交的执行进度更新。
        Long expectedStateVersion,
        String currentStep,
        // 执行代次，用于区分重新领取前后的写入。
        Long runVersion,
        Long retryOfExecutionId,
        String actualSourceMode,
        // 版本化原始命令和前置条件，保存断点时保留原值。
        String input,
        // 版本化执行结果，保存已提交的进度和交互事件。
        String result,
        String modelUsage,
        String budget,
        Integer attemptCount,
        Integer recoveryCount,
        // 逻辑执行的累计时间上限。
        OffsetDateTime deadlineAt,
        // 当前执行代次的固定截止时间，可空，非空时不得晚于逻辑执行截止时间。
        OffsetDateTime runDeadlineAt,
        OffsetDateTime cancelRequestedAt,
        String errorCode,
        String errorMessage,
        Long inputInteractionSequence,
        // 执行中最早事件的序号，无交互事件时为空。
        Long firstInteractionSequence,
        // 执行中最新事件的序号，与首事件序号同时为空或同时存在。
        Long lastInteractionSequence,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt) {}
