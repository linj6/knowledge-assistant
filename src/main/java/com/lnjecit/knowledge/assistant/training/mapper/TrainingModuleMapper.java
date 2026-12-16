package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingModuleMapper {
    TrainingModule findModule(@Param("owner") long owner, @Param("id") Long id);

    int insertModule(@Param("row") TrainingModule row);
}
