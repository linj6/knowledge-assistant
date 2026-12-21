package com.lnjecit.knowledge.assistant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import com.lnjecit.knowledge.assistant.memory.service.MemoryService;
import javax.sql.DataSource;
import org.apache.ibatis.annotations.Mapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class MybatisCompatibilityTests {
    @Container
    final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
                            "pgvector/pgvector:0.8.0-pg17@sha256:40b404964359299eefdd5f8518facf1886c562848cf4de13b6eaf91cb70c2b87")
                    .asCompatibleSubstituteFor("postgres"))
            .withImagePullPolicy(image -> false);

    @Test
    void memoryRecallReadsOnlyLatestEnabledOwnedRowsInStableOrder() {
        SpringApplication application = new SpringApplication(KnowledgeAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false")) {
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute(
                    """
                    INSERT INTO app_user(id, username, password_hash, status, memory_enabled)
                    VALUES (1, 'recall-owner', 'test-only', 'ACTIVE', true),
                           (2, 'recall-other', 'test-only', 'ACTIVE', true)
                    """);
            jdbc.execute(
                    """
                    INSERT INTO user_memory(id, user_id, type, content, source_type, enabled, updated_at, embedding_status)
                    VALUES (10, 1, 'BACKGROUND', 'first', 'MANUAL', true, '2025-02-01T00:00:00Z', 'NOT_REQUIRED'),
                           (11, 1, 'BACKGROUND', 'second', 'MANUAL', true, '2025-02-01T00:00:00Z', 'NOT_REQUIRED'),
                           (12, 1, 'BACKGROUND', 'disabled', 'MANUAL', false, '2025-03-01T00:00:00Z', 'NOT_REQUIRED'),
                           (13, 2, 'BACKGROUND', 'other user', 'MANUAL', true, '2025-03-01T00:00:00Z', 'NOT_REQUIRED'),
                           (14, 1, 'BACKGROUND', 'older', 'MANUAL', true, '2025-01-01T00:00:00Z', 'NOT_REQUIRED')
                    """);

            MemoryRecallService recall = context.getBean(MemoryRecallService.class);
            MemoryService management = context.getBean(MemoryService.class);
            assertThat(recall.recall(1, "Java")).extracting(RecalledMemory::id).containsExactly(11L, 10L, 14L);

            management.update(1, 14, MemoryType.LEARNING_GOAL, "updated", " java ", true);
            assertThat(recall.recall(1, "Java").getFirst())
                    .isEqualTo(new RecalledMemory(14, MemoryType.LEARNING_GOAL, "updated"));
            management.update(1, 14, MemoryType.LEARNING_GOAL, "updated", " java ", false);
            management.delete(1, 10);
            assertThat(recall.recall(1, "Java")).extracting(RecalledMemory::id).containsExactly(11L);
        }
    }

    @TableName("compatibility_probe")
    public static class Probe {
        @TableId(type = IdType.ASSIGN_ID)
        public Long id;

        public String content;
    }

    @Mapper
    public interface ProbeMapper extends BaseMapper<Probe> {}

    @Test
    void crudBindingSnowflakeAndRollback() {
        SpringApplication application = new SpringApplication(KnowledgeAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false")) {
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute("CREATE TABLE compatibility_probe(id BIGINT PRIMARY KEY, content TEXT NOT NULL)");
            assertThat(context.getBean(org.flywaydb.core.Flyway.class).migrate().migrationsExecuted)
                    .isZero();
            // 成功记录必须覆盖当前 V1～V22。
            assertThat(jdbc.queryForList(
                            "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                            String.class))
                    .containsExactly(
                            "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17",
                            "18", "19", "20", "21", "22", "23");
            // 外键覆盖会话、消息、用户记忆、问答 Trace 和专题学习。
            assertThat(jdbc.queryForList(
                            """
                            SELECT k.conname FROM pg_constraint k JOIN pg_class r ON r.oid = k.conrelid
                            WHERE k.contype='f' AND k.connamespace='public'::regnamespace
                              AND left(r.relname, 9) <> 'training_'
                            """,
                            String.class))
                    .containsExactlyInAnyOrder(
                            "chat_conversation_owner_user_id_fkey",
                            "chat_conversation_knowledge_base_id_fkey",
                            "chat_message_conversation_id_fkey",
                            "user_memory_user_id_fkey",
                            "rag_trace_assistant_message_id_fkey",
                            "study_task_owner_user_id_fkey",
                            "study_task_knowledge_base_id_fkey",
                            "study_task_result_task_id_fkey");
            jdbc.execute(
                    "INSERT INTO app_user(id,username,password_hash,status) VALUES (1,'compat-owner','test-only','ACTIVE')");
            jdbc.execute("INSERT INTO knowledge_base(id,name,owner_user_id) VALUES (1,'测试',1),(2,'跨库',1)");
            jdbc.execute(
                    "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES (1,1,'a','hash','key'),(2,2,'a','hash','key')");
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> jdbc.execute(
                                    "INSERT INTO document(id,knowledge_base_id,filename,content_hash,object_key) VALUES (3,1,'a','hash','key')"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            jdbc.execute("INSERT INTO document_index_version(id,document_id,chunking_config) VALUES (1,1,'{}')");
            String vector = "[" + "0,".repeat(1023) + "1]";
            jdbc.update(
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end,embedding) VALUES (1,1,1,1,0,'中文😀',0,3,?::vector)",
                    vector);
            assertThat(jdbc.queryForObject(
                            "SELECT vector_dims(embedding) FROM document_chunk WHERE id=1", Integer.class))
                    .isEqualTo(1024);
            for (String sql : java.util.List.of(
                    "UPDATE document_chunk SET embedding='[1,2,3]' WHERE id=1",
                    "UPDATE document_chunk SET source_start=-1 WHERE id=1",
                    "UPDATE document_chunk SET source_end=0 WHERE id=1",
                    "UPDATE document_index_version SET status='UNKNOWN' WHERE id=1",
                    "UPDATE document_import_task SET status='UNKNOWN'",
                    "INSERT INTO document_chunk(id,knowledge_base_id,document_id,index_version_id,chunk_order,content,source_start,source_end) VALUES (2,1,1,1,0,'重复',0,2)")) {
                if (!sql.startsWith("UPDATE document_import_task")) {
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.execute(sql))
                            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
                }
            }
            jdbc.execute("INSERT INTO document_import_task(id,document_id,index_version_id) VALUES (1,1,1)");
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> jdbc.execute("UPDATE document_import_task SET status='UNKNOWN' WHERE id=1"))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            // 负面边界：无外键时数据库接受错误归属，后续业务事务必须拒绝这些写入。
            jdbc.execute("UPDATE document SET knowledge_base_id=999,active_version_id=999 WHERE id=1");
            jdbc.execute("UPDATE document_index_version SET document_id=999 WHERE id=1");
            assertThat(jdbc.queryForObject("SELECT document_id FROM document_index_version WHERE id=1", Long.class))
                    .isEqualTo(999L);
            for (String table : java.util.List.of(
                    "knowledge_base", "document", "document_index_version", "document_chunk", "document_import_task")) {
                assertThat(jdbc.queryForObject(
                                "SELECT format_type(atttypid,atttypmod) FROM pg_attribute WHERE attrelid=?::regclass AND attname='id'",
                                String.class,
                                table))
                        .isEqualTo("bigint");
            }
            assertThat(jdbc.queryForObject(
                            "SELECT format_type(atttypid,atttypmod) FROM pg_attribute WHERE attrelid='document_chunk'::regclass AND attname='embedding'",
                            String.class))
                    .isEqualTo("vector(1024)");
            com.lnjecit.knowledge.assistant.knowledge.mapper.KnowledgeBaseMapper bases =
                    context.getBean(com.lnjecit.knowledge.assistant.knowledge.mapper.KnowledgeBaseMapper.class);
            com.lnjecit.knowledge.assistant.knowledge.entity.KnowledgeBase base =
                    new com.lnjecit.knowledge.assistant.knowledge.entity.KnowledgeBase();
            base.setName("模型持久化");
            base.setOwnerUserId(1L);
            base.setCreatedAt(java.time.Instant.parse("2026-11-08T00:00:00Z"));
            assertThat(bases.insert(base)).isEqualTo(1);
            assertThat(base.getId()).isPositive();
            assertThat(bases.selectById(base.getId()).getCreatedAt()).isEqualTo(base.getCreatedAt());
            // 检查 V3 覆盖五表及当时的业务列；V5 的 version 在下方单独验证，V11 的管理字段由迁移测试覆盖。
            for (String table : java.util.List.of(
                    "knowledge_base", "document", "document_index_version", "document_chunk", "document_import_task")) {
                assertThat(jdbc.queryForObject("SELECT obj_description(?::regclass, 'pg_class')", String.class, table))
                        .isNotBlank();
                assertThat(jdbc.queryForList(
                                "SELECT col_description(attrelid,attnum) FROM pg_attribute WHERE attrelid=?::regclass AND attnum>0 AND NOT attisdropped AND NOT (attrelid='document_chunk'::regclass AND attname='version') AND NOT (attrelid='knowledge_base'::regclass AND attname IN ('updated_at', 'deleted_at')) AND NOT (attrelid='document'::regclass AND attname='deleted_at')",
                                String.class,
                                table))
                        .allSatisfy(comment -> assertThat(comment).isNotBlank());
            }
            assertThat(jdbc.queryForObject(
                            "SELECT data_type='integer' AND is_nullable='NO' AND column_default='0' FROM information_schema.columns WHERE table_schema='public' AND table_name='document_chunk' AND column_name='version'",
                            Boolean.class))
                    .isTrue();
            com.lnjecit.knowledge.assistant.document.mapper.DocumentChunkMapper chunks =
                    context.getBean(com.lnjecit.knowledge.assistant.document.mapper.DocumentChunkMapper.class);
            com.lnjecit.knowledge.assistant.document.entity.DocumentChunk chunk =
                    new com.lnjecit.knowledge.assistant.document.entity.DocumentChunk();
            chunk.setKnowledgeBaseId(1L);
            chunk.setDocumentId(1L);
            chunk.setIndexVersionId(1L);
            chunk.setChunkOrder(10);
            chunk.setContent("向量映射");
            chunk.setSourceStart(0);
            chunk.setSourceEnd(4);
            chunk.setEmbedding(vector);
            assertThat(chunks.insert(chunk)).isEqualTo(1);
            assertThat(chunk.getId()).isPositive();
            assertThat(chunks.selectById(chunk.getId()).getEmbedding()).isEqualTo(vector);
            TransactionTemplate entityTransaction =
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            entityTransaction.executeWithoutResult(status -> {
                base.setName("回滚更新");
                bases.updateById(base);
                status.setRollbackOnly();
            });
            assertThat(bases.selectById(base.getId()).getName()).isEqualTo("模型持久化");
            ProbeMapper mapper = context.getBean(ProbeMapper.class);
            Probe probe = new Probe();
            probe.content = "中文😀 ' OR 1=1 --";
            // ID 由应用端 MyBatis-Plus Snowflake 生成，数据库没有默认序列。
            assertThat(mapper.insert(probe)).isEqualTo(1);
            assertThat(probe.id).isPositive();
            assertThat(mapper.selectById(probe.id).content).isEqualTo(probe.content);
            probe.content = "更新";
            assertThat(mapper.updateById(probe)).isEqualTo(1);
            assertThat(mapper.selectById(probe.id).content).isEqualTo("更新");
            TransactionTemplate transaction =
                    new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            Probe rolledBack = new Probe();
            rolledBack.content = "回滚";
            transaction.executeWithoutResult(status -> {
                mapper.insert(rolledBack);
                status.setRollbackOnly();
            });
            assertThat(mapper.selectById(rolledBack.id)).isNull();
            assertThat(mapper.deleteById(probe.id)).isEqualTo(1);
            assertThat(mapper.selectById(probe.id)).isNull();
        }
        // 再次启动使用同一数据库，不重复迁移。
        try (ConfigurableApplicationContext restarted = application.run(
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false")) {
            assertThat(restarted.getBean(org.flywaydb.core.Flyway.class).migrate().migrationsExecuted)
                    .isZero();
        }
    }
}
