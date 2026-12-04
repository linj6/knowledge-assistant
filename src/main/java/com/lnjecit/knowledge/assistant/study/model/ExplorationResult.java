package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record ExplorationResult(
        List<Evidence> evidence,
        List<QueryRetrievalResult> queries,
        String snapshotHash,
        long elapsedMillis,
        Status status) {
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
