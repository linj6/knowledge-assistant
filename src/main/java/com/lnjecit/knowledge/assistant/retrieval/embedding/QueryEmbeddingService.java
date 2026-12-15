package com.lnjecit.knowledge.assistant.retrieval.embedding;

import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
        name = {"assistant.model.enabled", "assistant.model.online-authorized"},
        havingValue = "true")
public class QueryEmbeddingService {
    private final SharedEmbeddingService embedding;

    public QueryEmbeddingService(SharedEmbeddingService embedding) {
        this.embedding = embedding;
    }

    public QueryVector embed(String query) {
        if (query == null || query.isBlank()) throw new IllegalArgumentException("RETRIEVAL_QUERY_REQUIRED");
        return new QueryVector(embedding.embed(query));
    }
}
