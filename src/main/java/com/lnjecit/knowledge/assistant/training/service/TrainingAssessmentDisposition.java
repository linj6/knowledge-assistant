package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** K6 正式答卷处置，权威事实保存于同步成功的 Execution 回执。 */
@Service
public class TrainingAssessmentDisposition {
    public record Request(long executionId, long turnId, long stateVersion, boolean userConfirmed) {}

    private record Block(String reasonCode, ObjectNode fact) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingLocalAccess access;
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository plans;
    private final TrainingPlanService planService;
    private final Optional<TrainingLocalContext> local;
    private final TrainingDispatch dispatch;

    TrainingAssessmentDisposition(
            TrainingLocalAccess access,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local,
            TrainingDispatch dispatch) {
        this.access = access;
        this.tasks = tasks;
        this.executions = executions;
        this.turns = turns;
        this.plans = plans;
        this.planService = planService;
        this.local = local;
        this.dispatch = dispatch;
    }

    @Transactional
    public TrainingExecution abandonAssessment(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked locked = access.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("ABANDON_ASSESSMENT", request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!existing.requestFingerprint().equals(identity.fingerprint()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            return existing;
        }
        dispatch.requireDynamicOperation();
        if (!request.userConfirmed()
                || task.stateVersion() != request.stateVersion()
                || (task.status() != TrainingTaskStatus.TRAINING && task.status() != TrainingTaskStatus.PAUSED)
                || task.activePlanVersion() == null
                || task.currentPointId() == null
                || task.currentModuleId() == null
                || executions.findActive(owner, taskId).isPresent()) throw TrainingPlanService.ineligible();
        // 先锁来源执行，再锁当前答卷；Task 锁串行化放弃、恢复及成果提交。
        TrainingExecution source =
                executions.lockOwned(owner, taskId, request.executionId()).orElseThrow(TrainingPlanService::ineligible);
        if (!TrainingRetry.assessmentStep(source)
                || !Objects.equals(source.turnId(), request.turnId())
                || (source.status() != TrainingExecutionStatus.FAILED
                        && source.status() != TrainingExecutionStatus.CANCELLED)
                || source.expectedStateVersion() > task.stateVersion()
                || executions.hasRetry(source)) throw TrainingPlanService.ineligible();
        TrainingTurn turn =
                turns.lockOwned(owner, taskId, request.turnId()).orElseThrow(TrainingPlanService::ineligible);
        if (!turns.isCurrent(task, turn, TrainingTurnStatus.ANSWERED)
                || !turns.canEvaluatePending(owner, turn)
                || turn.assessment() != null
                || turn.answerSnapshot() == null
                || turn.userAnswer() == null
                || !executions.continuesAnswer(source, turn.answerExecutionId())
                || executions
                        .findAssessmentLeaf(task, turn.id(), turn.answerExecutionId())
                        .filter(leaf -> leaf.id().equals(source.id()))
                        .isEmpty()) throw TrainingPlanService.ineligible();
        Block block = blocker(locked, source, turn);
        if (block == null) throw TrainingPlanService.ineligible();

        // 不改 Turn、资格快照和 Mastery。版本递增与唯一处置回执同事务提交。
        TrainingCallBudget.retire(tasks, executions, task, source);
        tasks.abandonAssessment(task, turn.id(), turn.answerExecutionId());
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1).put("requiresLocalAccess", false);
        ObjectNode disposition = result.putObject("assessmentDisposition")
                .put("schemaVersion", 1)
                .put("status", "ABANDONED")
                .put("reasonCode", block.reasonCode())
                .put("userConfirmed", true)
                .put("taskId", taskId)
                .put("turnId", turn.id())
                .put("answerExecutionId", turn.answerExecutionId())
                .put("sourceExecutionId", source.id())
                .put("stateVersion", task.stateVersion() + 1)
                .put("outcomeVersion", task.outcomeVersion() + 1);
        disposition.set("blockingFact", block.fact());
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                turn.id(),
                requestId,
                identity.fingerprint(),
                "ABANDON_ASSESSMENT",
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

    private Block blocker(TrainingLocalAccess.Locked locked, TrainingExecution source, TrainingTurn turn) {
        TrainingTask task = locked.task();
        if ("LOCAL".equals(task.sourceMode())) {
            if (!locked.sourceAvailable() || localSourceUnavailable(task, source, turn)) {
                return new Block(
                        "LOCAL_SOURCE_UNAVAILABLE", JSON.createObjectNode().put("sourceUnavailable", true));
            }
            // 已执行评估在有限证据补查后仍不足，保留其实际失败事实，无需再次调用模型验证。
            if (source.status() == TrainingExecutionStatus.FAILED
                    && "LOCAL".equals(source.actualSourceMode())
                    && "LOCAL_INSUFFICIENT_EVIDENCE".equals(source.errorCode())) {
                return new Block(
                        "LOCAL_INSUFFICIENT_EVIDENCE", JSON.createObjectNode().put("errorCode", source.errorCode()));
            }
        }
        if (TrainingBudget.hasLedger(task.budget())) {
            ObjectNode fact = TrainingRetry.assessmentBudgetBlock(TrainingBudget.readTask(task.budget()), source);
            if (fact != null) return new Block("TASK_BUDGET_EXHAUSTED", fact);
        }
        // 瞬时失败、取消或单链耗尽仍可能合法恢复，不据此放弃正式答卷。
        return null;
    }

    private boolean localSourceUnavailable(TrainingTask task, TrainingExecution source, TrainingTurn turn) {
        if (local.isEmpty()) return false;
        TrainingLocalContext service = local.orElseThrow();
        try {
            service.intentDependencies(task, source);
            planService.requirePlanSource(task, turn.planVersion(), true);
            if (!Objects.equals(task.activePlanVersion(), turn.planVersion()))
                planService.requirePlanSource(task, task.activePlanVersion(), true);
            if ("LOCAL".equals(turn.actualSourceMode())) service.questionDependencies(task, turn);
            for (TrainingVerificationTargets.Target target :
                    TrainingVerificationTargets.read(turn, task.ownerUserId(), turns)) {
                TrainingTurn basis = turns.findTurn(task.ownerUserId(), target.sourceTurnId())
                        .orElseThrow(TrainingPlanService::ineligible);
                service.questionDependencies(task, basis);
                service.revisionDependencies(task, TrainingLocalContext.effectiveRevision(basis));
            }
        } catch (TrainingAdmission.Rejected rejected) {
            if (rejected.reason() == TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) return true;
            // 不把非法结构、计划或其他技术异常当作资料失权。
        }
        if ("GENERAL".equals(source.actualSourceMode())) {
            TrainingKnowledgePoint point = plans.findKnowledgePoint(task.ownerUserId(), task.currentPointId())
                    .filter(row -> row.taskId().equals(task.id())
                            && row.planVersion().equals(task.activePlanVersion())
                            && row.pointKey().equals(turn.pointKey()))
                    .orElseThrow(TrainingPlanService::ineligible);
            try {
                TrainingGeneralAuthorization.require(executions, task, point);
            } catch (TrainingAdmission.Rejected rejected) {
                if (rejected.reason() == TrainingAdmission.Rejection.INELIGIBLE) return true;
                throw rejected;
            }
        }
        return false;
    }
}
