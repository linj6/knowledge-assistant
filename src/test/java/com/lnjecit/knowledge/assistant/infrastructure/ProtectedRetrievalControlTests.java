package com.lnjecit.knowledge.assistant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.Endpoint;
import com.lnjecit.knowledge.assistant.infrastructure.ai.AiCallControl;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.DeadlineElasticsearchTransport;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ProtectedRetrievalControlTests {
    @Test
    void restoresNestedScopeAndDoesNotAdaptOrdinaryConcurrentCalls() {
        AiCallControl outer = mock(AiCallControl.class);
        AiCallControl inner = mock(AiCallControl.class);
        AiCallControl.Scope.run(outer, () -> {
            assertThatThrownBy(() -> AiCallControl.Scope.run(inner, () -> {
                        assertThat(AiCallControl.Scope.current()).isSameAs(inner);
                        throw new AiCallControl.Stopped("BUDGET_EXCEEDED");
                    }))
                    .hasMessage("BUDGET_EXCEEDED");
            assertThat(CompletableFuture.supplyAsync(AiCallControl.Scope::current)
                            .join())
                    .isNull();
            assertThat(AiCallControl.Scope.current()).isSameAs(outer);
            return null;
        });
        assertThat(AiCallControl.Scope.current()).isNull();
        assertThat(AiCallControl.Scope.storage(() -> "ordinary")).isEqualTo("ordinary");
    }

    @Test
    void storeDeadlineCancelsPendingRequest() {
        AiCallControl control = mock(AiCallControl.class);
        when(control.remaining()).thenReturn(Duration.ofMillis(120));
        ElasticsearchTransport delegate = mock(ElasticsearchTransport.class);
        CompletableFuture<Object> pending = new CompletableFuture<>();
        when(delegate.performRequestAsync(any(), any(), isNull())).thenReturn(pending);
        DeadlineElasticsearchTransport transport = new DeadlineElasticsearchTransport(delegate, control);
        Endpoint<Object, Object, Object> endpoint = endpoint();
        assertThatThrownBy(() -> transport.performRequest("query", endpoint, null))
                .isInstanceOf(SocketTimeoutException.class);
        assertThat(pending.isCancelled()).isTrue();
    }

    @Test
    void storeCancellationStopsTheWaitBeforeDeadline() throws Exception {
        AiCallControl control = mock(AiCallControl.class);
        when(control.remaining()).thenReturn(Duration.ofSeconds(30));
        ElasticsearchTransport delegate = mock(ElasticsearchTransport.class);
        CompletableFuture<Object> pending = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1);
        when(delegate.performRequestAsync(any(), any(), isNull())).thenAnswer(invocation -> {
            entered.countDown();
            return pending;
        });
        DeadlineElasticsearchTransport transport = new DeadlineElasticsearchTransport(delegate, control);
        ModelCallCancellation token = new ModelCallCancellation();
        Endpoint<Object, Object, Object> endpoint = endpoint();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = pool.submit(() -> token.run(() -> {
                assertThatThrownBy(() -> transport.performRequest("query", endpoint, null))
                        .isInstanceOf(CancellationException.class);
                return null;
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            token.cancel();
            task.get(3, TimeUnit.SECONDS);
            assertThat(pending.isCancelled()).isTrue();
        }
    }

    @SuppressWarnings("unchecked")
    private static Endpoint<Object, Object, Object> endpoint() {
        return mock(Endpoint.class);
    }
}
