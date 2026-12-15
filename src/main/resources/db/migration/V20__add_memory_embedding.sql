ALTER TABLE user_memory
    ADD COLUMN embedding vector(1024),
    ADD COLUMN embedding_status VARCHAR(16),
    ADD COLUMN embedding_model VARCHAR,
    ADD COLUMN embedding_updated_at TIMESTAMPTZ,
    ADD COLUMN embedding_revision BIGINT NOT NULL DEFAULT 0;

UPDATE user_memory
SET embedding_status = CASE WHEN type IN ('BACKGROUND', 'ANSWER_PREFERENCE')
    THEN 'NOT_REQUIRED' ELSE 'PENDING' END;

UPDATE app_user SET memory_enabled = FALSE WHERE memory_enabled;

ALTER TABLE user_memory
    ALTER COLUMN embedding_status SET NOT NULL,
    ADD CONSTRAINT ck_user_memory_embedding_scope CHECK (
        (type IN ('BACKGROUND', 'ANSWER_PREFERENCE') AND embedding_status = 'NOT_REQUIRED')
        OR (type NOT IN ('BACKGROUND', 'ANSWER_PREFERENCE') AND embedding_status IN ('PENDING', 'READY', 'FAILED'))
    ),
    ADD CONSTRAINT ck_user_memory_embedding_payload CHECK (
        (embedding_status = 'READY' AND embedding IS NOT NULL AND vector_norm(embedding) > 0
            AND embedding_model IS NOT NULL AND embedding_model ~ '[^[:space:]]'
            AND embedding_updated_at IS NOT NULL)
        OR (embedding_status <> 'READY' AND embedding IS NULL
            AND embedding_model IS NULL AND embedding_updated_at IS NULL)
    ),
    ADD CONSTRAINT ck_user_memory_embedding_revision CHECK (embedding_revision >= 0);

COMMENT ON COLUMN user_memory.embedding IS '主题记忆的 1024 维向量，仅在 READY 时保存';
COMMENT ON COLUMN user_memory.embedding_status IS '向量状态：无需生成、待生成、就绪或生成失败';
COMMENT ON COLUMN user_memory.embedding_model IS '成功生成当前向量的模型标识';
COMMENT ON COLUMN user_memory.embedding_updated_at IS '当前向量的成功生成时间，与记忆业务更新时间独立';
COMMENT ON COLUMN user_memory.embedding_revision IS '向量代次，用于条件写回以防止旧结果覆盖';
