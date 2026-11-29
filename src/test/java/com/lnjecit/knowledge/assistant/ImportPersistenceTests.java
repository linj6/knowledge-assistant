package com.lnjecit.knowledge.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.infrastructure.BusinessHttpTestSecurity;
import com.lnjecit.knowledge.assistant.infrastructure.storage.OriginalFileStore;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkRepository;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkService;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingConfig;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingStrategy;
import com.lnjecit.knowledge.assistant.ingestion.dto.ImportTaskResponse;
import com.lnjecit.knowledge.assistant.ingestion.embedding.EmbeddingProperties;
import com.lnjecit.knowledge.assistant.ingestion.embedding.EmbeddingRepository;
import com.lnjecit.knowledge.assistant.ingestion.embedding.EmbeddingService;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.CreateRequest;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.Detail;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.Item;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBrowseSnapshotStore.View;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Submission;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportService;
import com.lnjecit.knowledge.assistant.ingestion.git.GitRepositoryProperties;
import com.lnjecit.knowledge.assistant.ingestion.git.LocalGitRepositoryService;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatch;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportBatchItem;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportStatus;
import com.lnjecit.knowledge.assistant.ingestion.indexing.EsIndexService;
import com.lnjecit.knowledge.assistant.ingestion.publish.IndexPublishService;
import com.lnjecit.knowledge.assistant.ingestion.task.ClaimedTask;
import com.lnjecit.knowledge.assistant.ingestion.task.IngestionTaskProcessor;
import com.lnjecit.knowledge.assistant.ingestion.task.TaskExecutionException;
import com.lnjecit.knowledge.assistant.ingestion.task.TaskProcessingRepository;
import com.lnjecit.knowledge.assistant.ingestion.task.TaskService;
import com.lnjecit.knowledge.assistant.ingestion.task.TaskWorker;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.ingestion.upload.DocumentImportRepository;
import com.lnjecit.knowledge.assistant.ingestion.upload.DocumentImportService;
import com.lnjecit.knowledge.assistant.ingestion.verification.EsIntegrityService;
import com.lnjecit.knowledge.assistant.ingestion.verification.IndexVerificationService;
import com.lnjecit.knowledge.assistant.ingestion.verification.PgIntegrityService;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class ImportPersistenceTests {
    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
                            "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                    .asCompatibleSubstituteFor("postgres"))
            .withImagePullPolicy(image -> false);

    @Configuration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        TestStore testStore() {
            return new TestStore();
        }
    }

    static class TestStore implements OriginalFileStore {
        final ConcurrentMap<String, byte[]> objects = new ConcurrentHashMap<>();
        final AtomicBoolean failPut = new AtomicBoolean();
        final AtomicBoolean failDelete = new AtomicBoolean();
        volatile CyclicBarrier barrier;

        public void put(String key, byte[] bytes) {
            if (failPut.get()) throw new IllegalStateException("upload failure");
            objects.put(key, bytes);
            if (barrier != null)
                try {
                    barrier.await(20, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
        }

        public void copy(String source, String target) {
            objects.put(target, objects.get(source).clone());
        }

        public byte[] read(String key) {
            return objects.get(key);
        }

        public void delete(String key) {
            if (failDelete.get()) throw new IllegalStateException("cleanup failure");
            objects.remove(key);
        }
    }

    @Test
    void gitReceiptsSourcesAndObjectCompensation(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        SpringApplication app = new SpringApplication(
                KnowledgeAssistantApplication.class, StorageConfig.class, BusinessHttpTestSecurity.class);
        try (ConfigurableApplicationContext context = app.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--server.port=0")) {
            Long kb = context.getBean(KnowledgeBaseService.class)
                    .create(42L, "git", null)
                    .getId();
            DocumentImportService service = context.getBean(DocumentImportService.class);
            DocumentQueryService queries = context.getBean(DocumentQueryService.class);
            GitImportRepository git = context.getBean(GitImportRepository.class);
            TestStore store = context.getBean(TestStore.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            byte[] first = {65};
            byte[] second = {66};
            gitCommand(root, "init", "-b", "main");
            Files.write(root.resolve("one.md"), first);
            Files.write(root.resolve("same.md"), first);
            gitCommand(root, "add", "one.md", "same.md");
            gitCommand(
                    root,
                    "-c",
                    "user.name=Test",
                    "-c",
                    "user.email=test@example.test",
                    "-c",
                    "commit.gpgsign=false",
                    "commit",
                    "-m",
                    "initial");
            GitRepositoryProperties properties = context.getBean(GitRepositoryProperties.class);
            properties.setEnabled(true);
            properties.setAllowedUserIds(Set.of(42L));
            properties.setRepositories(Map.of(
                    "repo",
                    new GitRepositoryProperties.Repository(
                            "Test", root.toString(), "https://github.com/example/notes")));
            View snapshot = context.getBean(LocalGitRepositoryService.class).createSnapshot(42L, "repo");
            GitBatchService batches = context.getBean(GitBatchService.class);
            GitImportService imports = context.getBean(GitImportService.class);
            CreateRequest request = new CreateRequest("confirmed", snapshot.snapshotId(), List.of("one.md", "same.md"));
            String base = "/knowledge-bases/" + kb;
            String batchPath = base + "/git-import-batches";
            JsonNode createdBatch = gitApi(context, batchPath, request);
            Long batchId = Long.valueOf(createdBatch.path("batch").path("id").asString());
            assertThat(batches.create(kb, 42L, request)).isEqualTo(batchId);
            assertThat(batches.recent(kb, 42L))
                    .extracting(GitBatchService.Batch::id)
                    .containsExactly(batchId);
            Long otherKb = context.getBean(KnowledgeBaseService.class)
                    .create(42L, "other", null)
                    .getId();
            assertThatThrownBy(() -> batches.detail(otherKb, 42L, batchId)).isInstanceOf(BusinessException.class);
            Item pending = batches.detail(kb, 42L, batchId).items().getFirst();
            Submission original = new Submission(batchId, pending.id(), pending.revision());
            // 配置暂时移除，固定提交仍可在恢复仓库后用最新回执重试。
            Map<String, GitRepositoryProperties.Repository> configured = properties.getRepositories();
            properties.setRepositories(Map.of());
            assertThatThrownBy(() -> imports.submit(kb, 42L, original)).isInstanceOf(BusinessException.class);
            Item failed = batches.detail(kb, 42L, batchId).items().getFirst();
            assertThat(failed.failureReason()).startsWith("读取文件失败");
            assertThat(failed.revision()).isEqualTo(1L);
            properties.setRepositories(configured);
            assertThatThrownBy(() -> imports.submit(kb, 42L, original)).isInstanceOf(BusinessException.class);
            String submitPath = batchPath + "/" + batchId + "/items/" + failed.id() + ":submit";
            Files.write(root.resolve("one.md"), second);
            gitCommand(root, "add", "one.md");
            gitCommand(
                    root,
                    "-c",
                    "user.name=Test",
                    "-c",
                    "user.email=test@example.test",
                    "-c",
                    "commit.gpgsign=false",
                    "commit",
                    "-m",
                    "changed");
            JsonNode receipt = gitApi(
                    context, submitPath, Map.of("revision", failed.revision().toString()));
            assertThat(receipt.path("items").get(0).path("status").asString()).isEqualTo("CREATED");
            Long document =
                    Long.valueOf(receipt.path("items").get(0).path("documentId").asString());
            Detail accepted = batches.detail(kb, 42L, batchId);
            JsonNode sources = gitApi(context, base + "/documents/" + document + "/git-sources", null);
            assertThat(sources.get(0).path("versionUrl").asString())
                    .isEqualTo("https://github.com/example/notes/blob/" + snapshot.commitSha() + "/one.md");
            properties.setEnabled(false);
            assertThat(gitApi(context, base + "/documents/" + document + "/git-sources", null))
                    .isEqualTo(sources);
            properties.setEnabled(true);
            assertThat(accepted.submitted()).isOne();
            assertThat(accepted.indexing()).isOne();
            assertThat(accepted.submissionFailed()).isZero();
            Item remaining = accepted.items().get(1);
            JsonNode reused = gitApi(
                    context,
                    batchPath + "/" + batchId + "/items/" + remaining.id() + ":submit",
                    Map.of("revision", remaining.revision().toString()));
            assertThat(reused.path("items").get(1).path("status").asString()).isEqualTo("REUSED");
            assertThat(reused.path("submitted").asInt()).isEqualTo(2);
            assertThat(reused.path("indexing").asInt()).isOne();
            publishOffline(context, kb, accepted.items().getFirst().task().importTaskId());
            JsonNode published = gitApi(context, batchPath + "/" + batchId, null);
            assertThat(published.path("published").asInt()).isOne();
            assertThat(published.path("items").get(1).path("documentStatus").asString())
                    .isEqualTo("PUBLISHED");
            assertThat(service.receiveGit(kb, batch(git, kb, "one.md"), first)
                            .outcome()
                            .task()
                            .documentId())
                    .isEqualTo(document);
            assertThat(service.receiveGit(kb, batch(git, kb, "other/two.md"), first)
                            .status())
                    .isEqualTo(GitImportStatus.REUSED);
            DocumentImportService.Outcome uploaded = service.receive(kb, ImportTests.file("upload.md", second));
            assertThat(service.receiveGit(kb, batch(git, kb, "upload-linked.md"), second)
                            .outcome()
                            .task()
                            .documentId())
                    .isEqualTo(uploaded.task().documentId());
            assertThat(service.receiveGit(kb, batch(git, kb, "one.md"), second).status())
                    .isEqualTo(GitImportStatus.SOURCE_CHANGED);
            assertThat(queries.gitSources(kb, document, 42L)).hasSize(3);
            assertThatThrownBy(() -> queries.gitSources(kb, document, 43L)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service.receiveGit(kb, original, first)).isInstanceOf(BusinessException.class);

            Submission left = batch(git, kb, "race.md");
            Submission right = batch(git, kb, "race.md");
            store.barrier = new CyclicBarrier(2);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<GitImportStatus> one = executor.submit(
                        () -> service.receiveGit(kb, left, new byte[] {67}).status());
                Future<GitImportStatus> two = executor.submit(
                        () -> service.receiveGit(kb, right, new byte[] {68}).status());
                assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder(GitImportStatus.CREATED, GitImportStatus.SOURCE_CHANGED);
            } finally {
                store.barrier = null;
            }
            assertThat(store.objects).hasSize(3);

            Submission shared = batch(git, kb, "shared.md");
            store.barrier = new CyclicBarrier(2);
            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                Callable<String> attempt = () -> {
                    try {
                        return service.receiveGit(kb, shared, new byte[] {69})
                                .status()
                                .name();
                    } catch (BusinessException ex) {
                        return ex.getErrorCode().toString();
                    }
                };
                Future<String> one = executor.submit(attempt);
                Future<String> two = executor.submit(attempt);
                assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder("CREATED", "ITEM_REVISION_CONFLICT");
            } finally {
                store.barrier = null;
            }
            assertThat(store.objects).hasSize(4);

            Submission rollback = batch(git, kb, "rollback.md");
            jdbc.execute("ALTER TABLE git_import_batch_item ADD CHECK (path <> 'rollback.md' OR revision = 0)");
            assertThatThrownBy(() -> service.receiveGit(kb, rollback, new byte[] {70}))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            for (String table :
                    List.of("document", "document_index_version", "document_import_task", "document_git_source")) {
                long expected = table.equals("document_git_source") ? 6 : 4;
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class))
                        .isEqualTo(expected);
            }
            assertThat(store.objects).hasSize(4);
            assertThat(git.requirePending(kb, rollback).item().getRevision()).isZero();

            assertThatThrownBy(() -> jdbc.update(
                            """
                    INSERT INTO document_git_source(id, knowledge_base_id, document_id, repository_key, branch, path, commit_sha)
                    SELECT -1, knowledge_base_id, document_id, repository_key, branch, path, commit_sha
                    FROM document_git_source WHERE document_id = ? AND path = 'one.md'
                    """,
                            document))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThatThrownBy(() -> jdbc.update(
                            """
                    INSERT INTO git_import_batch(id, knowledge_base_id, repository_key, branch, snapshot_id, commit_sha, request_id, created_at)
                    SELECT -1, knowledge_base_id, repository_key, branch, snapshot_id, commit_sha, request_id, created_at
                    FROM git_import_batch WHERE id = ?
                    """,
                            original.batchId()))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThatThrownBy(() -> jdbc.update(
                            """
                    INSERT INTO git_import_batch_item(id, batch_id, path)
                    SELECT -1, batch_id, path FROM git_import_batch_item WHERE id = ?
                    """,
                            original.itemId()))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

            jdbc.update(
                    """
                    INSERT INTO document(id, knowledge_base_id, filename, content_hash, object_key)
                    SELECT -n, ?, 'capacity.md', lpad(n::text, 64, '0'), 'capacity-' || n
                    FROM generate_series(1, 996) n
                    """,
                    kb);
            assertThat(service.receiveGit(kb, batch(git, kb, "full.md"), first).status())
                    .isEqualTo(GitImportStatus.REUSED);
            jdbc.update("DELETE FROM document WHERE knowledge_base_id=? AND id < 0", kb);

            queries.delete(kb, document, 42L);
            assertThat(git.sourcesForDocument(kb, document)).isEmpty();
            assertThat(batches.detail(kb, 42L, batchId).items().getFirst().documentStatus())
                    .isEqualTo("DELETED");
            assertThat(jdbc.queryForObject(
                            "SELECT document_id FROM git_import_batch_item WHERE id=?", Long.class, original.itemId()))
                    .isEqualTo(document);
            assertThat(service.receiveGit(kb, batch(git, kb, "one.md"), first).status())
                    .isEqualTo(GitImportStatus.CREATED);
        }
    }

    private void publishOffline(ConfigurableApplicationContext context, Long kbId, Long taskId) {
        TaskService tasks = context.getBean(TaskService.class);
        ClaimedTask claim = tasks.claimById(taskId, "git-offline-test").orElseThrow();
        // 仅替代模型和 ES 的外部调用，实际执行 Worker、切分、向量入库和发布事务。
        OpenAiEmbeddingModel model = mock(OpenAiEmbeddingModel.class);
        when(model.getOptions())
                .thenReturn(OpenAiEmbeddingOptions.builder()
                        .model("text-embedding-v4")
                        .dimensions(1024)
                        .build());
        float[] vector = new float[1024];
        vector[0] = 1;
        when(model.call(any(EmbeddingRequest.class)))
                .thenReturn(new EmbeddingResponse(List.of(new Embedding(vector, 0))));
        EmbeddingService embedding = new EmbeddingService(
                model, context.getBean(EmbeddingRepository.class), context.getBean(EmbeddingProperties.class));
        EsIntegrityService es = mock(EsIntegrityService.class);
        when(es.verify(eq(kbId), eq(claim.documentId()), eq(claim.indexVersionId()), anyList()))
                .thenReturn(new EsIntegrityService.Result(1, 1, 1));
        IngestionTaskProcessor processor = new IngestionTaskProcessor(
                context.getBean(TaskProcessingRepository.class),
                context.getBean(ChunkRepository.class),
                context.getBean(TestStore.class),
                context.getBean(ChunkService.class),
                embedding,
                mock(EsIndexService.class),
                new IndexVerificationService(context.getBean(PgIntegrityService.class), es),
                context.getBean(IndexPublishService.class));
        new TaskWorker(tasks, processor).execute(claim);
    }

    private JsonNode gitApi(ConfigurableApplicationContext context, String path, Object body) throws Exception {
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        JsonMapper json = context.getBean(JsonMapper.class);
        HttpRequest.Builder request =
                BusinessHttpTestSecurity.request(context, URI.create("http://localhost:" + port + "/api/v1" + path));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        HttpResponse<String> response =
                HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body()).path("data");
    }

    private void gitCommand(Path root, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        byte[] output = process.getInputStream().readAllBytes();
        assertThat(process.waitFor())
                .as(new String(output, java.nio.charset.StandardCharsets.UTF_8))
                .isZero();
    }

    private Submission batch(GitImportRepository repository, Long kb, String path) {
        return batch(
                repository, kb, path, new View(UUID.randomUUID().toString(), "repo", "main", "0".repeat(40), null));
    }

    private Submission batch(GitImportRepository repository, Long kb, String path, View snapshot) {
        GitImportBatch batch = new GitImportBatch();
        batch.setKnowledgeBaseId(kb);
        batch.setRepositoryKey(snapshot.repositoryKey());
        batch.setBranch(snapshot.branch());
        batch.setSnapshotId(snapshot.snapshotId());
        batch.setRequestId(UUID.randomUUID().toString());
        batch.setCommitSha(snapshot.commitSha());
        batch.setCreatedAt(java.time.Instant.now());
        GitImportBatchItem item = new GitImportBatchItem();
        item.setPath(path);
        repository.createBatch(42L, batch, List.of(item));
        return new Submission(batch.getId(), item.getId(), 0);
    }

    @Test
    void realMultipartBoundariesAndConfiguredSnapshots() throws Exception {
        SpringApplication app = new SpringApplication(
                KnowledgeAssistantApplication.class, StorageConfig.class, BusinessHttpTestSecurity.class);
        try (ConfigurableApplicationContext context = app.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--server.port=0",
                "--assistant.model.embedding-model=text-embedding-v4",
                "--assistant.model.dimensions=1024")) {
            Long kb = context.getBean(KnowledgeBaseService.class)
                    .create(42L, "http", null)
                    .getId();
            int port = ((org.springframework.boot.web.server.context.WebServerApplicationContext) context)
                    .getWebServer()
                    .getPort();
            String url = "http://localhost:" + port + "/api/v1/knowledge-bases/" + kb + "/documents:import";
            assertThat(upload(context, url, "limit.md", 2097152, 'a').statusCode())
                    .isEqualTo(202);
            assertThat(upload(context, url, "large.txt", 2097153, 'a').statusCode())
                    .isEqualTo(413);
            context.getBean(com.lnjecit.knowledge.assistant.ingestion.upload.UploadProperties.class)
                    .setMaxFileBytes(16);
            assertThat(upload(context, url, "small.txt", 17, 'b').statusCode()).isEqualTo(400);
            java.net.http.HttpResponse<String> txt = upload(context, url, "small.txt", 16, 'b');
            assertThat(txt.statusCode()).isEqualTo(202);
            assertThat(txt.body()).contains("RECEIVED", "importTaskId", "documentId");
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM document_index_version WHERE embedding_model='text-embedding-v4' AND embedding_dimension=1024",
                            Integer.class))
                    .isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM document", Integer.class))
                    .isEqualTo(2);
        }
    }

    @Test
    void manualRetryCompetesWithRetriesAndDeletes() throws Exception {
        SpringApplication app = new SpringApplication(
                KnowledgeAssistantApplication.class, StorageConfig.class, BusinessHttpTestSecurity.class);
        try (ConfigurableApplicationContext context = app.run(
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--server.port=0",
                        "--assistant.model.enabled=false",
                        "--assistant.elasticsearch.enabled=false");
                ExecutorService executor = Executors.newFixedThreadPool(2)) {
            DocumentImportService imports = context.getBean(DocumentImportService.class);
            KnowledgeBaseService knowledge = context.getBean(KnowledgeBaseService.class);
            DocumentQueryService documents = context.getBean(DocumentQueryService.class);
            TaskService tasks = context.getBean(TaskService.class);
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            Long kb = knowledge.create(42L, "retry", null).getId();
            ImportTaskResponse initial = imports.receive(kb, ImportTests.file("a.txt", new byte[] {65}))
                    .task();
            Long id = initial.importTaskId();
            assertThat(retryCode(() -> imports.retryOwned(id, 43L))).isEqualTo(CommonErrorCode.NOT_FOUND);
            assertThat(retryCode(() -> imports.retryOwned(id, 42L)))
                    .isEqualTo(CommonErrorCode.IMPORT_TASK_RETRY_CONFLICT);
            assertThat(retryCode(() -> imports.retryOwned(Long.MAX_VALUE, 42L))).isEqualTo(CommonErrorCode.NOT_FOUND);
            ClaimedTask claim = tasks.claimById(id, "worker").orElseThrow();
            assertThat(retryCode(() -> imports.retryOwned(id, 42L)))
                    .isEqualTo(CommonErrorCode.IMPORT_TASK_RETRY_CONFLICT);
            tasks.fail(claim, TaskExecutionException.Code.MODEL_TIMEOUT);
            assertThat(retryCode(() -> imports.retryOwned(id, 42L)))
                    .isEqualTo(CommonErrorCode.IMPORT_TASK_RETRY_CONFLICT);
            jdbc.update("UPDATE document_import_task SET next_retry_at=NULL,attempt_count=4 WHERE id=?", id);
            jdbc.update("UPDATE document_index_version SET status='FAILED' WHERE document_id=?", initial.documentId());
            assertThat(retryCode(() -> imports.retryOwned(id, 42L)))
                    .isEqualTo(CommonErrorCode.IMPORT_VERSION_NOT_RECOVERABLE);
            jdbc.update(
                    "UPDATE document_index_version SET status='VERIFIED',expected_chunk_count=1 WHERE document_id=?",
                    initial.documentId());
            DocumentImportRepository importRecords = context.getBean(DocumentImportRepository.class);
            ImportTask previousFailure = importRecords.find(id);
            CyclicBarrier gate = new CyclicBarrier(2);
            Callable<Object> retry = () -> {
                gate.await(10, TimeUnit.SECONDS);
                return retryCode(() -> imports.retryOwned(id, 42L));
            };
            Future<Object> first = executor.submit(retry);
            Future<Object> second = executor.submit(retry);
            assertThat(java.util.List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("OK", CommonErrorCode.IMPORT_TASK_RETRY_CONFLICT);
            ImportTaskResponse updated = imports.getOwned(id, 42L);
            assertThat(updated.status()).isEqualTo("RECEIVED");
            assertThat(updated.documentId()).isEqualTo(initial.documentId());
            assertThat(updated.chunkingConfig()).isEqualTo(initial.chunkingConfig());
            assertThat(retryCode(() -> documents.delete(kb, initial.documentId(), 42L)))
                    .isEqualTo(CommonErrorCode.DOCUMENT_BUSY);
            assertThat(retryCode(() -> knowledge.delete(kb, 42L))).isEqualTo(CommonErrorCode.KNOWLEDGE_BASE_BUSY);
            tasks.fail(tasks.claimById(id, "retry-worker").orElseThrow(), TaskExecutionException.Code.MODEL_TIMEOUT);
            assertThat(jdbc.queryForObject(
                            "SELECT attempt_count=1 AND claim_epoch=2 AND next_retry_at IS NOT NULL FROM document_import_task WHERE id=?",
                            Boolean.class,
                            id))
                    .isTrue();

            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            jdbc.update("UPDATE document_import_task SET next_retry_at=NULL WHERE id=?", id);
            assertThat(retryCode(() -> transaction.executeWithoutResult(status -> {
                        knowledge.lockOwnedActive(kb, 42L);
                        importRecords.retry(previousFailure);
                    })))
                    .isEqualTo(CommonErrorCode.IMPORT_TASK_RETRY_CONFLICT);
            for (boolean deleteKnowledge : new boolean[] {false, true}) {
                jdbc.update("UPDATE document_import_task SET next_retry_at=NULL WHERE id=?", id);
                Future<Object> losingRetry = transaction.execute(status -> {
                    if (deleteKnowledge) knowledge.delete(kb, 42L);
                    else documents.delete(kb, initial.documentId(), 42L);
                    return executor.submit(() -> retryCode(() -> imports.retryOwned(id, 42L)));
                });
                assertThat(losingRetry.get(10, TimeUnit.SECONDS)).isEqualTo(CommonErrorCode.NOT_FOUND);
                if (!deleteKnowledge)
                    jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=?", initial.documentId());
            }
        }
    }

    private static Object retryCode(Runnable operation) {
        try {
            operation.run();
            return "OK";
        } catch (BusinessException failure) {
            return failure.getErrorCode();
        }
    }

    private static java.net.http.HttpResponse<String> upload(
            ConfigurableApplicationContext context, String url, String name, int size, char content) throws Exception {
        String boundary = "m103-boundary";
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
                + "\"\r\nContent-Type: text/plain\r\n\r\n"
                + String.valueOf(content).repeat(size) + "\r\n--" + boundary + "--\r\n";
        return java.net.http.HttpClient.newHttpClient()
                .send(
                        BusinessHttpTestSecurity.request(context, java.net.URI.create(url))
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body))
                                .build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void transactionDeduplicationAndCompensation(org.springframework.boot.test.system.CapturedOutput output)
            throws Exception {
        SpringApplication app = new SpringApplication(
                KnowledgeAssistantApplication.class, StorageConfig.class, BusinessHttpTestSecurity.class);
        try (ConfigurableApplicationContext context = app.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--server.port=0")) {
            DocumentImportService service = context.getBean(DocumentImportService.class);
            TestStore store = context.getBean(TestStore.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            KnowledgeBaseService knowledge = context.getBean(KnowledgeBaseService.class);
            Long kb = knowledge.create(42L, "one", null).getId();
            Long other = knowledge.create(42L, "two", null).getId();
            byte[] bytes = new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf, 65};
            DocumentImportService.Outcome first = service.receive(kb, ImportTests.file("a.md", bytes));
            assertThat(first.duplicate()).isFalse();
            String snapshot = jdbc.queryForObject(
                    "SELECT chunking_config FROM document_index_version WHERE document_id=?",
                    String.class,
                    first.task().documentId());
            com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingProperties properties =
                    context.getBean(com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingProperties.class);
            properties.setChunkSize(700);
            assertThat(context.getBean(tools.jackson.databind.json.JsonMapper.class)
                            .readValue(snapshot, ChunkingConfig.class))
                    .isEqualTo(new ChunkingConfig(
                            2,
                            com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingStrategy.FIXED_CODE_POINT,
                            800,
                            120));
            assertThat(first.task().status()).isEqualTo("RECEIVED");
            DocumentImportService.Outcome duplicate =
                    service.receive(kb, ImportTests.file("b.txt", bytes), ChunkingStrategy.FIXED_CODE_POINT, 400, 50);
            assertThat(duplicate.duplicate()).isTrue();
            assertThat(duplicate.task().importTaskId()).isEqualTo(first.task().importTaskId());
            assertThat(duplicate.task().chunkingConfig()).isEqualTo(first.task().chunkingConfig());
            assertThat(service.getOwned(first.task().importTaskId(), 42L).chunkingConfig())
                    .isEqualTo(first.task().chunkingConfig());
            assertThat(service.receive(other, ImportTests.file("a.txt", bytes)).duplicate())
                    .isFalse();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM document WHERE active_version_id IS NULL", Integer.class))
                    .isEqualTo(2);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM document_index_version WHERE status='BUILDING' AND published_at IS NULL AND expected_chunk_count=0 AND chunking_config LIKE '%FIXED_CODE_POINT%'",
                            Integer.class))
                    .isEqualTo(2);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM document_import_task t JOIN document_index_version v ON t.index_version_id=v.id AND t.document_id=v.document_id WHERE t.status='PENDING'",
                            Integer.class))
                    .isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM document_chunk", Integer.class))
                    .isZero();
            for (String key : jdbc.queryForList("SELECT object_key FROM document", String.class))
                assertThat(store.read(key)).isEqualTo(bytes);
            assertThatThrownBy(() -> service.receive(1L, ImportTests.file("a.md", bytes)))
                    .isInstanceOf(com.lnjecit.knowledge.assistant.common.error.BusinessException.class);
            store.barrier = new CyclicBarrier(2);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Callable<DocumentImportService.Outcome> request =
                        () -> service.receive(kb, ImportTests.file("race.txt", new byte[] {66}));
                Future<DocumentImportService.Outcome> a = executor.submit(request);
                Future<DocumentImportService.Outcome> b = executor.submit(request);
                DocumentImportService.Outcome x = a.get(30, TimeUnit.SECONDS);
                DocumentImportService.Outcome y = b.get(30, TimeUnit.SECONDS);
                assertThat(x.task().documentId()).isEqualTo(y.task().documentId());
                assertThat(x.duplicate()).isNotEqualTo(y.duplicate());
            } finally {
                executor.shutdownNow();
                store.barrier = null;
            }
            assertThat(store.objects).hasSize(3);
            jdbc.execute("ALTER TABLE document_import_task ADD CONSTRAINT test_reject_task CHECK (false) NOT VALID");
            assertThatThrownBy(() -> service.receive(kb, ImportTests.file("fail.txt", new byte[] {67})))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(store.objects).hasSize(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM document", Integer.class))
                    .isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM document_index_version", Integer.class))
                    .isEqualTo(3);
            store.failDelete.set(true);
            assertThatThrownBy(() -> service.receive(kb, ImportTests.file("fail.txt", new byte[] {68})))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(store.objects).hasSize(5);
            assertThat(output.getOut()).contains("ORIGINAL_OBJECT_CLEANUP_FAILED");
            store.failDelete.set(false);
            store.failPut.set(true);
            assertThatThrownBy(() -> service.receive(kb, ImportTests.file("fail.txt", new byte[] {69})))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM document_import_task", Integer.class))
                    .isEqualTo(3);

            store.failPut.set(false);
            jdbc.execute("ALTER TABLE document_import_task DROP CONSTRAINT test_reject_task");
            jdbc.update(
                    "UPDATE document_import_task SET status='FAILED' WHERE id=?",
                    first.task().importTaskId());
            String originalKey = jdbc.queryForObject(
                    "SELECT object_key FROM document WHERE id=?",
                    String.class,
                    first.task().documentId());
            DocumentImportService.Outcome replacement;
            TransactionTemplate deletion = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            AtomicReference<Future<DocumentImportService.Outcome>> reupload = new AtomicReference<>();
            try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
                deletion.executeWithoutResult(status -> {
                    context.getBean(com.lnjecit.knowledge.assistant.document.service.DocumentQueryService.class)
                            .delete(kb, first.task().documentId(), 42L);
                    reupload.set(worker.submit(
                            () -> service.receive(kb, ImportTests.file("replacement.md", bytes), null, 400, null)));
                    // 删除尚未提交，快速去重必须等待知识库行锁。
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    int waiting;
                    do {
                        jdbc.execute("SELECT pg_stat_clear_snapshot()");
                        waiting = jdbc.queryForObject(
                                """
                                SELECT count(*) FROM pg_stat_activity
                                WHERE datname=current_database() AND pg_backend_pid() = ANY(pg_blocking_pids(pid))
                                """,
                                Integer.class);
                    } while (waiting == 0 && System.nanoTime() < deadline);
                    assertThat(waiting).isEqualTo(1);
                });
                replacement = reupload.get().get(30, TimeUnit.SECONDS);
            }
            assertThatThrownBy(() -> service.getOwned(first.task().importTaskId(), 42L))
                    .isInstanceOf(com.lnjecit.knowledge.assistant.common.error.BusinessException.class);
            assertThat(replacement.duplicate()).isFalse();
            assertThat(replacement.task().chunkingConfig())
                    .isEqualTo(new ChunkingConfig(2, ChunkingStrategy.FIXED_CODE_POINT, 400, 120));
            assertThat(replacement.task().documentId())
                    .isNotEqualTo(first.task().documentId());
            assertThat(replacement.task().importTaskId())
                    .isNotEqualTo(first.task().importTaskId());
            assertThat(store.read(originalKey)).isEqualTo(bytes);
            assertThat(service.receive(kb, ImportTests.file("again.md", bytes))
                            .task()
                            .importTaskId())
                    .isEqualTo(replacement.task().importTaskId());
            assertThatThrownBy(() -> jdbc.update(
                            """
                    INSERT INTO document(id, knowledge_base_id, filename, content_hash, object_key)
                    SELECT 999, knowledge_base_id, filename, content_hash, object_key
                    FROM document WHERE id=?
                    """,
                            replacement.task().documentId()))
                    .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        }
    }
}
