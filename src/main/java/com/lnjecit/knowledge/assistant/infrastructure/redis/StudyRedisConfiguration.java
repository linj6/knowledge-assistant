package com.lnjecit.knowledge.assistant.infrastructure.redis;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
public class StudyRedisConfiguration {
    @Bean(destroyMethod = "shutdown")
    RedissonClient studyRedissonClient(DataRedisConnectionDetails details, DataRedisProperties properties) {
        DataRedisConnectionDetails.Standalone standalone = details.getStandalone();
        boolean ssl = properties.getSsl().isEnabled()
                || details.getSslBundle() != null
                || (properties.getUrl() != null && properties.getUrl().startsWith("rediss:"));
        String scheme = ssl ? "rediss" : "redis";
        String host = standalone.getHost();
        if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
        Config config = new Config();
        // 首次提交时连接 Redis，以便连接故障由任务接口返回业务错误。
        config.setLazyInitialization(true);
        SingleServerConfig server = config.useSingleServer()
                .setAddress(scheme + "://" + host + ":" + standalone.getPort())
                .setDatabase(standalone.getDatabase())
                .setRetryAttempts(0);
        if (StringUtils.hasLength(details.getUsername())) server.setUsername(details.getUsername());
        if (StringUtils.hasLength(details.getPassword())) server.setPassword(details.getPassword());
        if (properties.getConnectTimeout() != null) {
            server.setConnectTimeout(
                    Math.toIntExact(properties.getConnectTimeout().toMillis()));
        }
        if (properties.getTimeout() != null) {
            server.setTimeout(Math.toIntExact(properties.getTimeout().toMillis()));
        }
        return Redisson.create(config);
    }
}
