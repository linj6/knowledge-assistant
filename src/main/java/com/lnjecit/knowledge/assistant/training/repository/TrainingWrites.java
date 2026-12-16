package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;

final class TrainingWrites {
    private TrainingWrites() {}

    // 序号和事件在同一事务提交，写入冲突时一同回滚。
    static long allocateInteraction(TrainingTaskMapper taskMapper, long owner, long taskId) {
        Long sequence = taskMapper.allocateInteraction(owner, taskId);
        if (sequence == null) {
            throw new IllegalStateException("训练任务不可写入");
        }
        return sequence;
    }

    static void requireWrite(int rows) {
        if (rows != 1) {
            throw new IllegalStateException("训练记录已变化");
        }
    }
}
