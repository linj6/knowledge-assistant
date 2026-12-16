package com.lnjecit.knowledge.assistant.training;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingKnowledgePointMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingMasteryMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingModuleMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingPlanMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingReportMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTurnMapper;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingReportRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javax.sql.DataSource;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class TrainingPersistenceTests {
    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
                    "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
            .asCompatibleSubstituteFor("postgres"));

    private DataSource source;
    private JdbcTemplate jdbc;

    @BeforeEach
    void connect() {
        source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(source);
    }

    @Test
    void migratesFreshDatabaseAndValidatesIndexes() {
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(21);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject(
                        """
                SELECT count(*) FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name LIKE 'training_%'
                """,
                        Long.class))
                .isEqualTo(8);
        assertThat(jdbc.queryForObject(
                        """
                SELECT indexdef FROM pg_indexes WHERE indexname = 'training_execution_active_task_uq'
                """,
                        String.class))
                .contains("UNIQUE", "PENDING", "RUNNING", "CANCEL_REQUESTED");
        assertThat(jdbc.queryForObject(
                        """
                SELECT indexdef FROM pg_indexes WHERE indexname = 'training_execution_active_owner_idx'
                """,
                        String.class))
                .doesNotContain("UNIQUE");
        assertThat(jdbc.queryForObject(
                        """
                SELECT indexdef FROM pg_indexes WHERE indexname = 'training_execution_recovery_idx'
                """,
                        String.class))
                .contains("(run_deadline_at, id)", "run_deadline_at IS NOT NULL");
    }

    @Test
    void upgradesV20AndPreservesDataAndChecksums() {
        Flyway.configure().dataSource(source).target("20").load().migrate();
        seedOwners();
        jdbc.update(
                "INSERT INTO user_memory(id, user_id, type, content, source_type, embedding_status) VALUES (8, 1, 'BACKGROUND', 'legacy', 'MANUAL', 'NOT_REQUIRED')");
        var before = jdbc.queryForList("SELECT version, checksum FROM flyway_schema_history ORDER BY installed_rank");
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(
                        jdbc.queryForList(
                                "SELECT version, checksum FROM flyway_schema_history WHERE version <> '21' ORDER BY installed_rank"))
                .isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM knowledge_base WHERE id = 3", Long.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT username FROM app_user WHERE id = 1", String.class))
                .isEqualTo("owner");
        assertThat(jdbc.queryForObject("SELECT content FROM user_memory WHERE id = 8", String.class))
                .isEqualTo("legacy");
    }

    @Test
    void mapsOwnedInputsAndPreservesOriginalRequestAtCheckpoint() throws Exception {
        seedTraining();
        UUID request = addExecution(41, 11, "PENDING");
        addExecution(42, 12, "PENDING");
        assertThatThrownBy(() -> addExecution(43, 11, "RUNNING")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(
                        () -> jdbc.update(
                                """
                UPDATE training_execution SET run_deadline_at = deadline_at + interval '1 second' WHERE id = 41
                """))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE training_execution SET run_deadline_at = deadline_at WHERE id = 41");
        try (SqlSession session = factory().openSession(true)) {
            TrainingTaskMapper taskMapper = session.getMapper(TrainingTaskMapper.class);
            TrainingModuleMapper moduleMapper = session.getMapper(TrainingModuleMapper.class);
            TrainingKnowledgePointMapper knowledgePointMapper = session.getMapper(TrainingKnowledgePointMapper.class);
            TrainingExecutionMapper executionMapper = session.getMapper(TrainingExecutionMapper.class);
            long snowflake = 9_007_199_254_740_993L;
            UUID createRequest = UUID.randomUUID();
            assertThat(taskMapper.insertTask(new TrainingTask(
                            snowflake,
                            1L,
                            "created",
                            "goal",
                            null,
                            "requirements",
                            "initial",
                            "GENERAL",
                            null,
                            null,
                            TrainingTaskStatus.PLANNING,
                            null,
                            null,
                            null,
                            null,
                            null,
                            createRequest,
                            "request",
                            null,
                            null,
                            null,
                            null,
                            null,
                            "{\"schemaVersion\":1}",
                            null,
                            null,
                            null)))
                    .isOne();
            var created = taskMapper.findTask(1, snowflake);
            assertThat(created.id()).isEqualTo(snowflake);
            assertThat(created.createRequestId()).isEqualTo(createRequest);
            assertThat(created.initialKnowledgeLevel()).isEqualTo("AUTO");
            assertThat(created.initialDifficulty()).isEqualTo("initial");
            var task = taskMapper.findTask(1, 11L);
            assertThat(taskMapper.findTask(2, 11L)).isNull();
            assertThat(task.createRequestId()).isNotNull();
            assertThat(task.initialDifficulty()).isEqualTo("candidate");
            assertThat(task.initialKnowledgeLevel()).isEqualTo("INTERMEDIATE");
            assertThat(task.supplementalRequirements()).isEqualTo("focus");
            assertThat(task.targetMasteryLevel()).isEqualTo("GOOD");
            assertThat(task.budget()).contains("schemaVersion");
            assertThat(task.createdAt()).isNotNull();
            assertThat(taskMapper.findTask(1, 12L).initialDifficulty()).isNull();
            assertThat(moduleMapper.findModule(1, 21L).targetDepth()).isEqualTo("depth");
            assertThat(moduleMapper.findModule(1, 21L).priority()).isEqualTo("priority");
            assertThat(knowledgePointMapper.findKnowledgePoint(1, 31L).recommendedDifficulty())
                    .isEqualTo("recommended");
            var initial = executionMapper.findRequest(1, 11, request);
            assertThat(initial.runDeadlineAt()).isEqualTo(initial.deadlineAt());
            assertThat(executionMapper.findRequest(2, 11, request)).isNull();
            assertThat(executionMapper.saveCheckpoint(1, 11, 41, 0, 2, "NEXT", "{\"schemaVersion\":1}"))
                    .isOne();
            var saved = executionMapper.findRequest(1, 11, request);
            assertThat(saved.input()).isEqualTo(initial.input());
            assertThat(saved.requestFingerprint()).isEqualTo(initial.requestFingerprint());
            assertThat(saved.expectedStateVersion()).isEqualTo(2);
        }
    }

    @Test
    void protectsDraftAndAnswerInIndependentTransactionsAndPreservesHistory() throws Exception {
        seedTraining();
        addExecution(41, 11, "SUCCESS");
        addExecution(42, 11, "SUCCESS");
        addTurn(51, 1);
        SqlSessionFactory factory = factory();
        Callable<Integer> edit = () -> {
            try (SqlSession session = factory.openSession()) {
                int result = session.getMapper(TrainingPlanMapper.class).editDraft(1, 11, 1, 0, "edited");
                session.commit();
                return result;
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(edit);
            var second = workers.submit(edit);
            assertThat(java.util.List.of(first.get(), second.get())).containsExactlyInAnyOrder(0, 1);
            var answerOne = workers.submit(() -> answer(factory, 41, "first"));
            var answerTwo = workers.submit(() -> answer(factory, 42, "second"));
            assertThat(java.util.List.of(answerOne.get(), answerTwo.get())).containsExactlyInAnyOrder(0, 1);
        }
        jdbc.update("UPDATE training_task SET last_interaction_sequence = 2 WHERE id = 11");
        try (SqlSession session = factory.openSession(true)) {
            TrainingTaskMapper taskMapper = session.getMapper(TrainingTaskMapper.class);
            TrainingPlanMapper planMapper = session.getMapper(TrainingPlanMapper.class);
            TrainingKnowledgePointMapper knowledgePointMapper = session.getMapper(TrainingKnowledgePointMapper.class);
            TrainingTurnMapper turnMapper = session.getMapper(TrainingTurnMapper.class);
            TrainingExecutionMapper executionMapper = session.getMapper(TrainingExecutionMapper.class);
            TrainingReportMapper reportMapper = session.getMapper(TrainingReportMapper.class);
            UUID key = knowledgePointMapper.findKnowledgePoint(1, 31L).pointKey();
            assertThat(turnMapper.countFormalAssessments(1, 11, key)).isOne();
            assertThat(turnMapper.countFormalAssessments(2, 11, key)).isZero();
            assertThat(turnMapper.findTurn(1, 51L).answerSnapshot()).contains("HINT");
            long correctionSequence = taskMapper.allocateInteraction(1, 11);
            assertThat(
                            turnMapper.saveAssessment(
                                    1,
                                    11,
                                    51,
                                    2,
                                    correctionSequence,
                                    """
                    {"schemaVersion":1,"revisions":[{"revisionId":"r1","valid":false,"result":"UNKNOWN"}]}
                    """))
                    .isOne();
            assertThat(turnMapper.countFormalAssessments(1, 11, key)).isOne();
            assertThat(turnMapper.findTurnCandidates(1, 11, 0, 2))
                    .singleElement()
                    .satisfies(turn -> {
                        assertThat(turn.lastInteractionSequence()).isGreaterThan(2);
                        assertThat(turn.questionInteractionSequence()).isEqualTo(1);
                        assertThat(turn.assessment()).contains("UNKNOWN", "interactionSequence");
                    });
            long eventSequence = taskMapper.allocateInteraction(1, 11);
            assertThat(executionMapper.saveExecutionEvents(
                            1,
                            11,
                            41,
                            0,
                            eventSequence,
                            """
                    {"schemaVersion":1,"events":[{"type":"EXPLANATION","turnId":"51"}],
                    "degradationAuthorization":{"pointKey":"stable","source":"GENERAL"},
                    "sourceDependencies":[{"knowledgeBaseId":"3","documentId":"9","indexVersionId":"4"}]}
                    """,
                            false))
                    .isOne();
            assertThat(executionMapper.findExecutionCandidates(1, 11, 3, 4))
                    .singleElement()
                    .satisfies(execution ->
                            assertThat(execution.result()).contains("sourceDependencies", "degradationAuthorization"));
            assertThatThrownBy(
                            () -> jdbc.update(
                                    """
                    UPDATE training_turn SET plan_version = 2 WHERE id = 51
                    """))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(
                            () -> jdbc.update(
                                    """
                    UPDATE training_execution SET owner_user_id = 2 WHERE id = 41
                    """))
                    .isInstanceOf(DataIntegrityViolationException.class);
            jdbc.update(
                    """
                    INSERT INTO training_plan(task_id,version,status,objective,confirmed_at)
                    VALUES (11,2,'CONFIRMED','new',now())
                    """);
            jdbc.update("UPDATE training_task SET active_plan_version=2 WHERE id=11");
            assertThat(turnMapper.findTurn(1, 51L).planVersion()).isEqualTo(1);
            jdbc.update(
                    """
                    INSERT INTO training_report(task_id,plan_version,source_outcome_version,completion_reason,
                      report_quality,statistics,content,generated_at)
                    VALUES (11,2,0,'NORMAL','FULL','{"schemaVersion":1}','{"schemaVersion":1}',now())
                    """);
            jdbc.update("UPDATE training_task SET outcome_version=1 WHERE id=11");
            assertThat(reportMapper.findReport(1, 11L).sourceOutcomeVersion())
                    .isNotEqualTo(taskMapper.findTask(1, 11L).outcomeVersion());
            UUID pointKey = turnMapper.findTurn(1, 51L).pointKey();
            jdbc.update(
                    """
                    INSERT INTO training_mastery(task_id, point_key, effective_basis, strengths, weaknesses)
                    VALUES (11, ?, '{"schemaVersion":1}', '{"schemaVersion":1}', '{"schemaVersion":1}')
                    """,
                    pointKey);
            jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES (12,1,'DRAFT','other')");
            addExecution(90, 12, "PENDING");
            assertThat(taskMapper.deleteTask(2, 11)).isZero();
            assertThat(taskMapper.deleteTask(1, 11)).isOne();
            assertThat(turnMapper.findTurn(1, 51L)).isNull();
            for (String table : List.of(
                    "training_plan",
                    "training_module",
                    "training_knowledge_point",
                    "training_turn",
                    "training_execution",
                    "training_mastery",
                    "training_report")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE task_id=11", Long.class))
                        .as(table)
                        .isZero();
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE id IN (1,2)", Long.class))
                    .isEqualTo(2L);
            assertThat(taskMapper.findTask(1, 12L)).isNotNull();
            assertThat(planMapper.findPlan(1, 12L, 1).objective()).isEqualTo("other");
            assertThat(executionMapper.findExecution(1, 90L).taskId()).isEqualTo(12L);

            assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_base", Long.class))
                    .isOne();
        }
    }

    @Test
    void separatesFormalAnswersFromEffectiveRevisionsAndMergesRepeatedExecutionEvents() throws Exception {
        seedTraining();
        for (long id = 41; id <= 44; id++) {
            addExecution(id, 11, "SUCCESS");
            addTurn(id + 10, (id - 40) * 2 - 1);
        }
        jdbc.update("UPDATE training_turn SET retry_of_turn_id = 51 WHERE id = 53");
        jdbc.update("UPDATE training_turn SET status = 'SKIPPED' WHERE id = 54");
        jdbc.update("UPDATE training_task SET last_interaction_sequence = 7 WHERE id = 11");
        jdbc.update(
                """
                INSERT INTO training_module(id,task_id,plan_version,module_key,title,sort_order)
                VALUES (22,11,1,?,'unrelated module',2)
                """,
                UUID.randomUUID());
        assertThatThrownBy(() -> jdbc.update("UPDATE training_turn SET module_id=22 WHERE id=51"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE training_turn SET task_id=12 WHERE id=51"))
                .isInstanceOf(DataIntegrityViolationException.class);

        try (SqlSession session = factory().openSession(true)) {
            TrainingTaskMapper taskMapper = session.getMapper(TrainingTaskMapper.class);
            TrainingKnowledgePointMapper knowledgePointMapper = session.getMapper(TrainingKnowledgePointMapper.class);
            TrainingTurnMapper turnMapper = session.getMapper(TrainingTurnMapper.class);
            TrainingExecutionMapper executionMapper = session.getMapper(TrainingExecutionMapper.class);
            TrainingMasteryMapper masteryMapper = session.getMapper(TrainingMasteryMapper.class);
            assertThat(turnMapper.acceptAnswer(
                            1, 11, 51, 41, "independent", "{\"schemaVersion\":1,\"mode\":\"INDEPENDENT\"}", 2))
                    .isOne();
            assertThat(turnMapper.acceptAnswer(
                            1, 11, 52, 42, "I do not know", "{\"schemaVersion\":1,\"mode\":\"UNKNOWN\"}", 4))
                    .isOne();
            assertThat(turnMapper.acceptAnswer(
                            1,
                            11,
                            53,
                            43,
                            "assisted retry",
                            "{\"schemaVersion\":1,\"mode\":\"HINT\",\"auxiliaryEventSequences\":[1]}",
                            6))
                    .isOne();
            UUID pointKey = knowledgePointMapper.findKnowledgePoint(1, 31L).pointKey();
            assertThat(turnMapper.countFormalAssessments(1, 11, pointKey)).isEqualTo(3);
            assertThat(turnMapper.findTurn(1, 53L).retryOfTurnId()).isEqualTo(51);
            assertThat(turnMapper.findTurn(1, 54L).answerExecutionId()).isNull();

            UUID revision = UUID.randomUUID();
            assertThat(turnMapper.saveAssessment(
                            1,
                            11,
                            52,
                            4,
                            taskMapper.allocateInteraction(1, 11),
                            """
                    {"schemaVersion":1,"effectiveRevisionId":"%s","revisions":[
                    {"revisionId":"%s","result":"UNKNOWN","valid":true,"evidenceQualification":"KNOWLEDGE_GAP"}]}
                    """
                                    .formatted(revision, revision)))
                    .isOne();
            String versionedObject = "{\"schemaVersion\":1}";
            String basis =
                    """
                    {"schemaVersion":1,"items":[{"turnId":"52","revisionId":"%s"}]}
                    """
                            .formatted(revision);
            assertThat(masteryMapper.insertMastery(new TrainingMastery(
                            11L,
                            UUID.randomUUID(),
                            null,
                            null,
                            1L,
                            null,
                            null,
                            null,
                            basis,
                            versionedObject,
                            versionedObject,
                            null,
                            null,
                            null,
                            null)))
                    .isZero();
            assertThat(masteryMapper.insertMastery(new TrainingMastery(
                            11L,
                            pointKey,
                            null,
                            null,
                            1L,
                            null,
                            52L,
                            revision,
                            basis,
                            versionedObject,
                            versionedObject,
                            null,
                            null,
                            null,
                            null)))
                    .isOne();
            var mastery = masteryMapper.findMastery(1, 11L, pointKey);
            assertThat(mastery.assessmentCount()).isOne();
            assertThat(mastery.latestAssessmentRevisionId()).isEqualTo(revision);
            assertJsonEquals(mastery.effectiveBasis(), basis);
            assertThat(turnMapper.countFormalAssessments(1, 11, pointKey)).isEqualTo(3);

            long first = taskMapper.allocateInteraction(1, 11);
            assertThat(executionMapper.saveExecutionEvents(
                            1,
                            11,
                            44,
                            0,
                            first,
                            """
                    {"schemaVersion":1,"events":[{"type":"HINT","turnId":"54"}]}
                    """,
                            false))
                    .isOne();
            long second = taskMapper.allocateInteraction(1, 11);
            assertThat(executionMapper.saveExecutionEvents(
                            1,
                            11,
                            44,
                            0,
                            second,
                            """
                    {"schemaVersion":1,"events":[{"type":"EXPLANATION","turnId":"54"}]}
                    """,
                            false))
                    .isOne();
            assertThat(executionMapper.saveCheckpoint(1, 11, 44, 0, 3, "DONE", "{\"schemaVersion\":1}"))
                    .isOne();
            assertThat(executionMapper.findExecutionCandidates(1, 11, first - 1, first))
                    .singleElement()
                    .satisfies(execution -> {
                        assertThat(execution.firstInteractionSequence()).isEqualTo(first);
                        assertThat(execution.lastInteractionSequence()).isEqualTo(second);
                        assertThat(execution.result()).contains("HINT", "EXPLANATION");
                    });
        }
    }

    @Test
    void serializesActiveExecutionAndRollsBackRejectedInteractionAllocation() throws Exception {
        seedTraining();
        Callable<Boolean> first = () -> tryActiveExecution(41);
        Callable<Boolean> second = () -> tryActiveExecution(42);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(first);
            var two = workers.submit(second);
            assertThat(java.util.List.of(one.get(), two.get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                .isOne();

        SqlSessionFactory factory = factory();
        try (SqlSession session = factory.openSession()) {
            TrainingTurnRepository turnRepository = new TrainingTurnRepository(
                    session.getMapper(TrainingTurnMapper.class), session.getMapper(TrainingTaskMapper.class));
            assertThatThrownBy(() -> turnRepository.acceptAnswer(
                            1,
                            11,
                            99,
                            41,
                            "not accepted",
                            """
                    {"schemaVersion":1}
                    """))
                    .isInstanceOf(IllegalStateException.class);
            session.rollback();
        }
        assertThat(jdbc.queryForObject("SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class))
                .isZero();
    }

    @Test
    void preservesAssessmentHistoryAndMixedEventOrderThroughSpringTransactions() throws Exception {
        seedTraining();
        addExecution(41, 11, "SUCCESS");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTurnRepository turnRepository = context.getBean(TrainingTurnRepository.class);
            TrainingExecutionRepository executionRepository = context.getBean(TrainingExecutionRepository.class);
            assertThat(AopUtils.isAopProxy(turnRepository)).isTrue();
            assertThat(AopUtils.isAopProxy(executionRepository)).isTrue();
            // 顺序为提问、提示、回答、首次评估、讲解，再追加历史纠正。
            addTurn(51, 1);
            jdbc.update(
                    """
                    UPDATE training_task SET last_interaction_sequence=1,
                        context_summary='{"schemaVersion":1,"summaryVersion":2,"summaryThroughInteractionSequence":2,
                          "dependencies":[{"documentId":"9"}]}' WHERE id=11
                    """);
            executionRepository.saveExecutionEvent(
                    1,
                    11,
                    41,
                    0,
                    """
                    {"schemaVersion":1,"events":[{"type":"HINT","interactionSequence":999}]}
                    """,
                    false);
            turnRepository.acceptAnswer(
                    1,
                    11,
                    51,
                    41,
                    "original",
                    """
                    {"schemaVersion":1,"mode":"HINT","auxiliaryEventSequences":[2]}
                    """);
            String first =
                    """
                    {"revisionId":"r1","valid":true,"result":"UNKNOWN","evaluatedAt":"2026-12-16T00:00:00Z",
                     "evidenceQualification":"KNOWLEDGE_GAP","evidence":[{"chunkId":"c1"}],"body":"original"}
                    """;
            turnRepository.saveAssessment(
                    1,
                    11,
                    51,
                    3,
                    """
                    {"schemaVersion":1,"effectiveRevisionId":"r1","revisions":[%s]}
                    """
                            .formatted(first));
            assertThat(turnRepository.findTurn(1, 51L).orElseThrow().lastInteractionSequence())
                    .isEqualTo(4L);
            executionRepository.saveExecutionEvent(
                    1,
                    11,
                    41,
                    0,
                    """
                    {"schemaVersion":1,"events":[{"type":"EXPLANATION"}]}
                    """,
                    false);
            String oldRevision = jdbc.queryForObject(
                    "SELECT (assessment->'revisions'->0)::text FROM training_turn WHERE id=51", String.class);
            String invalidated = oldRevision.replace("\"valid\": true", "\"valid\": false");
            String replacement =
                    """
                    {"revisionId":"r2","valid":true,"result":"CORRECT",
                     "replacesRevisionId":"r1","correctionReason":"source correction"}
                    """;
            Map<String, Object> before = turnHistory();
            for (String changed : List.of(
                    invalidated.replace("UNKNOWN", "CORRECT"),
                    invalidated.replace("\"interactionSequence\": 4", "\"interactionSequence\": 100"),
                    invalidated.replace("2026-12-16", "2026-12-17"),
                    invalidated.replace("c1", "c2"),
                    invalidated.replace("KNOWLEDGE_GAP", "INDEPENDENT"),
                    invalidated.replace("original", "rewritten"))) {
                rejectAssessment(turnRepository, 4, assessment(changed + "," + replacement), before, 5);
            }
            rejectAssessment(turnRepository, 4, assessment(replacement), before, 5);
            rejectAssessment(turnRepository, 4, assessment(replacement + "," + invalidated), before, 5);
            rejectAssessment(
                    turnRepository,
                    4,
                    assessment(invalidated + "," + replacement.replace("\"r2\"", "\"r1\"")),
                    before,
                    5);
            rejectAssessment(
                    turnRepository,
                    4,
                    assessment(invalidated + "," + replacement.replace("source correction", "")),
                    before,
                    5);
            rejectAssessment(
                    turnRepository,
                    4,
                    assessment(invalidated + "," + replacement)
                            .replace("\"effectiveRevisionId\":\"r2\"", "\"effectiveRevisionId\":\"r1\""),
                    before,
                    5);

            turnRepository.saveAssessment(1, 11, 51, 4, assessment(invalidated + "," + replacement));
            Map<String, Object> committed = turnHistory();
            rejectAssessment(turnRepository, 4, assessment(invalidated + "," + replacement), committed, 6);
            assertThat(jdbc.queryForObject(
                            "SELECT (assessment->'revisions'->0)::text FROM training_turn WHERE id=51", String.class))
                    .isEqualTo(invalidated);
            assertThat(jdbc.queryForObject(
                            """
                    SELECT assessment->'revisions'->1->>'replacesRevisionId' FROM training_turn WHERE id=51
                    """,
                            String.class))
                    .isEqualTo("r1");
            assertThat(jdbc.queryForObject(
                            """
                    SELECT assessment->>'effectiveRevisionId' FROM training_turn WHERE id=51
                    """,
                            String.class))
                    .isEqualTo("r2");

            var turns = turnRepository.findTurnCandidates(1, 11, 0, 5);
            var executions = executionRepository.findExecutionCandidates(1, 11, 0, 5);
            assertThat(turns).singleElement().satisfies(turn -> {
                assertThat(turn.lastInteractionSequence()).isEqualTo(6L);
                assertThat(turn.userAnswer()).isEqualTo("original");
                assertJsonEquals(
                        turn.answerSnapshot(),
                        """
                        {"schemaVersion":1,"mode":"HINT","auxiliaryEventSequences":[2]}
                        """);
            });
            assertThat(executions).singleElement().satisfies(execution -> {
                assertThat(execution.firstInteractionSequence()).isEqualTo(2L);
                assertThat(execution.lastInteractionSequence()).isEqualTo(5L);
            });
            assertThat(jdbc.queryForList(
                            """
                    SELECT kind || ':' || seq FROM (
                        SELECT 'QUESTION' AS kind, question_interaction_sequence AS seq FROM training_turn WHERE id=?
                        UNION ALL SELECT 'ANSWER', answer_interaction_sequence FROM training_turn WHERE id=?
                        UNION ALL SELECT revision->>'revisionId', (revision->>'interactionSequence')::bigint
                            FROM training_turn, jsonb_array_elements(assessment->'revisions') AS revision WHERE id=?
                        UNION ALL SELECT event->>'type', (event->>'interactionSequence')::bigint
                            FROM training_execution, jsonb_array_elements(result->'events') AS event WHERE id=?
                    ) history WHERE seq > 0 AND seq <= 5 ORDER BY seq
                    """,
                            String.class,
                            turns.getFirst().id(),
                            turns.getFirst().id(),
                            turns.getFirst().id(),
                            executions.getFirst().id()))
                    .containsExactly("QUESTION:1", "HINT:2", "ANSWER:3", "r1:4", "EXPLANATION:5");
            assertThat(jdbc.queryForObject(
                            """
                    SELECT (context_summary->>'summaryThroughInteractionSequence')::bigint
                    FROM training_task WHERE id=11
                    """,
                            Long.class))
                    .isEqualTo(2L);
        }
    }

    @Test
    void rejectsInvalidExecutionEventsAndRollsBackThroughSpringTransactions() throws Exception {
        seedTraining();
        addExecution(41, 11, "SUCCESS");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecutionRepository executionRepository = context.getBean(TrainingExecutionRepository.class);
            assertThat(AopUtils.isAopProxy(executionRepository)).isTrue();
            executionRepository.saveExecutionEvent(
                    1,
                    11,
                    41,
                    0,
                    """
                    {"schemaVersion":1,"events":[{"type":"HINT","interactionSequence":999}]}
                    """,
                    true);
            assertThat(jdbc.queryForObject(
                            """
                    SELECT (result->'events'->0->>'interactionSequence')::bigint
                    FROM training_execution WHERE id=41
                    """,
                            Long.class))
                    .isEqualTo(1L);
            Map<String, Object> before = executionHistory();
            for (String invalid : List.of(
                    "[null]",
                    "[\"text\"]",
                    "[2]",
                    "[true]",
                    "[[]]",
                    "[]",
                    "[{},{}]",
                    "null",
                    "{}",
                    "true",
                    "2",
                    "\"text\"")) {
                rejectEvent(executionRepository, "{\"schemaVersion\":1,\"events\":" + invalid + "}", before);
            }
            rejectEvent(executionRepository, "{\"schemaVersion\":1}", before);
            rejectEvent(executionRepository, "null", before);
            rejectEvent(executionRepository, null, before);
        }
    }

    @Test
    void roundTripsVersionedSourceBudgetAndCheckpointFacts() throws Exception {
        seedTraining();
        addExecution(41, 11, "SUCCESS");
        String dependencies =
                """
                [{"knowledgeBaseId":"3","documentId":"9","indexVersionId":"4","chunkId":"c1"}]
                """;
        String input =
                """
                {"schemaVersion":1,"action":"ANSWER","originalVersion":7,"originalTurnId":"51","originalPlanVersion":1}
                """;
        String budget =
                """
                {"schemaVersion":1,"reservations":[{"id":"reservation-1","calls":1}],"consumedCalls":2}
                """;
        String usage =
                """
                {"schemaVersion":1,"items":[{"reservationId":"reservation-1","tokens":80},{"reservationId":"reservation-2","tokens":null}]}
                """;
        String result =
                """
                {"schemaVersion":1,"degradationAuthorization":{"pointKey":"stable","source":"GENERAL","revoked":true},
                 "sourceDependencies":%s,"events":[{"type":"HINT","interactionSequence":1}]}
                """
                        .formatted(dependencies);
        String summary =
                """
                {"schemaVersion":1,"summaryVersion":2,"summaryThroughInteractionSequence":1,"dependencies":%s}
                """
                        .formatted(dependencies);
        String report = """
                {"schemaVersion":1,"sourceDependencies":%s}
                """
                .formatted(dependencies);
        jdbc.update(
                """
                UPDATE training_execution SET input=CAST(? AS jsonb), budget=CAST(? AS jsonb),
                    model_usage=CAST(? AS jsonb), result=CAST(? AS jsonb), actual_source_mode='GENERAL',
                    first_interaction_sequence=1,last_interaction_sequence=1 WHERE id=41
                """,
                input,
                budget,
                usage,
                result);
        jdbc.update(
                """
                UPDATE training_task SET budget=CAST(? AS jsonb), context_summary=CAST(? AS jsonb),
                    last_interaction_sequence=1 WHERE id=11
                """,
                budget,
                summary);
        jdbc.update(
                """
                INSERT INTO training_report(task_id,plan_version,source_outcome_version,completion_reason,
                    report_quality,statistics,content,generated_at)
                VALUES (11,1,3,'NORMAL','FULL','{"schemaVersion":1}',CAST(? AS jsonb),now())
                """,
                report);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository taskRepository = context.getBean(TrainingTaskRepository.class);
            TrainingExecutionRepository executionRepository = context.getBean(TrainingExecutionRepository.class);
            TrainingReportRepository reportRepository = context.getBean(TrainingReportRepository.class);
            var before = executionRepository.findExecution(1, 41L).orElseThrow();
            assertJsonEquals(before.result(), result);
            assertThat(
                            executionRepository.saveCheckpoint(
                                    1,
                                    11,
                                    41,
                                    0,
                                    8,
                                    "NEXT",
                                    """
                    {"schemaVersion":1,"checkpoint":{"committedStep":"ASSESS","pendingContinuation":"NEXT"}}
                    """))
                    .isOne();
            var after = executionRepository.findExecution(1, 41L).orElseThrow();
            assertThat(after.currentStep()).isEqualTo("NEXT");
            assertThat(after.expectedStateVersion()).isEqualTo(8L);
            assertThat(after.requestFingerprint()).isEqualTo(before.requestFingerprint());
            assertThat(after.actualSourceMode()).isEqualTo("GENERAL");
            assertJsonEquals(after.input(), input);
            assertJsonEquals(after.budget(), budget);
            assertJsonEquals(after.modelUsage(), usage);
            assertThat(jdbc.queryForObject(
                            """
                    SELECT CAST(? AS jsonb) = CAST(? AS jsonb) ||
                      '{"checkpoint":{"committedStep":"ASSESS","pendingContinuation":"NEXT"}}'::jsonb
                    """,
                            Boolean.class,
                            after.result(),
                            result))
                    .isTrue();
            var task = taskRepository.findTask(1, 11L).orElseThrow();
            assertJsonEquals(task.budget(), budget);
            assertJsonEquals(task.contextSummary(), summary);
            var savedReport = reportRepository.findReport(1, 11L).orElseThrow();
            assertThat(savedReport.sourceOutcomeVersion()).isEqualTo(3L);
            assertJsonEquals(savedReport.content(), report);
        }
    }

    private void assertJsonEquals(String actual, String expected) {
        assertThat(jdbc.queryForObject("SELECT CAST(? AS jsonb) = CAST(? AS jsonb)", Boolean.class, actual, expected))
                .isTrue();
    }

    private String assessment(String revisions) {
        return """
                {"schemaVersion":1,"effectiveRevisionId":"r2","revisions":[%s]}
                """
                .formatted(revisions);
    }

    private Map<String, Object> turnHistory() {
        return jdbc.queryForMap(
                """
                SELECT assessment::text, last_interaction_sequence, user_answer FROM training_turn WHERE id=51
                """);
    }

    private void rejectAssessment(
            TrainingTurnRepository turnRepository,
            long previous,
            String assessment,
            Map<String, Object> before,
            long taskSequence) {
        assertThatThrownBy(() -> turnRepository.saveAssessment(1, 11, 51, previous, assessment))
                .isInstanceOf(IllegalStateException.class);
        assertThat(turnHistory()).isEqualTo(before);
        assertTaskSequence(taskSequence);
    }

    private Map<String, Object> executionHistory() {
        return jdbc.queryForMap(
                """
                SELECT result::text, first_interaction_sequence, last_interaction_sequence
                FROM training_execution WHERE id=41
                """);
    }

    private void rejectEvent(
            TrainingExecutionRepository executionRepository, String result, Map<String, Object> before) {
        assertThatThrownBy(() -> executionRepository.saveExecutionEvent(1, 11, 41, 0, result, false))
                .isInstanceOf(IllegalStateException.class);
        assertThat(executionHistory()).isEqualTo(before);
        assertTaskSequence(1);
    }

    private void assertTaskSequence(long expected) {
        assertThat(jdbc.queryForObject("SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class))
                .isEqualTo(expected);
    }

    private AnnotationConfigApplicationContext repositoryContext() throws Exception {
        SqlSessionFactory factory = factory(new SpringManagedTransactionFactory());
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(TransactionConfiguration.class);
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
        SqlSessionTemplate template = new SqlSessionTemplate(factory);
        for (Class<?> mapperType :
                factory.getConfiguration().getMapperRegistry().getMappers()) {
            registerMapper(context, template, mapperType);
        }
        context.register(
                KnowledgeBaseRepository.class,
                TrainingTaskRepository.class,
                TrainingPlanRepository.class,
                TrainingTurnRepository.class,
                TrainingExecutionRepository.class,
                TrainingMasteryRepository.class,
                TrainingReportRepository.class);
        context.refresh();
        return context;
    }

    private <T> void registerMapper(
            AnnotationConfigApplicationContext context, SqlSessionTemplate template, Class<T> type) {
        context.registerBean(type, () -> template.getMapper(type));
    }

    @EnableTransactionManagement
    static class TransactionConfiguration {}

    private boolean tryActiveExecution(long id) {
        try {
            addExecution(id, 11, "PENDING");
            return true;
        } catch (DataIntegrityViolationException conflict) {
            assertThat(conflict.getMostSpecificCause().getMessage()).contains("training_execution_active_task_uq");
            return false;
        }
    }

    private int answer(SqlSessionFactory factory, long execution, String answer) {
        try (SqlSession session = factory.openSession()) {
            int result = session.getMapper(TrainingTurnMapper.class)
                    .acceptAnswer(1, 11, 51, execution, answer, "{\"schemaVersion\":1,\"mode\":\"HINT\"}", 2);
            session.commit();
            return result;
        }
    }

    private void seedOwners() {
        jdbc.update(
                "INSERT INTO app_user(id, username, password_hash, status) VALUES (1,'owner','fixture','ACTIVE'),(2,'other','fixture','ACTIVE')");
        jdbc.update("INSERT INTO knowledge_base(id,name,owner_user_id) VALUES (3,'local',1)");
    }

    private void seedTraining() {
        Flyway.configure().dataSource(source).load().migrate();
        seedOwners();
        jdbc.update(
                """
                INSERT INTO training_task(id,owner_user_id,topic,source_mode,status,create_request_id,
                    create_request_fingerprint,initial_knowledge_level,initial_difficulty,supplemental_requirements,
                    knowledge_base_id,knowledge_base_name,budget)
                VALUES (11,1,'topic','LOCAL','TRAINING',?,'a','INTERMEDIATE','candidate','focus',3,'local',
                    '{"schemaVersion":1}'),
                    (12,1,'other topic','GENERAL','PLANNING',?,'b','AUTO',NULL,NULL,NULL,NULL,'{"schemaVersion":1}')
                """,
                UUID.randomUUID(),
                UUID.randomUUID());
        jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES (11,1,'DRAFT','goal')");
        jdbc.update(
                """
                INSERT INTO training_module(id,task_id,plan_version,module_key,title,priority,target_depth,sort_order)
                VALUES (21,11,1,?,'module','priority','depth',1)
                """,
                UUID.randomUUID());
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                    recommended_difficulty,sort_order) VALUES (31,11,1,21,?,'point','goal','recommended',1)
                """,
                UUID.randomUUID());
    }

    private UUID addExecution(long id, long task, String status) {
        UUID request = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_execution(id,task_id,owner_user_id,request_id,request_fingerprint,
                    action,status,expected_state_version,current_step,input,budget,deadline_at)
                VALUES (?,?,1,?,'fingerprint','ANSWER',?,0,'ASSESS','{"schemaVersion":1,"originalVersion":0}',
                    '{"schemaVersion":1}',now() + interval '1 minute')
                """,
                id,
                task,
                request,
                status);
        return request;
    }

    private void addTurn(long id, long sequence) {
        jdbc.update(
                """
                INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,
                    actual_source_mode,question,question_interaction_sequence,last_interaction_sequence)
                SELECT ?,11,?,1,21,31,point_key,'WAITING_ANSWER','LOCAL','{"schemaVersion":1}',?,?
                FROM training_knowledge_point WHERE id = 31
                """,
                id,
                sequence,
                sequence,
                sequence);
    }

    private SqlSessionFactory factory() throws Exception {
        return factory(new JdbcTransactionFactory());
    }

    private SqlSessionFactory factory(org.apache.ibatis.transaction.TransactionFactory transactions) throws Exception {
        Configuration configuration = new Configuration(new Environment("training", transactions, source));
        for (String resource : List.of(
                "mapper/training/TrainingTaskMapper.xml",
                "mapper/training/TrainingPlanMapper.xml",
                "mapper/training/TrainingModuleMapper.xml",
                "mapper/training/TrainingKnowledgePointMapper.xml",
                "mapper/training/TrainingTurnMapper.xml",
                "mapper/training/TrainingExecutionMapper.xml",
                "mapper/training/TrainingMasteryMapper.xml",
                "mapper/training/TrainingReportMapper.xml",
                "mapper/knowledge/KnowledgeBaseMapper.xml")) {
            try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
                new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
        return new SqlSessionFactoryBuilder().build(configuration);
    }
}
