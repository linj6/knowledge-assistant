package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class TrainingAllowanceAdmission {
    public record Request(long stateVersion, UUID pointKey, TrainingBudget.Resource resource, long delta) {}

    private static final String ACTION = "ADD_ALLOWANCE";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingAssessmentAllowance points;

    TrainingAllowanceAdmission(
            TrainingTaskRepository tasks, TrainingExecutionRepository executions, TrainingAssessmentAllowance points) {
        this.tasks = tasks;
        this.executions = executions;
        this.points = points;
    }

    @Transactional
    public TrainingExecution add(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingTask task = tasks.lockOwned(owner, taskId).orElseThrow();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical(ACTION, request);
        TrainingExecution prior = executions.findRequest(owner, taskId, requestId);
        if (prior != null) {
            if (!ACTION.equals(prior.action()) || !identity.fingerprint().equals(prior.requestFingerprint())) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return prior;
        }
        if (task.stateVersion() != request.stateVersion()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.STALE_STATE);
        }
        if (task.status() == TrainingTaskStatus.CANCELLED
                || request.delta() <= 0
                || (request.pointKey() == null) == (request.resource() == null)
                || (request.pointKey() != null
                        && task.status() != TrainingTaskStatus.TRAINING
                        && task.status() != TrainingTaskStatus.PAUSED)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        if (request.pointKey() != null) {
            points.add(task, request.pointKey(), request.delta());
        } else {
            TrainingBudget budget = TrainingBudget.readTask(task.budget());
            budget.addAllowance(request.resource(), request.delta());
            tasks.writeBudget(task, budget.data.toString());
        }
        // 同步追加不投递 Worker。终态行只记录已提交请求及其结果。
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        String result = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("delta", request.delta())
                .put("requiresLocalAccess", false)
                .toString();
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                null,
                requestId,
                identity.fingerprint(),
                ACTION,
                TrainingExecutionStatus.SUCCESS,
                task.stateVersion(),
                "FINISHED",
                0L,
                null,
                null,
                identity.input(),
                result,
                null,
                TrainingBudget.initialExecution(id),
                0,
                0,
                now,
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
                now);
        executions.insertSynchronousResult(row);
        return executions.findExecution(owner, id).orElseThrow();
    }
}
