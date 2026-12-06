package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.RejectedRequest;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Round;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import java.util.List;

public record ExplorationResult(
        List<Evidence> evidence,
        List<QueryRetrievalResult> queries,
        String snapshotHash,
        long elapsedMillis,
        Status status,
        DynamicSummary dynamic) {
    public ExplorationResult(
            List<Evidence> evidence,
            List<QueryRetrievalResult> queries,
            String snapshotHash,
            long elapsedMillis,
            Status status) {
        this(evidence, queries, snapshotHash, elapsedMillis, status, null);
    }

    public record DynamicSummary(
            Stop stop,
            int chatCalls,
            int toolRounds,
            int toolCalls,
            int executedTools,
            String failureType,
            // 沿用历史字段名，记录首轮候选正文；visibleIds 记录最近一次实际提交的正文。
            List<String> initialInjectedIds,
            List<String> initialExcludedIds,
            List<String> visibleIds,
            long elapsedMillis,
            List<String> initialEvidenceIds,
            List<String> addedEvidenceIds,
            List<Round> rounds,
            RejectedRequest rejectedRequest) {}

    public ExplorationResult {
        evidence = List.copyOf(evidence);
        queries = List.copyOf(queries);
    }

    public enum Status {
        SUCCESS,
        PARTIAL,
        EMPTY_RESULT,
        FAILED
    }
}
