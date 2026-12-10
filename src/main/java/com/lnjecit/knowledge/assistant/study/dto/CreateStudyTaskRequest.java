package com.lnjecit.knowledge.assistant.study.dto;

import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.JsonNode;

public record CreateStudyTaskRequest(
        @Positive Long knowledgeBaseId,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode,
        StudySourceMode sourceMode,
        JsonNode webEgressConfirmed) {
    public boolean confirmsWebEgress() {
        return webEgressConfirmed != null && webEgressConfirmed.isBoolean() && webEgressConfirmed.booleanValue();
    }
}
