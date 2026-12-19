package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.infrastructure.ai.AiCallControl;
import com.lnjecit.knowledge.assistant.infrastructure.ai.DashScopeReranker;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.RerankCandidate;
import com.lnjecit.knowledge.assistant.infrastructure.ai.Reranker;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TrainingRetrievalTimeoutTests {
    @ParameterizedTest
    @CsvSource({
        "EMBEDDING,1,6,6,true,false",
        "RERANK,1,6,6,true,false",
        "EMBEDDING,1,6,6,true,true",
        "RERANK,1,6,6,true,true",
        "EMBEDDING,6,1,6,true,true",
        "RERANK,6,1,6,true,true",
        "EMBEDDING,6,6,1,true,false",
        "RERANK,6,6,1,true,false",
        "EMBEDDING,1,6,6,false,true",
        "RERANK,1,6,6,false,true"
    })
    void slowResponseTimesOutAtShortestDeadline(
            AiCallControl.Resource resource,
            int clientSeconds,
            int permitSeconds,
            int outerSeconds,
            boolean guarded,
            boolean sendHeadersFirst)
            throws Exception {
        exercise(resource, clientSeconds, permitSeconds, outerSeconds, guarded, sendHeadersFirst, false, false);
    }

    @ParameterizedTest
    @CsvSource({"EMBEDDING", "RERANK"})
    void timelyResponseIsAccepted(AiCallControl.Resource resource) throws Exception {
        exercise(resource, 6, 6, 6, true, false, true, false);
    }

    @ParameterizedTest
    @CsvSource({"EMBEDDING", "RERANK"})
    void cancellationInterruptsActualHttp(AiCallControl.Resource resource) throws Exception {
        exercise(resource, 20, 20, 20, true, true, false, true);
    }

    private static void exercise(
            AiCallControl.Resource resource,
            int clientSeconds,
            int permitSeconds,
            int outerSeconds,
            boolean guarded,
            boolean sendHeadersFirst,
            boolean timely,
            boolean cancel)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        byte[] body = response(resource).getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                if (sendHeadersFirst) {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body, 0, 1);
                    exchange.getResponseBody().flush();
                }
                entered.countDown();
                if (!timely) release.await(4, TimeUnit.SECONDS);
                if (!sendHeadersFirst) exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody()
                        .write(body, sendHeadersFirst ? 1 : 0, body.length - (sendHeadersFirst ? 1 : 0));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(executor);
            server.start();
            try {
                Supplier<Object> request = request(resource, server, clientSeconds);
                AtomicReference<TrainingBudget.Outcome> settlement = new AtomicReference<>();
                TrainingWorker.ExecutionContext context = mock(TrainingWorker.ExecutionContext.class);
                when(context.call(any(), any())).thenAnswer(invocation -> {
                    Function<Duration, TrainingBudgetedCall.Result<Object>> send = invocation.getArgument(1);
                    TrainingBudgetedCall.Result<Object> result = send.apply(Duration.ofSeconds(permitSeconds));
                    settlement.set(result.outcome());
                    return Optional.of(result.value());
                });
                TrainingRetrievalControl control = new TrainingRetrievalControl(
                        Duration.ofSeconds(outerSeconds),
                        context,
                        null,
                        null,
                        0,
                        TrainingBudget.Node.PLANNING,
                        () -> {});
                long start = System.nanoTime();
                Supplier<Throwable> invoke = () -> catchThrowable(() -> {
                    Object result = guarded ? AiCallControl.Scope.run(control, request) : request.get();
                    assertThat(result).isNotNull();
                });
                Throwable failure;
                if (cancel) {
                    ModelCallCancellation token = new ModelCallCancellation();
                    var pending = executor.submit(() -> token.run(invoke));
                    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                    start = System.nanoTime();
                    token.cancel();
                    failure = pending.get(3, TimeUnit.SECONDS);
                } else {
                    failure = invoke.get();
                }
                Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
                if (timely) {
                    assertThat(failure).isNull();
                } else if (cancel) {
                    assertThat(failure).isInstanceOf(CancellationException.class);
                    assertThat(elapsed).isLessThan(Duration.ofSeconds(3));
                } else {
                    assertThat(ModelFailures.classify(failure)).isEqualTo(ModelFailures.Kind.TIMEOUT);
                    assertThat(elapsed).isLessThan(Duration.ofSeconds(3));
                }
                assertThat(requests.get()).isOne();
                if (guarded)
                    assertThat(settlement.get())
                            .isEqualTo(timely ? TrainingBudget.Outcome.KNOWN : TrainingBudget.Outcome.UNKNOWN);
            } finally {
                release.countDown();
                server.stop(0);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"EMBEDDING", "RERANK"})
    void sourceVerificationConsumesOriginalPermit(AiCallControl.Resource resource) {
        TrainingWorker.ExecutionContext context = mock(TrainingWorker.ExecutionContext.class);
        AtomicReference<TrainingBudget.Outcome> settlement = new AtomicReference<>();
        when(context.call(any(), any())).thenAnswer(invocation -> {
            Function<Duration, TrainingBudgetedCall.Result<Object>> send = invocation.getArgument(1);
            TrainingBudgetedCall.Result<Object> result = send.apply(Duration.ofMillis(100));
            settlement.set(result.outcome());
            return Optional.of(result.value());
        });
        TrainingRetrievalControl control = new TrainingRetrievalControl(
                Duration.ofSeconds(6), context, null, null, 0, TrainingBudget.Node.PLANNING, () -> {
                    try {
                        Thread.sleep(Duration.ofMillis(250));
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException();
                    }
                });
        Throwable failure = catchThrowable(() -> control.call(resource, timeout -> {
            throw new AssertionError("Expired permit must not enter transport");
        }));
        assertThat(failure).isInstanceOf(AiCallControl.Stopped.class).hasMessage("RETRIEVAL_TIMEOUT");
        assertThat(settlement.get()).isEqualTo(TrainingBudget.Outcome.RELEASED);
    }

    private static Supplier<Object> request(AiCallControl.Resource resource, HttpServer server, int timeout) {
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        if (resource == AiCallControl.Resource.RERANK) {
            Reranker reranker = new DashScopeReranker(
                    URI.create(endpoint + "/rerank"), "offline-stub", "qwen3-rerank", Duration.ofSeconds(timeout));
            return () -> reranker.rerank("query", List.of(new RerankCandidate("id", "text")), 1);
        }
        ModelProperties properties = new ModelProperties();
        properties.setApiKey("offline-stub");
        properties.setBaseUrl(endpoint + "/v1");
        properties.setEmbeddingModel("text-embedding-v4");
        properties.setDimensions(1024);
        properties.setTimeoutSeconds(timeout);
        SharedEmbeddingService service =
                new SharedEmbeddingService(new ModelConfiguration().embeddingModel(properties));
        return () -> service.embed("query");
    }

    private static String response(AiCallControl.Resource resource) {
        return resource == AiCallControl.Resource.RERANK
                ? "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.8}]}}"
                : "{\"object\":\"list\",\"model\":\"text-embedding-v4\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[1"
                        + ",0".repeat(1023) + "]}],\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}";
    }
}
