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
    private final com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository mastery;
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository plans;
    private final TrainingPlanService planService;
    private final java.util.Optional<TrainingLocalContext> local;

    TrainingExplainingNode(
            TrainingModelGateway model,
            com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository mastery,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            java.util.Optional<TrainingLocalContext> local) {
        this.model = model;
        this.mastery = mastery;
        this.tasks = tasks;
        this.turns = turns;
        this.plans = plans;
        this.planService = planService;
        this.local = local;
    }

    @Override
    public boolean supports(String action, String step) {
        return TrainingActionMatrix.explaining(action, step);
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep())
                && model.available()
                && TrainingActionMatrix.sources(row, local.isPresent())
                && TrainingActionMatrix.pendingDecision(row);
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution row = context.generation();
        TrainingTask task = tasks.findTask(row.ownerUserId(), row.taskId()).orElseThrow();
        TrainingTurn turn = row.turnId() == null
                ? null
                : turns.findTurn(row.ownerUserId(), row.turnId()).orElseThrow();
        JsonNode continuation = JSON.readTree(row.result()).path("decisionContinuation");
        if (!supports(row)
                || !task.sourceMode().equals(row.actualSourceMode())
                || !java.util.Objects.equals(turns.currentTurnId(task), row.turnId())
                || (turn != null
                        && (!("LOCAL".equals(task.sourceMode()) && "GENERAL".equals(turn.actualSourceMode()))
                                        && !task.sourceMode().equals(turn.actualSourceMode())
                                || !turns.isCurrent(task, turn, turn.status())))
                || !"PENDING".equals(continuation.path("status").asText())) throw TrainingPlanService.ineligible();
        String action = continuation.path("action").asText();
        ObjectNode input = JSON.createObjectNode()
                .put("focus", continuation.path("focus").asText())
                .put("action", action);
        String targetType = continuation.path("targetType").asText();
        long targetId = continuation.path("targetId").asLong();
        TrainingTurn targetTurn = "TURN".equals(targetType)
                ? turns.findTurn(row.ownerUserId(), targetId)
                        .filter(item -> task.id().equals(item.taskId())
                                && (task.sourceMode().equals(item.actualSourceMode())
                                        || "LOCAL".equals(task.sourceMode())
                                                && "GENERAL".equals(item.actualSourceMode())))
                        .orElseThrow(TrainingPlanService::ineligible)
                : turn;
        boolean related;
        com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint targetPoint = null;
        if ("TURN".equals(targetType)) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint point = plans.findKnowledgePoint(
                            task.ownerUserId(), targetTurn.pointId())
                    .filter(item -> task.id().equals(item.taskId())
                            && targetTurn.planVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            targetPoint = point;
            input.put("target", point.title()).put("objective", point.objective());
            related = targetTurn.equals(turn);
        } else if ("KNOWLEDGE_POINT".equals(targetType)) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint point = plans.findKnowledgePoint(
                            task.ownerUserId(), targetId)
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            targetPoint = point;
            input.put("target", point.title()).put("objective", point.objective());
            related = turn != null && point.pointKey().equals(turn.pointKey());
        } else if ("MODULE".equals(targetType)) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingModule module = plans.findModule(
                            task.ownerUserId(), targetId)
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            input.put("target", module.title()).put("objective", module.description());
            related = turn != null && module.id().equals(task.currentModuleId());
        } else {
            com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint point = plans.findKnowledgePoint(
                            task.ownerUserId(), task.currentPointId())
                    .filter(item -> task.id().equals(item.taskId())
                            && task.activePlanVersion().equals(item.planVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            targetPoint = point;
            input.put("target", point.title()).put("objective", point.objective());
            related = turn != null;
        }
        if ("HINT".equals(action) && !related) throw TrainingPlanService.ineligible();
        boolean includesTurn = related || "TURN".equals(targetType);
        if (includesTurn) {
            ObjectNode promptQuestion = (ObjectNode) JSON.readTree(targetTurn.question());
            promptQuestion.remove(java.util.List.of("evidenceIds", "verificationTargets"));
            input.set("question", promptQuestion);
            input.put("answer", targetTurn.userAnswer());
        }
        boolean localTask = "LOCAL".equals(task.sourceMode());
        boolean general = targetPoint != null
                && targetPoint.id().equals(task.currentPointId())
                && planService.general(task, targetPoint);
        boolean grounded = localTask && !general;
        if (localTask && includesTurn && "GENERAL".equals(targetTurn.actualSourceMode()) && !general)
            throw TrainingPlanService.ineligible();
        java.util.List<TrainingLocalContext.Evidence> dependencies = new java.util.ArrayList<>();
        java.util.List<TrainingLocalContext.Evidence> reuse = new java.util.ArrayList<>();
        JsonNode targetRevision = null;
        if (localTask) {
            dependencies.addAll(local.orElseThrow().intentDependencies(task, row));
            dependencies.addAll(planService.requirePlanSource(task, task.activePlanVersion(), false));
            if (continuation.has("sourceDependencies"))
                dependencies.addAll(local.orElseThrow().revisionDependencies(task, continuation));
            if (includesTurn) {
                if (!targetTurn.planVersion().equals(task.activePlanVersion()))
                    dependencies.addAll(planService.requirePlanSource(task, targetTurn.planVersion(), false));
                dependencies.addAll(local.orElseThrow().questionDependencies(task, targetTurn));
                if (grounded) reuse.addAll(local.orElseThrow().verifyQuestionSource(task, targetTurn.evidence()));
                if (targetTurn.assessment() != null) {
                    targetRevision = TrainingLocalContext.effectiveRevision(targetTurn);
                    dependencies.addAll(local.orElseThrow().revisionDependencies(task, targetRevision));
                    reuse.addAll(local.orElseThrow().revisionEvidence(task, targetRevision));
                    input.set("assessment", targetRevision.path("assessment"));
                }
            }
        }
        com.lnjecit.knowledge.assistant.training.entity.TrainingMastery previous =
                includesTurn && !"HINT".equals(action)
                        ? mastery.findMastery(task.ownerUserId(), task.id(), targetTurn.pointKey())
                                .orElse(null)
                        : null;
        if (previous != null)
            input.set(
                    "weaknesses",
                    localTask
                            ? TrainingWeakness.authorized(previous, task, turns, local.orElseThrow(), dependencies)
                            : TrainingWeakness.candidates(previous));
        input.put("sourceMode", general ? "GENERAL" : row.actualSourceMode()).put("goal", task.trainingGoal());
        java.util.UUID pointKey = targetPoint == null ? null : targetPoint.pointKey();
        context.addMastery(input, pointKey);
        Runnable verifyBasis = () -> {
            if (general
                    && !planService.general(
                            task,
                            plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                                    .orElseThrow())) throw TrainingPlanService.ineligible();
            if ((turn != null
                            && !turn.equals(
                                    turns.findTurn(row.ownerUserId(), turn.id()).orElseThrow()))
                    || (includesTurn
                            && !targetTurn.equals(turns.findTurn(row.ownerUserId(), targetTurn.id())
                                    .orElseThrow()))) throw TrainingPlanService.ineligible();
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
        ObjectNode payload = grounded ? (ObjectNode) JSON.readTree(sources.input()) : input;
        TrainingContextBuilder.Prepared prepared = context.prepare(
                TrainingBudget.Node.EXPLAINING,
                CONTRACT,
                payload,
                pointKey,
                includesTurn ? targetTurn : null,
                java.util.List.copyOf(dependencies));

        Runnable verify = verification(row, sources, dependencies, verifyBasis);
        JsonNode candidate = generate(context, payload, verify, grounded, false);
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
            payload = (ObjectNode) JSON.readTree(sources.input());
            prepared = context.prepare(
                    TrainingBudget.Node.EXPLAINING,
                    CONTRACT,
                    payload,
                    pointKey,
                    includesTurn ? targetTurn : null,
                    java.util.List.copyOf(dependencies));

            verify = verification(row, sources, dependencies, verifyBasis);
            candidate = generate(context, payload, verify, grounded, true);
        }
        dependencies.addAll(prepared.sources());
        Runnable finalVerify = verify;
        ObjectNode patch = JSON.createObjectNode();
        if (grounded) {
            if ("INSUFFICIENT_EVIDENCE".equals(candidate.path("basis").asText()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
            TrainingGrounding.require(
                    candidate,
                    sources.evidence().stream()
                            .map(TrainingLocalContext.Evidence::id)
                            .toList(),
                    false);
            java.util.List<String> cited = new java.util.ArrayList<>();
            for (JsonNode ref : candidate.path("evidenceIds")) {
                if (!ref.isTextual() || cited.contains(ref.asText()) || !containsEvidence(sources, ref.asText()))
                    throw TrainingPlanService.ineligible();
                cited.add(ref.asText());
            }
            if (cited.isEmpty()
                    || !"LOCAL_EVIDENCE".equals(candidate.path("basis").asText()))
                throw TrainingPlanService.ineligible();
            ObjectNode audit = TrainingLocalContext.audit(sources, dependencies, cited);
            if (candidate.has("claims")) audit.set("claims", candidate.path("claims"));
            // 显式讲解直接读取目标评价，当前轮次不会再次进入相关历史。
            java.util.Set<JsonNode> revisions = new java.util.LinkedHashSet<>(prepared.revisions());
            if (continuation.hasNonNull("sourceRevisionId"))
                revisions.add(JSON.createObjectNode()
                        .put("turnId", continuation.path("sourceTurnId").asText())
                        .put("revisionId", continuation.path("sourceRevisionId").asText()));
            if (includesTurn)
                JSON.readTree(targetTurn.evidence()).path("contextRevisions").forEach(revisions::add);
            if (targetRevision != null && targetRevision.path("valid").asBoolean()) {
                revisions.add(JSON.createObjectNode()
                        .put("turnId", targetTurn.id().toString())
                        .put("revisionId", targetRevision.path("revisionId").asText()));
                targetRevision.path("assessmentDependencies").path("content").forEach(revisions::add);
            }
            prepared = new TrainingContextBuilder.Prepared(
                    prepared.sources(), java.util.List.copyOf(revisions), prepared.summaryVersion(), prepared.verify());
            prepared.record(audit);
            patch.set("explanationEvidence", audit);
        }
        if (general) {
            ObjectNode audit = patch.putObject("explanationEvidence")
                    .put("schemaVersion", 1)
                    .put("actualSourceMode", "GENERAL");
            audit.putArray("actualEvidence");
            audit.set("sourceDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(dependencies)));
            prepared.record(audit);
            patch.put("deliveredSourceMode", "GENERAL");
        }
        prepared.record(patch);
        patch.set("decisionContinuation", ((ObjectNode) continuation).deepCopy().put("status", "DELIVERED"));
        JsonNode refs = candidate.path("explainedWeaknessRefs");
        String projection = null;
        if (!refs.isMissingNode() && !refs.isEmpty()) {
            if (previous == null
                    || !"RELATED_EXPLANATION"
                                    .equals(candidate.path("contentKind").asText())
                            && !"COMPLETE_ANSWER"
                                    .equals(candidate.path("contentKind").asText()))
                throw TrainingPlanService.ineligible();
            projection = TrainingWeakness.explained(previous, refs);
            patch.putObject("weaknessExplanation")
                    .put("schemaVersion", 1)
                    .put("pointKey", targetTurn.pointKey().toString())
                    .set("refs", refs);
        }
        String updated = projection;
        java.util.function.Consumer<TrainingTask> write = current -> {
            finalVerify.run();
            if (general) local.orElseThrow().revisionDependencies(current, patch.path("explanationEvidence"));
            if (updated != null) {
                if (!mastery.findMastery(current.ownerUserId(), current.id(), previous.pointKey())
                        .filter(previous::equals)
                        .isPresent()) throw TrainingPlanService.ineligible();
                mastery.updateWeaknesses(previous, updated);
                tasks.advanceOutcome(current);
            }
        };
        if (!related) {
            ObjectNode explanation = patch.putObject("explanation")
                    .put("schemaVersion", 1)
                    .put("content", candidate.path("content").asText())
                    .put("targetType", targetType)
                    .put("targetId", targetId);
            if (targetPoint != null)
                explanation
                        .put("pointKey", targetPoint.pointKey().toString())
                        .put("planVersion", targetPoint.planVersion());
            return new TrainingWorker.StepResult("FINISHED", patch.toString(), true, write);
        }
        TrainingAnswerQualification.DeliveredContent contentKind = TrainingAnswerQualification.DeliveredContent.valueOf(
                candidate.path("contentKind").asText());
        if ("HINT".equals(action) && contentKind == TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION)
            contentKind = TrainingAnswerQualification.DeliveredContent.HINT;
        return new TrainingWorker.StepResult(
                "FINISHED",
                patch.toString(),
                true,
                write,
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
                    || candidate.size()
                            != (grounded ? 6 : 4)
                                    + (candidate.has("explainedWeaknessRefs") ? 1 : 0)
                                    + (grounded && candidate.has("claims") ? 1 : 0)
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
            if (candidate.has("explainedWeaknessRefs")) {
                JsonNode refs = candidate.path("explainedWeaknessRefs");
                if (!refs.isArray()) throw new IllegalArgumentException("INVALID_EXPLANATION");
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (JsonNode ref : refs)
                    if (!ref.isTextual() || !seen.add(ref.asText()))
                        throw new IllegalArgumentException("INVALID_EXPLANATION");
            }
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
