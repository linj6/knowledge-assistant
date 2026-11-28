package com.lnjecit.knowledge.assistant.ingestion.git.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/** 记录 Git 导入批次的固定提交和请求身份，确认清单保存在批次明细中。 */
@Getter
@Setter
@TableName("git_import_batch")
public class GitImportBatch {
    /** 服务端生成的 Snowflake 主键，数据库不自增。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 发起导入的目标知识库标识。 */
    private Long knowledgeBaseId;
    /** 服务端配置中的 Git 仓库键。 */
    private String repositoryKey;
    /** 浏览时记录的分支标识，游离 HEAD 时为 HEAD。 */
    private String branch;
    /** 用户确认清单时使用的原始浏览快照标识。 */
    private String snapshotId;
    /** 本批文件读取及重试使用的固定提交 SHA。 */
    private String commitSha;
    /** 批次创建请求标识，在同一知识库内唯一。 */
    private String requestId;
    /** 批次创建时刻。 */
    private Instant createdAt;
}
