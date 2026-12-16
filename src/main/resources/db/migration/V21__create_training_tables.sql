CREATE TABLE training_task (
    id bigint PRIMARY KEY,
    owner_user_id bigint NOT NULL REFERENCES app_user(id),
    topic text NOT NULL,
    training_goal text,
    initial_knowledge_level text NOT NULL DEFAULT 'AUTO' CHECK (initial_knowledge_level IN ('AUTO','BEGINNER','INTERMEDIATE','ADVANCED')),
    supplemental_requirements text,
    initial_difficulty text CHECK (initial_difficulty ~ '[^[:space:]]'),
    source_mode text NOT NULL CHECK (source_mode IN ('GENERAL','LOCAL')),
    knowledge_base_id bigint REFERENCES knowledge_base(id),
    knowledge_base_name text,
    status text NOT NULL CHECK (status IN ('PLANNING', 'PLAN_REVIEW', 'TRAINING', 'PAUSED', 'FINISHING', 'COMPLETED', 'CANCELLED')),
    active_plan_version integer,
    current_module_id bigint,
    current_point_id bigint,
    current_turn_id bigint,
    state_version bigint NOT NULL DEFAULT 0 CHECK (state_version >= 0),
    create_request_id uuid NOT NULL,
    create_request_fingerprint text NOT NULL,
    target_mastery_level text NOT NULL DEFAULT 'GOOD' CHECK (target_mastery_level IN ('WEAK','PARTIAL','GOOD','PROFICIENT')),
    completion_reason text CHECK (completion_reason IN ('NORMAL','EARLY_FINISH')),
    outcome_version bigint NOT NULL DEFAULT 0 CHECK (outcome_version >= 0),
    last_interaction_sequence bigint NOT NULL DEFAULT 0 CHECK (last_interaction_sequence >= 0),
    context_summary jsonb CHECK ((jsonb_typeof(context_summary) = 'object' AND jsonb_typeof(context_summary->'schemaVersion') = 'number') IS TRUE OR context_summary IS NULL),
    budget jsonb NOT NULL CHECK ((jsonb_typeof(budget) = 'object' AND jsonb_typeof(budget->'schemaVersion') = 'number') IS TRUE),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at timestamptz,
    UNIQUE (id, owner_user_id),
    UNIQUE (owner_user_id, create_request_id),
    CHECK ((source_mode = 'LOCAL') = (knowledge_base_id IS NOT NULL) AND (source_mode = 'LOCAL') = (knowledge_base_name IS NOT NULL)),
    CHECK (current_module_id IS NULL OR active_plan_version IS NOT NULL),
    CHECK (current_point_id IS NULL OR current_module_id IS NOT NULL),
    CHECK (current_turn_id IS NULL OR current_point_id IS NOT NULL)
);

CREATE TABLE training_plan (
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    version integer NOT NULL CHECK (version > 0),
    schema_version integer NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    status text NOT NULL CHECK (status IN ('DRAFT', 'CONFIRMED', 'REJECTED')),
    draft_revision bigint NOT NULL DEFAULT 0 CHECK (draft_revision >= 0),
    objective text NOT NULL,
    change_reason text,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    confirmed_at timestamptz,
    PRIMARY KEY (task_id, version),
    CHECK ((status = 'CONFIRMED') = (confirmed_at IS NOT NULL))
);

CREATE TABLE training_module (
    id bigint PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    plan_version integer NOT NULL,
    module_key uuid NOT NULL,
    title text NOT NULL,
    description text,
    priority text CHECK (priority ~ '[^[:space:]]'),
    target_depth text CHECK (target_depth ~ '[^[:space:]]'),
    sort_order integer NOT NULL CHECK (sort_order >= 0),
    UNIQUE (task_id, plan_version, id),
    UNIQUE (task_id, plan_version, module_key),
    UNIQUE (task_id, plan_version, sort_order),
    FOREIGN KEY (task_id, plan_version) REFERENCES training_plan(task_id, version)
);

CREATE TABLE training_knowledge_point (
    id bigint PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    plan_version integer NOT NULL,
    module_id bigint NOT NULL,
    point_key uuid NOT NULL,
    title text NOT NULL,
    objective text NOT NULL,
    recommended_difficulty text NOT NULL,
    sort_order integer NOT NULL CHECK (sort_order >= 0),
    UNIQUE (task_id, plan_version, point_key),
    UNIQUE (task_id, plan_version, module_id, id),
    UNIQUE (task_id, plan_version, module_id, id, point_key),
    UNIQUE (task_id, plan_version, module_id, sort_order),
    FOREIGN KEY (task_id, plan_version, module_id) REFERENCES training_module(task_id, plan_version, id)
);

CREATE TABLE training_turn (
    id bigint PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    sequence bigint NOT NULL CHECK (sequence > 0),
    plan_version integer NOT NULL,
    module_id bigint NOT NULL,
    point_id bigint NOT NULL,
    point_key uuid NOT NULL,
    parent_turn_id bigint,
    retry_of_turn_id bigint,
    status text NOT NULL CHECK (status IN ('WAITING_ANSWER', 'ANSWERED', 'ASSESSED', 'SKIPPED', 'CLOSED')),
    schema_version integer NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    actual_source_mode text NOT NULL CHECK (actual_source_mode IN ('GENERAL', 'LOCAL')),
    question jsonb NOT NULL CHECK ((jsonb_typeof(question) = 'object' AND jsonb_typeof(question->'schemaVersion') = 'number') IS TRUE),
    user_answer text,
    answer_execution_id bigint,
    answer_snapshot jsonb CHECK ((jsonb_typeof(answer_snapshot) = 'object' AND jsonb_typeof(answer_snapshot->'schemaVersion') = 'number') IS TRUE OR answer_snapshot IS NULL),
    assessment jsonb CHECK ((jsonb_typeof(assessment) = 'object' AND jsonb_typeof(assessment->'schemaVersion') = 'number') IS TRUE OR assessment IS NULL),
    feedback jsonb CHECK ((jsonb_typeof(feedback) = 'object' AND jsonb_typeof(feedback->'schemaVersion') = 'number') IS TRUE OR feedback IS NULL),
    evidence jsonb CHECK ((jsonb_typeof(evidence) = 'object' AND jsonb_typeof(evidence->'schemaVersion') = 'number') IS TRUE OR evidence IS NULL),
    question_interaction_sequence bigint NOT NULL CHECK (question_interaction_sequence > 0),
    answer_interaction_sequence bigint,
    last_interaction_sequence bigint NOT NULL CHECK (last_interaction_sequence > 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    answered_at timestamptz,
    completed_at timestamptz,
    UNIQUE (task_id, id),
    UNIQUE (task_id, sequence),
    UNIQUE (task_id, point_key, id),
    UNIQUE (task_id, plan_version, module_id, point_id, id),
    FOREIGN KEY (task_id, plan_version, module_id, point_id, point_key) REFERENCES training_knowledge_point(task_id, plan_version, module_id, id, point_key),
    FOREIGN KEY (task_id, point_key, parent_turn_id) REFERENCES training_turn(task_id, point_key, id),
    FOREIGN KEY (task_id, point_key, retry_of_turn_id) REFERENCES training_turn(task_id, point_key, id),
    CHECK (parent_turn_id <> id AND retry_of_turn_id <> id),
    CHECK (num_nonnulls(user_answer, answer_execution_id, answer_snapshot, answer_interaction_sequence, answered_at) IN (0, 5)),
    CHECK (status NOT IN ('ANSWERED','ASSESSED') OR answer_execution_id IS NOT NULL),
    CHECK (last_interaction_sequence >= question_interaction_sequence),
    CHECK (answer_interaction_sequence > question_interaction_sequence AND answer_interaction_sequence <= last_interaction_sequence)
);

CREATE TABLE training_execution (
    id bigint PRIMARY KEY,
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    owner_user_id bigint NOT NULL,
    turn_id bigint,
    request_id uuid NOT NULL,
    request_fingerprint text NOT NULL,
    action text NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'CANCEL_REQUESTED', 'SUCCESS', 'FAILED', 'CANCELLED')),
    expected_state_version bigint NOT NULL CHECK (expected_state_version >= 0),
    current_step text NOT NULL,
    run_version bigint NOT NULL DEFAULT 0 CHECK (run_version >= 0),
    retry_of_execution_id bigint,
    actual_source_mode text CHECK (actual_source_mode IN ('GENERAL','LOCAL')),
    input jsonb NOT NULL CHECK ((jsonb_typeof(input) = 'object' AND jsonb_typeof(input->'schemaVersion') = 'number') IS TRUE),
    result jsonb CHECK ((jsonb_typeof(result) = 'object' AND jsonb_typeof(result->'schemaVersion') = 'number') IS TRUE OR result IS NULL),
    model_usage jsonb CHECK ((jsonb_typeof(model_usage) = 'object' AND jsonb_typeof(model_usage->'schemaVersion') = 'number') IS TRUE OR model_usage IS NULL),
    budget jsonb NOT NULL CHECK ((jsonb_typeof(budget) = 'object' AND jsonb_typeof(budget->'schemaVersion') = 'number') IS TRUE),
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    recovery_count integer NOT NULL DEFAULT 0 CHECK (recovery_count >= 0),
    deadline_at timestamptz NOT NULL,
    run_deadline_at timestamptz,
    cancel_requested_at timestamptz,
    error_code text,
    error_message text,
    input_interaction_sequence bigint,
    first_interaction_sequence bigint,
    last_interaction_sequence bigint,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at timestamptz,
    finished_at timestamptz,
    UNIQUE (task_id, id),
    UNIQUE (task_id, request_id),
    FOREIGN KEY (task_id, owner_user_id) REFERENCES training_task(id, owner_user_id),
    FOREIGN KEY (task_id, turn_id) REFERENCES training_turn(task_id, id),
    FOREIGN KEY (task_id, retry_of_execution_id) REFERENCES training_execution(task_id, id),
    CHECK (retry_of_execution_id <> id),
    CHECK (run_deadline_at <= deadline_at),
    CHECK ((first_interaction_sequence IS NULL) = (last_interaction_sequence IS NULL)),
    CHECK (first_interaction_sequence > 0 AND first_interaction_sequence <= last_interaction_sequence),
    CHECK (input_interaction_sequence IS NULL OR (first_interaction_sequence IS NOT NULL AND input_interaction_sequence BETWEEN first_interaction_sequence AND last_interaction_sequence))
);

CREATE TABLE training_mastery (
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    point_key uuid NOT NULL,
    training_status text NOT NULL DEFAULT 'NOT_STARTED' CHECK (training_status IN ('NOT_STARTED','IN_PROGRESS','COMPLETED','SKIPPED')),
    mastery_level text NOT NULL DEFAULT 'UNASSESSED' CHECK (mastery_level IN ('UNASSESSED','WEAK','PARTIAL','GOOD','PROFICIENT')),
    assessment_count bigint NOT NULL DEFAULT 0 CHECK (assessment_count >= 0),
    additional_assessment_allowance bigint NOT NULL DEFAULT 0 CHECK (additional_assessment_allowance >= 0),
    latest_assessment_turn_id bigint,
    latest_assessment_revision_id uuid,
    effective_basis jsonb NOT NULL CHECK ((jsonb_typeof(effective_basis) = 'object' AND jsonb_typeof(effective_basis->'schemaVersion') = 'number') IS TRUE),
    strengths jsonb NOT NULL CHECK ((jsonb_typeof(strengths) = 'object' AND jsonb_typeof(strengths->'schemaVersion') = 'number') IS TRUE),
    weaknesses jsonb NOT NULL CHECK ((jsonb_typeof(weaknesses) = 'object' AND jsonb_typeof(weaknesses->'schemaVersion') = 'number') IS TRUE),
    assessment_summary text,
    first_trained_at timestamptz,
    last_assessed_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (task_id, point_key),
    FOREIGN KEY (task_id, point_key, latest_assessment_turn_id) REFERENCES training_turn(task_id, point_key, id),
    CHECK ((latest_assessment_turn_id IS NULL) = (latest_assessment_revision_id IS NULL))
);

CREATE TABLE training_report (
    task_id bigint NOT NULL REFERENCES training_task(id) ON DELETE CASCADE,
    schema_version integer NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    plan_version integer NOT NULL,
    source_outcome_version bigint NOT NULL CHECK (source_outcome_version >= 0),
    completion_reason text NOT NULL CHECK (completion_reason IN ('NORMAL', 'EARLY_FINISH')),
    report_quality text NOT NULL CHECK (report_quality IN ('FULL', 'DEGRADED')),
    statistics jsonb NOT NULL CHECK ((jsonb_typeof(statistics) = 'object' AND jsonb_typeof(statistics->'schemaVersion') = 'number') IS TRUE),
    content jsonb NOT NULL CHECK ((jsonb_typeof(content) = 'object' AND jsonb_typeof(content->'schemaVersion') = 'number') IS TRUE),
    degradation_reason text,
    generated_at timestamptz NOT NULL,
    PRIMARY KEY (task_id),
    FOREIGN KEY (task_id, plan_version) REFERENCES training_plan(task_id, version),
    CHECK (report_quality <> 'DEGRADED' OR nullif(btrim(degradation_reason), '') IS NOT NULL)
);

ALTER TABLE training_task
    ADD FOREIGN KEY (id, active_plan_version) REFERENCES training_plan(task_id, version) DEFERRABLE,
    ADD FOREIGN KEY (id, active_plan_version, current_module_id)
        REFERENCES training_module(task_id, plan_version, id) DEFERRABLE,
    ADD FOREIGN KEY (id, active_plan_version, current_module_id, current_point_id)
        REFERENCES training_knowledge_point(task_id, plan_version, module_id, id) DEFERRABLE,
    ADD FOREIGN KEY (id, active_plan_version, current_module_id, current_point_id, current_turn_id)
        REFERENCES training_turn(task_id, plan_version, module_id, point_id, id) DEFERRABLE;

ALTER TABLE training_turn ADD FOREIGN KEY (task_id, answer_execution_id)
    REFERENCES training_execution(task_id, id) DEFERRABLE;

CREATE INDEX training_task_owner_history_idx ON training_task(owner_user_id, updated_at DESC, id DESC);
CREATE INDEX training_task_local_status_idx ON training_task(knowledge_base_id, status, id)
    WHERE knowledge_base_id IS NOT NULL;
CREATE INDEX training_turn_point_history_idx ON training_turn(task_id, point_key, sequence);
CREATE UNIQUE INDEX training_turn_answer_execution_uq ON training_turn(task_id, answer_execution_id)
    WHERE answer_execution_id IS NOT NULL;
CREATE INDEX training_turn_formal_assessment_idx ON training_turn(task_id, point_key)
    WHERE answer_execution_id IS NOT NULL;
CREATE INDEX training_turn_interaction_idx ON training_turn(task_id, last_interaction_sequence);
CREATE INDEX training_execution_interaction_idx ON training_execution(task_id, last_interaction_sequence)
    WHERE last_interaction_sequence IS NOT NULL;
CREATE UNIQUE INDEX training_execution_active_task_uq ON training_execution(task_id)
    WHERE status IN ('PENDING', 'RUNNING', 'CANCEL_REQUESTED');
CREATE INDEX training_execution_active_owner_idx ON training_execution(owner_user_id)
    WHERE status IN ('PENDING', 'RUNNING', 'CANCEL_REQUESTED');
CREATE INDEX training_execution_history_idx ON training_execution(task_id, created_at, id);
CREATE INDEX training_execution_pending_idx ON training_execution(created_at, id) WHERE status = 'PENDING';
CREATE INDEX training_execution_recovery_idx ON training_execution(run_deadline_at, id)
    WHERE status IN ('RUNNING', 'CANCEL_REQUESTED') AND run_deadline_at IS NOT NULL;

COMMENT ON COLUMN training_task.last_interaction_sequence IS '任务内已分配的最大交互序号';
COMMENT ON COLUMN training_turn.answer_execution_id IS '首次受理正式作答的执行，评估失效后仍保留';
COMMENT ON COLUMN training_turn.assessment IS '版本化评估修订及当前有效修订身份';
COMMENT ON COLUMN training_execution.deadline_at IS '逻辑执行累计时间硬边界';
COMMENT ON COLUMN training_execution.run_deadline_at IS '当前执行代次的固定截止时间';
COMMENT ON COLUMN training_execution.input IS '原始命令与前置条件，提交续步时保持原值';
COMMENT ON COLUMN training_report.source_outcome_version IS '报告固定的来源成果版本';

COMMENT ON TABLE training_task IS '训练任务';

COMMENT ON TABLE training_plan IS '计划版本';

COMMENT ON TABLE training_module IS '计划模块快照';

COMMENT ON TABLE training_knowledge_point IS '计划知识点快照';

COMMENT ON TABLE training_turn IS '问题及正式答题轮次';

COMMENT ON TABLE training_execution IS '有限训练执行';

COMMENT ON TABLE training_mastery IS '稳定知识点训练成果';

COMMENT ON TABLE training_report IS '当前训练报告';
