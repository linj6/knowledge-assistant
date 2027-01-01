package com.lnjecit.knowledge.assistant.training.controller;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.training.dto.TrainingViews;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.service.TrainingAdmission;
import com.lnjecit.knowledge.assistant.training.service.TrainingCancellation;
import com.lnjecit.knowledge.assistant.training.service.TrainingCommands;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanService;
import com.lnjecit.knowledge.assistant.training.service.TrainingQueryService;
import com.lnjecit.knowledge.assistant.training.service.TrainingQuestionCheckpoint;
import com.lnjecit.knowledge.assistant.training.service.TrainingReportCheckpoint;
import com.lnjecit.knowledge.assistant.training.service.TrainingRetry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/v1/training/tasks")
public class TrainingTaskController {
    private final TrainingQueryService query;
    private final TrainingAdmission admission;
    private final TrainingPlanService plans;
    private final TrainingQuestionCheckpoint questions;
    private final TrainingCancellation cancellation;
    private final TrainingCommands commands;
    private final TrainingReportCheckpoint reports;
    private final TrainingRetry retry;

    public TrainingTaskController(
            TrainingQueryService query,
            TrainingAdmission admission,
            TrainingPlanService plans,
            TrainingQuestionCheckpoint questions,
            TrainingCancellation cancellation,
            TrainingCommands commands,
            TrainingReportCheckpoint reports,
            TrainingRetry retry) {
        this.query = query;
        this.admission = admission;
        this.plans = plans;
        this.questions = questions;
        this.cancellation = cancellation;
        this.commands = commands;
        this.reports = reports;
        this.retry = retry;
    }

    private static long owner(Authentication authentication) {
        return AuthPrincipal.requireUserId(authentication);
    }

    private static ResponseEntity<Result<TrainingViews.Receipt>> receipt(TrainingExecution row) {
        HttpStatus status =
                switch (row.status()) {
                    case PENDING, RUNNING, CANCEL_REQUESTED -> HttpStatus.ACCEPTED;
                    default -> HttpStatus.OK;
                };
        return ResponseEntity.status(status).body(Result.success(TrainingCommands.receipt(row)));
    }

    public record CreateTrainingTaskRequest(
            @NotNull UUID clientRequestId,
            String topic,
            String trainingGoal,
            String sourceMode,
            Long knowledgeBaseId,
            String initialKnowledgeLevel,
            String initialDifficulty,
            String supplementalRequirements,
            String targetMastery,
            TrainingAdmission.Reuse reuse) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<TrainingViews.Receipt> create(
            Authentication auth, @Valid @RequestBody CreateTrainingTaskRequest request) {
        long owner = owner(auth);
        TrainingAdmission.Accepted accepted;
        if (request.reuse() != null) {
            if (request.topic() != null
                    || request.trainingGoal() != null
                    || request.sourceMode() != null
                    || request.knowledgeBaseId() != null
                    || request.initialKnowledgeLevel() != null
                    || request.initialDifficulty() != null
                    || request.supplementalRequirements() != null
                    || request.targetMastery() != null) throw invalid();
            accepted = admission.reuse(owner, request.clientRequestId(), request.reuse(), plans);
        } else {
            TrainingAdmission.Create input = new TrainingAdmission.Create(
                    request.topic(),
                    request.trainingGoal(),
                    request.initialKnowledgeLevel(),
                    request.supplementalRequirements(),
                    request.initialDifficulty(),
                    request.sourceMode(),
                    request.knowledgeBaseId(),
                    request.targetMastery());
            accepted = admission.create(owner, request.clientRequestId(), input);
        }
        return Result.success(TrainingCommands.receipt(accepted.execution()));
    }

    @GetMapping
    public Result<TrainingViews.Page> list(
            Authentication auth,
            @RequestParam(required = false) @Size(max = 200) String keyword,
            @RequestParam(required = false) TrainingTaskStatus status,
            @RequestParam(required = false) String sourceMode,
            @RequestParam(defaultValue = "1") @Positive int page,
            @RequestParam(defaultValue = "20") @Positive @Max(100) int pageSize) {
        return Result.success(query.list(owner(auth), keyword, status, sourceMode, page, pageSize));
    }

    @GetMapping("/{id}")
    public Result<TrainingViews.Task> get(Authentication auth, @PathVariable @Positive long id) {
        return Result.success(query.detail(owner(auth), id));
    }

    @GetMapping("/{id}/workspace")
    public Result<TrainingViews.Workspace> workspace(Authentication auth, @PathVariable @Positive long id) {
        return Result.success(query.workspace(owner(auth), id));
    }

    @GetMapping("/{id}/state")
    public Result<TrainingViews.State> state(Authentication auth, @PathVariable @Positive long id) {
        return Result.success(query.state(owner(auth), id));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(
            Authentication auth,
            @PathVariable @Positive long id,
            @RequestParam @PositiveOrZero long expectedStateVersion) {
        query.delete(owner(auth), id, expectedStateVersion);
        return Result.success(null);
    }

    public record Version(@NotNull @PositiveOrZero Long expectedStateVersion) {}

    @PostMapping("/{id}/pause")
    public Result<TrainingViews.State> pause(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Version input) {
        cancellation.pause(owner(auth), id, input.expectedStateVersion());
        return state(auth, id);
    }

    @PostMapping("/{id}/cancel")
    public Result<TrainingViews.State> cancel(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Version input) {
        cancellation.cancelTask(owner(auth), id, input.expectedStateVersion());
        return state(auth, id);
    }

    @PostMapping("/{id}/resume")
    public Result<TrainingViews.State> resume(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Version input) {
        cancellation.resume(owner(auth), id, input.expectedStateVersion());
        return state(auth, id);
    }

    @GetMapping("/{id}/plans")
    public Result<List<TrainingViews.PlanSummary>> plans(Authentication auth, @PathVariable @Positive long id) {
        return Result.success(query.plans(owner(auth), id));
    }

    @GetMapping("/{id}/plans/{version}")
    public Result<TrainingViews.Plan> plan(
            Authentication auth, @PathVariable @Positive long id, @PathVariable @Positive int version) {
        return Result.success(query.plan(owner(auth), id, version));
    }

    public record Edit(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull @PositiveOrZero Long draftRevision,
            @NotNull JsonNode candidate) {}

    @PutMapping("/{id}/plans/{version}")
    public Result<TrainingViews.Receipt> edit(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive int version,
            @Valid @RequestBody Edit input) {
        return Result.success(TrainingCommands.receipt(plans.edit(
                owner(auth),
                id,
                input.clientRequestId(),
                new TrainingPlanService.Revision(input.expectedStateVersion(), version, input.draftRevision()),
                input.candidate().toString())));
    }

    public record Draft(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull @PositiveOrZero Long draftRevision) {}

    @PostMapping("/{id}/plans/{version}/reject")
    public Result<TrainingViews.Receipt> reject(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive int version,
            @Valid @RequestBody Draft input) {
        return Result.success(TrainingCommands.receipt(plans.reject(
                owner(auth),
                id,
                input.clientRequestId(),
                new TrainingPlanService.Revision(input.expectedStateVersion(), version, input.draftRevision()))));
    }

    public record Adjust(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @Positive Integer activePlanVersion,
            @Positive Integer planVersion,
            @PositiveOrZero Long draftRevision,
            UUID rejectionRequestId,
            @Size(max = 2000) String adjustment) {}

    @PostMapping("/{id}/plans/adjust")
    public ResponseEntity<Result<TrainingViews.Receipt>> adjust(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Adjust input) {
        if (input.activePlanVersion() != null) {
            if (input.planVersion() != null || input.draftRevision() != null || input.rejectionRequestId() != null)
                throw invalid();
            return receipt(plans.replan(
                    owner(auth),
                    id,
                    input.clientRequestId(),
                    new TrainingPlanService.Replanning(
                            input.expectedStateVersion(), input.activePlanVersion(), input.adjustment())));
        }
        return receipt(plans.regenerate(
                owner(auth),
                id,
                input.clientRequestId(),
                new TrainingPlanService.Regeneration(
                        input.expectedStateVersion(),
                        input.planVersion(),
                        input.draftRevision(),
                        input.rejectionRequestId(),
                        input.adjustment())));
    }

    public record Confirm(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull @PositiveOrZero Long draftRevision,
            @Positive Integer activePlanVersion,
            List<TrainingQuestionCheckpoint.IdentityDecision> identityDecisions) {}

    @PostMapping("/{id}/plans/{version}/confirm")
    public ResponseEntity<Result<TrainingViews.Receipt>> confirm(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive int version,
            @Valid @RequestBody Confirm input) {
        if (input.activePlanVersion() == null)
            return receipt(questions.confirm(
                    owner(auth),
                    id,
                    input.clientRequestId(),
                    new TrainingQuestionCheckpoint.Confirmation(
                            input.expectedStateVersion(),
                            version,
                            input.draftRevision(),
                            0,
                            0,
                            input.identityDecisions())));
        return receipt(questions.confirmRevision(
                owner(auth),
                id,
                input.clientRequestId(),
                new TrainingQuestionCheckpoint.RevisionConfirmation(
                        input.expectedStateVersion(),
                        input.activePlanVersion(),
                        version,
                        input.draftRevision(),
                        input.identityDecisions())));
    }

    @PostMapping("/{id}/interactions")
    public ResponseEntity<Result<TrainingViews.Receipt>> interact(
            Authentication auth,
            @PathVariable @Positive long id,
            @Valid @RequestBody TrainingCommands.Interaction input) {
        return receipt(commands.interact(owner(auth), id, input));
    }

    @GetMapping("/{id}/history")
    public Result<TrainingViews.History> history(
            Authentication auth,
            @PathVariable @Positive long id,
            @RequestParam(required = false) @Positive Long beforeSequence,
            @RequestParam(defaultValue = "20") @Positive @Max(100) int limit,
            @RequestParam(required = false) UUID pointKey) {
        return Result.success(query.history(owner(auth), id, beforeSequence, limit, pointKey));
    }

    @GetMapping("/{id}/points/{pointKey}/mastery")
    public Result<TrainingViews.Mastery> mastery(
            Authentication auth, @PathVariable @Positive long id, @PathVariable UUID pointKey) {
        return Result.success(query.mastery(owner(auth), id, pointKey));
    }

    @GetMapping("/{id}/executions/{executionId}")
    public Result<TrainingViews.Execution> execution(
            Authentication auth, @PathVariable @Positive long id, @PathVariable @Positive long executionId) {
        return Result.success(query.execution(owner(auth), id, executionId));
    }

    @PostMapping("/{id}/executions/{executionId}/cancel")
    public Result<TrainingViews.Execution> cancelExecution(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive long executionId,
            @Valid @RequestBody Version input) {
        cancellation.cancel(owner(auth), id, executionId, input.expectedStateVersion());
        return execution(auth, id, executionId);
    }

    public record Retry(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull String action) {}

    @PostMapping("/{id}/executions/{executionId}/retry")
    public ResponseEntity<Result<TrainingViews.Receipt>> retry(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive long executionId,
            @Valid @RequestBody Retry input) {
        long owner = owner(auth);
        UUID key = input.clientRequestId();
        TrainingRetry.Request request = new TrainingRetry.Request(executionId, input.expectedStateVersion());
        return receipt(
                switch (input.action()) {
                    case "RETRY" -> retry.retry(owner, id, key, request);
                    case "RETRY_ASSESSMENT_GENERAL" -> retry.retryAssessmentGeneral(owner, id, key, request);
                    case "RETRY_ASSESSMENT_LOCAL" -> retry.retryAssessmentLocal(owner, id, key, request);
                    case "RESUME_ASSESSMENT" -> retry.resumeAssessment(owner, id, key, request);
                    case "RESUME_ASSESSMENT_GENERAL" -> retry.resumeAssessmentGeneral(owner, id, key, request);
                    case "RESUME_ASSESSMENT_LOCAL" -> retry.resumeAssessmentLocal(owner, id, key, request);
                    case "RESUME_CONTINUATION" -> retry.resumeContinuation(owner, id, key, request);
                    case "RESTART_FIRST_QUESTION" -> questions.restartFirstQuestion(
                            owner,
                            id,
                            key,
                            new TrainingQuestionCheckpoint.Restart(input.expectedStateVersion(), executionId));
                    case "RESTART_FIRST_REPORT" -> commands.restartReport(owner, id, key, request);
                    default -> throw invalid();
                });
    }

    @GetMapping("/{id}/turns/{turnId}/evidence/{evidenceId}")
    public Result<TrainingViews.Evidence> turnEvidence(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive long turnId,
            @PathVariable @Size(max = 64) String evidenceId,
            @RequestParam(required = false) String revisionId) {
        return Result.success(query.evidence(owner(auth), id, turnId, revisionId, evidenceId, true));
    }

    @GetMapping("/{id}/executions/{executionId}/evidence/{evidenceId}")
    public Result<TrainingViews.Evidence> executionEvidence(
            Authentication auth,
            @PathVariable @Positive long id,
            @PathVariable @Positive long executionId,
            @PathVariable @Size(max = 64) String evidenceId) {
        return Result.success(query.evidence(owner(auth), id, executionId, null, evidenceId, false));
    }

    @GetMapping("/{id}/executions/{executionId}/trace")
    public Result<TrainingViews.Trace> trace(
            Authentication auth, @PathVariable @Positive long id, @PathVariable @Positive long executionId) {
        return Result.success(query.trace(owner(auth), id, executionId));
    }

    public record Finish(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull String completionReason,
            UUID candidateId) {}

    @PostMapping("/{id}/finish")
    public ResponseEntity<Result<TrainingViews.Receipt>> finish(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Finish input) {
        if ("NORMAL".equals(input.completionReason()) && input.candidateId() == null) throw invalid();
        return receipt(reports.admit(
                owner(auth),
                id,
                input.clientRequestId(),
                new TrainingReportCheckpoint.Request(
                        TrainingReportCheckpoint.Action.FINISH_TRAINING,
                        input.expectedStateVersion(),
                        input.completionReason(),
                        input.candidateId())));
    }

    @GetMapping("/{id}/report")
    public Result<TrainingViews.Report> report(Authentication auth, @PathVariable @Positive long id) {
        return Result.success(query.report(owner(auth), id));
    }

    public record Maintain(
            @NotNull UUID clientRequestId,
            @NotNull @PositiveOrZero Long expectedStateVersion,
            @NotNull TrainingReportCheckpoint.Action action,
            @NotNull @PositiveOrZero Long sourceOutcomeVersion,
            @NotNull String generatedAt) {}

    @PostMapping("/{id}/report/regenerate")
    public ResponseEntity<Result<TrainingViews.Receipt>> maintain(
            Authentication auth, @PathVariable @Positive long id, @Valid @RequestBody Maintain input) {
        return receipt(commands.maintain(
                owner(auth),
                id,
                input.clientRequestId(),
                input.expectedStateVersion(),
                input.action(),
                input.sourceOutcomeVersion(),
                input.generatedAt()));
    }

    @GetMapping("/{id}/report/export")
    public Result<TrainingViews.Export> export(
            Authentication auth,
            @PathVariable @Positive long id,
            @RequestParam String generatedAt,
            @RequestParam @PositiveOrZero long sourceOutcomeVersion) {
        return Result.success(query.export(owner(auth), id, generatedAt, sourceOutcomeVersion));
    }

    private static TrainingAdmission.Rejected invalid() {
        return new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_INPUT);
    }
}
