package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class TrainingCheckpoint {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingTurnRepository turns;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingPendingQueue queue;
    private final TrainingAssessmentAllowance assessmentAllowance;

    TrainingCheckpoint(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingPendingQueue queue,
            TrainingAssessmentAllowance assessmentAllowance,
            TrainingTurnRepository turns) {
        this.tasks = tasks;
        this.turns = turns;
        this.localAccess = localAccess;
        this.executions = executions;
        this.queue = queue;
        this.assessmentAllowance = assessmentAllowance;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean eligible(TrainingExecution generation) {
        Optional<Locked> locked = lock(generation);
        if (locked.isPresent()
                && ("GENERATING_FIRST_QUESTION".equals(generation.currentStep())
                        || "GENERATING_FOLLOW_UP".equals(generation.currentStep())
                        || "GENERATING_QUESTION".equals(generation.currentStep()))) {
            assessmentAllowance.requireCurrentPoint(locked.get().task());
        }
        return locked.isPresent();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<TrainingExecution> commit(TrainingExecution generation, TrainingWorker.StepResult result) {
        return commit(generation, result, null, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    Optional<TrainingExecution> commitAssistance(
            TrainingExecution generation,
            TrainingWorker.StepResult result,
            TrainingAnswerQualification.DeliveredContent kind,
            TrainingAnswerQualification.Impact proposed,
            String content) {
        return commit(generation, result, Objects.requireNonNull(kind), proposed, content);
    }

    private Optional<TrainingExecution> commit(
            TrainingExecution generation,
            TrainingWorker.StepResult result,
            TrainingAnswerQualification.DeliveredContent kind,
            TrainingAnswerQualification.Impact proposed,
            String content) {
        Optional<Locked> locked = lock(generation);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        TrainingTask task = locked.get().task();
        // 已裁决续步的提交只能交付该动作，不能用另一份裁决或评价覆盖原事实。
        TrainingExecution current = locked.get().execution();
        if (current.result() != null) {
            tools.jackson.databind.JsonNode decision =
                    JSON.readTree(current.result()).path("decisionContinuation");
            if (decision.hasNonNull("sourceRevisionId")) {
                ObjectNode delivered = ((ObjectNode) decision).deepCopy().put("status", "DELIVERED");
                if (!result.finished()
                        || result.patch() == null
                        || !delivered.equals(JSON.readTree(result.patch()).path("decisionContinuation"))) {
                    throw TrainingPlanService.ineligible();
                }
            }
        }
        String assistance = null;
        if (kind != null) {
            if (generation.turnId() == null || !locked.get().localSourceAvailable())
                throw TrainingPlanService.ineligible();
            TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), generation.turnId())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!turns.isCurrent(task, turn, turn.status())) throw TrainingPlanService.ineligible();
            assistance = TrainingAnswerQualification.delivery(turn, kind, proposed, content);
            if (result.patch() != null) {
                tools.jackson.databind.JsonNode audit =
                        JSON.readTree(result.patch()).path("explanationEvidence");
                if (audit.isObject()) {
                    ObjectNode event = (ObjectNode) JSON.readTree(assistance);
                    ((ObjectNode) event.path("events").get(0)).set("evidenceAudit", audit);
                    assistance = event.toString();
                }
            }
        }
        // 业务成果及其交互序号与续步 CAS 共用短事务。
        TrainingCallBudget.retire(tasks, executions, task, locked.get().execution());
        Long priorBinding =
                turns.currentBinding(task).map(TrainingExecution::id).orElse(null);
        result.write().accept(task);
        TrainingTask updated = tasks.findTask(task.ownerUserId(), task.id()).orElseThrow();
        String patch = result.patch();
        if (!Objects.equals(task.activePlanVersion(), updated.activePlanVersion())
                || !Objects.equals(task.currentModuleId(), updated.currentModuleId())
                || !Objects.equals(task.currentPointId(), updated.currentPointId())
                || !Objects.equals(task.currentTurnId(), updated.currentTurnId())) {
            ObjectNode changed = patch == null ? JSON.createObjectNode() : (ObjectNode) JSON.readTree(patch);
            TrainingPositionChange.record(
                    changed,
                    task,
                    updated.activePlanVersion(),
                    updated.currentModuleId(),
                    updated.currentPointId(),
                    updated.currentTurnId(),
                    updated.stateVersion(),
                    priorBinding);
            if (TrainingQuestionCheckpoint.isFirstQuestion(generation)
                    && locked.get().execution().result() != null
                    && JSON.readTree(locked.get().execution().result()).has("positionChange")) {
                // 保留确认事务原有的位置事实，真实题目提交时追加新的位置事实。
                changed.set("questionPositionChange", changed.remove("positionChange"));
            }
            patch = changed.toString();
        }
        // 重试链交付时同步关闭原评估续步，避免历史源仍被误认为待交付。
        if (patch != null) {
            tools.jackson.databind.JsonNode decision = JSON.readTree(patch).path("decisionContinuation");
            if ("DELIVERED".equals(decision.path("status").asText()) && decision.hasNonNull("sourceRevisionId")) {
                long sourceId = decision.path("sourceExecutionId").asLong();
                if (sourceId != generation.id()) {
                    executions.deliverContinuation(
                            generation,
                            sourceId,
                            decision.path("sourceRevisionId").asText());
                }
            }
        }
        executions.commitStep(
                generation, updated.stateVersion(), result.nextStep(), patch, result.finished(), assistance);
        if (patch != null) {
            var delivery = JSON.readTree(patch);
            if (delivery.has("explanation")) executions.recordInteraction(generation, "EXPLANATION", false);
            if (delivery.path("intentRecognition").has("clarificationQuestion"))
                executions.recordInteraction(generation, "CLARIFICATION", false);
            if (delivery.has("clarification")) executions.recordInteraction(generation, "CLARIFICATION", false);
            if (delivery.has("challengeReview")) executions.recordInteraction(generation, "CHALLENGE_REVIEW", false);
        }
        return executions.findExecution(task.ownerUserId(), generation.id());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(TrainingExecution generation, String reason) {
        lock(generation).ifPresent(locked -> {
            TrainingCallBudget.retire(tasks, executions, locked.task(), locked.execution());
            executions.fail(generation, reason);
        });
    }

    record Locked(TrainingTask task, TrainingExecution execution, boolean localSourceAvailable) {}

    Optional<Locked> lock(TrainingExecution generation) {
        long owner = generation.ownerUserId();
        long taskId = generation.taskId();
        // 按知识库、任务、执行的顺序加锁，重新校验来源及代次。
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElse(null);
        if (source == null) {
            return Optional.empty();
        }
        TrainingTask task = source.task();
        return executions
                .lockOwned(owner, taskId, generation.id())
                .filter(source::permits)
                .filter(row -> !"LOCAL".equals(task.sourceMode())
                        || TrainingLocalAccess.sameDependency(row.result(), generation.result()))
                .filter(row -> queue.eligible(task, row))
                .filter(row -> TrainingStateRules.canWriteWorkerResult(
                        task,
                        row,
                        generation.runVersion(),
                        generation.expectedStateVersion(),
                        generation.currentStep(),
                        executions.databaseTime()))
                .map(row -> new Locked(task, row, source.sourceAvailable()));
    }
}
