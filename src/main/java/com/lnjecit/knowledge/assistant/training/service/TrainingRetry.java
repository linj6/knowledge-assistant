package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingRetry {
    public record Request(long executionId, long stateVersion) {}

    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingPendingQueue queue;
    private final TrainingQuestionCheckpoint questions;
    private final TrainingPlanService plans;

    TrainingRetry(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingPendingQueue queue,
            TrainingDispatch dispatch,
            TrainingQuestionCheckpoint questions,
            TrainingPlanService plans) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.dispatch = dispatch;
        this.queue = queue;
        this.questions = questions;
        this.plans = plans;
    }

    @Transactional
    public TrainingExecution retry(long owner, long taskId, UUID requestId, Request request) {
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        return retryLocked(source.task(), requestId, request, false, source.sourceAvailable());
    }

    TrainingExecution retryLocked(
            TrainingTask task, UUID requestId, Request request, boolean resuming, boolean sourceAvailable) {
        Objects.requireNonNull(requestId);
        long owner = task.ownerUserId();
        long taskId = task.id();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("RETRY", request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return existing;
        }
        TrainingExecution continued = continueLocked(task, requestId, request, identity, resuming, sourceAvailable);
        if (continued == null) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        return continued;
    }

    void continueIfEligibleAfterResume(TrainingTask task, boolean sourceAvailable) {
        TrainingExecution latest = questions.firstQuestionSource(task);
        if (latest == null)
            latest = executions.findLatest(task.ownerUserId(), task.id()).orElse(null);
        if (latest != null) {
            Request request = new Request(latest.id(), task.stateVersion());
            continueLocked(
                    task,
                    UUID.randomUUID(),
                    request,
                    TrainingRequestIdentity.canonical("RETRY", request),
                    true,
                    sourceAvailable);
        }
    }

    private TrainingExecution continueLocked(
            TrainingTask task,
            UUID requestId,
            Request request,
            TrainingRequestIdentity.Canonical identity,
            boolean resuming,
            boolean sourceAvailable) {
        long owner = task.ownerUserId();
        long taskId = task.id();
        TrainingExecution source =
                executions.lockOwned(owner, taskId, request.executionId()).orElseThrow();
        // 普通续步仍严格检查最新业务事实；首题仅能通过持久承接事实跨越草稿及暂停版本。
        TrainingExecution first = questions.firstQuestionSource(task);
        boolean inheritedFirst = first != null && first.id().equals(source.id());
        long sourceVersion = resuming ? task.stateVersion() - 2 : task.stateVersion();
        // REPLAN 只有原基准与成对暂停恢复版本仍匹配时，才能跨过普通续步的精确版本限制。
        boolean versionEligible = "REPLAN".equals(source.action())
                ? plans.matchesReplanContinuation(task, source)
                : inheritedFirst || source.expectedStateVersion() == sourceVersion;
        if ((!sourceAvailable && !TrainingLocalAccess.explicitlyIndependent(source.result()))
                || task.stateVersion() != request.stateVersion()
                || !versionEligible
                || (source.status() != TrainingExecutionStatus.FAILED
                        && source.status() != TrainingExecutionStatus.CANCELLED)
                || executions.findActive(owner, taskId).isPresent()
                || (!inheritedFirst
                        && executions
                                .findLatest(owner, taskId)
                                .filter(latest -> latest.id().equals(source.id()))
                                .isEmpty())
                || executions.hasRetry(source)
                || !queue.eligible(task, source)) {
            return null;
        }
        OffsetDateTime now = executions.databaseTime();
        if (!now.isBefore(source.deadlineAt())
                || ("FINISH_TRAINING".equals(source.action())
                        && source.budget() != null
                        && TrainingBudget.hasLedger(source.budget())
                        && !TrainingBudget.readExecution(source.budget()).hasReportCallBudget())) {
            return null;
        }
        if (TrainingPlanService.isPlanning(source)
                && TrainingBudget.hasLedger(source.budget())
                && !plans.canRetryPlanning(task, source)) {
            return null;
        }
        if (TrainingQuestionCheckpoint.isFirstQuestion(source) && !questions.canRetry(task, source)) {
            return null;
        }
        TrainingExecution row = new TrainingExecution(
                tasks.nextId(),
                taskId,
                owner,
                source.turnId(),
                requestId,
                identity.fingerprint(),
                source.action(),
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                source.currentStep(),
                0L,
                source.id(),
                source.actualSourceMode(),
                identity.input(),
                retryResult(source),
                source.modelUsage(),
                TrainingCallBudget.retire(tasks, executions, task, source),
                0,
                source.recoveryCount(),
                source.deadlineAt(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                null,
                null);
        TrainingAdmission.insertContinuation(executions, row);
        dispatch.afterCommit(row.id());
        return row;
    }

    private String retryResult(TrainingExecution source) {
        if (source.result() == null) {
            return null;
        }
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        tools.jackson.databind.node.ObjectNode result =
                (tools.jackson.databind.node.ObjectNode) json.readTree(source.result());
        result.remove("events");
        return json.writeValueAsString(result);
    }
}
