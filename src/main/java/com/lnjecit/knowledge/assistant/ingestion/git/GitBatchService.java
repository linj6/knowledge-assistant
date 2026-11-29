package com.lnjecit.knowledge.assistant.ingestion.git;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.document.entity.Document;
import com.lnjecit.knowledge.assistant.document.repository.DocumentQueryRepository;
import com.lnjecit.knowledge.assistant.ingestion.dto.ImportTaskResponse;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBrowseSnapshotStore.View;
import com.lnjecit.knowledge.assistant.ingestion.git.LocalGitRepositoryService.Entry;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatch;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatchItem;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportStatus;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.ingestion.task.mapper.ImportTaskMapper;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GitBatchService {
    private final LocalGitRepositoryService git;
    private final GitImportRepository repository;
    private final KnowledgeBaseService knowledge;
    private final DocumentQueryRepository documents;
    private final ImportTaskMapper tasks;

    public GitBatchService(
            LocalGitRepositoryService git,
            GitImportRepository repository,
            KnowledgeBaseService knowledge,
            DocumentQueryRepository documents,
            ImportTaskMapper tasks) {
        this.git = git;
        this.repository = repository;
        this.knowledge = knowledge;
        this.documents = documents;
        this.tasks = tasks;
    }

    public record CreateRequest(
            @NotBlank @Size(max = 128) String requestId,
            @NotBlank @Size(max = 128) String snapshotId,
            @Size(min = 1, max = 30) List<@NotBlank String> paths) {}

    public record Batch(Long id, String repositoryKey, String branch, String commitSha, Instant createdAt) {
        static Batch from(GitImportBatch batch) {
            return new Batch(
                    batch.getId(),
                    batch.getRepositoryKey(),
                    batch.getBranch(),
                    batch.getCommitSha(),
                    batch.getCreatedAt());
        }
    }

    public record Item(
            Long id,
            String path,
            Long revision,
            GitImportStatus status,
            String failureReason,
            Long documentId,
            String documentStatus,
            ImportTaskResponse task) {}

    public record Detail(
            Batch batch,
            List<Item> items,
            int submitted,
            int submissionFailed,
            int indexing,
            int published,
            int indexFailed) {}

    public Long create(Long kbId, long userId, CreateRequest request) {
        authorize(kbId, userId);
        if (request.paths() == null) throw new BusinessException(GitErrorCode.INVALID_SELECTION);
        Set<String> confirmed = Set.copyOf(request.paths());
        if (confirmed.size() != request.paths().size()) throw new BusinessException(GitErrorCode.INVALID_SELECTION);
        // 先查持久化回执，原始快照过期后相同请求仍可找回批次。
        GitImportBatch batch = repository.findBatch(kbId, request.requestId());
        if (batch == null) {
            try {
                View view = git.snapshotView(userId, request.snapshotId());
                List<Entry> entries = git.preview(userId, view.snapshotId(), request.paths());
                if (!confirmed.equals(entries.stream().map(Entry::path).collect(Collectors.toSet()))) {
                    throw new BusinessException(GitErrorCode.INVALID_SELECTION);
                }
                GitImportBatch candidate = new GitImportBatch();
                candidate.setKnowledgeBaseId(kbId);
                candidate.setRepositoryKey(view.repositoryKey());
                candidate.setBranch(view.branch());
                candidate.setCommitSha(view.commitSha());
                candidate.setSnapshotId(view.snapshotId());
                candidate.setRequestId(request.requestId());
                candidate.setCreatedAt(Instant.now());
                List<GitImportBatchItem> manifest = entries.stream()
                        .map(entry -> {
                            GitImportBatchItem item = new GitImportBatchItem();
                            item.setPath(entry.path());
                            item.setVersionUrl(git.versionUrl(view, entry.path()));
                            return item;
                        })
                        .toList();
                batch = repository.createOrFind(userId, candidate, manifest);
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != GitErrorCode.SNAPSHOT_EXPIRED) throw ex;
                batch = repository.findBatch(kbId, request.requestId());
                if (batch == null) throw ex;
            }
        }
        if (!batch.getSnapshotId().equals(request.snapshotId())
                || !confirmed.equals(repository.manifest(batch.getId()).stream()
                        .map(GitImportBatchItem::getPath)
                        .collect(Collectors.toSet()))) {
            throw new BusinessException(GitErrorCode.BATCH_REQUEST_CONFLICT);
        }
        return batch.getId();
    }

    public List<Batch> recent(Long kbId, long userId) {
        authorize(kbId, userId);
        return repository.recent(kbId).stream().map(Batch::from).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(Long kbId, long userId, Long batchId) {
        authorize(kbId, userId);
        GitImportBatch batch = repository.requireBatch(kbId, batchId);
        List<GitImportBatchItem> manifest = repository.manifest(batchId);
        List<Long> taskIds = manifest.stream()
                .map(GitImportBatchItem::getTaskId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, ImportTask> byId = taskIds.isEmpty()
                ? Map.of()
                : tasks.selectByIds(taskIds).stream().collect(Collectors.toMap(ImportTask::getId, Function.identity()));
        List<Item> items = manifest.stream()
                .map(item -> {
                    Document doc = item.getDocumentId() == null ? null : documents.document(item.getDocumentId());
                    ImportTask task = item.getTaskId() == null ? null : byId.get(item.getTaskId());
                    String status = item.getDocumentId() == null
                            ? null
                            : doc == null ? "DELETED" : doc.getActiveVersionId() == null ? "UNPUBLISHED" : "PUBLISHED";
                    return new Item(
                            item.getId(),
                            item.getPath(),
                            item.getRevision(),
                            item.getStatus(),
                            item.getFailureReason(),
                            item.getDocumentId(),
                            status,
                            task == null ? null : ImportTaskResponse.from(task));
                })
                .toList();
        // 同批复用的任务保留在明细中，发布统计仅纳入本批创建的任务。
        Set<Long> created = manifest.stream()
                .filter(item -> item.getStatus() == GitImportStatus.CREATED)
                .map(GitImportBatchItem::getTaskId)
                .collect(Collectors.toSet());
        int published = 0;
        int failed = 0;
        for (Long id : created) {
            ImportTask task = byId.get(id);
            if (task == null) continue;
            switch (task.getStatus()) {
                case SUCCEEDED -> published++;
                case FAILED -> failed++;
                default -> {}
            }
        }
        return new Detail(
                Batch.from(batch),
                items,
                (int) items.stream()
                        .filter(item -> item.status() != GitImportStatus.PENDING)
                        .count(),
                (int) items.stream()
                        .filter(item -> item.failureReason() != null)
                        .count(),
                created.size(),
                published,
                failed);
    }

    private void authorize(Long kbId, long userId) {
        git.authorize(userId);
        knowledge.requireOwned(kbId, userId);
    }
}
