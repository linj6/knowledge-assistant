package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingMapper {
    TrainingTask findTask(@Param("owner") long owner, @Param("id") Long id);

    int insertTask(@Param("row") TrainingTask row);

    TrainingPlan findPlan(@Param("owner") long owner, @Param("taskId") Long taskId, @Param("version") Integer version);

    int insertPlan(@Param("row") TrainingPlan row);

    TrainingModule findModule(@Param("owner") long owner, @Param("id") Long id);

    int insertModule(@Param("row") TrainingModule row);

    TrainingKnowledgePoint findKnowledgePoint(@Param("owner") long owner, @Param("id") Long id);

    int insertKnowledgePoint(@Param("row") TrainingKnowledgePoint row);

    TrainingTurn findTurn(@Param("owner") long owner, @Param("id") Long id);

    int insertTurn(@Param("row") TrainingTurn row, @Param("sequence") long sequence);

    TrainingExecution findExecution(@Param("owner") long owner, @Param("id") Long id);

    int insertExecution(@Param("row") TrainingExecution row);

    TrainingMastery findMastery(
            @Param("owner") long owner, @Param("taskId") Long taskId, @Param("pointKey") UUID pointKey);

    int insertMastery(@Param("row") TrainingMastery row);

    TrainingReport findReport(@Param("owner") long owner, @Param("taskId") Long taskId);

    int insertReport(@Param("row") TrainingReport row);

    Long lockOwnedKnowledgeBase(@Param("owner") long owner, @Param("knowledgeBaseId") long knowledgeBaseId);

    Long allocateInteraction(@Param("owner") long owner, @Param("taskId") long taskId);

    int editDraft(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("version") int version,
            @Param("revision") long revision,
            @Param("objective") String objective);

    int acceptAnswer(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("executionId") long executionId,
            @Param("answer") String answer,
            @Param("snapshot") String snapshot,
            @Param("sequence") long sequence);

    int saveCheckpoint(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("executionId") long executionId,
            @Param("runVersion") long runVersion,
            @Param("expectedStateVersion") long expectedStateVersion,
            @Param("step") String step,
            @Param("result") String result);

    int saveAssessment(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("previous") long previous,
            @Param("sequence") long sequence,
            @Param("assessment") String assessment);

    int saveExecutionEvents(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("executionId") long executionId,
            @Param("runVersion") long runVersion,
            @Param("sequence") long sequence,
            @Param("result") String result,
            @Param("inputEvent") boolean inputEvent);

    long countFormalAssessments(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("pointKey") UUID pointKey);

    TrainingExecution findRequest(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("requestId") UUID requestId);

    List<TrainingTurn> findTurnCandidates(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("after") long after,
            @Param("upper") long upper);

    List<TrainingExecution> findExecutionCandidates(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("after") long after,
            @Param("upper") long upper);

    int deleteTask(@Param("owner") long owner, @Param("taskId") long taskId);
}
