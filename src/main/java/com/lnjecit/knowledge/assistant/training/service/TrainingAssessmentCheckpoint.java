package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingAssessmentCheckpoint {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTurnRepository turns;
    private final TrainingMasteryRepository mastery;
    private final TrainingTaskRepository tasks;
    private final TrainingPlanRepository plans;
    private final TrainingExecutionRepository executions;

    TrainingAssessmentCheckpoint(
            TrainingTurnRepository turns,
            TrainingMasteryRepository mastery,
            TrainingTaskRepository tasks,
            TrainingPlanRepository plans,
            TrainingExecutionRepository executions) {
        this.turns = turns;
        this.mastery = mastery;
        this.tasks = tasks;
        this.plans = plans;
        this.executions = executions;
    }

    public TrainingWorker.StepResult result(
            TrainingExecution generation, TrainingTurn answer, String assessment, TrainingMastery outcome) {
        TrainingTask position =
                tasks.findTask(generation.ownerUserId(), generation.taskId()).orElseThrow();
        TrainingContinuation continuation = new TrainingContinuation(
                position.activePlanVersion(), position.currentModuleId(), position.currentPointId(), answer.id(), null);
        ObjectNode patch = JSON.createObjectNode();
        patch.set("continuation", JSON.valueToTree(continuation));
        if (!java.util.Objects.equals(position.activePlanVersion(), answer.planVersion()))
            patch.put("continuationSchemaVersion", 2);
        patch.put("assessedTurnId", answer.id());
        patch.put("assessmentRevisionId", String.valueOf(outcome.latestAssessmentRevisionId()));
        return new TrainingWorker.StepResult("GENERATING_FOLLOW_UP", patch.toString(), false, task -> {
            if (!("ANSWER".equals(generation.action())
                            || ("FREE_TEXT".equals(generation.action())
                                    && "ASSESSING_FORMAL_ANSWER".equals(generation.currentStep())))
                    || !answer.id().equals(generation.turnId())
                    || !TrainingStateRules.canTrain(task, null)
                    || !turns.isCurrent(task, answer, TrainingTurnStatus.ANSWERED)
                    || !turns.canEvaluatePending(task.ownerUserId(), answer)
                    || !task.id().equals(outcome.taskId())
                    || !answer.pointKey().equals(outcome.pointKey())
                    || !answer.id().equals(outcome.latestAssessmentTurnId())
                    || outcome.latestAssessmentRevisionId() == null) {
                throw new IllegalStateException("Training assessment position has changed");
            }
            if (!outcome.latestAssessmentRevisionId()
                    .toString()
                    .equals(JSON.readTree(assessment)
                            .path("effectiveRevisionId")
                            .asText())) {
                throw new IllegalStateException("Training mastery must reference the effective assessment");
            }
            turns.saveAssessment(
                    task.ownerUserId(), task.id(), answer.id(), answer.lastInteractionSequence(), assessment);
            TrainingMastery previous = mastery.findMastery(task.ownerUserId(), task.id(), answer.pointKey())
                    .orElse(null);
            long expectedCount = previous == null ? 1 : previous.assessmentCount() + 1;
            if (!Long.valueOf(expectedCount).equals(outcome.assessmentCount())) {
                throw new IllegalStateException("Training assessment count has changed");
            }
            mastery.saveAssessment(outcome, previous);
            tasks.advanceOutcome(task);
        });
    }

    // B.2 只提交评价成果，结束内部评估执行；动态后继裁决由 B.3 承接。
    TrainingWorker.StepResult assessed(
            TrainingExecution generation,
            TrainingTurn answer,
            java.util.UUID revisionId,
            String assessment,
            TrainingMastery previous,
            TrainingMastery outcome,
            java.util.function.Consumer<TrainingTask> revalidate) {
        TrainingTask position =
                tasks.findTask(generation.ownerUserId(), generation.taskId()).orElseThrow();
        TrainingKnowledgePoint point = plans.findKnowledgePoint(position.ownerUserId(), position.currentPointId())
                .orElseThrow(TrainingPlanService::ineligible);
        java.util.List<TrainingTurn> history =
                turns.findTurnCandidates(position.ownerUserId(), position.id(), 0, position.lastInteractionSequence());
        TrainingPlanRepository.Aggregate plan = plans.aggregate(
                        position.ownerUserId(), position.id(), position.activePlanVersion())
                .orElseThrow(TrainingPlanService::ineligible);
        java.util.List<TrainingKnowledgePoint> points = plan.points();
        int index = points.indexOf(point);
        if (index < 0) throw TrainingPlanService.ineligible();
        TrainingExecution latest = executions
                .findExecution(generation.ownerUserId(), generation.id())
                .orElseThrow();
        boolean questionBudget = position.sourceMode().equals(generation.actualSourceMode())
                && permitsModel(position.budget(), latest.budget(), TrainingBudget.Node.QUESTIONING);
        boolean explanationBudget = position.sourceMode().equals(generation.actualSourceMode())
                && permitsModel(position.budget(), latest.budget(), TrainingBudget.Node.EXPLAINING);
        TrainingKnowledgePoint nextPoint = points.stream()
                .skip(index + 1L)
                .filter(row -> mastery.findMastery(position.ownerUserId(), position.id(), row.pointKey())
                        .map(item -> !java.util.Set.of("COMPLETED", "SKIPPED").contains(item.trainingStatus()))
                        .orElse(true))
                .findFirst()
                .orElse(null);
        boolean nextEligible = questionBudget
                && nextPoint != null
                && turns.countFormalAssessments(position.ownerUserId(), position.id(), nextPoint.pointKey())
                        < 8
                                + mastery.findMastery(position.ownerUserId(), position.id(), nextPoint.pointKey())
                                        .map(TrainingMastery::additionalAssessmentAllowance)
                                        .orElse(0L);
        boolean complete = points.stream()
                .filter(row -> !row.pointKey().equals(point.pointKey()))
                .allMatch(row -> mastery.findMastery(position.ownerUserId(), position.id(), row.pointKey())
                        .map(item -> java.util.Set.of("COMPLETED", "SKIPPED").contains(item.trainingStatus()))
                        .orElse(false));
        TrainingDecision.Facts facts = TrainingDecision.facts(
                position,
                answer,
                point,
                history,
                assessment,
                outcome == null ? previous : outcome,
                history.stream()
                        .anyMatch(row -> !row.id().equals(answer.id())
                                && turns.isPendingAssessment(position.ownerUserId(), row)),
                nextEligible && nextPoint.moduleId().equals(point.moduleId()),
                nextEligible && !nextPoint.moduleId().equals(point.moduleId()),
                nextPoint == null && complete,
                questionBudget,
                explanationBudget);
        ObjectNode doc = (ObjectNode) JSON.readTree(assessment);
        ObjectNode revision = (ObjectNode) doc.path("revisions").get(0);
        JsonNode suggestion = revision.path("decisionSuggestion");
        JsonNode storedDifficulty = JSON.readTree(answer.question()).path("difficulty");
        String difficulty = storedDifficulty.isTextual() ? storedDifficulty.asText() : point.recommendedDifficulty();
        TrainingDecision.Result decision = TrainingDecision.decide(
                facts,
                TrainingAssessmentCandidate.Outcome.valueOf(
                        revision.path("result").asText()),
                revision.path("independentEvidence").asBoolean(),
                !revision.path("valid").asBoolean()
                        && !"INSUFFICIENT".equals(revision.path("result").asText()),
                TrainingAssessmentCandidate.Action.valueOf(
                        suggestion.path("action").asText()),
                TrainingAssessmentCandidate.Adjustment.valueOf(
                        suggestion.path("difficultyAdjustment").asText()),
                difficulty);
        ObjectNode actual = JSON.valueToTree(decision);
        actual.put("schemaVersion", 1).put("focus", suggestion.path("focus").asText());
        revision.set("decision", actual);
        ObjectNode patch = JSON.createObjectNode()
                .put("assessedTurnId", answer.id())
                .put("assessmentRevisionId", revisionId.toString());
        patch.set("decision", actual);
        String next =
                switch (decision.appliedAction()) {
                    case FOLLOW_UP -> "GENERATING_FOLLOW_UP";
                    case NEW_QUESTION, NEXT_POINT, NEXT_MODULE -> "GENERATING_QUESTION";
                    case EXPLAIN -> "EXPLAINING";
                    default -> "FINISHED";
                };
        boolean advance = decision.appliedAction() == TrainingAssessmentCandidate.Action.NEXT_POINT
                || decision.appliedAction() == TrainingAssessmentCandidate.Action.NEXT_MODULE;
        boolean completion = decision.appliedAction() == TrainingAssessmentCandidate.Action.COMPLETE;
        if (completion) {
            ObjectNode completionRecord = patch.putObject("completionCandidate")
                    .put("schemaVersion", 1)
                    .put("candidateId", revisionId.toString())
                    .put("planVersion", position.activePlanVersion())
                    .put("outcomeVersion", position.outcomeVersion() + 1)
                    .put("sourceTurnId", answer.id().toString())
                    .put("sourceRevisionId", revisionId.toString())
                    .put("pendingAssessments", 0)
                    .put("status", "PENDING");
            for (TrainingKnowledgePoint item : points) {
                String status = item.pointKey().equals(point.pointKey())
                        ? "COMPLETED"
                        : mastery.findMastery(position.ownerUserId(), position.id(), item.pointKey())
                                .orElseThrow()
                                .trainingStatus();
                completionRecord
                        .withArray("processedPoints")
                        .addObject()
                        .put("pointKey", item.pointKey().toString())
                        .put("trainingStatus", status);
            }
        }
        if (decision.appliedAction() == TrainingAssessmentCandidate.Action.CLARIFY)
            patch.put(
                    "clarification",
                    revision.path("assessment").path("feedback").asText());
        boolean finished = "FINISHED".equals(next);
        patch.set(
                "continuation",
                JSON.valueToTree(new TrainingContinuation(
                        position.activePlanVersion(),
                        advance ? nextPoint.moduleId() : position.currentModuleId(),
                        advance ? nextPoint.id() : position.currentPointId(),
                        advance ? null : answer.id(),
                        position.outcomeVersion() + 1)));
        patch.put("continuationSchemaVersion", 2);
        patch.putObject("decisionContinuation")
                .put("schemaVersion", 1)
                .put("sourceTurnId", answer.id().toString())
                .put("sourceRevisionId", revisionId.toString())
                .put("sourceExecutionId", generation.id().toString())
                .put("chainId", TrainingBudget.readExecution(latest.budget()).chainId)
                .put("planVersion", position.activePlanVersion())
                .put("stateVersion", position.stateVersion() + 1)
                .put("action", decision.appliedAction().name())
                .put("targetPointKey", (advance ? nextPoint.pointKey() : point.pointKey()).toString())
                .put("focus", suggestion.path("focus").asText())
                .put("difficulty", decision.difficulty())
                .put("status", finished ? "DELIVERED" : "PENDING")
                .put("outcomeVersion", position.outcomeVersion() + 1);
        ObjectNode continuation = (ObjectNode) patch.path("decisionContinuation");
        continuation.set("sourceDependencies", revision.path("sourceDependencies"));
        JsonNode consumed = revision.path("assessmentDependencies");
        if (consumed.has("summaryVersion")) continuation.set("summaryVersion", consumed.path("summaryVersion"));
        return new TrainingWorker.StepResult(next, patch.toString(), finished, task -> {
            TrainingTurn current = turns.lockOwned(task.ownerUserId(), task.id(), answer.id())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!answer.equals(current)
                    || !answer.id().equals(generation.turnId())
                    || !turns.isCurrent(task, current, TrainingTurnStatus.ANSWERED)
                    || !turns.canEvaluatePending(task.ownerUserId(), current)
                    || !TrainingStateRules.canTrain(task, null)
                    || !java.util.Objects.equals(
                            previous,
                            mastery.findMastery(task.ownerUserId(), task.id(), answer.pointKey())
                                    .orElse(null))) {
                throw TrainingPlanService.ineligible();
            }
            revalidate.accept(task);
            if (!history.equals(
                    turns.findTurnCandidates(task.ownerUserId(), task.id(), 0, task.lastInteractionSequence())))
                throw TrainingPlanService.ineligible();
            turns.saveAssessment(
                    task.ownerUserId(), task.id(), answer.id(), answer.lastInteractionSequence(), doc.toString());
            if (outcome != null) mastery.saveAssessment(outcome, previous);
            if (advance || completion) mastery.markCompleted(task.ownerUserId(), task.id(), point.pointKey());
            if (advance) tasks.advanceTrainingOutcome(task, nextPoint.moduleId(), nextPoint.id(), null);
            else tasks.advanceOutcome(task);
        });
    }

    private static boolean permitsModel(String taskBudget, String executionBudget, TrainingBudget.Node node) {
        if (taskBudget == null
                || executionBudget == null
                || !TrainingBudget.hasLedger(taskBudget)
                || !TrainingBudget.hasLedger(executionBudget)) return false;
        TrainingBudget task = TrainingBudget.readTask(taskBudget);
        TrainingBudget execution = TrainingBudget.readExecution(executionBudget);
        return task.remaining(TrainingBudget.Resource.CHAT) > 0
                && execution.remaining(TrainingBudget.Resource.CHAT) > 0
                && task.remaining(TrainingBudget.Resource.TOKENS) > node.output
                && execution.remaining(TrainingBudget.Resource.TOKENS) > node.output;
    }
}
