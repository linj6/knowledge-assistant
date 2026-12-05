package com.lnjecit.knowledge.assistant.study.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lnjecit.knowledge.assistant.infrastructure.persistence.JsonbTypeHandler;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.apache.ibatis.type.JdbcType;

@Getter
@Setter
@TableName(value = "study_task", autoResultMap = true)
public class StudyTask {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long ownerUserId;
    private Long knowledgeBaseId;
    private String knowledgeBaseName;
    private String topic;
    private String learningGoal;
    private StudyExplorationMode explorationMode;
    private StudyTaskStatus status;
    private Stage currentStage;

    /** 按节点保存状态、开始时间和耗时的 JSON 对象。 */
    @TableField(jdbcType = JdbcType.OTHER, typeHandler = JsonbTypeHandler.class)
    private String progress;

    private String errorCode;
    private String errorMessage;
    private Instant createdAt;
    private Instant startedAt;
    private Instant completedAt;
    private Instant cancelRequestedAt;
    private Instant updatedAt;
}
