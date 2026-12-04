package com.lnjecit.knowledge.assistant.study.model;

public record StudyRequest(long ownerUserId, Long knowledgeBaseId, String topic, String learningGoal) {}
