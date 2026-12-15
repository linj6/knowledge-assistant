package com.lnjecit.knowledge.assistant.memory.dto;

/** 同一次向量查询中具备语义资格的条目及其阈值判定。 */
public record SemanticMemoryCandidate(long id, boolean matched) {}
