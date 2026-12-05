package com.lnjecit.knowledge.assistant.study.dto;

import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record CreateStudyTaskRequest(
        @NotNull @Positive Long knowledgeBaseId,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode) {}
