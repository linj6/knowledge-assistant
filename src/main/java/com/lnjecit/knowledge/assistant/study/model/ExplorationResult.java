package com.lnjecit.knowledge.assistant.study.model;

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
            List<String> initialInjectedIds,
            List<String> initialExcludedIds,
            List<String> visibleIds,
            long elapsedMillis,
            List<String> initialEvidenceIds,
            List<String> addedEvidenceIds,
            List<Round> rounds) {}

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
