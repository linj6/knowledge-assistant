CREATE TABLE study_task (
    id BIGINT PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES app_user(id),
    knowledge_base_id BIGINT NOT NULL REFERENCES knowledge_base(id),
    knowledge_base_name TEXT NOT NULL,
    topic TEXT NOT NULL,
    learning_goal TEXT,
    exploration_mode TEXT NOT NULL DEFAULT 'FIXED',
    status TEXT NOT NULL DEFAULT 'PENDING',
    current_stage TEXT,
    progress JSONB NOT NULL DEFAULT '{}'::jsonb,
    error_code VARCHAR(64),
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    cancel_requested_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_study_task_topic CHECK (btrim(topic) <> ''),
    CONSTRAINT chk_study_task_exploration_mode CHECK (exploration_mode IN ('FIXED', 'DYNAMIC')),
    CONSTRAINT chk_study_task_status CHECK (status IN (
        'PENDING', 'RUNNING', 'CANCEL_REQUESTED',
        'SUCCESS', 'PARTIAL', 'INSUFFICIENT_EVIDENCE', 'FAILED', 'CANCELLED'
    )),
    CONSTRAINT chk_study_task_current_stage CHECK (current_stage IN (
        'PLANNING', 'EXPLORING', 'OUTLINING', 'GENERATING', 'VALIDATING'
    )),
    CONSTRAINT chk_study_task_progress_object CHECK (jsonb_typeof(progress) = 'object')
);

CREATE INDEX idx_study_task_owner_created
    ON study_task (owner_user_id, created_at DESC, id DESC);
CREATE INDEX idx_study_task_knowledge_base_status
    ON study_task (knowledge_base_id, status);

-- 未开始的任务按创建时间扫描，已开始的任务按实际开始时间扫描。
CREATE INDEX idx_study_task_active_timeout
    ON study_task (COALESCE(started_at, created_at), id)
    WHERE status IN ('PENDING', 'RUNNING', 'CANCEL_REQUESTED');

CREATE TABLE study_task_result (
    task_id BIGINT PRIMARY KEY REFERENCES study_task(id) ON DELETE CASCADE,
    schema_version INTEGER NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    report JSONB,
    trace JSONB
);
