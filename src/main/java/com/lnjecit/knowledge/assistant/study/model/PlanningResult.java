package com.lnjecit.knowledge.assistant.study.model;

public record PlanningResult(
        StudyPlan plan,
        String modelName,
        String promptVersion,
        TokenUsage usage,
        String finishReason,
        long elapsedMillis) {
    public record TokenUsage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {}
}
