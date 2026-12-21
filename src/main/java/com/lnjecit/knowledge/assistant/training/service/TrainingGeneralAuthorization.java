package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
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

    private static String scope(TrainingKnowledgePoint point) {
        return TrainingRequestIdentity.canonical("generalAuthorization", List.of(point.title(), point.objective()))
                .fingerprint();
    }
}
