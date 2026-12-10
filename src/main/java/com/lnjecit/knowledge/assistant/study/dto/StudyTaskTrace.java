package com.lnjecit.knowledge.assistant.study.dto;

import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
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
    public static StudyTaskTrace from(Trace trace, StudySourceMode source) {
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
                                queryDiagnostics(exploration.queries(), source),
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

    private static List<QueryRetrievalResult> queryDiagnostics(
            List<QueryRetrievalResult> queries, StudySourceMode source) {
        if (source == StudySourceMode.LOCAL) return queries;
        // 工具自由检索没有计划子主题索引，持久化时仅保留其诊断。
        return queries.stream()
                .map(query -> query.subtopicIndexes().isEmpty()
                        ? new QueryRetrievalResult(
                                null, query.subtopicIndexes(), query.hits(), query.diagnostics(), query.elapsedMillis())
                        : query)
                .toList();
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
            if (evidence.source() == Evidence.Source.WEB) {
                return new EvidenceRef(evidence.id(), evidence.source(), null, null, null, null, null, 0, 0);
            }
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
