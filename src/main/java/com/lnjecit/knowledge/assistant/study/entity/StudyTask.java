package com.lnjecit.knowledge.assistant.study.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lnjecit.knowledge.assistant.infrastructure.persistence.JsonbTypeHandler;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.type.JdbcType;

/** 专题学习任务，保存创建快照及执行进度。 */
@Getter
@Setter
@TableName(value = "study_task", autoResultMap = true)
public class StudyTask {
    /** 任务主键，由应用统一生成。 */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 任务所属用户 ID。 */
    private Long ownerUserId;
    /** 任务关联的知识库 ID。 */
    private Long knowledgeBaseId;
    /** 创建任务时的知识库名称快照。 */
    private String knowledgeBaseName;
    /** 专题学习主题。 */
    private String topic;
    /** 可选的学习目标。 */
    private String learningGoal;
    /** 探索模式，FIXED 为固定探索，DYNAMIC 为动态探索，默认 FIXED。 */
    private StudyExplorationMode explorationMode;
    /** 任务来源模式，默认 LOCAL。 */
    private StudySourceMode sourceMode;
    /** 任务状态，PENDING、RUNNING、CANCEL_REQUESTED 为活动状态，其余为终态。 */
    private StudyTaskStatus status;
    /** 当前或最后实际执行的节点，尚未执行时为空。 */
    private Stage currentStage;

    /** 按节点保存状态、开始时间和耗时的 JSON 对象。 */
    @TableField(jdbcType = JdbcType.OTHER, typeHandler = JsonbTypeHandler.class)
    private String progress;

    /** 任务错误码，超时记录为 TASK_TIMEOUT。 */
    private String errorCode;
    /** 可向用户展示的安全失败原因。 */
    private String errorMessage;
    /** 任务创建时间。 */
    private Instant createdAt;
    /** 任务实际开始时间，尚未开始时为空。 */
    private Instant startedAt;
    /** 任务结束时间，尚未结束时为空。 */
    private Instant completedAt;
    /** 收到取消请求的时间，尚未请求时为空。 */
    private Instant cancelRequestedAt;
    /** 任务最近一次更新时间。 */
    private Instant updatedAt;
}
