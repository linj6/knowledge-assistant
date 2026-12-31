package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class TrainingRetry {
    public record Request(long executionId, long stateVersion) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingPendingQueue queue;
    private final TrainingQuestionCheckpoint questions;
    private final TrainingPlanService plans;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository planRepository;
    private final TrainingReportCheckpoint reports;
    private final Optional<TrainingLocalContext> local;

    TrainingRetry(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingPendingQueue queue,
            TrainingDispatch dispatch,
            TrainingQuestionCheckpoint questions,
            TrainingPlanService plans,
            TrainingTurnRepository turns,
            TrainingPlanRepository planRepository,
            TrainingReportCheckpoint reports,
            Optional<TrainingLocalContext> local) {
        this.reports = reports;
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.dispatch = dispatch;
        this.queue = queue;
        this.questions = questions;
        this.plans = plans;
        this.turns = turns;
        this.planRepository = planRepository;
        this.local = local;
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
        TrainingExecution continued =
                continueLocked(task, requestId, request, identity, resuming, sourceAvailable, null);
        if (continued == null) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        return continued;
    }

    @Transactional
    public TrainingExecution retryAssessmentGeneral(long owner, long taskId, UUID requestId, Request request) {
        return retryAssessmentInMode(owner, taskId, requestId, request, "GENERAL");
    }

    @Transactional
    public TrainingExecution retryAssessmentLocal(long owner, long taskId, UUID requestId, Request request) {
        return retryAssessmentInMode(owner, taskId, requestId, request, "LOCAL");
    }

    private TrainingExecution retryAssessmentInMode(
            long owner, long taskId, UUID requestId, Request request, String requestedMode) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity =
                TrainingRequestIdentity.canonical("RETRY_ASSESSMENT_" + requestedMode, request);
        TrainingExecution existing = replay(task, requestId, identity);
        if (existing != null) return existing;
        dispatch.requireDynamicOperation();
        TrainingExecution row =
                continueLocked(task, requestId, request, identity, false, locked.sourceAvailable(), requestedMode);
        if (row == null) throw TrainingPlanService.ineligible();
        return row;
    }

    // 显式跨链恢复仅承接已受理的原答卷，不重新受理答案或消耗考察次数。
    @Transactional
    public TrainingExecution resumeAssessment(long owner, long taskId, UUID requestId, Request request) {
        return resumeAssessment(owner, taskId, requestId, request, null);
    }

    @Transactional
    public TrainingExecution resumeAssessmentGeneral(long owner, long taskId, UUID requestId, Request request) {
        return resumeAssessment(owner, taskId, requestId, request, "GENERAL");
    }

    @Transactional
    public TrainingExecution resumeAssessmentLocal(long owner, long taskId, UUID requestId, Request request) {
        return resumeAssessment(owner, taskId, requestId, request, "LOCAL");
    }

    private TrainingExecution resumeAssessment(
            long owner, long taskId, UUID requestId, Request request, String requestedMode) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical(
                requestedMode == null ? "RESUME_ASSESSMENT" : "RESUME_ASSESSMENT_" + requestedMode, request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            return existing;
        }
        dispatch.requireDynamicOperation();
        TrainingExecution source =
                executions.lockOwned(owner, taskId, request.executionId()).orElseThrow();
        OffsetDateTime now = executions.databaseTime();
        if (!locked.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || !assessmentStep(source)
                || source.expectedStateVersion() > task.stateVersion()
                || !terminal(source)
                || executions.findActive(owner, taskId).isPresent()
                || !isAssessmentLeaf(task, source)
                || executions.hasRetry(source)
                || !queue.eligible(task, source)
                || !assessmentChainExhausted(source, now, requestedMode)
                || !TrainingBudget.hasLedger(task.budget())
                || !assessmentBudgetAvailable(TrainingBudget.readTask(task.budget()), source, requestedMode)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        if (requestedMode != null || isLocalGeneralAssessment(task, source))
            requireAssessmentMode(task, source, requestedMode);
        return createResume(
                task,
                requestId,
                identity,
                source,
                now,
                "RESUME_ASSESSMENT",
                "ASSESSING_FORMAL_ANSWER",
                "assessmentResume",
                requestedMode);
    }

    // 新链只能接续已持久化的实际裁决，保留原评价和 Task 的累计资源。
    @Transactional
    public TrainingExecution resumeContinuation(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("RESUME_CONTINUATION", request);
        TrainingExecution existing = replay(task, requestId, identity);
        if (existing != null) return existing;
        dispatch.requireDynamicOperation();
        TrainingExecution source = requirePendingContinuation(task, request);
        OffsetDateTime now = executions.databaseTime();
        TrainingBudget.Node node = continuationNode(source);
        if (!locked.permits(source)
                || !chainExhausted(source, now, node)
                || !TrainingBudget.hasLedger(task.budget())
                || !continuationBudgetAvailable(source, TrainingBudget.readTask(task.budget()), node)) {
            throw TrainingPlanService.ineligible();
        }
        return createResume(
                task,
                requestId,
                identity,
                source,
                now,
                "RESUME_CONTINUATION",
                source.currentStep(),
                "continuationResume",
                null);
    }

    // 显式放弃已评估后的续步是纯业务处置，不提交评价、不消耗模型资源。
    @Transactional
    public TrainingExecution abandonContinuation(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingTask task = localAccess.lock(owner, taskId).orElseThrow().task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("ABANDON_CONTINUATION", request);
        TrainingExecution existing = replay(task, requestId, identity);
        if (existing != null) return existing;
        dispatch.requireDynamicOperation();
        TrainingExecution source = requirePendingContinuation(task, request);
        JsonNode decision = JSON.readTree(source.result()).path("decisionContinuation");
        TrainingCallBudget.retire(tasks, executions, task, source);
        executions.abandonContinuation(
                source,
                decision.path("sourceExecutionId").asLong(),
                decision.path("sourceRevisionId").asText());
        tasks.advanceStateVersion(task);
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1);
        result.putObject("continuationDisposition")
                .put("schemaVersion", 1)
                .put("status", "ABANDONED")
                .put("sourceExecutionId", decision.path("sourceExecutionId").asLong())
                .put("sourceRevisionId", decision.path("sourceRevisionId").asText())
                .put("sourceTurnId", decision.path("sourceTurnId").asLong())
                .put("stateVersion", task.stateVersion() + 1);
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                source.turnId(),
                requestId,
                identity.fingerprint(),
                "ABANDON_CONTINUATION",
                TrainingExecutionStatus.SUCCESS,
                task.stateVersion() + 1,
                "FINISHED",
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
                now,
                now);
        executions.insertSynchronousResult(row);
        return executions.findExecution(owner, id).orElseThrow();
    }

    private TrainingExecution replay(TrainingTask task, UUID requestId, TrainingRequestIdentity.Canonical identity) {
        TrainingExecution existing = executions.findRequest(task.ownerUserId(), task.id(), requestId);
        if (existing != null && !identity.fingerprint().equals(existing.requestFingerprint())) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
        }
        return existing;
    }

    private TrainingExecution requirePendingContinuation(TrainingTask task, Request request) {
        TrainingExecution source = executions
                .lockOwned(task.ownerUserId(), task.id(), request.executionId())
                .orElseThrow(TrainingPlanService::ineligible);
        // 当前业务绑定、原评价修订及后继身份共同决定资格，历史质疑等无关回执不抢占目标。
        if (task.stateVersion() != request.stateVersion()
                || !terminal(source)
                || !decisionPending(task, source)
                || continuationNode(source) == null
                || executions.findActive(task.ownerUserId(), task.id()).isPresent()
                || executions.hasRetry(source)
                || !queue.eligible(task, source)) {
            throw TrainingPlanService.ineligible();
        }
        return source;
    }

    private TrainingExecution createResume(
            TrainingTask task,
            UUID requestId,
            TrainingRequestIdentity.Canonical identity,
            TrainingExecution source,
            OffsetDateTime now,
            String action,
            String step,
            String relation,
            String requestedMode) {
        TrainingCallBudget.retire(tasks, executions, task, source);
        long id = tasks.nextId();
        ObjectNode result = source.result() == null
                ? (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task))
                : (ObjectNode) JSON.readTree(retryResult(source));
        result.putObject(relation).put("schemaVersion", 1).put("sourceExecutionId", source.id());
        if (requestedMode != null) result.put("requiresLocalAccess", true);
        TrainingExecution row = new TrainingExecution(
                id,
                task.id(),
                task.ownerUserId(),
                source.turnId(),
                requestId,
                identity.fingerprint(),
                action,
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                step,
                0L,
                null,
                requestedMode == null ? source.actualSourceMode() : requestedMode,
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
        dispatch.requireSupported(row);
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

    static boolean assessmentStep(TrainingExecution source) {
        return ("ANSWER".equals(source.action()) && "ANSWER".equals(source.currentStep()))
                || (java.util.Set.of("FREE_TEXT", "RESUME_ASSESSMENT").contains(source.action())
                        && "ASSESSING_FORMAL_ANSWER".equals(source.currentStep()));
    }

    static boolean canCarry(TrainingTask task, TrainingExecution row, OffsetDateTime now) {
        TrainingBudget.Node node = continuationNode(row);
        return node != null
                && decisionPending(task, row)
                && now.isBefore(row.deadlineAt())
                && TrainingBudget.hasLedger(row.budget())
                && TrainingBudget.hasLedger(task.budget())
                && continuationBudgetAvailable(row, TrainingBudget.readExecution(row.budget()), node)
                && continuationBudgetAvailable(row, TrainingBudget.readTask(task.budget()), node);
    }

    private static TrainingBudget.Node continuationNode(TrainingExecution source) {
        return switch (source.currentStep()) {
            case "EXPLAINING" -> TrainingBudget.Node.EXPLAINING;
            case "GENERATING_QUESTION", "GENERATING_FOLLOW_UP" -> TrainingBudget.Node.QUESTIONING;
            default -> null;
        };
    }

    private static boolean chainExhausted(TrainingExecution source, OffsetDateTime now, TrainingBudget.Node node) {
        return !now.isBefore(source.deadlineAt())
                || (source.budget() != null
                        && TrainingBudget.hasLedger(source.budget())
                        && !continuationBudgetAvailable(source, TrainingBudget.readExecution(source.budget()), node));
    }

    static boolean assessmentBudgetAvailable(TrainingBudget budget, TrainingExecution source) {
        return assessmentBudgetBlock(budget, source) == null;
    }

    // Task 与原链分别重验实际被拒绝的普通调用资源，链耗尽本身不能作为放弃理由。
    static ObjectNode assessmentBudgetBlock(TrainingBudget budget, TrainingExecution source) {
        ObjectNode block = budgetBlock(budget, TrainingBudget.Resource.CHAT, 1);
        if (block == null)
            block = budgetBlock(budget, TrainingBudget.Resource.TOKENS, TrainingBudget.Node.ASSESSING.output + 1L);
        if (block != null) return block;
        JsonNode blocked = blockedCall(source, "blockedAssessmentCall");
        if (blocked == null) return null;
        TrainingBudget.Resource resource =
                TrainingBudget.Resource.valueOf(blocked.path("resource").asText());
        block = budgetBlock(budget, resource, 1);
        if (block == null && resource == TrainingBudget.Resource.CHAT)
            block = budgetBlock(
                    budget,
                    TrainingBudget.Resource.TOKENS,
                    blocked.path("tokens").asLong());
        return block;
    }

    private static ObjectNode budgetBlock(TrainingBudget budget, TrainingBudget.Resource resource, long required) {
        long remaining = budget.remaining(resource);
        return remaining < required
                ? JSON.createObjectNode()
                        .put("resource", resource.name())
                        .put("remaining", remaining)
                        .put("required", required)
                : null;
    }

    private static JsonNode blockedCall(TrainingExecution source, String field) {
        if (source.budget() == null
                || !TrainingBudget.hasLedger(source.budget())
                || !"BUDGET_EXCEEDED".equals(source.errorCode())) return null;
        JsonNode blocked = TrainingBudget.readExecution(source.budget()).data.path(field);
        return blocked.path("schemaVersion").asInt(-1) == 1
                        && blocked.path("executionId").asLong(-1) == source.id()
                        && blocked.path("runVersion").asLong(-1) == source.runVersion()
                        && source.currentStep().equals(blocked.path("step").asText())
                ? blocked
                : null;
    }

    private static boolean continuationBudgetAvailable(
            TrainingExecution source, TrainingBudget budget, TrainingBudget.Node node) {
        if (node == TrainingBudget.Node.ASSESSING) return assessmentBudgetAvailable(budget, source);
        if (!modelBudgetAvailable(budget, node)) return false;
        JsonNode blocked = blockedCall(source, "blockedContinuationCall");
        if (blocked == null) return true;
        TrainingBudget.Resource resource =
                TrainingBudget.Resource.valueOf(blocked.path("resource").asText());
        try {
            budget.require(resource, blocked.path("tokens").asLong());
            return true;
        } catch (TrainingBudget.Exhausted exhausted) {
            return false;
        }
    }

    private static boolean modelBudgetAvailable(TrainingBudget budget, TrainingBudget.Node node) {
        return budget.remaining(TrainingBudget.Resource.CHAT) > 0
                && budget.remaining(TrainingBudget.Resource.TOKENS) > node.output;
    }

    private TrainingExecution assessmentLeaf(TrainingTask task) {
        Long id = turns.currentTurnId(task);
        if (id == null) return null;
        TrainingTurn turn = turns.findTurn(task.ownerUserId(), id).orElse(null);
        if (turn == null
                || !turns.isCurrent(task, turn, TrainingTurnStatus.ANSWERED)
                || !turns.canEvaluatePending(task.ownerUserId(), turn)
                || turn.answerExecutionId() == null) return null;
        return executions.findAssessmentLeaf(task, id, turn.answerExecutionId()).orElse(null);
    }

    private boolean isAssessmentLeaf(TrainingTask task, TrainingExecution source) {
        TrainingExecution leaf = assessmentLeaf(task);
        return leaf != null && leaf.id().equals(source.id());
    }

    private static boolean isLocalGeneralAssessment(TrainingTask task, TrainingExecution source) {
        return "LOCAL".equals(task.sourceMode())
                && "GENERAL".equals(source.actualSourceMode())
                && assessmentStep(source);
    }

    private void requireAssessmentMode(TrainingTask task, TrainingExecution source, String requestedMode) {
        if (!"LOCAL".equals(task.sourceMode())
                || !assessmentStep(source)
                || !TrainingBudget.hasLedger(task.budget())
                || !TrainingBudget.hasLedger(source.budget())
                || TrainingLocalAccess.explicitlyIndependent(source.result())) throw TrainingPlanService.ineligible();
        TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), source.turnId())
                .orElseThrow(TrainingPlanService::ineligible);
        TrainingGeneralAuthorization.requireAssessment(
                executions,
                task,
                turn,
                source,
                planRepository,
                plans,
                turns,
                local.orElseThrow(TrainingPlanService::ineligible),
                !"LOCAL".equals(requestedMode));
    }

    private static boolean assessmentChainExhausted(
            TrainingExecution source, OffsetDateTime now, String requestedMode) {
        return !now.isBefore(source.deadlineAt())
                || (TrainingBudget.hasLedger(source.budget())
                        && !assessmentBudgetAvailable(
                                TrainingBudget.readExecution(source.budget()), source, requestedMode));
    }

    private static boolean assessmentBudgetAvailable(
            TrainingBudget budget, TrainingExecution source, String requestedMode) {
        if (!"GENERAL".equals(requestedMode) || "GENERAL".equals(source.actualSourceMode()))
            return assessmentBudgetAvailable(budget, source);
        // GENERAL 不执行检索；仍需继承原链 Chat/Token 及 Task 累计消耗。
        return modelBudgetAvailable(budget, TrainingBudget.Node.ASSESSING);
    }

    void continueIfEligibleAfterResume(TrainingTask task, boolean sourceAvailable) {
        TrainingExecution latest = assessmentLeaf(task);
        if (latest == null && turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())) return;
        if (latest == null) latest = questions.firstQuestionSource(task);
        if (latest == null)
            latest = executions.findLatestPendingContinuation(task).orElse(null);
        if (latest == null)
            latest = executions.findLatest(task.ownerUserId(), task.id()).orElse(null);
        if (latest != null && !"REVIEW_CHALLENGE".equals(latest.action())) {
            Request request = new Request(latest.id(), task.stateVersion());
            continueLocked(
                    task,
                    UUID.randomUUID(),
                    request,
                    TrainingRequestIdentity.canonical("RETRY", request),
                    true,
                    sourceAvailable,
                    null);
        }
    }

    private TrainingExecution continueLocked(
            TrainingTask task,
            UUID requestId,
            Request request,
            TrainingRequestIdentity.Canonical identity,
            boolean resuming,
            boolean sourceAvailable,
            String requestedMode) {
        long owner = task.ownerUserId();
        long taskId = task.id();
        TrainingExecution source =
                executions.lockOwned(owner, taskId, request.executionId()).orElseThrow();
        // 普通续步仍严格检查最新业务事实；首题仅能通过持久承接事实跨越草稿及暂停版本。
        TrainingExecution first = questions.firstQuestionSource(task);
        boolean inheritedFirst = first != null && first.id().equals(source.id());
        boolean review = TrainingActionMatrix.reviewing(source.action(), source.currentStep());
        long sourceVersion = resuming ? task.stateVersion() - 2 : task.stateVersion();
        // REPLAN 只有原基准与成对暂停恢复版本仍匹配时，才能跨过普通续步的精确版本限制。
        boolean versionEligible = "REPLAN".equals(source.action())
                ? plans.matchesReplanContinuation(task, source)
                : inheritedFirst
                        || assessmentStep(source)
                        || review
                        || decisionPending(task, source)
                        || source.expectedStateVersion() == sourceVersion;
        if (!dispatch.canAdmit(source) || (requestedMode != null && (!sourceAvailable || !assessmentStep(source))))
            return null;
        if ((!sourceAvailable && !TrainingLocalAccess.explicitlyIndependent(source.result()))
                || task.stateVersion() != request.stateVersion()
                || !versionEligible
                || (assessmentStep(source) && source.expectedStateVersion() > task.stateVersion())
                || (source.status() != TrainingExecutionStatus.FAILED
                        && source.status() != TrainingExecutionStatus.CANCELLED)
                || executions.findActive(owner, taskId).isPresent()
                || (assessmentStep(source)
                        ? !isAssessmentLeaf(task, source)
                        : (!inheritedFirst
                                && !review
                                && !decisionPending(task, source)
                                && executions
                                        .findLatest(owner, taskId)
                                        .filter(latest -> latest.id().equals(source.id()))
                                        .isEmpty()))
                || executions.hasRetry(source)
                || !queue.eligible(task, source)) {
            return null;
        }
        OffsetDateTime now = executions.databaseTime();
        if (review
                && (!modelBudgetAvailable(TrainingBudget.readExecution(source.budget()), TrainingBudget.Node.ASSESSING)
                        || !modelBudgetAvailable(
                                TrainingBudget.readTask(task.budget()), TrainingBudget.Node.ASSESSING))) return null;
        if ((assessmentStep(source)
                        && (assessmentChainExhausted(source, now, requestedMode)
                                || (TrainingBudget.hasLedger(task.budget())
                                        && !assessmentBudgetAvailable(
                                                TrainingBudget.readTask(task.budget()), source, requestedMode))))
                || !now.isBefore(source.deadlineAt())
                || ("FINISH_TRAINING".equals(source.action())
                        && source.budget() != null
                        && TrainingBudget.hasLedger(source.budget())
                        && !TrainingBudget.readExecution(source.budget()).hasReportCallBudget())) {
            return null;
        }
        if (decisionPending(task, source) && source.budget() != null && TrainingBudget.hasLedger(source.budget())) {
            TrainingBudget.Node node = continuationNode(source);
            if (!continuationBudgetAvailable(source, TrainingBudget.readExecution(source.budget()), node)
                    || (TrainingBudget.hasLedger(task.budget())
                            && !continuationBudgetAvailable(source, TrainingBudget.readTask(task.budget()), node)))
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
        if (requestedMode != null || isLocalGeneralAssessment(task, source)) {
            try {
                requireAssessmentMode(task, source, requestedMode);
            } catch (TrainingAdmission.Rejected rejected) {
                if (resuming) return null;
                throw rejected;
            }
        }
        if (TrainingActionMatrix.reporting(source.action(), source.currentStep())) reports.scope(task, source);
        String result = retryResult(source);
        if (requestedMode != null) {
            ObjectNode retained = result == null
                    ? (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task))
                    : (ObjectNode) JSON.readTree(result);
            retained.put("requiresLocalAccess", true);
            result = retained.toString();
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
                requestedMode == null ? source.actualSourceMode() : requestedMode,
                identity.input(),
                result,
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
        dispatch.requireSupported(row);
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
