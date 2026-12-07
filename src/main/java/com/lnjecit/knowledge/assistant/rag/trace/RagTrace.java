package com.lnjecit.knowledge.assistant.rag.trace;

import com.lnjecit.knowledge.assistant.rag.generation.RawGenerationResult.Usage;
import com.lnjecit.knowledge.assistant.rag.model.RagError;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单次执行的内部快照，可包含用户数据。 */
public record RagTrace(
        int schemaVersion,
        Mode mode,
        Map<Phase, Stage> stages,
        Set<Phase> captureFailures,
        Query query,
        Retrieval retrieval,
        Context context,
        List<ModelCall> modelCalls,
        Overall overall,
        Map<RetrievalDiagnostics.Phase, List<CandidateText>> candidateTexts,
        Configuration configuration,
        Fallback fallback) {
    /** 补偿调用从 modelCalls 中的零基索引开始，首轮阶段和上下文保留在根节点。 */
    public record Fallback(
            List<Long> proposedChunkIds,
            Context context,
            Map<Phase, Stage> stages,
            int modelCallStartIndex,
            Outcome first,
            Outcome second,
            String reason,
            Integer deliveredRound,
            Long elapsedMillis,
            List<FallbackCandidate> candidates,
            Usage extraUsage) {
        public Fallback cancelled() {
            return new Fallback(
                    proposedChunkIds,
                    context,
                    stages,
                    modelCallStartIndex,
                    first,
                    second,
                    "CANCELLED",
                    null,
                    elapsedMillis,
                    candidates,
                    extraUsage);
        }
    }

    static Usage extraUsage(List<ModelCall> calls) {
        if (calls.isEmpty() || calls.stream().anyMatch(call -> call.usage() == null)) return null;
        List<Usage> usages = calls.stream().map(ModelCall::usage).toList();
        return new Usage(
                sum(usages, Usage::inputTokens), sum(usages, Usage::outputTokens), sum(usages, Usage::totalTokens));
    }

    private static Integer sum(List<Usage> usages, java.util.function.Function<Usage, Integer> field) {
        List<Integer> values = usages.stream().map(field).toList();
        return values.stream().anyMatch(java.util.Objects::isNull)
                ? null
                : values.stream().mapToInt(Integer::intValue).sum();
    }

    public record FallbackCandidate(long chunkId, Integer vectorRank, Integer bm25Rank) {}

    public record Outcome(RagStatus status, RagError error, Usage usage) {}

    public enum ConfigurationSource {
        SYSTEM_DEFAULT,
        USER_OVERRIDE
    }

    public record Configuration(
            RetrievalStrategy strategy,
            ConfigurationSource strategySource,
            boolean queryRewriteEnabled,
            ConfigurationSource queryRewriteSource) {}

    public enum Mode {
        BASIC,
        DETAILED
    }

    public enum Phase {
        QUERY,
        RETRIEVAL,
        CONTEXT,
        GENERATION,
        VALIDATION,
        OVERALL
    }

    public enum State {
        NOT_EXECUTED,
        COMPLETED,
        FAILED,
        CANCELLED
    }

    public record Stage(State state, long elapsedMillis) {}

    public record Query(
            String original, String effective, QueryRewriter.Status rewriteStatus, RewriteSkipReason skipReason) {
        public Query(String original, String effective, QueryRewriter.Status rewriteStatus) {
            this(original, effective, rewriteStatus, null);
        }
    }

    public enum RewriteSkipReason {
        DISABLED,
        EMPTY_HISTORY
    }

    public record Retrieval(
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            RetrievalDiagnostics diagnostics,
            List<Long> finalChunkIds) {}

    public record Evidence(String evidenceId, long chunkId, long documentId, long indexVersionId) {}

    public record Context(
            List<Evidence> evidence,
            long estimatedTokens,
            int tokenBudget,
            int characterBudget,
            int excludedByBudget) {}

    public record ModelCall(
            Phase phase,
            String model,
            String promptVersion,
            long estimatedInputTokens,
            int requestBudget,
            int outputReserve,
            int availableHistory,
            int injectedHistory,
            int availableMemory,
            List<String> injectedMemoryIds,
            Usage usage,
            String finishReason,
            long elapsedMillis,
            State state,
            List<ModelMessage> messages,
            List<Text> responses) {}

    public record ModelMessage(String role, Text content) {}

    public record Text(String value, boolean truncated) {}

    public record CandidateText(long chunkId, Text content) {}

    public record Overall(RagStatus status, RagError error, String failureType, int citationCount) {}

    @Override
    public String toString() {
        return "RagTrace[schemaVersion=" + schemaVersion + ", mode=" + mode + "]";
    }
}
