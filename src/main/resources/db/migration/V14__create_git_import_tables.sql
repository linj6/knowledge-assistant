CREATE TABLE document_git_source (
    id BIGINT PRIMARY KEY,
    knowledge_base_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL,
    repository_key TEXT NOT NULL,
    branch TEXT NOT NULL,
    path TEXT NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    version_url TEXT,
    UNIQUE (knowledge_base_id, repository_key, branch, path)
);

CREATE INDEX idx_document_git_source_document ON document_git_source (document_id);

CREATE TABLE git_import_batch (
    id BIGINT PRIMARY KEY,
    knowledge_base_id BIGINT NOT NULL,
    repository_key TEXT NOT NULL,
    branch TEXT NOT NULL,
    snapshot_id TEXT NOT NULL,
    commit_sha VARCHAR(64) NOT NULL,
    request_id TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (knowledge_base_id, request_id)
);

CREATE TABLE git_import_batch_item (
    id BIGINT PRIMARY KEY,
    batch_id BIGINT NOT NULL,
    path TEXT NOT NULL,
    version_url TEXT,
    revision BIGINT NOT NULL DEFAULT 0 CHECK (revision >= 0),
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    document_id BIGINT,
    task_id BIGINT,
    UNIQUE (batch_id, path),
    CHECK (
        (status IN ('PENDING', 'SOURCE_CHANGED') AND document_id IS NULL AND task_id IS NULL)
        OR (status IN ('CREATED', 'REUSED') AND document_id IS NOT NULL AND task_id IS NOT NULL)
    )
);

COMMENT ON TABLE document_git_source IS '活动文档的 Git 来源关联，文档删除时随删除事务清理。';
COMMENT ON COLUMN document_git_source.id IS '服务端生成的 Snowflake 主键，数据库不自增。';
COMMENT ON COLUMN document_git_source.knowledge_base_id IS '所属知识库标识，与仓库键、分支标识和路径共同确定唯一来源。';
COMMENT ON COLUMN document_git_source.document_id IS '此来源关联的活动文档标识。';
COMMENT ON COLUMN document_git_source.repository_key IS '服务端配置中的 Git 仓库键。';
COMMENT ON COLUMN document_git_source.branch IS '浏览时记录的分支标识，游离 HEAD 时为 HEAD。';
COMMENT ON COLUMN document_git_source.path IS '文件在仓库内的相对路径，保留原始大小写。';
COMMENT ON COLUMN document_git_source.commit_sha IS '建立此来源关联时读取文件所用的固定提交 SHA。';
COMMENT ON COLUMN document_git_source.version_url IS '指向该提交中文件版本的链接，允许为空。';

COMMENT ON TABLE git_import_batch IS '记录 Git 导入批次的固定提交和请求身份，确认清单保存在批次明细中。';
COMMENT ON COLUMN git_import_batch.id IS '服务端生成的 Snowflake 主键，数据库不自增。';
COMMENT ON COLUMN git_import_batch.knowledge_base_id IS '发起导入的目标知识库标识。';
COMMENT ON COLUMN git_import_batch.repository_key IS '服务端配置中的 Git 仓库键。';
COMMENT ON COLUMN git_import_batch.branch IS '浏览时记录的分支标识，游离 HEAD 时为 HEAD。';
COMMENT ON COLUMN git_import_batch.snapshot_id IS '用户确认清单时使用的原始浏览快照标识。';
COMMENT ON COLUMN git_import_batch.commit_sha IS '本批文件读取及重试使用的固定提交 SHA。';
COMMENT ON COLUMN git_import_batch.request_id IS '批次创建请求标识，在同一知识库内唯一。';
COMMENT ON COLUMN git_import_batch.created_at IS '批次创建时刻。';

COMMENT ON TABLE git_import_batch_item IS '记录批次确认清单中的单个文件及其提交回执，文档删除后仍保留。';
COMMENT ON COLUMN git_import_batch_item.id IS '服务端生成的 Snowflake 主键，数据库不自增。';
COMMENT ON COLUMN git_import_batch_item.batch_id IS '所属 Git 导入批次标识。';
COMMENT ON COLUMN git_import_batch_item.path IS '文件在仓库内的相对路径，在同一批次内唯一。';
COMMENT ON COLUMN git_import_batch_item.version_url IS '指向批次固定提交中文件版本的链接，允许为空。';
COMMENT ON COLUMN git_import_batch_item.revision IS '明细版本，初始为零。回执写入时核对预期版本并递增，防止并发或迟到请求覆盖回执。';
COMMENT ON COLUMN git_import_batch_item.status IS '文件提交回执状态，索引进度由关联任务记录。';
COMMENT ON COLUMN git_import_batch_item.document_id IS '新建或复用的文档标识，仅 CREATED 和 REUSED 状态有值。';
COMMENT ON COLUMN git_import_batch_item.task_id IS '新建或复用的导入任务标识，仅 CREATED 和 REUSED 状态有值。';
