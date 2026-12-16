package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingMasteryMapper {
    TrainingMastery findMastery(
            @Param("owner") long owner, @Param("taskId") Long taskId, @Param("pointKey") UUID pointKey);

    int insertMastery(@Param("row") TrainingMastery row);
}
