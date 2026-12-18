package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import tools.jackson.databind.node.ObjectNode;

final class TrainingPositionChange {
    private TrainingPositionChange() {}

    static void record(
            ObjectNode result,
            TrainingTask before,
            Integer version,
            Long module,
            Long point,
            Long turn,
            long stateVersion,
            Long priorBinding) {
        // 保存被替代的绑定回执以校验后续位置恢复资格。
        ObjectNode change = result.putObject("positionChange")
                .put("schemaVersion", 1)
                .put("stateVersion", stateVersion)
                .put("replacedBindingId", priorBinding);
        position(
                change.putObject("before"),
                before.activePlanVersion(),
                before.currentModuleId(),
                before.currentPointId(),
                before.currentTurnId());
        position(change.putObject("after"), version, module, point, turn);
    }

    private static void position(ObjectNode node, Integer version, Long module, Long point, Long turn) {
        node.put("planVersion", version)
                .put("moduleId", module)
                .put("pointId", point)
                .put("turnId", turn);
    }
}
