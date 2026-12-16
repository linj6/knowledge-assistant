package com.lnjecit.knowledge.assistant.training.entity;

/** 训练轮次的持久化状态。 */
public enum TrainingTurnStatus {
    /** 题目已发布，等待回答。 */
    WAITING_ANSWER,

    /** 原始答案已受理。 */
    ANSWERED,

    /** 已提交评估。 */
    ASSESSED,

    /** 题目已跳过。 */
    SKIPPED,

    /** 轮次已关闭。 */
    CLOSED
}
