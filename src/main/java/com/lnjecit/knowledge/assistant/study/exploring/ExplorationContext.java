package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 每个探索任务独立创建，供该任务按顺序执行工具。 */
public final class ExplorationContext {
    public static final String TOOL_CONTEXT_KEY = "studyExploration";

    private final long ownerUserId;
    private final Long knowledgeBaseId;
    private final PublishedVersionSnapshot snapshot;
    private final StudyEvidenceCollector collector;
    private final List<QueryRetrievalResult> dynamicRetrievals = new ArrayList<>();
    private final StudyWebState web;
    private int executedToolCount;

    public ExplorationContext(long ownerUserId, Long knowledgeBaseId, PublishedVersionSnapshot snapshot) {
        this(ownerUserId, knowledgeBaseId, snapshot, StudyWebState.forTask(StudySourceMode.LOCAL, List.of()));
    }

    public ExplorationContext(
            long ownerUserId, Long knowledgeBaseId, PublishedVersionSnapshot snapshot, StudyWebState web) {
        this(
                ownerUserId,
                knowledgeBaseId,
                Objects.requireNonNull(snapshot),
                new StudyEvidenceCollector(knowledgeBaseId, snapshot),
                web);
    }

    public static ExplorationContext webOnly(long ownerUserId, StudyWebState web) {
        return new ExplorationContext(ownerUserId, null, null, StudyEvidenceCollector.webOnly(), web);
    }

    private ExplorationContext(
            long ownerUserId,
            Long knowledgeBaseId,
            PublishedVersionSnapshot snapshot,
            StudyEvidenceCollector collector,
            StudyWebState web) {
        if (ownerUserId <= 0) throw new IllegalArgumentException("INVALID_EXPLORATION_OWNER");
        this.ownerUserId = ownerUserId;
        this.knowledgeBaseId = knowledgeBaseId;
        this.snapshot = snapshot;
        this.collector = collector;
        this.web = Objects.requireNonNull(web);
        if ((snapshot == null) != (web.source() == StudySourceMode.WEB)) {
            throw new ExplorationException("EXPLORATION_SOURCE_MODE_MISMATCH");
        }
    }

    public StudyWebState web() {
        return web;
    }

    public long ownerUserId() {
        return ownerUserId;
    }

    public Long knowledgeBaseId() {
        return knowledgeBaseId;
    }

    public PublishedVersionSnapshot snapshot() {
        return snapshot;
    }

    public StudyEvidenceCollector collector() {
        return collector;
    }

    public void recordRetrieval(QueryRetrievalResult result) {
        dynamicRetrievals.add(result);
    }

    public List<QueryRetrievalResult> dynamicRetrievals() {
        return List.copyOf(dynamicRetrievals);
    }

    public void recordToolExecution() {
        executedToolCount++;
    }

    int executedToolCount() {
        return executedToolCount;
    }
}
