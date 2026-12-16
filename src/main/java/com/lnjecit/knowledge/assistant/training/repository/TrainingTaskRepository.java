package com.lnjecit.knowledge.assistant.training.repository;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingTaskRepository {
    private final TrainingTaskMapper taskMapper;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    public TrainingTaskRepository(TrainingTaskMapper taskMapper, KnowledgeBaseRepository knowledgeBaseRepository) {
        this.taskMapper = taskMapper;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
    }

    public long nextId() {
        return IdWorker.getId();
    }

    public Optional<TrainingTask> findTask(long owner, Long id) {
        return Optional.ofNullable(taskMapper.findTask(owner, id));
    }

    public int deleteTask(long owner, long taskId) {
        return taskMapper.deleteTask(owner, taskId);
    }

    @Transactional
    public void insertTask(TrainingTask task) {
        // LOCAL 任务创建和知识库软删除通过同一行锁协调。
        if (task.knowledgeBaseId() != null
                && !knowledgeBaseRepository.lockOwnedActive(task.knowledgeBaseId(), task.ownerUserId())) {
            throw new IllegalStateException("知识库不可用于创建训练任务");
        }
        TrainingWrites.requireWrite(taskMapper.insertTask(task));
    }
}
