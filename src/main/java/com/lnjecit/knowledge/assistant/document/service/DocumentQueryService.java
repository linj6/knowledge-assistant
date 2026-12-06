package com.lnjecit.knowledge.assistant.document.service;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.ChunkPageResponse;
import com.lnjecit.knowledge.assistant.document.dto.CitationEvidenceResponse;
import com.lnjecit.knowledge.assistant.document.dto.DocumentListResponse;
import com.lnjecit.knowledge.assistant.document.dto.DocumentSummaryResponse;
import com.lnjecit.knowledge.assistant.document.entity.Document;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.document.entity.IndexVersion;
import com.lnjecit.knowledge.assistant.document.entity.IndexVersionStatus;
import com.lnjecit.knowledge.assistant.document.repository.DocumentQueryRepository;
import com.lnjecit.knowledge.assistant.ingestion.dto.ImportTaskResponse;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.DocumentGitSource;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class DocumentQueryService {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentQueryService.class);
    private final JsonMapper json;
    private final PublishedVersionSnapshotService snapshots;
    private final GitImportRepository git;
    private final DocumentQueryRepository repository;
    private final KnowledgeBaseService knowledgeBases;

    public DocumentQueryService(
            DocumentQueryRepository repository,
            KnowledgeBaseService knowledgeBases,
            JsonMapper json,
            GitImportRepository git,
            PublishedVersionSnapshotService snapshots) {
        this.snapshots = snapshots;
        this.git = git;
        this.json = json;
        this.repository = repository;
        this.knowledgeBases = knowledgeBases;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentListResponse list(Long kbId, int page, int pageSize) {
        return list(kbId, page, pageSize, null, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentListResponse list(Long kbId, int page, int pageSize, String keyword, String status) {
        if (kbId == null || kbId <= 0 || page < 1 || pageSize < 1 || pageSize > 100)
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        knowledgeBases.get(kbId);
        // 同一只读快照内完成计数、分页和批量关联，避免 N+1 及关联身份漂移。
        if (status != null
                && !List.of("UNPUBLISHED", "IMPORTING", "PUBLISHED", "FAILED").contains(status))
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        String pattern = keyword == null || keyword.isBlank()
                ? null
                : "%" + keyword.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        long total = repository.count(kbId, pattern, status);
        List<Document> documents = repository.page(kbId, ((long) page - 1) * pageSize, pageSize, pattern, status);
        return new DocumentListResponse(summaries(documents), page, pageSize, total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentListResponse listPublished(PublishedVersionSnapshot snapshot, int page, int size, String keyword) {
        // 计数和分页必须使用与任务发布快照一致的数据库视图。
        snapshots.requireCurrent(snapshot);
        return list(snapshot.knowledgeBaseId(), page, size, keyword, "PUBLISHED");
    }

    public record PublishedChunkPage(String filename, long total, List<DocumentChunk> chunks) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublishedChunkPage publishedChunks(
            PublishedVersionSnapshot snapshot, Long id, Long versionId, int page, int size) {
        // 同一只读事务内核对发布关系并读取指定版本的正文。
        snapshots.requireCurrent(snapshot);
        Document document = repository.document(id);
        Long kbId = snapshot.knowledgeBaseId();
        if (document == null
                || !kbId.equals(document.getKnowledgeBaseId())
                || !versionId.equals(document.getActiveVersionId())) {
            return null;
        }
        return new PublishedChunkPage(
                document.getFilename(),
                document.getChunkCount(),
                repository.chunks(kbId, id, versionId, size, ((long) page - 1) * size));
    }

    private List<DocumentSummaryResponse> summaries(List<Document> documents) {
        Map<Long, ImportTask> tasks = repository
                .tasks(documents.stream().map(Document::getId).toList())
                .stream()
                .collect(Collectors.toMap(ImportTask::getDocumentId, Function.identity()));
        Map<Long, IndexVersion> versions = repository
                .versions(documents.stream()
                        .map(d -> configVersionId(d, tasks.get(d.getId())))
                        .filter(Objects::nonNull)
                        .distinct()
                        .toList())
                .stream()
                .collect(Collectors.toMap(IndexVersion::getId, Function.identity()));
        return documents.stream()
                .map(d -> {
                    IndexVersion version = versions.get(configVersionId(d, tasks.get(d.getId())));
                    // activeVersionId 是发布事实；不能仅凭版本状态或任务成功决定可见性。
                    if (d.getActiveVersionId() == null
                            && version != null
                            && !Objects.equals(d.getId(), version.getDocumentId())) version = null;
                    if (d.getActiveVersionId() != null) {
                        if (version == null || !Objects.equals(d.getId(), version.getDocumentId()))
                            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
                        if (d.getActiveVersionId() != null
                                && (version.getStatus() != IndexVersionStatus.PUBLISHED
                                        || version.getPublishedAt() == null))
                            LOG.warn(
                                    "event=PUBLICATION_METADATA_INCONSISTENT documentId={} indexVersionId={}",
                                    d.getId(),
                                    d.getActiveVersionId());
                    }
                    ImportTask task = tasks.get(d.getId());
                    return new DocumentSummaryResponse(
                            d.getId(),
                            d.getKnowledgeBaseId(),
                            version == null || version.getChunkingConfig() == null
                                    ? null
                                    : json.readTree(version.getChunkingConfig()),
                            d.getChunkCount(),
                            d.getFilename(),
                            d.getCreatedAt(),
                            d.getActiveVersionId() == null ? "UNPUBLISHED" : "PUBLISHED",
                            d.getActiveVersionId(),
                            d.getActiveVersionId() == null ? null : version.getPublishedAt(),
                            task == null ? null : ImportTaskResponse.from(task));
                })
                .toList();
    }

    private Long configVersionId(Document d, ImportTask task) {
        return d.getActiveVersionId() != null ? d.getActiveVersionId() : task == null ? null : task.getIndexVersionId();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Document ownedDocument(Long kbId, Long id, long userId) {
        knowledgeBases.requireOwned(kbId, userId);
        Document d = repository.document(id);
        if (d == null || !kbId.equals(d.getKnowledgeBaseId())) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        return d;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentSummaryResponse detail(Long kbId, Long id, long userId) {
        return summaries(List.of(ownedDocument(kbId, id, userId))).getFirst();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ChunkPageResponse chunks(Long kbId, Long id, long userId, int page, int size) {
        DocumentSummaryResponse d = detail(kbId, id, userId);
        // 发布指针、总数和本页正文均来自同一快照。
        List<ChunkPageResponse.Item> items = d.activeVersionId() == null
                ? List.of()
                : repository.chunks(kbId, id, d.activeVersionId(), size, ((long) page - 1) * size).stream()
                        .map(c -> {
                            validatePosition(c);
                            return new ChunkPageResponse.Item(
                                    c.getId(),
                                    c.getChunkOrder(),
                                    c.getContent(),
                                    c.getHeadingPath(),
                                    c.getSourceStart(),
                                    c.getSourceEnd(),
                                    c.getIndexVersionId());
                        })
                        .toList();
        return new ChunkPageResponse(items, page, size, d.chunkCount());
    }

    @Transactional
    public void delete(Long kbId, Long documentId, long userId) {
        // 与上传和知识库删除共用知识库行锁，再按发布事务的顺序锁定文档。
        knowledgeBases.lockOwnedActive(kbId, userId);
        if (!repository.lockActive(kbId, documentId)) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        // 等待重试也属于未结束导入。普通读取任务状态，避免与任务领取互相等待。
        if (repository.hasActiveImport(documentId)) throw new BusinessException(CommonErrorCode.DOCUMENT_BUSY);
        if (!repository.markDeleted(kbId, documentId)) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        git.deleteSources(kbId, documentId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<DocumentGitSource> gitSources(Long kbId, Long documentId, long userId) {
        ownedDocument(kbId, documentId, userId);
        return git.sourcesForDocument(kbId, documentId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CitationEvidenceResponse evidence(Long kbId, Long documentId, Long versionId, Long chunkId) {
        if (kbId == null
                || kbId <= 0
                || documentId == null
                || documentId <= 0
                || versionId == null
                || versionId <= 0
                || chunkId == null
                || chunkId <= 0) throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        knowledgeBases.get(kbId);
        Document d = repository.document(documentId);
        if (d == null || !Objects.equals(kbId, d.getKnowledgeBaseId()))
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        // 权威指针损坏返回内部错误；不能通过状态或未命中分支隐藏。
        if (d.getActiveVersionId() == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        List<IndexVersion> versions = repository.versions(List.of(d.getActiveVersionId()));
        if (versions.isEmpty()
                || !Objects.equals(documentId, versions.getFirst().getDocumentId()))
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        IndexVersion active = versions.getFirst();
        if (active.getStatus() != IndexVersionStatus.PUBLISHED || active.getPublishedAt() == null)
            LOG.warn(
                    "event=PUBLICATION_METADATA_INCONSISTENT documentId={} indexVersionId={}",
                    d.getId(),
                    d.getActiveVersionId());
        // 只允许当前活动版本，发布元数据不额外限制 M2 可见性。
        if (!Objects.equals(versionId, active.getId())) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        return readEvidence(d, versionId, chunkId);
    }

    public CitationEvidenceResponse publishedEvidence(Long kbId, Long documentId, Long versionId, Long chunkId) {
        knowledgeBases.get(kbId);
        Document document = repository.document(documentId);
        if (document == null || !Objects.equals(kbId, document.getKnowledgeBaseId()))
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        // 只读取引用所指向的已发布版本，保留历史版本的身份。
        boolean published = repository.versions(List.of(versionId)).stream()
                .anyMatch(version -> Objects.equals(versionId, version.getId())
                        && Objects.equals(documentId, version.getDocumentId())
                        && version.getPublishedAt() != null);
        if (!published) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        return readEvidence(document, versionId, chunkId);
    }

    private CitationEvidenceResponse readEvidence(Document d, Long versionId, Long chunkId) {
        Long kbId = d.getKnowledgeBaseId();
        Long documentId = d.getId();
        DocumentChunk c = repository.chunk(chunkId);
        // 必须校验 Chunk 的知识库、文档、版本全部归属，防止仅凭 ID 读取正文。
        if (c == null
                || !Objects.equals(kbId, c.getKnowledgeBaseId())
                || !Objects.equals(documentId, c.getDocumentId())
                || !Objects.equals(versionId, c.getIndexVersionId()))
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        validatePosition(c);
        return new CitationEvidenceResponse(
                c.getId(),
                documentId,
                versionId,
                d.getFilename(),
                c.getHeadingPath(),
                c.getContent(),
                c.getSourceStart(),
                c.getSourceEnd());
    }

    private void validatePosition(DocumentChunk c) {
        if (c.getSourceStart() == null
                || c.getSourceEnd() == null
                || c.getSourceStart() < 0
                || c.getSourceEnd() <= c.getSourceStart()) throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }
}
