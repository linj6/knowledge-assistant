package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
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

        default boolean supports(TrainingExecution execution) {
            return supports(execution.action(), execution.currentStep());
        }

        StepResult execute(ExecutionContext context);
    }

    public final class ExecutionContext {
        private TrainingExecution generation;
        private TrainingContextBuilder.Prepared prepared;
        private List<RecalledMemory> recalled;

        List<RecalledMemory> recall(Supplier<List<RecalledMemory>> load) {
            if (recalled == null) recalled = load.get();
            return recalled;
        }

        void addMastery(tools.jackson.databind.node.ObjectNode input, java.util.UUID point) {
            if (builder != null) builder.addMastery(generation, input, point);
        }

        TrainingContextBuilder.Prepared prepare(
                TrainingBudget.Node node,
                String system,
                tools.jackson.databind.node.ObjectNode input,
                java.util.UUID pointKey,
                TrainingTurn current,
                java.util.List<TrainingLocalContext.Evidence> coreSources) {
            prepared = builder == null
                    ? TrainingContextBuilder.Prepared.empty()
                    : builder.prepare(this, node, system, input, pointKey, current, coreSources);
            return prepared;
        }

        void verifyContext() {
            if (prepared != null) prepared.verify().run();
        }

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

        <T> Optional<T> modelCall(
                TrainingBudget.Call request, Function<Duration, TrainingBudgetedCall.Result<T>> send, String model) {
            return calls.invoke(generation, request, send, model);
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

    public record StepResult(
            String nextStep,
            String patch,
            boolean finished,
            Consumer<TrainingTask> write,
            TrainingAnswerQualification.DeliveredContent contentKind,
            TrainingAnswerQualification.Impact impact,
            String content) {
        public StepResult(String nextStep, String patch, boolean finished, Consumer<TrainingTask> write) {
            this(nextStep, patch, finished, write, null, null, null);
        }
    }

    private final TrainingCheckpoint checkpoint;
    private final TrainingCancellation cancellation;
    private final TrainingCancellationSignals signals;
    private final Step step;
    private final List<Node> nodes;
    private final TrainingBudgetedCall calls;
    private final TrainingLocalDependency dependencies;
    private final TrainingExecutionPolicy policy;
    private final boolean dynamicChain;
    private final TrainingContextBuilder builder;

    @Autowired
    TrainingWorker(
            TrainingCheckpoint checkpoint,
            TrainingCancellation cancellation,
            TrainingCancellationSignals signals,
            ObjectProvider<Node> nodes,
            TrainingBudgetedCall calls,
            TrainingLocalDependency dependencies,
            TrainingExecutionPolicy policy,
            ObjectProvider<TrainingContextBuilder> builders) {
        this.builder = builders.getIfAvailable();
        this.checkpoint = checkpoint;
        this.cancellation = cancellation;
        this.signals = signals;
        this.nodes = nodes.orderedStream().toList();
        this.calls = calls;
        this.dependencies = dependencies;
        this.policy = policy;
        this.dynamicChain = TrainingActionMatrix.dynamicCombinations().stream()
                .allMatch(combo -> this.nodes.stream()
                                .filter(node -> node.supports(combo.action(), combo.step()))
                                .count()
                        == 1);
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
        this.nodes = List.of();
        this.calls = null;
        this.dependencies = null;
        this.policy = null;
        this.dynamicChain = false;
        this.builder = null;
    }

    @Override
    public boolean available() {
        return step != null || !nodes.isEmpty();
    }

    @Override
    public boolean supportsDynamicChain() {
        return dynamicChain;
    }

    @Override
    public boolean supports(TrainingExecution execution) {
        if (step != null) {
            return true;
        }
        return TrainingActionMatrix.worker(execution.action(), execution.currentStep())
                && (!TrainingActionMatrix.dynamic(execution.action(), execution.currentStep())
                        || (policy.permitsDynamic() && (policy.internal() || dynamicChain)))
                && nodes.stream().filter(node -> node.supports(execution)).count() == 1;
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
                context.prepared = null;
                result = guarded(context, executeStep(context));
                if (step == null
                        && !result.finished()
                        && (!TrainingActionMatrix.next(
                                        context.generation().action(),
                                        context.generation().currentStep(),
                                        result.nextStep())
                                || (!policy.internal()
                                        && nodes.stream()
                                                        .filter(node -> node.supports(
                                                                context.generation()
                                                                        .action(),
                                                                result.nextStep()))
                                                        .count()
                                                != 1))) {
                    throw TrainingPlanService.ineligible();
                }
            } catch (CancellationException ex) {
                return;
            } catch (TrainingAdmission.Rejected ex) {
                checkpoint.fail(context.generation(), ex.reason().name());
                return;
            } catch (TrainingBudget.Exhausted exhausted) {
                checkpoint.fail(context.generation(), "BUDGET_EXCEEDED");
                return;
            } catch (RuntimeException ex) {
                checkpoint.fail(context.generation(), "NODE_FAILED");
                return;
            }
            TrainingExecution current = context.generation();
            TrainingExecution next;
            try {
                next = (result.contentKind() == null
                                ? checkpoint.commit(current, result)
                                : checkpoint.commitAssistance(
                                        current, result, result.contentKind(), result.impact(), result.content()))
                        .orElse(null);
            } catch (RuntimeException ex) {
                checkpoint.fail(
                        current,
                        ex instanceof TrainingAdmission.Rejected rejected
                                ? rejected.reason().name()
                                : "CHECKPOINT_WRITE_FAILED");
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
            context.recalled = null;
        }
    }

    private static StepResult guarded(ExecutionContext context, StepResult result) {
        if (context.prepared == null) return result;
        return new StepResult(
                result.nextStep(),
                result.patch(),
                result.finished(),
                task -> {
                    context.verifyContext();
                    result.write().accept(task);
                },
                result.contentKind(),
                result.impact(),
                result.content());
    }

    private StepResult executeStep(ExecutionContext context) {
        if (step == null) {
            TrainingExecution generation = context.generation();
            if (!checkpoint.eligible(generation)) {
                throw new CancellationException();
            }
            ModelCallCancellation.checkpoint();
            if (!supports(generation)) throw TrainingPlanService.ineligible();
            Node node = nodes.stream()
                    .filter(candidate -> candidate.supports(generation))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No training node for the next step"));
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
