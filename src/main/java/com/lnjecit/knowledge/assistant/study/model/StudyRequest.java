package com.lnjecit.knowledge.assistant.study.model;

public record StudyRequest(
        long ownerUserId,
        Long knowledgeBaseId,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode) {
    public StudyRequest {
        if (explorationMode == null) explorationMode = StudyExplorationMode.FIXED;
    }

    public StudyRequest(long ownerUserId, Long knowledgeBaseId, String topic, String learningGoal) {
        this(ownerUserId, knowledgeBaseId, topic, learningGoal, StudyExplorationMode.FIXED);
    }
}
