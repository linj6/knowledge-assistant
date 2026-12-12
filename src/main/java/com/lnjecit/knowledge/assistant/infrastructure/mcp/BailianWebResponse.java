package com.lnjecit.knowledge.assistant.infrastructure.mcp;

import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpTransportException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class BailianWebResponse {
    private static final Logger log = LoggerFactory.getLogger(BailianWebResponse.class);
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    private BailianWebResponse() {}

    static <T> T invoke(
            McpSyncClient client,
            String tool,
            Map<String, Object> arguments,
            Function<JsonNode, T> parse,
            Function<T, String> requestId) {
        long start = System.nanoTime();
        String url = "web_fetch".equals(tool) ? (String) arguments.get("url") : null;
        Kind errorKind = null;
        try {
            checkInterrupted();
            CallToolResult result;
            try {
                result = client.callTool(CallToolRequest.builder()
                        .name(tool)
                        .arguments(arguments)
                        .build());
            } catch (RuntimeException failure) {
                throw classify(failure);
            }
            checkInterrupted();
            errorKind = toolError(tool, url, result, start);
            if (errorKind != null) throw new WebServiceException(errorKind);
            T value = parse.apply(payload(result));
            log.debug(
                    "MCP tool={} elapsedMs={} result=SUCCESS requestId={}",
                    tool,
                    elapsed(start),
                    requestId.apply(value));
            return value;
        } catch (WebServiceException failure) {
            if (errorKind != null) throw failure;
            log.warn(
                    "MCP tool={} elapsedMs={} result={} remoteCode={} targetStatus={} taskId={} toolCallId={} targetUrl={}",
                    tool,
                    elapsed(start),
                    failure.kind(),
                    failure.kind() == Kind.TARGET_HTTP ? null : failure.remoteCode(),
                    failure.kind() == Kind.TARGET_HTTP ? failure.remoteCode() : null,
                    safe(MDC.get("taskId")),
                    safe(MDC.get("toolCallId")),
                    safeUrl(url));
            throw failure;
        }
    }

    private static Kind toolError(String tool, String url, CallToolResult result, long start) {
        if (result == null || !Boolean.TRUE.equals(result.isError())) return null;
        JsonNode error = null;
        String message = null;
        if (result.content() != null
                && !result.content().isEmpty()
                && result.content().getFirst() instanceof TextContent text
                && text.text() != null) {
            try {
                error = JSON.readTree(text.text());
                if (error != null && error.isString()) message = error.asString();
            } catch (JacksonException ignored) {
                message = text.text();
            }
        }
        String code = field(error, "error_code", "code", "status");
        String requestId = field(error, "request_id", "requestId");
        if (message == null) message = field(error, "error_message", "message", "msg");
        JsonNode target = error == null ? null : error.get("target_status_code");
        Integer targetStatus = target != null
                        && target.isIntegralNumber()
                        && target.canConvertToInt()
                        && target.asInt() >= 100
                        && target.asInt() <= 599
                ? target.asInt()
                : null;
        Kind kind = url != null && targetStatus != null && targetStatus != 200 ? Kind.TARGET_HTTP : Kind.TOOL_ERROR;
        log.warn(
                "MCP tool={} elapsedMs={} result={} taskId={} toolCallId={} targetUrl={} providerCode={} providerRequestId={} targetStatus={} providerMessage={}",
                tool,
                elapsed(start),
                kind,
                safe(MDC.get("taskId")),
                safe(MDC.get("toolCallId")),
                safeUrl(url),
                safe(code),
                safe(requestId),
                targetStatus,
                safe(message));
        return kind;
    }

    private static String field(JsonNode payload, String... names) {
        if (payload == null) return null;
        for (String name : names) {
            JsonNode value = payload.get(name);
            if (value != null && (value.isString() || value.isIntegralNumber())) return value.asString();
        }
        return null;
    }

    private static String safeUrl(String url) {
        if (url == null) return "";
        URI uri = URI.create(url);
        return safe(uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath());
    }

    private static String safe(String value) {
        String redacted = FailureLog.redact(value)
                .replaceAll("(?i)(https?://[^\\s?#]+)[?#][^\\s]*", "$1")
                .replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", " ");
        return redacted.length() <= 240 ? redacted : redacted.substring(0, 240);
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new WebServiceException(Kind.INTERRUPTED);
        }
    }

    private static JsonNode payload(CallToolResult result) {
        if (result == null
                || !Boolean.FALSE.equals(result.isError())
                || result.content() == null
                || result.content().size() != 1
                || !(result.content().getFirst() instanceof TextContent text)
                || text.text() == null) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        try {
            JsonNode payload = JSON.readTree(text.text());
            if (payload == null || !payload.isObject()) {
                throw new WebServiceException(Kind.INVALID_RESPONSE);
            }
            return payload;
        } catch (JacksonException failure) {
            throw safeFailure(Kind.INVALID_RESPONSE, null, failure);
        }
    }

    static int integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        return node.asInt();
    }

    private static WebServiceException classify(RuntimeException failure) {
        Kind kind = Kind.TRANSPORT;
        Integer code = null;
        Throwable diagnostic = failure;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException || Thread.currentThread().isInterrupted()) {
                Thread.currentThread().interrupt();
                return safeFailure(Kind.INTERRUPTED, null, cause);
            }
            if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                kind = Kind.TIMEOUT;
                diagnostic = cause;
            } else if (inboundLimitExceeded(cause)) {
                kind = Kind.RESPONSE_TOO_LARGE;
                diagnostic = cause;
            } else if (cause instanceof McpError rpc && rpc.getJsonRpcError() != null) {
                kind = Kind.JSON_RPC;
                code = rpc.getJsonRpcError().code();
                diagnostic = cause;
            } else if (cause instanceof JacksonException) {
                kind = Kind.INVALID_RESPONSE;
                diagnostic = cause;
            }
        }
        return safeFailure(kind, code, diagnostic);
    }

    private static boolean inboundLimitExceeded(Throwable cause) {
        // SDK 2.1.0 的 HTTP 响应大小限制使用通用传输异常，SSE 解析使用包内异常。
        return (cause instanceof McpTransportException
                        && "Inbound response body exceeds the maximum allowed size of 262144 bytes"
                                .equals(cause.getMessage()))
                || "io.modelcontextprotocol.client.transport.MaxSizeExceededException"
                        .equals(cause.getClass().getName());
    }

    private static WebServiceException safeFailure(Kind kind, Integer code, Throwable original) {
        // SDK 和 JSON 异常消息可能含请求或响应原文，只保留异常类型和调用栈。
        RuntimeException diagnostic = new RuntimeException(original.getClass().getName());
        diagnostic.setStackTrace(original.getStackTrace());
        return new WebServiceException(kind, code, diagnostic);
    }
}
