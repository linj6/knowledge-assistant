package com.lnjecit.knowledge.assistant.training;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.lnjecit.knowledge.assistant.infrastructure.ai.DashScopeReranker;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.Reranker;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.embedding.QueryEmbeddingService;
import com.lnjecit.knowledge.assistant.retrieval.fusion.RrfFusionService;
import com.lnjecit.knowledge.assistant.retrieval.keyword.KeywordChunkRepository;
import com.lnjecit.knowledge.assistant.retrieval.keyword.KeywordRetriever;
import com.lnjecit.knowledge.assistant.retrieval.keyword.KeywordSearchRepository;
import com.lnjecit.knowledge.assistant.retrieval.rerank.RerankService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotRepository;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.vector.VectorRetriever;
import com.lnjecit.knowledge.assistant.retrieval.vector.VectorSearchRepository;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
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
import com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview;
import com.lnjecit.knowledge.assistant.training.service.TrainingLocalContext;
import com.lnjecit.knowledge.assistant.training.service.TrainingModelGateway;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanCheckpoint;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanService;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanningNode;
import com.lnjecit.knowledge.assistant.training.service.TrainingQuestioningNode;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assistanceDeliveryAndQualificationFreezeUseCommittedInteractionOrder(boolean expose) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingAnswerQualification qualification = context.getBean(TrainingAnswerQualification.class);
            TrainingAnswerQualification.Qualification expected = expose
                    ? TrainingAnswerQualification.Qualification.ANSWER_EXPOSED
                    : TrainingAnswerQualification.Qualification.ASSISTED;
            for (TrainingAnswerQualification.DeliveredContent kind : List.of(
                    TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION,
                    expose
                            ? TrainingAnswerQualification.DeliveredContent.COMPLETE_ANSWER
                            : TrainingAnswerQualification.DeliveredContent.HINT,
                    TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION)) {
                TrainingExecution pending = TrainingInternalAssembly.accept(
                                admission,
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                        .execution();
                TrainingExecution run =
                        queue.claim(pending.id(), TEST_NODE_SUPPORT).orElseThrow();
                boolean auxiliary = kind != TrainingAnswerQualification.DeliveredContent.QUESTION_CLARIFICATION;
                // 已交付辅助事实后仍需模拟合法运行中的后继，才能验证失败或取消保留既有成果。
                String continuation = auxiliary
                        ? """
                        {"continuationSchemaVersion":2,"continuation":{"planVersion":1,"moduleId":21,"pointId":31,"turnId":51},
                         "decisionContinuation":{"schemaVersion":1,"status":"PENDING","action":"EXPLAIN","focus":"remaining explanation"}}
                        """
                        : "{}";
                TrainingExecution committed = TrainingInternalAssembly.deliver(
                                checkpoint,
                                run,
                                new TrainingWorker.StepResult(
                                        auxiliary ? "EXPLAINING" : "FINISHED", continuation, !auxiliary, task -> {}),
                                kind)
                        .orElseThrow();
                if (auxiliary) {
                    if (expose) {
                        context.getBean(TrainingCancellation.class).cancel(1, 11, committed.id());
                        context.getBean(TrainingCancellation.class).acknowledge(committed);
                    } else checkpoint.fail(committed, "TEST_FAILURE");
                    assertThat(executions
                                    .findExecution(1, committed.id())
                                    .orElseThrow()
                                    .status())
                            .isEqualTo(expose ? TrainingExecutionStatus.CANCELLED : TrainingExecutionStatus.FAILED);
                    assertThat(TrainingInternalAssembly.deliver(
                                    checkpoint,
                                    run,
                                    new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}),
                                    TrainingAnswerQualification.DeliveredContent.COMPLETE_ANSWER))
                            .isEmpty();
                }
            }
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            assertThatThrownBy(() -> executions.saveExecutionEvent(
                            1,
                            11,
                            pending.id(),
                            pending.runVersion(),
                            "{\"schemaVersion\":1,\"events\":[{\"type\":\"ASSISTANCE\",\"schemaVersion\":2,\"turnId\":\"51\",\"deliveryRunVersion\":1,\"impact\":\"FULL\",\"contentKind\":\"COMPLETE_ANSWER\",\"content\":\"uncommitted\"}]}",
                            false))
                    .isInstanceOf(IllegalStateException.class);
            TrainingExecution run = queue.claim(pending.id(), TEST_NODE_SUPPORT).orElseThrow();
            jdbc.execute("ALTER TABLE training_execution ADD CONSTRAINT reject_delivery CHECK (id != " + run.id()
                    + " OR NOT (result ? 'events'))");
            assertThatThrownBy(() -> TrainingInternalAssembly.deliver(
                            checkpoint,
                            run,
                            new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}),
                            TrainingAnswerQualification.DeliveredContent.COMPLETE_ANSWER))
                    .isInstanceOf(DataIntegrityViolationException.class);
            jdbc.execute("ALTER TABLE training_execution DROP CONSTRAINT reject_delivery");
            checkpoint.fail(run, "TEST_FAILURE");
            assertThat(executions.findExecution(1, run.id()).orElseThrow().result())
                    .doesNotContain("ASSISTANCE");
            TrainingAdmission.Accepted accepted = TrainingInternalAssembly.accept(
                    admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0));
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            assertThat(accepted.task().outcomeVersion()).isOne();
            assertThat(answer.answerInteractionSequence()).isEqualTo(5);
            assertThatThrownBy(() -> qualification.resolve(2, answer))
                    .hasMessage("INVALID_TRAINING_ANSWER_QUALIFICATION");
            assertThat(qualification.resolve(1, answer))
                    .isEqualTo(new TrainingAnswerQualification.Resolved(
                            TrainingAnswerQualification.Resolution.SNAPSHOT, expected));
            // Fixture-only historical records. No production migration or repair of snapshots.
            String frozen = answer.answerSnapshot();
            TrainingExecution answeredRun =
                    queue.claim(accepted.execution().id(), TEST_NODE_SUPPORT).orElseThrow();
            TrainingInternalAssembly.deliver(
                            checkpoint,
                            answeredRun,
                            new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}),
                            TrainingAnswerQualification.DeliveredContent.COMPLETE_ANSWER)
                    .orElseThrow();
            assertThat(turns.findTurn(1, 51L).orElseThrow().answerSnapshot()).isEqualTo(frozen);
            jdbc.update("UPDATE knowledge_base SET deleted_at=clock_timestamp() WHERE id=3");
            assertThat(qualification
                            .resolve(1, turns.findTurn(1, 51L).orElseThrow())
                            .qualification())
                    .isEqualTo(expected);
            jdbc.update(
                    "UPDATE training_turn SET answer_snapshot=CAST(? AS jsonb) WHERE id=51",
                    "{\"schemaVersion\":1,\"mode\":\"HINT\",\"auxiliaryEventSequences\":[2,3,4]}");
            assertThat(qualification
                            .resolve(1, turns.findTurn(1, 51L).orElseThrow())
                            .resolution())
                    .isEqualTo(TrainingAnswerQualification.Resolution.LEGACY_UNKNOWN);
            jdbc.update(
                    "UPDATE training_turn SET answer_snapshot=CAST(? AS jsonb) WHERE id=51",
                    "{\"schemaVersion\":1,\"mode\":\"arbitrary\"}");
            assertThat(qualification
                            .resolve(1, turns.findTurn(1, 51L).orElseThrow())
                            .resolution())
                    .isEqualTo(TrainingAnswerQualification.Resolution.LEGACY_UNKNOWN);
            jdbc.update(
                    "UPDATE training_turn SET answer_snapshot=jsonb_set(CAST(? AS jsonb),'{qualification}','null') WHERE id=51",
                    frozen);
            assertThatThrownBy(() ->
                            qualification.resolve(1, turns.findTurn(1, 51L).orElseThrow()))
                    .hasMessage("INVALID_TRAINING_ANSWER_QUALIFICATION");
        }
    }

    @Test
    void freeTextAnswerRollbackAndCancelledGenerationPreserveOriginalWaitingQuestion() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingFreeTextAnswer answer = context.getBean(TrainingFreeTextAnswer.class);
            jdbc.execute("ALTER TABLE training_turn ADD CONSTRAINT reject_t2 CHECK (status != 'ANSWERED')");
            assertThatThrownBy(() -> answer.acceptRecognizedAnswer(generation))
                    .isInstanceOf(DataIntegrityViolationException.class);
            jdbc.execute("ALTER TABLE training_turn DROP CONSTRAINT reject_t2");
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(pending.inputInteractionSequence());
            assertThat(pending.inputInteractionSequence()).isEqualTo(2L);
            assertThat(jdbc.queryForObject(
                            "SELECT answer_interaction_sequence FROM training_turn WHERE id=51", Long.class))
                    .isNull();
            context.getBean(TrainingCancellation.class).cancel(1, 11, generation.id());
            context.getBean(TrainingCancellation.class).acknowledge(generation);
            assertThat(answer.acceptRecognizedAnswer(generation)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("WAITING_ANSWER");
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
        }
    }

    @Test
    void targetBindingsFenceOwnerTaskAndPlanVersionInsideCheckpoint() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode='GENERAL',question=CAST(? AS jsonb) WHERE id=51",
                "{\"schemaVersion\":1,\"question\":\"Current question\"}");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingInternalAssembly.verifyTargetFences(context, generation);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("WAITING_ANSWER");
        }
    }

    @Test
    void m1OriginalRequestSnapshotHasUnknownQualificationAndIsReadOnly() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        setCurrentQuestion(51, 1);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution request = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                    .claim(request.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            // HEAD M1 TrainingFreeTextAnswer writes the root request as answer_snapshot and increments state only.
            context.getBean(TrainingCheckpoint.class)
                    .commit(generation, new TrainingWorker.StepResult("ASSESSING_FORMAL_ANSWER", "{}", false, task -> {
                        turns.acceptAnswer(1, 11, 51, generation.id(), "answer", request.input());
                        context.getBean(TrainingTaskRepository.class).advanceStateVersion(task);
                    }))
                    .orElseThrow();
            TrainingTurn old = turns.findTurn(1, 51L).orElseThrow();
            assertThat(context.getBean(TrainingAnswerQualification.class).resolve(1, old))
                    .isEqualTo(new TrainingAnswerQualification.Resolved(
                            TrainingAnswerQualification.Resolution.LEGACY_UNKNOWN, null));
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(old);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(turns.countFormalAssessments(1, 11, old.pointKey())).isOne();
        }
    }

    @Test
    void historicalIntentTargetsUseOwnedBoundedHistoryAndRecheckLocalAccess() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11");
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        setCurrentQuestion(51, 20);
        for (int id = 52; id <= 57; id++) addTurn(id, id - 51);
        jdbc.update("UPDATE training_turn SET status='CLOSED' WHERE id BETWEEN 52 AND 57");
        String vector = "[1," + "0,".repeat(1022) + "0]";
        for (long document : List.of(9001L, 9011L)) {
            jdbc.update(
                    "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(?,3,'source.md',?,'stub')",
                    document,
                    "fixture-" + document);
            jdbc.update(
                    "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(?,?,'{}','PUBLISHED',1,now())",
                    document + 1,
                    document);
            jdbc.update("UPDATE document SET active_version_id=? WHERE id=?", document + 1, document);
            jdbc.update(
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end,embedding) VALUES(?,3,?,?,0,'fact',0,4,?::vector)",
                    document + 2,
                    document,
                    document + 1,
                    vector);
        }
        String first = historyEvidence(9001);
        String second = historyEvidence(9011);
        addExecution(80, 11, "SUCCESS");
        jdbc.update(
                "UPDATE training_execution SET action='GENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=80",
                "{\"schemaVersion\":1,\"draftPlanVersion\":1,\"planningEvidence\":" + first + "}");
        jdbc.update(
                "UPDATE training_turn SET question=CAST(? AS jsonb),evidence=CAST(? AS jsonb) WHERE task_id=11",
                "{\"schemaVersion\":1,\"question\":\"history question\"}",
                first);
        addExecution(81, 11, "SUCCESS");
        jdbc.update("UPDATE training_execution SET turn_id=56 WHERE id=81");
        jdbc.update(
                "UPDATE training_turn SET status='ASSESSED',user_answer='old',answer_execution_id=81,answer_snapshot='{\"schemaVersion\":1}',answered_at=now(),answer_interaction_sequence=10,last_interaction_sequence=12,assessment=CAST(? AS jsonb),evidence=CAST(? AS jsonb) WHERE id=56",
                "{\"schemaVersion\":1,\"effectiveRevisionId\":\"r2\",\"revisions\":[{\"revisionId\":\"r1\",\"valid\":false,\"sourceDependencies\":[]},{\"revisionId\":\"r2\",\"valid\":true,\"sourceDependencies\":[]}]}",
                second);
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES(32,11,1,21,?,'other','goal','recommended',2)",
                UUID.randomUUID());
        jdbc.update(
                "INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,actual_source_mode,question,question_interaction_sequence,last_interaction_sequence) SELECT 59,11,19,1,21,32,point_key,'CLOSED','LOCAL','{\"schemaVersion\":1}',19,19 FROM training_knowledge_point WHERE id=32");
        jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES(12,1,'DRAFT','goal')");
        jdbc.update(
                "INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order) SELECT 22,12,1,module_key,title,description,priority,target_depth,sort_order FROM training_module WHERE id=21");
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) SELECT 33,12,1,22,point_key,title,objective,recommended_difficulty,sort_order FROM training_knowledge_point WHERE id=31");
        jdbc.update(
                "INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,actual_source_mode,question,question_interaction_sequence,last_interaction_sequence) SELECT 60,12,21,1,22,33,point_key,'CLOSED','GENERAL','{\"schemaVersion\":1}',21,21 FROM training_knowledge_point WHERE id=33");
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            app.registerBean(JdbcTemplate.class, () -> jdbc);
            app.registerBean(RetrievalService.class, () -> org.mockito.Mockito.mock(RetrievalService.class));
            app.register(
                    PublishedVersionSnapshotRepository.class,
                    PublishedVersionSnapshotService.class,
                    TrainingLocalContext.class);
        })) {
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            UUID point = turns.findTurn(1, 51L).orElseThrow().pointKey();
            assertThat(turns.findRecentIntentTurns(1, 11, List.of(point), 51L))
                    .extracting(TrainingTurn::id)
                    .containsExactly(57L, 56L, 55L, 54L, 53L);
            assertThat(turns.findRecentIntentTurns(2, 11, List.of(point), 51L)).isEmpty();
            assertThat(turns.findRecentIntentTurns(1, 12, List.of(point), 51L))
                    .extracting(TrainingTurn::id)
                    .containsExactly(60L);
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            TrainingExecution run = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(run.budget()).contains("retrievalStrategy");
            TrainingInternalAssembly.verifyHistoricalTargets(
                    context, run, () -> jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011"));
            org.mockito.Mockito.verifyNoInteractions(context.getBean(RetrievalService.class));
        }
    }

    private static String historyEvidence(long document) {
        return "{\"schemaVersion\":1,\"snapshotHash\":\"fixture\",\"derivedDependencies\":[],\"actualEvidence\":[{\"id\":\"E1\",\"knowledgeBaseId\":3,\"documentId\":"
                + document + ",\"indexVersionId\":" + (document + 1) + ",\"chunkId\":" + (document + 2)
                + ",\"content\":\"fact\"}]}";
    }

    @Test
    void intentTransientRetriesAndCompleteRequestBudgetAreBounded() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        setCurrentQuestion(51, 1);
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode='GENERAL',question=CAST(? AS jsonb) WHERE id=51",
                "{\"schemaVersion\":1,\"question\":\"What is MVCC?\"}");
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger(1);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            if (failures.getAndDecrement() > 0) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            respondLocal(
                    exchange,
                    chatReply(
                            "{\"schemaVersion\":1,\"intent\":\"HINT\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null}",
                            "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-intent-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerIntent(app);
        })) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution recovered = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, recovered.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(calls.get()).isEqualTo(2);
            assertThat(budgetValue("training_execution", recovered.id(), "unknown", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", recovered.id(), "known", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", recovered.id(), "known", "TOKENS"))
                    .isEqualTo(40);
            failures.set(10);
            TrainingExecution failed = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, failed.id(), TrainingExecutionStatus.FAILED);
            assertThat(calls.get()).isEqualTo(4);
            assertThat(budgetValue("training_execution", failed.id(), "unknown", "CHAT"))
                    .isEqualTo(2);
            for (String bucket : List.of("known", "unknown", "pending"))
                for (String resource : List.of("CHAT", "TOKENS")) {
                    assertThat(budgetValue("training_task", 11, bucket, resource))
                            .isEqualTo(budgetValue("training_execution", recovered.id(), bucket, resource)
                                    + budgetValue("training_execution", failed.id(), bucket, resource));
                }
            TrainingExecution oversized = TrainingInternalAssembly.accept(
                            admission,
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    51L,
                                    0,
                                    "题".repeat(20000),
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            awaitPlanningFailure(executions, oversized.id(), "BUDGET_EXCEEDED");
            assertThat(calls.get()).isEqualTo(4);
            assertThat(budgetValue("training_execution", oversized.id(), "known", "CHAT"))
                    .isZero();
            assertThat(budgetValue("training_execution", oversized.id(), "unknown", "CHAT"))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_turn WHERE task_id=11 AND answer_execution_id IS NOT NULL",
                            Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"  MVCC uses versions. Is that correct?  ", "不知道"})
    void intentInternalAssemblyRetainsRawAnswerAndProductionAdmissionIsClosed(String original) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        setCurrentQuestion(51, 1);
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode='GENERAL',question=CAST(? AS jsonb) WHERE id=51",
                "{\"schemaVersion\":1,\"question\":\"What is MVCC?\"}");
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        java.util.concurrent.atomic.AtomicReference<String> candidate =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> nextReply =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean block = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean rawBeforeCall = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<tools.jackson.databind.JsonNode> lastRequest =
                new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            lastRequest.set(json.readTree(exchange.getRequestBody().readAllBytes()));
            rawBeforeCall.set(jdbc.queryForObject(
                                    "SELECT count(*) FROM training_execution WHERE task_id=11 AND action='FREE_TEXT' AND status='RUNNING' AND input->'request'->>'text' IS NOT NULL",
                                    Long.class)
                            == 1
                    && jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class)
                            .equals("WAITING_ANSWER"));
            var response = json.createObjectNode()
                    .put("id", "stub")
                    .put("object", "chat.completion")
                    .put("model", "stub");
            response.putObject("usage")
                    .put("prompt_tokens", 200)
                    .put("completion_tokens", 30)
                    .put("total_tokens", 230);
            response.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put("content", candidate.get());
            String next = nextReply.getAndSet(null);
            if (next != null) candidate.set(next);
            if (block.get()) {
                entered.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            respondLocal(exchange, response.toString());
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-intent-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerIntent(app);
        })) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            assertThatThrownBy(() -> admission.accept(
                            1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> admission.accept(
                            1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(requests.get()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                    .isZero();
            Map<String, String> nonAnswers = Map.of(
                    "HINT",
                    "请给我提示",
                    "EXPLAIN",
                    "我不会，直接讲解吧",
                    "QUESTION",
                    "什么是 MVCC",
                    "CLARIFY",
                    "那个",
                    "CONTINUE",
                    "继续",
                    "REANSWER",
                    "重新回答",
                    "SKIP",
                    "跳过",
                    "NAVIGATE",
                    "返回 point",
                    "CHALLENGE",
                    "我不同意评价");
            for (Map.Entry<String, String> item : nonAnswers.entrySet()) {
                String intent = item.getKey();
                tools.jackson.databind.node.ObjectNode output = json.createObjectNode()
                        .put("schemaVersion", 1)
                        .put("intent", intent)
                        .put("reason", "stub")
                        .put("clarificationQuestion", "which point?");
                if ("EXPLAIN".equals(intent))
                    output.putArray("secondaryIntents").add("ANSWER");
                else output.putArray("secondaryIntents");
                if ("NAVIGATE".equals(intent))
                    output.putObject("target")
                            .put("type", "KNOWLEDGE_POINT")
                            .put("selector", "CANDIDATE")
                            .put("candidateRef", "P1");
                candidate.set(output.toString());
                TrainingExecution request = TrainingInternalAssembly.accept(
                                admission,
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Command(
                                        TrainingAdmission.Action.FREE_TEXT,
                                        11,
                                        51L,
                                        0,
                                        item.getValue(),
                                        null,
                                        false,
                                        null,
                                        null))
                        .execution();
                awaitExecutionStatus(executions, request.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(executions
                                .findExecution(1, request.id())
                                .orElseThrow()
                                .result())
                        .contains(intent);
                assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isZero();
            }
            candidate.set("{invalid");
            TrainingExecution malformed = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, malformed.id(), TrainingExecutionStatus.FAILED);
            assertThat(requests.get()).isEqualTo(nonAnswers.size() + 2);
            assertThat(executions.findExecution(1, malformed.id()).orElseThrow().errorCode())
                    .isEqualTo("INVALID_INTENT");
            candidate.set("{invalid");
            nextReply.set(
                    "{\"schemaVersion\":1,\"intent\":\"HINT\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null}");
            TrainingExecution repaired = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, repaired.id(), TrainingExecutionStatus.SUCCESS);
            candidate.set(
                    "{\"schemaVersion\":1,\"intent\":\"NAVIGATE\",\"secondaryIntents\":[],\"target\":{\"type\":\"KNOWLEDGE_POINT\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"P999\"},\"reason\":\"stub\",\"clarificationQuestion\":null}");
            TrainingExecution forged = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, forged.id(), TrainingExecutionStatus.FAILED);
            assertThat(executions.findExecution(1, forged.id()).orElseThrow().errorCode())
                    .isEqualTo("INELIGIBLE");
            candidate.set(
                    "{\"schemaVersion\":1,\"intent\":\"ANSWER\",\"secondaryIntents\":[\"QUESTION\"],\"reason\":\"stub\",\"clarificationQuestion\":null}");
            block.set(true);
            TrainingExecution cancelled = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            context.getBean(TrainingCancellation.class).cancel(1, 11, cancelled.id());
            block.set(false);
            release.countDown();
            awaitExecutionStatus(executions, cancelled.id(), TrainingExecutionStatus.CANCELLED);
            assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            UUID key = UUID.randomUUID();
            TrainingAdmission.Command command = new TrainingAdmission.Command(
                    TrainingAdmission.Action.FREE_TEXT, 11, 51L, 0, original, null, false, null, null);
            TrainingExecution request =
                    TrainingInternalAssembly.accept(admission, 1, key, command).execution();
            // B.2 has no handler in this assembly; the committed answer must survive the later failure.
            awaitExecutionStatus(executions, request.id(), TrainingExecutionStatus.FAILED);
            TrainingTurn turn = turns.findTurn(1, 51L).orElseThrow();
            assertThat(turn.userAnswer()).isEqualTo(original);
            assertThat(turn.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
            assertThat(turns.countFormalAssessments(1, 11, turn.pointKey())).isOne();
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isOne();
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isOne();
            assertThat(context.getBean(TrainingAnswerQualification.class)
                            .resolve(1, turn)
                            .qualification())
                    .isEqualTo(TrainingAnswerQualification.Qualification.INDEPENDENT);
            assertThat(TrainingInternalAssembly.accept(admission, 1, key, command)
                            .execution()
                            .id())
                    .isEqualTo(request.id());
            assertThat(rawBeforeCall.get()).isTrue();
            assertThat(requests.get()).isEqualTo(nonAnswers.size() + 7);
            assertThat(lastRequest.get().path("temperature").asDouble()).isEqualTo(0.1);
            assertThat(lastRequest.get().path("max_tokens").asInt()).isEqualTo(512);
            for (String resource : List.of("RETRIEVAL", "EMBEDDING", "RERANK")) {
                assertThat(json.readTree(jdbc.queryForObject(
                                        "SELECT budget::text FROM training_task WHERE id=11", String.class))
                                .path("known")
                                .path(resource)
                                .asLong())
                        .isZero();
            }
            // Legacy request fixture: absence of historical assistance alone cannot prove independence.
            jdbc.update("UPDATE training_turn SET answer_snapshot=CAST(? AS jsonb) WHERE id=51", request.input());
            assertThat(context.getBean(TrainingAnswerQualification.class)
                            .resolve(1, turns.findTurn(1, 51L).orElseThrow()))
                    .isEqualTo(new TrainingAnswerQualification.Resolved(
                            TrainingAnswerQualification.Resolution.LEGACY_UNKNOWN, null));
        } finally {
            release.countDown();
            stub.stop(0);
        }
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
        try (AnnotationConfigApplicationContext context = repositoryContext(new TrainingDispatch.Worker() {
            @Override
            public boolean supports(TrainingExecution execution) {
                return true;
            }

            @Override
            public void execute(TrainingExecution execution) {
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
            assertThat(admission
                            .create(
                                    1,
                                    key,
                                    new TrainingAdmission.Create("Java", null, null, null, null, "GENERAL", null, null))
                            .execution()
                            .id())
                    .isEqualTo(id);
            assertThatThrownBy(() -> admission.create(
                            1,
                            key,
                            new TrainingAdmission.Create("Different", null, null, null, null, "GENERAL", null, null)))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("REQUEST_CONFLICT");
            assertThatThrownBy(() -> admission.create(1, UUID.randomUUID(), request))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("OWNER_BUSY");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_task WHERE topic = 'Java'", Long.class))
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
                            () -> TrainingInternalAssembly.accept(admission, 1, UUID.randomUUID(), request),
                            () -> TrainingInternalAssembly.accept(admission, 1, UUID.randomUUID(), request)))
                    .containsExactlyInAnyOrder("ACCEPTED", "TASK_BUSY");
            assertThat(jdbc.queryForObject(
                            "SELECT input #>> '{request,text}' FROM training_execution WHERE task_id=11", String.class))
                    .isEqualTo(request.text());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isZero();
            jdbc.update("UPDATE training_execution SET status='FAILED' WHERE task_id=11");
            assertThat(raceAdmissions(
                            () -> TrainingInternalAssembly.accept(admission, 1, UUID.randomUUID(), request),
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
                    context.getBean(TrainingPlanRepository.class),
                    context.getBean(TrainingTurnRepository.class),
                    context.getBean(KnowledgeBaseRepository.class),
                    context.getBean(TrainingLocalAccess.class),
                    dispatch,
                    context.getBean(TrainingAssessmentAllowance.class),
                    context.getBean(TrainingAnswerQualification.class),
                    context.getBean(DataSourceTransactionManager.class));
            UUID key = UUID.randomUUID();
            TrainingAdmission.Command request = new TrainingAdmission.Command(
                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "rollback", null, false, null, null);
            assertThatThrownBy(() -> TrainingInternalAssembly.accept(admission, 1, key, request))
                    .isInstanceOf(DataIntegrityViolationException.class);
            org.mockito.Mockito.verifyNoInteractions(dispatch);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("WAITING_ANSWER");
            jdbc.execute("ALTER TABLE training_turn DROP CONSTRAINT test_reject_answer");
            long id = TrainingInternalAssembly.accept(admission, 1, key, request)
                    .execution()
                    .id();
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
                return TrainingInternalAssembly.accept(admission, 1, key, request);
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
            assertThat(accepted.task().outcomeVersion()).isEqualTo(1);
            assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                            admission,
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
            assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                            admission,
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
            assertThat(context.getBean(TrainingAnswerQualification.class)
                            .resolve(
                                    1,
                                    context.getBean(TrainingTurnRepository.class)
                                            .findTurn(1, 51L)
                                            .orElseThrow())
                            .qualification())
                    .isEqualTo(TrainingAnswerQualification.Qualification.INDEPENDENT);
            assertThat(TrainingInternalAssembly.accept(admission, 1, key, request)
                            .execution()
                            .errorCode())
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
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(23);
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
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(3);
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
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(2);
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForList(history)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM training_execution WHERE id=41", String.class))
                .isEqualTo("PENDING");
    }

    @Test
    void upgradesV22AndDefaultsExistingPointsToOrdinary() {
        Flyway.configure().dataSource(source).target("22").load().migrate();
        seedTrainingRows();
        UUID key = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        Flyway flyway = Flyway.configure().dataSource(source).load();
        assertThat(flyway.migrate().migrationsExecuted).isOne();
        flyway.validate();
        assertThat(jdbc.queryForObject("SELECT is_key_point FROM training_knowledge_point WHERE id=31", Boolean.class))
                .isFalse();
        assertThat(jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class))
                .isEqualTo(key);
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
        jdbc.update(
                "UPDATE training_execution SET action = 'GENERATE_PLAN', current_step = 'GENERATE_PLAN' WHERE id = 41");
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
        jdbc.update(
                "UPDATE training_execution SET action = 'GENERATE_PLAN', current_step = 'GENERATE_PLAN' WHERE id = 41");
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
                    UPDATE training_execution SET action = 'GENERATE_PLAN', current_step = 'GENERATE_PLAN', expected_state_version = 1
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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void freeTextCannotSupersedeUndeliveredFirstQuestion(boolean cancelled) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,initial_difficulty='D1' WHERE id=11");
        jdbc.update(
                "UPDATE training_module SET description='scope',priority='HIGH',target_depth='CONCEPT' WHERE id=21");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D1' WHERE id=31");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution original =
                    questions.confirm(1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(0, 1, 0));
            if (cancelled) {
                cancellation.cancel(1, 11, original.id());
            } else {
                TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                        .claim(original.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
                worker(context, row -> {
                            throw new IllegalStateException("first question failed");
                        })
                        .execute(generation);
            }
            TrainingAdmission.Command text = new TrainingAdmission.Command(
                    TrainingAdmission.Action.FREE_TEXT, 11, null, 1, "follow up", null, false, null, null);
            assertFreeTextRejectedWithoutWrites(admission, text);
            TrainingRetry.Request request = new TrainingRetry.Request(original.id(), 1);
            UUID retryKey = UUID.randomUUID();
            List<String> outcomes = raceAdmissions(
                    () -> TrainingInternalAssembly.accept(admission, 1, UUID.randomUUID(), text),
                    () -> retry.retry(1, 11, retryKey, request));
            assertThat(outcomes.get(0)).isIn("INELIGIBLE", "TASK_BUSY");
            assertThat(outcomes.get(1)).isEqualTo("ACCEPTED");
            TrainingExecution next = retry.retry(1, 11, retryKey, request);
            assertThat(next.retryOfExecutionId()).isEqualTo(original.id());
            assertThat(next.deadlineAt()).isEqualTo(original.deadlineAt());
            cancellation.cancel(1, 11, next.id());
            jdbc.update("UPDATE training_execution SET deadline_at=now()-interval '1 second' WHERE id=?", next.id());
            assertFreeTextRejectedWithoutWrites(admission, text);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            TrainingExecution restarted = questions.restartFirstQuestion(
                    1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Restart(1, next.id()));
            assertThat(restarted.retryOfExecutionId()).isNull();
            assertThat(restarted.result()).contains("sourceExecutionId");
            assertThat(executions.findLatest(1, 11).orElseThrow().id()).isEqualTo(restarted.id());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn", Long.class))
                    .isZero();
        }
    }

    private void assertFreeTextRejectedWithoutWrites(TrainingAdmission admission, TrainingAdmission.Command request) {
        String task = jdbc.queryForObject("SELECT row_to_json(t)::text FROM training_task t WHERE id=11", String.class);
        List<String> executions = jdbc.queryForList(
                "SELECT row_to_json(e)::text FROM training_execution e WHERE task_id=11 ORDER BY id", String.class);
        List<String> turns = jdbc.queryForList(
                "SELECT row_to_json(t)::text FROM training_turn t WHERE task_id=11 ORDER BY id", String.class);
        assertThatThrownBy(() -> TrainingInternalAssembly.accept(admission, 1, UUID.randomUUID(), request))
                .hasMessage("INELIGIBLE");
        assertThat(jdbc.queryForObject("SELECT row_to_json(t)::text FROM training_task t WHERE id=11", String.class))
                .isEqualTo(task);
        assertThat(jdbc.queryForList(
                        "SELECT row_to_json(e)::text FROM training_execution e WHERE task_id=11 ORDER BY id",
                        String.class))
                .isEqualTo(executions);
        assertThat(jdbc.queryForList(
                        "SELECT row_to_json(t)::text FROM training_turn t WHERE task_id=11 ORDER BY id", String.class))
                .isEqualTo(turns);
    }

    @Test
    void confirmationSurvivesFailureAndRetryDeliversOneQuestion() throws Exception {
        seedTraining();
        jdbc.update(
                """
                UPDATE training_task SET status = 'PLAN_REVIEW', source_mode = 'GENERAL',
                    knowledge_base_id = NULL, knowledge_base_name = NULL WHERE id = 11
                """);
        jdbc.update(
                "UPDATE training_module SET description='scope',priority='HIGH',target_depth='CONCEPT' WHERE id=21");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D1' WHERE id=31");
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "CORRECT",
                "PARTIALLY_CORRECT",
                "INCORRECT",
                "UNKNOWN",
                "INSUFFICIENT",
                "INVALID",
                "FORGED",
                "RESUMED"
            })
    void assessingCommitsOnlyLegalContentAndPreservesAnswer(String outcome) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        setCurrentQuestion(51, 1);
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode='GENERAL',question=CAST(? AS jsonb) WHERE id=51",
                "{\"schemaVersion\":1,\"question\":\"What is MVCC?\",\"difficulty\":\"D2\",\"referenceExplanation\":\"Multi-version concurrency control\",\"expectedKeyPoints\":[\"snapshot\"]}");
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<tools.jackson.databind.JsonNode> request =
                new java.util.concurrent.atomic.AtomicReference<>();
        boolean resumed = "RESUMED".equals(outcome);
        String result = "FORGED".equals(outcome) || resumed ? "CORRECT" : outcome;
        String blocking =
                switch (outcome) {
                    case "UNKNOWN" -> "{\"findingRef\":\"F1\",\"type\":\"UNKNOWN\",\"content\":\"gap\",\"focus\":\"snapshot\"}";
                    case "INCORRECT" -> "{\"findingRef\":\"F1\",\"type\":\"MISCONCEPTION\",\"content\":\"claim\",\"focus\":\"snapshot\"}";
                    case "PARTIALLY_CORRECT" -> "{\"findingRef\":\"F1\",\"type\":\"CORE_OMISSION\",\"content\":\"gap\",\"focus\":\"snapshot\"}";
                    default -> "";
                };
        String incorrect = "INCORRECT".equals(outcome) ? "{\"userClaim\":\"claim\",\"correction\":\"correction\"}" : "";
        String missing = "PARTIALLY_CORRECT".equals(outcome) ? "\"gap\"" : "";
        String resolved = "FORGED".equals(outcome) ? "\"untrusted\"" : "";
        String candidate =
                """
                {"schemaVersion":1,
                "assessment":{"outcome":"%s","correctPoints":[],"missingPoints":[%s],"incorrectPoints":[%s],"feedback":"feedback"},
                "masterySuggestion":{"proposedLevel":"GOOD","reason":"reason"},
                "weaknessSuggestions":[],
                "decisionSuggestion":{"action":"WAIT_USER","focus":"snapshot","difficultyAdjustment":"KEEP","reason":"reason"},
                "blockingFindings":[%s],"resolvedBlockingRefs":[%s],
                "grounding":{"basis":"GENERAL","evidenceIds":[]}}
                """
                        .formatted(result, missing, incorrect, blocking, resolved);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> reply =
                new java.util.concurrent.atomic.AtomicReference<>(resumed ? "invalid" : candidate);
        stub.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            request.set(json.readTree(exchange.getRequestBody().readAllBytes()));
            var response = json.createObjectNode()
                    .put("id", "stub")
                    .put("object", "chat.completion")
                    .put("model", "stub");
            response.putObject("usage")
                    .put("prompt_tokens", 200)
                    .put("completion_tokens", 100)
                    .put("total_tokens", 300);
            response.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put("content", reply.get());
            respondLocal(exchange, response.toString());
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-assessment-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "original", null, false, null, null))
                    .execution();
            if (resumed) {
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                awaitExecutionStatus(executions, accepted.id(), TrainingExecutionStatus.FAILED);
                TrainingTurn original = context.getBean(TrainingTurnRepository.class)
                        .findTurn(1, 51L)
                        .orElseThrow();
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        accepted.id());
                reply.set(candidate);
                accepted = context.getBean(TrainingRetry.class)
                        .resumeAssessment(1, 11, UUID.randomUUID(), new TrainingRetry.Request(accepted.id(), 1));
                awaitExecutionStatus(executions, accepted.id(), TrainingExecutionStatus.SUCCESS);
                TrainingTurn assessed = context.getBean(TrainingTurnRepository.class)
                        .findTurn(1, 51L)
                        .orElseThrow();
                assertThat(assessed.answerSnapshot()).isEqualTo(original.answerSnapshot());
                assertThat(assessed.answerExecutionId()).isEqualTo(original.answerExecutionId());
                assertThat(assessed.answerInteractionSequence()).isEqualTo(original.answerInteractionSequence());
            }
            boolean success = !"INVALID".equals(outcome) && !"FORGED".equals(outcome);
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class),
                    accepted.id(),
                    success ? TrainingExecutionStatus.SUCCESS : TrainingExecutionStatus.FAILED);
            TrainingTurn turn = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            assertThat(turn.userAnswer()).isEqualTo("original");
            assertThat(turn.status()).isEqualTo(success ? TrainingTurnStatus.ASSESSED : TrainingTurnStatus.ANSWERED);
            assertThat(requests.get()).isEqualTo(resumed ? 3 : "INVALID".equals(outcome) ? 2 : 1);
            assertThat(request.get().path("temperature").asDouble()).isEqualTo(0.1);
            assertThat(request.get().path("max_tokens").asInt()).isEqualTo(2048);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(success ? 2L : 1L);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_turn WHERE answer_execution_id IS NOT NULL", Long.class))
                    .isOne();
            if (success) {
                var revision =
                        json.readTree(turn.assessment()).path("revisions").get(0);
                boolean valid = !"INSUFFICIENT".equals(outcome);
                assertThat(revision.path("valid").asBoolean()).isEqualTo(valid);
                assertThat(revision.path("independentPositiveEvidence").asBoolean())
                        .isEqualTo("CORRECT".equals(outcome) || resumed);
                assertThat(jdbc.queryForObject(
                                "SELECT COALESCE(sum(assessment_count),0) FROM training_mastery", Long.class))
                        .isEqualTo(valid ? 1L : 0L);
                assertThat(revision.path("blockingFindings").size()).isEqualTo(blocking.isEmpty() ? 0 : 1);
                if ("UNKNOWN".equals(outcome)) {
                    long interaction = jdbc.queryForObject(
                                    "SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class)
                            + 1;
                    long version =
                            jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    setCurrentQuestion(52, interaction);
                    String sourceRevisionId = revision.path("revisionId").asText();
                    String targetQuestion =
                            """
                            {"schemaVersion":2,"question":"How does a snapshot isolate concurrent writes?","difficulty":"D2",
                             "referenceExplanation":"Snapshot visibility","expectedKeyPoints":["snapshot"],
                             "verificationTargets":[{"ref":"V1","pointKey":"%s","sourceTurnId":"51",
                             "sourceRevisionId":"%s","findingRef":"F1"}]}
                            """
                                    .formatted(turn.pointKey(), sourceRevisionId);
                    jdbc.update(
                            "UPDATE training_turn SET actual_source_mode='GENERAL', question=CAST(? AS jsonb), schema_version=2 WHERE id=52",
                            targetQuestion);
                    reply.set(
                            """
                            {"schemaVersion":1,"assessment":{"outcome":"CORRECT","correctPoints":["snapshot"],"missingPoints":[],"incorrectPoints":[],"feedback":"feedback"},
                            "masterySuggestion":{"proposedLevel":"GOOD","reason":"reason"},"weaknessSuggestions":[],
                            "decisionSuggestion":{"action":"WAIT_USER","focus":"snapshot","difficultyAdjustment":"KEEP","reason":"reason"},
                            "blockingFindings":[],"resolvedBlockingRefs":["V1"],"grounding":{"basis":"GENERAL","evidenceIds":[]}}
                            """);
                    TrainingExecution validation = TrainingInternalAssembly.accept(
                                    context.getBean(TrainingAdmission.class),
                                    1,
                                    UUID.randomUUID(),
                                    new TrainingAdmission.Command(
                                            TrainingAdmission.Action.ANSWER,
                                            11,
                                            52L,
                                            version,
                                            "independent validation",
                                            null,
                                            false,
                                            null,
                                            null))
                            .execution();
                    awaitExecutionStatus(
                            context.getBean(TrainingExecutionRepository.class),
                            validation.id(),
                            TrainingExecutionStatus.SUCCESS);
                    TrainingTurn verifiedTurn = context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 52L)
                            .orElseThrow();
                    var verifiedRevision = json.readTree(verifiedTurn.assessment())
                            .path("revisions")
                            .get(0);
                    assertThat(verifiedRevision.path("resolvedBlockingFindings").size())
                            .isOne();
                    assertThat(verifiedRevision
                                    .path("resolvedBlockingFindings")
                                    .get(0)
                                    .path("sourceRevisionId")
                                    .asText())
                            .isEqualTo(sourceRevisionId);
                    assertThat(verifiedRevision
                                    .path("resolvedBlockingFindings")
                                    .get(0)
                                    .path("verificationRevisionId")
                                    .asText())
                            .isEqualTo(verifiedRevision.path("revisionId").asText());
                    assertThat(context.getBean(TrainingTurnRepository.class)
                                    .findTurn(1, 51L)
                                    .orElseThrow()
                                    .assessment())
                            .isEqualTo(turn.assessment());
                    assertThat(jdbc.queryForObject("SELECT assessment_count FROM training_mastery", Long.class))
                            .isEqualTo(2);
                }
            } else {
                assertThat(turn.assessment()).isNull();
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "NEW_QUESTION",
                "FOLLOW_UP",
                "DUPLICATE",
                "FORGED",
                "RETRY",
                "SUPERSEDE",
                "RESUME_DEADLINE",
                "RESUME_ADVANCE",
                "RESUME_BUDGET",
                "ABANDON",
                "CANCEL_ABANDON",
                "RACE"
            })
    void dynamicQuestionBindsActualBlockingTargetAndReceivesHistoricalChallenge(String mode) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        boolean advance = "RESUME_ADVANCE".equals(mode);
        if (advance) {
            jdbc.update(
                    "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (32,11,1,21,?,'point 2','snapshot application','D2',2)",
                    UUID.randomUUID());
        }
        assessmentQuestion(51, "first question", null, false);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        boolean recovery = java.util.Set.of(
                        "RESUME_DEADLINE", "RESUME_ADVANCE", "RESUME_BUDGET", "ABANDON", "CANCEL_ABANDON", "RACE")
                .contains(mode);
        java.util.concurrent.CountDownLatch executing = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            int call = calls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (call == 1)
                respondLocal(
                        exchange,
                        chatReply(
                                assessmentCandidate(
                                                advance ? "CORRECT" : "UNKNOWN",
                                                advance ? "GOOD" : "WEAK",
                                                "[]",
                                                "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                        .replace(
                                                "WAIT_USER",
                                                advance
                                                        ? "NEXT_POINT"
                                                        : "FOLLOW_UP".equals(mode) ? "FOLLOW_UP" : "NEW_QUESTION"),
                                "stop"));
            else if (call == 2 || (call == 3 && "RETRY".equals(mode)) || recovery) {
                if (call == 3 && "CANCEL_ABANDON".equals(mode)) {
                    executing.countDown();
                    try {
                        release.await(15, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                    }
                }
                assertThat(body).contains("verificationTargets", "snapshot");
                tools.jackson.databind.JsonNode payload =
                        tools.jackson.databind.json.JsonMapper.builder().build().readTree(body);
                assertThat(payload.path("temperature").asDouble()).isEqualTo(0.4);
                assertThat(payload.path("max_tokens").asInt()).isEqualTo(1536);
                String candidate =
                        """
                        {"schemaVersion":2,"question":"How does a snapshot prevent inconsistent reads?","expectedKeyPoints":["snapshot"],"commonMisconceptions":[],"referenceExplanation":"Use a consistent snapshot","evidenceIds":[],"verificationTargetRefs":["V1"]}
                        """;
                if ((call == 2
                                && (recovery
                                        || java.util.Set.of("DUPLICATE", "RETRY", "SUPERSEDE")
                                                .contains(mode)))
                        || ("RESUME_BUDGET".equals(mode) && call <= 4))
                    candidate = candidate.replace("How does a snapshot prevent inconsistent reads?", "first question");
                if ("FORGED".equals(mode)) candidate = candidate.replace("V1", "V999");
                if (advance && call > 2) candidate = candidate.replace("[\"V1\"]", "[]");
                respondLocal(exchange, chatReply(candidate, "stop"));
            } else {
                assertThat(body).contains("verificationTargets", "snapshot", "V1");
                respondLocal(
                        exchange,
                        chatReply(
                                assessmentCandidate(
                                        "CORRECT", "GOOD", "[\"V1\"]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"),
                                "stop"));
            }
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-assessment-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            boolean legal = !recovery
                    && !java.util.Set.of("DUPLICATE", "FORGED", "RETRY", "SUPERSEDE")
                            .contains(mode);
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class),
                    accepted.id(),
                    legal ? TrainingExecutionStatus.SUCCESS : TrainingExecutionStatus.FAILED);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            if (!legal) {
                assertThat(task.currentTurnId()).isEqualTo(advance ? null : 51L);
                if (advance) assertThat(task.currentPointId()).isEqualTo(32L);
                assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                        .isOne();
                assertThat(context.getBean(TrainingExecutionRepository.class)
                                .findExecution(1, accepted.id())
                                .orElseThrow()
                                .result())
                        .contains("PENDING");
                TrainingTurn assessed = turns.findTurn(1, 51L).orElseThrow();
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                if ("RETRY".equals(mode)) {
                    TrainingExecution retried = context.getBean(TrainingRetry.class)
                            .retry(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingRetry.Request(accepted.id(), task.stateVersion()));
                    awaitExecutionStatus(executions, retried.id(), TrainingExecutionStatus.SUCCESS);
                    assertThat(executions
                                    .findExecution(1, accepted.id())
                                    .orElseThrow()
                                    .result())
                            .contains("DELIVERED");
                    assertThat(executions
                                    .findExecution(1, retried.id())
                                    .orElseThrow()
                                    .result())
                            .contains("DELIVERED");
                } else if ("SUPERSEDE".equals(mode)) {
                    TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, task.stateVersion(), "REANSWER", 31L, 51L, null, null);
                    assertThat(executions
                                    .findExecution(1, accepted.id())
                                    .orElseThrow()
                                    .result())
                            .contains("SUPERSEDED");
                    long state = tasks.findTask(1, 11L).orElseThrow().stateVersion();
                    TrainingRetry.Request closed = new TrainingRetry.Request(accepted.id(), state);
                    TrainingRetry retry = context.getBean(TrainingRetry.class);
                    assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), closed))
                            .hasMessage("INELIGIBLE");
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), closed))
                            .hasMessage("INELIGIBLE");
                    assertThatThrownBy(() -> retry.abandonContinuation(1, 11, UUID.randomUUID(), closed))
                            .hasMessage("INELIGIBLE");
                }
                if (recovery) {
                    TrainingRetry retry = context.getBean(TrainingRetry.class);
                    TrainingRetry.Request original = new TrainingRetry.Request(accepted.id(), task.stateVersion());
                    String mastery = jdbc.queryForObject(
                            "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11", String.class);
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), original))
                            .hasMessage("INELIGIBLE");
                    if ("RESUME_DEADLINE".equals(mode)) {
                        String revision = tools.jackson.databind.json.JsonMapper.builder()
                                .build()
                                .readTree(assessed.assessment())
                                .path("effectiveRevisionId")
                                .asText();
                        TrainingInternalAssembly.interact(
                                context,
                                1,
                                UUID.randomUUID(),
                                11,
                                task.stateVersion(),
                                "CHALLENGE",
                                null,
                                51L,
                                revision,
                                "Check the assessment");
                    }
                    TrainingRetry.Request request;
                    if ("RESUME_BUDGET".equals(mode)) {
                        TrainingExecution second = retry.retry(1, 11, UUID.randomUUID(), original);
                        awaitExecutionStatus(executions, second.id(), TrainingExecutionStatus.FAILED);
                        TrainingExecution third = retry.retry(
                                1, 11, UUID.randomUUID(), new TrainingRetry.Request(second.id(), task.stateVersion()));
                        awaitExecutionStatus(executions, third.id(), TrainingExecutionStatus.FAILED);
                        request = new TrainingRetry.Request(third.id(), task.stateVersion());
                        assertThat(budgetValue("training_execution", third.id(), "known", "CHAT"))
                                .isEqualTo(4);
                    } else {
                        jdbc.update(
                                "UPDATE training_execution SET created_at=clock_timestamp()-interval '2 day',deadline_at=clock_timestamp()-interval '1 day',run_deadline_at=NULL WHERE id=?",
                                accepted.id());
                        request = original;
                    }
                    assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                            .hasMessage("INELIGIBLE");
                    String taskBudget =
                            jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=11", String.class);
                    jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), request))
                            .hasMessage("INELIGIBLE");
                    if (!"ABANDON".equals(mode)) {
                        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", taskBudget);
                    }
                    UUID key = UUID.randomUUID();
                    if ("ABANDON".equals(mode)) {
                        jdbc.execute(
                                "ALTER TABLE training_execution ADD CONSTRAINT reject_abandon CHECK (action != 'ABANDON_CONTINUATION')");
                        assertThatThrownBy(() -> retry.abandonContinuation(1, 11, key, request))
                                .isInstanceOf(DataIntegrityViolationException.class);
                        jdbc.execute("ALTER TABLE training_execution DROP CONSTRAINT reject_abandon");
                        assertThat(executions
                                        .findExecution(1, accepted.id())
                                        .orElseThrow()
                                        .result())
                                .contains("PENDING");
                        assertThat(tasks.findTask(1, 11L).orElseThrow().stateVersion())
                                .isEqualTo(task.stateVersion());
                        TrainingExecution abandoned = retry.abandonContinuation(1, 11, key, request);
                        assertThat(abandoned.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
                        assertThat(abandoned.result()).contains("ABANDONED");
                        assertThat(retry.abandonContinuation(1, 11, key, request)
                                        .id())
                                .isEqualTo(abandoned.id());
                        assertThat(calls.get()).isEqualTo(2);
                    } else if ("RACE".equals(mode)) {
                        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
                        java.util.concurrent.ExecutorService pool =
                                java.util.concurrent.Executors.newFixedThreadPool(2);
                        try {
                            java.util.concurrent.Future<TrainingExecution> resume = pool.submit(() -> {
                                start.await();
                                try {
                                    return retry.resumeContinuation(1, 11, key, request);
                                } catch (TrainingAdmission.Rejected rejected) {
                                    return null;
                                }
                            });
                            java.util.concurrent.Future<TrainingExecution> abandon = pool.submit(() -> {
                                start.await();
                                try {
                                    return retry.abandonContinuation(1, 11, UUID.randomUUID(), request);
                                } catch (TrainingAdmission.Rejected rejected) {
                                    return null;
                                }
                            });
                            start.countDown();
                            TrainingExecution resumed = resume.get(15, java.util.concurrent.TimeUnit.SECONDS);
                            TrainingExecution abandoned = abandon.get(15, java.util.concurrent.TimeUnit.SECONDS);
                            assertThat((resumed == null) != (abandoned == null)).isTrue();
                            if (resumed != null)
                                awaitExecutionStatus(executions, resumed.id(), TrainingExecutionStatus.SUCCESS);
                        } finally {
                            pool.shutdownNow();
                        }
                    } else {
                        TrainingExecution resumed = retry.resumeContinuation(1, 11, key, request);
                        assertThat(resumed.action()).isEqualTo("RESUME_CONTINUATION");
                        assertThat(resumed.retryOfExecutionId()).isNull();
                        assertThat(resumed.deadlineAt())
                                .isAfter(executions
                                        .findExecution(1, request.executionId())
                                        .orElseThrow()
                                        .deadlineAt());
                        assertThat(resumed.currentStep()).isEqualTo("GENERATING_QUESTION");
                        assertThat(retry.resumeContinuation(1, 11, key, request).id())
                                .isEqualTo(resumed.id());
                        assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), request))
                                .hasMessage("INELIGIBLE");
                        if ("CANCEL_ABANDON".equals(mode)) {
                            assertThat(executing.await(10, java.util.concurrent.TimeUnit.SECONDS))
                                    .isTrue();
                            TrainingExecution running =
                                    executions.findExecution(1, resumed.id()).orElseThrow();
                            TrainingRetry.Request current =
                                    new TrainingRetry.Request(resumed.id(), task.stateVersion());
                            assertThatThrownBy(() -> retry.abandonContinuation(1, 11, UUID.randomUUID(), current))
                                    .hasMessage("INELIGIBLE");
                            TrainingCancellation cancel = context.getBean(TrainingCancellation.class);
                            cancel.cancel(1, 11, resumed.id());
                            assertThatThrownBy(() -> retry.abandonContinuation(1, 11, UUID.randomUUID(), current))
                                    .hasMessage("INELIGIBLE");
                            cancel.acknowledge(running);
                            release.countDown();
                            awaitExecutionStatus(executions, resumed.id(), TrainingExecutionStatus.CANCELLED);
                            assertThat(executions
                                            .findExecution(1, resumed.id())
                                            .orElseThrow()
                                            .result())
                                    .contains("PENDING");
                            retry.abandonContinuation(1, 11, UUID.randomUUID(), current);
                            assertThat(context.getBean(TrainingCheckpoint.class)
                                            .commit(
                                                    running,
                                                    new TrainingWorker.StepResult("FINISHED", "{}", true, row -> {
                                                        throw new AssertionError("Late write");
                                                    })))
                                    .isEmpty();
                            assertThat(executions
                                            .findExecution(1, resumed.id())
                                            .orElseThrow()
                                            .result())
                                    .contains("ABANDONED");
                        } else {
                            awaitExecutionStatus(executions, resumed.id(), TrainingExecutionStatus.SUCCESS);
                            assertThat(executions
                                            .findExecution(1, resumed.id())
                                            .orElseThrow()
                                            .result())
                                    .contains("DELIVERED");
                            assertThat(budgetValue("training_execution", resumed.id(), "known", "CHAT"))
                                    .isOne();
                            assertThat(calls.get()).isEqualTo("RESUME_BUDGET".equals(mode) ? 5 : 3);
                            if (advance) {
                                TrainingTurn question = turns.findTurn(
                                                1,
                                                tasks.findTask(1, 11L)
                                                        .orElseThrow()
                                                        .currentTurnId())
                                        .orElseThrow();
                                assertThat(question.pointId()).isEqualTo(32L);
                                assertThat(question.parentTurnId()).isNull();
                            }
                        }
                    }
                    String status = executions
                            .findExecution(1, accepted.id())
                            .orElseThrow()
                            .result();
                    assertThat(status).containsAnyOf("DELIVERED", "ABANDONED");
                    long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
                    TrainingRetry.Request closed = new TrainingRetry.Request(request.executionId(), version);
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), closed))
                            .hasMessage("INELIGIBLE");
                    assertThatThrownBy(() -> retry.abandonContinuation(1, 11, UUID.randomUUID(), closed))
                            .hasMessage("INELIGIBLE");
                    assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                            .isEqualTo(task.outcomeVersion());
                    assertThat(jdbc.queryForObject(
                                    "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11",
                                    String.class))
                            .isEqualTo(mastery);
                    assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(assessed);
                    assertThat(turns.countFormalAssessments(1, 11, assessed.pointKey()))
                            .isOne();
                }
                if (java.util.Set.of("RETRY", "SUPERSEDE").contains(mode)) {
                    assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(assessed);
                    assertThat(turns.countFormalAssessments(1, 11, assessed.pointKey()))
                            .isOne();
                }
                return;
            }
            TrainingTurn question = turns.findTurn(1, task.currentTurnId()).orElseThrow();
            assertThat(question.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(question.question()).contains("verificationTargets", "sourceRevisionId", "F1");
            assertThat(question.parentTurnId()).isEqualTo("FOLLOW_UP".equals(mode) ? 51L : null);
            assertThat(context.getBean(TrainingQuestionCheckpoint.class)
                            .currentQuestion(1, 11)
                            .orElseThrow()
                            .turnId())
                    .isEqualTo(question.id());
            assertThat(calls.get()).isEqualTo(2);
            TrainingTurn historical = turns.findTurn(1, 51L).orElseThrow();
            String revision = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(historical.assessment())
                    .path("effectiveRevisionId")
                    .asText();
            UUID request = UUID.randomUUID();
            TrainingExecution receipt = TrainingInternalAssembly.interact(
                    context,
                    1,
                    request,
                    11,
                    task.stateVersion(),
                    "CHALLENGE",
                    null,
                    51L,
                    revision,
                    "Check this rating");
            assertThat(receipt.result()).contains("PENDING_REVIEW", revision);
            assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                            context,
                            1,
                            UUID.randomUUID(),
                            11,
                            task.stateVersion(),
                            "CHALLENGE",
                            null,
                            51L,
                            UUID.randomUUID().toString(),
                            "wrong target"))
                    .hasMessage("INELIGIBLE");
            assertThat(TrainingInternalAssembly.interact(
                                    context,
                                    1,
                                    request,
                                    11,
                                    task.stateVersion(),
                                    "CHALLENGE",
                                    null,
                                    51L,
                                    revision,
                                    "Check this rating")
                            .id())
                    .isEqualTo(receipt.id());
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(historical);
            TrainingExecution verified = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, question.id(), task.stateVersion()))
                    .execution();
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class), verified.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTurn checked = turns.findTurn(1, question.id()).orElseThrow();
            assertThat(checked.assessment()).contains("resolvedBlockingFindings", revision, "INDEPENDENT", "CORRECT");
            assertThat(calls.get()).isEqualTo(3);
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(historical);
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @Test
    void deliveredHintAndReanswerRetainQualification() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        assessmentQuestion(51, "first question", null, false);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            int call = calls.incrementAndGet();
            tools.jackson.databind.JsonNode body = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(exchange.getRequestBody().readAllBytes());
            if (call == 1) {
                assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
                assertThat(body.path("max_tokens").asInt()).isEqualTo(3072);
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"content\":\"Consider the snapshot\",\"contentKind\":\"HINT\",\"impact\":\"PARTIAL\"}",
                                "stop"));
            } else
                respondLocal(
                        exchange,
                        chatReply(
                                assessmentCandidate(
                                        "CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"),
                                "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-assessment-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecution hint = TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, 0, "HINT", null, 51L, null, "please hint");
            awaitExecutionStatus(executions, hint.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(executions.findExecution(1, hint.id()).orElseThrow().result())
                    .contains("ASSISTANCE", "PARTIAL");
            TrainingExecution answer = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(
                                    TrainingAdmission.Action.ANSWER,
                                    51,
                                    tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                    .execution();
            awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTurn old = turns.findTurn(1, 51L).orElseThrow();
            assertThat(old.answerSnapshot()).contains("ASSISTED");
            TrainingExecution reanswer = TrainingInternalAssembly.interact(
                    context,
                    1,
                    UUID.randomUUID(),
                    11,
                    tasks.findTask(1, 11L).orElseThrow().stateVersion(),
                    "REANSWER",
                    null,
                    51L,
                    null,
                    "retry");
            TrainingTurn repeated = turns.findTurn(1, reanswer.turnId()).orElseThrow();
            assertThat(repeated.retryOfTurnId()).isEqualTo(51L);
            assertThat(repeated.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            TrainingExecution repeatAnswer = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(
                                    TrainingAdmission.Action.ANSWER,
                                    repeated.id(),
                                    tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                    .execution();
            awaitExecutionStatus(executions, repeatAnswer.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(turns.findTurn(1, repeated.id()).orElseThrow().answerSnapshot())
                    .contains("ANSWER_EXPOSED");
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(old);
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void invalidExplainingOutputDoesNotCreateAssistanceFact() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        assessmentQuestion(51, "first question", null, false);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respondLocal(exchange, chatReply("{\"schemaVersion\":1,\"content\":\"incomplete\"}", "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-explanation-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution hint = TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, 0, "HINT", null, 51L, null, "please hint");
            awaitExecutionStatus(executions, hint.id(), TrainingExecutionStatus.FAILED);
            assertThat(executions.findExecution(1, hint.id()).orElseThrow().result())
                    .doesNotContain("ASSISTANCE");
            assertThat(calls.get()).isEqualTo(2);
            TrainingTurn turn = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            assertThat(turn.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(turn.answerSnapshot()).isNull();
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void completionCandidatePreservesTrainingStatusAndCreatesNoReport() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        assessmentQuestion(51, "first question", null, false);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution generation = claimAssessment(context, 51);
            TrainingWorker.StepResult result = TrainingInternalAssembly.assessed(
                    context,
                    generation,
                    assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                            .replace("WAIT_USER", "COMPLETE"));
            TrainingExecution committed = context.getBean(TrainingCheckpoint.class)
                    .commit(generation, result)
                    .orElseThrow();
            assertThat(committed.result()).contains("completionCandidate", "COMPLETE");
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id=11", String.class))
                    .isEqualTo("TRAINING");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_report WHERE task_id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT training_status FROM training_mastery WHERE task_id=11", String.class))
                    .isEqualTo("COMPLETED");
            long version = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow()
                    .stateVersion();
            assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, version, "CONTINUE", 31L, null, null, null))
                    .hasMessage("INELIGIBLE");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void automaticProgressionAtomicallyUsesKeyPointMinimum(boolean keyPoint) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_knowledge_point SET recommended_difficulty='D2',is_key_point=? WHERE id=31", keyPoint);
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (32,11,1,21,?,'point 2','goal 2','D2',2)",
                UUID.randomUUID());
        assessmentQuestion(51, "first question", null, false);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution generation = claimAssessment(context, 51);
            TrainingWorker.StepResult result = TrainingInternalAssembly.assessed(
                    context,
                    generation,
                    assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                            .replace("WAIT_USER", "NEXT_POINT"));
            TrainingExecution committed = context.getBean(TrainingCheckpoint.class)
                    .commit(generation, result)
                    .orElseThrow();
            TrainingTask task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.currentPointId()).isEqualTo(keyPoint ? 31L : 32L);
            assertThat(task.currentTurnId()).isEqualTo(keyPoint ? 51L : null);
            assertThat(task.outcomeVersion()).isEqualTo(2L);
            assertThat(committed.currentStep()).isEqualTo("GENERATING_QUESTION");
            assertThat(committed.result()).contains("PENDING", keyPoint ? "NEW_QUESTION" : "NEXT_POINT");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isOne();
        }
    }

    @Test
    void navigationRestoresHistoricalWaitingQuestionAndSkipDoesNotCreateAssessment() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (32,11,1,21,?,'point 2','goal 2','D2',2)",
                UUID.randomUUID());
        assessmentQuestion(51, "first question", null, false);
        addTurn(52, 2);
        jdbc.update(
                "UPDATE training_turn SET point_id=32,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=32),actual_source_mode='GENERAL',question='{\"schemaVersion\":1,\"question\":\"second question\",\"difficulty\":\"D2\"}'::jsonb WHERE id=52");
        jdbc.update("UPDATE training_task SET last_interaction_sequence=2 WHERE id=11");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, version, "NAVIGATE", 32L, null, null, null);
            TrainingTask atSecond = tasks.findTask(1, 11L).orElseThrow();
            assertThat(atSecond.currentTurnId()).isEqualTo(52L);
            assertThat(atSecond.outcomeVersion()).isZero();
            TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, atSecond.stateVersion(), "NAVIGATE", 31L, null, null, null);
            TrainingTask atFirst = tasks.findTask(1, 11L).orElseThrow();
            assertThat(atFirst.currentTurnId()).isEqualTo(51L);
            TrainingExecution continued = TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, atFirst.stateVersion(), "CONTINUE", null, null, null, null);
            assertThat(continued.turnId()).isEqualTo(51L);
            atFirst = tasks.findTask(1, 11L).orElseThrow();
            assertThat(atFirst.outcomeVersion()).isZero();
            TrainingInternalAssembly.interact(
                    context, 1, UUID.randomUUID(), 11, atFirst.stateVersion(), "SKIP", 31L, null, null, null);
            TrainingTask skipped = tasks.findTask(1, 11L).orElseThrow();
            assertThat(skipped.currentTurnId()).isEqualTo(52L);
            assertThat(skipped.outcomeVersion()).isOne();
            assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.SKIPPED);
            assertThat(jdbc.queryForObject(
                            "SELECT assessment_count FROM training_mastery WHERE task_id=11", Long.class))
                    .isZero();
            TrainingExecution pending = claimAssessment(context, 52);
            context.getBean(TrainingCheckpoint.class).fail(pending, "fixture");
            long versionAfterAnswer = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, versionAfterAnswer, "NAVIGATE", 31L, null, null, null))
                    .hasMessage("INELIGIBLE");
            assertThat(turns.findTurn(1, 52L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ANSWERED);
        }
    }

    @Test
    void freeTextNavigationBindsActualIntentTargetAndRestoresWaitingQuestion() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',initial_difficulty='D2',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (32,11,1,21,?,'point 2','goal 2','D2',2)",
                UUID.randomUUID());
        assessmentQuestion(51, "first question", null, false);
        addTurn(52, 2);
        jdbc.update(
                "UPDATE training_turn SET point_id=32,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=32),actual_source_mode='GENERAL',question='{\"schemaVersion\":1,\"question\":\"second question\",\"difficulty\":\"D2\"}'::jsonb WHERE id=52");
        jdbc.update("UPDATE training_task SET last_interaction_sequence=2 WHERE id=11");
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        stub.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int call = calls.incrementAndGet();
            if (call == 2) {
                assertThat(body).contains("P1");
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"intent\":\"EXPLAIN\",\"secondaryIntents\":[],\"reason\":\"explain\",\"clarificationQuestion\":null,\"target\":{\"type\":\"KNOWLEDGE_POINT\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"P1\"}}",
                                "stop"));
                return;
            }
            if (call == 3) {
                assertThat(body).contains("goal").doesNotContain("second question");
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"content\":\"Point one explanation\",\"contentKind\":\"RELATED_EXPLANATION\",\"impact\":\"PARTIAL\"}",
                                "stop"));
                return;
            }
            assertThat(body).contains("P2");
            respondLocal(
                    exchange,
                    chatReply(
                            "{\"schemaVersion\":1,\"intent\":\"NAVIGATE\",\"secondaryIntents\":[],\"reason\":\"navigate\",\"clarificationQuestion\":null,\"target\":{\"type\":\"KNOWLEDGE_POINT\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"P2\"}}",
                            "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-intent-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerIntent(app, true);
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    51L,
                                    0,
                                    "navigate to point 2",
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class), accepted.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTask task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.currentPointId()).isEqualTo(32L);
            assertThat(task.currentTurnId()).isEqualTo(52L);
            assertThat(task.outcomeVersion()).isZero();
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 51L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            TrainingExecution explanation = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    52L,
                                    task.stateVersion(),
                                    "explain point 1",
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class),
                    explanation.id(),
                    TrainingExecutionStatus.SUCCESS);
            String delivered = context.getBean(TrainingExecutionRepository.class)
                    .findExecution(1, explanation.id())
                    .orElseThrow()
                    .result();
            assertThat(delivered).contains("Point one explanation").doesNotContain("ASSISTANCE");
            assertThat(calls.get()).isEqualTo(3);
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOCAL_FOLLOW_UP_RESUME_FORGED", "LOCAL_EXPLAIN_RESUME_FORGED"})
    void localContinuationRecoveryPreservesSourceDependencies(String scenario) throws Exception {
        assessingProtectsExistingFacts(scenario);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "CROSS_POINT",
                "INVALID_REVISION",
                "REPLACED",
                "REPLACED_INVALID_REF",
                "FORGED_TARGET",
                "CROSS_OWNER_TARGET",
                "CROSS_TASK_TARGET",
                "RESOLVED",
                "DISTINCT",
                "ROLLBACK",
                "CANCEL",
                "STALE_RUN",
                "STALE_EXECUTION",
                "ASSISTED",
                "LEGACY",
                "INSUFFICIENT",
                "NEGATIVE",
                "LOCAL",
                "LOCAL_FORGED",
                "LOCAL_REVOKED",
                "LOCAL_INSUFFICIENT",
                "LOCAL_GENERAL",
                "LOCAL_SUPPLEMENT",
                "LOCAL_DOWNGRADE",
                "LOCAL_DOWNGRADE_REVOKED",
                "LOCAL_PUBLISH_CHANGED",
                "LOCAL_FOLLOW_UP",
                "LOCAL_FOLLOW_UP_FORGED",
                "LOCAL_EXPLAIN",
                "LOCAL_EXPLAIN_FORGED",
                "LOCAL_SUPPLEMENT_STILL_INSUFFICIENT",
                "LOCAL_DOWNGRADE_REVOKE_AUTH",
                "LOCAL_FOLLOW_UP_SUPPLEMENT",
                "LOCAL_EXPLAIN_SUPPLEMENT",
                "LOCAL_VERSION_REPLACED"
            })
    void assessingProtectsExistingFacts(String scenario) throws Exception {
        assessingProtectsExistingFacts(scenario, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOCAL_INSUFFICIENT", "LOCAL_REVOKED"})
    void localAssessmentAbandonmentUsesPersistedAndCurrentBlocker(String scenario) throws Exception {
        assessingProtectsExistingFacts(scenario, true);
    }

    private void assessingProtectsExistingFacts(String scenario, boolean abandon) throws Exception {
        boolean replaced = scenario.equals("REPLACED") || scenario.equals("REPLACED_INVALID_REF");
        boolean local = scenario.startsWith("LOCAL");
        boolean supplement = scenario.startsWith("LOCAL_SUPPLEMENT");
        boolean stillInsufficient = scenario.equals("LOCAL_SUPPLEMENT_STILL_INSUFFICIENT");
        boolean downgrade = scenario.startsWith("LOCAL_DOWNGRADE");
        boolean followUp = scenario.startsWith("LOCAL_FOLLOW_UP");
        boolean explaining = scenario.startsWith("LOCAL_EXPLAIN");
        boolean successor = followUp || explaining;
        boolean forgedSuccessor = successor && scenario.endsWith("FORGED");
        boolean resumeSuccessor = scenario.contains("RESUME_FORGED");
        java.util.concurrent.atomic.AtomicBoolean forge =
                new java.util.concurrent.atomic.AtomicBoolean(forgedSuccessor);
        boolean publicationReplacement = scenario.equals("LOCAL_VERSION_REPLACED");
        boolean changedPublication = scenario.equals("LOCAL_PUBLISH_CHANGED") || publicationReplacement;
        boolean successorSupplement = successor && scenario.endsWith("SUPPLEMENT");
        java.util.concurrent.atomic.AtomicBoolean newPoint = new java.util.concurrent.atomic.AtomicBoolean();
        boolean masteryCase =
                List.of("ASSISTED", "LEGACY", "INSUFFICIENT", "NEGATIVE").contains(scenario);
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        if (successor) {
            jdbc.update("UPDATE training_task SET initial_difficulty='D2' WHERE id=11");
            jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        }
        if (!local)
            jdbc.update(
                    "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL WHERE id=11");
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        if (local) {
            jdbc.update(
                    "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(9001,3,'source.md','fixture','stub')");
            jdbc.update(
                    "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9002,9001,'{}','PUBLISHED',1,now())");
            jdbc.update("UPDATE document SET active_version_id=9002 WHERE id=9001");
            jdbc.update(
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end,embedding) VALUES(9003,3,9001,9002,0,'fact',0,4,?::vector)",
                    "[1," + "0,".repeat(1022) + "0]");
            jdbc.update(
                    "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(9011,3,'plan.md','plan-fixture','stub')");
            jdbc.update(
                    "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9012,9011,'{}','PUBLISHED',1,now())");
            jdbc.update("UPDATE document SET active_version_id=9012 WHERE id=9011");
            jdbc.update(
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end,embedding) VALUES(9013,3,9011,9012,0,'plan fact',0,9,?::vector)",
                    "[1," + "0,".repeat(1022) + "0]");
            addExecution(80, 11, "SUCCESS");
            jdbc.update(
                    "UPDATE training_execution SET action='GENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=80",
                    "{\"schemaVersion\":1,\"draftPlanVersion\":1,\"planningEvidence\":"
                            + historyEvidence(9011).replace("E1", "E2").replace("fact", "plan fact") + "}");
        }
        assessmentQuestion(51, "first question", null, local);
        String grounding = local
                ? "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"
                : "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}";
        java.util.concurrent.atomic.AtomicReference<String> reply =
                new java.util.concurrent.atomic.AtomicReference<>(assessmentCandidate(
                        masteryCase || local ? "CORRECT" : "UNKNOWN",
                        masteryCase || local ? "GOOD" : "WEAK",
                        "[]",
                        grounding));
        java.util.concurrent.atomic.AtomicReference<String> payload =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean revoke = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean changed = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> assessmentPayload =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            payload.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            sends.incrementAndGet();
            if (revoke.get()) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            if (changed.get() && publicationReplacement) {
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9022,9001,'{}','PUBLISHED',1,now())");
                jdbc.update("UPDATE document SET active_version_id=9022 WHERE id=9001");
                jdbc.update(
                        "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES(9023,3,9001,9022,0,'new',0,3)");
            } else if (changed.get()) {
                jdbc.update(
                        "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(9021,3,'new.md','new','stub')");
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9022,9021,'{}','PUBLISHED',1,now())");
                jdbc.update("UPDATE document SET active_version_id=9022 WHERE id=9021");
                jdbc.update(
                        "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES(9023,3,9021,9022,0,'new',0,3)");
            }
            String response = reply.get();
            boolean needsEvidence = successorSupplement && !payload.get().contains("plan fact");
            if (payload.get().contains("verificationTargetRefs")) {
                response =
                        "{\"schemaVersion\":2,\"question\":\"new follow up question\",\"expectedKeyPoints\":[\"snapshot\"],\"commonMisconceptions\":[],\"referenceExplanation\":\"reference\",\"evidenceIds\":[\""
                                + (forge.get() ? "E99" : successorSupplement ? "E2" : "E1")
                                + "\"],\"verificationTargetRefs\":[\"V1\"]}";
                response = citedQuestion(response);
            } else if (payload.get().contains("contentKind")) {
                response =
                        "{\"schemaVersion\":1,\"content\":\"local hint\",\"contentKind\":\"HINT\",\"impact\":\"PARTIAL\",\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\""
                                + (forge.get() ? "E99" : successorSupplement ? "E2" : "E1") + "\"]}";
            } else {
                assessmentPayload.set(payload.get());
                if (supplement && !stillInsufficient && payload.get().contains("plan fact"))
                    response = assessmentCandidate(
                            "UNKNOWN", "PROFICIENT", "[]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E2\"]}");
            }
            if (newPoint.get() && payload.get().contains("verificationTargetRefs"))
                response = response.replace("[\"V1\"]", "[]");
            if (needsEvidence && payload.get().contains("verificationTargetRefs"))
                response = response.replace("[\"E2\"]", "[]");
            if (needsEvidence && payload.get().contains("contentKind"))
                response = response.replace("LOCAL_EVIDENCE", "INSUFFICIENT_EVIDENCE")
                        .replace("[\"E2\"]", "[]");
            respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        TrainingDispatch.Worker idle = new TrainingDispatch.Worker() {
            public boolean available() {
                return false;
            }

            public void execute(TrainingExecution execution) {
                throw new AssertionError("Unexpected dispatch");
            }
        };
        try (AnnotationConfigApplicationContext context = repositoryContext(idle, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-assessment-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            if (local) {
                app.registerBean(JdbcTemplate.class, () -> jdbc);
                app.registerBean(RetrievalService.class, () -> {
                    RetrievalService service = org.mockito.Mockito.mock(RetrievalService.class);
                    org.mockito.Mockito.when(service.searchWithSnapshot(
                                    org.mockito.ArgumentMatchers.anyLong(),
                                    org.mockito.ArgumentMatchers.anyString(),
                                    org.mockito.ArgumentMatchers.anyList(),
                                    org.mockito.ArgumentMatchers.any(),
                                    org.mockito.ArgumentMatchers.any()))
                            .thenAnswer(invocation -> {
                                com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot snapshot =
                                        invocation.getArgument(4);
                                com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy strategy =
                                        ((java.util.List<
                                                                com.lnjecit.knowledge.assistant.retrieval.model
                                                                        .RetrievalStrategy>)
                                                        invocation.getArgument(2))
                                                .getFirst();
                                return List.of(new com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult(
                                        supplement || successorSupplement || newPoint.get()
                                                ? List.of(
                                                        new com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk(
                                                                9013L,
                                                                9011L,
                                                                9012L,
                                                                3L,
                                                                "plan fact",
                                                                0,
                                                                9,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                1))
                                                : List.of(),
                                        new com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics(
                                                strategy,
                                                strategy,
                                                false,
                                                supplement || successorSupplement || newPoint.get()
                                                        ? com.lnjecit.knowledge.assistant.retrieval.model
                                                                .RetrievalStatus.SUCCESS
                                                        : com.lnjecit.knowledge.assistant.retrieval.model
                                                                .RetrievalStatus.EMPTY_RESULT,
                                                snapshot.snapshotHash(),
                                                invocation.getArgument(3),
                                                List.of(),
                                                null)));
                            });
                    return service;
                });
                app.register(
                        PublishedVersionSnapshotRepository.class,
                        PublishedVersionSnapshotService.class,
                        TrainingLocalContext.class);
            }
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingExecution initialAssessment = claimAssessment(context, 51);
            TrainingInternalAssembly.runAssessing(context, initialAssessment);
            TrainingTurn first = turns.findTurn(1, 51L).orElseThrow();
            assertThat(first.status())
                    .as(() -> executionDiagnostic(context, initialAssessment.id()))
                    .isEqualTo(TrainingTurnStatus.ASSESSED);
            String target = assessmentTarget(first, "V1");
            long current = 52;
            if (scenario.equals("DISTINCT") || scenario.equals("RESOLVED")) {
                assessmentQuestion(
                        52, "second question", scenario.equals("RESOLVED") ? "[" + target + "]" : null, false);
                if (scenario.equals("RESOLVED"))
                    reply.set(assessmentCandidate("CORRECT", "GOOD", "[\"V1\"]", grounding));
                TrainingInternalAssembly.runAssessing(context, claimAssessment(context, 52));
                if (scenario.equals("DISTINCT"))
                    target += "," + assessmentTarget(turns.findTurn(1, 52L).orElseThrow(), "V2");
                current = 53;
            }
            if (scenario.equals("CROSS_POINT")) {
                jdbc.update(
                        "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES(32,11,1,21,?,'other','goal','recommended',2)",
                        UUID.randomUUID());
                UUID otherKey =
                        jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=32", UUID.class);
                target = target.replace(first.pointKey().toString(), otherKey.toString());
            }
            if (scenario.equals("INVALID_REVISION"))
                jdbc.update(
                        "UPDATE training_turn SET assessment=jsonb_set(assessment,'{revisions,0,valid}','false') WHERE id=51");
            if (scenario.equals("FORGED_TARGET")) target = target.replace("\"F1\"", "\"missing\"");
            if (scenario.equals("CROSS_OWNER_TARGET") || scenario.equals("CROSS_TASK_TARGET")) {
                if (scenario.equals("CROSS_OWNER_TARGET"))
                    jdbc.update("UPDATE training_task SET owner_user_id=2 WHERE id=12");
                jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES(12,1,'DRAFT','goal')");
                jdbc.update(
                        "INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order) SELECT 22,12,1,module_key,title,description,priority,target_depth,sort_order FROM training_module WHERE id=21");
                jdbc.update(
                        "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) SELECT 33,12,1,22,point_key,title,objective,recommended_difficulty,sort_order FROM training_knowledge_point WHERE id=31");
                jdbc.update(
                        "INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,actual_source_mode,question,question_interaction_sequence,last_interaction_sequence) SELECT 60,12,1,1,22,33,point_key,'CLOSED','GENERAL','{\"schemaVersion\":1}',1,1 FROM training_knowledge_point WHERE id=33");
                target = target.replace("\"sourceTurnId\":\"51\"", "\"sourceTurnId\":\"60\"");
                assertThat(turns.findTurn(1, 60L).isPresent()).isEqualTo(scenario.equals("CROSS_TASK_TARGET"));
            }
            assessmentQuestion(
                    current, "verification question", local || masteryCase ? null : "[" + target + "]", local);
            if (replaced) {
                // 先冻结原题，再模拟历史纠正。替代修订保留同名阻塞，但其修订身份不同。
                ObjectNode history = (ObjectNode) r1Json(first.assessment());
                ObjectNode old = (ObjectNode) history.path("revisions").get(0);
                String replacementId = UUID.randomUUID().toString();
                ObjectNode replacement = old.deepCopy();
                replacement
                        .put("revisionId", replacementId)
                        .put("outcomeVersion", old.path("outcomeVersion").asLong() + 1)
                        .put("replacesRevisionId", old.path("revisionId").asText())
                        .put("correctionReason", "fixture correction");
                ((ObjectNode) replacement.path("blockingFindings").get(0)).put("sourceRevisionId", replacementId);
                old.put("valid", false);
                history.withArray("revisions").add(replacement);
                history.put("effectiveRevisionId", replacementId);
                jdbc.update("UPDATE training_turn SET assessment=CAST(? AS jsonb) WHERE id=51", history.toString());
                jdbc.update(
                        """
                        UPDATE training_mastery SET latest_assessment_revision_id=?,
                            effective_basis=jsonb_set(effective_basis,'{items,0,revisionId}',to_jsonb(?::text))
                        WHERE task_id=11 AND point_key=?
                        """,
                        UUID.fromString(replacementId),
                        replacementId,
                        first.pointKey());
                jdbc.update("UPDATE training_task SET outcome_version=outcome_version+1 WHERE id=11");
            }
            if (publicationReplacement) {
                jdbc.update(
                        "UPDATE training_turn SET question=question || '{\"questionType\":\"OPEN_ENDED\",\"generationMode\":\"INITIAL\",\"evidenceIds\":[\"E1\"]}'::jsonb WHERE id=?",
                        current);
            }
            if (scenario.equals("CROSS_POINT")) {
                jdbc.update("UPDATE training_task SET current_turn_id=NULL,current_point_id=32 WHERE id=11");
                jdbc.update(
                        "UPDATE training_turn SET point_id=32,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=32) WHERE id=?",
                        current);
                jdbc.update("UPDATE training_task SET current_turn_id=? WHERE id=11", current);
            }
            if (scenario.equals("ASSISTED")) {
                long version = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                TrainingExecution assist = TrainingInternalAssembly.accept(
                                context.getBean(TrainingAdmission.class),
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.FREE_TEXT, current, version))
                        .execution();
                TrainingInternalAssembly.deliver(
                                checkpoint,
                                context.getBean(TrainingPendingQueue.class)
                                        .claim(assist.id(), TEST_NODE_SUPPORT)
                                        .orElseThrow(),
                                new TrainingWorker.StepResult("FINISHED", "{}", true, row -> {}),
                                TrainingAnswerQualification.DeliveredContent.HINT)
                        .orElseThrow();
            }
            TrainingExecution run;
            if (downgrade) {
                long version = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                TrainingExecution authorization = TrainingInternalAssembly.interact(
                        context, 1, UUID.randomUUID(), 11, version, "AUTHORIZE_GENERAL", 31L, null, null, null);
                assertThat(authorization.result()).contains("generalAuthorization");
                if (scenario.equals("LOCAL_DOWNGRADE_REVOKE_AUTH")) {
                    long versionAfterAuthorization =
                            jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    TrainingInternalAssembly.interact(
                            context,
                            1,
                            UUID.randomUUID(),
                            11,
                            versionAfterAuthorization,
                            "REVOKE_GENERAL",
                            31L,
                            null,
                            null,
                            null);
                    long revokedVersion =
                            jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    TrainingAdmission.Command rejected = new TrainingAdmission.Command(
                            TrainingAdmission.Action.ANSWER,
                            11,
                            current,
                            revokedVersion,
                            "answer",
                            null,
                            true,
                            null,
                            null);
                    assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                                    context.getBean(TrainingAdmission.class), 1, UUID.randomUUID(), rejected))
                            .hasMessage("INELIGIBLE");
                    assertThat(turns.findTurn(1, current).orElseThrow().status())
                            .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                    assertThat(sends.get()).isOne();
                    return;
                }
                long state = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                TrainingAdmission.Command command = new TrainingAdmission.Command(
                        TrainingAdmission.Action.ANSWER, 11, current, state, "answer", null, true, null, null);
                TrainingExecution pending = TrainingInternalAssembly.accept(
                                context.getBean(TrainingAdmission.class), 1, UUID.randomUUID(), command)
                        .execution();
                run = context.getBean(TrainingPendingQueue.class)
                        .claim(pending.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
                assertThat(run.actualSourceMode()).isEqualTo("GENERAL");
                if (scenario.endsWith("REVOKED")) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            } else run = claimAssessment(context, current);
            if (scenario.equals("LEGACY"))
                jdbc.update(
                        "UPDATE training_turn SET answer_snapshot=CAST(? AS jsonb) WHERE id=?", run.input(), current);
            TrainingTurn answer = turns.findTurn(1, current).orElseThrow();
            TrainingMastery prior =
                    mastery.findMastery(1, 11L, first.pointKey()).orElseThrow();
            long outcomeVersion =
                    jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class);
            long stateVersion = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
            TrainingTurn sourceBeforeAssessment = turns.findTurn(1, 51L).orElseThrow();
            int beforeSends = sends.get();
            String outcome = scenario.equals("INSUFFICIENT") || scenario.equals("LOCAL_INSUFFICIENT")
                    ? "INSUFFICIENT"
                    : scenario.equals("NEGATIVE") || local ? "UNKNOWN" : "CORRECT";
            String level = scenario.equals("NEGATIVE") ? "WEAK" : "PROFICIENT";
            String refs = local || masteryCase || scenario.equals("REPLACED")
                    ? "[]"
                    : scenario.equals("DISTINCT") ? "[\"V1\",\"V2\"]" : "[\"V1\"]";
            if (scenario.equals("LOCAL_FORGED")) grounding = grounding.replace("E1", "E2");
            if (scenario.equals("LOCAL_GENERAL")) grounding = "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}";
            if (scenario.equals("LOCAL_INSUFFICIENT") || supplement)
                grounding = "{\"basis\":\"INSUFFICIENT_EVIDENCE\",\"evidenceIds\":[]}";
            if (downgrade) grounding = "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}";
            String candidate = assessmentCandidate(outcome, level, refs, grounding);
            if (successor) candidate = candidate.replace("WAIT_USER", followUp ? "FOLLOW_UP" : "EXPLAIN");
            changed.set(changedPublication);
            reply.set(candidate);
            revoke.set(scenario.equals("LOCAL_REVOKED"));
            if (List.of("ROLLBACK", "CANCEL", "STALE_RUN", "STALE_EXECUTION").contains(scenario)) {
                TrainingWorker.StepResult result = TrainingInternalAssembly.assessed(context, run, candidate);
                if (scenario.equals("ROLLBACK")) {
                    jdbc.execute(
                            "CREATE FUNCTION reject_assessed() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.status='SUCCESS' THEN RAISE EXCEPTION 'test rollback'; END IF; RETURN NEW; END $$");
                    jdbc.execute(
                            "CREATE TRIGGER reject_assessed BEFORE UPDATE ON training_execution FOR EACH ROW EXECUTE FUNCTION reject_assessed()");
                    assertThatThrownBy(() -> checkpoint.commit(run, result)).hasMessageContaining("test rollback");
                } else {
                    if (scenario.equals("CANCEL"))
                        context.getBean(TrainingCancellation.class).cancel(1, 11, run.id());
                    if (scenario.equals("STALE_RUN"))
                        jdbc.update("UPDATE training_execution SET run_version=run_version+1 WHERE id=?", run.id());
                    if (scenario.equals("STALE_EXECUTION")) {
                        checkpoint.fail(run, "TEST_FAILURE");
                        addExecution(999, 11, "PENDING");
                    }
                    assertThat(checkpoint.commit(run, result)).isEmpty();
                }
            } else if (scenario.equals("LOCAL_REVOKED") || changedPublication) {
                assertThatThrownBy(() -> TrainingInternalAssembly.runAssessing(context, run))
                        .isInstanceOf(RuntimeException.class);
            } else TrainingInternalAssembly.runAssessing(context, run);
            TrainingTurn after = turns.findTurn(1, current).orElseThrow();
            assertThat(after.userAnswer()).isEqualTo(answer.userAnswer());
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey()))
                    .isEqualTo(scenario.equals("CROSS_POINT") ? 1 : current - 50);
            if (replaced) {
                assertThat(sends.get()).isEqualTo(beforeSends + 1);
                JsonNode request = r1Json(assessmentPayload.get());
                JsonNode input =
                        r1Json(request.path("messages").get(1).path("content").asText());
                assertThat(input.path("verificationTargets").isArray()).isTrue();
                assertThat(input.path("verificationTargets").isEmpty()).isTrue();
                assertThat(input.path("question").has("verificationTargets")).isFalse();
                assertThat(input.path("answer").asText()).isEqualTo(answer.userAnswer());
                assertThat(after.question()).isEqualTo(answer.question());
                assertThat(after.answerSnapshot()).isEqualTo(answer.answerSnapshot());
                assertThat(after.answerExecutionId()).isEqualTo(answer.answerExecutionId());
                JsonNode frozen =
                        r1Json(after.question()).path("verificationTargets").get(0);
                assertThat(frozen).isEqualTo(r1Json(target));
                assertThat(frozen.path("sourceRevisionId"))
                        .isEqualTo(r1Json(first.assessment()).path("effectiveRevisionId"));
                assertThat(turns.findTurn(1, 51L)).contains(sourceBeforeAssessment);
                JsonNode replacement = r1Json(sourceBeforeAssessment.assessment())
                        .path("revisions")
                        .get(1);
                assertThat(replacement.path("valid").booleanValue()).isTrue();
                assertThat(replacement
                                .path("blockingFindings")
                                .get(0)
                                .path("sourceRevisionId")
                                .asText())
                        .isEqualTo(prior.latestAssessmentRevisionId().toString());
                assertThat(replacement.path("resolvedBlockingFindings").isEmpty())
                        .isTrue();
                assertThat(budgetValue("training_execution", run.id(), "known", "CHAT"))
                        .isOne();
                assertThat(budgetValue("training_execution", run.id(), "known", "TOKENS"))
                        .isEqualTo(40);
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(2);
                assertThat(budgetValue("training_task", 11, "known", "TOKENS")).isEqualTo(80);
                assertThat(budgetValue("training_task", 11, "pending", "CHAT")).isZero();
                TrainingExecution result = context.getBean(TrainingExecutionRepository.class)
                        .findExecution(1, run.id())
                        .orElseThrow();
                TrainingMastery actual =
                        mastery.findMastery(1, 11L, first.pointKey()).orElseThrow();
                if (scenario.equals("REPLACED")) {
                    assertThat(result.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
                    assertThat(after.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                    JsonNode document = r1Json(after.assessment());
                    assertThat(document.path("revisions").size()).isOne();
                    JsonNode revision = document.path("revisions").get(0);
                    assertThat(revision.path("valid").booleanValue()).isTrue();
                    assertThat(revision.path("independentPositiveEvidence").booleanValue())
                            .isTrue();
                    assertThat(revision.path("resolvedBlockingFindings").isEmpty())
                            .isTrue();
                    assertThat(revision.path("decision").path("allowedActions").toString())
                            .doesNotContain("NEXT_POINT", "NEXT_MODULE", "COMPLETE");
                    assertThat(revision.path("outcomeVersion").asLong()).isEqualTo(outcomeVersion + 1);
                    assertThat(document.path("effectiveRevisionId")).isEqualTo(revision.path("revisionId"));
                    assertThat(actual.assessmentCount()).isEqualTo(prior.assessmentCount() + 1);
                    assertThat(actual.latestAssessmentRevisionId().toString())
                            .isEqualTo(revision.path("revisionId").asText());
                    assertThat(actual.effectiveBasis())
                            .contains(
                                    prior.latestAssessmentRevisionId().toString(),
                                    revision.path("revisionId").asText());
                    assertThat(actual.masteryLevel()).isEqualTo("PROFICIENT");
                } else {
                    assertThat(result.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                    assertThat(result.errorCode()).isEqualTo("INELIGIBLE");
                    assertThat(after).isEqualTo(answer);
                    assertThat(after.assessment()).isNull();
                    assertThat(turns.isPendingAssessment(1, after)).isTrue();
                    assertThat(turns.canEvaluatePending(1, after)).isTrue();
                    assertThat(actual).isEqualTo(prior);
                }
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(outcomeVersion + (scenario.equals("REPLACED") ? 1 : 0));
                assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(stateVersion + (scenario.equals("REPLACED") ? 1 : 0));
                return;
            }
            boolean success = masteryCase
                    || scenario.equals("DISTINCT")
                    || scenario.equals("LOCAL")
                    || (supplement && !stillInsufficient)
                    || successor
                    || scenario.equals("LOCAL_DOWNGRADE");
            if (success) {
                assertThat(after.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                tools.jackson.databind.JsonNode revision = tools.jackson.databind.json.JsonMapper.builder()
                        .build()
                        .readTree(after.assessment())
                        .path("revisions")
                        .get(0);
                boolean valid = !List.of("LEGACY", "INSUFFICIENT").contains(scenario);
                assertThat(revision.path("valid").asBoolean()).isEqualTo(valid);
                assertThat(revision.path("independentPositiveEvidence").asBoolean())
                        .isEqualTo(scenario.equals("DISTINCT"));
                assertThat(revision.path("mastery").path("proposedLevel").asText())
                        .isEqualTo(level);
                String applied =
                        scenario.equals("DISTINCT") ? "PROFICIENT" : scenario.equals("NEGATIVE") ? "WEAK" : "GOOD";
                assertThat(revision.path("mastery").path("appliedLevel").asText())
                        .isEqualTo(applied);
                TrainingMastery actual =
                        mastery.findMastery(1, 11L, answer.pointKey()).orElseThrow();
                if (valid) {
                    assertThat(actual.masteryLevel()).isEqualTo(applied);
                    assertThat(actual.assessmentCount()).isEqualTo(prior.assessmentCount() + 1);
                    assertThat(actual.latestAssessmentRevisionId().toString())
                            .isEqualTo(revision.path("revisionId").asText());
                    assertThat(actual.effectiveBasis())
                            .contains(revision.path("revisionId").asText());
                } else assertThat(actual).isEqualTo(prior);
                assertThat(revision.path("blockingFindings").size()).isEqualTo(outcome.equals("UNKNOWN") ? 1 : 0);
                assertThat(revision.path("resolvedBlockingFindings").size())
                        .isEqualTo(scenario.equals("DISTINCT") ? 2 : 0);
                for (tools.jackson.databind.JsonNode fact : revision.path("resolvedBlockingFindings")) {
                    assertThat(fact.path("verificationRevisionId").asText())
                            .isEqualTo(revision.path("revisionId").asText());
                    assertThat(fact.path("verificationTurnId").asText()).isEqualTo(Long.toString(current));
                }
                assertThat(actual.latestAssessmentTurnId()).isEqualTo(valid ? current : prior.latestAssessmentTurnId());
                if (local) {
                    tools.jackson.databind.json.JsonMapper json =
                            tools.jackson.databind.json.JsonMapper.builder().build();
                    tools.jackson.databind.JsonNode request = json.readTree(assessmentPayload.get());
                    tools.jackson.databind.JsonNode input = json.readTree(
                            request.path("messages").get(1).path("content").asText());
                    assertThat(input.path("evidence").size()).isEqualTo(downgrade ? 0 : supplement ? 2 : 1);
                    if (!downgrade) {
                        assertThat(input.path("evidence").get(0).path("id").asText())
                                .isEqualTo("E1");
                        assertThat(input.path("evidence").get(0).path("content").asText())
                                .isEqualTo("fact");
                        assertThat(revision.path("grounding")
                                        .path("evidenceIds")
                                        .get(0)
                                        .asText())
                                .isEqualTo(supplement ? "E2" : "E1");
                    }
                    assertThat(revision.path("actualSourceMode").asText()).isEqualTo(downgrade ? "GENERAL" : "LOCAL");
                    assertThat(revision.path("evidenceAudit")
                                    .path("actualEvidence")
                                    .size())
                            .isEqualTo(downgrade ? 0 : supplement ? 2 : 1);
                    assertThat(revision.path("sourceDependencies").size()).isEqualTo(2);
                    assertThat(revision.path("sourceDependencies")
                                    .get(0)
                                    .path("chunkId")
                                    .asLong())
                            .isEqualTo(9013);
                    assertThat(revision.path("sourceDependencies")
                                    .get(1)
                                    .path("chunkId")
                                    .asLong())
                            .isEqualTo(9003);
                    assertThat(revision.path("blockingFindings")
                                    .get(0)
                                    .path("sourceRevisionId")
                                    .asText())
                            .isEqualTo(revision.path("revisionId").asText());
                }
            } else {
                assertThat(after.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
                assertThat(after.assessment()).isNull();
                assertThat(mastery.findMastery(1, 11L, first.pointKey())).contains(prior);
                if (scenario.equals("CROSS_POINT"))
                    assertThat(mastery.findMastery(1, 11L, answer.pointKey())).isEmpty();
                if (!local) {
                    assertThat(sends.get()).isEqualTo(beforeSends);
                    if (scenario.endsWith("_TARGET")) {
                        TrainingExecution failed = context.getBean(TrainingExecutionRepository.class)
                                .findExecution(1, run.id())
                                .orElseThrow();
                        assertThat(failed.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                        assertThat(failed.errorCode()).isEqualTo("INELIGIBLE");
                    }
                } else {
                    assertThat(after.actualSourceMode()).isEqualTo("LOCAL");
                    assertThat(sends.get())
                            .isEqualTo(beforeSends
                                    + (scenario.equals("LOCAL_DOWNGRADE_REVOKED") ? 0 : stillInsufficient ? 2 : 1));
                    TrainingExecution failed = context.getBean(TrainingExecutionRepository.class)
                            .findExecution(1, run.id())
                            .orElseThrow();
                    assertThat(failed.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                    if (scenario.equals("LOCAL_INSUFFICIENT") || stillInsufficient)
                        assertThat(failed.errorCode()).isEqualTo("LOCAL_INSUFFICIENT_EVIDENCE");
                    if (scenario.equals("LOCAL_REVOKED")
                            || changedPublication
                            || scenario.equals("LOCAL_DOWNGRADE_REVOKED"))
                        assertThat(failed.errorCode()).isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                }
            }
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(outcomeVersion + (success ? 1 : 0));
            if (successor) {
                TrainingExecution delivered = context.getBean(TrainingExecutionRepository.class)
                        .findExecution(1, run.id())
                        .orElseThrow();
                assertThat(delivered.status())
                        .as("successor error=%s", delivered.errorCode())
                        .isEqualTo(forgedSuccessor ? TrainingExecutionStatus.FAILED : TrainingExecutionStatus.SUCCESS);
                if (followUp && !forgedSuccessor) {
                    Long newTurn =
                            jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id=11", Long.class);
                    TrainingTurn generated = turns.findTurn(1, newTurn).orElseThrow();
                    assertThat(generated.parentTurnId()).isEqualTo(current);
                    assertThat(generated.evidence()).contains("actualEvidence", "derivedDependencies");
                }
                if (explaining)
                    assertThat(delivered.result().contains("explanationEvidence"))
                            .isEqualTo(!forgedSuccessor);
            }
            if (!scenario.equals("CANCEL") && !(followUp && !forgedSuccessor))
                assertThat(jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(stateVersion + (success ? 1 : 0));
            if (local) {
                RetrievalService retrieval = context.getBean(RetrievalService.class);
                if (scenario.equals("LOCAL_INSUFFICIENT") || supplement || successorSupplement)
                    org.mockito.Mockito.verify(retrieval)
                            .searchWithSnapshot(
                                    org.mockito.ArgumentMatchers.anyLong(),
                                    org.mockito.ArgumentMatchers.anyString(),
                                    org.mockito.ArgumentMatchers.anyList(),
                                    org.mockito.ArgumentMatchers.any(),
                                    org.mockito.ArgumentMatchers.any());
                else org.mockito.Mockito.verifyNoInteractions(retrieval);
            }
            assertThat(after.answerSnapshot()).isEqualTo(answer.answerSnapshot());
            assertThat(after.answerExecutionId()).isEqualTo(answer.answerExecutionId());
            if (publicationReplacement) {
                assertThat(context.getBean(TrainingQuestionCheckpoint.class).currentQuestion(1, 11))
                        .isPresent();
            }
            if (local && success) {
                TrainingQuestionCheckpoint view = context.getBean(TrainingQuestionCheckpoint.class);
                String revisionId = tools.jackson.databind.json.JsonMapper.builder()
                        .build()
                        .readTree(after.assessment())
                        .path("revisions")
                        .get(0)
                        .path("revisionId")
                        .asText();
                assertThat(view.assessmentContent(1, 11, current, revisionId)).isPresent();
                if (explaining)
                    assertThat(view.assistanceContent(1, 11, run.id())).hasSize(forgedSuccessor ? 0 : 1);
                if (followUp && !forgedSuccessor) {
                    Long newTurn =
                            jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id=11", Long.class);
                    reply.set(assessmentCandidate(
                            "CORRECT", "GOOD", "[\"V1\"]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"));
                    TrainingInternalAssembly.runAssessing(context, claimAssessment(context, newTurn));
                    TrainingTurn verified = turns.findTurn(1, newTurn).orElseThrow();
                    assertThat(verified.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                    assertThat(verified.assessment()).contains("resolvedBlockingFindings", "verificationTurnId");
                }
                if (scenario.equals("LOCAL_EXPLAIN")) {
                    long version =
                            jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, version, "REANSWER", 31L, current, null, null);
                    Long retryId =
                            jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id=11", Long.class);
                    TrainingTurn retry = turns.findTurn(1, retryId).orElseThrow();
                    assertThat(retry.retryOfTurnId()).isEqualTo(current);
                    assertThat(retry.evidence()).contains("derivedDependencies", "9013");
                    assertThat(turns.findTurn(1, current).orElseThrow().answerSnapshot())
                            .isEqualTo(after.answerSnapshot());
                }
                if (resumeSuccessor) {
                    TrainingRetry retry = context.getBean(TrainingRetry.class);
                    TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                    TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
                    long state = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    TrainingRetry.Request initial = new TrainingRetry.Request(run.id(), state);
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), initial))
                            .hasMessage("INELIGIBLE");
                    TrainingRetry.Request request;
                    if (followUp) {
                        // 单链仍有 CHAT 额度，但确实无法预占必要检索资源，证明跨链恢复资格。
                        TrainingExecution retried = retry.retry(1, 11, UUID.randomUUID(), initial);
                        TrainingExecution generation =
                                queue.claim(retried.id(), TEST_NODE_SUPPORT).orElseThrow();
                        TrainingCallBudget calls = context.getBean(TrainingCallBudget.class);
                        for (int i = 0; i < 3; i++) {
                            TrainingBudget.Call call = new TrainingBudget.Call(
                                    TrainingBudget.Resource.RETRIEVAL,
                                    TrainingBudget.Node.QUESTIONING,
                                    TrainingBudget.Attempt.NORMAL,
                                    i,
                                    0,
                                    0);
                            TrainingCallBudget.Permit permit =
                                    calls.reserve(generation, call).orElseThrow();
                            assertThat(calls.settle(generation, permit, TrainingBudget.Outcome.KNOWN, usage(0, 0)))
                                    .isTrue();
                        }
                        TrainingBudget.Call blocked = new TrainingBudget.Call(
                                TrainingBudget.Resource.RETRIEVAL,
                                TrainingBudget.Node.QUESTIONING,
                                TrainingBudget.Attempt.NORMAL,
                                3,
                                0,
                                0);
                        assertThatThrownBy(() -> calls.reserve(generation, blocked))
                                .hasMessage("Training budget exhausted");
                        context.getBean(TrainingCheckpoint.class).fail(generation, "BUDGET_EXCEEDED");
                        request = new TrainingRetry.Request(retried.id(), state);
                        assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                                .hasMessage("INELIGIBLE");
                        String saved =
                                jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=11", String.class);
                        jdbc.update(
                                "UPDATE training_task SET budget=jsonb_set(budget,'{known,RETRIEVAL}','300') WHERE id=11");
                        assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), request))
                                .hasMessage("INELIGIBLE");
                        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", saved);
                    } else {
                        jdbc.update(
                                "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                                run.id());
                        request = initial;
                    }
                    jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                    forge.set(false);
                    int beforeResume = sends.get();
                    TrainingExecution denied = retry.resumeContinuation(1, 11, UUID.randomUUID(), request);
                    TrainingInternalAssembly.runAssessing(
                            context, queue.claim(denied.id(), TEST_NODE_SUPPORT).orElseThrow());
                    TrainingExecution failed =
                            executions.findExecution(1, denied.id()).orElseThrow();
                    assertThat(failed.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                    assertThat(failed.errorCode()).isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                    assertThat(sends.get()).isEqualTo(beforeResume);
                    assertThat(turns.findTurn(1, current).orElseThrow()).isEqualTo(after);
                    jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                    jdbc.update(
                            "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                            denied.id());
                    TrainingExecution resumed = retry.resumeContinuation(
                            1, 11, UUID.randomUUID(), new TrainingRetry.Request(denied.id(), state));
                    TrainingInternalAssembly.runAssessing(
                            context,
                            queue.claim(resumed.id(), TEST_NODE_SUPPORT).orElseThrow());
                    TrainingExecution delivered =
                            executions.findExecution(1, resumed.id()).orElseThrow();
                    assertThat(delivered.status())
                            .as("error=%s", delivered.errorCode())
                            .isEqualTo(TrainingExecutionStatus.SUCCESS);
                    assertThat(delivered.result()).contains("DELIVERED", "sourceDependencies", "9003", "9013");
                    assertThat(executions
                                    .findExecution(1, denied.id())
                                    .orElseThrow()
                                    .result())
                            .contains("DELIVERED");
                    assertThat(executions
                                    .findExecution(1, run.id())
                                    .orElseThrow()
                                    .result())
                            .contains("DELIVERED");
                    assertThat(sends.get()).isEqualTo(beforeResume + 1);
                    assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                            .isEqualTo(outcomeVersion + 1);
                    assertThat(turns.findTurn(1, current).orElseThrow().assessment())
                            .isEqualTo(after.assessment());
                    assertThat(turns.findTurn(1, current).orElseThrow().answerSnapshot())
                            .isEqualTo(after.answerSnapshot());
                }
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                assertThat(view.assessmentContent(1, 11, current, revisionId)).isEmpty();
                if (explaining)
                    assertThat(view.assistanceContent(1, 11, run.id())).isEmpty();
                assertThat(turns.findTurn(1, current).orElseThrow().userAnswer())
                        .isEqualTo(after.userAnswer());
                assertThat(turns.findTurn(1, current).orElseThrow().assessment())
                        .isEqualTo(after.assessment());
                if (scenario.equals("LOCAL")) {
                    jdbc.update("UPDATE training_task SET initial_difficulty='D2' WHERE id=11");
                    jdbc.update(
                            "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES(32,11,1,21,?,'new point','new objective','D2',2)",
                            UUID.randomUUID());
                    long version =
                            jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
                    newPoint.set(true);
                    TrainingExecution pending = TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, version, "NAVIGATE", 32L, null, null, null);
                    TrainingInternalAssembly.runAssessing(
                            context,
                            context.getBean(TrainingPendingQueue.class)
                                    .claim(pending.id(), TEST_NODE_SUPPORT)
                                    .orElseThrow());
                    TrainingExecution delivered = context.getBean(TrainingExecutionRepository.class)
                            .findExecution(1, pending.id())
                            .orElseThrow();
                    assertThat(delivered.status())
                            .as("navigation error=%s", delivered.errorCode())
                            .isEqualTo(TrainingExecutionStatus.SUCCESS);
                    Long generatedId =
                            jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id=11", Long.class);
                    TrainingTurn generated = turns.findTurn(1, generatedId).orElseThrow();
                    assertThat(generated.pointId()).isEqualTo(32L);
                    assertThat(generated.evidence()).contains("9013").doesNotContain("9003");
                    org.mockito.Mockito.verify(context.getBean(RetrievalService.class))
                            .searchWithSnapshot(
                                    org.mockito.ArgumentMatchers.anyLong(),
                                    org.mockito.ArgumentMatchers.contains("new point"),
                                    org.mockito.ArgumentMatchers.anyList(),
                                    org.mockito.ArgumentMatchers.any(),
                                    org.mockito.ArgumentMatchers.any());
                }
            }
            if (abandon) {
                TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
                TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
                TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
                TrainingAssessmentDisposition.Request request =
                        new TrainingAssessmentDisposition.Request(run.id(), current, task.stateVersion(), true);
                int beforeAbandon = sends.get();
                if (scenario.equals("LOCAL_REVOKED")) {
                    // 来源恢复后旧失权错误不再证明当前阻断，不能仅按客户端理由放弃。
                    jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                    assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, UUID.randomUUID(), request))
                            .hasMessage("INELIGIBLE");
                    jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                }
                TrainingExecution receipt = dispositions.abandonAssessment(1, 11, UUID.randomUUID(), request);
                assertThat(receipt.result())
                        .contains(
                                scenario.equals("LOCAL_REVOKED")
                                        ? "LOCAL_SOURCE_UNAVAILABLE"
                                        : "LOCAL_INSUFFICIENT_EVIDENCE");
                assertThat(turns.assessmentDisposition(1, 11, current))
                        .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
                assertThat(turns.hasUnprocessedAnswer(1, 11)).isFalse();
                assertThat(sends.get()).isEqualTo(beforeAbandon);
                assertThat(turns.findTurn(1, current).orElseThrow()).isEqualTo(after);
                assertThat(mastery.findMastery(1, 11L, answer.pointKey()).orElseThrow())
                        .isEqualTo(prior);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(task.outcomeVersion() + 1);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                TrainingRetry.Request recovery = new TrainingRetry.Request(run.id(), task.stateVersion() + 1);
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class).retry(1, 11, UUID.randomUUID(), recovery))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                                .resumeAssessment(1, 11, UUID.randomUUID(), recovery))
                        .hasMessage("INELIGIBLE");
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ANSWER_BEFORE", "ANSWER_DURING", "ANSWER_SUCCESS", "ANSWER_FORGED",
                "NAVIGATE_BEFORE", "NAVIGATE_DURING", "NAVIGATE_SUCCESS", "NAVIGATE_FORGED",
                "EXPLAIN_BEFORE", "EXPLAIN_DURING", "EXPLAIN_SUCCESS", "EXPLAIN_FORGED"
            })
    void intentSuccessorsInheritActualSourceDependencies(String scenario) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("upstream history"));
        r1Document(9021, List.of("new point fact"));
        r1Document(9031, List.of("unconsumed history"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        addTurn(52, 1);
        jdbc.update(
                "UPDATE training_turn SET status='CLOSED',question='{\"schemaVersion\":1,\"question\":\"consumed historical question\"}'::jsonb,evidence=CAST(? AS jsonb) WHERE id=52",
                r1Audit(9011, List.of("upstream history")));
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (33,11,1,21,?,'unrelated point','other goal','D2',3)",
                UUID.randomUUID());
        addTurn(53, 2);
        jdbc.update(
                "UPDATE training_turn SET status='CLOSED',point_id=33,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=33),question='{\"schemaVersion\":1,\"question\":\"unconsumed historical question\"}'::jsonb,evidence=CAST(? AS jsonb) WHERE id=53",
                r1Audit(9031, List.of("unconsumed history")));
        jdbc.update("UPDATE training_task SET last_interaction_sequence=2 WHERE id=11");
        assessmentQuestion(51, "current question", null, true);
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES (32,11,1,21,?,'point 2','goal 2','D2',2)",
                UUID.randomUUID());

        String action = scenario.split("_")[0];
        boolean before = scenario.endsWith("BEFORE");
        boolean during = scenario.endsWith("DURING");
        boolean forged = scenario.endsWith("FORGED");
        boolean success = scenario.endsWith("SUCCESS");
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> laterPayload =
                new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int call = sends.incrementAndGet();
            if (call == 1) {
                String target = action.equals("NAVIGATE")
                        ? "{\"type\":\"KNOWLEDGE_POINT\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"P2\"}"
                        : "{\"type\":\"TURN\",\"selector\":\"CURRENT\"}";
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"intent\":\"" + action
                                        + "\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null,\"target\":"
                                        + target + "}",
                                "stop"));
                return;
            }
            laterPayload.set(payload);
            if (during) {
                // 上游文档换版，当前题和新点的实际证据仍然有效。
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9019,9011,'{}','PUBLISHED',1,now())");
                jdbc.update("UPDATE document SET active_version_id=9019 WHERE id=9011");
                jdbc.update(
                        "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES(9018,3,9011,9019,0,'replacement',0,11)");
            }
            String ref = forged ? "E2" : "E1";
            String response =
                    switch (action) {
                        case "ANSWER" -> assessmentCandidate(
                                "CORRECT",
                                "GOOD",
                                "[]",
                                "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"" + ref + "\"]}");
                        case "NAVIGATE" -> "{\"schemaVersion\":2,\"question\":\"new question\",\"expectedKeyPoints\":[\"snapshot\"],\"commonMisconceptions\":[],\"referenceExplanation\":\"reference\",\"evidenceIds\":[\""
                                + ref + "\"],\"verificationTargetRefs\":[]}";
                        default -> "{\"schemaVersion\":1,\"content\":\"local explanation\",\"contentKind\":\"HINT\",\"impact\":\"PARTIAL\",\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\""
                                + ref + "\"]}";
                    };
            if ("NAVIGATE".equals(action)) response = citedQuestion(response);
            respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                r1Context(stub, List.of(r1Chunk(9021, 0, "new point fact")), true, generation -> {
                    if (before) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
                })) {
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.FREE_TEXT,
                                    11,
                                    51L,
                                    0,
                                    action.equals("NAVIGATE") ? "navigate point 2" : "answer",
                                    null,
                                    false,
                                    null,
                                    null))
                    .execution();
            TrainingExecution run = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            try {
                TrainingInternalAssembly.runAssessing(context, run);
            } catch (TrainingAdmission.Rejected failure) {
                assertThat(during).isTrue();
                assertThat(failure.reason()).isEqualTo(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
            }
            TrainingExecution done = context.getBean(TrainingExecutionRepository.class)
                    .findExecution(1, run.id())
                    .orElseThrow();
            tools.jackson.databind.JsonNode result = r1Json(done.result());
            assertThat(r1ChunkIds(result.path("intentRecognition").path("sourceDependencies")))
                    .contains(9013L, 9003L)
                    .doesNotContain(9033L);
            assertThat(done.actualSourceMode()).isEqualTo("LOCAL");
            assertThat(done.status())
                    .as("error=%s", done.errorCode())
                    .isEqualTo(success ? TrainingExecutionStatus.SUCCESS : TrainingExecutionStatus.FAILED);
            if (before || during) assertThat(done.errorCode()).isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
            assertThat(sends.get()).isEqualTo(before ? 1 : 2);
            if (before) org.mockito.Mockito.verifyNoInteractions(context.getBean(RetrievalService.class));
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTurn original = turns.findTurn(1, 51L).orElseThrow();
            if (!before) {
                tools.jackson.databind.JsonNode input = r1Json(r1Json(laterPayload.get())
                        .path("messages")
                        .get(1)
                        .path("content")
                        .asText());
                assertThat(input.path("evidence").size()).isOne();
                assertThat(input.path("evidence").get(0).path("id").asText()).isEqualTo("E1");
                assertThat(input.path("evidence").get(0).path("content").asText())
                        .isEqualTo(action.equals("NAVIGATE") ? "new point fact" : "fact");
            }
            if (action.equals("ANSWER")) {
                assertThat(original.userAnswer()).isEqualTo("answer");
                assertThat(turns.countFormalAssessments(1, 11, original.pointKey()))
                        .isOne();
                assertThat(original.status())
                        .isEqualTo(success ? TrainingTurnStatus.ASSESSED : TrainingTurnStatus.ANSWERED);
                assertThat(original.answerSnapshot()).isNotNull();
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(success ? 2 : 1);
                assertThat(context.getBean(TrainingMasteryRepository.class)
                                .findMastery(1, 11L, original.pointKey())
                                .isPresent())
                        .isEqualTo(success);
                if (success)
                    assertThat(r1ChunkIds(r1Json(original.assessment())
                                    .path("revisions")
                                    .get(0)
                                    .path("sourceDependencies")))
                            .contains(9013L, 9003L);
                else assertThat(original.assessment()).isNull();
            } else if (action.equals("NAVIGATE")) {
                assertThat(original.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(jdbc.queryForObject("SELECT current_point_id FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(32L);
                Long newTurn = jdbc.queryForObject("SELECT current_turn_id FROM training_task WHERE id=11", Long.class);
                if (success) {
                    assertThat(newTurn).isNotNull();
                    tools.jackson.databind.JsonNode audit =
                            r1Json(turns.findTurn(1, newTurn).orElseThrow().evidence());
                    assertThat(r1ChunkIds(audit.path("derivedDependencies"))).contains(9013L, 9003L);
                    assertThat(r1ChunkIds(audit.path("actualEvidence"))).containsExactly(9023L);
                } else assertThat(newTurn).isNull();
            } else {
                assertThat(original.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(result.has("explanationEvidence")).isEqualTo(success);
                if (success)
                    assertThat(r1ChunkIds(result.path("explanationEvidence").path("derivedDependencies")))
                            .contains(9013L, 9003L);
                assertThat(context.getBean(TrainingQuestionCheckpoint.class).assistanceContent(1, 11, run.id()))
                        .hasSize(success ? 1 : 0);
            }
            if (!action.equals("ANSWER")) {
                assertThat(original.assessment()).isNull();
                assertThat(original.userAnswer()).isNull();
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, original.pointKey()))
                        .isEmpty();
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isZero();
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isEqualTo(action.equals("NAVIGATE") && success ? 4 : 3);
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "FIVE_PLUS_FOUR",
                "EIGHT_PLUS_TWO",
                "SKIP_LARGE",
                "RETRY_BEFORE",
                "RETRY_AFTER",
                "RETRY_BOTH",
                "REPAIR_BEFORE",
                "REPAIR_AFTER",
                "REPAIR_BOTH",
                "CHAIN_LIMIT",
                "TASK_LIMIT"
            })
    void supplementalEvidenceIdentityAndSharedAttempts(String scenario) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        boolean skipLarge = scenario.equals("SKIP_LARGE");
        boolean eight = skipLarge || scenario.equals("EIGHT_PLUS_TWO");
        boolean chainLimit = scenario.equals("CHAIN_LIMIT");
        List<String> oldBodies =
                eight ? List.of("A", "B", "C", "D", "E", "F", "G", "H") : List.of("A", "B", "C", "D", "E");
        List<String> newBodies = eight ? List.of("I", "J") : List.of("F", "G", "H", "I");
        if (skipLarge) {
            oldBodies = oldBodies.stream().map(body -> body.repeat(700)).toList();
            newBodies = List.of("I".repeat(1200), "new");
        }
        r1Document(9001, oldBodies);
        r1Document(9011, newBodies);
        r1PlanSource(r1Audit(9001, List.of(oldBodies.getFirst())));
        assessmentQuestion(51, "current question", null, true);
        jdbc.update("UPDATE training_turn SET evidence=CAST(? AS jsonb) WHERE id=51", r1Audit(9001, oldBodies));
        List<com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk> chunks = new java.util.ArrayList<>();
        // 检索返回同一旧片段及重复新片段，不能占用第二个短引用。
        chunks.add(r1Chunk(9001, 0, oldBodies.getFirst()));
        for (int index = 0; index < newBodies.size(); index++) {
            chunks.add(r1Chunk(9011, index, newBodies.get(index)));
            if (index == 0) chunks.add(r1Chunk(9011, index, newBodies.get(index)));
        }
        if (scenario.equals("TASK_LIMIT"))
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','298') WHERE id=11");
        String insufficient = assessmentCandidate(
                "INSUFFICIENT", "GOOD", "[]", "{\"basis\":\"INSUFFICIENT_EVIDENCE\",\"evidenceIds\":[]}");
        String good =
                assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E8\"]}");
        List<String> replies =
                switch (scenario) {
                    case "RETRY_BEFORE" -> List.of("503", insufficient, good);
                    case "RETRY_AFTER" -> List.of(insufficient, "503", good);
                    case "RETRY_BOTH" -> List.of("503", insufficient, "503");
                    case "REPAIR_BEFORE" -> List.of("{bad", insufficient, good);
                    case "REPAIR_AFTER" -> List.of(insufficient, "{bad", good);
                    case "REPAIR_BOTH" -> List.of("{bad", insufficient, "{bad");
                    case "CHAIN_LIMIT" -> List.of(
                            "{\"schemaVersion\":1,\"intent\":\"ANSWER\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null,\"target\":{\"type\":\"TURN\",\"selector\":\"CURRENT\"}}",
                            "503",
                            insufficient,
                            "{bad");
                    case "TASK_LIMIT" -> List.of(insufficient, "503");
                    default -> List.of(insufficient, good);
                };
        List<tools.jackson.databind.JsonNode> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            tools.jackson.databind.JsonNode request = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            requests.add(r1Json(request.path("messages").get(1).path("content").asText()));
            int index = requests.size() - 1;
            String response = index < replies.size() ? replies.get(index) : good;
            if (response.equals("503")) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            } else respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, chunks, chainLimit, row -> {})) {
            TrainingExecution run;
            if (chainLimit) {
                TrainingExecution pending = TrainingInternalAssembly.accept(
                                context.getBean(TrainingAdmission.class),
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                        .execution();
                run = context.getBean(TrainingPendingQueue.class)
                        .claim(pending.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
            } else run = claimAssessment(context, 51);
            TrainingInternalAssembly.runAssessing(context, run);
            TrainingExecution done = context.getBean(TrainingExecutionRepository.class)
                    .findExecution(1, run.id())
                    .orElseThrow();
            boolean failed = scenario.endsWith("BOTH") || scenario.endsWith("LIMIT");
            assertThat(done.status())
                    .as("error=%s", done.errorCode())
                    .isEqualTo(failed ? TrainingExecutionStatus.FAILED : TrainingExecutionStatus.SUCCESS);
            if (failed) assertThat(done.errorCode()).isEqualTo("BUDGET_EXCEEDED");
            if (chainLimit)
                assertThat(r1Json(done.result())
                                .path("intentRecognition")
                                .path("status")
                                .asText())
                        .isEqualTo("ANSWER_ACCEPTED");
            assertThat(requests).hasSize(replies.size());
            List<Integer> sequences = new java.util.ArrayList<>();
            for (tools.jackson.databind.JsonNode call : r1Json(done.budget()).path("calls"))
                if ("CHAT".equals(call.path("resource").asText()))
                    sequences.add(call.path("sequence").asInt());
            List<Integer> expectedSequences =
                    switch (scenario) {
                        case "RETRY_BEFORE", "RETRY_BOTH" -> List.of(0, 1, 10);
                        case "RETRY_AFTER" -> List.of(0, 10, 11);
                        case "REPAIR_BEFORE", "REPAIR_BOTH" -> List.of(0, 2, 10);
                        case "REPAIR_AFTER" -> List.of(0, 10, 12);
                        case "CHAIN_LIMIT" -> List.of(0, 0, 1, 10);
                        default -> List.of(0, 10);
                    };
            assertThat(sequences).containsExactlyInAnyOrderElementsOf(expectedSequences);
            assertThat(budgetValue("training_execution", run.id(), "known", "CHAT")
                            + budgetValue("training_execution", run.id(), "unknown", "CHAT"))
                    .isEqualTo(requests.size());
            assertThat(budgetValue("training_task", 11, "known", "CHAT")
                            + budgetValue("training_task", 11, "unknown", "CHAT"))
                    .isEqualTo(requests.size() + (scenario.equals("TASK_LIMIT") ? 298 : 0));
            assertThat(budgetValue("training_execution", run.id(), "known", "RETRIEVAL"))
                    .isOne();
            assertThat(budgetValue("training_task", 11, "known", "RETRIEVAL")).isOne();
            assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                    .isZero();
            long tokens = budgetValue("training_execution", run.id(), "known", "TOKENS")
                    + budgetValue("training_execution", run.id(), "unknown", "TOKENS");
            assertThat(tokens).isPositive().isLessThanOrEqualTo(64000);
            assertThat(budgetValue("training_task", 11, "known", "TOKENS")
                            + budgetValue("training_task", 11, "unknown", "TOKENS"))
                    .isEqualTo(tokens);
            TrainingTurn turn = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            assertThat(turn.userAnswer()).isEqualTo("answer");
            assertThat(turn.status()).isEqualTo(failed ? TrainingTurnStatus.ANSWERED : TrainingTurnStatus.ASSESSED);
            if (failed) {
                assertThat(turn.assessment()).isNull();
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, turn.pointKey()))
                        .isEmpty();
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isOne();
            } else {
                tools.jackson.databind.JsonNode sent = requests.getLast();
                if (sent.has("request")) sent = sent.path("request");
                tools.jackson.databind.JsonNode evidence = sent.path("evidence");
                List<String> bodies = new java.util.ArrayList<>();
                List<String> ids = new java.util.ArrayList<>();
                for (tools.jackson.databind.JsonNode item : evidence) {
                    bodies.add(item.path("content").asText());
                    ids.add(item.path("id").asText());
                }
                if (skipLarge) {
                    assertThat(bodies.subList(0, 7)).containsExactlyElementsOf(oldBodies.subList(0, 7));
                    assertThat(bodies.getLast()).isEqualTo("new");
                } else
                    assertThat(bodies)
                            .containsExactlyElementsOf(
                                    eight
                                            ? List.of("A", "B", "C", "D", "E", "F", "G", "I")
                                            : List.of("A", "B", "C", "D", "E", "F", "G", "H"));
                assertThat(ids).containsExactly("E1", "E2", "E3", "E4", "E5", "E6", "E7", "E8");
                tools.jackson.databind.JsonNode revision =
                        r1Json(turn.assessment()).path("revisions").get(0);
                tools.jackson.databind.JsonNode injected =
                        revision.path("evidenceAudit").path("actualEvidence");
                for (int index = 0; index < 8; index++) {
                    assertThat(injected.get(index).path("id").asText()).isEqualTo(ids.get(index));
                    assertThat(injected.get(index).path("content").asText()).isEqualTo(bodies.get(index));
                }
                if (skipLarge) {
                    assertThat(r1ChunkIds(injected))
                            .containsExactly(9003L, 9004L, 9005L, 9006L, 9007L, 9008L, 9009L, 9014L);
                    assertThat(r1ChunkIds(revision.path("sourceDependencies"))).doesNotContain(9013L);
                } else
                    assertThat(r1ChunkIds(injected))
                            .containsExactlyElementsOf(
                                    eight
                                            ? List.of(9003L, 9004L, 9005L, 9006L, 9007L, 9008L, 9009L, 9013L)
                                            : List.of(9003L, 9004L, 9005L, 9006L, 9007L, 9013L, 9014L, 9015L));
                assertThat(r1ChunkIds(revision.path("sourceDependencies")))
                        .doesNotHaveDuplicates()
                        .containsAll(r1ChunkIds(injected));
                assertThat(revision.path("grounding").path("evidenceIds").get(0).asText())
                        .isEqualTo("E8");
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "GENERAL, INSUFFICIENT, DELIVER",
        "GENERAL, ANSWER_EXPOSED, DELIVER",
        "GENERAL, LEGACY_UNKNOWN, DELIVER",
        "LOCAL, INSUFFICIENT, DELIVER",
        "LOCAL, ANSWER_EXPOSED, DELIVER",
        "LOCAL, LEGACY_UNKNOWN, DELIVER",
        "GENERAL, INSUFFICIENT, RETRY",
        "LOCAL, ANSWER_EXPOSED, RESUME",
        "GENERAL, INSUFFICIENT, FORGED",
        "GENERAL, INSUFFICIENT, MISMATCH",
        "LOCAL, INSUFFICIENT, REVOKED",
        "LOCAL, INSUFFICIENT, REPUBLISHED"
    })
    void invalidAssessmentContinuesWithIndependentQuestion(String source, String qualification, String mode)
            throws Exception {
        boolean local = "LOCAL".equals(source);
        boolean insufficient = "INSUFFICIENT".equals(qualification);
        boolean recover = List.of("RETRY", "RESUME", "FORGED", "MISMATCH").contains(mode);
        boolean revoked = List.of("REVOKED", "REPUBLISHED").contains(mode);
        seedTraining();
        prepareR1LocalTask();
        if (local) {
            r1Document(9001, List.of("fact"));
            r1PlanSource(historyEvidence(9001));
        } else {
            jdbc.update(
                    "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL WHERE id=11");
        }
        assessmentQuestion(51, "first question", null, local);
        String grounding = local
                ? "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"
                : "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}";
        String assessment = assessmentCandidate(insufficient ? "INSUFFICIENT" : "CORRECT", "GOOD", "[]", grounding)
                .replace("WAIT_USER", "NEW_QUESTION");
        String question =
                """
                {"schemaVersion":2,"question":"How does a snapshot prevent inconsistent reads?",
                "expectedKeyPoints":["snapshot"],"commonMisconceptions":[],"referenceExplanation":"Use a consistent snapshot",
                "evidenceIds":%s,"verificationTargetRefs":[]}
                """
                        .formatted(local ? "[\"E1\"]" : "[]");
        String questionReply = local ? citedQuestion(question) : question;
        AtomicInteger assessments = new AtomicInteger();
        AtomicInteger questions = new AtomicInteger();
        AtomicReference<JsonNode> input = new AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonNode user =
                    r1Json(request.path("messages").get(1).path("content").asText());
            if (!user.has("mode")) {
                assessments.incrementAndGet();
                respondLocal(exchange, chatReply(assessment, "stop"));
                return;
            }
            input.set(user);
            int attempt = questions.incrementAndGet();
            if ("REVOKED".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            if ("REPUBLISHED".equals(mode)) {
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9022,9001,'{}','PUBLISHED',1,now())");
                jdbc.update("UPDATE document SET active_version_id=9022 WHERE id=9001");
            }
            respondLocal(exchange, chatReply(questionReply, recover && attempt == 1 ? "length" : "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), false, row -> {})) {
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            if ("ANSWER_EXPOSED".equals(qualification)) {
                TrainingExecution explanation = TrainingInternalAssembly.accept(
                                context.getBean(TrainingAdmission.class),
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                        .execution();
                TrainingInternalAssembly.deliver(
                                context.getBean(TrainingCheckpoint.class),
                                queue.claim(explanation.id(), TEST_NODE_SUPPORT).orElseThrow(),
                                new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}),
                                TrainingAnswerQualification.DeliveredContent.COMPLETE_ANSWER)
                        .orElseThrow();
            }
            TrainingExecution run = claimAssessment(context, 51);
            if ("LEGACY_UNKNOWN".equals(qualification)) {
                // M1 受理只保存原始请求，保留真实执行身份和请求指纹。
                jdbc.update("UPDATE training_turn SET answer_snapshot=CAST(? AS jsonb) WHERE id=51", run.input());
            }
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            TrainingAnswerQualification.Resolved resolved =
                    context.getBean(TrainingAnswerQualification.class).resolve(1, answer);
            assertThat(resolved.qualification())
                    .isEqualTo(
                            insufficient
                                    ? TrainingAnswerQualification.Qualification.INDEPENDENT
                                    : "ANSWER_EXPOSED".equals(qualification)
                                            ? TrainingAnswerQualification.Qualification.ANSWER_EXPOSED
                                            : null);
            long version = tasks.findTask(1, 11L).orElseThrow().outcomeVersion();
            if (revoked) {
                assertThatThrownBy(() -> TrainingInternalAssembly.runAssessing(context, run))
                        .isInstanceOf(TrainingAdmission.Rejected.class)
                        .hasMessage("LOCAL_SOURCE_UNAVAILABLE");
            } else {
                TrainingInternalAssembly.runAssessing(context, run);
            }
            TrainingExecution first = executions.findExecution(1, run.id()).orElseThrow();
            TrainingTurn assessed = turns.findTurn(1, 51L).orElseThrow();
            JsonNode history = r1Json(assessed.assessment());
            JsonNode revision = history.path("revisions").get(0);
            assertThat(history.path("revisions").size()).isOne();
            assertThat(history.hasNonNull("effectiveRevisionId")).isFalse();
            assertThat(revision.path("valid").booleanValue()).isFalse();
            assertThat(revision.path("independentPositiveEvidence").booleanValue())
                    .isFalse();
            assertThat(revision.path("qualificationResolution").asText())
                    .isEqualTo(resolved.resolution().name());
            assertThat(revision.path("validityReason").asText()).isEqualTo(qualification);
            assertThat(revision.path("independentEvidence").booleanValue()).isFalse();
            assertThat(revision.path("blockingFindings").isEmpty()).isTrue();
            assertThat(revision.path("resolvedBlockingFindings").isEmpty()).isTrue();
            assertThat(r1Json(first.result()).at("/decisionContinuation/sourceRevisionId"))
                    .isEqualTo(revision.path("revisionId"));
            assertThat(revision.path("decision").path("appliedAction").asText()).isEqualTo("NEW_QUESTION");
            assertThat(assessed.userAnswer()).isEqualTo(answer.userAnswer());
            assertThat(assessed.answerSnapshot()).isEqualTo(answer.answerSnapshot());
            assertThat(assessed.answerExecutionId()).isEqualTo(answer.answerExecutionId());
            assertThat(first.status())
                    .as("新题续步错误 %s", first.errorCode())
                    .isEqualTo(recover || revoked ? TrainingExecutionStatus.FAILED : TrainingExecutionStatus.SUCCESS);
            assertThat(questions.get()).isOne();
            assertThat(input.get().path("mode").asText()).isEqualTo("NEW_QUESTION");
            assertThat(input.get().path("question").path("question").asText()).isEqualTo("first question");
            assertThat(input.get().path("focus").asText()).isEqualTo("snapshot");
            assertThat(input.get().has("assessment")).isFalse();
            assertThat(input.get().path("verificationTargets").isEmpty()).isTrue();
            if (local)
                assertThat(input.get().path("evidence").get(0).path("content").asText())
                        .isEqualTo("fact");
            else assertThat(input.get().has("evidence")).isFalse();
            if (recover) {
                assertThat(first.errorCode()).isEqualTo("MODEL_FAILED");
                assertThat(r1Json(first.result())
                                .at("/decisionContinuation/status")
                                .asText())
                        .isEqualTo("PENDING");
                assertThat(budgetValue("training_execution", first.id(), "known", "CHAT"))
                        .isEqualTo(2);
                recoverInvalidAssessmentQuestion(context, first, mode);
            }
            boolean delivered = !revoked && !List.of("FORGED", "MISMATCH").contains(mode);
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            assertThat(task.outcomeVersion()).isEqualTo(version + 1);
            assertThat(turns.findTurn(1, 51L)).contains(assessed);
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey())).isOne();
            assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey()))
                    .isEmpty();
            assertThat(assessments.get()).isOne();
            assertThat(questions.get()).isEqualTo(delivered && recover ? 2 : 1);
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(1 + questions.get());
            assertThat(budgetValue("training_task", 11, "known", "TOKENS")).isEqualTo(40L * (1 + questions.get()));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isEqualTo(delivered ? 2L : 1L);
            if (delivered) {
                TrainingTurn next = turns.findTurn(1, task.currentTurnId()).orElseThrow();
                assertThat(next.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(next.pointKey()).isEqualTo(answer.pointKey());
                assertThat(next.parentTurnId()).isNull();
                assertThat(next.retryOfTurnId()).isNull();
                assertThat(next.question()).contains("How does a snapshot prevent inconsistent reads?");
                assertThat(r1Json(executions
                                        .findExecution(1, first.id())
                                        .orElseThrow()
                                        .result())
                                .at("/decisionContinuation/status")
                                .asText())
                        .isEqualTo("DELIVERED");
                if (local)
                    assertThat(r1ChunkIds(r1Json(next.evidence()).path("actualEvidence")))
                            .containsExactly(9003L);
            } else {
                assertThat(task.currentTurnId()).isEqualTo(51L);
                if (revoked) {
                    assertThat(first.errorCode()).isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                    assertThat(r1Json(first.result())
                                    .at("/decisionContinuation/status")
                                    .asText())
                            .isEqualTo("PENDING");
                }
            }
        } finally {
            stub.stop(0);
        }
    }

    private void recoverInvalidAssessmentQuestion(
            AnnotationConfigApplicationContext context, TrainingExecution first, String mode) {
        TrainingRetry retry = context.getBean(TrainingRetry.class);
        TrainingTask task =
                context.getBean(TrainingTaskRepository.class).findTask(1, 11L).orElseThrow();
        TrainingRetry.Request request = new TrainingRetry.Request(first.id(), task.stateVersion());
        if ("FORGED".equals(mode)) {
            jdbc.update(
                    "UPDATE training_execution SET result=jsonb_set(result,'{decisionContinuation,sourceRevisionId}',to_jsonb(?::text)) WHERE id=?",
                    UUID.randomUUID().toString(),
                    first.id());
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            return;
        }
        if ("MISMATCH".equals(mode)) {
            // 同一源执行内的伪造焦点仍须与已提交修订中的实际裁决核对。
            jdbc.update(
                    "UPDATE training_execution SET result=jsonb_set(result,'{decisionContinuation,focus}','\"forged\"') WHERE id=?",
                    first.id());
        }
        UUID key = UUID.randomUUID();
        TrainingExecution next;
        if ("RESUME".equals(mode)) {
            jdbc.update(
                    "UPDATE training_execution SET created_at=clock_timestamp()-interval '2 day',deadline_at=clock_timestamp()-interval '1 day',run_deadline_at=NULL WHERE id=?",
                    first.id());
            next = retry.resumeContinuation(1, 11, key, request);
            assertThat(retry.resumeContinuation(1, 11, key, request).id()).isEqualTo(next.id());
        } else {
            next = retry.retry(1, 11, key, request);
            assertThat(retry.retry(1, 11, key, request).id()).isEqualTo(next.id());
        }
        assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request)).hasMessage("INELIGIBLE");
        TrainingExecution run = context.getBean(TrainingPendingQueue.class)
                .claim(next.id(), TEST_NODE_SUPPORT)
                .orElseThrow();
        TrainingInternalAssembly.runAssessing(context, run);
        TrainingExecution finished = context.getBean(TrainingExecutionRepository.class)
                .findExecution(1, next.id())
                .orElseThrow();
        if ("MISMATCH".equals(mode)) {
            assertThat(finished.status()).isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(finished.errorCode()).isEqualTo("INELIGIBLE");
            return;
        }
        assertThat(finished.status()).as("恢复错误 %s", finished.errorCode()).isEqualTo(TrainingExecutionStatus.SUCCESS);
        JsonNode originalDecision = r1Json(first.result()).path("decisionContinuation");
        ObjectNode expected = ((ObjectNode) originalDecision).deepCopy().put("status", "DELIVERED");
        assertThat(r1Json(finished.result()).path("decisionContinuation")).isEqualTo(expected);
        assertThat(budgetValue("training_execution", next.id(), "known", "CHAT"))
                .isEqualTo("RESUME".equals(mode) ? 1 : 3);
        TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
        assertThat(checkpoint.eligible(run)).isFalse();
        assertThat(checkpoint.commit(run, new TrainingWorker.StepResult("FINISHED", "{}", true, taskRow -> {
                    throw new AssertionError("迟到结果不能进入业务写入");
                })))
                .isEmpty();
    }

    private void prepareR1LocalTask() {
        jdbc.update(
                "UPDATE training_task SET initial_difficulty='D2',budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
    }

    private void r1Document(long document, List<String> bodies) {
        jdbc.update(
                "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(?,3,'source.md',?,'stub')",
                document,
                "r1-" + document);
        jdbc.update(
                "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(?,?,'{}','PUBLISHED',?,now())",
                document + 1,
                document,
                bodies.size());
        jdbc.update("UPDATE document SET active_version_id=? WHERE id=?", document + 1, document);
        for (int index = 0; index < bodies.size(); index++) {
            String body = bodies.get(index);
            jdbc.update(
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES(?,3,?,?,?,?,0,?)",
                    document + 2 + index,
                    document,
                    document + 1,
                    index,
                    body,
                    body.length());
        }
    }

    private static String r1Audit(long document, List<String> bodies) {
        tools.jackson.databind.node.ObjectNode audit = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .createObjectNode()
                .put("schemaVersion", 1)
                .put("snapshotHash", "fixture");
        audit.putArray("derivedDependencies");
        for (int index = 0; index < bodies.size(); index++)
            audit.withArray("actualEvidence")
                    .addObject()
                    .put("id", "E" + (index + 1))
                    .put("knowledgeBaseId", 3)
                    .put("documentId", document)
                    .put("indexVersionId", document + 1)
                    .put("chunkId", document + 2 + index)
                    .put("content", bodies.get(index));
        return audit.toString();
    }

    private void r1PlanSource(String audit) {
        addExecution(80, 11, "SUCCESS");
        jdbc.update(
                "UPDATE training_execution SET action='GENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=80",
                "{\"schemaVersion\":1,\"draftPlanVersion\":1,\"planningEvidence\":" + audit + "}");
    }

    private static String citedQuestion(String raw) {
        var question = (tools.jackson.databind.node.ObjectNode) r1Json(raw);
        var claims = question.putArray("claims");
        for (String statement : List.of(
                question.path("expectedKeyPoints").get(0).asText(),
                question.path("referenceExplanation").asText()))
            claims.addObject()
                    .put("statement", statement)
                    .put("basis", "LOCAL_EVIDENCE")
                    .set("evidenceIds", question.path("evidenceIds"));
        return question.toString();
    }

    private static tools.jackson.databind.JsonNode r1Json(String raw) {
        return tools.jackson.databind.json.JsonMapper.builder().build().readTree(raw);
    }

    private static List<Long> r1ChunkIds(tools.jackson.databind.JsonNode evidence) {
        List<Long> result = new java.util.ArrayList<>();
        for (tools.jackson.databind.JsonNode item : evidence)
            result.add(item.path("chunkId").asLong());
        return result;
    }

    private static com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk r1Chunk(
            long document, int index, String body) {
        return new com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk(
                document + 2 + index,
                document,
                document + 1,
                3L,
                body,
                0,
                body.length(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                index + 1);
    }

    private AnnotationConfigApplicationContext r1Context(
            com.sun.net.httpserver.HttpServer stub,
            List<com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk> chunks,
            boolean intent,
            java.util.function.Consumer<TrainingExecution> before)
            throws Exception {
        return r1Context(stub, chunks, intent, before, false);
    }

    private AnnotationConfigApplicationContext r1Context(
            com.sun.net.httpserver.HttpServer stub,
            List<com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk> chunks,
            boolean intent,
            java.util.function.Consumer<TrainingExecution> before,
            boolean formal)
            throws Exception {
        return r1Context(stub, chunks, intent, before, formal, app -> {});
    }

    private AnnotationConfigApplicationContext r1Context(
            com.sun.net.httpserver.HttpServer stub,
            List<com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk> chunks,
            boolean intent,
            java.util.function.Consumer<TrainingExecution> before,
            boolean formal,
            java.util.function.Consumer<AnnotationConfigApplicationContext> extra)
            throws Exception {
        TrainingDispatch.Worker idle = new TrainingDispatch.Worker() {
            public boolean available() {
                return false;
            }

            public void execute(TrainingExecution execution) {
                throw new AssertionError("Unexpected dispatch");
            }
        };
        return repositoryContext(formal ? null : idle, null, null, app -> {
            if (formal) {
                formalTraining(app, true, stub);
            } else {
                ModelProperties settings = new ModelProperties();
                settings.setEnabled(true);
                settings.setApiKey("offline-assessment-fixture");
                settings.setChatModel("stub");
                settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
                app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                        .chatModel(settings));
            }
            if (!formal) app.registerBean(JdbcTemplate.class, () -> jdbc);
            app.registerBean(RetrievalService.class, () -> {
                RetrievalService service = org.mockito.Mockito.mock(RetrievalService.class);
                org.mockito.Mockito.when(service.searchWithSnapshot(
                                org.mockito.ArgumentMatchers.anyLong(),
                                org.mockito.ArgumentMatchers.anyString(),
                                org.mockito.ArgumentMatchers.anyList(),
                                org.mockito.ArgumentMatchers.any(),
                                org.mockito.ArgumentMatchers.any()))
                        .thenAnswer(invocation -> {
                            com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot snapshot =
                                    invocation.getArgument(4);
                            List<com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy> strategies =
                                    invocation.getArgument(2);
                            return List.of(new com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult(
                                    chunks,
                                    new com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics(
                                            strategies.getFirst(),
                                            strategies.getFirst(),
                                            false,
                                            com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus.SUCCESS,
                                            snapshot.snapshotHash(),
                                            invocation.getArgument(3),
                                            List.of(),
                                            null)));
                        });
                return service;
            });
            app.register(
                    PublishedVersionSnapshotRepository.class,
                    PublishedVersionSnapshotService.class,
                    TrainingLocalContext.class);
            if (!formal) {
                if (intent) TrainingInternalAssembly.registerIntent(app, true);
                TrainingInternalAssembly.registerAssessing(app, before);
            }
            extra.accept(app);
        });
    }

    private void assessmentQuestion(long id, String question, String targets, boolean local) {
        long sequence =
                jdbc.queryForObject("SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class) + 1;
        setCurrentQuestion(id, sequence);
        String body = "{\"schemaVersion\":" + (targets == null ? 1 : 2) + ",\"question\":\"" + question
                + "\",\"difficulty\":\"D2\",\"expectedKeyPoints\":[\"snapshot\"]"
                + (targets == null ? "" : ",\"verificationTargets\":" + targets) + "}";
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode=?,question=CAST(? AS jsonb),schema_version=?,evidence=CAST(? AS jsonb) WHERE id=?",
                local ? "LOCAL" : "GENERAL",
                body,
                targets == null ? 1 : 2,
                local ? historyEvidence(9001) : null,
                id);
    }

    private TrainingExecution claimAssessment(AnnotationConfigApplicationContext context, long turn) {
        long version = jdbc.queryForObject("SELECT state_version FROM training_task WHERE id=11", Long.class);
        TrainingExecution accepted = TrainingInternalAssembly.accept(
                        context.getBean(TrainingAdmission.class),
                        1,
                        UUID.randomUUID(),
                        answerCommand(TrainingAdmission.Action.ANSWER, turn, version))
                .execution();
        return context.getBean(TrainingPendingQueue.class)
                .claim(accepted.id(), TEST_NODE_SUPPORT)
                .orElseThrow();
    }

    private static String assessmentTarget(TrainingTurn turn, String ref) {
        String revision = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(turn.assessment())
                .path("effectiveRevisionId")
                .asText();
        return """
                {"ref":"%s","pointKey":"%s","sourceTurnId":"%s","sourceRevisionId":"%s","findingRef":"F1"}
                """
                .formatted(ref, turn.pointKey(), turn.id(), revision);
    }

    private static String assessmentCandidate(String outcome, String level, String refs, String grounding) {
        String finding = outcome.equals("UNKNOWN")
                ? "{\"findingRef\":\"F1\",\"type\":\"UNKNOWN\",\"content\":\"gap\",\"focus\":\"snapshot\"}"
                : "";
        return """
                {"schemaVersion":1,"assessment":{"outcome":"%s","correctPoints":[],"missingPoints":[],"incorrectPoints":[],"feedback":"feedback"},
                "masterySuggestion":{"proposedLevel":"%s","reason":"reason"},"weaknessSuggestions":[],
                "decisionSuggestion":{"action":"WAIT_USER","focus":"snapshot","difficultyAdjustment":"KEEP","reason":"reason"},
                "blockingFindings":[%s],"resolvedBlockingRefs":%s,"grounding":%s}
                """
                .formatted(outcome, level, finding, refs, grounding);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void assessingRepairsFindingScopeOnlyOnceAndRejectsInvalidRepair(boolean repairedValid) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        setCurrentQuestion(51, 1);
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update(
                "UPDATE training_turn SET actual_source_mode='GENERAL',question=CAST(? AS jsonb) WHERE id=51",
                "{\"schemaVersion\":1,\"question\":\"What is MVCC?\",\"difficulty\":\"D2\",\"expectedKeyPoints\":[\"snapshot\"]}");
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        String invalid =
                "{\"schemaVersion\":1,\"assessment\":{\"outcome\":\"UNKNOWN\",\"correctPoints\":[],\"missingPoints\":[],\"incorrectPoints\":[],\"feedback\":\"feedback\"},\"masterySuggestion\":{\"proposedLevel\":\"WEAK\",\"reason\":\"reason\"},\"weaknessSuggestions\":[],\"decisionSuggestion\":{\"action\":\"WAIT_USER\",\"focus\":\"snapshot\",\"difficultyAdjustment\":\"KEEP\",\"reason\":\"reason\"},\"blockingFindings\":[{\"findingRef\":\"F1\",\"type\":\"UNKNOWN\",\"content\":\"gap\",\"focus\":\"outside\"}],\"resolvedBlockingRefs\":[],\"grounding\":{\"basis\":\"GENERAL\",\"evidenceIds\":[]}}";
        String repaired = invalid.replace("\"focus\":\"outside\"", "\"focus\":\"snapshot\"");
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            int call = requests.incrementAndGet();
            String content = call == 1 || !repairedValid ? invalid : repaired;
            var response = json.createObjectNode()
                    .put("id", "stub")
                    .put("object", "chat.completion")
                    .put("model", "stub");
            response.putObject("usage")
                    .put("prompt_tokens", 200)
                    .put("completion_tokens", 100)
                    .put("total_tokens", 300);
            response.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put("content", content);
            respondLocal(exchange, response.toString());
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-assessment-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            TrainingInternalAssembly.registerAssessing(app);
        })) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER, 11, 51L, 0, "original", null, false, null, null))
                    .execution();
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class),
                    accepted.id(),
                    repairedValid ? TrainingExecutionStatus.SUCCESS : TrainingExecutionStatus.FAILED);
            TrainingTurn turn = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            assertThat(requests.get()).isEqualTo(2);
            assertThat(turn.userAnswer()).isEqualTo("original");
            assertThat(turn.status())
                    .isEqualTo(repairedValid ? TrainingTurnStatus.ASSESSED : TrainingTurnStatus.ANSWERED);
            assertThat(turn.assessment()).isEqualTo(repairedValid ? turn.assessment() : null);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isEqualTo(repairedValid ? 2L : 1L);
        } finally {
            stub.stop(0);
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
            TrainingExecution execution = TrainingInternalAssembly.accept(
                            admission,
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

    private com.sun.net.httpserver.HttpServer reportStub(java.util.function.Function<String, String> respond)
            throws Exception {
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            String input = r1Json(body).path("messages").get(1).path("content").asText();
            String reply = respond.apply(input);
            respondLocal(exchange, chatReply(reply == null ? "{}" : reply, reply == null ? "length" : "stop"));
        });
        stub.start();
        return stub;
    }

    private static String reportAnswer(String point) {
        return """
                {"schemaVersion":1,"summary":"训练总结","strengths":[],"weaknesses":[],
                 "suggestions":[{"pointKey":"%s","revisionId":null,"text":"继续练习"}]}
                """
                .formatted(point);
    }

    private TrainingExecution reportAction(
            AnnotationConfigApplicationContext context,
            TrainingReportCheckpoint.Action action,
            String reason,
            TrainingExecutionStatus expected) {
        TrainingTask task =
                context.getBean(TrainingTaskRepository.class).findTask(1, 11L).orElseThrow();
        TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
        TrainingExecution execution = reports.admit(
                1, 11, UUID.randomUUID(), new TrainingReportCheckpoint.Request(action, task.stateVersion(), reason));
        TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
        awaitExecutionStatus(executions, execution.id(), expected);
        return executions.findExecution(1, execution.id()).orElseThrow();
    }

    @Test
    void reportingNormalCompletionRechecksCandidateAndDeliversFixedStatistics() throws Exception {
        seedFormalTraining();
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        java.util.List<String> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            inputs.add(input);
            if (inputs.size() == 1)
                return assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                        .replace("WAIT_USER", "COMPLETE");
            String revision =
                    r1Json(input).path("evaluations").get(0).path("revisionId").asText();
            return reportAnswer(point)
                    .replace(
                            "\"strengths\":[]",
                            "\"strengths\":[{\"pointKey\":\"" + point + "\",\"revisionId\":\"" + revision
                                    + "\",\"text\":\"有效评价\"}]");
        });
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution answer = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                                    before.stateVersion(),
                                    "NORMAL",
                                    UUID.randomUUID())))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_mastery SET training_status='IN_PROGRESS' WHERE task_id=11");
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.FINISH_TRAINING, before.stateVersion(), "NORMAL")))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_mastery SET training_status='COMPLETED' WHERE task_id=11");
            TrainingExecution delivered = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "NORMAL",
                    TrainingExecutionStatus.SUCCESS);
            TrainingTask completed = tasks.findTask(1, 11L).orElseThrow();
            assertThat(completed.status()).isEqualTo(TrainingTaskStatus.COMPLETED);
            assertThat(completed.outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            TrainingReportCheckpoint.View view = reports.read(1, 11).orElseThrow();
            assertThat(view.quality()).isEqualTo("FULL");
            assertThat(view.stale()).isFalse();
            assertThat(inputs).hasSize(2);
            var input = r1Json(inputs.getLast());
            assertThat(input.path("evaluations").size()).isOne();
            var reference = r1Json(view.content()).path("strengths").get(0);
            TrainingTurn assessed = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            assertThat(reference.path("pointKey").asText())
                    .isEqualTo(assessed.pointKey().toString());
            assertThat(reference.path("revisionId"))
                    .isEqualTo(r1Json(assessed.assessment()).path("effectiveRevisionId"));
            assertThat(input.path("statistics")).isEqualTo(r1Json(view.statistics()));
            assertThat(input.path("statistics").path("topic").path("covered").asInt())
                    .isOne();
            assertThat(r1Json(delivered.result()).path("reportStatistics")).isEqualTo(input.path("statistics"));
            assertThat(budgetValue("training_execution", delivered.id(), "known", "TOKENS"))
                    .isEqualTo(40);
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(2);
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void reportingDegradesRepairsAndPreservesStatisticsAcrossD3Updates() throws Exception {
        seedFormalTraining();
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> switch (calls.incrementAndGet()) {
            case 1, 5 -> reportAnswer(point + " ");
            case 2, 3, 4 -> reportAnswer(UUID.randomUUID().toString());
            default -> reportAnswer(point);
        });
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, stub))) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingExecution first = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    TrainingExecutionStatus.SUCCESS);
            assertThat(calls.get()).isEqualTo(2);
            assertThat(budgetValue("training_execution", first.id(), "known", "CHAT"))
                    .isEqualTo(2);
            TrainingReportCheckpoint.View degraded = reports.read(1, 11).orElseThrow();
            assertThat(degraded.quality()).isEqualTo("DEGRADED");
            assertThat(degraded.degradationReason()).isEqualTo("MODEL_FAILED");
            assertThat(r1Json(degraded.statistics()).path("topic").path("total").asInt())
                    .isOne();
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("CLOSED");
            reportAction(
                    context, TrainingReportCheckpoint.Action.SUPPLEMENT_REPORT, null, TrainingExecutionStatus.FAILED);
            assertThat(reports.read(1, 11)).contains(degraded);
            reportAction(
                    context, TrainingReportCheckpoint.Action.SUPPLEMENT_REPORT, null, TrainingExecutionStatus.SUCCESS);
            assertThat(reports.read(1, 11).orElseThrow().quality()).isEqualTo("FULL");
            reportAction(
                    context, TrainingReportCheckpoint.Action.REGENERATE_REPORT, null, TrainingExecutionStatus.SUCCESS);
            assertThat(reports.read(1, 11).orElseThrow().statistics()).isEqualTo(degraded.statistics());
            assertThat(calls.get()).isEqualTo(7);
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isOne();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_mastery WHERE task_id=11", Long.class))
                    .isZero();
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BEFORE", "DURING", "AFTER", "FAILURE_REVOKED", "FAILURE_ALLOWED"})
    void reportingLocalRevocationPreservesOnlySafeStatistics(String timing) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        jdbc.update("UPDATE training_knowledge_point SET title='sensitive-title' WHERE id=31");
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        List<String> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            inputs.add(input);
            if ("DURING".equals(timing) || "FAILURE_REVOKED".equals(timing))
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            if (timing.startsWith("FAILURE")) return null;
            return reportAnswer(point);
        });
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            if ("BEFORE".equals(timing)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            TrainingExecution first = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    "DURING".equals(timing) || "FAILURE_REVOKED".equals(timing)
                            ? TrainingExecutionStatus.FAILED
                            : TrainingExecutionStatus.SUCCESS);
            assertThat(first.actualSourceMode()).isEqualTo("LOCAL");
            assertThat(r1Json(first.result()).path("requiresLocalAccess").asBoolean())
                    .isEqualTo(!"BEFORE".equals(timing));
            assertThat(inputs).hasSize("BEFORE".equals(timing) ? 0 : 1);
            if ("DURING".equals(timing) || "FAILURE_REVOKED".equals(timing)) {
                assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id=11", String.class))
                        .isEqualTo("FINISHING");
                assertThat(reports.read(1, 11)).isEmpty();
                assertThat(first.errorCode()).isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                return;
            }
            if ("AFTER".equals(timing)) {
                assertThat(inputs.getFirst()).contains("sensitive-title");
                assertThat(reports.read(1, 11).orElseThrow().quality()).isEqualTo("FULL");
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            }
            TrainingReportCheckpoint.View view = reports.read(1, 11).orElseThrow();
            assertThat(view.statistics()).doesNotContain("sensitive-title", "fact");
            assertThat(view.stale()).isFalse();
            if ("AFTER".equals(timing)) assertThat(view.content()).isNull();
            else {
                assertThat(view.quality()).isEqualTo("DEGRADED");
                assertThat(view.degradationReason())
                        .isEqualTo("BEFORE".equals(timing) ? "LOCAL_SOURCE_UNAVAILABLE" : "MODEL_FAILED");
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void reportingUsesEarlierLocalWeaknessAndHidesDerivedContentAfterRevocation() throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        jdbc.update("UPDATE training_turn SET evidence=CAST(? AS jsonb) WHERE id=51", historyEvidence(9011));
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        String grounding = "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}";
        List<String> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            inputs.add(input);
            return switch (inputs.size()) {
                case 1 -> assessmentCandidate("UNKNOWN", "WEAK", "[]", grounding)
                        .replace(
                                "\"weaknessSuggestions\":[]",
                                "\"weaknessSuggestions\":[{\"type\":\"KNOWLEDGE_GAP\",\"description\":\"private-gap\",\"action\":\"OPEN\",\"existingWeaknessKey\":null}]");
                case 2 -> assessmentCandidate("CORRECT", "GOOD", "[]", grounding)
                        .replace("\"weaknessSuggestions\"", "\"contentRefs\":[],\"weaknessSuggestions\"");
                default -> reportAnswer(point).replace("训练总结", "private-gap");
            };
        });
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            for (long id : List.of(51L, 52L)) {
                if (id == 52) assessmentQuestion(id, "Explain visibility", null, true);
                long version = context.getBean(TrainingTaskRepository.class)
                        .findTask(1, 11L)
                        .orElseThrow()
                        .stateVersion();
                TrainingExecution answer = context.getBean(TrainingAdmission.class)
                        .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, id, version))
                        .execution();
                awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            }
            reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    TrainingExecutionStatus.SUCCESS);
            var input = r1Json(inputs.getLast());
            assertThat(input.path("evaluations").size()).isOne();
            assertThat(input.path("evaluations").toString()).doesNotContain("private-gap");
            JsonNode weakness = input.path("points").get(0).path("weaknesses").get(0);
            assertThat(weakness.path("description").asText()).isEqualTo("private-gap");
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            var view = reports.read(1, 11).orElseThrow();
            assertThat(view.content()).contains("private-gap");
            JsonNode snapshot = r1Json(view.statistics());
            assertThat(snapshot.path("points").get(0).path("weaknesses").get(0).path("weaknessKey"))
                    .isEqualTo(weakness.path("ref"));
            assertThat(snapshot.path("topic")
                            .path("weaknessCounts")
                            .path("OPEN")
                            .asInt())
                    .isOne();
            jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            var hidden = reports.read(1, 11).orElseThrow();
            assertThat(hidden.content()).isNull();
            assertThat(hidden.statistics()).isEqualTo(view.statistics()).doesNotContain("private-gap", "fact");
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void reportingCorrectionMakesOldReportStaleAndBlocksLateDelivery() throws Exception {
        seedFormalTraining();
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        List<String> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            inputs.add(input);
            return switch (inputs.size()) {
                case 1 -> assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                        .replace("\"feedback\":\"feedback\"", "\"feedback\":\"withdrawn-source\"")
                        .replace(
                                "\"weaknessSuggestions\":[]",
                                "\"weaknessSuggestions\":[{\"type\":\"UNVERIFIED_KNOWLEDGE\",\"description\":\"withdrawn-gap\",\"action\":\"OPEN\",\"existingWeaknessKey\":null}]");
                case 3 -> {
                    entered.countDown();
                    try {
                        release.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    yield "{}";
                }
                case 4, 6, 7 -> "{}";
                case 5 -> "{\"schemaVersion\":1,\"verdict\":\"UPHELD\",\"reason\":\"verified\",\"replacement\":null}";
                default -> reportAnswer(point);
            };
        });
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution answer = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            TrainingExecution first = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    TrainingExecutionStatus.SUCCESS);
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingReport old = context.getBean(TrainingReportRepository.class)
                    .findReport(1, 11L)
                    .orElseThrow();
            assertThat(r1Json(old.statistics())
                            .path("topic")
                            .path("weaknessCounts")
                            .path("OPEN")
                            .asInt())
                    .isOne();
            assertThat(inputs.get(1)).contains("withdrawn-gap");
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingTurn turn = context.getBean(TrainingTurnRepository.class)
                    .findTurn(1, 51L)
                    .orElseThrow();
            TrainingExecution receipt = challenge(context, before, turn);
            var service =
                    context.getBean(com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.class);
            var request = new com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.Request(
                    receipt.id(), before.stateVersion());
            // 用任务锁内已受理的报告占住唯一活跃名额，验证纠正无法并行写入。
            TrainingExecution blocked = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.REGENERATE_REPORT, before.stateVersion(), null));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> service.admit(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            release.countDown();
            awaitExecutionStatus(executions, blocked.id(), TrainingExecutionStatus.FAILED);
            assertThat(context.getBean(TrainingReportRepository.class).findReport(1, 11L))
                    .contains(old);
            TrainingExecution review = service.admit(1, 11, UUID.randomUUID(), request);
            awaitExecutionStatus(executions, review.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTask corrected = tasks.findTask(1, 11L).orElseThrow();
            assertThat(corrected.outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            assertThat(reports.read(1, 11).orElseThrow().stale()).isTrue();
            assertThat(context.getBean(TrainingCheckpoint.class).commit(first, reports.result(first, old)))
                    .isEmpty();
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.REGENERATE_REPORT, corrected.stateVersion(), null)))
                    .hasMessage("INELIGIBLE");
            reportAction(context, TrainingReportCheckpoint.Action.UPDATE_REPORT, null, TrainingExecutionStatus.FAILED);
            assertThat(context.getBean(TrainingReportRepository.class).findReport(1, 11L))
                    .contains(old);
            assertThat(reports.read(1, 11).orElseThrow().stale()).isTrue();
            reportAction(context, TrainingReportCheckpoint.Action.UPDATE_REPORT, null, TrainingExecutionStatus.SUCCESS);
            TrainingReportCheckpoint.View view = reports.read(1, 11).orElseThrow();
            assertThat(view.stale()).isFalse();
            assertThat(view.quality()).isEqualTo("FULL");
            assertThat(inputs.getLast()).doesNotContain("withdrawn-source", "withdrawn-gap");
            assertThat(r1Json(inputs.getLast()).path("evaluations").size()).isZero();
            var topic = r1Json(view.statistics()).path("topic");
            assertThat(topic.path("formalAssessments").asInt()).isOne();
            assertThat(topic.path("invalidatedAssessments").asInt()).isOne();
            assertThat(topic.path("weaknessCounts").path("OPEN").asInt()).isZero();
            assertThat(r1Json(view.statistics())
                            .path("points")
                            .get(0)
                            .path("weaknesses")
                            .size())
                    .isZero();
            assertThat(topic.path("covered").asInt()).isZero();
            assertThat(topic.path("levelDistribution").path("UNASSESSED").asInt())
                    .isOne();
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(corrected.outcomeVersion());
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @Test
    void reportingRollsBackAdmissionAndDeliveryThenRetriesSameScope() throws Exception {
        seedFormalTraining();
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> reportAnswer(point));
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, stub))) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            jdbc.update(
                    "ALTER TABLE training_execution ADD CONSTRAINT block_reporting CHECK (current_step <> 'REPORTING')");
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                                    before.stateVersion(),
                                    "EARLY_FINISH")))
                    .isInstanceOf(RuntimeException.class);
            assertThat(tasks.findTask(1, 11L)).contains(before);
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("WAITING_ANSWER");
            jdbc.update("ALTER TABLE training_execution DROP CONSTRAINT block_reporting");
            jdbc.update("ALTER TABLE training_execution ADD CONSTRAINT block_success CHECK (status <> 'SUCCESS')");
            TrainingExecution failed = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    TrainingExecutionStatus.FAILED);
            assertThat(reports.read(1, 11)).isEmpty();
            assertThat(tasks.findTask(1, 11L).orElseThrow().status()).isEqualTo(TrainingTaskStatus.FINISHING);
            jdbc.update("ALTER TABLE training_execution DROP CONSTRAINT block_success");
            TrainingExecution retry = context.getBean(TrainingRetry.class)
                    .retry(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingRetry.Request(failed.id(), failed.expectedStateVersion()));
            awaitExecutionStatus(
                    context.getBean(TrainingExecutionRepository.class), retry.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(retry.deadlineAt()).isEqualTo(failed.deadlineAt());
            assertThat(r1Json(retry.result()).path("reportStatistics"))
                    .isEqualTo(r1Json(failed.result()).path("reportStatistics"));
            assertThat(budgetValue("training_execution", retry.id(), "known", "CHAT"))
                    .isEqualTo(2L);
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(2L);
            assertThat(reports.read(1, 11).orElseThrow().quality()).isEqualTo("FULL");
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void reportingExhaustedTaskBudgetDoesNotSendOrInventEvaluation() throws Exception {
        seedFormalTraining();
        jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            calls.incrementAndGet();
            return "{}";
        });
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, stub))) {
            TrainingExecution first = reportAction(
                    context,
                    TrainingReportCheckpoint.Action.FINISH_TRAINING,
                    "EARLY_FINISH",
                    TrainingExecutionStatus.SUCCESS);
            assertThat(calls.get()).isZero();
            assertThat(budgetValue("training_execution", first.id(), "known", "CHAT"))
                    .isZero();
            var view =
                    context.getBean(TrainingReportCheckpoint.class).read(1, 11).orElseThrow();
            assertThat(view.quality()).isEqualTo("DEGRADED");
            assertThat(view.degradationReason()).isEqualTo("BUDGET_EXCEEDED");
            assertThat(r1Json(view.statistics())
                            .path("topic")
                            .path("effectiveAssessments")
                            .asInt())
                    .isZero();
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCEL", "RECOVER", "EXPIRE"})
    void reportingFencesInFlightGenerationAndKeepsFixedScope(String mode) throws Exception {
        seedFormalTraining();
        String point =
                jdbc.queryForObject("SELECT point_key::text FROM training_knowledge_point WHERE id=31", String.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub = reportStub(input -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    release.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return reportAnswer(point).replace("训练总结", "迟到结果");
            }
            return reportAnswer(point);
        });
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, stub))) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            TrainingExecution running = executions.findExecution(1, first.id()).orElseThrow();
            assertThat(budgetValue("training_task", 11, "pending", "CHAT")).isOne();
            assertThat(budgetValue("training_execution", first.id(), "pending", "CHAT"))
                    .isOne();
            if ("CANCEL".equals(mode)) {
                context.getBean(TrainingCancellation.class).cancel(1, 11, first.id());
                release.countDown();
                awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.CANCELLED);
                assertThat(reports.read(1, 11)).isEmpty();
                return;
            }
            if ("EXPIRE".equals(mode)) {
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',"
                                + "run_deadline_at=clock_timestamp()-interval '2 seconds' WHERE id=?",
                        first.id());
                context.getBean(TrainingRecovery.class).maintain(first.id());
                release.countDown();
                awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.FAILED);
                assertThat(reports.read(1, 11)).isEmpty();
                TrainingExecution restart = reportAction(
                        context,
                        TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT,
                        null,
                        TrainingExecutionStatus.SUCCESS);
                assertThat(restart.deadlineAt()).isAfter(first.deadlineAt());
                assertThat(r1Json(restart.result()).path("reportStatistics"))
                        .isEqualTo(r1Json(first.result()).path("reportStatistics"));
            } else {
                jdbc.update(
                        "UPDATE training_execution SET run_deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                        first.id());
                TrainingWorker worker = context.getBean(TrainingWorker.class);
                TrainingExecution replacement = context.getBean(TrainingRecovery.class)
                        .recover(first.id(), worker::supports)
                        .orElseThrow();
                assertThat(replacement.runVersion()).isGreaterThan(running.runVersion());
                assertThat(replacement.deadlineAt()).isEqualTo(first.deadlineAt());
                release.countDown();
                worker.execute(replacement);
                awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            }
            assertThat(calls.get()).isEqualTo(2);
            assertThat(reports.read(1, 11).orElseThrow().content())
                    .contains("训练总结")
                    .doesNotContain("迟到结果");
            assertThat(budgetValue("training_task", 11, "unknown", "CHAT")).isOne();
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isOne();
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isOne();
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "ABANDONED", "MOVED", "REMOVED"})
    void reportingCountsOnlyCurrentPlanAndUsesTrustedDisposition(String mode) throws Exception {
        seedFormalTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution running = claimAssessment(context, 51);
            context.getBean(TrainingCheckpoint.class).fail(running, "MODEL_TIMEOUT");
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            if ("ABANDONED".equals(mode)) {
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
                context.getBean(TrainingAssessmentDisposition.class)
                        .abandonAssessment(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingAssessmentDisposition.Request(
                                        running.id(), 51L, running.expectedStateVersion(), true));
            }
            if ("MOVED".equals(mode) || "REMOVED".equals(mode)) {
                // 换版夹具保留旧轮次，当前成员仅按稳定身份关联。
                addRevisionDraft(2, "MOVED".equals(mode));
                jdbc.update(
                        "UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11 AND version=2");
                jdbc.update("UPDATE training_module SET module_key=? WHERE id=102", UUID.randomUUID());
                jdbc.update(
                        "UPDATE training_task SET active_plan_version=2,current_module_id=102,current_point_id=202,"
                                + "current_turn_id=NULL,state_version=state_version+1,outcome_version=outcome_version+1 WHERE id=11");
            }
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            UUID requestId = UUID.randomUUID();
            var request = new TrainingReportCheckpoint.Request(
                    TrainingReportCheckpoint.Action.FINISH_TRAINING, task.stateVersion(), "EARLY_FINISH");
            TrainingExecution first = reports.admit(1, 11, requestId, request);
            assertThat(reports.admit(1, 11, requestId, request).id()).isEqualTo(first.id());
            var scope = r1Json(first.result()).path("reportStatistics");
            var topic = scope.path("topic");
            assertThat(topic.path("total").asInt()).isOne();
            assertThat(topic.path("formalAssessments").asInt()).isEqualTo("REMOVED".equals(mode) ? 0 : 1);
            assertThat(topic.path("pendingAssessments").asInt())
                    .isEqualTo(java.util.Set.of("PENDING", "MOVED").contains(mode) ? 1 : 0);
            assertThat(topic.path("abandonedAssessments").asInt()).isEqualTo("ABANDONED".equals(mode) ? 1 : 0);
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(task.outcomeVersion() + 1);
            assertThat(jdbc.queryForObject("SELECT status FROM training_turn WHERE id=51", String.class))
                    .isEqualTo("ANSWERED");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DIRECT", "RETRY", "RESTART", "WRONG_OUTCOME", "INVALID_REQUEST"})
    void reportingRestoresLegacyContinuationWithOriginalOutcome(String mode) throws Exception {
        seedFormalTraining();
        // HEAD 的旧版受理事务只推进业务版本。直接构造旧版持久事实，保留原成果版本 7。
        jdbc.update("UPDATE training_turn SET status='CLOSED',completed_at=now() WHERE id=51");
        jdbc.update(
                """
                UPDATE training_task SET status='FINISHING',completion_reason='EARLY_FINISH',
                    state_version=4,outcome_version=7 WHERE id=11
                """);
        String input =
                """
                {"kind":"REPORT","request":{"action":"FINISH_TRAINING","completionReason":"EARLY_FINISH","stateVersion":3},"schemaVersion":1}""";
        String fingerprint = "v1:"
                + java.util.HexFormat.of()
                        .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        UUID legacyKey = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_execution(id,task_id,owner_user_id,turn_id,request_id,request_fingerprint,
                    action,status,expected_state_version,current_step,actual_source_mode,input,result,budget,deadline_at)
                VALUES(71,11,1,51,?,?,'FINISH_TRAINING','PENDING',4,'REPORTING','GENERAL',CAST(? AS jsonb),
                    '{"schemaVersion":1,"requiresLocalAccess":false,"continuation":{"planVersion":1,"moduleId":21,"pointId":31,"turnId":51,"sourceOutcomeVersion":7}}',
                    '{"schemaVersion":1,"chainId":71,"calls":{},"limit":{"CHAT":4,"TOKENS":64000,"RETRIEVAL":3,"EMBEDDING":12,"RERANK":6},
                    "known":{"CHAT":0,"TOKENS":0,"RETRIEVAL":0,"EMBEDDING":0,"RERANK":0},
                    "added":{"CHAT":0,"TOKENS":0,"RETRIEVAL":0,"EMBEDDING":0,"RERANK":0},
                    "unknown":{"CHAT":0,"TOKENS":0,"RETRIEVAL":0,"EMBEDDING":0,"RERANK":0},
                    "pending":{"CHAT":0,"TOKENS":0,"RETRIEVAL":0,"EMBEDDING":0,"RERANK":0}}',now()+interval '15 minutes')
                """,
                legacyKey,
                fingerprint,
                input);
        if ("WRONG_OUTCOME".equals(mode) || "INVALID_REQUEST".equals(mode)) {
            if ("WRONG_OUTCOME".equals(mode)) {
                jdbc.update("UPDATE training_task SET outcome_version=8 WHERE id=11");
            } else {
                jdbc.update(
                        "UPDATE training_execution SET input=jsonb_set(input,'{request,stateVersion}','2') WHERE id=71");
            }
            try (AnnotationConfigApplicationContext context = repositoryContext()) {
                context.getBean(TrainingCancellation.class).cancel(1, 11, 71);
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                                .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(71, 4)))
                        .hasMessage("INELIGIBLE");
                jdbc.update("UPDATE training_execution SET deadline_at=now()-interval '1 second' WHERE id=71");
                assertThatThrownBy(() -> context.getBean(TrainingReportCheckpoint.class)
                                .admit(
                                        1,
                                        11,
                                        UUID.randomUUID(),
                                        new TrainingReportCheckpoint.Request(
                                                TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 4, null)))
                        .hasMessage("INELIGIBLE");
                assertThat(context.getBean(TrainingReportCheckpoint.class).read(1, 11))
                        .isEmpty();
            }
            return;
        }
        long executionId = 71;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            assertThat(reports.admit(
                                    1,
                                    11,
                                    legacyKey,
                                    new TrainingReportCheckpoint.Request(
                                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 3, "EARLY_FINISH"))
                            .id())
                    .isEqualTo(71L);
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            legacyKey,
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.FINISH_TRAINING, 4, "EARLY_FINISH")))
                    .hasMessage("REQUEST_CONFLICT");
        }
        if (!"DIRECT".equals(mode)) {
            try (AnnotationConfigApplicationContext context = repositoryContext()) {
                context.getBean(TrainingCancellation.class).cancel(1, 11, 71);
                if ("RESTART".equals(mode)) {
                    jdbc.update("UPDATE training_execution SET deadline_at=now()-interval '1 second' WHERE id=71");
                    executionId = context.getBean(TrainingReportCheckpoint.class)
                            .admit(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingReportCheckpoint.Request(
                                            TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 4, null))
                            .id();
                } else {
                    executionId = context.getBean(TrainingRetry.class)
                            .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(71, 4))
                            .id();
                }
            }
        }
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, null))) {
            TrainingWorker worker = context.getBean(TrainingWorker.class);
            worker.execute(context.getBean(TrainingPendingQueue.class)
                    .claim(executionId, worker::supports)
                    .orElseThrow());
            var view =
                    context.getBean(TrainingReportCheckpoint.class).read(1, 11).orElseThrow();
            assertThat(view.quality()).isEqualTo("DEGRADED");
            assertThat(view.stale()).isFalse();
            assertThat(r1Json(view.statistics()).path("outcomeVersion").asLong())
                    .isEqualTo(7L);
            assertThat(context.getBean(TrainingReportRepository.class)
                            .findReport(1, 11L)
                            .orElseThrow()
                            .sourceOutcomeVersion())
                    .isEqualTo(7L);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ALL_MISSING",
                "NO_VERSION",
                "NO_FLAG",
                "MISSING",
                "PARTIAL",
                "UNKNOWN",
                "REQUEST_VERSION",
                "FINGERPRINT",
                "TOTAL",
                "DETAIL",
                "MODULE",
                "VERSION"
            })
    void reportingRejectsDamagedProtocolAndStatistics(String mode) throws Exception {
        seedFormalTraining();
        TrainingExecution first;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            ObjectNode result = (ObjectNode) r1Json(first.result());
            JsonNode snapshot = result.path("reportStatistics");
            switch (mode) {
                case "ALL_MISSING" -> result.remove(
                        List.of("reportStatistics", "reportProtocolVersion", "statisticsOnly"));
                case "NO_VERSION" -> result.remove("reportProtocolVersion");
                case "NO_FLAG" -> result.remove("statisticsOnly");
                case "REQUEST_VERSION" -> jdbc.update(
                        "UPDATE training_execution SET input=input #- '{request,reportProtocolVersion}' WHERE id=?",
                        first.id());
                case "FINGERPRINT" -> jdbc.update(
                        "UPDATE training_execution SET request_fingerprint='v1:invalid' WHERE id=?", first.id());
                case "MISSING" -> result.remove("reportStatistics");
                case "PARTIAL" -> result.remove(List.of("reportStatistics", "reportProtocolVersion"));
                case "UNKNOWN" -> result.put("reportProtocolVersion", 99);
                case "TOTAL" -> ((ObjectNode) snapshot.path("topic"))
                        .put("total", 99)
                        .put("coverage", 2);
                case "DETAIL" -> ((ObjectNode) snapshot.path("points").get(0)).put("pendingAssessments", 1);
                case "MODULE" -> ((ObjectNode) snapshot.path("modules").get(0))
                        .put("moduleKey", UUID.randomUUID().toString());
                case "VERSION" -> ((ObjectNode) snapshot).put("outcomeVersion", 0);
            }
            jdbc.update(
                    "UPDATE training_execution SET result=CAST(? AS jsonb) WHERE id=?", result.toString(), first.id());
        }
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, null))) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingWorker worker = context.getBean(TrainingWorker.class);
            worker.execute(context.getBean(TrainingPendingQueue.class)
                    .claim(first.id(), worker::supports)
                    .orElseThrow());
            assertThat(reports.read(1, 11)).isEmpty();
            assertThat(context.getBean(TrainingExecutionRepository.class)
                            .findExecution(1, first.id())
                            .orElseThrow()
                            .errorCode())
                    .isEqualTo("INELIGIBLE");
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 1)))
                    .hasMessage("INELIGIBLE");
            jdbc.update(
                    "UPDATE training_execution SET run_deadline_at=NULL,deadline_at=now()-interval '1 second' WHERE id=?",
                    first.id());
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.RESTART_FIRST_REPORT, 1, null)))
                    .hasMessage("INELIGIBLE");
        }
    }

    @Test
    void reportingRejectsMissingProtocolAtCommitWithoutChangingRun() throws Exception {
        seedFormalTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingExecution first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            TrainingExecution run = context.getBean(TrainingPendingQueue.class)
                    .claim(first.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingReport report = new TrainingReport(
                    11L,
                    1,
                    1,
                    1L,
                    "EARLY_FINISH",
                    "FULL",
                    r1Json(run.result()).path("reportStatistics").toString(),
                    "{\"schemaVersion\":1}",
                    null,
                    executions.databaseTime());
            jdbc.update(
                    """
                    UPDATE training_execution SET result=result-'reportProtocolVersion'-'reportStatistics'-'statisticsOnly'
                    WHERE id=?
                    """,
                    run.id());
            TrainingExecution damaged = executions.findExecution(1, run.id()).orElseThrow();
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            assertThatThrownBy(() -> checkpoint.commit(run, reports.result(run, report)))
                    .hasMessage("INELIGIBLE");
            // 即使调用方和数据库读到同一份损坏快照，也必须根据原请求拒绝提交。
            assertThatThrownBy(() -> checkpoint.commit(damaged, reports.result(damaged, report)))
                    .hasMessage("INELIGIBLE");
            assertThat(reports.read(1, 11)).isEmpty();
            assertThat(executions.findExecution(1, run.id())).contains(damaged);
            assertThat(damaged.status()).isEqualTo(TrainingExecutionStatus.RUNNING);
            assertThat(context.getBean(TrainingTaskRepository.class)
                            .findTask(1, 11L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTaskStatus.FINISHING);
        }
    }

    @Test
    void reportingVerifiesRequestIdentityAcrossRetryChain() throws Exception {
        seedFormalTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingReportCheckpoint.Request finish = new TrainingReportCheckpoint.Request(
                    TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH");
            UUID key = UUID.randomUUID();
            TrainingExecution first = reports.admit(1, 11, key, finish);
            String canonical =
                    """
                    {"kind":"REPORT","request":{"action":"FINISH_TRAINING","completionReason":"EARLY_FINISH","reportProtocolVersion":1,"stateVersion":0},"schemaVersion":1}""";
            assertThat(r1Json(first.input())).isEqualTo(r1Json(canonical));
            assertThat(first.requestFingerprint()).isEqualTo(v1Fingerprint(canonical));
            assertThat(reports.admit(1, 11, key, finish).id()).isEqualTo(first.id());
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            key,
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "NORMAL")))
                    .hasMessage("REQUEST_CONFLICT");
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, 11, first.id());
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            UUID retryKey = UUID.randomUUID();
            TrainingRetry.Request request = new TrainingRetry.Request(first.id(), 1);
            TrainingExecution child = retry.retry(1, 11, retryKey, request);
            assertThat(child.retryOfExecutionId()).isEqualTo(first.id());
            assertThat(r1Json(child.input()).path("kind").asText()).isEqualTo("RETRY");
            assertThat(retry.retry(1, 11, retryKey, request).id()).isEqualTo(child.id());
            assertThatThrownBy(() -> retry.retry(1, 11, retryKey, new TrainingRetry.Request(first.id(), 2)))
                    .hasMessage("REQUEST_CONFLICT");
            cancellation.cancel(1, 11, child.id());
            TrainingExecution leaf = retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(child.id(), 1));
            assertThat(leaf.retryOfExecutionId()).isEqualTo(child.id());
            cancellation.cancel(1, 11, leaf.id());
            jdbc.update(
                    """
                    UPDATE training_execution SET result=result-'reportProtocolVersion'-'reportStatistics'-'statisticsOnly'
                    WHERE task_id=11
                    """);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(leaf.id(), 1)))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_execution SET result=CAST(? AS jsonb) WHERE task_id=11", first.result());
            jdbc.update("UPDATE training_execution SET request_fingerprint='v1:invalid' WHERE id=?", child.id());
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(leaf.id(), 1)))
                    .hasMessage("INELIGIBLE");
            assertThat(reports.read(1, 11)).isEmpty();
        }
    }

    @Test
    void reportingRejectsChangedFactsAtCommitAndCorruptD3Statistics() throws Exception {
        seedFormalTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingReportCheckpoint reports = context.getBean(TrainingReportCheckpoint.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingExecution first = reports.admit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingReportCheckpoint.Request(
                            TrainingReportCheckpoint.Action.FINISH_TRAINING, 0, "EARLY_FINISH"));
            TrainingExecution run = queue.claim(first.id(), TEST_NODE_SUPPORT).orElseThrow();
            TrainingReport report = new TrainingReport(
                    11L,
                    1,
                    1,
                    1L,
                    "EARLY_FINISH",
                    "FULL",
                    r1Json(first.result()).path("reportStatistics").toString(),
                    "{\"schemaVersion\":1}",
                    null,
                    context.getBean(TrainingExecutionRepository.class).databaseTime());
            jdbc.update("UPDATE training_task SET target_mastery_level='PROFICIENT' WHERE id=11");
            assertThatThrownBy(() -> checkpoint.commit(run, reports.result(run, report)))
                    .hasMessage("INELIGIBLE");
            assertThat(reports.read(1, 11)).isEmpty();
            jdbc.update("UPDATE training_task SET target_mastery_level='GOOD' WHERE id=11");
            assertThat(checkpoint.commit(run, reports.result(run, report))).isPresent();
            jdbc.update(
                    "UPDATE training_report SET statistics=jsonb_set(statistics,'{topic,covered}','99') WHERE task_id=11");
            assertThat(reports.read(1, 11).orElseThrow().statistics()).isNull();
            assertThatThrownBy(() -> reports.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingReportCheckpoint.Request(
                                    TrainingReportCheckpoint.Action.REGENERATE_REPORT, 2, null)))
                    .hasMessage("INELIGIBLE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Integer.class))
                    .isOne();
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
            String document = new tools.jackson.databind.json.JsonMapper()
                    .readTree(first.result())
                    .path("reportStatistics")
                    .toString();
            TrainingReport report = new TrainingReport(
                    11L, 1, 1, 1L, "EARLY_FINISH", "FULL", document, document, null, executions.databaseTime());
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
                    1L,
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
        jdbc.update(
                "UPDATE training_execution SET action = 'GENERATE_PLAN', current_step = 'GENERATE_PLAN' WHERE id = 41");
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
        jdbc.update(
                "UPDATE training_execution SET action = 'GENERATE_PLAN', current_step = 'GENERATE_PLAN' WHERE id = 41");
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
            TrainingExecution pending = TrainingInternalAssembly.accept(
                            admission,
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
        return repositoryContext(worker, redis, node, context -> {});
    }

    private AnnotationConfigApplicationContext repositoryContext(
            TrainingDispatch.Worker worker,
            org.redisson.api.RedissonClient redis,
            TrainingWorker.Node node,
            java.util.function.Consumer<AnnotationConfigApplicationContext> setup)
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
                TrainingAnswerQualification.class,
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
                com.lnjecit.knowledge.assistant.training.service.TrainingPlanService.class,
                TrainingReportCheckpoint.class,
                com.lnjecit.knowledge.assistant.training.service.TrainingStatisticsService.class,
                TrainingAssessmentCheckpoint.class,
                TrainingAssessmentDisposition.class,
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
        setup.accept(context);
        if (!context.containsBeanDefinition("trainingExecutionPolicy"))
            TrainingInternalAssembly.registerInternalPolicy(context);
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

            // D4 在受理时拒绝已耗尽的规划链，保留旧代次和未知消费。
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(
                                    1,
                                    recovered.taskId(),
                                    UUID.randomUUID(),
                                    new TrainingRetry.Request(recovered.id(), recovered.expectedStateVersion())))
                    .hasMessage("INELIGIBLE");
            TrainingExecution fresh = context.getBean(TrainingPlanService.class)
                    .regenerate(
                            1,
                            recovered.taskId(),
                            UUID.randomUUID(),
                            new TrainingPlanService.Regeneration(
                                    recovered.expectedStateVersion(), null, null, null, null));
            assertThat(fresh.retryOfExecutionId()).isNull();
            TrainingExecution next = context.getBean(TrainingPendingQueue.class)
                    .claim(fresh.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(budget.settle(next, last, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            assertThat(budgetValue("training_execution", recovered.id(), "known", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", recovered.id(), "unknown", "CHAT"))
                    .isEqualTo(3);
            assertThat(budgetValue("training_execution", next.id(), "known", "CHAT"))
                    .isZero();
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

    @ParameterizedTest
    @ValueSource(
            strings = {
                "CANCEL",
                "STALE",
                "DEADLINE",
                "RESERVE_REVOKED",
                "BUDGET",
                "REJECTED",
                "EXCEPTION",
                "SETTLE_EXPIRED"
            })
    void assessmentWorkerExitPreservesAnswerAndConvergesThroughRecovery(String mode) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        assessmentQuestion(51, "first question", null, true);
        boolean recover = "SETTLE_EXPIRED".equals(mode);
        AtomicInteger sends = new AtomicInteger();
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (sends.incrementAndGet() == 1 && recover)
                jdbc.update(
                        "UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE task_id=11 AND status='RUNNING'");
            respondLocal(
                    exchange,
                    chatReply(
                            assessmentCandidate(
                                    "CORRECT", "GOOD", "[]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"),
                            "stop"));
        });
        stub.start();
        try (var app = r1Context(
                stub,
                List.of(),
                false,
                row -> {
                    if ("EXCEPTION".equals(mode)) throw new IllegalStateException("injected");
                    if ("REJECTED".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                },
                false)) {
            if ("RESERVE_REVOKED".equals(mode)) {
                // 在现有事务代理的预占入口注入故障，保留原服务和事务边界。
                var proxy = (org.springframework.aop.framework.Advised) app.getBean(TrainingCallBudget.class);
                proxy.addAdvice(0, (org.aopalliance.intercept.MethodInterceptor) invocation -> {
                    if ("reserve".equals(invocation.getMethod().getName()))
                        jdbc.update("UPDATE knowledge_base SET deleted_at=now() WHERE id=3");
                    return invocation.proceed();
                });
            }
            var executions = app.getBean(TrainingExecutionRepository.class);
            var turns = app.getBean(TrainingTurnRepository.class);
            var tasks = app.getBean(TrainingTaskRepository.class);
            var recovery = app.getBean(TrainingRecovery.class);
            var original = claimAssessment(app, 51);
            var accepted = turns.findTurn(1, 51L).orElseThrow();
            var task = tasks.findTask(1, 11L).orElseThrow();
            long id = original.id();
            switch (mode) {
                case "CANCEL" -> app.getBean(TrainingCancellation.class).cancel(1, 11, id);
                case "STALE" -> jdbc.update("UPDATE training_task SET state_version=state_version+1 WHERE id=11");
                case "DEADLINE" -> jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp(),run_deadline_at=clock_timestamp() WHERE id=?",
                        id);
                case "BUDGET" -> jdbc.update(
                        "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            }
            TrainingInternalAssembly.runAssessing(app, original);
            var stopped = executions.findExecution(1, id).orElseThrow();
            assertThat(sends.get()).as(() -> executionDiagnostic(app, id)).isEqualTo(recover ? 1 : 0);
            assertThat(stopped.runVersion()).isEqualTo(original.runVersion());
            assertThat(stopped.currentStep()).isEqualTo(original.currentStep());
            assertThat(stopped.recoveryCount()).isZero();
            if (!"DEADLINE".equals(mode)) assertThat(stopped.deadlineAt()).isEqualTo(original.deadlineAt());
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(accepted);
            assertThat(accepted.userAnswer()).isEqualTo("answer");
            assertThat(accepted.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
            assertThat(accepted.assessment()).isNull();
            assertThat(app.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, accepted.pointKey()))
                    .isEmpty();
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(task.outcomeVersion());
            assertThat(budgetValue("training_execution", id, "pending", "CHAT")).isEqualTo(recover ? 1 : 0);
            assertThat(budgetValue("training_task", 11, "pending", "CHAT")).isEqualTo(recover ? 1 : 0);
            assertThat(tasks.findTask(1, 11L).orElseThrow().status()).isEqualTo(TrainingTaskStatus.TRAINING);
            assertThat(tasks.findTask(1, 11L).orElseThrow().currentTurnId()).isEqualTo(51L);
            if (recover) {
                assertThat(stopped.status()).isEqualTo(TrainingExecutionStatus.RUNNING);
                assertThat(executions.findActive(1, 11)).contains(stopped);
                assertThat(r1Json(stopped.budget()).path("calls").values())
                        .singleElement()
                        .satisfies(call ->
                                assertThat(call.path("outcome").asText()).isEqualTo("PENDING"));
                var replacement = recovery.recover(id, TEST_NODE_SUPPORT).orElseThrow();
                assertThat(replacement.runVersion()).isEqualTo(original.runVersion() + 1);
                assertThat(replacement.recoveryCount()).isOne();
                assertThat(replacement.deadlineAt()).isEqualTo(original.deadlineAt());
                assertThat(replacement.runDeadlineAt())
                        .isAfter(stopped.runDeadlineAt())
                        .isBeforeOrEqualTo(replacement.deadlineAt());
                TrainingInternalAssembly.runAssessing(app, original);
                assertThat(sends.get()).isOne();
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(accepted);
                TrainingInternalAssembly.runAssessing(app, replacement);
                var done = executions.findExecution(1, id).orElseThrow();
                assertThat(done.status())
                        .as(() -> executionDiagnostic(app, id))
                        .isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(sends.get()).isEqualTo(2);
                assertThat(turns.findTurn(1, 51L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                assertThat(app.getBean(TrainingMasteryRepository.class)
                                .findMastery(1, 11L, accepted.pointKey())
                                .orElseThrow()
                                .assessmentCount())
                        .isOne();
                for (String bucket : List.of("known", "unknown")) {
                    assertThat(budgetValue("training_execution", id, bucket, "CHAT"))
                            .isOne();
                    assertThat(budgetValue("training_task", 11, bucket, "CHAT")).isOne();
                    assertThat(budgetValue("training_execution", id, bucket, "TOKENS"))
                            .isPositive()
                            .isEqualTo(budgetValue("training_task", 11, bucket, "TOKENS"));
                }
            } else {
                if (List.of("STALE", "RESERVE_REVOKED", "DEADLINE").contains(mode)) {
                    assertThat(stopped.status()).isEqualTo(TrainingExecutionStatus.RUNNING);
                    if (!"DEADLINE".equals(mode))
                        jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", id);
                }
                assertThat(recovery.recover(id, TEST_NODE_SUPPORT)).isEmpty();
                var terminal = executions.findExecution(1, id).orElseThrow();
                assertThat(terminal.status())
                        .as(() -> executionDiagnostic(app, id))
                        .isEqualTo(
                                "CANCEL".equals(mode)
                                        ? TrainingExecutionStatus.CANCELLED
                                        : TrainingExecutionStatus.FAILED);
                assertThat(terminal.errorCode())
                        .isEqualTo(
                                switch (mode) {
                                    case "CANCEL" -> null;
                                    case "DEADLINE" -> "DEADLINE_EXCEEDED";
                                    case "STALE" -> "CONTINUATION_INVALID";
                                    case "BUDGET" -> "BUDGET_EXCEEDED";
                                    case "EXCEPTION" -> "NODE_FAILED";
                                    default -> "LOCAL_SOURCE_UNAVAILABLE";
                                });
                assertThat(terminal.runVersion()).isEqualTo(original.runVersion());
                assertThat(terminal.deadlineAt()).isEqualTo(stopped.deadlineAt());
                assertThat(terminal.recoveryCount()).isZero();
                assertThat(budgetValue("training_task", 11, "known", "CHAT"))
                        .isEqualTo("BUDGET".equals(mode) ? 300 : 0);
                assertThat(budgetValue("training_task", 11, "unknown", "CHAT")).isZero();
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(accepted);
                assertThat(budgetValue("training_execution", id, "known", "CHAT"))
                        .isZero();
                assertThat(budgetValue("training_execution", id, "unknown", "CHAT"))
                        .isZero();
                if ("BUDGET".equals(mode))
                    assertThat(r1Json(terminal.budget()).has("blockedAssessmentCall"))
                            .isTrue();
            }
            assertThat(budgetValue("training_execution", id, "pending", "CHAT")).isZero();
            assertThat(budgetValue("training_task", 11, "pending", "CHAT")).isZero();
            assertThat(budgetValue("training_execution", id, "pending", "TOKENS"))
                    .isZero();
            assertThat(budgetValue("training_task", 11, "pending", "TOKENS")).isZero();
            assertThat(executions.findActive(1, 11)).isEmpty();
            assertThat(recovery.recover(id, TEST_NODE_SUPPORT)).isEmpty();
        } finally {
            stub.stop(0);
        }
    }

    private static String executionDiagnostic(AnnotationConfigApplicationContext context, long id) {
        TrainingExecution row = context.getBean(TrainingExecutionRepository.class)
                .findExecution(1, id)
                .orElseThrow();
        TrainingTask task = context.getBean(TrainingTaskRepository.class)
                .findTask(1, row.taskId())
                .orElseThrow();
        JsonNode budget = r1Json(row.budget());
        JsonNode total = r1Json(task.budget());
        List<String> calls = new java.util.ArrayList<>();
        for (JsonNode call : budget.path("calls"))
            calls.add(call.path("generation").asInt() + "/" + call.path("node").asText() + "/"
                    + call.path("resource").asText() + "/"
                    + call.path("outcome").asText());
        return "execution=" + id + " status=" + row.status() + " step=" + row.currentStep()
                + " error=" + row.errorCode() + " generation=" + row.runVersion()
                + " deadline=" + row.deadlineAt() + " runDeadline=" + row.runDeadlineAt()
                + " calls=" + calls + " chain pending/known/unknown=" + budget.path("pending")
                + "/" + budget.path("known") + "/" + budget.path("unknown")
                + " task pending/known/unknown=" + total.path("pending") + "/" + total.path("known")
                + "/" + total.path("unknown");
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
                TrainingExecution accepted = TrainingInternalAssembly.accept(
                                admission, 1, index == 7 ? eighthKey : UUID.randomUUID(), answer)
                        .execution();
                checkpoint.fail(queue.claim(accepted.id(), TEST_NODE_SUPPORT).orElseThrow(), "STUB_FAILURE");
                assertThat(turns.findTurn(1, turn).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ANSWERED);
                assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(index + 1);
                // 下一题的夹具模拟原评估已恢复，不能跳过尚未处理的答卷。
                jdbc.update(
                        "UPDATE training_turn SET status='ASSESSED',assessment='{\"schemaVersion\":1}' WHERE id=?",
                        turn);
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
            assertThat(TrainingInternalAssembly.accept(admission, 1, eighthKey, eighth)
                            .execution()
                            .status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            assertThat(context.getBean(TrainingAssessmentAllowance.class)
                            .canAssess(
                                    context.getBean(TrainingTaskRepository.class)
                                            .findTask(1, 11L)
                                            .orElseThrow(),
                                    point))
                    .isFalse();
            assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 59, 8)))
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

            TrainingExecution nonFormal = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 59, 8))
                    .execution();
            checkpoint
                    .commit(
                            queue.claim(nonFormal.id(), TEST_NODE_SUPPORT).orElseThrow(),
                            new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {}))
                    .orElseThrow();
            assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo(8);
            TrainingExecution raw = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 59, 8))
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
                var accepted = pool.submit(() -> TrainingInternalAssembly.accept(
                        admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)));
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
                var answerLater = pool.submit(() -> assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                                admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)))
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
    void generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend() throws Exception {
        seedTraining();
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ConcurrentLinkedQueue<Long> reserved = new java.util.concurrent.ConcurrentLinkedQueue<>();
        java.util.concurrent.ConcurrentLinkedQueue<String> wire = new java.util.concurrent.ConcurrentLinkedQueue<>();
        com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int attempt = sends.incrementAndGet();
            reserved.add(jdbc.queryForObject(
                    "SELECT (budget->'pending'->>'CHAT')::bigint FROM training_execution WHERE status='RUNNING'",
                    Long.class));
            wire.add(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            String candidate =
                    """
                    {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Content",
                    "priority":"HIGH","targetDepth":"CONCEPT","points":[{"title":"Point","objective":"Goal",
                    "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                    """;
            tools.jackson.databind.node.ObjectNode response = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .createObjectNode()
                    .put("id", "stub")
                    .put("object", "chat.completion")
                    .put("created", 1)
                    .put("model", "stub");
            response.putObject("usage")
                    .put("prompt_tokens", 25)
                    .put("completion_tokens", 15)
                    .put("total_tokens", 40);
            response.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put("content", attempt == 2 || attempt >= 4 && attempt <= 7 ? "{bad" : candidate);
            byte[] bytes = (attempt == 1 ? "{\"error\":{\"message\":\"busy\"}}" : response.toString())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(attempt == 1 ? 429 : 200, bytes.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties properties =
                    new com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties();
            properties.setEnabled(true);
            properties.setApiKey("offline-training-stub");
            properties.setChatModel("stub");
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            app.registerBean(
                    org.springframework.ai.chat.model.ChatModel.class,
                    () -> new com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration()
                            .chatModel(properties));
            app.register(
                    com.lnjecit.knowledge.assistant.training.service.TrainingPlanningNode.class,
                    com.lnjecit.knowledge.assistant.training.service.TrainingPlanCheckpoint.class,
                    com.lnjecit.knowledge.assistant.training.service.TrainingModelGateway.class);
        })) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            assertThatThrownBy(() -> admission.createGeneral(1, UUID.randomUUID(), localCreate(3L)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> admission.createGeneral(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Create(" ", null, null, null, null, "GENERAL", null, null)))
                    .hasMessage("INVALID_INPUT");
            TrainingExecution row = admission
                    .createGeneral(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Create(
                                    "  persisted topic ",
                                    null,
                                    null,
                                    "persisted requirement",
                                    null,
                                    "GENERAL",
                                    null,
                                    null))
                    .execution();
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(15))
                    .untilAsserted(() -> assertThat(executions
                                    .findExecution(1, row.id())
                                    .orElseThrow()
                                    .status())
                            .isEqualTo(TrainingExecutionStatus.SUCCESS));
            assertThat(sends.get()).isEqualTo(3);
            assertThat(reserved).containsExactly(1L, 1L, 1L);
            assertThat(wire).allSatisfy(payload -> assertThat(payload)
                    .contains("persisted topic", "persisted requirement", "4096")
                    .doesNotContain("\"tools\""));
            assertThat(budgetValue("training_execution", row.id(), "unknown", "CHAT"))
                    .isOne();
            assertThat(jdbc.queryForMap(
                            "SELECT status, active_plan_version, last_interaction_sequence "
                                    + "FROM training_task WHERE id=?",
                            row.taskId()))
                    .containsEntry("status", "PLAN_REVIEW")
                    .containsEntry("active_plan_version", null)
                    .containsEntry("last_interaction_sequence", 1L);
            assertThat(jdbc.queryForMap(
                            "SELECT version,draft_revision,status FROM training_plan WHERE task_id=?", row.taskId()))
                    .containsEntry("version", 1)
                    .containsEntry("draft_revision", 0L)
                    .containsEntry("status", "DRAFT");
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_module WHERE task_id=?", Long.class, row.taskId()))
                    .isOne();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_knowledge_point WHERE task_id=?", Long.class, row.taskId()))
                    .isOne();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, row.taskId()))
                    .isZero();
            assertThat(budgetValue("training_execution", row.id(), "known", "TOKENS"))
                    .isEqualTo(80L);
            TrainingAdmission.Create request = new TrainingAdmission.Create(
                    "same input after restart", null, null, null, null, "GENERAL", null, null);
            TrainingExecution failed =
                    admission.createGeneral(1, UUID.randomUUID(), request).execution();
            awaitPlanningFailure(executions, failed.id(), "INVALID_PLAN");
            assertThat(sends.get()).isEqualTo(5);
            // Task 额度耗尽时原链仍有余量，只能追加 Task 额度后恢复原链。
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=?",
                    failed.taskId());
            TrainingPlanService planService = context.getBean(TrainingPlanService.class);
            var regeneration = new TrainingPlanService.Regeneration(0, null, null, null, null);
            assertThatThrownBy(() -> planService.regenerate(1, failed.taskId(), UUID.randomUUID(), regeneration))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, failed.taskId(), UUID.randomUUID(), new TrainingRetry.Request(failed.id(), 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(sends.get()).isEqualTo(5);
            context.getBean(TrainingAllowanceAdmission.class)
                    .add(
                            1,
                            failed.taskId(),
                            UUID.randomUUID(),
                            new TrainingAllowanceAdmission.Request(0, null, TrainingBudget.Resource.CHAT, 10));
            TrainingExecution retry = context.getBean(TrainingRetry.class)
                    .retry(1, failed.taskId(), UUID.randomUUID(), new TrainingRetry.Request(failed.id(), 0));
            awaitPlanningFailure(executions, retry.id(), "BUDGET_EXCEEDED");
            assertThat(retry.deadlineAt()).isEqualTo(failed.deadlineAt());
            assertThat(sends.get()).isEqualTo(6);
            assertThat(wire.stream().skip(3).toList())
                    .allSatisfy(payload -> assertThat(payload).contains("same input after restart"));
            assertThat(jdbc.queryForObject(
                            "SELECT status FROM training_task WHERE id=?", String.class, failed.taskId()))
                    .isEqualTo("PLANNING");
            var last = context.getBean(TrainingRetry.class)
                    .retry(1, failed.taskId(), UUID.randomUUID(), new TrainingRetry.Request(retry.id(), 0));
            awaitPlanningFailure(executions, last.id(), "BUDGET_EXCEEDED");
            assertThat(sends.get()).isEqualTo(7);
            assertThat(budgetValue("training_execution", last.id(), "known", "CHAT"))
                    .isEqualTo(4);
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, failed.taskId(), UUID.randomUUID(), new TrainingRetry.Request(last.id(), 0)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution fresh = planService.regenerate(1, failed.taskId(), UUID.randomUUID(), regeneration);
            awaitExecutionStatus(executions, fresh.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(fresh.retryOfExecutionId()).isNull();
            assertThat(sends.get()).isEqualTo(8);
            assertThat(budgetValue("training_execution", fresh.id(), "known", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_execution", last.id(), "known", "CHAT"))
                    .isEqualTo(4);

            jdbc.execute(
                    "ALTER TABLE training_knowledge_point ADD CONSTRAINT planning_test_reject_point CHECK (title <> 'Point') NOT VALID");
            TrainingExecution rollback =
                    admission.createGeneral(1, UUID.randomUUID(), request).execution();
            awaitPlanningFailure(executions, rollback.id(), "CHECKPOINT_WRITE_FAILED");
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_plan WHERE task_id=?", Long.class, rollback.taskId()))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_module WHERE task_id=?", Long.class, rollback.taskId()))
                    .isZero();
            assertThat(jdbc.queryForMap(
                            "SELECT status,state_version,last_interaction_sequence FROM training_task WHERE id=?",
                            rollback.taskId()))
                    .containsEntry("status", "PLANNING")
                    .containsEntry("state_version", 0L)
                    .containsEntry("last_interaction_sequence", 0L);
            TrainingExecution local =
                    admission.create(1, UUID.randomUUID(), localCreate(3L)).execution();
            assertThat(context.getBean(TrainingWorker.class).supports(local)).isFalse();
            assertThat(executions.findExecution(1, local.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.PENDING);
        } finally {
            server.stop(0);
        }
    }

    private static final String QUESTION =
            """
            {"schemaVersion":1,"question":"Explain the mechanism.","expectedKeyPoints":["hidden key"],
            "commonMisconceptions":["hidden misconception"],"referenceExplanation":"hidden reference",
            "evidenceIds":[]}
            """;

    @Test
    void questioningDeliversFirstQuestionAfterRetryAndRestartsOnlyExhaustedRevision() throws Exception {
        seedTraining();
        java.util.concurrent.atomic.AtomicReference<String> answer =
                new java.util.concurrent.atomic.AtomicReference<>("{bad");
        java.util.concurrent.ConcurrentLinkedQueue<String> wire = new java.util.concurrent.ConcurrentLinkedQueue<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            boolean question = payload.contains("planObjective");
            if (question) {
                wire.add(payload);
                assertThat(jdbc.queryForObject(
                                "SELECT (budget->'pending'->>'CHAT')::bigint FROM training_execution WHERE status='RUNNING'",
                                Long.class))
                        .isOne();
                assertThat(jdbc.queryForObject(
                                "SELECT (budget->'pending'->>'TOKENS')::bigint FROM training_execution WHERE status='RUNNING'",
                                Long.class))
                        .isBetween(1537L, 8000L);
            }
            respondLocal(
                    exchange,
                    chatReply(
                            question
                                    ? answer.get()
                                    : """
                    {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                    "priority":"HIGH","targetDepth":"MECHANISM","points":[{"title":"Point","objective":"Goal",
                    "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                    """,
                            "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            registerQuestionModels(app, stub);
        })) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecution plan = context.getBean(TrainingAdmission.class)
                    .createGeneral(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Create(
                                    "Question topic",
                                    "Study goal",
                                    "INTERMEDIATE",
                                    null,
                                    "D3",
                                    "GENERAL",
                                    null,
                                    "GOOD"))
                    .execution();
            long task = plan.taskId();
            awaitExecutionStatus(executions, plan.id(), TrainingExecutionStatus.SUCCESS);
            UUID confirmKey = UUID.randomUUID();
            TrainingQuestionCheckpoint.Confirmation confirm = new TrainingQuestionCheckpoint.Confirmation(1, 1, 0);
            TrainingExecution first = questions.confirm(1, task, confirmKey, confirm);
            awaitPlanningFailure(executions, first.id(), "INVALID_QUESTION");
            assertThat(questions.currentQuestion(1, task)).isEmpty();
            assertThat(wire).hasSize(2);
            assertThatThrownBy(() -> questions.restartFirstQuestion(
                            1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.Restart(2, first.id())))
                    .hasMessage("INELIGIBLE");
            answer.set(QUESTION);
            TrainingExecution continued =
                    retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 2));
            awaitExecutionStatus(executions, continued.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(continued.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(questions.confirm(1, task, confirmKey, confirm).id()).isEqualTo(first.id());
            TrainingQuestionCheckpoint.QuestionView view =
                    questions.currentQuestion(1, task).orElseThrow();
            assertThat(view.question()).isEqualTo("Explain the mechanism.");
            assertThat(view.difficulty()).isEqualTo("D3");
            assertThat(view.sources()).isEmpty();
            assertThat(view.toString()).doesNotContain("hidden");
            TrainingTurn turn = turns.findTurn(1, view.turnId()).orElseThrow();
            assertThat(turn.question()).contains("hidden key", "hidden reference", "hidden misconception");
            assertThat(turns.countFormalAssessments(1, task, turn.pointKey())).isZero();
            assertThat(wire).hasSize(3).allSatisfy(payload -> assertThat(payload)
                    .contains("1536", "Question topic", "Study goal", "MECHANISM", "D3")
                    .doesNotContain("\"tools\""));
            assertThat(executions.findExecution(1, continued.id()).orElseThrow().result())
                    .contains("deliveredTurnId");
            assertThatThrownBy(() -> questions.currentQuestion(2, task)).hasMessage("INELIGIBLE");

            // 同语义换版保留旧题；移除后才进入新的待出题续步。
            insertQuestionRevision(task, 2, true);
            TrainingExecution retained = questions.confirmRevision(
                    1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(3, 1, 2, 0));
            assertThat(retained.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(questions.currentQuestion(1, task).orElseThrow().turnId())
                    .isEqualTo(turn.id());
            assertThat(wire).hasSize(3);
            insertQuestionRevision(task, 3, false);
            answer.set(QUESTION.replace("[]}", "[\"unknown\"]}"));
            TrainingExecution replaced =
                    questions.confirmRevision(1, task, UUID.randomUUID(), replacementConfirmation(task, 4, 2, 3));
            awaitPlanningFailure(executions, replaced.id(), "INVALID_QUESTION_EVIDENCE");
            assertThat(wire).hasSize(4);
            assertThat(questions.currentQuestion(1, task)).isEmpty();
            assertThat(turns.findTurn(1, turn.id()).orElseThrow().status()).isEqualTo(TrainingTurnStatus.CLOSED);
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=now()-interval '1 second', run_deadline_at=now()-interval '2 seconds' WHERE id=?",
                    replaced.id());
            assertThatThrownBy(
                            () -> retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(replaced.id(), 5)))
                    .hasMessage("INELIGIBLE");
            TrainingQuestionCheckpoint.Restart restart = new TrainingQuestionCheckpoint.Restart(5, replaced.id());
            UUID key = UUID.randomUUID();
            String taskBudget =
                    jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=?", String.class, task);
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=?", task);
            assertThatThrownBy(() -> questions.restartFirstQuestion(1, task, key, restart))
                    .hasMessage("BUDGET_EXCEEDED");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=?", taskBudget, task);
            answer.set(QUESTION);
            jdbc.execute(
                    "ALTER TABLE training_execution ADD CONSTRAINT question_commit_fail CHECK (action <> 'RESTART_FIRST_QUESTION' OR status <> 'SUCCESS')");
            long sequence = tasks.findTask(1, task).orElseThrow().lastInteractionSequence();
            TrainingExecution restarted;
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                Callable<TrainingExecution> call = () -> questions.restartFirstQuestion(1, task, key, restart);
                var left = pool.submit(call);
                var right = pool.submit(call);
                restarted = left.get();
                assertThat(right.get().id()).isEqualTo(restarted.id());
            }
            awaitPlanningFailure(executions, restarted.id(), "CHECKPOINT_WRITE_FAILED");
            assertThat(restarted.retryOfExecutionId()).isNull();
            assertThat(tools.jackson.databind.json.JsonMapper.builder()
                            .build()
                            .readTree(restarted.result())
                            .path("sourceExecutionId")
                            .asLong())
                    .isEqualTo(replaced.id());
            assertThat(tasks.findTask(1, task).orElseThrow().lastInteractionSequence())
                    .isEqualTo(sequence);
            assertThat(questions.currentQuestion(1, task)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, task))
                    .isOne();
            jdbc.execute("ALTER TABLE training_execution DROP CONSTRAINT question_commit_fail");
            TrainingExecution recovered =
                    retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(restarted.id(), 5));
            awaitExecutionStatus(executions, recovered.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTurn delivered = turns.findTurn(
                            1, questions.currentQuestion(1, task).orElseThrow().turnId())
                    .orElseThrow();
            assertThat(delivered.sequence()).isEqualTo(2L);
            assertThat(delivered.planVersion()).isEqualTo(3);
            assertThat(delivered.questionInteractionSequence()).isEqualTo(sequence + 1);
            assertThat(turns.countFormalAssessments(1, task, delivered.pointKey()))
                    .isZero();
            assertThat(budgetValue("training_task", task, "known", "CHAT")).isEqualTo(7);
            assertThat(questions.restartFirstQuestion(1, task, key, restart).id())
                    .isEqualTo(restarted.id());
            assertThatThrownBy(() -> questions.restartFirstQuestion(
                            1, task, key, new TrainingQuestionCheckpoint.Restart(6, recovered.id())))
                    .hasMessage("REQUEST_CONFLICT");
            assertThatThrownBy(() -> questions.restartFirstQuestion(
                            1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.Restart(6, recovered.id())))
                    .hasMessage("INELIGIBLE");
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void replanBudgetSurvivesPauseAndAllowsOnlyTheOriginalChainAfterAllowance() throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            long task = prepareReplanBudgetTask(context);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingRetry retries = context.getBean(TrainingRetry.class);
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','299') WHERE id=?", task);
            TrainingExecution first = plans.replan(
                    1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(3, 1, "same adjustment"));
            TrainingExecution running =
                    queue.claim(first.id(), TEST_NODE_SUPPORT).orElseThrow();
            TrainingCallBudget.Permit used =
                    budget.reserve(running, replanChat(0)).orElseThrow();
            assertThat(budget.settle(running, used, TrainingBudget.Outcome.KNOWN, usage(8, 2)))
                    .isTrue();
            jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", first.id());
            TrainingExecution recovered = context.getBean(TrainingRecovery.class)
                    .recover(first.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(recovered.recoveryCount()).isOne();
            assertThatThrownBy(() -> budget.reserve(recovered, replanChat(1))).hasMessage("Training budget exhausted");
            checkpoint.fail(recovered, "BUDGET_EXCEEDED");
            assertThat(executions.findExecution(1, first.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            cancellation.pause(1, task, 3);
            assertThatThrownBy(() -> cancellation.resumeAndRetry(1, task, 4, UUID.randomUUID(), first.id()))
                    .hasMessage("INELIGIBLE");
            TrainingTask stillPaused = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, task)
                    .orElseThrow();
            assertThat(stillPaused.status()).isEqualTo(TrainingTaskStatus.PAUSED);
            assertThat(stillPaused.stateVersion()).isEqualTo(4L);
            cancellation.resume(1, task, 4);
            assertThat(executions.findActive(1, task)).isEmpty();
            assertThatThrownBy(
                            () -> retries.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 5)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> plans.replan(
                            1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(5, 1, "same adjustment")))
                    .isInstanceOf(TrainingAdmission.Rejected.class);
            // 再次暂停恢复不会将原链资格转成新链资格，追加不推进业务事实。
            cancellation.pause(1, task, 5);
            cancellation.resume(1, task, 6);
            assertThat(executions.findActive(1, task)).isEmpty();
            context.getBean(TrainingAllowanceAdmission.class)
                    .add(
                            1,
                            task,
                            UUID.randomUUID(),
                            new TrainingAllowanceAdmission.Request(7, null, TrainingBudget.Resource.CHAT, 10));
            assertThatThrownBy(() -> plans.replan(
                            1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(7, 1, "same adjustment")))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> plans.replan(
                            1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(7, 1, "changed adjustment")))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(
                            () -> retries.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 5)))
                    .hasMessage("INELIGIBLE");
            var barrier = new java.util.concurrent.CyclicBarrier(3);
            java.util.concurrent.Callable<Object> retry = () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    return retries.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 7));
                } catch (TrainingAdmission.Rejected rejected) {
                    return rejected;
                }
            };
            var left = pool.submit(retry);
            var right = pool.submit(retry);
            var fresh = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(() -> plans.replan(
                        1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(7, 1, "racing adjustment")));
            });
            List<Object> outcomes = List.of(
                    left.get(10, java.util.concurrent.TimeUnit.SECONDS),
                    right.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(outcomes.stream()
                            .filter(TrainingExecution.class::isInstance)
                            .count())
                    .isOne();
            assertThat(outcomes.stream()
                            .filter(TrainingAdmission.Rejected.class::isInstance)
                            .count())
                    .isOne();
            TrainingExecution continued = outcomes.stream()
                    .filter(TrainingExecution.class::isInstance)
                    .map(TrainingExecution.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertThat(retries.retry(1, task, continued.requestId(), new TrainingRetry.Request(first.id(), 7))
                            .id())
                    .isEqualTo(continued.id());
            assertThat(fresh.get(10, java.util.concurrent.TimeUnit.SECONDS))
                    .isInstanceOf(TrainingAdmission.Rejected.class);
            assertThat(continued.retryOfExecutionId()).isEqualTo(first.id());
            assertThat(continued.expectedStateVersion()).isEqualTo(7L);
            assertThat(continued.deadlineAt()).isEqualTo(first.deadlineAt());
            assertThat(continued.recoveryCount()).isOne();
            assertThat(continued.budget())
                    .isEqualTo(executions
                            .findExecution(1, first.id())
                            .orElseThrow()
                            .budget());
            assertThat(budgetValue("training_execution", continued.id(), "known", "CHAT"))
                    .isOne();
            assertThat(budgetValue("training_task", task, "known", "CHAT")).isEqualTo(300);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE retry_of_execution_id=?",
                            Long.class,
                            first.id()))
                    .isOne();
            assertThatThrownBy(
                            () -> retries.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 7)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution next =
                    queue.claim(continued.id(), TEST_NODE_SUPPORT).orElseThrow();
            assertThat(budget.settle(running, used, TrainingBudget.Outcome.RELEASED, null))
                    .isFalse();
            assertThat(checkpoint.commit(recovered, new TrainingWorker.StepResult("FINISHED", "{}", true, ignored -> {
                        throw new AssertionError("Superseded worker wrote a result");
                    })))
                    .isEmpty();
            cancellation.cancel(1, task, next.id());
            cancellation.acknowledge(next);
            // 拒绝草稿是真实业务事实，旧基准不再适用，旧链不可复活。
            plans.reject(1, task, UUID.randomUUID(), new TrainingPlanService.Revision(7, 2, 0));
            assertThatThrownBy(() -> retries.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(next.id(), 8)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution replacement =
                    plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(8, 1, "new basis"));
            assertThat(replacement.retryOfExecutionId()).isNull();
            assertThat(replacement.result()).contains("new basis");
            cancellation.cancel(1, task, replacement.id());
            cancellation.pause(1, task, 8);
            UUID resumeKey = UUID.randomUUID();
            TrainingExecution resumed = cancellation.resumeAndRetry(1, task, 9, resumeKey, replacement.id());
            assertThat(resumed.retryOfExecutionId()).isEqualTo(replacement.id());
            assertThat(resumed.deadlineAt()).isEqualTo(replacement.deadlineAt());
            assertThat(cancellation
                            .resumeAndRetry(1, task, 9, resumeKey, replacement.id())
                            .id())
                    .isEqualTo(resumed.id());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void replanAfterPauseAllowsNewChainOnlyWhenOriginalBudgetOrDeadlineEnds(boolean expire) throws Exception {
        seedTraining();
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            long task = prepareReplanBudgetTask(context);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingExecution first =
                    plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(3, 1, "original"));
            TrainingExecution running = context.getBean(TrainingPendingQueue.class)
                    .claim(first.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            int count = expire ? 1 : 4;
            for (int i = 0; i < count; i++) {
                TrainingCallBudget.Permit permit =
                        budget.reserve(running, replanChat(i)).orElseThrow();
                assertThat(budget.settle(running, permit, TrainingBudget.Outcome.KNOWN, usage(8, 2)))
                        .isTrue();
            }
            context.getBean(TrainingCheckpoint.class).fail(running, "BUDGET_EXCEEDED");
            if (expire)
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        first.id());
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.pause(1, task, 3);
            cancellation.resume(1, task, 4);
            assertThat(context.getBean(TrainingExecutionRepository.class).findActive(1, task))
                    .isEmpty();
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(first.id(), 5)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution next = plans.replan(
                    1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(5, 1, "new adjustment"));
            assertThat(next.retryOfExecutionId()).isNull();
            assertThat(next.status()).isEqualTo(TrainingExecutionStatus.PENDING);
            assertThat(budgetValue("training_execution", next.id(), "known", "CHAT"))
                    .isZero();
            assertThat(budgetValue("training_task", task, "known", "CHAT")).isEqualTo(count);
            assertThat(budgetValue("training_execution", first.id(), "known", "CHAT"))
                    .isEqualTo(count);
            if (expire) {
                cancellation.cancel(1, task, next.id());
                // 存储基准已失效时即使仍为最新且版本差为偶数也不能恢复旧执行。
                jdbc.update(
                        "UPDATE training_plan SET draft_revision=draft_revision+1 WHERE task_id=? AND version=2", task);
                cancellation.pause(1, task, 5);
                cancellation.resume(1, task, 6);
                assertThat(context.getBean(TrainingExecutionRepository.class).findActive(1, task))
                        .isEmpty();
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                                .retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(next.id(), 7)))
                        .hasMessage("INELIGIBLE");
            }
        }
    }

    private static TrainingBudget.Call replanChat(long sequence) {
        return new TrainingBudget.Call(
                TrainingBudget.Resource.CHAT,
                TrainingBudget.Node.REPLANNING,
                TrainingBudget.Attempt.NORMAL,
                sequence,
                100,
                4096);
    }

    private long prepareReplanBudgetTask(AnnotationConfigApplicationContext context) {
        TrainingAdmission.Accepted created = context.getBean(TrainingAdmission.class)
                .createGeneral(
                        1,
                        UUID.randomUUID(),
                        new TrainingAdmission.Create(
                                "review probe", null, "AUTO", null, null, "GENERAL", null, "GOOD"));
        long task = created.task().id();
        UUID point = UUID.randomUUID();
        UUID module = UUID.randomUUID();
        // 复用审查探针夹具：有效原创建请求、已确认计划、真实待答题和当前草稿。
        jdbc.update(
                "UPDATE training_execution SET status='SUCCESS',current_step='FINISHED',finished_at=now(),started_at=now() WHERE id=?",
                created.execution().id());
        jdbc.update(
                "INSERT INTO training_plan(task_id,version,status,objective,confirmed_at) VALUES (?,1,'CONFIRMED','goal',now()),(?,2,'DRAFT','goal',NULL)",
                task,
                task);
        jdbc.update(
                "INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order) VALUES(9001,?,1,?,'module','scope','HIGH','CONCEPT',0),(9004,?,2,?,'module','scope','HIGH','CONCEPT',0)",
                task,
                module,
                task,
                module);
        jdbc.update(
                "INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order) VALUES(9002,?,1,9001,?,'point','goal','D1',0),(9005,?,2,9004,?,'point','goal','D1',0)",
                task,
                point,
                task,
                point);
        jdbc.update(
                "INSERT INTO training_turn(id,task_id,sequence,plan_version,module_id,point_id,point_key,status,actual_source_mode,question,question_interaction_sequence,last_interaction_sequence) VALUES(9003,?,1,1,9001,9002,?,'WAITING_ANSWER','GENERAL','{\"schemaVersion\":1}',1,1)",
                task,
                point);
        jdbc.update(
                "UPDATE training_task SET status='TRAINING',active_plan_version=1,current_module_id=9001,current_point_id=9002,current_turn_id=9003,state_version=3,last_interaction_sequence=1 WHERE id=?",
                task);
        return task;
    }

    @Test
    void trainingStrategyIsPinnedAcrossRecoveryAndRejectsInvalidConfiguration() throws Exception {
        seedTraining();
        long id;
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> app.getEnvironment()
                        .getPropertySources()
                        .addFirst(new org.springframework.core.env.MapPropertySource(
                                "training-strategy",
                                Map.of("assistant.training.retrieval.strategy", "HYBRID_RERANK"))))) {
            TrainingExecution pending = context.getBean(TrainingAdmission.class)
                    .create(1, UUID.randomUUID(), localCreate(3L))
                    .execution();
            TrainingExecution claimed = context.getBean(TrainingPendingQueue.class)
                    .claim(pending.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            id = claimed.id();
            assertThat(claimed.budget()).contains("HYBRID_RERANK");
            jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", id);
        }
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution recovered = context.getBean(TrainingRecovery.class)
                    .recover(id, TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(recovered.budget()).contains("HYBRID_RERANK");
            assertThat(recovered.recoveryCount()).isOne();
            TrainingCallBudget budget = context.getBean(TrainingCallBudget.class);
            TrainingCallBudget.Permit permit = budget.reserve(
                            recovered,
                            new TrainingBudget.Call(
                                    TrainingBudget.Resource.RETRIEVAL,
                                    TrainingBudget.Node.PLANNING,
                                    TrainingBudget.Attempt.NORMAL,
                                    0,
                                    0,
                                    0))
                    .orElseThrow();
            assertThat(budget.settle(recovered, permit, TrainingBudget.Outcome.KNOWN, usage(0, 0)))
                    .isTrue();
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.cancel(1, recovered.taskId(), recovered.id());
            cancellation.acknowledge(recovered);
            // 模拟策略事实尚未引入时的旧链，已有调用，不得按默认策略重新领取。
            jdbc.update("UPDATE training_execution SET budget=budget-'retrievalStrategy' WHERE id=?", id);
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(
                                    1,
                                    recovered.taskId(),
                                    UUID.randomUUID(),
                                    new TrainingRetry.Request(id, recovered.expectedStateVersion())))
                    .hasMessage("INELIGIBLE");
            TrainingExecution rejected = context.getBean(TrainingExecutionRepository.class)
                    .findExecution(1, id)
                    .orElseThrow();
            assertThat(rejected.status()).isEqualTo(TrainingExecutionStatus.CANCELLED);
            assertThat(budgetValue("training_execution", id, "known", "RETRIEVAL"))
                    .isOne();
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE retry_of_execution_id=?", Long.class, id))
                    .isZero();
        }
        assertThatThrownBy(() -> repositoryContext(null, null, null, app -> app.getEnvironment()
                        .getPropertySources()
                        .addFirst(new org.springframework.core.env.MapPropertySource(
                                "invalid-training-strategy",
                                Map.of("assistant.training.retrieval.strategy", "VECTOR")))))
                .hasRootCauseMessage("Invalid assistant.training.retrieval.strategy");
    }

    @Test
    void legacyCreateDefaultsReplayAndPlanAfterRestart() throws Exception {
        seedTraining();
        UUID key = UUID.randomUUID();
        TrainingAdmission.Create request =
                new TrainingAdmission.Create("Legacy", null, null, null, null, "GENERAL", null, null);
        long id;
        long task;
        String original;
        String fingerprint;
        String create = "{\"difficulty\":null,\"goal\":null,\"knowledgeBaseId\":null,\"knowledgeLevel\":null,"
                + "\"requirements\":null,\"sourceMode\":\"GENERAL\",\"targetMastery\":null,\"topic\":\"Legacy\"}";
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution row = context.getBean(TrainingAdmission.class)
                    .create(1, key, request)
                    .execution();
            id = row.id();
            task = row.taskId();
            original = "{\"kind\":\"initial-execution\",\"request\":{\"action\":\"GENERATE_PLAN\","
                    + "\"expectedStateVersion\":0,\"request\":" + create
                    + ",\"taskId\":" + task + "},\"schemaVersion\":1}";
            fingerprint = v1Fingerprint(original);
            jdbc.update(
                    "UPDATE training_task SET create_request_fingerprint=? WHERE id=?",
                    v1Fingerprint("{\"kind\":\"create\",\"request\":" + create + ",\"schemaVersion\":1}"),
                    task);
            jdbc.update(
                    "UPDATE training_execution SET input=CAST(? AS jsonb), request_fingerprint=? WHERE id=?",
                    original,
                    fingerprint,
                    id);
            assertThat(context.getBean(TrainingAdmission.class)
                            .create(1, key, request)
                            .execution()
                            .id())
                    .isEqualTo(id);
            assertThatThrownBy(() -> context.getBean(TrainingAdmission.class)
                            .create(
                                    1,
                                    key,
                                    new TrainingAdmission.Create(
                                            "Different", null, null, null, null, "GENERAL", null, null)))
                    .hasMessage("REQUEST_CONFLICT");
        }
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        String candidate =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                "priority":"HIGH","targetDepth":"MECHANISM","points":[{"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        java.util.concurrent.atomic.AtomicReference<String> reply =
                new java.util.concurrent.atomic.AtomicReference<>(candidate);
        java.util.concurrent.ConcurrentLinkedQueue<String> sent = new java.util.concurrent.ConcurrentLinkedQueue<>();
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            sent.add(payload);
            respondLocal(
                    exchange,
                    chatReply(
                            payload.contains("planObjective") ? QUESTION : reply.get(),
                            sent.size() == 1 ? "length" : "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
            context.getBean(TrainingPendingScan.class).scan();
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            awaitPlanningFailure(executions, id, "MODEL_FAILED");
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                    id);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecution restarted = plans.regenerate(
                    1, task, UUID.randomUUID(), new TrainingPlanService.Regeneration(0, null, null, null, null));
            awaitExecutionStatus(executions, restarted.id(), TrainingExecutionStatus.SUCCESS);
            TrainingPlanService.View draft = plans.currentDraft(1, task).orElseThrow();
            UUID module = draft.aggregate().modules().getFirst().moduleKey();
            UUID point = draft.aggregate().points().getFirst().pointKey();
            reply.set(candidate
                    .replace("\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Adjust\",")
                    .replace("\"title\":\"Module\"", "\"existingModuleKey\":\"" + module + "\",\"title\":\"Module\"")
                    .replace("\"title\":\"Point\"", "\"existingPointKey\":\"" + point + "\",\"title\":\"Point\""));
            TrainingExecution revised = plans.regenerate(
                    1,
                    task,
                    UUID.randomUUID(),
                    new TrainingPlanService.Regeneration(draft.stateVersion(), 1, 0L, null, "Adjust"));
            awaitExecutionStatus(executions, revised.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(sent).hasSize(3).allSatisfy(payload -> assertThat(payload)
                    .contains("Legacy", "AUTO", "GOOD"));
            assertThat(context.getBean(TrainingAdmission.class)
                            .create(
                                    1,
                                    key,
                                    new TrainingAdmission.Create(
                                            "Legacy", null, "AUTO", null, null, "GENERAL", null, "GOOD"))
                            .execution()
                            .id())
                    .isEqualTo(id);
            assertThat(executions.findExecution(1, id).orElseThrow().requestFingerprint())
                    .isEqualTo(fingerprint);
            assertThat(jdbc.queryForObject(
                            "SELECT input=CAST(? AS jsonb) FROM training_execution WHERE id=?",
                            Boolean.class,
                            original,
                            id))
                    .isTrue();
        } finally {
            stub.stop(0);
        }
    }

    private static String v1Fingerprint(String value) throws Exception {
        return "v1:"
                + java.util.HexFormat.of()
                        .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void planningAndQuestioningRejectAbnormalFinishAndSettleUsage() throws Exception {
        seedTraining();
        String candidate =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                "priority":"HIGH","targetDepth":"MECHANISM","points":[{"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        java.util.concurrent.atomic.AtomicReference<String> finish =
                new java.util.concurrent.atomic.AtomicReference<>("stop");
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            sends.incrementAndGet();
            String reason = finish.get();
            String response = chatReply(
                    payload.contains("planObjective") ? QUESTION : candidate,
                    "unexpected_tool".equals(reason) ? "stop" : reason);
            if ("unexpected_tool".equals(reason)) {
                tools.jackson.databind.JsonNode body =
                        tools.jackson.databind.json.JsonMapper.builder().build().readTree(response);
                ((tools.jackson.databind.node.ObjectNode)
                                body.path("choices").get(0).path("message"))
                        .putArray("tool_calls")
                        .addObject()
                        .put("id", "call_1")
                        .put("type", "function")
                        .putObject("function")
                        .put("name", "unexpected")
                        .put("arguments", "{}");
                response = body.toString();
            }
            respondLocal(exchange, response);
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            for (String reason : java.util.Arrays.asList(
                    "length", "content_filter", "tool_calls", "", "unknown", null, "unexpected_tool")) {
                finish.set(reason);
                int before = sends.get();
                TrainingExecution failed = admission
                        .create(
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Create("Finish", null, null, null, null, "GENERAL", null, null))
                        .execution();
                awaitPlanningFailure(executions, failed.id(), "MODEL_FAILED");
                assertThat(sends.get()).isEqualTo(before + 1);
                assertThat(budgetValue("training_execution", failed.id(), "known", "TOKENS"))
                        .isEqualTo(40);
                finish.set("stop");
                TrainingExecution plan = admission
                        .create(
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Create(
                                        "Question finish", null, null, null, null, "GENERAL", null, null))
                        .execution();
                awaitExecutionStatus(executions, plan.id(), TrainingExecutionStatus.SUCCESS);
                finish.set(reason);
                TrainingExecution question = questions.confirm(
                        1, plan.taskId(), UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(1, 1, 0));
                awaitPlanningFailure(executions, question.id(), "MODEL_FAILED");
                assertThat(sends.get()).isEqualTo(before + 3);
                assertThat(questions.currentQuestion(1, plan.taskId())).isEmpty();
                assertThat(budgetValue("training_execution", question.id(), "known", "TOKENS"))
                        .isEqualTo(40);
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions() throws Exception {
        seedTraining();
        String candidate =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                "priority":"HIGH","targetDepth":"MECHANISM","points":[{"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":true}]}]}
                """;
        java.util.concurrent.atomic.AtomicReference<String> planReply =
                new java.util.concurrent.atomic.AtomicReference<>(candidate);
        java.util.concurrent.ConcurrentLinkedQueue<String> questionsSent =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        java.util.concurrent.ConcurrentLinkedQueue<String> plansSent =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            boolean questioning = payload.contains("planObjective");
            (questioning ? questionsSent : plansSent).add(payload);
            respondLocal(exchange, chatReply(questioning ? QUESTION : planReply.get(), "stop"));
        });
        stub.start();
        try {
            long task;
            UUID moduleKey;
            UUID pointKey;
            String edit;
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingExecution created = context.getBean(TrainingAdmission.class)
                        .createGeneral(
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Create(
                                        "Spring training",
                                        "Understand mechanisms",
                                        "INTERMEDIATE",
                                        "Use practical scenarios",
                                        null,
                                        "GENERAL",
                                        null,
                                        "PROFICIENT"))
                        .execution();
                task = created.taskId();
                awaitExecutionStatus(executions, created.id(), TrainingExecutionStatus.SUCCESS);
                TrainingPlanService.View original = plans.currentDraft(1, task).orElseThrow();
                moduleKey = original.aggregate().modules().getFirst().moduleKey();
                pointKey = original.aggregate().points().getFirst().pointKey();
                assertThat(original.aggregate().points().getFirst().isKeyPoint())
                        .isTrue();
                edit = candidate
                        .replace("\"isKeyPoint\":true", "\"isKeyPoint\":false")
                        .replace(
                                "\"title\":\"Module\"",
                                "\"existingModuleKey\":\"" + moduleKey + "\",\"title\":\"Module\"")
                        .replace(
                                "\"title\":\"Point\"",
                                "\"existingPointKey\":\"" + pointKey + "\",\"title\":\"Edited point\"")
                        .replace("\"recommendedDifficulty\":\"D1\"", "\"recommendedDifficulty\":\"D2\"");
                plans.edit(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingPlanService.Revision(
                                original.stateVersion(),
                                1,
                                original.aggregate().plan().draftRevision()),
                        edit);
            }
            // 重建 Spring 装配，确认及重新规划从持久事实读取原创建输入和已编辑草稿。
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
                TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
                TrainingPlanService.View edited = plans.currentDraft(1, task).orElseThrow();
                assertThat(edited.aggregate().plan().draftRevision()).isOne();
                assertThat(edited.aggregate().points().getFirst().isKeyPoint()).isFalse();
                UUID provisional = edited.aggregate().points().getFirst().pointKey();
                assertThat(provisional).isNotEqualTo(pointKey);
                assertThat(edited.identityReview())
                        .containsExactly(new TrainingPlanService.IdentityReview(provisional, List.of(pointKey)));
                assertThat(edited.aggregate().points().getFirst().title()).isEqualTo("Edited point");
                TrainingExecution confirmed = questions.confirm(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingQuestionCheckpoint.Confirmation(
                                edited.stateVersion(),
                                1,
                                1,
                                0,
                                0,
                                List.of(new TrainingQuestionCheckpoint.IdentityDecision(provisional, pointKey))));
                awaitExecutionStatus(executions, confirmed.id(), TrainingExecutionStatus.SUCCESS);
                long firstTurn =
                        questions.currentQuestion(1, task).orElseThrow().turnId();
                TrainingTurn originalTurn = turns.findTurn(1, firstTurn).orElseThrow();
                assertThat(originalTurn.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(questionsSent).hasSize(1).allSatisfy(payload -> assertThat(payload)
                        .contains("Edited point", "D2"));
                // 连续从生效计划生成候选，跨模块移动保留原题，再以目标变更替换稳定点。
                String revision = edit.replace(
                                "\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Reorder\",")
                        .replace("\"existingModuleKey\":\"" + moduleKey + "\"", "\"existingModuleKey\":null");
                String moved = revision.replace("\"title\":\"Module\"", "\"title\":\"Moved module\"");
                for (int version = 2; version <= 4; version++) {
                    boolean retain = version < 4;
                    String candidateRevision = version == 2 ? revision : moved;
                    planReply.set(
                            retain
                                    ? candidateRevision.replace(
                                            "\"existingPointKey\":\"" + pointKey + "\"", "\"existingPointKey\":null")
                                    : candidateRevision.replace(
                                            "\"title\":\"Edited point\",\"objective\":\"Goal\"",
                                            "\"title\":\"Replacement point\",\"objective\":\"Apply a different mechanism\""));
                    TrainingPlanService.View active = plans.active(1, task).orElseThrow();
                    TrainingExecution replan = plans.replan(
                            1,
                            task,
                            UUID.randomUUID(),
                            new TrainingPlanService.Replanning(active.stateVersion(), version - 1, "Adjust training"));
                    awaitExecutionStatus(executions, replan.id(), TrainingExecutionStatus.SUCCESS);
                    TrainingPlanService.View draft = plans.currentDraft(1, task).orElseThrow();
                    assertThat(draft.aggregate().plan().version()).isEqualTo(version);
                    assertThat(plans.active(1, task)
                                    .orElseThrow()
                                    .aggregate()
                                    .plan()
                                    .version())
                            .isEqualTo(version - 1);
                    assertThat(questions.currentQuestion(1, task).orElseThrow().turnId())
                            .isEqualTo(firstTurn);
                    UUID newPointKey = draft.aggregate().points().getFirst().pointKey();
                    if (retain) {
                        assertThat(newPointKey).isEqualTo(pointKey);
                    } else {
                        assertThat(newPointKey).isNotEqualTo(pointKey);
                    }
                    UUID candidateModule =
                            draft.aggregate().modules().getFirst().moduleKey();
                    List<TrainingQuestionCheckpoint.IdentityDecision> decisions = new java.util.ArrayList<>();
                    if (version == 3) {
                        assertThat(candidateModule).isNotEqualTo(moduleKey);
                        assertThat(draft.identityReview())
                                .containsExactly(new TrainingPlanService.IdentityReview(
                                        TrainingPlanService.IdentityKind.MODULE, candidateModule, List.of(moduleKey)));
                        decisions.add(new TrainingQuestionCheckpoint.IdentityDecision(
                                candidateModule, moduleKey, TrainingPlanService.IdentityKind.MODULE));
                    } else {
                        assertThat(candidateModule).isEqualTo(moduleKey);
                    }
                    if (!retain) {
                        decisions.add(new TrainingQuestionCheckpoint.IdentityDecision(newPointKey, null));
                        assertThat(draft.identityReview()).hasSize(1);
                        assertThatThrownBy(() -> questions.confirmRevision(
                                        1,
                                        task,
                                        UUID.randomUUID(),
                                        new TrainingQuestionCheckpoint.RevisionConfirmation(
                                                draft.stateVersion(),
                                                draft.activePlanVersion(),
                                                draft.aggregate().plan().version(),
                                                0)))
                                .hasMessage("INVALID_PLAN");
                    }
                    TrainingExecution activated = questions.confirmRevision(
                            1,
                            task,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    draft.stateVersion(), version - 1, version, 0, decisions));
                    awaitExecutionStatus(executions, activated.id(), TrainingExecutionStatus.SUCCESS);
                    assertThat(plans.currentDraft(1, task)).isEmpty();
                    assertThat(plans.active(1, task)
                                    .orElseThrow()
                                    .aggregate()
                                    .modules()
                                    .getFirst()
                                    .moduleKey())
                            .isEqualTo(moduleKey);
                    if (retain) {
                        assertThat(questions
                                        .currentQuestion(1, task)
                                        .orElseThrow()
                                        .turnId())
                                .isEqualTo(firstTurn);
                        assertThat(questionsSent).hasSize(1);
                        assertThat(turns.currentBinding(tasks.findTask(1, task).orElseThrow()))
                                .get()
                                .extracting(TrainingExecution::id)
                                .isEqualTo(activated.id());
                    } else {
                        long delivered =
                                questions.currentQuestion(1, task).orElseThrow().turnId();
                        assertThat(delivered).isNotEqualTo(firstTurn);
                        TrainingTurn newTurn = turns.findTurn(1, delivered).orElseThrow();
                        assertThat(newTurn.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                        assertThat(newTurn.planVersion()).isEqualTo(version);
                        assertThat(newTurn.pointKey()).isEqualTo(newPointKey);
                        assertThat(newTurn.sequence()).isEqualTo(2L);
                        assertThat(questionsSent).hasSize(2);
                        assertThat(questionsSent.stream().toList().getLast())
                                .contains("Replacement point", "Apply a different mechanism");
                    }
                }
                // 新身份完成裁决后，下一次确定性匹配不能再次继承已经解决的裁决。
                TrainingPlanService.View active = plans.active(1, task).orElseThrow();
                long replacementTurn =
                        questions.currentQuestion(1, task).orElseThrow().turnId();
                planReply.set(moved.replace("\"existingPointKey\":\"" + pointKey + "\"", "\"existingPointKey\":null")
                        .replace(
                                "\"title\":\"Edited point\",\"objective\":\"Goal\"",
                                "\"title\":\"Replacement point\",\"objective\":\"Apply a different mechanism\""));
                TrainingExecution stable = plans.replan(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingPlanService.Replanning(active.stateVersion(), 4, "Move"));
                awaitExecutionStatus(executions, stable.id(), TrainingExecutionStatus.SUCCESS);
                TrainingPlanService.View stableDraft =
                        plans.currentDraft(1, task).orElseThrow();
                assertThat(stableDraft.identityReview()).isEmpty();
                assertThat(stableDraft.aggregate().points().getFirst().pointKey())
                        .isEqualTo(active.aggregate().points().getFirst().pointKey());
                TrainingExecution stableConfirmation = questions.confirmRevision(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingQuestionCheckpoint.RevisionConfirmation(stableDraft.stateVersion(), 4, 5, 0));
                assertThat(stableConfirmation.turnId()).isEqualTo(replacementTurn);
                assertThat(questionsSent).hasSize(2);
                TrainingTurn historical = turns.findTurn(1, firstTurn).orElseThrow();
                assertThat(historical.status()).isEqualTo(TrainingTurnStatus.CLOSED);
                assertThat(historical.planVersion()).isOne();
                assertThat(historical.pointKey()).isEqualTo(pointKey);
                assertThat(historical.question()).isEqualTo(originalTurn.question());
                assertThat(turns.countFormalAssessments(1, task, pointKey)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, task))
                        .isEqualTo(2);
                assertThat(plansSent).hasSize(5).allSatisfy(payload -> assertThat(payload)
                        .contains(
                                "Spring training",
                                "Understand mechanisms",
                                "Use practical scenarios",
                                "INTERMEDIATE",
                                "PROFICIENT"));
                assertThat(budgetValue("training_task", task, "known", "CHAT")).isEqualTo(7);
            }
        } finally {
            stub.stop(0);
        }
    }

    private void insertQuestionRevision(long task, int version, boolean retain) {
        jdbc.update(
                "INSERT INTO training_plan(task_id,version,status,objective) VALUES (?,?,'DRAFT','Goal')",
                task,
                version);
        jdbc.update(
                """
                INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                SELECT ?,task_id,?,module_key,title,description,priority,target_depth,sort_order
                  FROM training_module WHERE task_id=? AND plan_version=?
                """,
                100L + version,
                version,
                task,
                version - 1);
        UUID point = retain
                ? jdbc.queryForObject(
                        "SELECT point_key FROM training_knowledge_point WHERE task_id=? AND plan_version=?",
                        UUID.class,
                        task,
                        version - 1)
                : UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order)
                SELECT ?,task_id,?,?,?,title,objective,recommended_difficulty,sort_order
                  FROM training_knowledge_point WHERE task_id=? AND plan_version=?
                """,
                200L + version,
                version,
                100L + version,
                point,
                task,
                version - 1);
        if (!retain)
            jdbc.update(
                    "UPDATE training_knowledge_point SET title='Replacement', objective='Different training target' WHERE id=?",
                    200L + version);
    }

    private static String chatReply(String content, String finish) {
        tools.jackson.databind.node.ObjectNode reply = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .createObjectNode()
                .put("id", "question-stub")
                .put("object", "chat.completion")
                .put("created", 1)
                .put("model", "stub");
        reply.putObject("usage")
                .put("prompt_tokens", 25)
                .put("completion_tokens", 15)
                .put("total_tokens", 40);
        reply.putArray("choices")
                .addObject()
                .put("index", 0)
                .put("finish_reason", finish)
                .putObject("message")
                .put("role", "assistant")
                .put("content", content);
        return reply.toString();
    }

    @Test
    void questioningCancellationTimeoutAndLogicalBudgetExhaustionFenceOldGeneration() throws Exception {
        seedTraining();
        java.util.concurrent.atomic.AtomicInteger sends = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try (var http = Executors.newVirtualThreadPerTaskExecutor()) {
            stub.setExecutor(http);
            stub.createContext("/v1/chat/completions", exchange -> {
                String payload =
                        new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                String content =
                        """
                        {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                        "priority":"HIGH","targetDepth":"CONCEPT","points":[{"title":"Point","objective":"Goal",
                        "recommendedDifficulty":"D2","isKeyPoint":false}]}]}
                        """;
                if (payload.contains("planObjective")) {
                    int attempt = sends.incrementAndGet();
                    content = attempt == 4 ? QUESTION.replace("[]}", "[\"bad\"]}") : QUESTION;
                    try {
                        if (attempt == 1) {
                            entered.countDown();
                            release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        } else if (attempt <= 3) {
                            Thread.sleep(3500);
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    respondLocal(exchange, chatReply(content, "stop"));
                } catch (java.io.IOException disconnected) {
                    exchange.close();
                }
            });
            stub.start();
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> registerQuestionModels(app, stub, 2))) {
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingRetry retry = context.getBean(TrainingRetry.class);
                TrainingExecution plan = context.getBean(TrainingAdmission.class)
                        .createGeneral(
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Create(
                                        "Timeout topic", null, null, null, null, "GENERAL", null, null))
                        .execution();
                long task = plan.taskId();
                awaitExecutionStatus(executions, plan.id(), TrainingExecutionStatus.SUCCESS);
                TrainingExecution pending = questions.confirm(
                        1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(1, 1, 0));
                assertThat(entered.await(8, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                TrainingExecution old =
                        executions.findExecution(1, pending.id()).orElseThrow();
                context.getBean(TrainingCancellation.class).cancel(1, task, pending.id());
                awaitExecutionStatus(executions, pending.id(), TrainingExecutionStatus.CANCELLED);
                release.countDown();
                assertThat(questions.currentQuestion(1, task)).isEmpty();
                TrainingExecution timeout =
                        retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(pending.id(), 2));
                awaitPlanningFailure(executions, timeout.id(), "MODEL_TIMEOUT");
                assertThat(sends.get()).isEqualTo(3);
                assertThat(questions.currentQuestion(1, task)).isEmpty();
                TrainingExecution invalid =
                        retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(timeout.id(), 2));
                awaitPlanningFailure(executions, invalid.id(), "INVALID_QUESTION_EVIDENCE");
                assertThat(budgetValue("training_execution", invalid.id(), "unknown", "CHAT"))
                        .isEqualTo(3);
                assertThat(budgetValue("training_execution", invalid.id(), "known", "CHAT"))
                        .isOne();
                assertThatThrownBy(() ->
                                retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(invalid.id(), 2)))
                        .hasMessage("INELIGIBLE");
                TrainingExecution restarted = questions.restartFirstQuestion(
                        1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.Restart(2, invalid.id()));
                awaitExecutionStatus(executions, restarted.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(questions.currentQuestion(1, task).orElseThrow().difficulty())
                        .isEqualTo("D2");
                context.getBean(TrainingWorker.class).execute(old);
                assertThat(sends.get()).isEqualTo(5);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, task))
                        .isOne();
                assertThat(budgetValue("training_task", task, "unknown", "CHAT"))
                        .isEqualTo(3);
            } finally {
                release.countDown();
                stub.stop(0);
            }
        }
    }

    private static void registerQuestionModels(
            AnnotationConfigApplicationContext app, com.sun.net.httpserver.HttpServer stub) {
        registerQuestionModels(app, stub, 30);
    }

    private static void registerQuestionModels(
            AnnotationConfigApplicationContext app, com.sun.net.httpserver.HttpServer stub, int timeout) {
        ModelProperties settings = new ModelProperties();
        settings.setEnabled(true);
        settings.setApiKey("offline-question-stub");
        settings.setChatModel("stub");
        settings.setChatTimeoutSeconds(timeout);
        settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
        app.registerBean(
                org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration().chatModel(settings));
        app.register(
                TrainingPlanningNode.class,
                TrainingPlanCheckpoint.class,
                TrainingModelGateway.class,
                TrainingQuestioningNode.class);
    }

    @Test
    void localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence() throws Exception {
        seedTraining();
        jdbc.update(
                """
                INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key)
                VALUES(9001,3,'source.md','local-training','stub')
                """);
        jdbc.update(
                """
                INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at)
                VALUES(9002,9001,'{}','PUBLISHED',1,clock_timestamp())
                """);
        jdbc.update("UPDATE document SET active_version_id=9002 WHERE id=9001");
        String vector = "[1," + "0,".repeat(1022) + "0]";
        String material = "source fact " + "😀".repeat(1200);
        jdbc.update(
                """
                INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,
                  source_start,source_end,embedding) VALUES(9003,3,9001,9002,0,?,0,1212,?::vector)
                """,
                material,
                vector);
        java.util.concurrent.ConcurrentLinkedQueue<String> sent = new java.util.concurrent.ConcurrentLinkedQueue<>();
        java.util.concurrent.atomic.AtomicBoolean brokenKeyword = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean brokenRerank = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean revoked = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicInteger sourceRace = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean failReplan = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> lastChatPayload =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean unknownQuestionEvidence =
                new java.util.concurrent.atomic.AtomicBoolean();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/embeddings", exchange -> {
            recordLocalPermit(sent, "EMBEDDING");
            respondLocal(
                    exchange,
                    "{\"object\":\"list\",\"model\":\"text-embedding-v4\",\"data\":["
                            + "{\"object\":\"embedding\",\"index\":0,\"embedding\":" + vector + "}],"
                            + "\"usage\":{\"prompt_tokens\":5,\"total_tokens\":5}}");
        });
        stub.createContext("/rerank", exchange -> {
            recordLocalPermit(sent, "RERANK");
            if (brokenRerank.get()) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            respondLocal(exchange, "{\"output\":{\"results\":[{\"index\":0,\"relevance_score\":0.8}]}}");
        });
        stub.createContext("/v1/chat/completions", exchange -> {
            recordLocalPermit(sent, "CHAT");
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            lastChatPayload.set(payload);
            if (!payload.contains("source fact")
                    || payload.contains("knowledgeBaseId")
                    || payload.contains("chunkId")) {
                throw new IllegalStateException("Invalid LOCAL evidence projection");
            }
            if (revoked.get()) jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9001");
            if (payload.contains("planObjective")) {
                assertThat(payload).contains("1536", "Point", "Goal", "E1");
                respondLocal(
                        exchange,
                        chatReply(
                                QUESTION.replace("[]}", unknownQuestionEvidence.get() ? "[\"E9\"]}" : "[\"E1\"]}"),
                                "stop"));
                return;
            }
            tools.jackson.databind.node.ObjectNode reply = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .createObjectNode()
                    .put("id", "local-stub")
                    .put("object", "chat.completion")
                    .put("created", 1)
                    .put("model", "stub");
            reply.putObject("usage")
                    .put("prompt_tokens", 25)
                    .put("completion_tokens", 15)
                    .put("total_tokens", 40);
            reply.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put(
                            "content",
                            """
                            {"schemaVersion":2,"objective":"Source plan","modules":[{"title":"Module","description":"Scope",
                            "priority":"HIGH","targetDepth":"CONCEPT","points":[{"title":"Point","objective":"Goal",
                            "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                            """);
            if (payload.contains("existingModuleKey") && failReplan.compareAndSet(true, false)) {
                respondLocal(exchange, chatReply("{invalid", "stop"));
                return;
            }
            if (payload.contains("existingModuleKey")) {
                var message = (tools.jackson.databind.node.ObjectNode)
                        reply.path("choices").path(0).path("message");
                String content = message.path("content")
                        .asText()
                        .replace("\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Refresh\",")
                        .replace("\"title\":\"Module\"", "\"existingModuleKey\":null,\"title\":\"Module\"")
                        .replace("\"title\":\"Point\"", "\"existingPointKey\":null,\"title\":\"Point\"");
                message.put("content", content);
            }
            respondLocal(exchange, reply.toString());
        });
        stub.createContext("/training-fixture", exchange -> {
            exchange.getResponseHeaders().set("X-Elastic-Product", "Elasticsearch");
            String path = exchange.getRequestURI().getPath();
            if ("HEAD".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            } else if (path.endsWith("/_mapping")) {
                respondLocal(
                        exchange,
                        """
                        {"training-fixture":{"mappings":{"properties":{
                          "chunk_id":{"type":"keyword"},"knowledge_base_id":{"type":"keyword"},
                          "document_id":{"type":"keyword"},"index_version_id":{"type":"keyword"},
                          "chunk_order":{"type":"integer"},
                          "content":{"type":"text","analyzer":"ik_max_word","search_analyzer":"ik_smart","similarity":"BM25"}}}}}
                        """);
            } else if (path.endsWith("/_settings")) {
                respondLocal(
                        exchange,
                        """
                        {"training-fixture":{"settings":{"index":{"max_terms_count":"65536"}}}}
                        """);
            } else if (path.endsWith("/_search")) {
                respondLocal(
                        exchange,
                        """
                        {"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":%d},
                        "hits":{"total":{"value":0,"relation":"eq"},"max_score":null,"hits":[]}}
                        """
                                .formatted(brokenKeyword.get() ? 1 : 0));
            } else {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        stub.start();
        java.util.function.Consumer<AnnotationConfigApplicationContext> localSetup = app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-local-training-stub");
            settings.setChatModel("stub");
            settings.setEmbeddingModel("text-embedding-v4");
            settings.setDimensions(1024);
            String endpoint = "http://127.0.0.1:" + stub.getAddress().getPort();
            settings.setBaseUrl(endpoint + "/v1");
            ModelConfiguration models = new ModelConfiguration();
            app.getEnvironment()
                    .getPropertySources()
                    .addFirst(new org.springframework.core.env.MapPropertySource(
                            "training-local-test",
                            Map.of(
                                    "assistant.elasticsearch.enabled",
                                    "true",
                                    "assistant.model.enabled",
                                    "true",
                                    "assistant.model.online-authorized",
                                    "true")));
            app.registerBean(JdbcTemplate.class, () -> jdbc);
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> {
                var chat = org.mockito.Mockito.spy(models.chatModel(settings));
                org.mockito.Mockito.doAnswer(invocation -> {
                            if (sourceRace.compareAndSet(1, 0)) {
                                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9011");
                            }
                            return invocation.callRealMethod();
                        })
                        .when(chat)
                        .getOptions();
                org.mockito.Mockito.doAnswer(invocation -> {
                            if (sourceRace.compareAndSet(2, 0)) {
                                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                                                .isActualTransactionActive())
                                        .isFalse();
                                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9011");
                            }
                            return invocation.callRealMethod();
                        })
                        .when(chat)
                        .call(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class));
                return chat;
            });
            app.registerBean(
                    SharedEmbeddingService.class, () -> new SharedEmbeddingService(models.embeddingModel(settings)));
            app.registerBean(
                    Reranker.class,
                    () -> new DashScopeReranker(
                            java.net.URI.create(endpoint + "/rerank"),
                            "offline-local-training-stub",
                            "qwen3-rerank",
                            java.time.Duration.ofSeconds(30)));
            app.registerBean(
                    co.elastic.clients.transport.rest_client.RestClientTransport.class,
                    () -> new com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.EsConfiguration()
                            .esTransport(endpoint));
            app.registerBean(
                    co.elastic.clients.elasticsearch.ElasticsearchClient.class,
                    () -> new co.elastic.clients.elasticsearch.ElasticsearchClient(
                            app.getBean(co.elastic.clients.transport.rest_client.RestClientTransport.class)));
            app.registerBean(
                    KeywordSearchRepository.class,
                    () -> new KeywordSearchRepository(
                            app.getBean(co.elastic.clients.elasticsearch.ElasticsearchClient.class),
                            "training-fixture"));
            app.register(KeywordRetriever.class, KeywordChunkRepository.class);
            app.register(
                    PublishedVersionSnapshotRepository.class,
                    PublishedVersionSnapshotService.class,
                    VectorSearchRepository.class,
                    VectorRetriever.class,
                    QueryEmbeddingService.class,
                    RrfFusionService.class,
                    RerankService.class,
                    RetrievalService.class,
                    TrainingLocalContext.class,
                    TrainingPlanningNode.class,
                    TrainingQuestioningNode.class,
                    TrainingPlanCheckpoint.class,
                    TrainingModelGateway.class);
        };
        TrainingExecution retryAcrossConfiguration;
        try {
            try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
                localSetup.accept(app);
                app.getEnvironment()
                        .getPropertySources()
                        .addFirst(new org.springframework.core.env.MapPropertySource(
                                "training-rerank-test",
                                Map.of("assistant.training.retrieval.strategy", "HYBRID_RERANK")));
            })) {
                TrainingAdmission admission = context.getBean(TrainingAdmission.class);
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingExecution first = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                org.awaitility.Awaitility.await()
                        .atMost(java.time.Duration.ofSeconds(20))
                        .until(() -> {
                            TrainingExecutionStatus state = executions
                                    .findExecution(1, first.id())
                                    .orElseThrow()
                                    .status();
                            return state == TrainingExecutionStatus.SUCCESS || state == TrainingExecutionStatus.FAILED;
                        });
                TrainingExecution delivered =
                        executions.findExecution(1, first.id()).orElseThrow();
                assertThat(delivered.status())
                        .as("LOCAL result code %s, requests %s", delivered.errorCode(), sent)
                        .isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(sent).containsExactly("EMBEDDING:1:1", "RERANK:1:1", "CHAT:1:0");
                for (String resource : List.of("RETRIEVAL", "EMBEDDING", "RERANK", "CHAT")) {
                    assertThat(budgetValue("training_execution", first.id(), "known", resource))
                            .isOne();
                    assertThat(budgetValue("training_task", first.taskId(), "known", resource))
                            .isOne();
                }
                assertThat(jdbc.queryForMap(
                                """
                        SELECT jsonb_array_length(result #> '{planningEvidence,actualEvidence}') AS count,
                            char_length(result #>> '{planningEvidence,actualEvidence,0,content}') AS length,
                            result #>> '{planningEvidence,actualEvidence,0,chunkId}' AS chunk,
                            result ->> 'requiresLocalAccess' AS dependency
                        FROM training_execution WHERE id=?
                        """,
                                first.id()))
                        .containsEntry("count", 1)
                        .containsEntry("length", 1200)
                        .containsEntry("chunk", "9003")
                        .containsEntry("dependency", "true");
                assertThat(jdbc.queryForObject(
                                "SELECT status FROM training_task WHERE id=?", String.class, first.taskId()))
                        .isEqualTo("PLAN_REVIEW");
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, first.taskId()))
                        .isZero();

                brokenKeyword.set(true);
                TrainingExecution faulty = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitPlanningFailure(executions, faulty.id(), "LOCAL_RETRIEVAL_FAILED");
                assertThat(sent).containsExactly("EMBEDDING:1:1", "RERANK:1:1", "CHAT:1:0", "EMBEDDING:1:1");
                brokenKeyword.set(false);
                brokenRerank.set(true);
                TrainingExecution unavailable = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitPlanningFailure(executions, unavailable.id(), "LOCAL_RETRIEVAL_FAILED");
                retryAcrossConfiguration =
                        executions.findExecution(1, unavailable.id()).orElseThrow();
                assertThat(retryAcrossConfiguration.budget()).contains("HYBRID_RERANK");
                assertThat(budgetValue("training_execution", unavailable.id(), "unknown", "RERANK"))
                        .isOne();
                assertThat(sent).hasSize(6);
                brokenRerank.set(false);
                revoked.set(true);
                TrainingExecution stale = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitPlanningFailure(executions, stale.id(), "LOCAL_SOURCE_UNAVAILABLE");
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM training_plan WHERE task_id=?", Long.class, stale.taskId()))
                        .isZero();
                TrainingExecution empty = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitPlanningFailure(executions, empty.id(), "LOCAL_INSUFFICIENT_EVIDENCE");
                assertThat(sent).hasSize(9);
                revoked.set(false);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                TrainingExecution replan = plans.regenerate(
                        1,
                        first.taskId(),
                        UUID.randomUUID(),
                        new TrainingPlanService.Regeneration(1, 1, 0L, null, "Refresh using local evidence"));
                awaitExecutionStatus(executions, replan.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(plans.currentDraft(1, first.taskId())
                                .orElseThrow()
                                .aggregate()
                                .plan()
                                .version())
                        .isEqualTo(2);
                assertThat(sent).hasSize(12);
                assertThat(jdbc.queryForObject(
                                "SELECT result #>> '{planningEvidence,actualEvidence,0,chunkId}' "
                                        + "FROM training_execution WHERE id=?",
                                String.class,
                                replan.id()))
                        .isEqualTo("9003");
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingRetry retry = context.getBean(TrainingRetry.class);
                unknownQuestionEvidence.set(true);
                TrainingExecution confirmed = questions.confirm(
                        1, first.taskId(), UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(2, 2, 0));
                awaitPlanningFailure(executions, confirmed.id(), "INVALID_QUESTION_EVIDENCE");
                assertThat(sent).hasSize(15);
                assertThat(questions.currentQuestion(1, first.taskId())).isEmpty();
                unknownQuestionEvidence.set(false);
                revoked.set(true);
                TrainingExecution second =
                        retry.retry(1, first.taskId(), UUID.randomUUID(), new TrainingRetry.Request(confirmed.id(), 3));
                awaitPlanningFailure(executions, second.id(), "LOCAL_SOURCE_UNAVAILABLE");
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, first.taskId()))
                        .isZero();
                assertThat(sent).hasSize(18);
                revoked.set(false);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                TrainingExecution third =
                        retry.retry(1, first.taskId(), UUID.randomUUID(), new TrainingRetry.Request(second.id(), 3));
                awaitExecutionStatus(executions, third.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(sent).hasSize(21);
                TrainingQuestionCheckpoint.QuestionView view =
                        questions.currentQuestion(1, first.taskId()).orElseThrow();
                assertThat(view.sources())
                        .containsExactly(new TrainingQuestionCheckpoint.Source("E1", 3, 9001, 9002, 9003));
                assertThat(view.toString()).doesNotContain("hidden");
                assertThat(jdbc.queryForMap(
                                """
                        SELECT actual_source_mode,evidence #>> '{actualEvidence,0,chunkId}' AS chunk,
                        question #>> '{evidenceIds,0}' AS reference FROM training_turn WHERE id=?
                        """,
                                view.turnId()))
                        .containsEntry("actual_source_mode", "LOCAL")
                        .containsEntry("chunk", "9003")
                        .containsEntry("reference", "E1");
                assertThat(budgetValue("training_execution", third.id(), "known", "RETRIEVAL"))
                        .isEqualTo(3);
                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9001");
                assertThatThrownBy(() -> questions.currentQuestion(1, first.taskId()))
                        .hasMessage("LOCAL_SOURCE_UNAVAILABLE");
            }
            // 默认 RRF 仍使用向量与 BM25 必需通道，且不会预占或传输 Rerank。
            jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
            brokenRerank.set(true);
            sent.clear();
            try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
                localSetup.accept(app);
                app.getEnvironment()
                        .getPropertySources()
                        .addFirst(new org.springframework.core.env.MapPropertySource(
                                "global-vector-test", Map.of("assistant.retrieval.default-strategy", "VECTOR")));
            })) {
                TrainingAdmission admission = context.getBean(TrainingAdmission.class);
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingExecution plan = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitExecutionStatus(executions, plan.id(), TrainingExecutionStatus.SUCCESS);
                TrainingExecution firstQuestion = questions.confirm(
                        1, plan.taskId(), UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(1, 1, 0));
                awaitExecutionStatus(executions, firstQuestion.id(), TrainingExecutionStatus.SUCCESS);
                TrainingQuestionCheckpoint.QuestionView view =
                        questions.currentQuestion(1, plan.taskId()).orElseThrow();
                assertThat(view.sources())
                        .containsExactly(new TrainingQuestionCheckpoint.Source("E1", 3, 9001, 9002, 9003));
                assertThat(context.getBean(TrainingTurnRepository.class)
                                .findTurn(1, view.turnId())
                                .orElseThrow()
                                .status())
                        .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
                assertThat(sent).containsExactly("EMBEDDING:1:1", "CHAT:1:0", "EMBEDDING:1:1", "CHAT:1:0");
                for (String resource : List.of("RETRIEVAL", "EMBEDDING", "CHAT")) {
                    assertThat(budgetValue("training_task", plan.taskId(), "known", resource))
                            .isEqualTo(2);
                }
                assertThat(budgetValue("training_task", plan.taskId(), "known", "RERANK"))
                        .isZero();
                brokenKeyword.set(true);
                TrainingExecution failed = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitPlanningFailure(executions, failed.id(), "LOCAL_RETRIEVAL_FAILED");
                assertThat(sent).hasSize(5);
                assertThat(executions.findExecution(1, plan.id()).orElseThrow().budget())
                        .contains("HYBRID_RRF");
                // 配置已回到 Training 默认 RRF，旧 RERANK 链仍按持久事实调用重排。
                brokenKeyword.set(false);
                brokenRerank.set(false);
                TrainingExecution continued = context.getBean(TrainingRetry.class)
                        .retry(
                                1,
                                retryAcrossConfiguration.taskId(),
                                UUID.randomUUID(),
                                new TrainingRetry.Request(
                                        retryAcrossConfiguration.id(),
                                        retryAcrossConfiguration.expectedStateVersion()));
                awaitExecutionStatus(executions, continued.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(executions
                                .findExecution(1, continued.id())
                                .orElseThrow()
                                .budget())
                        .contains("HYBRID_RERANK");
                assertThat(sent).hasSize(8);
                // A 仍是授权来源，但本轮仅召回 B。新草稿必须保留 A 的派生依赖。
                jdbc.update(
                        "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES(9011,3,'second.md','local-second','stub')");
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9012,9011,'{}','PUBLISHED',1,clock_timestamp())");
                jdbc.update("UPDATE document SET active_version_id=9012 WHERE id=9011");
                jdbc.update(
                        "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end,embedding) VALUES(9013,3,9011,9012,0,'source fact B',0,13,?::vector)",
                        vector);
                jdbc.update("UPDATE document_chunk SET embedding=NULL WHERE id=9003");
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                long task = plan.taskId();
                long state = plans.active(1, task).orElseThrow().stateVersion();
                String taskBudget =
                        jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=?", String.class, task);
                jdbc.update(
                        "UPDATE training_task SET budget=jsonb_set(budget,'{known,EMBEDDING}','1000') WHERE id=?",
                        task);
                long replanState = state;
                assertThatThrownBy(() -> plans.replan(
                                1,
                                task,
                                UUID.randomUUID(),
                                new TrainingPlanService.Replanning(replanState, 1, "No embedding allowance")))
                        .hasMessage("BUDGET_EXCEEDED");
                assertThat(sent).hasSize(8);
                jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=?", taskBudget, task);
                TrainingExecution draftB =
                        plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "Use B"));
                awaitExecutionStatus(executions, draftB.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(sent).hasSize(10);
                assertThat(jdbc.queryForMap(
                                "SELECT result #>> '{planningEvidence,actualEvidence,0,chunkId}' AS actual, result #>> '{planningEvidence,derivedDependencies,0,chunkId}' AS inherited FROM training_execution WHERE id=?",
                                draftB.id()))
                        .containsEntry("actual", "9013")
                        .containsEntry("inherited", "9003");
                state = plans.active(1, task).orElseThrow().stateVersion();
                TrainingExecution draftC = plans.replan(
                        1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "Use B again"));
                awaitExecutionStatus(executions, draftC.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(sent).hasSize(12);
                assertThat(jdbc.queryForObject(
                                "SELECT result #>> '{planningEvidence,derivedDependencies,0,chunkId}' FROM training_execution WHERE id=?",
                                String.class,
                                draftC.id()))
                        .isEqualTo("9003");
                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9011");
                long finalState = plans.active(1, task).orElseThrow().stateVersion();
                assertThatThrownBy(() -> plans.replan(
                                1,
                                task,
                                UUID.randomUUID(),
                                new TrainingPlanService.Replanning(finalState, 1, "Revoked draft")))
                        .hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                assertThatThrownBy(() -> plans.read(1, task, 2)).hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                assertThatThrownBy(() -> questions.confirmRevision(
                                1,
                                task,
                                UUID.randomUUID(),
                                new TrainingQuestionCheckpoint.RevisionConfirmation(finalState, 1, 3, 0)))
                        .hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                assertThat(sent).hasSize(12);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9011");
                // 本轮重新召回 A；B 仅来自实际草稿的历史来源依赖。
                jdbc.update("UPDATE document_chunk SET embedding=?::vector WHERE id=9003", vector);
                jdbc.update("UPDATE document_chunk SET embedding=NULL WHERE id=9013");
                // 资格事务前撤权：本次 Chat 无 HTTP 发送，且没有候选提交。
                long chatCount =
                        sent.stream().filter(item -> item.startsWith("CHAT")).count();
                sourceRace.set(1);
                TrainingExecution beforeSend = plans.replan(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingPlanService.Replanning(finalState, 1, "Before authorization"));
                awaitPlanningFailure(executions, beforeSend.id(), "LOCAL_SOURCE_UNAVAILABLE");
                assertThat(sent.stream().filter(item -> item.startsWith("CHAT")).count())
                        .isEqualTo(chatCount);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_plan WHERE task_id=?", Long.class, task))
                        .isEqualTo(3);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9011");
                // 资格事务结束后、真实传输前撤权：允许竞争窗口内发送一次，禁止成果提交。
                sourceRace.set(2);
                TrainingExecution afterEligibility = context.getBean(TrainingRetry.class)
                        .retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(beforeSend.id(), finalState));
                awaitPlanningFailure(executions, afterEligibility.id(), "LOCAL_SOURCE_UNAVAILABLE");
                assertThat(sent.stream().filter(item -> item.startsWith("CHAT")).count())
                        .isEqualTo(chatCount + 1);
                assertThat(lastChatPayload.get()).contains("source fact").doesNotContain("source fact B");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_plan WHERE task_id=?", Long.class, task))
                        .isEqualTo(3);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9011");
                // 旧来源协议可用原持久基准恢复派生依赖，直接编辑也保留这些依赖。
                jdbc.update(
                        "UPDATE training_execution SET result=result #- '{planningEvidence,derivedDependencies}' WHERE id=?",
                        draftC.id());
                TrainingPlanService.View latestDraft =
                        plans.currentDraft(1, task).orElseThrow();
                String edit =
                        """
                        {"schemaVersion":2,"objective":"Source plan","modules":[{"existingModuleKey":"%s","title":"Module","description":"Scope","priority":"HIGH","targetDepth":"CONCEPT","points":[{"existingPointKey":"%s","title":"Point","objective":"Goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                        """
                                .formatted(
                                        latestDraft
                                                .aggregate()
                                                .modules()
                                                .getFirst()
                                                .moduleKey(),
                                        latestDraft
                                                .aggregate()
                                                .points()
                                                .getFirst()
                                                .pointKey());
                plans.edit(1, task, UUID.randomUUID(), new TrainingPlanService.Revision(finalState, 3, 0), edit);
                TrainingExecution activated = questions.confirmRevision(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingQuestionCheckpoint.RevisionConfirmation(finalState + 1, 1, 3, 1));
                assertThat(activated.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(questions.currentQuestion(1, task).orElseThrow().turnId())
                        .isEqualTo(view.turnId());
                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9001");
                assertThatThrownBy(() -> plans.read(1, task, 3)).hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                assertThatThrownBy(() -> questions.currentQuestion(1, task)).hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_plan WHERE task_id=?", Long.class, task))
                        .isEqualTo(3);
                // C 路径仅用创建输入与新资料，旧拒绝草稿的 B 失权不阻碍 A 来源新草稿。
                jdbc.update("UPDATE document_chunk SET embedding=?::vector WHERE id=9013", vector);
                TrainingExecution originalB = admission
                        .createLocal(1, UUID.randomUUID(), localCreate(3L))
                        .execution();
                awaitExecutionStatus(executions, originalB.id(), TrainingExecutionStatus.SUCCESS);
                UUID rejectKey = UUID.randomUUID();
                plans.reject(1, originalB.taskId(), rejectKey, new TrainingPlanService.Revision(1, 1, 0));
                jdbc.update("UPDATE document SET deleted_at=clock_timestamp() WHERE id=9011");
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
                jdbc.update("UPDATE document_chunk SET embedding=?::vector WHERE id=9003", vector);
                TrainingExecution regenerated = plans.regenerate(
                        1,
                        originalB.taskId(),
                        UUID.randomUUID(),
                        new TrainingPlanService.Regeneration(2, 1, 0L, rejectKey, null));
                awaitExecutionStatus(executions, regenerated.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(jdbc.queryForMap(
                                "SELECT result #>> '{planningEvidence,actualEvidence,0,chunkId}' AS actual, jsonb_array_length(result #> '{planningEvidence,derivedDependencies}') AS inherited FROM training_execution WHERE id=?",
                                regenerated.id()))
                        .containsEntry("actual", "9003")
                        .containsEntry("inherited", 0);
                assertThat(plans.currentDraft(1, originalB.taskId())
                                .orElseThrow()
                                .aggregate()
                                .plan()
                                .version())
                        .isEqualTo(2);
                assertThatThrownBy(() -> plans.read(1, originalB.taskId(), 1)).hasMessage("LOCAL_SOURCE_UNAVAILABLE");
                // 真实 LOCAL HTTP 与固定策略：累计 Task Chat 不足时暂停、恢复、追加额度仍沿原 REPLAN。
                long budgetTask = originalB.taskId();
                TrainingExecution confirmedBudget = questions.confirm(
                        1, budgetTask, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(3, 2, 0));
                awaitExecutionStatus(executions, confirmedBudget.id(), TrainingExecutionStatus.SUCCESS);
                long budgetState = plans.active(1, budgetTask).orElseThrow().stateVersion();
                jdbc.update(
                        "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','299') WHERE id=?",
                        budgetTask);
                long beforeChat =
                        sent.stream().filter(item -> item.startsWith("CHAT")).count();
                failReplan.set(true);
                TrainingExecution failedBudgetReplan = plans.replan(
                        1,
                        budgetTask,
                        UUID.randomUUID(),
                        new TrainingPlanService.Replanning(budgetState, 2, "budget restore"));
                awaitPlanningFailure(executions, failedBudgetReplan.id(), "BUDGET_EXCEEDED");
                assertThat(sent.stream().filter(item -> item.startsWith("CHAT")).count())
                        .isEqualTo(beforeChat + 1);
                TrainingExecution failedChain =
                        executions.findExecution(1, failedBudgetReplan.id()).orElseThrow();
                assertThat(failedChain.budget()).contains("HYBRID_RRF");
                TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
                cancellation.pause(1, budgetTask, budgetState);
                cancellation.resume(1, budgetTask, budgetState + 1);
                assertThat(executions.findActive(1, budgetTask)).isEmpty();
                assertThat(sent.stream().filter(item -> item.startsWith("CHAT")).count())
                        .isEqualTo(beforeChat + 1);
                long resumedState = budgetState + 2;
                context.getBean(TrainingAllowanceAdmission.class)
                        .add(
                                1,
                                budgetTask,
                                UUID.randomUUID(),
                                new TrainingAllowanceAdmission.Request(
                                        resumedState, null, TrainingBudget.Resource.CHAT, 10));
                assertThatThrownBy(() -> plans.replan(
                                1,
                                budgetTask,
                                UUID.randomUUID(),
                                new TrainingPlanService.Replanning(resumedState, 2, "different adjustment")))
                        .hasMessage("INELIGIBLE");
                TrainingExecution continuedBudget = context.getBean(TrainingRetry.class)
                        .retry(
                                1,
                                budgetTask,
                                UUID.randomUUID(),
                                new TrainingRetry.Request(failedBudgetReplan.id(), resumedState));
                assertThat(continuedBudget.budget()).isEqualTo(failedChain.budget());
                assertThat(continuedBudget.deadlineAt()).isEqualTo(failedChain.deadlineAt());
                assertThat(continuedBudget.retryOfExecutionId()).isEqualTo(failedChain.id());
                awaitExecutionStatus(executions, continuedBudget.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(sent.stream().filter(item -> item.startsWith("CHAT")).count())
                        .isEqualTo(beforeChat + 2);
                assertThat(budgetValue("training_execution", continuedBudget.id(), "known", "CHAT"))
                        .isEqualTo(2);
                assertThat(budgetValue("training_execution", continuedBudget.id(), "known", "RETRIEVAL"))
                        .isEqualTo(2);
                assertThat(executions
                                .findExecution(1, continuedBudget.id())
                                .orElseThrow()
                                .budget())
                        .contains("HYBRID_RRF");
            }
        } finally {
            stub.stop(0);
        }
    }

    private void recordLocalPermit(java.util.Queue<String> sent, String resource) {
        sent.add(resource + ":"
                + jdbc.queryForObject(
                        """
                SELECT (budget->'pending'->>?) FROM training_execution WHERE status='RUNNING'
                """,
                        String.class,
                        resource)
                + ":"
                + jdbc.queryForObject(
                        """
                SELECT (budget->'pending'->>'RETRIEVAL') FROM training_execution WHERE status='RUNNING'
                """,
                        String.class));
    }

    private static void respondLocal(com.sun.net.httpserver.HttpExchange exchange, String body)
            throws java.io.IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (java.io.OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    @Test
    void rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure() throws Exception {
        seedTraining();
        var replanEntered = new java.util.concurrent.CountDownLatch(1);
        var releaseReplan = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean useRemainingBudget = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> replacement =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ConcurrentLinkedQueue<String> requests =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        String candidate =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                "priority":"HIGH","targetDepth":"CONCEPT","points":[{"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        stub.createContext("/v1/chat/completions", exchange -> {
            String request =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            requests.add(request);
            if (request.contains("Improve order")) {
                replanEntered.countDown();
                try {
                    if (!releaseReplan.await(12, java.util.concurrent.TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Replanning fixture timed out");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException(interrupted);
                }
            }
            var response = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .createObjectNode()
                    .put("id", "fixture")
                    .put("object", "chat.completion")
                    .put("created", 1)
                    .put("model", "stub");
            long inputTokens = 25;
            if (useRemainingBudget.compareAndSet(true, false)) {
                // 真实 Stub 用量按供应商回报结算，故意仅留下原基础请求的额度。
                long reserved = jdbc.queryForObject(
                        "SELECT (budget->'pending'->>'TOKENS')::bigint FROM training_execution WHERE status='RUNNING'",
                        Long.class);
                inputTokens = 64000 - reserved - 15;
            }
            response.putObject("usage")
                    .put("prompt_tokens", inputTokens)
                    .put("completion_tokens", 15)
                    .put("total_tokens", inputTokens + 15);
            response.putArray("choices")
                    .addObject()
                    .put("index", 0)
                    .put("finish_reason", "stop")
                    .putObject("message")
                    .put("role", "assistant")
                    .put(
                            "content",
                            fail.get()
                                    ? "{invalid"
                                    : java.util.Objects.requireNonNullElse(replacement.get(), candidate));
            respondLocal(exchange, response.toString());
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = repositoryContext(null, null, null, app -> {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-b2-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
            app.register(TrainingPlanningNode.class, TrainingPlanCheckpoint.class, TrainingModelGateway.class);
        })) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingExecution initial = admission
                    .createGeneral(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Create(
                                    "Original topic", null, null, null, null, "GENERAL", null, null))
                    .execution();
            awaitExecutionStatus(executions, initial.id(), TrainingExecutionStatus.SUCCESS);
            fail.set(true);
            TrainingExecution empty = admission
                    .createGeneral(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Create(
                                    "Original topic", null, null, null, null, "GENERAL", null, null))
                    .execution();
            awaitPlanningFailure(executions, empty.id(), "INVALID_PLAN");
            var restartEmpty = new TrainingPlanService.Regeneration(0, null, null, null, null);
            assertThatThrownBy(() -> plans.regenerate(1, empty.taskId(), UUID.randomUUID(), restartEmpty))
                    .hasMessage("INELIGIBLE");
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                    empty.id());
            fail.set(false);
            TrainingExecution emptyRestart = plans.regenerate(1, empty.taskId(), UUID.randomUUID(), restartEmpty);
            awaitExecutionStatus(executions, emptyRestart.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(plans.currentDraft(1, empty.taskId())
                            .orElseThrow()
                            .aggregate()
                            .plan()
                            .version())
                    .isOne();
            long taskId = initial.taskId();
            TrainingPlanService.View before = plans.currentDraft(1, taskId).orElseThrow();
            var module = before.aggregate().modules().getFirst();
            var point = before.aggregate().points().getFirst();
            String edit = candidate
                    .replace(
                            "\"title\":\"Module\"",
                            "\"existingModuleKey\":\"" + module.moduleKey() + "\",\"title\":\"Module\"")
                    .replace(
                            "\"title\":\"Point\"",
                            "\"existingPointKey\":\"" + point.pointKey() + "\",\"title\":\"Updated point\"");
            UUID editKey = UUID.randomUUID();
            TrainingPlanService.Revision initialRevision = new TrainingPlanService.Revision(1, 1, 0);
            TrainingExecution editReceipt = plans.edit(1, taskId, editKey, initialRevision, edit);
            assertThat(plans.edit(1, taskId, editKey, initialRevision, edit).id())
                    .isEqualTo(editReceipt.id());
            assertThatThrownBy(() -> plans.edit(1, taskId, UUID.randomUUID(), initialRevision, edit))
                    .hasMessage("INELIGIBLE");
            var edited = plans.currentDraft(1, taskId).orElseThrow();
            assertThat(edited.aggregate().points().getFirst().pointKey()).isNotEqualTo(point.pointKey());
            assertThat(edited.aggregate().plan().draftRevision()).isOne();
            assertThatThrownBy(() -> plans.read(2, taskId, 1)).hasMessage("INELIGIBLE");
            String replan = edit.replace(
                            "\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Improve order\",")
                    .replace(
                            point.pointKey().toString(),
                            edited.aggregate().points().getFirst().pointKey().toString());
            replacement.set(replan);
            String savedBudget =
                    jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=?", String.class, taskId);
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,TOKENS}','2995903') WHERE id=?", taskId);
            assertThatThrownBy(() -> plans.regenerate(
                            1,
                            taskId,
                            UUID.randomUUID(),
                            new TrainingPlanService.Regeneration(2, 1, 1L, null, "Improve order")))
                    .hasMessage("BUDGET_EXCEEDED");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=?", savedBudget, taskId);
            TrainingExecution replaced = plans.regenerate(
                    1,
                    taskId,
                    UUID.randomUUID(),
                    new TrainingPlanService.Regeneration(2, 1, 1L, null, "Improve order"));
            try {
                assertThat(replanEntered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                var during = new TrainingPlanService.Revision(2, 1, 1);
                assertThat(plans.currentDraft(1, taskId)
                                .orElseThrow()
                                .aggregate()
                                .plan()
                                .version())
                        .isOne();
                assertThatThrownBy(() -> plans.edit(1, taskId, UUID.randomUUID(), during, edit))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() -> plans.reject(1, taskId, UUID.randomUUID(), during))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                                .confirm(
                                        1,
                                        taskId,
                                        UUID.randomUUID(),
                                        new TrainingQuestionCheckpoint.Confirmation(2, 1, 1)))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() -> plans.regenerate(
                                1,
                                taskId,
                                UUID.randomUUID(),
                                new TrainingPlanService.Regeneration(2, 1, 1L, null, "Other adjustment")))
                        .hasMessage("INELIGIBLE");
            } finally {
                releaseReplan.countDown();
            }
            awaitExecutionStatus(executions, replaced.id(), TrainingExecutionStatus.SUCCESS);
            var newDraft = plans.currentDraft(1, taskId).orElseThrow();
            assertThat(newDraft.aggregate().plan().version()).isEqualTo(2);
            assertThat(newDraft.aggregate().points().getFirst().pointKey())
                    .isEqualTo(edited.aggregate().points().getFirst().pointKey());
            assertThat(newDraft.identityReview())
                    .containsExactly(new TrainingPlanService.IdentityReview(
                            edited.aggregate().points().getFirst().pointKey(), List.of(point.pointKey())));
            assertThat(plans.read(1, taskId, 1).orElseThrow().aggregate().plan().status())
                    .isEqualTo(TrainingPlanStatus.REJECTED);
            replacement.set(null);
            UUID rejectionKey = UUID.randomUUID();
            var reject = new TrainingPlanService.Revision(3, 2, 0);
            TrainingExecution rejected = plans.reject(1, taskId, rejectionKey, reject);
            assertThat(plans.reject(1, taskId, rejectionKey, reject).id()).isEqualTo(rejected.id());
            assertThat(plans.currentDraft(1, taskId)).isEmpty();
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id=?", String.class, taskId))
                    .isEqualTo("PLAN_REVIEW");
            var regeneration = new TrainingPlanService.Regeneration(4, 2, 0L, rejectionKey, null);
            String rejectedBudget =
                    jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=?", String.class, taskId);
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,TOKENS}','2995903') WHERE id=?", taskId);
            assertThatThrownBy(() -> plans.regenerate(1, taskId, UUID.randomUUID(), regeneration))
                    .hasMessage("BUDGET_EXCEEDED");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=?", rejectedBudget, taskId);
            assertThatThrownBy(() -> plans.regenerate(
                            1,
                            taskId,
                            UUID.randomUUID(),
                            new TrainingPlanService.Regeneration(4, 2, 0L, UUID.randomUUID(), null)))
                    .hasMessage("INELIGIBLE");
            fail.set(true);
            TrainingExecution failed = plans.regenerate(1, taskId, UUID.randomUUID(), regeneration);
            awaitPlanningFailure(executions, failed.id(), "INVALID_PLAN");
            assertThatThrownBy(() -> plans.regenerate(1, taskId, UUID.randomUUID(), regeneration))
                    .hasMessage("INELIGIBLE");
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                    failed.id());
            fail.set(false);
            UUID regenerateKey = UUID.randomUUID();
            TrainingExecution restarted = plans.regenerate(1, taskId, regenerateKey, regeneration);
            awaitExecutionStatus(executions, restarted.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(plans.regenerate(1, taskId, regenerateKey, regeneration).id())
                    .isEqualTo(restarted.id());
            assertThat(executions.findExecution(1, failed.id()).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
            var recovered = plans.currentDraft(1, taskId).orElseThrow();
            assertThat(recovered.aggregate().plan().version()).isEqualTo(3);
            assertThat(recovered.aggregate().plan().draftRevision()).isZero();
            assertThat(requests).allSatisfy(request -> assertThat(request).contains("Original topic"));
            TrainingExecution first = context.getBean(TrainingQuestionCheckpoint.class)
                    .confirm(1, taskId, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(5, 3, 0));
            assertThat(first.status()).isEqualTo(TrainingExecutionStatus.PENDING);
            assertThat(context.getBean(TrainingWorker.class).supports(first)).isFalse();
            assertThat(plans.active(1, taskId).orElseThrow().aggregate().plan().status())
                    .isEqualTo(TrainingPlanStatus.CONFIRMED);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, taskId))
                    .isZero();
            context.getBean(TrainingCancellation.class).cancel(1, taskId, first.id());
            var active = plans.active(1, taskId).orElseThrow();
            var activePoint = active.aggregate().points().getFirst();
            replacement.set(candidate
                    .replace("\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Reorder\",")
                    .replace("\"title\":\"Module\"", "\"existingModuleKey\":null,\"title\":\"Moved\"")
                    .replace(
                            "\"title\":\"Point\"",
                            "\"existingPointKey\":\"" + activePoint.pointKey() + "\",\"title\":\"Point\""));
            var replanRequest =
                    new TrainingPlanService.Replanning(active.stateVersion(), 3, "Train in a different order");
            String activeBudget =
                    jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=?", String.class, taskId);
            jdbc.update(
                    "UPDATE training_task SET budget=jsonb_set(budget,'{known,TOKENS}','2995903') WHERE id=?", taskId);
            assertThatThrownBy(() -> plans.replan(1, taskId, UUID.randomUUID(), replanRequest))
                    .hasMessage("BUDGET_EXCEEDED");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=?", activeBudget, taskId);
            UUID replanKey = UUID.randomUUID();
            TrainingExecution trainingCandidate = plans.replan(1, taskId, replanKey, replanRequest);
            awaitExecutionStatus(executions, trainingCandidate.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(plans.replan(1, taskId, replanKey, replanRequest).id()).isEqualTo(trainingCandidate.id());
            var draft = plans.currentDraft(1, taskId).orElseThrow();
            assertThat(draft.aggregate().plan().version()).isEqualTo(4);
            assertThat(draft.aggregate().points().getFirst().pointKey()).isEqualTo(activePoint.pointKey());
            assertThat(plans.active(1, taskId).orElseThrow().aggregate().plan().version())
                    .isEqualTo(3);
            fail.set(true);
            useRemainingBudget.set(true);
            int beforeFailure = requests.size();
            TrainingExecution failedReplan = plans.replan(
                    1,
                    taskId,
                    UUID.randomUUID(),
                    new TrainingPlanService.Replanning(draft.stateVersion(), 3, "Another ordering"));
            awaitPlanningFailure(executions, failedReplan.id(), "BUDGET_EXCEEDED");
            assertThat(requests).hasSize(beforeFailure + 1);
            // 较长新输入不能用来证明原链耗尽；可选修复失败后原基础请求仍可重试。
            assertThatThrownBy(() -> plans.replan(
                            1,
                            taskId,
                            UUID.randomUUID(),
                            new TrainingPlanService.Replanning(draft.stateVersion(), 3, "new ".repeat(490))))
                    .hasMessage("INELIGIBLE");
            assertThat(requests).hasSize(beforeFailure + 1);
            assertThat(plans.currentDraft(1, taskId)
                            .orElseThrow()
                            .aggregate()
                            .plan()
                            .version())
                    .isEqualTo(4);
            assertThat(plans.active(1, taskId).orElseThrow().aggregate().plan().version())
                    .isEqualTo(3);
            fail.set(false);
            TrainingExecution continued = context.getBean(TrainingRetry.class)
                    .retry(
                            1,
                            taskId,
                            UUID.randomUUID(),
                            new TrainingRetry.Request(failedReplan.id(), draft.stateVersion()));
            awaitExecutionStatus(executions, continued.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(continued.deadlineAt()).isEqualTo(failedReplan.deadlineAt());
            assertThat(continued.retryOfExecutionId()).isEqualTo(failedReplan.id());
            assertThat(requests).hasSize(beforeFailure + 2);
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void editingAndRejectingOneRevisionCannotBothCommitAndCrossModuleMovesKeepRows() throws Exception {
        seedTraining();
        jdbc.update("UPDATE training_task SET status='PLAN_REVIEW', source_mode='GENERAL', "
                + "knowledge_base_id=NULL, knowledge_base_name=NULL WHERE id=11");
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        UUID secondModule = UUID.randomUUID();
        UUID secondPoint = UUID.randomUUID();
        UUID thirdPoint = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_module(id, task_id, plan_version, module_key, title, description, priority, target_depth, sort_order)
                VALUES (22,11,1,?,'second','scope','HIGH','CONCEPT',2)
                """,
                secondModule);
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                  recommended_difficulty,sort_order)
                VALUES (32,11,1,21,?,'second point','goal','D1',2),(33,11,1,22,?,'third point','goal','D1',1)
                """,
                secondPoint,
                thirdPoint);
        String moved =
                """
                {"schemaVersion":2,"objective":"goal","modules":[
                {"existingModuleKey":"%s","title":"second","description":"scope","priority":"HIGH","targetDepth":"CONCEPT",
                 "points":[{"existingPointKey":"%s","title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false},
                           {"existingPointKey":"%s","title":"third point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]},
                {"existingModuleKey":"%s","title":"module","description":"scope","priority":"MEDIUM","targetDepth":"CONCEPT",
                 "points":[{"existingPointKey":"%s","title":"second point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]},
                {"existingModuleKey":null,"title":"new module","description":"independent scope","priority":"LOW","targetDepth":"APPLICATION",
                 "points":[{"existingPointKey":null,"title":"new point","objective":"new goal","recommendedDifficulty":"D2","isKeyPoint":false}]}]}
                """
                        .formatted(secondModule, point, thirdPoint, module, secondPoint);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            var initial = new TrainingPlanService.Revision(0, 1, 0);
            String conflict = moved.replace(
                            "\"existingModuleKey\":\"" + secondModule + "\"",
                            "\"existingModuleKey\":\"" + module + "\"")
                    .replace(
                            "\"existingModuleKey\":\"" + module + "\",\"title\":\"module\"",
                            "\"existingModuleKey\":null,\"title\":\"module\"");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), initial, conflict))
                    .hasMessage("INVALID_PLAN");
            String duplicate = moved.replace(
                    "\"existingModuleKey\":\"" + secondModule + "\"", "\"existingModuleKey\":\"" + module + "\"");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), initial, duplicate))
                    .hasMessage("INVALID_PLAN");
            plans.edit(1, 11, UUID.randomUUID(), initial, moved);
            var aggregate = plans.currentDraft(1, 11).orElseThrow().aggregate();
            assertThat(aggregate.modules().getFirst().id()).isEqualTo(22);
            assertThat(aggregate.modules().getFirst().moduleKey()).isEqualTo(secondModule);
            assertThat(aggregate.modules().get(1).moduleKey()).isEqualTo(module);
            assertThat(aggregate.modules().get(1).priority()).isEqualTo("MEDIUM");
            assertThat(aggregate.modules().getLast().moduleKey()).isNotIn(module, secondModule);
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityReview())
                    .allSatisfy(item -> assertThat(item.kind()).isEqualTo(TrainingPlanService.IdentityKind.POINT));
            assertThat(aggregate.points().stream()
                            .filter(p -> p.id() == 31)
                            .findFirst()
                            .orElseThrow()
                            .moduleId())
                    .isEqualTo(22);
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var revision = new TrainingPlanService.Revision(1, 1, 1);
            var edit = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(
                        () -> plans.edit(1, 11, UUID.randomUUID(), revision, moved));
            });
            var reject = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(
                        () -> plans.reject(1, 11, UUID.randomUUID(), revision));
            });
            Throwable editError = edit.get(15, java.util.concurrent.TimeUnit.SECONDS);
            Throwable rejectError = reject.get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertThat((editError == null) != (rejectError == null)).isTrue();
            assertThat(editError == null ? rejectError : editError).hasMessage("INELIGIBLE");
        }
    }

    @Test
    void initialConfirmationAndCancellationCompeteForTheSameTaskVersion() throws Exception {
        seedTraining();
        jdbc.update("UPDATE training_task SET status='PLAN_REVIEW', source_mode='GENERAL', "
                + "knowledge_base_id=NULL, knowledge_base_name=NULL WHERE id=11");
        jdbc.update(
                "UPDATE training_module SET description='scope',priority='HIGH',target_depth='CONCEPT' WHERE id=21");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D1' WHERE id=31");
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var confirm = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(() -> questions.confirm(
                        1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(0, 1, 0)));
            });
            var cancel = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(() -> cancellation.cancelTask(1, 11, 0));
            });
            boolean confirmed = confirm.get(15, java.util.concurrent.TimeUnit.SECONDS) == null;
            boolean cancelled = cancel.get(15, java.util.concurrent.TimeUnit.SECONDS) == null;
            assertThat(confirmed != cancelled).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM training_task WHERE id=11", String.class))
                    .isEqualTo(confirmed ? "TRAINING" : "CANCELLED");
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE task_id=11 "
                                    + "AND action='CONFIRM_PLAN' AND status='PENDING'",
                            Long.class))
                    .isEqualTo(confirmed ? 1L : 0L);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isZero();
        }
    }

    @Test
    void revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        addExecution(61, 11, "FAILED");
        jdbc.update("UPDATE training_execution SET action='FREE_TEXT',turn_id=41,expected_state_version=2 "
                + "WHERE id=61");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            UUID key = UUID.randomUUID();
            var revision = new TrainingQuestionCheckpoint.RevisionConfirmation(0, 1, 2, 0);
            TrainingExecution first = questions.confirmRevision(1, 11, key, revision);
            assertThat(first.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(first.turnId()).isEqualTo(41L);
            assertThat(questions.confirmRevision(1, 11, key, revision)).isEqualTo(first);
            var atTwo = tasks.findTask(1, 11L).orElseThrow();
            assertThat(atTwo.currentTurnId()).isNull();
            assertThat(atTwo.outcomeVersion()).isOne();
            assertThat(turns.currentTurnId(atTwo)).isEqualTo(41L);
            addRevisionDraft(3, true);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(1, 1, 3, 0)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution second = questions.confirmRevision(
                    1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(1, 2, 3, 0));
            assertThat(second.turnId()).isEqualTo(41L);
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(2L);
            var executions = context.getBean(TrainingExecutionRepository.class);
            assertThat(executions.findLatest(1, 11).orElseThrow().id()).isEqualTo(second.id());
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(61, 2)))
                    .hasMessage("INELIGIBLE");
            assertThat(turns.currentBinding(tasks.findTask(1, 11L).orElseThrow()))
                    .get()
                    .extracting(TrainingExecution::id)
                    .isEqualTo(second.id());
            assertThat(turns.findTurn(1, 41L).orElseThrow().planVersion()).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "SELECT result->'positionChange'->>'replacedBindingId' "
                                    + "FROM training_execution WHERE id=?",
                            String.class,
                            second.id()))
                    .isEqualTo(first.id().toString());

            jdbc.update("UPDATE training_task SET active_plan_version=2,current_module_id=102,"
                    + "current_point_id=202 WHERE id=11");
            assertThat(turns.currentTurnId(tasks.findTask(1, 11L).orElseThrow()))
                    .isNull();
            jdbc.update("UPDATE training_task SET active_plan_version=3,current_module_id=103,"
                    + "current_point_id=203 WHERE id=11");
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 41L, 2))
                    .execution();
            assertThat(turns.findTurn(1, 41L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ANSWERED);
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(3L);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            cancellation.pause(1, 11, 3);
            TrainingExecution resumed = cancellation.resumeAndRetry(1, 11, 4, UUID.randomUUID(), accepted.id());
            TrainingExecution resumedGeneration = context.getBean(TrainingPendingQueue.class)
                    .claim(resumed.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(resumedGeneration.turnId()).isEqualTo(41L);
            assertThat(context.getBean(TrainingCheckpoint.class).eligible(resumedGeneration))
                    .isTrue();
            assertThat(turns.countFormalAssessments(
                            1, 11, turns.findTurn(1, 41L).orElseThrow().pointKey()))
                    .isOne();
            var checkpoint = context.getBean(TrainingCheckpoint.class);
            assertThat(checkpoint.eligible(accepted)).isFalse();
            TrainingTurn answer = turns.findTurn(1, 41L).orElseThrow();
            UUID assessmentId = UUID.randomUUID();
            String versioned = "{\"schemaVersion\":1}";
            TrainingMastery outcome = new TrainingMastery(
                    11L,
                    answer.pointKey(),
                    "IN_PROGRESS",
                    "UNASSESSED",
                    1L,
                    0L,
                    41L,
                    assessmentId,
                    versioned,
                    versioned,
                    versioned,
                    null,
                    null,
                    null,
                    null);
            TrainingWorker.StepResult result = context.getBean(TrainingAssessmentCheckpoint.class)
                    .result(
                            resumedGeneration,
                            answer,
                            """
                            {"schemaVersion":1,"effectiveRevisionId":"%s","revisions":[
                            {"revisionId":"%s","valid":true,"result":"UNKNOWN","evidenceQualification":"KNOWLEDGE_GAP"}]}
                            """
                                    .formatted(assessmentId, assessmentId),
                            outcome);
            TrainingExecution assessed =
                    checkpoint.commit(resumedGeneration, result).orElseThrow();
            assertThat(assessed.currentStep()).isEqualTo("GENERATING_FOLLOW_UP");
            assertThat(checkpoint.eligible(assessed)).isTrue();
            assertThat(turns.findTurn(1, 41L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ASSESSED);
            TrainingTurn followUp = new TrainingTurn(
                    42L,
                    11L,
                    2L,
                    3,
                    103L,
                    203L,
                    answer.pointKey(),
                    41L,
                    null,
                    TrainingTurnStatus.WAITING_ANSWER,
                    1,
                    "GENERAL",
                    versioned,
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
            TrainingExecution delivered = checkpoint
                    .commit(assessed, questions.result(assessed, followUp))
                    .orElseThrow();
            assertThat(delivered.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(turns.currentTurnId(tasks.findTask(1, 11L).orElseThrow()))
                    .isEqualTo(42L);
            jdbc.update("UPDATE training_task SET current_turn_id=NULL WHERE id=11");
            assertThat(turns.currentTurnId(tasks.findTask(1, 11L).orElseThrow()))
                    .isNull();

            // 恢复刚才用于验证绑定失效的直接指针，验证后续换版保留既有正式考察及掌握事实。
            jdbc.update("UPDATE training_task SET current_turn_id=42 WHERE id=11");
            TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
            TrainingMastery priorMastery =
                    mastery.findMastery(1, 11L, answer.pointKey()).orElseThrow();
            TrainingTurn priorAssessment = turns.findTurn(1, 41L).orElseThrow();
            addRevisionDraft(4, true);
            long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingExecution keep = questions.confirmRevision(
                    1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(version, 3, 4, 0));
            assertThat(keep.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(turns.currentTurnId(tasks.findTask(1, 11L).orElseThrow()))
                    .isEqualTo(42L);
            assertThat(mastery.findMastery(1, 11L, answer.pointKey())).contains(priorMastery);
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey())).isOne();

            addRevisionDraft(5, false);
            version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingExecution replace =
                    questions.confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, version, 4, 5));
            assertThat(replace.status()).isEqualTo(TrainingExecutionStatus.PENDING);
            assertThat(turns.currentTurnId(tasks.findTask(1, 11L).orElseThrow()))
                    .isNull();
            assertThat(turns.findTurn(1, 42L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.CLOSED);
            assertThat(turns.findTurn(1, 41L)).contains(priorAssessment);
            assertThat(mastery.findMastery(1, 11L, answer.pointKey())).contains(priorMastery);
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey())).isOne();
        }
    }

    @Test
    void revisionClosesRemovedQuestionAndAtomicallyQueuesQuestionAtNewLocation() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, false);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingExecution revision =
                    questions.confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 0, 1, 2));
            assertThat(revision.status()).isEqualTo(TrainingExecutionStatus.PENDING);
            assertThat(revision.currentStep()).isEqualTo("GENERATING_FIRST_QUESTION");
            var task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.activePlanVersion()).isEqualTo(2);
            assertThat(task.currentPointId()).isEqualTo(202L);
            assertThat(task.currentTurnId()).isNull();
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 41L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.CLOSED);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isOne();
        }
    }

    @Test
    void revisionRollsBackActivationAndQuestionClosureIfReceiptInsertFails() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, false);
        jdbc.execute("ALTER TABLE training_execution ADD CONSTRAINT test_reject_revision "
                + "CHECK (action <> 'CONFIRM_PLAN_REVISION')");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                            .confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 0, 1, 2)))
                    .hasStackTraceContaining("test_reject_revision");
            var task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.activePlanVersion()).isOne();
            assertThat(task.currentTurnId()).isEqualTo(41L);
            assertThat(task.stateVersion()).isZero();
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 41L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(context.getBean(TrainingPlanService.class)
                            .currentDraft(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .plan()
                            .version())
                    .isEqualTo(2);
        }
    }

    @Test
    void revisionAndFormalAnswerCannotBothWinTheSameVersion() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, false);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var confirm = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(
                        () -> context.getBean(TrainingQuestionCheckpoint.class)
                                .confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 0, 1, 2)));
            });
            var answer = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(() -> TrainingInternalAssembly.accept(
                        context.getBean(TrainingAdmission.class),
                        1,
                        UUID.randomUUID(),
                        answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0)));
            });
            boolean revisionWon = confirm.get(15, java.util.concurrent.TimeUnit.SECONDS) == null;
            boolean answerWon = answer.get(15, java.util.concurrent.TimeUnit.SECONDS) == null;
            assertThat(revisionWon).isNotEqualTo(answerWon);
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 41L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(revisionWon ? TrainingTurnStatus.CLOSED : TrainingTurnStatus.ANSWERED);
        }
    }

    @Test
    void revisionWithNoEligibleNewPointPreservesOriginalPlanAndQuestion() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, false);
        jdbc.update(
                """
                INSERT INTO training_mastery(task_id,point_key,training_status,effective_basis,strengths,weaknesses)
                SELECT 11,point_key,'COMPLETED','{"schemaVersion":1}','{"schemaVersion":1}','{"schemaVersion":1}'
                FROM training_knowledge_point WHERE id=202
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                            .confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 0, 1, 2)))
                    .hasMessage("ASSESSMENT_LIMIT");
            var task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.activePlanVersion()).isOne();
            assertThat(task.currentTurnId()).isEqualTo(41L);
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 41L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void revisionCompetesWithDraftEditOrPause(boolean edit) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        String candidate =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"existingModuleKey":null,"title":"Updated","description":"Scope",
                "priority":"HIGH","targetDepth":"CONCEPT","points":[{"existingPointKey":null,"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var confirm = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(
                        () -> context.getBean(TrainingQuestionCheckpoint.class)
                                .confirmRevision(
                                        1,
                                        11,
                                        UUID.randomUUID(),
                                        new TrainingQuestionCheckpoint.RevisionConfirmation(0, 1, 2, 0)));
            });
            var competing = pool.submit(() -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return org.assertj.core.api.Assertions.catchThrowable(() -> {
                    if (edit)
                        context.getBean(TrainingPlanService.class)
                                .edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(0, 2, 0), candidate);
                    else context.getBean(TrainingCancellation.class).pause(1, 11, 0);
                });
            });
            boolean revisionWon = confirm.get(15, java.util.concurrent.TimeUnit.SECONDS) == null;
            assertThat(competing.get(15, java.util.concurrent.TimeUnit.SECONDS) == null)
                    .isNotEqualTo(revisionWon);
            var task = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow();
            assertThat(task.activePlanVersion()).isEqualTo(revisionWon ? 2 : 1);
        }
    }

    @Test
    void draftOmittedPointKeyMustPreserveExactIdentity() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL WHERE id=11");
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        String candidate =
                """
                {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"module",
                 "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                 {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            plans.edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(0, 1, 0), candidate);
            assertThat(plans.currentDraft(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(module);
            assertThat(plans.currentDraft(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .points()
                            .getFirst()
                            .pointKey())
                    .isEqualTo(point);
        }
    }

    @Test
    void modulePointV2AdjudicationIsAtomicAndPreservesTrainingFacts() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        addTurn(42, 2);
        jdbc.update("UPDATE training_task SET current_turn_id=42,last_interaction_sequence=2 WHERE id=11");
        jdbc.update("UPDATE training_turn SET actual_source_mode='GENERAL' WHERE id=42");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecution answer = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 42, 0))
                    .execution();
            context.getBean(TrainingCancellation.class).cancel(1, 11, answer.id());
            jdbc.update("UPDATE training_turn SET status='ASSESSED',assessment='{\"schemaVersion\":1}' WHERE id=42");
            jdbc.update("UPDATE training_task SET current_turn_id=41 WHERE id=11");
            jdbc.update(
                    """
                INSERT INTO training_mastery(task_id,point_key,training_status,mastery_level,assessment_count,effective_basis,strengths,weaknesses)
                VALUES (11,?,'IN_PROGRESS','PARTIAL',1,'{"schemaVersion":1}','{"schemaVersion":1}','{"schemaVersion":1}')
                """,
                    point);
            String mastery = jdbc.queryForObject(
                    "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11", String.class);
            List<String> historical = jdbc.queryForList(
                    "SELECT row_to_json(m)::text FROM training_module m WHERE task_id=11 AND plan_version=1",
                    String.class);
            String candidate =
                    """
                    {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"changed module",
                    "description":"different scope","priority":"LOW","targetDepth":"APPLICATION","points":[
                    {"existingPointKey":null,"title":"point","objective":"paraphrased goal","recommendedDifficulty":"D2","isKeyPoint":false}]}]}
                    """;
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingExecution edited =
                    plans.edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(1, 2, 0), candidate);
            assertThat(edited.result()).contains("\"schemaVersion\": 2", "MODULE", "POINT", "candidates", "origins");
            assertThat(edited.result()).doesNotContain("legacyFresh");
            var draft = plans.currentDraft(1, 11).orElseThrow();
            UUID proposedModule = draft.aggregate().modules().getFirst().moduleKey();
            UUID proposedPoint = draft.aggregate().points().getFirst().pointKey();
            assertThat(draft.identityReview())
                    .containsExactlyInAnyOrder(
                            new TrainingPlanService.IdentityReview(
                                    TrainingPlanService.IdentityKind.MODULE, proposedModule, List.of(module)),
                            new TrainingPlanService.IdentityReview(proposedPoint, List.of(point)));
            assertThat(draft.identityOrigins())
                    .contains(new TrainingPlanService.IdentityOrigin(
                            TrainingPlanService.IdentityKind.MODULE, module, 1, "module", "scope"));
            var moduleDecision = new TrainingQuestionCheckpoint.IdentityDecision(
                    proposedModule, module, TrainingPlanService.IdentityKind.MODULE);
            var badPoint = new TrainingQuestionCheckpoint.IdentityDecision(proposedPoint, module);
            var pointDecision = new TrainingQuestionCheckpoint.IdentityDecision(proposedPoint, point);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    2, 1, 2, 1, List.of(moduleDecision, badPoint))))
                    .hasMessage("INVALID_PLAN");
            assertThat(plans.currentDraft(1, 11).orElseThrow()).isEqualTo(draft);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    2, 1, 2, 0, List.of(moduleDecision, pointDecision))))
                    .hasMessage("INELIGIBLE");
            UUID confirmKey = UUID.randomUUID();
            var request = new TrainingQuestionCheckpoint.RevisionConfirmation(
                    2, 1, 2, 1, List.of(moduleDecision, pointDecision));
            jdbc.execute(
                    "ALTER TABLE training_execution ADD CONSTRAINT test_reject_mixed_identity CHECK (action <> 'CONFIRM_PLAN_REVISION')");
            assertThatThrownBy(() -> questions.confirmRevision(1, 11, confirmKey, request))
                    .hasStackTraceContaining("test_reject_mixed_identity");
            assertThat(plans.currentDraft(1, 11).orElseThrow()).isEqualTo(draft);
            jdbc.execute("ALTER TABLE training_execution DROP CONSTRAINT test_reject_mixed_identity");
            TrainingExecution confirmed = questions.confirmRevision(1, 11, confirmKey, request);
            assertThat(confirmed.turnId()).isEqualTo(41L);
            assertThat(questions.confirmRevision(1, 11, confirmKey, request)).isEqualTo(confirmed);
            var active = plans.active(1, 11).orElseThrow().aggregate();
            assertThat(active.modules().getFirst().moduleKey()).isEqualTo(module);
            assertThat(active.points().getFirst().pointKey()).isEqualTo(point);
            assertThat(jdbc.queryForObject(
                            "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11", String.class))
                    .isEqualTo(mastery);
            assertThat(context.getBean(TrainingTurnRepository.class).countFormalAssessments(1, 11, point))
                    .isOne();
            assertThat(jdbc.queryForList(
                            "SELECT row_to_json(m)::text FROM training_module m WHERE task_id=11 AND plan_version=1",
                            String.class))
                    .isEqualTo(historical);
        }
    }

    @Test
    void legacyModuleDraftRequiresRebuildOrRestoresDeterministicIdentity() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        UUID provisional = UUID.randomUUID();
        UUID pointCandidate = UUID.randomUUID();
        jdbc.update("UPDATE training_module SET module_key=? WHERE id=102", provisional);
        jdbc.update(
                "UPDATE training_knowledge_point SET point_key=?,objective='paraphrased goal' WHERE id=202",
                pointCandidate);
        addExecution(61, 11, "SUCCESS");
        String v1 =
                """
                {"schemaVersion":1,"planVersion":2,"draftRevision":0,"identityReview":{"schemaVersion":1,
                "pending":[{"candidateKey":"%s","possibleContinuations":["%s"]}],
                "origins":[{"pointKey":"%s","planVersion":1,"title":"point","objective":"goal"}]}}
                """
                        .formatted(pointCandidate, point, point);
        jdbc.update("UPDATE training_execution SET action='EDIT_PLAN_DRAFT',result=CAST(? AS jsonb) WHERE id=61", v1);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityReview())
                    .containsExactly(new TrainingPlanService.IdentityReview(pointCandidate, List.of(point)));
            var request = new TrainingQuestionCheckpoint.RevisionConfirmation(
                    0, 1, 2, 0, List.of(new TrainingQuestionCheckpoint.IdentityDecision(pointCandidate, point)));
            jdbc.update("UPDATE training_module SET description='ambiguous scope' WHERE id=102");
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityRequiresRebuild())
                    .isTrue();
            assertThatThrownBy(() -> questions.confirmRevision(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INVALID_PLAN");
            jdbc.update("UPDATE training_module SET description='scope' WHERE id=102");
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityRequiresRebuild())
                    .isFalse();
            assertThat(questions
                            .confirmRevision(1, 11, UUID.randomUUID(), request)
                            .turnId())
                    .isEqualTo(41L);
            assertThat(plans.active(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(module);
            assertThat(plans.read(1, 11, 2).orElseThrow().identityReview()).isEmpty();
            assertThat(jdbc.queryForObject(
                            "SELECT result=CAST(? AS jsonb) FROM training_execution WHERE id=61", Boolean.class, v1))
                    .isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void legacyRegeneratedModuleUsesProtectedBasisOrFreshPlan(boolean explicitlyRejected) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,initial_difficulty='D1' WHERE id=11");
        jdbc.update("UPDATE training_plan SET status='REJECTED' WHERE task_id=11 AND version=1");
        addRevisionDraft(2, true);
        UUID original = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID provisional = UUID.randomUUID();
        jdbc.update("UPDATE training_module SET module_key=? WHERE id=102", provisional);
        addExecution(61, 11, "SUCCESS");
        String result =
                """
                {"schemaVersion":1,"draftPlanVersion":2,"draftRevision":0,
                "planningBasis":{"version":1,"revision":0,"rejected":%s},
                "identityReview":{"schemaVersion":1,"pending":[],"origins":[]}}
                """
                        .formatted(explicitlyRejected);
        jdbc.update(
                "UPDATE training_execution SET action='REGENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=61", result);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityRequiresRebuild())
                    .isFalse();
            TrainingExecution confirmed = context.getBean(TrainingQuestionCheckpoint.class)
                    .confirm(1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(0, 2, 0));
            assertThat(confirmed.status()).isEqualTo(TrainingExecutionStatus.PENDING);
            assertThat(plans.active(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(explicitlyRejected ? provisional : original);
            assertThat(plans.read(1, 11, 1)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(original);
            assertThat(jdbc.queryForObject(
                            "SELECT result=CAST(? AS jsonb) FROM training_execution WHERE id=61",
                            Boolean.class,
                            result))
                    .isTrue();
        }
    }

    @Test
    void unresolvedModuleOriginSurvivesReeditingAndRestart() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,initial_difficulty='D1' WHERE id=11");
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        String original =
                """
                {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"module",
                "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        UUID provisional;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            plans.edit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingPlanService.Revision(0, 1, 0),
                    original.replace("\"title\":\"module\"", "\"title\":\"new module title\""));
            var draft = plans.currentDraft(1, 11).orElseThrow();
            provisional = draft.aggregate().modules().getFirst().moduleKey();
            assertThat(provisional).isNotEqualTo(module);
            assertThat(draft.identityReview())
                    .containsExactly(new TrainingPlanService.IdentityReview(
                            TrainingPlanService.IdentityKind.MODULE, provisional, List.of(module)));
            assertThat(draft.aggregate().points().getFirst().pointKey()).isEqualTo(point);
        }
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            var draft = plans.currentDraft(1, 11).orElseThrow();
            assertThat(draft.identityOrigins())
                    .containsExactly(new TrainingPlanService.IdentityOrigin(
                            TrainingPlanService.IdentityKind.MODULE, module, 1, "module", "scope"));
            plans.edit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingPlanService.Revision(1, 1, 1),
                    original.replace("\"existingModuleKey\":null", "\"existingModuleKey\":\"" + provisional + "\""));
            var restored = plans.currentDraft(1, 11).orElseThrow();
            assertThat(restored.identityReview()).isEmpty();
            assertThat(restored.aggregate().modules().getFirst().moduleKey()).isEqualTo(module);
            assertThat(restored.aggregate().points().getFirst().pointKey()).isEqualTo(point);
            assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                            .confirm(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingQuestionCheckpoint.Confirmation(
                                            2,
                                            1,
                                            2,
                                            0,
                                            0,
                                            List.of(new TrainingQuestionCheckpoint.IdentityDecision(
                                                    provisional, module, TrainingPlanService.IdentityKind.MODULE)))))
                    .hasMessage("INVALID_PLAN");
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "EDIT,true",
        "EDIT,false",
        "REPLAN,true",
        "REPLAN,false",
        "V1,false",
        "AMBIGUOUS,false"
    })
    void duplicateConfirmedModuleHistoryPreservesActiveIdentity(String entry, boolean explicit) throws Exception {
        seedTraining();
        java.util.concurrent.atomic.AtomicReference<String> response =
                new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext(
                "/v1/chat/completions", exchange -> respondLocal(exchange, chatReply(response.get(), "stop")));
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
            long task = prepareReplanBudgetTask(context);
            UUID oldKey = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=9001", UUID.class);
            UUID activeKey = UUID.randomUUID();
            UUID point =
                    jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=9002", UUID.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            assertThat(questions
                            .confirmRevision(
                                    1,
                                    task,
                                    UUID.randomUUID(),
                                    new TrainingQuestionCheckpoint.RevisionConfirmation(3, 1, 2, 0))
                            .turnId())
                    .isEqualTo(9003L);
            // 模拟旧版确认时为相同内容分配了新模块 UUID，保留真实确认回执和历史题绑定。
            jdbc.update("UPDATE training_module SET module_key=? WHERE id=9004", activeKey);
            jdbc.update(
                    """
                    INSERT INTO training_mastery(task_id,point_key,training_status,mastery_level,assessment_count,effective_basis,strengths,weaknesses)
                    VALUES (?,?,'IN_PROGRESS','PARTIAL',0,'{"schemaVersion":1}','{"schemaVersion":1}','{"schemaVersion":1}')
                    """,
                    task,
                    point);
            List<String> history = jdbc.queryForList(
                    "SELECT row_to_json(m)::text FROM training_module m WHERE task_id=? ORDER BY plan_version",
                    String.class,
                    task);
            String mastery = jdbc.queryForObject(
                    "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=?", String.class, task);
            String turn =
                    jdbc.queryForObject("SELECT row_to_json(t)::text FROM training_turn t WHERE id=9003", String.class);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            String candidate =
                    """
                    {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"module",
                    "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                    {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                    """;
            if (explicit)
                candidate =
                        candidate.replace("\"existingModuleKey\":null", "\"existingModuleKey\":\"" + activeKey + "\"");
            if (entry.equals("REPLAN")) {
                response.set(
                        candidate.replace("\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Reorder\","));
                TrainingExecution replanned =
                        plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(4, 2, "Reorder"));
                awaitExecutionStatus(executions, replanned.id(), TrainingExecutionStatus.SUCCESS);
            } else {
                jdbc.update(
                        "INSERT INTO training_plan(task_id,version,status,objective) VALUES (?,3,'DRAFT','goal')",
                        task);
                jdbc.update(
                        """
                        INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                        VALUES (9006,?,3,?,'module','scope','HIGH','CONCEPT',0)
                        """,
                        task,
                        entry.equals("V1") ? UUID.randomUUID() : activeKey);
                jdbc.update(
                        """
                        INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order)
                        VALUES (9007,?,3,9006,?,'point','goal','D1',0)
                        """,
                        task,
                        point);
                if (entry.equals("AMBIGUOUS")) {
                    // A 在 V2 中改名且仍活跃，A 和 B 均确实匹配历史内容，不能自动裁决。
                    jdbc.update(
                            """
                            INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                            VALUES(9008,?,2,?,'other module','other scope','HIGH','CONCEPT',1),
                                  (9009,?,3,?,'other module','other scope','HIGH','CONCEPT',1)
                            """,
                            task,
                            oldKey,
                            task,
                            oldKey);
                    UUID otherPoint = UUID.randomUUID();
                    jdbc.update(
                            """
                            INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order)
                            VALUES(9010,?,2,9008,?,'other point','other goal','D1',0),
                                  (9011,?,3,9009,?,'other point','other goal','D1',0)
                            """,
                            task,
                            otherPoint,
                            task,
                            otherPoint);
                    String ambiguous = candidate;
                    String referenced = candidate.replace(
                            "\"existingModuleKey\":null", "\"existingModuleKey\":\"" + activeKey + "\"");
                    for (String input : List.of(ambiguous, referenced)) {
                        assertThatThrownBy(() -> plans.edit(
                                        1, task, UUID.randomUUID(), new TrainingPlanService.Revision(4, 3, 0), input))
                                .hasMessage("INVALID_PLAN");
                    }
                    assertThat(plans.currentDraft(1, task).orElseThrow().identityRequiresRebuild())
                            .isTrue();
                    return;
                }
                if (entry.equals("EDIT")) {
                    String omitted =
                            candidate.replaceFirst("\"existingModuleKey\":[^,]+", "\"existingModuleKey\":null");
                    for (UUID invalid : List.of(oldKey, UUID.randomUUID(), point)) {
                        String illegal = omitted.replace(
                                "\"existingModuleKey\":null", "\"existingModuleKey\":\"" + invalid + "\"");
                        assertThatThrownBy(() -> plans.edit(
                                        1, task, UUID.randomUUID(), new TrainingPlanService.Revision(4, 3, 0), illegal))
                                .hasMessage("INVALID_PLAN");
                    }
                    plans.edit(1, task, UUID.randomUUID(), new TrainingPlanService.Revision(4, 3, 0), candidate);
                }
            }
            TrainingPlanService.View draft = plans.currentDraft(1, task).orElseThrow();
            assertThat(draft.identityRequiresRebuild()).isFalse();
            assertThat(draft.identityReview()).isEmpty();
            if (!entry.equals("V1"))
                assertThat(draft.aggregate().modules().getFirst().moduleKey()).isEqualTo(activeKey);
            TrainingExecution confirmed = questions.confirmRevision(
                    1,
                    task,
                    UUID.randomUUID(),
                    new TrainingQuestionCheckpoint.RevisionConfirmation(
                            draft.stateVersion(), 2, 3, draft.aggregate().plan().draftRevision()));
            assertThat(confirmed.turnId()).isEqualTo(9003L);
            assertThat(plans.active(1, task)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(activeKey);
            assertThat(plans.active(1, task)
                            .orElseThrow()
                            .aggregate()
                            .points()
                            .getFirst()
                            .pointKey())
                    .isEqualTo(point);
            assertThat(jdbc.queryForList(
                            "SELECT row_to_json(m)::text FROM training_module m WHERE task_id=? AND plan_version<3 ORDER BY plan_version",
                            String.class,
                            task))
                    .isEqualTo(history);
            assertThat(jdbc.queryForObject(
                            "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=?", String.class, task))
                    .isEqualTo(mastery);
            assertThat(jdbc.queryForObject(
                            "SELECT row_to_json(t)::text FROM training_turn t WHERE id=9003", String.class))
                    .isEqualTo(turn);
            assertThat(context.getBean(TrainingTurnRepository.class).countFormalAssessments(1, task, point))
                    .isZero();
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void moduleNewIdentityAndHistoricalReferenceProtection() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=21", UUID.class);
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        UUID legacyCandidate = UUID.randomUUID();
        jdbc.update(
                "UPDATE training_module SET module_key=?,title='replacement module',description='different objective' WHERE id=102",
                legacyCandidate);
        UUID foreign = UUID.randomUUID();
        jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES (12,1,'DRAFT','other')");
        jdbc.update(
                "INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order) VALUES (121,12,1,?,'foreign','scope','HIGH','CONCEPT',0)",
                foreign);
        String candidate =
                """
                {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"replacement module",
                "description":"different objective","priority":"HIGH","targetDepth":"CONCEPT","points":[
                {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityRequiresRebuild())
                    .isTrue();
            var revision = new TrainingPlanService.Revision(0, 2, 0);
            for (UUID key : List.of(foreign, UUID.randomUUID())) {
                String unknown =
                        candidate.replace("\"existingModuleKey\":null", "\"existingModuleKey\":\"" + key + "\"");
                assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, unknown))
                        .hasMessage("INVALID_PLAN");
            }
            plans.edit(1, 11, UUID.randomUUID(), revision, candidate);
            var draft = plans.currentDraft(1, 11).orElseThrow();
            assertThat(draft.identityRequiresRebuild()).isFalse();
            UUID key = draft.aggregate().modules().getFirst().moduleKey();
            assertThat(key).isNotEqualTo(module);
            assertThat(draft.aggregate().points().getFirst().pointKey()).isEqualTo(point);
            assertThat(draft.identityReview())
                    .containsExactly(new TrainingPlanService.IdentityReview(
                            TrainingPlanService.IdentityKind.MODULE, key, List.of(module)));
            var decision =
                    new TrainingQuestionCheckpoint.IdentityDecision(key, null, TrainingPlanService.IdentityKind.MODULE);
            assertThat(questions
                            .confirmRevision(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingQuestionCheckpoint.RevisionConfirmation(1, 1, 2, 1, List.of(decision)))
                            .turnId())
                    .isEqualTo(41L);
            assertThat(plans.active(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(key);
            addRevisionDraft(3, true);
            jdbc.update(
                    "UPDATE training_module SET module_key=?,title='replacement module',description='different objective' WHERE id=103",
                    key);
            String removed = candidate.replace("replacement module", "module").replace("different objective", "scope");
            assertThatThrownBy(() ->
                            plans.edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(2, 3, 0), removed))
                    .hasMessage("INVALID_PLAN");
            assertThat(plans.read(1, 11, 1)
                            .orElseThrow()
                            .aggregate()
                            .modules()
                            .getFirst()
                            .moduleKey())
                    .isEqualTo(module);
        }
    }

    private void formalTraining(
            AnnotationConfigApplicationContext app, boolean enabled, com.sun.net.httpserver.HttpServer stub) {
        app.getEnvironment()
                .getPropertySources()
                .addFirst(new org.springframework.core.env.MapPropertySource(
                        "formal-training-test",
                        java.util.Map.of("assistant.training.dynamic-enabled", Boolean.toString(enabled))));
        app.register(
                TrainingExecutionPolicy.class,
                TrainingDynamicConfiguration.class,
                com.lnjecit.knowledge.assistant.training.service.TrainingReportingNode.class,
                TrainingModelGateway.class,
                com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder.class);
        if (!app.containsBeanDefinition("jdbcTemplate"))
            app.registerBean("jdbcTemplate", JdbcTemplate.class, () -> jdbc);
        if (stub != null) {
            ModelProperties settings = new ModelProperties();
            settings.setEnabled(true);
            settings.setApiKey("offline-formal-fixture");
            settings.setChatModel("stub");
            settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
            app.registerBean(org.springframework.ai.chat.model.ChatModel.class, () -> new ModelConfiguration()
                    .chatModel(settings));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOCAL", "REVOKED", "GENERAL", "REVIEW_REVOKED"})
    void formalLocalAssessmentUsesActualSourceGuard(String mode) throws Exception {
        boolean revoked = "REVOKED".equals(mode);
        boolean general = "GENERAL".equals(mode);
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            if ("REVIEW_REVOKED".equals(mode) && calls.get() == 2) {
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"verdict\":\"UPHELD\",\"reason\":\"verified\",\"replacement\":null}",
                                "stop"));
                return;
            }
            if (revoked) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            respondLocal(
                    exchange,
                    chatReply(
                            assessmentCandidate(
                                    "CORRECT",
                                    "GOOD",
                                    "[]",
                                    general
                                            ? "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"
                                            : "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"),
                            "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            TrainingAdmission.Command command = answerCommand(TrainingAdmission.Action.ANSWER, 51, 0);
            if (general) {
                context.getBean(TrainingInteraction.class)
                        .accept(
                                1,
                                UUID.randomUUID(),
                                new TrainingInteraction.Command(
                                        11, 0, TrainingInteraction.Action.AUTHORIZE_GENERAL, 31L, null, null, null));
                command = new TrainingAdmission.Command(
                        TrainingAdmission.Action.ANSWER, 11, 51L, 1, "answer", null, true, null, null);
            }
            TrainingExecution execution = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), command)
                    .execution();
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            awaitExecutionStatus(
                    executions,
                    execution.id(),
                    revoked ? TrainingExecutionStatus.FAILED : TrainingExecutionStatus.SUCCESS);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTurn turn = turns.findTurn(1, 51L).orElseThrow();
            assertThat(turn.status()).isEqualTo(revoked ? TrainingTurnStatus.ANSWERED : TrainingTurnStatus.ASSESSED);
            assertThat(turns.countFormalAssessments(1, 11, turn.pointKey())).isOne();
            assertThat(turn.answerSnapshot()).isNotNull();
            assertThat(calls.get()).isOne();
            if (revoked) {
                assertThat(turn.assessment()).isNull();
                assertThat(executions
                                .findExecution(1, execution.id())
                                .orElseThrow()
                                .errorCode())
                        .isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
            } else {
                assertThat(turn.assessment()).contains(general ? "GENERAL" : "LOCAL_EVIDENCE");
                assertThat(execution.actualSourceMode()).isEqualTo(general ? "GENERAL" : "LOCAL");
                if ("REVIEW_REVOKED".equals(mode)) {
                    TrainingTask task = context.getBean(TrainingTaskRepository.class)
                            .findTask(1, 11L)
                            .orElseThrow();
                    String revision = jdbc.queryForObject(
                            "SELECT assessment->>'effectiveRevisionId' FROM training_turn WHERE id=51", String.class);
                    TrainingExecution receipt = context.getBean(TrainingInteraction.class)
                            .accept(
                                    1,
                                    UUID.randomUUID(),
                                    new TrainingInteraction.Command(
                                            11,
                                            task.stateVersion(),
                                            TrainingInteraction.Action.CHALLENGE,
                                            null,
                                            51L,
                                            revision,
                                            "check"));
                    TrainingExecution review = context.getBean(
                                    com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.class)
                            .admit(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview
                                            .Request(receipt.id(), task.stateVersion()));
                    awaitExecutionStatus(executions, review.id(), TrainingExecutionStatus.FAILED);
                    assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(turn);
                    assertThat(context.getBean(TrainingTaskRepository.class)
                                    .findTask(1, 11L)
                                    .orElseThrow()
                                    .outcomeVersion())
                            .isEqualTo(task.outcomeVersion());
                    assertThat(calls.get()).isEqualTo(2);
                }
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"RECEIPT_ONLY", "INVALIDATE_RETRY", "REPLACE_RESUME"})
    void assessmentRecoveryIgnoresUnrelatedReceiptsButProtectsItsLeaf(String mode) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        String valid =
                assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}");
        AtomicReference<String> reply = new AtomicReference<>(valid);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String response = reply.get();
            if (response.contains("\"verdict\""))
                reply.set("{\"schemaVersion\":1,\"proposedLevel\":\"GOOD\",\"reason\":\"verified\"}");
            respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingInteraction interactions = context.getBean(TrainingInteraction.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingExecution first = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTurn historical = turns.findTurn(1, 51L).orElseThrow();
            String revision =
                    r1Json(historical.assessment()).path("effectiveRevisionId").asText();
            interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11,
                            tasks.findTask(1, 11L).orElseThrow().stateVersion(),
                            TrainingInteraction.Action.REANSWER,
                            31L,
                            51L,
                            null,
                            null));
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            long turnId = task.currentTurnId();
            reply.set("invalid");
            TrainingExecution answer = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, turnId, task.stateVersion()))
                    .execution();
            awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.FAILED);
            TrainingTurn original = turns.findTurn(1, turnId).orElseThrow();
            task = tasks.findTask(1, 11L).orElseThrow();
            TrainingExecution receipt = interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11,
                            task.stateVersion(),
                            TrainingInteraction.Action.CHALLENGE,
                            null,
                            51L,
                            revision,
                            "check"));
            if (!"RECEIPT_ONLY".equals(mode)) {
                boolean replace = "REPLACE_RESUME".equals(mode);
                reply.set(upheld(replace ? valid : "null"));
                TrainingExecution review = review(context, receipt, task);
                awaitExecutionStatus(executions, review.id(), TrainingExecutionStatus.SUCCESS);
                TrainingTask corrected = tasks.findTask(1, 11L).orElseThrow();
                assertThat(corrected.outcomeVersion()).isEqualTo(task.outcomeVersion() + 1);
                assertThat(turns.findTurn(1, turnId).orElseThrow()).isEqualTo(original);
                TrainingTurn sourceTurn = turns.findTurn(1, 51L).orElseThrow();
                assertThat(sourceTurn.lastInteractionSequence()).isGreaterThan(original.answerInteractionSequence());
                JsonNode old = r1Json(historical.assessment()).path("revisions").get(0);
                JsonNode invalidated =
                        r1Json(sourceTurn.assessment()).path("revisions").get(0);
                assertThat(invalidated).isEqualTo(((ObjectNode) old.deepCopy()).put("valid", false));
                assertThat(r1Json(original.answerSnapshot())
                                .path("auxiliaryEventSequences")
                                .get(0))
                        .isEqualTo(old.path("interactionSequence"));
                TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
                TrainingMastery before =
                        mastery.findMastery(1, 11L, original.pointKey()).orElseThrow();
                reply.set(valid);
                TrainingRetry.Request request = new TrainingRetry.Request(answer.id(), corrected.stateVersion());
                if (replace)
                    jdbc.update(
                            "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                            answer.id());
                TrainingExecution recovered = replace
                        ? retry.resumeAssessment(1, 11, UUID.randomUUID(), request)
                        : retry.retry(1, 11, UUID.randomUUID(), request);
                awaitExecutionStatus(executions, recovered.id(), TrainingExecutionStatus.SUCCESS);
                TrainingTurn assessed = turns.findTurn(1, turnId).orElseThrow();
                assertThat(assessed.answerSnapshot()).isEqualTo(original.answerSnapshot());
                assertThat(assessed.userAnswer()).isEqualTo(original.userAnswer());
                assertThat(assessed.answerExecutionId()).isEqualTo(answer.id());
                assertThat(assessed.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                JsonNode evaluation =
                        r1Json(assessed.assessment()).path("revisions").get(0);
                assertThat(evaluation.path("result").asText()).isEqualTo("CORRECT");
                assertThat(evaluation.path("qualification").asText()).isEqualTo("ANSWER_EXPOSED");
                assertThat(evaluation.path("valid").asBoolean()).isFalse();
                assertThat(evaluation.path("independentPositiveEvidence").asBoolean())
                        .isFalse();
                assertThat(turns.countFormalAssessments(1, 11, original.pointKey()))
                        .isEqualTo(2);
                assertThat(mastery.findMastery(1, 11L, original.pointKey())).contains(before);
                return;
            }
            TrainingRetry.Request originalRequest = new TrainingRetry.Request(answer.id(), task.stateVersion());
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), originalRequest))
                    .hasMessage("INELIGIBLE");
            UUID retryKey = UUID.randomUUID();
            TrainingExecution retried = retry.retry(1, 11, retryKey, originalRequest);
            awaitExecutionStatus(executions, retried.id(), TrainingExecutionStatus.FAILED);
            assertThat(retried.retryOfExecutionId()).isEqualTo(answer.id());
            assertThat(retry.retry(1, 11, retryKey, originalRequest).id()).isEqualTo(retried.id());
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), originalRequest))
                    .hasMessage("INELIGIBLE");
            task = tasks.findTask(1, 11L).orElseThrow();
            interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11,
                            task.stateVersion(),
                            TrainingInteraction.Action.AUTHORIZE_GENERAL,
                            31L,
                            null,
                            null,
                            null));
            long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                    retried.id());
            assertThatThrownBy(() -> retry.resumeAssessment(
                            1, 11, UUID.randomUUID(), new TrainingRetry.Request(answer.id(), version)))
                    .hasMessage("INELIGIBLE");
            TrainingRetry.Request nextRequest = new TrainingRetry.Request(retried.id(), version);
            UUID resumeKey = UUID.randomUUID();
            TrainingExecution resumed = retry.resumeAssessment(1, 11, resumeKey, nextRequest);
            awaitExecutionStatus(executions, resumed.id(), TrainingExecutionStatus.FAILED);
            assertThat(resumed.retryOfExecutionId()).isNull();
            assertThat(retry.resumeAssessment(1, 11, resumeKey, nextRequest).id())
                    .isEqualTo(resumed.id());
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), nextRequest))
                    .hasMessage("INELIGIBLE");
            interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11, version, TrainingInteraction.Action.REVOKE_GENERAL, 31L, null, null, null));
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            long beforePause = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            cancellation.pause(1, 11, beforePause);
            reply.set(valid);
            cancellation.resume(1, 11, beforePause + 1);
            TrainingExecution auto = executions.findLatest(1, 11).orElseThrow();
            assertThat(auto.retryOfExecutionId()).isEqualTo(resumed.id());
            awaitExecutionStatus(executions, auto.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTurn assessed = turns.findTurn(1, turnId).orElseThrow();
            assertThat(assessed.answerSnapshot()).isEqualTo(original.answerSnapshot());
            assertThat(assessed.userAnswer()).isEqualTo(original.userAnswer());
            assertThat(assessed.answerExecutionId()).isEqualTo(answer.id());
            assertThat(turns.countFormalAssessments(1, 11, assessed.pointKey())).isEqualTo(2);
            assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(historical);
            long finalVersion = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            assertThatThrownBy(() -> retry.retry(
                            1, 11, UUID.randomUUID(), new TrainingRetry.Request(resumed.id(), finalVersion)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> retry.resumeAssessment(
                            1, 11, UUID.randomUUID(), new TrainingRetry.Request(auto.id(), finalVersion)))
                    .hasMessage("INELIGIBLE");
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assessmentRecoveryRejectsInvalidOrAmbiguousSuccessors(boolean ambiguous) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", TrainingInternalAssembly.budget());
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 41, 0))
                    .execution();
            TrainingExecution run = context.getBean(TrainingPendingQueue.class)
                    .claim(accepted.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            context.getBean(TrainingCheckpoint.class).fail(run, "NODE_FAILED");
            addExecution(888, 11, "FAILED");
            jdbc.update(
                    "UPDATE training_execution SET turn_id=41, retry_of_execution_id=?, action='ANSWER',current_step=?,actual_source_mode='GENERAL' WHERE id=888",
                    accepted.id(),
                    ambiguous ? "ANSWER" : "FREE_TEXT");
            if (ambiguous) {
                addExecution(889, 11, "FAILED");
                jdbc.update(
                        "UPDATE training_execution SET turn_id=41, action='RESUME_ASSESSMENT',current_step='ASSESSING_FORMAL_ANSWER',actual_source_mode='GENERAL',result=jsonb_build_object('schemaVersion',1,'assessmentResume',jsonb_build_object('schemaVersion',1,'sourceExecutionId',CAST(? AS bigint))) WHERE id=889",
                        accepted.id());
            }
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            for (long id : ambiguous ? List.of(accepted.id(), 888L, 889L) : List.of(accepted.id(), 888L)) {
                assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(id, 1)))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() ->
                                retry.resumeAssessment(1, 11, UUID.randomUUID(), new TrainingRetry.Request(id, 1)))
                        .hasMessage("INELIGIBLE");
            }
            assertThat(context.getBean(TrainingExecutionRepository.class).findActive(1, 11))
                    .isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "RETRY",
                "RESUME",
                "RESUME_BUDGET",
                "UNAUTHORIZED",
                "REVOKED",
                "QUESTION_REVOKED",
                "PLAN_REVOKED",
                "INTENT_REVOKED",
                "SCOPE",
                "INVALID_QUESTION",
                "TASK_BUDGET",
                "DURING"
            })
    void explicitGeneralAssessmentRecoveryPreservesOriginalLocalFacts(String mode) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("intent history fact"));
        r1Document(9021, List.of("planning fact"));
        r1PlanSource(r1Audit(9021, List.of("planning fact")));
        addTurn(52, 1);
        jdbc.update(
                "UPDATE training_turn SET status='CLOSED',question='{\"schemaVersion\":1,\"question\":\"prior question\"}'::jsonb,evidence=CAST(? AS jsonb) WHERE id=52",
                r1Audit(9011, List.of("intent history fact")));
        jdbc.update("UPDATE training_task SET last_interaction_sequence=1 WHERE id=11");
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean recover = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<tools.jackson.databind.JsonNode> wire =
                new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            tools.jackson.databind.JsonNode request = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            String answer;
            if (request.path("max_tokens").asInt() == 512) {
                answer =
                        "{\"schemaVersion\":1,\"intent\":\"ANSWER\",\"secondaryIntents\":[],\"reason\":\"answer\",\"clarificationQuestion\":null,\"target\":{\"type\":\"TURN\",\"selector\":\"CURRENT\"}}";
            } else if (!recover.get()) {
                answer = "invalid";
            } else {
                wire.set(r1Json(request.path("messages").get(1).path("content").asText()));
                if ("DURING".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
                answer = assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}");
            }
            respondLocal(exchange, chatReply(answer, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingInteraction interactions = context.getBean(TrainingInteraction.class);
            TrainingExecution original = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, original.id(), TrainingExecutionStatus.FAILED);
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            TrainingExecution failed =
                    executions.findExecution(1, original.id()).orElseThrow();
            assertThat(answer.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
            assertThat(r1ChunkIds(
                            r1Json(failed.result()).path("intentRecognition").path("sourceDependencies")))
                    .contains(9013L);
            assertThat(calls.get()).isEqualTo(3);
            long state = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingExecution leaf = failed;
            if ("RESUME_BUDGET".equals(mode)) {
                TrainingExecution used =
                        retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(original.id(), state));
                awaitExecutionStatus(executions, used.id(), TrainingExecutionStatus.FAILED);
                leaf = executions.findExecution(1, used.id()).orElseThrow();
                assertThat(calls.get()).isEqualTo(4);
            }
            int priorCalls = calls.get();
            Optional<TrainingMastery> priorMastery =
                    context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey());
            if (!"UNAUTHORIZED".equals(mode)) {
                interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11, state, TrainingInteraction.Action.AUTHORIZE_GENERAL, 31L, null, null, null));
                state = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            }
            if ("REVOKED".equals(mode)) {
                interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11, state, TrainingInteraction.Action.REVOKE_GENERAL, 31L, null, null, null));
                state = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            }
            switch (mode) {
                case "QUESTION_REVOKED" -> jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                case "PLAN_REVOKED" -> jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9021");
                case "INTENT_REVOKED" -> jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
                case "INVALID_QUESTION" -> jdbc.update(
                        "UPDATE training_turn SET question=question-'expectedKeyPoints' WHERE id=51");
                case "SCOPE" -> jdbc.update(
                        "UPDATE training_knowledge_point SET objective='different objective' WHERE id=31");
                case "TASK_BUDGET" -> jdbc.update(
                        "UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
                default -> {}
            }
            TrainingRetry.Request request = new TrainingRetry.Request(leaf.id(), state);
            boolean allowed = java.util.Set.of("RETRY", "RESUME", "RESUME_BUDGET", "DURING")
                    .contains(mode);
            if (!allowed) {
                assertThatThrownBy(() -> retry.retryAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                        .isInstanceOf(TrainingAdmission.Rejected.class);
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        original.id());
                assertThatThrownBy(() -> retry.resumeAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                        .isInstanceOf(TrainingAdmission.Rejected.class);
                assertThat(calls.get()).isEqualTo(3);
                TrainingTurn unchanged = turns.findTurn(1, 51L).orElseThrow();
                assertThat(unchanged.answerSnapshot()).isEqualTo(answer.answerSnapshot());
                assertThat(unchanged.userAnswer()).isEqualTo(answer.userAnswer());
                assertThat(unchanged.assessment()).isNull();
                assertThat(turns.countFormalAssessments(1, 11, unchanged.pointKey()))
                        .isOne();
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isOne();
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey()))
                        .isEqualTo(priorMastery);
                assertThat(executions.findActive(1, 11)).isEmpty();
                return;
            }
            if (!"RESUME_BUDGET".equals(mode))
                assertThatThrownBy(() -> retry.resumeAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
            boolean newChain = "RESUME".equals(mode) || "RESUME_BUDGET".equals(mode);
            if ("RESUME".equals(mode)) {
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        original.id());
            }
            if (newChain)
                assertThatThrownBy(() -> retry.retryAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
            recover.set(true);
            UUID key = UUID.randomUUID();
            TrainingExecution recovered = newChain
                    ? retry.resumeAssessmentGeneral(1, 11, key, request)
                    : retry.retryAssessmentGeneral(1, 11, key, request);
            assertThat(recovered.actualSourceMode()).isEqualTo("GENERAL");
            assertThat(r1Json(recovered.result()).path("requiresLocalAccess").asBoolean())
                    .isTrue();
            assertThat(recovered.retryOfExecutionId()).isEqualTo(newChain ? null : leaf.id());
            assertThat(r1Json(recovered.budget()).path("known").path("CHAT").asLong())
                    .isEqualTo(newChain ? 0 : priorCalls);
            if (!newChain) assertThat(recovered.deadlineAt()).isEqualTo(leaf.deadlineAt());
            awaitExecutionStatus(
                    executions,
                    recovered.id(),
                    "DURING".equals(mode) ? TrainingExecutionStatus.FAILED : TrainingExecutionStatus.SUCCESS);
            assertThat(wire.get().path("sourceMode").asText()).isEqualTo("GENERAL");
            assertThat(wire.get().path("question").path("question").asText()).isEqualTo("Explain snapshot isolation");
            assertThat(wire.get().path("answer").asText()).isEqualTo(answer.userAnswer());
            assertThat(wire.get().path("evidence").isEmpty()).isTrue();
            assertThat(wire.get().toString()).doesNotContain("intent history fact", "planning fact");
            assertThat(calls.get()).isEqualTo(priorCalls + 1);
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(priorCalls + 1);
            assertThat(budgetValue("training_execution", recovered.id(), "known", "CHAT"))
                    .isEqualTo(newChain ? 1 : priorCalls + 1);
            assertThat(budgetValue("training_task", 11, "known", "RETRIEVAL")).isZero();
            TrainingTurn actual = turns.findTurn(1, 51L).orElseThrow();
            assertThat(actual.answerSnapshot()).isEqualTo(answer.answerSnapshot());
            assertThat(actual.userAnswer()).isEqualTo(answer.userAnswer());
            assertThat(actual.answerExecutionId()).isEqualTo(answer.answerExecutionId());
            assertThat(actual.actualSourceMode()).isEqualTo("LOCAL");
            assertThat(turns.countFormalAssessments(1, 11, actual.pointKey())).isOne();
            if ("DURING".equals(mode)) {
                assertThat(actual).isEqualTo(answer);
                assertThat(executions
                                .findExecution(1, recovered.id())
                                .orElseThrow()
                                .errorCode())
                        .isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isOne();
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey()))
                        .isEqualTo(priorMastery);
                // 来源恢复后撤销授权，已选择 GENERAL 的链也不能再次受理。
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9011");
                long currentVersion = tasks.findTask(1, 11L).orElseThrow().stateVersion();
                interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11, currentVersion, TrainingInteraction.Action.REVOKE_GENERAL, 31L, null, null, null));
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        recovered.id());
                assertThatThrownBy(() -> retry.resumeAssessment(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingRetry.Request(recovered.id(), currentVersion + 1)))
                        .hasMessage("INELIGIBLE");
                assertThat(calls.get()).isEqualTo(priorCalls + 1);
            } else {
                assertThat(actual.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                tools.jackson.databind.JsonNode revision =
                        r1Json(actual.assessment()).path("revisions").get(0);
                assertThat(revision.path("actualSourceMode").asText()).isEqualTo("GENERAL");
                assertThat(r1ChunkIds(revision.path("sourceDependencies"))).contains(9003L, 9013L, 9023L);
                assertThat(revision.path("evidenceAudit").path("actualEvidence").isEmpty())
                        .isTrue();
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(2);
                TrainingMastery updated = context.getBean(TrainingMasteryRepository.class)
                        .findMastery(1, 11L, actual.pointKey())
                        .orElseThrow();
                assertThat(updated.assessmentCount())
                        .isEqualTo(priorMastery
                                        .map(TrainingMastery::assessmentCount)
                                        .orElse(0L)
                                + 1);
                assertThat(updated.latestAssessmentTurnId()).isEqualTo(51L);
                assertThat(updated.latestAssessmentRevisionId().toString())
                        .isEqualTo(revision.path("revisionId").asText());
            }
            assertThat(
                            newChain
                                    ? retry.resumeAssessmentGeneral(1, 11, key, request)
                                            .id()
                                    : retry.retryAssessmentGeneral(1, 11, key, request)
                                            .id())
                    .isEqualTo(recovered.id());
            assertThatThrownBy(() -> retry.retryAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "RETRY",
                "RESUME_DEADLINE",
                "RESUME_BUDGET",
                "SOURCE_UNAVAILABLE",
                "INTENT_UNAVAILABLE",
                "INVALID_QUESTION",
                "INSUFFICIENT",
                "CANCEL",
                "DURING"
            })
    void explicitLocalRecoveryAfterGeneralRevocation(String mode) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("intent history fact"));
        r1Document(9021, List.of("planning fact"));
        if ("INSUFFICIENT".equals(mode)) r1Document(9031, List.of("supplement fact"));
        r1PlanSource(r1Audit(9021, List.of("planning fact")));
        addTurn(52, 1);
        jdbc.update(
                "UPDATE training_turn SET status='CLOSED',question='{\"schemaVersion\":1,\"question\":\"prior question\"}'::jsonb,evidence=CAST(? AS jsonb) WHERE id=52",
                r1Audit(9011, List.of("intent history fact")));
        jdbc.update("UPDATE training_task SET last_interaction_sequence=1 WHERE id=11");
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean recover = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean hold =
                new java.util.concurrent.atomic.AtomicBoolean("CANCEL".equals(mode));
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<tools.jackson.databind.JsonNode> wire =
                new java.util.concurrent.atomic.AtomicReference<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            tools.jackson.databind.JsonNode request = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            if (request.path("max_tokens").asInt() == 512) {
                respondLocal(
                        exchange,
                        chatReply(
                                "{\"schemaVersion\":1,\"intent\":\"ANSWER\",\"secondaryIntents\":[],\"reason\":\"answer\",\"clarificationQuestion\":null,\"target\":{\"type\":\"TURN\",\"selector\":\"CURRENT\"}}",
                                "stop"));
                return;
            }
            tools.jackson.databind.JsonNode input =
                    r1Json(request.path("messages").get(1).path("content").asText());
            wire.set(input);
            if (!recover.get()) {
                // 非正常完成不触发结构修复，保留原链预算用于后续合法模式切换。
                respondLocal(exchange, chatReply("incomplete", "length"));
                return;
            }
            if (hold.getAndSet(false)) {
                started.countDown();
                try {
                    release.await(15, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            if ("DURING".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            String grounding = "INSUFFICIENT".equals(mode)
                    ? "{\"basis\":\"INSUFFICIENT_EVIDENCE\",\"evidenceIds\":[]}"
                    : "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}";
            respondLocal(
                    exchange,
                    chatReply(
                            assessmentCandidate(
                                    "INSUFFICIENT".equals(mode) ? "UNKNOWN" : "CORRECT", "GOOD", "[]", grounding),
                            "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(
                stub,
                "INSUFFICIENT".equals(mode) ? List.of(r1Chunk(9031, 0, "supplement fact")) : List.of(),
                true,
                row -> {},
                true)) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingInteraction interactions = context.getBean(TrainingInteraction.class);
            TrainingAssessmentDisposition disposition = context.getBean(TrainingAssessmentDisposition.class);
            TrainingExecution original = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, original.id(), TrainingExecutionStatus.FAILED);
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            Optional<TrainingMastery> priorMastery =
                    context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey());
            assertThat(calls.get()).isEqualTo(2);
            assertThat(answer.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
            assertThat(wire.get().path("sourceMode").asText()).isEqualTo("LOCAL");
            long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11, version, TrainingInteraction.Action.AUTHORIZE_GENERAL, 31L, null, null, null));
            long authorizedVersion = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingExecution general = retry.retryAssessmentGeneral(
                    1, 11, UUID.randomUUID(), new TrainingRetry.Request(original.id(), authorizedVersion));
            awaitExecutionStatus(executions, general.id(), TrainingExecutionStatus.FAILED);
            assertThat(wire.get().path("sourceMode").asText()).isEqualTo("GENERAL");
            assertThat(wire.get().path("evidence").isEmpty()).isTrue();
            if ("RESUME_BUDGET".equals(mode)) {
                TrainingExecution continued = retry.retry(
                        1, 11, UUID.randomUUID(), new TrainingRetry.Request(general.id(), authorizedVersion));
                awaitExecutionStatus(executions, continued.id(), TrainingExecutionStatus.FAILED);
                assertThat(continued.actualSourceMode()).isEqualTo("GENERAL");
                general = continued;
            }
            if ("RESUME_DEADLINE".equals(mode)) {
                // 已授权的 GENERAL 同模式跨链恢复仍然合法。
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        general.id());
                TrainingExecution continued = retry.resumeAssessment(
                        1, 11, UUID.randomUUID(), new TrainingRetry.Request(general.id(), authorizedVersion));
                awaitExecutionStatus(executions, continued.id(), TrainingExecutionStatus.FAILED);
                assertThat(continued.actualSourceMode()).isEqualTo("GENERAL");
                assertThat(continued.retryOfExecutionId()).isNull();
                general = continued;
            }
            long leafId = general.id();
            int priorCalls = calls.get();
            assertThat(executions.findAssessmentLeaf(tasks.findTask(1, 11L).orElseThrow(), 51, original.id()))
                    .get()
                    .extracting(TrainingExecution::id)
                    .isEqualTo(leafId);
            interactions.accept(
                    1,
                    UUID.randomUUID(),
                    new TrainingInteraction.Command(
                            11, authorizedVersion, TrainingInteraction.Action.REVOKE_GENERAL, 31L, null, null, null));
            long revokedVersion = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingRetry.Request request = new TrainingRetry.Request(leafId, revokedVersion);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> retry.retryAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            boolean newChain = java.util.Set.of("RESUME_DEADLINE", "RESUME_BUDGET", "INSUFFICIENT", "CANCEL")
                    .contains(mode);
            if (newChain && !"RESUME_BUDGET".equals(mode))
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        leafId);
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> retry.resumeAssessmentGeneral(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            TrainingAssessmentDisposition.Request abandon =
                    new TrainingAssessmentDisposition.Request(leafId, 51, revokedVersion, true);
            if ("RETRY".equals(mode)) {
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                assertThatThrownBy(() -> retry.retryAssessmentLocal(1, 11, UUID.randomUUID(), request))
                        .isInstanceOf(TrainingAdmission.Rejected.class);
                jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9001");
            }
            // 授权撤销自身不能当成 LOCAL 失权或放弃理由。
            assertThatThrownBy(() -> disposition.abandonAssessment(1, 11, UUID.randomUUID(), abandon))
                    .hasMessage("INELIGIBLE");
            if (java.util.Set.of("SOURCE_UNAVAILABLE", "INTENT_UNAVAILABLE", "INVALID_QUESTION")
                    .contains(mode)) {
                if ("SOURCE_UNAVAILABLE".equals(mode))
                    jdbc.update("UPDATE knowledge_base SET deleted_at=now() WHERE id=3");
                if ("INTENT_UNAVAILABLE".equals(mode))
                    jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
                if ("INVALID_QUESTION".equals(mode))
                    jdbc.update("UPDATE training_turn SET question=question-'expectedKeyPoints' WHERE id=51");
                assertThatThrownBy(() -> retry.retryAssessmentLocal(1, 11, UUID.randomUUID(), request))
                        .isInstanceOf(TrainingAdmission.Rejected.class);
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        leafId);
                assertThatThrownBy(() -> retry.resumeAssessmentLocal(1, 11, UUID.randomUUID(), request))
                        .isInstanceOf(TrainingAdmission.Rejected.class);
                assertThat(calls.get()).isEqualTo(priorCalls);
                if (!"INVALID_QUESTION".equals(mode)) {
                    TrainingExecution abandoned = disposition.abandonAssessment(1, 11, UUID.randomUUID(), abandon);
                    assertThat(r1Json(abandoned.result())
                                    .path("assessmentDisposition")
                                    .path("reasonCode")
                                    .asText())
                            .isEqualTo("LOCAL_SOURCE_UNAVAILABLE");
                    jdbc.update("UPDATE knowledge_base SET deleted_at=NULL WHERE id=3");
                    jdbc.update("UPDATE document SET deleted_at=NULL WHERE id=9011");
                    assertThatThrownBy(() -> retry.resumeAssessmentLocal(
                                    1, 11, UUID.randomUUID(), new TrainingRetry.Request(leafId, revokedVersion + 1)))
                            .hasMessage("INELIGIBLE");
                    assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(answer);
                }
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, answer.pointKey()))
                        .isEqualTo(priorMastery);
                return;
            }
            if (newChain)
                assertThatThrownBy(() -> retry.retryAssessmentLocal(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
            else
                assertThatThrownBy(() -> retry.resumeAssessmentLocal(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
            recover.set(true);
            UUID key = UUID.randomUUID();
            TrainingExecution local = newChain
                    ? retry.resumeAssessmentLocal(1, 11, key, request)
                    : retry.retryAssessmentLocal(1, 11, key, request);
            assertThat(local.actualSourceMode()).isEqualTo("LOCAL");
            assertThat(r1Json(local.result()).path("requiresLocalAccess").asBoolean())
                    .isTrue();
            assertThat(local.retryOfExecutionId()).isEqualTo(newChain ? null : leafId);
            assertThat(r1Json(local.budget()).path("known").path("CHAT").asLong())
                    .isEqualTo(newChain ? 0 : priorCalls);
            if (!newChain) assertThat(local.deadlineAt()).isEqualTo(general.deadlineAt());
            assertThat(
                            newChain
                                    ? retry.resumeAssessmentLocal(1, 11, key, request)
                                            .id()
                                    : retry.retryAssessmentLocal(1, 11, key, request)
                                            .id())
                    .isEqualTo(local.id());
            assertThatThrownBy(() -> retry.resumeAssessmentLocal(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> retry.retryAssessmentLocal(
                            1, 11, UUID.randomUUID(), new TrainingRetry.Request(original.id(), revokedVersion)))
                    .hasMessage("INELIGIBLE");
            if ("CANCEL".equals(mode)) {
                assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                assertThat(executions.findAssessmentLeaf(tasks.findTask(1, 11L).orElseThrow(), 51, original.id()))
                        .get()
                        .extracting(TrainingExecution::id)
                        .isEqualTo(local.id());
                assertThatThrownBy(() -> disposition.abandonAssessment(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingAssessmentDisposition.Request(local.id(), 51, revokedVersion, true)))
                        .hasMessage("INELIGIBLE");
                context.getBean(TrainingCancellation.class).cancel(1, 11, local.id());
                release.countDown();
                awaitExecutionStatus(executions, local.id(), TrainingExecutionStatus.CANCELLED);
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(answer);
                TrainingExecution retried =
                        retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(local.id(), revokedVersion));
                assertThat(retried.actualSourceMode()).isEqualTo("LOCAL");
                assertThat(retried.retryOfExecutionId()).isEqualTo(local.id());
                awaitExecutionStatus(executions, retried.id(), TrainingExecutionStatus.SUCCESS);
            } else {
                awaitExecutionStatus(
                        executions,
                        local.id(),
                        java.util.Set.of("DURING", "INSUFFICIENT").contains(mode)
                                ? TrainingExecutionStatus.FAILED
                                : TrainingExecutionStatus.SUCCESS);
            }
            assertThat(wire.get().path("sourceMode").asText()).isEqualTo("LOCAL");
            assertThat(wire.get().path("question").path("question").asText()).isEqualTo("Explain snapshot isolation");
            assertThat(wire.get().path("answer").asText()).isEqualTo(answer.userAnswer());
            assertThat(wire.get().path("evidence").get(0).path("content").asText())
                    .isEqualTo("fact");
            assertThat(wire.get().toString()).doesNotContain("intent history fact", "planning fact");
            TrainingTurn actual = turns.findTurn(1, 51L).orElseThrow();
            assertThat(actual.answerSnapshot()).isEqualTo(answer.answerSnapshot());
            assertThat(actual.userAnswer()).isEqualTo(answer.userAnswer());
            assertThat(actual.answerExecutionId()).isEqualTo(original.id());
            assertThat(turns.countFormalAssessments(1, 11, answer.pointKey())).isOne();
            assertThat(executions.findExecution(1, leafId).orElseThrow().actualSourceMode())
                    .isEqualTo("GENERAL");
            if (java.util.Set.of("DURING", "INSUFFICIENT").contains(mode)) {
                assertThat(actual).isEqualTo(answer);
                assertThat(context.getBean(TrainingMasteryRepository.class).findMastery(1, 11L, actual.pointKey()))
                        .isEqualTo(priorMastery);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isOne();
                TrainingExecution failedLocal =
                        executions.findExecution(1, local.id()).orElseThrow();
                assertThat(failedLocal.errorCode())
                        .isEqualTo("DURING".equals(mode) ? "LOCAL_SOURCE_UNAVAILABLE" : "LOCAL_INSUFFICIENT_EVIDENCE");
            } else {
                assertThat(actual.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
                tools.jackson.databind.JsonNode revision =
                        r1Json(actual.assessment()).path("revisions").get(0);
                assertThat(r1Json(actual.assessment()).path("revisions").size()).isOne();
                assertThat(revision.path("actualSourceMode").asText()).isEqualTo("LOCAL");
                assertThat(r1ChunkIds(revision.path("sourceDependencies"))).contains(9003L, 9013L, 9023L);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(2);
                assertThat(context.getBean(TrainingMasteryRepository.class)
                                .findMastery(1, 11L, actual.pointKey())
                                .orElseThrow()
                                .assessmentCount())
                        .isEqualTo(priorMastery
                                        .map(TrainingMastery::assessmentCount)
                                        .orElse(0L)
                                + 1);
                long finalVersion = tasks.findTask(1, 11L).orElseThrow().stateVersion();
                assertThatThrownBy(() -> retry.resumeAssessmentLocal(
                                1, 11, UUID.randomUUID(), new TrainingRetry.Request(local.id(), finalVersion)))
                        .hasMessage("INELIGIBLE");
            }
            if (!java.util.Set.of("CANCEL", "INSUFFICIENT").contains(mode)) {
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(priorCalls + 1);
                assertThat(budgetValue("training_task", 11, "known", "TOKENS")).isEqualTo(40L * (priorCalls + 1));
            }
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "INVALIDATE",
                "REPLACE",
                "COMPLETED",
                "REJECTED",
                "INCONCLUSIVE",
                "ROLLBACK",
                "BUDGET",
                "REVIEW_STRING",
                "REBUILD_DECIMAL",
                "RECOVER_GENERATION",
                "STALE_TARGET"
            })
    void historicalReviewCommitsOnlyCompleteOutcomes(String mode) throws Exception {
        seedFormalTraining();
        boolean recover = "RECOVER_GENERATION".equals(mode);
        boolean replace = "REPLACE".equals(mode) || recover || "REBUILD_DECIMAL".equals(mode);
        boolean invalidVersion = mode.startsWith("REVIEW_") || mode.startsWith("REBUILD_");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        boolean rollback = "ROLLBACK".equals(mode);
        boolean budget = "BUDGET".equals(mode);
        boolean unchanged = java.util.Set.of("REJECTED", "INCONCLUSIVE").contains(mode);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            int call = calls.incrementAndGet();
            if (recover && call == 3) {
                entered.countDown();
                try {
                    release.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            }
            String reply =
                    switch (call) {
                        case 1 -> assessmentCandidate(
                                        "UNKNOWN", "WEAK", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                .replace(
                                        "\"weaknessSuggestions\":[]",
                                        "\"weaknessSuggestions\":[{\"type\":\"KNOWLEDGE_GAP\",\"description\":\"snapshot\",\"action\":\"OPEN\",\"existingWeaknessKey\":null}]");
                        case 2 -> """
                        {"schemaVersion":1,"verdict":"%s","reason":"verified","replacement":%s}
                        """
                                .formatted(
                                        unchanged ? mode : "UPHELD",
                                        replace
                                                ? assessmentCandidate(
                                                        "CORRECT",
                                                        "GOOD",
                                                        "[]",
                                                        "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                                : "null");
                        case 3 -> "STALE_TARGET".equals(mode)
                                ? assessmentCandidate(
                                        "CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                : """
                        {"schemaVersion":1,"proposedLevel":"GOOD","reason":"independent answer"}
                        """;
                        case 4 -> upheld(assessmentCandidate(
                                "CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"));
                        case 5 -> "{\"schemaVersion\":1,\"proposedLevel\":\"GOOD\",\"reason\":\"new generation\"}";
                        default -> throw new AssertionError("unexpected historical call");
                    };
            if ("REVIEW_STRING".equals(mode) && call == 2)
                reply = reply.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\"");
            if ("REBUILD_DECIMAL".equals(mode) && call == 3)
                reply = reply.replace("\"schemaVersion\":1", "\"schemaVersion\":1.5");
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecution answer = context.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            if ("COMPLETED".equals(mode))
                jdbc.update(
                        """
                    UPDATE training_task SET status='COMPLETED',completed_at=clock_timestamp(),completion_reason='EARLY_FINISH'
                    WHERE id=11
                    """);
            if (budget)
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            if (rollback)
                jdbc.update("ALTER TABLE training_mastery ADD CONSTRAINT reject_rebuild CHECK (assessment_count>0)");
            if ("STALE_TARGET".equals(mode))
                assessmentQuestion(
                        52,
                        "New question",
                        "[" + assessmentTarget(turns.findTurn(1, 51L).orElseThrow(), "V1") + "]",
                        false);
            jdbc.update(
                    """
                    UPDATE training_task SET context_summary=jsonb_build_object(
                      'schemaVersion',1,'summaryVersion',2,'summaryThroughInteractionSequence',last_interaction_sequence,
                      'summary','previous','recentTrainingFocus','snapshot','knowledgeObservations','[]'::jsonb,
                      'dependenciesComplete',true,'sourceDependencies','[]'::jsonb,
                      'assessmentDependencies',jsonb_build_array(jsonb_build_object('turnId','51','revisionId',
                        (SELECT assessment->>'effectiveRevisionId' FROM training_turn WHERE id=51))))
                    WHERE id=11
                    """);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingTurn original = turns.findTurn(1, 51L).orElseThrow();
            TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
            TrainingMastery prior =
                    mastery.findMastery(1, 11L, original.pointKey()).orElseThrow();
            if ("COMPLETED".equals(mode)) {
                jdbc.update(
                        """
                        INSERT INTO training_report (task_id,schema_version,plan_version,source_outcome_version,
                         completion_reason,report_quality,statistics,content,generated_at)
                        VALUES (11,1,1,?,'EARLY_FINISH','FULL','{"schemaVersion":1}','{"schemaVersion":1}',clock_timestamp())
                        """,
                        before.outcomeVersion());
            }
            tools.jackson.databind.json.JsonMapper json =
                    tools.jackson.databind.json.JsonMapper.builder().build();
            String revision = json.readTree(original.assessment())
                    .path("effectiveRevisionId")
                    .asText();
            TrainingExecution receipt = context.getBean(TrainingInteraction.class)
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingInteraction.Command(
                                    11,
                                    before.stateVersion(),
                                    TrainingInteraction.Action.CHALLENGE,
                                    null,
                                    51L,
                                    revision,
                                    "check"));
            assertThat(calls.get()).isOne();
            TrainingExecution competing = context.getBean(TrainingInteraction.class)
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingInteraction.Command(
                                    11,
                                    before.stateVersion(),
                                    TrainingInteraction.Action.CHALLENGE,
                                    null,
                                    51L,
                                    revision,
                                    "competing review"));
            com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview service =
                    context.getBean(com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.class);
            com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.Request request =
                    new com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.Request(
                            receipt.id(), before.stateVersion());
            UUID key = UUID.randomUUID();
            TrainingExecution review = service.admit(1, 11, key, request);
            if (recover) {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                TrainingExecution old = executions.findExecution(1, review.id()).orElseThrow();
                jdbc.update("UPDATE training_execution SET run_deadline_at=clock_timestamp() WHERE id=?", review.id());
                TrainingWorker worker = context.getBean(TrainingWorker.class);
                TrainingExecution next = context.getBean(TrainingRecovery.class)
                        .recover(review.id(), worker::supports)
                        .orElseThrow();
                assertThat(next.runVersion()).isEqualTo(old.runVersion() + 1);
                assertThat(next.deadlineAt()).isEqualTo(old.deadlineAt());
                ThreadPoolExecutor pool =
                        (ThreadPoolExecutor) org.springframework.test.util.ReflectionTestUtils.getField(
                                context.getBean(TrainingDispatch.class), "pool");
                release.countDown();
                awaitTrainingPoolIdle(pool);
                assertThat(turns.findTurn(1, 51L)).contains(original);
                assertThat(mastery.findMastery(1, 11L, original.pointKey())).contains(prior);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(before.outcomeVersion());
                assertThat(executions
                                .findExecution(1, review.id())
                                .orElseThrow()
                                .result())
                        .doesNotContain("challengeReview");
                worker.execute(next);
                assertThat(budgetValue("training_execution", review.id(), "known", "CHAT"))
                        .isEqualTo(3);
                assertThat(budgetValue("training_execution", review.id(), "unknown", "CHAT"))
                        .isOne();
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(4);
                assertThat(budgetValue("training_task", 11, "unknown", "CHAT")).isOne();
                assertThat(budgetValue("training_task", 11, "pending", "CHAT")).isZero();
                assertThat(mastery.findMastery(1, 11L, original.pointKey())
                                .orElseThrow()
                                .assessmentSummary())
                        .isEqualTo("new generation");
            }
            awaitExecutionStatus(
                    executions,
                    review.id(),
                    rollback || budget || invalidVersion
                            ? TrainingExecutionStatus.FAILED
                            : TrainingExecutionStatus.SUCCESS);
            assertThat(service.admit(1, 11, key, request).id()).isEqualTo(review.id());
            TrainingTask after = tasks.findTask(1, 11L).orElseThrow();
            TrainingTurn current = turns.findTurn(1, 51L).orElseThrow();
            assertThat(after.status()).isEqualTo(before.status());
            assertThat(after.completedAt()).isEqualTo(before.completedAt());
            assertThat(after.completionReason()).isEqualTo(before.completionReason());
            assertThat(after.currentTurnId()).isEqualTo(before.currentTurnId());
            assertThat(current.answerSnapshot()).isEqualTo(original.answerSnapshot());
            assertThat(current.question()).isEqualTo(original.question());
            assertThat(current.userAnswer()).isEqualTo(original.userAnswer());
            assertThat(turns.countFormalAssessments(1, 11, current.pointKey())).isOne();
            assertThat(calls.get()).isEqualTo(recover ? 5 : budget ? 1 : replace ? 3 : 2);
            if (invalidVersion) {
                assertThat(mastery.findMastery(1, 11L, original.pointKey())).contains(prior);
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(calls.get());
                assertThat(budgetValue("training_execution", review.id(), "known", "CHAT"))
                        .isEqualTo(calls.get() - 1);
                assertThat(executions
                                .findExecution(1, review.id())
                                .orElseThrow()
                                .result())
                        .doesNotContain("challengeReview");
            }
            if (rollback || unchanged || budget || invalidVersion) {
                assertThat(after.outcomeVersion()).isEqualTo(before.outcomeVersion());
                assertThat(after.contextSummary()).isEqualTo(before.contextSummary());
                assertThat(current).isEqualTo(original);
                return;
            }
            assertThat(after.outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            assertThat(after.contextSummary()).isNull();
            if ("COMPLETED".equals(mode)) {
                TrainingReport report = context.getBean(TrainingReportRepository.class)
                        .findReport(1, 11L)
                        .orElseThrow();
                assertThat(report.sourceOutcomeVersion())
                        .isEqualTo(before.outcomeVersion())
                        .isLessThan(after.outcomeVersion());
                assertThatThrownBy(() -> context.getBean(TrainingAdmission.class)
                                .accept(
                                        1,
                                        UUID.randomUUID(),
                                        answerCommand(TrainingAdmission.Action.ANSWER, 51, after.stateVersion())))
                        .hasMessage("INELIGIBLE");
            }
            assertThatThrownBy(() -> service.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.Request(
                                    competing.id(), after.stateVersion())))
                    .hasMessage("INELIGIBLE");
            tools.jackson.databind.JsonNode doc = json.readTree(current.assessment());
            assertThat(doc.path("revisions").size()).isEqualTo(replace ? 2 : 1);
            assertThat(doc.path("revisions").get(0).path("valid").asBoolean()).isFalse();
            assertThat(doc.hasNonNull("effectiveRevisionId")).isEqualTo(replace);
            assertThat(jdbc.queryForObject("SELECT mastery_level FROM training_mastery WHERE task_id=11", String.class))
                    .isEqualTo(replace ? "GOOD" : "UNASSESSED");
            assertThat(jdbc.queryForObject(
                            "SELECT assessment_count FROM training_mastery WHERE task_id=11", Long.class))
                    .isEqualTo(replace ? 1L : 0L);
            if ("STALE_TARGET".equals(mode)) {
                TrainingTurn waiting = turns.findTurn(1, 52L).orElseThrow();
                TrainingExecution pending = context.getBean(TrainingAdmission.class)
                        .accept(
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.ANSWER, 52, after.stateVersion()))
                        .execution();
                awaitExecutionStatus(executions, pending.id(), TrainingExecutionStatus.SUCCESS);
                TrainingTurn assessed = turns.findTurn(1, 52L).orElseThrow();
                assertThat(assessed.question()).isEqualTo(waiting.question());
                assertThat(json.readTree(assessed.assessment())
                                .path("revisions")
                                .get(0)
                                .path("resolvedBlockingFindings")
                                .isEmpty())
                        .isTrue();
            }
            assertThatThrownBy(() -> service.admit(
                            1,
                            11,
                            UUID.randomUUID(),
                            new com.lnjecit.knowledge.assistant.training.service.TrainingChallengeReview.Request(
                                    receipt.id(), after.stateVersion())))
                    .hasMessage("INELIGIBLE");
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "CARRY",
                "CONTENT",
                "MASTERY",
                "INDIRECT",
                "CANCEL",
                "MULTI_ROLLBACK",
                "LEGACY",
                "LAST_CHAT",
                "LOCAL_REVOKED",
                "RECHECK_BOOLEAN",
                "CHAIN_LIMIT",
                "PLAN_REVISION"
            })
    void historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies(String mode) throws Exception {
        boolean local = "LOCAL_REVOKED".equals(mode);
        boolean lastChat = "LAST_CHAT".equals(mode);
        boolean chainLimit = "CHAIN_LIMIT".equals(mode);
        boolean planRevision = "PLAN_REVISION".equals(mode);
        boolean invalidVersion = "RECHECK_BOOLEAN".equals(mode);
        if (local) {
            seedTraining();
            prepareR1LocalTask();
            r1Document(9001, List.of("fact"));
            r1Document(9011, List.of("fact"));
            r1PlanSource(historyEvidence(9001));
            assessmentQuestion(51, "Explain snapshot isolation", null, true);
        } else seedFormalTraining();
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,recommended_difficulty,sort_order)
                VALUES (32,11,1,21,?,'visibility','snapshot','D2',2)
                """,
                UUID.fromString("7fffffff-ffff-ffff-7fff-ffffffffffff"));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            int call = calls.incrementAndGet();
            if (call == 5 && "CANCEL".equals(mode)) {
                entered.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                }
            }
            String reply =
                    switch (call) {
                        case 1, 2 -> assessmentCandidate(
                                        "UNKNOWN",
                                        "WEAK",
                                        "[]",
                                        local
                                                ? "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"
                                                : "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                .replace("WAIT_USER", call == 1 ? "WAIT_USER" : "FOLLOW_UP")
                                .replace(
                                        "\"weaknessSuggestions\":[]",
                                        "\"weaknessSuggestions\":[{\"type\":\"KNOWLEDGE_GAP\",\"description\":\"snapshot\",\"action\":\"OPEN\",\"existingWeaknessKey\":null}]");
                        case 3, 4 -> "invalid";
                        case 5 -> chainLimit
                                ? assessmentCandidate(
                                        "CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                : upheld("null");
                        case 6 -> "CARRY".equals(mode)
                                ? "{\"schemaVersion\":2,\"question\":\"How does a snapshot avoid inconsistent reads?\",\"expectedKeyPoints\":[\"snapshot\"],\"commonMisconceptions\":[],\"referenceExplanation\":\"consistent visibility\",\"evidenceIds\":[],\"verificationTargetRefs\":[\"V1\"]}"
                                : chainLimit || planRevision
                                        ? upheld("null")
                                        : "MASTERY".equals(mode)
                                                ? "{\"schemaVersion\":1,\"proposedLevel\":\"WEAK\",\"reason\":\"gap\"}"
                                                : "{\"schemaVersion\":1,\"verdict\":\""
                                                        + (java.util.Set.of("INDIRECT", "MULTI_ROLLBACK")
                                                                        .contains(mode)
                                                                ? "INVALID"
                                                                : "CONFIRMED")
                                                        + "\",\"reason\":\"verified\"}";
                        case 7, 8 -> chainLimit
                                ? "{\"schemaVersion\":1,\"verdict\":\"CONFIRMED\",\"reason\":\"verified\"}"
                                : "{\"schemaVersion\":1,\"proposedLevel\":\"WEAK\",\"reason\":\"gap\"}";
                        default -> "{\"schemaVersion\":1,\"proposedLevel\":\"WEAK\",\"reason\":\"gap\"}";
                    };
            if (invalidVersion && call == 6) reply = reply.replace("\"schemaVersion\":1", "\"schemaVersion\":true");
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context = local
                ? r1Context(stub, List.of(), true, row -> {}, true)
                : repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecution first = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            jdbc.update("UPDATE training_task SET current_turn_id=NULL WHERE id=11");
            assessmentQuestion(52, "Explain visibility", null, local);
            if (local)
                jdbc.update("UPDATE training_turn SET evidence=CAST(? AS jsonb) WHERE id=52", historyEvidence(9011));
            jdbc.update("UPDATE training_task SET current_turn_id=NULL WHERE id=11");
            jdbc.update(
                    "UPDATE training_turn SET point_id=32,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=32) WHERE id=52");
            jdbc.update("UPDATE training_task SET current_turn_id=52,current_point_id=32 WHERE id=11");
            TrainingExecution second = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            answerCommand(
                                    TrainingAdmission.Action.ANSWER,
                                    52,
                                    tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                    .execution();
            awaitExecutionStatus(executions, second.id(), TrainingExecutionStatus.FAILED);
            assertThat(calls.get()).isEqualTo(4);
            if (local) {
                TrainingExecution pending =
                        executions.findExecution(1, second.id()).orElseThrow();
                assertThat(pending.result()).contains("9011", "PENDING");
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            }
            if (lastChat)
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','299') WHERE id=11");
            if (chainLimit || planRevision) {
                jdbc.update("UPDATE training_task SET current_turn_id=NULL,current_point_id=31 WHERE id=11");
                assessmentQuestion(53, "Explain a consistent read", null, false);
                if (chainLimit) {
                    TrainingExecution third = admission
                            .accept(
                                    1,
                                    UUID.randomUUID(),
                                    answerCommand(
                                            TrainingAdmission.Action.ANSWER,
                                            53,
                                            tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                            .execution();
                    awaitExecutionStatus(executions, third.id(), TrainingExecutionStatus.SUCCESS);
                } else {
                    addRevisionDraft(2, true);
                    TrainingExecution confirmed = context.getBean(TrainingQuestionCheckpoint.class)
                            .confirmRevision(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingQuestionCheckpoint.RevisionConfirmation(
                                            tasks.findTask(1, 11L).orElseThrow().stateVersion(), 1, 2, 0));
                    assertThat(confirmed.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
                }
            }
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            String revision = jdbc.queryForObject(
                    "SELECT assessment->>'effectiveRevisionId' FROM training_turn WHERE id=51", String.class);
            if ("LEGACY".equals(mode))
                jdbc.update(
                        "UPDATE training_turn SET assessment=assessment #- '{revisions,0,assessmentDependencies}' WHERE id=52");
            if (java.util.Set.of("CONTENT", "INDIRECT", "MASTERY", "MULTI_ROLLBACK", "RECHECK_BOOLEAN", "CHAIN_LIMIT")
                    .contains(mode))
                jdbc.update(
                        """
                        UPDATE training_turn SET assessment=jsonb_set(assessment,CAST(? AS text[]),
                        jsonb_build_array(jsonb_build_object('turnId','51','revisionId',CAST(? AS text)))) WHERE id=52
                        """,
                        "{revisions,0,assessmentDependencies," + ("MASTERY".equals(mode) ? "mastery" : "content") + "}",
                        revision);
            TrainingTurn firstTurn = turns.findTurn(1, 51L).orElseThrow();
            TrainingTurn secondTurn = turns.findTurn(1, 52L).orElseThrow();
            Optional<TrainingTurn> thirdTurn = turns.findTurn(1, 53L);
            TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
            TrainingMastery firstMastery =
                    mastery.findMastery(1, 11L, firstTurn.pointKey()).orElseThrow();
            TrainingMastery secondMastery =
                    mastery.findMastery(1, 11L, secondTurn.pointKey()).orElseThrow();
            TrainingExecution receipt = challenge(context, task, planRevision ? secondTurn : firstTurn);
            if ("MULTI_ROLLBACK".equals(mode))
                jdbc.update(
                        "ALTER TABLE training_mastery ADD CONSTRAINT reject_second_rebuild CHECK (assessment_count>0 OR point_key<>'7fffffff-ffff-ffff-7fff-ffffffffffff')");
            TrainingExecution run = review(context, receipt, task);
            if (invalidVersion || chainLimit) {
                awaitExecutionStatus(executions, run.id(), TrainingExecutionStatus.FAILED);
                TrainingExecution failed = executions.findExecution(1, run.id()).orElseThrow();
                if (chainLimit) assertThat(failed.errorCode()).isEqualTo("BUDGET_EXCEEDED");
                assertThat(failed.result()).doesNotContain("challengeReview");
                assertThat(calls.get()).isEqualTo(chainLimit ? 9 : 6);
                assertThat(budgetValue("training_execution", run.id(), "known", "CHAT"))
                        .isEqualTo(chainLimit ? 4 : 2);
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(calls.get());
                assertThat(budgetValue("training_execution", run.id(), "pending", "CHAT"))
                        .isZero();
                assertThat(turns.findTurn(1, 51L)).contains(firstTurn);
                assertThat(turns.findTurn(1, 52L)).contains(secondTurn);
                assertThat(turns.findTurn(1, 53L)).isEqualTo(thirdTurn);
                assertThat(mastery.findMastery(1, 11L, firstTurn.pointKey())).contains(firstMastery);
                assertThat(mastery.findMastery(1, 11L, secondTurn.pointKey())).contains(secondMastery);
                TrainingTask after = tasks.findTask(1, 11L).orElseThrow();
                assertThat(after.outcomeVersion()).isEqualTo(task.outcomeVersion());
                assertThat(after.stateVersion()).isEqualTo(task.stateVersion());
                assertThat(after.currentTurnId()).isEqualTo(task.currentTurnId());
                assertThat(turns.countFormalAssessments(1, 11, firstTurn.pointKey()))
                        .isEqualTo(chainLimit ? 2 : 1);
                assertThat(turns.countFormalAssessments(1, 11, secondTurn.pointKey()))
                        .isOne();
                return;
            }
            if ("CANCEL".equals(mode)) {
                assertThat(entered.await(8, java.util.concurrent.TimeUnit.SECONDS))
                        .isTrue();
                context.getBean(TrainingCancellation.class).cancel(1, 11, run.id());
                release.countDown();
                awaitExecutionStatus(executions, run.id(), TrainingExecutionStatus.CANCELLED);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(task.outcomeVersion());
                assertThat(turns.findTurn(1, 51L).orElseThrow().assessment()).contains(revision);
                return;
            }
            if ("MULTI_ROLLBACK".equals(mode)) {
                awaitExecutionStatus(executions, run.id(), TrainingExecutionStatus.FAILED);
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(task.outcomeVersion());
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM training_turn WHERE assessment->>'effectiveRevisionId' IS NOT NULL",
                                Long.class))
                        .isEqualTo(2L);
                assertThat(jdbc.queryForObject(
                                "SELECT sum(assessment_count) FROM training_mastery WHERE task_id=11", Long.class))
                        .isEqualTo(2L);
                assertThat(executions
                                .findExecution(1, second.id())
                                .orElseThrow()
                                .result())
                        .contains("PENDING");
                return;
            }
            awaitExecutionStatus(executions, run.id(), TrainingExecutionStatus.SUCCESS);
            TrainingTask after = tasks.findTask(1, 11L).orElseThrow();
            assertThat(after.outcomeVersion()).isEqualTo(task.outcomeVersion() + 1);
            if (planRevision) {
                assertThat(after.activePlanVersion()).isEqualTo(2);
                assertThat(after.currentPointId()).isEqualTo(202L);
                assertThat(turns.currentTurnId(after)).isEqualTo(53L);
                assertThat(turns.findTurn(1, 53L)).isEqualTo(thirdTurn);
                assertThat(mastery.findMastery(1, 11L, firstTurn.pointKey())).contains(firstMastery);
                assertThat(turns.findTurn(1, 51L)).contains(firstTurn);
                assertThat(mastery.findMastery(1, 11L, secondTurn.pointKey())
                                .orElseThrow()
                                .masteryLevel())
                        .isEqualTo("UNASSESSED");
                assertThat(r1Json(turns.findTurn(1, 52L).orElseThrow().assessment())
                                .hasNonNull("effectiveRevisionId"))
                        .isFalse();
                TrainingExecution retainedReview = review(context, challenge(context, after, firstTurn), after);
                awaitExecutionStatus(executions, retainedReview.id(), TrainingExecutionStatus.SUCCESS);
                TrainingTask finalTask = tasks.findTask(1, 11L).orElseThrow();
                assertThat(finalTask.outcomeVersion()).isEqualTo(after.outcomeVersion() + 1);
                assertThat(finalTask.activePlanVersion()).isEqualTo(2);
                assertThat(finalTask.currentModuleId()).isEqualTo(after.currentModuleId());
                assertThat(finalTask.currentPointId()).isEqualTo(after.currentPointId());
                assertThat(turns.currentTurnId(finalTask)).isEqualTo(53L);
                assertThat(turns.findTurn(1, 53L)).isEqualTo(thirdTurn);
                assertThat(jdbc.queryForObject(
                                "SELECT point_key FROM training_knowledge_point WHERE id=202", UUID.class))
                        .isEqualTo(firstTurn.pointKey());
                assertThat(mastery.findMastery(1, 11L, firstTurn.pointKey())
                                .orElseThrow()
                                .masteryLevel())
                        .isEqualTo("UNASSESSED");
                assertThat(turns.countFormalAssessments(1, 11, firstTurn.pointKey()))
                        .isOne();
                assertThat(turns.countFormalAssessments(1, 11, secondTurn.pointKey()))
                        .isOne();
                assertThat(calls.get()).isEqualTo(6);
                return;
            }
            assertThat(after.currentTurnId()).isEqualTo(52L);
            if (local || lastChat) {
                assertThat(turns.findTurn(1, 52L)).contains(secondTurn);
                assertThat(mastery.findMastery(1, 11L, secondTurn.pointKey())).contains(secondMastery);
                assertThat(r1Json(turns.findTurn(1, 51L).orElseThrow().assessment())
                                .hasNonNull("effectiveRevisionId"))
                        .isFalse();
                String result =
                        executions.findExecution(1, second.id()).orElseThrow().result();
                assertThat(r1Json(result)
                                .path("decisionContinuation")
                                .path("status")
                                .asText())
                        .isEqualTo("SUPERSEDED");
                assertThat(r1Json(result).has("correctionCarries")).isFalse();
                assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(lastChat ? 300 : 5);
                assertThat(budgetValue("training_execution", run.id(), "known", "CHAT"))
                        .isOne();
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                                .retry(
                                        1,
                                        11,
                                        UUID.randomUUID(),
                                        new TrainingRetry.Request(second.id(), after.stateVersion())))
                        .hasMessage("INELIGIBLE");
                assertThat(calls.get()).isEqualTo(5);
                return;
            }
            assertThat(executions.findExecution(1, second.id()).orElseThrow().result())
                    .contains("CARRY".equals(mode) ? "correctionCarries" : "SUPERSEDED");
            if ("CARRY".equals(mode)) {
                TrainingExecution retry = context.getBean(TrainingRetry.class)
                        .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(second.id(), after.stateVersion()));
                assertThat(retry.deadlineAt()).isEqualTo(second.deadlineAt());
                awaitExecutionStatus(executions, retry.id(), TrainingExecutionStatus.SUCCESS);
            } else {
                assertThat(calls.get())
                        .isEqualTo(java.util.Set.of("CONTENT", "LEGACY").contains(mode) ? 7 : 6);
                assertThat(jdbc.queryForObject(
                                        "SELECT assessment->>'effectiveRevisionId' FROM training_turn WHERE id=52",
                                        String.class)
                                == null)
                        .isEqualTo("INDIRECT".equals(mode));
            }
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "FIRST_RESOLVED",
                "FIRST_REPEATED",
                "REPEATED",
                "REPEATED_RESOLVED",
                "DIFFERENT",
                "REMOVED",
                "TWICE",
                "CORRECTED_PRIOR"
            })
    void historicalReplacementReusesWeaknessIdentity(String mode) throws Exception {
        seedFormalTraining();
        boolean historicalOrder = "TWICE".equals(mode) || "CORRECTED_PRIOR".equals(mode);
        boolean resolved = mode.endsWith("RESOLVED");
        long targetId = mode.startsWith("REPEATED") ? 52L : 51L;
        long lastId =
                switch (mode) {
                    case "DIFFERENT", "REMOVED" -> 51L;
                    case "REPEATED_RESOLVED" -> 53L;
                    default -> 52L;
                };
        String grounding = "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}";
        String open = assessmentCandidate("UNKNOWN", "WEAK", "[]", grounding)
                .replace(
                        "\"weaknessSuggestions\":[]",
                        "\"weaknessSuggestions\":[{\"type\":\"KNOWLEDGE_GAP\",\"description\":\"snapshot\",\"action\":\"OPEN\",\"existingWeaknessKey\":null}]");
        String visibility = open.replace("\"description\":\"snapshot\"", "\"description\":\"visibility\"");
        AtomicReference<String> reply = new AtomicReference<>(
                open.replace("\"weaknessSuggestions\"", "\"contentRefs\":[],\"weaknessSuggestions\""));
        AtomicInteger calls = new AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            String response = reply.get();
            if (response.contains("\"verdict\""))
                reply.set("{\"schemaVersion\":1,\"proposedLevel\":\"WEAK\",\"reason\":\"verified\"}");
            respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingMasteryRepository mastery = context.getBean(TrainingMasteryRepository.class);
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            for (long id = 51; id <= lastId; id++) {
                if (id > 51) assessmentQuestion(id, "Snapshot question " + id, null, false);
                if (historicalOrder && id == 52) {
                    reply.set(visibility.replace(
                            "\"weaknessSuggestions\"", "\"contentRefs\":[],\"weaknessSuggestions\""));
                }
                if (resolved && id == lastId) {
                    String key = r1Json(turns.findTurn(1, 51L).orElseThrow().assessment())
                            .path("revisions")
                            .get(0)
                            .path("weaknessChanges")
                            .get(0)
                            .path("weaknessKey")
                            .asText();
                    reply.set(assessmentCandidate("CORRECT", "GOOD", "[]", grounding)
                            .replace(
                                    "\"weaknessSuggestions\":[]",
                                    "\"contentRefs\":[],\"weaknessSuggestions\":[{\"type\":\"KNOWLEDGE_GAP\",\"description\":\"snapshot\",\"action\":\"RESOLVE\",\"existingWeaknessKey\":\""
                                            + key + "\"}]"));
                }
                TrainingExecution answer = admission
                        .accept(
                                1,
                                UUID.randomUUID(),
                                answerCommand(
                                        TrainingAdmission.Action.ANSWER,
                                        id,
                                        tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                        .execution();
                awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
            }
            TrainingTurn first = turns.findTurn(1, 51L).orElseThrow();
            TrainingTurn target = turns.findTurn(1, targetId).orElseThrow();
            TrainingTurn last = turns.findTurn(1, lastId).orElseThrow();
            JsonNode original = r1Json(target.assessment()).path("revisions").get(0);
            JsonNode firstChange = r1Json(first.assessment())
                    .path("revisions")
                    .get(0)
                    .path("weaknessChanges")
                    .get(0);
            JsonNode key = firstChange.path("weaknessKey");
            if (historicalOrder) {
                verifyHistoricalWeaknessOrder(context, first, last, reply, open, visibility, "TWICE".equals(mode));
                assertThat(calls.get()).isEqualTo(6);
                return;
            }
            assertThat(original.path("weaknessChanges").get(0).path("weaknessKey"))
                    .isEqualTo(key);
            if (lastId != targetId) {
                JsonNode later = r1Json(last.assessment()).path("revisions").get(0);
                assertThat(later.path("assessmentDependencies").path("content").isEmpty())
                        .isTrue();
                assertThat(later.path("weaknessChanges").get(0).path("weaknessKey"))
                        .isEqualTo(key);
            }
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            String replacement =
                    switch (mode) {
                        case "DIFFERENT" -> visibility;
                        case "REMOVED" -> assessmentCandidate("CORRECT", "GOOD", "[]", grounding);
                        default -> open;
                    };
            reply.set(upheld(replacement));
            TrainingExecution run = review(context, challenge(context, before, target), before);
            awaitExecutionStatus(executions, run.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(calls.get()).isEqualTo((int) (lastId - 50) + 2);
            if (targetId != 51) assertThat(turns.findTurn(1, 51L)).contains(first);
            if (lastId != targetId) assertThat(turns.findTurn(1, lastId)).contains(last);
            JsonNode document = r1Json(turns.findTurn(1, targetId).orElseThrow().assessment());
            JsonNode revisions = document.path("revisions");
            assertThat(revisions.size()).isEqualTo(2);
            assertThat(revisions.get(0)).isEqualTo(((ObjectNode) original.deepCopy()).put("valid", false));
            JsonNode revised = revisions.get(1);
            assertThat(revised.path("valid").asBoolean()).isTrue();
            assertThat(document.path("effectiveRevisionId")).isEqualTo(revised.path("revisionId"));
            TrainingMastery rebuilt =
                    mastery.findMastery(1, 11L, first.pointKey()).orElseThrow();
            assertThat(rebuilt.assessmentCount()).isEqualTo(lastId - 50);
            JsonNode basis = r1Json(rebuilt.effectiveBasis()).path("items");
            assertThat(basis.size()).isEqualTo((int) (lastId - 50));
            assertThat(basis.get((int) (targetId - 51)).path("revisionId")).isEqualTo(revised.path("revisionId"));
            for (JsonNode evidence : basis) {
                assertThat(evidence.path("revisionId")).isNotEqualTo(original.path("revisionId"));
            }
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            JsonNode items = r1Json(rebuilt.weaknesses()).path("weaknesses");
            JsonNode changes = revised.path("weaknessChanges");
            if ("REMOVED".equals(mode)) {
                assertThat(changes.isEmpty()).isTrue();
                assertThat(items.isEmpty()).isTrue();
                return;
            }
            assertThat(changes.size()).isOne();
            assertThat(items.size()).isOne();
            JsonNode item = items.get(0);
            JsonNode change = changes.get(0);
            assertThat(item.path("weaknessKey")).isEqualTo(change.path("weaknessKey"));
            if ("DIFFERENT".equals(mode)) {
                assertThat(item.path("description").asText()).isEqualTo("visibility");
                assertThat(item.path("weaknessKey")).isNotEqualTo(key);
                assertThat(item.path("firstRevisionId")).isEqualTo(revised.path("revisionId"));
                return;
            }
            assertThat(change.path("weaknessKey")).isEqualTo(key);
            assertThat(change.path("firstRevisionId")).isEqualTo(firstChange.path("firstRevisionId"));
            assertThat(change.path("firstDetectedTurnId")).isEqualTo(firstChange.path("firstDetectedTurnId"));
            assertThat(item.path("weaknessKey")).isEqualTo(key);
            assertThat(item.path("firstRevisionId")).isEqualTo(firstChange.path("firstRevisionId"));
            assertThat(item.path("firstDetectedTurnId").asText()).isEqualTo("51");
            assertThat(item.path("status").asText()).isEqualTo(resolved ? "RESOLVED" : "OPEN");
            assertThat(item.path("resolvedTurnId").asText(null)).isEqualTo(resolved ? Long.toString(lastId) : null);
            assertThat(item.path("lastEvidenceTurnId").asText()).isEqualTo(Long.toString(lastId));
            assertThat(item.path("revisionId"))
                    .isEqualTo(basis.get(basis.size() - 1).path("revisionId"));
        } finally {
            stub.stop(0);
        }
    }

    private void verifyHistoricalWeaknessOrder(
            AnnotationConfigApplicationContext context,
            TrainingTurn first,
            TrainingTurn later,
            AtomicReference<String> reply,
            String snapshot,
            String visibility,
            boolean sameTurn) {
        TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
        JsonNode initial = r1Json(first.assessment()).path("revisions").get(0);
        JsonNode second = r1Json(later.assessment()).path("revisions").get(0);
        JsonNode dependencies = second.path("assessmentDependencies");
        assertThat(dependencies.path("injected").get(0).path("revisionId")).isEqualTo(initial.path("revisionId"));
        assertThat(dependencies.path("content").isArray()).isTrue();
        assertThat(dependencies.path("content").isEmpty()).isTrue();
        assertThat(dependencies.path("mastery").get(0).path("revisionId")).isEqualTo(initial.path("revisionId"));
        assertThat(second.path("qualification").asText()).isEqualTo("INDEPENDENT");
        JsonNode laterKey = second.path("weaknessChanges").get(0).path("weaknessKey");
        JsonNode firstKey = initial.path("weaknessChanges").get(0).path("weaknessKey");
        assertThat(laterKey).isNotEqualTo(firstKey);

        // V3 连续纠正首轮。V4 先纠正首轮，再纠正第二轮，检验前序身份优先于目标原键。
        reply.set(upheld(sameTurn ? snapshot : visibility));
        TrainingTurn corrected = replaceHistoricalAssessment(context, first);
        JsonNode firstReplacement =
                r1Json(corrected.assessment()).path("revisions").get(1);
        assertThat(initial.path("interactionSequence").asLong())
                .isLessThan(second.path("interactionSequence").asLong());
        assertThat(firstReplacement.path("interactionSequence").asLong())
                .isGreaterThan(second.path("interactionSequence").asLong());
        JsonNode earlierKey = firstReplacement.path("weaknessChanges").get(0).path("weaknessKey");
        if (sameTurn) assertThat(earlierKey).isEqualTo(firstKey);
        else assertThat(earlierKey).isNotEqualTo(firstKey).isNotEqualTo(laterKey);
        assertThat(turns.findTurn(1, later.id())).contains(later);

        reply.set(upheld(visibility));
        TrainingTurn updated = replaceHistoricalAssessment(context, sameTurn ? corrected : later);
        JsonNode replacement = r1Json(updated.assessment()).path("revisions").get(sameTurn ? 2 : 1);
        assertThat(replacement.path("interactionSequence").asLong())
                .isGreaterThan(firstReplacement.path("interactionSequence").asLong());
        JsonNode change = replacement.path("weaknessChanges").get(0);
        assertThat(change.path("weaknessKey")).isNotEqualTo(laterKey).isNotEqualTo(firstKey);
        if (sameTurn) {
            assertThat(change.path("weaknessKey")).isNotEqualTo(earlierKey);
            assertThat(turns.findTurn(1, later.id())).contains(later);
        } else {
            assertThat(change.path("weaknessKey")).isEqualTo(earlierKey);
            assertThat(turns.findTurn(1, first.id())).contains(corrected);
        }
        JsonNode origin = sameTurn ? replacement : firstReplacement;
        assertThat(change.path("firstRevisionId")).isEqualTo(origin.path("revisionId"));
        assertThat(change.path("firstDetectedTurnId").asText()).isEqualTo("51");
        assertThat(change.path("lastEvidenceTurnId").asText())
                .isEqualTo(updated.id().toString());

        TrainingMastery rebuilt = context.getBean(TrainingMasteryRepository.class)
                .findMastery(1, 11L, first.pointKey())
                .orElseThrow();
        JsonNode basis = r1Json(rebuilt.effectiveBasis()).path("items");
        assertThat(rebuilt.assessmentCount()).isEqualTo(2L);
        assertThat(basis.size()).isEqualTo(2);
        assertThat(basis.get(0).path("revisionId")).isEqualTo(origin.path("revisionId"));
        JsonNode latest = sameTurn ? second : replacement;
        assertThat(basis.get(1).path("revisionId")).isEqualTo(latest.path("revisionId"));
        JsonNode items = r1Json(rebuilt.weaknesses()).path("weaknesses");
        assertThat(items.size()).isOne();
        JsonNode current = items.get(0);
        assertThat(current.path("description").asText()).isEqualTo("visibility");
        assertThat(current.path("weaknessKey")).isEqualTo(change.path("weaknessKey"));
        assertThat(current.path("firstRevisionId")).isEqualTo(origin.path("revisionId"));
        assertThat(current.path("firstDetectedTurnId").asText()).isEqualTo("51");
        assertThat(current.path("firstEffectiveTurnId").asText()).isEqualTo("51");
        assertThat(current.path("lastEvidenceTurnId").asText()).isEqualTo("52");
        assertThat(current.path("revisionId")).isEqualTo(latest.path("revisionId"));
        assertThat(current.path("status").asText()).isEqualTo("OPEN");
    }

    private TrainingTurn replaceHistoricalAssessment(AnnotationConfigApplicationContext context, TrainingTurn target) {
        TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
        TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
        TrainingExecution run = review(context, challenge(context, before, target), before);
        awaitExecutionStatus(
                context.getBean(TrainingExecutionRepository.class), run.id(), TrainingExecutionStatus.SUCCESS);
        assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
        TrainingTurn updated = context.getBean(TrainingTurnRepository.class)
                .findTurn(1, target.id())
                .orElseThrow();
        JsonNode original = r1Json(target.assessment()).path("revisions");
        JsonNode document = r1Json(updated.assessment());
        JsonNode revisions = document.path("revisions");
        assertThat(revisions.size()).isEqualTo(original.size() + 1);
        for (int index = 0; index < original.size(); index++) {
            assertThat(revisions.get(index))
                    .isEqualTo(((ObjectNode) original.get(index).deepCopy()).put("valid", false));
        }
        JsonNode replacement = revisions.get(original.size());
        assertThat(replacement.path("valid").asBoolean()).isTrue();
        assertThat(replacement.path("revisionId")).isEqualTo(document.path("effectiveRevisionId"));
        return updated;
    }

    private static String upheld(String replacement) {
        return "{\"schemaVersion\":1,\"verdict\":\"UPHELD\",\"reason\":\"verified\",\"replacement\":" + replacement
                + "}";
    }

    private static TrainingExecution review(
            AnnotationConfigApplicationContext context, TrainingExecution receipt, TrainingTask task) {
        return context.getBean(TrainingChallengeReview.class)
                .admit(
                        1,
                        11,
                        UUID.randomUUID(),
                        new TrainingChallengeReview.Request(receipt.id(), task.stateVersion()));
    }

    private static TrainingExecution challenge(
            AnnotationConfigApplicationContext context, TrainingTask task, TrainingTurn turn) {
        return context.getBean(TrainingInteraction.class)
                .accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11,
                                task.stateVersion(),
                                TrainingInteraction.Action.CHALLENGE,
                                null,
                                turn.id(),
                                r1Json(turn.assessment())
                                        .path("effectiveRevisionId")
                                        .asText(),
                                "check"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"REVOKE", "CORRECT_ORIGIN", "REJECTED", "REPLACE", "INVALIDATE", "DUPLICATE"})
    void navigationRespectsResolutionAfterSourceRevocationOrCorrection(String mode) throws Exception {
        boolean corrected = "CORRECT_ORIGIN".equals(mode);
        boolean active = corrected || "INVALIDATE".equals(mode);
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("supplement"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        assessmentQuestion(51, "first question", null, true);
        String grounding = "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}";
        List<JsonNode> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            JsonNode wire = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonNode input = r1Json(wire.path("messages").get(1).path("content").asText());
            requests.add(input);
            String reply;
            if (input.has("previousQuestions")) {
                String refs = input.path("verificationTargets").isEmpty() ? "[]" : "[\"V1\"]";
                reply = citedQuestion(
                        """
                        {"schemaVersion":2,"question":"question %d","expectedKeyPoints":["snapshot"],
                        "commonMisconceptions":[],"referenceExplanation":"consistent reads","evidenceIds":["E1"],
                        "verificationTargetRefs":%s}
                        """
                                .formatted(requests.size(), refs));
            } else if (input.has("challenge")) {
                reply = switch (mode) {
                    case "REJECTED" -> "{\"schemaVersion\":1,\"verdict\":\"REJECTED\",\"reason\":\"verified\",\"replacement\":null}";
                    case "REPLACE" -> upheld(assessmentCandidate("CORRECT", "GOOD", "[\"V1\"]", grounding));
                    case "INVALIDATE" -> upheld("null");
                    default -> upheld(assessmentCandidate("UNKNOWN", "WEAK", "[]", grounding));
                };
            } else if ("RECHECK".equals(input.path("purpose").asText())) {
                reply = "{\"schemaVersion\":1,\"verdict\":\"INVALID\",\"reason\":\"affected\"}";
            } else if ("REBUILD".equals(input.path("purpose").asText())) {
                reply = "{\"schemaVersion\":1,\"proposedLevel\":\"" + (active ? "WEAK" : "GOOD")
                        + "\",\"reason\":\"reviewed\"}";
            } else if (requests.size() == 1) {
                reply = assessmentCandidate("UNKNOWN", "WEAK", "[]", grounding).replace("WAIT_USER", "NEW_QUESTION");
            } else if (requests.size() == 3) {
                reply = assessmentCandidate(
                        "INSUFFICIENT", "GOOD", "[]", "{\"basis\":\"INSUFFICIENT_EVIDENCE\",\"evidenceIds\":[]}");
            } else {
                String refs = input.path("verificationTargets").isEmpty() ? "[]" : "[\"V1\"]";
                reply = assessmentCandidate(
                        "CORRECT", "GOOD", refs, requests.size() == 4 ? grounding.replace("E1", "E2") : grounding);
            }
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (var app = r1Context(stub, List.of(r1Chunk(9011, 0, "supplement")), true, row -> {}, true)) {
            var executions = app.getBean(TrainingExecutionRepository.class);
            var tasks = app.getBean(TrainingTaskRepository.class);
            var turns = app.getBean(TrainingTurnRepository.class);
            var admission = app.getBean(TrainingAdmission.class);
            var first = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            var originating = turns.findTurn(1, 51L).orElseThrow();
            String revision =
                    r1Json(originating.assessment()).path("effectiveRevisionId").asText();
            var task = tasks.findTask(1, 11L).orElseThrow();
            long verificationId = task.currentTurnId();
            assertThat(requests.get(1).path("verificationTargets").size()).isOne();
            assertThat(r1Json(turns.findTurn(1, verificationId).orElseThrow().question())
                            .path("verificationTargets")
                            .get(0)
                            .path("sourceRevisionId")
                            .asText())
                    .isEqualTo(revision);
            var second = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, verificationId, task.stateVersion()))
                    .execution();
            awaitExecutionStatus(executions, second.id(), TrainingExecutionStatus.SUCCESS);
            var verified = turns.findTurn(1, verificationId).orElseThrow();
            JsonNode resolution =
                    r1Json(verified.assessment()).path("revisions").get(0);
            assertThat(resolution.path("independentPositiveEvidence").asBoolean())
                    .isTrue();
            assertThat(resolution.path("resolvedBlockingFindings").size()).isOne();
            assertThat(resolution
                            .path("resolvedBlockingFindings")
                            .get(0)
                            .path("sourceRevisionId")
                            .asText())
                    .isEqualTo(revision);
            assertThat(r1ChunkIds(resolution.path("sourceDependencies"))).containsExactlyInAnyOrder(9003L, 9013L);
            assertThat(r1ChunkIds(r1Json(originating.assessment())
                            .path("revisions")
                            .get(0)
                            .path("sourceDependencies")))
                    .containsExactly(9003L);
            task = tasks.findTask(1, 11L).orElseThrow();
            if (corrected) {
                // 纠正阻塞来源并复核依赖它的验证轮次。只有新修订的阻塞才可重新绑定。
                var correction = review(app, challenge(app, task, originating), task);
                awaitExecutionStatus(executions, correction.id(), TrainingExecutionStatus.SUCCESS);
                var replacement = r1Json(turns.findTurn(1, 51L).orElseThrow().assessment());
                assertThat(replacement.path("revisions").get(0).path("valid").asBoolean())
                        .isFalse();
                String replacementId = replacement.path("effectiveRevisionId").asText();
                assertThat(replacementId).isNotBlank().isNotEqualTo(revision);
                revision = replacementId;
                var invalidated =
                        r1Json(turns.findTurn(1, verificationId).orElseThrow().assessment());
                assertThat(invalidated.hasNonNull("effectiveRevisionId")).isFalse();
                assertThat(invalidated.path("revisions").get(0).path("valid").asBoolean())
                        .isFalse();
            } else if ("REVOKE".equals(mode)) {
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            } else if (!"DUPLICATE".equals(mode)) {
                var mastery = app.getBean(TrainingMasteryRepository.class);
                var before = mastery.findMastery(1, 11L, verified.pointKey()).orElseThrow();
                var receipt = challenge(app, task, verified);
                var reviews = app.getBean(TrainingChallengeReview.class);
                UUID requestId = UUID.randomUUID();
                var request = new TrainingChallengeReview.Request(receipt.id(), task.stateVersion());
                var review = reviews.admit(1, 11, requestId, request);
                awaitExecutionStatus(executions, review.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(reviews.admit(1, 11, requestId, request).id()).isEqualTo(review.id());
                JsonNode reviewInput = requests.get(4);
                assertThat(reviewInput.path("purpose").asText()).isEqualTo("REVIEW");
                assertThat(reviewInput.path("verificationTargets").size()).isOne();
                assertThat(reviewInput
                                .path("verificationTargets")
                                .get(0)
                                .path("ref")
                                .asText())
                        .isEqualTo("V1");
                assertThat(reviewInput.path("assessment")).isEqualTo(resolution.path("assessment"));
                var after = turns.findTurn(1, verificationId).orElseThrow();
                var rebuilt = mastery.findMastery(1, 11L, verified.pointKey()).orElseThrow();
                assertThat(after.answerSnapshot()).isEqualTo(verified.answerSnapshot());
                assertThat(after.question()).isEqualTo(verified.question());
                assertThat(after.userAnswer()).isEqualTo(verified.userAnswer());
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(task.outcomeVersion() + ("REJECTED".equals(mode) ? 0 : 1));
                if ("REJECTED".equals(mode)) {
                    assertThat(requests).hasSize(5);
                    assertThat(after).isEqualTo(verified);
                    assertThat(rebuilt).isEqualTo(before);
                } else {
                    assertThat(requests).hasSize(6);
                    JsonNode document = r1Json(after.assessment());
                    assertThat(document.path("revisions").get(0).path("valid").asBoolean())
                            .isFalse();
                    assertThat(rebuilt.effectiveBasis())
                            .doesNotContain(resolution.path("revisionId").asText());
                    assertThat(rebuilt.assessmentCount()).isEqualTo(active ? 1L : 2L);
                    assertThat(rebuilt.masteryLevel()).isEqualTo(active ? "WEAK" : "GOOD");
                    if (active) {
                        assertThat(document.hasNonNull("effectiveRevisionId")).isFalse();
                        assertThat(rebuilt.effectiveBasis()).contains(revision);
                    } else {
                        JsonNode replacement = document.path("revisions").get(1);
                        assertThat(replacement.path("revisionId")).isEqualTo(document.path("effectiveRevisionId"));
                        assertThat(replacement.path("replacesRevisionId")).isEqualTo(resolution.path("revisionId"));
                        assertThat(replacement
                                        .path("resolvedBlockingFindings")
                                        .get(0)
                                        .path("sourceRevisionId")
                                        .asText())
                                .isEqualTo(revision);
                        assertThat(r1ChunkIds(replacement.path("sourceDependencies")))
                                .containsExactlyInAnyOrder(9003L, 9013L);
                        assertThat(rebuilt.effectiveBasis())
                                .contains(replacement.path("revisionId").asText());
                    }
                }
            }
            task = tasks.findTask(1, 11L).orElseThrow();
            var nav = app.getBean(TrainingInteraction.class)
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingInteraction.Command(
                                    11,
                                    task.stateVersion(),
                                    TrainingInteraction.Action.NAVIGATE,
                                    31L,
                                    null,
                                    null,
                                    null));
            awaitExecutionStatus(executions, nav.id(), TrainingExecutionStatus.SUCCESS);
            JsonNode input = requests.getLast();
            assertThat(input.path("verificationTargets").size()).isEqualTo(active ? 1 : 0);
            assertThat(input.path("evidence").get(0).path("content").asText()).isEqualTo("fact");
            task = tasks.findTask(1, 11L).orElseThrow();
            var next = turns.findTurn(1, task.currentTurnId()).orElseThrow();
            JsonNode frozen = r1Json(next.question()).path("verificationTargets");
            assertThat(frozen.size()).isEqualTo(active ? 1 : 0);
            if (active) {
                assertThat(frozen.get(0).path("sourceRevisionId").asText()).isEqualTo(revision);
            } else if ("REVOKE".equals(mode)) {
                assertThat(input.toString()).doesNotContain("supplement");
                assertThat(r1ChunkIds(r1Json(next.evidence()).path("derivedDependencies")))
                        .containsExactly(9003L);
                assertThat(turns.findTurn(1, verificationId).orElseThrow()).isEqualTo(verified);
            }
            if ("DUPLICATE".equals(mode)) {
                // 模拟非法冻结绑定，保留独立验证轮次的真实解除事实。
                jdbc.update(
                        "UPDATE training_turn SET question=jsonb_set(question,'{verificationTargets}',CAST(? AS jsonb)) WHERE id=?",
                        "[" + assessmentTarget(originating, "V1") + "]",
                        next.id());
            }
            int beforeAnswer = requests.size();
            var third = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, next.id(), task.stateVersion()))
                    .execution();
            if ("DUPLICATE".equals(mode)) {
                awaitExecutionStatus(executions, third.id(), TrainingExecutionStatus.FAILED);
                assertThat(executions.findExecution(1, third.id()).orElseThrow().errorCode())
                        .isEqualTo("INELIGIBLE");
                assertThat(requests).hasSize(beforeAnswer);
                var pending = turns.findTurn(1, next.id()).orElseThrow();
                assertThat(pending.status()).isEqualTo(TrainingTurnStatus.ANSWERED);
                assertThat(pending.userAnswer()).isEqualTo("answer");
                assertThat(pending.assessment()).isNull();
                // 原答受理推进一次成果版本，非法目标不得再提交评价或掌握。
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(task.outcomeVersion() + 1);
                assertThat(app.getBean(TrainingMasteryRepository.class)
                                .findMastery(1, 11L, verified.pointKey())
                                .orElseThrow()
                                .assessmentCount())
                        .isEqualTo(2L);
                assertThat(turns.findTurn(1, verificationId).orElseThrow()).isEqualTo(verified);
                return;
            }
            awaitExecutionStatus(executions, third.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(requests).hasSize(beforeAnswer + 1);
            assertThat(requests.getLast().path("verificationTargets").size()).isEqualTo(active ? 1 : 0);
            var assessed = turns.findTurn(1, next.id()).orElseThrow();
            assertThat(assessed.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
            assertThat(assessed.userAnswer()).isEqualTo("answer");
            var outcome = r1Json(assessed.assessment()).path("revisions").get(0);
            assertThat(outcome.path("valid").asBoolean()).isTrue();
            assertThat(outcome.path("resolvedBlockingFindings").size()).isEqualTo(active ? 1 : 0);
            if (active) {
                assertThat(outcome.path("resolvedBlockingFindings")
                                .get(0)
                                .path("sourceRevisionId")
                                .asText())
                        .isEqualTo(revision);
            } else {
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(originating);
                if (!"REPLACE".equals(mode))
                    assertThat(turns.findTurn(1, verificationId).orElseThrow()).isEqualTo(verified);
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SAME", "TITLE", "OBJECTIVE", "OLD_PLAN_REVOKED", "QUESTION_REVOKED", "REPUBLISHED"})
    void navigationChecksHistoricalScopeAndSourcesBeforeReusingTargets(String mode) throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1Document(9011, List.of("old plan"));
        r1Document(9021, List.of("new plan"));
        r1Document(9031, List.of("fresh"));
        r1PlanSource(r1Audit(9011, List.of("old plan")));
        assessmentQuestion(51, "first question", null, true);
        boolean applicable = "SAME".equals(mode);
        List<JsonNode> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            JsonNode wire = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonNode input = r1Json(wire.path("messages").get(1).path("content").asText());
            requests.add(input);
            String reply = input.has("previousQuestions")
                    ? citedQuestion(
                            """
                    {"schemaVersion":2,"question":"new question","expectedKeyPoints":["snapshot"],
                    "commonMisconceptions":[],"referenceExplanation":"consistent reads","evidenceIds":["E1"],"verificationTargetRefs":%s}
                    """
                                    .formatted(applicable ? "[\"V1\"]" : "[]"))
                    : assessmentCandidate(
                            "UNKNOWN", "WEAK", "[]", "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}");
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (var app = r1Context(stub, List.of(r1Chunk(9031, 0, "fresh")), true, row -> {}, true)) {
            var executions = app.getBean(TrainingExecutionRepository.class);
            var tasks = app.getBean(TrainingTaskRepository.class);
            var turns = app.getBean(TrainingTurnRepository.class);
            var first = app.getBean(TrainingAdmission.class)
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            var old = turns.findTurn(1, 51L).orElseThrow();
            String revision =
                    r1Json(old.assessment()).path("effectiveRevisionId").asText();
            addRevisionDraft(2, true);
            jdbc.update(
                    "UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11 AND version=2");
            if ("TITLE".equals(mode)) jdbc.update("UPDATE training_knowledge_point SET title='changed' WHERE id=202");
            if ("OBJECTIVE".equals(mode))
                jdbc.update("UPDATE training_knowledge_point SET objective='changed' WHERE id=202");
            addExecution(81, 11, "SUCCESS");
            jdbc.update(
                    "UPDATE training_execution SET action='GENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=81",
                    "{\"schemaVersion\":1,\"draftPlanVersion\":2,\"planningEvidence\":"
                            + r1Audit(9021, List.of("new plan")) + "}");
            jdbc.update(
                    "UPDATE training_task SET current_turn_id=NULL,active_plan_version=2,current_module_id=102,current_point_id=202 WHERE id=11");
            if ("OLD_PLAN_REVOKED".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            if ("QUESTION_REVOKED".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
            if ("REPUBLISHED".equals(mode)) {
                jdbc.update(
                        "INSERT INTO document_index_version(id,document_id,chunking_config,status,expected_chunk_count,published_at) VALUES(9042,9001,'{}','PUBLISHED',1,now())");
                jdbc.update("UPDATE document SET active_version_id=9042 WHERE id=9001");
                jdbc.update(
                        "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES(9043,3,9001,9042,0,'new',0,3)");
            }
            var nav = app.getBean(TrainingInteraction.class)
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingInteraction.Command(
                                    11,
                                    tasks.findTask(1, 11L).orElseThrow().stateVersion(),
                                    TrainingInteraction.Action.NAVIGATE,
                                    202L,
                                    null,
                                    null,
                                    null));
            awaitExecutionStatus(executions, nav.id(), TrainingExecutionStatus.SUCCESS);
            assertThat(requests).hasSize(2);
            JsonNode input = requests.getLast();
            assertThat(input.path("evidence").get(0).path("content").asText()).isEqualTo(applicable ? "fact" : "fresh");
            assertThat(input.path("verificationTargets").size()).isEqualTo(applicable ? 1 : 0);
            var delivered = turns.findTurn(
                            1, tasks.findTask(1, 11L).orElseThrow().currentTurnId())
                    .orElseThrow();
            JsonNode audit = r1Json(delivered.evidence());
            assertThat(r1Json(delivered.question()).path("verificationTargets").size())
                    .isEqualTo(applicable ? 1 : 0);
            if (applicable) {
                assertThat(audit.path("contextRevisions").toString()).contains(revision);
                assertThat(r1ChunkIds(audit.path("derivedDependencies"))).contains(9003L, 9013L, 9023L);
            } else {
                assertThat(input.toString()).doesNotContain("first question", "feedback", "gap");
                assertThat(audit.toString()).doesNotContain(revision);
                assertThat(r1ChunkIds(audit.path("derivedDependencies"))).containsExactly(9023L);
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void crossPointExplanationSurvivesRevisionAndRestartWithItsActualTarget() throws Exception {
        seedFormalTraining();
        UUID pointB = UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                    recommended_difficulty,sort_order)
                VALUES(32,11,1,21,?,'visibility','compare reads','D2',2)
                """,
                pointB);
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        List<JsonNode> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
        stub.createContext("/v1/chat/completions", exchange -> {
            JsonNode wire = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonNode input = r1Json(wire.path("messages").get(1).path("content").asText());
            inputs.add(input);
            String reply = input.has("target")
                    ? """
                    {"schemaVersion":1,"content":"B-only explanation","contentKind":"RELATED_EXPLANATION","impact":"PARTIAL"}
                    """
                    : """
                    {"schemaVersion":2,"question":"Compare reads","expectedKeyPoints":["visibility"],
                    "commonMisconceptions":[],"referenceExplanation":"visibility","evidenceIds":[],"verificationTargetRefs":[]}
                    """;
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try {
            try (var app = repositoryContext(null, null, null, c -> formalTraining(c, true, stub))) {
                var executions = app.getBean(TrainingExecutionRepository.class);
                var tasks = app.getBean(TrainingTaskRepository.class);
                var explain = app.getBean(TrainingInteraction.class)
                        .accept(
                                1,
                                UUID.randomUUID(),
                                new TrainingInteraction.Command(
                                        11, 0, TrainingInteraction.Action.EXPLAIN, 32L, null, null, "explain"));
                awaitExecutionStatus(executions, explain.id(), TrainingExecutionStatus.SUCCESS);
                var delivered = executions.findExecution(1, explain.id()).orElseThrow();
                assertThat(delivered.turnId()).isEqualTo(51L);
                assertThat(r1Json(delivered.result())
                                .path("explanation")
                                .path("pointKey")
                                .asText())
                        .isEqualTo(pointB.toString());
                var task = tasks.findTask(1, 11L).orElseThrow();
                assertThat(task.currentPointId()).isEqualTo(31L);
                assertThat(task.currentTurnId()).isEqualTo(51L);
                addRevisionDraft(2, true);
                jdbc.update(
                        """
                        INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                            recommended_difficulty,sort_order)
                        SELECT 203,11,2,102,point_key,title,objective,recommended_difficulty,1
                        FROM training_knowledge_point WHERE id=32
                        """);
                app.getBean(TrainingQuestionCheckpoint.class)
                        .confirmRevision(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingQuestionCheckpoint.RevisionConfirmation(task.stateVersion(), 1, 2, 0));
            }
            try (var app = repositoryContext(null, null, null, c -> formalTraining(c, true, stub))) {
                var history = app.getBean(com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder.class)
                        .history(1, 11);
                assertThat(history)
                        .filteredOn(item -> "EXPLANATION".equals(item.type()))
                        .extracting(item -> item.pointKey())
                        .containsExactly(pointB);
                var task = app.getBean(TrainingTaskRepository.class)
                        .findTask(1, 11L)
                        .orElseThrow();
                assertThat(task.activePlanVersion()).isEqualTo(2);
                var next = app.getBean(TrainingInteraction.class)
                        .accept(
                                1,
                                UUID.randomUUID(),
                                new TrainingInteraction.Command(
                                        11,
                                        task.stateVersion(),
                                        TrainingInteraction.Action.NAVIGATE,
                                        203L,
                                        null,
                                        null,
                                        null));
                awaitExecutionStatus(
                        app.getBean(TrainingExecutionRepository.class), next.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(inputs.getLast().path("relatedHistory").toString()).contains("B-only explanation");
                assertThat(inputs.getLast().path("previousQuestions").toString())
                        .doesNotContain("Explain snapshot isolation");
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void correctedCrossPointQuestionIsHiddenAndLaterQuestionsCarryOnlyEffectiveDependencies() throws Exception {
        seedFormalTraining();
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                    recommended_difficulty,sort_order)
                VALUES(32,11,1,21,?,'visibility','compare reads','D2',2)
                """,
                UUID.randomUUID());
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        List<JsonNode> questions = new java.util.concurrent.CopyOnWriteArrayList<>();
        List<JsonNode> assessments = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicInteger rechecks = new AtomicInteger();
        stub.createContext("/v1/chat/completions", exchange -> {
            JsonNode wire = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonNode input = r1Json(wire.path("messages").get(1).path("content").asText());
            String reply;
            if (input.has("challenge")) reply = upheld("null");
            else if ("RECHECK".equals(input.path("purpose").asText())) {
                rechecks.incrementAndGet();
                reply = "{\"schemaVersion\":1,\"verdict\":\"INVALID\",\"reason\":\"affected\"}";
            } else if (input.has("previousQuestions")) {
                questions.add(input);
                reply =
                        """
                        {"schemaVersion":2,"question":"derived-%d","expectedKeyPoints":["snapshot"],
                        "commonMisconceptions":[],"referenceExplanation":"snapshot","evidenceIds":[],"verificationTargetRefs":[]}
                        """
                                .formatted(questions.size());
            } else {
                assessments.add(input);
                reply = assessmentCandidate("UNKNOWN", "WEAK", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}");
                if (assessments.size() == 3) reply = reply.replace("WAIT_USER", "FOLLOW_UP");
            }
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (var app = repositoryContext(null, null, null, c -> formalTraining(c, true, stub))) {
            var executions = app.getBean(TrainingExecutionRepository.class);
            var tasks = app.getBean(TrainingTaskRepository.class);
            var turns = app.getBean(TrainingTurnRepository.class);
            var admission = app.getBean(TrainingAdmission.class);
            var interactions = app.getBean(TrainingInteraction.class);
            var first = admission
                    .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                    .execution();
            awaitExecutionStatus(executions, first.id(), TrainingExecutionStatus.SUCCESS);
            var a = turns.findTurn(1, 51L).orElseThrow();
            String revision = r1Json(a.assessment()).path("effectiveRevisionId").asText();
            for (int round = 0; round < 2; round++) {
                var task = tasks.findTask(1, 11L).orElseThrow();
                var nav = interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11, task.stateVersion(), TrainingInteraction.Action.NAVIGATE, 32L, null, null, null));
                awaitExecutionStatus(executions, nav.id(), TrainingExecutionStatus.SUCCESS);
                task = tasks.findTask(1, 11L).orElseThrow();
                long id = task.currentTurnId();
                var answer = admission
                        .accept(
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.ANSWER, id, task.stateVersion()))
                        .execution();
                awaitExecutionStatus(executions, answer.id(), TrainingExecutionStatus.SUCCESS);
                var assessed = turns.findTurn(1, id).orElseThrow();
                if (round == 0) {
                    assertThat(questions.getFirst().path("recentInteractions").toString())
                            .contains("feedback");
                    assertThat(assessed.evidence()).contains(revision);
                    assertThat(assessed.assessment()).contains(revision);
                    task = tasks.findTask(1, 11L).orElseThrow();
                    var correction = review(app, challenge(app, task, a), task);
                    awaitExecutionStatus(executions, correction.id(), TrainingExecutionStatus.SUCCESS);
                    assertThat(rechecks.get()).isOne();
                    assertThat(r1Json(turns.findTurn(1, id).orElseThrow().assessment())
                                    .hasNonNull("effectiveRevisionId"))
                            .isFalse();
                } else {
                    String effective = r1Json(assessed.assessment())
                            .path("effectiveRevisionId")
                            .asText();
                    task = tasks.findTask(1, 11L).orElseThrow();
                    long following = task.currentTurnId();
                    assertThat(turns.findTurn(1, following).orElseThrow().evidence())
                            .contains(effective)
                            .doesNotContain(revision);
                    var last = admission
                            .accept(
                                    1,
                                    UUID.randomUUID(),
                                    answerCommand(TrainingAdmission.Action.ANSWER, following, task.stateVersion()))
                            .execution();
                    awaitExecutionStatus(executions, last.id(), TrainingExecutionStatus.SUCCESS);
                    assertThat(turns.findTurn(1, following).orElseThrow().assessment())
                            .contains(effective)
                            .doesNotContain(revision);
                }
            }
            assertThat(questions).hasSize(3);
            assertThat(questions.subList(1, 3))
                    .allSatisfy(input -> assertThat(input.toString()).doesNotContain("derived-1"));
            assertThat(assessments.getLast().toString()).doesNotContain("derived-1");
        } finally {
            stub.stop(0);
        }
    }

    private void seedFormalTraining() {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,initial_difficulty='D2',budget=CAST(? AS jsonb),active_plan_version=1,current_module_id=21,current_point_id=31 WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        assessmentQuestion(51, "Explain snapshot isolation", null, false);
    }

    @Test
    void generalAuthorizationDoesNotTransferToAnotherPointWithTheSameTitle() throws Exception {
        seedTraining();
        prepareR1LocalTask();
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                    recommended_difficulty,sort_order)
                SELECT 32,task_id,plan_version,module_id,?,title,objective,recommended_difficulty,2
                FROM training_knowledge_point WHERE id=31
                """,
                UUID.randomUUID());
        assessmentQuestion(51, "Explain snapshot isolation", null, true);
        jdbc.update("UPDATE training_task SET current_turn_id=NULL,current_point_id=32 WHERE id=11");
        jdbc.update(
                "UPDATE training_turn SET point_id=32,point_key=(SELECT point_key FROM training_knowledge_point WHERE id=32) WHERE id=51");
        jdbc.update("UPDATE training_task SET current_turn_id=51 WHERE id=11");
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.start();
        try (AnnotationConfigApplicationContext context = r1Context(stub, List.of(), true, row -> {}, true)) {
            context.getBean(TrainingInteraction.class)
                    .accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingInteraction.Command(
                                    11, 0, TrainingInteraction.Action.AUTHORIZE_GENERAL, 31L, null, null, null));
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            assertThatThrownBy(() -> admission.accept(
                            1,
                            UUID.randomUUID(),
                            new TrainingAdmission.Command(
                                    TrainingAdmission.Action.ANSWER, 11, 51L, 1, "answer", null, true, null, null)))
                    .hasMessage("INELIGIBLE");
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 51L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE task_id=11 AND action='ANSWER'", Long.class))
                    .isZero();
        } finally {
            stub.stop(0);
        }
    }

    private void registerTrainingMemory(
            AnnotationConfigApplicationContext app, com.sun.net.httpserver.HttpServer stub, String mode) {
        app.register(
                com.lnjecit.knowledge.assistant.auth.repository.UserRepository.class,
                com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository.class,
                com.lnjecit.knowledge.assistant.memory.service.MemoryRecallProperties.class);
        ModelProperties settings = new ModelProperties();
        settings.setEnabled(true);
        settings.setApiKey("offline-memory-fixture");
        settings.setDimensions(1024);
        settings.setEmbeddingModel("text-embedding-v4");
        settings.setBaseUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/v1");
        app.registerBean(com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService.class, () -> {
            var memories = org.mockito.Mockito.spy(
                    app.getBean(com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository.class));
            var users = org.mockito.Mockito.spy(
                    app.getBean(com.lnjecit.knowledge.assistant.auth.repository.UserRepository.class));
            if ("ACCOUNT".equals(mode)) {
                org.mockito.Mockito.doThrow(new org.springframework.dao.QueryTimeoutException("account"))
                        .when(users)
                        .find(1L);
            } else if (!"NORMAL".equals(mode)) {
                org.mockito.Mockito.doAnswer(invocation -> {
                            if ("DELETE".equals(mode)) {
                                Object enabled = invocation.callRealMethod();
                                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                                return enabled;
                            }
                            if ("CANCEL".equals(mode))
                                jdbc.update(
                                        "UPDATE training_execution SET status='CANCEL_REQUESTED',cancel_requested_at=now() WHERE status='RUNNING'");
                            throw new org.springframework.dao.QueryTimeoutException("entries");
                        })
                        .when(memories)
                        .listEnabledOwned(1L);
            }
            return new com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService(
                    memories,
                    users,
                    app.getBean(com.lnjecit.knowledge.assistant.memory.service.MemoryRecallProperties.class),
                    java.util.Optional.of(
                            new SharedEmbeddingService(new ModelConfiguration().embeddingModel(settings))));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE", "STORAGE", "CANCEL", "ACCOUNT"})
    void firstLocalQuestionProtectsMemoryQueryAndDistinguishesStorageFailures(String mode) throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',initial_difficulty='D1',budget=CAST(? AS jsonb) WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_module SET priority='HIGH',target_depth='CONCEPT' WHERE id=21");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D1' WHERE id=31");
        r1Document(9001, List.of("fact"));
        r1PlanSource(r1Audit(9001, List.of("fact")));
        jdbc.update("UPDATE app_user SET memory_enabled=true WHERE id=1");
        jdbc.update(
                """
                INSERT INTO user_memory(id,user_id,type,content,source_type,embedding_status,embedding,
                    embedding_model,embedding_updated_at)
                VALUES (81,1,'LEARNING_GOAL','preference','MANUAL','READY',?::vector,'text-embedding-v4',now())
                """,
                "[1," + "0,".repeat(1022) + "0]");
        AtomicInteger embeddings = new AtomicInteger();
        AtomicInteger chats = new AtomicInteger();
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/embeddings", exchange -> {
            embeddings.incrementAndGet();
            respondLocal(exchange, "{}");
        });
        stub.createContext("/v1/chat/completions", exchange -> {
            chats.incrementAndGet();
            String request =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(request).doesNotContain("preference");
            respondLocal(
                    exchange,
                    chatReply(
                            """
                    {"schemaVersion":1,"question":"Explain the fact","expectedKeyPoints":["fact"],
                    "commonMisconceptions":[],"referenceExplanation":"fact","evidenceIds":["E1"]}
                    """,
                            "stop"));
        });
        stub.start();
        try (var context = r1Context(stub, List.of(r1Chunk(9001, 0, "fact")), true, row -> {}, true, app -> {
            app.register(TrainingQuestioningNode.class);
            registerTrainingMemory(app, stub, mode);
        })) {
            var first = context.getBean(TrainingQuestionCheckpoint.class)
                    .confirm(1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(0, 1, 0));
            var executions = context.getBean(TrainingExecutionRepository.class);
            boolean success = "STORAGE".equals(mode);
            awaitExecutionStatus(
                    executions,
                    first.id(),
                    success
                            ? TrainingExecutionStatus.SUCCESS
                            : "CANCEL".equals(mode)
                                    ? TrainingExecutionStatus.CANCELLED
                                    : TrainingExecutionStatus.FAILED);
            var ledger =
                    r1Json(executions.findExecution(1, first.id()).orElseThrow().budget());
            assertThat(embeddings.get()).isZero();
            assertThat(chats.get()).isEqualTo(success ? 1 : 0);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=11", Long.class))
                    .isEqualTo(success ? 1L : 0L);
            for (String field : List.of("known", "pending", "unknown"))
                assertThat(ledger.path(field).path("EMBEDDING").asInt()).isZero();
            if ("DELETE".equals(mode)) {
                assertThat(ledger.path("known").path("RETRIEVAL").asInt()).isOne();
                assertThat(ledger.path("calls").values())
                        .filteredOn(entry ->
                                "EMBEDDING".equals(entry.path("resource").asText()))
                        .extracting(entry -> entry.path("outcome").asText())
                        .containsExactly("RELEASED");
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "COMPACT",
                "RESTART",
                "BAD_SUMMARY",
                "LIMIT",
                "MEMORY",
                "OFF",
                "LOCAL_DELETE",
                "CANCEL",
                "LOCAL_REVOKE",
                "LOCAL_OLD",
                "LOCAL_CHANGED",
                "LOCAL_OLD_REVOKED",
                "LOCAL_CROWDED",
                "LOCAL_CORRECTED"
            })
    void contextUsesStablePrefixAndCountsActualCalls(String mode) throws Exception {
        boolean local = mode.startsWith("LOCAL_");
        boolean cancel = "CANCEL".equals(mode);
        boolean memory = "MEMORY".equals(mode) || "OFF".equals(mode);
        boolean oldPlan = java.util.Set.of("LOCAL_OLD", "LOCAL_CHANGED", "LOCAL_OLD_REVOKED")
                .contains(mode);
        boolean corrected = "LOCAL_CORRECTED".equals(mode);
        boolean crowded = corrected || "LOCAL_CROWDED".equals(mode);
        boolean limited = "LIMIT".equals(mode) || oldPlan;
        if (local) {
            seedTraining();
            prepareR1LocalTask();
            r1Document(9001, List.of("fact"));
            r1Document(9011, List.of("old"));
            r1PlanSource(r1Audit(9001, List.of("fact")));
            assessmentQuestion(51, "Explain snapshot isolation", null, true);
        } else seedFormalTraining();
        jdbc.update("UPDATE training_turn SET status='CLOSED',completed_at=now() WHERE id=51");
        for (int index = 1; index <= 6; index++) {
            if (index > 1) addTurn(50 + index, index);
            jdbc.update(
                    """
                    UPDATE training_turn SET status='CLOSED',completed_at=now(),actual_source_mode=?,
                    question=jsonb_build_object('schemaVersion',1,'question',?),evidence=CAST(? AS jsonb)
                    WHERE id=?
                    """,
                    local ? "LOCAL" : "GENERAL",
                    "old-" + index + "x".repeat(1020),
                    local ? r1Audit(9011, List.of("old")) : null,
                    50 + index);
        }
        jdbc.update("UPDATE training_task SET last_interaction_sequence=6 WHERE id=11");
        assessmentQuestion(57, "Explain snapshot isolation", null, local);
        if (oldPlan) {
            // 模拟换版后新题与旧历史的稳定身份相同，但计划证据独立。
            addRevisionDraft(2, true);
            jdbc.update(
                    "UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11 AND version=2");
            if ("LOCAL_CHANGED".equals(mode))
                jdbc.update("UPDATE training_knowledge_point SET objective='changed' WHERE id=202");
            r1Document(9021, List.of("new plan"));
            addExecution(81, 11, "SUCCESS");
            jdbc.update(
                    "UPDATE training_execution SET action='GENERATE_PLAN',result=CAST(? AS jsonb) WHERE id=81",
                    "{\"schemaVersion\":1,\"draftPlanVersion\":2,\"planningEvidence\":"
                            + r1Audit(9021, List.of("new plan")) + "}");
            jdbc.update(
                    "UPDATE training_task SET current_turn_id=NULL,active_plan_version=2,current_module_id=102,current_point_id=202 WHERE id=11");
            jdbc.update(
                    "UPDATE training_turn SET plan_version=2,module_id=102,point_id=202,evidence=CAST(? AS jsonb) WHERE id=57",
                    r1Audit(9021, List.of("new plan")));
            jdbc.update("UPDATE training_task SET current_turn_id=57 WHERE id=11");
            if ("LOCAL_OLD_REVOKED".equals(mode)) jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
        }
        if (crowded) {
            List<String> evidence = List.of("a".repeat(1200), "b".repeat(1200), "c".repeat(1200), "d".repeat(1200));
            r1Document(9021, evidence);
            jdbc.update("UPDATE training_turn SET evidence=CAST(? AS jsonb) WHERE id=57", r1Audit(9021, evidence));
        }
        if (limited) jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','298') WHERE id=11");
        String vector = "[1," + "0,".repeat(1022) + "0]";
        if (memory) {
            jdbc.update("UPDATE app_user SET memory_enabled=? WHERE id=1", "MEMORY".equals(mode));
            jdbc.update(
                    """
                    INSERT INTO user_memory(id,user_id,type,content,source_type,embedding_status,embedding,
                        embedding_model,embedding_updated_at)
                    VALUES (81,1,'LEARNING_GOAL','personal preference','MANUAL','READY',?::vector,'text-embedding-v4',now()),
                           (82,2,'BACKGROUND','other account','MANUAL','NOT_REQUIRED',NULL,NULL,NULL)
                    """,
                    vector);
        }
        java.util.concurrent.atomic.AtomicInteger embeddings = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ConcurrentLinkedQueue<tools.jackson.databind.JsonNode> calls =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/embeddings", exchange -> {
            embeddings.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            respondLocal(
                    exchange,
                    "{\"object\":\"list\",\"model\":\"text-embedding-v4\",\"data\":["
                            + "{\"object\":\"embedding\",\"index\":0,\"embedding\":" + vector + "}],"
                            + "\"usage\":{\"prompt_tokens\":5,\"total_tokens\":5}}");
        });
        stub.createContext("/v1/chat/completions", exchange -> {
            var body = r1Json(
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            var input = r1Json(body.path("messages").get(1).path("content").asText());
            calls.add(input);
            boolean compact = input.has("history");
            if (compact && "LOCAL_DELETE".equals(mode))
                jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
            if (compact && cancel)
                jdbc.update(
                        "UPDATE training_execution SET status='CANCEL_REQUESTED', cancel_requested_at=now() WHERE task_id=11 AND status='RUNNING'");
            String response = compact
                    ? "BAD_SUMMARY".equals(mode)
                            ? "{}"
                            : """
                            {"schemaVersion":1,"summary":"prior facts","recentTrainingFocus":"snapshot","knowledgeObservations":[]}
                            """
                    : assessmentCandidate(
                            "CORRECT",
                            "GOOD",
                            "[]",
                            local
                                    ? "{\"basis\":\"LOCAL_EVIDENCE\",\"evidenceIds\":[\"E1\"]}"
                                    : "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}");
            if (input.has("challenge")) response = upheld("null");
            if (input.has("target"))
                response =
                        """
                    {"schemaVersion":1,"content":"derived explanation","contentKind":"RELATED_EXPLANATION","impact":"PARTIAL",
                    "basis":"LOCAL_EVIDENCE","evidenceIds":["E1"]}
                    """;
            respondLocal(exchange, chatReply(response, "stop"));
        });
        stub.start();
        try {
            try (AnnotationConfigApplicationContext context = local
                    ? r1Context(stub, List.of(), true, row -> {}, true)
                    : repositoryContext(null, null, null, app -> {
                        formalTraining(app, true, stub);
                        registerTrainingMemory(app, stub, "NORMAL");
                    })) {
                TrainingExecution execution = context.getBean(TrainingAdmission.class)
                        .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 57, 0))
                        .execution();
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                awaitExecutionStatus(
                        executions,
                        execution.id(),
                        cancel ? TrainingExecutionStatus.CANCELLED : TrainingExecutionStatus.SUCCESS);
                TrainingTask task = context.getBean(TrainingTaskRepository.class)
                        .findTask(1, 11L)
                        .orElseThrow();
                if (cancel) {
                    assertThat(calls).hasSize(1);
                    assertThat(task.contextSummary()).isNull();
                    assertThat(context.getBean(TrainingTurnRepository.class)
                                    .findTurn(1, 57L)
                                    .orElseThrow()
                                    .status())
                            .isEqualTo(TrainingTurnStatus.ANSWERED);
                    return;
                }
                var ledger = r1Json(executions
                        .findExecution(1, execution.id())
                        .orElseThrow()
                        .budget());
                assertThat(calls).hasSize(limited ? 1 : 2);
                assertThat(ledger.path("known").path("CHAT").asInt()).isEqualTo(calls.size());
                assertThat(ledger.path("known").path("EMBEDDING").asInt()).isEqualTo(embeddings.get());
                assertThat(embeddings.get()).isEqualTo("MEMORY".equals(mode) ? 1 : 0);
                if (!limited) assertThat(calls.remove().path("history").size()).isEqualTo(6);
                var sent = calls.remove();
                assertThat(sent.path("answer").asText()).isEqualTo("answer");
                assertThat(sent.toString()).doesNotContain("other account");
                assertThat(sent.has("memory")).isEqualTo("MEMORY".equals(mode));
                if (sent.has("memory"))
                    assertThat(sent.path("memory").get(0).size()).isEqualTo(2);
                if (oldPlan) {
                    boolean applicable = "LOCAL_OLD".equals(mode);
                    assertThat(sent.path("relatedHistory").size()).isEqualTo(applicable ? 5 : 0);
                    var stored = r1Json(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 57L)
                            .orElseThrow()
                            .assessment());
                    var deps = r1ChunkIds(stored.path("revisions").get(0).path("sourceDependencies"));
                    if (applicable) assertThat(deps).contains(9003L, 9013L, 9023L);
                    else assertThat(deps).containsExactly(9023L);
                    return;
                }
                if (crowded) {
                    var explain = context.getBean(TrainingInteraction.class)
                            .accept(
                                    1,
                                    UUID.randomUUID(),
                                    new TrainingInteraction.Command(
                                            11,
                                            task.stateVersion(),
                                            TrainingInteraction.Action.EXPLAIN,
                                            null,
                                            57L,
                                            null,
                                            "explain"));
                    awaitExecutionStatus(executions, explain.id(), TrainingExecutionStatus.SUCCESS);
                    var explanation = calls.remove();
                    assertThat(explanation.path("evidence").size()).isEqualTo(4);
                    assertThat(explanation.path("relatedHistory").size()).isLessThan(5);
                    assertThat(explanation.path("question").path("question").asText())
                            .isEqualTo("Explain snapshot isolation");
                    var audit = r1Json(executions
                                    .findExecution(1, explain.id())
                                    .orElseThrow()
                                    .result())
                            .path("explanationEvidence");
                    assertThat(r1ChunkIds(audit.path("actualEvidence"))).containsExactly(9023L, 9024L, 9025L, 9026L);
                    var turns = context.getBean(TrainingTurnRepository.class);
                    var target = turns.findTurn(1, 57L).orElseThrow();
                    var assessment = r1Json(target.assessment());
                    var revision = assessment.path("revisions").get(0);
                    assertThat(explanation.path("assessment")).isEqualTo(revision.path("assessment"));
                    assertThat(audit.path("contextRevisions").size()).isOne();
                    var ref = audit.path("contextRevisions").get(0);
                    assertThat(ref.path("turnId").asText()).isEqualTo("57");
                    assertThat(ref.path("revisionId")).isEqualTo(assessment.path("effectiveRevisionId"));
                    assertThat(r1ChunkIds(audit.path("derivedDependencies")))
                            .doesNotHaveDuplicates()
                            .containsAll(r1ChunkIds(revision.path("sourceDependencies")));
                    var builder = context.getBean(
                            com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder.class);
                    assertThat(builder.history(1, 11)).anyMatch(item -> "derived explanation".equals(item.content()));
                    var view = context.getBean(TrainingQuestionCheckpoint.class);
                    assertThat(view.assistanceContent(1, 11, explain.id())).hasSize(1);
                    assertThat(view.explanationEvidence(1, 11, explain.id(), "E1"))
                            .isPresent();
                    if (corrected) {
                        var tasks = context.getBean(TrainingTaskRepository.class);
                        task = tasks.findTask(1, 11L).orElseThrow();
                        var correction = review(context, challenge(context, task, target), task);
                        awaitExecutionStatus(executions, correction.id(), TrainingExecutionStatus.SUCCESS);
                        assertThat(builder.history(1, 11))
                                .noneMatch(item -> "derived explanation".equals(item.content()));
                        assertThat(view.assistanceContent(1, 11, explain.id())).isEmpty();
                        assertThat(view.explanationEvidence(1, 11, explain.id(), "E1"))
                                .isEmpty();
                        assertThat(r1Json(turns.findTurn(1, 57L).orElseThrow().assessment())
                                        .hasNonNull("effectiveRevisionId"))
                                .isFalse();
                        calls.clear();
                        // 已有摘要覆盖前六轮，追加稳定历史使纠正后的增量压缩达到触发阈值。
                        long sequence = tasks.findTask(1, 11L).orElseThrow().lastInteractionSequence();
                        for (int index = 0; index < 5; index++) {
                            addTurn(60 + index, ++sequence);
                            jdbc.update(
                                    """
                                    UPDATE training_turn SET status='CLOSED',completed_at=now(),
                                    question=jsonb_build_object('schemaVersion',1,'question',?),evidence=CAST(? AS jsonb)
                                    WHERE id=?
                                    """,
                                    "old-" + index + "x".repeat(1020),
                                    r1Audit(9011, List.of("old")),
                                    60 + index);
                        }
                        jdbc.update("UPDATE training_task SET last_interaction_sequence=? WHERE id=11", sequence);
                        assessmentQuestion(58, "next question", null, true);
                        var next = context.getBean(TrainingAdmission.class)
                                .accept(
                                        1,
                                        UUID.randomUUID(),
                                        answerCommand(
                                                TrainingAdmission.Action.ANSWER,
                                                58,
                                                tasks.findTask(1, 11L)
                                                        .orElseThrow()
                                                        .stateVersion()))
                                .execution();
                        awaitExecutionStatus(executions, next.id(), TrainingExecutionStatus.SUCCESS);
                        assertThat(calls).hasSize(2);
                        assertThat(calls.remove().path("history").toString())
                                .contains("old-")
                                .doesNotContain("derived explanation");
                        assertThat(calls.remove().toString()).doesNotContain("derived explanation");
                    }
                    return;
                }
                if (limited || "LOCAL_DELETE".equals(mode) || "BAD_SUMMARY".equals(mode)) {
                    assertThat(task.contextSummary()).isNull();
                    assertThat(sent.has("contextSummary")).isFalse();
                    if (local) assertThat(sent.toString()).doesNotContain("old-");
                } else {
                    assertThat(r1Json(task.contextSummary())
                                    .path("summaryThroughInteractionSequence")
                                    .asLong())
                            .isEqualTo(6L);
                    assertThat(sent.path("contextSummary").path("summary").asText())
                            .isEqualTo("prior facts");
                    assertThat(sent.path("relatedHistory").size()).isEqualTo(5);
                }
                var history = context.getBean(
                                com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder.class)
                        .history(1, 11);
                assertThat(history).extracting(item -> item.sequence()).isSorted();
                assertThat(history)
                        .filteredOn(item -> "ANSWER".equals(item.type()))
                        .hasSize(1);
                if (local) {
                    var view = context.getBean(TrainingQuestionCheckpoint.class);
                    String revision = r1Json(context.getBean(TrainingTurnRepository.class)
                                    .findTurn(1, 57L)
                                    .orElseThrow()
                                    .assessment())
                            .path("effectiveRevisionId")
                            .asText();
                    assertThat(view.turnEvidence(1, 11, 57, revision, "E1")).isPresent();
                    assertThat(view.turnEvidence(1, 11, 57, revision, "E9")).isEmpty();
                    if ("LOCAL_REVOKE".equals(mode)) {
                        assertThat(r1Json(task.contextSummary())
                                        .path("sourceDependencies")
                                        .size())
                                .isOne();
                        jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9011");
                        assertThat(view.turnEvidence(1, 11, 57, revision, "E1")).isEmpty();
                        assertThat(context.getBean(
                                                com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder
                                                        .class)
                                        .history(1, 11))
                                .noneMatch(item -> item.content().startsWith("old-"));
                    }
                    jdbc.update("UPDATE document SET deleted_at=now() WHERE id=9001");
                    assertThat(view.turnEvidence(1, 11, 57, revision, "E1")).isEmpty();
                }
            }
            if ("RESTART".equals(mode)) {
                long previous = jdbc.queryForObject(
                        "SELECT (context_summary->>'summaryVersion')::bigint FROM training_task WHERE id=11",
                        Long.class);
                long end = jdbc.queryForObject(
                        "SELECT last_interaction_sequence FROM training_task WHERE id=11", Long.class);
                jdbc.update("UPDATE training_task SET current_turn_id=NULL WHERE id=11");
                for (int index = 1; index <= 6; index++) {
                    addTurn(57 + index, end + index);
                    jdbc.update(
                            """
                        UPDATE training_turn SET actual_source_mode='GENERAL',status='CLOSED',completed_at=now(),
                        question=jsonb_build_object('schemaVersion',1,'question',?) WHERE id=?
                        """,
                            "new-" + index + "x".repeat(1020),
                            57 + index);
                }
                jdbc.update("UPDATE training_task SET last_interaction_sequence=? WHERE id=11", end + 6);
                assessmentQuestion(64, "next answer", null, false);
                try (var restarted = repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
                    var tasks = restarted.getBean(TrainingTaskRepository.class);
                    var next = restarted
                            .getBean(TrainingAdmission.class)
                            .accept(
                                    1,
                                    UUID.randomUUID(),
                                    answerCommand(
                                            TrainingAdmission.Action.ANSWER,
                                            64,
                                            tasks.findTask(1, 11L).orElseThrow().stateVersion()))
                            .execution();
                    awaitExecutionStatus(
                            restarted.getBean(TrainingExecutionRepository.class),
                            next.id(),
                            TrainingExecutionStatus.SUCCESS);
                    assertThat(calls).hasSize(2);
                    var compact = calls.remove();
                    assertThat(compact.path("previous").path("summary").asText())
                            .isEqualTo("prior facts");
                    assertThat(compact.path("history").toString())
                            .contains("new-6")
                            .doesNotContain("old-");
                    var updated = r1Json(tasks.findTask(1, 11L).orElseThrow().contextSummary());
                    assertThat(updated.path("summaryThroughInteractionSequence").asLong())
                            .isEqualTo(end + 6);
                    assertThat(updated.path("summaryVersion").asLong()).isGreaterThan(previous);
                    assertThat(updated.path("assessmentDependencies").size()).isOne();
                    var history = restarted
                            .getBean(com.lnjecit.knowledge.assistant.training.service.TrainingContextBuilder.class)
                            .history(1, 11);
                    assertThat(history)
                            .filteredOn(item -> "QUESTION".equals(item.type()))
                            .hasSize(14);
                }
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void formalDynamicGateRemainsClosedAndCannotAdmitUnsupportedRows() throws Exception {
        seedFormalTraining();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, false, null))) {
            assertThat(context.getBeansOfType(TrainingInteraction.class)).isEmpty();
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            assertThatThrownBy(() -> admission.accept(
                            1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> admission.accept(
                            1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 51L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                    .isZero();
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .resumeAssessment(1, 11, UUID.randomUUID(), new TrainingRetry.Request(999, 0)))
                    .hasMessage("INELIGIBLE");
        }
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, null))) {
            assertThat(context.getBeansOfType(TrainingInteraction.class)).hasSize(1);
            assertThat(context.getBeansOfType(TrainingWorker.Node.class)).hasSize(6);
            assertThatThrownBy(() -> context.getBean(TrainingAdmission.class)
                            .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0)))
                    .hasMessage("INELIGIBLE");
            assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                    .isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM training_execution WHERE task_id=11", Long.class))
                    .isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FREE_TEXT", "ASSESS_RESUME", "CONT_RESUME", "ABANDON"})
    void realFormalAssemblyClosesDynamicAndRecoveryPaths(String mode) throws Exception {
        seedFormalTraining();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean recovery = new java.util.concurrent.atomic.AtomicBoolean();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            tools.jackson.databind.JsonNode request =
                    json.readTree(exchange.getRequestBody().readAllBytes());
            int maximum = request.path("max_tokens").asInt();
            String reply =
                    switch (maximum) {
                        case 512 -> "{\"schemaVersion\":1,\"intent\":\"ANSWER\",\"secondaryIntents\":[],\"reason\":\"answer\",\"clarificationQuestion\":null}";
                        case 2048 -> (("ASSESS_RESUME".equals(mode) || "ABANDON".equals(mode)) && !recovery.get())
                                ? "invalid"
                                : assessmentCandidate(
                                                "UNKNOWN", "WEAK", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}")
                                        .replace("WAIT_USER", "FOLLOW_UP");
                        case 1536 -> """
                        {"schemaVersion":2,"question":"How does a snapshot avoid inconsistent reads?","expectedKeyPoints":["snapshot"],"commonMisconceptions":[],"referenceExplanation":"consistent visibility","evidenceIds":[],"verificationTargetRefs":["V1"]}
                        """
                                .replace(
                                        "How does a snapshot avoid inconsistent reads?",
                                        "CONT_RESUME".equals(mode) && !recovery.get()
                                                ? "Explain snapshot isolation"
                                                : "How does a snapshot avoid inconsistent reads?");
                        case 3072 -> "{\"schemaVersion\":1,\"content\":\"Consider visibility at the snapshot.\",\"contentKind\":\"HINT\",\"impact\":\"PARTIAL\"}";
                        default -> throw new AssertionError("Unexpected model node " + maximum);
                    };
            respondLocal(exchange, chatReply(reply, "stop"));
        });
        stub.start();
        try (AnnotationConfigApplicationContext context =
                repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingInteraction interactions = context.getBean(TrainingInteraction.class);
            TrainingExecution initial = admission
                    .accept(
                            1,
                            UUID.randomUUID(),
                            answerCommand(
                                    "FREE_TEXT".equals(mode)
                                            ? TrainingAdmission.Action.FREE_TEXT
                                            : TrainingAdmission.Action.ANSWER,
                                    51,
                                    0))
                    .execution();
            awaitExecutionStatus(
                    executions,
                    initial.id(),
                    "FREE_TEXT".equals(mode) ? TrainingExecutionStatus.SUCCESS : TrainingExecutionStatus.FAILED);
            TrainingTurn answer = turns.findTurn(1, 51L).orElseThrow();
            TrainingTask task = tasks.findTask(1, 11L).orElseThrow();
            if ("ABANDON".equals(mode)) {
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
                int callsBefore = calls.get();
                TrainingExecution abandoned = context.getBean(TrainingAssessmentDisposition.class)
                        .abandonAssessment(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingAssessmentDisposition.Request(initial.id(), 51, task.stateVersion(), true));
                assertThat(abandoned.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(turns.assessmentDisposition(1, 11, 51))
                        .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
                assertThat(calls.get()).isEqualTo(callsBefore);
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(answer);
                return;
            }
            if (!"FREE_TEXT".equals(mode)) {
                TrainingRetry.Request request = new TrainingRetry.Request(initial.id(), task.stateVersion());
                if ("ASSESS_RESUME".equals(mode))
                    assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), request))
                            .hasMessage("INELIGIBLE");
                else
                    assertThatThrownBy(() -> retry.resumeContinuation(1, 11, UUID.randomUUID(), request))
                            .hasMessage("INELIGIBLE");
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        initial.id());
                recovery.set(true);
                TrainingExecution resumed = "ASSESS_RESUME".equals(mode)
                        ? retry.resumeAssessment(1, 11, UUID.randomUUID(), request)
                        : retry.resumeContinuation(1, 11, UUID.randomUUID(), request);
                awaitExecutionStatus(executions, resumed.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(resumed.retryOfExecutionId()).isNull();
                assertThat(turns.findTurn(1, 51L).orElseThrow().answerSnapshot())
                        .isEqualTo(answer.answerSnapshot());
                if ("CONT_RESUME".equals(mode))
                    assertThat(turns.findTurn(1, 51L).orElseThrow().assessment())
                            .isEqualTo(answer.assessment());
            }
            TrainingTask deliveredTask = tasks.findTask(1, 11L).orElseThrow();
            TrainingTurn assessed = turns.findTurn(1, 51L).orElseThrow();
            assertThat(assessed.status()).isEqualTo(TrainingTurnStatus.ASSESSED);
            assertThat(deliveredTask.outcomeVersion()).isEqualTo(2L);
            assertThat(turns.countFormalAssessments(1, 11, assessed.pointKey())).isOne();
            TrainingTurn question =
                    turns.findTurn(1, deliveredTask.currentTurnId()).orElseThrow();
            assertThat(question.status()).isEqualTo(TrainingTurnStatus.WAITING_ANSWER);
            assertThat(question.parentTurnId()).isEqualTo(51L);
            // 自由文本完整链路用真实服务执行辅助、质疑、重答、恢复已有题等合法动作。
            if ("FREE_TEXT".equals(mode)) {
                TrainingExecution hint = interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11,
                                deliveredTask.stateVersion(),
                                TrainingInteraction.Action.HINT,
                                null,
                                question.id(),
                                null,
                                "hint"));
                awaitExecutionStatus(executions, hint.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(executions.findExecution(1, hint.id()).orElseThrow().result())
                        .contains("ASSISTANCE");
                TrainingExecution historical = interactions.accept(
                        1,
                        UUID.randomUUID(),
                        new TrainingInteraction.Command(
                                11,
                                tasks.findTask(1, 11L).orElseThrow().stateVersion(),
                                TrainingInteraction.Action.EXPLAIN,
                                null,
                                51L,
                                null,
                                "prior answer"));
                awaitExecutionStatus(executions, historical.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(executions
                                .findExecution(1, historical.id())
                                .orElseThrow()
                                .result())
                        .contains("\"explanation\"")
                        .doesNotContain("ASSISTANCE");
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(assessed);
                int callsBefore = calls.get();
                String revision = json.readTree(assessed.assessment())
                        .path("effectiveRevisionId")
                        .asText();
                assertThat(interactions
                                .accept(
                                        1,
                                        UUID.randomUUID(),
                                        new TrainingInteraction.Command(
                                                11,
                                                tasks.findTask(1, 11L)
                                                        .orElseThrow()
                                                        .stateVersion(),
                                                TrainingInteraction.Action.CHALLENGE,
                                                null,
                                                51L,
                                                revision,
                                                "check"))
                                .status())
                        .isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(interactions
                                .accept(
                                        1,
                                        UUID.randomUUID(),
                                        new TrainingInteraction.Command(
                                                11,
                                                tasks.findTask(1, 11L)
                                                        .orElseThrow()
                                                        .stateVersion(),
                                                TrainingInteraction.Action.REANSWER,
                                                31L,
                                                51L,
                                                null,
                                                null))
                                .status())
                        .isEqualTo(TrainingExecutionStatus.SUCCESS);
                TrainingTask reanswered = tasks.findTask(1, 11L).orElseThrow();
                assertThat(interactions
                                .accept(
                                        1,
                                        UUID.randomUUID(),
                                        new TrainingInteraction.Command(
                                                11,
                                                reanswered.stateVersion(),
                                                TrainingInteraction.Action.CONTINUE,
                                                null,
                                                null,
                                                null,
                                                null))
                                .status())
                        .isEqualTo(TrainingExecutionStatus.SUCCESS);
                assertThat(calls.get()).isEqualTo(callsBefore);
                assertThat(turns.findTurn(1, 51L).orElseThrow()).isEqualTo(assessed);
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void formalDynamicExecutionSurvivesContainerRestart(boolean running) throws Exception {
        seedFormalTraining();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            calls.incrementAndGet();
            respondLocal(
                    exchange,
                    chatReply(
                            assessmentCandidate("CORRECT", "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"),
                            "stop"));
        });
        stub.start();
        try {
            TrainingExecution original;
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
                java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor)
                        org.springframework.test.util.ReflectionTestUtils.getField(
                                context.getBean(TrainingDispatch.class), "pool");
                pool.shutdown(); // 模拟提交后尚未投递即退出；受理仍持久化。
                TrainingExecution pending = context.getBean(TrainingAdmission.class)
                        .accept(1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 51, 0))
                        .execution();
                original = running
                        ? context.getBean(TrainingPendingQueue.class)
                                .claim(pending.id(), context.getBean(TrainingWorker.class)::supports)
                                .orElseThrow()
                        : pending;
            }
            assertThat(calls.get()).isZero();
            if (running)
                jdbc.update(
                        "UPDATE training_execution SET run_deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                        original.id());
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> formalTraining(app, true, stub))) {
                if (running) context.getBean(TrainingMaintenanceScan.class).scan();
                else context.getBean(TrainingPendingScan.class).scan();
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                awaitExecutionStatus(executions, original.id(), TrainingExecutionStatus.SUCCESS);
                TrainingExecution completed =
                        executions.findExecution(1, original.id()).orElseThrow();
                assertThat(completed.recoveryCount()).isEqualTo(running ? 1 : 0);
                assertThat(calls.get()).isOne();
                assertThat(context.getBean(TrainingCheckpoint.class)
                                .commit(original, new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                                    throw new AssertionError("late write");
                                })))
                        .isEmpty();
                assertThat(jdbc.queryForObject("SELECT outcome_version FROM training_task WHERE id=11", Long.class))
                        .isEqualTo(2L);
            }
        } finally {
            stub.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "BUDGET",
                "PAUSED",
                "SOURCE",
                "FREE_TEXT",
                "INSUFFICIENT",
                "BLOCKED_RESOURCE",
                "LIMIT",
                "REVISION"
            })
    void abandonAssessmentPreservesFormalFactsAndProtectsLaterTraining(String mode) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        boolean local =
                java.util.Set.of("SOURCE", "INSUFFICIENT", "BLOCKED_RESOURCE").contains(mode);
        if (local) {
            jdbc.update(
                    "UPDATE training_task SET source_mode='LOCAL',knowledge_base_id=3,knowledge_base_name='local' WHERE id=11");
            jdbc.update("UPDATE training_turn SET actual_source_mode='LOCAL' WHERE id=41");
        }
        jdbc.update(
                "UPDATE training_task SET budget=CAST(? AS jsonb),initial_difficulty='D2' WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D2' WHERE id=31");
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        jdbc.update(
                """
                INSERT INTO training_mastery(task_id,point_key,training_status,mastery_level,assessment_count,effective_basis,strengths,weaknesses)
                VALUES (11,?,'IN_PROGRESS','PARTIAL',1,'{"schemaVersion":1}','{"schemaVersion":1}','{"schemaVersion":1}')
                """,
                point);
        String mastery = jdbc.queryForObject(
                "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11", String.class);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
            long currentTurn = 41;
            long state = 0;
            if ("LIMIT".equals(mode)) {
                // 已发生的七份历史答卷仍计入稳定知识点考察额度。
                for (int i = 0; i < 7; i++) {
                    TrainingExecution history = TrainingInternalAssembly.accept(
                                    admission,
                                    1,
                                    UUID.randomUUID(),
                                    answerCommand(TrainingAdmission.Action.ANSWER, currentTurn, state))
                            .execution();
                    cancellation.cancel(1, 11, history.id());
                    jdbc.update(
                            "UPDATE training_turn SET status='ASSESSED',assessment='{\"schemaVersion\":1}' WHERE id=?",
                            currentTurn);
                    state = tasks.findTask(1, 11L).orElseThrow().stateVersion();
                    currentTurn = 42 + i;
                    setCurrentQuestion(currentTurn, 2L * i + 3);
                    jdbc.update("UPDATE training_turn SET actual_source_mode='GENERAL' WHERE id=?", currentTurn);
                }
            }
            long turnId = currentTurn;
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            admission,
                            1,
                            UUID.randomUUID(),
                            answerCommand(
                                    "FREE_TEXT".equals(mode)
                                            ? TrainingAdmission.Action.FREE_TEXT
                                            : TrainingAdmission.Action.ANSWER,
                                    turnId,
                                    state))
                    .execution();
            TrainingExecution claimed =
                    queue.claim(accepted.id(), TEST_NODE_SUPPORT).orElseThrow();
            TrainingExecution running = "FREE_TEXT".equals(mode)
                    ? context.getBean(TrainingFreeTextAnswer.class)
                            .acceptRecognizedAnswer(claimed)
                            .orElseThrow()
                    : claimed;
            TrainingTurn original = turns.findTurn(1, turnId).orElseThrow();
            TrainingTask acceptedTask = tasks.findTask(1, 11L).orElseThrow();
            assertThat(turns.assessmentDisposition(1, 11, turnId))
                    .contains(TrainingTurnRepository.AssessmentDisposition.PENDING);
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isTrue();
            TrainingAssessmentDisposition.Request active =
                    new TrainingAssessmentDisposition.Request(running.id(), turnId, acceptedTask.stateVersion(), true);
            assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, UUID.randomUUID(), active))
                    .hasMessage("INELIGIBLE");
            if ("SOURCE".equals(mode)) {
                jdbc.update("UPDATE knowledge_base SET deleted_at=now() WHERE id=3");
                cancellation.cancel(1, 11, running.id());
                assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, UUID.randomUUID(), active))
                        .hasMessage("INELIGIBLE");
                cancellation.acknowledge(running);
            } else if ("PAUSED".equals(mode)) {
                cancellation.pause(1, 11, acceptedTask.stateVersion());
                cancellation.acknowledge(running);
            } else if ("BLOCKED_RESOURCE".equals(mode)) {
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,RETRIEVAL}','300') WHERE id=11");
                TrainingBudget.Call blocked = new TrainingBudget.Call(
                        TrainingBudget.Resource.RETRIEVAL,
                        TrainingBudget.Node.ASSESSING,
                        TrainingBudget.Attempt.NORMAL,
                        0,
                        0,
                        0);
                assertThatThrownBy(
                                () -> context.getBean(TrainingCallBudget.class).reserve(running, blocked))
                        .hasMessage("Training budget exhausted");
                checkpoint.fail(running, "BUDGET_EXCEEDED");
            } else
                checkpoint.fail(running, "INSUFFICIENT".equals(mode) ? "LOCAL_INSUFFICIENT_EVIDENCE" : "MODEL_TIMEOUT");
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingAssessmentDisposition.Request request =
                    new TrainingAssessmentDisposition.Request(running.id(), turnId, before.stateVersion(), true);
            if (!local) {
                assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        running.id());
                // 原链期限耗尽仍可建立合法新评估链，本身不能构成放弃资格。
                assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, UUID.randomUUID(), request))
                        .hasMessage("INELIGIBLE");
                jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            }
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(
                                    running.id(), turnId, before.stateVersion(), false)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(
                                    running.id(), turnId, before.stateVersion() - 1, true)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> dispositions.abandonAssessment(2, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            if ("REVISION".equals(mode)) {
                addRevisionDraft(2, false);
                assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                                .confirmRevision(
                                        1,
                                        11,
                                        UUID.randomUUID(),
                                        replacementConfirmation(11, before.stateVersion(), 1, 2)))
                        .hasMessage("INELIGIBLE");
            }
            UUID key = UUID.randomUUID();
            if ("BUDGET".equals(mode)) {
                jdbc.execute(
                        "ALTER TABLE training_execution ADD CONSTRAINT reject_assessment_abandon CHECK (action != 'ABANDON_ASSESSMENT')");
                assertThatThrownBy(() -> dispositions.abandonAssessment(1, 11, key, request))
                        .isInstanceOf(DataIntegrityViolationException.class);
                jdbc.execute("ALTER TABLE training_execution DROP CONSTRAINT reject_assessment_abandon");
                assertThat(turns.hasUnprocessedAnswer(1, 11)).isTrue();
                assertThat(tasks.findTask(1, 11L).orElseThrow().stateVersion()).isEqualTo(before.stateVersion());
                assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                        .isEqualTo(before.outcomeVersion());
            }
            String budgetBefore = tasks.findTask(1, 11L).orElseThrow().budget();
            TrainingExecution receipt = dispositions.abandonAssessment(1, 11, key, request);
            assertThat(receipt.action()).isEqualTo("ABANDON_ASSESSMENT");
            assertThat(receipt.status()).isEqualTo(TrainingExecutionStatus.SUCCESS);
            assertThat(receipt.currentStep()).isEqualTo("FINISHED");
            assertThat(receipt.result())
                    .contains(
                            "ABANDONED",
                            "SOURCE".equals(mode)
                                    ? "LOCAL_SOURCE_UNAVAILABLE"
                                    : "INSUFFICIENT".equals(mode)
                                            ? "LOCAL_INSUFFICIENT_EVIDENCE"
                                            : "TASK_BUDGET_EXHAUSTED");
            assertThat(dispositions.abandonAssessment(1, 11, key, request).id()).isEqualTo(receipt.id());
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            key,
                            new TrainingAssessmentDisposition.Request(
                                    running.id(), turnId, before.stateVersion(), false)))
                    .hasMessage("REQUEST_CONFLICT");
            TrainingTask abandoned = tasks.findTask(1, 11L).orElseThrow();
            assertThat(abandoned.stateVersion()).isEqualTo(before.stateVersion() + 1);
            assertThat(abandoned.outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            assertThat(abandoned.currentTurnId()).isEqualTo(before.currentTurnId());
            assertThat(abandoned.currentPointId()).isEqualTo(before.currentPointId());
            assertThat(abandoned.status()).isEqualTo(before.status());
            assertThat(abandoned.budget()).isEqualTo(budgetBefore);
            assertThat(turns.assessmentDisposition(1, 11, turnId))
                    .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isFalse();
            assertThat(turns.findTurn(1, turnId).orElseThrow()).isEqualTo(original);
            assertThat(turns.countFormalAssessments(1, 11, point)).isEqualTo("LIMIT".equals(mode) ? 8 : 1);
            assertThat(jdbc.queryForObject(
                            "SELECT row_to_json(m)::text FROM training_mastery m WHERE task_id=11", String.class))
                    .isEqualTo(mastery);
            assertThat(executions.findActive(1, 11)).isEmpty();
            if ("SOURCE".equals(mode)) {
                assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                                context,
                                1,
                                UUID.randomUUID(),
                                11,
                                abandoned.stateVersion(),
                                "CONTINUE",
                                null,
                                null,
                                null,
                                null))
                        .hasMessage("INELIGIBLE");
                assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                                admission,
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.FREE_TEXT, turnId, abandoned.stateVersion())))
                        .hasMessage("NOT_FOUND");
                jdbc.update("UPDATE knowledge_base SET deleted_at=NULL WHERE id=3");
            }
            if ("PAUSED".equals(mode)) cancellation.resume(1, 11, abandoned.stateVersion());
            long version = tasks.findTask(1, 11L).orElseThrow().stateVersion();
            TrainingRetry.Request retryRequest = new TrainingRetry.Request(running.id(), version);
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), retryRequest))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), retryRequest))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(running.id(), turnId, version, true)))
                    .hasMessage("INELIGIBLE");
            assertThat(checkpoint.commit(running, new TrainingWorker.StepResult("FINISHED", "{}", true, task -> {
                        throw new AssertionError("Late assessment");
                    })))
                    .isEmpty();
            String revision = UUID.randomUUID().toString();
            String illegalAssessment =
                    """
                    {"schemaVersion":1,"effectiveRevisionId":"%s","revisions":[{"revisionId":"%s","valid":true}]}
                    """
                            .formatted(revision, revision);
            assertThatThrownBy(() ->
                            turns.saveAssessment(1, 11, turnId, original.lastInteractionSequence(), illegalAssessment))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("训练记录已变化");
            assertThat(turns.findTurn(1, turnId).orElseThrow()).isEqualTo(original);
            if (!local) {
                assertThatThrownBy(() -> TrainingInternalAssembly.accept(
                                admission,
                                1,
                                UUID.randomUUID(),
                                answerCommand(TrainingAdmission.Action.ANSWER, turnId, version)))
                        .hasMessage("INELIGIBLE");
                if (!"LIMIT".equals(mode))
                    assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                                    context, 1, UUID.randomUUID(), 11, version, "CONTINUE", null, null, null, null))
                            .hasMessage("BUDGET_EXCEEDED");
                context.getBean(TrainingAllowanceAdmission.class)
                        .add(
                                1,
                                11,
                                UUID.randomUUID(),
                                new TrainingAllowanceAdmission.Request(version, null, TrainingBudget.Resource.CHAT, 2));
                if ("REVISION".equals(mode)) {
                    TrainingExecution confirmed = context.getBean(TrainingQuestionCheckpoint.class)
                            .confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, version, 1, 2));
                    assertThat(confirmed.currentStep()).isEqualTo("GENERATING_FIRST_QUESTION");
                    assertThat(tasks.findTask(1, 11L).orElseThrow().activePlanVersion())
                            .isEqualTo(2);
                    assertThat(turns.assessmentDisposition(1, 11, turnId))
                            .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
                } else if ("LIMIT".equals(mode)) {
                    assertThatThrownBy(() -> TrainingInternalAssembly.interact(
                                    context, 1, UUID.randomUUID(), 11, version, "CONTINUE", null, null, null, null))
                            .hasMessage("ASSESSMENT_LIMIT");
                } else {
                    TrainingExecution continued = TrainingInternalAssembly.interact(
                            context, 1, UUID.randomUUID(), 11, version, "CONTINUE", null, null, null, null);
                    assertThat(continued.currentStep()).isEqualTo("GENERATING_QUESTION");
                    assertThat(queue.claim(continued.id(), TEST_NODE_SUPPORT)).isPresent();
                }
            }
            assertThat(turns.findTurn(1, turnId).orElseThrow()).isEqualTo(original);
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                    .isEqualTo(abandoned.outcomeVersion() + ("REVISION".equals(mode) ? 1 : 0));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void abandonAssessmentBindsLatestRecoveryLeaf(boolean newChain) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='LOCAL',knowledge_base_id=3,knowledge_base_name='local',budget=CAST(? AS jsonb) WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_turn SET actual_source_mode='LOCAL' WHERE id=41");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            TrainingPendingQueue queue = context.getBean(TrainingPendingQueue.class);
            TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
            TrainingExecution original =
                    queue.claim(accepted.id(), TEST_NODE_SUPPORT).orElseThrow();
            checkpoint.fail(original, "LOCAL_INSUFFICIENT_EVIDENCE");
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingRetry.Request initial = new TrainingRetry.Request(original.id(), 1);
            if (newChain)
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        original.id());
            TrainingExecution next = newChain
                    ? retry.resumeAssessment(1, 11, UUID.randomUUID(), initial)
                    : retry.retry(1, 11, UUID.randomUUID(), initial);
            TrainingExecution leaf = queue.claim(next.id(), TEST_NODE_SUPPORT).orElseThrow();
            checkpoint.fail(leaf, "LOCAL_INSUFFICIENT_EVIDENCE");
            TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(original.id(), 41, 1, true)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution receipt = dispositions.abandonAssessment(
                    1, 11, UUID.randomUUID(), new TrainingAssessmentDisposition.Request(leaf.id(), 41, 1, true));
            tools.jackson.databind.JsonNode disposition = tools.jackson.databind.json.JsonMapper.builder()
                    .build()
                    .readTree(receipt.result())
                    .path("assessmentDisposition");
            assertThat(disposition.path("sourceExecutionId").asLong()).isEqualTo(leaf.id());
            assertThat(disposition.path("answerExecutionId").asLong()).isEqualTo(accepted.id());
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            assertThat(turns.assessmentDisposition(1, 11, 41))
                    .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isFalse();
            assertThat(turns.countFormalAssessments(
                            1, 11, turns.findTurn(1, 41L).orElseThrow().pointKey()))
                    .isOne();
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(leaf.id(), 2)))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() ->
                            retry.resumeAssessment(1, 11, UUID.randomUUID(), new TrainingRetry.Request(leaf.id(), 2)))
                    .hasMessage("INELIGIBLE");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"RETRY", "RESUME", "SAME_KEY", "DIFFERENT_KEY"})
    void abandonmentAndAssessmentRecoveryAreSerialized(String mode) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update(
                "UPDATE training_task SET source_mode='LOCAL',knowledge_base_id=3,knowledge_base_name='local',budget=CAST(? AS jsonb) WHERE id=11",
                TrainingInternalAssembly.budget());
        jdbc.update("UPDATE training_turn SET actual_source_mode='LOCAL' WHERE id=41");
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            TrainingExecution running = context.getBean(TrainingPendingQueue.class)
                    .claim(accepted.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            context.getBean(TrainingCheckpoint.class).fail(running, "LOCAL_INSUFFICIENT_EVIDENCE");
            if ("RESUME".equals(mode))
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=NULL WHERE id=?",
                        running.id());
            TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingTurn original = turns.findTurn(1, 41L).orElseThrow();
            TrainingAssessmentDisposition.Request request =
                    new TrainingAssessmentDisposition.Request(running.id(), 41, before.stateVersion(), true);
            TrainingRetry.Request recovery = new TrainingRetry.Request(running.id(), before.stateVersion());
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            UUID key = UUID.randomUUID();
            var left = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    return dispositions.abandonAssessment(1, 11, key, request);
                } catch (TrainingAdmission.Rejected rejected) {
                    return null;
                }
            });
            var right = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    return switch (mode) {
                        case "RETRY" -> retry.retry(1, 11, UUID.randomUUID(), recovery);
                        case "RESUME" -> retry.resumeAssessment(1, 11, UUID.randomUUID(), recovery);
                        default -> dispositions.abandonAssessment(
                                1, 11, "SAME_KEY".equals(mode) ? key : UUID.randomUUID(), request);
                    };
                } catch (TrainingAdmission.Rejected rejected) {
                    return null;
                }
            });
            TrainingExecution first = left.get(15, java.util.concurrent.TimeUnit.SECONDS);
            TrainingExecution second = right.get(15, java.util.concurrent.TimeUnit.SECONDS);
            if ("SAME_KEY".equals(mode)) {
                assertThat(first).isNotNull();
                assertThat(second.id()).isEqualTo(first.id());
            } else assertThat((first == null) != (second == null)).isTrue();
            TrainingExecution winner = first != null ? first : second;
            boolean abandoned = "ABANDON_ASSESSMENT".equals(winner.action());
            assertThat(tasks.findTask(1, 11L).orElseThrow().outcomeVersion())
                    .isEqualTo(before.outcomeVersion() + (abandoned ? 1 : 0));
            assertThat(turns.assessmentDisposition(1, 11, 41))
                    .contains(
                            abandoned
                                    ? TrainingTurnRepository.AssessmentDisposition.ABANDONED
                                    : TrainingTurnRepository.AssessmentDisposition.PENDING);
            assertThat(turns.findTurn(1, 41L).orElseThrow()).isEqualTo(original);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE task_id=11 AND action='ABANDON_ASSESSMENT'",
                            Long.class))
                    .isEqualTo(abandoned ? 1 : 0);
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE task_id=11 AND status IN ('PENDING','RUNNING','CANCEL_REQUESTED')",
                            Long.class))
                    .isEqualTo(abandoned ? 0 : 1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"CORRECT", "INSUFFICIENT"})
    void abandonmentCannotWinAgainstEligibleAssessmentCommit(String outcome) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", TrainingInternalAssembly.budget());
        jdbc.update(
                """
                UPDATE training_turn SET question='{"schemaVersion":1,"question":"What is MVCC?","difficulty":"D2","expectedKeyPoints":["snapshot"]}'::jsonb WHERE id=41
                """);
        try (AnnotationConfigApplicationContext context = repositoryContext();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            TrainingExecution accepted = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            TrainingExecution running = context.getBean(TrainingPendingQueue.class)
                    .claim(accepted.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            TrainingWorker.StepResult result = TrainingInternalAssembly.assessed(
                    context,
                    running,
                    assessmentCandidate(outcome, "GOOD", "[]", "{\"basis\":\"GENERAL\",\"evidenceIds\":[]}"));
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
            TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingTask before = tasks.findTask(1, 11L).orElseThrow();
            TrainingAssessmentDisposition.Request request =
                    new TrainingAssessmentDisposition.Request(running.id(), 41, before.stateVersion(), true);
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            var discard = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    return dispositions.abandonAssessment(1, 11, UUID.randomUUID(), request);
                } catch (TrainingAdmission.Rejected rejected) {
                    return null;
                }
            });
            var commit = pool.submit(() -> {
                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                return context.getBean(TrainingCheckpoint.class).commit(running, result);
            });
            assertThat(discard.get(15, java.util.concurrent.TimeUnit.SECONDS)).isNull();
            assertThat(commit.get(15, java.util.concurrent.TimeUnit.SECONDS)).isPresent();
            TrainingTask after = tasks.findTask(1, 11L).orElseThrow();
            assertThat(after.outcomeVersion()).isEqualTo(before.outcomeVersion() + 1);
            assertThat(turns.findTurn(1, 41L).orElseThrow().status()).isEqualTo(TrainingTurnStatus.ASSESSED);
            assertThat(turns.assessmentDisposition(1, 11, 41)).isEmpty();
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(running.id(), 41, after.stateVersion(), true)))
                    .hasMessage("INELIGIBLE");
            assertThat(jdbc.queryForObject(
                            "SELECT count(*) FROM training_execution WHERE task_id=11 AND action='ABANDON_ASSESSMENT'",
                            Long.class))
                    .isZero();
        }
    }

    @Test
    void onlyUniqueProtocolValidAssessmentDispositionReleasesPending() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", TrainingInternalAssembly.budget());
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingExecution answer = TrainingInternalAssembly.accept(
                            context.getBean(TrainingAdmission.class),
                            1,
                            UUID.randomUUID(),
                            answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            context.getBean(TrainingCancellation.class).cancel(1, 11, answer.id());
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            TrainingAssessmentDisposition dispositions = context.getBean(TrainingAssessmentDisposition.class);
            TrainingExecution receipt = dispositions.abandonAssessment(
                    1, 11, UUID.randomUUID(), new TrainingAssessmentDisposition.Request(answer.id(), 41, 1, true));
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isFalse();
            // 破坏持久化协议的各种历史回执不能凭状态文本解除义务；恢复真实回执后仍为 ABANDONED。
            for (String mutation : List.of(
                    "'{assessmentDisposition,userConfirmed}','false'",
                    "'{assessmentDisposition,answerExecutionId}','999'",
                    "'{assessmentDisposition,outcomeVersion}','999'",
                    "'{assessmentDisposition,schemaVersion}','2'",
                    "'{assessmentDisposition,sourceExecutionId}','999'")) {
                jdbc.update(
                        "UPDATE training_execution SET result=jsonb_set(CAST(? AS jsonb)," + mutation + ") WHERE id=?",
                        receipt.result(),
                        receipt.id());
                assertThat(turns.hasUnprocessedAnswer(1, 11)).isTrue();
                assertThat(turns.assessmentDisposition(1, 11, 41))
                        .contains(TrainingTurnRepository.AssessmentDisposition.PENDING);
            }
            jdbc.update(
                    "UPDATE training_execution SET result=CAST(? AS jsonb) WHERE id=?", receipt.result(), receipt.id());
            jdbc.update(
                    """
                    INSERT INTO training_execution(id,task_id,owner_user_id,turn_id,request_id,request_fingerprint,
                        action,status,expected_state_version,current_step,actual_source_mode,input,result,budget,deadline_at,finished_at)
                    SELECT 888,task_id,owner_user_id,turn_id,?,request_fingerprint,action,status,expected_state_version,current_step,
                        actual_source_mode,input,result,budget,deadline_at,finished_at FROM training_execution WHERE id=?
                    """,
                    UUID.randomUUID(),
                    receipt.id());
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isTrue();
            assertThat(turns.canEvaluatePending(1, turns.findTurn(1, 41L).orElseThrow()))
                    .isFalse();
            assertThatThrownBy(() -> dispositions.abandonAssessment(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingAssessmentDisposition.Request(answer.id(), 41, 2, true)))
                    .hasMessage("INELIGIBLE");
            jdbc.update("DELETE FROM training_execution WHERE id=888");
            assertThat(turns.assessmentDisposition(1, 11, 41))
                    .contains(TrainingTurnRepository.AssessmentDisposition.ABANDONED);
            assertThat(turns.hasUnprocessedAnswer(1, 11)).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resumeAssessmentRequiresExhaustedChainAndPreservesAnswer(boolean budgetExhausted) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", TrainingInternalAssembly.budget());
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingRetry retry = context.getBean(TrainingRetry.class);
            TrainingTurnRepository turns = context.getBean(TrainingTurnRepository.class);
            TrainingExecution answer = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            context.getBean(TrainingCancellation.class).cancel(1, 11, answer.id());
            TrainingTurn original = turns.findTurn(1, 41L).orElseThrow();
            TrainingRetry.Request initialRequest = new TrainingRetry.Request(answer.id(), 1);
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), initialRequest))
                    .hasMessage("INELIGIBLE");
            TrainingRetry.Request request;
            if (budgetExhausted) {
                TrainingExecution retried = retry.retry(1, 11, UUID.randomUUID(), initialRequest);
                TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                        .claim(retried.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
                TrainingCallBudget calls = context.getBean(TrainingCallBudget.class);
                for (int i = 1; i <= 4; i++) {
                    TrainingBudget.Call call = new TrainingBudget.Call(
                            TrainingBudget.Resource.CHAT,
                            TrainingBudget.Node.ASSESSING,
                            TrainingBudget.Attempt.NORMAL,
                            i,
                            100,
                            50);
                    TrainingCallBudget.Permit permit =
                            calls.reserve(generation, call).orElseThrow();
                    assertThat(calls.settle(generation, permit, TrainingBudget.Outcome.KNOWN, usage(100, 50)))
                            .isTrue();
                }
                context.getBean(TrainingCheckpoint.class).fail(generation, "BUDGET_EXCEEDED");
                request = new TrainingRetry.Request(retried.id(), 1);
            } else {
                jdbc.update(
                        "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second' WHERE id=?",
                        answer.id());
                request = initialRequest;
            }
            assertThatThrownBy(() -> retry.retry(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            String taskBudget = jdbc.queryForObject("SELECT budget::text FROM training_task WHERE id=11", String.class);
            jdbc.update("UPDATE training_task SET budget=jsonb_set(budget,'{known,CHAT}','300') WHERE id=11");
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_task SET budget=CAST(? AS jsonb) WHERE id=11", taskBudget);
            UUID key = UUID.randomUUID();
            TrainingExecution resumed = retry.resumeAssessment(1, 11, key, request);
            assertThat(resumed.action()).isEqualTo("RESUME_ASSESSMENT");
            assertThat(resumed.retryOfExecutionId()).isNull();
            assertThat(resumed.turnId()).isEqualTo(original.id());
            assertThat(budgetValue("training_task", 11, "known", "CHAT")).isEqualTo(budgetExhausted ? 4 : 0);
            assertThat(budgetValue("training_execution", resumed.id(), "known", "CHAT"))
                    .isZero();
            assertThat(turns.countFormalAssessments(1, 11, original.pointKey())).isOne();
            assertThat(retry.resumeAssessment(1, 11, key, request).id()).isEqualTo(resumed.id());
            assertThatThrownBy(() -> retry.resumeAssessment(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            assertThat(turns.findTurn(1, 41L).orElseThrow()).isEqualTo(original);
            TrainingExecution running = context.getBean(TrainingPendingQueue.class)
                    .claim(resumed.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            assertThat(context.getBean(TrainingCheckpoint.class).eligible(running))
                    .isTrue();
            assertThat(turns.findTurn(1, 41L).orElseThrow()).isEqualTo(original);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unansweredAssessmentBlocksDraftRejection(boolean cancelled) throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingAdmission admission = context.getBean(TrainingAdmission.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            UUID textKey = UUID.randomUUID();
            TrainingAdmission.Command waitingText = answerCommand(TrainingAdmission.Action.FREE_TEXT, 41L, 0);
            TrainingExecution text = TrainingInternalAssembly.accept(admission, 1, textKey, waitingText)
                    .execution();
            cancellation.cancel(1, 11, text.id());
            TrainingExecution answer = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.ANSWER, 41L, 0))
                    .execution();
            if (cancelled) {
                cancellation.cancel(1, 11, answer.id());
            } else {
                TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                        .claim(answer.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
                worker(context, row -> {
                            throw new IllegalStateException("assessment failed");
                        })
                        .execute(generation);
            }
            assertThat(TrainingInternalAssembly.accept(admission, 1, textKey, waitingText)
                            .execution()
                            .id())
                    .isEqualTo(text.id());
            assertFreeTextRejectedWithoutWrites(admission, answerCommand(TrainingAdmission.Action.FREE_TEXT, 41L, 1));
            long state = context.getBean(TrainingTaskRepository.class)
                    .findTask(1, 11L)
                    .orElseThrow()
                    .stateVersion();
            assertThatThrownBy(() -> context.getBean(TrainingPlanService.class)
                            .reject(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(state, 2, 0)))
                    .hasMessage("INELIGIBLE");
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            assertThatThrownBy(() ->
                            plans.edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(state, 2, 0), "{}"))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> plans.replan(
                            1, 11, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "adjust")))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> context.getBean(TrainingQuestionCheckpoint.class)
                            .confirmRevision(
                                    1,
                                    11,
                                    UUID.randomUUID(),
                                    new TrainingQuestionCheckpoint.RevisionConfirmation(state, 1, 2, 0)))
                    .hasMessage("INELIGIBLE");
            TrainingExecution restored = context.getBean(TrainingRetry.class)
                    .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(answer.id(), state));
            assertThat(restored.turnId()).isEqualTo(41L);
            assertThat(restored.retryOfExecutionId()).isEqualTo(answer.id());
            assertThat(context.getBean(TrainingTurnRepository.class)
                            .findTurn(1, 41L)
                            .orElseThrow()
                            .status())
                    .isEqualTo(TrainingTurnStatus.ANSWERED);
        }
    }

    @Test
    void manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, true);
        UUID original = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        UUID module = jdbc.queryForObject("SELECT module_key FROM training_module WHERE id=102", UUID.class);
        String candidate =
                """
                {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":"%s","title":"module",
                "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                {"existingPointKey":"%s","title":"point","objective":"paraphrased goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """
                        .formatted(module, original);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingPlanService.Revision revision = new TrainingPlanService.Revision(0, 2, 0);
            plans.edit(1, 11, UUID.randomUUID(), revision, candidate);
            TrainingPlanService.View draft = plans.currentDraft(1, 11).orElseThrow();
            UUID provisional = draft.aggregate().points().getFirst().pointKey();
            assertThat(provisional).isNotEqualTo(original);
            assertThat(draft.identityReview())
                    .containsExactly(new TrainingPlanService.IdentityReview(provisional, List.of(original)));
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    1,
                                    1,
                                    2,
                                    0,
                                    List.of(new TrainingQuestionCheckpoint.IdentityDecision(provisional, original)))))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    1,
                                    1,
                                    2,
                                    1,
                                    List.of(new TrainingQuestionCheckpoint.IdentityDecision(
                                            provisional, UUID.randomUUID())))))
                    .hasMessage("INVALID_PLAN");
            UUID requestId = UUID.randomUUID();
            TrainingQuestionCheckpoint.RevisionConfirmation decision =
                    new TrainingQuestionCheckpoint.RevisionConfirmation(
                            1,
                            1,
                            2,
                            1,
                            List.of(new TrainingQuestionCheckpoint.IdentityDecision(provisional, original)));
            TrainingExecution retained = questions.confirmRevision(1, 11, requestId, decision);
            assertThat(retained.turnId()).isEqualTo(41L);
            assertThat(questions.confirmRevision(1, 11, requestId, decision)).isEqualTo(retained);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            requestId,
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    1,
                                    1,
                                    2,
                                    1,
                                    List.of(new TrainingQuestionCheckpoint.IdentityDecision(provisional, null)))))
                    .hasMessage("REQUEST_CONFLICT");
            assertThat(plans.active(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .points()
                            .getFirst()
                            .pointKey())
                    .isEqualTo(original);
            addRevisionDraft(3, true);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    2,
                                    2,
                                    3,
                                    0,
                                    List.of(new TrainingQuestionCheckpoint.IdentityDecision(original, null)))))
                    .hasMessage("INVALID_PLAN");
        }
    }

    @Test
    void firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume() throws Exception {
        seedTraining();
        String initial =
                """
                {"schemaVersion":2,"objective":"Goal","modules":[{"title":"Module","description":"Scope",
                "priority":"HIGH","targetDepth":"CONCEPT","points":[{"title":"Point","objective":"Goal",
                "recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        String candidate = initial.replace("\"title\":\"Module\"", "\"existingModuleKey\":null,\"title\":\"Module\"")
                .replace("\"title\":\"Point\"", "\"existingPointKey\":null,\"title\":\"Point\"");
        String revised = candidate.replace("\"schemaVersion\":2,", "\"schemaVersion\":2,\"changeReason\":\"Reorder\",");
        java.util.concurrent.atomic.AtomicBoolean failPlan = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicBoolean failQuestion = new java.util.concurrent.atomic.AtomicBoolean(true);
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/v1/chat/completions", exchange -> {
            String payload =
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            boolean question = payload.contains("planObjective");
            boolean replan = payload.contains("existingPointKey");
            respondLocal(
                    exchange,
                    chatReply(
                            question ? QUESTION : replan ? revised : initial,
                            (question && failQuestion.get()) || (!question && failPlan.get()) ? "length" : "stop"));
        });
        stub.start();
        try {
            long task;
            TrainingExecution original;
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingExecution created = context.getBean(TrainingAdmission.class)
                        .createGeneral(
                                1,
                                UUID.randomUUID(),
                                new TrainingAdmission.Create(
                                        "Topic", null, "AUTO", null, null, "GENERAL", null, "GOOD"))
                        .execution();
                task = created.taskId();
                awaitExecutionStatus(executions, created.id(), TrainingExecutionStatus.SUCCESS);
                original = questions.confirm(
                        1, task, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(1, 1, 0));
                awaitExecutionStatus(executions, original.id(), TrainingExecutionStatus.FAILED);
                jdbc.update("UPDATE training_execution SET recovery_count=1 WHERE id=?", original.id());
                original = executions.findExecution(1, original.id()).orElseThrow();
                TrainingExecution success =
                        plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(2, 1, "Reorder"));
                awaitExecutionStatus(executions, success.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(executions
                                .findExecution(1, success.id())
                                .orElseThrow()
                                .result())
                        .contains("firstQuestionContinuation");
                TrainingPlanService.View draft = plans.currentDraft(1, task).orElseThrow();
                plans.edit(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingPlanService.Revision(draft.stateVersion(), 2, 0),
                        candidate);
                draft = plans.currentDraft(1, task).orElseThrow();
                plans.reject(1, task, UUID.randomUUID(), new TrainingPlanService.Revision(draft.stateVersion(), 2, 1));
                failPlan.set(true);
                long state = plans.active(1, task).orElseThrow().stateVersion();
                TrainingExecution failed = plans.replan(
                        1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "Adjust"));
                awaitExecutionStatus(executions, failed.id(), TrainingExecutionStatus.FAILED);
                assertThat(executions
                                .findExecution(1, failed.id())
                                .orElseThrow()
                                .result())
                        .contains("firstQuestionContinuation");
                failPlan.set(false);
            }
            TrainingExecution next;
            try (AnnotationConfigApplicationContext context = repositoryContext()) {
                TrainingCancellation cancel = context.getBean(TrainingCancellation.class);
                TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
                TrainingRetry retry = context.getBean(TrainingRetry.class);
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                long state = tasks.findTask(1, task).orElseThrow().stateVersion();
                cancel.pause(1, task, state);
                next = cancel.resumeAndRetry(1, task, state + 1, UUID.randomUUID(), original.id());
                assertThat(next.retryOfExecutionId()).isEqualTo(original.id());
                assertThat(next.deadlineAt()).isEqualTo(original.deadlineAt());
                assertThat(next.recoveryCount()).isEqualTo(original.recoveryCount());
                assertJsonEquals(next.budget(), original.budget());
                cancel.cancel(1, task, next.id());
                state = tasks.findTask(1, task).orElseThrow().stateVersion();
                TrainingExecution pending =
                        plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "Again"));
                TrainingExecution planningGeneration = context.getBean(TrainingPendingQueue.class)
                        .claim(pending.id(), TEST_NODE_SUPPORT)
                        .orElseThrow();
                cancel.cancel(1, task, pending.id());
                cancel.acknowledge(planningGeneration);
                TrainingExecution continued =
                        retry.retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(next.id(), state));
                assertThat(continued.retryOfExecutionId()).isEqualTo(next.id());
                cancel.cancel(1, task, continued.id());
                next = continued;
            }
            try (AnnotationConfigApplicationContext context =
                    repositoryContext(null, null, null, app -> registerQuestionModels(app, stub))) {
                TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
                TrainingPlanService plans = context.getBean(TrainingPlanService.class);
                TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
                TrainingTaskRepository tasks = context.getBean(TrainingTaskRepository.class);
                long state = tasks.findTask(1, task).orElseThrow().stateVersion();
                TrainingExecution replan =
                        plans.replan(1, task, UUID.randomUUID(), new TrainingPlanService.Replanning(state, 1, "Move"));
                awaitExecutionStatus(executions, replan.id(), TrainingExecutionStatus.SUCCESS);
                TrainingPlanService.View draft = plans.currentDraft(1, task).orElseThrow();
                failQuestion.set(false);
                TrainingExecution activated = questions.confirmRevision(
                        1,
                        task,
                        UUID.randomUUID(),
                        new TrainingQuestionCheckpoint.RevisionConfirmation(
                                draft.stateVersion(),
                                1,
                                draft.aggregate().plan().version(),
                                0));
                assertThat(activated.retryOfExecutionId()).isEqualTo(next.id());
                assertThat(activated.deadlineAt()).isEqualTo(original.deadlineAt());
                assertThat(activated.recoveryCount()).isEqualTo(1);
                assertJsonEquals(activated.budget(), original.budget());
                awaitExecutionStatus(executions, activated.id(), TrainingExecutionStatus.SUCCESS);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM training_turn WHERE task_id=?", Long.class, task))
                        .isOne();
                assertThat(questions.currentQuestion(1, task)).isPresent();
                long latest = tasks.findTask(1, task).orElseThrow().stateVersion();
                TrainingExecution source = next;
                assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                                .retry(1, task, UUID.randomUUID(), new TrainingRetry.Request(source.id(), latest)))
                        .hasMessage("INELIGIBLE");
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys() throws Exception {
        seedTraining();
        prepareRevisionTraining();
        addRevisionDraft(2, false);
        UUID removed = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        UUID replacement =
                jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=202", UUID.class);
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecution activated =
                    questions.confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 0, 1, 2));
            context.getBean(TrainingCancellation.class).cancel(1, 11, activated.id());
            addRevisionDraft(3, false);
            String candidate =
                    """
                    {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"module",
                    "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                    {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                    """;
            TrainingPlanService.Revision revision = new TrainingPlanService.Revision(1, 3, 0);
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, candidate))
                    .hasMessage("INVALID_PLAN");
            String historical =
                    candidate.replace("\"existingPointKey\":null", "\"existingPointKey\":\"" + removed + "\"");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, historical))
                    .hasMessage("INVALID_PLAN");
            String unknown = candidate
                    .replace("\"existingPointKey\":null", "\"existingPointKey\":\"" + UUID.randomUUID() + "\"")
                    .replace("\"title\":\"point\"", "\"title\":\"new point\"");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, unknown))
                    .hasMessage("INVALID_PLAN");
            UUID foreign = UUID.randomUUID();
            jdbc.update("INSERT INTO training_plan(task_id,version,status,objective) VALUES (12,1,'DRAFT','goal')");
            jdbc.update(
                    """
                    INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                    VALUES (1201,12,1,?,'module','scope','HIGH','CONCEPT',0)
                    """,
                    UUID.randomUUID());
            jdbc.update(
                    """
                    INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                        recommended_difficulty,sort_order) VALUES (1202,12,1,1201,?,'foreign','goal','D1',0)
                    """,
                    foreign);
            String crossTask = unknown.replaceFirst("existingPointKey[^,]+", "existingPointKey\":\"" + foreign + "\"");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, crossTask))
                    .hasMessage("INVALID_PLAN");
            UUID provisional =
                    jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=203", UUID.class);
            String duplicate = candidate
                    .replace("\"existingPointKey\":null", "\"existingPointKey\":\"" + provisional + "\"")
                    .replace(
                            "}]}]}",
                            "},{\"existingPointKey\":\"" + provisional
                                    + "\",\"title\":\"other\",\"objective\":\"other\",\"recommendedDifficulty\":\"D1\",\"isKeyPoint\":false}]}]}");
            assertThatThrownBy(() -> plans.edit(1, 11, UUID.randomUUID(), revision, duplicate))
                    .hasMessage("INVALID_PLAN");
            // 即使旧草稿已错误生成新 key，确定性一致的生效点必须沿用历史完成事实。
            jdbc.update(
                    """
                    INSERT INTO training_mastery(task_id,point_key,training_status,effective_basis,strengths,weaknesses)
                    VALUES (11,?,'COMPLETED','{"schemaVersion":1}','{"schemaVersion":1}','{"schemaVersion":1}')
                    """,
                    replacement);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1,
                            11,
                            UUID.randomUUID(),
                            new TrainingQuestionCheckpoint.RevisionConfirmation(
                                    1,
                                    2,
                                    3,
                                    0,
                                    List.of(new TrainingQuestionCheckpoint.IdentityDecision(provisional, null)))))
                    .hasMessage("INVALID_PLAN");
            assertThatThrownBy(() -> questions.confirmRevision(
                            1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(1, 2, 3, 0)))
                    .hasMessage("ASSESSMENT_LIMIT");
            assertThat(jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=203", UUID.class))
                    .isEqualTo(provisional);
            assertThat(plans.active(1, 11)
                            .orElseThrow()
                            .aggregate()
                            .points()
                            .getFirst()
                            .pointKey())
                    .isEqualTo(replacement);
        }
    }

    @Test
    void restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation() throws Exception {
        seedTraining();
        jdbc.update(
                """
                UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,
                    knowledge_base_name=NULL,initial_difficulty='D1' WHERE id=11
                """);
        jdbc.update(
                "UPDATE training_module SET description='scope',priority='HIGH',target_depth='CONCEPT' WHERE id=21");
        jdbc.update("UPDATE training_knowledge_point SET recommended_difficulty='D1' WHERE id=31");
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingQuestionCheckpoint questions = context.getBean(TrainingQuestionCheckpoint.class);
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            TrainingExecutionRepository executions = context.getBean(TrainingExecutionRepository.class);
            TrainingCancellation cancellation = context.getBean(TrainingCancellation.class);
            TrainingExecution initial =
                    questions.confirm(1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.Confirmation(0, 1, 0));
            TrainingExecution generation = context.getBean(TrainingPendingQueue.class)
                    .claim(initial.id(), TEST_NODE_SUPPORT)
                    .orElseThrow();
            worker(context, row -> {
                        throw new IllegalStateException("first question failed");
                    })
                    .execute(generation);
            addRevisionDraft(2, true);
            TrainingExecution rejected =
                    plans.reject(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(1, 2, 0));
            assertThat(rejected.result()).contains("firstQuestionContinuation");
            assertFreeTextRejectedWithoutWrites(
                    context.getBean(TrainingAdmission.class),
                    new TrainingAdmission.Command(
                            TrainingAdmission.Action.FREE_TEXT, 11, null, 2, "follow up", null, false, null, null));
            cancellation.pause(1, 11, 2);
            cancellation.resume(1, 11, 3);
            TrainingExecution resumed = executions.findLatest(1, 11).orElseThrow();
            assertThat(resumed.retryOfExecutionId()).isEqualTo(initial.id());
            assertThat(resumed.deadlineAt()).isEqualTo(initial.deadlineAt());
            cancellation.cancel(1, 11, resumed.id());
            addRevisionDraft(3, true);
            plans.reject(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(4, 3, 0));
            TrainingQuestionCheckpoint.Restart request = new TrainingQuestionCheckpoint.Restart(5, resumed.id());
            assertThatThrownBy(() -> questions.restartFirstQuestion(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_execution SET deadline_at=now()-interval '1 second' WHERE id=?", resumed.id());
            TrainingExecution restarted = questions.restartFirstQuestion(1, 11, UUID.randomUUID(), request);
            assertThat(restarted.retryOfExecutionId()).isNull();
            assertThat(restarted.result()).contains("sourceExecutionId");
            assertThat(restarted.deadlineAt()).isAfter(resumed.deadlineAt());
            cancellation.cancel(1, 11, restarted.id());
            assertThatThrownBy(() -> questions.restartFirstQuestion(1, 11, UUID.randomUUID(), request))
                    .hasMessage("INELIGIBLE");
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(resumed.id(), 5)))
                    .hasMessage("INELIGIBLE");
            addRevisionDraft(4, false);
            TrainingExecution substituted =
                    questions.confirmRevision(1, 11, UUID.randomUUID(), replacementConfirmation(11, 5, 1, 4));
            assertThat(substituted.retryOfExecutionId()).isNull();
            cancellation.cancel(1, 11, substituted.id());
            assertThatThrownBy(() -> context.getBean(TrainingRetry.class)
                            .retry(1, 11, UUID.randomUUID(), new TrainingRetry.Request(restarted.id(), 6)))
                    .hasMessage("INELIGIBLE");
            addRevisionDraft(5, true);
            assertThatThrownBy(() -> questions.confirmRevision(
                            1, 11, UUID.randomUUID(), new TrainingQuestionCheckpoint.RevisionConfirmation(6, 4, 5, 0)))
                    .hasMessage("INVALID_PLAN");
        }
    }

    @Test
    void unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart() throws Exception {
        seedTraining();
        jdbc.update(
                "UPDATE training_task SET status='PLAN_REVIEW',source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL WHERE id=11");
        UUID point = jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class);
        String candidate =
                """
                {"schemaVersion":2,"objective":"goal","modules":[{"existingModuleKey":null,"title":"module",
                "description":"scope","priority":"HIGH","targetDepth":"CONCEPT","points":[
                {"existingPointKey":null,"title":"point","objective":"goal","recommendedDifficulty":"D1","isKeyPoint":false}]}]}
                """;
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            plans.edit(
                    1,
                    11,
                    UUID.randomUUID(),
                    new TrainingPlanService.Revision(0, 1, 0),
                    candidate.replace(
                            "\"objective\":\"goal\",\"recommendedDifficulty",
                            "\"objective\":\"different goal\",\"recommendedDifficulty"));
            TrainingPlanService.View pending = plans.currentDraft(1, 11).orElseThrow();
            assertThat(pending.aggregate().points().getFirst().pointKey()).isNotEqualTo(point);
            assertThat(pending.identityOrigins())
                    .containsExactly(new TrainingPlanService.IdentityOrigin(point, 1, "point", "goal"));
        }
        try (AnnotationConfigApplicationContext context = repositoryContext()) {
            TrainingPlanService plans = context.getBean(TrainingPlanService.class);
            assertThat(plans.currentDraft(1, 11).orElseThrow().identityReview()).hasSize(1);
            plans.edit(1, 11, UUID.randomUUID(), new TrainingPlanService.Revision(1, 1, 1), candidate);
            TrainingPlanService.View restored = plans.currentDraft(1, 11).orElseThrow();
            assertThat(restored.aggregate().points().getFirst().pointKey()).isEqualTo(point);
            assertThat(restored.identityReview()).isEmpty();
        }
    }

    private void prepareRevisionTraining() {
        jdbc.update("UPDATE training_plan SET status='CONFIRMED',confirmed_at=now() WHERE task_id=11");
        addTurn(41, 1);
        jdbc.update("UPDATE training_task SET source_mode='GENERAL',knowledge_base_id=NULL,knowledge_base_name=NULL,"
                + "active_plan_version=1,current_module_id=21,current_point_id=31,current_turn_id=41,"
                + "last_interaction_sequence=1 WHERE id=11");
        jdbc.update("UPDATE training_turn SET actual_source_mode='GENERAL' WHERE id=41");
    }

    private TrainingQuestionCheckpoint.RevisionConfirmation replacementConfirmation(
            long task, long state, int activeVersion, int draftVersion) {
        UUID key = jdbc.queryForObject(
                "SELECT point_key FROM training_knowledge_point WHERE task_id=? AND plan_version=?",
                UUID.class,
                task,
                draftVersion);
        return new TrainingQuestionCheckpoint.RevisionConfirmation(
                state,
                activeVersion,
                draftVersion,
                0,
                List.of(new TrainingQuestionCheckpoint.IdentityDecision(key, null)));
    }

    private void addRevisionDraft(int version, boolean retainPoint) {
        jdbc.update(
                "INSERT INTO training_plan(task_id,version,status,objective) VALUES (11,?,'DRAFT','goal')", version);
        jdbc.update(
                """
                INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                SELECT ?,11,?,module_key,title,description,'HIGH','CONCEPT',0 FROM training_module WHERE id=21
                """,
                100L + version,
                version);
        UUID key = retainPoint
                ? jdbc.queryForObject("SELECT point_key FROM training_knowledge_point WHERE id=31", UUID.class)
                : UUID.randomUUID();
        jdbc.update(
                """
                INSERT INTO training_knowledge_point(id,task_id,plan_version,module_id,point_key,title,objective,
                    recommended_difficulty,sort_order) VALUES (?,11,?,?,?,'point','goal','D1',0)
                """,
                200L + version,
                version,
                100L + version,
                key);
        if (!retainPoint)
            jdbc.update(
                    "UPDATE training_knowledge_point SET title='Replacement', objective='Different training target' WHERE id=?",
                    200L + version);
    }

    private void awaitExecutionStatus(
            TrainingExecutionRepository executions, long id, TrainingExecutionStatus expected) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(18))
                .untilAsserted(() -> {
                    TrainingExecution current = executions.findExecution(1, id).orElseThrow();
                    assertThat(current.status())
                            .as("Execution %s error %s", id, current.errorCode())
                            .isEqualTo(expected);
                });
    }

    private void awaitPlanningFailure(TrainingExecutionRepository executions, long id, String code) {
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(15))
                .untilAsserted(() -> {
                    TrainingExecution row = executions.findExecution(1, id).orElseThrow();
                    assertThat(row.status()).isEqualTo(TrainingExecutionStatus.FAILED);
                    assertThat(row.errorCode()).isEqualTo(code);
                });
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

            // 未知 Step 即使使用宽松领取谓词也不能被新领取；旧 RUNNING 行仍按固定期限收敛。
            addExecution(41, 12, "PENDING");
            jdbc.update(
                    "UPDATE training_execution SET action='GENERATE_PLAN',current_step='UNIMPLEMENTED' WHERE id=41");
            context.getBean(TrainingPendingScan.class).scan();
            assertThat(context.getBean(TrainingPendingQueue.class).claim(41, TEST_NODE_SUPPORT))
                    .isEmpty();
            jdbc.update(
                    "UPDATE training_execution SET status='RUNNING',run_version=1,started_at=clock_timestamp(),run_deadline_at=clock_timestamp()-interval '1 second' WHERE id=41");
            context.getBean(TrainingMaintenanceScan.class).scan();
            TrainingExecution unchanged = executions.findExecution(1, 41L).orElseThrow();
            assertThat(unchanged.status()).isEqualTo(TrainingExecutionStatus.RUNNING);
            assertThat(unchanged.runVersion()).isOne();
            assertThat(unchanged.recoveryCount()).isZero();
            jdbc.update(
                    "UPDATE training_execution SET deadline_at=clock_timestamp()-interval '1 second',run_deadline_at=clock_timestamp()-interval '2 second' WHERE id=41");
            context.getBean(TrainingMaintenanceScan.class).scan();
            assertThat(executions.findExecution(1, 41L).orElseThrow().status())
                    .isEqualTo(TrainingExecutionStatus.FAILED);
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
            jdbc.update("UPDATE training_task SET outcome_version=5 WHERE id=11");
            assertThatThrownBy(() -> reports.admit(1, 11, requestId, restart)).hasMessage("INELIGIBLE");
            jdbc.update("UPDATE training_task SET outcome_version=4 WHERE id=11");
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
                    4L,
                    "EARLY_FINISH",
                    "FULL",
                    new tools.jackson.databind.json.JsonMapper()
                            .readTree(next.result())
                            .path("reportStatistics")
                            .toString(),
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
                            saved -> assertThat(saved.sourceOutcomeVersion()).isEqualTo(4L));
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
            TrainingExecution first = TrainingInternalAssembly.accept(
                            admission, 1, UUID.randomUUID(), answerCommand(TrainingAdmission.Action.FREE_TEXT, 51, 0))
                    .execution();
            cancellation.cancel(1, 11, first.id());
            TrainingExecution latest = TrainingInternalAssembly.accept(
                            admission,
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
                INSERT INTO training_module(id,task_id,plan_version,module_key,title,description,priority,target_depth,sort_order)
                VALUES (21,11,1,?,'module','scope','priority','depth',1)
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
        configuration.addMapper(com.lnjecit.knowledge.assistant.auth.mapper.UserMapper.class);
        configuration.addMapper(com.lnjecit.knowledge.assistant.memory.mapper.UserMemoryMapper.class);
        for (String resource : List.of(
                "mapper/training/TrainingTaskMapper.xml",
                "mapper/training/TrainingPlanMapper.xml",
                "mapper/training/TrainingModuleMapper.xml",
                "mapper/training/TrainingKnowledgePointMapper.xml",
                "mapper/training/TrainingTurnMapper.xml",
                "mapper/training/TrainingExecutionMapper.xml",
                "mapper/training/TrainingMasteryMapper.xml",
                "mapper/training/TrainingReportMapper.xml",
                "mapper/knowledge/KnowledgeBaseMapper.xml",
                "mapper/memory/UserMemoryEmbeddingMapper.xml",
                "mapper/retrieval/snapshot/PublishedVersionSnapshotMapper.xml",
                "mapper/retrieval/vector/VectorSearchMapper.xml",
                "mapper/retrieval/keyword/KeywordChunkMapper.xml")) {
            try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resource)) {
                new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
        return new MybatisSqlSessionFactoryBuilder().build(configuration);
    }
}
