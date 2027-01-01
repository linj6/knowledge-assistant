package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingTaskMapper;
import com.lnjecit.knowledge.assistant.training.service.TrainingStateRules;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TrainingExecutionRepository {

    public void writeBudget(TrainingExecution row, String budget) {
        TrainingWrites.requireWrite(executionMapper.writeBudget(row, budget));
    }

    private final TrainingExecutionMapper executionMapper;
    private final TrainingTaskMapper taskMapper;

    public TrainingExecutionRepository(TrainingExecutionMapper executionMapper, TrainingTaskMapper taskMapper) {
        this.executionMapper = executionMapper;
        this.taskMapper = taskMapper;
    }

    public OffsetDateTime databaseTime() {
        return executionMapper.databaseTime();
    }

    public Optional<TrainingExecution> findGeneralAuthorization(long owner, long taskId, String pointKey) {
        return Optional.ofNullable(executionMapper.findGeneralAuthorization(owner, taskId, pointKey));
    }

    public Optional<TrainingExecution> findLatest(long owner, long taskId) {
        return Optional.ofNullable(executionMapper.findLatest(owner, taskId));
    }

    public Optional<TrainingExecution> findAssessmentLeaf(TrainingTask task, long turnId, long answerId) {
        List<TrainingExecution> leaves =
                executionMapper.findAssessmentLeaves(task.ownerUserId(), task.id(), turnId, answerId);
        return leaves.size() == 1 ? Optional.of(leaves.getFirst()) : Optional.empty();
    }

    public Optional<TrainingExecution> findLatestPendingContinuation(TrainingTask task) {
        return Optional.ofNullable(
                executionMapper.findLatestPendingContinuation(task.ownerUserId(), task.id(), task.outcomeVersion()));
    }

    public List<TrainingExecution> findReviews(TrainingTask task, long receipt) {
        return executionMapper.findReviews(task.ownerUserId(), task.id(), receipt);
    }

    public List<TrainingExecution> pendingDecisions(TrainingTask task) {
        return executionMapper.pendingDecisions(task.ownerUserId(), task.id());
    }

    public void correctDecision(TrainingExecution row, String result) {
        TrainingWrites.requireWrite(executionMapper.correctDecision(row, result));
    }

    public Optional<TrainingExecution> findDraftIdentity(long owner, long taskId, int version, long revision) {
        return Optional.ofNullable(executionMapper.findDraftIdentity(owner, taskId, version, revision));
    }

    public Optional<TrainingExecution> findPlanSource(long owner, long taskId, int version) {
        return Optional.ofNullable(executionMapper.findPlanSource(owner, taskId, version));
    }

    public boolean continuesAnswer(TrainingExecution row, Long answerId) {
        return answerId != null && (row.id().equals(answerId) || executionMapper.continuesAnswer(row, answerId));
    }

    public void deliverContinuation(TrainingExecution row, long sourceId, String revision) {
        TrainingWrites.requireWrite(executionMapper.closeContinuation(row, sourceId, revision, "DELIVERED"));
        executionMapper.closeContinuationCopies(row, sourceId, revision, "DELIVERED");
    }

    public void abandonContinuation(TrainingExecution row, long sourceId, String revision) {
        TrainingWrites.requireWrite(executionMapper.closeContinuation(row, sourceId, revision, "ABANDONED"));
        executionMapper.closeContinuationCopies(row, sourceId, revision, "ABANDONED");
    }

    public void supersedeAssessmentContinuations(TrainingTask task) {
        executionMapper.closeAssessmentContinuations(
                task.ownerUserId(), task.id(), task.outcomeVersion(), "SUPERSEDED");
    }

    public void abandonAssessmentContinuations(TrainingTask task) {
        executionMapper.closeAssessmentContinuations(task.ownerUserId(), task.id(), task.outcomeVersion(), "ABANDONED");
    }

    public boolean hasRetry(TrainingExecution row) {
        return executionMapper.hasRetry(row);
    }

    public List<Long> maintenanceIds() {
        return executionMapper.maintenanceIds(32);
    }

    public List<TrainingExecution> scanCandidates(boolean recovery, TrainingExecutionMapper.ScanPosition after) {
        return executionMapper.scanCandidates(recovery, after, 32);
    }

    public TrainingExecution findMaintenanceCandidate(long id) {
        return executionMapper.findMaintenanceCandidate(id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void fail(TrainingExecution row, String reason) {
        TrainingWrites.requireWrite(executionMapper.fail(row, reason));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void commitStep(
            TrainingExecution row, long version, String step, String patch, boolean finished, String assistance) {
        Long sequence = assistance == null
                ? null
                : TrainingWrites.allocateInteraction(taskMapper, row.ownerUserId(), row.taskId());
        TrainingWrites.requireWrite(
                executionMapper.commitStep(row, version, step, patch, finished, assistance, sequence));
    }

    public List<Long> pendingIds(boolean expiredOnly, int limit) {
        return executionMapper.pendingIds(expiredOnly, limit);
    }

    public TrainingExecution findPending(long id) {
        return executionMapper.findPending(id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insertSynchronousResult(TrainingExecution row) {
        if (row.status() != TrainingExecutionStatus.SUCCESS
                || !java.util.Set.of(
                                "ADD_ALLOWANCE",
                                "REUSE_PLAN",
                                "EDIT_PLAN_DRAFT",
                                "REJECT_PLAN_DRAFT",
                                "CONFIRM_PLAN_REVISION",
                                "CONTINUE",
                                "SKIP",
                                "NAVIGATE",
                                "REANSWER",
                                "CHALLENGE",
                                "AUTHORIZE_GENERAL",
                                "REVOKE_GENERAL",
                                "ABANDON_CONTINUATION",
                                "ABANDON_ASSESSMENT")
                        .contains(row.action())) {
            throw new IllegalArgumentException("Invalid synchronous training result");
        }
        TrainingWrites.requireWrite(executionMapper.insertExecution(row));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insertPending(TrainingExecution row) {
        if (row.status() != TrainingExecutionStatus.PENDING) {
            throw new IllegalArgumentException("Expected PENDING training execution");
        }
        TrainingWrites.requireWrite(executionMapper.insertExecution(row));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean expirePending(TrainingExecution locked) {
        return executionMapper.expirePending(locked) == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryClaimPending(TrainingExecution locked) {
        return locked.status() == TrainingExecutionStatus.PENDING && executionMapper.claim(locked) == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void writeLocalDependency(TrainingExecution row, boolean required, long revision) {
        TrainingWrites.requireWrite(executionMapper.writeLocalDependency(row, required, revision));
    }

    public Optional<TrainingExecution> findExecution(long owner, Long id) {
        return Optional.ofNullable(executionMapper.findExecution(owner, id));
    }

    public int saveCheckpoint(
            long owner,
            long taskId,
            long executionId,
            long runVersion,
            long expectedStateVersion,
            String step,
            String result) {
        return executionMapper.saveCheckpoint(
                owner, taskId, executionId, runVersion, expectedStateVersion, step, result);
    }

    public TrainingExecution findRequest(long owner, long taskId, UUID requestId) {
        return executionMapper.findRequest(owner, taskId, requestId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordInteraction(TrainingExecution row, String type, boolean input) {
        // 原文只保存在原请求或交付结果，事件负责定位和排序。
        var event = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .createObjectNode()
                .put("schemaVersion", 1);
        event.putArray("events").addObject().put("type", type);
        saveExecutionEvent(row.ownerUserId(), row.taskId(), row.id(), row.runVersion(), event.toString(), input);
    }

    @Transactional
    public void saveExecutionEvent(
            long owner, long taskId, long executionId, long runVersion, String result, boolean inputEvent) {
        long sequence = TrainingWrites.allocateInteraction(taskMapper, owner, taskId);
        TrainingWrites.requireWrite(executionMapper.saveExecutionEvents(
                owner, taskId, executionId, runVersion, sequence, result, inputEvent));
    }

    public List<TrainingExecution> findExecutionCandidates(long owner, long taskId, long after, long upper) {
        return executionMapper.findExecutionCandidates(owner, taskId, after, upper);
    }

    public List<TrainingExecution> findHistoryExecutions(TrainingTask task) {
        return executionMapper.findHistoryExecutions(task.ownerUserId(), task.id(), task.lastInteractionSequence());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<TrainingExecution> lockOwned(long owner, long taskId, long id) {
        return Optional.ofNullable(executionMapper.lockOwned(owner, taskId, id));
    }

    public Optional<TrainingExecution> findActive(long owner, long taskId) {
        return Optional.ofNullable(executionMapper.findActive(owner, taskId));
    }

    // 按统一顺序持有任务及执行行锁后，读取数据库当前时间校验写回资格。
    @Transactional(propagation = Propagation.MANDATORY)
    public TrainingExecution requireWorkerWrite(
            long owner, long taskId, long executionId, long runVersion, long stateVersion, String step) {
        TrainingTask task = taskMapper.lockOwned(owner, taskId);
        TrainingExecution execution = executionMapper.lockOwned(owner, taskId, executionId);
        if (task == null
                || execution == null
                || !TrainingStateRules.canWriteWorkerResult(
                        task, execution, runVersion, stateVersion, step, executionMapper.databaseTime())) {
            throw new IllegalStateException("Training execution cannot write");
        }
        return execution;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void transition(TrainingExecution locked, TrainingExecutionStatus next) {
        if (next == TrainingExecutionStatus.RUNNING
                || !TrainingStateRules.canTransitionExecution(locked.status(), next)) {
            throw new IllegalStateException("Illegal training execution transition");
        }
        TrainingWrites.requireWrite(executionMapper.compareAndSetStatus(locked, next));
    }

    // 调用方先锁任务及执行，并验证对应动作和来源资格。
    @Transactional(propagation = Propagation.MANDATORY)
    public void claim(TrainingExecution locked) {
        TrainingWrites.requireWrite(executionMapper.claim(locked));
    }
}
