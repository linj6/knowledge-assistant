package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingReportMapper {
    TrainingReport findReport(@Param("owner") long owner, @Param("taskId") Long taskId);

    int insertReport(@Param("row") TrainingReport row);
}
