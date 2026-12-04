package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Charge;
import java.util.List;
import java.util.UUID;

public record StudyWorkflowResult(Status status, StudyReport report, Trace trace) {
    public enum Status {
        SUCCESS,
        PARTIAL,
        INSUFFICIENT_EVIDENCE,
        FAILED
    }

    public enum Stage {
        PLANNING,
        EXPLORING,
        OUTLINING,
        GENERATING,
        VALIDATING
    }

    public record Node(Stage stage, String status, long elapsedMillis, String error, Charge chat) {}

    public record Trace(
            UUID taskId,
            long elapsedMillis,
            List<Node> nodes,
            long initialChatTokens,
            long remainingChatTokens,
            long chatCalls,
            long actualChatTokens,
            long estimatedChatTokens,
            long unknownChatCalls,
            long reservedChatTokens,
            PlanningResult planning,
            ExplorationResult exploration,
            OutlineResult outlining,
            ValidationResult.Status validationStatus) {}
}
