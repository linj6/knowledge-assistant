package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Call;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Outcome;
import com.lnjecit.knowledge.assistant.training.service.TrainingCallBudget.Permit;
import com.lnjecit.knowledge.assistant.training.service.TrainingCallBudget.Usage;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class TrainingBudgetedCall {
    public record Result<T>(T value, Outcome outcome, Usage usage) {
        public Result {
            Objects.requireNonNull(value);
            if (outcome == null || outcome == Outcome.PENDING || (outcome == Outcome.KNOWN) != (usage != null)) {
                throw TrainingBudget.invalid();
            }
        }
    }

    private final TrainingCallBudget budget;

    TrainingBudgetedCall(TrainingCallBudget budget) {
        this.budget = budget;
    }

    public <T> Optional<T> invoke(TrainingExecution generation, Call call, Function<Duration, Result<T>> send) {
        return invoke(generation, call, send, null);
    }

    <T> Optional<T> invoke(TrainingExecution generation, Call call, Function<Duration, Result<T>> send, String model) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Training calls require an unbound thread");
        }
        Objects.requireNonNull(send);
        long started = System.nanoTime();
        // 预占事务返回时已经提交，外部调用只持有超时和调用身份。
        Optional<Permit> reserved = budget.reserve(generation, call);
        if (reserved.isEmpty()) {
            return Optional.empty();
        }
        Permit permit = reserved.get();
        Duration timeout = permit.timeout().minusNanos(System.nanoTime() - started);
        try {
            if (timeout.isNegative() || timeout.isZero()) {
                throw new CancellationException();
            }
            ModelCallCancellation.checkpoint();
        } catch (CancellationException ex) {
            budget.settle(generation, permit, Outcome.RELEASED, null);
            throw ex;
        }
        Result<T> result;
        try {
            result = Objects.requireNonNull(send.apply(timeout));
        } catch (RuntimeException ex) {
            try {
                budget.settle(
                        generation,
                        permit,
                        Outcome.UNKNOWN,
                        null,
                        Duration.ofNanos(System.nanoTime() - started).toMillis(),
                        model);
            } catch (RuntimeException settlementFailure) {
                ex.addSuppressed(settlementFailure);
            }
            throw ex;
        }
        return budget.settle(
                        generation,
                        permit,
                        result.outcome(),
                        result.usage(),
                        Duration.ofNanos(System.nanoTime() - started).toMillis(),
                        model)
                ? Optional.of(result.value())
                : Optional.empty();
    }
}
