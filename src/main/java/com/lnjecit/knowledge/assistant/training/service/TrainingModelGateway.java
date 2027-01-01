package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class TrainingModelGateway {
    record Reply(String text, String finish, ModelFailures.Kind failure, RuntimeException rejection) {
        Reply(String text, String finish, ModelFailures.Kind failure) {
            this(text, finish, failure, null);
        }

        void requireCompleted() {
            if (failure != null) {
                throw new TrainingAdmission.Rejected(
                        switch (failure) {
                            case TIMEOUT -> TrainingAdmission.Rejection.MODEL_TIMEOUT;
                            case RATE_LIMIT -> TrainingAdmission.Rejection.MODEL_RATE_LIMITED;
                            default -> TrainingAdmission.Rejection.MODEL_FAILED;
                        });
            }
            // 只有正常完成的响应可进入结构解析及有限修复。
            if (!"stop".equalsIgnoreCase(finish)) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.MODEL_FAILED);
            }
        }

        boolean transientFailure() {
            return failure == ModelFailures.Kind.TIMEOUT
                    || failure == ModelFailures.Kind.RATE_LIMIT
                    || failure == ModelFailures.Kind.SERVER
                    || failure == ModelFailures.Kind.CONNECTION;
        }
    }

    private final ObjectProvider<ChatModel> models;
    private static final TokenEstimator ESTIMATOR = new TokenEstimator(64);
    // 补证后的请求使用独立调用序号，重试和结构修复仍复用原节点额度。
    private static final int SUPPLEMENT_CHAT_SEQUENCE_OFFSET = 10;

    TrainingModelGateway(ObjectProvider<ChatModel> models) {
        this.models = models;
    }

    boolean fits(TrainingBudget.Node node, String system, String user) {
        return inputTokens(system, user) + node.output <= node.total;
    }

    static long inputTokens(String system, String user) {
        return ESTIMATOR.estimate(system + "\n" + user).estimatedTokens() + 16L;
    }

    boolean available() {
        ChatModel model = models.getIfAvailable();
        return model != null && model.getOptions() instanceof OpenAiChatOptions;
    }

    Reply call(
            TrainingWorker.ExecutionContext context,
            TrainingBudget.Node node,
            TrainingBudget.Attempt attempt,
            String system,
            String user,
            Runnable beforeSend) {
        return call(context, node, attempt, system, user, beforeSend, false);
    }

    Reply call(
            TrainingWorker.ExecutionContext context,
            TrainingBudget.Node node,
            TrainingBudget.Attempt attempt,
            String system,
            String user,
            Runnable beforeSend,
            boolean supplemented) {
        return call(
                context,
                node,
                attempt,
                system,
                user,
                beforeSend,
                sequence(attempt) + (supplemented ? SUPPLEMENT_CHAT_SEQUENCE_OFFSET : 0));
    }

    Reply call(
            TrainingWorker.ExecutionContext context,
            TrainingBudget.Node node,
            TrainingBudget.Attempt attempt,
            String system,
            String user,
            Runnable beforeSend,
            int sequence) {
        ChatModel model = models.getIfAvailable();
        if (model == null || !(model.getOptions() instanceof OpenAiChatOptions options))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.MODEL_UNAVAILABLE);
        long input = inputTokens(system, user);
        if (input + node.output > node.total)
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
        TrainingBudget.Call request =
                new TrainingBudget.Call(TrainingBudget.Resource.CHAT, node, attempt, sequence, input, node.output);
        Reply reply = context.modelCall(
                        request,
                        timeout -> send(model, options, node, system, user, timeout, () -> {
                            context.verifyContext();
                            beforeSend.run();
                        }),
                        options.getModel())
                .orElseThrow(CancellationException::new);
        ModelCallCancellation.checkpoint();
        if (reply.rejection() != null) throw reply.rejection();
        return reply;
    }

    private static int sequence(TrainingBudget.Attempt attempt) {
        return switch (attempt) {
            case NORMAL -> 0;
            case TRANSIENT_RETRY -> 1;
            case STRUCTURE_REPAIR -> 2;
            case SUPPLEMENT -> throw new IllegalArgumentException("Not a chat attempt");
        };
    }

    private static TrainingBudgetedCall.Result<Reply> send(
            ChatModel model,
            OpenAiChatOptions options,
            TrainingBudget.Node node,
            String system,
            String user,
            Duration timeout,
            Runnable beforeSend) {
        long started = System.nanoTime();
        try {
            beforeSend.run();
        } catch (RuntimeException rejected) {
            return new TrainingBudgetedCall.Result<>(
                    new Reply(null, null, null, rejected), TrainingBudget.Outcome.RELEASED, null);
        }
        Duration configured = options.getTimeout();
        Duration effective = configured != null && configured.compareTo(timeout) < 0 ? configured : timeout;
        OpenAiChatOptions request = options.mutate()
                .temperature(
                        switch (node) {
                            case INTENT_RECOGNITION, ASSESSING -> 0.1;
                            case QUESTIONING -> 0.4;
                            default -> 0.2;
                        })
                .maxTokens(node.output)
                .maxRetries(0)
                .timeout(effective)
                .n(1)
                .toolCallbacks(List.of())
                .toolContext(null)
                .toolChoice(null)
                .build();
        Prompt prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(user)), request);
        try {
            ModelCallCancellation.checkpoint();
        } catch (CancellationException cancelled) {
            return new TrainingBudgetedCall.Result<>(
                    new Reply(null, null, null), TrainingBudget.Outcome.RELEASED, null);
        }
        ModelCallCancellation.SingleRequest transport =
                new ModelCallCancellation.SingleRequest(effective.minusNanos(System.nanoTime() - started), true);
        ChatResponse response;
        try {
            response = transport.run(() -> model.call(prompt));
        } catch (RuntimeException failure) {
            ModelFailures.restoreInterrupt(failure);
            ModelCallCancellation.SingleRequest.ReportedUsage reported = transport.reportedUsage();
            if (reported != null) {
                return new TrainingBudgetedCall.Result<>(
                        new Reply(null, null, ModelFailures.Kind.INVALID_RESPONSE),
                        TrainingBudget.Outcome.KNOWN,
                        new TrainingCallBudget.Usage(
                                reported.input(),
                                reported.output(),
                                new TrainingCallBudget.Fee(TrainingCallBudget.FeeKind.UNKNOWN, null)));
            }
            return new TrainingBudgetedCall.Result<>(
                    new Reply(null, null, ModelFailures.classify(failure)),
                    transport.enteredTransport() ? TrainingBudget.Outcome.UNKNOWN : TrainingBudget.Outcome.RELEASED,
                    null);
        }
        Generation generation = response == null ? null : response.getResult();
        String text = generation == null
                        || generation.getOutput() == null
                        || generation.getOutput().hasToolCalls()
                ? null
                : generation.getOutput().getText();
        String finish = generation == null || generation.getMetadata() == null
                ? null
                : generation.getMetadata().getFinishReason();
        if (generation != null
                && generation.getOutput() != null
                && generation.getOutput().hasToolCalls()) {
            finish = "tool_calls";
        }
        Usage usage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        TrainingCallBudget.Usage actual = usage == null
                        || usage instanceof EmptyUsage
                        || usage.getPromptTokens() == null
                        || usage.getCompletionTokens() == null
                        || usage.getPromptTokens() < 0
                        || usage.getCompletionTokens() < 0
                ? null
                : new TrainingCallBudget.Usage(
                        usage.getPromptTokens(),
                        usage.getCompletionTokens(),
                        new TrainingCallBudget.Fee(TrainingCallBudget.FeeKind.UNKNOWN, null));
        return new TrainingBudgetedCall.Result<>(
                new Reply(text, finish, null),
                actual == null ? TrainingBudget.Outcome.UNKNOWN : TrainingBudget.Outcome.KNOWN,
                actual);
    }
}
