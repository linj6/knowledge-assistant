package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 内部动态出题节点，实际交付时冻结验证目标。 */
final class TrainingDynamicQuestioningNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String CONTRACT = prompt("training-questioning-v2");
    private static final String REPAIR = prompt("training-questioning-repair-v1");
    private final TrainingModelGateway model;
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionRepository executions;
    private final TrainingQuestionCheckpoint questions;

    TrainingDynamicQuestioningNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingQuestionCheckpoint questions) {
        this.model = model;
        this.tasks = tasks;
        this.turns = turns;
        this.executions = executions;
        this.questions = questions;
    }

    @Override
    public boolean supports(String action, String step) {
        return ("ANSWER".equals(action)
                        || "FREE_TEXT".equals(action)
                        || java.util.Set.of("CONTINUE", "SKIP", "NAVIGATE").contains(action))
                && ("GENERATING_FOLLOW_UP".equals(step) || "GENERATING_QUESTION".equals(step));
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep())
                && "GENERAL".equals(row.actualSourceMode())
                && JSON.readTree(row.result())
                        .path("decisionContinuation")
                        .path("status")
                        .asText()
                        .equals("PENDING");
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution generation = context.generation();
        TrainingTask task =
                tasks.findTask(generation.ownerUserId(), generation.taskId()).orElseThrow();
        TrainingTurn original = TrainingContinuation.userQuestion(generation) || generation.turnId() == null
                ? null
                : turns.findTurn(task.ownerUserId(), generation.turnId()).orElseThrow();
        JsonNode continuation = JSON.readTree(generation.result()).path("decisionContinuation");
        boolean advance = original == null
                || java.util.Set.of("NEXT_POINT", "NEXT_MODULE")
                        .contains(continuation.path("action").asText());
        if (!supports(generation)
                || (advance
                        ? turns.currentTurnId(task) != null
                                || (original != null && original.status() != TrainingTurnStatus.ASSESSED)
                        : !turns.isCurrent(task, original, TrainingTurnStatus.ASSESSED))
                || !TrainingContinuation.matches(task, generation, advance ? null : original.id())
                || !"GENERAL".equals(task.sourceMode())) throw TrainingPlanService.ineligible();
        TrainingQuestionCheckpoint.Position position = questions.position(task);
        List<TrainingTurn> history =
                turns.findTurnCandidates(task.ownerUserId(), task.id(), 0, task.lastInteractionSequence());
        TrainingTurn basis = advance
                ? history.stream()
                        .filter(turn ->
                                turn.pointKey().equals(position.point().pointKey()) && turn.assessment() != null)
                        .max(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence))
                        .orElse(null)
                : original;
        List<TrainingVerificationTargets.Target> targets =
                basis == null ? List.of() : TrainingVerificationTargets.active(history, basis, basis.assessment());
        ObjectNode input = JSON.createObjectNode()
                .put("point", position.point().title())
                .put("objective", position.point().objective())
                .put("difficulty", continuation.path("difficulty").asText())
                .put("focus", continuation.path("focus").asText())
                .put("mode", continuation.path("action").asText());
        List<TrainingVerificationTargets.Target> candidates = new ArrayList<>();
        for (TrainingVerificationTargets.Target target : targets) {
            if (candidates.size() == 8) break;
            TrainingTurn source = history.stream()
                    .filter(item -> item.id() == target.sourceTurnId())
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!"GENERAL".equals(source.actualSourceMode())) continue;
            candidates.add(new TrainingVerificationTargets.Target(
                    "V" + (candidates.size() + 1),
                    target.pointKey(),
                    target.sourceTurnId(),
                    target.sourceRevisionId(),
                    target.findingRef(),
                    target.content(),
                    target.focus()));
        }
        for (TrainingVerificationTargets.Target candidate : candidates) {
            input.withArray("verificationTargets")
                    .addObject()
                    .put("ref", candidate.ref())
                    .put("content", candidate.content())
                    .put("focus", candidate.focus());
        }
        if (candidates.isEmpty()) input.putArray("verificationTargets");
        input.putArray("previousQuestions");
        for (TrainingTurn row : history)
            if (row.pointKey().equals(position.point().pointKey()) && "GENERAL".equals(row.actualSourceMode()))
                input.withArray("previousQuestions")
                        .add(JSON.readTree(row.question()).path("question").asText());
        Runnable verify = () -> {
            TrainingTask current = tasks.findTask(task.ownerUserId(), task.id()).orElseThrow();
            if (!Objects.equals(current.stateVersion(), task.stateVersion())
                    || !history.equals(turns.findTurnCandidates(
                            current.ownerUserId(), current.id(), 0, current.lastInteractionSequence())))
                throw TrainingPlanService.ineligible();
        };
        TrainingModelGateway.Reply reply = model.call(
                context,
                TrainingBudget.Node.QUESTIONING,
                TrainingBudget.Attempt.NORMAL,
                CONTRACT,
                input.toString(),
                verify);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    TrainingBudget.Node.QUESTIONING,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    input.toString(),
                    verify);
        TrainingQuestionCandidate candidate;
        try {
            reply.requireCompleted();
            candidate = TrainingQuestionCandidate.parse(reply.text(), 2);
        } catch (IllegalArgumentException invalid) {
            ObjectNode repair = JSON.createObjectNode().put("candidate", reply.text());
            repair.set("request", input);
            reply = model.call(
                    context,
                    TrainingBudget.Node.QUESTIONING,
                    TrainingBudget.Attempt.STRUCTURE_REPAIR,
                    CONTRACT + "\n" + REPAIR,
                    repair.toString(),
                    verify);
            reply.requireCompleted();
            candidate = TrainingQuestionCandidate.parse(reply.text(), 2);
        }
        candidate.requireEvidence(null);
        String key = TrainingPlanCandidate.key(candidate.question());
        if (history.stream()
                .anyMatch(row -> row.pointKey().equals(position.point().pointKey())
                        && TrainingPlanCandidate.key(JSON.readTree(row.question())
                                        .path("question")
                                        .asText())
                                .equals(key))) throw TrainingPlanService.ineligible();
        ObjectNode question = JSON.createObjectNode()
                .put("schemaVersion", 2)
                .put("question", candidate.question())
                .put("questionType", "OPEN_ENDED")
                .put("generationMode", continuation.path("action").asText())
                .put("difficulty", continuation.path("difficulty").asText())
                .put("referenceExplanation", candidate.referenceExplanation());
        question.set("expectedKeyPoints", JSON.valueToTree(candidate.expectedKeyPoints()));
        question.set("commonMisconceptions", JSON.valueToTree(candidate.commonMisconceptions()));
        question.putArray("evidenceIds");
        question.putArray("verificationTargets");
        for (String ref : candidate.verificationTargetRefs()) {
            TrainingVerificationTargets.Target target = candidates.stream()
                    .filter(row -> ref.equals(row.ref()))
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!candidate.expectedKeyPoints().contains(target.focus())) throw TrainingPlanService.ineligible();
            question.withArray("verificationTargets")
                    .addObject()
                    .put("ref", ref)
                    .put("pointKey", target.pointKey())
                    .put("sourceTurnId", Long.toString(target.sourceTurnId()))
                    .put("sourceRevisionId", target.sourceRevisionId())
                    .put("findingRef", target.findingRef());
        }
        long id = tasks.nextId();
        TrainingTurn turn = new TrainingTurn(
                id,
                task.id(),
                turns.nextSequence(task.ownerUserId(), task.id()),
                task.activePlanVersion(),
                task.currentModuleId(),
                task.currentPointId(),
                position.point().pointKey(),
                "GENERATING_FOLLOW_UP".equals(generation.currentStep()) ? original.id() : null,
                null,
                TrainingTurnStatus.WAITING_ANSWER,
                2,
                "GENERAL",
                question.toString(),
                null,
                null,
                null,
                null,
                null,
                "{\"schemaVersion\":1,\"actualEvidence\":[]}",
                null,
                null,
                null,
                executions.databaseTime(),
                null,
                null);
        TrainingWorker.StepResult result = questions.result(generation, turn);
        ObjectNode patch = (ObjectNode) JSON.readTree(result.patch());
        ObjectNode delivered = ((ObjectNode) continuation).deepCopy();
        delivered.put("status", "DELIVERED");
        patch.set("decisionContinuation", delivered);
        return new TrainingWorker.StepResult(result.nextStep(), patch.toString(), true, current -> {
            verify.run();
            result.write().accept(current);
        });
    }

    private static String prompt(String name) {
        try {
            return new org.springframework.core.io.ClassPathResource("prompts/" + name + ".txt")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Training Prompt resource unavailable", failure);
        }
    }
}
