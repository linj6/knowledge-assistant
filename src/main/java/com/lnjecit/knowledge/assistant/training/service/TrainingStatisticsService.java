package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Level;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 固定范围只保存稳定身份和业务事实。权限过滤只作用于定性内容。 */
@Service
public class TrainingStatisticsService {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> WEAKNESS_STATES = List.of("OPEN", "UNVERIFIED", "RESOLVED");
    private static final List<String> COUNTS = List.of(
            "formalAssessments",
            "effectiveAssessments",
            "invalidAssessments",
            "pendingAssessments",
            "abandonedAssessments",
            "invalidatedAssessments",
            "independentPositiveAssessments");
    private final TrainingPlanRepository plans;
    private final TrainingMasteryRepository mastery;
    private final TrainingTurnRepository turns;

    TrainingStatisticsService(
            TrainingPlanRepository plans, TrainingMasteryRepository mastery, TrainingTurnRepository turns) {
        this.plans = plans;
        this.mastery = mastery;
        this.turns = turns;
    }

    record Point(
            TrainingKnowledgePoint point, TrainingMastery mastery, List<TrainingTurn> answers, Set<Long> abandoned) {}

    // 候选只是回执，按当前计划、有效修订及 K5 事实重新判定。
    void requireCompletion(TrainingTask task, TrainingExecution receipt, UUID candidateId) {
        long owner = task.ownerUserId();
        long id = task.id();
        if (task.status() != TrainingTaskStatus.TRAINING
                || receipt.status() != TrainingExecutionStatus.SUCCESS
                || !"FINISHED".equals(receipt.currentStep())
                || receipt.result() == null
                || !task.stateVersion().equals(receipt.expectedStateVersion())
                || turns.hasUnprocessedAnswer(owner, id)) throw TrainingPlanService.ineligible();
        JsonNode result = JSON.readTree(receipt.result());
        JsonNode candidate = result.path("completionCandidate");
        JsonNode decision = result.path("decisionContinuation");
        if (candidate.path("schemaVersion").asInt(-1) != 1
                || !"PENDING".equals(candidate.path("status").asText())
                || !"COMPLETE"
                        .equals(result.path("decision").path("appliedAction").asText())
                || !"DELIVERED".equals(decision.path("status").asText())
                || !"COMPLETE".equals(decision.path("action").asText())
                || candidate.path("planVersion").asInt(-1) != task.activePlanVersion()
                || candidate.path("outcomeVersion").asLong(-1) != task.outcomeVersion()
                || candidate.path("pendingAssessments").asInt(-1) != 0
                || !new TrainingContinuation(
                                task.activePlanVersion(),
                                task.currentModuleId(),
                                task.currentPointId(),
                                turns.currentTurnId(task),
                                task.outcomeVersion())
                        .equals(JSON.treeToValue(result.path("continuation"), TrainingContinuation.class))
                || !java.util.Objects.equals(receipt.turnId(), turns.currentTurnId(task)))
            throw TrainingPlanService.ineligible();
        if (receipt.turnId() == null
                || decision.path("outcomeVersion").asLong(-1) != task.outcomeVersion()
                || decision.path("planVersion").asInt(-1) != task.activePlanVersion())
            throw TrainingPlanService.ineligible();
        TrainingTurn answer = turns.lockOwned(owner, id, receipt.turnId()).orElseThrow(TrainingPlanService::ineligible);
        if (answer.assessment() == null) throw TrainingPlanService.ineligible();
        JsonNode revision = TrainingAssessmentOutcome.effective(JSON.readTree(answer.assessment()));
        if (revision == null || answer.status() != TrainingTurnStatus.ASSESSED) throw TrainingPlanService.ineligible();
        String revisionId = revision.path("revisionId").asText();
        if ((candidateId != null && !candidateId.toString().equals(revisionId))
                || !revisionId.equals(candidate.path("candidateId").asText())
                || !revisionId.equals(candidate.path("sourceRevisionId").asText())
                || !revisionId.equals(decision.path("sourceRevisionId").asText())
                || !answer.id().toString().equals(candidate.path("sourceTurnId").asText())
                || !answer.id().toString().equals(decision.path("sourceTurnId").asText())
                || !receipt.id()
                        .toString()
                        .equals(decision.path("sourceExecutionId").asText())
                || !"COMPLETE"
                        .equals(revision.path("decision").path("appliedAction").asText()))
            throw TrainingPlanService.ineligible();
        TrainingPlanRepository.Aggregate plan =
                plans.aggregate(owner, id, task.activePlanVersion()).orElseThrow(TrainingPlanService::ineligible);
        JsonNode processed = candidate.path("processedPoints");
        if (!processed.isArray() || processed.size() != plan.points().size()) throw TrainingPlanService.ineligible();
        TrainingKnowledgePoint current = null;
        TrainingMastery outcome = null;
        for (int index = 0; index < plan.points().size(); index++) {
            TrainingKnowledgePoint point = plan.points().get(index);
            TrainingMastery value =
                    mastery.findMastery(owner, id, point.pointKey()).orElseThrow(TrainingPlanService::ineligible);
            JsonNode expected = processed.get(index);
            if (!point.pointKey().toString().equals(expected.path("pointKey").asText())
                    || !value.trainingStatus()
                            .equals(expected.path("trainingStatus").asText())
                    || !Set.of("SKIPPED", "COMPLETED").contains(value.trainingStatus()))
                throw TrainingPlanService.ineligible();
            if (point.id().equals(task.currentPointId())) {
                current = point;
                outcome = value;
            }
        }
        if (current == null
                || !current.moduleId().equals(task.currentModuleId())
                || !current.pointKey().equals(answer.pointKey())
                || !"COMPLETED".equals(outcome.trainingStatus())
                || !revisionId.equals(String.valueOf(outcome.latestAssessmentRevisionId()))
                || !answer.id().equals(outcome.latestAssessmentTurnId())) throw TrainingPlanService.ineligible();
        List<TrainingTurn> history = turns.findTurnCandidates(owner, id, 0, task.lastInteractionSequence());
        if (!TrainingDecision.facts(
                        task,
                        answer,
                        current,
                        history,
                        answer.assessment(),
                        outcome,
                        false,
                        false,
                        false,
                        true,
                        false,
                        false)
                .canAdvance()) throw TrainingPlanService.ineligible();
    }

    // 调用方持有任务锁，读取同一成果版本下的计划、处理状态和正式答卷。
    ObjectNode snapshot(TrainingTask task) {
        long owner = task.ownerUserId();
        long id = task.id();
        TrainingPlanRepository.Aggregate plan = plans.aggregate(owner, id, task.activePlanVersion())
                .filter(value -> value.plan().status() == TrainingPlanStatus.CONFIRMED)
                .orElseThrow(TrainingPlanService::ineligible);
        List<TrainingTurn> history = turns.findTurnCandidates(owner, id, 0, task.lastInteractionSequence());
        Map<UUID, Point> points = new LinkedHashMap<>();
        for (TrainingKnowledgePoint point : plan.points()) {
            List<TrainingTurn> answers = history.stream()
                    .filter(row -> point.pointKey().equals(row.pointKey()) && row.answerExecutionId() != null)
                    .toList();
            Set<Long> abandoned = new HashSet<>();
            for (TrainingTurn row : answers) {
                if (turns.isAbandonedAssessment(owner, row)) abandoned.add(row.id());
            }
            TrainingMastery current =
                    mastery.findMastery(owner, id, point.pointKey()).orElse(null);
            if (points.put(point.pointKey(), new Point(point, current, answers, abandoned)) != null)
                throw TrainingPlanService.ineligible();
        }
        return calculate(task, plan.modules(), points);
    }

    // 旧版或异常 JSONB 不能借统计投影泄露名称或正文。只接受确定性字段和稳定身份。
    static boolean safe(JsonNode snapshot) {
        if (!snapshot.isObject()
                || snapshot.size() != 9
                || snapshot.path("schemaVersion").asInt(-1) != 1
                || !snapshot.path("taskId").asText().matches("[0-9]+")
                || !snapshot.path("planVersion").isIntegralNumber()
                || !snapshot.path("outcomeVersion").isIntegralNumber()
                || !Set.of("EARLY_FINISH", "NORMAL")
                        .contains(snapshot.path("completionReason").asText())
                || !snapshot.path("points").isArray()
                || !snapshot.path("modules").isArray()) return false;
        try {
            Level target = Level.valueOf(snapshot.path("targetMasteryLevel").asText());
            Map<UUID, Totals> moduleKeys = new HashMap<>();
            Totals topic = new Totals();
            for (JsonNode module : snapshot.path("modules")) {
                if (moduleKeys.put(UUID.fromString(module.path("moduleKey").asText()), new Totals()) != null)
                    return false;
            }
            Set<UUID> pointKeys = new HashSet<>();
            for (JsonNode point : snapshot.path("points")) {
                Totals group =
                        moduleKeys.get(UUID.fromString(point.path("moduleKey").asText()));
                if (!pointKeys.add(UUID.fromString(point.path("pointKey").asText()))
                        || group == null
                        || !Set.of("NOT_STARTED", "IN_PROGRESS", "COMPLETED", "SKIPPED")
                                .contains(point.path("trainingStatus").asText())
                        || !point.path("targetReached").isBoolean()
                        || point.size() != COUNTS.size() + 9
                        || !safeWeaknesses(point.path("weaknesses"))
                        || !consistentPoint(point, target)) return false;
                group.add((ObjectNode) point);
                topic.add((ObjectNode) point);
            }
            for (JsonNode module : snapshot.path("modules")) {
                String key = module.path("moduleKey").asText();
                if (!moduleKeys
                        .get(UUID.fromString(key))
                        .json()
                        .put("moduleKey", key)
                        .equals(module)) return false;
            }
            return topic.json().equals(snapshot.path("topic"));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean safeWeaknesses(JsonNode entries) {
        if (!entries.isArray()) return false;
        Set<UUID> keys = new HashSet<>();
        for (JsonNode entry : entries) {
            if (!entry.isObject()
                    || entry.size() != 2
                    || !entry.path("weaknessKey").isTextual()
                    || !keys.add(UUID.fromString(entry.path("weaknessKey").asText()))
                    || !WEAKNESS_STATES.contains(entry.path("status").asText())) return false;
        }
        return true;
    }

    private static boolean consistentPoint(JsonNode row, Level target) {
        for (String key : COUNTS) {
            JsonNode count = row.path(key);
            if (!count.isInt() || count.intValue() < 0) return false;
        }
        int valid = row.path("effectiveAssessments").intValue();
        long formal = (long) valid
                + row.path("invalidAssessments").intValue()
                + row.path("pendingAssessments").intValue()
                + row.path("abandonedAssessments").intValue()
                + row.path("invalidatedAssessments").intValue();
        Level level = Level.valueOf(row.path("masteryLevel").asText());
        boolean reached = valid > 0 && level.compareTo(target) >= 0;
        boolean processed = Set.of("COMPLETED", "SKIPPED")
                .contains(row.path("trainingStatus").asText());
        return formal == row.path("formalAssessments").intValue()
                && row.path("independentPositiveAssessments").intValue() <= valid
                && row.path("targetReached").booleanValue() == reached
                && row.path("progress").equals(JSON.getNodeFactory().numberNode(processed ? 1 : 0))
                && row.path("coverage").equals(JSON.getNodeFactory().numberNode(valid > 0 ? 1 : 0))
                && row.path("attainment").equals(JSON.getNodeFactory().numberNode(reached ? 1 : 0));
    }

    static ObjectNode calculate(TrainingTask task, List<TrainingModule> modules, Map<UUID, Point> points) {
        Level target = Level.valueOf(task.targetMasteryLevel() == null ? "GOOD" : task.targetMasteryLevel());
        ObjectNode snapshot = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("taskId", task.id().toString())
                .put("planVersion", task.activePlanVersion())
                .put("outcomeVersion", task.outcomeVersion())
                .put("completionReason", task.completionReason())
                .put("targetMasteryLevel", target.name());
        Map<Long, Totals> groups = new LinkedHashMap<>();
        Map<Long, UUID> moduleKeys = new HashMap<>();
        Set<UUID> keys = new HashSet<>();
        for (TrainingModule module : modules) {
            moduleKeys.put(module.id(), module.moduleKey());
            if (!keys.add(module.moduleKey()) || groups.put(module.id(), new Totals()) != null)
                throw TrainingPlanService.ineligible();
        }
        Totals topic = new Totals();
        for (Point point : points.values()) {
            Totals group = groups.get(point.point().moduleId());
            if (group == null) throw TrainingPlanService.ineligible();
            ObjectNode facts = facts(point, target)
                    .put("moduleKey", moduleKeys.get(point.point().moduleId()).toString());
            group.add(facts);
            topic.add(facts);
            snapshot.withArray("points").add(facts);
        }
        for (TrainingModule module : modules) {
            snapshot.withArray("modules")
                    .add(groups.get(module.id())
                            .json()
                            .put("moduleKey", module.moduleKey().toString()));
        }
        snapshot.set("topic", topic.json());
        return snapshot;
    }

    private static ObjectNode facts(Point point, Level target) {
        TrainingMastery current = point.mastery();
        String status = current == null ? "NOT_STARTED" : current.trainingStatus();
        Level level = current == null ? Level.UNASSESSED : Level.valueOf(current.masteryLevel());
        ObjectNode row = JSON.createObjectNode()
                .put("pointKey", point.point().pointKey().toString())
                .put("trainingStatus", status)
                .put("masteryLevel", level.name());
        // 投影已由评价、讲解与历史纠正维护。固定统计只保留点内身份及状态。
        var weaknesses = row.putArray("weaknesses");
        if (current != null) {
            for (JsonNode weakness : TrainingWeakness.projection(current).path("weaknesses")) {
                weaknesses
                        .addObject()
                        .put("weaknessKey", weakness.path("weaknessKey").asText())
                        .put("status", weakness.path("status").asText());
            }
        }
        if (!safeWeaknesses(weaknesses)) throw TrainingPlanService.ineligible();
        int valid = 0;
        int invalid = 0;
        int pending = 0;
        int abandoned = 0;
        int corrected = 0;
        int independent = 0;
        for (TrainingTurn answer : point.answers()) {
            if (answer.status() == TrainingTurnStatus.ANSWERED) {
                if (point.abandoned().contains(answer.id())) abandoned++;
                else pending++;
                continue;
            }
            if (answer.status() != TrainingTurnStatus.ASSESSED || answer.assessment() == null)
                throw TrainingPlanService.ineligible();
            JsonNode document = JSON.readTree(answer.assessment());
            JsonNode revision = TrainingAssessmentOutcome.effective(document);
            if (revision != null) {
                valid++;
                if (revision.path("independentPositiveEvidence").asBoolean() && answer.retryOfTurnId() == null)
                    independent++;
            } else if ("VALID"
                    .equals(document.path("revisions")
                            .path(0)
                            .path("validityReason")
                            .asText())) {
                // 纯失效保留考察历史，但原评价不再贡献统计。
                corrected++;
            } else {
                invalid++;
            }
        }
        if (valid != (current == null ? 0 : current.assessmentCount())) throw TrainingPlanService.ineligible();
        row.put("formalAssessments", point.answers().size())
                .put("effectiveAssessments", valid)
                .put("invalidAssessments", invalid)
                .put("pendingAssessments", pending)
                .put("abandonedAssessments", abandoned)
                .put("invalidatedAssessments", corrected)
                .put("independentPositiveAssessments", independent);
        row.put("targetReached", valid > 0 && level.compareTo(target) >= 0);
        row.put("progress", "COMPLETED".equals(status) || "SKIPPED".equals(status) ? 1 : 0)
                .put("coverage", valid > 0 ? 1 : 0)
                .put("attainment", row.path("targetReached").asBoolean() ? 1 : 0);
        return row;
    }

    private static final class Totals {
        private final Map<Level, Integer> distribution = new HashMap<>();
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final Map<String, Integer> weaknessCounts = new LinkedHashMap<>();

        Totals() {
            for (String key : COUNTS) counts.put(key, 0);
            for (String state : WEAKNESS_STATES) weaknessCounts.put(state, 0);
        }

        private int total;
        private int completed;
        private int skipped;
        private int covered;
        private int reached;

        void add(ObjectNode point) {
            total++;
            if ("COMPLETED".equals(point.path("trainingStatus").asText())) completed++;
            if ("SKIPPED".equals(point.path("trainingStatus").asText())) skipped++;
            if (point.path("effectiveAssessments").asInt() > 0) covered++;
            if (point.path("targetReached").asBoolean()) reached++;
            distribution.merge(Level.valueOf(point.path("masteryLevel").asText()), 1, Integer::sum);
            for (String field : COUNTS) counts.merge(field, point.path(field).asInt(), Integer::sum);
            for (JsonNode weakness : point.path("weaknesses"))
                weaknessCounts.merge(weakness.path("status").asText(), 1, Integer::sum);
        }

        ObjectNode json() {
            ObjectNode result = JSON.createObjectNode()
                    .put("total", total)
                    .put("completed", completed)
                    .put("skipped", skipped)
                    .put("covered", covered)
                    .put("targetReached", reached);
            counts.forEach(result::put);
            ObjectNode weaknesses = result.putObject("weaknessCounts");
            weaknessCounts.forEach(weaknesses::put);
            ObjectNode levels = result.putObject("levelDistribution");
            for (Level level : Level.values()) levels.put(level.name(), distribution.getOrDefault(level, 0));
            result.put("progress", ratio(completed + skipped))
                    .put("coverage", ratio(covered))
                    .put("attainment", ratio(reached));
            return result;
        }

        private double ratio(int count) {
            return total == 0 ? 0 : (double) count / total;
        }
    }
}
