package com.lnjecit.knowledge.assistant.study.model;

public record StudyRequest(
        long ownerUserId,
        Long knowledgeBaseId,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode) {
    private static final int MAX_TOPIC_LENGTH = 200;
    private static final int MAX_GOAL_LENGTH = 1000;

    public static void validate(StudyRequest request) {
        if (request == null
                || request.ownerUserId() <= 0
                || request.knowledgeBaseId() == null
                || request.knowledgeBaseId() <= 0) throw new IllegalArgumentException("INVALID_STUDY_SCOPE");
        String topic = request.topic();
        if (topic == null || topic.matches("(?U)\\s*") || topic.codePointCount(0, topic.length()) > MAX_TOPIC_LENGTH) {
            throw new IllegalArgumentException("INVALID_STUDY_TOPIC");
        }
        String goal = request.learningGoal();
        if (goal != null && (goal.matches("(?U)\\s*") || goal.codePointCount(0, goal.length()) > MAX_GOAL_LENGTH)) {
            throw new IllegalArgumentException("INVALID_STUDY_LEARNING_GOAL");
        }
    }

    public StudyRequest {
        if (explorationMode == null) explorationMode = StudyExplorationMode.FIXED;
    }

    public StudyRequest(long ownerUserId, Long knowledgeBaseId, String topic, String learningGoal) {
        this(ownerUserId, knowledgeBaseId, topic, learningGoal, StudyExplorationMode.FIXED);
    }
}
