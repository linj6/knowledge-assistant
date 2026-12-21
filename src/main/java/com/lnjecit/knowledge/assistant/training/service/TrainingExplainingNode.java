package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 内部讲解节点，辅助事实与真实交付同步提交。 */
final class TrainingExplainingNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final String CONTRACT = prompt("training-explaining-v1");
    private static final String REPAIR = prompt("training-explaining-repair-v1");
    private final TrainingModelGateway model;
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository plans;

    TrainingExplainingNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans) {
        this.model = model;
        this.tasks = tasks;
        this.turns = turns;
        this.plans = plans;
    }

    @Override
    public boolean supports(String action, String step) {
        return java.util.Set.of("ANSWER", "FREE_TEXT", "HINT", "EXPLAIN", "QUESTION")
                        .contains(action)
                && "EXPLAINING".equals(step);
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep()) && "GENERAL".equals(row.actualSourceMode());
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution row = context.generation();
        TrainingTask task = tasks.findTask(row.ownerUserId(), row.taskId()).orElseThrow();
        TrainingTurn turn = turns.findTurn(row.ownerUserId(), row.turnId()).orElseThrow();
        JsonNode continuation = JSON.readTree(row.result()).path("decisionContinuation");
        if (!supports(row)
                || !"GENERAL".equals(task.sourceMode())
                || !"GENERAL".equals(turn.actualSourceMode())
                || !"PENDING".equals(continuation.path("status").asText())
                || !turns.isCurrent(task, turn, turn.status())) throw TrainingPlanService.ineligible();
        String action = continuation.path("action").asText();
        ObjectNode input = JSON.createObjectNode()
                .put("focus", continuation.path("focus").asText())
                .put("action", action);
        String targetType = continuation.path("targetType").asText();
        long targetId = continuation.path("targetId").asLong();
        boolean related;
        if ("KNOWLEDGE_POINT".equals(targetType)) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint point = plans.findKnowledgePoint(
                            task.ownerUserId(), targetId)
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            input.put("target", point.title()).put("objective", point.objective());
            related = point.pointKey().equals(turn.pointKey());
        } else if ("MODULE".equals(targetType)) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingModule module = plans.findModule(
                            task.ownerUserId(), targetId)
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            input.put("target", module.title()).put("objective", module.description());
            related = module.id().equals(task.currentModuleId());
        } else related = true;
        if (related) {
            input.set("question", JSON.readTree(turn.question()));
            input.put("answer", turn.userAnswer());
        }
        Runnable verify = () -> {
            if (!turn.equals(turns.findTurn(row.ownerUserId(), row.turnId()).orElseThrow()))
                throw TrainingPlanService.ineligible();
        };
        TrainingModelGateway.Reply reply = model.call(
                context,
                TrainingBudget.Node.EXPLAINING,
                TrainingBudget.Attempt.NORMAL,
                CONTRACT,
                input.toString(),
                verify);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    TrainingBudget.Node.EXPLAINING,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    input.toString(),
                    verify);
        JsonNode candidate;
        try {
            candidate = parse(reply);
        } catch (IllegalArgumentException invalid) {
            ObjectNode repair = JSON.createObjectNode().put("candidate", reply.text());
            repair.set("request", input);
            candidate = parse(model.call(
                    context,
                    TrainingBudget.Node.EXPLAINING,
                    TrainingBudget.Attempt.STRUCTURE_REPAIR,
                    CONTRACT + "\n" + REPAIR,
                    repair.toString(),
                    verify));
        }
        ObjectNode patch = JSON.createObjectNode();
        patch.set("decisionContinuation", ((ObjectNode) continuation).deepCopy().put("status", "DELIVERED"));
        if (!related) {
            patch.putObject("explanation")
                    .put("schemaVersion", 1)
                    .put("content", candidate.path("content").asText())
                    .put("targetType", targetType)
                    .put("targetId", targetId);
            return new TrainingWorker.StepResult("FINISHED", patch.toString(), true, current -> verify.run());
        }
        TrainingAnswerQualification.DeliveredContent contentKind = TrainingAnswerQualification.DeliveredContent.valueOf(
                candidate.path("contentKind").asText());
        if ("HINT".equals(action) && contentKind == TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION)
            contentKind = TrainingAnswerQualification.DeliveredContent.HINT;
        return new TrainingWorker.StepResult(
                "FINISHED",
                patch.toString(),
                true,
                current -> verify.run(),
                contentKind,
                TrainingAnswerQualification.Impact.valueOf(
                        candidate.path("impact").asText()),
                candidate.path("content").asText());
    }

    private static JsonNode parse(TrainingModelGateway.Reply reply) {
        reply.requireCompleted();
        try {
            JsonNode candidate = JSON.readTree(reply.text());
            if (!candidate.isObject()
                    || candidate.size() != 4
                    || !candidate.path("schemaVersion").isIntegralNumber()
                    || candidate.path("schemaVersion").asInt() != 1
                    || !candidate.path("content").isTextual()
                    || !candidate.path("impact").isTextual()
                    || !candidate.path("contentKind").isTextual()
                    || !java.util.Set.of("NONE", "PARTIAL", "FULL")
                            .contains(candidate.path("impact").asText()))
                throw new IllegalArgumentException("INVALID_EXPLANATION");
            TrainingAnswerQualification.DeliveredContent.valueOf(
                    candidate.path("contentKind").asText());
            TrainingInput.text(candidate.path("content").asText(), 8000, true, false);
            return candidate;
        } catch (tools.jackson.core.JacksonException failure) {
            throw new IllegalArgumentException("INVALID_EXPLANATION");
        }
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
