package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 显式处理已受理的历史质疑，原回执始终保留受理时的事实。 */
public class TrainingChallengeReview {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingLocalAccess access;
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;
    private final TrainingDispatch dispatch;

    TrainingChallengeReview(
            TrainingLocalAccess access,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingDispatch dispatch) {
        this.access = access;
        this.tasks = tasks;
        this.executions = executions;
        this.turns = turns;
        this.dispatch = dispatch;
    }

    public record Request(long receiptId, long stateVersion) {}

    @Transactional
    public TrainingExecution admit(long owner, long taskId, UUID requestId, Request request) {
        TrainingLocalAccess.Locked locked = access.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = locked.task();
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("REVIEW_CHALLENGE", request);
        TrainingExecution prior = executions.findRequest(owner, taskId, requestId);
        if (prior != null) {
            if (!prior.requestFingerprint().equals(identity.fingerprint()))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            return prior;
        }
        dispatch.requireDynamicOperation();
        if (!locked.sourceAvailable()
                || task.stateVersion() != request.stateVersion()
                || executions.findActive(owner, taskId).isPresent()) throw TrainingPlanService.ineligible();
        TrainingExecution receipt =
                executions.lockOwned(owner, taskId, request.receiptId()).orElseThrow(TrainingPlanService::ineligible);
        JsonNode challenge = challenge(receipt);
        ObjectNode result = (ObjectNode) JSON.readTree(TrainingLocalAccess.initial(task));
        result.putObject("reviewTarget")
                .put("schemaVersion", 1)
                .put("receiptId", receipt.id())
                .put("turnId", challenge.path("turnId").asText())
                .put("revisionId", challenge.path("revisionId").asText())
                .put("outcomeVersion", task.outcomeVersion());
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        TrainingExecution row = new TrainingExecution(
                id,
                taskId,
                owner,
                challenge.path("turnId").asLong(),
                requestId,
                identity.fingerprint(),
                "REVIEW_CHALLENGE",
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "REVIEWING_HISTORICAL_ASSESSMENT",
                0L,
                null,
                task.sourceMode(),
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
        if (!eligible(task, row, executions, turns)) throw TrainingPlanService.ineligible();
        dispatch.requireSupported(row);
        TrainingAdmission.insertContinuation(executions, row);
        dispatch.afterCommit(id);
        return row;
    }

    static JsonNode challenge(TrainingExecution receipt) {
        if (receipt.status() != TrainingExecutionStatus.SUCCESS
                || !"FINISHED".equals(receipt.currentStep())
                || !java.util.Set.of("FREE_TEXT", "CHALLENGE").contains(receipt.action())
                || receipt.result() == null) throw TrainingPlanService.ineligible();
        JsonNode challenge = JSON.readTree(receipt.result()).path("challenge");
        if (challenge.path("schemaVersion").asInt() != 1
                || !"PENDING_REVIEW".equals(challenge.path("status").asText())
                || !challenge.path("text").isTextual()
                || !challenge.path("revisionId").isTextual()
                || !challenge.path("turnId").isTextual()
                || challenge.path("turnId").asLong(-1) <= 0
                || ("CHALLENGE".equals(receipt.action())
                        && !receipt.turnId().equals(challenge.path("turnId").asLong())))
            throw TrainingPlanService.ineligible();
        return challenge;
    }

    static boolean eligible(
            TrainingTask task,
            TrainingExecution row,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns) {
        if (!TrainingActionMatrix.reviewing(row.action(), row.currentStep())
                || row.result() == null
                || !task.sourceMode().equals(row.actualSourceMode())
                || row.turnId() == null) return false;
        JsonNode target = JSON.readTree(row.result()).path("reviewTarget");
        long receiptId = target.path("receiptId").asLong(-1);
        if (target.path("schemaVersion").asInt() != 1
                || target.path("outcomeVersion").asLong(-1) != task.outcomeVersion()
                || receiptId <= 0
                || !row.turnId().toString().equals(target.path("turnId").asText())) return false;
        TrainingExecution receipt =
                executions.lockOwned(task.ownerUserId(), task.id(), receiptId).orElse(null);
        if (receipt == null) return false;
        JsonNode challenge = challenge(receipt);
        if (!target.path("revisionId").equals(challenge.path("revisionId"))
                || !target.path("turnId").equals(challenge.path("turnId"))) return false;
        for (TrainingExecution prior : executions.findReviews(task, receiptId)) {
            if (prior.status() == TrainingExecutionStatus.SUCCESS) return false;
            if (!prior.id().equals(row.id())
                    && !prior.id().equals(row.retryOfExecutionId())
                    && !executions.hasRetry(prior)) return false;
        }
        TrainingTurn turn =
                turns.lockOwned(task.ownerUserId(), task.id(), row.turnId()).orElse(null);
        if (turn == null
                || !TrainingStateRules.canCorrectHistory(task, null, turn)
                || turn.assessment() == null
                || turn.userAnswer() == null
                || turn.answerExecutionId() == null) return false;
        JsonNode effective = TrainingAssessmentOutcome.effective(JSON.readTree(turn.assessment()));
        return effective != null && target.path("revisionId").equals(effective.path("revisionId"));
    }
}
