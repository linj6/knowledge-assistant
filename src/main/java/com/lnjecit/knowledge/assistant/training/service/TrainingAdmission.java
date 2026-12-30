package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.knowledge.entity.KnowledgeBase;
import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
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
import java.util.UUID;
import org.postgresql.util.PSQLException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Service
public class TrainingAdmission {

    public enum Action {
        GENERATE_PLAN,
        ANSWER,
        FREE_TEXT
    }

    public enum Rejection {
        NOT_FOUND,
        REQUEST_CONFLICT,
        TASK_BUSY,
        OWNER_BUSY,
        STALE_STATE,
        ASSESSMENT_LIMIT,
        INVALID_INPUT,
        INVALID_PLAN,
        INVALID_QUESTION,
        INVALID_INTENT,
        INVALID_QUESTION_EVIDENCE,
        LOCAL_SOURCE_UNAVAILABLE,
        LOCAL_INSUFFICIENT_EVIDENCE,
        LOCAL_RETRIEVAL_FAILED,
        LOCAL_RETRIEVAL_TIMEOUT,
        MODEL_UNAVAILABLE,
        MODEL_TIMEOUT,
        MODEL_RATE_LIMITED,
        MODEL_FAILED,
        BUDGET_EXCEEDED,
        INELIGIBLE
    }

    public static final class Rejected extends RuntimeException {
        private final Rejection reason;

        Rejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() {
            return reason;
        }
    }

    public record Create(
            String topic,
            String goal,
            String knowledgeLevel,
            String requirements,
            String difficulty,
            String sourceMode,
            Long knowledgeBaseId,
            String targetMastery) {}

    public record Command(
            Action action,
            long taskId,
            Long turnId,
            long expectedStateVersion,
            String text,
            JsonNode preconditions,
            boolean allowGeneral,
            Long retryOf,
            JsonNode parameters) {}

    public record Accepted(TrainingTask task, TrainingExecution execution) {}

    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingPlanRepository plans;
    private final TrainingTurnRepository turns;
    private final TrainingAssessmentAllowance assessmentAllowance;
    private final TrainingAnswerQualification qualification;
    private final KnowledgeBaseRepository knowledgeBases;
    private final TrainingDispatch dispatch;
    private final TransactionTemplate transaction;

    public TrainingAdmission(
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns,
            KnowledgeBaseRepository knowledgeBases,
            TrainingLocalAccess localAccess,
            TrainingDispatch dispatch,
            TrainingAssessmentAllowance assessmentAllowance,
            TrainingAnswerQualification qualification,
            PlatformTransactionManager manager) {
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.plans = plans;
        this.turns = turns;
        this.assessmentAllowance = assessmentAllowance;
        this.qualification = qualification;
        this.knowledgeBases = knowledgeBases;
        this.dispatch = dispatch;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** owner 来自已经认证的调用方。 */
    public Accepted createGeneral(long owner, UUID key, Create request) {
        if (request == null || !"GENERAL".equals(request.sourceMode())) {
            throw new Rejected(Rejection.INELIGIBLE);
        }
        return create(owner, key, request);
    }

    public Accepted createLocal(long owner, UUID key, Create request) {
        if (request == null || !"LOCAL".equals(request.sourceMode())) {
            throw new Rejected(Rejection.INELIGIBLE);
        }
        return create(owner, key, request);
    }

    public Accepted create(long owner, UUID key, Create input) {
        requireIdentity(owner, key);
        Create request;
        try {
            request = TrainingInput.normalize(input);
        } catch (IllegalArgumentException failure) {
            throw new Rejected(Rejection.INVALID_INPUT);
        }
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("create", request);
        try {
            return transaction.execute(status -> {
                Accepted replay = replayCreate(owner, key, identity);
                if (replay != null) {
                    return replay;
                }
                TrainingPlanningNode.Request planning = TrainingPlanningNode.initialRequest(request);
                if (planning.minimumTokens() > planning.node().total) {
                    throw new Rejected(Rejection.BUDGET_EXCEEDED);
                }
                String source = request.sourceMode();
                Long kbId = request.knowledgeBaseId();
                if (!("LOCAL".equals(source) && kbId != null || "GENERAL".equals(source) && kbId == null)) {
                    throw new Rejected(Rejection.INELIGIBLE);
                }
                String name = null;
                if (kbId != null) {
                    if (!knowledgeBases.lockOwnedActive(kbId, owner)) {
                        Accepted concurrent = replayCreate(owner, key, identity);
                        if (concurrent != null) {
                            return concurrent;
                        }
                        throw new Rejected(Rejection.NOT_FOUND);
                    }
                    KnowledgeBase kb = knowledgeBases.findByIdAndOwner(kbId, owner);
                    name = kb.getName();
                }
                long taskId = tasks.nextId();
                TrainingTask task = new TrainingTask(
                        taskId,
                        owner,
                        request.topic(),
                        request.goal(),
                        request.knowledgeLevel(),
                        request.requirements(),
                        request.difficulty(),
                        source,
                        kbId,
                        name,
                        TrainingTaskStatus.PLANNING,
                        null,
                        null,
                        null,
                        null,
                        0L,
                        key,
                        identity.fingerprint(),
                        request.targetMastery(),
                        null,
                        0L,
                        0L,
                        null,
                        TrainingBudget.initialTask(),
                        null,
                        null,
                        null);
                tasks.insertTask(task);
                TrainingRequestIdentity.Canonical initial = TrainingRequestIdentity.canonical(
                        "initial-execution", new InitialExecution(taskId, Action.GENERATE_PLAN, 0L, request));
                return persist(
                        tasks.findTask(owner, taskId).orElseThrow(), key, Action.GENERATE_PLAN, null, initial, source);
            });
        } catch (RuntimeException ex) {
            return switch (constraint(ex)) {
                case "training_task_owner_user_id_create_request_id_key" -> transaction.execute(
                        status -> requireReplay(replayCreate(owner, key, identity), ex));
                case "training_execution_active_owner_uq" -> throw new Rejected(Rejection.OWNER_BUSY);
                default -> throw ex;
            };
        }
    }

    private record InitialExecution(long taskId, Action action, long expectedStateVersion, Create request) {}

    public Accepted accept(long owner, UUID key, Command request) {
        return accept(owner, key, request, false);
    }

    // 内部装配使用完整受理事务，B.5 后继节点闭合后才开放正式入口。
    Accepted acceptInternal(long owner, UUID key, Command request) {
        return accept(owner, key, request, true);
    }

    private Accepted accept(long owner, UUID key, Command request, boolean internal) {
        requireIdentity(owner, key);
        TrainingRequestIdentity.Canonical identity = TrainingRequestIdentity.canonical("execution", request);
        try {
            return transaction.execute(status -> {
                TrainingLocalAccess.Locked source =
                        localAccess.lock(owner, request.taskId()).orElseThrow(() -> new Rejected(Rejection.NOT_FOUND));
                TrainingTask task = source.task();
                Accepted replay = replayExecution(task, key, identity);
                if (replay != null) {
                    return replay;
                }
                if (!source.sourceAvailable()) {
                    throw new Rejected(Rejection.NOT_FOUND);
                }
                if (task.stateVersion() != request.expectedStateVersion()) {
                    throw new Rejected(Rejection.STALE_STATE);
                }
                if (executions.findActive(owner, task.id()).isPresent()) {
                    throw new Rejected(Rejection.TASK_BUSY);
                }
                checkNewCommand(task, request);
                if (!internal && !dispatch.formalDynamicEnabled()) {
                    throw new Rejected(Rejection.INELIGIBLE);
                }
                String actualMode = task.sourceMode();
                if (request.allowGeneral() && "LOCAL".equals(task.sourceMode())) {
                    if (request.action() != Action.ANSWER) throw new Rejected(Rejection.INELIGIBLE);
                    TrainingKnowledgePoint point = plans.findKnowledgePoint(owner, task.currentPointId())
                            .orElseThrow(TrainingPlanService::ineligible);
                    TrainingGeneralAuthorization.require(executions, task, point);
                    actualMode = "GENERAL";
                }
                if (request.action() == Action.ANSWER) {
                    tasks.advanceOutcome(task);
                    task = tasks.findTask(owner, task.id()).orElseThrow();
                }
                Accepted accepted =
                        persist(task, key, request.action(), request.turnId(), identity, actualMode, !internal);
                if (request.action() == Action.ANSWER) {
                    TrainingTurn turn =
                            turns.lockOwned(owner, task.id(), request.turnId()).orElseThrow();
                    String snapshot = qualification.freeze(task, turn, accepted.execution(), identity.input());
                    turns.acceptAnswer(
                            owner,
                            task.id(),
                            request.turnId(),
                            accepted.execution().id(),
                            request.text(),
                            snapshot);
                    return new Accepted(tasks.findTask(owner, task.id()).orElseThrow(), accepted.execution());
                }
                return accepted;
            });
        } catch (RuntimeException ex) {
            return switch (constraint(ex)) {
                case "training_execution_task_id_request_id_key" -> transaction.execute(status -> requireReplay(
                        replayExecution(
                                tasks.findTask(owner, request.taskId())
                                        .orElseThrow(() -> new Rejected(Rejection.NOT_FOUND)),
                                key,
                                identity),
                        ex));
                case "training_execution_active_task_uq" -> throw new Rejected(Rejection.TASK_BUSY);
                case "training_execution_active_owner_uq" -> throw new Rejected(Rejection.OWNER_BUSY);
                default -> throw ex;
            };
        }
    }

    private void checkNewCommand(TrainingTask task, Command request) {
        // 先校验当前位置并保护尚未评估的正式答案，再判断新答题额度。
        if (request.retryOf() != null
                || request.text() == null
                || request.text().isBlank()
                || !TrainingStateRules.canTrain(task, null)
                || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())) {
            throw new Rejected(Rejection.INELIGIBLE);
        }
        if (request.action() == Action.ANSWER && request.turnId() != null) {
            TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), request.turnId())
                    .orElseThrow(() -> new Rejected(Rejection.NOT_FOUND));
            if (turns.isCurrent(task, turn, TrainingTurnStatus.WAITING_ANSWER)) {
                assessmentAllowance.require(task, turn.pointKey());
                return;
            }
        }
        // 尚未交付的首题必须沿原续步恢复，避免普通文本成为新的业务事实。
        if (request.action() == Action.FREE_TEXT
                && Objects.equals(turns.currentTurnId(task), request.turnId())
                && TrainingDraftContinuation.resolve(task, executions, plans, turns) == null) {
            return;
        }
        throw new Rejected(Rejection.INELIGIBLE);
    }

    private Accepted persist(
            TrainingTask task,
            UUID key,
            Action action,
            Long turnId,
            TrainingRequestIdentity.Canonical identity,
            String actualMode) {
        return persist(task, key, action, turnId, identity, actualMode, false);
    }

    private Accepted persist(
            TrainingTask task,
            UUID key,
            Action action,
            Long turnId,
            TrainingRequestIdentity.Canonical identity,
            String actualMode,
            boolean formalDynamic) {
        long id = tasks.nextId();
        OffsetDateTime now = executions.databaseTime();
        TrainingExecution row = new TrainingExecution(
                id,
                task.id(),
                task.ownerUserId(),
                turnId,
                key,
                identity.fingerprint(),
                action.name(),
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                action.name(),
                0L,
                null,
                actualMode,
                identity.input(),
                TrainingLocalAccess.initial(task),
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
        if (formalDynamic) dispatch.requireSupported(row);
        executions.insertPending(row);
        if (action == Action.FREE_TEXT) {
            executions.recordInteraction(row, "FREE_TEXT", true);
            task = tasks.findTask(task.ownerUserId(), task.id()).orElseThrow();
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                dispatch.offer(id);
            }
        });
        return new Accepted(
                task, executions.findExecution(task.ownerUserId(), id).orElseThrow());
    }

    private Accepted replayCreate(long owner, UUID key, TrainingRequestIdentity.Canonical identity) {
        TrainingTask task = tasks.findCreateRequest(owner, key);
        if (task == null) {
            return null;
        }
        TrainingExecution original = executions.findRequest(owner, task.id(), key);
        try {
            Create snapshot = TrainingInput.persisted(task, original);
            verify(TrainingRequestIdentity.canonical("create", snapshot).fingerprint(), identity);
        } catch (Rejected failure) {
            throw new Rejected(Rejection.REQUEST_CONFLICT);
        }
        return new Accepted(task, original);
    }

    private Accepted replayExecution(TrainingTask task, UUID key, TrainingRequestIdentity.Canonical identity) {
        TrainingExecution execution = executions.findRequest(task.ownerUserId(), task.id(), key);
        if (execution == null) {
            return null;
        }
        verify(execution.requestFingerprint(), identity);
        return new Accepted(task, execution);
    }

    private static void verify(String stored, TrainingRequestIdentity.Canonical identity) {
        if (!identity.fingerprint().equals(stored)) {
            throw new Rejected(Rejection.REQUEST_CONFLICT);
        }
    }

    private static Accepted requireReplay(Accepted replay, RuntimeException original) {
        if (replay == null) {
            throw original;
        }
        return replay;
    }

    private static void requireIdentity(long owner, UUID key) {
        if (owner <= 0) {
            throw new Rejected(Rejection.NOT_FOUND);
        }
        Objects.requireNonNull(key);
    }

    static void insertContinuation(TrainingExecutionRepository executions, TrainingExecution row) {
        try {
            executions.insertPending(row);
        } catch (RuntimeException ex) {
            throw switch (constraint(ex)) {
                case "training_execution_active_task_uq" -> new Rejected(Rejection.TASK_BUSY);
                case "training_execution_active_owner_uq" -> new Rejected(Rejection.OWNER_BUSY);
                default -> ex;
            };
        }
    }

    private static String constraint(RuntimeException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException sql
                    && "23505".equals(sql.getSQLState())
                    && sql.getServerErrorMessage() != null) {
                return Objects.toString(sql.getServerErrorMessage().getConstraint(), "");
            }
        }
        return "";
    }
}
