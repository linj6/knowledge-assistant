package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyQuery;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.DynamicSummary;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 单任务同步探索，使用 Spring AI 组装完整工具消息历史。 */
public final class StudyExplorationLoop {
    private static final Logger LOG = LoggerFactory.getLogger(StudyExplorationLoop.class);
    private static final String SEARCH = "searchKnowledge";
    private static final String LIST = "listDocuments";
    private static final String READ = "readDocumentChunks";
    private static final Set<String> TOOLS = Set.of(SEARCH, LIST, READ);
    static final String PROMPT_VERSION = "study-exploring-v2";
    // 为后续调用保留状态、分页字段和少量证据编号的序列化空间。
    private static final int MINIMUM_RESPONSE_TOKENS = 256;
    private static final int MAX_OUTPUT = 2048;
    private static final TokenEstimator ESTIMATOR = new TokenEstimator(16);
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    private static final ToolCallingManager MANAGER = ToolCallingManager.builder()
            .resolutionFallbackEnabled(false)
            .unlimitedCallsPerTool()
            .unlimitedTotalToolCalls()
            .toolExecutionExceptionProcessor(failure -> {
                throw failure;
            })
            .build();

    private final ChatModel model;
    private final List<ToolCallback> callbacks;
    private final LongSupplier nanoTime;

    public StudyExplorationLoop(ChatModel model, StudyKnowledgeTools tools) {
        this(model, tools, System::nanoTime);
    }

    StudyExplorationLoop(ChatModel model, StudyKnowledgeTools tools, LongSupplier nanoTime) {
        this.model = Objects.requireNonNull(model);
        this.nanoTime = nanoTime;
        callbacks = Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> TOOLS.contains(callback.getToolDefinition().name()))
                .toList();
    }

    public record Limits(int chats, int batch, int total, int searches, int lists, int reads, Duration time) {
        public Limits {
            if (chats < 0 || batch < 0 || total < 0 || searches < 0 || lists < 0 || reads < 0 || time.isNegative()) {
                throw new IllegalArgumentException("INVALID_EXPLORATION_LIMITS");
            }
            time.toNanos();
        }

        public static Limits defaults() {
            return new Limits(5, 3, 10, 6, 2, 4, Duration.ofSeconds(180));
        }

        private int perTool(String name) {
            return switch (name) {
                case SEARCH -> searches;
                case LIST -> lists;
                case READ -> reads;
                default -> 0;
            };
        }
    }

    public enum Stop {
        EMPTY_SNAPSHOT,
        INITIAL_RETRIEVAL_FAILED,
        MODEL_FINISHED,
        MAX_CHAT_CALLS,
        MAX_TOOL_CALLS,
        REQUEST_TOKEN_LIMIT,
        BUDGET_EXHAUSTED,
        TIME_LIMIT,
        MODEL_FAILURE,
        INVALID_TOOL_CALL,
        FRAMEWORK_FAILURE,
        FATAL_ERROR,
        CANCELLED
    }

    public record Round(int chargeSequence, long remainingBefore, long remainingAfter, List<ToolExecution> tools) {}

    public record ToolExecution(
            String id,
            String name,
            String status,
            long elapsedMillis,
            boolean accessedService,
            List<String> obtainedIds,
            List<String> addedIds,
            List<String> returnedIds,
            List<String> repeatedIds,
            List<String> excludedIds,
            Integer retrievalIndex,
            Integer page,
            Integer documentCount,
            String failureType) {}

    private record ToolArtifact(ToolCall call, ToolExecution execution, String response) {}

    public record RejectedRequest(long estimatedInputTokens, int reservedOutputTokens, int requestLimit) {}

    long estimateInput(Prompt prompt) {
        return estimate(prompt, callbacks);
    }

    boolean fitsInitial(Prompt prompt, StudyChatBudget budget) {
        return estimateInput(prompt) + MAX_OUTPUT <= budget.exploringAvailable();
    }

    public record Result(
            Stop reason,
            int chatCallCount,
            int toolRoundCount,
            int toolCallCount,
            int executedToolCount,
            long elapsedMillis,
            List<Message> history,
            String failureType,
            List<String> visibleIds,
            boolean toolFailure,
            List<Round> rounds,
            RejectedRequest rejectedRequest) {}

    public Result run(
            Prompt initial,
            ExplorationContext context,
            StudyChatBudget budget,
            Limits limits,
            List<QueryRetrievalResult> initialRetrievals) {
        return run(initial, context, budget, limits, initialRetrievals, List.of(), List.of());
    }

    Result run(
            Prompt initial,
            ExplorationContext context,
            StudyChatBudget budget,
            Limits limits,
            List<QueryRetrievalResult> initialRetrievals,
            List<String> injected,
            List<String> excluded) {
        Run run = new Run(context, limits, initial.getInstructions(), nanoTime, budget, initialRetrievals.size());
        run.visible.addAll(injected);
        run.excluded.addAll(excluded);
        for (QueryRetrievalResult retrieval : initialRetrievals) {
            RetrievalStatus status = retrieval.diagnostics().status();
            if (status == RetrievalStatus.SUCCESS || status == RetrievalStatus.EMPTY_RESULT) {
                run.completed.add(new Key(SEARCH, StudyQuery.key(retrieval.query()), 0));
            }
        }
        try {
            return explore(initial, budget, run);
        } catch (TimeLimit ignored) {
            return run.result(Stop.TIME_LIMIT, null);
        } catch (RuntimeException failure) {
            Stop reason = failure instanceof CancellationException
                            || Thread.currentThread().isInterrupted()
                    ? Stop.CANCELLED
                    : Stop.FATAL_ERROR;
            LOG.debug(
                    "Exploration stopped: reason={}, chats={}, rounds={}, attempts={}, executed={}, type={}",
                    reason,
                    run.chats,
                    run.rounds,
                    run.attempts,
                    run.executed(),
                    failure.getClass().getName());
            List<QueryRetrievalResult> diagnostics = new ArrayList<>(initialRetrievals);
            diagnostics.addAll(context.dynamicRetrievals());
            Result result = run.result(reason, failure);
            budget.recordFailedExploration(new ExplorationResult(
                    List.of(),
                    diagnostics,
                    context.snapshot().snapshotHash(),
                    result.elapsedMillis(),
                    ExplorationResult.Status.FAILED,
                    summary(result, run.initialIds, evidenceIds(context), injected, excluded)));
            throw failure;
        }
    }

    private Result explore(Prompt initial, StudyChatBudget budget, Run run) {
        OpenAiChatOptions.Builder options = model.getOptions() instanceof OpenAiChatOptions configured
                ? configured.mutate()
                : OpenAiChatOptions.builder();
        if (initial.getOptions() != null)
            options.combineWith(initial.getOptions().mutate());
        List<ToolCallback> registered =
                callbacks.stream().map(callback -> run.wrap(callback)).toList();
        // 模型请求仅携带工具定义，任务上下文只交给本地执行 Manager。
        OpenAiChatOptions requestOptions = options.toolCallbacks(callbacks)
                .toolContext(null)
                .maxTokens(MAX_OUTPUT)
                .maxCompletionTokens(null)
                .maxRetries(0)
                .n(1)
                .build();
        OpenAiChatOptions executionOptions = requestOptions
                .mutate()
                .toolCallbacks(registered)
                .toolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, run.context))
                .build();
        while (true) {
            run.checkpoint();
            if (run.chats >= run.limits.chats()) return run.result(Stop.MAX_CHAT_CALLS, null);
            int available = budget.exploringAvailable();
            Prompt estimatedRequest = new Prompt(run.history, requestOptions);
            long input = estimateInput(estimatedRequest);
            int requestLimit = budget.exploringLimits().requestTokens();
            if (requestLimit > 0 && input + MAX_OUTPUT > requestLimit) {
                run.rejectedRequest = new RejectedRequest(input, MAX_OUTPUT, requestLimit);
                LOG.info(
                        "Exploration stopped: reason={}, estimatedInputTokens={}, reservedOutputTokens={}, requestLimit={}",
                        Stop.REQUEST_TOKEN_LIMIT,
                        input,
                        MAX_OUTPUT,
                        requestLimit);
                return run.result(Stop.REQUEST_TOKEN_LIMIT, null);
            }
            if (input + MAX_OUTPUT > available) return run.result(Stop.BUDGET_EXHAUSTED, null);
            StudyModelCall pending =
                    new StudyModelCall(requestOptions.getModel(), PROMPT_VERSION, null, null, 0, input, MAX_OUTPUT);
            ChatResponse response;
            run.checkpoint();
            Duration remainingTime = Duration.ofNanos(Math.max(1, run.remainingNanos()));
            OpenAiChatOptions chatOptions = budget.chatOptions(requestOptions);
            Duration configuredTimeout = chatOptions.getTimeout();
            // 缩短已配置的模型请求超时，本地工具仍通过边界检查执行软期限。
            Prompt request = configuredTimeout == null || configuredTimeout.compareTo(remainingTime) > 0
                    ? new Prompt(
                            run.history,
                            chatOptions.mutate().timeout(remainingTime).build())
                    : new Prompt(run.history, chatOptions);
            long remainingBefore = budget.remaining();
            int callsBefore = run.chats;
            try {
                response = ModelCallCancellation.duringModelCall(() -> budget.invoke(
                                Stage.EXPLORING,
                                pending,
                                List.copyOf(run.visible),
                                run.excluded.stream()
                                        .filter(id -> !run.visible.contains(id))
                                        .toList(),
                                available,
                                request,
                                () -> {
                                    run.chats++;
                                    run.submitted = List.copyOf(run.visible);
                                    return model.call(request);
                                }))
                        .response();
            } catch (RuntimeException failure) {
                propagateFatal(failure);
                return run.result(Stop.MODEL_FAILURE, failure);
            } finally {
                if (run.chats > callsBefore) {
                    run.modelRounds.add(new Round(run.chats, remainingBefore, budget.remaining(), List.of()));
                }
            }
            if (response == null
                    || response.getResults().size() != 1
                    || response.getResult().getOutput() == null) {
                run.checkpoint();
                return run.result(Stop.FRAMEWORK_FAILURE, null);
            }
            AssistantMessage output = response.getResult().getOutput();
            if (!output.hasToolCalls()) {
                run.checkpoint();
                run.history = new ArrayList<>(run.history);
                run.history.add(output);
                return run.result(Stop.MODEL_FINISHED, null);
            }
            run.batch = output.getToolCalls();
            run.toolArtifacts.clear();
            Stop stopped = Stop.FRAMEWORK_FAILURE;
            RuntimeException frameworkFailure = null;
            RuntimeException propagated = null;
            try {
                run.checkpoint();
                stopped = executeBatch(response, executionOptions, budget, run);
            } catch (TimeLimit stop) {
                stopped = Stop.TIME_LIMIT;
                propagated = stop;
                throw stop;
            } catch (RuntimeException failure) {
                try {
                    propagateFatal(failure);
                } catch (RuntimeException fatal) {
                    stopped = fatal instanceof CancellationException
                                    || Thread.currentThread().isInterrupted()
                            ? Stop.CANCELLED
                            : Stop.FATAL_ERROR;
                    propagated = fatal;
                    throw fatal;
                }
                frameworkFailure = failure;
                stopped = Stop.FRAMEWORK_FAILURE;
            } finally {
                try {
                    run.finishBatch(budget, stopped);
                } catch (RuntimeException artifactFailure) {
                    if (propagated == null) throw artifactFailure;
                    propagated.addSuppressed(artifactFailure);
                }
            }
            if (stopped != null) return run.result(stopped, frameworkFailure);
        }
    }

    private Stop executeBatch(ChatResponse response, OpenAiChatOptions options, StudyChatBudget budget, Run run) {
        Stop rejected = run.validate(run.batch);
        if (rejected != null) return rejected;
        run.callsRemaining = run.batch.size();
        run.responseRemaining = budget.toolBatchResponseLimit();
        run.batchVisible.clear();
        if ((long) run.callsRemaining * MINIMUM_RESPONSE_TOKENS > run.responseRemaining) {
            return Stop.FRAMEWORK_FAILURE;
        }
        run.rounds++;
        run.history = MANAGER.executeToolCalls(new Prompt(run.history, options), response)
                .conversationHistory();
        run.visible.addAll(run.batchVisible);
        run.toolArtifacts.forEach(
                artifact -> run.excluded.addAll(artifact.execution().excludedIds()));
        return null;
    }

    static long estimate(Prompt request, List<ToolCallback> callbacks) {
        long total = 0;
        for (Message message : request.getInstructions()) {
            total += tokens(message.getMessageType().getValue(), message.getText());
            if (message instanceof AssistantMessage assistant) {
                // OpenAI 适配器会重放这些字段，保留原消息并计入估算。
                if (!(request.getOptions() instanceof OpenAiChatOptions options)
                        || !Boolean.FALSE.equals(options.getReplayReasoningContent())) {
                    if (assistant.getMetadata().get("reasoningContent") instanceof String reasoning) {
                        total += tokens(reasoning);
                    }
                }
                if (assistant.getMetadata().get("openai.tool_calls.additional_properties") instanceof Map<?, ?> extra) {
                    total += tokens(extra.toString());
                }
                for (ToolCall call : assistant.getToolCalls()) {
                    total += tokens(call.id(), call.type(), call.name(), call.arguments());
                }
            } else if (message instanceof ToolResponseMessage tool) {
                for (ToolResponse response : tool.getResponses()) {
                    total += tokens(response.id(), response.name(), response.responseData());
                }
            }
        }
        for (ToolCallback callback : callbacks) {
            ToolDefinition tool = callback.getToolDefinition();
            total += tokens(tool.name(), tool.description(), tool.inputSchema());
        }
        return total;
    }

    private static long tokens(String... fields) {
        StringBuilder text = new StringBuilder();
        for (String field : fields) text.append(JSON.writeValueAsString(field)).append(',');
        return ESTIMATOR.estimate(text.toString()).estimatedTokens();
    }

    private static void propagateFatal(RuntimeException failure) {
        ModelFailures.restoreInterrupt(failure);
        ModelCallCancellation.checkpoint();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof InterruptedException) Thread.currentThread().interrupt();
            if (cause instanceof CancellationException cancelled) throw cancelled;
            if (cause instanceof ExplorationException fatal) throw fatal;
        }
        if (Thread.currentThread().isInterrupted()) throw failure;
    }

    private record Key(String tool, String value, int page) {}

    private static final class TimeLimit extends RuntimeException {}

    private static final class Run {
        private final ExplorationContext context;
        private final StudyChatBudget budget;
        private final Limits limits;
        private final LongSupplier nanoTime;
        private final long started;
        private final int startingExecutions;
        private final Set<Key> completed = new HashSet<>();
        private final Map<String, Integer> counts = new HashMap<>();
        private List<Message> history;
        private int chats;
        private int rounds;
        private int attempts;
        private final int responseLimit;
        private int responseRemaining;
        private int callsRemaining;
        private final Set<String> visible = new LinkedHashSet<>();
        private final Set<String> batchVisible = new LinkedHashSet<>();
        private final Set<String> excluded = new LinkedHashSet<>();
        private List<String> submitted = List.of();
        private boolean toolFailure;
        private RejectedRequest rejectedRequest;
        private final List<Round> modelRounds = new ArrayList<>();
        private final List<ToolArtifact> toolArtifacts = new ArrayList<>();
        private List<ToolCall> batch = List.of();
        private final List<String> initialIds;
        private final int initialQueryCount;

        private Run(
                ExplorationContext context,
                Limits limits,
                List<Message> history,
                LongSupplier nanoTime,
                StudyChatBudget budget,
                int initialQueryCount) {
            this.initialIds = evidenceIds(context);
            this.initialQueryCount = initialQueryCount;
            this.responseLimit = budget.toolResponseLimit();
            this.context = context;
            this.budget = budget;
            this.limits = limits;
            this.nanoTime = nanoTime;
            this.started = nanoTime.getAsLong();
            this.history = List.copyOf(history);
            this.startingExecutions = context.executedToolCount();
        }

        private int executed() {
            return context.executedToolCount() - startingExecutions;
        }

        private Result result(Stop stop, Throwable failure) {
            return new Result(
                    stop,
                    chats,
                    rounds,
                    attempts,
                    executed(),
                    (nanoTime.getAsLong() - started) / 1_000_000,
                    List.copyOf(history),
                    failure == null ? null : failure.getClass().getName(),
                    submitted,
                    toolFailure,
                    List.copyOf(modelRounds),
                    rejectedRequest);
        }

        private void finishBatch(StudyChatBudget budget, Stop stopped) {
            for (int i = toolArtifacts.size(); i < batch.size(); i++) {
                ToolCall call = batch.get(i);
                toolArtifacts.add(new ToolArtifact(
                        call,
                        new ToolExecution(
                                call == null ? null : call.id(),
                                call == null ? null : call.name(),
                                "NOT_EXECUTED",
                                0,
                                false,
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                null,
                                null,
                                null,
                                stopped == null ? Stop.FRAMEWORK_FAILURE.name() : stopped.name()),
                        null));
            }
            Round before = modelRounds.getLast();
            modelRounds.set(
                    modelRounds.size() - 1,
                    new Round(
                            before.chargeSequence(),
                            before.remainingBefore(),
                            before.remainingAfter(),
                            toolArtifacts.stream().map(ToolArtifact::execution).toList()));
            budget.explorationTools(chats, () -> List.copyOf(toolArtifacts));
            toolArtifacts.clear();
        }

        private void checkpoint() {
            budget.checkpoint();
            ModelCallCancellation.checkpoint();
            if (Thread.currentThread().isInterrupted()) throw new CancellationException("EXPLORATION_INTERRUPTED");
            if (remainingNanos() <= 0) throw new TimeLimit();
        }

        private long remainingNanos() {
            return limits.time().toNanos() - (nanoTime.getAsLong() - started);
        }

        private Stop validate(List<ToolCall> calls) {
            Map<String, Integer> batch = new HashMap<>();
            Set<String> ids = new HashSet<>();
            for (ToolCall call : calls) {
                if (call == null
                        || call.name() == null
                        || !TOOLS.contains(call.name())
                        || !"function".equals(call.type())
                        || call.id() == null
                        || call.id().isBlank()
                        || !ids.add(call.id())
                        || call.arguments() == null
                        || call.arguments().isBlank()) return Stop.INVALID_TOOL_CALL;
                try {
                    if (!JSON.readTree(call.arguments()).isObject()) return Stop.INVALID_TOOL_CALL;
                } catch (JacksonException invalid) {
                    return Stop.INVALID_TOOL_CALL;
                }
                batch.merge(call.name(), 1, Integer::sum);
            }
            if (calls.size() > limits.batch() || calls.size() > limits.total() - attempts) return Stop.MAX_TOOL_CALLS;
            for (Map.Entry<String, Integer> entry : batch.entrySet()) {
                if (entry.getValue() > limits.perTool(entry.getKey()) - counts.getOrDefault(entry.getKey(), 0)) {
                    return Stop.MAX_TOOL_CALLS;
                }
            }
            return null;
        }

        private ToolCallback wrap(ToolCallback delegate) {
            return new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() {
                    return delegate.getToolDefinition();
                }

                @Override
                public String call(String arguments) {
                    throw new IllegalStateException("EXPLORATION_CONTEXT_REQUIRED");
                }

                @Override
                public String call(String arguments, ToolContext toolContext) {
                    checkpoint();
                    String name = getToolDefinition().name();
                    ToolCall call = batch.get(toolArtifacts.size());
                    int executedBefore = executed();
                    int retrievalsBefore = context.dynamicRetrievals().size();
                    List<String> idsBefore = evidenceIds(context);
                    long toolStarted = nanoTime.getAsLong();
                    String raw = null;
                    String bounded = null;
                    String failureType = null;
                    attempts++;
                    try {
                        counts.merge(name, 1, Integer::sum);
                        Key key = key(name, JSON.readTree(arguments));
                        if (key == null) {
                            raw = "{\"status\":\"INVALID_ARGUMENT\"}";
                        } else if (completed.contains(key)) {
                            raw = "{\"status\":\"DUPLICATE_CALL\"}";
                        } else {
                            raw = delegate.call(arguments, toolContext);
                            String status = JSON.readTree(raw).path("status").asString();
                            if ("SUCCESS".equals(status) || "EMPTY_RESULT".equals(status)) completed.add(key);
                        }
                        checkpoint();
                        bounded = boundResponse(raw);
                        return bounded;
                    } catch (RuntimeException failure) {
                        failureType = failure.getClass().getSimpleName();
                        throw failure;
                    } finally {
                        JsonNode original = raw == null ? JSON.createObjectNode() : JSON.readTree(raw);
                        JsonNode returned = bounded == null ? JSON.createObjectNode() : JSON.readTree(bounded);
                        toolArtifacts.add(new ToolArtifact(
                                call,
                                new ToolExecution(
                                        call.id(),
                                        name,
                                        failureType == null
                                                ? original.path("status").asString()
                                                : "FAILED",
                                        (nanoTime.getAsLong() - toolStarted) / 1_000_000,
                                        executed() > executedBefore,
                                        itemIds(original),
                                        evidenceIds(context).stream()
                                                .filter(id -> !idsBefore.contains(id))
                                                .toList(),
                                        itemIds(returned),
                                        ids(returned.path("previouslyProvidedEvidenceIds")),
                                        ids(returned.path("budgetExcludedEvidenceIds")),
                                        context.dynamicRetrievals().size() > retrievalsBefore
                                                ? initialQueryCount + retrievalsBefore
                                                : null,
                                        original.path("page").isNumber()
                                                ? original.path("page").intValue()
                                                : null,
                                        LIST.equals(name)
                                                ? original.path("items").size()
                                                : null,
                                        failureType == null
                                                        && ("FAILED"
                                                                        .equals(original.path("status")
                                                                                .asString())
                                                                || "TIMEOUT"
                                                                        .equals(original.path("status")
                                                                                .asString()))
                                                ? original.path("status").asString()
                                                : failureType),
                                bounded));
                    }
                }
            };
        }

        private String boundResponse(String raw) {
            callsRemaining--;
            long limit = Math.min(responseLimit, responseRemaining - callsRemaining * MINIMUM_RESPONSE_TOKENS);
            ObjectNode response = (ObjectNode) JSON.readTree(raw);
            String status = response.path("status").asString();
            toolFailure |= "FAILED".equals(status) || "TIMEOUT".equals(status);
            if (response.get("items") instanceof ArrayNode original) {
                ArrayNode items = response.putArray("items");
                if (!original.isEmpty() && original.get(0).has("evidenceId")) {
                    boundEvidence(response, original, items, limit);
                } else {
                    // 文档列表按原顺序保留完整条目，记录本页是否因预算缩短。
                    for (JsonNode item : original) {
                        items.add(item);
                        response.put("omittedItems", original.size() - items.size());
                        if (size(response) > limit) {
                            items.remove(items.size() - 1);
                            break;
                        }
                    }
                    response.put("omittedItems", original.size() - items.size());
                }
            }
            String result = JSON.writeValueAsString(response);
            if (tokens(result) > limit) {
                // 无法完整表达结果时放弃本批，避免提交不完整的工具历史。
                throw new IllegalStateException("TOOL_RESPONSE_BUDGET_EXCEEDED");
            }
            responseRemaining -= (int) tokens(result);
            return result;
        }

        private void boundEvidence(ObjectNode response, ArrayNode original, ArrayNode items, long limit) {
            response.put("obtainedEvidenceCount", original.size());
            ArrayNode repeated = response.putArray("previouslyProvidedEvidenceIds");
            ArrayNode excluded = response.putArray("budgetExcludedEvidenceIds");
            List<JsonNode> candidates = new ArrayList<>();
            for (JsonNode item : original) {
                String id = item.path("evidenceId").asString();
                if (visible.contains(id) || batchVisible.contains(id)) {
                    repeated.add(id);
                } else {
                    excluded.add(id);
                    candidates.add(item);
                }
            }
            // 优先确保所有证据 ID 和状态可交付，再把预算分给完整正文。
            if (size(response) > limit) {
                response.remove("filename");
            }
            int excludedIndex = 0;
            for (JsonNode item : candidates) {
                String id = item.path("evidenceId").asString();
                excluded.remove(excludedIndex);
                items.add(item);
                if (size(response) <= limit) {
                    batchVisible.add(id);
                } else {
                    items.remove(items.size() - 1);
                    excluded.insert(excludedIndex++, id);
                }
            }
        }

        private static long size(ObjectNode node) {
            return tokens(JSON.writeValueAsString(node));
        }
    }

    static DynamicSummary summary(
            Result result, List<String> initialIds, List<String> allIds, List<String> injected, List<String> excluded) {
        return new DynamicSummary(
                result.reason(),
                result.chatCallCount(),
                result.toolRoundCount(),
                result.toolCallCount(),
                result.executedToolCount(),
                result.failureType(),
                injected,
                List.copyOf(excluded),
                result.visibleIds(),
                result.elapsedMillis(),
                initialIds,
                allIds.stream().filter(id -> !initialIds.contains(id)).toList(),
                result.rounds(),
                result.rejectedRequest());
    }

    private static List<String> evidenceIds(ExplorationContext context) {
        return context.collector().evidence().stream().map(Evidence::id).toList();
    }

    private static List<String> itemIds(JsonNode response) {
        List<String> ids = new ArrayList<>();
        response.path("items").forEach(item -> {
            if (item.has("evidenceId")) ids.add(item.path("evidenceId").asString());
        });
        return List.copyOf(ids);
    }

    private static List<String> ids(JsonNode array) {
        List<String> ids = new ArrayList<>();
        array.forEach(item -> ids.add(item.asString()));
        return List.copyOf(ids);
    }

    private static Key key(String name, JsonNode args) {
        if (SEARCH.equals(name)) {
            JsonNode query = args.path("query");
            if (!args.propertyNames().equals(Set.of("query")) || !query.isTextual()) return null;
            String text = query.asString();
            String normalized = StudyQuery.key(text);
            return normalized.isEmpty() || text.codePointCount(0, text.length()) > 200
                    ? null
                    : new Key(name, normalized, 0);
        }
        JsonNode page = args.path("page");
        if (!page.isNumber() || !page.canConvertToExactIntegral() || !page.canConvertToInt() || page.intValue() <= 0) {
            return null;
        }
        if (LIST.equals(name)) {
            JsonNode keyword = args.path("keyword");
            if (!Set.of("keyword", "page").containsAll(args.propertyNames())
                    || !(keyword.isMissingNode() || keyword.isNull() || keyword.isTextual())) return null;
            String normalized = keyword.isTextual() ? keyword.asString().strip().toLowerCase(Locale.ROOT) : "";
            return new Key(name, normalized, page.intValue());
        }
        JsonNode id = args.path("documentId");
        if (!args.propertyNames().equals(Set.of("documentId", "page"))
                || !id.isTextual()
                || !id.asString().matches("[1-9][0-9]{0,18}")) return null;
        try {
            return new Key(name, Long.toString(Long.parseLong(id.asString())), page.intValue());
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
