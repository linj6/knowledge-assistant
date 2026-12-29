package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingTurnMapper {
    TrainingExecution findCurrentBinding(@Param("task") TrainingTask task);

    int finishUnanswered(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("next") TrainingTurnStatus next);

    TrainingTurn lockOwned(@Param("owner") long owner, @Param("taskId") long taskId, @Param("id") long id);

    TrainingTurn findTurn(@Param("owner") long owner, @Param("id") Long id);

    long nextSequence(@Param("owner") long owner, @Param("taskId") long taskId);

    String assessmentDisposition(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("turnId") long turnId);

    boolean canEvaluatePending(@Param("owner") long owner, @Param("taskId") long taskId, @Param("turnId") long turnId);

    boolean hasUnprocessedAnswer(@Param("owner") long owner, @Param("taskId") long taskId);

    int insertTurn(@Param("row") TrainingTurn row, @Param("sequence") long sequence);

    int acceptAnswer(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("executionId") long executionId,
            @Param("answer") String answer,
            @Param("snapshot") String snapshot,
            @Param("sequence") long sequence);

    int invalidate(
            @Param("owner") long owner,
            @Param("row") TrainingTurn row,
            @Param("revision") String revision,
            @Param("sequence") long sequence);

    int saveAssessment(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("previous") long previous,
            @Param("sequence") long sequence,
            @Param("assessment") String assessment);

    long countFormalAssessments(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("pointKey") UUID pointKey);

    List<TrainingTurn> findRecentIntentTurns(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("pointKeys") List<UUID> pointKeys,
            @Param("currentTurnId") Long currentTurnId);

    List<TrainingTurn> findTurnCandidates(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("after") long after,
            @Param("upper") long upper);
}
