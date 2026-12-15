package com.lnjecit.knowledge.assistant.memory.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("user_memory")
public class UserMemory {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long userId;
    private MemoryType type;
    private String content;
    private String keywords;
    private String sourceType;
    private Boolean enabled;
    private Instant createdAt;
    private Instant updatedAt;

    /** 向量持久化状态，按 {@link MemoryEmbeddingStatus} 区分，与条目启停独立。 */
    private MemoryEmbeddingStatus embeddingStatus;

    /** 成功生成当前向量的模型标识。 */
    private String embeddingModel;

    /** 当前向量的成功生成时间，与记忆业务更新时间独立。 */
    private Instant embeddingUpdatedAt;

    /** 向量代次，用于条件写回以防止旧结果覆盖。 */
    private Long embeddingRevision;

    /** 主题记忆的 1024 维向量文本，仅在 READY 时保存，由专用 Mapper 读写。 */
    @TableField(select = false, insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private String embedding;
}
