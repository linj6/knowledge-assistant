package com.lnjecit.knowledge.assistant.infrastructure.logging;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.openai.errors.OpenAIServiceException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 统一失败边界只记录分类、异常类型和堆栈位置。 */
@Component
public final class FailureLog {
    private static final CopyOnWriteArrayList<String> SECRETS = new CopyOnWriteArrayList<>();
    private static final String CREDENTIAL =
            "(?:api[-_]?key|x-api-key|password|passwd|(?:access|secret)[-_]?key|secret|(?:access[-_]?|refresh[-_]?|auth[-_]?)?token|authorization|cookie|set-cookie|x-amz-signature|x-amz-credential|x-amz-security-token)";

    public FailureLog(Environment environment) {
        registerCredentials(environment);
    }

    public static void registerCredentials(Environment environment) {
        for (String key : new String[] {
            "assistant.bailian.api-key",
            "assistant.mcp.web-search.token",
            "assistant.mcp.web-fetch.token",
            "assistant.model.api-key",
            "assistant.rerank.api-key",
            "spring.datasource.password",
            "assistant.minio.access-key",
            "assistant.minio.secret-key",
            "spring.elasticsearch.password"
        }) {
            try {
                registerCredential(environment.getProperty(key));
            } catch (RuntimeException unresolvedConfiguration) {
                // 脱敏初始化不能改变原有配置校验及启动失败语义。
            }
        }
    }

    public static void registerCredential(String value) {
        if (value == null || value.isBlank()) return;
        SECRETS.addIfAbsent(value);
        SECRETS.addIfAbsent(URLEncoder.encode(value, StandardCharsets.UTF_8));
        SECRETS.addIfAbsent(new String(
                com.fasterxml.jackson.core.io.JsonStringEncoder.getInstance().quoteAsString(value)));
    }

    public static String redact(String value) {
        if (value == null) return "";
        String result = value;
        for (String secret : SECRETS) result = result.replace(secret, "[REDACTED]");
        result = result.replaceAll("(?i)((?:https?|jdbc:postgresql)://)[^/\\s:@]+:[^/\\s@]+@", "$1[REDACTED]@");
        // 保留 JSON 引号及非凭据字段，避免把同一行的模型内容一起覆盖。
        result = result.replaceAll(
                "(?i)([\\\"']?" + CREDENTIAL + "[\\\"']?\\s*[:=]\\s*)\\\"(?:\\\\.|[^\\\"\\\\]++)*+\\\"",
                "$1\"[REDACTED]\"");
        result = result.replaceAll("(?i)([\\\"']?" + CREDENTIAL + "[\\\"']?\\s*[:=]\\s*)'(?:[^']*)'", "$1'[REDACTED]'");
        result = result.replaceAll("(?i)((?:cookie|set-cookie)\\s*[:=]\\s*)[^\\r\\n\\\"]+", "$1[REDACTED]");
        result = result.replaceAll(
                "(?i)(?<![\\w-])(authorization\\s*[:=]\\s*)(?:(?:bearer|basic|token|api[-_]?key)[ \\t]+)?[^\\s,;&\\\"'{}\\\\]+",
                "$1[REDACTED]");
        result = result.replaceAll("(?i)((?:bearer|basic)\\s+)[^\\s,;\\\"'\\\\]+", "$1[REDACTED]");
        result = result.replaceAll(
                "(?i)(?<![\\w-])(" + CREDENTIAL + "\\s*[:=]\\s*)(?!bearer\\b|basic\\b)[^\\s,;&\\\"'}\\\\]+",
                "$1[REDACTED]");
        result = result.replaceAll(
                "(?i)(<(?:password|secretAccessKey|accessKeyId|token)>)[^<]*(</[^>]+>)", "$1[REDACTED]$2");
        return result;
    }

    public static void error(Logger logger, String boundary, Throwable failure) {
        try {
            logger.error(
                    "event=FAILURE requestId={} boundary={} kind={} sqlState={}{}",
                    RequestIdContext.current(),
                    boundary,
                    ModelFailures.classify(failure),
                    sqlState(failure),
                    redact(stackTrace(failure)));
        } catch (RuntimeException loggingFailure) {
            // 日志失败不得改变原异常传播、事务或失败状态更新。
        }
    }

    public static void model(Logger logger, String boundary, Throwable failure) {
        try {
            ModelCallLog call = ModelCallLog.current();
            String context =
                    call == null ? "requestId=" + RequestIdContext.current() + " stage=" + boundary : call.context();
            Integer status = call == null ? null : call.status();
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Throwable cause = failure;
                    status == null && cause != null && seen.add(cause);
                    cause = cause.getCause()) {
                if (cause instanceof OpenAIServiceException service) status = service.statusCode();
                if (cause instanceof ModelFailures.ProviderHttpException service) status = service.status();
            }
            logger.error(
                    "event=MODEL_FAILURE {} boundary={} kind={} httpStatus={} elapsedMs={}{}",
                    redact(context),
                    redact(boundary),
                    ModelFailures.classify(failure),
                    status,
                    call == null ? 0 : call.elapsedMillis(),
                    redact(stackTrace(failure)));
        } catch (RuntimeException loggingFailure) {
            // 日志失败不得改变模型失败处理。
        }
    }

    private static String stackTrace(Throwable failure) {
        StringBuilder stack = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            stack.append(stack.isEmpty() ? "\n" : "\nCaused by: ")
                    .append(cause.getClass().getName());
            for (StackTraceElement frame : cause.getStackTrace())
                stack.append("\n\tat ").append(frame);
        }
        return stack.toString();
    }

    private static String sqlState(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
            if (current instanceof SQLException sql) return sql.getSQLState();
        }
        return null;
    }
}
