package com.lnjecit.knowledge.assistant.study.model;

public record Evidence(
        String id,
        Source source,
        Long knowledgeBaseId,
        Long documentId,
        Long indexVersionId,
        Long chunkId,
        String headingPath,
        int sourceStart,
        int sourceEnd,
        String content) {
    public enum Source {
        LOCAL_KNOWLEDGE
    }
}
