package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingTaskMapper {
    TrainingTask findTask(@Param("owner") long owner, @Param("id") Long id);

    int insertTask(@Param("row") TrainingTask row);

    Long allocateInteraction(@Param("owner") long owner, @Param("taskId") long taskId);

    int deleteTask(@Param("owner") long owner, @Param("taskId") long taskId);
}
