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
    private final TrainingPlanService planService;
    private final java.util.Optional<TrainingLocalContext> local;

    TrainingExplainingNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            java.util.Optional<TrainingLocalContext> local) {
        this.model = model;
        this.tasks = tasks;
        this.turns = turns;
        this.plans = plans;
        this.planService = planService;
        this.local = local;
    }

    @Override
    public boolean supports(String action, String step) {
        return java.util.Set.of(
                                "ANSWER",
                                "FREE_TEXT",
                                "RESUME_ASSESSMENT",
                                "RESUME_CONTINUATION",
                                "HINT",
                                "EXPLAIN",
                                "QUESTION")
                        .contains(action)
                && "EXPLAINING".equals(step);
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep())
                && ("GENERAL".equals(row.actualSourceMode())
                        || "LOCAL".equals(row.actualSourceMode()) && local.isPresent());
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution row = context.generation();
        TrainingTask task = tasks.findTask(row.ownerUserId(), row.taskId()).orElseThrow();
        TrainingTurn turn = turns.findTurn(row.ownerUserId(), row.turnId()).orElseThrow();
        JsonNode continuation = JSON.readTree(row.result()).path("decisionContinuation");
        if (!supports(row)
                || !task.sourceMode().equals(row.actualSourceMode())
                || !task.sourceMode().equals(turn.actualSourceMode())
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
        } else {
            com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint point = plans.findKnowledgePoint(
                            task.ownerUserId(), task.currentPointId())
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            input.put("target", point.title()).put("objective", point.objective());
            related = true;
        }
        if (related) {
            ObjectNode promptQuestion = (ObjectNode) JSON.readTree(turn.question());
            promptQuestion.remove(java.util.List.of("evidenceIds", "verificationTargets"));
            input.set("question", promptQuestion);
            input.put("answer", turn.userAnswer());
        }
        boolean grounded = "LOCAL".equals(task.sourceMode());
        java.util.List<TrainingLocalContext.Evidence> dependencies = new java.util.ArrayList<>();
        java.util.List<TrainingLocalContext.Evidence> reuse = new java.util.ArrayList<>();
        if (grounded) {
            dependencies.addAll(local.orElseThrow().intentDependencies(task, row));
            dependencies.addAll(planService.requirePlanSource(task, task.activePlanVersion(), false));
            if (continuation.has("sourceDependencies"))
                dependencies.addAll(local.orElseThrow().revisionDependencies(task, continuation));
            if (related) {
                dependencies.addAll(local.orElseThrow().questionDependencies(task, turn));
                reuse.addAll(local.orElseThrow().verifyQuestionSource(task, turn.evidence()));
                if (turn.assessment() != null) {
                    JsonNode revision = TrainingLocalContext.effectiveRevision(turn);
                    dependencies.addAll(local.orElseThrow().revisionDependencies(task, revision));
                    reuse.addAll(local.orElseThrow().revisionEvidence(task, revision));
                    input.set("assessment", revision.path("assessment"));
                }
            }
        }
        input.put("sourceMode", row.actualSourceMode()).put("goal", task.trainingGoal());
        Runnable verifyBasis = () -> {
            if (!turn.equals(turns.findTurn(row.ownerUserId(), row.turnId()).orElseThrow()))
                throw TrainingPlanService.ineligible();
        };
        String scope =
                input.path("target").asText() + " " + input.path("objective").asText() + " "
                        + continuation.path("focus").asText() + " "
                        + input.path("question").path("question").asText();
        TrainingLocalContext.Context sources = grounded
                ? local.orElseThrow()
                        .dynamic(
                                context,
                                task,
                                CONTRACT,
                                input.toString(),
                                model,
                                TrainingBudget.Node.EXPLAINING,
                                reuse,
                                dependencies,
                                scope,
                                false,
                                current -> verifyBasis.run())
                : null;
        Runnable verify = verification(row, sources, dependencies, verifyBasis);
        JsonNode candidate = generate(
                context, grounded ? (ObjectNode) JSON.readTree(sources.input()) : input, verify, grounded, false);
        if (grounded && "INSUFFICIENT_EVIDENCE".equals(candidate.path("basis").asText())) {
            verify.run();
            dependencies.addAll(sources.evidence());
            sources = local.orElseThrow()
                    .dynamic(
                            context,
                            task,
                            CONTRACT,
                            input.toString(),
                            model,
                            TrainingBudget.Node.EXPLAINING,
                            sources.evidence(),
                            dependencies,
                            scope,
                            true,
                            current -> verifyBasis.run());
            verify = verification(row, sources, dependencies, verifyBasis);
            candidate = generate(context, (ObjectNode) JSON.readTree(sources.input()), verify, grounded, true);
        }
        Runnable finalVerify = verify;
        ObjectNode patch = JSON.createObjectNode();
        if (grounded) {
            if ("INSUFFICIENT_EVIDENCE".equals(candidate.path("basis").asText()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
            java.util.List<String> cited = new java.util.ArrayList<>();
            for (JsonNode ref : candidate.path("evidenceIds")) {
                if (!ref.isTextual() || cited.contains(ref.asText()) || !containsEvidence(sources, ref.asText()))
                    throw TrainingPlanService.ineligible();
                cited.add(ref.asText());
            }
            if (cited.isEmpty()
                    || !"LOCAL_EVIDENCE".equals(candidate.path("basis").asText()))
                throw TrainingPlanService.ineligible();
            patch.set("explanationEvidence", TrainingLocalContext.audit(sources, dependencies, cited));
        }
        patch.set("decisionContinuation", ((ObjectNode) continuation).deepCopy().put("status", "DELIVERED"));
        if (!related) {
            patch.putObject("explanation")
                    .put("schemaVersion", 1)
                    .put("content", candidate.path("content").asText())
                    .put("targetType", targetType)
                    .put("targetId", targetId);
            return new TrainingWorker.StepResult("FINISHED", patch.toString(), true, current -> finalVerify.run());
        }
        TrainingAnswerQualification.DeliveredContent contentKind = TrainingAnswerQualification.DeliveredContent.valueOf(
                candidate.path("contentKind").asText());
        if ("HINT".equals(action) && contentKind == TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION)
            contentKind = TrainingAnswerQualification.DeliveredContent.HINT;
        return new TrainingWorker.StepResult(
                "FINISHED",
                patch.toString(),
                true,
                current -> finalVerify.run(),
                contentKind,
                TrainingAnswerQualification.Impact.valueOf(
                        candidate.path("impact").asText()),
                candidate.path("content").asText());
    }

    private static JsonNode parse(TrainingModelGateway.Reply reply, boolean grounded) {
        reply.requireCompleted();
        try {
            JsonNode candidate = JSON.readTree(reply.text());
            if (!candidate.isObject()
                    || candidate.size() != (grounded ? 6 : 4)
                    || (grounded
                            && (!candidate.path("basis").isTextual()
                                    || !candidate.path("evidenceIds").isArray()))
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

    private Runnable verification(
            TrainingExecution row,
            TrainingLocalContext.Context sources,
            java.util.List<TrainingLocalContext.Evidence> dependencies,
            Runnable verifyBasis) {
        return () -> {
            verifyBasis.run();
            if (sources != null)
                local.orElseThrow()
                        .verify(
                                row,
                                sources.snapshot(),
                                java.util.stream.Stream.concat(dependencies.stream(), sources.evidence().stream())
                                        .toList(),
                                current -> verifyBasis.run());
        };
    }

    private JsonNode generate(
            TrainingWorker.ExecutionContext context,
            ObjectNode request,
            Runnable verify,
            boolean grounded,
            boolean supplemented) {
        TrainingModelGateway.Reply reply = model.call(
                context,
                TrainingBudget.Node.EXPLAINING,
                TrainingBudget.Attempt.NORMAL,
                CONTRACT,
                request.toString(),
                verify,
                supplemented);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    TrainingBudget.Node.EXPLAINING,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    request.toString(),
                    verify,
                    supplemented);
        JsonNode candidate;
        try {
            candidate = parse(reply, grounded);
        } catch (IllegalArgumentException invalid) {
            ObjectNode repair = JSON.createObjectNode().put("candidate", reply.text());
            repair.set("request", request);
            candidate = parse(
                    model.call(
                            context,
                            TrainingBudget.Node.EXPLAINING,
                            TrainingBudget.Attempt.STRUCTURE_REPAIR,
                            CONTRACT + "\n" + REPAIR,
                            repair.toString(),
                            verify,
                            supplemented),
                    grounded);
        }
        return candidate;
    }

    private static boolean containsEvidence(TrainingLocalContext.Context sources, String ref) {
        return sources.evidence().stream().anyMatch(item -> item.id().equals(ref));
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
