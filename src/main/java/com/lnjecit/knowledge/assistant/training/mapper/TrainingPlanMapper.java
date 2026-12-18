package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingPlanMapper {
    java.util.List<TrainingPlan> drafts(@Param("owner") long owner, @Param("taskId") long taskId);

    java.util.List<TrainingPlan> confirmed(@Param("owner") long owner, @Param("taskId") long taskId);

    int latestVersion(@Param("taskId") long taskId);

    int reject(@Param("taskId") long taskId, @Param("version") int version, @Param("revision") long revision);

    int confirm(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("version") int version,
            @Param("revision") long revision);

    TrainingPlan findPlan(@Param("owner") long owner, @Param("taskId") Long taskId, @Param("version") Integer version);

    int insertPlan(@Param("row") TrainingPlan row);

    int editDraft(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("version") int version,
            @Param("revision") long revision,
            @Param("objective") String objective);
}
