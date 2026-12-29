package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper.ScanPosition;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingPendingQueue {
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;
    private final TrainingExecutionPolicy policy;
    private final RetrievalStrategy strategy;

    public TrainingPendingQueue(
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingExecutionPolicy policy,
            @Value("${assistant.training.retrieval.strategy:HYBRID_RRF}") RetrievalStrategy strategy) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.turns = turns;
        this.policy = policy;
        this.strategy = TrainingBudget.requireTrainingStrategy(strategy);
    }

    List<Long> expiredCandidates() {
        return executions.pendingIds(true, 32);
    }

    List<TrainingExecution> candidates(ScanPosition after) {
        return executions.scanCandidates(false, after);
    }

    @Transactional
    public void expire(long id) {
        TrainingExecution locked = lockPending(id);
        if (locked != null) {
            executions.expirePending(locked);
        }
    }

    @Transactional
    public Optional<TrainingExecution> claim(long id, Predicate<TrainingExecution> supports) {
        TrainingExecution candidate = executions.findPending(id);
        if (candidate == null) {
            return Optional.empty();
        }
        TrainingLocalAccess.Locked source =
                localAccess.lock(candidate.ownerUserId(), candidate.taskId()).orElse(null);
        if (source == null) {
            return Optional.empty();
        }
        TrainingExecution locked = executions
                .lockOwned(candidate.ownerUserId(), candidate.taskId(), id)
                .filter(row -> row.status() == TrainingExecutionStatus.PENDING)
                .orElse(null);
        if (locked == null || executions.expirePending(locked)) {
            return Optional.empty();
        }
        TrainingTask task = source.task();
        if (!source.permits(locked)) {
            executions.fail(locked, "LOCAL_SOURCE_UNAVAILABLE");
            return Optional.empty();
        }
        if (task.stateVersion().equals(locked.expectedStateVersion())
                && eligible(task, locked)
                && supports.test(locked)
                && executions.tryClaimPending(locked)) {
            TrainingExecution claimed =
                    executions.findExecution(locked.ownerUserId(), id).orElseThrow();
            return pinRetrievalStrategy(task, claimed);
        }
        // 领取 SQL 执行前可能刚好越过期限。
        executions.expirePending(locked);
        return Optional.empty();
    }

    // 领取和换代在同一事务固定策略，重试由原链预算 JSONB 继承。
    Optional<TrainingExecution> pinRetrievalStrategy(TrainingTask task, TrainingExecution row) {
        if (!"LOCAL".equals(row.actualSourceMode())
                || !List.of(
                                "GENERATE_PLAN",
                                "GENERATING_PLAN_CANDIDATE",
                                "GENERATING_FIRST_QUESTION",
                                "ANSWER",
                                "FREE_TEXT",
                                "ASSESSING_FORMAL_ANSWER",
                                "REVIEWING_HISTORICAL_ASSESSMENT",
                                "GENERATING_QUESTION",
                                "GENERATING_FOLLOW_UP",
                                "EXPLAINING")
                        .contains(row.currentStep())
                || row.budget() == null
                || !TrainingBudget.hasLedger(row.budget())) {
            return Optional.of(row);
        }
        TrainingBudget chain = TrainingBudget.readExecution(row.budget());
        try {
            RetrievalStrategy effective = chain.effectiveRetrievalStrategy(strategy);
            chain.data.put("retrievalStrategy", effective.name());
            executions.writeBudget(row, chain.data.toString());
            return executions.findExecution(row.ownerUserId(), row.id());
        } catch (TrainingAdmission.Rejected invalid) {
            TrainingCallBudget.retire(tasks, executions, task, row);
            executions.fail(row, invalid.reason().name());
            return Optional.empty();
        }
    }

    private TrainingExecution lockPending(long id) {
        TrainingExecution candidate = executions.findPending(id);
        if (candidate == null
                || tasks.lockOwned(candidate.ownerUserId(), candidate.taskId()).isEmpty()) {
            return null;
        }
        return executions
                .lockOwned(candidate.ownerUserId(), candidate.taskId(), id)
                .filter(row -> row.status() == TrainingExecutionStatus.PENDING)
                .orElse(null);
    }

    boolean permitsExecution(TrainingExecution row) {
        return TrainingActionMatrix.business(row.action(), row.currentStep())
                && (!TrainingActionMatrix.dynamic(row.action(), row.currentStep()) || policy.permitsDynamic());
    }

    boolean eligible(TrainingTask task, TrainingExecution row) {
        if (!permitsExecution(row)) return false;
        if (!assessmentContinuationEligible(task, row)) return false;
        return switch (row.currentStep()) {
            case "GENERATING_PLAN_CANDIDATE" -> ("REPLAN".equals(row.action())
                    ? task.status() == TrainingTaskStatus.TRAINING
                            && task.activePlanVersion() != null
                            && Objects.equals(
                                    task.activePlanVersion(),
                                    TrainingPlanService.basis(row).version())
                    : "REGENERATE_PLAN".equals(row.action())
                            && task.activePlanVersion() == null
                            && (task.status() == TrainingTaskStatus.PLANNING
                                    || task.status() == TrainingTaskStatus.PLAN_REVIEW));
            case "GENERATING_FIRST_QUESTION" -> TrainingQuestionCheckpoint.isFirstQuestion(row)
                    && TrainingStateRules.canTrain(task, null)
                    && turns.currentTurnId(task) == null
                    && !turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())
                    && task.sourceMode().equals(row.actualSourceMode())
                    && TrainingContinuation.matches(task, row, null);
            case "ASSESSING_FORMAL_ANSWER" -> java.util.Set.of("FREE_TEXT", "RESUME_ASSESSMENT")
                            .contains(row.action())
                    && currentAnswer(task, row, TrainingTurnStatus.ANSWERED);
            case "GENERATING_QUESTION" -> (TrainingContinuation.userQuestion(row)
                            && turns.currentTurnId(task) == null
                            && TrainingStateRules.canTrain(task, null)
                            && TrainingContinuation.matches(task, row, null)
                            && !turns.hasUnprocessedAnswer(task.ownerUserId(), task.id()))
                    || (java.util.Set.of("ANSWER", "FREE_TEXT", "RESUME_ASSESSMENT", "RESUME_CONTINUATION")
                                    .contains(row.action()))
                            && TrainingContinuation.matches(task, row, turns.currentTurnId(task))
                            && TrainingStateRules.canTrain(task, null)
                            && row.turnId() != null
                            && turns.lockOwned(task.ownerUserId(), task.id(), row.turnId())
                                    .filter(turn -> turn.status() == TrainingTurnStatus.ASSESSED)
                                    .filter(turn -> executions.continuesAnswer(row, turn.answerExecutionId()))
                                    .isPresent();
            case "EXPLAINING" -> TrainingStateRules.canTrain(task, null)
                    && java.util.Set.of(
                                    "ANSWER",
                                    "FREE_TEXT",
                                    "RESUME_ASSESSMENT",
                                    "RESUME_CONTINUATION",
                                    "HINT",
                                    "EXPLAIN",
                                    "QUESTION")
                            .contains(row.action())
                    && TrainingContinuation.matches(task, row, turns.currentTurnId(task))
                    && (row.turnId() == null
                            ? TrainingContinuation.contextExplanation(row) && turns.currentTurnId(task) == null
                            : turns.lockOwned(task.ownerUserId(), task.id(), row.turnId())
                                    .filter(turn -> (turn.status() == TrainingTurnStatus.WAITING_ANSWER
                                                    || turn.status() == TrainingTurnStatus.ASSESSED
                                                    || turns.isAbandonedAssessment(task.ownerUserId(), turn))
                                            && turns.isCurrent(task, turn, turn.status()))
                                    .isPresent())
                    && !turns.hasUnprocessedAnswer(task.ownerUserId(), task.id());
            case "GENERATING_FOLLOW_UP" -> (java.util.Set.of(
                                    "ANSWER", "FREE_TEXT", "RESUME_ASSESSMENT", "RESUME_CONTINUATION")
                            .contains(row.action()))
                    && TrainingContinuation.matches(task, row, turns.currentTurnId(task))
                    && currentAnswer(task, row, TrainingTurnStatus.ASSESSED);
            case "REPORTING" -> TrainingStateRules.canGenerateReport(task, null)
                    && TrainingContinuation.matches(task, row, turns.currentTurnId(task));
            case "REVIEWING_HISTORICAL_ASSESSMENT" -> TrainingChallengeReview.eligible(task, row, executions, turns);
            case "GENERATE_PLAN", "ANSWER", "FREE_TEXT" -> eligibleAdmission(task, row);
            default -> false;
        };
    }

    // 已评价续步只能承接仍有效的原评价修订，源回执终态不可复活。
    private boolean assessmentContinuationEligible(TrainingTask task, TrainingExecution row) {
        if (row.result() == null) return !"RESUME_CONTINUATION".equals(row.action());
        tools.jackson.databind.json.JsonMapper json =
                tools.jackson.databind.json.JsonMapper.builder().build();
        tools.jackson.databind.JsonNode decision = json.readTree(row.result()).path("decisionContinuation");
        if (!decision.hasNonNull("sourceRevisionId")) return !"RESUME_CONTINUATION".equals(row.action());
        String revision = decision.path("sourceRevisionId").asText();
        long sourceId = decision.path("sourceExecutionId").asLong(-1);
        long turnId = decision.path("sourceTurnId").asLong(-1);
        return decision.path("schemaVersion").asInt(-1) == 1
                && Objects.equals(row.turnId(), turnId)
                && Objects.equals(task.sourceMode(), row.actualSourceMode())
                && decision.path("outcomeVersion").asLong(-1) == task.outcomeVersion()
                && switch (decision.path("action").asText()) {
                    case "FOLLOW_UP" -> "GENERATING_FOLLOW_UP".equals(row.currentStep());
                    case "NEW_QUESTION", "NEXT_POINT", "NEXT_MODULE" -> "GENERATING_QUESTION".equals(row.currentStep());
                    case "EXPLAIN" -> "EXPLAINING".equals(row.currentStep());
                    default -> false;
                }
                && "PENDING".equals(decision.path("status").asText())
                && executions
                        .lockOwned(task.ownerUserId(), task.id(), sourceId)
                        .filter(source -> source.result() != null)
                        .filter(source -> Objects.equals(source.turnId(), row.turnId())
                                && Objects.equals(source.actualSourceMode(), row.actualSourceMode()))
                        .filter(source -> {
                            tools.jackson.databind.JsonNode stored = json.readTree(source.result());
                            return decision.equals(stored.path("decisionContinuation"))
                                    && json.readTree(row.result())
                                            .path("continuation")
                                            .equals(stored.path("continuation"));
                        })
                        .isPresent()
                && turns.lockOwned(task.ownerUserId(), task.id(), turnId)
                        .filter(turn -> turn.status() == TrainingTurnStatus.ASSESSED && turn.assessment() != null)
                        .filter(turn -> executions.continuesAnswer(row, turn.answerExecutionId()))
                        .filter(turn -> {
                            tools.jackson.databind.JsonNode assessment = json.readTree(turn.assessment());
                            tools.jackson.databind.JsonNode revisions = assessment.path("revisions");
                            return revisions.isArray()
                                    && !revisions.isEmpty()
                                    && revision.equals(revisions
                                            .get(revisions.size() - 1)
                                            .path("revisionId")
                                            .asText())
                                    && (!assessment.hasNonNull("effectiveRevisionId")
                                            || revision.equals(assessment
                                                    .path("effectiveRevisionId")
                                                    .asText()));
                        })
                        .isPresent();
    }

    private boolean eligibleAdmission(TrainingTask task, TrainingExecution row) {
        return switch (row.action()) {
            case "GENERATE_PLAN" -> task.status() == TrainingTaskStatus.PLANNING;
            case "FREE_TEXT" -> TrainingStateRules.canTrain(task, null)
                    && Objects.equals(turns.currentTurnId(task), row.turnId());
            case "ANSWER" -> currentAnswer(task, row, TrainingTurnStatus.ANSWERED);
            default -> false;
        };
    }

    private boolean currentAnswer(TrainingTask task, TrainingExecution row, TrainingTurnStatus required) {
        return TrainingStateRules.canTrain(task, null)
                && row.turnId() != null
                && turns.lockOwned(task.ownerUserId(), task.id(), row.turnId())
                        .filter(turn -> turns.isCurrent(task, turn, required))
                        .filter(turn -> required != TrainingTurnStatus.ANSWERED
                                || (turns.canEvaluatePending(task.ownerUserId(), turn)
                                        && turn.assessment() == null
                                        && turn.userAnswer() != null
                                        && turn.answerSnapshot() != null))
                        .filter(turn -> executions.continuesAnswer(row, turn.answerExecutionId()))
                        .isPresent();
    }
}
