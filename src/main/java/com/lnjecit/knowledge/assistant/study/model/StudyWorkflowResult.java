package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Charge;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Violation;
import java.util.List;
import java.util.UUID;

public record StudyWorkflowResult(Status status, StudyReport report, Trace trace) {
    public enum Status {
        SUCCESS,
        PARTIAL,
        INSUFFICIENT_EVIDENCE,
        FAILED
    }

    /** 专题学习工作流的五个执行节点。 */
    public enum Stage {
        /** 规划学习子主题及检索问题。 */
        PLANNING,
        /** 检索并收集学习证据。 */
        EXPLORING,
        /** 组织报告大纲。 */
        OUTLINING,
        /** 生成学习报告。 */
        GENERATING,
        /** 校验报告内容和引用。 */
        VALIDATING
    }

    public record Node(
            Stage stage,
            String status,
            long elapsedMillis,
            String error,
            List<Charge> chatCalls,
            Violation diagnostic) {
        public Node {
            chatCalls = List.copyOf(chatCalls);
        }
    }

    public record EvidenceFlow(List<String> outliningIds, List<String> generatingIds, List<String> citedIds) {}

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
            ValidationResult.Status validationStatus,
            EvidenceFlow dynamicEvidenceFlow) {}
}
