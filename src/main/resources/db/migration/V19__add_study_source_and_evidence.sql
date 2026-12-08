ALTER TABLE study_task
    ADD COLUMN source_mode TEXT NOT NULL DEFAULT 'LOCAL',
    ALTER COLUMN knowledge_base_id DROP NOT NULL,
    ALTER COLUMN knowledge_base_name DROP NOT NULL,
    ADD CONSTRAINT chk_study_task_source_scope CHECK (
        ((source_mode = 'LOCAL' OR (source_mode = 'HYBRID' AND exploration_mode = 'DYNAMIC'))
            AND knowledge_base_id IS NOT NULL AND knowledge_base_id > 0 AND knowledge_base_name IS NOT NULL)
        OR (source_mode = 'WEB' AND exploration_mode = 'DYNAMIC'
            AND knowledge_base_id IS NULL AND knowledge_base_name IS NULL)
    );

ALTER TABLE study_task_result
    ADD COLUMN evidence JSONB,
    ADD CONSTRAINT chk_study_task_result_evidence CHECK (
        (schema_version <> 1 OR evidence IS NULL)
        AND (schema_version <> 2 OR (evidence IS NOT NULL AND jsonb_typeof(evidence) = 'array'))
    );

COMMENT ON COLUMN study_task.source_mode IS '任务来源模式，支持 LOCAL、WEB、HYBRID，默认 LOCAL。';
COMMENT ON COLUMN study_task.knowledge_base_id IS 'LOCAL 和 HYBRID 关联的知识库 ID，WEB 为空。';
COMMENT ON COLUMN study_task.knowledge_base_name IS 'LOCAL 和 HYBRID 创建时的知识库名称快照，WEB 为空。';
COMMENT ON COLUMN study_task_result.evidence IS 'V2 证据快照 JSON 数组，V1 为 SQL NULL。';
