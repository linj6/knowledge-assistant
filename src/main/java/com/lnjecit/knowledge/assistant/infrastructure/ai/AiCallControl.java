package com.lnjecit.knowledge.assistant.infrastructure.ai;

import java.time.Duration;
import java.util.function.Function;
import java.util.function.Supplier;

/** 请求内调用控制。普通检索沿用原传输路径和配置。 */
public interface AiCallControl {
    enum Resource {
        EMBEDDING,
        RERANK
    }

    final class Stopped extends IllegalStateException {
        public Stopped(String reason) {
            super(reason);
        }
    }

    <T> T call(Resource resource, Function<Duration, T> send);

    <T> T sql(Supplier<T> query);

    Duration remaining();

    final class Scope {
        private static final ThreadLocal<AiCallControl> CURRENT = new ThreadLocal<>();

        private Scope() {}

        public static AiCallControl current() {
            return CURRENT.get();
        }

        public static <T> T run(AiCallControl control, Supplier<T> work) {
            AiCallControl previous = CURRENT.get();
            CURRENT.set(control);
            try {
                return work.get();
            } finally {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        }

        public static <T> T storage(Supplier<T> query) {
            AiCallControl control = current();
            return control == null ? query.get() : control.sql(query);
        }

        public static void propagate(RuntimeException failure) {
            if (current() != null
                    && (failure instanceof Stopped || failure instanceof java.util.concurrent.CancellationException))
                throw failure;
        }

        public static void checkpoint() {
            AiCallControl control = current();
            if (control != null) control.remaining();
        }
    }
}
