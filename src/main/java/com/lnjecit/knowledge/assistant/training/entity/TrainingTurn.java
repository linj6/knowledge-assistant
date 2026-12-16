package com.lnjecit.knowledge.assistant.training.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 训练问题及正式答题轮次，对应 training_turn。 */
public record TrainingTurn(
        Long id,
        Long taskId,
        // 任务内的轮次序号。
        Long sequence,
        Integer planVersion,
        Long moduleId,
        Long pointId,
        UUID pointKey,
        // 产生当前追问的上一轮次。
        Long parentTurnId,
        // 本轮重新考察所关联的原轮次。
        Long retryOfTurnId,
        TrainingTurnStatus status,
        Integer schemaVersion,
        String actualSourceMode,
        String question,
        // 首次受理时保存的原始答案。
        String userAnswer,
        // 首次受理正式答题的执行标识，评估失效后仍保留。
        Long answerExecutionId,
        // 版本化作答快照，保存原始答题方式及作答时的辅助信息。
        String answerSnapshot,
        // 版本化评估修订历史及当前有效修订标识。
        String assessment,
        String feedback,
        String evidence,
        Long questionInteractionSequence,
        Long answerInteractionSequence,
        // 本轮最后一次交互的序号，包含后续追加的评估修订。
        Long lastInteractionSequence,
        OffsetDateTime createdAt,
        OffsetDateTime answeredAt,
        OffsetDateTime completedAt) {}
