package com.lnjecit.knowledge.assistant.ingestion.git;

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
        knowledge.requireOwned(kbId, userId);
        Selection selection = repository.requirePending(kbId, submission);
        // 已确认清单和提交来自数据库，浏览快照过期后仍可读取固定提交。
        byte[] bytes = git.readBatchBlob(userId, selection);
        return documents.receiveGit(kbId, submission, bytes);
    }
}
