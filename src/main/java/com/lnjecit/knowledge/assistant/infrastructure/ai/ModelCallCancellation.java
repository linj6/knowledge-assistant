package com.lnjecit.knowledge.assistant.infrastructure.ai;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ModelCallCancellation {
    private static final ThreadLocal<ModelCallCancellation> CURRENT = new ThreadLocal<>();

    private static final ThreadLocal<SingleRequest> SINGLE_REQUEST = new ThreadLocal<>();

    // Spring AI 的默认传输会重试部分连接故障。受预算约束的调用禁止底层重试及重定向。
    private static final OkHttpClient SINGLE_REQUEST_CLIENT = new OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addNetworkInterceptor(chain -> {
                SingleRequest request = SINGLE_REQUEST.get();
                if (request == null || request.networkAttempted) {
                    throw new java.net.ProtocolException("Model network attempt already consumed");
                }
                request.networkAttempted = true;
                return chain.proceed(chain.request());
            })
            .build();

    public static final class SingleRequest {
        private final long started = System.nanoTime();
        private Duration timeout;
        private final boolean captureChatUsage;
        private ReportedUsage reportedUsage;

        public SingleRequest(Duration timeout) {
            this(timeout, false);
        }

        public SingleRequest(Duration timeout, boolean captureChatUsage) {
            this.timeout = timeout;
            this.captureChatUsage = captureChatUsage;
        }

        public record ReportedUsage(long input, long output) {}

        public ReportedUsage reportedUsage() {
            return reportedUsage;
        }

        // SDK 可能在结束原因缺失时无法构造 ChatResponse。完整响应中的真实用量仍可结算。
        private void captureUsage(okhttp3.Response response) {
            if (!captureChatUsage || !response.isSuccessful()) return;
            try {
                long limit = 1024L * 1024;
                byte[] body = response.peekBody(limit + 1).bytes();
                if (body.length > limit) return;
                JsonNode usage = JsonMapper.builder().build().readTree(body).path("usage");
                JsonNode input = usage.path("prompt_tokens");
                JsonNode output = usage.path("completion_tokens");
                if (input.isIntegralNumber()
                        && input.canConvertToInt()
                        && input.asInt() >= 0
                        && output.isIntegralNumber()
                        && output.canConvertToInt()
                        && output.asInt() >= 0) {
                    reportedUsage = new ReportedUsage(input.asInt(), output.asInt());
                }
            } catch (IOException | RuntimeException ignored) {
                // 无法核验完整响应时沿用未知用量，不记录响应原文。
            }
        }

        private boolean enteredTransport;
        private boolean networkAttempted;

        public boolean enteredTransport() {
            return enteredTransport;
        }

        public <T> T run(Supplier<T> action) {
            if (SINGLE_REQUEST.get() != null) throw new IllegalStateException("Nested model request");
            SINGLE_REQUEST.set(this);
            try {
                return duringModelCall(() -> {
                    T result = action.get();
                    // HTTP 已返回但 SDK 解析或结果处理超过期限时，也不能交付成功结果。
                    if (enteredTransport && System.nanoTime() - started >= timeout.toNanos()) {
                        throw ModelFailures.safe("UNKNOWN", new SocketTimeoutException("Model request expired"));
                    }
                    return result;
                });
            } finally {
                SINGLE_REQUEST.remove();
            }
        }
    }

    private volatile boolean cancelled;
    private Call call;
    private boolean modelCallActive;

    public <T> T run(Supplier<T> action) {
        CURRENT.set(this);
        try {
            checkpoint();
            return action.get();
        } finally {
            CURRENT.remove();
        }
    }

    public synchronized void cancel() {
        cancelled = true;
        if (call != null) {
            call.cancel();
        }
    }

    public static void checkpoint() {
        ModelCallCancellation current = CURRENT.get();
        if (current != null && current.cancelled) {
            throw new CancellationException();
        }
    }

    public static <T> T duringModelCall(Supplier<T> action) {
        ModelCallCancellation current = CURRENT.get();
        checkpoint();
        if (current != null) current.modelCallActive = true;
        try {
            return action.get();
        } finally {
            if (current != null) {
                current.modelCallActive = false;
                current.clearCall();
            }
        }
    }

    public static OpenAiHttpClientBuilderCustomizer customizer() {
        return customizer(false);
    }

    public static OpenAiHttpClientBuilderCustomizer scopedCustomizer() {
        return customizer(true);
    }

    private static OpenAiHttpClientBuilderCustomizer customizer(boolean requireModelCallScope) {
        return builder -> builder.interceptor(chain -> {
            ModelCallCancellation current = CURRENT.get();
            if (current != null && (!requireModelCallScope || current.modelCallActive)) {
                current.register(chain.call());
            }
            return chain.proceed(chain.request());
        });
    }

    public static OpenAiHttpClientBuilderCustomizer singleRequestCustomizer(Duration clientTimeout) {
        return builder -> builder.interceptor(chain -> {
            SingleRequest request = SINGLE_REQUEST.get();
            if (request == null) return chain.proceed(chain.request());
            return executeProtected(chain.request(), clientTimeout);
        });
    }

    static okhttp3.Response executeProtected(okhttp3.Request httpRequest, Duration clientTimeout) throws IOException {
        SingleRequest request = SINGLE_REQUEST.get();
        if (request == null) throw new IllegalStateException("Protected request scope required");
        checkpoint();
        if (request.enteredTransport) throw new IOException("Model request already attempted");
        // 重建传输时仍须继承原客户端上限，且不得扩大已预占的请求期限。
        if (clientTimeout.compareTo(request.timeout) < 0) request.timeout = clientTimeout;
        Duration remaining = request.timeout.minusNanos(System.nanoTime() - request.started);
        if (remaining.toMillis() < 1) throw new SocketTimeoutException("Model permit expired before send");
        OkHttpClient client = SINGLE_REQUEST_CLIENT
                .newBuilder()
                .callTimeout(remaining)
                .connectTimeout(remaining)
                .readTimeout(remaining)
                .writeTimeout(remaining)
                .build();
        Call call = client.newCall(httpRequest);
        call.timeout().deadlineNanoTime(request.started + request.timeout.toNanos());
        ModelCallCancellation current = CURRENT.get();
        if (current != null) current.register(call);
        checkpoint();
        request.enteredTransport = true;
        okhttp3.Response response = call.execute();
        request.captureUsage(response);
        return response;
    }

    private synchronized void register(Call candidate) {
        call = candidate;
        if (cancelled) {
            candidate.cancel();
        }
    }

    private synchronized void clearCall() {
        // 同步模型调用返回前仍可能读取响应体，不能在拦截器返回时清理。
        call = null;
    }
}
