package com.lnjecit.knowledge.assistant.ingestion.git;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.DocumentGitSource;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatch;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatchItem;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportStatus;
import com.lnjecit.knowledge.assistant.ingestion.git.mapper.DocumentGitSourceMapper;
import com.lnjecit.knowledge.assistant.ingestion.git.mapper.GitImportBatchItemMapper;
import com.lnjecit.knowledge.assistant.ingestion.git.mapper.GitImportBatchMapper;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import java.util.List;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class GitImportRepository {
    private final DocumentGitSourceMapper sources;
    private final GitImportBatchMapper batches;
    private final GitImportBatchItemMapper items;
    private final KnowledgeBaseService knowledge;

    public GitImportRepository(
            DocumentGitSourceMapper sources,
            GitImportBatchMapper batches,
            GitImportBatchItemMapper items,
            KnowledgeBaseService knowledge) {
        this.sources = sources;
        this.batches = batches;
        this.items = items;
        this.knowledge = knowledge;
    }

    public record Submission(Long batchId, Long itemId, long revision) {}

    public record Selection(GitImportBatch batch, GitImportBatchItem item) {}

    @Transactional
    public void createBatch(long userId, GitImportBatch batch, List<GitImportBatchItem> manifest) {
        knowledge.lockOwnedActive(batch.getKnowledgeBaseId(), userId);
        insertBatch(batch, manifest);
    }

    private void insertBatch(GitImportBatch batch, List<GitImportBatchItem> manifest) {
        batches.insert(batch);
        for (GitImportBatchItem item : manifest) {
            item.setBatchId(batch.getId());
            item.setRevision(0L);
            item.setStatus(GitImportStatus.PENDING);
            items.insert(item);
        }
    }

    public GitImportBatch findBatch(Long kbId, String requestId) {
        return batches.selectOne(new LambdaQueryWrapper<GitImportBatch>()
                .eq(GitImportBatch::getKnowledgeBaseId, kbId)
                .eq(GitImportBatch::getRequestId, requestId));
    }

    public List<GitImportBatch> recent(Long kbId) {
        return batches.selectList(new LambdaQueryWrapper<GitImportBatch>()
                .eq(GitImportBatch::getKnowledgeBaseId, kbId)
                .orderByDesc(GitImportBatch::getCreatedAt, GitImportBatch::getId)
                .last("LIMIT 20"));
    }

    public GitImportBatch requireBatch(Long kbId, Long id) {
        GitImportBatch batch = batches.selectById(id);
        if (batch == null || !kbId.equals(batch.getKnowledgeBaseId())) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        return batch;
    }

    public List<GitImportBatchItem> manifest(Long batchId) {
        return items.selectList(new LambdaQueryWrapper<GitImportBatchItem>()
                .eq(GitImportBatchItem::getBatchId, batchId)
                .orderByAsc(GitImportBatchItem::getId));
    }

    @Transactional
    public GitImportBatch createOrFind(long userId, GitImportBatch batch, List<GitImportBatchItem> manifest) {
        // 同库创建串行化，重提与并发请求共用持久化清单校验。
        knowledge.lockOwnedActive(batch.getKnowledgeBaseId(), userId);
        GitImportBatch existing = findBatch(batch.getKnowledgeBaseId(), batch.getRequestId());
        if (existing != null) return existing;
        insertBatch(batch, manifest);
        return batch;
    }

    @Transactional
    public void recordFailure(Selection selection, String reason) {
        updateReceipt(selection, GitImportStatus.PENDING, null, reason);
    }

    public Selection requirePending(Long kbId, Submission submission) {
        knowledge.get(kbId);
        GitImportBatch batch = batches.selectById(submission.batchId());
        GitImportBatchItem item = items.selectById(submission.itemId());
        if (batch == null
                || item == null
                || !kbId.equals(batch.getKnowledgeBaseId())
                || !batch.getId().equals(item.getBatchId())) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        if (item.getRevision() != submission.revision() || item.getStatus() != GitImportStatus.PENDING) {
            throw new BusinessException(GitErrorCode.ITEM_REVISION_CONFLICT);
        }
        return new Selection(batch, item);
    }

    public DocumentGitSource findSource(Selection selection) {
        GitImportBatch batch = selection.batch();
        return sources.selectOne(new LambdaQueryWrapper<DocumentGitSource>()
                .eq(DocumentGitSource::getKnowledgeBaseId, batch.getKnowledgeBaseId())
                .eq(DocumentGitSource::getRepositoryKey, batch.getRepositoryKey())
                .eq(DocumentGitSource::getBranch, batch.getBranch())
                .eq(DocumentGitSource::getPath, selection.item().getPath()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void link(Selection selection, Long documentId) {
        GitImportBatch batch = selection.batch();
        DocumentGitSource source = new DocumentGitSource();
        source.setKnowledgeBaseId(batch.getKnowledgeBaseId());
        source.setDocumentId(documentId);
        source.setRepositoryKey(batch.getRepositoryKey());
        source.setBranch(batch.getBranch());
        source.setPath(selection.item().getPath());
        source.setCommitSha(batch.getCommitSha());
        source.setVersionUrl(selection.item().getVersionUrl());
        sources.insert(source);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Selection selection, GitImportStatus status, ImportTask task) {
        updateReceipt(selection, status, task, null);
    }

    private void updateReceipt(Selection selection, GitImportStatus status, ImportTask task, String reason) {
        GitImportBatchItem item = selection.item();
        // 条件更新保护同一版本的回执，失败时同时回滚本次创建的文档和来源。
        if (items.update(
                        null,
                        new LambdaUpdateWrapper<GitImportBatchItem>()
                                .eq(GitImportBatchItem::getId, item.getId())
                                .eq(GitImportBatchItem::getRevision, item.getRevision())
                                .eq(GitImportBatchItem::getStatus, GitImportStatus.PENDING)
                                .set(GitImportBatchItem::getRevision, item.getRevision() + 1)
                                .set(GitImportBatchItem::getStatus, status)
                                .set(GitImportBatchItem::getFailureReason, reason)
                                .set(GitImportBatchItem::getDocumentId, task == null ? null : task.getDocumentId())
                                .set(GitImportBatchItem::getTaskId, task == null ? null : task.getId()))
                != 1) {
            throw new BusinessException(GitErrorCode.ITEM_REVISION_CONFLICT);
        }
    }

    public List<DocumentGitSource> sourcesForDocument(Long kbId, Long documentId) {
        return sources.selectList(new LambdaQueryWrapper<DocumentGitSource>()
                .eq(DocumentGitSource::getKnowledgeBaseId, kbId)
                .eq(DocumentGitSource::getDocumentId, documentId)
                .orderByAsc(DocumentGitSource::getId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteSources(Long kbId, Long documentId) {
        sources.delete(new LambdaQueryWrapper<DocumentGitSource>()
                .eq(DocumentGitSource::getKnowledgeBaseId, kbId)
                .eq(DocumentGitSource::getDocumentId, documentId));
    }
}
