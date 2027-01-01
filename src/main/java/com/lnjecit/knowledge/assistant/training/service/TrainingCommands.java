package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.dto.TrainingViews;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingCommands {
    private final TrainingAdmission admission;
    private final TrainingQueryService queries;
    private final TrainingPlanRepository plans;
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingRetry retry;
    private final TrainingAssessmentDisposition dispositions;
    private final TrainingAllowanceAdmission allowances;
    private final Optional<TrainingInteraction> interactions;
    private final Optional<TrainingChallengeReview> reviews;
    private final TrainingReportCheckpoint reporting;

    public TrainingCommands(
            TrainingAdmission admission,
            TrainingQueryService queries,
            TrainingPlanRepository plans,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingRetry retry,
            TrainingAssessmentDisposition dispositions,
            TrainingAllowanceAdmission allowances,
            Optional<TrainingInteraction> interactions,
            Optional<TrainingChallengeReview> reviews,
            TrainingReportCheckpoint reporting) {
        this.admission = admission;
        this.queries = queries;
        this.plans = plans;
        this.tasks = tasks;
        this.executions = executions;
        this.retry = retry;
        this.dispositions = dispositions;
        this.allowances = allowances;
        this.interactions = interactions;
        this.reviews = reviews;
        this.reporting = reporting;
    }

    public static TrainingViews.Receipt receipt(TrainingExecution row) {
        return new TrainingViews.Receipt(
                row.taskId().toString(),
                row.expectedStateVersion().toString(),
                row.id().toString(),
                row.status(),
                row.action(),
                row.currentStep(),
                row.requestId());
    }

    public record Interaction(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull String interactionType,
            @Positive Long turnId,
            @Positive Integer planVersion,
            UUID targetPointKey,
            String revisionId,
            @Size(max = 8000) String content,
            @Positive Long receiptId,
            @Positive Long executionId,
            Boolean userConfirmed,
            TrainingBudget.Resource resource,
            @Positive Long delta,
            String actualSourceMode) {}

    public TrainingExecution interact(long owner, long taskId, Interaction input) {
        validate(input);
        UUID key = input.clientRequestId();
        long version = input.expectedStateVersion();
        String type = input.interactionType();
        if ("ANSWER".equals(type) || "FREE_TEXT".equals(type)) {
            if (input.content() == null
                    || input.content().isBlank()
                    || input.targetPointKey() != null
                    || ("ANSWER".equals(type) && input.turnId() == null)
                    || (input.actualSourceMode() != null
                            && (!"ANSWER".equals(type) || !"GENERAL".equals(input.actualSourceMode()))))
                throw invalid();
            if (executions.findRequest(owner, taskId, key) == null) {
                TrainingViews.State state = queries.state(owner, taskId);
                if (state.stateVersion().equals(Long.toString(version))
                        && (!state.availableActions().contains(type)
                                || ("ANSWER".equals(type)
                                        && state.generalAuthorized() != "GENERAL".equals(input.actualSourceMode()))))
                    throw TrainingPlanService.ineligible();
            }
            // 正式受理自行管理事务。重放必须先于当前版本和题目资格校验。
            return admission
                    .accept(
                            owner,
                            key,
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.valueOf(type),
                                    taskId,
                                    input.turnId(),
                                    version,
                                    input.content(),
                                    null,
                                    "GENERAL".equals(input.actualSourceMode()),
                                    null,
                                    null))
                    .execution();
        }
        return switch (type) {
            case "REVIEW_CHALLENGE" -> reviews.orElseThrow(TrainingPlanService::ineligible)
                    .admit(
                            owner,
                            taskId,
                            key,
                            new TrainingChallengeReview.Request(required(input.receiptId()), version));
            case "ABANDON_ASSESSMENT" -> dispositions.abandonAssessment(
                    owner,
                    taskId,
                    key,
                    new TrainingAssessmentDisposition.Request(
                            required(input.executionId()),
                            required(input.turnId()),
                            version,
                            Boolean.TRUE.equals(input.userConfirmed())));
            case "ABANDON_CONTINUATION" -> retry.abandonContinuation(
                    owner, taskId, key, new TrainingRetry.Request(required(input.executionId()), version));
            case "ADD_ALLOWANCE" -> allowances.add(
                    owner,
                    taskId,
                    key,
                    new TrainingAllowanceAdmission.Request(
                            version, input.targetPointKey(), input.resource(), required(input.delta())));
            default -> movement(owner, taskId, input);
        };
    }

    private TrainingExecution movement(long owner, long id, Interaction input) {
        TrainingInteraction.Action action;
        try {
            action = TrainingInteraction.Action.valueOf(input.interactionType());
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
        TrainingTask task = tasks.findTask(owner, id).orElseThrow();
        Long pointId = null;
        if (input.targetPointKey() != null) {
            if (input.planVersion() == null) throw invalid();
            // 以原请求指定的快照解析稳定身份，避免换版后的重放指向另一个物理点。
            pointId = plans.aggregate(owner, id, input.planVersion()).orElseThrow().points().stream()
                    .filter(point -> point.pointKey().equals(input.targetPointKey()))
                    .map(TrainingKnowledgePoint::id)
                    .findFirst()
                    .orElseThrow();
        }
        if (Set.of(
                                TrainingInteraction.Action.AUTHORIZE_GENERAL,
                                TrainingInteraction.Action.REVOKE_GENERAL,
                                TrainingInteraction.Action.NAVIGATE)
                        .contains(action)
                && pointId == null) throw invalid();
        if (action == TrainingInteraction.Action.CHALLENGE
                && (input.turnId() == null
                        || input.revisionId() == null
                        || input.content() == null
                        || input.content().isBlank())) throw invalid();
        if (action == TrainingInteraction.Action.REANSWER && input.turnId() == null) throw invalid();
        if (action == TrainingInteraction.Action.AUTHORIZE_GENERAL && !Boolean.TRUE.equals(input.userConfirmed()))
            throw invalid();
        if (action == TrainingInteraction.Action.AUTHORIZE_GENERAL
                && executions.findRequest(owner, id, input.clientRequestId()) == null) {
            TrainingViews.State state = queries.state(owner, id);
            if (!Objects.equals(task.currentPointId(), pointId)
                    || !state.availableActions().contains("AUTHORIZE_GENERAL")) throw TrainingPlanService.ineligible();
        }
        return interactions
                .orElseThrow(TrainingPlanService::ineligible)
                .accept(
                        owner,
                        input.clientRequestId(),
                        new TrainingInteraction.Command(
                                id,
                                input.expectedStateVersion(),
                                action,
                                pointId,
                                input.turnId(),
                                input.revisionId(),
                                input.content()));
    }

    private static long required(Long value) {
        if (value == null) throw invalid();
        return value;
    }

    // 只接受操作对应的字段，避免多余参数在规范化时被丢弃而误判成相同请求。
    private static void validate(Interaction input) {
        String type = input.interactionType();
        if (input.turnId() != null
                        && !Set.of(
                                        "ANSWER",
                                        "FREE_TEXT",
                                        "HINT",
                                        "EXPLAIN",
                                        "QUESTION",
                                        "REANSWER",
                                        "CHALLENGE",
                                        "ABANDON_ASSESSMENT")
                                .contains(type)
                || input.revisionId() != null && !"CHALLENGE".equals(type)
                || input.content() != null
                        && !Set.of("ANSWER", "FREE_TEXT", "HINT", "EXPLAIN", "QUESTION", "CHALLENGE")
                                .contains(type)
                || input.receiptId() != null && !"REVIEW_CHALLENGE".equals(type)
                || input.executionId() != null
                        && !Set.of("ABANDON_ASSESSMENT", "ABANDON_CONTINUATION").contains(type)
                || input.userConfirmed() != null
                        && !Set.of("AUTHORIZE_GENERAL", "REVOKE_GENERAL", "ABANDON_ASSESSMENT")
                                .contains(type)
                || (input.delta() != null || input.resource() != null) && !"ADD_ALLOWANCE".equals(type)
                || input.actualSourceMode() != null && !"ANSWER".equals(type)
                || input.targetPointKey() != null
                        && !Set.of(
                                        "NAVIGATE",
                                        "AUTHORIZE_GENERAL",
                                        "REVOKE_GENERAL",
                                        "ADD_ALLOWANCE",
                                        "EXPLAIN",
                                        "QUESTION")
                                .contains(type)
                || input.planVersion() != null && (input.targetPointKey() == null || "ADD_ALLOWANCE".equals(type)))
            throw invalid();
    }

    private static TrainingAdmission.Rejected invalid() {
        return new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_INPUT);
    }

    @Transactional
    public TrainingExecution maintain(
            long owner,
            long id,
            UUID key,
            long version,
            TrainingReportCheckpoint.Action action,
            long outcome,
            String generatedAt) {
        if (action == TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT
                || action == TrainingReportCheckpoint.Action.FINISH_TRAINING) throw invalid();
        return reporting.admit(
                owner,
                id,
                key,
                new TrainingReportCheckpoint.Request(action, version, null, null, outcome, generatedAt, null));
    }

    @Transactional
    public TrainingExecution restartReport(long owner, long id, UUID key, TrainingRetry.Request request) {
        return reporting.admit(
                owner,
                id,
                key,
                new TrainingReportCheckpoint.Request(
                        TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT,
                        request.stateVersion(),
                        null,
                        null,
                        null,
                        null,
                        request.executionId()));
    }
}
