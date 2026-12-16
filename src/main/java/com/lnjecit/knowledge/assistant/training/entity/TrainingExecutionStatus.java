package com.lnjecit.knowledge.assistant.training.entity;

/** 训练执行的持久化状态。 */
public enum TrainingExecutionStatus {
    /** 已受理，等待执行。 */
    PENDING,

    /** 正在执行。 */
    RUNNING,

    /** 已请求取消，等待执行收敛。 */
    CANCEL_REQUESTED,

    /** 执行成功。 */
    SUCCESS,

    /** 执行失败。 */
    FAILED,

    /** 执行已取消。 */
    CANCELLED
}
