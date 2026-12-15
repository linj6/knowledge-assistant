package com.lnjecit.knowledge.assistant.memory.dto;

public record MemoryBackfillResponse(
        int attemptedCount,
        int readyCount,
        int failedCount,
        int skippedCount,
        int unconfirmedCount,
        Integer remainingPendingCount) {}
