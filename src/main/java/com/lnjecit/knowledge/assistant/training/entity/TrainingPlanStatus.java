package com.lnjecit.knowledge.assistant.training.entity;

/** 训练计划版本的持久化状态。 */
public enum TrainingPlanStatus {
    /** 草稿待确认。 */
    DRAFT,

    /** 计划版本已确认。 */
    CONFIRMED,

    /** 计划版本已拒绝。 */
    REJECTED
}
