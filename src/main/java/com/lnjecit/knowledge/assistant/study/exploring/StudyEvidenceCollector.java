package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 由单个探索任务按证据出现顺序调用。 */
public final class StudyEvidenceCollector {
    private final Long knowledgeBaseId;
    private final Map<Long, Long> publishedVersions;
    private final Map<Object, Evidence> evidence = new LinkedHashMap<>();

    private StudyEvidenceCollector() {
        knowledgeBaseId = null;
        publishedVersions = null;
    }

    public static StudyEvidenceCollector webOnly() {
        return new StudyEvidenceCollector();
    }

    public Evidence find(String id) {
        return evidence.values().stream()
                .filter(item -> item.id().equals(id))
                .findFirst()
                .orElse(null);
    }

    public StudyEvidenceCollector(Long knowledgeBaseId) {
        this(knowledgeBaseId, null);
    }

    public StudyEvidenceCollector(Long knowledgeBaseId, PublishedVersionSnapshot snapshot) {
        if (knowledgeBaseId == null || knowledgeBaseId <= 0) {
            throw new IllegalArgumentException("INVALID_EXPLORATION_INPUT");
        }
        this.knowledgeBaseId = knowledgeBaseId;
        if (snapshot == null) {
            publishedVersions = null;
        } else {
            if (!knowledgeBaseId.equals(snapshot.knowledgeBaseId())) {
                throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
            }
            Map<Long, Long> versions = new HashMap<>();
            for (PublishedDocument document : snapshot.documents()) {
                versions.put(document.documentId(), document.indexVersionId());
            }
            publishedVersions = Map.copyOf(versions);
        }
    }

    public String add(RankedChunk chunk) {
        return add(
                chunk.knowledgeBaseId(),
                chunk.documentId(),
                chunk.indexVersionId(),
                chunk.chunkId(),
                chunk.headingPath(),
                chunk.sourceStart(),
                chunk.sourceEnd(),
                chunk.content());
    }

    public String add(DocumentChunk chunk) {
        return add(
                chunk.getKnowledgeBaseId(),
                chunk.getDocumentId(),
                chunk.getIndexVersionId(),
                chunk.getId(),
                chunk.getHeadingPath(),
                chunk.getSourceStart(),
                chunk.getSourceEnd(),
                chunk.getContent());
    }

    public String addWeb(
            String requestedUrl, String title, Instant fetchedAt, String content, Evidence.Completeness completeness) {
        Evidence candidate = Evidence.web(nextId(), content, requestedUrl, title, fetchedAt, completeness);
        WebKey key = new WebKey(requestedUrl, candidate.web().contentSha256());
        Evidence previous = evidence.putIfAbsent(key, candidate);
        return previous == null ? candidate.id() : previous.id();
    }

    private record WebKey(String requestedUrl, String contentSha256) {}

    private String nextId() {
        return "E" + (evidence.size() + 1);
    }

    public List<Evidence> evidence() {
        return List.copyOf(evidence.values());
    }

    private String add(
            Long kb,
            Long document,
            Long version,
            Long chunk,
            String heading,
            Integer start,
            Integer end,
            String content) {
        if (knowledgeBaseId == null || !knowledgeBaseId.equals(kb)) {
            throw new ExplorationException("EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");
        }
        Evidence previous = evidence.get(chunk);
        String id = previous == null ? nextId() : previous.id();
        Evidence candidate;
        try {
            if (start == null || end == null) throw new IllegalArgumentException();
            candidate = Evidence.local(
                    id, content, new Evidence.LocalMetadata(kb, document, version, chunk, heading, start, end));
        } catch (IllegalArgumentException ex) {
            throw new ExplorationException("EXPLORATION_EVIDENCE_INVALID");
        }
        if (publishedVersions != null && !version.equals(publishedVersions.get(document))) {
            throw new ExplorationException("EXPLORATION_EVIDENCE_SNAPSHOT_MISMATCH");
        }
        // 重复命中复用编号，并核对身份、正文及定位信息。
        if (previous != null && !previous.equals(candidate)) {
            throw new ExplorationException("EXPLORATION_EVIDENCE_CONFLICT");
        }
        evidence.putIfAbsent(chunk, candidate);
        return id;
    }
}
