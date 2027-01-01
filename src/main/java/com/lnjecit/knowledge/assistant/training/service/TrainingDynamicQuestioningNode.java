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
    private final TrainingPlanService plans;
    private final java.util.Optional<TrainingLocalContext> local;

    TrainingDynamicQuestioningNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingQuestionCheckpoint questions,
            TrainingPlanService plans,
            java.util.Optional<TrainingLocalContext> local) {
        this.model = model;
        this.tasks = tasks;
        this.turns = turns;
        this.executions = executions;
        this.questions = questions;
        this.plans = plans;
        this.local = local;
    }

    @Override
    public boolean supports(String action, String step) {
        return TrainingActionMatrix.questioning(action, step);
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
                || !task.sourceMode().equals(generation.actualSourceMode())) throw TrainingPlanService.ineligible();
        TrainingQuestionCheckpoint.Position position = questions.position(task);
        JsonNode originalRevision = original == null ? null : questionRevision(original, continuation);
        List<TrainingTurn> history =
                turns.findTurnCandidates(task.ownerUserId(), task.id(), 0, task.lastInteractionSequence());
        boolean localTask = "LOCAL".equals(task.sourceMode());
        boolean general = questions.general(task, position.point());
        boolean grounded = localTask && !general;
        List<TrainingTurn> scoped = history.stream()
                .filter(turn -> turn.pointKey().equals(position.point().pointKey())
                        && plans.sameScope(task, turn, position.point())
                        && (turn.assessment() == null
                                || TrainingAssessmentOutcome.effective(JSON.readTree(turn.assessment())) != null))
                .toList();
        java.util.Map<Long, List<TrainingLocalContext.Evidence>> related =
                localTask ? local.orElseThrow().relatedSources(generation, task, scoped, plans) : java.util.Map.of();
        List<TrainingTurn> eligible = scoped.stream()
                .filter(turn -> localTask ? related.containsKey(turn.id()) : "GENERAL".equals(turn.actualSourceMode()))
                .toList();
        // 续步绑定的当前轮次必须仍适用。无效评价的新题续步仅承接原题和裁决。
        if (!advance && !plans.sameScope(task, original, position.point())) throw TrainingPlanService.ineligible();
        if (!advance && originalRevision != null && !eligible.contains(original)) {
            if (grounded) throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            throw TrainingPlanService.ineligible();
        }
        TrainingTurn basis = advance
                ? eligible.stream()
                        .filter(turn -> turn.assessment() != null)
                        .max(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence))
                        .orElse(null)
                : original;
        // 解除事实按完整有效历史计算。来源或语义变化只限制模型消费，不能重新激活已解除的阻塞。
        List<TrainingVerificationTargets.Target> targets =
                basis == null ? List.of() : TrainingVerificationTargets.active(history, basis, basis.assessment());
        java.util.Set<Long> eligibleTurnIds =
                eligible.stream().map(TrainingTurn::id).collect(java.util.stream.Collectors.toSet());
        ObjectNode input = JSON.createObjectNode()
                .put("point", position.point().title())
                .put("objective", position.point().objective())
                .put("difficulty", continuation.path("difficulty").asText())
                .put("focus", continuation.path("focus").asText())
                .put("mode", continuation.path("action").asText());
        List<TrainingLocalContext.Evidence> dependencies = new ArrayList<>();
        List<TrainingLocalContext.Evidence> reuse = new ArrayList<>();
        if (localTask) {
            dependencies.addAll(local.orElseThrow().intentDependencies(task, generation));
            dependencies.addAll(plans.requirePlanSource(task, task.activePlanVersion(), false));
            if (continuation.has("sourceDependencies"))
                dependencies.addAll(local.orElseThrow().revisionDependencies(task, continuation));
            if (original != null) {
                dependencies.addAll(local.orElseThrow().questionDependencies(task, original));
                if (originalRevision != null)
                    dependencies.addAll(local.orElseThrow().revisionDependencies(task, originalRevision));
            }
            TrainingTurn source = basis == null
                    ? eligible.stream()
                            .max(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence))
                            .orElse(null)
                    : basis;
            if (source != null) {
                if (advance) dependencies.addAll(related.get(source.id()));
                if (grounded && "LOCAL".equals(source.actualSourceMode()))
                    reuse.addAll(local.orElseThrow().verifyQuestionSource(task, source.evidence()));
                JsonNode revision = advance && source.assessment() != null
                        ? TrainingLocalContext.effectiveRevision(source)
                        : originalRevision;
                if (revision != null) reuse.addAll(local.orElseThrow().revisionEvidence(task, revision));
            }
        }
        input.put("sourceMode", general ? "GENERAL" : generation.actualSourceMode())
                .put("goal", task.trainingGoal());
        if (!advance && original != null) {
            ObjectNode promptQuestion = (ObjectNode) JSON.readTree(original.question());
            promptQuestion.remove(java.util.List.of("evidenceIds", "verificationTargets"));
            input.set("question", promptQuestion);
            input.put("answer", original.userAnswer());
            if (originalRevision != null) input.set("assessment", originalRevision.path("assessment"));
        }
        List<TrainingVerificationTargets.Target> candidates = new ArrayList<>();
        for (TrainingVerificationTargets.Target target : targets) {
            if (!eligibleTurnIds.contains(target.sourceTurnId())) continue;
            if (candidates.size() == 8) break;
            if (localTask) dependencies.addAll(related.get(target.sourceTurnId()));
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
        context.addMastery(input, position.point().pointKey());
        Runnable verifyBasis = () -> {
            if (general && !questions.general(task, position.point())) throw TrainingPlanService.ineligible();
            TrainingTask current = tasks.findTask(task.ownerUserId(), task.id()).orElseThrow();
            if (!Objects.equals(current.stateVersion(), task.stateVersion())
                    || !history.equals(turns.findTurnCandidates(
                            current.ownerUserId(), current.id(), 0, current.lastInteractionSequence())))
                throw TrainingPlanService.ineligible();
        };
        TrainingLocalContext.Context sources = grounded
                ? local.orElseThrow()
                        .dynamic(
                                context,
                                task,
                                CONTRACT,
                                input.toString(),
                                model,
                                TrainingBudget.Node.QUESTIONING,
                                reuse,
                                dependencies,
                                position.point().title() + " "
                                        + position.point().objective() + " "
                                        + continuation.path("focus").asText(),
                                false,
                                current -> verifyBasis.run())
                : null;
        ObjectNode payload = grounded ? (ObjectNode) JSON.readTree(sources.input()) : input;
        TrainingContextBuilder.Prepared prepared = context.prepare(
                TrainingBudget.Node.QUESTIONING,
                CONTRACT,
                payload,
                position.point().pointKey(),
                advance ? null : original,
                List.copyOf(dependencies));

        Runnable verify = verification(generation, sources, dependencies, verifyBasis);
        TrainingQuestionCandidate candidate = generate(context, payload, verify, false);
        if (grounded && candidate.evidenceIds().isEmpty()) {
            verify.run();
            dependencies.addAll(sources.evidence());
            sources = local.orElseThrow()
                    .dynamic(
                            context,
                            task,
                            CONTRACT,
                            input.toString(),
                            model,
                            TrainingBudget.Node.QUESTIONING,
                            sources.evidence(),
                            dependencies,
                            position.point().title() + " " + position.point().objective() + " "
                                    + continuation.path("focus").asText(),
                            true,
                            current -> verifyBasis.run());
            payload = (ObjectNode) JSON.readTree(sources.input());
            prepared = context.prepare(
                    TrainingBudget.Node.QUESTIONING,
                    CONTRACT,
                    payload,
                    position.point().pointKey(),
                    advance ? null : original,
                    List.copyOf(dependencies));

            verify = verification(generation, sources, dependencies, verifyBasis);
            candidate = generate(context, payload, verify, true);
        }
        dependencies.addAll(prepared.sources());
        Runnable finalVerify = verify;
        if (grounded && candidate.evidenceIds().isEmpty())
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
        candidate.requireEvidence(sources);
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
        question.set("evidenceIds", JSON.valueToTree(candidate.evidenceIds()));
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
        ObjectNode audit = grounded
                ? TrainingLocalContext.audit(sources, dependencies, candidate.evidenceIds())
                : JSON.createObjectNode().put("schemaVersion", 1);
        if (!grounded) audit.putArray("actualEvidence");
        if (general) {
            audit.put("actualSourceMode", "GENERAL");
            audit.set("sourceDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(dependencies)));
        }
        prepared.record(audit);
        if (candidate.claims() != null) audit.set("claims", candidate.claims());
        for (TrainingVerificationTargets.Target target : candidates) {
            ObjectNode ref = JSON.createObjectNode()
                    .put("turnId", Long.toString(target.sourceTurnId()))
                    .put("revisionId", target.sourceRevisionId());
            if (!audit.withArray("contextRevisions").values().contains(ref))
                audit.withArray("contextRevisions").add(ref);
        }
        if (originalRevision != null && originalRevision.path("valid").asBoolean()) {
            ObjectNode ref = JSON.createObjectNode()
                    .put("turnId", original.id().toString())
                    .put("revisionId", originalRevision.path("revisionId").asText());
            if (!audit.withArray("contextRevisions").values().contains(ref))
                audit.withArray("contextRevisions").add(ref);
        }
        if (!advance && original != null && original.evidence() != null) {
            for (JsonNode ref : JSON.readTree(original.evidence()).path("contextRevisions"))
                if (!audit.withArray("contextRevisions").values().contains(ref))
                    audit.withArray("contextRevisions").add(ref);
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
                general ? "GENERAL" : generation.actualSourceMode(),
                question.toString(),
                null,
                null,
                null,
                null,
                null,
                audit.toString(),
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
            finalVerify.run();
            result.write().accept(current);
        });
    }

    private static JsonNode questionRevision(TrainingTurn original, JsonNode continuation) {
        if (!"NEW_QUESTION".equals(continuation.path("action").asText()))
            return TrainingLocalContext.effectiveRevision(original);
        if (original.assessment() == null) throw TrainingPlanService.ineligible();
        JsonNode document = JSON.readTree(original.assessment());
        JsonNode effective = TrainingAssessmentOutcome.effective(document);
        if (effective != null) return effective;

        // 无效内容评价只提供已裁决的新题控制信息。历史失效的有效评价不能借此恢复续步。
        JsonNode revisions = document.path("revisions");
        if (!revisions.isArray() || revisions.size() != 1) throw TrainingPlanService.ineligible();
        JsonNode revision = revisions.get(0);
        JsonNode decision = revision.path("decision");
        if (!revision.path("valid").isBoolean()
                || revision.path("valid").booleanValue()
                || !java.util.Set.of("INSUFFICIENT", "ANSWER_EXPOSED", "LEGACY_UNKNOWN")
                        .contains(revision.path("validityReason").asText())
                || !original.id().toString().equals(revision.path("turnId").asText())
                || !original.pointKey()
                        .toString()
                        .equals(revision.path("pointKey").asText())
                || !revision.path("revisionId").isTextual()
                || !revision.path("revisionId").equals(continuation.path("sourceRevisionId"))
                || !"NEW_QUESTION".equals(decision.path("appliedAction").asText())
                || !decision.path("focus").equals(continuation.path("focus"))
                || !decision.path("difficulty").equals(continuation.path("difficulty"))
                || !revision.path("sourceDependencies").isArray()
                || !revision.path("sourceDependencies").equals(continuation.path("sourceDependencies")))
            throw TrainingPlanService.ineligible();
        return null;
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

    private TrainingQuestionCandidate generate(
            TrainingWorker.ExecutionContext context, ObjectNode request, Runnable verify, boolean supplemented) {
        TrainingModelGateway.Reply reply = model.call(
                context,
                TrainingBudget.Node.QUESTIONING,
                TrainingBudget.Attempt.NORMAL,
                CONTRACT,
                request.toString(),
                verify,
                supplemented);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    TrainingBudget.Node.QUESTIONING,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    request.toString(),
                    verify,
                    supplemented);
        TrainingQuestionCandidate candidate;
        try {
            reply.requireCompleted();
            candidate = TrainingQuestionCandidate.parse(reply.text(), 2);
        } catch (IllegalArgumentException invalid) {
            ObjectNode repair = JSON.createObjectNode().put("candidate", reply.text());
            repair.set("request", request);
            reply = model.call(
                    context,
                    TrainingBudget.Node.QUESTIONING,
                    TrainingBudget.Attempt.STRUCTURE_REPAIR,
                    CONTRACT + "\n" + REPAIR,
                    repair.toString(),
                    verify,
                    supplemented);
            reply.requireCompleted();
            candidate = TrainingQuestionCandidate.parse(reply.text(), 2);
        }
        return candidate;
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
