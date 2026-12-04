package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

/** 单次任务内顺序使用的 Chat 预算。 */
public final class StudyChatBudget {
    public static final int INITIAL_TOKENS = 56000;
    private final int initialTokens;
    private final Consumer<Artifact> artifacts;
    private long remaining;

    public StudyChatBudget() {
        this(INITIAL_TOKENS, null);
    }

    public static StudyChatBudget liveExperiment(Consumer<Artifact> artifacts) {
        return new StudyChatBudget(200000, java.util.Objects.requireNonNull(artifacts));
    }

    private StudyChatBudget(int initialTokens, Consumer<Artifact> artifacts) {
        this.initialTokens = initialTokens;
        this.remaining = initialTokens;
        this.artifacts = artifacts;
    }

    public int initialTokens() {
        return initialTokens;
    }

    public Limits outliningLimits() {
        return artifacts == null ? new Limits(24000, 4096) : new Limits(80000, 8192);
    }

    public Limits generatingLimits() {
        return artifacts == null ? new Limits(24000, 6144) : new Limits(100000, 12288);
    }

    public record Limits(int requestTokens, int outputTokens) {}

    public record Artifact(String stage, String kind, Object content) {}

    public record Request(
            StudyModelCall call,
            String system,
            String user,
            Double temperature,
            Long timeoutMillis,
            Integer maxRetries,
            int requestLimit,
            long remainingBefore,
            List<String> injectedEvidenceIds,
            List<String> excludedEvidenceIds) {}

    public record Response(String text, Charge usage, long remainingAfter) {}

    public record Violation(String rule, String path) {}

    public void diagnostic(String stage, Violation violation) {
        emit(stage, "diagnostic", violation);
    }

    private void emit(String stage, String kind, Object content) {
        if (artifacts != null) artifacts.accept(new Artifact(stage, kind, content));
    }

    private Charge lastCall;
    private long requestElapsedMillis;

    public int limit(int nodeLimit) {
        return (int) Math.min(nodeLimit, remaining());
    }

    public ChatResponse invoke(
            StudyModelCall call,
            List<String> evidenceIds,
            List<String> excludedIds,
            int requestLimit,
            Prompt prompt,
            Supplier<ChatResponse> request) {
        ChatOptions options = prompt.getOptions();
        Long timeoutMillis = options instanceof OpenAiChatOptions openAi && openAi.getTimeout() != null
                ? openAi.getTimeout().toMillis()
                : null;
        if (artifacts != null) {
            // 只保存重建 Chat 输入需要的字段，禁止序列化含凭据的 options。
            Integer retries = options instanceof OpenAiChatOptions openAi ? openAi.getMaxRetries() : null;
            emit(
                    call.promptVersion(),
                    "request",
                    new Request(
                            call,
                            prompt.getSystemMessage().getText(),
                            prompt.getUserMessage().getText(),
                            options.getTemperature(),
                            timeoutMillis,
                            retries,
                            requestLimit,
                            remaining(),
                            evidenceIds,
                            excludedIds));
        }
        // 调用异常且没有响应时，按估算输入和预留输出扣减。
        charge(call, null, evidenceIds);
        long started = System.nanoTime();
        try {
            ChatResponse response = request.get();
            requestElapsedMillis = (System.nanoTime() - started) / 1_000_000;
            return response;
        } catch (RuntimeException failure) {
            List<String> types = new ArrayList<>();
            for (Throwable cause = failure; cause != null && types.size() < 16; cause = cause.getCause()) {
                types.add(cause.getClass().getName());
            }
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            StudyModelCall failed = new StudyModelCall(
                    call.modelName(),
                    call.promptVersion(),
                    null,
                    null,
                    elapsedMillis,
                    call.estimatedInputTokens(),
                    call.maxOutputTokens());
            // 仅保留类型和时长，不保存异常消息、堆栈或原始异常对象。
            lastCall = new Charge(
                    failed,
                    lastCall.tokens(),
                    Source.UNKNOWN,
                    evidenceIds,
                    new Failure(List.copyOf(types), timeoutMillis));
            emit(call.promptVersion(), "failure", new Response(null, lastCall, remaining()));
            throw failure;
        }
    }

    public long requestElapsedMillis() {
        return requestElapsedMillis;
    }

    public void received(StudyModelCall call, String output) {
        remaining += lastCall.tokens();
        Long estimatedOutput =
                output == null ? null : new TokenEstimator(0).estimate(output).estimatedTokens();
        charge(call, estimatedOutput, lastCall.evidenceIds());
        // 保留 SDK 返回的未经业务处理的文本，再进行 JSON 解析及校验。
        emit(call.promptVersion(), "response", new Response(output, lastCall, remaining()));
    }

    private void charge(StudyModelCall call, Long estimatedOutput, List<String> evidenceIds) {
        TokenUsage usage = call.usage();
        Long actual = null;
        if (usage != null) {
            if (usage.totalTokens() != null && usage.totalTokens() > 0) {
                actual = usage.totalTokens().longValue();
            } else if (usage.promptTokens() != null
                    && usage.promptTokens() > 0
                    && usage.completionTokens() != null
                    && usage.completionTokens() >= 0) {
                actual = (long) usage.promptTokens() + usage.completionTokens();
            }
        }
        Source source = actual != null ? Source.ACTUAL : estimatedOutput != null ? Source.ESTIMATED : Source.UNKNOWN;
        long tokens =
                switch (source) {
                    case ACTUAL -> actual;
                    case ESTIMATED -> call.estimatedInputTokens() + estimatedOutput;
                    case UNKNOWN -> call.estimatedInputTokens() + call.maxOutputTokens();
                };
        remaining -= tokens;
        lastCall = new Charge(call, tokens, source, evidenceIds, null);
    }

    public long remaining() {
        return Math.max(0, remaining);
    }

    public Charge takeLastCall() {
        Charge call = lastCall;
        lastCall = null;
        return call;
    }

    public enum Source {
        ACTUAL,
        ESTIMATED,
        UNKNOWN
    }

    public record Failure(List<String> exceptionTypes, Long configuredTimeoutMillis) {}

    /** UNKNOWN 时 tokens 仅表示预算预留额。 */
    public record Charge(StudyModelCall call, long tokens, Source source, List<String> evidenceIds, Failure failure) {}
}
