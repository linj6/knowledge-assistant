package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 降级同意绑定稳定知识点及语义，权限检查仍由实际输入的来源守卫负责。 */
final class TrainingGeneralAuthorization {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static ObjectNode receipt(TrainingKnowledgePoint point, boolean allowed) {
        return JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("pointKey", point.pointKey().toString())
                .put("scope", scope(point))
                .put("allowed", allowed);
    }

    static void require(TrainingExecutionRepository executions, TrainingTask task, TrainingKnowledgePoint point) {
        if (!"LOCAL".equals(task.sourceMode())
                || !task.id().equals(point.taskId())
                || !task.activePlanVersion().equals(point.planVersion())) throw TrainingPlanService.ineligible();
        TrainingExecution latest = executions
                .findGeneralAuthorization(
                        task.ownerUserId(), task.id(), point.pointKey().toString())
                .orElseThrow(TrainingPlanService::ineligible);
        JsonNode authorization = JSON.readTree(latest.result()).path("generalAuthorization");
        if (!"AUTHORIZE_GENERAL".equals(latest.action())
                || authorization.path("schemaVersion").asInt() != 1
                || !authorization.path("allowed").isBoolean()
                || !authorization.path("allowed").asBoolean()
                || !scope(point).equals(authorization.path("scope").asText())) throw TrainingPlanService.ineligible();
    }

    static boolean authorized(TrainingExecutionRepository executions, TrainingTask task, TrainingKnowledgePoint point) {
        if (!"LOCAL".equals(task.sourceMode())) return false;
        try {
            require(executions, task, point);
            return true;
        } catch (TrainingAdmission.Rejected absent) {
            return false;
        }
    }

    static void requireAssessmentScope(
            TrainingExecutionRepository executions,
            TrainingTask task,
            TrainingTurn turn,
            TrainingPlanRepository plans) {
        requireAssessmentInput(executions, task, turn, plans, true);
    }

    static void requireAssessmentInput(
            TrainingExecutionRepository executions,
            TrainingTask task,
            TrainingTurn turn,
            TrainingPlanRepository plans,
            boolean general) {
        TrainingKnowledgePoint current = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                .filter(point -> point.taskId().equals(task.id())
                        && point.planVersion().equals(task.activePlanVersion())
                        && point.pointKey().equals(turn.pointKey()))
                .orElseThrow(TrainingPlanService::ineligible);
        TrainingKnowledgePoint original = plans.findKnowledgePoint(task.ownerUserId(), turn.pointId())
                .filter(point -> point.taskId().equals(task.id())
                        && point.planVersion().equals(turn.planVersion())
                        && point.pointKey().equals(turn.pointKey()))
                .orElseThrow(TrainingPlanService::ineligible);
        if (general) require(executions, task, current);
        // 授权适用于原题语义及当前稳定点，而非仅仅相同的 pointKey。
        if ((general && !scope(current).equals(scope(original)))
                || (!"LOCAL".equals(turn.actualSourceMode())
                        && !(general && "GENERAL".equals(turn.actualSourceMode()))))
            throw TrainingPlanService.ineligible();
        JsonNode question = JSON.readTree(turn.question());
        if (!question.isObject()
                || !question.path("question").isTextual()
                || question.path("question").asText().isBlank()
                || !question.path("expectedKeyPoints").isArray()
                || question.path("expectedKeyPoints").isEmpty()
                || turn.userAnswer() == null
                || turn.userAnswer().isBlank()
                || turn.answerSnapshot() == null) throw TrainingPlanService.ineligible();
    }

    static void requireInheritedIntent(
            TrainingExecutionRepository executions, TrainingTurn turn, TrainingExecution source) {
        TrainingExecution root = executions
                .findExecution(source.ownerUserId(), turn.answerExecutionId())
                .filter(row -> row.taskId().equals(source.taskId()) && turn.id().equals(row.turnId()))
                .orElseThrow(TrainingPlanService::ineligible);
        if ("FREE_TEXT".equals(root.action())) {
            if (root.result() == null
                    || source.result() == null
                    || !JSON.readTree(root.result()).path("intentRecognition").isObject()
                    || !JSON.readTree(root.result())
                            .path("intentRecognition")
                            .equals(JSON.readTree(source.result()).path("intentRecognition")))
                throw TrainingPlanService.ineligible();
        }
    }

    static void requireAssessment(
            TrainingExecutionRepository executions,
            TrainingTask task,
            TrainingTurn turn,
            TrainingExecution source,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            TrainingTurnRepository turns,
            TrainingLocalContext local,
            boolean general) {
        requireAssessmentInput(executions, task, turn, plans, general);
        requireInheritedIntent(executions, turn, source);
        // 两种模式均使用原题、计划及实际继承的受限上下文。
        local.intentDependencies(task, source);
        planService.requirePlanSource(task, turn.planVersion(), true);
        if (!task.activePlanVersion().equals(turn.planVersion()))
            planService.requirePlanSource(task, task.activePlanVersion(), true);
        local.questionDependencies(task, turn);
        for (TrainingVerificationTargets.Target target :
                TrainingVerificationTargets.read(turn, task.ownerUserId(), turns)) {
            TrainingTurn basis = turns.findTurn(task.ownerUserId(), target.sourceTurnId())
                    .orElseThrow(TrainingPlanService::ineligible);
            local.questionDependencies(task, basis);
            local.revisionDependencies(task, TrainingLocalContext.effectiveRevision(basis));
        }
    }

    private static String scope(TrainingKnowledgePoint point) {
        return TrainingRequestIdentity.canonical("generalAuthorization", List.of(point.title(), point.objective()))
                .fingerprint();
    }
}
