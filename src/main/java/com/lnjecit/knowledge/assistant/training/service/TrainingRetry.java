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

    // 显式跨链恢复仅承接已受理的原答卷，不重新受理答案或消耗考察次数。
    @Transactional
    public TrainingExecution resumeAssessment(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("RESUME_ASSESSMENT", request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            return existing;
        }
        TrainingExecution source =
                executions.lockOwned(owner, taskId, request.executionId()).orElseThrow();
        OffsetDateTime now = executions.databaseTime();
        if (!locked.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || !assessmentStep(source)
                || !terminal(source)
                || executions.findActive(owner, taskId).isPresent()
                || executions
                        .findLatest(owner, taskId)
                        .filter(row -> row.id().equals(source.id()))
                        .isEmpty()
                || executions.hasRetry(source)
                || !queue.eligible(task, source)
                || !chainExhausted(source, now)
                || !TrainingBudget.hasLedger(task.budget())
                || !assessmentBudgetAvailable(TrainingBudget.readTask(task.budget()))) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingCallBudget.retire(tasks, executions, task, source);
        long id = tasks.nextId();
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        tools.jackson.databind.node.ObjectNode result = source.result() == null
                ? (tools.jackson.databind.node.ObjectNode) json.readTree(TrainingLocalAccess.initial(task))
                : (tools.jackson.databind.node.ObjectNode) json.readTree(retryResult(source));
        result.putObject("assessmentResume").put("schemaVersion", 1).put("sourceExecutionId", source.id());
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                source.turnId(),
                requestId,
                identity.fingerprint(),
                "RESUME_ASSESSMENT",
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "ASSESSING_FORMAL_ANSWER",
                0L,
                null,
                source.actualSourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(id),
                0,
                0,
                now.plusSeconds(900),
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
        dispatch.afterCommit(id);
        return row;
    }

    private static boolean decisionPending(TrainingTask task, TrainingExecution source) {
        if (source.result() == null) return false;
        tools.jackson.databind.JsonNode result =
                tools.jackson.databind.json.JsonMapper.builder().build().readTree(source.result());
        return "PENDING"
                        .equals(result.path("decisionContinuation")
                                .path("status")
                                .asText())
                && result.path("decisionContinuation").hasNonNull("sourceRevisionId")
                && result.path("decisionContinuation").path("outcomeVersion").asLong(-1) == task.outcomeVersion();
    }

    private static boolean terminal(TrainingExecution source) {
        return source.status() == TrainingExecutionStatus.FAILED
                || source.status() == TrainingExecutionStatus.CANCELLED;
    }

    private static boolean assessmentStep(TrainingExecution source) {
        return ("ANSWER".equals(source.action()) && "ANSWER".equals(source.currentStep()))
                || (java.util.Set.of("FREE_TEXT", "RESUME_ASSESSMENT").contains(source.action())
                        && "ASSESSING_FORMAL_ANSWER".equals(source.currentStep()));
    }

    private static boolean chainExhausted(TrainingExecution source, OffsetDateTime now) {
        return !now.isBefore(source.deadlineAt())
                || (source.budget() != null
                        && TrainingBudget.hasLedger(source.budget())
                        && !assessmentBudgetAvailable(TrainingBudget.readExecution(source.budget())));
    }

    private static boolean assessmentBudgetAvailable(TrainingBudget budget) {
        return modelBudgetAvailable(budget, TrainingBudget.Node.ASSESSING);
    }

    private static boolean modelBudgetAvailable(TrainingBudget budget, TrainingBudget.Node node) {
        return budget.remaining(TrainingBudget.Resource.CHAT) > 0
                && budget.remaining(TrainingBudget.Resource.TOKENS) > node.output;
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
                : inheritedFirst
                        || assessmentStep(source)
                        || decisionPending(task, source)
                        || source.expectedStateVersion() == sourceVersion;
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
        if ((assessmentStep(source)
                        && (chainExhausted(source, now)
                                || (TrainingBudget.hasLedger(task.budget())
                                        && !assessmentBudgetAvailable(TrainingBudget.readTask(task.budget())))))
                || !now.isBefore(source.deadlineAt())
                || ("FINISH_TRAINING".equals(source.action())
                        && source.budget() != null
                        && TrainingBudget.hasLedger(source.budget())
                        && !TrainingBudget.readExecution(source.budget()).hasReportCallBudget())) {
            return null;
        }
        if (decisionPending(task, source) && source.budget() != null && TrainingBudget.hasLedger(source.budget())) {
            TrainingBudget.Node node = "EXPLAINING".equals(source.currentStep())
                    ? TrainingBudget.Node.EXPLAINING
                    : TrainingBudget.Node.QUESTIONING;
            if (!modelBudgetAvailable(TrainingBudget.readExecution(source.budget()), node)
                    || (TrainingBudget.hasLedger(task.budget())
                            && !modelBudgetAvailable(TrainingBudget.readTask(task.budget()), node))) return null;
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
