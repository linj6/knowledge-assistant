package com.lnjecit.knowledge.assistant.infrastructure.ai;

import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** DashScope 原生 HTTP Rerank 适配器，负责请求、响应校验及候选 ID 映射。
 * 不负责 M2 的混合检索、RRF 融合或完整重排编排。 */
public final class DashScopeReranker implements Reranker {
    private static final int MAX_RESPONSE_BYTES = 262144;
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpClient client;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public DashScopeReranker(URI endpoint, String apiKey, String model, Duration timeout) {
        // HTTP 仅允许本机 Fake；线上配置另行强制 HTTPS，地址只来自可信配置。
        if (endpoint == null
                || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null
                || endpoint.getFragment() != null
                || !("https".equals(endpoint.getScheme())
                        || ("http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())))
                || apiKey == null
                || apiKey.isBlank()
                || apiKey.chars().anyMatch(c -> c < 32 || c == 127)
                || !"qwen3-rerank".equals(model)
                || timeout == null
                || timeout.isZero()
                || timeout.isNegative()) throw new IllegalArgumentException("Invalid rerank client configuration");
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        FailureLog.registerCredential(apiKey);
        this.model = model;
        this.timeout = timeout;
        // 禁止重定向，避免鉴权信息发送到其他地址；不添加自动重试，限制费用和调用次数。
        client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public List<RerankResult> rerank(String query, List<RerankCandidate> candidates, int topN) {
        if (query == null || query.isBlank() || topN < 1 || candidates == null || candidates.size() > 500)
            throw new IllegalArgumentException("Invalid rerank input");
        // 固定本次发送顺序，避免调用方修改列表后，响应 index 指向不同业务候选。
        List<RerankCandidate> snapshot = new ArrayList<>(candidates);
        HashSet<String> ids = new HashSet<>();
        for (RerankCandidate candidate : snapshot) {
            if (candidate == null
                    || candidate.id() == null
                    || candidate.id().isBlank()
                    || candidate.text() == null
                    || candidate.text().isBlank()
                    || !ids.add(candidate.id())) throw new IllegalArgumentException("Invalid rerank candidate");
        }
        snapshot = List.copyOf(snapshot);
        if (snapshot.isEmpty()) return List.of();
        int count = Math.min(topN, snapshot.size());
        try {
            // 供应商只需要正文；业务 ID 留在本地，按原始 index 关联，不能按文本匹配或响应位置关联。
            List<String> documents =
                    snapshot.stream().map(RerankCandidate::text).toList();
            Map<String, Object> input = Map.of("query", query, "documents", documents);
            Map<String, Object> parameters = Map.of("top_n", count, "return_documents", false);
            Map<String, Object> requestBody = Map.of("model", model, "input", input, "parameters", parameters);
            String body = mapper.writeValueAsString(requestBody);
            AiCallControl control = AiCallControl.Scope.current();
            if (control != null) {
                List<RerankCandidate> fixed = snapshot;
                return control.call(AiCallControl.Resource.RERANK, ignored -> protectedRequest(body, fixed, count));
            }
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            ModelCallLog log = ModelCallLog.transport("RERANK");
            log.input(model);
            CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request, info -> {
                log.output(info.statusCode());
                return limitedBody();
            });
            HttpResponse<byte[]> response;
            try {
                // 总时限覆盖响应体读取，防止只收到响应头后持续阻塞。
                response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException ex) {
                pending.cancel(true);
                throw ModelFailures.rerankFailure(ModelFailures.Kind.TIMEOUT, ex);
            } catch (ExecutionException ex) {
                throw ModelFailures.rerankFailure(ModelFailures.classify(ex), ex);
            } catch (InterruptedException ex) {
                pending.cancel(true);
                throw ex;
            }
            if (response.statusCode() != 200)
                throw ModelFailures.rerankFailure(
                        ModelFailures.httpStatus(response.statusCode()), providerFailure(response));
            return parse(response.body(), snapshot, count);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ModelFailures.rerankFailure(ModelFailures.Kind.OTHER, ex);

        } catch (RuntimeException ex) {
            AiCallControl.Scope.propagate(ex);
            if (ex instanceof ModelFailures.SafeModelException safe) throw safe;
            // 保留原始因果链，由最终日志边界记录异常类型和堆栈。
            throw ModelFailures.rerankFailure(ModelFailures.Kind.OTHER, ex);
        }
    }

    private List<RerankResult> protectedRequest(String body, List<RerankCandidate> candidates, int count) {
        okhttp3.Request request = new okhttp3.Request.Builder()
                .url(endpoint.toString())
                .header("Authorization", "Bearer " + apiKey)
                .post(okhttp3.RequestBody.create(body, okhttp3.MediaType.get("application/json")))
                .build();
        ModelCallLog log = ModelCallLog.transport("RERANK");
        log.input(model);
        try (okhttp3.Response response = ModelCallCancellation.executeProtected(request, timeout)) {
            log.output(response.code());
            if (response.code() != 200) throw ModelFailures.rerankFailure(ModelFailures.httpStatus(response.code()));
            byte[] bytes = response.body().byteStream().readNBytes(MAX_RESPONSE_BYTES + 1);
            if (bytes.length > MAX_RESPONSE_BYTES) throw invalid();
            return parse(bytes, candidates, count);
        } catch (java.io.IOException failure) {
            throw ModelFailures.rerankFailure(ModelFailures.classify(failure), failure);
        }
    }

    private ModelFailures.ProviderHttpException providerFailure(HttpResponse<byte[]> response) {
        String code = null;
        String requestId = response.headers().firstValue("x-request-id").orElse(null);
        try {
            JsonNode error = mapper.readTree(response.body());
            code = error.path("code").asText(null);
            if (requestId == null) requestId = error.path("request_id").asText(null);
        } catch (RuntimeException ignored) {
            // 非 JSON 错误响应仍保留 HTTP 状态。
        }
        return new ModelFailures.ProviderHttpException(response.statusCode(), code, requestId);
    }

    private List<RerankResult> parse(byte[] body, List<RerankCandidate> snapshot, int count) {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JacksonException ex) {
            // 只有解析响应时的 JSON 错误属于协议失败，不能把任意运行时异常都归入此类。
            throw (ModelFailures.SafeModelException) invalid().initCause(ex);
        }
        if (root == null) throw invalid();
        JsonNode results = root.path("output").path("results");
        // 截断后必须恰好返回 min(topN,N) 项；任何缺失或非法项都整次失败，不能交付部分结果。
        if (root.has("code") || !results.isArray() || results.size() != count) throw invalid();
        record Indexed(int index, double score) {}
        List<Indexed> validated = new ArrayList<>();
        HashSet<Integer> seen = new HashSet<>();
        for (JsonNode item : results) {
            JsonNode index = item.path("index");
            JsonNode score = item.path("relevance_score");
            // index 必须在本次输入范围内且唯一；分数必须是有限的 [0,1] 数字。
            if (!index.isIntegralNumber()
                    || !index.canConvertToInt()
                    || index.asInt() < 0
                    || index.asInt() >= snapshot.size()
                    || !seen.add(index.asInt())
                    || !score.isNumber()
                    || !Double.isFinite(score.asDouble())
                    || score.asDouble() < 0
                    || score.asDouble() > 1) throw invalid();
            validated.add(new Indexed(index.asInt(), score.asDouble()));
        }
        // 全部校验后按分数降序、原始 index 升序排序，保证同分结果确定且不依赖响应顺序。
        validated.sort(Comparator.comparingDouble(Indexed::score).reversed().thenComparingInt(Indexed::index));
        return validated.stream()
                .map(item -> new RerankResult(snapshot.get(item.index()).id(), item.score()))
                .toList();
    }

    private static ModelFailures.SafeModelException invalid() {
        return ModelFailures.rerankFailure(ModelFailures.Kind.INVALID_RESPONSE);
    }

    // 在累积字节前检查大小，避免异常或恶意响应无限占用内存；不回显原始响应。
    private static HttpResponse.BodySubscriber<byte[]> limitedBody() {
        HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private long size;

            public CompletionStage<byte[]> getBody() {
                return delegate.getBody();
            }

            public void onSubscribe(Flow.Subscription value) {
                subscription = value;
                delegate.onSubscribe(value);
            }

            public void onNext(List<ByteBuffer> buffers) {
                for (ByteBuffer buffer : buffers) size += buffer.remaining();
                if (size > MAX_RESPONSE_BYTES) {
                    subscription.cancel();
                    delegate.onError(invalid());
                } else delegate.onNext(buffers);
            }

            public void onError(Throwable error) {
                delegate.onError(error);
            }

            public void onComplete() {
                delegate.onComplete();
            }
        };
    }
}
