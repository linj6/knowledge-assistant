package com.lnjecit.knowledge.assistant.training.entity;

/** 训练任务的持久化状态。 */
public enum TrainingTaskStatus {
    /** 正在制定训练计划。 */
    PLANNING,

    /** 等待用户审阅计划。 */
    PLAN_REVIEW,

    /** 正在训练。 */
    TRAINING,

    /** 训练已暂停。 */
    PAUSED,

    /** 正在结束训练并准备报告。 */
    FINISHING,

    /** 训练已完成。 */
    COMPLETED,

    /** 训练已取消。 */
    CANCELLED
}
