package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingAssessmentCheckpoint {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTurnRepository turns;
    private final TrainingMasteryRepository mastery;
    private final TrainingTaskRepository tasks;

    TrainingAssessmentCheckpoint(
            TrainingTurnRepository turns, TrainingMasteryRepository mastery, TrainingTaskRepository tasks) {
        this.turns = turns;
        this.mastery = mastery;
        this.tasks = tasks;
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
}
