package com.lnjecit.knowledge.assistant.memory.entity;

/** 记忆向量的持久化状态，与条目启停独立。 */
public enum MemoryEmbeddingStatus {
    /** 全局记忆无需生成向量。 */
    NOT_REQUIRED,

    /** 主题记忆等待生成向量。 */
    PENDING,

    /** 主题记忆已成功生成并保存向量。 */
    READY,

    /** 主题记忆实际尝试生成向量后失败。 */
    FAILED;

    /** 根据记忆类型确定初始向量状态。 */
    public static MemoryEmbeddingStatus initialFor(MemoryType type) {
        return type.isGlobal() ? NOT_REQUIRED : PENDING;
    }
}
