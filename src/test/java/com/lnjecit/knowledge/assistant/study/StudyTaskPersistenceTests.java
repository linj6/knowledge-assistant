package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.web.ApiExceptionHandler;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.controller.StudyEvidenceController;
import com.lnjecit.knowledge.assistant.study.controller.StudyTaskController;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskResponse;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.exploring.StudyDynamicExploration;
import com.lnjecit.knowledge.assistant.study.exploring.StudyKnowledgeToolsTests;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskExecutor;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskMaintenance;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskService;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
class StudyTaskPersistenceTests {
    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
                            "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                    .asCompatibleSubstituteFor("postgres"))
            .withImagePullPolicy(image -> false);

    @Container
    final GenericContainer<?> redisServer = new GenericContainer<>("redis:7.4").withExposedPorts(6379);

    @Test
    void migratesEmptyDatabaseThroughV19InOneRun() {
        Flyway flyway = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(19);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("19");
        flyway.validate();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void persistsTaskLifecycleAndRetainsHistoryAfterKnowledgeBaseDeletion(CapturedOutput output) throws Exception {
        DriverManagerDataSource migrationDataSource =
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(migrationDataSource).target("18").load().migrate();
        JdbcTemplate legacy = new JdbcTemplate(migrationDataSource);
        legacy.update(
                "INSERT INTO app_user(id,username,password_hash,status) VALUES (99,'legacy','test-only','ACTIVE')");
        legacy.update("INSERT INTO knowledge_base(id,name,owner_user_id) VALUES (99,'legacy',99)");
        legacy.update(
                """
                INSERT INTO study_task(id,owner_user_id,knowledge_base_id,knowledge_base_name,topic,status)
                VALUES (99,99,99,'legacy','legacy','SUCCESS')
                """);
        legacy.update(
                "INSERT INTO study_task_result(task_id,report,trace) VALUES (99,'{\"sections\":[]}','{\"nodes\":[]}')");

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
                "--assistant.study.queue-capacity=1",
                "--spring.data.redis.host=" + redisServer.getHost(),
                "--spring.data.redis.port=" + redisServer.getMappedPort(6379))) {
            assertThat(context.getBean(Flyway.class).info().applied())
                    .anySatisfy(migration ->
                            assertThat(migration.getVersion().getVersion()).isEqualTo("19"));

            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForList(
                            """
                    SELECT col_description(attrelid, attnum)
                    FROM pg_attribute
                    WHERE attrelid IN ('study_task'::regclass, 'study_task_result'::regclass)
                      AND attnum > 0 AND NOT attisdropped
                    """,
                            String.class))
                    .hasSize(23)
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

            StudyTaskService service = context.getBean(StudyTaskService.class);
            assertThat(tasks.selectOwned(99, 99).getSourceMode()).isEqualTo(StudySourceMode.LOCAL);
            assertThat(results.selectById(99L).getSchemaVersion()).isEqualTo(1);
            assertThat(results.selectById(99L).getEvidence()).isNull();
            assertThat(service.result(99, 99, false))
                    .isEqualTo(json.readTree(results.selectById(99L).getReport()));
            assertThat(service.result(99, 99, true).path("nodes").isArray()).isTrue();
            assertThatThrownBy(() -> service.result(99, 1, false)).isInstanceOf(BusinessException.class);

            verifyMultiSourceCreation(context, jdbc, baseId);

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
            assertThat(tasks.finishExecution(id, StudyTaskStatus.SUCCESS, null, null, Instant.EPOCH))
                    .isEqualTo(StudyTaskStatus.FAILED);
            assertThat(tasks.finishExecution(id, StudyTaskStatus.SUCCESS, null, null, Instant.now()))
                    .isNull();
            assertThat(tasks.updateActiveProgress(id, Stage.EXPLORING, "{}")).isZero();
            assertThat(tasks.startPending(id)).isZero();
            assertThat(tasks.existsActiveByKnowledgeBase(baseId)).isFalse();

            StudyTask failed = tasks.selectOwned(id, 1);
            assertThat(failed.getStatus()).isEqualTo(StudyTaskStatus.FAILED);
            assertThat(failed.getCurrentStage()).isEqualTo(Stage.PLANNING);
            assertThat(failed.getErrorCode()).isEqualTo("TASK_TIMEOUT");
            assertThat(failed.getErrorMessage()).isEqualTo("专题学习执行超时");
            assertThat(failed.getCompletedAt()).isNotNull();
            assertThat(json.readTree(failed.getProgress()).path("PLANNING"))
                    .isEqualTo(json.readTree(progress).path("PLANNING"));

            assertThat(tasks.countHistory(1, "java", null, null, null)).isEqualTo(2);
            assertThat(tasks.countHistory(2, null, null, null, null)).isZero();
            assertThat(tasks.countHistory(1, "java", otherBaseId, StudyTaskStatus.FAILED, null))
                    .isZero();
            assertThat(tasks.selectHistory(1, "java", null, null, null, 1, 0))
                    .extracting(StudyTask::getId)
                    .containsExactly(secondId);
            assertThat(tasks.selectHistory(1, "java", null, null, null, 1, 1))
                    .extracting(StudyTask::getId)
                    .containsExactly(id);
            assertThat(tasks.selectHistory(1, "%_", baseId, StudyTaskStatus.FAILED, null, 10, 0))
                    .extracting(StudyTask::getId)
                    .containsExactly(id);

            assertThat(results.selectById(id)).isNull();
            StudyTaskResult result = new StudyTaskResult();
            result.setTaskId(id);
            result.setReport("{\"sections\":[\"摘要\"]}");
            result.setTrace(
                    "{\"nodes\":[{\"stage\":\"OUTLINING\",\"status\":\"FAILED\",\"error\":\"INVALID_STUDY_OUTLINE\"}]}");
            assertThat(results.insert(result)).isEqualTo(1);

            bases.delete(baseId, 1L);
            assertThat(jdbc.queryForObject(
                            "SELECT deleted_at IS NOT NULL FROM knowledge_base WHERE id = ?", Boolean.class, baseId))
                    .isTrue();
            assertThat(tasks.selectOwned(id, 1).getKnowledgeBaseName()).isEqualTo("知识库");
            StudyTaskResult saved = results.selectById(id);
            assertThat(saved.getSchemaVersion()).isEqualTo(1);
            assertThat(json.readTree(saved.getReport())).isEqualTo(json.readTree(result.getReport()));
            assertThat(context.getBean(StudyTaskService.class).result(id, 1, true))
                    .isEqualTo(json.readTree(result.getTrace()));
            assertThatThrownBy(() -> service.result(id, 1, false)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service.evidence(id, 1, "E1")).isInstanceOf(BusinessException.class);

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
            assertThat(tasks.finishExecution(secondId, StudyTaskStatus.FAILED, null, null, Instant.now()))
                    .isEqualTo(StudyTaskStatus.CANCELLED);
            assertThat(tasks.existsActiveByOwner(1)).isFalse();

            verifyExecution(context, fixture, otherBaseId, output);
            long mixedBaseId = bases.create(2L, "多来源验证", null).getId();
            verifySourceAndEvidenceStorage(context, jdbc, fixture, mixedBaseId);
            long hybridId = 103L;
            JsonNode hybridReport = service.result(hybridId, 2L, false);
            JsonNode hybridTrace = service.result(hybridId, 2L, true);
            String webId = hybridReport.at("/sources/1/evidenceId").asString();
            String localId = hybridReport.at("/sources/0/evidenceId").asString();
            var webSnapshot = service.evidence(hybridId, 2L, webId).webSnapshot();
            assertThat(webSnapshot.content()).endsWith("TAIL");
            MockMvc api = verifyWebApi(context, fixture, mixedBaseId);
            bases.delete(mixedBaseId, 2L);
            String retry =
                    """
                    {"topic":"source test","sourceMode":"HYBRID","knowledgeBaseId":"%d"}
                    """
                            .formatted(mixedBaseId);
            api.perform(post("/api/v1/study/tasks")
                            .servletPath("/api")
                            .principal(owner(2))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(retry))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40000));
            api.perform(post("/api/v1/study/tasks")
                            .servletPath("/api")
                            .principal(owner(2))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(retry.replace("{", "{\"webEgressConfirmed\":true,")))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(40401));
            assertThat(service.result(hybridId, 2L, false)).isEqualTo(hybridReport);
            assertThat(service.result(hybridId, 2L, true)).isEqualTo(hybridTrace);
            assertThat(service.evidence(hybridId, 2L, webId).webSnapshot()).isEqualTo(webSnapshot);
            String path = "/api/v1/study/tasks/" + hybridId;
            api.perform(get(path + "/report").servletPath("/api").principal(owner(2)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.sources[0].source").value("LOCAL_KNOWLEDGE"))
                    .andExpect(jsonPath("$.data.sources[0].knowledgeBaseId").value(Long.toString(mixedBaseId)));
            api.perform(get(path + "/trace").servletPath("/api").principal(owner(2)))
                    .andExpect(status().isOk());
            api.perform(get(path + "/evidence/" + webId).servletPath("/api").principal(owner(2)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.content").value(webSnapshot.content()));
            api.perform(get(path + "/evidence/" + localId).servletPath("/api").principal(owner(2)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(40401));
        }
    }

    private MockMvc verifyWebApi(
            ConfigurableApplicationContext context, AtomicReference<StudyWorkflowService> fixture, long baseId)
            throws Exception {
        StudyTaskMapper tasks = context.getBean(StudyTaskMapper.class);
        StudyTaskResultMapper results = context.getBean(StudyTaskResultMapper.class);
        StudyDynamicExploration availability = mock(StudyDynamicExploration.class);
        when(availability.webToolsAvailable()).thenReturn(true);
        StudyTaskService service = new StudyTaskService(
                tasks,
                results,
                context.getBean(KnowledgeBaseService.class),
                context.getBean(RedissonClient.class),
                context.getBean(PlatformTransactionManager.class),
                context.getBean(JsonMapper.class),
                context.getBean(StudyTaskExecutor.class),
                availability);
        MockMvc api = studyApi(context, service);
        StudyKnowledgeToolsTests offline = new StudyKnowledgeToolsTests();
        fixture.set(offline.executionFixture("WEB", baseId));

        String path = api.perform(
                        post("/api/v1/study/tasks")
                                .servletPath("/api")
                                .principal(owner(2))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                {"topic":"Offline WEB closure","sourceMode":"WEB","webEgressConfirmed":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.id").isString())
                .andExpect(jsonPath("$.data.knowledgeBaseId").doesNotExist())
                .andExpect(jsonPath("$.data.knowledgeBaseName").doesNotExist())
                .andExpect(jsonPath("$.data.explorationMode").value("DYNAMIC"))
                .andReturn()
                .getResponse()
                .getHeader("Location");
        assertThat(path).startsWith("/api/v1/study/tasks/");
        long id = Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
        awaitStatus(tasks, id, StudyTaskStatus.SUCCESS);
        api.perform(get(path).servletPath("/api").principal(owner(2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"));
        api.perform(get("/api/v1/study/tasks")
                        .servletPath("/api")
                        .principal(owner(2))
                        .param("keyword", "closure")
                        .param("sourceMode", "WEB")
                        .param("status", "SUCCESS")
                        .param("page", "1")
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value("1"))
                .andExpect(jsonPath("$.data.items[0].id").value(Long.toString(id)));
        api.perform(get(path + "/report").servletPath("/api").principal(owner(2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content.topics").isArray())
                .andExpect(jsonPath("$.data.sources[0].source").value("WEB"))
                .andExpect(jsonPath("$.data.sources[0].evidenceId").value("E1"));
        api.perform(get(path + "/trace").servletPath("/api").principal(owner(2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodes.length()").value(5));
        JsonNode snapshot = context.getBean(JsonMapper.class)
                .readTree(results.selectById(id).getEvidence())
                .get(0);
        for (int read = 0; read < 2; read++) {
            api.perform(get(path + "/evidence/E1").servletPath("/api").principal(owner(2)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.source").value("WEB"))
                    .andExpect(jsonPath("$.data.evidenceId").value("E1"))
                    .andExpect(jsonPath("$.data.content")
                            .value(snapshot.path("content").asString()))
                    .andExpect(jsonPath("$.data.web.contentSha256")
                            .value(snapshot.at("/web/contentSha256").asString()));
        }
        offline.verifySingleExecutionFetch();
        api.perform(delete(path).servletPath("/api").principal(owner(2))).andExpect(status().isOk());
        api.perform(get(path).servletPath("/api").principal(owner(2)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40404));
        assertThat(results.selectById(id)).isNull();
        return api;
    }

    private MockMvc studyApi(ConfigurableApplicationContext context, StudyTaskService service) {
        return MockMvcBuilders.standaloneSetup(
                        new StudyTaskController(service),
                        new StudyEvidenceController(
                                service,
                                context.getBean(KnowledgeBaseService.class),
                                context.getBean(DocumentQueryService.class)))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class)))
                .build();
    }

    private UsernamePasswordAuthenticationToken owner(long id) {
        return UsernamePasswordAuthenticationToken.authenticated(new AuthPrincipal(id, "owner"), null, List.of());
    }

    private void verifySourceAndEvidenceStorage(
            ConfigurableApplicationContext context,
            JdbcTemplate jdbc,
            AtomicReference<StudyWorkflowService> fixture,
            long baseId)
            throws Exception {
        StudyTaskMapper tasks = context.getBean(StudyTaskMapper.class);
        StudyTaskResultMapper results = context.getBean(StudyTaskResultMapper.class);
        StudyTaskExecutor executor = context.getBean(StudyTaskExecutor.class);
        String insert =
                """
                INSERT INTO study_task(id, owner_user_id, topic, source_mode, exploration_mode,
                    knowledge_base_id, knowledge_base_name)
                VALUES (?, 2, 'source test', ?, ?, ?, ?)
                """;
        assertThatThrownBy(() -> jdbc.update(insert, 101, "WEB", "FIXED", null, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 101, "LOCAL", "FIXED", null, "snapshot"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 101, "HYBRID", "DYNAMIC", baseId, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 101, "WEB", "DYNAMIC", baseId, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(insert, 101, "WEB", "DYNAMIC", null, null);

        String insertResult =
                "INSERT INTO study_task_result(task_id, schema_version, evidence) VALUES (101, ?, CAST(? AS jsonb))";
        assertThatThrownBy(() -> jdbc.update(insertResult, 1, "[]"))
                .isInstanceOf(DataIntegrityViolationException.class);
        for (String invalid : new String[] {null, "null", "{}", "1"}) {
            assertThatThrownBy(() -> jdbc.update(insertResult, 2, invalid))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        fixture.set(new StudyKnowledgeToolsTests().unavailableFixture());
        assertThat(executor.submit(101L)).isTrue();
        awaitStatus(tasks, 101L, StudyTaskStatus.FAILED);
        assertThat(tasks.selectOwned(101L, 2).getErrorCode()).isEqualTo("STUDY_WEB_UNAVAILABLE");
        StudyTaskResult failed = results.selectById(101L);
        assertThat(failed.getSchemaVersion()).isEqualTo(2);
        assertThat(failed.getEvidence()).isEqualTo("[]");
        assertThat(failed.getReport()).isNull();
        assertThat(failed.getTrace()).contains("STUDY_WEB_UNAVAILABLE");

        JsonMapper json = context.getBean(JsonMapper.class);
        StudyTaskService service = context.getBean(StudyTaskService.class);
        long id = 102;
        for (String scenario : List.of("WEB", "HYBRID", "HYBRID_LOCAL", "HYBRID_UNCITED", "LOCAL")) {
            boolean web = "WEB".equals(scenario);
            boolean local = "LOCAL".equals(scenario);
            fixture.set(new StudyKnowledgeToolsTests().executionFixture(scenario, baseId));
            jdbc.update(
                    insert,
                    id,
                    web ? "WEB" : local ? "LOCAL" : "HYBRID",
                    "DYNAMIC",
                    web ? null : baseId,
                    web ? null : "snapshot");
            assertThat(executor.submit(id)).isTrue();
            awaitStatus(tasks, id, StudyTaskStatus.SUCCESS);
            StudyTaskResult result = results.selectById(id);
            assertThat(result.getSchemaVersion()).isEqualTo(local ? 1 : 2);
            if (!web) assertSearchTrace(json, result, local);
            if (local) {
                assertThat(result.getEvidence()).isNull();
                assertThat(service.result(id++, 2L, false).path("sources").size())
                        .isEqualTo(1);
                continue;
            }
            JsonNode evidence = json.readTree(result.getEvidence());
            assertThat(evidence.size()).isEqualTo(web || "HYBRID_LOCAL".equals(scenario) ? 1 : 2);
            JsonNode report = service.result(id, 2L, false);
            assertThat(report.path("sources").size()).isEqualTo("HYBRID".equals(scenario) ? 2 : 1);
            assertThat(service.result(id, 2L, true).path("nodes").size()).isEqualTo(5);
            long taskId = id++;
            assertThatThrownBy(() -> service.result(taskId, 1L, false)).isInstanceOf(BusinessException.class);
            if (!"HYBRID_LOCAL".equals(scenario)) {
                JsonNode page = evidence.get(web ? 0 : 1);
                assertThat(page.path("content").asString()).isEqualTo("文".repeat(2996) + "TAIL");
                assertThat(page.at("/web/requestedUrl").asString()).isEqualTo("https://example.org/one");
                assertThat(page.at("/web/contentSha256").asString())
                        .isEqualTo("79a1c54590fef36f16ca049ac22f4cc08307cd1db4dd8d40048cab9d8ed46241");
            }
        }

        StudyTaskResponse.Page firstPage =
                service.list(2L, "SOURCE TEST", baseId, StudyTaskStatus.SUCCESS, StudySourceMode.HYBRID, 1, 2);
        StudyTaskResponse.Page secondPage =
                service.list(2L, "source test", baseId, StudyTaskStatus.SUCCESS, StudySourceMode.HYBRID, 2, 2);
        assertThat(firstPage.total()).isEqualTo(3);
        assertThat(firstPage.items()).hasSize(2);
        assertThat(secondPage.total()).isEqualTo(3);
        assertThat(secondPage.items()).hasSize(1);
        assertThat(secondPage.items()).doesNotContainAnyElementsOf(firstPage.items());
        assertThat(service.list(1L, "source test", baseId, StudyTaskStatus.SUCCESS, StudySourceMode.HYBRID, 1, 2)
                        .total())
                .isZero();
        assertThat(service.list(2L, "source test", baseId, StudyTaskStatus.SUCCESS, StudySourceMode.WEB, 1, 2)
                        .total())
                .isZero();

        for (StudyTaskStatus stopped : List.of(StudyTaskStatus.CANCELLED, StudyTaskStatus.FAILED)) {
            long lateId = id++;
            StudyWorkflowService delegate = new StudyKnowledgeToolsTests().executionFixture("HYBRID", baseId);
            StudyWorkflowService held = mock(StudyWorkflowService.class);
            CountDownLatch ready = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(held.execute(any(StudyRequest.class), any(StudyChatBudget.class), any(StudyExecutionObserver.class)))
                    .thenAnswer(call -> {
                        var outcome = delegate.execute(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                        ready.countDown();
                        await(release);
                        return outcome;
                    });
            fixture.set(held);
            jdbc.update(insert, lateId, "HYBRID", "DYNAMIC", baseId, "snapshot");
            assertThat(executor.submit(lateId)).isTrue();
            try {
                await(ready);
                if (stopped == StudyTaskStatus.CANCELLED) {
                    assertThat(tasks.cancelOwned(lateId, 2L)).isEqualTo(1);
                } else {
                    jdbc.update(
                            "UPDATE study_task SET started_at = now() - interval '11 minutes' WHERE id = ?", lateId);
                    assertThat(tasks.expireTasks(600_000, 600_000, 180_000)).isEqualTo(1);
                }
            } finally {
                release.countDown();
            }
            awaitStatus(tasks, lateId, stopped);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (results.selectById(lateId) == null && System.nanoTime() < deadline) Thread.sleep(20);
            StudyTaskResult late = results.selectById(lateId);
            assertThat(late).isNotNull();
            assertThat(late.getSchemaVersion()).isEqualTo(2);
            assertThat(late.getEvidence()).isEqualTo("[]");
            assertThat(late.getReport()).isNull();
            assertThat(late.getTrace()).contains("dynamicEvidenceFlow").doesNotContain("TAIL");
            assertSearchTrace(json, late, false);
        }

        jdbc.update(insert, id, "WEB", "DYNAMIC", null, null);
        StudyTaskResult existing = new StudyTaskResult();
        existing.setTaskId(id);
        existing.setSchemaVersion(2);
        existing.setEvidence("[]");
        existing.setTrace("{\"marker\":true}");
        results.insert(existing);
        fixture.set(new StudyKnowledgeToolsTests().executionFixture("WEB", baseId));
        assertThat(executor.submit(id)).isTrue();
        awaitStatus(tasks, id, StudyTaskStatus.FAILED);
        assertThat(tasks.selectById(id).getErrorCode()).isEqualTo("TASK_PERSISTENCE_FAILED");
        assertThat(results.selectById(id).getTrace()).contains("marker");
    }

    private static void assertSearchTrace(JsonMapper json, StudyTaskResult result, boolean local) {
        JsonNode queries = json.readTree(result.getTrace()).at("/exploration/queries");
        assertThat(queries.size()).isEqualTo(2);
        assertThat(queries.get(0).path("query").asString()).isEqualTo("Topic");
        JsonNode dynamic = queries.get(1);
        assertThat(dynamic.at("/diagnostics/status").asString()).isEqualTo("SUCCESS");
        assertThat(dynamic.at("/hits/0/evidenceId").asString()).isEqualTo("E1");
        assertThat(dynamic.at("/hits/0/finalRank").asInt()).isEqualTo(1);
        if (local) {
            assertThat(dynamic.path("query").asString()).isEqualTo("RS04_TRACE_SENTINEL");
        } else {
            assertThat(dynamic.hasNonNull("query")).isFalse();
            assertThat(result.getTrace()).doesNotContain("RS04_TRACE_SENTINEL");
        }
    }

    private void verifyMultiSourceCreation(ConfigurableApplicationContext context, JdbcTemplate jdbc, long baseId)
            throws Exception {
        StudyDynamicExploration exploration = mock(StudyDynamicExploration.class);
        StudyTaskExecutor executor = mock(StudyTaskExecutor.class);
        JsonMapper json = context.getBean(JsonMapper.class);
        StudyTaskService service = new StudyTaskService(
                context.getBean(StudyTaskMapper.class),
                context.getBean(StudyTaskResultMapper.class),
                context.getBean(KnowledgeBaseService.class),
                context.getBean(RedissonClient.class),
                context.getBean(PlatformTransactionManager.class),
                json,
                executor,
                exploration);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new StudyTaskController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        String web =
                """
                {"topic":"Web","sourceMode":"WEB","explorationMode":null,"webEgressConfirmed":true}
                """;
        String hybrid =
                """
                {"topic":"Hybrid","sourceMode":"HYBRID","knowledgeBaseId":"%d","webEgressConfirmed":true}
                """
                        .formatted(baseId);
        for (String request : List.of(web, hybrid)) {
            for (String value : List.of("null", "false", "\"true\"")) {
                createTask(mvc, 1, request.replace(":true", ":" + value)).andExpect(status().isBadRequest());
            }
            createTask(mvc, 1, request.replace(",\"webEgressConfirmed\":true", ""))
                    .andExpect(status().isBadRequest());
        }
        createTask(mvc, 1, web.replace(":null", ":\"FIXED\"")).andExpect(status().isBadRequest());
        createTask(mvc, 1, web.replace("\"topic\"", "\"knowledgeBaseId\":" + baseId + ",\"topic\""))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(exploration);

        String unavailable = createTask(mvc, 1, web)
                .andExpect(status().isServiceUnavailable())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(json.readTree(unavailable).path("code").asInt()).isEqualTo(50302);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM study_task WHERE owner_user_id IN (1, 2)", Long.class))
                .isZero();
        verifyNoInteractions(executor);

        when(exploration.webToolsAvailable()).thenReturn(true);
        String local =
                """
                {"topic":"Local","knowledgeBaseId":"%d"}
                """.formatted(baseId);
        String dynamic = local.replace("{", "{\"sourceMode\":null,\"explorationMode\":\"DYNAMIC\",");
        createTask(mvc, 2, local).andExpect(status().isNotFound());
        createTask(mvc, 2, hybrid).andExpect(status().isNotFound());
        for (String request : List.of(local, dynamic, web, hybrid)) {
            MockHttpServletResponse response = createTask(mvc, 1, request)
                    .andExpect(status().isCreated())
                    .andReturn()
                    .getResponse();
            JsonNode data = json.readTree(response.getContentAsString()).path("data");
            long id = data.path("id").asLong();
            assertThat(response.getHeader("Location")).isEqualTo("/v1/study/tasks/" + id);
            assertThat(data.path("sourceMode").asText())
                    .isEqualTo(request.equals(web) ? "WEB" : request.equals(hybrid) ? "HYBRID" : "LOCAL");
            assertThat(data.path("explorationMode").asText()).isEqualTo(request.equals(local) ? "FIXED" : "DYNAMIC");
            assertThat(data.path("status").asText()).isEqualTo("PENDING");
            if (request.equals(web)) {
                assertThat(service.get(id, 1).knowledgeBaseId()).isNull();
                assertThat(service.get(id, 1).knowledgeBaseName()).isNull();
                assertThat(data.hasNonNull("knowledgeBaseId")).isFalse();
                assertThat(data.hasNonNull("knowledgeBaseName")).isFalse();
            } else {
                assertThat(data.path("knowledgeBaseId").asLong()).isEqualTo(baseId);
                assertThat(data.path("knowledgeBaseName").asText()).isEqualTo("知识库");
            }
            verify(executor).submit(id);
            createTask(mvc, 1, request.equals(web) ? local : web).andExpect(status().isConflict());
            service.cancel(id, 1);
            service.delete(id, 1);
        }
    }

    private ResultActions createTask(MockMvc mvc, long owner, String body) throws Exception {
        return mvc.perform(post("/v1/study/tasks")
                .principal(new UsernamePasswordAuthenticationToken(new AuthPrincipal(owner, "owner"), null, List.of()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void verifyExecution(
            ConfigurableApplicationContext context,
            AtomicReference<StudyWorkflowService> fixture,
            long baseId,
            CapturedOutput output)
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
                executor,
                mock(StudyDynamicExploration.class));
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
            long queued = insert(tasks, baseId, "Queued");
            assertThat(executor.submit(queued)).isTrue();
            long rejected = insert(tasks, baseId, "Rejected");
            assertThat(executor.submit(rejected)).isFalse();
            assertThat(tasks.selectById(rejected).getErrorCode()).isEqualTo("TASK_QUEUE_REJECTED");
            assertThat(tasks.cancelOwned(queued, 2)).isZero();
            assertThat(tasks.cancelOwned(queued, 1)).isEqualTo(1);
            assertThat(tasks.cancelOwned(queued, 1)).isZero();
            assertThat(tasks.startPending(queued)).isZero();
        } finally {
            release.countDown();
        }
        awaitStatus(tasks, id, StudyTaskStatus.SUCCESS);
        assertThat(results.selectById(id).getReport()).isNotBlank();
        assertThat(results.selectById(id).getSchemaVersion()).isEqualTo(1);
        assertThat(results.selectById(id).getEvidence()).isNull();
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
        assertThat(results.selectById(dynamic).getSchemaVersion()).isEqualTo(1);
        assertThat(results.selectById(dynamic).getEvidence()).isNull();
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

        fixture.set(new StudySynthesisTests().invalidOutlineFixture(baseId));
        long invalid = service.create(new StudyRequest(1, baseId, "Invalid outline", null))
                .id();
        awaitStatus(tasks, invalid, StudyTaskStatus.FAILED);
        assertThat(tasks.selectById(invalid).getErrorCode()).isEqualTo("WORKFLOW_FAILED");
        assertThat(results.selectById(invalid).getReport()).isNull();
        JsonNode invalidNodes = service.result(invalid, 1, true).path("nodes");
        JsonNode outline = invalidNodes.path(2);
        assertThat(outline.path("stage").asText()).isEqualTo("OUTLINING");
        assertThat(outline.path("status").asText()).isEqualTo("FAILED");
        assertThat(outline.path("error").asText()).isEqualTo("INVALID_STUDY_OUTLINE");
        assertThat(outline.at("/diagnostic/rule").asText()).isEqualTo("CITATION_NOT_INJECTED");
        assertThat(outline.at("/diagnostic/path").asText()).isEqualTo("/overview/0/evidenceIds/0");
        assertThat(invalidNodes.path(3).path("status").asText()).isEqualTo("SKIPPED");
        assertThat(invalidNodes.path(4).path("status").asText()).isEqualTo("SKIPPED");
        assertThat(output)
                .contains(
                        "event=STUDY_NODE_DIAGNOSTIC taskId=" + invalid
                                + " stage=OUTLINING errorCode=INVALID_STUDY_OUTLINE rule=CITATION_NOT_INJECTED path=/overview/0/evidenceIds/0");

        verifyFinalWriteGuards(tasks, results, executor, fixture, baseId);
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        verifyLateOutcome(tasks, results, executor, fixture, baseId, StudyTaskStatus.FAILED, late -> {
            jdbc.update("UPDATE study_task SET started_at = now() - interval '11 minutes' WHERE id = ?", late);
            assertThat(tasks.expireTasks(600_000, 600_000, 180_000)).isEqualTo(1);
        });
        verifyTimeoutScan(context, tasks, baseId, id);
        verifyRemoteCancellation(context, fixture, baseId);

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

        verifyLateOutcome(tasks, results, executor, fixture, baseId, StudyTaskStatus.CANCELLED, id -> {
            assertThat(tasks.cancelOwned(id, 1)).isEqualTo(1);
            assertThat(tasks.selectById(id).getStatus()).isEqualTo(StudyTaskStatus.CANCEL_REQUESTED);
        });
    }

    private void verifyLateOutcome(
            StudyTaskMapper tasks,
            StudyTaskResultMapper results,
            StudyTaskExecutor executor,
            AtomicReference<StudyWorkflowService> fixture,
            long baseId,
            StudyTaskStatus expected,
            java.util.function.LongConsumer stopTask)
            throws InterruptedException {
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
            stopTask.accept(late);
        } finally {
            release.countDown();
        }
        awaitStatus(tasks, late, expected);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (results.selectById(late) == null && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(results.selectById(late)).isNotNull();
        assertThat(results.selectById(late).getReport()).isNull();
        assertThat(results.selectById(late).getTrace()).contains("TASK_INACTIVE");
    }

    private void verifyRemoteCancellation(
            ConfigurableApplicationContext context, AtomicReference<StudyWorkflowService> fixture, long baseId)
            throws Exception {
        StudyTaskMapper tasks = context.getBean(StudyTaskMapper.class);
        StudyTaskResultMapper results = context.getBean(StudyTaskResultMapper.class);
        StudyTaskExecutor executor = context.getBean(StudyTaskExecutor.class);
        context.getBean(StudyTaskMaintenance.class).scan();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch stop = new CountDownLatch(1);
        fixture.set(new StudySynthesisTests()
                .executionFixture(
                        baseId,
                        StudyExplorationMode.FIXED,
                        () -> {
                            entered.countDown();
                            while (stop.getCount() != 0) {
                                // 模拟尚在进行的模型请求，不查数据库，以确认远端通知确实触达执行线程。
                                ModelCallCancellation.checkpoint();
                                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                            }
                        },
                        RetrievalStatus.SUCCESS));
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + redisServer.getHost() + ":" + redisServer.getMappedPort(6379));
        RedissonClient remote = Redisson.create(config);
        try {
            StudyTaskService sender = new StudyTaskService(
                    tasks,
                    results,
                    context.getBean(KnowledgeBaseService.class),
                    remote,
                    context.getBean(PlatformTransactionManager.class),
                    context.getBean(JsonMapper.class),
                    mock(StudyTaskExecutor.class),
                    mock(StudyDynamicExploration.class));
            long id = insert(tasks, baseId, "Remote cancellation");
            assertThat(executor.submit(id)).isTrue();
            await(entered);
            MockMvc api = studyApi(context, sender);
            String path = "/api/v1/study/tasks/" + id;
            api.perform(post(path + "/cancel").servletPath("/api").principal(owner(1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCEL_REQUESTED"));
            awaitStatus(tasks, id, StudyTaskStatus.CANCELLED);
            assertThat(results.selectById(id).getReport()).isNull();
            assertThat(results.selectById(id).getTrace()).isNotBlank();
            api.perform(get(path).servletPath("/api").principal(owner(1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCELLED"));
            api.perform(get(path + "/report").servletPath("/api").principal(owner(1)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(40405));
            api.perform(get(path + "/evidence/E1").servletPath("/api").principal(owner(1)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(40405));
            api.perform(get(path + "/trace").servletPath("/api").principal(owner(1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.nodes").isArray());
        } finally {
            stop.countDown();
            remote.shutdown();
        }
    }

    private void verifyTimeoutScan(
            ConfigurableApplicationContext context, StudyTaskMapper tasks, long baseId, long completed) {
        StudyTaskService service = context.getBean(StudyTaskService.class);
        assertThat(service.cancel(completed, 1).status()).isEqualTo(StudyTaskStatus.SUCCESS);
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        StudyTask web = new StudyTask();
        web.setOwnerUserId(1L);
        web.setSourceMode(StudySourceMode.WEB);
        web.setExplorationMode(StudyExplorationMode.DYNAMIC);
        web.setTopic("Pending timeout");
        web.setStatus(StudyTaskStatus.PENDING);
        tasks.insert(web);
        long pending = web.getId();
        long running = insert(tasks, baseId, "Running timeout");
        long cancelling = insert(tasks, baseId, "Cancel cleanup");
        assertThat(tasks.startPending(running)).isEqualTo(1);
        assertThat(tasks.startPending(cancelling)).isEqualTo(1);
        assertThat(service.cancel(cancelling, 1).status()).isEqualTo(StudyTaskStatus.CANCEL_REQUESTED);
        assertThat(service.cancel(cancelling, 1).status()).isEqualTo(StudyTaskStatus.CANCEL_REQUESTED);
        jdbc.update("UPDATE study_task SET created_at = now() - interval '11 minutes' WHERE id = ?", pending);
        jdbc.update("UPDATE study_task SET started_at = now() - interval '11 minutes' WHERE id = ?", running);
        jdbc.update(
                "UPDATE study_task SET cancel_requested_at = now() - interval '4 minutes' WHERE id = ?", cancelling);
        CompletableFuture<Integer> firstScan =
                CompletableFuture.supplyAsync(() -> tasks.expireTasks(600_000, 600_000, 180_000));
        int secondScan = tasks.expireTasks(600_000, 600_000, 180_000);
        assertThat(firstScan.join() + secondScan).isEqualTo(3);
        assertThat(tasks.expireTasks(600_000, 600_000, 180_000)).isZero();
        assertThat(tasks.selectById(pending).getErrorCode()).isEqualTo("TASK_TIMEOUT");
        assertThat(tasks.selectById(running).getErrorCode()).isEqualTo("TASK_TIMEOUT");
        assertThat(tasks.selectById(cancelling).getStatus()).isEqualTo(StudyTaskStatus.CANCELLED);
        assertThat(tasks.selectById(cancelling).getProgress())
                .contains("SKIPPED")
                .doesNotContain("elapsedMillis");
        assertThat(tasks.selectById(completed).getStatus()).isEqualTo(StudyTaskStatus.SUCCESS);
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
        while ((task.getStatus() == StudyTaskStatus.PENDING
                        || task.getStatus() == StudyTaskStatus.RUNNING
                        || task.getStatus() == StudyTaskStatus.CANCEL_REQUESTED)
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
