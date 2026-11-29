package com.lnjecit.knowledge.assistant.ingestion.git;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Selection;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Submission;
import com.lnjecit.knowledge.assistant.ingestion.upload.DocumentImportService;
import com.lnjecit.knowledge.assistant.ingestion.upload.DocumentImportService.GitOutcome;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GitImportService {
    private final GitImportRepository repository;
    private final LocalGitRepositoryService git;
    private final DocumentImportService documents;
    private final KnowledgeBaseService knowledge;

    public GitImportService(
            GitImportRepository repository,
            LocalGitRepositoryService git,
            DocumentImportService documents,
            KnowledgeBaseService knowledge) {
        this.repository = repository;
        this.git = git;
        this.documents = documents;
        this.knowledge = knowledge;
    }

    @Transactional(propagation = Propagation.NEVER)
    public GitOutcome submit(Long kbId, long userId, Submission submission) throws Exception {
        git.authorize(userId);
        knowledge.requireOwned(kbId, userId);
        Selection selection = repository.requirePending(kbId, submission);
        // 已确认清单和提交来自数据库，浏览快照过期后仍可读取固定提交。
        byte[] bytes;
        try {
            bytes = git.readBatchBlob(userId, selection);
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == GitErrorCode.DISABLED || ex.getErrorCode() == GitErrorCode.FORBIDDEN) throw ex;
            repository.recordFailure(selection, "读取文件失败：" + ex.getErrorCode().getMessage());
            throw ex;
        }
        try {
            return documents.receiveGit(kbId, submission, bytes);
        } catch (BusinessException ex) {
            if (ex.getErrorCode() != GitErrorCode.ITEM_REVISION_CONFLICT
                    && ex.getErrorCode() != CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND
                    && ex.getErrorCode() != CommonErrorCode.NOT_FOUND) {
                repository.recordFailure(
                        selection, "提交文件失败：" + ex.getErrorCode().getMessage());
            }
            throw ex;
        } catch (RuntimeException ex) {
            // 条件更新只接受尚未提交的原版本，提交结果不明确时保留已落库的成功回执。
            repository.recordFailure(selection, "提交文件失败，请稍后重试");
            throw ex;
        }
    }
}
