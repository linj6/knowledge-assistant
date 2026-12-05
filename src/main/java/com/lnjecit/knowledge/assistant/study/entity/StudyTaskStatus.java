package com.lnjecit.knowledge.assistant.study.entity;

/** 专题学习任务的持久化状态。 */
public enum StudyTaskStatus {
    /** 活动状态，等待执行。 */
    PENDING,
    /** 活动状态，正在执行。 */
    RUNNING,
    /** 活动状态，已收到取消请求，等待结束。 */
    CANCEL_REQUESTED,
    /** 终态，任务成功完成。 */
    SUCCESS,
    /** 终态，任务完成并产出部分结果。 */
    PARTIAL,
    /** 终态，证据不足以完成学习目标。 */
    INSUFFICIENT_EVIDENCE,
    /** 终态，任务执行失败，超时使用 TASK_TIMEOUT 错误码。 */
    FAILED,
    /** 终态，任务已取消。 */
    CANCELLED
}
