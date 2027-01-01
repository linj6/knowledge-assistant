package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 内部评估节点，生产装配由后续批次完成。 */
final class TrainingAssessingNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TrainingBudget.Node NODE = TrainingBudget.Node.ASSESSING;
    private static final String CONTRACT = prompt("training-assessing-v1");
    private static final String REPAIR = prompt("training-assessing-repair-v1");
    private final TrainingCheckpoint fence;
    private final TrainingAssessmentCheckpoint assessment;
    private final TrainingModelGateway model;

    private final TrainingTurnRepository turns;
    private final com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository executions;
    private final TrainingPlanRepository plans;
    private final TrainingMasteryRepository mastery;
    private final TrainingAnswerQualification qualifications;
    private final TransactionTemplate transaction;
    private final TrainingPlanService planService;
    private final Optional<TrainingLocalContext> local;

    TrainingAssessingNode(
            TrainingCheckpoint fence,
            TrainingAssessmentCheckpoint assessment,
            TrainingModelGateway model,
            TrainingTurnRepository turns,
            com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingMasteryRepository mastery,
            TrainingAnswerQualification qualifications,
            PlatformTransactionManager transactions,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local) {
        this.fence = fence;
        this.assessment = assessment;
        this.model = model;

        this.turns = turns;
        this.executions = executions;
        this.plans = plans;
        this.mastery = mastery;
        this.qualifications = qualifications;
        this.transaction = new TransactionTemplate(transactions);
        this.planService = planService;
        this.local = local;
    }

    private record Basis(
            TrainingTask task,
            TrainingTurn turn,
            TrainingKnowledgePoint point,
            TrainingMastery previous,
            TrainingAnswerQualification.Resolved qualification,
            List<TrainingTurn> history,
            List<TrainingLocalContext.Evidence> evidence,
            List<TrainingLocalContext.Evidence> dependencies,
            List<TrainingVerificationTargets.Target> targets) {}

    @Override
    public boolean supports(String action, String step) {
        return TrainingActionMatrix.assessing(action, step);
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep())
                && model.available()
                && TrainingActionMatrix.sources(row, local.isPresent());
    }

    private Basis read(TrainingExecution generation) {
        return transaction.execute(status -> {
            TrainingCheckpoint.Locked locked = fence.lock(generation).orElseThrow(TrainingPlanService::ineligible);
            TrainingTask task = locked.task();
            TrainingTurn turn = turns.findTurn(task.ownerUserId(), generation.turnId())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!turns.isCurrent(task, turn, TrainingTurnStatus.ANSWERED)
                    || !turns.canEvaluatePending(task.ownerUserId(), turn)) throw TrainingPlanService.ineligible();
            // 显式切回 LOCAL 后，发送及提交前仍核验原答、原题语义和实际继承的 Intent。
            String requestKind =
                    JSON.readTree(locked.execution().input()).path("kind").asText();
            if (java.util.Set.of("RETRY_ASSESSMENT_LOCAL", "RESUME_ASSESSMENT_LOCAL")
                    .contains(requestKind)) {
                if (!"LOCAL".equals(task.sourceMode())
                        || !"LOCAL".equals(generation.actualSourceMode())
                        || locked.execution().result() == null
                        || !JSON.readTree(locked.execution().result())
                                .path("requiresLocalAccess")
                                .isBoolean()
                        || !JSON.readTree(locked.execution().result())
                                .path("requiresLocalAccess")
                                .asBoolean()) throw TrainingPlanService.ineligible();
                TrainingGeneralAuthorization.requireAssessmentInput(executions, task, turn, plans, false);
                TrainingGeneralAuthorization.requireInheritedIntent(executions, turn, locked.execution());
            }
            List<TrainingLocalContext.Evidence> evidence = List.of();
            List<TrainingLocalContext.Evidence> dependencies = new ArrayList<>();
            if ("LOCAL".equals(task.sourceMode())
                    && ("LOCAL".equals(turn.actualSourceMode()) || "GENERAL".equals(turn.actualSourceMode()))) {
                dependencies.addAll(local.orElseThrow().intentDependencies(task, locked.execution()));
                dependencies.addAll(planService.requirePlanSource(task, turn.planVersion(), true));
                if (!Objects.equals(task.activePlanVersion(), turn.planVersion()))
                    dependencies.addAll(planService.requirePlanSource(task, task.activePlanVersion(), true));
                dependencies.addAll(
                        local.orElseThrow(TrainingPlanService::ineligible).questionDependencies(task, turn));
                if ("LOCAL".equals(turn.actualSourceMode()))
                    evidence = local.orElseThrow().verifyQuestionSource(task, turn.evidence());
                else if (!"GENERAL".equals(generation.actualSourceMode()))
                    throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
            } else if (!"GENERAL".equals(task.sourceMode()) || !"GENERAL".equals(turn.actualSourceMode())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
            }
            TrainingKnowledgePoint point = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                    .filter(row -> row.pointKey().equals(turn.pointKey())
                            && row.taskId().equals(task.id())
                            && row.planVersion().equals(task.activePlanVersion()))
                    .orElseThrow(TrainingPlanService::ineligible);
            if ("LOCAL".equals(task.sourceMode()) && "GENERAL".equals(generation.actualSourceMode())) {
                TrainingGeneralAuthorization.requireAssessmentScope(executions, task, turn, plans);
                TrainingGeneralAuthorization.requireInheritedIntent(executions, turn, locked.execution());
                if (locked.execution().result() == null
                        || !JSON.readTree(locked.execution().result())
                                .path("requiresLocalAccess")
                                .isBoolean()
                        || !JSON.readTree(locked.execution().result())
                                .path("requiresLocalAccess")
                                .asBoolean()) throw TrainingPlanService.ineligible();
                evidence = List.of();
            } else if (!task.sourceMode().equals(generation.actualSourceMode())) throw TrainingPlanService.ineligible();
            List<TrainingVerificationTargets.Target> targets =
                    TrainingVerificationTargets.read(turn, task.ownerUserId(), turns);
            if ("LOCAL".equals(task.sourceMode())) {
                for (TrainingVerificationTargets.Target target : targets) {
                    TrainingTurn source = turns.findTurn(task.ownerUserId(), target.sourceTurnId())
                            .orElseThrow(TrainingPlanService::ineligible);
                    dependencies.addAll(local.orElseThrow().questionDependencies(task, source));
                    dependencies.addAll(local.orElseThrow()
                            .revisionDependencies(task, TrainingLocalContext.effectiveRevision(source)));
                }
            }
            return new Basis(
                    task,
                    turn,
                    point,
                    mastery.findMastery(task.ownerUserId(), task.id(), turn.pointKey())
                            .orElse(null),
                    qualifications.resolve(task.ownerUserId(), turn),
                    turns.findTurnCandidates(task.ownerUserId(), task.id(), 0, task.lastInteractionSequence()).stream()
                            .filter(old -> old.pointKey().equals(turn.pointKey())
                                    && (old.planVersion().equals(point.planVersion())
                                            || planService.sameScope(task, old, point))
                                    && !old.id().equals(turn.id())
                                    && old.assessment() != null
                                    && TrainingAssessmentOutcome.effective(JSON.readTree(old.assessment())) != null)
                            .sorted(java.util.Comparator.comparing(TrainingTurn::lastInteractionSequence)
                                    .reversed())
                            .limit(5)
                            .toList(),
                    evidence,
                    TrainingLocalContext.distinctDependencies(dependencies),
                    targets);
        });
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution generation = context.generation();
        if (!supports(generation.action(), generation.currentStep())) throw TrainingPlanService.ineligible();
        Basis basis = read(generation);
        ObjectNode input = JSON.createObjectNode()
                .put("sourceMode", generation.actualSourceMode())
                .put("topic", basis.task().topic())
                .put("point", basis.point().title())
                .put("objective", basis.point().objective())
                .put("goal", basis.task().trainingGoal())
                .put("answer", basis.turn().userAnswer())
                .put(
                        "previousLevel",
                        basis.previous() == null
                                ? "UNASSESSED"
                                : basis.previous().masteryLevel());
        ObjectNode promptQuestion = (ObjectNode) JSON.readTree(basis.turn().question());
        promptQuestion.remove(java.util.List.of("evidenceIds", "verificationTargets"));
        input.set("question", promptQuestion);
        input.set("qualification", JSON.valueToTree(basis.qualification()));
        input.putArray("verificationTargets");
        for (TrainingVerificationTargets.Target target : basis.targets())
            input.withArray("verificationTargets")
                    .addObject()
                    .put("ref", target.ref())
                    .put("content", target.content())
                    .put("focus", target.focus());
        input.putArray("evidence");
        for (TrainingLocalContext.Evidence item : basis.evidence())
            input.withArray("evidence").addObject().put("id", item.id()).put("content", item.content());
        java.util.EnumSet<TrainingAssessmentCandidate.Action> possible =
                java.util.EnumSet.allOf(TrainingAssessmentCandidate.Action.class);
        long formal = turns.countFormalAssessments(
                basis.task().ownerUserId(), basis.task().id(), basis.point().pointKey());
        long limit = 8 + (basis.previous() == null ? 0 : basis.previous().additionalAssessmentAllowance());
        if (formal >= limit) {
            possible.remove(TrainingAssessmentCandidate.Action.FOLLOW_UP);
            possible.remove(TrainingAssessmentCandidate.Action.NEW_QUESTION);
        }
        input.set("allowedActions", JSON.valueToTree(possible));
        input.put("formalAssessments", formal).put("keyPoint", basis.point().isKeyPoint());
        input.putArray("recentAssessments");
        List<TrainingLocalContext.Evidence> weaknessSources = new ArrayList<>();
        if ("LOCAL".equals(generation.actualSourceMode()))
            input.set(
                    "weaknesses",
                    TrainingWeakness.authorized(
                            basis.previous(), basis.task(), turns, local.orElseThrow(), weaknessSources));
        else if ("GENERAL".equals(basis.task().sourceMode()))
            input.set("weaknesses", TrainingWeakness.candidates(basis.previous()));
        ObjectNode core = input.deepCopy();
        List<TrainingTurn> selected = new ArrayList<>();
        List<List<TrainingLocalContext.Evidence>> historySources = new ArrayList<>();
        for (TrainingTurn old : basis.history()) {
            if (old.assessment() == null) continue;
            tools.jackson.databind.JsonNode history = JSON.readTree(old.assessment());
            for (tools.jackson.databind.JsonNode revision : history.path("revisions")) {
                if (!revision.path("valid").asBoolean()
                        || !revision.path("revisionId")
                                .asText()
                                .equals(history.path("effectiveRevisionId").asText())) continue;
                List<TrainingLocalContext.Evidence> sources = List.of();
                if ("LOCAL".equals(basis.task().sourceMode())) {
                    try {
                        sources = transaction.execute(status -> {
                            fence.lock(generation).orElseThrow(TrainingPlanService::ineligible);
                            planService.requirePlanSource(basis.task(), old.planVersion(), true);
                            return local.orElseThrow().revisionDependencies(basis.task(), revision);
                        });
                    } catch (TrainingAdmission.Rejected unavailable) {
                        if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE)
                            throw unavailable;
                        continue;
                    }
                } else if (!"GENERAL".equals(old.actualSourceMode())
                        || !revision.path("sourceDependencies").isEmpty()) continue;
                selected.add(old);
                historySources.add(sources);
                ObjectNode summary = input.withArray("recentAssessments").addObject();
                summary.put("ref", "R" + input.path("recentAssessments").size());
                summary.set("result", revision.path("result"));
                if (revision.has("assessment")) summary.set("assessment", revision.path("assessment"));
                // 历史等级是当时的裁决，当前等级只来自已核验的 Mastery 投影。
                if (revision.has("blockingFindings"))
                    summary.set("blockingFindings", revision.path("blockingFindings"));
            }
        }
        trimRecentAssessments(input);
        List<TrainingLocalContext.Evidence> recentSources = new ArrayList<>();
        for (int index = 0; index < input.path("recentAssessments").size(); index++)
            recentSources.addAll(historySources.get(index));
        TrainingContextBuilder.Prepared prepared =
                context.prepare(NODE, CONTRACT, input, basis.point().pointKey(), basis.turn(), basis.dependencies());
        com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot snapshot =
                "LOCAL".equals(basis.task().sourceMode()) ? local.orElseThrow().snapshot(generation) : null;
        Runnable verify = () -> {
            if (snapshot != null) {
                local.orElseThrow().verify(generation, snapshot, basis.dependencies());
                local.orElseThrow().verify(generation, snapshot, weaknessSources);
                local.orElseThrow().verify(generation, snapshot, recentSources);
            }
            Basis current = read(generation);
            if (!Objects.equals(basis.turn(), current.turn())
                    || !Objects.equals(basis.point(), current.point())
                    || !Objects.equals(basis.previous(), current.previous())
                    || !Objects.equals(basis.qualification(), current.qualification())
                    || !Objects.equals(basis.history(), current.history())
                    || !basis.evidence().equals(current.evidence())
                    || !basis.dependencies().equals(current.dependencies())
                    || !basis.targets().equals(current.targets())) throw TrainingPlanService.ineligible();
        };
        // JSON 合法性与评价范围共同决定候选是否可提交，共享同一次有限修复额度。
        TrainingAssessmentCandidate candidate = assessCandidate(context, input, basis, verify, false);
        List<TrainingLocalContext.Evidence> injected = basis.evidence();
        List<TrainingLocalContext.Evidence> dependencies = new ArrayList<>(basis.dependencies());
        dependencies.addAll(weaknessSources);
        Runnable commitVerify = verify;
        TrainingLocalContext.Context actualSources =
                snapshot == null ? null : new TrainingLocalContext.Context(snapshot, injected, input.toString());
        if ("INSUFFICIENT_EVIDENCE"
                        .equals(candidate
                                .document()
                                .path("grounding")
                                .path("basis")
                                .asText())
                && "LOCAL".equals(generation.actualSourceMode())) {
            TrainingLocalContext service = local.orElseThrow();
            TrainingLocalContext.Context supplemented = service.dynamic(
                    context,
                    basis.task(),
                    CONTRACT,
                    core.toString(),
                    model,
                    NODE,
                    basis.evidence(),
                    basis.dependencies(),
                    basis.point().title() + " "
                            + JSON.readTree(basis.turn().question())
                                    .path("question")
                                    .asText() + " " + basis.point().objective() + " "
                            + promptQuestion.path("expectedKeyPoints").toString(),
                    true,
                    ignored -> verify.run());
            commitVerify = () -> {
                verify.run();
                service.verify(context.generation(), supplemented.snapshot(), supplemented.evidence());
            };
            ObjectNode payload = (ObjectNode) JSON.readTree(supplemented.input());
            payload.set("recentAssessments", input.path("recentAssessments").deepCopy());
            trimRecentAssessments(payload);
            recentSources.clear();
            for (int index = 0; index < payload.path("recentAssessments").size(); index++)
                recentSources.addAll(historySources.get(index));
            input.set("recentAssessments", payload.path("recentAssessments"));
            prepared = context.prepare(
                    NODE, CONTRACT, payload, basis.point().pointKey(), basis.turn(), basis.dependencies());
            candidate = assessCandidate(context, payload, basis, commitVerify, true);
            actualSources = supplemented;
            injected = supplemented.evidence();
            dependencies.addAll(injected);
        }
        dependencies.addAll(recentSources);
        dependencies.addAll(prepared.sources());
        requireGrounding(candidate, injected);
        Runnable finalVerify = commitVerify;
        TrainingAssessmentOutcome.Result result = TrainingAssessmentOutcome.decide(
                basis.task(),
                basis.turn(),
                basis.previous(),
                basis.qualification(),
                candidate,
                TrainingLocalContext.distinctDependencies(dependencies),
                TrainingVerificationTargets.resolve(basis.targets(), candidate, basis.qualification()));
        String storedAssessment = result.assessment();
        ObjectNode document = (ObjectNode) JSON.readTree(storedAssessment);
        ((ObjectNode) document.path("revisions").get(0)).put("actualSourceMode", generation.actualSourceMode());
        ObjectNode stored = (ObjectNode) document.path("revisions").get(0);
        ObjectNode consumed = stored.putObject("assessmentDependencies").put("schemaVersion", 1);
        consumed.putArray("content");
        consumed.putArray("injected");
        java.util.Set<String> used = new java.util.HashSet<>();
        for (tools.jackson.databind.JsonNode ref : candidate.document().path("contentRefs")) used.add(ref.asText());
        int remaining = input.path("recentAssessments").size();
        for (TrainingTurn old : selected) {
            if (remaining == 0) break;
            tools.jackson.databind.JsonNode effective =
                    TrainingAssessmentOutcome.effective(JSON.readTree(old.assessment()));
            if (effective == null) throw TrainingPlanService.ineligible();
            String ref = "R" + (input.path("recentAssessments").size() - remaining + 1);
            ObjectNode dependency = consumed.withArray("injected")
                    .addObject()
                    .put("turnId", old.id().toString())
                    .put("revisionId", effective.path("revisionId").asText());
            if (!candidate.document().has("contentRefs") || used.remove(ref))
                consumed.withArray("content").add(dependency.deepCopy());
            remaining--;
        }
        if (!used.isEmpty()) throw TrainingAssessmentCandidate.invalid();
        prepared.record(consumed);
        if (basis.turn().evidence() != null) {
            for (var ref : JSON.readTree(basis.turn().evidence()).path("contextRevisions"))
                if (!consumed.withArray("content").values().contains(ref))
                    consumed.withArray("content").add(ref);
        }
        for (var dependency : prepared.revisions()) {
            if (!consumed.withArray("content").values().contains(dependency))
                consumed.withArray("content").add(dependency);
        }
        if (basis.previous() != null
                && JSON.readTree(basis.previous().effectiveBasis())
                        .path("items")
                        .isArray())
            consumed.set(
                    "mastery", JSON.readTree(basis.previous().effectiveBasis()).path("items"));
        if (actualSources != null) {
            List<String> cited = new ArrayList<>();
            candidate.document().path("grounding").path("evidenceIds").forEach(ref -> cited.add(ref.asText()));
            ((ObjectNode) document.path("revisions").get(0))
                    .set("evidenceAudit", TrainingLocalContext.audit(actualSources, dependencies, cited));
        }
        storedAssessment = document.toString();
        return assessment.assessed(
                generation,
                basis.turn(),
                result.revisionId(),
                storedAssessment,
                basis.previous(),
                result.mastery(),
                task -> finalVerify.run());
    }

    static void requireGrounding(TrainingAssessmentCandidate candidate, List<TrainingLocalContext.Evidence> evidence) {
        TrainingGrounding.require(
                candidate.document().path("grounding"),
                evidence.stream().map(TrainingLocalContext.Evidence::id).toList(),
                evidence.isEmpty());
    }

    private void trimRecentAssessments(ObjectNode input) {
        while (!model.fits(NODE, CONTRACT, input.toString())
                && !input.path("recentAssessments").isEmpty())
            input.withArray("recentAssessments")
                    .remove(input.path("recentAssessments").size() - 1);
    }

    private TrainingAssessmentCandidate assessCandidate(
            TrainingWorker.ExecutionContext context,
            ObjectNode input,
            Basis basis,
            Runnable verify,
            boolean supplemented) {
        String raw;
        TrainingModelGateway.Reply reply = model.call(
                context, NODE, TrainingBudget.Attempt.NORMAL, CONTRACT, input.toString(), verify, supplemented);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    NODE,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    input.toString(),
                    verify,
                    supplemented);
        reply.requireCompleted();
        raw = reply.text();
        try {
            return validated(raw, basis);
        } catch (IllegalArgumentException malformed) {
            ObjectNode repair = JSON.createObjectNode().put("candidate", raw);
            repair.set("request", input);
            TrainingModelGateway.Reply repaired = model.call(
                    context,
                    NODE,
                    TrainingBudget.Attempt.STRUCTURE_REPAIR,
                    CONTRACT + "\n" + REPAIR,
                    repair.toString(),
                    verify,
                    supplemented);
            repaired.requireCompleted();
            return validated(repaired.text(), basis);
        }
    }

    private static TrainingAssessmentCandidate validated(String raw, Basis basis) {
        TrainingAssessmentCandidate candidate =
                parse(new TrainingModelGateway.Reply(raw, "stop", null), basis.qualification());
        if (TrainingAssessmentCandidate.valid(candidate.outcome(), basis.qualification())) {
            ObjectNode probe = JSON.createObjectNode()
                    .put("result", candidate.outcome().name())
                    .put("independentPositiveEvidence", candidate.independentPositive(basis.qualification()));
            probe.set("weaknessSuggestions", candidate.document().path("weaknessSuggestions"));
            TrainingWeakness.apply(basis.previous(), probe);
        }
        candidate.requireFindingScope(
                JSON.readTree(basis.turn().question()), basis.point().objective());
        return candidate;
    }

    private static TrainingAssessmentCandidate parse(
            TrainingModelGateway.Reply reply, TrainingAnswerQualification.Resolved qualification) {
        reply.requireCompleted();
        if (reply.text() == null || reply.text().isBlank()) throw TrainingAssessmentCandidate.invalid();
        return TrainingAssessmentCandidate.parse(reply.text(), qualification);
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
