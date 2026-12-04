package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;

public record StudyModelCall(
        String modelName,
        String promptVersion,
        TokenUsage usage,
        String finishReason,
        long elapsedMillis,
        long estimatedInputTokens,
        int maxOutputTokens) {}
