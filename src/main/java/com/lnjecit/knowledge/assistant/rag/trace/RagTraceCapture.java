package com.lnjecit.knowledge.assistant.rag.trace;

import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.generation.RawGenerationResult;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/** 由一次 RAG 执行持有，随流程显式传递。 */
public final class RagTraceCapture {
    private static final int MAX_DETAIL_CHARS = 256 * 1024;
    private final RagTrace.Mode mode;
    private final Map<RagTrace.Phase, RagTrace.Stage> stages = new EnumMap<>(RagTrace.Phase.class);
    private final Set<RagTrace.Phase> failures = EnumSet.noneOf(RagTrace.Phase.class);
    private final List<RagTrace.ModelCall> calls = new ArrayList<>();
    private final Map<RetrievalDiagnostics.Phase, List<RagTrace.CandidateText>> candidates =
            new EnumMap<>(RetrievalDiagnostics.Phase.class);
    private int remainingModelChars = MAX_DETAIL_CHARS;
    private int remainingCandidateChars = MAX_DETAIL_CHARS;
    private RagTrace.Query query;
    private RagTrace.Retrieval retrieval;
    private RagTrace.Context context;
    private final Map<RagTrace.Phase, RagTrace.Stage> fallbackStages = new EnumMap<>(RagTrace.Phase.class);
    private RagTrace.Context fallbackContext;
    private List<Long> proposedChunkIds = List.of();
    private int fallbackCallStart;
    private RagTrace.Outcome firstOutcome;
    private RagTrace.Outcome secondOutcome;

    private String fallbackReason;
    private long fallbackStarted;
    private Long fallbackElapsed;
    private List<RagTrace.FallbackCandidate> fallbackCandidates = List.of();

    public void fallbackReason(String reason) {
        fallbackReason = reason;
        if (!"FIRST_ROUND_INSUFFICIENT_EVIDENCE".equals(reason)) {
            fallbackElapsed = (System.nanoTime() - fallbackStarted) / 1_000_000;
        }
    }

    public void fallbackCandidates(List<RankedChunk> chunks) {
        proposedChunkIds = chunks.stream().map(chunk -> chunk.chunkId()).toList();
        fallbackCandidates = chunks.stream()
                .map(chunk -> new RagTrace.FallbackCandidate(chunk.chunkId(), chunk.vectorRank(), chunk.bm25Rank()))
                .toList();
    }

    public void startFallback(RagAnswer first) {
        firstOutcome = outcome(first);
        fallbackStarted = System.nanoTime();
        fallbackCallStart = calls.size();
    }

    public void fallbackNotReached(RagAnswer answer) {
        if (firstOutcome != null) return;
        startFallback(answer);
        fallbackReason("FIRST_GENERATION_NOT_EXECUTED");
    }

    public void fallbackOutcome(RagAnswer answer) {
        secondOutcome = outcome(answer);
        fallbackElapsed = (System.nanoTime() - fallbackStarted) / 1_000_000;
    }

    private static RagTrace.Outcome outcome(RagAnswer answer) {
        return new RagTrace.Outcome(
                answer.status(), answer.error(), answer.diagnostics().usage());
    }

    public RagTraceCapture(RagTrace.Mode mode) {
        this.mode = mode;
    }

    public boolean detailed() {
        return mode == RagTrace.Mode.DETAILED;
    }

    public void record(RagTrace.Phase phase, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | StackOverflowError failure) {
            // 采集故障只留下阶段标识，异常原文可能包含模型输入。
            failures.add(phase);
        }
    }

    public <T> T measure(RagTrace.Phase phase, Supplier<T> action) {
        long started = System.nanoTime();
        RuntimeException error = null;
        try {
            return action.get();
        } catch (RuntimeException failure) {
            error = failure;
            throw failure;
        } finally {
            finish(phase, started, state(error));
        }
    }

    public void finish(RagTrace.Phase phase, long started, RagTrace.State state) {
        record(phase, () -> {
            Map<RagTrace.Phase, RagTrace.Stage> target =
                    firstOutcome != null && phase != RagTrace.Phase.OVERALL ? fallbackStages : stages;
            RagTrace.Stage previous = target.get(phase);
            long elapsed = elapsed(started) + (previous == null ? 0 : previous.elapsedMillis());
            target.put(phase, new RagTrace.Stage(state, elapsed));
        });
    }

    public void failed(RagTrace.Phase phase) {
        record(
                phase,
                () -> stages.computeIfPresent(
                        phase, (key, stage) -> new RagTrace.Stage(RagTrace.State.FAILED, stage.elapsedMillis())));
    }

    public void query(RagTrace.Query value) {
        record(
                RagTrace.Phase.QUERY,
                () -> query = new RagTrace.Query(
                        FailureLog.redact(value.original()),
                        value.effective() == null ? null : FailureLog.redact(value.effective()),
                        value.rewriteStatus(),
                        value.skipReason()));
    }

    public void retrieval(RagTrace.Retrieval value) {
        retrieval = value;
    }

    public void retrieval(RetrievalResult result) {
        record(RagTrace.Phase.RETRIEVAL, () -> {
            RetrievalDiagnostics diagnostics = result.diagnostics();
            retrieval = new RagTrace.Retrieval(
                    diagnostics.requestedStrategy(),
                    diagnostics.parameters(),
                    diagnostics,
                    result.chunks().stream().map(RankedChunk::chunkId).toList());
        });
    }

    public void candidates(RetrievalDiagnostics.Phase phase, List<RankedChunk> chunks) {
        record(
                RagTrace.Phase.RETRIEVAL,
                () -> candidates.put(
                        phase,
                        chunks.stream()
                                .map(chunk -> new RagTrace.CandidateText(chunk.chunkId(), text(chunk.content(), false)))
                                .toList()));
    }

    public void context(AssembledContext assembled) {
        record(RagTrace.Phase.CONTEXT, () -> {
            RagTrace.Context value = new RagTrace.Context(
                    assembled.selectedEvidence().stream()
                            .map(item -> new RagTrace.Evidence(
                                    item.evidenceId(), item.chunkId(), item.documentId(), item.indexVersionId()))
                            .toList(),
                    assembled.usage().estimatedTokens(),
                    assembled.estimatedTokenBudget(),
                    assembled.maxCharacters(),
                    assembled.excludedByBudget());
            if (firstOutcome == null) context = value;
            else fallbackContext = value;
        });
    }

    public ChatResponse modelCall(
            RagTrace.Phase phase,
            String model,
            String version,
            Prompt prompt,
            TokenEstimator estimator,
            int budget,
            int outputReserve,
            int availableHistory,
            int injectedHistory,
            int availableMemory,
            List<String> memoryIds,
            Supplier<ChatResponse> call) {
        long started = System.nanoTime();
        ChatResponse response = null;
        RuntimeException error = null;
        try {
            return response = call.get();
        } catch (RuntimeException failure) {
            error = failure;
            throw failure;
        } finally {
            ChatResponse received = response;
            RagTrace.State status = state(error);
            long elapsedMillis = elapsed(started);
            record(phase, () -> {
                Generation generation = received == null ? null : received.getResult();
                Usage usage = received == null || received.getMetadata() == null
                        ? null
                        : received.getMetadata().getUsage();
                String responseModel = received == null || received.getMetadata() == null
                        ? null
                        : received.getMetadata().getModel();
                // 只采集消息角色及文本，避免将客户端选项、请求头或响应元数据写入 Trace。
                long estimatedTokens = estimator
                        .estimate(prompt.getInstructions().stream()
                                .map(message -> message.getText())
                                .reduce("", String::concat))
                        .estimatedTokens();
                List<RagTrace.ModelMessage> messages = detailed()
                        ? prompt.getInstructions().stream()
                                .map(message -> new RagTrace.ModelMessage(
                                        message.getMessageType().name(), text(message.getText(), true)))
                                .toList()
                        : List.of();
                List<RagTrace.Text> responses = detailed() && received != null
                        ? received.getResults().stream()
                                .filter(item -> item.getOutput() != null
                                        && item.getOutput().getText() != null)
                                .map(item -> text(item.getOutput().getText(), true))
                                .toList()
                        : List.of();
                calls.add(new RagTrace.ModelCall(
                        phase,
                        FailureLog.redact(responseModel == null ? model : responseModel),
                        version,
                        estimatedTokens,
                        budget,
                        outputReserve,
                        availableHistory,
                        injectedHistory,
                        availableMemory,
                        memoryIds,
                        usage == null || usage instanceof EmptyUsage
                                ? null
                                : new RawGenerationResult.Usage(
                                        usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens()),
                        generation == null || generation.getMetadata() == null
                                ? null
                                : generation.getMetadata().getFinishReason(),
                        elapsedMillis,
                        status,
                        messages,
                        responses));
            });
        }
    }

    private RagTrace.Text text(String content, boolean model) {
        String value = FailureLog.redact(content);
        int end = Math.min(value.length(), model ? remainingModelChars : remainingCandidateChars);
        if (end > 0 && end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        if (model) remainingModelChars -= end;
        else remainingCandidateChars -= end;
        return new RagTrace.Text(value.substring(0, end), end < value.length());
    }

    public RagTrace snapshot(RagAnswer answer, RuntimeException error, long started) {
        finish(
                RagTrace.Phase.OVERALL,
                started,
                answer != null && answer.error() != null ? RagTrace.State.FAILED : state(error));
        for (RagTrace.Phase phase : RagTrace.Phase.values()) {
            stages.putIfAbsent(phase, new RagTrace.Stage(RagTrace.State.NOT_EXECUTED, 0));
        }
        RagTrace.Overall overall = new RagTrace.Overall(
                answer == null ? null : answer.status(),
                answer == null ? null : answer.error(),
                error == null ? null : error.getClass().getSimpleName(),
                answer == null ? 0 : answer.citations().size());
        RagTrace.Fallback fallback = firstOutcome == null
                ? null
                : new RagTrace.Fallback(
                        proposedChunkIds,
                        fallbackContext,
                        Map.copyOf(fallbackStages),
                        fallbackCallStart,
                        firstOutcome,
                        secondOutcome,
                        error == null ? fallbackReason : state(error).name(),
                        answer == null
                                ? null
                                : secondOutcome != null && secondOutcome.status() == RagStatus.ANSWERED ? 2 : 1,
                        fallbackElapsed == null ? (System.nanoTime() - fallbackStarted) / 1_000_000 : fallbackElapsed,
                        fallbackCandidates,
                        RagTrace.extraUsage(calls.subList(fallbackCallStart, calls.size())));
        return new RagTrace(
                fallback == null ? 1 : 2,
                mode,
                Map.copyOf(stages),
                Set.copyOf(failures),
                query,
                retrieval,
                context,
                List.copyOf(calls),
                overall,
                Map.copyOf(candidates),
                configuration,
                fallback);
    }

    private RagTrace.Configuration configuration;

    public void configuration(RagTrace.Configuration value) {
        this.configuration = value;
    }

    private static RagTrace.State state(RuntimeException error) {
        if (error instanceof CancellationException) return RagTrace.State.CANCELLED;
        return error == null ? RagTrace.State.COMPLETED : RagTrace.State.FAILED;
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
