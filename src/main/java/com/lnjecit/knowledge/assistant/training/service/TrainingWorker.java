package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public final class TrainingWorker implements TrainingDispatch.Worker {
    private static final Logger LOG = LoggerFactory.getLogger(TrainingWorker.class);

    public interface Step {
        StepResult execute(TrainingExecution generation);
    }

    /** 正式节点须声明可处理的动作和步骤。资格判定不执行外部调用或业务写入。 */
    public interface Node {
        boolean supports(String action, String step);

        StepResult execute(ExecutionContext context);
    }

    public final class ExecutionContext {
        private TrainingExecution generation;

        private ExecutionContext(TrainingExecution generation) {
            this.generation = generation;
        }

        public TrainingExecution generation() {
            return generation;
        }

        public <T> Optional<T> call(
                TrainingBudget.Call request, Function<Duration, TrainingBudgetedCall.Result<T>> send) {
            return calls.invoke(generation, request, send);
        }

        public void updateLocalDependency(TrainingLocalDependency.RemainingWork work) {
            generation = dependencies.update(generation, work).orElseThrow(CancellationException::new);
        }
    }

    public enum RetryReason {
        TRANSIENT,
        INVALID_STRUCTURE
    }

    public static final class RetryableStepException extends RuntimeException {
        private final RetryReason reason;

        public RetryableStepException(RetryReason reason) {
            this.reason = Objects.requireNonNull(reason);
        }
    }

    public record StepResult(String nextStep, String patch, boolean finished, Consumer<TrainingTask> write) {}

    private final TrainingCheckpoint checkpoint;
    private final TrainingCancellation cancellation;
    private final TrainingCancellationSignals signals;
    private final Step step;
    private final Node node;
    private final TrainingBudgetedCall calls;
    private final TrainingLocalDependency dependencies;

    @Autowired
    TrainingWorker(
            TrainingCheckpoint checkpoint,
            TrainingCancellation cancellation,
            TrainingCancellationSignals signals,
            Optional<Node> node,
            TrainingBudgetedCall calls,
            TrainingLocalDependency dependencies) {
        this.checkpoint = checkpoint;
        this.cancellation = cancellation;
        this.signals = signals;
        this.node = node.orElse(null);
        this.calls = calls;
        this.dependencies = dependencies;
        this.step = null;
    }

    // 确定性节点由测试显式装配，正式容器只使用 Node 入口。
    public TrainingWorker(
            TrainingCheckpoint checkpoint,
            TrainingCancellation cancellation,
            TrainingCancellationSignals signals,
            Step step) {
        this.checkpoint = checkpoint;
        this.cancellation = cancellation;
        this.signals = signals;
        this.step = Objects.requireNonNull(step);
        this.node = null;
        this.calls = null;
        this.dependencies = null;
    }

    @Override
    public boolean available() {
        return step != null || node != null;
    }

    @Override
    public boolean supports(TrainingExecution execution) {
        if (step != null) {
            return true;
        }
        return node != null && node.supports(execution.action(), execution.currentStep());
    }

    @Override
    public void execute(TrainingExecution generation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Training worker requires an unbound thread");
        }
        if (!supports(generation)) {
            throw new IllegalStateException("No training node for the claimed step");
        }
        ModelCallCancellation token = signals.register(generation);
        try {
            token.run(() -> {
                runSteps(generation);
                return null;
            });
        } finally {
            signals.unregister(generation, token);
            cancellation.acknowledge(generation);
        }
    }

    private void runSteps(TrainingExecution generation) {
        ExecutionContext context = new ExecutionContext(generation);
        while (true) {
            StepResult result;
            try {
                result = executeStep(context);
            } catch (CancellationException ex) {
                return;
            } catch (TrainingAdmission.Rejected ex) {
                checkpoint.fail(context.generation(), ex.reason().name());
                return;
            } catch (RuntimeException ex) {
                checkpoint.fail(context.generation(), "NODE_FAILED");
                return;
            }
            TrainingExecution current = context.generation();
            TrainingExecution next;
            try {
                next = checkpoint.commit(current, result).orElse(null);
            } catch (RuntimeException ex) {
                checkpoint.fail(current, "CHECKPOINT_WRITE_FAILED");
                throw ex;
            }
            if (next == null) {
                LOG.debug("Training write fenced, executionId={}, runVersion={}", current.id(), current.runVersion());
                return;
            }
            if (result.finished()) {
                return;
            }
            context.generation = next;
        }
    }

    private StepResult executeStep(ExecutionContext context) {
        if (step == null) {
            TrainingExecution generation = context.generation();
            if (!checkpoint.eligible(generation)) {
                throw new CancellationException();
            }
            ModelCallCancellation.checkpoint();
            if (node == null || !node.supports(generation.action(), generation.currentStep())) {
                throw new IllegalStateException("No training node for the next step");
            }
            // 正式节点的重试或修复通过新的预算预占计数。
            return node.execute(context);
        }
        TrainingExecution generation = context.generation();
        EnumSet<RetryReason> used = EnumSet.noneOf(RetryReason.class);
        while (checkpoint.eligible(generation)) {
            ModelCallCancellation.checkpoint();
            try {
                return step.execute(generation);
            } catch (RetryableStepException ex) {
                if (!used.add(ex.reason)) {
                    throw ex;
                }
            }
        }
        throw new CancellationException();
    }
}
