package com.lnjecit.knowledge.assistant.study.service;

import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.LongCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
public class StudyTaskMaintenance {
    static final String CANCEL_CHANNEL = "knowledge-assistant:study:cancel";
    private static final Logger LOG = LoggerFactory.getLogger(StudyTaskMaintenance.class);
    private final StudyTaskMapper tasks;
    private final StudyTaskExecutor executor;
    private final RedissonClient redis;
    private final long pendingMillis;
    private final long executionMillis;
    private final long cancelMillis;
    private RTopic topic;
    private Integer listener;
    private boolean closed;

    public StudyTaskMaintenance(
            StudyTaskMapper tasks,
            StudyTaskExecutor executor,
            RedissonClient redis,
            @Value("${assistant.study.pending-timeout:600s}") Duration pending,
            @Value("${assistant.study.execution-timeout:600s}") Duration execution,
            @Value("${assistant.study.cancel-cleanup-timeout:180s}") Duration cancel) {
        this.tasks = tasks;
        this.executor = executor;
        this.redis = redis;
        pendingMillis = pending.toMillis();
        executionMillis = execution.toMillis();
        cancelMillis = cancel.toMillis();
        if (pendingMillis <= 0 || executionMillis <= 0 || cancelMillis <= 0) {
            throw new IllegalArgumentException("专题学习超时配置必须为正数");
        }
    }

    @Scheduled(fixedDelayString = "${assistant.study.scan-interval:60s}")
    public void scan() {
        try {
            tasks.expireTasks(pendingMillis, executionMillis, cancelMillis);
        } finally {
            subscribe();
        }
    }

    private synchronized void subscribe() {
        if (closed || listener != null) return;
        try {
            topic = redis.getTopic(CANCEL_CHANNEL, LongCodec.INSTANCE);
            listener = topic.addListener(Long.class, (channel, id) -> executor.cancelLocal(id));
        } catch (RedisException failure) {
            // Redis 暂不可用时，下一轮扫描重试订阅，执行线程仍通过数据库检查取消。
            LOG.warn("专题学习取消频道订阅失败");
        }
    }

    @PreDestroy
    synchronized void unsubscribe() {
        closed = true;
        if (listener != null) {
            try {
                topic.removeListener(listener);
            } catch (RedisException failure) {
                LOG.warn("专题学习取消频道退订失败");
            }
        }
    }
}
