package com.lnjecit.knowledge.assistant.ingestion.git.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 记录批次确认清单中的单个文件及其提交回执，文档删除后仍保留。 */
@Getter
@Setter
@TableName("git_import_batch_item")
public class GitImportBatchItem {
    /** 服务端生成的 Snowflake 主键，数据库不自增。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属 Git 导入批次标识。 */
    private Long batchId;
    /** 文件在仓库内的相对路径，在同一批次内唯一。 */
    private String path;
    /** 指向批次固定提交中文件版本的链接，允许为空。 */
    private String versionUrl;
    /** 明细版本，初始为零。回执写入时核对预期版本并递增，防止并发或迟到请求覆盖回执。 */
    private Long revision;
    /** 文件提交回执状态，索引进度由关联任务记录。 */
    private GitImportStatus status;
    /** 新建或复用的文档标识，仅 CREATED 和 REUSED 状态有值。 */
    private Long documentId;
    /** 新建或复用的导入任务标识，仅 CREATED 和 REUSED 状态有值。 */
    private Long taskId;

    private String failureReason;
}
