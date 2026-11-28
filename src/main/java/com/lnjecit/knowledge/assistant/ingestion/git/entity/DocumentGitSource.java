package com.lnjecit.knowledge.assistant.ingestion.git.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 活动文档的 Git 来源关联，文档删除时随删除事务清理。 */
@Getter
@Setter
@TableName("document_git_source")
public class DocumentGitSource {
    /** 服务端生成的 Snowflake 主键，数据库不自增。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 所属知识库标识，与仓库键、分支标识和路径共同确定唯一来源。 */
    private Long knowledgeBaseId;
    /** 此来源关联的活动文档标识。 */
    private Long documentId;
    /** 服务端配置中的 Git 仓库键。 */
    private String repositoryKey;
    /** 浏览时记录的分支标识，游离 HEAD 时为 HEAD。 */
    private String branch;
    /** 文件在仓库内的相对路径，保留原始大小写。 */
    private String path;
    /** 建立此来源关联时读取文件所用的固定提交 SHA。 */
    private String commitSha;
    /** 指向该提交中文件版本的链接，允许为空。 */
    private String versionUrl;
}
