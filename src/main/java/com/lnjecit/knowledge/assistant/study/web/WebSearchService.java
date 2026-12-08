package com.lnjecit.knowledge.assistant.study.web;

import java.util.List;

public interface WebSearchService {
    default SearchResult search(String query) {
        return search(query, 5);
    }

    SearchResult search(String query, int count);

    record SearchResult(List<Candidate> candidates, String requestId) {
        public SearchResult {
            candidates = List.copyOf(candidates);
        }
    }

    record Candidate(String title, String url, String snippet) {}
}
