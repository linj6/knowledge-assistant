package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;

import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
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
    void persistsTaskLifecycleAndRetainsHistoryAfterKnowledgeBaseDeletion() {
        SpringApplication application = new SpringApplication(KnowledgeAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false")) {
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
        }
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
