package com.lnjecit.knowledge.assistant.study.dto;

import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.EvidenceFlow;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Node;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Trace;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult;
import java.util.List;

/** 业务轨迹仅保存结构化结果和证据引用。 */
public record StudyTaskTrace(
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
        Exploration exploration,
        Outline outlining,
        ValidationResult.Status validationStatus,
        EvidenceFlow dynamicEvidenceFlow) {
    public static StudyTaskTrace from(Trace trace) {
        ExplorationResult exploration = trace.exploration();
        OutlineResult outline = trace.outlining();
        return new StudyTaskTrace(
                trace.elapsedMillis(),
                trace.nodes(),
                trace.initialChatTokens(),
                trace.remainingChatTokens(),
                trace.chatCalls(),
                trace.actualChatTokens(),
                trace.estimatedChatTokens(),
                trace.unknownChatCalls(),
                trace.reservedChatTokens(),
                trace.planning(),
                exploration == null
                        ? null
                        : new Exploration(
                                exploration.evidence().stream()
                                        .map(EvidenceRef::from)
                                        .toList(),
                                exploration.queries(),
                                exploration.snapshotHash(),
                                exploration.elapsedMillis(),
                                exploration.status(),
                                exploration.dynamic()),
                outline == null
                        ? null
                        : new Outline(
                                outline.outline(),
                                outline.injectedEvidence().stream()
                                        .map(Evidence::id)
                                        .toList(),
                                outline.budgetExcludedCount(),
                                outline.modelCall()),
                trace.validationStatus(),
                trace.dynamicEvidenceFlow());
    }

    public record Exploration(
            List<EvidenceRef> evidence,
            List<QueryRetrievalResult> queries,
            String snapshotHash,
            long elapsedMillis,
            ExplorationResult.Status status,
            ExplorationResult.DynamicSummary dynamic) {}

    public record Outline(
            StudyOutline outline,
            List<String> injectedEvidenceIds,
            int budgetExcludedCount,
            StudyModelCall modelCall) {}

    public record EvidenceRef(
            String id,
            Evidence.Source source,
            Long knowledgeBaseId,
            Long documentId,
            Long indexVersionId,
            Long chunkId,
            String headingPath,
            int sourceStart,
            int sourceEnd) {
        static EvidenceRef from(Evidence evidence) {
            return new EvidenceRef(
                    evidence.id(),
                    evidence.source(),
                    evidence.knowledgeBaseId(),
                    evidence.documentId(),
                    evidence.indexVersionId(),
                    evidence.chunkId(),
                    evidence.headingPath(),
                    evidence.sourceStart(),
                    evidence.sourceEnd());
        }
    }
}
