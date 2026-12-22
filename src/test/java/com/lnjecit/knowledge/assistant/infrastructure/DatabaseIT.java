package com.lnjecit.knowledge.assistant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.auth.entity.User;
import com.lnjecit.knowledge.assistant.auth.repository.UserRepository;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.dto.TurnResponse;
import com.lnjecit.knowledge.assistant.conversation.entity.Conversation;
import com.lnjecit.knowledge.assistant.conversation.entity.Message;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageRole;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageStatus;
import com.lnjecit.knowledge.assistant.conversation.repository.ConversationRepository;
import com.lnjecit.knowledge.assistant.conversation.service.ConversationService;
import com.lnjecit.knowledge.assistant.conversation.service.TurnExecutor;
import com.lnjecit.knowledge.assistant.conversation.service.TurnHistoryService;
import com.lnjecit.knowledge.assistant.conversation.service.TurnService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryBackfillResponse;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryRecallRequest;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryResponse;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.dto.SemanticMemoryCandidate;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryEmbeddingStatus;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallProperties;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import com.lnjecit.knowledge.assistant.memory.service.MemoryService;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.model.RagCitation;
import com.lnjecit.knowledge.assistant.rag.model.RagError;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@org.testcontainers.junit.jupiter.Testcontainers
class DatabaseIT {
    @org.testcontainers.junit.jupiter.Container
    final org.testcontainers.postgresql.PostgreSQLContainer postgres =
            new org.testcontainers.postgresql.PostgreSQLContainer(org.testcontainers.utility.DockerImageName.parse(
                                    "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                            .asCompatibleSubstituteFor("postgres"))
                    .withImagePullPolicy(image -> false);

    private ConfigurableApplicationContext start(String... args) {
        var app = new SpringApplication(KnowledgeAssistantApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        // 所有启动路径强制使用容器连接，并关闭模型。
        java.util.List<String> options = new java.util.ArrayList<>(java.util.List.of(args));
        options.add("--spring.datasource.url=" + postgres.getJdbcUrl());
        options.add("--spring.datasource.username=" + postgres.getUsername());
        options.add("--spring.datasource.password=" + postgres.getPassword());
        if (options.stream().noneMatch(option -> option.startsWith("--assistant.model.enabled=")))
            options.add("--assistant.model.enabled=false");
        options.add("--assistant.model.online-authorized=false");
        options.add("--assistant.rerank.enabled=false");
        return app.run(options.toArray(String[]::new));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"disabled", "unconfigured", "unauthorized"})
    void memoryRemainsAvailableWithoutEmbedding(String mode) {
        boolean enabled = mode.equals("unauthorized");
        String embeddingModel = mode.equals("unconfigured") ? "" : "text-embedding-v4";
        try (ConfigurableApplicationContext context = start(
                "--assistant.model.enabled=" + enabled,
                "--assistant.model.embedding-model=" + embeddingModel,
                "--assistant.model.api-key=")) {
            assertThat(context.getBeansOfType(SharedEmbeddingService.class)).isEmpty();
            assertThat(context.getBeansOfType(org.springframework.ai.embedding.EmbeddingModel.class))
                    .isEmpty();
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.update(
                    "INSERT INTO app_user (id, username, password_hash, status) VALUES (1, 'offline', 'fixture', 'ACTIVE')");
            MemoryService service = context.getBean(MemoryService.class);
            UserMemoryRepository repository = context.getBean(UserMemoryRepository.class);
            service.updateSettings(1L, true);
            UserMemory global = service.create(1L, MemoryType.BACKGROUND, "global profile", null);
            UserMemory pending = service.create(1L, MemoryType.LEARNING_GOAL, "postgres topic", "postgres");
            UserMemory ready = service.create(1L, MemoryType.LEARNING_GOAL, "existing topic", "existing");
            float[] vector = new float[1024];
            vector[0] = 1;
            assertThat(repository.writeReadyEmbedding(
                            1L, ready.getId(), 0, vector, "text-embedding-v4", java.time.Instant.now()))
                    .isEqualTo(1);

            service.update(1L, pending.getId(), MemoryType.LEARNING_GOAL, "updated topic", "postgres", true);
            assertThat(service.list(1L)).hasSize(3);
            assertThat(context.getBean(MemoryRecallService.class).recall(1L, "postgres"))
                    .hasSize(2);
            assertThat(repository.findOwnedEmbedding(1L, pending.getId()).getEmbeddingStatus())
                    .isEqualTo(MemoryEmbeddingStatus.PENDING);
            assertThat(service.regenerate(1L, pending.getId()).getEmbeddingRevision())
                    .isEqualTo(1);
            assertThat(service.regenerate(1L, ready.getId()).getEmbeddingRevision())
                    .isZero();
            MemoryBackfillResponse offline = service.backfill(1L);
            assertThat(offline.attemptedCount()).isZero();
            assertThat(offline.remainingPendingCount()).isEqualTo(1);
            UserMemory existing = repository.findOwnedEmbedding(1L, ready.getId());
            assertThat(existing.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(existing.getEmbedding()).isEqualTo("[1" + ",0".repeat(1023) + "]");
            service.delete(1L, global.getId());
            assertThat(service.list(1L)).hasSize(2);
        }
    }

    @Test
    void regeneratesEligibleMemoryAndReusesCompatibleReady() {
        try (ConfigurableApplicationContext context = start()) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            UserMemory pending = service.create(1, MemoryType.OTHER, "recover", null);
            UserMemory disabled = service.create(1, MemoryType.OTHER, "disabled", null, false);
            UserMemory global = service.create(1, MemoryType.BACKGROUND, "global", null);
            long id = pending.getId();
            assertThat(service.regenerate(1, id).getEmbeddingRevision()).isZero();
            service.updateSettings(1, true);
            assertThat(service.regenerate(1, disabled.getId()).getEmbeddingRevision())
                    .isZero();
            assertThat(service.regenerate(1, global.getId()).getEmbeddingRevision())
                    .isZero();
            assertThatThrownBy(() -> service.regenerate(2, id)).hasMessageContaining("记忆不存在");
            verifyNoMoreInteractions(embedding);

            when(embedding.embed("recover")).thenThrow(ModelFailures.rerankFailure(ModelFailures.Kind.TIMEOUT));
            assertThat(service.regenerate(1, id).getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.FAILED);
            float[] vector = new float[1024];
            vector[0] = 1;
            org.mockito.Mockito.doReturn(vector).when(embedding).embed("recover");
            UserMemory ready = service.regenerate(1, id);
            assertThat(service.regenerate(1, id).getEmbeddingRevision()).isEqualTo(2);
            verify(embedding, times(2)).embed("recover");
            jdbc.update("UPDATE user_memory SET embedding_model='older-model' WHERE id=?", id);
            assertThat(MemoryResponse.from(service.list(1).stream()
                                    .filter(memory -> memory.getId() == id)
                                    .findFirst()
                                    .orElseThrow())
                            .embeddingStatus())
                    .isEqualTo("UNAVAILABLE");
            UserMemory recovered = service.regenerate(1, id);
            assertThat(recovered.getEmbeddingRevision()).isEqualTo(3);
            assertThat(recovered.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(recovered.getUpdatedAt()).isEqualTo(ready.getUpdatedAt());
        }
    }

    @Test
    void backfillsOneBoundedBatchAndCountsIndependentWriteBacks() {
        try (ConfigurableApplicationContext context = start()) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            UserMemory deleted = service.create(1, MemoryType.OTHER, "delete during batch", null);
            for (int index = 0; index < 11; index++) {
                service.create(1, MemoryType.OTHER, "batch " + index, null);
            }
            jdbc.update(
                    "INSERT INTO app_user (id, username, password_hash, status) VALUES (2, 'batch-other', 'fixture', 'ACTIVE')");
            UserMemory foreign = service.create(2, MemoryType.OTHER, "foreign pending", null);
            service.create(1, MemoryType.OTHER, "disabled", null, false);
            service.create(1, MemoryType.BACKGROUND, "global", null);
            jdbc.update("UPDATE user_memory SET updated_at=now() + interval '1 day' WHERE id=?", deleted.getId());
            jdbc.execute("ALTER TABLE user_memory ADD CHECK (content <> 'batch 10' OR embedding_status <> 'READY')");
            assertThat(service.backfill(1).attemptedCount()).isZero();
            service.updateSettings(1, true);
            float[] vector = new float[1024];
            vector[0] = 1;
            when(embedding.embedBatch(org.mockito.ArgumentMatchers.anyList())).thenAnswer(call -> {
                List<String> inputs = call.getArgument(0);
                assertThat(inputs)
                        .hasSize(10)
                        .contains("delete during batch", "batch 10")
                        .doesNotContain("disabled", "global", "foreign pending");
                assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
                service.delete(1, deleted.getId());
                return java.util.Collections.nCopies(inputs.size(), vector);
            });
            MemoryBackfillResponse result = service.backfill(1);
            assertThat(result.attemptedCount()).isEqualTo(10);
            assertThat(result.readyCount()).isEqualTo(8);
            assertThat(result.failedCount()).isZero();
            assertThat(result.skippedCount()).isEqualTo(1);
            assertThat(result.unconfirmedCount()).isEqualTo(1);
            assertThat(result.remainingPendingCount()).isEqualTo(3);
            verify(embedding).embedBatch(org.mockito.ArgumentMatchers.anyList());

            org.mockito.Mockito.doThrow(
                            ModelFailures.safe("EMBEDDING_BATCH", new IllegalArgumentException("invalid response")))
                    .when(embedding)
                    .embedBatch(org.mockito.ArgumentMatchers.anyList());
            MemoryBackfillResponse rejected = service.backfill(1);
            assertThat(rejected.attemptedCount()).isEqualTo(3);
            assertThat(rejected.failedCount()).isEqualTo(3);
            assertThat(rejected.readyCount()).isZero();
            assertThat(service.backfill(1).attemptedCount()).isZero();
            verify(embedding, times(2)).embedBatch(org.mockito.ArgumentMatchers.anyList());
            assertThat(context.getBean(UserMemoryRepository.class)
                            .findOwned(2, foreign.getId())
                            .getEmbeddingRevision())
                    .isZero();
        }
    }

    @Test
    void memoryCrudCommitsBeforeEmbeddingAndPreservesBusinessData() {
        try (ConfigurableApplicationContext context = start()) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            MemoryType topic = MemoryType.LEARNING_GOAL;
            assertThatThrownBy(() -> transaction.execute(status -> service.create(1, topic, "outer", null)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("MEMORY_WRITE_REQUIRES_NON_TRANSACTIONAL_CALLER");
            assertThat(service.list(1)).isEmpty();
            UserMemory pending = service.create(1, topic, "initial", null);
            assertThat(pending.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.PENDING);
            verifyNoMoreInteractions(embedding);
            service.updateSettings(1, true);

            when(embedding.embed("changed\n关键词：java,spring")).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                        .isFalse();
                assertThat(TransactionSynchronizationManager.getResourceMap()).isEmpty();
                assertThat(jdbc.queryForObject(
                                "SELECT content FROM user_memory WHERE id=?", String.class, pending.getId()))
                        .isEqualTo("changed");
                float[] vector = new float[1024];
                vector[0] = 1;
                return vector;
            });
            UserMemory ready = service.update(1, pending.getId(), topic, " changed ", " java, ,spring ", true);
            assertThat(ready.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(ready.getEmbeddingRevision()).isEqualTo(1);
            UserMemory disabled = service.update(1, ready.getId(), topic, "changed", "java,spring", false);
            assertThat(disabled.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(service.update(1, ready.getId(), topic, "changed", "java,spring", true)
                            .getEmbeddingRevision())
                    .isEqualTo(1);
            verify(embedding).embed("changed\n关键词：java,spring");
            verifyNoMoreInteractions(embedding);

            when(embedding.embed("saved")).thenThrow(ModelFailures.rerankFailure(ModelFailures.Kind.TIMEOUT));
            UserMemory failed = service.update(1, ready.getId(), topic, "saved", null, true);
            assertThat(failed.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.FAILED);
            assertThat(failed.getEmbeddingRevision()).isEqualTo(2);
            assertThat(service.list(1).getFirst().getContent()).isEqualTo("saved");
            service.update(1, ready.getId(), topic, "saved", null, true);
            verify(embedding).embed("saved");
            service.update(1, ready.getId(), topic, "saved", null, false);
            assertThat(service.update(1, ready.getId(), topic, "saved", null, true)
                            .getEmbeddingRevision())
                    .isEqualTo(3);
            verify(embedding, times(2)).embed("saved");
        }
    }

    @Test
    void memoryCrudReportsUnconfirmedWhenEmbeddingWriteBackFails() {
        try (ConfigurableApplicationContext context = start()) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            service.updateSettings(1, true);
            MemoryType topic = MemoryType.LEARNING_GOAL;
            UserMemory disabled = service.create(1, topic, "inactive", null, false);
            assertThat(disabled.getEnabled()).isFalse();
            assertThat(disabled.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.PENDING);
            verifyNoMoreInteractions(embedding);

            float[] vector = new float[1024];
            vector[0] = 1;
            when(embedding.embed("new topic")).thenReturn(vector);
            UserMemory ready = service.create(1, topic, "new topic", null);
            assertThat(ready.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(ready.getEmbeddingRevision()).isZero();
            UserMemory reused = service.update(1, ready.getId(), MemoryType.TECH_PREFERENCE, "new topic", null, true);
            assertThat(reused.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(reused.getEmbeddingRevision()).isZero();
            verify(embedding).embed("new topic");

            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute("ALTER TABLE user_memory ADD CHECK (content <> 'committed' OR embedding_status <> 'READY')");
            when(embedding.embed("committed")).thenReturn(vector);
            MemoryResponse response =
                    MemoryResponse.from(service.update(1, ready.getId(), topic, "committed", null, true));
            assertThat(response.content()).isEqualTo("committed");
            assertThat(response.embeddingStatus()).isNull();
            assertThat(response.embeddingStatusConfirmed()).isFalse();
            assertThat(response.operationWarning()).isEqualTo("MEMORY_EMBEDDING_STATUS_UNCONFIRMED");
            UserMemory persisted = context.getBean(UserMemoryRepository.class).findOwned(1, ready.getId());
            assertThat(persisted.getContent()).isEqualTo("committed");
            assertThat(persisted.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.PENDING);
            assertThat(persisted.getUpdatedAt()).isEqualTo(response.updatedAt());
        }
    }

    @Test
    void memoryCrudRejectsLateSuccessAndFailureAfterConcurrentChanges() throws Exception {
        try (ConfigurableApplicationContext context = start();
                ExecutorService executor = Executors.newSingleThreadExecutor()) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            MemoryType topic = MemoryType.LEARNING_GOAL;
            for (String operation : List.of("edit", "failed edit", "convert", "delete")) {
                service.updateSettings(1, false);
                long id = service.create(1, topic, operation, null).getId();
                service.updateSettings(1, true);
                CountDownLatch called = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                String input = operation + " in flight";
                when(embedding.embed(input)).thenAnswer(call -> {
                    called.countDown();
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    if (operation.equals("convert") || operation.equals("failed edit")) {
                        throw ModelFailures.rerankFailure(ModelFailures.Kind.TIMEOUT);
                    }
                    float[] vector = new float[1024];
                    vector[0] = 1;
                    return vector;
                });
                Future<UserMemory> inFlight = executor.submit(() -> service.update(1, id, topic, input, null, true));
                try {
                    assertThat(called.await(10, TimeUnit.SECONDS)).isTrue();
                    service.updateSettings(1, false);
                    switch (operation) {
                        case "edit", "failed edit" -> service.update(
                                1, id, topic, operation + " new input", null, true);
                        case "convert" -> service.update(1, id, MemoryType.BACKGROUND, input, null, true);
                        case "delete" -> service.delete(1, id);
                    }
                } finally {
                    release.countDown();
                }
                UserMemoryRepository repository = context.getBean(UserMemoryRepository.class);
                if (operation.equals("delete")) {
                    assertThatThrownBy(() -> inFlight.get(10, TimeUnit.SECONDS))
                            .hasCauseInstanceOf(BusinessException.class);
                    assertThat(repository.findOwned(1, id)).isNull();
                } else {
                    assertThat(inFlight.get(10, TimeUnit.SECONDS).getEmbeddingStatus())
                            .isNull();
                    UserMemory current = repository.findOwnedEmbedding(1, id);
                    assertThat(current.getEmbeddingRevision()).isEqualTo(2);
                    assertThat(current.getEmbedding()).isNull();
                    assertThat(current.getEmbeddingStatus())
                            .isEqualTo(
                                    operation.endsWith("edit")
                                            ? MemoryEmbeddingStatus.PENDING
                                            : MemoryEmbeddingStatus.NOT_REQUIRED);
                }
            }
        }
    }

    @Test
    void memoryCrudSerializesConcurrentCreatesAtCapacity() throws Exception {
        try (ConfigurableApplicationContext context = start();
                ExecutorService executor = Executors.newFixedThreadPool(2)) {
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            MemoryService service = memoryWithMock(context, embedding);
            for (int i = 0; i < 49; i++) {
                service.create(1, MemoryType.BACKGROUND, "entry " + i, null);
            }
            CountDownLatch start = new CountDownLatch(1);
            Callable<String> create = () -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    service.create(
                            1, MemoryType.BACKGROUND, Thread.currentThread().getName(), null);
                    return "CREATED";
                } catch (BusinessException failure) {
                    return failure.getMessage();
                }
            };
            Future<String> first = executor.submit(create);
            Future<String> second = executor.submit(create);
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(
                            "CREATED", new BusinessException(CommonErrorCode.MEMORY_LIMIT_REACHED).getMessage());
            assertThat(service.list(1)).hasSize(50);
            verifyNoMoreInteractions(embedding);
        }
    }

    private static MemoryService memoryWithMock(
            ConfigurableApplicationContext context, SharedEmbeddingService embedding) {
        new JdbcTemplate(context.getBean(DataSource.class))
                .update(
                        "INSERT INTO app_user (id, username, password_hash, status) VALUES (1, 'memory-fixture', 'fixture', 'ACTIVE')");
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("embedding", embedding);
        return new MemoryService(
                context.getBean(UserMemoryRepository.class),
                context.getBean(UserRepository.class),
                beans.getBeanProvider(SharedEmbeddingService.class),
                context.getBean(PlatformTransactionManager.class));
    }

    @Test
    void migrationAndVector() throws Exception {
        // 每个方法独立容器，先证明空库，再验证真实自动迁移。
        try (Connection connection = java.sql.DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                Statement sql = connection.createStatement();
                ResultSet rows = sql.executeQuery("SELECT to_regclass('public.flyway_schema_history')")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getString(1)).isNull();
        }
        // 临时表只在当前 JDBC 会话内存在。
        try (ConfigurableApplicationContext context = start()) {
            Flyway flyway = context.getBean(Flyway.class);
            DataSource dataSource = context.getBean(DataSource.class);
            var jdbc = new JdbcTemplate(dataSource);
            assertThat(jdbc.queryForObject("SELECT extversion FROM pg_extension WHERE extname='vector'", String.class))
                    .isEqualTo("0.8.0");
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM flyway_schema_history WHERE version='1' AND success", Integer.class))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM flyway_schema_history WHERE version='16' AND success", Integer.class))
                    .isEqualTo(1);
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            try (Connection connection = dataSource.getConnection();
                    Statement sql = connection.createStatement()) {
                sql.execute("CREATE TEMP TABLE vector_probe(id INT PRIMARY KEY, embedding vector(3))");
                sql.execute("INSERT INTO vector_probe VALUES (1,'[1,0,0]'),(2,'[0,1,0]')");
                try (ResultSet rows = sql.executeQuery(
                        "SELECT id, embedding <=> '[1,0,0]'::vector AS distance FROM vector_probe ORDER BY distance")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(1);
                    assertThat(rows.getDouble(2)).isCloseTo(0, within(1e-9));
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).isEqualTo(2);
                    assertThat(rows.getDouble(2)).isCloseTo(1, within(1e-9));
                    assertThat(rows.next()).isFalse();
                }
            }
            System.out.println("M0-05: vector distances=0,1; repeat migrations=0");
        }
    }

    @Test
    void recallsExactMemoryVectorsWithinAccountAndFallsBackOnlyForUnavailableTopics() {
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute(
                    """
                    INSERT INTO app_user (id, username, password_hash, status, memory_enabled)
                    VALUES (1, 'recall-owner', 'test-only', 'ACTIVE', true),
                           (2, 'recall-other', 'test-only', 'ACTIVE', true);
                    INSERT INTO user_memory
                        (id, user_id, type, content, keywords, source_type, enabled, created_at, updated_at, embedding_status)
                    SELECT id, owner_id, memory_type, 'item ' || id, 'java', 'MANUAL', enabled,
                        '2025-01-01'::timestamptz, updated_at::timestamptz, status
                    FROM (VALUES
                        (11, 1, 'OTHER', true,  '2025-01-01', 'PENDING'),
                        (12, 1, 'OTHER', true,  '2025-01-02', 'PENDING'),
                        (13, 1, 'OTHER', true,  '2025-01-02', 'PENDING'),
                        (14, 1, 'OTHER', true,  '2025-02-01', 'PENDING'),
                        (15, 1, 'OTHER', true,  '2025-01-01', 'PENDING'),
                        (16, 1, 'OTHER', true,  '2025-01-02', 'PENDING'),
                        (17, 1, 'OTHER', false, '2025-01-02', 'PENDING'),
                        (18, 2, 'OTHER', true,  '2025-01-02', 'PENDING'),
                        (19, 1, 'OTHER', true,  '2025-01-02', 'PENDING'),
                        (20, 1, 'BACKGROUND', true, '2025-01-02', 'NOT_REQUIRED')
                    ) v(id, owner_id, memory_type, enabled, updated_at, status)
                    """);
            UserMemoryRepository memories = context.getBean(UserMemoryRepository.class);
            String model = SharedEmbeddingService.MODEL_ID;
            Instant time = Instant.parse("2025-03-01T00:00:00Z");
            float[] query = recallVector(1, 0);
            float[] boundary = recallVector(3, 4);
            for (long id : List.of(11L, 12L, 13L)) {
                assertThat(memories.writeReadyEmbedding(1L, id, 0, boundary, model, time))
                        .isOne();
            }
            assertThat(memories.writeReadyEmbedding(1L, 14L, 0, recallVector(2, 4), model, time))
                    .isOne();
            assertThat(memories.writeReadyEmbedding(1L, 15L, 0, query, model, time))
                    .isOne();
            assertThat(memories.writeReadyEmbedding(1L, 16L, 0, query, "incompatible", time))
                    .isOne();
            assertThat(memories.writeReadyEmbedding(1L, 17L, 0, query, model, time))
                    .isOne();
            assertThat(memories.writeReadyEmbedding(2L, 18L, 0, query, model, time))
                    .isOne();
            assertThat(memories.listEligibleEmbeddingIds(1L, model)).containsExactlyInAnyOrder(11L, 12L, 13L, 14L, 15L);
            assertThat(memories.searchEligibleEmbeddingCandidates(1L, model, query, 0.60))
                    .containsExactly(
                            new SemanticMemoryCandidate(15L, true),
                            new SemanticMemoryCandidate(13L, true),
                            new SemanticMemoryCandidate(12L, true),
                            new SemanticMemoryCandidate(11L, true),
                            new SemanticMemoryCandidate(14L, false));
            assertThat(memories.searchEligibleEmbeddingCandidates(1L, model, query, Math.nextUp(0.60)))
                    .filteredOn(SemanticMemoryCandidate::matched)
                    .extracting(SemanticMemoryCandidate::id)
                    .containsExactly(15L);

            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            when(embedding.embed("java")).thenReturn(query);
            MemoryRecallService recall = new MemoryRecallService(
                    memories,
                    context.getBean(UserRepository.class),
                    new MemoryRecallProperties(),
                    Optional.of(embedding));
            assertThat(recall.recall(1L, "java"))
                    .extracting(item -> item.id())
                    .containsExactly(15L, 13L, 12L, 11L, 19L, 16L, 20L);
            verify(embedding).embed("java");

            // 选中后写入的变化在最终核对的同一 SQL 快照中可见。
            UserMemoryRepository checked = org.mockito.Mockito.spy(
                    org.springframework.test.util.AopTestUtils.<UserMemoryRepository>getUltimateTargetObject(memories));
            org.mockito.Mockito.doAnswer(call -> {
                        jdbc.update("UPDATE user_memory SET embedding_model = 'incompatible' WHERE id = 15");
                        jdbc.update("UPDATE user_memory SET content = 'edited' WHERE id = 13");
                        jdbc.update("UPDATE user_memory SET enabled = false WHERE id = 12");
                        jdbc.update("DELETE FROM user_memory WHERE id = 11");
                        return call.callRealMethod();
                    })
                    .when(checked)
                    .checkRecallCandidates(
                            1L, List.of(15L, 13L, 12L, 11L, 19L, 16L, 20L), List.of(15L, 13L, 12L, 11L), model);
            MemoryRecallService concurrent = new MemoryRecallService(
                    checked,
                    context.getBean(UserRepository.class),
                    new MemoryRecallProperties(),
                    Optional.of(embedding));
            assertThat(concurrent.recall(1L, "java"))
                    .extracting(item -> item.id())
                    .containsExactly(19L, 16L, 20L);
            assertThat(memories.checkRecallCandidates(1L, List.of(18L, 19L), List.of(), model))
                    .extracting(memory -> memory.getId())
                    .containsExactly(19L);
            org.mockito.Mockito.doAnswer(call -> {
                        jdbc.update("UPDATE app_user SET memory_enabled = false WHERE id = 1");
                        return call.callRealMethod();
                    })
                    .when(checked)
                    .checkRecallCandidates(1L, List.of(13L, 19L, 16L, 15L, 20L), List.of(13L), model);
            assertThat(concurrent.recall(1L, "java")).isEmpty();

            assertThat(memories.findOwnedEmbedding(1L, 19L).getEmbeddingStatus())
                    .isEqualTo(MemoryEmbeddingStatus.PENDING);
        }
    }

    @Test
    void usesVectorSearchSnapshotWhenTopicEligibilityChangesDuringEmbedding() throws Exception {
        try (ConfigurableApplicationContext context = start();
                ExecutorService executor = Executors.newSingleThreadExecutor()) {
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute(
                    """
                    INSERT INTO app_user (id, username, password_hash, status, memory_enabled)
                    VALUES (1, 'concurrent-recall', 'test-only', 'ACTIVE', true);
                    INSERT INTO user_memory (id, user_id, type, content, keywords, source_type, embedding_status)
                    SELECT id, 1, 'OTHER', 'item ' || id, 'java', 'MANUAL', 'PENDING'
                    FROM generate_series(11, 15) AS ids(id)
                    ORDER BY id
                    """);
            UserMemoryRepository memories = context.getBean(UserMemoryRepository.class);
            String model = SharedEmbeddingService.MODEL_ID;
            Instant now = Instant.now();
            float[] query = recallVector(1, 0);
            assertThat(memories.writeReadyEmbedding(1L, 11L, 0, query, model, now))
                    .isOne();
            assertThat(memories.writeReadyEmbedding(1L, 14L, 0, query, model, now))
                    .isOne();

            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            CountDownLatch requested = new CountDownLatch(1);
            CountDownLatch committed = new CountDownLatch(1);
            when(embedding.embed("java")).thenAnswer(call -> {
                requested.countDown();
                assertThat(committed.await(10, TimeUnit.SECONDS)).isTrue();
                return query;
            });
            MemoryRecallService recall = new MemoryRecallService(
                    memories,
                    context.getBean(UserRepository.class),
                    new MemoryRecallProperties(),
                    Optional.of(embedding));
            Future<List<RecalledMemory>> result = executor.submit(() -> recall.recall(1L, "java"));
            try {
                // 模型桩已进入，资格预查结束。用另一线程的数据库写入改变两种资格。
                assertThat(requested.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(memories.listEligibleEmbeddingIds(1L, model)).containsExactlyInAnyOrder(11L, 14L);
                assertThat(memories.writeReadyEmbedding(1L, 12L, 0, recallVector(0, 1), model, now))
                        .isOne();
                assertThat(memories.writeReadyEmbedding(1L, 13L, 0, query, model, now))
                        .isOne();
                jdbc.update("UPDATE user_memory SET embedding_model = 'incompatible' WHERE id = 14");
            } finally {
                committed.countDown();
            }
            assertThat(result.get(10, TimeUnit.SECONDS))
                    .extracting(RecalledMemory::id)
                    .startsWith(13L, 11L)
                    .containsExactlyInAnyOrder(11L, 13L, 14L, 15L);
            verify(embedding).embed("java");
            verifyNoMoreInteractions(embedding);
        }
    }

    private static float[] recallVector(float first, float second) {
        float[] vector = new float[1024];
        vector[0] = first;
        vector[1] = second;
        return vector;
    }

    @Test
    void upgradesMemoryFromV19AndMapsEmbeddingSeparately() {
        org.springframework.jdbc.datasource.DriverManagerDataSource source =
                new org.springframework.jdbc.datasource.DriverManagerDataSource(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(source).target("19").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(source);
        jdbc.execute(
                """
                INSERT INTO app_user (id, username, password_hash, status, memory_enabled)
                VALUES (1, 'memory-owner', 'test-only', 'ACTIVE', true),
                       (2, 'memory-other', 'test-only', 'ACTIVE', false);
                INSERT INTO user_memory (id, user_id, type, content, keywords, source_type, enabled, created_at, updated_at)
                VALUES (11, 1, 'BACKGROUND', 'profile', NULL, 'MANUAL', false, '2025-01-01T00:00:00Z', '2025-02-01T00:00:00Z'),
                       (12, 1, 'LEARNING_GOAL', 'goal', 'java,spring', 'MANUAL', true, '2025-01-02T00:00:00Z', '2025-02-02T00:00:00Z');
                INSERT INTO knowledge_base (id, name, owner_user_id) VALUES (3, 'memory-test', 1);
                INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id) VALUES (4, 1, 3);
                """);
        UUID turn = insertHistoryPair(jdbc, 4L, 20, "ANSWERED");
        jdbc.update(
                """
                UPDATE chat_message SET memory_trace = '{"injectedCount":1,"items":[{"content":"profile"}]}'
                WHERE turn_id = ? AND role = 'ASSISTANT'
                """,
                turn);
        List<String> legacyRows =
                jdbc.queryForList("SELECT to_jsonb(m)::text FROM user_memory m ORDER BY id", String.class);
        String traceSql = "SELECT memory_trace::text FROM chat_message WHERE turn_id = ? AND role = 'ASSISTANT'";
        String trace = jdbc.queryForObject(traceSql, String.class, turn);

        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(Flyway.class)
                            .info()
                            .current()
                            .getVersion()
                            .getVersion())
                    .isEqualTo("23");
            assertThat(jdbc.queryForList("SELECT memory_enabled FROM app_user ORDER BY id", Boolean.class))
                    .containsExactly(false, false);
            assertThat(jdbc.queryForList(
                            """
                    SELECT (to_jsonb(m) - ARRAY['embedding','embedding_model','embedding_status',
                        'embedding_updated_at','embedding_revision'])::text FROM user_memory m ORDER BY id
                    """,
                            String.class))
                    .isEqualTo(legacyRows);
            assertThat(jdbc.queryForObject(traceSql, String.class, turn)).isEqualTo(trace);
            assertThat(jdbc.queryForList("SELECT embedding_status FROM user_memory ORDER BY id", String.class))
                    .containsExactly("NOT_REQUIRED", "PENDING");
            assertThat(jdbc.queryForList("SELECT embedding_revision FROM user_memory ORDER BY id", Long.class))
                    .containsExactly(0L, 0L);

            assertThat(context.getBeansOfType(org.springframework.ai.embedding.EmbeddingModel.class))
                    .isEmpty();
            UserMemoryRepository memories = context.getBean(UserMemoryRepository.class);
            Instant updatedAt = memories.findOwned(1L, 12L).getUpdatedAt();
            Instant generatedAt = Instant.parse("2025-03-01T00:00:00Z");
            float[] vector = new float[1024];
            vector[0] = 1;
            assertThat(memories.writeReadyEmbedding(2L, 12L, 0, vector, "fixture", generatedAt))
                    .isZero();
            assertThat(memories.writeReadyEmbedding(1L, 12L, 1, vector, "fixture", generatedAt))
                    .isZero();
            assertThat(memories.writeReadyEmbedding(1L, 12L, 0, vector, "fixture", generatedAt))
                    .isOne();
            UserMemory stored = memories.findOwnedEmbedding(1L, 12L);
            assertThat(stored.getEmbedding()).startsWith("[1,0,0,");
            assertThat(stored.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.READY);
            assertThat(stored.getEmbeddingModel()).isEqualTo("fixture");
            assertThat(stored.getEmbeddingUpdatedAt()).isEqualTo(generatedAt);
            assertThat(stored.getEmbeddingRevision()).isZero();
            assertThat(memories.findOwnedEmbedding(2L, 12L)).isNull();
            assertThat(memories.findOwned(1L, 12L).getUpdatedAt()).isEqualTo(updatedAt);
            assertThat(memories.listOwned(1L)).hasSize(2).allSatisfy(row -> assertThat(row.getEmbedding())
                    .isNull());
            assertThat(com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(UserMemory.class)
                            .getAllSqlSelect()
                            .split(","))
                    .doesNotContain("embedding");
            assertThatThrownBy(() -> jdbc.update("UPDATE user_memory SET embedding_model = NULL WHERE id = 12"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE user_memory SET embedding_revision = -1 WHERE id = 12"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE user_memory SET embedding_status = 'READY' WHERE id = 11"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

            context.getBean(MemoryService.class).update(1L, 12L, MemoryType.BACKGROUND, "goal", null, true);
            UserMemory converted = memories.findOwnedEmbedding(1L, 12L);
            assertThat(converted.getEmbeddingStatus()).isEqualTo(MemoryEmbeddingStatus.NOT_REQUIRED);
            assertThat(converted.getEmbedding()).isNull();
        }
    }

    @Test
    void failedMigrationBlocksStartup() throws Exception {
        String schema = "m005_" + UUID.randomUUID().toString().replace("-", "");
        Path directory = Files.createTempDirectory("ka-m005-failure-");
        Path migration = directory.resolve("V1__deliberate_failure.sql");
        Files.writeString(migration, "SELECT deliberate_m005_missing_function();");
        // 随机 Schema 隔离失败迁移，只清理本测试自己创建的 Schema。
        try (ConfigurableApplicationContext context = start()) {
            var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            try {
                assertThatThrownBy(() -> start(
                                "--spring.flyway.default-schema=" + schema,
                                "--spring.flyway.schemas=" + schema,
                                "--spring.flyway.locations=filesystem:"
                                        + directory.toString().replace('\\', '/')))
                        .hasStackTraceContaining("deliberate_m005_missing_function");
            } finally {
                jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
                Files.deleteIfExists(migration);
                Files.deleteIfExists(directory);
            }
        }
    }

    @Test
    void submitsAndExecutesConversationTurns() throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            RagService rag = mock(RagService.class);
            when(rag.resolveTurnConfiguration(null, null))
                    .thenReturn(new RagTrace.Configuration(
                            RetrievalStrategy.HYBRID_RRF,
                            RagTrace.ConfigurationSource.SYSTEM_DEFAULT,
                            false,
                            RagTrace.ConfigurationSource.SYSTEM_DEFAULT));
            TurnExecutor executor = new TurnExecutor(
                    rag,
                    repository,
                    context.getBean(TurnHistoryService.class),
                    context.getBean(JsonMapper.class),
                    context.getBean(MemoryRecallService.class));
            TurnService turns = new TurnService(
                    conversations, repository, executor, context.getBean(PlatformTransactionManager.class));
            Long conversationId = conversations.create(1L, 3L).getId();
            Long otherConversation = conversations.create(1L, 3L).getId();
            String question = "  原始问题  ";
            UUID turnId = UUID.randomUUID();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            RetrievalStrategy strategy = RetrievalStrategy.HYBRID_RRF;
            when(rag.answerTurn(eq(3L), eq(question), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenAnswer(call -> {
                        assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                                .isFalse();
                        assertThat(repository.findTurn(conversationId, turnId)).hasSize(2);
                        entered.countDown();
                        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                        return tracedAnswer(
                                call.getArgument(6),
                                call.getArgument(7),
                                new RagAnswer(
                                        RagStatus.ANSWERED,
                                        "回答",
                                        List.of(new RagCitation("E1", 9L, 10L, 11L, 0, 2)),
                                        strategy,
                                        strategy,
                                        false,
                                        null,
                                        null));
                    });
            when(rag.answerTurn(eq(3L), eq("无证据"), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenAnswer(call -> tracedAnswer(
                            call.getArgument(6),
                            call.getArgument(7),
                            new RagAnswer(
                                    RagStatus.INSUFFICIENT_EVIDENCE,
                                    null,
                                    List.of(),
                                    strategy,
                                    strategy,
                                    false,
                                    null,
                                    null)));
            when(rag.answerTurn(eq(3L), eq("模型失败"), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenAnswer(call -> tracedAnswer(
                            call.getArgument(6),
                            call.getArgument(7),
                            new RagAnswer(
                                    RagStatus.FAILED,
                                    null,
                                    List.of(),
                                    strategy,
                                    strategy,
                                    false,
                                    RagError.MODEL_TIMEOUT,
                                    null)));
            when(rag.answerTurn(eq(3L), eq("执行异常"), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenThrow(new IllegalStateException("private payload"));

            try {
                assertThat(turns.submit(1L, conversationId, turnId, question, true)
                                .status())
                        .isEqualTo(MessageStatus.PROCESSING);
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                TurnResponse pending = turns.get(1L, conversationId, turnId);
                assertThat(pending.question()).isEqualTo(question);
                assertThat(pending.userMessageId()).isNotEqualTo(pending.assistantMessageId());
                assertThat(pending.createdAt()).isNotNull();
                assertThat(pending.completedAt()).isNull();
                assertThat(pending.citations()).isEqualTo("[]");
                repository.insertTrace(pending.assistantMessageId(), MessageStatus.ANSWERED, "{}");
                assertThat(repository.findTrace(conversationId, pending.assistantMessageId()))
                        .isNull();
                Conversation stored = conversations.requireOwned(1L, conversationId);
                assertThat(stored.getTitle()).isEqualTo("原始问题");
                assertThat(stored.getUpdatedAt()).isEqualTo(pending.createdAt());

                assertThat(turns.submit(1L, conversationId, turnId, question).status())
                        .isEqualTo(MessageStatus.PROCESSING);
                assertThatThrownBy(() -> turns.submit(1L, conversationId, turnId, "不同问题"))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage("Turn ID 已用于其他问题");
                UUID blockedTurn = UUID.randomUUID();
                assertThatThrownBy(() -> turns.submit(1L, conversationId, blockedTurn, question))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage("会话已有正在执行的 Turn");
                assertThat(repository.findTurn(conversationId, blockedTurn)).isEmpty();
                assertThatThrownBy(() -> turns.get(2L, conversationId, turnId))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage("会话不存在");
                assertThatThrownBy(() -> turns.submit(2L, conversationId, turnId, question))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage("会话不存在");

                UUID parallelTurn = UUID.randomUUID();
                turns.submit(1L, otherConversation, parallelTurn, "无证据");
                TurnResponse insufficient = awaitTurn(turns, otherConversation, parallelTurn);
                assertThat(insufficient.status()).isEqualTo(MessageStatus.INSUFFICIENT_EVIDENCE);
                assertThat(insufficient.memoryTrace()).isNull();
                assertThat(awaitTrace(repository, otherConversation, insufficient.assistantMessageId()))
                        .contains("BASIC", "INSUFFICIENT_EVIDENCE");
                release.countDown();
                TurnResponse answered = awaitTurn(turns, conversationId, turnId);
                assertThat(answered.status()).isEqualTo(MessageStatus.ANSWERED);
                assertThat(answered.answer()).isEqualTo("回答");
                Long assistantId = answered.assistantMessageId();
                String trace = awaitTrace(repository, conversationId, assistantId);
                assertThat(trace).contains("DETAILED", "ANSWERED");
                assertThat(turns.getTrace(1L, conversationId, assistantId)).isEqualTo(trace);
                assertThatThrownBy(() -> turns.getTrace(2L, conversationId, assistantId))
                        .isInstanceOf(BusinessException.class);
                assertThatThrownBy(() -> turns.getTrace(1L, otherConversation, assistantId))
                        .isInstanceOf(BusinessException.class);
                assertThatThrownBy(() -> turns.getTrace(1L, conversationId, answered.userMessageId()))
                        .isInstanceOf(BusinessException.class);
                repository.insertTrace(assistantId, MessageStatus.ANSWERED, "{}");
                repository.insertTrace(assistantId, MessageStatus.CANCELLED, "{}");
                assertThat(turns.getTrace(1L, conversationId, assistantId)).isEqualTo(trace);
                assertThat(jdbc.queryForObject(
                                "SELECT jsonb_typeof(trace) FROM rag_trace WHERE assistant_message_id = ?",
                                String.class,
                                assistantId))
                        .isEqualTo("object");
                assertThat(answered.citations()).contains("E1");
                assertThat(answered.completedAt()).isAfterOrEqualTo(answered.createdAt());
                assertThat(turns.submit(1L, conversationId, turnId, question).status())
                        .isEqualTo(MessageStatus.ANSWERED);
                verify(rag, times(1))
                        .answerTurn(eq(3L), eq(question), any(), anyList(), anyList(), anyList(), any(), any());

                UUID failedTurn = UUID.randomUUID();
                turns.submit(1L, conversationId, failedTurn, "模型失败");
                TurnResponse failed = awaitTurn(turns, conversationId, failedTurn);
                assertThat(failed.status()).isEqualTo(MessageStatus.FAILED);
                assertThat(failed.errorCode()).isEqualTo("MODEL_TIMEOUT");
                assertThat(failed.memoryTrace()).isNull();
                assertThat(awaitTrace(repository, conversationId, failed.assistantMessageId()))
                        .contains("MODEL_TIMEOUT");

                UUID exceptionalTurn = UUID.randomUUID();
                turns.submit(1L, conversationId, exceptionalTurn, "执行异常");
                assertThat(awaitTurn(turns, conversationId, exceptionalTurn).errorCode())
                        .isEqualTo("TURN_EXECUTION_FAILED");

                assertConcurrentSubmissions(turns, repository, rag, conversationId, strategy);

                conversations.delete(1L, otherConversation);
                assertThatThrownBy(() -> turns.getTrace(1L, otherConversation, insufficient.assistantMessageId()))
                        .isInstanceOf(BusinessException.class);

                // 强制 JSONB 写入失败，验证已提交的消息终态仍可读取。
                jdbc.execute("ALTER TABLE rag_trace ADD CONSTRAINT reject_new_traces CHECK (false) NOT VALID");
                executor.shutdown();
                UUID rejectedTurn = UUID.randomUUID();
                assertThat(turns.submit(1L, conversationId, rejectedTurn, "拒绝").status())
                        .isEqualTo(MessageStatus.FAILED);
                TurnResponse rejected = turns.get(1L, conversationId, rejectedTurn);
                assertThat(rejected.errorCode()).isEqualTo("TURN_EXECUTOR_REJECTED");
                assertThat(rejected.completedAt()).isNotNull();
                assertThat(repository.findTrace(conversationId, rejected.assistantMessageId()))
                        .isNull();
                verify(rag, times(0))
                        .answerTurn(eq(3L), eq("拒绝"), any(), anyList(), anyList(), anyList(), any(), any());
            } finally {
                release.countDown();
                executor.shutdown();
            }
        }
    }

    private static RagAnswer tracedAnswer(RagTrace.Mode mode, Consumer<RagTrace> capture, RagAnswer answer) {
        capture.accept(new RagTraceCapture(mode).snapshot(answer, null, System.nanoTime()));
        return answer;
    }

    private static String awaitTrace(ConversationRepository repository, Long conversationId, Long assistantId)
            throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            String trace = repository.findTrace(conversationId, assistantId);
            if (trace != null) return trace;
            Thread.sleep(50);
        }
        throw new AssertionError("助手消息缺少 Trace: " + assistantId);
    }

    private static void assertConcurrentSubmissions(
            TurnService turns,
            ConversationRepository repository,
            RagService rag,
            Long conversationId,
            RetrievalStrategy strategy)
            throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        String question = "并发问题";
        when(rag.answerTurn(eq(3L), eq(question), any(), anyList(), anyList(), anyList(), any(), any()))
                .thenAnswer(call -> {
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                    return new RagAnswer(
                            RagStatus.INSUFFICIENT_EVIDENCE, null, List.of(), strategy, strategy, false, null, null);
                });
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        try (java.util.concurrent.ExecutorService callers = Executors.newFixedThreadPool(2)) {
            Future<Boolean> left =
                    callers.submit(() -> raceSubmit(turns, conversationId, first, question, ready, start));
            Future<Boolean> right =
                    callers.submit(() -> raceSubmit(turns, conversationId, second, question, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            boolean firstWon = left.get(5, TimeUnit.SECONDS);
            assertThat(right.get(5, TimeUnit.SECONDS)).isNotEqualTo(firstWon);
            assertThat(repository.findTurn(conversationId, firstWon ? second : first))
                    .isEmpty();
            release.countDown();
            assertThat(awaitTurn(turns, conversationId, firstWon ? first : second)
                            .status())
                    .isEqualTo(MessageStatus.INSUFFICIENT_EVIDENCE);
            verify(rag, times(1))
                    .answerTurn(eq(3L), eq(question), any(), anyList(), anyList(), anyList(), any(), any());
        } finally {
            release.countDown();
        }
    }

    private static boolean raceSubmit(
            TurnService turns,
            Long conversationId,
            UUID turnId,
            String question,
            CountDownLatch ready,
            CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            turns.submit(1L, conversationId, turnId, question);
            return true;
        } catch (BusinessException rejected) {
            assertThat(rejected).hasMessage("会话已有正在执行的 Turn");
            return false;
        }
    }

    @Test
    void generatesAndPersistsAnswersWithOnlyCurrentConversationHistoryAndEvidence() throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            JsonMapper json = context.getBean(JsonMapper.class);
            Long conversation = conversations.create(1L, 3L).getId();
            Long other = conversations.create(1L, 3L).getId();
            insertHistoryPair(jdbc, other, 100, "ANSWERED");
            insertHistoryPair(jdbc, conversation, 102, "FAILED");
            insertHistoryPair(jdbc, conversation, 104, "INSUFFICIENT_EVIDENCE");
            insertHistoryPair(jdbc, conversation, 106, "CANCELLED");

            RetrievalService retrieval = mock(RetrievalService.class);
            RetrievalStrategy strategy = RetrievalStrategy.HYBRID_RRF;
            RetrievalParameters parameters = RetrievalParameters.defaults();
            RetrievalDiagnostics diagnostics = new RetrievalDiagnostics(
                    strategy, strategy, false, RetrievalStatus.SUCCESS, "snapshot", parameters, List.of(), null);
            ChatModel chat = mock(ChatModel.class);
            when(chat.call(any(Prompt.class))).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                        .isFalse();
                return new ChatResponse(List.of(new Generation(
                        new AssistantMessage(
                                """
                                {"answerable":true,"answer":"模型回答","citations":["E1"]}
                                """),
                        ChatGenerationMetadata.builder().finishReason("stop").build())));
            });
            StaticListableBeanFactory models = new StaticListableBeanFactory();
            models.addBean("chat", chat);
            RagService rag = new RagService(
                    retrieval,
                    new ContextBuilder(new ContextProperties()),
                    new AnswerGenerator(models.getBeanProvider(ChatModel.class)));
            UUID cancelledId = UUID.randomUUID();
            CountDownLatch readingHistory = new CountDownLatch(1);
            CountDownLatch resumeHistory = new CountDownLatch(1);
            TurnHistoryService realHistory = context.getBean(TurnHistoryService.class);
            TurnHistoryService observedHistory = mock(TurnHistoryService.class);
            when(observedHistory.select(eq(conversation), any(UUID.class))).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                        .isFalse();
                assertThat(Thread.currentThread().getName()).startsWith("conversation-turn-");
                if (cancelledId.equals(call.getArgument(1))) {
                    readingHistory.countDown();
                    assertThat(resumeHistory.await(10, TimeUnit.SECONDS)).isTrue();
                }
                return realHistory.select(conversation, call.getArgument(1));
            });
            UserRepository users = mock(UserRepository.class);
            UserMemoryRepository storedMemories = mock(UserMemoryRepository.class);
            User enabled = new User();
            enabled.setMemoryEnabled(true);
            when(users.find(1L)).thenReturn(enabled);
            when(storedMemories.listEnabledOwned(1L))
                    .thenThrow(new DataAccessResourceFailureException("storage unavailable"))
                    .thenThrow(new IllegalStateException("defect"));
            UserMemory candidate = new UserMemory();
            candidate.setId(999L);
            candidate.setUserId(2L);
            candidate.setType(MemoryType.BACKGROUND);
            candidate.setContent("discarded profile");
            when(users.find(2L)).thenReturn(enabled);
            when(storedMemories.listEnabledOwned(2L)).thenReturn(List.of(candidate));
            when(storedMemories.checkRecallCandidates(eq(2L), any(), any(), any()))
                    .thenThrow(new DataAccessResourceFailureException("final check unavailable"));
            when(users.find(3L)).thenThrow(new DataAccessResourceFailureException("account unavailable"));
            MemoryRecallService faultRecall =
                    new MemoryRecallService(storedMemories, users, new MemoryRecallProperties(), Optional.empty());

            long memoryId = 2125000000000000001L;
            jdbc.update(
                    """
                    INSERT INTO user_memory (id, user_id, type, content, keywords, source_type, embedding_status)
                    VALUES (?, 1, 'OTHER', 'private profile', '话题', 'MANUAL', 'PENDING'),
                           (?, 2, 'OTHER', 'foreign profile', '话题', 'MANUAL', 'PENDING'),
                           (?, 1, 'OTHER', 'keyword profile', '继续', 'MANUAL', 'PENDING')
                    """,
                    memoryId,
                    memoryId + 1,
                    memoryId + 2);
            UserMemoryRepository realMemories = context.getBean(UserMemoryRepository.class);
            float[] vector = recallVector(1, 0);
            assertThat(realMemories.writeReadyEmbedding(
                            1L, memoryId, 0, vector, SharedEmbeddingService.MODEL_ID, Instant.now()))
                    .isOne();
            assertThat(realMemories.writeReadyEmbedding(
                            2L, memoryId + 1, 0, vector, SharedEmbeddingService.MODEL_ID, Instant.now()))
                    .isOne();
            SharedEmbeddingService embedding = mock(SharedEmbeddingService.class);
            when(embedding.embed("换个话题")).thenReturn(recallVector(0, 1));
            when(embedding.embed("继续\n换个话题\n原始问题 3")).thenReturn(vector);
            MemoryRecallService storedRecall = new MemoryRecallService(
                    realMemories,
                    context.getBean(UserRepository.class),
                    new MemoryRecallProperties(),
                    Optional.of(embedding));
            MemoryRecallService memory = mock(MemoryRecallService.class);
            when(memory.recall(any(MemoryRecallRequest.class))).thenAnswer(call -> {
                MemoryRecallRequest request = call.getArgument(0);
                assertThat(request.userId()).isEqualTo(1L);
                assertThat(Thread.currentThread().getName()).startsWith("conversation-turn-");
                return switch (request.query()) {
                    case "原始问题 1", "记忆程序缺陷" -> faultRecall.recall(request);
                    case "原始问题 2" -> faultRecall.recall(2L, request.query());
                    case "账号读取失败" -> faultRecall.recall(3L, request.query());
                    case "用户不存在" -> faultRecall.recall(4L, request.query());
                    default -> storedRecall.recall(request);
                };
            });
            MemoryService memoryService = context.getBean(MemoryService.class);
            TurnExecutor executor = new TurnExecutor(rag, repository, observedHistory, json, memory);
            TurnService turns = new TurnService(
                    conversations, repository, executor, context.getBean(PlatformTransactionManager.class));
            try {
                for (int round = 1; round <= 5; round++) {
                    String question =
                            switch (round) {
                                case 4 -> "换个话题";
                                case 5 -> "继续";
                                default -> "原始问题 " + round;
                            };
                    if (round == 4) jdbc.update("UPDATE app_user SET memory_enabled = true WHERE id = 1");
                    long chunkId = 200L + round;
                    RankedChunk evidence =
                            new RankedChunk(chunkId, 2L, 3L, 3L, "当前证据", 0, 4, null, 1, .1, null, null, null, null, 1);
                    List<RetrievalResult> results = List.of(new RetrievalResult(List.of(evidence), diagnostics));
                    if (round == 5) {
                        when(retrieval.search(eq(3L), eq(question), eq(List.of(strategy)), eq(parameters), any()))
                                .thenReturn(results);
                    } else {
                        when(retrieval.search(3L, question, List.of(strategy), parameters))
                                .thenReturn(results);
                    }
                    UUID turnId = UUID.randomUUID();
                    turns.submit(1L, conversation, turnId, question, round == 5);
                    TurnResponse persisted = awaitTurn(turns, conversation, turnId);
                    assertThat(persisted.status()).isEqualTo(MessageStatus.ANSWERED);
                    assertThat(persisted.answer()).isEqualTo("模型回答");
                    String ragTrace = awaitTrace(repository, conversation, persisted.assistantMessageId());
                    if (round == 5) {
                        assertThat(ragTrace).contains("DETAILED", "模型回答", "当前证据", "继续");
                    } else {
                        assertThat(ragTrace).contains("BASIC").doesNotContain("模型回答", "当前证据");
                    }
                    JsonNode citations = json.readTree(persisted.citations());
                    assertThat(citations.size()).isEqualTo(1);
                    assertThat(citations.get(0).get("chunkId").asString()).isEqualTo(Long.toString(chunkId));
                    if (round == 5) {
                        verify(retrieval).search(eq(3L), eq(question), eq(List.of(strategy)), eq(parameters), any());
                    } else {
                        verify(retrieval).search(3L, question, List.of(strategy), parameters);
                    }
                    JsonNode trace = json.readTree(persisted.memoryTrace());
                    assertThat(trace.path("injectedCount").asInt()).isEqualTo(round == 5 ? 2 : 0);
                    if (round == 5) {
                        assertThat(trace.path("memories").get(0).path("id").asString())
                                .isEqualTo("2125000000000000001");
                        assertThat(trace.path("memories").get(0).path("content").asString())
                                .isEqualTo("private profile");
                        assertThat(trace.path("memories").get(1).path("content").asString())
                                .isEqualTo("keyword profile");
                        memoryService.update(1L, memoryId, MemoryType.BACKGROUND, "edited profile", null, true);
                        assertThat(turns.get(1L, conversation, turnId).memoryTrace())
                                .isEqualTo(persisted.memoryTrace());
                        memoryService.update(1L, memoryId, MemoryType.BACKGROUND, "edited profile", null, false);
                        assertThat(turns.get(1L, conversation, turnId).memoryTrace())
                                .isEqualTo(persisted.memoryTrace());
                        memoryService.delete(1L, memoryId);
                        assertThat(repository.listMessages(conversation, 50, 0))
                                .filteredOn(message -> message.getId().equals(persisted.assistantMessageId()))
                                .singleElement()
                                .satisfies(message -> assertThat(json.readTree(message.getMemoryTrace()))
                                        .isEqualTo(trace));
                    }
                }

                ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
                verify(chat, times(5)).call(prompts.capture());
                List<Prompt> requests = prompts.getAllValues();
                assertThat(requests.getFirst().getInstructions().getFirst().getText())
                        .startsWith("Prompt-Version: rag-answer-v1");
                assertThat(requests.getFirst().getInstructions().getLast().getText())
                        .doesNotContain("\"history\"");
                for (int round = 2; round <= 5; round++) {
                    Prompt request = requests.get(round - 1);
                    assertThat(request.getInstructions().getFirst().getText())
                            .startsWith("Prompt-Version: rag-answer-v" + (round == 5 ? 3 : 2));
                    if (round == 5) {
                        assertThat(request.getInstructions().getLast().getText())
                                .contains("private profile", "keyword profile")
                                .doesNotContain("foreign profile", "edited profile", "discarded profile");
                    }
                    JsonNode history = json.readTree(
                                    request.getInstructions().getLast().getText())
                            .get("history");
                    int first = Math.max(1, round - 3);
                    assertThat(history.size()).isEqualTo(round - first);
                    for (int previous = first; previous < round; previous++) {
                        JsonNode entry = history.get(previous - first);
                        assertThat(entry.size()).isEqualTo(2);
                        assertThat(entry.get("question").asString())
                                .isEqualTo(previous == 4 ? "换个话题" : "原始问题 " + previous);
                        assertThat(entry.get("answer").asString()).isEqualTo("模型回答");
                    }
                }
                verify(embedding).embed("换个话题");
                verify(embedding).embed("继续\n换个话题\n原始问题 3");
                verifyNoMoreInteractions(embedding);
                verify(storedMemories).checkRecallCandidates(eq(2L), eq(List.of(999L)), eq(List.of()), any());
                for (String question : List.of("记忆程序缺陷", "用户不存在", "账号读取失败")) {
                    UUID failedId = UUID.randomUUID();
                    turns.submit(1L, conversation, failedId, question);
                    TurnResponse failed = awaitTurn(turns, conversation, failedId);
                    assertThat(failed.status()).isEqualTo(MessageStatus.FAILED);
                    assertThat(failed.memoryTrace()).isNull();
                }
                turns.submit(1L, conversation, cancelledId, "取消中的问题");
                assertThat(readingHistory.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(turns.cancel(1L, conversation, cancelledId).status())
                        .isEqualTo(MessageStatus.CANCEL_REQUESTED);
                resumeHistory.countDown();
                TurnResponse cancelled = awaitTurn(turns, conversation, cancelledId);
                assertThat(cancelled.status()).isEqualTo(MessageStatus.CANCELLED);
                assertThat(cancelled.answer()).isNull();
                assertThat(cancelled.memoryTrace()).isNull();
                assertThat(json.readTree(cancelled.citations()).isEmpty()).isTrue();
                verifyNoMoreInteractions(retrieval, chat);
            } finally {
                resumeHistory.countDown();
                executor.shutdown();
            }
        }
    }

    @Test
    void managesConversationTitlesAndDeletion() throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            TurnExecutor executor = mock(TurnExecutor.class);
            when(executor.dispatch(eq(1L), eq(3L), any(), any(), any(), isNull(), isNull(), any()))
                    .thenReturn(MessageStatus.PROCESSING);
            TurnService turns = new TurnService(
                    conversations, repository, executor, context.getBean(PlatformTransactionManager.class));

            Long id = conversations.create(1L, 3L).getId();
            conversations.rename(1L, id, "新会话");
            UUID turn = UUID.randomUUID();
            turns.submit(1L, id, turn, "不能覆盖手动标题");
            assertThat(conversations.requireOwned(1L, id).getTitle()).isEqualTo("新会话");
            assertThatThrownBy(() -> conversations.delete(1L, id)).hasMessage("会话已有正在执行的 Turn");

            Long newer = conversations.create(1L, 3L).getId();
            conversations.rename(1L, newer, "abcX");
            Instant activity = conversations.requireOwned(1L, id).getUpdatedAt();
            conversations.rename(1L, id, "AbC%_!");
            assertThat(conversations.requireOwned(1L, id).getUpdatedAt()).isEqualTo(activity);
            assertThat(conversations.list(1L, 3L, "  abc%_!  "))
                    .extracting(Conversation::getId)
                    .containsExactly(id);
            assertThat(conversations.list(1L, 3L, "  "))
                    .extracting(Conversation::getId)
                    .containsExactly(newer, id);

            jdbc.update(
                    """
                    UPDATE chat_message
                    SET status = 'ANSWERED', citations = '[{"evidenceId":"E1"}]', memory_trace = '{"injectedCount":0}'
                    WHERE conversation_id = ? AND role = 'ASSISTANT'
                    """,
                    id);
            List<Message> before = repository.findTurn(id, turn);
            conversations.delete(1L, id);
            repository.touchConversation(id, Instant.now(), "迟到的自动标题");
            assertThat(jdbc.queryForMap("SELECT title, deleted_at, updated_at FROM chat_conversation WHERE id = ?", id))
                    .containsEntry("title", "AbC%_!")
                    .hasEntrySatisfying("deleted_at", value -> assertThat(value).isNotNull())
                    .hasEntrySatisfying("updated_at", value -> assertThat(((java.sql.Timestamp) value).toInstant())
                            .isEqualTo(activity));
            assertThat(repository.findTurn(id, turn)).usingRecursiveComparison().isEqualTo(before);
            assertThat(conversations.list(1L, 3L, null))
                    .extracting(Conversation::getId)
                    .containsExactly(newer);
            assertThatThrownBy(() -> conversations.requireOwned(1L, id)).hasMessage("会话不存在");
            assertThatThrownBy(() -> conversations.listMessages(1L, id, 1, 20)).hasMessage("会话不存在");
            assertThatThrownBy(() -> turns.get(1L, id, turn)).hasMessage("会话不存在");
            assertThatThrownBy(() -> turns.cancel(1L, id, turn)).hasMessage("会话不存在");
            assertThatThrownBy(() -> turns.submit(1L, id, turn, "问题")).hasMessage("会话不存在");
            assertThatThrownBy(() -> conversations.rename(1L, id, "标题")).hasMessage("会话不存在");
            assertThatThrownBy(() -> conversations.delete(1L, id)).hasMessage("会话不存在");

            Long racing = conversations.create(1L, 3L).getId();
            UUID racingTurn = UUID.randomUUID();
            CountDownLatch start = new CountDownLatch(1);
            try (java.util.concurrent.ExecutorService callers = Executors.newFixedThreadPool(2)) {
                Future<String> deletion = callers.submit(() -> {
                    start.await();
                    try {
                        conversations.delete(1L, racing);
                        return "deleted";
                    } catch (BusinessException rejected) {
                        return rejected.getMessage();
                    }
                });
                Future<String> submission = callers.submit(() -> {
                    start.await();
                    try {
                        turns.submit(1L, racing, racingTurn, "竞争提交");
                        return "submitted";
                    } catch (BusinessException rejected) {
                        return rejected.getMessage();
                    }
                });
                start.countDown();
                if ("deleted".equals(deletion.get(10, TimeUnit.SECONDS))) {
                    assertThat(submission.get(10, TimeUnit.SECONDS)).isEqualTo("会话不存在");
                    assertThat(repository.findTurn(racing, racingTurn)).isEmpty();
                    assertThat(repository.findOwnedConversation(racing, 1L)).isNull();
                } else {
                    assertThat(deletion.get()).isEqualTo("会话已有正在执行的 Turn");
                    assertThat(submission.get(10, TimeUnit.SECONDS)).isEqualTo("submitted");
                    assertThat(repository.findTurn(racing, racingTurn)).hasSize(2);
                    assertThat(repository.findOwnedConversation(racing, 1L)).isNotNull();
                }
            }

            jdbc.update("UPDATE knowledge_base SET deleted_at = now() WHERE id = 3");
            assertThat(repository.listOwnedConversations(1L, 3L, null)).isEmpty();
            assertThatThrownBy(() -> conversations.rename(1L, newer, "标题")).hasMessage("知识库不存在");
            assertThatThrownBy(() -> conversations.delete(1L, newer)).hasMessage("知识库不存在");
        }
    }

    @Test
    void selectsOnlyTheLatestThreeCompleteAnsweredTurnsBeforeTheCurrentTurn() {
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            Long conversation = conversations.create(1L, 3L).getId();
            Long other = conversations.create(1L, 3L).getId();
            TurnHistoryService history = context.getBean(TurnHistoryService.class);
            UUID current = insertHistoryPair(jdbc, conversation, 50, "ANSWERED");
            UUID otherCurrent = insertHistoryPair(jdbc, other, 52, "PROCESSING");
            assertThat(history.select(conversation, current)).isEmpty();
            for (int id = 2; id <= 8; id += 2) {
                insertHistoryPair(jdbc, conversation, id, "ANSWERED");
            }
            insertHistoryPair(jdbc, other, 30, "ANSWERED");
            insertHistoryPair(jdbc, conversation, 32, "FAILED");
            insertHistoryPair(jdbc, conversation, 34, "CANCELLED");
            insertHistoryPair(jdbc, conversation, 36, "INSUFFICIENT_EVIDENCE");
            insertHistoryPair(jdbc, conversation, 38, "PROCESSING");
            insertHistoryPair(jdbc, conversation, 40, "ANSWERED");
            jdbc.update("DELETE FROM chat_message WHERE id = 40");
            insertHistoryPair(jdbc, conversation, 42, "ANSWERED");
            jdbc.update("DELETE FROM chat_message WHERE id = 43");
            insertHistoryPair(jdbc, conversation, 44, "ANSWERED");
            jdbc.update("UPDATE chat_message SET content = NULL WHERE id = 45");
            insertHistoryPair(jdbc, conversation, 46, "INSUFFICIENT_EVIDENCE");
            jdbc.update("UPDATE chat_message SET content = NULL WHERE id = 47");
            insertHistoryPair(jdbc, conversation, 54, "ANSWERED");

            List<HistoryTurn> expected =
                    List.of(new HistoryTurn("q4", "a4"), new HistoryTurn("q6", "a6"), new HistoryTurn("q8", "a8"));
            assertThat(history.select(conversation, current)).isEqualTo(expected);
            List<HistoryTurn> rewriteExpected =
                    List.of(new HistoryTurn("q8", "a8"), new HistoryTurn("q36", ""), new HistoryTurn("q46", ""));
            assertThat(history.selectForRewrite(conversation, current)).isEqualTo(rewriteExpected);
            assertThat(history.selectForRewrite(other, current)).isEmpty();
            jdbc.update("UPDATE chat_message SET status = 'CANCEL_REQUESTED' WHERE id = 39");
            assertThat(history.selectForRewrite(conversation, current)).isEqualTo(rewriteExpected);
            assertThat(history.selectForRewrite(other, otherCurrent)).containsExactly(new HistoryTurn("q30", "a30"));
            assertThat(history.select(conversation, current)).isEqualTo(expected);
            assertThat(history.select(other, otherCurrent)).containsExactly(new HistoryTurn("q30", "a30"));
        }
    }

    private static UUID insertHistoryPair(JdbcTemplate jdbc, Long conversation, int id, String status) {
        UUID turnId = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO chat_message (id, conversation_id, turn_id, role, content, status, created_at)
                VALUES (?, ?, ?, 'USER', ?, NULL, TIMESTAMPTZ '2026-01-01 00:00:00+00'),
                       (?, ?, ?, 'ASSISTANT', ?, ?, TIMESTAMPTZ '2026-01-01 00:00:00+00')
                """,
                id,
                conversation,
                turnId,
                "q" + id,
                id + 1,
                conversation,
                turnId,
                "a" + id,
                status);
        return turnId;
    }

    @Test
    void cancelsQueuedAndRunningTurnsWithoutOverwritingTerminalStatus() throws Exception {
        try (ConfigurableApplicationContext context = start()) {
            conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            RagService rag = mock(RagService.class);
            when(rag.resolveTurnConfiguration(null, null))
                    .thenReturn(new RagTrace.Configuration(
                            RetrievalStrategy.HYBRID_RRF,
                            RagTrace.ConfigurationSource.SYSTEM_DEFAULT,
                            false,
                            RagTrace.ConfigurationSource.SYSTEM_DEFAULT));
            TurnExecutor executor = new TurnExecutor(
                    rag,
                    repository,
                    context.getBean(TurnHistoryService.class),
                    context.getBean(JsonMapper.class),
                    context.getBean(MemoryRecallService.class));
            TurnService turns = new TurnService(
                    conversations, repository, executor, context.getBean(PlatformTransactionManager.class));
            RetrievalStrategy strategy = RetrievalStrategy.HYBRID_RRF;
            CountDownLatch entered = new CountDownLatch(4);
            CountDownLatch release = new CountDownLatch(1);
            RagAnswer answer = new RagAnswer(
                    RagStatus.ANSWERED,
                    "回答",
                    List.of(new RagCitation("E1", 9L, 10L, 11L, 0, 2)),
                    strategy,
                    strategy,
                    false,
                    null,
                    null);
            when(rag.answerTurn(eq(3L), eq("运行中"), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenAnswer(call -> {
                        entered.countDown();
                        assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                        return tracedAnswer(call.getArgument(6), call.getArgument(7), answer);
                    });
            when(rag.answerTurn(eq(3L), eq("下一轮"), any(), anyList(), anyList(), anyList(), any(), any()))
                    .thenReturn(answer);
            Long running = conversations.create(1L, 3L).getId();
            Long queued = conversations.create(1L, 3L).getId();
            UUID runningId = UUID.randomUUID();
            UUID queuedId = UUID.randomUUID();
            UUID nextId = UUID.randomUUID();
            try {
                turns.submit(1L, running, runningId, "运行中");
                for (int i = 0; i < 3; i++) {
                    turns.submit(1L, conversations.create(1L, 3L).getId(), UUID.randomUUID(), "运行中");
                }
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                turns.submit(1L, queued, queuedId, "排队中", true);
                assertThatThrownBy(() -> turns.cancel(2L, queued, queuedId)).isInstanceOf(BusinessException.class);
                assertThat(turns.cancel(1L, queued, queuedId).status()).isEqualTo(MessageStatus.CANCELLED);
                assertThat(turns.cancel(1L, queued, queuedId).status()).isEqualTo(MessageStatus.CANCELLED);
                assertThat(turns.cancel(1L, running, runningId).status()).isEqualTo(MessageStatus.CANCEL_REQUESTED);
                assertThat(turns.cancel(1L, running, runningId).status()).isEqualTo(MessageStatus.CANCEL_REQUESTED);
                assertThatThrownBy(() -> turns.submit(1L, running, nextId, "下一轮"))
                        .isInstanceOf(BusinessException.class);
                release.countDown();
                TurnResponse cancelled = awaitTurn(turns, running, runningId);
                assertThat(cancelled.status()).isEqualTo(MessageStatus.CANCELLED);
                assertThat(cancelled.answer()).isNull();
                assertThat(cancelled.memoryTrace()).isNull();
                assertThat(awaitTrace(repository, running, cancelled.assistantMessageId()))
                        .contains("CANCELLED")
                        .doesNotContain("ANSWERED");
                Long queuedAssistant = turns.get(1L, queued, queuedId).assistantMessageId();
                assertThat(awaitTrace(repository, queued, queuedAssistant)).contains("CANCELLED", "DETAILED");
                repository.insertTrace(queuedAssistant, MessageStatus.ANSWERED, "{}");
                assertThat(repository.findTrace(queued, queuedAssistant)).contains("CANCELLED");
                turns.submit(1L, running, nextId, "下一轮");
                assertThat(awaitTurn(turns, running, nextId).status()).isEqualTo(MessageStatus.ANSWERED);
                assertThat(turns.cancel(1L, running, nextId).status()).isEqualTo(MessageStatus.ANSWERED);
                verify(rag, never())
                        .answerTurn(eq(3L), eq("排队中"), any(), anyList(), anyList(), anyList(), any(), any());
            } finally {
                release.countDown();
                executor.shutdown();
            }
        }
    }

    @Test
    void cancelAndCompleteCompeteOnTheSameDatabaseRow() throws Exception {
        try (ConfigurableApplicationContext context = start();
                var contenders = Executors.newFixedThreadPool(2)) {
            conversationFixtures(context);
            ConversationService conversations = context.getBean(ConversationService.class);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            Long conversation = conversations.create(1L, 3L).getId();
            Message pending = message(conversation, UUID.randomUUID(), MessageRole.ASSISTANT, MessageStatus.PROCESSING);
            repository.insertMessage(pending);
            Message result = new Message();
            result.setStatus(MessageStatus.ANSWERED);
            result.setContent("回答");
            result.setMemoryTrace("""
                    {"injectedCount":0,"memories":[]}
                    """);
            result.setCompletedAt(Instant.now());
            CountDownLatch start = new CountDownLatch(1);
            Future<Boolean> cancel = contenders.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return repository.requestCancellation(pending.getId());
            });
            Future<Boolean> complete = contenders.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return repository.completeTurn(pending.getId(), result);
            });
            start.countDown();
            boolean cancelled = cancel.get(5, TimeUnit.SECONDS);
            assertThat(complete.get(5, TimeUnit.SECONDS)).isEqualTo(!cancelled);
            if (cancelled) {
                assertThat(repository.completeCancellation(pending.getId())).isTrue();
                assertThat(repository.completeTurn(pending.getId(), result)).isFalse();
            }
            assertThat(repository.turnStatus(pending.getId()))
                    .isEqualTo(cancelled ? MessageStatus.CANCELLED : MessageStatus.ANSWERED);
            assertThat(repository
                                    .findTurn(conversation, pending.getTurnId())
                                    .getFirst()
                                    .getMemoryTrace()
                            != null)
                    .isEqualTo(!cancelled);
        }
    }

    @Test
    void recoversPreviousProcessTurnsOnStartup() {
        UUID completedTurn = UUID.randomUUID();
        try (ConfigurableApplicationContext context = start()) {
            JdbcTemplate jdbc = conversationFixtures(context);
            jdbc.update(
                    "INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id) VALUES (4, 1, 3), (5, 1, 3)");
            jdbc.update(
                    """
                    INSERT INTO chat_message (id, conversation_id, turn_id, role, status)
                    VALUES (6, 4, gen_random_uuid(), 'ASSISTANT', 'PROCESSING'),
                           (7, 5, gen_random_uuid(), 'ASSISTANT', 'CANCEL_REQUESTED')
                    """);
            jdbc.update(
                    """
                    INSERT INTO chat_message (id, conversation_id, turn_id, role, status, content, citations, completed_at)
                    VALUES (8, 4, ?, 'USER', NULL, '历史问题', '[]', NULL),
                           (9, 4, ?, 'ASSISTANT', 'ANSWERED', '历史回答', '[{"chunkId": 5}]', CURRENT_TIMESTAMP)
                    """,
                    completedTurn,
                    completedTurn);
        }
        try (ConfigurableApplicationContext context = start()) {
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            assertThat(repository.turnStatus(6L)).isEqualTo(MessageStatus.FAILED);
            assertThat(repository.turnStatus(7L)).isEqualTo(MessageStatus.CANCELLED);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForObject("SELECT error_code FROM chat_message WHERE id = 6", String.class))
                    .isEqualTo("TURN_PROCESS_RESTARTED");
            assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM chat_message WHERE completed_at IS NOT NULL", Integer.class))
                    .isEqualTo(3);
            TurnResponse history = context.getBean(TurnService.class).get(1L, 4L, completedTurn);
            assertThat(history.status()).isEqualTo(MessageStatus.ANSWERED);
            assertThat(history.question()).isEqualTo("历史问题");
            assertThat(history.answer()).isEqualTo("历史回答");
            assertThat(history.citations()).isEqualTo("[{\"chunkId\": 5}]");
        }
    }

    private static JdbcTemplate conversationFixtures(ConfigurableApplicationContext context) {
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.update(
                """
                INSERT INTO app_user (id, username, password_hash, status)
                VALUES (1, 'owner', 'hash', 'ACTIVE'), (2, 'other', 'hash', 'ACTIVE')
                """);
        jdbc.update("INSERT INTO knowledge_base (id, name, owner_user_id) VALUES (3, 'test', 1)");
        return jdbc;
    }

    private static TurnResponse awaitTurn(TurnService turns, Long conversationId, UUID turnId)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        TurnResponse turn;
        do {
            turn = turns.get(1L, conversationId, turnId);
            if (turn.status() != MessageStatus.PROCESSING && turn.status() != MessageStatus.CANCEL_REQUESTED) {
                return turn;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Turn still processing: " + turnId);
    }

    @Test
    void upgradesV8AndPersistsConversationsAndMessages() {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .target("8")
                .load()
                .migrate();
        JdbcTemplate jdbc = new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        jdbc.update(
                "INSERT INTO app_user (id, username, password_hash, status) VALUES (1, 'fixture', 'hash', 'ACTIVE')");
        jdbc.update("INSERT INTO knowledge_base (id, name, owner_user_id) VALUES (2, 'existing', 1)");
        jdbc.update(
                """
                INSERT INTO document (id, knowledge_base_id, filename, content_hash, object_key)
                VALUES (3, 2, 'existing.md', 'hash', 'object')
                """);
        jdbc.update("INSERT INTO document_index_version (id, document_id, chunking_config) VALUES (4, 3, '{}')");
        jdbc.update(
                """
                INSERT INTO document_chunk
                    (id, knowledge_base_id, document_id, index_version_id, chunk_order, content, source_start, source_end)
                VALUES (5, 2, 3, 4, 0, 'existing', 0, 8)
                """);
        jdbc.update("INSERT INTO document_import_task (id, document_id, index_version_id) VALUES (6, 3, 4)");
        jdbc.update("INSERT INTO knowledge_base (id, name, owner_user_id) VALUES (24, 'legacy', 1)");
        jdbc.update("INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id) VALUES (19, 1, 24)");
        UUID legacyTurn = insertHistoryPair(jdbc, 19L, 10, "ANSWERED");
        List<String> before = existingRows(jdbc);
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .target("15")
                .load()
                .migrate();
        assertThat(existingRows(jdbc)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.rag_trace')::text", String.class))
                .isNull();
        try (ConfigurableApplicationContext context = start()) {
            assertThat(existingRows(jdbc)).isEqualTo(before);
            assertThat(context.getBean(Flyway.class)
                            .info()
                            .current()
                            .getVersion()
                            .getVersion())
                    .isEqualTo("23");
            assertThat(jdbc.queryForList(
                            "SELECT contype::text FROM pg_constraint WHERE conrelid = 'rag_trace'::regclass",
                            String.class))
                    .containsExactlyInAnyOrder("p", "f", "c");
            assertThat(jdbc.queryForObject("SELECT memory_enabled FROM app_user WHERE id = 1", Boolean.class))
                    .isFalse();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM flyway_schema_history WHERE version = '8' AND success",
                            Integer.class))
                    .isEqualTo(1);
            ConversationRepository repository = context.getBean(ConversationRepository.class);
            Conversation legacy = repository.findOwnedConversation(19L, 1L);
            assertThat(legacy.getDeletedAt()).isNull();
            assertThat(legacy.getTitleManuallyEdited()).isFalse();
            TurnService turns = context.getBean(TurnService.class);
            Long legacyAssistant = turns.get(1L, 19L, legacyTurn).assistantMessageId();
            assertThatThrownBy(() -> turns.getTrace(1L, 19L, legacyAssistant)).isInstanceOf(BusinessException.class);
            assertThat(repository.findTurn(19L, legacyTurn))
                    .hasSize(2)
                    .allSatisfy(message -> assertThat(message.getMemoryTrace()).isNull());
            assertThat(repository.listMessages(19L, 10, 0))
                    .hasSize(2)
                    .allSatisfy(message -> assertThat(message.getMemoryTrace()).isNull());
            Conversation conversation = new Conversation();
            conversation.setOwnerUserId(1L);
            conversation.setKnowledgeBaseId(2L);
            repository.insertConversation(conversation);
            Long id = conversation.getId();
            assertThat(id).isPositive();
            Conversation stored = repository.findOwnedConversation(id, 1L);
            assertThat(stored.getOwnerUserId()).isEqualTo(1L);
            assertThat(stored.getKnowledgeBaseId()).isEqualTo(2L);
            assertThat(stored.getTitle()).isEqualTo("新会话");
            assertThat(stored.getCreatedAt()).isNotNull().isEqualTo(stored.getUpdatedAt());
            jdbc.update(
                    "INSERT INTO app_user (id, username, password_hash, status) VALUES (7, 'other', 'hash', 'ACTIVE')");
            jdbc.update(
                    "INSERT INTO knowledge_base (id, name, owner_user_id) VALUES (8, 'other base', 1), (9, 'private', 7)");
            jdbc.update(
                    """
                    INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id, updated_at)
                    VALUES (20, 1, 2, '2026-01-01T00:00:00Z'),
                           (21, 1, 2, '2026-01-01T00:00:00Z'),
                           (22, 1, 8, '2026-01-01T00:00:00Z'),
                           (23, 7, 9, '2026-01-01T00:00:00Z')
                    """);
            assertThat(repository.findOwnedConversation(id, 7L)).isNull();
            assertThat(repository.listOwnedConversations(1L, 2L, null))
                    .extracting(Conversation::getId)
                    .containsExactly(id, 21L, 20L);
            assertThat(repository.listOwnedConversations(1L, 8L, null))
                    .extracting(Conversation::getId)
                    .containsExactly(22L);
            assertThat(repository.listOwnedConversations(1L, 9L, null)).isEmpty();
            jdbc.update("UPDATE chat_conversation SET title = 'Match %_' WHERE id IN (20, 22, 23)");
            jdbc.update("UPDATE chat_conversation SET title = 'Match xy' WHERE id = 21");
            assertThat(repository.listOwnedConversations(1L, null, null))
                    .extracting(Conversation::getId)
                    .containsExactly(id, 19L, 22L, 21L, 20L);
            assertThat(repository.listOwnedConversations(1L, null, "  MATCH %_  "))
                    .extracting(Conversation::getId)
                    .containsExactly(22L, 20L);
            jdbc.update("UPDATE knowledge_base SET deleted_at = CURRENT_TIMESTAMP WHERE id = 8");
            repository.delete(20L);
            assertThat(repository.listOwnedConversations(1L, null, null))
                    .extracting(Conversation::getId)
                    .containsExactly(id, 19L, 21L);

            UUID turn = UUID.randomUUID();
            Message user = message(id, turn, MessageRole.USER, null);
            user.setContent("问题");
            repository.insertMessage(user);
            Message assistant = message(id, turn, MessageRole.ASSISTANT, MessageStatus.PROCESSING);
            assistant.setCitations("[{\"chunkId\": 5}]");
            repository.insertMessage(assistant);
            // 固定为同一时刻，验证跨页时仍按主键顺序读取。
            jdbc.update("UPDATE chat_message SET created_at = CURRENT_TIMESTAMP WHERE conversation_id = ?", id);
            assertThat(repository.listMessages(id, 1, 0))
                    .extracting(Message::getId)
                    .containsExactly(user.getId());
            assertThat(repository.listMessages(id, 1, 1))
                    .extracting(Message::getId)
                    .containsExactly(assistant.getId());
            assertThat(repository.listMessages(id, 1, 2)).isEmpty();
            List<Message> messages = repository.listMessages(id, 10, 0);
            assertThat(messages).extracting(Message::getId).containsExactly(user.getId(), assistant.getId());
            assertThat(assistant.getId()).isPositive();
            Message storedUser = messages.getFirst();
            assertThat(storedUser.getConversationId()).isEqualTo(id);
            assertThat(storedUser.getTurnId()).isEqualTo(turn);
            assertThat(storedUser.getRole()).isEqualTo(MessageRole.USER);
            assertThat(storedUser.getContent()).isEqualTo("问题");
            assertThat(storedUser.getStatus()).isNull();
            assertThat(storedUser.getCitations()).isEqualTo("[]");
            Message storedAssistant = messages.getLast();
            assertThat(storedAssistant.getTurnId()).isEqualTo(turn);
            assertThat(storedAssistant.getRole()).isEqualTo(MessageRole.ASSISTANT);
            assertThat(storedAssistant.getStatus()).isEqualTo(MessageStatus.PROCESSING);
            assertThat(storedAssistant.getCitations()).isEqualTo("[{\"chunkId\": 5}]");
            assertThat(storedAssistant.getCreatedAt()).isNotNull();
            assertThat(storedAssistant.getCompletedAt()).isNull();
            assertThatThrownBy(() -> repository.insertMessage(message(id, turn, MessageRole.USER, null)))
                    .hasStackTraceContaining("uq_chat_message_turn_role");

            UUID nextTurn = UUID.randomUUID();
            assertThatThrownBy(() -> repository.insertMessage(
                            message(id, nextTurn, MessageRole.ASSISTANT, MessageStatus.CANCEL_REQUESTED)))
                    .hasStackTraceContaining("uq_chat_message_active_assistant");
            jdbc.update("UPDATE chat_message SET status = 'CANCEL_REQUESTED' WHERE id = ?", assistant.getId());
            assertThatThrownBy(() -> repository.insertMessage(
                            message(id, nextTurn, MessageRole.ASSISTANT, MessageStatus.PROCESSING)))
                    .hasStackTraceContaining("uq_chat_message_active_assistant");
            jdbc.update("UPDATE chat_message SET status = 'CANCELLED' WHERE id = ?", assistant.getId());

            Instant completedAt = Instant.parse("2026-11-22T10:00:00Z");
            Message failed = message(id, UUID.randomUUID(), MessageRole.ASSISTANT, MessageStatus.FAILED);
            failed.setErrorCode("TEST_FAILURE");
            failed.setCompletedAt(completedAt);
            repository.insertMessage(failed);
            repository.insertMessage(message(id, nextTurn, MessageRole.ASSISTANT, MessageStatus.PROCESSING));
            assertThat(repository.listMessages(id, 10, 0))
                    .filteredOn(row -> row.getId().equals(failed.getId()))
                    .singleElement()
                    .satisfies(row -> {
                        assertThat(row.getErrorCode()).isEqualTo("TEST_FAILURE");
                        assertThat(row.getCompletedAt()).isEqualTo(completedAt);
                    });

            assertThatThrownBy(() -> jdbc.update(
                            "INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id) VALUES (10, 99, 2)"))
                    .hasStackTraceContaining("chat_conversation_owner_user_id_fkey");
            assertThatThrownBy(() -> jdbc.update(
                            "INSERT INTO chat_conversation (id, owner_user_id, knowledge_base_id) VALUES (10, 1, 99)"))
                    .hasStackTraceContaining("chat_conversation_knowledge_base_id_fkey");
            assertThatThrownBy(() -> repository.insertMessage(message(99L, nextTurn, MessageRole.USER, null)))
                    .hasStackTraceContaining("chat_message_conversation_id_fkey");
            assertThatThrownBy(() -> repository.insertMessage(
                            message(id, UUID.randomUUID(), MessageRole.USER, MessageStatus.FAILED)))
                    .hasStackTraceContaining("chk_chat_message_role_status");
            assertThatThrownBy(
                            () -> repository.insertMessage(message(id, UUID.randomUUID(), MessageRole.ASSISTANT, null)))
                    .hasStackTraceContaining("chk_chat_message_role_status");
        }
    }

    private List<String> existingRows(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                """
                SELECT (to_jsonb(r) - 'memory_enabled')::text FROM app_user r
                UNION ALL SELECT (to_jsonb(r) - 'deleted_at' - 'updated_at')::text FROM knowledge_base r
                UNION ALL SELECT (to_jsonb(r) - 'deleted_at')::text FROM document r
                UNION ALL SELECT to_jsonb(r)::text FROM document_index_version r
                UNION ALL SELECT to_jsonb(r)::text FROM document_chunk r
                UNION ALL SELECT to_jsonb(r)::text FROM document_import_task r
                UNION ALL SELECT (to_jsonb(r) - 'deleted_at' - 'title_manually_edited')::text FROM chat_conversation r
                UNION ALL SELECT (to_jsonb(r) - 'memory_trace')::text FROM chat_message r
                ORDER BY 1
                """,
                String.class);
    }

    private Message message(Long conversationId, UUID turnId, MessageRole role, MessageStatus status) {
        Message message = new Message();
        message.setConversationId(conversationId);
        message.setTurnId(turnId);
        message.setRole(role);
        message.setStatus(status);
        return message;
    }
}
