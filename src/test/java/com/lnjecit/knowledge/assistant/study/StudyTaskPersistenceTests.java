package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.controller.StudyTaskController;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskResponse;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskExecutor;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
class StudyTaskPersistenceTests {
    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
                            "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                    .asCompatibleSubstituteFor("postgres"))
            .withImagePullPolicy(image -> false);

    @Test
    void persistsTaskLifecycleAndRetainsHistoryAfterKnowledgeBaseDeletion() throws Exception {
        SpringApplication application = new SpringApplication(KnowledgeAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        AtomicReference<StudyWorkflowService> fixture = new AtomicReference<>();
        StudyWorkflowService routing = mock(StudyWorkflowService.class);
        when(routing.execute(any(StudyRequest.class), any(StudyChatBudget.class), any(StudyExecutionObserver.class)))
                .thenAnswer(invocation -> fixture.get()
                        .execute(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
        application.addInitializers(context -> ((GenericApplicationContext) context)
                .registerBean(
                        "offlineStudyWorkflow",
                        StudyWorkflowService.class,
                        () -> routing,
                        definition -> definition.setPrimary(true)));

        try (ConfigurableApplicationContext context = application.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false",
                "--assistant.study.queue-capacity=1")) {
            assertThat(context.getBean(Flyway.class).info().applied())
                    .anySatisfy(migration ->
                            assertThat(migration.getVersion().getVersion()).isEqualTo("18"));

            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForList(
                            """
                    SELECT col_description(attrelid, attnum)
                    FROM pg_attribute
                    WHERE attrelid IN ('study_task'::regclass, 'study_task_result'::regclass)
                      AND attnum > 0 AND NOT attisdropped
                    """,
                            String.class))
                    .hasSize(21)
                    .allSatisfy(comment -> assertThat(comment).isNotBlank());
            assertThat(jdbc.queryForList(
                            """
                    SELECT obj_description(oid, 'pg_class')
                    FROM pg_class
                    WHERE oid IN ('study_task'::regclass, 'study_task_result'::regclass)
                    """,
                            String.class))
                    .hasSize(2)
                    .allSatisfy(comment -> assertThat(comment).isNotBlank());
            jdbc.execute(
                    """
                    INSERT INTO app_user(id,username,password_hash,status)
                    VALUES (1,'owner','test-only','ACTIVE'), (2,'other','test-only','ACTIVE')
                    """);
            KnowledgeBaseService bases = context.getBean(KnowledgeBaseService.class);
            long baseId = bases.create(1L, "知识库", null).getId();
            long otherBaseId = bases.create(1L, "另一个知识库", null).getId();
            StudyTaskMapper tasks = context.getBean(StudyTaskMapper.class);
            StudyTaskResultMapper results = context.getBean(StudyTaskResultMapper.class);
            JsonMapper json = context.getBean(JsonMapper.class);

            long id = insert(tasks, baseId, "Java 100%_");
            long secondId = insert(tasks, otherBaseId, "Java 并发");
            jdbc.update("UPDATE study_task SET created_at = '2026-01-01T00:00:00Z' WHERE owner_user_id = 1");
            StudyTask pending = tasks.selectById(id);
            assertThat(pending.getStatus()).isEqualTo(StudyTaskStatus.PENDING);
            assertThat(pending.getExplorationMode()).isEqualTo(StudyExplorationMode.FIXED);
            assertThat(pending.getProgress()).isEqualTo("{}");
            assertThat(pending.getCreatedAt()).isNotNull();
            assertThat(tasks.selectOwned(id, 2)).isNull();
            assertThat(tasks.existsActiveByOwner(1)).isTrue();
            assertThat(tasks.existsActiveByOwner(2)).isFalse();
            assertThat(tasks.existsActiveByKnowledgeBase(baseId)).isTrue();
            assertThat(tasks.deleteOwnedTerminal(id, 1)).isZero();

            assertThat(tasks.startPending(id)).isEqualTo(1);
            assertThat(tasks.startPending(id)).isZero();
            assertThat(tasks.selectOwned(id, 1).getStartedAt()).isNotNull();
            String progress =
                    """
                    {"PLANNING":{"status":"SUCCESS","startedAt":"2026-01-01T00:00:00Z","elapsedMillis":10}}
                    """;
            assertThat(tasks.updateActiveProgress(id, Stage.PLANNING, progress)).isEqualTo(1);
            assertThat(tasks.finishActive(id, StudyTaskStatus.PENDING, null, null))
                    .isZero();
            assertThat(tasks.finishActive(id, StudyTaskStatus.FAILED, "TASK_TIMEOUT", "学习任务超时"))
                    .isEqualTo(1);
            assertThat(tasks.finishActive(id, StudyTaskStatus.SUCCESS, null, null))
                    .isZero();
            assertThat(tasks.updateActiveProgress(id, Stage.EXPLORING, "{}")).isZero();
            assertThat(tasks.startPending(id)).isZero();
            assertThat(tasks.existsActiveByKnowledgeBase(baseId)).isFalse();

            StudyTask failed = tasks.selectOwned(id, 1);
            assertThat(failed.getStatus()).isEqualTo(StudyTaskStatus.FAILED);
            assertThat(failed.getCurrentStage()).isEqualTo(Stage.PLANNING);
            assertThat(failed.getErrorCode()).isEqualTo("TASK_TIMEOUT");
            assertThat(failed.getErrorMessage()).isEqualTo("学习任务超时");
            assertThat(failed.getCompletedAt()).isNotNull();
            assertThat(json.readTree(failed.getProgress())).isEqualTo(json.readTree(progress));

            assertThat(tasks.countHistory(1, "java", null, null)).isEqualTo(2);
            assertThat(tasks.countHistory(2, null, null, null)).isZero();
            assertThat(tasks.countHistory(1, "java", otherBaseId, StudyTaskStatus.FAILED))
                    .isZero();
            assertThat(tasks.selectHistory(1, "java", null, null, 1, 0))
                    .extracting(StudyTask::getId)
                    .containsExactly(secondId);
            assertThat(tasks.selectHistory(1, "java", null, null, 1, 1))
                    .extracting(StudyTask::getId)
                    .containsExactly(id);
            assertThat(tasks.selectHistory(1, "%_", baseId, StudyTaskStatus.FAILED, 10, 0))
                    .extracting(StudyTask::getId)
                    .containsExactly(id);

            assertThat(results.selectById(id)).isNull();
            StudyTaskResult result = new StudyTaskResult();
            result.setTaskId(id);
            result.setReport("{\"sections\":[\"摘要\"]}");
            result.setTrace("{\"nodes\":[]}");
            assertThat(results.insert(result)).isEqualTo(1);

            bases.delete(baseId, 1L);
            assertThat(jdbc.queryForObject(
                            "SELECT deleted_at IS NOT NULL FROM knowledge_base WHERE id = ?", Boolean.class, baseId))
                    .isTrue();
            assertThat(tasks.selectOwned(id, 1).getKnowledgeBaseName()).isEqualTo("知识库");
            StudyTaskResult saved = results.selectById(id);
            assertThat(saved.getSchemaVersion()).isEqualTo(1);
            assertThat(json.readTree(saved.getReport())).isEqualTo(json.readTree(result.getReport()));
            assertThat(json.readTree(saved.getTrace())).isEqualTo(json.readTree(result.getTrace()));

            assertThat(tasks.deleteOwnedTerminal(id, 2)).isZero();
            assertThat(tasks.deleteOwnedTerminal(id, 1)).isEqualTo(1);
            assertThat(tasks.selectById(id)).isNull();
            assertThat(results.selectById(id)).isNull();
            jdbc.update("UPDATE study_task SET status = 'CANCEL_REQUESTED' WHERE id = ?", secondId);
            assertThat(tasks.existsActiveByOwner(1)).isTrue();
            assertThat(tasks.existsActiveByKnowledgeBase(otherBaseId)).isTrue();
            StudyTaskResult empty = new StudyTaskResult();
            empty.setTaskId(secondId);
            assertThat(results.insert(empty)).isEqualTo(1);
            assertThat(results.selectById(secondId).getReport()).isNull();
            assertThat(results.selectById(secondId).getTrace()).isNull();
            assertThat(tasks.finishActive(secondId, StudyTaskStatus.CANCELLED, null, null))
                    .isEqualTo(1);
            assertThat(tasks.existsActiveByOwner(1)).isFalse();

            verifyExecution(context, fixture, otherBaseId);
        }
    }

    private void verifyExecution(
            ConfigurableApplicationContext context, AtomicReference<StudyWorkflowService> fixture, long baseId)
            throws Exception {
        StudyTaskMapper tasks = context.getBean(StudyTaskMapper.class);
        StudyTaskResultMapper results = context.getBean(StudyTaskResultMapper.class);
        StudyTaskExecutor executor = context.getBean(StudyTaskExecutor.class);
        RedissonClient redis = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(redis.getLock("knowledge-assistant:study:submit:1")).thenReturn(lock);
        when(lock.tryLock(1, TimeUnit.SECONDS)).thenReturn(true);
        StudyTaskService service = new StudyTaskService(
                tasks,
                results,
                context.getBean(KnowledgeBaseService.class),
                redis,
                context.getBean(PlatformTransactionManager.class),
                context.getBean(JsonMapper.class),
                executor);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.set(new StudySynthesisTests()
                .executionFixture(
                        baseId,
                        StudyExplorationMode.FIXED,
                        () -> {
                            verify(lock).unlock();
                            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                                    .isFalse();
                            entered.countDown();
                            await(release);
                        },
                        RetrievalStatus.SUCCESS));
        String response = MockMvcBuilders.standaloneSetup(new StudyTaskController(service))
                .build()
                .perform(post("/v1/study/tasks")
                        .principal(new UsernamePasswordAuthenticationToken(
                                new AuthPrincipal(1L, "owner"), null, List.of()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                """
                                {"knowledgeBaseId":%d,"topic":"Fixed"}
                                """
                                        .formatted(baseId)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        long id = context.getBean(JsonMapper.class)
                .readTree(response)
                .path("data")
                .path("id")
                .asLong();
        try {
            await(entered);
            StudyTaskResponse running = service.get(id, 1);
            assertThat(running.status()).isEqualTo(StudyTaskStatus.RUNNING);
            assertThat(running.progress().path("PLANNING").path("status").asText())
                    .isEqualTo("RUNNING");
            assertThat(executor.submit(id)).isTrue();
            long rejected = insert(tasks, baseId, "Rejected");
            assertThat(executor.submit(rejected)).isFalse();
            assertThat(tasks.selectById(rejected).getErrorCode()).isEqualTo("TASK_QUEUE_REJECTED");
        } finally {
            release.countDown();
        }
        awaitStatus(tasks, id, StudyTaskStatus.SUCCESS);
        assertThat(results.selectById(id).getReport()).isNotBlank();
        assertThat(results.selectById(id).getTrace())
                .contains("injectedEvidenceIds")
                .doesNotContain("Raw workflow chunk");
        assertThat(service.get(id, 1)
                        .progress()
                        .path("VALIDATING")
                        .path("elapsedMillis")
                        .asLong())
                .isNotNegative();

        fixture.set(new StudySynthesisTests()
                .executionFixture(baseId, StudyExplorationMode.DYNAMIC, () -> {}, RetrievalStatus.SUCCESS));
        long dynamic = service.create(new StudyRequest(1, baseId, "Dynamic", null, StudyExplorationMode.DYNAMIC))
                .id();
        awaitStatus(tasks, dynamic, StudyTaskStatus.SUCCESS);
        assertThat(results.selectById(dynamic).getReport()).isNotBlank();
        assertThat(results.selectById(dynamic).getTrace())
                .contains("initialInjectedIds")
                .doesNotContain("Raw workflow chunk");

        fixture.set(new StudySynthesisTests()
                .executionFixture(baseId, StudyExplorationMode.FIXED, () -> {}, RetrievalStatus.EMPTY_RESULT));
        long empty = service.create(new StudyRequest(1, baseId, "Empty", null)).id();
        awaitStatus(tasks, empty, StudyTaskStatus.INSUFFICIENT_EVIDENCE);
        assertThat(results.selectById(empty).getReport()).isNull();
        assertThat(results.selectById(empty).getTrace()).isNotBlank();

        fixture.set(new StudySynthesisTests()
                .executionFixture(
                        baseId,
                        StudyExplorationMode.FIXED,
                        () -> {
                            throw new IllegalStateException("offline failure");
                        },
                        RetrievalStatus.SUCCESS));
        long failed =
                service.create(new StudyRequest(1, baseId, "Failed", null)).id();
        awaitStatus(tasks, failed, StudyTaskStatus.FAILED);
        assertThat(results.selectById(failed).getReport()).isNull();
        assertThat(results.selectById(failed).getTrace()).contains("unknownChatCalls");

        verifyFinalWriteGuards(tasks, results, executor, fixture, baseId);

        doThrow(new IllegalMonitorStateException()).when(lock).unlock();
        StudyTaskResponse unlocked = service.create(new StudyRequest(1, baseId, "Unlock failed", null));
        assertThat(unlocked.status()).isEqualTo(StudyTaskStatus.FAILED);
        assertThat(unlocked.errorCode()).isEqualTo("TASK_SUBMISSION_UNLOCK_FAILED");
        assertThat(unlocked.startedAt()).isNull();
    }

    private void verifyFinalWriteGuards(
            StudyTaskMapper tasks,
            StudyTaskResultMapper results,
            StudyTaskExecutor executor,
            AtomicReference<StudyWorkflowService> fixture,
            long baseId)
            throws InterruptedException {
        long rollback = insert(tasks, baseId, "Rollback");
        StudyTaskResult existing = new StudyTaskResult();
        existing.setTaskId(rollback);
        existing.setTrace("{\"marker\":true}");
        results.insert(existing);
        fixture.set(new StudySynthesisTests()
                .executionFixture(baseId, StudyExplorationMode.FIXED, () -> {}, RetrievalStatus.SUCCESS));
        assertThat(executor.submit(rollback)).isTrue();
        awaitStatus(tasks, rollback, StudyTaskStatus.FAILED);
        assertThat(tasks.selectById(rollback).getErrorCode()).isEqualTo("TASK_PERSISTENCE_FAILED");
        assertThat(tasks.selectById(rollback).getProgress()).contains("RUNNING").doesNotContain("COMPLETE");
        assertThat(results.selectById(rollback).getTrace()).contains("marker");

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.set(new StudySynthesisTests()
                .executionFixture(
                        baseId,
                        StudyExplorationMode.FIXED,
                        () -> {
                            entered.countDown();
                            await(release);
                        },
                        RetrievalStatus.SUCCESS));
        long late = insert(tasks, baseId, "Late");
        assertThat(executor.submit(late)).isTrue();
        try {
            await(entered);
            assertThat(tasks.finishActive(late, StudyTaskStatus.CANCELLED, null, null))
                    .isEqualTo(1);
            long barrier = insert(tasks, baseId, "Barrier");
            assertThat(executor.submit(barrier)).isTrue();
            release.countDown();
            awaitStatus(tasks, barrier, StudyTaskStatus.FAILED);
        } finally {
            release.countDown();
        }
        assertThat(tasks.selectById(late).getStatus()).isEqualTo(StudyTaskStatus.CANCELLED);
        assertThat(results.selectById(late)).isNull();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static void awaitStatus(StudyTaskMapper tasks, long id, StudyTaskStatus expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        StudyTask task = tasks.selectById(id);
        while ((task.getStatus() == StudyTaskStatus.PENDING || task.getStatus() == StudyTaskStatus.RUNNING)
                && System.nanoTime() < deadline) {
            Thread.sleep(20);
            task = tasks.selectById(id);
        }
        assertThat(task.getStatus())
                .as("task %s progress %s", id, task.getProgress())
                .isEqualTo(expected);
    }

    private long insert(StudyTaskMapper tasks, long baseId, String topic) {
        StudyTask task = new StudyTask();
        task.setOwnerUserId(1L);
        task.setKnowledgeBaseId(baseId);
        task.setKnowledgeBaseName("知识库");
        task.setTopic(topic);
        assertThat(tasks.insert(task)).isEqualTo(1);
        assertThat(task.getId()).isPositive();
        return task.getId();
    }
}
