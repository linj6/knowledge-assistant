package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingReportRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingReportCheckpoint {
    public enum Action {
        FINISH_TRAINING,
        RESTART_FIRST_REPORT,
        REGENERATE_REPORT,
        SUPPLEMENT_REPORT,
        UPDATE_REPORT
    }

    public record Request(Action action, long stateVersion, String completionReason) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingReportRepository reports;
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingTurnRepository turns;

    TrainingReportCheckpoint(
            TrainingReportRepository reports,
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingDispatch dispatch) {
        this.reports = reports;
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.dispatch = dispatch;
        this.turns = turns;
    }

    @Transactional
    public TrainingExecution admit(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = source.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("REPORT", request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            if (!identity.fingerprint().equals(existing.requestFingerprint())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return existing;
        }
        if (!source.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || executions.findActive(owner, taskId).isPresent()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingReport previous = reports.findReport(owner, taskId).orElse(null);
        TrainingExecution original = null;
        if (request.action() == Action.RESTART_FIRST_REPORT) {
            original = requireRestart(task, request, previous);
        } else if (request.action() == Action.FINISH_TRAINING) {
            if (!TrainingStateRules.canTransitionTask(task.status(), TrainingTaskStatus.FINISHING)
                    || previous != null
                    || !"EARLY_FINISH".equals(request.completionReason())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
            }
            // 本入口处理显式提前结束。正常结束在后续节点确定完成资格后接入。
            if (turns.currentTurnId(task) != null) {
                TrainingTurn turn = turns.lockOwned(owner, taskId, turns.currentTurnId(task))
                        .orElseThrow();
                if (turn.status() == TrainingTurnStatus.WAITING_ANSWER) {
                    turns.finishUnanswered(owner, taskId, turn.id(), TrainingTurnStatus.CLOSED);
                }
            }
            executions.abandonAssessmentContinuations(task);
            tasks.beginReport(task, request.completionReason());
            task = tasks.findTask(owner, taskId).orElseThrow();
        } else if (task.status() != TrainingTaskStatus.COMPLETED
                || request.completionReason() != null
                || !updateEligible(request.action(), task, previous)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        OffsetDateTime now = executions.databaseTime();
        ObjectNode result = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()));
        result.set(
                "continuation",
                original == null
                        ? JSON.valueToTree(new TrainingContinuation(
                                task.activePlanVersion(),
                                task.currentModuleId(),
                                task.currentPointId(),
                                turns.currentTurnId(task),
                                task.outcomeVersion()))
                        : JSON.readTree(original.result()).path("continuation"));
        long executionId = tasks.nextId();
        TrainingExecution row = new TrainingExecution(
                executionId,
                taskId,
                owner,
                turns.currentTurnId(task),
                requestId,
                identity.fingerprint(),
                original == null ? request.action().name() : Action.FINISH_TRAINING.name(),
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "REPORTING",
                0L,
                null,
                task.sourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(executionId),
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
        dispatch.afterCommit(row.id());
        return row;
    }

    private TrainingExecution requireRestart(TrainingTask task, Request request, TrainingReport previous) {
        if (task.status() != TrainingTaskStatus.FINISHING || previous != null || request.completionReason() != null) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingExecution latest = executions
                .findLatest(task.ownerUserId(), task.id())
                .filter(row -> Action.FINISH_TRAINING.name().equals(row.action()))
                .filter(row -> "REPORTING".equals(row.currentStep()))
                .filter(row -> row.status() == TrainingExecutionStatus.FAILED
                        || row.status() == TrainingExecutionStatus.CANCELLED)
                .filter(row -> task.stateVersion().equals(row.expectedStateVersion()))
                .filter(row -> TrainingContinuation.matches(task, row, turns.currentTurnId(task)))
                .orElseThrow(() -> new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE));

        // 优先沿原续步恢复。只有固定期限或逻辑执行的报告调用额度已耗尽，才允许另行发起。
        if (executions.databaseTime().isBefore(latest.deadlineAt())
                && TrainingBudget.readExecution(latest.budget()).hasReportCallBudget()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingBudget.readTask(task.budget()).require(TrainingBudget.Resource.CHAT, 1);
        return latest;
    }

    private boolean updateEligible(Action action, TrainingTask task, TrainingReport previous) {
        if (previous == null) {
            return false;
        }
        return switch (action) {
            case REGENERATE_REPORT -> previous.sourceOutcomeVersion().equals(task.outcomeVersion());
            case SUPPLEMENT_REPORT -> "DEGRADED".equals(previous.reportQuality())
                    && previous.sourceOutcomeVersion().equals(task.outcomeVersion());
            case UPDATE_REPORT -> previous.sourceOutcomeVersion() < task.outcomeVersion();
            case FINISH_TRAINING, RESTART_FIRST_REPORT -> false;
        };
    }

    public TrainingWorker.StepResult result(TrainingExecution generation, TrainingReport report) {
        String patch = JSON.createObjectNode()
                .put("reportOutcomeVersion", report.sourceOutcomeVersion())
                .toString();
        return new TrainingWorker.StepResult("FINISHED", patch, true, task -> {
            if (!"REPORTING".equals(generation.currentStep())
                    || !task.id().equals(report.taskId())
                    || !Objects.equals(task.completionReason(), report.completionReason())
                    || !Objects.equals(task.activePlanVersion(), report.planVersion())
                    || !task.outcomeVersion().equals(report.sourceOutcomeVersion())) {
                throw new IllegalStateException("Training report scope has changed");
            }
            TrainingReport previous =
                    reports.findReport(task.ownerUserId(), task.id()).orElse(null);
            boolean first = task.status() == TrainingTaskStatus.FINISHING;
            boolean eligible =
                    switch (generation.action()) {
                        case "FINISH_TRAINING" -> first && previous == null;
                        case "REGENERATE_REPORT" -> !first
                                && previous != null
                                && previous.sourceOutcomeVersion().equals(task.outcomeVersion());
                        case "SUPPLEMENT_REPORT" -> !first
                                && previous != null
                                && "DEGRADED".equals(previous.reportQuality())
                                && previous.sourceOutcomeVersion().equals(task.outcomeVersion())
                                && !"DEGRADED".equals(report.reportQuality());
                        case "UPDATE_REPORT" -> !first
                                && previous != null
                                && previous.sourceOutcomeVersion() < task.outcomeVersion();
                        default -> false;
                    };
            if (!eligible) {
                throw new IllegalStateException("Training report action is ineligible");
            }
            if (("REGENERATE_REPORT".equals(generation.action()) || "SUPPLEMENT_REPORT".equals(generation.action()))
                    && !JSON.readTree(previous.statistics()).equals(JSON.readTree(report.statistics()))) {
                throw new IllegalStateException("Training report statistics have changed");
            }
            reports.save(report, previous);
            if (first) {
                tasks.completeReport(task, generation.id());
            } else {
                tasks.advanceStateVersion(task);
            }
        });
    }
}
