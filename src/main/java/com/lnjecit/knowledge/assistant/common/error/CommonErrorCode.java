package com.lnjecit.knowledge.assistant.common.error;

public enum CommonErrorCode implements ErrorCode {
    KNOWLEDGE_BASE_NOT_FOUND(40401, "知识库不存在"),
    CONVERSATION_NOT_FOUND(40402, "会话不存在"),
    MEMORY_NOT_FOUND(40403, "记忆不存在"),
    MEMORY_DUPLICATE(40903, "相同记忆已存在"),
    MEMORY_LIMIT_REACHED(40904, "记忆数量已达上限"),
    USERNAME_EXISTS(40900, "用户名已存在"),
    TURN_ID_CONFLICT(40901, "Turn ID 已用于其他问题"),
    TURN_IN_PROGRESS(40902, "会话已有正在执行的 Turn"),
    KNOWLEDGE_BASE_BUSY(40905, "知识库存在未结束的导入任务、问答轮次或专题学习任务"),
    DOCUMENT_BUSY(40906, "文档存在未结束的导入任务"),
    IMPORT_TASK_RETRY_CONFLICT(40907, "导入任务状态不允许本次重试"),
    IMPORT_VERSION_NOT_RECOVERABLE(40908, "导入失败原因或索引版本状态不支持安全恢复"),
    STUDY_TASK_NOT_FOUND(40404, "专题学习任务不存在"),
    STUDY_REPORT_NOT_FOUND(40405, "专题学习报告尚不可用"),
    STUDY_TRACE_NOT_FOUND(40406, "专题学习执行详情尚不可用"),
    STUDY_TASK_ACTIVE(40912, "存在未结束的专题学习任务"),
    STUDY_SUBMISSION_BUSY(40913, "专题学习任务正在提交，请稍后重试"),
    STUDY_SUBMISSION_UNAVAILABLE(50301, "专题学习任务暂时无法提交，请稍后重试"),
    STUDY_WEB_UNAVAILABLE(50302, "专题学习网页工具暂不可用"),
    INVALID_ARGUMENT(40000, "请求参数不合法"),
    METHOD_NOT_ALLOWED(40500, "不支持的 HTTP 方法"),
    UNSUPPORTED_MEDIA_TYPE(41500, "不支持的媒体类型"),
    NOT_FOUND(40400, "资源不存在"),
    INTERNAL_ERROR(50000, "服务内部错误");

    private final Integer code;
    private final String message;

    CommonErrorCode(Integer code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public Integer getCode() {
        return code;
    }

    @Override
    public String getMessage() {
        return message;
    }
}
