package com.lnjecit.knowledge.assistant.training.dto;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 只公开展示字段，ID 和长整型版本统一为字符串。 */
public final class TrainingViews {
    private TrainingViews() {}

    public record Page(List<Task> items, long total, int page, int pageSize) {}

    public record Task(
            String id,
            String topic,
            String trainingGoal,
            String initialKnowledgeLevel,
            String supplementalRequirements,
            String initialDifficulty,
            String targetMastery,
            String sourceMode,
            String knowledgeBaseId,
            String knowledgeBaseName,
            TrainingTaskStatus status,
            Integer activePlanVersion,
            String stateVersion,
            String outcomeVersion,
            OffsetDateTime updatedAt,
            String completionReason,
            String currentModule,
            String currentPoint,
            JsonNode statistics,
            boolean sourceAvailable,
            boolean deletable,
            boolean reusable) {}

    public record Receipt(
            String taskId,
            String stateVersion,
            String executionId,
            TrainingExecutionStatus executionStatus,
            String action,
            String currentStep,
            UUID clientRequestId) {}

    public record Execution(
            String id,
            String action,
            TrainingExecutionStatus status,
            String currentStep,
            String actualSourceMode,
            String errorCode,
            String turnId,
            String retryOfExecutionId,
            String runVersion,
            OffsetDateTime updatedAt,
            UUID clientRequestId,
            List<String> recoveryActions) {}

    public record PlanSummary(int version, String draftRevision, TrainingPlanStatus status, boolean active) {}

    public record Point(
            String id,
            UUID pointKey,
            String title,
            String objective,
            String recommendedDifficulty,
            boolean isKeyPoint,
            String trainingStatus,
            String masteryLevel) {}

    public record Module(
            String id,
            UUID moduleKey,
            String title,
            String description,
            String priority,
            String targetDepth,
            List<Point> points) {}

    public record PlanChange(String title, List<String> changes) {}

    public record Plan(
            int version,
            String draftRevision,
            TrainingPlanStatus status,
            String objective,
            String changeReason,
            List<Module> modules,
            List<TrainingPlanService.IdentityReview> identityReview,
            List<TrainingPlanService.IdentityOrigin> identityOrigins,
            boolean identityRequiresRebuild,
            List<PlanChange> changes) {}

    public record Source(String id, String knowledgeBaseId, String documentId, String indexVersionId, String chunkId) {}

    public record Question(
            String id,
            TrainingTurnStatus status,
            String question,
            String difficulty,
            String actualSourceMode,
            List<Source> sources,
            String disposition,
            String answer,
            String qualification) {}

    public record State(
            TrainingTaskStatus taskStatus,
            String stateVersion,
            String outcomeVersion,
            String latestHistorySequence,
            Execution activeExecution,
            Execution latestExecution,
            List<String> availableActions,
            Integer pendingPlanVersion,
            UUID completionCandidate,
            boolean dynamicEnabled,
            boolean generalAuthorized,
            boolean sourceAvailable,
            UUID currentPointKey,
            String currentTurnId,
            String assessmentDisposition,
            UUID rejectionRequestId) {}

    public record Workspace(Task task, State state, Plan activePlan, Question currentTurn) {}

    public record Event(
            String id,
            String sequence,
            String type,
            UUID pointKey,
            String turnId,
            String executionId,
            String content,
            String revisionId,
            boolean effective,
            JsonNode evaluation,
            String actualSourceMode,
            List<String> citationIds,
            boolean challengeable,
            String reviewReceiptId,
            String reviewStatus) {}

    public record History(List<Event> items, boolean hasMore, String nextCursor) {}

    public record Mastery(
            UUID pointKey,
            String trainingStatus,
            String level,
            String assessmentCount,
            String formalAssessments,
            JsonNode weaknesses,
            JsonNode strengths,
            List<Event> revisions) {}

    public record Evidence(Source source, String content, String headingPath, Integer sourceStart, Integer sourceEnd) {}

    public record Report(
            String taskId,
            int planVersion,
            String sourceOutcomeVersion,
            String generatedAt,
            String quality,
            boolean stale,
            String degradationReason,
            JsonNode statistics,
            JsonNode content,
            List<String> maintenance,
            List<Event> records,
            List<String> actualSources) {}

    public record Export(String filename, String mediaType, String content) {}

    public record Trace(
            Execution execution,
            List<JsonNode> calls,
            JsonNode decision,
            List<String> citations,
            String elapsedMillis,
            String promptVersion,
            String model) {}
}
