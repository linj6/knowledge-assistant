package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.AiCallControl;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

final class TrainingRetrievalControl implements AiCallControl {
    private final long deadline;
    private final TrainingWorker.ExecutionContext context;
    private final TransactionTemplate sql;
    private final JdbcTemplate jdbc;
    private final TrainingBudget.Node node;
    private final Runnable verifyBasis;
    private long sequence;

    TrainingRetrievalControl(
            Duration timeout,
            TrainingWorker.ExecutionContext context,
            TransactionTemplate sql,
            JdbcTemplate jdbc,
            long sequence,
            TrainingBudget.Node node,
            Runnable verifyBasis) {
        this.node = node;
        this.verifyBasis = verifyBasis;
        deadline = System.nanoTime() + timeout.toNanos();
        this.context = context;
        this.sql = sql;
        this.jdbc = jdbc;
        this.sequence = sequence;
    }

    @Override
    public Duration remaining() {
        ModelCallCancellation.checkpoint();
        long nanos = deadline - System.nanoTime();
        if (nanos < 1_000_000L) throw new Stopped("RETRIEVAL_TIMEOUT");
        return Duration.ofNanos(nanos);
    }

    @Override
    public <T> T sql(Supplier<T> query) {
        return sql.execute(status -> {
            jdbc.queryForObject(
                    "SELECT set_config('statement_timeout', ?, true)",
                    String.class,
                    remaining().toMillis() + "ms");
            return query.get();
        });
    }

    @Override
    public <T> T call(Resource resource, Function<Duration, T> send) {
        remaining();
        TrainingBudget.Resource kind = TrainingBudget.Resource.valueOf(resource.name());
        TrainingBudget.Call request =
                new TrainingBudget.Call(kind, node, TrainingBudget.Attempt.NORMAL, sequence++, 0, 0);
        try {
            Attempt<T> result =
                    context.call(request, permit -> execute(permit, send)).orElseThrow(CancellationException::new);
            ModelCallCancellation.checkpoint();
            if (result.failure() != null) throw result.failure();
            return result.value();
        } catch (TrainingBudget.Exhausted exhausted) {
            throw new Stopped("BUDGET_EXCEEDED");
        }
    }

    private <T> TrainingBudgetedCall.Result<Attempt<T>> execute(Duration permit, Function<Duration, T> send) {
        long started = System.nanoTime();
        Duration effective;
        try {
            // 资料派生的检索查询也需在真实底层传输之前重新核验。
            verifyBasis.run();
            Duration outer = remaining();
            // 资格复核消耗的时间也属于原调用 permit，不能重新获得完整时限。
            Duration available = permit.minusNanos(System.nanoTime() - started);
            effective = available.compareTo(outer) < 0 ? available : outer;
            if (effective.toMillis() < 1) throw new Stopped("RETRIEVAL_TIMEOUT");
        } catch (TrainingAdmission.Rejected failure) {
            return result(null, new Stopped("LOCAL_SOURCE_UNAVAILABLE"), TrainingBudget.Outcome.RELEASED);
        } catch (Stopped | CancellationException failure) {
            return result(null, failure, TrainingBudget.Outcome.RELEASED);
        }
        ModelCallCancellation.SingleRequest transport = new ModelCallCancellation.SingleRequest(effective);
        T value;
        try {
            value = transport.run(() -> send.apply(effective));
        } catch (RuntimeException failure) {
            return result(
                    null,
                    failure,
                    transport.enteredTransport() ? TrainingBudget.Outcome.UNKNOWN : TrainingBudget.Outcome.RELEASED);
        }
        if (!transport.enteredTransport()) {
            return result(
                    null,
                    new IllegalStateException("Protected transport unavailable"),
                    TrainingBudget.Outcome.RELEASED);
        }
        return new TrainingBudgetedCall.Result<>(
                new Attempt<>(value, null),
                TrainingBudget.Outcome.KNOWN,
                new TrainingCallBudget.Usage(
                        0, 0, new TrainingCallBudget.Fee(TrainingCallBudget.FeeKind.UNKNOWN, null)));
    }

    private static <T> TrainingBudgetedCall.Result<Attempt<T>> result(
            T value, RuntimeException failure, TrainingBudget.Outcome outcome) {
        return new TrainingBudgetedCall.Result<>(new Attempt<>(value, failure), outcome, null);
    }

    private record Attempt<T>(T value, RuntimeException failure) {}
}
