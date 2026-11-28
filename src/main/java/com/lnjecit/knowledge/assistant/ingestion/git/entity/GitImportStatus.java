package com.lnjecit.knowledge.assistant.ingestion.git.entity;

/** Git 批次明细的文件提交状态，索引构建状态由导入任务单独记录。 */
public enum GitImportStatus {
    /** 文件已进入确认清单，尚未生成提交回执。 */
    PENDING,
    /** 已创建文档、索引版本和导入任务，并建立 Git 来源关联。 */
    CREATED,
    /** 已复用正文相同的文档及其导入任务，首次出现的来源同时建立关联。 */
    REUSED,
    /** 同一来源的正文已变化，本次跳过并保留原文档及来源关联。 */
    SOURCE_CHANGED
}
