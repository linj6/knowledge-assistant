package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record TrainingContinuation(Integer planVersion, Long moduleId, Long pointId, Long turnId, Long sourceOutcomeVersion) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static boolean matches(TrainingTask task, TrainingExecution execution, Long currentTurnId) {
        if (execution.result() == null) {
            return false;
        }
        try {
            JsonNode result = JSON.readTree(execution.result());
            if (TrainingQuestionCheckpoint.isFirstQuestion(execution) && result.has("deliveredTurnId")) return false;
            JsonNode protocol = result.path("continuationSchemaVersion");
            if ((!protocol.isMissingNode() && (!protocol.isIntegralNumber() || protocol.intValue() != 2))
                    || (("CONFIRM_PLAN_REVISION".equals(execution.action())
                                    || "RESTART_FIRST_QUESTION".equals(execution.action()))
                            && protocol.isMissingNode())) {
                return false;
            }
            JsonNode stored = result.path("continuation");
            if (!stored.isObject()) {
                return false;
            }
            TrainingContinuation bound = JSON.treeToValue(stored, TrainingContinuation.class);
            return bound.planVersion != null
                    && Objects.equals(task.activePlanVersion(), bound.planVersion)
                    && Objects.equals(task.currentModuleId(), bound.moduleId)
                    && Objects.equals(task.currentPointId(), bound.pointId)
                    && Objects.equals(currentTurnId, bound.turnId)
                    && (!"REPORTING".equals(execution.currentStep())
                            || Objects.equals(task.outcomeVersion(), bound.sourceOutcomeVersion));
        } catch (JacksonException ex) {
            return false;
        }
    }
}
