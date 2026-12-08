package com.lnjecit.knowledge.assistant.study.web;

/** 专题学习内部调用失败，消息和诊断字段可安全记录。 */
public final class WebServiceException extends RuntimeException {
    public enum Kind {
        INVALID_INPUT,
        TRANSPORT,
        TIMEOUT,
        INTERRUPTED,
        JSON_RPC,
        TOOL_ERROR,
        PROVIDER_ERROR,
        TARGET_HTTP,
        INVALID_RESPONSE,
        RESPONSE_TOO_LARGE
    }

    private final Kind kind;
    private final Integer remoteCode;

    public WebServiceException(Kind kind) {
        this(kind, null, null);
    }

    public WebServiceException(Kind kind, Integer remoteCode, Throwable cause) {
        super("外部知识服务调用失败 [" + kind + "]", cause);
        this.kind = kind;
        this.remoteCode = remoteCode;
    }

    public Kind kind() {
        return kind;
    }

    public Integer remoteCode() {
        return remoteCode;
    }
}
