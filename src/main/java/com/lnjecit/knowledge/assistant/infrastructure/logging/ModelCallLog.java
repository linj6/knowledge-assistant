package com.lnjecit.knowledge.assistant.infrastructure.logging;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;

/** 在业务失败边界和实际 HTTP 请求之间共享本次调用的诊断上下文。 */
public final class ModelCallLog implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ModelCallLog.class);
    private static final ThreadLocal<ModelCallLog> CURRENT = new ThreadLocal<>();
    private static final String TASK_ID = "taskId";

    private final ModelCallLog previous;
    private final String stage;
    private final String taskId;
    private final String requestId;
    private String callId = UUID.randomUUID().toString();
    private String model;
    private Integer status;
    private long started;

    private ModelCallLog(String stage, String taskId) {
        this.previous = CURRENT.get();
        this.stage = stage;
        this.taskId = taskId;
        this.requestId = RequestIdContext.current();
    }

    public static ModelCallLog open(String stage) {
        return open(stage, null);
    }

    public static ModelCallLog open(String stage, Long taskId) {
        ModelCallLog scope = new ModelCallLog(stage, taskId == null ? MDC.get(TASK_ID) : taskId.toString());
        CURRENT.set(scope);
        return scope;
    }

    public static ModelCallLog transport(String stage) {
        ModelCallLog scope = CURRENT.get();
        return scope == null ? new ModelCallLog(stage, MDC.get(TASK_ID)) : scope;
    }

    static ModelCallLog current() {
        return CURRENT.get();
    }

    @Override
    public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    public static OpenAiHttpClientBuilderCustomizer openAi(String stage, String model) {
        return builder -> builder.interceptor(chain -> {
            ModelCallLog log = transport(stage);
            log.input(model);
            Response response = chain.proceed(chain.request());
            log.output(response.code());
            return response;
        });
    }

    public void input(String configuredModel) {
        callId = UUID.randomUUID().toString();
        model = configuredModel;
        status = null;
        started = System.nanoTime();
        try {
            LOG.info("event=MODEL_INPUT {}", context());
        } catch (RuntimeException ignored) {
            // 日志异常不影响传输。
        }
    }

    public void output(int httpStatus) {
        status = httpStatus;
        try {
            LOG.info("event=MODEL_OUTPUT {} httpStatus={} elapsedMs={}", context(), status, elapsedMillis());
        } catch (RuntimeException ignored) {
            // 日志异常不影响响应交付。
        }
    }

    long elapsedMillis() {
        return started == 0 ? 0 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    // 调用诊断不读取请求或响应正文，耗时以收到响应头为止。
    String context() {
        return FailureLog.redact("requestId=" + requestId + " taskId=" + taskId + " stage=" + stage + " callId="
                + callId + " model=" + model);
    }

    Integer status() {
        return status;
    }

    public record TaskContext(String taskId, String requestId) {
        public static TaskContext capture() {
            return new TaskContext(MDC.get(TASK_ID), RequestIdContext.current());
        }

        public <T> T run(Supplier<T> action) {
            TaskContext previous = capture();
            apply();
            try {
                return action.get();
            } finally {
                previous.apply();
            }
        }

        private void apply() {
            if (taskId == null) MDC.remove(TASK_ID);
            else MDC.put(TASK_ID, taskId);
            if (requestId == null) RequestIdContext.clear();
            else RequestIdContext.set(requestId);
        }
    }
}
