package com.lnjecit.knowledge.assistant.study;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 单次任务内顺序使用的 Chat 预算。 */
public final class StudyChatBudget {
    public static final int INITIAL_TOKENS = 56000;
    private static final Limits PLANNING = new Limits(8000, 2048);
    private static final TokenEstimator OUTPUT_ESTIMATOR = new TokenEstimator(0);
    private static final TokenEstimator TOOL_CALL_ESTIMATOR = new TokenEstimator(8);
    private final int initialTokens;
    private final boolean live;
    private final Duration chatTimeout;
    private final StudyExecutionObserver observer;
    private final int exploringTotal;
    private final Consumer<Artifact> artifacts;
    private final List<Charge> charges = new ArrayList<>();
    private Violation nodeDiagnostic;
    private long remaining;
    private ExplorationResult failedExploration;

    public void recordFailedExploration(ExplorationResult result) {
        failedExploration = result;
    }

    public ExplorationResult failedExploration() {
        return failedExploration;
    }

    private final Long taskId;

    public ModelCallLog logScope(String stage) {
        return ModelCallLog.open(stage, taskId);
    }

    public void logModelFailure(Logger logger, String stage, Throwable failure) {
        FailureLog.model(logger, stage, failure);
    }

    public StudyChatBudget() {
        this(false, false, null);
    }

    public static StudyChatBudget liveExperiment(Consumer<Artifact> artifacts) {
        return new StudyChatBudget(true, false, Objects.requireNonNull(artifacts));
    }

    public static StudyChatBudget dynamic() {
        return new StudyChatBudget(false, true, null);
    }

    public static StudyChatBudget liveDynamic() {
        return new StudyChatBudget(true, true, null);
    }

    public static StudyChatBudget liveDynamic(Consumer<Artifact> artifacts) {
        return new StudyChatBudget(true, true, Objects.requireNonNull(artifacts));
    }

    private static String explorationRound(int sequence) {
        return String.format(Locale.ROOT, "exploring-round-%03d", sequence);
    }

    public void explorationTools(int sequence, Supplier<?> content) {
        if (artifacts != null) emit(explorationRound(sequence), "tools", content.get());
    }

    private StudyChatBudget(boolean live, boolean dynamic, Consumer<Artifact> artifacts) {
        this(live, dynamic, artifacts, null, null, null);
    }

    public static StudyChatBudget business(boolean dynamic, Duration chatTimeout, StudyExecutionObserver observer) {
        return new StudyChatBudget(false, dynamic, null, Objects.requireNonNull(chatTimeout), observer, null);
    }

    public static StudyChatBudget business(
            boolean dynamic, Duration chatTimeout, StudyExecutionObserver observer, long taskId) {
        return new StudyChatBudget(false, dynamic, null, Objects.requireNonNull(chatTimeout), observer, taskId);
    }

    private StudyChatBudget(
            boolean live,
            boolean dynamic,
            Consumer<Artifact> artifacts,
            Duration chatTimeout,
            StudyExecutionObserver observer,
            Long taskId) {
        this.taskId = taskId;
        this.live = live;
        this.chatTimeout = chatTimeout;
        this.observer = observer;
        this.initialTokens = chatTimeout != null
                ? (dynamic ? 200000 : 120000)
                : dynamic ? (live ? 300000 : 100000) : (live ? 200000 : INITIAL_TOKENS);
        this.remaining = initialTokens;
        this.exploringTotal = dynamic ? (live ? 100000 : 40000) : 0;
        this.artifacts = artifacts;
    }

    public int initialTokens() {
        return initialTokens;
    }

    public Limits planningLimits() {
        return PLANNING;
    }

    public Limits outliningLimits() {
        if (chatTimeout != null) return new Limits(50000, 6144);
        return live ? new Limits(80000, 8192) : new Limits(24000, 4096);
    }

    public Limits generatingLimits() {
        if (chatTimeout != null) return new Limits(80000, 10240);
        return live ? new Limits(100000, 12288) : new Limits(24000, 6144);
    }

    public OpenAiChatOptions chatOptions(OpenAiChatOptions options) {
        return chatTimeout == null
                ? options
                : options.mutate()
                        .timeout(observer.limitChatTimeout(chatTimeout))
                        .build();
    }

    public Duration limitWait(Duration configured) {
        return observer == null ? configured : observer.limitChatTimeout(configured);
    }

    public void checkpoint() {
        if (observer != null) observer.checkpoint();
    }

    public int initialEvidenceLimit() {
        return live ? 12000 : 6000;
    }

    public int toolResponseLimit() {
        return live ? 4000 : 2000;
    }

    public int toolBatchResponseLimit() {
        return 2 * toolResponseLimit();
    }

    public int exploringTotalLimit() {
        return exploringTotal;
    }

    public Limits exploringLimits() {
        if (exploringTotal == 0) return new Limits(0, 0);
        if (live) return new Limits(32000, 2048);
        return new Limits(chatTimeout != null ? 24000 : 16000, 2048);
    }

    public int exploringAvailable() {
        long used = charges.stream()
                .filter(charge -> charge.stage() == Stage.EXPLORING)
                .mapToLong(Charge::tokens)
                .sum();
        return (int) Math.min(limit(exploringLimits().requestTokens()), Math.max(0, exploringTotal - used));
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

    public record MessageArtifact(
            String type,
            String text,
            List<AssistantMessage.ToolCall> toolCalls,
            List<ToolResponseMessage.ToolResponse> toolResponses,
            String reasoningContent) {

        static MessageArtifact from(Message message) {
            return new MessageArtifact(
                    message.getMessageType().getValue(),
                    message.getText(),
                    message instanceof AssistantMessage assistant ? assistant.getToolCalls() : List.of(),
                    message instanceof ToolResponseMessage tool ? tool.getResponses() : List.of(),
                    message.getMetadata().get("reasoningContent") instanceof String reasoning ? reasoning : null);
        }
    }

    public record ExplorationRequest(
            Request request,
            List<MessageArtifact> messages,
            List<ToolDefinitionArtifact> tools,
            Double topP,
            Boolean replayReasoningContent,
            Integer candidates,
            int configuredRequestLimit) {}

    public record ToolDefinitionArtifact(String name, String description, String inputSchema) {
        static ToolDefinitionArtifact from(ToolDefinition definition) {
            return new ToolDefinitionArtifact(definition.name(), definition.description(), definition.inputSchema());
        }
    }

    public record ExplorationResponse(Charge usage, long remainingAfter, List<OutputArtifact> outputs) {}

    public record OutputArtifact(MessageArtifact message, String finishReason) {
        static OutputArtifact from(Generation generation) {
            return new OutputArtifact(
                    generation.getOutput() == null ? null : MessageArtifact.from(generation.getOutput()),
                    generation.getMetadata() == null
                            ? null
                            : generation.getMetadata().getFinishReason());
        }
    }

    public record WorkflowFailure(
            Stage stage, String error, List<String> causeTypes, long elapsedMillis, List<Charge> charges) {}

    public void workflowFailure(Stage stage, String error, RuntimeException failure, long elapsedMillis) {
        if (artifacts == null) return;
        try {
            emit(
                    "workflow",
                    "failure",
                    new WorkflowFailure(stage, error, causeTypes(failure), elapsedMillis, charges()));
        } catch (RuntimeException artifactFailure) {
            failure.addSuppressed(artifactFailure);
        }
    }

    public record Violation(String rule, String path) {}

    public void diagnostic(String stage, Violation violation) {
        if (nodeDiagnostic == null) nodeDiagnostic = violation;
        emit(stage, "diagnostic", violation);
    }

    Violation takeNodeDiagnostic() {
        Violation violation = nodeDiagnostic;
        nodeDiagnostic = null;
        return violation;
    }

    private void emit(String stage, String kind, Object content) {
        if (artifacts != null) artifacts.accept(new Artifact(stage, kind, content));
    }

    public record Invocation(ChatResponse response, String text, StudyModelCall call) {}

    public int limit(int nodeLimit) {
        return (int) Math.min(nodeLimit, remaining());
    }

    public Invocation invoke(
            Stage stage,
            StudyModelCall call,
            List<String> evidenceIds,
            List<String> excludedIds,
            int requestLimit,
            Prompt prompt,
            Supplier<ChatResponse> request) {
        return invoke(stage, call, evidenceIds, excludedIds, requestLimit, prompt, request, true);
    }

    public Invocation invoke(
            Stage stage,
            StudyModelCall call,
            List<String> evidenceIds,
            List<String> excludedIds,
            int requestLimit,
            Prompt prompt,
            Supplier<ChatResponse> request,
            boolean includeReplayPayload) {
        checkpoint();
        int stageLimit =
                switch (stage) {
                    case PLANNING -> planningLimits().requestTokens();
                    case EXPLORING -> exploringAvailable();
                    case OUTLINING -> outliningLimits().requestTokens();
                    case GENERATING -> generatingLimits().requestTokens();
                    case VALIDATING -> 0;
                };
        long reserved = call.estimatedInputTokens() + call.maxOutputTokens();
        if (call.estimatedInputTokens() < 0
                || call.maxOutputTokens() <= 0
                || reserved <= 0
                || reserved > Math.min(limit(requestLimit), stageLimit)
                || (stage == Stage.EXPLORING
                        && call.maxOutputTokens() > exploringLimits().outputTokens())) {
            throw new IllegalArgumentException("REQUEST_BUDGET_EXCEEDED");
        }
        List<String> evidence = List.copyOf(evidenceIds);
        int sequence =
                (int) charges.stream().filter(charge -> charge.stage() == stage).count() + 1;
        boolean exploration = stage == Stage.EXPLORING;
        String artifactStage = exploration ? explorationRound(sequence) : call.promptVersion();
        ChatOptions options = prompt.getOptions();
        Long timeoutMillis = options instanceof OpenAiChatOptions openAi && openAi.getTimeout() != null
                ? openAi.getTimeout().toMillis()
                : null;
        if (includeReplayPayload && artifacts != null) {
            // 只保存重建 Chat 输入需要的字段，禁止序列化含凭据的 options。
            Integer retries = options instanceof OpenAiChatOptions openAi ? openAi.getMaxRetries() : null;
            Request input = new Request(
                    call,
                    prompt.getSystemMessage().getText(),
                    prompt.getUserMessage().getText(),
                    options.getTemperature(),
                    timeoutMillis,
                    retries,
                    requestLimit,
                    remaining(),
                    evidenceIds,
                    excludedIds);
            Object content = input;
            if (exploration && options instanceof OpenAiChatOptions openAi) {
                content = new ExplorationRequest(
                        input,
                        prompt.getInstructions().stream()
                                .map(MessageArtifact::from)
                                .toList(),
                        openAi.getToolCallbacks().stream()
                                .map(callback -> ToolDefinitionArtifact.from(callback.getToolDefinition()))
                                .toList(),
                        openAi.getTopP(),
                        openAi.getReplayReasoningContent(),
                        openAi.getN(),
                        exploringLimits().requestTokens());
            }
            emit(artifactStage, "request", content);
        }
        // 发起请求前预扣，收到响应后在业务解析前完成结算。
        remaining -= reserved;
        long started = System.nanoTime();
        ChatResponse response;
        try {
            response = request.get();
        } catch (RuntimeException failure) {
            // 仅保留异常类型、耗时及预留额度。
            StudyModelCall failed = new StudyModelCall(
                    call.modelName(),
                    call.promptVersion(),
                    null,
                    null,
                    elapsedMillis(started),
                    call.estimatedInputTokens(),
                    call.maxOutputTokens());
            Charge charge = new Charge(
                    stage,
                    sequence,
                    failed,
                    reserved,
                    Source.UNKNOWN,
                    evidence,
                    List.copyOf(excludedIds),
                    new Failure(causeTypes(failure), timeoutMillis));
            charges.add(charge);
            try {
                emit(artifactStage, "failure", new Response(null, charge, remaining()));
            } catch (RuntimeException artifactFailure) {
                failure.addSuppressed(artifactFailure);
            }
            throw failure;
        }

        long elapsed = elapsedMillis(started);
        Generation generation = response == null || response.getResults().isEmpty() ? null : response.getResult();
        AssistantMessage output = generation == null ? null : generation.getOutput();
        String text = output == null ? null : output.getText();
        String finish = generation == null || generation.getMetadata() == null
                ? null
                : generation.getMetadata().getFinishReason();
        String modelName = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getModel();
        if (modelName == null || modelName.isBlank()) modelName = call.modelName();
        Usage sourceUsage = response == null || response.getMetadata() == null
                ? null
                : response.getMetadata().getUsage();
        TokenUsage usage = sourceUsage == null || sourceUsage instanceof EmptyUsage
                ? null
                : new TokenUsage(
                        sourceUsage.getPromptTokens(), sourceUsage.getCompletionTokens(), sourceUsage.getTotalTokens());
        StudyModelCall completed = new StudyModelCall(
                modelName,
                call.promptVersion(),
                usage,
                finish,
                elapsed,
                call.estimatedInputTokens(),
                call.maxOutputTokens());

        Long actual = actualTokens(usage);
        Long estimatedOutput = actual == null ? estimateOutput(output) : null;
        Source source = actual != null ? Source.ACTUAL : estimatedOutput != null ? Source.ESTIMATED : Source.UNKNOWN;
        long tokens =
                switch (source) {
                    case ACTUAL -> actual;
                    case ESTIMATED -> call.estimatedInputTokens() + estimatedOutput;
                    case UNKNOWN -> reserved;
                };
        remaining += reserved - tokens;
        Charge charge =
                new Charge(stage, sequence, completed, tokens, source, evidence, List.copyOf(excludedIds), null);
        charges.add(charge);
        if (includeReplayPayload && artifacts != null) {
            Object content = exploration
                    ? new ExplorationResponse(
                            charge,
                            remaining(),
                            response == null
                                    ? List.of()
                                    : response.getResults().stream()
                                            .map(item -> item == null ? null : OutputArtifact.from(item))
                                            .toList())
                    : new Response(text, charge, remaining());
            emit(artifactStage, "response", content);
        }
        return new Invocation(response, text, completed);
    }

    private static List<String> causeTypes(Throwable failure) {
        List<String> types = new ArrayList<>();
        for (Throwable cause = failure; cause != null && types.size() < 16; cause = cause.getCause()) {
            types.add(cause.getClass().getName());
        }
        return List.copyOf(types);
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static Long estimateOutput(AssistantMessage output) {
        if (output == null) return null;
        String text = output.getText();
        List<AssistantMessage.ToolCall> toolCalls = output.getToolCalls();
        if (text == null && toolCalls.isEmpty()) return null;
        long tokens = text == null ? 0 : OUTPUT_ESTIMATOR.estimate(text).estimatedTokens();
        // 每个工具调用额外计入结构开销，再估算名称、ID 和参数。
        for (AssistantMessage.ToolCall tool : toolCalls) {
            if (tool == null) return null;
            tokens += TOOL_CALL_ESTIMATOR
                    .estimate(Objects.toString(tool.name(), "")
                            + Objects.toString(tool.id(), "")
                            + Objects.toString(tool.arguments(), ""))
                    .estimatedTokens();
        }
        return tokens;
    }

    private static Long actualTokens(TokenUsage usage) {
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
        return actual;
    }

    public long remaining() {
        return Math.max(0, remaining);
    }

    public List<Charge> charges() {
        return List.copyOf(charges);
    }

    public enum Source {
        ACTUAL,
        ESTIMATED,
        UNKNOWN
    }

    public record Failure(List<String> exceptionTypes, Long configuredTimeoutMillis) {}

    /** UNKNOWN 时 tokens 仅表示预算预留额。 */
    public record Charge(
            Stage stage,
            int sequence,
            StudyModelCall call,
            long tokens,
            Source source,
            List<String> evidenceIds,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> excludedEvidenceIds,
            Failure failure) {}
}
