package com.lnjecit.knowledge.assistant.study.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lnjecit.knowledge.assistant.infrastructure.persistence.JsonbTypeHandler;
import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.type.JdbcType;

/** 专题学习任务的结果，随任务物理删除。 */
@Getter
@Setter
@TableName(value = "study_task_result", autoResultMap = true)
public class StudyTaskResult {
    /** 关联任务 ID，同时作为结果主键。 */
    @TableId(type = IdType.INPUT)
    private Long taskId;

    /** 结果存储协议版本，默认 1。 */
    private Integer schemaVersion;

    /** 学习报告的 JSONB 内容，可空。 */
    @TableField(jdbcType = JdbcType.OTHER, typeHandler = JsonbTypeHandler.class)
    private String report;

    /** 执行轨迹的 JSONB 内容，可空。 */
    @TableField(jdbcType = JdbcType.OTHER, typeHandler = JsonbTypeHandler.class)
    private String trace;

    /** V2 证据快照数组，V1 保持 SQL NULL。 */
    @TableField(jdbcType = JdbcType.OTHER, typeHandler = JsonbTypeHandler.class)
    private String evidence;
}
