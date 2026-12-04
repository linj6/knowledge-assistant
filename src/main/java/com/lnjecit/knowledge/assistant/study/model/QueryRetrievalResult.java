package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import java.util.List;

public record QueryRetrievalResult(
        String query,
        List<Integer> subtopicIndexes,
        List<Hit> hits,
        RetrievalDiagnostics diagnostics,
        long elapsedMillis) {
    public QueryRetrievalResult {
        subtopicIndexes = List.copyOf(subtopicIndexes);
        hits = List.copyOf(hits);
    }

    public record Hit(String evidenceId, int finalRank) {}
}
