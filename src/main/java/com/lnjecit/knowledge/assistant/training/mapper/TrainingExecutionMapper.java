package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingExecutionMapper {
    List<TrainingExecution> findReviews(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("receipt") long receipt);

    List<TrainingExecution> pendingDecisions(@Param("owner") long owner, @Param("taskId") long taskId);

    int correctDecision(@Param("row") TrainingExecution row, @Param("result") String result);

    int writeLocalDependency(
            @Param("row") TrainingExecution row, @Param("required") boolean required, @Param("revision") long revision);

    int writeBudget(@Param("row") TrainingExecution row, @Param("budget") String budget);

    TrainingExecution findGeneralAuthorization(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("pointKey") String pointKey);

    TrainingExecution findLatest(@Param("owner") long owner, @Param("taskId") long taskId);

    List<TrainingExecution> findAssessmentLeaves(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("turnId") long turnId,
            @Param("answerId") long answerId);

    TrainingExecution findLatestPendingContinuation(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("outcomeVersion") long outcomeVersion);

    TrainingExecution findPlanSource(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("version") int version);

    TrainingExecution findDraftIdentity(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("version") int version,
            @Param("revision") long revision);

    boolean continuesAnswer(@Param("row") TrainingExecution row, @Param("answerId") long answerId);

    int closeContinuation(
            @Param("row") TrainingExecution row,
            @Param("sourceId") long sourceId,
            @Param("revision") String revision,
            @Param("status") String status);

    int closeContinuationCopies(
            @Param("row") TrainingExecution row,
            @Param("sourceId") long sourceId,
            @Param("revision") String revision,
            @Param("status") String status);

    int closeAssessmentContinuations(
            @Param("owner") long owner,
            @Param("taskId") long taskId,
            @Param("outcomeVersion") long outcomeVersion,
            @Param("status") String status);

    boolean hasRetry(@Param("row") TrainingExecution row);

    record ScanPosition(long id, OffsetDateTime createdAt) {}

    List<Long> maintenanceIds(@Param("limit") int limit);

    List<TrainingExecution> scanCandidates(
            @Param("recovery") boolean recovery, @Param("after") ScanPosition after, @Param("limit") int limit);

    TrainingExecution findMaintenanceCandidate(@Param("id") long id);

    int fail(@Param("row") TrainingExecution row, @Param("reason") String reason);

    int commitStep(
            @Param("row") TrainingExecution row,
            @Param("version") long version,
            @Param("step") String step,
            @Param("patch") String patch,
            @Param("finished") boolean finished,
            @Param("assistance") String assistance,
            @Param("sequence") Long sequence);

    List<Long> pendingIds(@Param("expiredOnly") boolean expiredOnly, @Param("limit") int limit);

    TrainingExecution findPending(@Param("id") long id);

    int expirePending(@Param("row") TrainingExecution row);

    TrainingExecution lockOwned(@Param("owner") long owner, @Param("taskId") long taskId, @Param("id") long id);

    TrainingExecution findActive(@Param("owner") long owner, @Param("taskId") long taskId);

    OffsetDateTime databaseTime();

    int compareAndSetStatus(@Param("row") TrainingExecution row, @Param("next") TrainingExecutionStatus next);

    int claim(@Param("row") TrainingExecution row);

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

    List<TrainingExecution> findHistoryExecutions(
            @Param("owner") long owner, @Param("taskId") long taskId, @Param("upper") long upper);
}
