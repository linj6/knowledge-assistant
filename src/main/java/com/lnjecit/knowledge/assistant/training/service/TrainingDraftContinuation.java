package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 草稿操作只承接仍有效的原首题续步，始终从全局最新业务事实解析。 */
record TrainingDraftContinuation(
        int schemaVersion,
        long sourceExecutionId,
        long chainId,
        int planVersion,
        long moduleId,
        long pointId,
        UUID pointKey,
        long stateVersion) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static TrainingExecution resolve(
            TrainingTask task,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns) {
        if (!TrainingStateRules.canTrain(task, null)
                || turns.currentTurnId(task) != null
                || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())) return null;
        TrainingExecution latest =
                executions.findLatest(task.ownerUserId(), task.id()).orElse(null);
        if (latest == null) return null;
        if (TrainingQuestionCheckpoint.isFirstQuestion(latest)) {
            return valid(task, latest, executions) ? latest : null;
        }
        if (!Set.of("REPLAN", "EDIT_PLAN_DRAFT", "REJECT_PLAN_DRAFT", "AUTHORIZE_GENERAL", "REVOKE_GENERAL")
                        .contains(latest.action())
                || !terminal(latest) && latest.status() != TrainingExecutionStatus.SUCCESS
                || latest.result() == null) return null;
        try {
            JsonNode node = JSON.readTree(latest.result()).path("firstQuestionContinuation");
            if (!node.isObject()
                    || !node.path("schemaVersion").isIntegralNumber()
                    || !node.path("sourceExecutionId").isIntegralNumber()
                    || !node.path("chainId").isIntegralNumber()
                    || !node.path("planVersion").isIntegralNumber()
                    || !node.path("moduleId").isIntegralNumber()
                    || !node.path("pointId").isIntegralNumber()
                    || !node.path("stateVersion").isIntegralNumber()
                    || !node.path("pointKey").isTextual()) return null;
            TrainingDraftContinuation fact = JSON.treeToValue(node, TrainingDraftContinuation.class);
            if (fact.schemaVersion() != 1
                    || fact.stateVersion() > task.stateVersion()
                    || !Objects.equals(task.activePlanVersion(), fact.planVersion())
                    || !Objects.equals(task.currentModuleId(), fact.moduleId())
                    || !Objects.equals(task.currentPointId(), fact.pointId())) return null;
            TrainingKnowledgePoint point =
                    plans.findKnowledgePoint(task.ownerUserId(), fact.pointId()).orElse(null);
            if (point == null
                    || !point.taskId().equals(task.id())
                    || !point.pointKey().equals(fact.pointKey())) return null;
            TrainingExecution source = executions
                    .lockOwned(task.ownerUserId(), task.id(), fact.sourceExecutionId())
                    .orElse(null);
            return source != null
                            && valid(task, source, executions)
                            && source.expectedStateVersion() <= fact.stateVersion()
                            && chain(source) == fact.chainId()
                    ? source
                    : null;
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
            return null;
        }
    }

    static void record(
            ObjectNode result,
            TrainingTask task,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns) {
        TrainingExecution source = resolve(task, executions, plans, turns);
        if (source == null) return;
        TrainingKnowledgePoint point = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                .orElseThrow(TrainingPlanService::ineligible);
        result.set(
                "firstQuestionContinuation",
                JSON.valueToTree(new TrainingDraftContinuation(
                        1,
                        source.id(),
                        chain(source),
                        task.activePlanVersion(),
                        task.currentModuleId(),
                        task.currentPointId(),
                        point.pointKey(),
                        task.stateVersion())));
    }

    private static boolean valid(TrainingTask task, TrainingExecution source, TrainingExecutionRepository executions) {
        return TrainingQuestionCheckpoint.isFirstQuestion(source)
                && source.turnId() == null
                && terminal(source)
                && source.expectedStateVersion() <= task.stateVersion()
                && task.sourceMode().equals(source.actualSourceMode())
                && TrainingContinuation.matches(task, source, null)
                && !executions.hasRetry(source);
    }

    private static boolean terminal(TrainingExecution row) {
        return row.status() == TrainingExecutionStatus.FAILED || row.status() == TrainingExecutionStatus.CANCELLED;
    }

    private static long chain(TrainingExecution row) {
        return row.budget() != null && TrainingBudget.hasLedger(row.budget())
                ? TrainingBudget.readExecution(row.budget()).chainId
                : row.id();
    }
}
