package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingExecutionMapper {
    TrainingExecution findExecution(@Param("owner") long owner, @Param("id") Long id);

    int insertExecution(@Param("row") TrainingExecution row);

    int saveCheckpoint(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("executionId") long executionId,
            @Param("runVersion") long runVersion,
            @Param("expectedStateVersion") long expectedStateVersion,
            @Param("step") String step,
            @Param("result") String result);

    int saveExecutionEvents(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("executionId") long executionId,
            @Param("runVersion") long runVersion,
            @Param("sequence") long sequence,
            @Param("result") String result,
            @Param("inputEvent") boolean inputEvent);

    TrainingExecution findRequest(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("requestId") UUID requestId);

    List<TrainingExecution> findExecutionCandidates(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("after") long after,
            @Param("upper") long upper);
}
