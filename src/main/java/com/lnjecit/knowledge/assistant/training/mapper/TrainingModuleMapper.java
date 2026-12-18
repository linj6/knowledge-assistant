package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingModuleMapper {
    TrainingModule findModule(@Param("owner") long owner, @Param("id") Long id);

    java.util.List<TrainingModule> list(@Param("taskId") long taskId, @Param("version") int version);

    void shiftOrders(@Param("taskId") long taskId, @Param("version") int version);

    int update(@Param("row") TrainingModule row);

    int delete(@Param("row") TrainingModule row);

    int insertModule(@Param("row") TrainingModule row);
}
