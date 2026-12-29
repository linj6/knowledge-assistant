package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingMasteryMapper {
    int addAllowance(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("pointKey") UUID pointKey,
            @Param("delta") long delta);

    TrainingMastery findMastery(
            @Param("owner") long owner, @Param("taskId") Long taskId, @Param("pointKey") UUID pointKey);

    int rebuild(
            @Param("owner") long owner, @Param("row") TrainingMastery row, @Param("previous") TrainingMastery previous);

    int updateAssessment(@Param("row") TrainingMastery row, @Param("previousCount") long previousCount);

    int updateWeaknesses(@Param("row") TrainingMastery row, @Param("weaknesses") String weaknesses);

    int insertMastery(@Param("row") TrainingMastery row);

    int markCompleted(@Param("owner") long owner, @Param("taskId") long taskId, @Param("pointKey") UUID pointKey);

    int markSkipped(@Param("owner") long owner, @Param("taskId") long taskId, @Param("pointKey") UUID pointKey);
}
