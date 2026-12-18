package com.lnjecit.knowledge.assistant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.OpenAiChatModel;

class TrainingModelTransportTests {
    @Test
    void guardedTransportDoesNotFollowRedirectsOrRepeatAnAttempt() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger original = new AtomicInteger();
        AtomicInteger redirected = new AtomicInteger();
        server.createContext("/v1/chat/completions", exchange -> {
            original.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Location", "/redirect");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            redirected.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            OpenAiChatModel model = model(server);
            ModelCallCancellation.SingleRequest permit = new ModelCallCancellation.SingleRequest(Duration.ofSeconds(5));
            assertThat(catchThrowable(() -> permit.run(() -> model.call("first"))))
                    .isNotNull();
            assertThat(catchThrowable(() -> permit.run(() -> model.call("second"))))
                    .isNotNull();
            assertThat(permit.enteredTransport()).isTrue();
            assertThat(original.get()).isOne();
            assertThat(redirected.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void permitBoundsActualHttpAndExpiredPermitNeverSends() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        installBlockingHandler(server, entered, release, calls);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            OpenAiChatModel model = model(server);
            ModelCallCancellation.SingleRequest expired = new ModelCallCancellation.SingleRequest(Duration.ZERO);
            assertThat(catchThrowable(() -> expired.run(() -> model.call("expired"))))
                    .isNotNull();
            assertThat(expired.enteredTransport()).isFalse();
            ModelCallCancellation.SingleRequest permit = new ModelCallCancellation.SingleRequest(Duration.ofSeconds(2));
            var running = pool.submit(() -> catchThrowable(() -> permit.run(() -> model.call("timeout"))));
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(ModelFailures.classify(running.get(4, TimeUnit.SECONDS))).isEqualTo(ModelFailures.Kind.TIMEOUT);
            assertThat(calls.get()).isOne();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void cancelReachesTheActualProtectedCall() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        installBlockingHandler(server, entered, release, calls);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            OpenAiChatModel model = model(server);
            ModelCallCancellation token = new ModelCallCancellation();
            ModelCallCancellation.SingleRequest permit =
                    new ModelCallCancellation.SingleRequest(Duration.ofSeconds(20));
            var running =
                    pool.submit(() -> catchThrowable(() -> token.run(() -> permit.run(() -> model.call("cancel")))));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            token.cancel();
            assertThat(running.get(4, TimeUnit.SECONDS)).isNotNull();
            assertThat(calls.get()).isOne();
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static void installBlockingHandler(
            HttpServer server, CountDownLatch entered, CountDownLatch release, AtomicInteger calls) {
        server.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            entered.countDown();
            try {
                release.await(6, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    private static OpenAiChatModel model(HttpServer server) {
        ModelProperties settings = new ModelProperties();
        settings.setEnabled(true);
        settings.setApiKey("offline-transport-stub");
        settings.setChatModel("stub");
        settings.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        settings.setChatTimeoutSeconds(30);
        return new ModelConfiguration().chatModel(settings);
    }
}
