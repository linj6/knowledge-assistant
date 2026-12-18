package com.lnjecit.knowledge.assistant.infrastructure.elasticsearch;

import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.Endpoint;
import co.elastic.clients.transport.TransportOptions;
import com.lnjecit.knowledge.assistant.infrastructure.ai.AiCallControl;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public record DeadlineElasticsearchTransport(ElasticsearchTransport delegate, AiCallControl control)
        implements ElasticsearchTransport {
    @Override
    public <Q, R, E> R performRequest(Q request, Endpoint<Q, R, E> endpoint, TransportOptions options)
            throws IOException {
        long timeout = control.remaining().toNanos();
        long start = System.nanoTime();
        CompletableFuture<R> response = performRequestAsync(request, endpoint, options);
        try {
            // 短间隔检查取消，限制整次存储请求的等待，而非只限制响应间隔。
            while (true) {
                ModelCallCancellation.checkpoint();
                long remaining = timeout - (System.nanoTime() - start);
                if (remaining <= 0) throw new SocketTimeoutException("Retrieval store deadline exceeded");
                try {
                    return response.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS);
                } catch (TimeoutException waiting) {
                    // 继续等待同一请求，检查执行资格。
                }
            }
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof IOException io) throw io;
            throw new IOException(failure.getCause());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException();
        } finally {
            if (!response.isDone()) response.cancel(true);
        }
    }

    @Override
    public <Q, R, E> CompletableFuture<R> performRequestAsync(
            Q request, Endpoint<Q, R, E> endpoint, TransportOptions options) {
        return delegate.performRequestAsync(request, endpoint, options);
    }

    @Override
    public JsonpMapper jsonpMapper() {
        return delegate.jsonpMapper();
    }

    @Override
    public TransportOptions options() {
        return delegate.options();
    }

    @Override
    public void close() {
        // 请求级视图不拥有共享传输。
    }
}
