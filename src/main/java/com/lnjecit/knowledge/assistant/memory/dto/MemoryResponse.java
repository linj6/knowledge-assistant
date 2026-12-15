package com.lnjecit.knowledge.assistant.memory.dto;

import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryEmbeddingStatus;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import java.time.Instant;

public record MemoryResponse(
        Long id,
        MemoryType type,
        String content,
        String keywords,
        String sourceType,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt,
        String embeddingStatus,
        boolean embeddingStatusConfirmed,
        String operationWarning) {

    public static MemoryResponse from(UserMemory memory) {
        MemoryEmbeddingStatus state = memory.getEmbeddingStatus();
        // 数据库约束保证 READY 的向量合法，产品状态还需要核对模型兼容性。
        String productState = state == null ? null : state.name();
        if (state == MemoryEmbeddingStatus.READY
                && !SharedEmbeddingService.MODEL_ID.equals(memory.getEmbeddingModel())) {
            productState = "UNAVAILABLE";
        }
        return new MemoryResponse(
                memory.getId(),
                memory.getType(),
                memory.getContent(),
                memory.getKeywords(),
                memory.getSourceType(),
                memory.getEnabled(),
                memory.getCreatedAt(),
                memory.getUpdatedAt(),
                productState,
                state != null,
                state == null ? "MEMORY_EMBEDDING_STATUS_UNCONFIRMED" : null);
    }
}
