package com.lnjecit.knowledge.assistant.training;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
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
import com.lnjecit.knowledge.assistant.training.service.*;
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
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class TrainingPersistenceTests {
    private static final java.util.function.Predicate<TrainingExecution> TEST_NODE_SUPPORT = row -> true;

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
    void localReplaySurvivesLostCreationAccessAndExpiryBeatsDuplicateClaim() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            UUID key = UUID.randomUUID();
            TrainingAdmission.Create request =
                    new TrainingAdmission.Create("local snapshot", null, "AUTO", null, null, "LOCAL", 3L, "GOOD");
            TrainingAdmission.Accepted accepted = admission.create(1, key, request);
            jdbc.update("UPDATE knowledge_base SET deleted_at = clock_timestamp() WHERE id = 3");
            assertThat(admission.create(1, key, request).task().id())
                    .isEqualTo(accepted.task().id());
            assertThatThrownBy(() -> admission.create(1, UUID.randomUUID(), request))
                    .hasMessage("NOT_FOUND");
            long id = accepted.execution().id();
            jdbc.update(
                    "UPDATE training_execution SET created_at=clock_timestamp() - interval '121 seconds' WHERE id=?",
                    id);
            java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
            var claim = pool.submit(() -> {
                start.await();
                return queue.claim(id, TEST_NODE_SUPPORT);
            });
            var expire = pool.submit(() -> {
                start.await();
                queue.expire(id);
                return null;
            });
            assertThat(claim.get(15, java.util.concurrent.TimeUnit.SECONDS)).isEmpty();
            expire.get(15, java.util.concurrent.TimeUnit.SECONDS);
            var replay = admission.create(1, key, request).execution();
            assertThat(replay.status()).isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(replay.errorCode()).isEqualTo("QUEUE_TIMEOUT");
            assertThat(replay.runVersion()).isZero();
            assertThat(replay.recoveryCount()).isZero();
        }
    }

    @Test
    void rejectedDispatchRemainsPendingAndScanReoffersIt() throws Exception {
        seedTraining();
        jdbc.update(
                """
                INSERT INTO app_user(id, username, password_hash, status)
                SELECT id, 'dispatch-' || id, 'fixture', 'ACTIVE' FROM generate_series(101,111) id
                """);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch delivered = new java.util.concurrent.CountDownLatch(11);
        java.util.concurrent.CountDownLatch drained = new java.util.concurrent.CountDownLatch(10);
        var observed = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
        try (AnnotationConfigApplicationContext context = repositoryContext(execution -> {
            observed.add(execution.id());
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                delivered.countDown();
                if (execution.ownerUserId() < 111) {
                    drained.countDown();
                }
            }
        })) {
            try {
                TrainingAdmission admission = context.getBean(TrainingAdmission.class);
                TrainingAdmission.Create request =
                        new TrainingAdmission.Create("dispatch", null, "AUTO", null, null, "GENERAL", null, "GOOD");
                long rejected = 0;
                for (int owner = 101; owner <= 111; owner++) {
                    rejected = admission
                            .create(owner, UUID.randomUUID(), request)
                            .execution()
                            .id();
                }
                assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                assertThat(observed).hasSize(2);
                addExecution(41, 12, "RUNNING");
                jdbc.update(
                        """
                        UPDATE training_execution SET action = 'GENERATE_PLAN', run_version = 1,
                            started_at = clock_timestamp() - interval '301 seconds',
                            run_deadline_at = clock_timestamp() - interval '1 second'
                        WHERE id = 41
                        """);
                context.getBean(TrainingMaintenanceScan.class).scan();
                TrainingExecution deferred = context.getBean(TrainingExecutionRepository.class)
                        .findExecution(1, 41L)
                        .orElseThrow();
                assertThat(deferred.runVersion()).isOne();
                assertThat(deferred.recoveryCount()).isZero();
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM training_execution WHERE status = 'PENDING' AND run_version = 0 AND recovery_count = 0",
                                Long.class))
                        .isEqualTo(9);
                assertThat(jdbc.queryForObject(
                                "SELECT status FROM training_execution WHERE id = ?", String.class, rejected))
                        .isEqualTo("PENDING");
                release.countDown();
                assertThat(drained.await(15, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                context.getBean(TrainingPendingScan.class).scan();
                assertThat(delivered.await(15, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                assertThat(observed).hasSize(11).doesNotHaveDuplicates();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void concurrentAdmissionReplaysAndPendingClaimIsExclusive() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            UUID key = UUID.randomUUID();
            TrainingAdmission.Create request =
                    new TrainingAdmission.Create("  Java ", null, "AUTO", null, null, "GENERAL", null, "GOOD");
            java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
            Callable<TrainingAdmission.Accepted> create = () -> {
                start.await();
                return admission.create(1, key, request);
            };
            var first = pool.submit(create);
            var second = pool.submit(create);
            TrainingAdmission.Accepted accepted = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(second.get(15, java.util.concurrent.TimeUnit.SECONDS)
                            .task()
                            .id())
                    .isEqualTo(accepted.task().id());
            long id = accepted.execution().id();
            assertThat(accepted.execution().runDeadlineAt()).isNull();
            assertThat(accepted.execution().runVersion()).isZero();
            assertThatThrownBy(() -> admission.create(
                            1,
                            key,
                            new TrainingAdmission.Create("Java", null, "AUTO", null, null, "GENERAL", null, "GOOD")))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("REQUEST_CONFLICT");
            assertThatThrownBy(() -> admission.create(1, UUID.randomUUID(), request))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("OWNER_BUSY");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_task WHERE topic = '  Java '", Long.class))
                    .isEqualTo(1);
            long other = admission.create(2, key, request).execution().id();
            jdbc.update(
                    "UPDATE training_execution SET created_at = clock_timestamp() - interval '121 seconds' WHERE id = ?",
                    other);
            context.getBean(TrainingPendingScan.class).scan();
            assertThat(jdbc.queryForObject(
                            "SELECT error_code FROM training_execution WHERE id = ?", String.class, other))
                    .isEqualTo("QUEUE_TIMEOUT");
            Callable<Boolean> claim = () -> {
                start.await();
                return queue.claim(id, TEST_NODE_SUPPORT).isPresent();
            };
            var claimFirst = pool.submit(claim);
            var claimSecond = pool.submit(claim);
            assertThat(List.of(
                            claimFirst.get(15, java.util.concurrent.TimeUnit.SECONDS),
                            claimSecond.get(15, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(jdbc.queryForObject("SELECT run_version FROM training_execution WHERE id = ?", Long.class, id))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            """
                    SELECT run_deadline_at = LEAST(deadline_at, started_at + interval '300 seconds')
                        OR abs(extract(epoch FROM run_deadline_at - started_at) - 300) < 0.1
                    FROM training_execution WHERE id = ?
                    """,
                            Boolean.class,
                            id))
                    .isTrue();
        }
    }

    @Test
    void competingAdmissionsClassifyRequestTaskAndOwnerConflicts() throws Exception {
        seedTraining();
        jdbc.update(
                """
                UPDATE training_task SET active_plan_version=1, current_module_id=21, current_point_id=31 WHERE id=11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            UUID key = UUID.randomUUID();
            TrainingAdmission.Create first =
                    new TrainingAdmission.Create("first", null, "AUTO", null, null, "GENERAL", null, "GOOD");
            TrainingAdmission.Create second =
                    new TrainingAdmission.Create("second", null, "AUTO", null, null, "GENERAL", null, "GOOD");
            assertThat(raceAdmissions(() -> admission.create(2, key, first), () -> admission.create(2, key, second)))
                    .containsExactlyInAnyOrder("ACCEPTED", "REQUEST_CONFLICT");

            TrainingAdmission.Command request = new TrainingAdmission.Command(
                    TrainingAdmission.Action.FREE_TEXT, 11, null, 0, "  follow up  ", null, false, null, null);
            assertThat(raceAdmissions(
                            () -> admission.accept(1, UUID.randomUUID(), request),
                            () -> admission.accept(1, UUID.randomUUID(), request)))
                    .containsExactlyInAnyOrder("ACCEPTED", "TASK_BUSY");
            assertThat(jdbc.queryForObject(
                            "SELECT input #>> '{request,text}' FROM training_execution WHERE task_id=11", String.class))
                    .isEqualTo(request.text());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isZero();
            jdbc.update("UPDATE training_execution SET status='FAILED' WHERE task_id=11");
            assertThat(raceAdmissions(
                            () -> admission.accept(1, UUID.randomUUID(), request),
                            () -> admission.create(1, UUID.randomUUID(), first)))
                    .containsExactlyInAnyOrder("ACCEPTED", "OWNER_BUSY");
        }
    }

    private List<String> raceAdmissions(Callable<?> first, Callable<?> second) throws Exception {
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstResult = pool.submit(() -> admissionOutcome(start, first));
            var secondResult = pool.submit(() -> admissionOutcome(start, second));
            return List.of(
                    firstResult.get(15, java.util.concurrent.TimeUnit.SECONDS),
                    secondResult.get(15, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    private String admissionOutcome(java.util.concurrent.CyclicBarrier start, Callable<?> request) throws Exception {
        start.await(10, java.util.concurrent.TimeUnit.SECONDS);
        try {
            request.call();
            return "ACCEPTED";
        } catch (TrainingAdmission.Rejected rejection) {
            return rejection.reason().name();
        }
    }

    @Test
    void failedAnswerRollsBackPendingAndDoesNotDispatch() throws Exception {
        seedTraining();
        addTurn(51, 1);
        jdbc.update(
                """
                UPDATE training_task SET active_plan_version=1, current_module_id=21, current_point_id=31,
                    current_turn_id=51, last_interaction_sequence=1 WHERE id=11
                """);
        jdbc.execute(
                """
                ALTER TABLE training_turn ADD CONSTRAINT test_reject_answer
                CHECK (user_answer IS DISTINCT FROM 'rollback')
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingDispatch dispatch = org.mockito.Mockito.mock(TrainingDispatch.class, invocation -> {
                long id = invocation.getArgument(0);
                try (var connection = source.getConnection();
                        var statement =
                                connection.prepareStatement("SELECT status FROM training_execution WHERE id=?")) {
                    statement.setLong(1, id);
                    try (var rows = statement.executeQuery()) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getString(1)).isEqualTo("PENDING");
                    }
                }
                return null;
            });
            TrainingAdmission admission = new TrainingAdmission(
                    context.getBean(TrainingTaskRepository.class),
                    context.getBean(TrainingExecutionRepository.class),
                    context.getBean(TrainingTurnRepository.class),
                    context.getBean(KnowledgeBaseRepository.class),
                    context.getBean(TrainingLocalAccess.class),
                    dispatch,
                    context.getBean(TrainingAssessmentAllowance.class),
                    context.getBean(DataSourceTransactionManager.class));
            UUID key = UUID.randomUUID();
            TrainingAdmission.Command request = new TrainingAdmission.Command(
                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "rollback", null, false, null, null);
            assertThatThrownBy(() -> admission.accept(1, key, request))
                    .isInstanceOf(DataIntegrityViolationException.class);
            org.mockito.Mockito.verifyNoInteractions(dispatch);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("WAITING_ANSWER");
            jdbc.execute("ALTER TABLE training_turn DROP CONSTRAINT test_reject_answer");
            long id = admission.accept(1, key, request).execution().id();
            assertThat(org.mockito.Mockito.mockingDetails(dispatch).getInvocations())
                    .singleElement()
                    .satisfies(call -> assertThat(call.getArguments()).containsExactly(id));
        }
    }

    @Test
    void answerReplayPreservesOriginalVersionAndInteraction() throws Exception {
        seedTraining();
        addTurn(51, 1);
        jdbc.update(
                """
                UPDATE training_task SET active_plan_version=1, current_module_id=21, current_point_id=31,
                    current_turn_id=51, last_interaction_sequence=1 WHERE id=11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            UUID key = UUID.randomUUID();
            TrainingAdmission.Command request = new TrainingAdmission.Command(
                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "  my answer ", null, false, null, null);
            java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
            Callable<TrainingAdmission.Accepted> answer = () -> {
                start.await();
                return admission.accept(1, key, request);
            };
            var first = pool.submit(answer);
            var second = pool.submit(answer);
            TrainingAdmission.Accepted accepted = first.get(15, java.util.concurrent.TimeUnit.SECONDS);
            long id = accepted.execution().id();
            assertThat(second.get(15, java.util.concurrent.TimeUnit.SECONDS)
                            .execution()
                            .id())
                    .isEqualTo(id);
            assertThat(accepted.execution().input()).contains("expectedStateVersion", "  my answer ");
            assertThat(accepted.execution().expectedStateVersion()).isEqualTo(1);
            assertThatThrownBy(() -> admission.accept(
                            1,
                            key,
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER,
                                    11,
                                    51L,
                                    1,
                                    request.text(),
                                    null,
                                    false,
                                    null,
                                    null)))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("REQUEST_CONFLICT");
            assertThatThrownBy(() -> admission.accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    51L,
                                    1,
                                    "follow up",
                                    null,
                                    false,
                                    null,
                                    null)))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("TASK_BUSY");
            jdbc.update("UPDATE training_execution SET deadline_at=clock_timestamp() WHERE id=?", id);
            assertThat(queue.claim(id, TEST_NODE_SUPPORT)).isEmpty();
            assertThat(admission.accept(1, key, request).execution().errorCode())
                    .isEqualTo("DEADLINE_EXCEEDED");
            assertThat(jdbc.queryForObject("SELECT user_answer FROM training_turn WHERE id=51", String.class))
                    .isEqualTo(request.text());
            assertThat(jdbc.queryForObject(
                            "SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(2);
        }
    }

    @Test
    void migratesFreshDatabaseAndValidatesIndexes() {
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(22);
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
                .contains("UNIQUE", "(task_id)", "PENDING", "RUNNING", "CANCEL_REQUESTED");
        assertThat(jdbc.queryForObject(
                        """
                SELECT indexdef FROM pg_indexes WHERE indexname = 'training_execution_active_owner_uq'
                """,
                        String.class))
                .contains("UNIQUE", "(owner_user_id)", "PENDING", "RUNNING", "CANCEL_REQUESTED");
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
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(
                        jdbc.queryForList(
                                "SELECT version, checksum FROM flyway_schema_history WHERE version::integer <= 20 ORDER BY installed_rank"))
                .isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM knowledge_base WHERE id = 3", Long.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT username FROM app_user WHERE id = 1", String.class))
                .isEqualTo("owner");
        assertThat(jdbc.queryForObject("SELECT content FROM user_memory WHERE id = 8", String.class))
                .isEqualTo("legacy");
    }

    @Test
    void upgradesV21AndPreservesChecksums() {
        Flyway.configure().dataSource(source).target("21").load().migrate();
        seedTrainingRows();
        addExecution(41, 11, "PENDING");
        String history =
                "SELECT version, checksum FROM flyway_schema_history WHERE version::integer <= 21 ORDER BY installed_rank";
        List<Map<String, Object>> before = jdbc.queryForList(history);
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isOne();
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList(history)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM training_execution WHERE id=41", String.class))
                .isEqualTo("PENDING");
    }

    @Test
    void rollsBackV22WhenV21HasDuplicateActiveOwners() {
        Flyway.configure().dataSource(source).target("21").load().migrate();
        seedTrainingRows();
        addExecution(41, 11, "PENDING");
        addExecution(42, 12, "CANCEL_REQUESTED");
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThatThrownBy(flyway::migrate).hasMessageContaining("training_execution_active_owner_uq");
        assertThat(jdbc.queryForList("SELECT status FROM training_execution ORDER BY id", String.class))
                .containsExactly("PENDING", "CANCEL_REQUESTED");
        assertThat(jdbc.queryForObject("SELECT to_regclass('training_execution_active_owner_idx')::text", String.class))
                .isEqualTo("training_execution_active_owner_idx");
        assertThat(jdbc.queryForObject("SELECT to_regclass('training_execution_active_owner_uq')::text", String.class))
                .isNull();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("21");
    }

    @Test
    void serializesActiveExecutionsAcrossTasksOfSameOwner() throws Exception {
        seedTraining();
        addExecution(51, 11, "SUCCESS");
        addExecution(52, 11, "FAILED");
        addExecution(53, 12, "CANCELLED");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> tryActiveExecution(41, 11));
            var second = workers.submit(() -> tryActiveExecution(42, 12));
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
            assertThat(jdbc.queryForObject(
                            "SELECT sum(last_interaction_sequence) FROM training_task WHERE id IN (11, 12)",
                            Long.class))
                    .isOne();
        }
        jdbc.update("UPDATE training_execution SET status = 'CANCEL_REQUESTED' WHERE status = 'PENDING'");
        assertThat(tryActiveExecution(43, 12)).isFalse();
        jdbc.update(
                """
                INSERT INTO training_task(id,owner_user_id,topic,source_mode,status,create_request_id,create_request_fingerprint,budget)
                VALUES (13,2,'other','GENERAL','PLANNING',?,'other','{"schemaVersion":1}')
                """,
                UUID.randomUUID());
        addExecution(44, 13, 2, "PENDING");
        assertThat(jdbc.queryForList(
                        """
                SELECT owner_user_id FROM training_execution WHERE status IN ('PENDING', 'CANCEL_REQUESTED')
                ORDER BY owner_user_id
                """,
                        Long.class))
                .containsExactly(1L, 2L);
    }

    @Test
    void guardsTransitionsAndRollsBackFailedWorkerWrite() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TransactionTemplate tx = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            tx.executeWithoutResult(status -> {
                assertThat(tasks.lockOwned(2, 12)).isEmpty();
                assertThat(executions.lockOwned(2, 12, 41)).isEmpty();
                tasks.lockOwned(1, 12).orElseThrow();
                executions.claim(executions.lockOwned(1, 12, 41).orElseThrow());
            });
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                        jdbc.update("UPDATE training_task SET last_interaction_sequence = 7 WHERE id = 12");
                        executions.requireWorkerWrite(1, 12, 41, 0, 0, "ASSESS");
                    }))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject(
                            "SELECT last_interaction_sequence FROM training_task WHERE id=12", Long.class))
                    .isZero();
            assertThatThrownBy(() ->
                            tx.executeWithoutResult(status -> executions.requireWorkerWrite(1, 12, 41, 1, 1, "ASSESS")))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() ->
                            tx.executeWithoutResult(status -> executions.requireWorkerWrite(1, 12, 41, 1, 0, "OTHER")))
                    .isInstanceOf(IllegalStateException.class);
            tx.executeWithoutResult(status -> {
                TrainingTask task = tasks.lockOwned(1, 12).orElseThrow();
                executions.transition(
                        executions.requireWorkerWrite(1, 12, 41, 1, 0, "ASSESS"), TrainingExecutionStatus.SUCCESS);
                tasks.transition(task, TrainingTaskStatus.PLAN_REVIEW);
            });
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> executions.transition(
                            executions.lockOwned(1, 12, 41).orElseThrow(), TrainingExecutionStatus.FAILED)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=12", Long.class))
                    .isOne();
        }
    }

    @Test
    void recoversExpiredGenerationOnceAndPreservesLogicalDeadline() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        jdbc.update("UPDATE training_execution SET action = 'GENERATE_PLAN' WHERE id = 41");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingRecovery recovery = context.getBean(TrainingRecovery.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution first = queue.claim(41, TEST_NODE_SUPPORT).orElseThrow();
            assertThat(recovery.recover(41, TEST_NODE_SUPPORT)).isEmpty();

            jdbc.update("UPDATE training_execution SET run_deadline_at = clock_timestamp() WHERE id = 41");
            assertThat(recovery.maintain(41)).isTrue();
            assertThat(executions.findExecution(1, 41L).orElseThrow().recoveryCount())
                    .isZero();
            TrainingExecution second;
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
                Callable<java.util.Optional<TrainingExecution>> claim = () -> {
                    barrier.await();
                    return recovery.recover(41, TEST_NODE_SUPPORT);
                };
                var left = pool.submit(claim);
                var right = pool.submit(claim);
                List<TrainingExecution> winners = java.util.stream.Stream.of(
                                left.get(8, java.util.concurrent.TimeUnit.SECONDS),
                                right.get(8, java.util.concurrent.TimeUnit.SECONDS))
                        .flatMap(java.util.Optional::stream)
                        .toList();
                assertThat(winners).hasSize(1);
                second = winners.getFirst();
            }
            assertThat(second.runVersion()).isEqualTo(first.runVersion() + 1);
            assertThat(second.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(second.recoveryCount()).isOne();
            assertThat(recovery.recover(41, TEST_NODE_SUPPORT)).isEmpty();
            worker(context, stale -> {
                        throw new AssertionError("Expired generation was allowed to execute");
                    })
                    .execute(first);

            jdbc.update("UPDATE training_execution SET run_deadline_at = clock_timestamp() WHERE id = 41");
            assertThat(recovery.maintain(41)).isFalse();
            assertThat(executions.findExecution(1, 41L).orElseThrow().errorCode())
                    .isEqualTo("RECOVERY_EXHAUSTED");
        }
    }

    @Test
    void commitsWorkerStepAndCancellationFencesLateResults() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        jdbc.update("UPDATE training_execution SET action = 'GENERATE_PLAN' WHERE id = 41");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingCancellationSignals signals = context.getBean(TrainingCancellationSignals.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecution first = queue.claim(41, TEST_NODE_SUPPORT).orElseThrow();
            new TrainingWorker(
                            checkpoint,
                            cancellation,
                            signals,
                            row -> new TrainingWorker.StepResult("FINISHED", "{}", true, tasks::advanceStateVersion))
                    .execute(first);
            cancellation.cancel(1, 12, 41);
            assertThat(executions.findExecution(1, 41L).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.SUCCESS);

            addExecution(43, 11, "PENDING");
            cancellation.cancel(1, 11, 43);
            assertThat(queue.claim(43, TEST_NODE_SUPPORT)).isEmpty();
            assertThat(executions.findExecution(1, 43L).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.CANCELLED);

            addExecution(42, 12, "PENDING");
            jdbc.update(
                    """
                    UPDATE training_execution SET action = 'GENERATE_PLAN', expected_state_version = 1
                    WHERE id = 42
                    """);
            TrainingExecution second = queue.claim(42, TEST_NODE_SUPPORT).orElseThrow();
            new TrainingWorker(checkpoint, cancellation, signals, row -> {
                        cancellation.cancel(1, 12, 42);
                        return new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                            throw new AssertionError("Cancelled execution wrote a business result");
                        });
                    })
                    .execute(second);
            assertThat(executions.findExecution(1, 42L).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.CANCELLED);
        }
    }

    @Test
    void confirmationSurvivesFailureAndRetryDeliversOneQuestion() throws Exception {
        seedTraining();
        jdbc.update(
                """
                UPDATE training_task SET status = 'PLAN_REVIEW', source_mode = 'GENERAL',
                    knowledge_base_id = NULL, knowledge_base_name = NULL WHERE id = 11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            UUID confirmKey = UUID.randomUUID();
            TrainingQuestionCheckpoint.Confirmation request =
                    new TrainingQuestionCheckpoint.Confirmation(0, 1, 0, 21, 31);
            TrainingExecution pending = questions.confirm(1, 11, confirmKey, request);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn", Long.class))
                    .isZero();
            TrainingExecution first =
                    queue.claim(pending.id(), TEST_NODE_SUPPORT).orElseThrow();
            worker(context, generation -> {
                        throw new IllegalStateException("deterministic node failure");
                    })
                    .execute(first);
            assertThat(executions.findExecution(1, first.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            UUID retryKey = UUID.randomUUID();
            TrainingRetry.Request retryRequest = new TrainingRetry.Request(first.id(), 1);
            addExecution(41, 12, "PENDING");
            assertThatThrownBy(() -> retry.retry(1, 11, retryKey, retryRequest)).hasMessage("OWNER_BUSY");
            context.getBean(TrainingCancellation.class).cancel(1, 12, 41);
            TrainingExecution next = retry.retry(1, 11, retryKey, retryRequest);
            assertThat(next.retryOfExecutionId()).isEqualTo(first.id());
            assertThat(next.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(retry.retry(1, 11, retryKey, retryRequest).id()).isEqualTo(next.id());
            UUID pointKey =
                    jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id = 31", UUID.class);
            TrainingTurn question = new TrainingTurn(
                    51L,
                    11L,
                    1L,
                    1,
                    21L,
                    31L,
                    pointKey,
                    null,
                    null,
                    TrainingTurnStatus.WAITING_ANSWER,
                    1,
                    "GENERAL",
                    "{\"schemaVersion\":1}",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
            TrainingExecution generation =
                    queue.claim(next.id(), TEST_NODE_SUPPORT).orElseThrow();
            worker(context, row -> questions.result(row, question)).execute(generation);
            worker(context, row -> {
                        throw new AssertionError("Committed question ran twice");
                    })
                    .execute(generation);
            assertThat(questions.confirm(1, 11, confirmKey, request).id()).isEqualTo(first.id());
            assertThat(jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id = 11", Long.class))
                    .isEqualTo(51L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn", Long.class))
                    .isOne();
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 2)))
                    .isInstanceOf(TrainingAdmission.Rejected.class);
        }
    }

    @Test
    void assessmentCheckpointSurvivesFollowUpFailureAndRetry() throws Exception {
        seedTraining();
        addTurn(51, 1);
        jdbc.update(
                "UPDATE training_plan SET status = 'CONFIRMED', confirmed_at = clock_timestamp() WHERE task_id = 11");
        jdbc.update(
                """
                UPDATE training_task SET source_mode = 'GENERAL', knowledge_base_id = NULL, knowledge_base_name = NULL,
                    active_plan_version = 1, current_module_id = 21, current_point_id = 31,
                    current_turn_id = 51, last_interaction_sequence = 1 WHERE id = 11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingAssessmentCheckpoint assessments = context.getBean(TrainingAssessmentCheckpoint.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecution execution = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "original", null, false, null, null))
                    .execution();
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            UUID revision = UUID.randomUUID();
            String assessment =
                    """
                    {"schemaVersion":1,"effectiveRevisionId":"%s","revisions":[
                    {"revisionId":"%s","result":"UNKNOWN","valid":true,"evidenceQualification":"KNOWLEDGE_GAP"}]}
                    """
                            .formatted(revision, revision);
            String basis =
                    """
                    {"schemaVersion":1,"items":[{"turnId":"51","revisionId":"%s"}]}
                    """
                            .formatted(revision);
            TrainingMastery outcome = new TrainingMastery(
                    11L,
                    answer.pointKey(),
                    "IN_PROGRESS",
                    "UNASSESSED",
                    1L,
                    0L,
                    51L,
                    revision,
                    basis,
                    "{\"schemaVersion\":1}",
                    "{\"schemaVersion\":1}",
                    null,
                    null,
                    null,
                    null);
            worker(context, row -> {
                        if ("GENERATING_FOLLOW_UP".equals(row.currentStep())) {
                            throw new IllegalStateException("follow-up failed");
                        }
                        return assessments.result(row, answer, assessment, outcome);
                    })
                    .execute(queue.claim(execution.id(), TEST_NODE_SUPPORT).orElseThrow());
            TrainingExecution failed = context.getBean(TrainingExecutionRepository.class)
                    .findExecution(1, execution.id())
                    .orElseThrow();
            assertThat(failed.status()).isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(failed.currentStep()).isEqualTo("GENERATING_FOLLOW_UP");
            assertThat(failed.expectedStateVersion()).isEqualTo(2);
            TrainingExecution next = retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(failed.id(), 2));
            TrainingTurn question = new TrainingTurn(
                    52L,
                    11L,
                    2L,
                    1,
                    21L,
                    31L,
                    answer.pointKey(),
                    51L,
                    null,
                    TrainingTurnStatus.WAITING_ANSWER,
                    1,
                    "GENERAL",
                    "{\"schemaVersion\":1}",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
            worker(context, row -> {
                        assertThat(row.currentStep()).isEqualTo("GENERATING_FOLLOW_UP");
                        return questions.result(row, question);
                    })
                    .execute(queue.claim(next.id(), TEST_NODE_SUPPORT).orElseThrow());
            TrainingTurn assessed = turns.findTurn(1, 51L).orElseThrow();
            assertThat(assessed.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
            assertThat(assessed.userAnswer()).isEqualTo("original");
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey())).isOne();
            assertThat(context.getBean(TrainingMasteryRepository.class)
                            .findMastery(1, 11L, answer.pointKey())
                            .orElseThrow()
                            .assessmentCount())
                    .isOne();
            assertThat(jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id = 11", Long.class))
                    .isEqualTo(52L);
        }
    }

    @Test
    void reportCheckpointCompletesTaskAndRetainsOldReportOnFailure() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_plan SET status = 'CONFIRMED', confirmed_at = clock_timestamp() WHERE task_id = 11");
        jdbc.update(
                """
                UPDATE training_task SET status = 'TRAINING', source_mode = 'GENERAL', knowledge_base_id = NULL,
                    knowledge_base_name = NULL, active_plan_version = 1, current_module_id = 21,
                    current_point_id = 31 WHERE id = 11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingReportRepository reportRepository = context.getBean(TrainingReportRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            String document = "{\"schemaVersion\":1}";
            TrainingReport report = new TrainingReport(
                    11L, 1, 1, 0L, "EARLY_FINISH", "FULL", document, document, null, executions.databaseTime());
            worker(context, row -> {
                        throw new IllegalStateException("first report failed");
                    })
                    .execute(queue.claim(first.id(), TEST_NODE_SUPPORT).orElseThrow());
            assertThat(reportRepository.findReport(1, 11L)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id = 11", String.class))
                    .isEqualTo("FINISHING");
            TrainingExecution reportRetry = context.getBean(TrainingRetry.class)
                    .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 1));
            worker(context, row -> reports.result(row, report))
                    .execute(queue.claim(reportRetry.id(), TEST_NODE_SUPPORT).orElseThrow());
            TrainingReport committed = reportRepository.findReport(1, 11L).orElseThrow();
            assertThat(executions
                            .findExecution(1, reportRetry.id())
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id = 11", String.class))
                    .isEqualTo("COMPLETED");
            TrainingExecution update = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(TrainingReportCheckpoint.Action.REGENERATE_REPORT, 2, null));
            worker(context, row -> {
                        throw new IllegalStateException("report update failed");
                    })
                    .execute(queue.claim(update.id(), TEST_NODE_SUPPORT).orElseThrow());
            assertThat(executions.findExecution(1, update.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(reportRepository.findReport(1, 11L)).contains(committed);
            TrainingExecution updateRetry = context.getBean(TrainingRetry.class)
                    .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(update.id(), 2));
            TrainingReport revised = new TrainingReport(
                    11L,
                    1,
                    1,
                    0L,
                    "EARLY_FINISH",
                    "FULL",
                    document,
                    "{\"schemaVersion\":1,\"revised\":true}",
                    null,
                    executions.databaseTime());
            worker(context, row -> reports.result(row, revised))
                    .execute(queue.claim(updateRetry.id(), TEST_NODE_SUPPORT).orElseThrow());
            assertThat(reportRepository.findReport(1, 11L).orElseThrow().content())
                    .contains("revised");
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id = 11", String.class))
                    .isEqualTo("COMPLETED");
        }
    }

    @Test
    void redisCancelsOnlyTheMatchingWorkerGeneration() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        jdbc.update("UPDATE training_execution SET action = 'GENERATE_PLAN' WHERE id = 41");
        try (org.testcontainers.containers.GenericContainer<?> redis =
                new org.testcontainers.containers.GenericContainer<>("redis:7.4.11").withExposedPorts(6379)) {
            redis.start();
            org.redisson.config.Config config = new org.redisson.config.Config();
            config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
            org.redisson.api.RedissonClient client = org.redisson.Redisson.create(config);
            try (AnnotationConfigApplicationContext local = repositoryContext(null, client);
                    AnnotationConfigApplicationContext remote = repositoryContext(null, client);
                    var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                TrainingExecution row = local.getBean(TrainingPendingQueue.class)
                        .claim(41, TEST_NODE_SUPPORT)
                        .orElseThrow();
                java.util.concurrent.CountDownLatch executing = new java.util.concurrent.CountDownLatch(1);
                java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
                var result = pool.submit(() -> worker(local, generation -> {
                            executing.countDown();
                            long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
                            try {
                                while (System.nanoTime() < until) {
                                    com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation
                                            .checkpoint();
                                    java.util.concurrent.locks.LockSupport.parkNanos(500_000);
                                }
                            } catch (java.util.concurrent.CancellationException ex) {
                                cancelled.set(true);
                                throw ex;
                            }
                            throw new AssertionError("Redis cancellation was not received");
                        })
                        .execute(row));
                assertThat(executing.await(8, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                client.getTopic("knowledge-assistant:training:cancel", org.redisson.client.codec.StringCodec.INSTANCE)
                        .publish("41:0");
                remote.getBean(TrainingCancellation.class).cancel(1, 12, 41);
                result.get(12, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(cancelled).isTrue();
                assertThat(remote.getBean(TrainingExecutionRepository.class)
                                .findExecution(1, 41L)
                                .orElseThrow()
                                .status())
                        .isEqualTo(TrainingExecutionStatus.CANCELLED);
            } finally {
                client.shutdown();
            }
        }
    }

    @Test
    void checkpointCasFailureRollsBackVersionAndEventSequence() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        jdbc.update("UPDATE training_execution SET action = 'GENERATE_PLAN' WHERE id = 41");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecution generation = queue.claim(41, TEST_NODE_SUPPORT).orElseThrow();
            assertThatThrownBy(() -> worker(
                                    context,
                                    row -> new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                                        executions.saveExecutionEvent(
                                                1,
                                                12,
                                                41,
                                                row.runVersion(),
                                                "{\"schemaVersion\":1,\"events\":[{\"kind\":\"TEST\"}]}",
                                                false);
                                        tasks.advanceStateVersion(task);
                                        jdbc.update(
                                                "UPDATE training_execution SET current_step = 'MISMATCH' WHERE id = 41");
                                    }))
                            .execute(generation))
                    .isInstanceOf(RuntimeException.class);
            TrainingTask task = tasks.findTask(1, 12L).orElseThrow();
            assertThat(task.stateVersion()).isZero();
            assertThat(task.lastInteractionSequence()).isZero();
            TrainingExecution persisted = executions.findExecution(1, 41L).orElseThrow();
            assertThat(persisted.result()).isNull();
            assertThat(persisted.currentStep()).isEqualTo(generation.currentStep());
        }
    }

    @Test
    void pauseWaitsForCancellationAndResumesTheAcceptedAnswer() throws Exception {
        seedTraining();
        addTurn(51, 1);
        jdbc.update(
                "UPDATE training_plan SET status = 'CONFIRMED', confirmed_at = clock_timestamp() WHERE task_id = 11");
        jdbc.update(
                """
                UPDATE training_task SET source_mode = 'GENERAL', knowledge_base_id = NULL, knowledge_base_name = NULL,
                    active_plan_version = 1, current_module_id = 21, current_point_id = 31,
                    current_turn_id = 51, last_interaction_sequence = 1 WHERE id = 11
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingRecovery recovery = context.getBean(TrainingRecovery.class);
            TrainingExecution pending = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER,
                                    11,
                                    51L,
                                    0,
                                    "paused answer",
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            TrainingExecution generation =
                    queue.claim(pending.id(), TEST_NODE_SUPPORT).orElseThrow();
            cancellation.pause(1, 11, 1);
            assertThat(executions.findExecution(1, pending.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.CANCEL_REQUESTED);
            assertThatThrownBy(() -> cancellation.resume(1, 11, 2)).isInstanceOf(IllegalStateException.class);
            worker(context, row -> {
                        throw new AssertionError("Cancelled before registration");
                    })
                    .execute(generation);
            assertThat(executions.findExecution(1, pending.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.CANCELLED);
            UUID key = UUID.randomUUID();
            TrainingExecution resumed = cancellation.resumeAndRetry(1, 11, 2, key, pending.id());
            assertThat(cancellation.resumeAndRetry(1, 11, 2, key, pending.id()).id())
                    .isEqualTo(resumed.id());
            assertThat(resumed.deadlineAt()).isEqualTo(generation.deadlineAt());
            TrainingExecution claimed =
                    queue.claim(resumed.id(), TEST_NODE_SUPPORT).orElseThrow();
            cancellation.cancel(1, 11, claimed.id());
            jdbc.update(
                    """
                    UPDATE training_execution SET cancel_requested_at = clock_timestamp() - interval '60 seconds'
                    WHERE id = ?
                    """,
                    claimed.id());
            assertThat(recovery.maintain(claimed.id())).isFalse();
            assertThat(executions.findExecution(1, claimed.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.CANCELLED);
            cancellation.pause(1, 11, 3);
            cancellation.resume(1, 11, 4);
            TrainingExecution automatic = executions.findActive(1, 11).orElseThrow();
            assertThat(automatic.retryOfExecutionId()).isEqualTo(claimed.id());
            assertThat(automatic.deadlineAt()).isEqualTo(generation.deadlineAt());

            cancellation.pause(1, 11, 5);
            jdbc.update("UPDATE training_execution SET deadline_at = clock_timestamp() WHERE id = ?", automatic.id());
            cancellation.resume(1, 11, 6);
            assertThat(executions.findActive(1, 11)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id = 11", String.class))
                    .isEqualTo("TRAINING");
            assertThat(jdbc.queryForObject("SELECT user_answer FROM training_turn WHERE id = 51", String.class))
                    .isEqualTo("paused answer");
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id = 51", String.class))
                    .isEqualTo("ANSWERED");
        }
    }

    private TrainingWorker worker(AnnotationConfigApplicationContext context, TrainingWorker.Step step) {
        return new TrainingWorker(
                context.getBean(TrainingCheckpoint.class),
                context.getBean(TrainingCancellation.class),
                context.getBean(TrainingCancellationSignals.class),
                step);
    }

    @Test
    void rejectsExpiredClaimsAndStaleTaskWrites() throws Exception {
        seedTraining();
        addExecution(41, 12, "PENDING");
        jdbc.update(
                "UPDATE training_execution SET created_at = clock_timestamp() - interval '121 seconds' WHERE id=41");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TransactionTemplate tx = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            TrainingTask stale = tasks.findTask(1, 12L).orElseThrow();
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                        tasks.lockOwned(1, 12).orElseThrow();
                        executions.claim(executions.lockOwned(1, 12, 41).orElseThrow());
                    }))
                    .isInstanceOf(IllegalStateException.class);
            tx.executeWithoutResult(status -> {
                TrainingTask task = tasks.lockOwned(1, 12).orElseThrow();
                executions.transition(executions.lockOwned(1, 12, 41).orElseThrow(), TrainingExecutionStatus.FAILED);
                tasks.transition(task, TrainingTaskStatus.PLAN_REVIEW);
            });
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                        tasks.lockOwned(1, 12).orElseThrow();
                        tasks.transition(stale, TrainingTaskStatus.CANCELLED);
                    }))
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(jdbc.queryForObject("SELECT run_version FROM training_execution WHERE id=41", Long.class))
                .isZero();
    }

    @Test
    void requiresConfirmedPositionToResumeAndClosesOnlyUnansweredTurns() throws Exception {
        seedTraining();
        addTurn(51, 1);
        addTurn(52, 2);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TransactionTemplate tx = new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            tx.executeWithoutResult(
                    status -> tasks.transition(tasks.lockOwned(1, 11).orElseThrow(), TrainingTaskStatus.PAUSED));
            assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                            tasks.transition(tasks.lockOwned(1, 11).orElseThrow(), TrainingTaskStatus.TRAINING)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            jdbc.update(
                    "UPDATE training_plan SET status = 'CONFIRMED', confirmed_at = clock_timestamp() WHERE task_id = 11");
            jdbc.update(
                    """
                    UPDATE training_task SET active_plan_version = 1, current_module_id = 21, current_point_id = 31,
                        current_turn_id = 51 WHERE id = 11
                    """);
            tx.executeWithoutResult(status -> {
                tasks.transition(tasks.lockOwned(1, 11).orElseThrow(), TrainingTaskStatus.TRAINING);
                turns.finishUnanswered(1, 11, 51, TrainingTurnStatus.SKIPPED);
                turns.finishUnanswered(1, 11, 52, TrainingTurnStatus.CLOSED);
            });
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                        tasks.lockOwned(1, 11).orElseThrow();
                        turns.finishUnanswered(1, 11, 51, TrainingTurnStatus.CLOSED);
                    }))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.SKIPPED);
            assertThat(turns.findTurn(1, 52L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.CLOSED);
        }
    }

    @Test
    void distinguishesStateTransitionsFromActionEligibility() {
        assertThat(TrainingStateRules.canTransitionTask(TrainingTaskStatus.PAUSED, TrainingTaskStatus.FINISHING))
                .isTrue();
        assertThat(TrainingStateRules.canTransitionTask(TrainingTaskStatus.COMPLETED, TrainingTaskStatus.TRAINING))
                .isFalse();
        assertThat(TrainingStateRules.canTransitionTurn(TrainingTurnStatus.WAITING_ANSWER, TrainingTurnStatus.CLOSED))
                .isTrue();
        assertThat(TrainingStateRules.canTransitionTurn(TrainingTurnStatus.ANSWERED, TrainingTurnStatus.SKIPPED))
                .isFalse();
        assertThat(TrainingStateRules.canTransitionExecution(
                        TrainingExecutionStatus.RUNNING, TrainingExecutionStatus.RUNNING))
                .isFalse();
        assertThat(TrainingStateRules.permitsActiveExecution(
                        TrainingTaskStatus.PAUSED, TrainingExecutionStatus.RUNNING))
                .isFalse();
        assertThat(TrainingStateRules.permitsActiveExecution(
                        TrainingTaskStatus.PAUSED, TrainingExecutionStatus.CANCEL_REQUESTED))
                .isTrue();
    }

    @Test
    void mapsOwnedInputsAndPreservesOriginalRequestAtCheckpoint() throws Exception {
        seedTraining();
        UUID request = addExecution(41, 11, "PENDING");
        addExecution(42, 12, "SUCCESS");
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
                .isOne();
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
        return repositoryContext(null);
    }

    private AnnotationConfigApplicationContext repositoryContext(TrainingDispatch.Worker worker) throws Exception {
        return repositoryContext(worker, null);
    }

    private AnnotationConfigApplicationContext repositoryContext(
            TrainingDispatch.Worker worker, org.redisson.api.RedissonClient redis) throws Exception {
        return repositoryContext(worker, redis, null);
    }

    private AnnotationConfigApplicationContext repositoryContext(
            TrainingDispatch.Worker worker, org.redisson.api.RedissonClient redis, TrainingWorker.Node node)
            throws Exception {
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
                KnowledgeBaseService.class,
                TrainingTaskRepository.class,
                TrainingPlanRepository.class,
                TrainingTurnRepository.class,
                TrainingExecutionRepository.class,
                TrainingMasteryRepository.class,
                TrainingReportRepository.class,
                TrainingAdmission.class,
                TrainingLocalAccess.class,
                TrainingLocalDependency.class,
                TrainingFreeTextAnswer.class,
                TrainingAssessmentAllowance.class,
                TrainingAllowanceAdmission.class,
                TrainingDispatch.class,
                TrainingPendingQueue.class,
                TrainingRecovery.class,
                TrainingMaintenanceScan.class,
                TrainingCancellation.class,
                TrainingCancellationSignals.class,
                TrainingCheckpoint.class,
                TrainingCallBudget.class,
                TrainingBudgetedCall.class,
                TrainingQuestionCheckpoint.class,
                TrainingReportCheckpoint.class,
                TrainingAssessmentCheckpoint.class,
                TrainingRetry.class,
                TrainingPendingScan.class);
        if (worker != null) {
            context.registerBean(TrainingDispatch.Worker.class, () -> worker);
        } else {
            context.register(TrainingWorker.class);
            if (node != null) {
                context.registerBean(TrainingWorker.Node.class, () -> node);
            }
        }
        if (redis != null) {
            context.registerBean(
                    org.redisson.api.RedissonClient.class,
                    () -> redis,
                    definition -> ((org.springframework.beans.factory.support.AbstractBeanDefinition) definition)
                            .setDestroyMethodName(""));
        }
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
        return tryActiveExecution(id, 11);
    }

    private boolean tryActiveExecution(long id, long taskId) {
        try {
            TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.executeWithoutResult(status -> {
                jdbc.update(
                        "UPDATE training_task SET last_interaction_sequence = last_interaction_sequence + 1 WHERE id = ?",
                        taskId);
                addExecution(id, taskId, "PENDING");
            });
            return true;
        } catch (DataIntegrityViolationException conflict) {
            assertThat(conflict.getMostSpecificCause())
                    .isInstanceOfSatisfying(org.postgresql.util.PSQLException.class, failure -> {
                        assertThat(failure.getSQLState()).isEqualTo("23505");
                        assertThat(failure.getServerErrorMessage().getConstraint())
                                .isIn("training_execution_active_task_uq", "training_execution_active_owner_uq");
                    });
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

    @Test
    void budgetCommitsBeforeSendAndSettlesActualUsageOnce() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution run = budgetRun(context);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingBudgetedCall gateway = context.getBean(TrainingBudgetedCall.class);
            TrainingBudget.Call call = chat(1, TrainingBudget.Attempt.NORMAL);
            assertThat(gateway.invoke(run, call, timeout -> {
                        assertThat(timeout).isPositive().isLessThanOrEqualTo(java.time.Duration.ofSeconds(120));
                        assertThat(budgetValue("training_task", run.taskId(), "pending", "TOKENS"))
                                .isEqualTo(150);
                        assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                                .isOne();
                        return new TrainingBudgetedCall.Result<>("sent", TrainingBudget.Outcome.KNOWN, usage(160, 30));
                    }))
                    .contains("sent");
            assertThat(gateway.invoke(run, call, timeout -> {
                        throw new AssertionError("Duplicate send");
                    }))
                    .isEmpty();
            assertThat(budgetValue("training_task", run.taskId(), "known", "TOKENS"))
                    .isEqualTo(190);
            assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                    .isZero();

            TrainingCallBudget.Permit unsent =
                    budget.reserve(run, chat(2, TrainingBudget.Attempt.NORMAL)).orElseThrow();
            assertThat(budget.settle(run, unsent, TrainingBudget.Outcome.RELEASED, null))
                    .isTrue();
            assertThat(budget.settle(run, unsent, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            TrainingCallBudget.Permit sent =
                    budget.reserve(run, chat(3, TrainingBudget.Attempt.NORMAL)).orElseThrow();
            assertThat(budget.settle(run, sent, TrainingBudget.Outcome.KNOWN, usage(17, 5)))
                    .isTrue();
            assertThat(budget.settle(run, sent, TrainingBudget.Outcome.KNOWN, usage(17, 5)))
                    .isFalse();
            assertThat(budgetValue("training_task", run.taskId(), "known", "TOKENS"))
                    .isEqualTo(212);
            assertThat(budgetValue("training_execution", run.id(), "known", "CHAT"))
                    .isEqualTo(2);
        }
    }

    @Test
    void budgetGuardsBothLayersUnderContentionAndRejectsMalformedProtocol() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingExecution run = budgetRun(context);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            assertThatThrownBy(() -> new TrainingBudget.Call(
                            TrainingBudget.Resource.CHAT,
                            TrainingBudget.Node.PLANNING,
                            TrainingBudget.Attempt.NORMAL,
                            0,
                            12000,
                            1))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new TrainingBudget.Call(
                            TrainingBudget.Resource.CHAT,
                            TrainingBudget.Node.PLANNING,
                            TrainingBudget.Attempt.NORMAL,
                            0,
                            0,
                            4097))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new TrainingBudget.Call(
                            TrainingBudget.Resource.CHAT,
                            TrainingBudget.Node.PLANNING,
                            TrainingBudget.Attempt.NORMAL,
                            0,
                            -1,
                            1))
                    .isInstanceOf(IllegalArgumentException.class);

            for (String invalid : List.of("-1", "9223372036854775808", "1.5", "9223372036854775807")) {
                jdbc.update(
                        "UPDATE training_task SET budget=jsonb_set(budget,'{added,CHAT}',CAST(? AS jsonb)) WHERE id=?",
                        invalid,
                        run.taskId());
                assertThatThrownBy(() -> budget.reserve(run, chat(1, TrainingBudget.Attempt.NORMAL)))
                        .isInstanceOfAny(IllegalStateException.class, ArithmeticException.class);
                assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                        .isZero();
            }
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{added,CHAT}','0') WHERE id=?", run.taskId());
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=?", run.taskId());
            assertThatThrownBy(() -> budget.reserve(run, chat(1, TrainingBudget.Attempt.NORMAL)))
                    .hasMessage("Training budget exhausted");
            assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                    .isZero();
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','0') WHERE id=?", run.taskId());

            for (int i = 0; i < 3; i++) {
                budget.reserve(run, chat(i, TrainingBudget.Attempt.NORMAL)).orElseThrow();
            }
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.function.LongFunction<Callable<Boolean>> reserve = sequence -> () -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    return budget.reserve(run, chat(sequence, TrainingBudget.Attempt.NORMAL))
                            .isPresent();
                } catch (IllegalStateException ex) {
                    assertThat(ex).hasMessage("Training budget exhausted");
                    return false;
                }
            };
            var left = pool.submit(reserve.apply(3));
            var right = pool.submit(reserve.apply(4));
            assertThat(List.of(
                            left.get(8, java.util.concurrent.TimeUnit.SECONDS),
                            right.get(8, java.util.concurrent.TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
            assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                    .isEqualTo(4);
            assertThat(budgetValue("training_task", run.taskId(), "pending", "CHAT"))
                    .isEqualTo(4);
        }
    }

    @Test
    void budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution first = budgetRun(context);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingCallBudget.Permit known = budget.reserve(first, chat(1, TrainingBudget.Attempt.NORMAL))
                    .orElseThrow();
            budget.settle(first, known, TrainingBudget.Outcome.KNOWN, usage(8, 2));
            TrainingCallBudget.Permit unknown = budget.reserve(first, chat(2, TrainingBudget.Attempt.TRANSIENT_RETRY))
                    .orElseThrow();
            budget.settle(first, unknown, TrainingBudget.Outcome.UNKNOWN, null);
            TrainingCallBudget.Permit pending = budget.reserve(first, chat(3, TrainingBudget.Attempt.STRUCTURE_REPAIR))
                    .orElseThrow();
            assertThatThrownBy(() -> budget.reserve(first, chat(4, TrainingBudget.Attempt.STRUCTURE_REPAIR)))
                    .hasMessage("Training node attempt exhausted");
            budget.reserve(first, supplement(5)).orElseThrow();
            assertThatThrownBy(() -> budget.reserve(first, supplement(6)))
                    .hasMessage("Training node attempt exhausted");

            jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", first.id());
            TrainingExecution recovered = context.getBean(TrainingRecovery.class)
                    .recover(first.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(recovered.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(budgetValue("training_execution", recovered.id(), "pending", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", recovered.id(), "unknown", "CHAT"))
                    .isOne();
            assertThat(budget.settle(first, pending, TrainingBudget.Outcome.KNOWN, usage(1, 2)))
                    .isFalse();
            assertThatThrownBy(() -> budget.reserve(recovered, chat(2, TrainingBudget.Attempt.TRANSIENT_RETRY)))
                    .hasMessage("Training node attempt exhausted");
            TrainingCallBudget.Permit last = budget.reserve(recovered, chat(4, TrainingBudget.Attempt.NORMAL))
                    .orElseThrow();
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, recovered.taskId(), recovered.id());
            cancellation.acknowledge(recovered);
            assertThat(budget.settle(recovered, last, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            assertThat(budgetValue("training_task", recovered.taskId(), "unknown", "CHAT"))
                    .isEqualTo(3);
            assertThat(budgetValue("training_task", recovered.taskId(), "pending", "CHAT"))
                    .isZero();

            TrainingExecution retry = context.getBean(TrainingRetry.class)
                    .retry(
                            1,
                            recovered.taskId(),
                            UUID.randomUUID(),
                            new TrainingRetry.Request(recovered.id(), recovered.expectedStateVersion()));
            assertThat(retry.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(retry.recoveryCount()).isOne();
            TrainingExecution next = context.getBean(TrainingPendingQueue.class)
                    .claim(retry.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(budget.settle(next, last, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            assertThatThrownBy(() -> budget.reserve(next, chat(1, TrainingBudget.Attempt.NORMAL)))
                    .hasMessage("Training budget exhausted");
            assertThat(budgetValue("training_execution", next.id(), "known", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", next.id(), "unknown", "CHAT"))
                    .isEqualTo(3);
            assertThat(budgetValue("training_task", next.taskId(), "unknown", "CHAT"))
                    .isEqualTo(3);
        }
    }

    private TrainingExecution budgetRun(AnnotationConfigApplicationContext context) {
        TrainingAdmission.Accepted accepted = context.getBean(TrainingAdmission.class)
                .create(
                        1,
                        UUID.randomUUID(),
                        new TrainingAdmission.Create("budget", null, "AUTO", null, null, "GENERAL", null, "GOOD"));
        return context.getBean(TrainingPendingQueue.class)
                .claim(accepted.execution().id(), TEST_NODE_SUPPORT)
                .orElseThrow();
    }

    @Test
    void budgetRecordsCancelledUsageAndBlocksCallsAfterActualOverrun() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution run = budgetRun(context);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingBudgetedCall gateway = context.getBean(TrainingBudgetedCall.class);
            assertThatThrownBy(() -> gateway.invoke(run, chat(1, TrainingBudget.Attempt.NORMAL), timeout -> {
                        throw new IllegalStateException("Stub transport uncertain");
                    }))
                    .hasMessage("Stub transport uncertain");
            assertThat(budgetValue("training_task", run.taskId(), "unknown", "TOKENS"))
                    .isEqualTo(150);
            assertThat(gateway.invoke(
                            run,
                            chat(2, TrainingBudget.Attempt.NORMAL),
                            timeout -> new TrainingBudgetedCall.Result<>(
                                    "large usage", TrainingBudget.Outcome.KNOWN, usage(64000, 1))))
                    .contains("large usage");
            assertThatThrownBy(() -> budget.reserve(run, chat(3, TrainingBudget.Attempt.NORMAL)))
                    .hasMessage("Training budget exhausted");
            TrainingCallBudget.Permit embedding = budget.reserve(
                            run,
                            new TrainingBudget.Call(
                                    TrainingBudget.Resource.EMBEDDING,
                                    TrainingBudget.Node.PLANNING,
                                    TrainingBudget.Attempt.NORMAL,
                                    4,
                                    0,
                                    0))
                    .orElseThrow();
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, run.taskId(), run.id());
            assertThat(budget.settle(run, embedding, TrainingBudget.Outcome.KNOWN, usage(0, 0)))
                    .isTrue();
            assertThat(context.getBean(TrainingCheckpoint.class).eligible(run)).isFalse();
            cancellation.acknowledge(run);
            assertThat(budgetValue("training_execution", run.id(), "known", "EMBEDDING"))
                    .isOne();
            assertThat(budgetValue("training_execution", run.id(), "known", "TOKENS"))
                    .isEqualTo(64001);
            assertThat(budgetValue("training_task", run.taskId(), "known", "TOKENS"))
                    .isEqualTo(64001);

            TrainingExecution failed = budgetRun(context);
            TrainingCallBudget.Permit unpaid = budget.reserve(failed, chat(1, TrainingBudget.Attempt.NORMAL))
                    .orElseThrow();
            context.getBean(TrainingCheckpoint.class).fail(failed, "NODE_FAILED");
            assertThat(budget.settle(failed, unpaid, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            assertThat(budgetValue("training_execution", failed.id(), "unknown", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_task", failed.taskId(), "unknown", "TOKENS"))
                    .isEqualTo(150);
        }
    }

    private static TrainingBudget.Call chat(long sequence, TrainingBudget.Attempt attempt) {
        return new TrainingBudget.Call(
                TrainingBudget.Resource.CHAT, TrainingBudget.Node.PLANNING, attempt, sequence, 100, 50);
    }

    private static TrainingBudget.Call supplement(long sequence) {
        return new TrainingBudget.Call(
                TrainingBudget.Resource.RETRIEVAL,
                TrainingBudget.Node.PLANNING,
                TrainingBudget.Attempt.SUPPLEMENT,
                sequence,
                0,
                0);
    }

    private static TrainingCallBudget.Usage usage(long input, long output) {
        return new TrainingCallBudget.Usage(
                input, output, new TrainingCallBudget.Fee(TrainingCallBudget.FeeKind.UNKNOWN, null));
    }

    private long budgetValue(String table, long id, String bucket, String resource) {
        return jdbc.queryForObject(
                "SELECT (budget->?->>?)::bigint FROM " + table + " WHERE id=?", Long.class, bucket, resource, id);
    }

    @Test
    void formalAssessmentLimitSurvivesRetriesAndAllowsAnExplicitAddition() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            UUID eighthKey = UUID.randomUUID();
            TrainingAdmission.Command eighth = null;
            for (int index = 0; index < 8; index++) {
                long turn = 51 + index;
                setCurrentQuestion(turn, 2L * index + 1);
                if (index > 0) {
                    jdbc.update("UPDATE training_turn SET retry_of_turn_id=51 WHERE id=?", turn);
                }
                TrainingAdmission.Command answer = answerCommand(TrainingAdmission.Action.ANSWER, turn, index);
                if (index == 7) {
                    eighth = answer;
                }
                TrainingExecution accepted = admission
                        .accept(1, index == 7 ? eighthKey : UUID.randomUUID(), answer)
                        .execution();
                checkpoint.fail(queue.claim(accepted.id(), TEST_NODE_SUPPORT).orElseThrow(), "STUB_FAILURE");
                if (index == 0) {
                    jdbc.update(
                            "UPDATE training_turn SET status='ASSESSED',assessment='{\"schemaVersion\":1}' WHERE id=51");
                }
                assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(index + 1);
            }

            jdbc.update(
                    """
                    INSERT INTO training_plan(task_id,version,status,objective,confirmed_at) VALUES (11,2,'CONFIRMED','second plan',now());
                    INSERT INTO training_module(id,task_id,plan_version,module_key,title,priority,target_depth,sort_order)
                    SELECT 22,11,2,module_key,title,priority,target_depth,sort_order FROM training_module WHERE id=21;
                    INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                        recommended_difficulty,sort_order)
                    SELECT 32,11,2,22,point_key,title,objective,recommended_difficulty,sort_order
                    FROM training_knowledge_point WHERE id=31;
                    INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,
                        actual_source_mode,question,question_interaction_sequence,last_interaction_sequence)
                    SELECT 59,11,17,2,22,32,point_key,'WAITING_ANSWER','LOCAL','{"schemaVersion":1}',17,17
                    FROM training_knowledge_point WHERE id=32;
                    UPDATE training_task SET active_plan_version=2,current_module_id=22,current_point_id=32,
                        current_turn_id=59,last_interaction_sequence=17 WHERE id=11
                    """);
            assertThat(admission.accept(1, eighthKey, eighth).execution().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(context.getBean(TrainingAssessmentAllowance.class)
                            .canAssess(
                                    context.getBean(TrainingTaskRepository.class)
                                            .findTask(1, 11L)
                                            .orElseThrow(),
                                    point))
                    .isFalse();
            assertThatThrownBy(() -> admission.accept(
                            1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 59, 8)))
                    .hasMessage("ASSESSMENT_LIMIT");
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(8);
            assertThat(jdbc.queryForObject(
                            "SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(17);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                    .isEqualTo(8);
            assertThat(jdbc.queryForObject("SELECT user_answer FROM training_turn WHERE id=59", String.class))
                    .isNull();

            TrainingAllowanceAdmission allowance = context.getBean(TrainingAllowanceAdmission.class);
            UUID key = UUID.randomUUID();
            TrainingAllowanceAdmission.Request addition = new TrainingAllowanceAdmission.Request(8, point, null, 1);
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            Callable<TrainingExecution> append = () -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return allowance.add(1, 11, key, addition);
            };
            var left = pool.submit(append);
            var right = pool.submit(append);
            long receipt = left.get(10, java.util.concurrent.TimeUnit.SECONDS).id();
            assertThat(right.get(10, java.util.concurrent.TimeUnit.SECONDS).id())
                    .isEqualTo(receipt);
            assertThat(jdbc.queryForObject(
                            "SELECT additional_assessment_allowance FROM training_mastery WHERE task_id=11",
                            Long.class))
                    .isOne();
            assertThatThrownBy(
                            () -> allowance.add(1, 11, key, new TrainingAllowanceAdmission.Request(9, point, null, 1)))
                    .hasMessage("REQUEST_CONFLICT");

            TrainingExecution nonFormal = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 59, 8))
                    .execution();
            checkpoint
                    .commit(
                            queue.claim(nonFormal.id(), TEST_NODE_SUPPORT).orElseThrow(),
                            new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}))
                    .orElseThrow();
            assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(8);
            TrainingExecution raw = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 59, 8))
                    .execution();
            assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(8);
            TrainingExecution recognized = context.getBean(TrainingFreeTextAnswer.class)
                    .acceptRecognizedAnswer(
                            queue.claim(raw.id(), TEST_NODE_SUPPORT).orElseThrow())
                    .orElseThrow();
            assertThat(recognized.currentStep()).isEqualTo("ASSESSING_FORMAL_ANSWER");
            assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(9);
            TrainingBudget.Call questionCall = new TrainingBudget.Call(
                    TrainingBudget.Resource.CHAT,
                    TrainingBudget.Node.QUESTIONING,
                    TrainingBudget.Attempt.NORMAL,
                    1,
                    100,
                    50);
            assertThatThrownBy(() -> context.getBean(TrainingBudgetedCall.class)
                            .invoke(recognized, questionCall, timeout -> {
                                throw new AssertionError("Questioning reached the Stub after the point limit");
                            }))
                    .hasMessage("ASSESSMENT_LIMIT");
            assertThat(allowance.add(1, 11, key, addition).id()).isEqualTo(receipt);
        }
    }

    @Test
    void resourceAllowancePreservesConsumedAndExecutionBudget() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution run = budgetRun(context);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            for (int i = 0; i < 4; i++) {
                var permit = budget.reserve(run, chat(i, TrainingBudget.Attempt.NORMAL))
                        .orElseThrow();
                budget.settle(run, permit, TrainingBudget.Outcome.KNOWN, usage(1, 2));
            }
            TrainingAllowanceAdmission allowance = context.getBean(TrainingAllowanceAdmission.class);
            UUID requestId = UUID.randomUUID();
            TrainingAllowanceAdmission.Request add = new TrainingAllowanceAdmission.Request(
                    run.expectedStateVersion(), null, TrainingBudget.Resource.CHAT, 7);
            TrainingExecution receipt = allowance.add(1, run.taskId(), requestId, add);
            assertThat(receipt.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(allowance.add(1, run.taskId(), requestId, add).id()).isEqualTo(receipt.id());
            assertThat(budgetValue("training_task", run.taskId(), "added", "CHAT"))
                    .isEqualTo(7);
            assertThat(budgetValue("training_task", run.taskId(), "known", "CHAT"))
                    .isEqualTo(4);
            assertThat(budgetValue("training_execution", run.id(), "added", "CHAT"))
                    .isZero();
            assertThatThrownBy(() -> budget.reserve(run, chat(4, TrainingBudget.Attempt.NORMAL)))
                    .hasMessage("Training budget exhausted");
            assertThatThrownBy(() -> allowance.add(
                            1,
                            run.taskId(),
                            UUID.randomUUID(),
                            new TrainingAllowanceAdmission.Request(
                                    run.expectedStateVersion(), null, TrainingBudget.Resource.CHAT, Long.MAX_VALUE)))
                    .isInstanceOf(ArithmeticException.class);
            assertThatThrownBy(() -> allowance.add(
                            1,
                            run.taskId(),
                            UUID.randomUUID(),
                            new TrainingAllowanceAdmission.Request(
                                    run.expectedStateVersion(), null, TrainingBudget.Resource.CHAT, 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(budgetValue("training_task", run.taskId(), "added", "CHAT"))
                    .isEqualTo(7);
        }
    }

    @Test
    void localAdmissionLocksBeforeTaskAndDeletionSeesCommittedDependency() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor();
                var blocker = source.getConnection()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            KnowledgeBaseService bases = context.getBean(KnowledgeBaseService.class);
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("SELECT id FROM training_task WHERE id=11 FOR UPDATE");
                var accepted = pool.submit(() ->
                        admission.accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)));
                awaitBlocked("SELECT * FROM training_task WHERE id");
                var deletion = pool.submit(() -> assertBusy(bases, 3L));
                awaitBlocked("SELECT id FROM knowledge_base");
                blocker.commit();
                assertThat(accepted.get(10, java.util.concurrent.TimeUnit.SECONDS)
                                .execution()
                                .result())
                        .contains("\"requiresLocalAccess\"");
                deletion.get(10, java.util.concurrent.TimeUnit.SECONDS);
            } finally {
                blocker.rollback();
            }
        }
    }

    @Test
    void localCreationAndDeletionUseTheSamePostgresLock() throws Exception {
        seedTraining();
        jdbc.update("INSERT INTO knowledge_base(id,name,owner_user_id) VALUES (4,'other base',1)");
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor();
                var blocker = source.getConnection()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            KnowledgeBaseService bases = context.getBean(KnowledgeBaseService.class);
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("LOCK TABLE training_task IN SHARE MODE");
                UUID key = UUID.randomUUID();
                var created = pool.submit(() -> admission.create(1, key, localCreate(3L)));
                awaitBlocked("INSERT INTO training_task");
                var deletion = pool.submit(() -> assertBusy(bases, 3L));
                awaitBlocked("SELECT id FROM knowledge_base");
                blocker.commit();
                var accepted = created.get(10, java.util.concurrent.TimeUnit.SECONDS);
                deletion.get(10, java.util.concurrent.TimeUnit.SECONDS);
                context.getBean(TrainingCancellation.class)
                        .cancel(1, accepted.task().id(), accepted.execution().id());
                bases.delete(3L, 1L);
                assertThat(admission.create(1, key, localCreate(3L)).task().id())
                        .isEqualTo(accepted.task().id());
            } finally {
                blocker.rollback();
            }
            jdbc.update(
                    """
                    UPDATE training_task SET knowledge_base_id=4,knowledge_base_name='other base',
                        active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11
                    """);
            setCurrentQuestion(51, 1);
            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            java.util.List<java.util.concurrent.Future<?>> afterDelete = new java.util.ArrayList<>();
            transaction.executeWithoutResult(status -> {
                bases.delete(4L, 1L);
                var createLater = pool.submit(
                        () -> assertThatThrownBy(() -> admission.create(1, UUID.randomUUID(), localCreate(4L)))
                                .hasMessage("NOT_FOUND"));
                var answerLater = pool.submit(() -> assertThatThrownBy(() -> admission.accept(
                                1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)))
                        .hasMessage("NOT_FOUND"));
                awaitBlocked("SELECT id FROM knowledge_base");
                org.awaitility.Awaitility.await()
                        .atMost(java.time.Duration.ofSeconds(8))
                        .until(() -> blockedCount("SELECT id FROM knowledge_base") >= 2);
                afterDelete.add(createLater);
                afterDelete.add(answerLater);
            });
            for (var contender : afterDelete) {
                contender.get(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void localDependencyChangesPreserveHistoryAndFenceThePriorSnapshot() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor();
                var blocker = source.getConnection()) {
            KnowledgeBaseService bases = context.getBean(KnowledgeBaseService.class);
            TrainingExecution pending = context.getBean(TrainingAdmission.class)
                    .create(1, UUID.randomUUID(), localCreate(3L))
                    .execution();
            assertBusy(bases, 3L);
            for (String value : List.of("null", "\"false\"", "1", "{}")) {
                jdbc.update(
                        "UPDATE training_execution SET result=jsonb_set(result,'{requiresLocalAccess}',CAST(? AS jsonb)) WHERE id=?",
                        value,
                        pending.id());
                assertBusy(bases, 3L);
            }
            jdbc.update(
                    """
                    UPDATE training_execution SET actual_source_mode='GENERAL',result='{"schemaVersion":1,"sourceDependencies":[3],"events":[{"type":"history"}]}'
                    WHERE id=?
                    """,
                    pending.id());
            assertBusy(bases, 3L);
            TrainingExecution running = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            context.getBean(TrainingExecutionRepository.class)
                    .saveExecutionEvent(
                            1,
                            running.taskId(),
                            running.id(),
                            running.runVersion(),
                            """
                    {"schemaVersion":1,"requiresLocalAccess":false,"events":[{"type":"appended"}]}
                    """,
                            false);
            assertBusy(bases, 3L);
            TrainingLocalDependency dependencies = context.getBean(TrainingLocalDependency.class);
            TrainingExecution independent = dependencies
                    .update(running, TrainingLocalDependency.RemainingWork.INDEPENDENT_OF_LOCAL_CONTENT)
                    .orElseThrow();
            TrainingExecution activated;
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("SELECT id FROM training_task WHERE id=" + independent.taskId() + " FOR UPDATE");
                var increase = pool.submit(() -> dependencies
                        .update(independent, TrainingLocalDependency.RemainingWork.CONSUMES_LOCAL_CONTENT)
                        .orElseThrow());
                awaitBlocked("SELECT * FROM training_task WHERE id");
                var deletion = pool.submit(() -> assertBusy(bases, 3L));
                awaitBlocked("SELECT id FROM knowledge_base");
                blocker.commit();
                activated = increase.get(10, java.util.concurrent.TimeUnit.SECONDS);
                deletion.get(10, java.util.concurrent.TimeUnit.SECONDS);
            } finally {
                blocker.rollback();
            }
            TrainingExecution released = dependencies
                    .update(activated, TrainingLocalDependency.RemainingWork.INDEPENDENT_OF_LOCAL_CONTENT)
                    .orElseThrow();
            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            var afterDelete = transaction.execute(status -> {
                bases.delete(3L, 1L);
                var increase = pool.submit(() ->
                        dependencies.update(released, TrainingLocalDependency.RemainingWork.CONSUMES_LOCAL_CONTENT));
                awaitBlocked("SELECT id FROM knowledge_base");
                return increase;
            });
            assertThat(afterDelete.get(10, java.util.concurrent.TimeUnit.SECONDS))
                    .isEmpty();
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            assertThat(checkpoint.eligible(independent)).isFalse();
            assertThat(checkpoint.commit(running, new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                        throw new AssertionError("Stale LOCAL generation wrote a result");
                    })))
                    .isEmpty();
            TrainingExecution committed = checkpoint
                    .commit(
                            released,
                            new TrainingWorker.StepResult(
                                    "FINISHED",
                                    "{\"requiresLocalAccess\":true,\"events\":[],\"sourceDependencies\":[]}",
                                    true,
                                    task -> {}))
                    .orElseThrow();
            assertThat(committed.result()).contains("history", "appended", "sourceDependencies");
            assertThat(jdbc.queryForObject(
                            "SELECT result->'requiresLocalAccess' = 'false'::jsonb "
                                    + "AND result->'sourceDependencies' = '[3]'::jsonb FROM training_execution WHERE id=?",
                            Boolean.class,
                            committed.id()))
                    .isTrue();
        }
    }

    @Test
    void localClaimRecoveryRetryAndCancellationRespectSourceLifetime() throws Exception {
        seedTraining();
        jdbc.update("INSERT INTO knowledge_base(id,name,owner_user_id) VALUES (4,'recovery',1),(5,'cancel',1)");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution pending =
                    admission.create(1, UUID.randomUUID(), localCreate(3L)).execution();
            // 模拟已有来源被标记失效的遗留执行，绕过删除服务只用于构造故障数据。
            jdbc.update("UPDATE knowledge_base SET deleted_at=now() WHERE id=3");
            assertThat(queue.claim(pending.id(), TEST_NODE_SUPPORT)).isEmpty();
            assertThat(executions.findExecution(1, pending.id()).orElseThrow().errorCode())
                    .isEqualTo("LOCAL_SOURCE_UNAVAILABLE");

            TrainingExecution next =
                    admission.create(1, UUID.randomUUID(), localCreate(4L)).execution();
            TrainingExecution running =
                    queue.claim(next.id(), TEST_NODE_SUPPORT).orElseThrow();
            jdbc.update("UPDATE knowledge_base SET deleted_at=now() WHERE id=4");
            assertThatThrownBy(() -> context.getBean(TrainingCallBudget.class)
                            .reserve(running, chat(1, TrainingBudget.Attempt.NORMAL)))
                    .isInstanceOf(java.util.concurrent.CancellationException.class);
            assertThat(context.getBean(TrainingCheckpoint.class)
                            .commit(running, new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                                throw new AssertionError("Missing source reached the business writer");
                            })))
                    .isEmpty();
            jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", running.id());
            assertThat(context.getBean(TrainingRecovery.class).recover(running.id(), TEST_NODE_SUPPORT))
                    .isEmpty();
            assertThat(executions.findExecution(1, running.id()).orElseThrow().errorCode())
                    .isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(
                                    1,
                                    running.taskId(),
                                    UUID.randomUUID(),
                                    new TrainingRetry.Request(running.id(), running.expectedStateVersion())))
                    .hasMessage("INELIGIBLE");

            TrainingExecution cancel = queue.claim(
                            admission
                                    .create(1, UUID.randomUUID(), localCreate(5L))
                                    .execution()
                                    .id(),
                            TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, cancel.taskId(), cancel.id());
            assertBusy(context.getBean(KnowledgeBaseService.class), 5L);
            cancellation.acknowledge(cancel);
            context.getBean(KnowledgeBaseService.class).delete(5L, 1L);
        }
    }

    private void setCurrentQuestion(long turn, long interaction) {
        addTurn(turn, interaction);
        jdbc.update(
                "UPDATE training_task SET current_turn_id=?,last_interaction_sequence=? WHERE id=11",
                turn,
                interaction);
    }

    private static TrainingAdmission.Command answerCommand(TrainingAdmission.Action action, long turn, long version) {
        return new TrainingAdmission.Command(action, 11, turn, version, "answer", null, false, null, null);
    }

    private static TrainingAdmission.Create localCreate(long id) {
        return new TrainingAdmission.Create("local", null, "AUTO", null, null, "LOCAL", id, "GOOD");
    }

    private void awaitBlocked(String sql) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(8))
                .until(() -> blockedCount(sql) > 0);
    }

    private int blockedCount(String sql) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM pg_stat_activity WHERE query LIKE ? "
                        + "AND cardinality(pg_blocking_pids(pid)) > 0",
                Integer.class,
                "%" + sql + "%");
    }

    private static void assertBusy(KnowledgeBaseService bases, long id) {
        assertThatThrownBy(() -> bases.delete(id, 1L))
                .isInstanceOfSatisfying(
                        com.lnjecit.knowledge.assistant.common.error.BusinessException.class,
                        ex -> assertThat(ex.getErrorCode())
                                .isEqualTo(
                                        com.lnjecit.knowledge.assistant.common.error.CommonErrorCode
                                                .KNOWLEDGE_BASE_BUSY));
    }

    @Test
    void productionWorkerWithoutNodeLeavesPendingUnclaimedAndStillExpiresIt() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingWorker worker = context.getBean(TrainingWorker.class);
            assertThat(worker.available()).isFalse();
            assertThat(context.getBeansOfType(TrainingWorker.Node.class)).isEmpty();
            TrainingExecution pending = context.getBean(TrainingAdmission.class)
                    .create(1, UUID.randomUUID(), localCreate(3L))
                    .execution();
            context.getBean(TrainingPendingScan.class).scan();
            var executions = context.getBean(TrainingExecutionRepository.class);
            assertThat(executions.findExecution(1, pending.id()).orElseThrow().runVersion())
                    .isZero();
            jdbc.update(
                    "UPDATE training_execution SET created_at=clock_timestamp()-interval '121 seconds' WHERE id=?",
                    pending.id());
            context.getBean(TrainingPendingScan.class).scan();
            TrainingExecution expired =
                    executions.findExecution(1, pending.id()).orElseThrow();
            assertThat(expired.errorCode()).isEqualTo("QUEUE_TIMEOUT");
            assertThat(expired.runVersion()).isZero();
        }
    }

    @Test
    void productionWorkerUsesBudgetedCallsAndOnlyClaimsSupportedSteps() throws Exception {
        seedTraining();
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.Semaphore unsupported = new java.util.concurrent.Semaphore(0);
        TrainingWorker.Node node = new TrainingWorker.Node() {
            @Override
            public boolean supports(String action, String step) {
                boolean supported = "GENERATE_PLAN".equals(action) && "GENERATE_PLAN".equals(step);
                if (!supported) {
                    unsupported.release();
                }
                return supported;
            }

            @Override
            public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
                context.updateLocalDependency(TrainingLocalDependency.RemainingWork.INDEPENDENT_OF_LOCAL_CONTENT);
                TrainingExecution run = context.generation();
                assertThat(context.call(chat(1, TrainingBudget.Attempt.NORMAL), timeout -> {
                            assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                                    .isOne();
                            sends.incrementAndGet();
                            return new TrainingBudgetedCall.Result<>("stub", TrainingBudget.Outcome.KNOWN, usage(8, 2));
                        }))
                        .contains("stub");
                assertThat(context.call(chat(1, TrainingBudget.Attempt.NORMAL), timeout -> {
                            throw new AssertionError("Repeated budget identity reached the Stub");
                        }))
                        .isEmpty();
                return new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {});
            }
        };
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, node)) {
            assertThat(context.getBean(TrainingWorker.class).available()).isTrue();
            TrainingExecution pending = context.getBean(TrainingAdmission.class)
                    .create(1, UUID.randomUUID(), localCreate(3L))
                    .execution();
            var executions = context.getBean(TrainingExecutionRepository.class);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(10))
                    .until(() -> executions
                                    .findExecution(1, pending.id())
                                    .orElseThrow()
                                    .status()
                            == TrainingExecutionStatus.SUCCESS);
            assertThat(sends.get()).isOne();
            assertThat(budgetValue("training_task", pending.taskId(), "known", "TOKENS"))
                    .isEqualTo(10);
            assertThat(jdbc.queryForObject(
                            "SELECT result->>'localDependencyRevision' FROM training_execution WHERE id=?",
                            String.class,
                            pending.id()))
                    .isEqualTo("1");

            // 该续步属于本节点认识的动作，但没有注册过该步骤的处理能力。
            addExecution(41, 12, "PENDING");
            jdbc.update(
                    "UPDATE training_execution SET action='GENERATE_PLAN',current_step='UNIMPLEMENTED' WHERE id=41");
            context.getBean(TrainingPendingScan.class).scan();
            assertThat(unsupported.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isTrue();
            TrainingExecution historical = context.getBean(TrainingPendingQueue.class)
                    .claim(41, TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(historical.runVersion()).isOne();
            jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=41");
            context.getBean(TrainingMaintenanceScan.class).scan();
            assertThat(unsupported.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isTrue();
            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(DataSourceTransactionManager.class));
            TrainingExecution unchanged = transaction.execute(status -> {
                context.getBean(TrainingTaskRepository.class).lockOwned(1, 12).orElseThrow();
                return executions.lockOwned(1, 12, 41).orElseThrow();
            });
            assertThat(unchanged.runVersion()).isEqualTo(historical.runVersion());
            assertThat(unchanged.recoveryCount()).isZero();
            assertThat(sends.get()).isOne();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "CANCELLED", "BUDGET_EXHAUSTED"})
    void firstReportCanBeExplicitlyRegeneratedAfterOriginalChainEnds(String scenario) throws Exception {
        boolean cancel = "CANCELLED".equals(scenario);
        boolean exhausted = "BUDGET_EXHAUSTED".equals(scenario);
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution donor = budgetRun(context);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, donor.taskId(), donor.id());
            cancellation.acknowledge(donor);
            jdbc.update("UPDATE training_plan SET status='CONFIRMED', confirmed_at=clock_timestamp() WHERE task_id=11");
            jdbc.update(
                    """
                    UPDATE training_task SET source_mode='GENERAL', knowledge_base_id=NULL, knowledge_base_name=NULL,
                        active_plan_version=1, current_module_id=21, current_point_id=31, outcome_version=3,
                        budget=(SELECT budget FROM training_task WHERE id=?) WHERE id=11
                    """,
                    donor.taskId());
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingExecution first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            TrainingExecution oldRun =
                    queue.claim(first.id(), TEST_NODE_SUPPORT).orElseThrow();
            TrainingBudget.Call reportCall = new TrainingBudget.Call(
                    TrainingBudget.Resource.CHAT,
                    TrainingBudget.Node.REPORTING,
                    TrainingBudget.Attempt.NORMAL,
                    1,
                    100,
                    50);
            budget.settle(
                    oldRun,
                    budget.reserve(oldRun, reportCall).orElseThrow(),
                    TrainingBudget.Outcome.KNOWN,
                    usage(8, 2));
            for (int sequence = 2; sequence <= (exhausted ? 4 : 2); sequence++) {
                budget.reserve(
                                oldRun,
                                new TrainingBudget.Call(
                                        TrainingBudget.Resource.CHAT,
                                        TrainingBudget.Node.REPORTING,
                                        TrainingBudget.Attempt.NORMAL,
                                        sequence,
                                        100,
                                        50))
                        .orElseThrow();
            }
            if (cancel) {
                cancellation.cancel(1, 11, first.id());
                cancellation.acknowledge(oldRun);
            } else {
                worker(context, row -> {
                            throw new IllegalStateException("first report failed");
                        })
                        .execute(oldRun);
            }
            UUID requestId = UUID.randomUUID();
            TrainingReportCheckpoint.Request restart =
                    new TrainingReportCheckpoint.Request(TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 1, null);
            if (!exhausted) {
                assertThatThrownBy(() -> reports.admit(1, 11, requestId, restart))
                        .hasMessage("INELIGIBLE");
                jdbc.update(
                        """
                        UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',
                            run_deadline_at=clock_timestamp()-interval '2 seconds' WHERE id=?
                        """,
                        first.id());
            }
            TrainingExecution expired = executions.findExecution(1, first.id()).orElseThrow();
            assertThat(expired.status())
                    .isEqualTo(cancel ? TrainingExecutionStatus.CANCELLED : TrainingExecutionStatus.FAILED);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 1)))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_task SET outcome_version=4 WHERE id=11");
            assertThatThrownBy(() -> reports.admit(1, 11, requestId, restart)).hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_task SET outcome_version=3 WHERE id=11");
            TrainingExecution other = budgetRun(context);
            assertThatThrownBy(() -> reports.admit(1, 11, requestId, restart)).hasMessage("OWNER_BUSY");
            cancellation.cancel(1, other.taskId(), other.id());
            cancellation.acknowledge(other);
            String taskBudget = jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=11", String.class);
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','299') WHERE id=11");
            assertThatThrownBy(() -> reports.admit(1, 11, requestId, restart)).hasMessage("Training budget exhausted");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", taskBudget);

            TrainingExecution next;
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
                Callable<TrainingExecution> submit = () -> {
                    barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    return reports.admit(1, 11, requestId, restart);
                };
                var left = pool.submit(submit);
                var right = pool.submit(submit);
                next = left.get(15, java.util.concurrent.TimeUnit.SECONDS);
                assertThat(right.get(15, java.util.concurrent.TimeUnit.SECONDS).id())
                        .isEqualTo(next.id());
            }
            assertThatThrownBy(() -> reports.admit(1, 11, UUID.randomUUID(), restart))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            requestId,
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 2, null)))
                    .hasMessage("REQUEST_CONFLICT");
            assertThat(next.deadlineAt()).isAfter(first.deadlineAt());
            assertThat(next.retryOfExecutionId()).isNull();
            assertThat(budgetValue("training_execution", next.id(), "known", "CHAT"))
                    .isZero();
            assertThat(budgetValue("training_execution", next.id(), "unknown", "CHAT"))
                    .isZero();
            assertThat(executions.findExecution(1, first.id())).contains(expired);
            assertThat(budgetValue("training_task", 11, "known", "TOKENS")).isEqualTo(10);
            assertThat(budgetValue("training_task", 11, "unknown", "TOKENS")).isEqualTo(exhausted ? 450 : 150);
            TrainingReport report = new TrainingReport(
                    11L,
                    1,
                    1,
                    3L,
                    "EARLY_FINISH",
                    "FULL",
                    "{\"schemaVersion\":1}",
                    "{\"schemaVersion\":1}",
                    null,
                    executions.databaseTime());
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            assertThat(checkpoint.commit(oldRun, reports.result(oldRun, report)))
                    .isEmpty();
            checkpoint.fail(oldRun, "LATE");
            assertThat(executions.findExecution(1, first.id())).contains(expired);
            TrainingExecution run = queue.claim(next.id(), TEST_NODE_SUPPORT).orElseThrow();
            worker(context, row -> reports.result(row, report)).execute(run);
            assertThat(context.getBean(TrainingReportRepository.class).findReport(1, 11L))
                    .hasValueSatisfying(
                            saved -> assertThat(saved.sourceOutcomeVersion()).isEqualTo(3L));
            assertThat(context.getBean(TrainingTaskRepository.class).findTask(1, 11L))
                    .hasValueSatisfying(task -> assertThat(task.status()).isEqualTo(TrainingTaskStatus.COMPLETED));
            assertThat(executions.findExecution(1, next.id()))
                    .hasValueSatisfying(row -> assertThat(row.status()).isEqualTo(TrainingExecutionStatus.SUCCESS));
            assertThat(reports.admit(1, 11, requestId, restart).id()).isEqualTo(next.id());
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 2, null)))
                    .hasMessage("INELIGIBLE");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retryNeverFallsBackToSupersededFreeText(boolean expireLatest) throws Exception {
        seedTraining();
        jdbc.update("UPDATE training_plan SET status='CONFIRMED', confirmed_at=clock_timestamp() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecution first = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            cancellation.cancel(1, 11, first.id());
            TrainingExecution latest = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    51L,
                                    0,
                                    "new text",
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            cancellation.cancel(1, 11, latest.id());
            if (expireLatest) {
                jdbc.update("UPDATE training_execution SET deadline_at=clock_timestamp() WHERE id=?", latest.id());
            }
            UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
            context.getBean(TrainingAllowanceAdmission.class)
                    .add(1, 11, UUID.randomUUID(), new TrainingAllowanceAdmission.Request(0, point, null, 2));
            long count = jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                    .isEqualTo(count);
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            cancellation.pause(1, 11, 0);
            assertThatThrownBy(() -> cancellation.resumeAndRetry(1, 11, 1, UUID.randomUUID(), first.id()))
                    .hasMessage("INELIGIBLE");
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isOne();
            if (expireLatest) {
                assertThatThrownBy(() -> cancellation.resumeAndRetry(1, 11, 1, UUID.randomUUID(), latest.id()))
                        .hasMessage("INELIGIBLE");
                cancellation.resume(1, 11, 1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                        .isEqualTo(count);
            } else {
                UUID key = UUID.randomUUID();
                TrainingExecution next = cancellation.resumeAndRetry(1, 11, 1, key, latest.id());
                assertThat(next.retryOfExecutionId()).isEqualTo(latest.id());
                assertThat(cancellation
                                .resumeAndRetry(1, 11, 1, key, latest.id())
                                .id())
                        .isEqualTo(next.id());
                cancellation.cancel(1, 11, next.id());
                assertThatThrownBy(
                                () -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(latest.id(), 2)))
                        .hasMessage("INELIGIBLE");
                TrainingExecution nextRetry =
                        retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(next.id(), 2));
                assertThat(nextRetry.retryOfExecutionId()).isEqualTo(next.id());
            }
        }
    }

    @Test
    void pendingAndRecoveryScansCrossUnsupportedBatches() throws Exception {
        seedTraining();
        seedUnsupportedScanBatch();
        var started = new java.util.concurrent.CountDownLatch(2);
        var release = new java.util.concurrent.CountDownLatch(1);
        var observed = new java.util.concurrent.ConcurrentLinkedQueue<TrainingExecution>();
        TrainingDispatch.Worker node = new TrainingDispatch.Worker() {
            @Override
            public boolean supports(TrainingExecution row) {
                return "GENERATE_PLAN".equals(row.currentStep());
            }

            @Override
            public void execute(TrainingExecution row) {
                observed.add(row);
                if (row.ownerUserId() >= 201 && row.ownerUserId() <= 210) {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        };
        try (AnnotationConfigApplicationContext context = repositoryContext(node)) {
            try {
                TrainingAdmission admission = context.getBean(TrainingAdmission.class);
                TrainingAdmission.Create request =
                        new TrainingAdmission.Create("dispatch", null, "AUTO", null, null, "GENERAL", null, "GOOD");
                for (long owner = 201; owner <= 210; owner++) {
                    admission.create(owner, UUID.randomUUID(), request);
                }
                assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                TrainingExecution tail =
                        admission.create(211, UUID.randomUUID(), request).execution();
                var pool = (java.util.concurrent.ThreadPoolExecutor)
                        org.springframework.test.util.ReflectionTestUtils.getField(
                                context.getBean(TrainingDispatch.class), "pool");
                assertThat(pool.getQueue()).hasSize(8);
                assertThat(readExecution(context, tail.id(), 211).status()).isEqualTo(TrainingExecutionStatus.PENDING);
                release.countDown();
                awaitTrainingPoolIdle(pool);
                assertThat(observed).hasSize(10);

                TrainingPendingScan pending = context.getBean(TrainingPendingScan.class);
                pending.scan();
                awaitTrainingPoolIdle(pool);
                assertThat(readExecution(context, tail.id(), 211).runVersion()).isZero();
                pending.scan();
                awaitTrainingPoolIdle(pool);
                pending.scan();
                awaitTrainingPoolIdle(pool);
                assertThat(readExecution(context, tail.id(), 211).runVersion()).isOne();
                assertThat(observed.stream()
                                .filter(row -> row.id().equals(tail.id()))
                                .count())
                        .isOne();
                assertThat(jdbc.queryForObject(
                                """
                        SELECT count(*) FROM training_execution WHERE owner_user_id BETWEEN 101 AND 133
                        AND status='PENDING' AND run_version=0
                        """,
                                Long.class))
                        .isEqualTo(33L);
                jdbc.update(
                        """
                        UPDATE training_execution SET created_at=clock_timestamp()-interval '121 seconds'
                        WHERE owner_user_id BETWEEN 101 AND 133
                        """);
                pending.scan();
                awaitTrainingPoolIdle(pool);
                pending.scan();
                awaitTrainingPoolIdle(pool);
                assertThat(jdbc.queryForObject(
                                """
                        SELECT count(*) FROM training_execution WHERE owner_user_id BETWEEN 101 AND 133
                        AND status='FAILED' AND error_code='QUEUE_TIMEOUT'
                        """,
                                Long.class))
                        .isEqualTo(33L);

                // 使用同一批独立用户构造历史运行行。按创建时间排序，受支持的恢复排在第二页。
                jdbc.update(
                        """
                        UPDATE training_execution SET status='RUNNING', run_version=1,
                            deadline_at=clock_timestamp()+interval '60 seconds',
                            run_deadline_at=clock_timestamp()-interval '1 second'
                        WHERE owner_user_id BETWEEN 101 AND 133 OR owner_user_id=211
                        """);
                jdbc.update(
                        """
                        UPDATE training_execution SET status='CANCEL_REQUESTED',
                            cancel_requested_at=clock_timestamp()-interval '61 seconds'
                        WHERE owner_user_id=210
                        """);
                TrainingMaintenanceScan maintenance = context.getBean(TrainingMaintenanceScan.class);
                maintenance.scan();
                awaitTrainingPoolIdle(pool);
                assertThat(readExecution(context, tail.id(), 211).runVersion()).isOne();
                maintenance.scan();
                awaitTrainingPoolIdle(pool);
                assertThat(readExecution(context, tail.id(), 211).runVersion()).isEqualTo(2);
                assertThat(readExecution(context, tail.id(), 211).recoveryCount())
                        .isOne();
                assertThat(jdbc.queryForObject(
                                """
                        SELECT count(*) FROM training_execution WHERE owner_user_id BETWEEN 101 AND 133
                        AND status='RUNNING' AND run_version=1 AND recovery_count=0
                        """,
                                Long.class))
                        .isEqualTo(33L);
                assertThat(jdbc.queryForObject(
                                "SELECT status FROM training_execution WHERE owner_user_id=210", String.class))
                        .isEqualTo("CANCELLED");
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void terminalMaintenanceConvergesWithoutRegisteredNode() throws Exception {
        seedTraining();
        jdbc.update("UPDATE training_task SET owner_user_id=2 WHERE id=12");
        addExecution(41, 11, "CANCEL_REQUESTED");
        addExecution(42, 12, 2, "RUNNING");
        jdbc.update(
                """
                UPDATE training_execution SET run_version=1, deadline_at=clock_timestamp()-interval '1 second',
                    run_deadline_at=clock_timestamp()-interval '2 seconds',
                    cancel_requested_at=CASE WHEN id=41 THEN clock_timestamp()-interval '61 seconds' END
                WHERE id IN (41,42)
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            assertThat(context.getBean(TrainingWorker.class).available()).isFalse();
            context.getBean(TrainingMaintenanceScan.class).scan();
            assertThat(readExecution(context, 41, 1).status()).isEqualTo(TrainingExecutionStatus.CANCELLED);
            assertThat(readExecution(context, 42, 2).errorCode()).isEqualTo("DEADLINE_EXCEEDED");
            assertThat(readExecution(context, 42, 2).status()).isEqualTo(TrainingExecutionStatus.FAILED);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scanRetriesItsOwnRejectedOfferBeforeWrapping(boolean recovering) throws Exception {
        seedTraining();
        seedUnsupportedScanBatch(200);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        var observed = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
        TrainingDispatch.Worker node = new TrainingDispatch.Worker() {
            @Override
            public boolean supports(TrainingExecution row) {
                return "GENERATE_PLAN".equals(row.currentStep());
            }

            @Override
            public void execute(TrainingExecution row) {
                observed.add(row.id());
                if (row.ownerUserId() >= 201 && row.ownerUserId() <= 210) {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        };
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(TrainingDispatch.class);
        var events = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try (AnnotationConfigApplicationContext context = repositoryContext(node)) {
            try {
                TrainingAdmission admission = context.getBean(TrainingAdmission.class);
                TrainingAdmission.Create request =
                        new TrainingAdmission.Create("dispatch", null, "AUTO", null, null, "GENERAL", null, "GOOD");
                for (long owner = 201; owner <= 210; owner++) {
                    admission.create(owner, UUID.randomUUID(), request);
                }
                assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                var pool = (java.util.concurrent.ThreadPoolExecutor)
                        org.springframework.test.util.ReflectionTestUtils.getField(
                                context.getBean(TrainingDispatch.class), "pool");
                assertThat(pool.getQueue()).hasSize(8);

                jdbc.update("UPDATE training_execution SET current_step='GENERATE_PLAN' WHERE id IN (102,200)");
                if (recovering) {
                    jdbc.update(
                            """
                            UPDATE training_execution SET status='RUNNING', run_version=1,
                                run_deadline_at=clock_timestamp()-interval '1 second'
                            WHERE id BETWEEN 101 AND 200
                            """);
                    jdbc.update(
                            "UPDATE training_execution SET deadline_at=clock_timestamp()+interval '40 seconds' WHERE id=102");
                }
                jdbc.update(
                        """
                        UPDATE training_execution SET status='CANCEL_REQUESTED', run_version=1,
                            cancel_requested_at=clock_timestamp()-interval '61 seconds'
                        WHERE id=198
                        """);
                jdbc.update(
                        "UPDATE training_execution SET created_at=clock_timestamp()-interval '121 seconds' WHERE id=199");
                jdbc.update(
                        """
                        UPDATE training_execution SET created_at=clock_timestamp()-interval '110 seconds'
                            + (id-101)*interval '1 second' WHERE id IN (101,102)
                        """);
                if (recovering) {
                    jdbc.update(
                            """
                            UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',
                                run_deadline_at=clock_timestamp()-interval '2 seconds' WHERE id=199
                            """);
                }
                TrainingExecution before = readExecution(context, 102, 102);
                Runnable scan = recovering
                        ? context.getBean(TrainingMaintenanceScan.class)::scan
                        : context.getBean(TrainingPendingScan.class)::scan;
                scan.run();
                assertThat(events.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                        .contains("executionId=102, type=RejectedExecutionException"));
                assertThat(readExecution(context, 102, 102)).isEqualTo(before);
                TrainingExecution expired = readExecution(context, 199, 199);
                assertThat(expired.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                assertThat(expired.errorCode()).isEqualTo(recovering ? "DEADLINE_EXCEEDED" : "QUEUE_TIMEOUT");
                if (recovering) {
                    assertThat(readExecution(context, 198, 198).status()).isEqualTo(TrainingExecutionStatus.CANCELLED);
                }

                release.countDown();
                awaitTrainingPoolIdle(pool);
                // 手动触发下一扫描周期。此时距游标尾部仍有多个生产批次。
                scan.run();
                awaitTrainingPoolIdle(pool);
                TrainingExecution claimed = readExecution(context, 102, 102);
                assertThat(claimed.runVersion()).isEqualTo(before.runVersion() + 1);
                assertThat(claimed.recoveryCount()).isEqualTo(recovering ? 1 : 0);
                assertThat(claimed.deadlineAt()).isEqualTo(before.deadlineAt());
                if (recovering) {
                    assertThat(claimed.runDeadlineAt()).isAfter(before.runDeadlineAt());
                    assertThat(context.getBean(TrainingCheckpoint.class)
                                    .commit(before, new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                                        throw new AssertionError("旧代次不得写回");
                                    })))
                            .isEmpty();
                }
                for (int page = 0; page < 5; page++) {
                    scan.run();
                    awaitTrainingPoolIdle(pool);
                }
                assertThat(observed.stream().filter(id -> id == 102L).count()).isOne();
                assertThat(observed.stream().filter(id -> id == 200L).count()).isOne();
                assertThat(readExecution(context, 101, 101).runVersion()).isEqualTo(recovering ? 1L : 0L);
            } finally {
                release.countDown();
            }
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    private void seedUnsupportedScanBatch() {
        seedUnsupportedScanBatch(133);
    }

    private void seedUnsupportedScanBatch(int lastOwner) {
        jdbc.update(
                """
                INSERT INTO app_user(id, username, password_hash, status)
                SELECT id, 'scan-' || id, 'fixture', 'ACTIVE' FROM generate_series(101,211) id
                """);
        jdbc.update(
                """
                INSERT INTO training_task(id,owner_user_id,topic,source_mode,status,create_request_id,
                    create_request_fingerprint,initial_knowledge_level,budget)
                SELECT id,id,'scan','GENERAL','PLANNING',gen_random_uuid(),'fixture','AUTO','{"schemaVersion":1}'
                FROM generate_series(101,?) id
                """,
                lastOwner);
        jdbc.update(
                """
                INSERT INTO training_execution(id,task_id,owner_user_id,request_id,request_fingerprint,
                    action,status,expected_state_version,current_step,input,budget,created_at,deadline_at)
                SELECT id,id,id,gen_random_uuid(),'fixture','GENERATE_PLAN','PENDING',0,'UNIMPLEMENTED',
                    '{"schemaVersion":1}','{"schemaVersion":1}',clock_timestamp()-interval '2 seconds',
                    clock_timestamp()+interval '10 minutes'
                FROM generate_series(101,?) id
                """,
                lastOwner);
    }

    private TrainingExecution readExecution(AnnotationConfigApplicationContext context, long id, long owner) {
        return context.getBean(TrainingExecutionRepository.class)
                .findExecution(owner, id)
                .orElseThrow();
    }

    private void awaitTrainingPoolIdle(java.util.concurrent.ThreadPoolExecutor pool) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(15))
                .until(() -> pool.getActiveCount() == 0 && pool.getQueue().isEmpty());
    }

    private void seedTraining() {
        Flyway.configure().dataSource(source).load().migrate();
        seedTrainingRows();
    }

    private void seedTrainingRows() {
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
        return addExecution(id, task, 1, status);
    }

    private UUID addExecution(long id, long task, long owner, String status) {
        UUID request = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_execution(id,task_id,owner_user_id,request_id,request_fingerprint,
                    action,status,expected_state_version,current_step,input,budget,deadline_at)
                VALUES (?,?,?,?,'fingerprint','ANSWER',?,0,'ASSESS','{"schemaVersion":1,"originalVersion":0}',
                    '{"schemaVersion":1}',now() + interval '1 minute')
                """,
                id,
                task,
                owner,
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
        Configuration configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("training", transactions, source));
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
        return new MybatisSqlSessionFactoryBuilder().build(configuration);
    }
}
