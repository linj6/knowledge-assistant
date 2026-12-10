package com.lnjecit.knowledge.assistant.study.dto;

import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Instant;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public record StudyTaskResponse(
        Long id,
        Long knowledgeBaseId,
        String knowledgeBaseName,
        String topic,
        String learningGoal,
        StudyExplorationMode explorationMode,
        StudySourceMode sourceMode,
        StudyTaskStatus status,
        Stage currentStage,
        JsonNode progress,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant startedAt,
        Instant completedAt,
        Instant cancelRequestedAt,
        Instant updatedAt) {
    public static StudyTaskResponse from(StudyTask task, JsonMapper json) {
        return new StudyTaskResponse(
                task.getId(),
                task.getKnowledgeBaseId(),
                task.getKnowledgeBaseName(),
                task.getTopic(),
                task.getLearningGoal(),
                task.getExplorationMode(),
                task.getSourceMode(),
                task.getStatus(),
                task.getCurrentStage(),
                json.readTree(task.getProgress()),
                task.getErrorCode(),
                task.getErrorMessage(),
                task.getCreatedAt(),
                task.getStartedAt(),
                task.getCompletedAt(),
                task.getCancelRequestedAt(),
                task.getUpdatedAt());
    }

    public record Page(List<StudyTaskResponse> items, int page, int pageSize, long total) {}
}
