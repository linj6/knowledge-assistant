package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 历史核查只消费真实答卷。所有模型判断完成后才向 Checkpoint 交付整组写入。 */
final class TrainingHistoricalAssessmentNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final TrainingCheckpoint checkpoint;
    private final TrainingModelGateway model;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionRepository executions;
    private final TrainingPlanRepository plans;
    private final TrainingMasteryRepository mastery;
    private final TrainingAnswerQualification qualifications;
    private final TrainingTaskRepository tasks;
    private final TrainingPlanService planService;
    private final Optional<TrainingLocalContext> local;
    private final TransactionTemplate transaction;
    private final TrainingPendingQueue queue;

    TrainingHistoricalAssessmentNode(
            TrainingCheckpoint checkpoint,
            TrainingModelGateway model,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingMasteryRepository mastery,
            TrainingAnswerQualification qualifications,
            TrainingTaskRepository tasks,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local,
            PlatformTransactionManager manager,
            TrainingPendingQueue queue) {
        this.checkpoint = checkpoint;
        this.model = model;
        this.turns = turns;
        this.executions = executions;
        this.plans = plans;
        this.mastery = mastery;
        this.qualifications = qualifications;
        this.tasks = tasks;
        this.planService = planService;
        this.local = local;
        this.transaction = new TransactionTemplate(manager);
        this.queue = queue;
    }

    @Override
    public boolean supports(String action, String step) {
        return TrainingActionMatrix.reviewing(action, step);
    }

    @Override
    public boolean supports(TrainingExecution row) {
        return supports(row.action(), row.currentStep())
                && model.available()
                && TrainingActionMatrix.sources(row, local.isPresent());
    }

    private record Item(
            TrainingTurn turn,
            JsonNode revision,
            long originalSequence,
            TrainingKnowledgePoint point,
            TrainingAnswerQualification.Resolved qualification) {
        String id() {
            return revision.path("revisionId").asText();
        }
    }

    private record Basis(
            TrainingTask task,
            TrainingExecution receipt,
            List<Item> items,
            Map<UUID, TrainingMastery> previous,
            List<TrainingExecution> events,
            List<TrainingExecution> pending) {}

    private Basis read(TrainingExecution generation) {
        return transaction.execute(status -> {
            TrainingTask task = checkpoint
                    .lock(generation)
                    .orElseThrow(TrainingPlanService::ineligible)
                    .task();
            long owner = task.ownerUserId();
            long receiptId = JSON.readTree(generation.result())
                    .path("reviewTarget")
                    .path("receiptId")
                    .asLong();
            TrainingExecution receipt =
                    executions.lockOwned(owner, task.id(), receiptId).orElseThrow();
            List<TrainingExecution> pending = executions.pendingDecisions(task);
            List<Item> items = new ArrayList<>();
            Map<UUID, TrainingMastery> previous = new HashMap<>();
            for (TrainingTurn turn : turns.findTurnCandidates(owner, task.id(), 0, task.lastInteractionSequence())) {
                if (turn.assessment() == null) continue;
                JsonNode document = JSON.readTree(turn.assessment());
                JsonNode revision = TrainingAssessmentOutcome.effective(document);
                if (revision == null) continue;
                // 首次评价的位置由追加历史保留，纠正只给新修订分配实际交付序号。
                JsonNode original = document.path("revisions").path(0).path("interactionSequence");
                if (!original.isIntegralNumber()
                        || !original.canConvertToLong()
                        || turn.answerInteractionSequence() == null
                        || original.longValue() <= turn.answerInteractionSequence()
                        || original.longValue() > turn.lastInteractionSequence())
                    throw TrainingPlanService.ineligible();
                TrainingKnowledgePoint point = plans.findKnowledgePoint(owner, turn.pointId())
                        .filter(p -> p.taskId().equals(task.id())
                                && p.pointKey().equals(turn.pointKey())
                                && p.planVersion().equals(turn.planVersion()))
                        .orElseThrow(TrainingPlanService::ineligible);
                items.add(new Item(turn, revision, original.longValue(), point, qualifications.resolve(owner, turn)));
                previous.computeIfAbsent(turn.pointKey(), key -> mastery.findMastery(owner, task.id(), key)
                        .orElseThrow(TrainingPlanService::ineligible));
            }
            return new Basis(
                    task,
                    receipt,
                    items,
                    previous,
                    executions.findExecutionCandidates(owner, task.id(), 0, task.lastInteractionSequence()),
                    pending);
        });
    }

    private static String prompt() {
        try {
            return new org.springframework.core.io.ClassPathResource("prompts/training-historical-assessment-v1.txt")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Training prompt unavailable", failure);
        }
    }

    private static final String CONTRACT = prompt();

    private ObjectNode input(Basis basis, Item item, List<TrainingLocalContext.Evidence> sources) {
        TrainingTask task = basis.task();
        ObjectNode input = JSON.createObjectNode()
                .put("goal", task.trainingGoal())
                .put("point", item.point().title())
                .put("objective", item.point().objective())
                .put("answer", item.turn().userAnswer())
                .put("difficulty", item.point().recommendedDifficulty());
        ObjectNode question = (ObjectNode) JSON.readTree(item.turn().question());
        question.remove(List.of("verificationTargets", "evidenceIds"));
        input.set("question", question);
        input.set("qualification", JSON.valueToTree(item.qualification()));
        input.set("assessment", item.revision().path("assessment"));
        if ("LOCAL".equals(task.sourceMode())) {
            TrainingLocalContext service = local.orElseThrow();
            sources.addAll(planService.requirePlanSource(task, item.turn().planVersion(), true));
            sources.addAll(service.questionDependencies(task, item.turn()));
            sources.addAll(service.revisionDependencies(task, item.revision()));
            List<TrainingLocalContext.Evidence> evidence =
                    service.verifyQuestionSource(task, item.turn().evidence());
            for (TrainingLocalContext.Evidence e : evidence)
                input.withArray("evidence").addObject().put("id", e.id()).put("content", e.content());
        }
        return input;
    }

    private JsonNode call(TrainingWorker.ExecutionContext context, ObjectNode input, int sequence, Runnable verify) {
        TrainingModelGateway.Reply reply = model.call(
                context,
                TrainingBudget.Node.ASSESSING,
                TrainingBudget.Attempt.NORMAL,
                CONTRACT,
                input.toString(),
                verify,
                sequence);
        if (reply.transientFailure())
            reply = model.call(
                    context,
                    TrainingBudget.Node.ASSESSING,
                    TrainingBudget.Attempt.TRANSIENT_RETRY,
                    CONTRACT,
                    input.toString(),
                    verify,
                    sequence + 1);
        reply.requireCompleted();
        JsonNode result = JSON.readTree(reply.text());
        TrainingAssessmentCandidate.requireVersion(result);
        return result;
    }

    private static boolean consumes(JsonNode refs, Set<String> invalid) {
        for (JsonNode ref : refs) if (invalid.contains(ref.path("revisionId").asText())) return true;
        return false;
    }

    private static boolean affected(Item item, Set<String> invalid, long first) {
        JsonNode deps = item.revision().path("assessmentDependencies");
        return consumes(deps.path("content"), invalid)
                || (!deps.path("content").isArray() && item.turn().answerInteractionSequence() > first);
    }

    private static boolean derived(Item item, Set<String> invalid) {
        if (consumes(item.revision().path("assessmentDependencies").path("mastery"), invalid)) return true;
        for (JsonNode ref : item.revision().path("resolvedBlockingFindings"))
            if (invalid.contains(ref.path("sourceRevisionId").asText())) return true;
        return false;
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution generation = context.generation();
        Basis basis = read(generation);
        TrainingTask task = basis.task();
        Item target = basis.items().stream()
                .filter(i -> i.turn().id().equals(generation.turnId()))
                .findFirst()
                .orElseThrow(TrainingPlanService::ineligible);
        List<TrainingLocalContext.Evidence> sources = new ArrayList<>();
        Runnable verify = () -> {
            Basis current = read(generation);
            if (!same(basis, current)) throw TrainingPlanService.ineligible();
            if ("LOCAL".equals(task.sourceMode()))
                local.orElseThrow()
                        .revisionDependencies(
                                task, JSON.createObjectNode().set("sourceDependencies", JSON.valueToTree(sources)));
        };
        ObjectNode request = input(basis, target, sources)
                .put("purpose", "REVIEW")
                .put(
                        "challenge",
                        TrainingChallengeReview.challenge(basis.receipt())
                                .path("text")
                                .asText());
        List<TrainingVerificationTargets.Target> refs =
                TrainingVerificationTargets.read(target.turn(), task.ownerUserId(), turns);
        for (TrainingVerificationTargets.Target ref : refs) {
            if ("LOCAL".equals(task.sourceMode())) {
                TrainingTurn original =
                        turns.findTurn(task.ownerUserId(), ref.sourceTurnId()).orElseThrow();
                sources.addAll(local.orElseThrow()
                        .revisionDependencies(task, TrainingLocalContext.effectiveRevision(original)));
            }
            request.withArray("verificationTargets")
                    .addObject()
                    .put("ref", ref.ref())
                    .put("focus", ref.focus())
                    .put("content", ref.content());
        }
        JsonNode verdict = call(context, request, 0, verify);
        TrainingAssessmentCandidate.fields(verdict, "schemaVersion", "verdict", "reason", "replacement");
        String reason = TrainingAssessmentCandidate.text(verdict.path("reason"), 300);
        String decision = verdict.path("verdict").asText();
        ObjectNode patch = JSON.createObjectNode();
        ObjectNode result = patch.putObject("challengeReview")
                .put("schemaVersion", 1)
                .put("receiptId", basis.receipt().id())
                .put("turnId", target.turn().id())
                .put("revisionId", target.id())
                .put("reason", reason)
                .put("verdict", decision)
                .put("outcomeVersion", task.outcomeVersion());
        result.set("sourceDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(sources)));
        if (Set.of("REJECTED", "INCONCLUSIVE").contains(decision)) {
            if (!verdict.path("replacement").isNull()) throw TrainingAssessmentCandidate.invalid();
            return new TrainingWorker.StepResult("FINISHED", patch.toString(), true, current -> verify.run());
        }
        if (!"UPHELD".equals(decision)) throw TrainingAssessmentCandidate.invalid();
        Map<Long, String> changes = new LinkedHashMap<>();
        changes.put(target.turn().id(), null);
        Map<Long, JsonNode> retained = new LinkedHashMap<>();
        Set<UUID> points = new HashSet<>();
        points.add(target.turn().pointKey());
        Set<String> invalid = new HashSet<>();
        invalid.add(target.id());
        if (!verdict.path("replacement").isNull()) {
            TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(
                    verdict.path("replacement").toString(), target.qualification());
            if (!candidate.document().path("contentRefs").isEmpty()) throw TrainingAssessmentCandidate.invalid();
            candidate.requireFindingScope(
                    JSON.readTree(target.turn().question()), target.point().objective());
            List<TrainingLocalContext.Evidence> evidence = "LOCAL".equals(task.sourceMode())
                    ? local.orElseThrow()
                            .verifyQuestionSource(task, target.turn().evidence())
                    : List.of();
            TrainingAssessingNode.requireGrounding(candidate, evidence);
            TrainingAssessmentOutcome.Result revised = TrainingAssessmentOutcome.decide(
                    task,
                    target.turn(),
                    null,
                    target.qualification(),
                    candidate,
                    TrainingLocalContext.distinctDependencies(sources),
                    TrainingVerificationTargets.resolve(refs, candidate, target.qualification()),
                    reason,
                    priorWeaknesses(basis, target));
            ObjectNode document = (ObjectNode) JSON.readTree(revised.assessment());
            ObjectNode revision = (ObjectNode) TrainingAssessmentOutcome.effective(document);
            revision.put("actualSourceMode", task.sourceMode())
                    .putObject("assessmentDependencies")
                    .put("schemaVersion", 1)
                    .putArray("content");
            changes.put(target.turn().id(), document.toString());
            retained.put(target.turn().id(), revision);
            result.put("replacementRevisionId", revised.revisionId().toString());
            if (!evidence.isEmpty()) {
                ObjectNode audit = revision.putObject("evidenceAudit").put("schemaVersion", 1);
                audit.set("actualEvidence", JSON.valueToTree(evidence));
                audit.set("derivedDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(sources)));
                audit.set(
                        "citedEvidenceIds",
                        candidate.document().path("grounding").path("evidenceIds"));
                audit.put(
                        "snapshotHash", local.orElseThrow().snapshot(generation).snapshotHash());
                changes.put(target.turn().id(), document.toString());
            }
        }
        int sequence = 10;
        // 按原答顺序确定内容依赖，派生成果变化沿实际消费关系继续传播。
        Set<String> changedBasis = new HashSet<>(invalid);
        for (Item item : basis.items()) {
            if (item == target) continue;
            boolean changed = derived(item, changedBasis);
            if (affected(item, invalid, target.turn().answerInteractionSequence())) {
                points.add(item.turn().pointKey());
                JsonNode check = call(context, input(basis, item, sources).put("purpose", "RECHECK"), sequence, verify);
                sequence += 10;
                TrainingAssessmentCandidate.fields(check, "schemaVersion", "verdict", "reason");
                String answer = check.path("verdict").asText();
                if (!Set.of("CONFIRMED", "INVALID", "INCONCLUSIVE").contains(answer))
                    throw TrainingAssessmentCandidate.invalid();
                result.withArray("rechecked")
                        .addObject()
                        .put("revisionId", item.id())
                        .put("verdict", answer)
                        .put("reason", TrainingAssessmentCandidate.text(check.path("reason"), 300));
                if (!"CONFIRMED".equals(answer)) {
                    changes.put(item.turn().id(), null);
                    invalid.add(item.id());
                    changedBasis.add(item.id());
                    continue;
                }
                changed = true;
            }
            if (changed) {
                points.add(item.turn().pointKey());
                changedBasis.add(item.id());
            }
            retained.put(item.turn().id(), item.revision());
        }
        Map<UUID, TrainingMastery> rebuilt = new LinkedHashMap<>();
        for (UUID key : points.stream().sorted().toList()) {
            rebuilt.put(key, rebuild(context, basis, key, retained, sources, sequence, verify));
            sequence += 10;
            result.withArray("affectedPointKeys").add(key.toString());
        }
        result.put("outcomeVersion", task.outcomeVersion() + 1);
        result.put("disposition", result.has("replacementRevisionId") ? "REPLACED" : "INVALIDATED");
        for (Item item : basis.items())
            if (changes.containsKey(item.turn().id()))
                result.withArray("invalidatedRevisionIds").add(item.id());
        result.set("sourceDependencies", JSON.valueToTree(TrainingLocalContext.distinctDependencies(sources)));
        return new TrainingWorker.StepResult("FINISHED", patch.toString(), true, current -> {
            verify.run();
            for (Item item : basis.items()) {
                Long id = item.turn().id();
                if (!changes.containsKey(id)) continue;
                if (changes.get(id) == null) turns.invalidate(task.ownerUserId(), item.turn(), item.id());
                else
                    turns.saveAssessment(
                            task.ownerUserId(), task.id(), id, item.turn().lastInteractionSequence(), changes.get(id));
            }
            for (Map.Entry<UUID, TrainingMastery> entry : rebuilt.entrySet())
                mastery.rebuild(
                        task.ownerUserId(), entry.getValue(), basis.previous().get(entry.getKey()));
            // 核查和重建的模型消耗已独立结算，承接必须使用提交时锁定的账本。
            settleContinuations(current, basis, points);
            tasks.correctOutcome(task, affectedSummary(task.contextSummary(), changedBasis));
        });
    }

    private static ObjectNode priorWeaknesses(Basis basis, Item target) {
        // 按原始评价位置选择同点前序轮次，只重放这些轮次当前有效的修订。
        ObjectNode projection = TrainingWeakness.projection(null);
        ArrayNode items = projection.withArray("weaknesses");
        Map<String, String> replayKeys = new HashMap<>();
        for (Item item : basis.items()) {
            if (item.turn().pointKey().equals(target.turn().pointKey())
                    && item.originalSequence() < target.originalSequence())
                TrainingWeakness.replayChanges(
                        items, replayKeys, item.revision(), independentCorrect(item, item.revision()));
        }
        return projection;
    }

    private static boolean independentCorrect(Item item, JsonNode revision) {
        return item.qualification().qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT
                && "CORRECT".equals(revision.path("result").asText());
    }

    private static boolean affectedSummary(String raw, Set<String> changed) {
        if (raw == null) return false;
        JsonNode summary = JSON.readTree(raw);
        JsonNode refs = summary.path("assessmentDependencies");
        if (!refs.isArray() || !summary.path("dependenciesComplete").asBoolean()) return true;
        for (JsonNode ref : refs)
            if (!ref.path("revisionId").isTextual()
                    || changed.contains(ref.path("revisionId").asText())) return true;
        return false;
    }

    private static boolean same(Basis a, Basis b) {
        return a.task().stateVersion().equals(b.task().stateVersion())
                && a.task().outcomeVersion().equals(b.task().outcomeVersion())
                && Objects.equals(a.task().contextSummary(), b.task().contextSummary())
                && a.task().lastInteractionSequence().equals(b.task().lastInteractionSequence())
                && a.receipt().equals(b.receipt())
                && a.items().equals(b.items())
                && a.previous().equals(b.previous())
                && a.pending().equals(b.pending())
                && a.events().equals(b.events());
    }

    private TrainingMastery rebuild(
            TrainingWorker.ExecutionContext context,
            Basis basis,
            UUID key,
            Map<Long, JsonNode> retained,
            List<TrainingLocalContext.Evidence> sources,
            int sequence,
            Runnable verify) {
        TrainingMastery prior = basis.previous().get(key);
        ObjectNode evidence = JSON.createObjectNode().put("schemaVersion", 1);
        ArrayNode ids = evidence.putArray("items");
        ObjectNode strengths = JSON.createObjectNode().put("schemaVersion", 1);
        ObjectNode weaknesses = TrainingWeakness.projection(null);
        ArrayNode items = weaknesses.withArray("weaknesses");
        Map<String, String> replayKeys = new HashMap<>();
        ObjectNode request = JSON.createObjectNode().put("purpose", "REBUILD");
        ArrayNode history = request.putArray("history");
        Item latest = null;
        boolean positive = false;
        List<TrainingExecution> explanations = basis.events().stream()
                .filter(row ->
                        row.result() != null && JSON.readTree(row.result()).has("weaknessExplanation"))
                .sorted(java.util.Comparator.comparingLong(TrainingExecution::lastInteractionSequence))
                .toList();
        int next = 0;
        for (Item item : basis.items()) {
            if (!item.turn().pointKey().equals(key)) continue;
            JsonNode revision = retained.get(item.turn().id());
            if (revision == null) continue;
            while (next < explanations.size()
                    && explanations.get(next).lastInteractionSequence()
                            < item.turn().answerInteractionSequence())
                replayExplanation(explanations.get(next++), key, items, replayKeys);
            String id = revision.path("revisionId").asText();
            boolean independent =
                    item.qualification().qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT;
            boolean correct = independentCorrect(item, revision);
            if (!TrainingAssessmentCandidate.valid(
                    TrainingAssessmentCandidate.Outcome.valueOf(
                            revision.path("result").asText()),
                    item.qualification())) throw TrainingPlanService.ineligible();
            positive |= correct;
            ids.addObject()
                    .put("turnId", item.turn().id().toString())
                    .put("revisionId", id)
                    .put("independentPositiveEvidence", correct && item.turn().retryOfTurnId() == null);
            for (JsonNode point : revision.path("assessment").path("correctPoints"))
                strengths
                        .withArray("items")
                        .addObject()
                        .put("content", point.asText())
                        .put("revisionId", id)
                        .put("independent", independent);
            TrainingWeakness.replayChanges(items, replayKeys, revision, correct);
            ObjectNode fact = input(basis, item, sources);
            fact.set("assessment", revision.path("assessment"));
            fact.put("result", revision.path("result").asText());
            fact.set("blockingFindings", revision.path("blockingFindings"));
            fact.put("revisionId", id);
            history.add(fact);
            latest = item;
        }
        while (next < explanations.size()) replayExplanation(explanations.get(next++), key, items, replayKeys);
        String level = "UNASSESSED";
        String summary = null;
        UUID revisionId = null;
        if (latest != null) {
            request.set("weaknesses", items);
            JsonNode response = call(context, request, sequence, verify);
            TrainingAssessmentCandidate.fields(response, "schemaVersion", "proposedLevel", "reason");
            TrainingAssessmentCandidate.Level proposed = TrainingAssessmentCandidate.value(
                    response.path("proposedLevel"), TrainingAssessmentCandidate.Level.class);
            if (proposed == TrainingAssessmentCandidate.Level.UNASSESSED
                    || (!positive && proposed.compareTo(TrainingAssessmentCandidate.Level.PARTIAL) > 0))
                throw TrainingAssessmentCandidate.invalid();
            level = proposed.name();
            summary = TrainingAssessmentCandidate.text(response.path("reason"), 300);
            revisionId = UUID.fromString(
                    retained.get(latest.turn().id()).path("revisionId").asText());
        }
        return new TrainingMastery(
                prior.taskId(),
                key,
                prior.trainingStatus(),
                level,
                (long) ids.size(),
                prior.additionalAssessmentAllowance(),
                latest == null ? null : latest.turn().id(),
                revisionId,
                evidence.toString(),
                strengths.toString(),
                weaknesses.toString(),
                summary,
                prior.firstTrainedAt(),
                latest == null ? null : latest.turn().answeredAt(),
                null);
    }

    private static void replayExplanation(
            TrainingExecution event, UUID key, ArrayNode items, Map<String, String> replayKeys) {
        JsonNode explanation = JSON.readTree(event.result()).path("weaknessExplanation");
        if (!key.toString().equals(explanation.path("pointKey").asText())) return;
        for (JsonNode ref : explanation.path("refs")) {
            JsonNode item = TrainingWeakness.find(items, replayKeys.getOrDefault(ref.asText(), ref.asText()));
            if (item != null && "OPEN".equals(item.path("status").asText()))
                ((ObjectNode) item).put("status", "UNVERIFIED");
        }
    }

    private void settleContinuations(TrainingTask task, Basis basis, Set<UUID> points) {
        Map<Long, Boolean> eligible = new HashMap<>();
        for (TrainingExecution row : basis.pending()) {
            JsonNode decision = JSON.readTree(row.result()).path("decisionContinuation");
            long source = decision.path("sourceExecutionId").asLong(-1);
            boolean carry = source > 0
                    && decision.hasNonNull("sourceRevisionId")
                    && !points.stream().anyMatch(key -> key.toString()
                            .equals(decision.path("targetPointKey").asText()))
                    && basis.items().stream()
                            .anyMatch(item -> item.turn().id().equals(row.turnId())
                                    && !points.contains(item.turn().pointKey())
                                    && item.id()
                                            .equals(decision.path("sourceRevisionId")
                                                    .asText())
                                    && item.revision()
                                            .path("assessmentDependencies")
                                            .path("content")
                                            .isArray()
                                    && continuationSourcesAvailable(task, item, decision))
                    && TrainingRetry.canCarry(task, row, executions.databaseTime())
                    && queue.eligible(task, row);
            eligible.merge(source, carry, (left, right) -> left && right);
        }
        for (TrainingExecution row : basis.pending()) {
            ObjectNode result = (ObjectNode) JSON.readTree(row.result());
            ObjectNode decision = (ObjectNode) result.path("decisionContinuation");
            if (eligible.get(decision.path("sourceExecutionId").asLong(-1))) {
                // 原始裁决保留在承接历史中，当前绑定仅在完整资格复核后更新。
                ObjectNode carry = result.withArray("correctionCarries")
                        .addObject()
                        .put("schemaVersion", 1)
                        .put("receiptId", basis.receipt().id())
                        .put("outcomeVersion", task.outcomeVersion() + 1);
                carry.set("previousDecision", decision.deepCopy());
                carry.set("previousContinuation", result.path("continuation").deepCopy());
                decision.put("outcomeVersion", task.outcomeVersion() + 1);
                ((ObjectNode) result.path("continuation")).put("sourceOutcomeVersion", task.outcomeVersion() + 1);
            } else decision.put("status", "SUPERSEDED");
            executions.correctDecision(row, result.toString());
        }
    }

    private boolean continuationSourcesAvailable(TrainingTask task, Item item, JsonNode decision) {
        JsonNode dependencies = decision.path("sourceDependencies");
        if (!dependencies.isArray() || !dependencies.equals(item.revision().path("sourceDependencies"))) return false;
        if ("GENERAL".equals(task.sourceMode())) return dependencies.isEmpty();
        // 无关续步的独有来源失效只终止该续步，保留原评价和本次合法纠正。
        try {
            TrainingLocalContext service = local.orElseThrow();
            planService.requirePlanSource(task, task.activePlanVersion(), true);
            service.questionDependencies(task, item.turn());
            service.revisionDependencies(task, decision);
            return true;
        } catch (TrainingAdmission.Rejected unavailable) {
            if (unavailable.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw unavailable;
            return false;
        }
    }
}
