package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingTaskMapper {

    int writeBudget(@Param("row") TrainingTask row, @Param("budget") String budget);

    TrainingTask findCreateRequest(@Param("owner") long owner, @Param("key") java.util.UUID key);

    int activateFirstPlan(
            @Param("row") TrainingTask row,
            @Param("version") int version,
            @Param("module") long module,
            @Param("point") long point);

    int activateRevision(
            @Param("row") TrainingTask row,
            @Param("version") int version,
            @Param("module") long module,
            @Param("point") long point);

    int abandonAssessment(
            @Param("row") TrainingTask row, @Param("turnId") long turnId, @Param("answerId") long answerId);

    int writeSummary(@Param("row") TrainingTask row, @Param("summary") String summary);

    int correctOutcome(@Param("row") TrainingTask row, @Param("invalidateSummary") boolean invalidateSummary);

    int advanceOutcome(@Param("row") TrainingTask row);

    int advanceTrainingOutcome(
            @Param("row") TrainingTask row,
            @Param("module") long module,
            @Param("point") long point,
            @Param("turn") Long turn,
            @Param("outcomeChanged") boolean outcomeChanged);

    int moveToQuestion(@Param("row") TrainingTask row, @Param("turnId") long turnId);

    int beginReport(@Param("row") TrainingTask row, @Param("reason") String reason);

    int completeReport(@Param("row") TrainingTask row, @Param("executionId") long executionId);

    int advanceStateVersion(@Param("row") TrainingTask row);

    TrainingTask lockOwned(@Param("owner") long owner, @Param("id") long id);

    int completeInitialPlan(
            @Param("row") TrainingTask row,
            @Param("executionId") long executionId,
            @Param("runVersion") long runVersion);

    int compareAndSetStatus(@Param("row") TrainingTask row, @Param("next") TrainingTaskStatus next);

    TrainingTask findTask(@Param("owner") long owner, @Param("id") Long id);

    int insertTask(@Param("row") TrainingTask row);

    Long allocateInteraction(@Param("owner") long owner, @Param("taskId") long taskId);

    java.util.List<TrainingTask> listTasks(
            @Param("owner") long owner,
            @Param("keyword") String keyword,
            @Param("status") TrainingTaskStatus status,
            @Param("source") String source,
            @Param("offset") long offset,
            @Param("size") int size);

    long countTasks(
            @Param("owner") long owner,
            @Param("keyword") String keyword,
            @Param("status") TrainingTaskStatus status,
            @Param("source") String source);

    int deleteTask(@Param("owner") long owner, @Param("taskId") long taskId);
}
