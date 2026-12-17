package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class TrainingCancellationSignals {
    private static final Logger LOG = LoggerFactory.getLogger(TrainingCancellationSignals.class);
    private final ConcurrentMap<String, ModelCallCancellation> running = new ConcurrentHashMap<>();
    private final ObjectProvider<RedissonClient> redis;
    private RTopic topic;
    private Integer listener;

    TrainingCancellationSignals(ObjectProvider<RedissonClient> redis) {
        this.redis = redis;
    }

    ModelCallCancellation register(TrainingExecution row) {
        ModelCallCancellation token = new ModelCallCancellation();
        if (running.putIfAbsent(key(row), token) != null) {
            throw new IllegalStateException("Training generation already registered");
        }
        try {
            subscribe();
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Training cancellation subscription unavailable, type={}",
                    ex.getClass().getSimpleName());
        }
        return token;
    }

    void unregister(TrainingExecution row, ModelCallCancellation token) {
        running.remove(key(row), token);
    }

    void publish(TrainingExecution row) {
        String key = key(row);
        cancel(key);
        try {
            RTopic channel = channel();
            if (channel != null) {
                channel.publish(key);
            }
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Training cancellation broadcast unavailable, type={}",
                    ex.getClass().getSimpleName());
        }
    }

    private synchronized void subscribe() {
        RTopic channel = channel();
        if (channel != null && listener == null) {
            listener = channel.addListener(String.class, (name, message) -> cancel(message));
        }
    }

    private synchronized RTopic channel() {
        if (topic == null) {
            RedissonClient client = redis.getIfAvailable();
            if (client != null) {
                topic = client.getTopic("knowledge-assistant:training:cancel", StringCodec.INSTANCE);
            }
        }
        return topic;
    }

    private void cancel(String key) {
        ModelCallCancellation token = running.get(key);
        if (token != null) {
            token.cancel();
        }
    }

    private String key(TrainingExecution row) {
        return row.id() + ":" + row.runVersion();
    }

    @PreDestroy
    synchronized void cleanup() {
        if (listener != null) {
            topic.removeListener(listener);
        }
    }
}
