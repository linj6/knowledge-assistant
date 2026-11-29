package com.lnjecit.knowledge.assistant.ingestion.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.entity.Document;
import com.lnjecit.knowledge.assistant.document.repository.DocumentQueryRepository;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.CreateRequest;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.Detail;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatch;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatchItem;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportStatus;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTaskStatus;
import com.lnjecit.knowledge.assistant.ingestion.task.mapper.ImportTaskMapper;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import java.util.List;
import org.junit.jupiter.api.Test;

class GitBatchTests {
    private final GitRepositoryProperties properties = new GitRepositoryProperties();
    private final GitImportRepository repository = mock(GitImportRepository.class);
    private final DocumentQueryRepository documents = mock(DocumentQueryRepository.class);
    private final ImportTaskMapper tasks = mock(ImportTaskMapper.class);
    private final KnowledgeBaseService knowledge = mock(KnowledgeBaseService.class);

    private GitBatchService service() {
        properties.setEnabled(true);
        properties.setAllowedUserIds(java.util.Set.of(42L, 43L));
        return new GitBatchService(
                new LocalGitRepositoryService(properties, null, new GitBrowseSnapshotStore(properties), null),
                repository,
                knowledge,
                documents,
                tasks);
    }

    @Test
    void expiredSnapshotOnlyRecoversMatchingPersistedManifest() {
        GitBatchService service = service();
        CreateRequest request = new CreateRequest("request", "expired", List.of("one.md", "two.md"));
        assertThatThrownBy(() -> service.create(1L, 42L, request))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(GitErrorCode.SNAPSHOT_EXPIRED));

        GitImportBatch batch = batch();
        when(repository.findBatch(1L, "request")).thenReturn(batch);
        when(repository.manifest(2L))
                .thenReturn(List.of(
                        item("two.md", GitImportStatus.PENDING, null), item("one.md", GitImportStatus.PENDING, null)));
        assertThat(service.create(1L, 42L, request)).isEqualTo(2L);
        assertThatThrownBy(() -> service.create(1L, 42L, new CreateRequest("request", "expired", List.of("one.md"))))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(GitErrorCode.BATCH_REQUEST_CONFLICT));
        assertThatThrownBy(() -> service.create(1L, 42L, new CreateRequest("request", "other", request.paths())))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(GitErrorCode.BATCH_REQUEST_CONFLICT));
    }

    @Test
    void authorizationPrecedesBatchLookup() {
        GitBatchService service = service();
        org.mockito.Mockito.doThrow(new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND))
                .when(knowledge)
                .requireOwned(1L, 43L);
        assertThatThrownBy(() -> service.detail(1L, 43L, 2L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.recent(1L, 44L))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(GitErrorCode.FORBIDDEN));
        properties.setEnabled(false);
        assertThatThrownBy(() -> service.recent(1L, 42L))
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getErrorCode())
                        .isEqualTo(GitErrorCode.DISABLED));
        verifyNoInteractions(repository);
    }

    @Test
    void separatesPathReceiptsFromUniqueNewTasksAndKeepsDeletedHistory() {
        GitBatchService service = service();
        GitImportBatchItem failed = item("read.md", GitImportStatus.PENDING, null);
        failed.setFailureReason("读取文件失败");
        when(repository.requireBatch(1L, 2L)).thenReturn(batch());
        when(repository.manifest(2L))
                .thenReturn(List.of(
                        item("one.md", GitImportStatus.CREATED, 10L),
                        item("same-content.md", GitImportStatus.REUSED, 10L),
                        item("previous.md", GitImportStatus.REUSED, 11L),
                        item("changed.md", GitImportStatus.SOURCE_CHANGED, null),
                        failed));
        ImportTask newTask = new ImportTask();
        newTask.setId(10L);
        newTask.setStatus(ImportTaskStatus.SUCCEEDED);
        ImportTask reusedTask = new ImportTask();
        reusedTask.setId(11L);
        reusedTask.setStatus(ImportTaskStatus.FAILED);
        when(tasks.selectByIds(List.of(10L, 11L))).thenReturn(List.of(newTask, reusedTask));
        Document current = new Document();
        current.setActiveVersionId(50L);
        when(documents.document(11L)).thenReturn(current);
        Detail detail = service.detail(1L, 42L, 2L);
        assertThat(detail.submitted()).isEqualTo(4);
        assertThat(detail.submissionFailed()).isOne();
        assertThat(detail.indexing()).isOne();
        assertThat(detail.published()).isOne();
        assertThat(detail.indexFailed()).isZero();
        assertThat(detail.items().getFirst().documentStatus()).isEqualTo("DELETED");
        assertThat(detail.items().get(2).documentStatus()).isEqualTo("PUBLISHED");
        assertThat(detail.items().get(2).task().status()).isEqualTo("FAILED");
    }

    private GitImportBatch batch() {
        GitImportBatch batch = new GitImportBatch();
        batch.setId(2L);
        batch.setSnapshotId("expired");
        return batch;
    }

    private GitImportBatchItem item(String path, GitImportStatus status, Long taskId) {
        GitImportBatchItem item = new GitImportBatchItem();
        item.setPath(path);
        item.setStatus(status);
        item.setTaskId(taskId);
        item.setDocumentId(taskId);
        return item;
    }
}
