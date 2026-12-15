package com.lnjecit.knowledge.assistant.infrastructure.ai;

import com.openai.errors.OpenAIInvalidDataException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;

public final class ModelFailures {
    public enum Kind {
        AUTHENTICATION,
        TIMEOUT,
        RATE_LIMIT,
        SERVER,
        INVALID_RESPONSE,
        CONFIGURATION,
        REQUEST_REJECTED,
        CONNECTION,
        OTHER
    }

    private ModelFailures() {}

    public static final class SafeModelException extends IllegalStateException {
        private final Kind kind;

        public Kind kind() {
            return kind;
        }

        private SafeModelException(Kind kind) {
            this(kind, "RERANK");
        }

        private SafeModelException(Kind kind, String stage) {
            super("Model request failed: stage=" + stage + " kind=" + kind);
            this.kind = kind;
        }
    }

    public static SafeModelException rerankFailure(Kind kind) {
        return new SafeModelException(kind);
    }

    public static SafeModelException rerankFailure(Kind kind, Throwable cause) {
        return (SafeModelException) new SafeModelException(kind).initCause(cause);
    }

    public static final class ProviderHttpException extends IllegalStateException {
        private final int status;
        private final String code;
        private final String requestId;

        ProviderHttpException(int status, String code, String requestId) {
            super("Rerank httpStatus=" + status);
            this.status = status;
            this.code = code;
            this.requestId = requestId;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }

        public String requestId() {
            return requestId;
        }
    }

    public static Kind httpStatus(int status) {
        if (status == 401 || status == 403) return Kind.AUTHENTICATION;
        if (status == 429) return Kind.RATE_LIMIT;
        if (status >= 500 && status <= 599) return Kind.SERVER;
        if (status >= 400 && status <= 499) return Kind.REQUEST_REJECTED;
        return Kind.INVALID_RESPONSE;
    }

    public static void restoreInterrupt(Throwable failure) {
        for (int depth = 0; failure != null && depth < 16; depth++, failure = failure.getCause()) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static Kind classify(Throwable failure) {
        int depth = 0;
        boolean invalidResponse = false;
        for (Throwable cause = failure; cause != null && depth++ < 16; cause = cause.getCause()) {
            if (cause instanceof SafeModelException safe) return safe.kind;
            if (cause instanceof NoSuchBeanDefinitionException) return Kind.CONFIGURATION;
            if (configurationCode(cause) != null) return Kind.CONFIGURATION;
            if (cause instanceof SocketTimeoutException
                    || cause instanceof TimeoutException
                    || cause instanceof HttpTimeoutException
                    // OkHttp 整次调用到期时使用 InterruptedIOException("timeout")。
                    || (cause instanceof InterruptedIOException && "timeout".equals(cause.getMessage()))) {
                return Kind.TIMEOUT;
            }
            if (cause instanceof OpenAIServiceException service) {
                int status = service.statusCode();
                if (status == 401 || status == 403) return Kind.AUTHENTICATION;
                if (status == 429) return Kind.RATE_LIMIT;
                if (status >= 500) return Kind.SERVER;
                if (status >= 400) return Kind.REQUEST_REJECTED;
            }
            if (cause instanceof ModelResponseChecks.InvalidResponseException
                    || cause instanceof OpenAIInvalidDataException) invalidResponse = true;
        }
        // SDK 读取响应体超时时会用 InvalidDataException 包装传输超时。
        if (invalidResponse) return Kind.INVALID_RESPONSE;
        depth = 0;
        for (Throwable cause = failure; cause != null && depth++ < 16; cause = cause.getCause()) {
            if (cause instanceof IOException || cause instanceof OpenAIIoException) return Kind.CONNECTION;
        }
        return Kind.OTHER;
    }

    public static IllegalStateException safe(String stage, Throwable failure) {
        String safeStage =
                switch (stage) {
                    case "CONFIGURATION",
                            "CHAT_PLAIN",
                            "CHAT_JSON",
                            "EMBEDDING_SINGLE",
                            "EMBEDDING_BATCH",
                            "RERANK" -> stage;
                    default -> "UNKNOWN";
                };
        Kind kind = "CONFIGURATION".equals(safeStage) ? Kind.CONFIGURATION : classify(failure);
        String code = configurationCode(failure);
        if (code != null)
            return new IllegalStateException(
                    "Model request failed: stage=" + safeStage + " kind=" + kind + " code=" + code, failure);
        return (SafeModelException) new SafeModelException(kind, safeStage).initCause(failure);
    }

    private static String configurationCode(Throwable failure) {
        if (!(failure instanceof IllegalStateException) || failure.getMessage() == null) return null;
        return switch (failure.getMessage()) {
            case "assistant.model.api-key is required when enabled" -> "MISSING_API_KEY";
            case "assistant.model chat-model and embedding-model are required when enabled" -> "MISSING_MODEL_ID";
            case "assistant.model.embedding-model is required when enabled" -> "MISSING_EMBEDDING_MODEL";
            case "assistant.model.chat-model is required when enabled" -> "MISSING_CHAT_MODEL";
            case "assistant.model.base-url must be an HTTP endpoint without credentials" -> "INVALID_ENDPOINT";
            case "assistant.model.dimensions must be between 1 and 16000" -> "INVALID_DIMENSIONS";
            case "assistant.model.timeout-seconds must be between 1 and 300" -> "INVALID_TIMEOUT";
            case "Explicit model online authorization required" -> "MISSING_ONLINE_AUTHORIZATION";
            case "Explicit embedding baseline authorization required" -> "MISSING_BASELINE_AUTHORIZATION";
            default -> null;
        };
    }

    // 对外消息保持分类，Cause 仅供日志边界安全诊断，不进入 API。
    public static IllegalStateException safe(Throwable failure) {
        return new IllegalStateException("Model request failed: " + classify(failure), failure);
    }
}
