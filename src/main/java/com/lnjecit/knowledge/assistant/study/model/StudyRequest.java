package com.lnjecit.knowledge.assistant.study.model;

public record StudyRequest(
        long ownerUserId,
        Long knowledgeBaseId,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode,
        StudySourceMode sourceMode) {
    private static final int MAX_TOPIC_LENGTH = 200;
    private static final int MAX_GOAL_LENGTH = 1000;

    public static void validate(StudyRequest request) {
        if (request == null
                || request.ownerUserId() <= 0
                || !request.sourceMode().allows(request.explorationMode(), request.knowledgeBaseId()))
            throw new IllegalArgumentException("INVALID_STUDY_SCOPE");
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
        if (sourceMode == null) sourceMode = StudySourceMode.LOCAL;
        if (explorationMode == null) {
            explorationMode =
                    sourceMode == StudySourceMode.LOCAL ? StudyExplorationMode.FIXED : StudyExplorationMode.DYNAMIC;
        }
    }

    public StudyRequest(
            long ownerUserId,
            Long knowledgeBaseId,
            String topic,
            String learningGoal,
            StudyExplorationMode explorationMode) {
        this(ownerUserId, knowledgeBaseId, topic, learningGoal, explorationMode, StudySourceMode.LOCAL);
    }

    public StudyRequest(long ownerUserId, Long knowledgeBaseId, String topic, String learningGoal) {
        this(ownerUserId, knowledgeBaseId, topic, learningGoal, StudyExplorationMode.FIXED);
    }
}
