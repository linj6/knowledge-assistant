package com.lnjecit.knowledge.assistant.training.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 动态训练正式启用由 TR-04C 门禁控制；内部测试可显式装配已授权的实现。 */
@Component
public final class TrainingExecutionPolicy {
    private final boolean enabled;
    private final boolean internal;

    @Autowired
    TrainingExecutionPolicy(@Value("${assistant.training.dynamic-enabled:false}") boolean enabled) {
        this(enabled, false);
    }

    TrainingExecutionPolicy(boolean enabled, boolean internal) {
        this.enabled = enabled;
        this.internal = internal;
    }

    boolean enabled() {
        return enabled;
    }

    boolean internal() {
        return internal;
    }

    boolean permitsDynamic() {
        return enabled || internal;
    }
}
