package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.dto.TrainingViews;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository.Aggregate;
import com.lnjecit.knowledge.assistant.training.repository.TrainingReportRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@Transactional
public class TrainingQueryService {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;
    private final TrainingPlanRepository plans;
    private final TrainingMasteryRepository mastery;
    private final TrainingPlanService planService;
    private final TrainingLocalAccess access;
    private final TrainingStatisticsService statistics;
    private final TrainingQuestionCheckpoint questions;
    private final TrainingExecutionPolicy policy;
    private final TrainingAssessmentAllowance allowance;
    private final TrainingAssessmentDisposition dispositions;
    private final TrainingReportRepository reports;
    private final TrainingReportCheckpoint reporting;
    private final TrainingPendingQueue queue;
    private final TrainingAnswerQualification qualification;
    private final Optional<TrainingLocalContext> local;

    public TrainingQueryService(
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingMasteryRepository mastery,
            TrainingPlanService planService,
            TrainingLocalAccess access,
            TrainingStatisticsService statistics,
            TrainingQuestionCheckpoint questions,
            TrainingExecutionPolicy policy,
            TrainingAssessmentAllowance allowance,
            TrainingAssessmentDisposition dispositions,
            TrainingReportRepository reports,
            TrainingReportCheckpoint reporting,
            TrainingPendingQueue queue,
            TrainingAnswerQualification qualification,
            Optional<TrainingLocalContext> local) {
        this.local = local;
        this.tasks = tasks;
        this.executions = executions;
        this.turns = turns;
        this.plans = plans;
        this.mastery = mastery;
        this.planService = planService;
        this.access = access;
        this.statistics = statistics;
        this.questions = questions;
        this.policy = policy;
        this.allowance = allowance;
        this.dispositions = dispositions;
        this.reports = reports;
        this.reporting = reporting;
        this.queue = queue;
        this.qualification = qualification;
    }

    private TrainingLocalAccess.Locked owned(long owner, long id) {
        return access.lock(owner, id).orElseThrow();
    }

    public TrainingViews.Page list(
            long owner, String keyword, TrainingTaskStatus status, String source, int page, int size) {
        if (source != null && !Set.of("LOCAL", "GENERAL").contains(source))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_INPUT);
        List<TrainingViews.Task> items =
                tasks.list(owner, keyword, status, source, (long) (page - 1) * size, size).stream()
                        .map(task -> detail(owner, task.id()))
                        .toList();
        return new TrainingViews.Page(items, tasks.count(owner, keyword, status, source), page, size);
    }

    public TrainingViews.Task detail(long owner, long id) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        return detail(locked, activePlan(locked));
    }

    private TrainingViews.Task detail(TrainingLocalAccess.Locked locked, TrainingViews.Plan active) {
        TrainingTask t = locked.task();
        boolean available = locked.sourceAvailable();
        boolean idle = executions.findActive(t.ownerUserId(), t.id()).isEmpty();
        boolean complete = t.status() == TrainingTaskStatus.COMPLETED;
        String module = null;
        String point = null;
        if (active != null) {
            for (TrainingViews.Module group : active.modules()) {
                if (group.id().equals(id(t.currentModuleId()))) {
                    module = group.title();
                    point = group.points().stream()
                            .filter(p -> p.id().equals(id(t.currentPointId())))
                            .map(TrainingViews.Point::title)
                            .findFirst()
                            .orElse(null);
                }
            }
        }
        ObjectNode stats = t.activePlanVersion() == null ? null : statistics.snapshot(t);
        if (stats != null) stats.put("outcomeVersion", id(t.outcomeVersion()));
        return new TrainingViews.Task(
                id(t.id()),
                t.topic(),
                t.trainingGoal(),
                t.initialKnowledgeLevel(),
                t.supplementalRequirements(),
                t.initialDifficulty(),
                t.targetMasteryLevel(),
                t.sourceMode(),
                available ? id(t.knowledgeBaseId()) : null,
                available ? t.knowledgeBaseName() : null,
                t.status(),
                t.activePlanVersion(),
                id(t.stateVersion()),
                id(t.outcomeVersion()),
                t.updatedAt(),
                t.completionReason(),
                module,
                point,
                stats,
                available,
                idle && (complete || t.status() == TrainingTaskStatus.CANCELLED),
                idle && complete && active != null);
    }

    public void delete(long owner, long id, long version) {
        TrainingTask task = owned(owner, id).task();
        if (task.stateVersion() != version)
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.STALE_STATE);
        if ((task.status() != TrainingTaskStatus.COMPLETED && task.status() != TrainingTaskStatus.CANCELLED)
                || executions.findActive(owner, id).isPresent()
                || tasks.deleteTask(owner, id) != 1) throw TrainingPlanService.ineligible();
    }

    public List<TrainingViews.PlanSummary> plans(long owner, long id) {
        TrainingTask task = owned(owner, id).task();
        List<TrainingViews.PlanSummary> summaries = new ArrayList<>();
        for (int version = plans.latestVersion(id); version > 0; version--) {
            int current = version;
            plans.findPlan(owner, id, version)
                    .ifPresent(plan -> summaries.add(new TrainingViews.PlanSummary(
                            current,
                            id(plan.draftRevision()),
                            plan.status(),
                            Objects.equals(current, task.activePlanVersion()))));
        }
        return summaries;
    }

    public TrainingViews.Plan plan(long owner, long id, int version) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        if (!locked.sourceAvailable())
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE);
        return plan(locked.task(), plans.aggregate(owner, id, version).orElseThrow());
    }

    private TrainingViews.Plan activePlan(TrainingLocalAccess.Locked locked) {
        TrainingTask task = locked.task();
        if (!locked.sourceAvailable() || task.activePlanVersion() == null) return null;
        try {
            return plan(
                    task,
                    plans.aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                            .orElseThrow());
        } catch (TrainingAdmission.Rejected ex) {
            if (ex.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw ex;
            return null;
        }
    }

    private TrainingViews.Plan plan(TrainingTask task, Aggregate aggregate) {
        TrainingPlanService.View view = planService.project(task, aggregate);
        List<TrainingViews.Module> modules = aggregate.modules().stream()
                .map(m -> new TrainingViews.Module(
                        id(m.id()),
                        m.moduleKey(),
                        m.title(),
                        m.description(),
                        m.priority(),
                        m.targetDepth(),
                        aggregate.points().stream()
                                .filter(p -> p.moduleId().equals(m.id()))
                                .map(p -> point(task, p))
                                .toList()))
                .toList();
        return new TrainingViews.Plan(
                aggregate.plan().version(),
                id(aggregate.plan().draftRevision()),
                aggregate.plan().status(),
                aggregate.plan().objective(),
                aggregate.plan().changeReason(),
                modules,
                view.identityReview(),
                view.identityOrigins(),
                view.identityRequiresRebuild(),
                planChanges(task, aggregate));
    }

    private List<TrainingViews.PlanChange> planChanges(TrainingTask task, Aggregate candidate) {
        if (task.activePlanVersion() == null || candidate.plan().status() != TrainingPlanStatus.DRAFT) return List.of();
        Aggregate baseline = plans.aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                .orElseThrow();
        planService.requirePlanSource(task, task.activePlanVersion(), true);
        // 对比已保存的稳定身份，待裁决的候选项由用户确认后才可继承历史。
        Map<UUID, Position> previous = positions(baseline);
        List<TrainingViews.PlanChange> changes = new ArrayList<>();
        positions(candidate).forEach((key, next) -> {
            Position old = previous.remove(key);
            List<String> labels = new ArrayList<>();
            if (old == null) labels.add("新增");
            else {
                if (!old.fields().equals(next.fields())) labels.add("内容调整");
                if (!Objects.equals(old.parent(), next.parent())) labels.add("移动");
                else if (!old.order().equals(next.order())) labels.add("排序调整");
            }
            if (!labels.isEmpty()) changes.add(new TrainingViews.PlanChange(next.title(), labels));
        });
        previous.values().forEach(item -> changes.add(new TrainingViews.PlanChange(item.title(), List.of("移出"))));
        return changes;
    }

    private record Position(String title, UUID parent, Integer order, List<?> fields) {}

    private static Map<UUID, Position> positions(Aggregate plan) {
        Map<UUID, Position> result = new java.util.LinkedHashMap<>();
        for (TrainingModule module : plan.modules()) {
            result.put(
                    module.moduleKey(),
                    new Position(
                            module.title(),
                            null,
                            module.sortOrder(),
                            java.util.Arrays.asList(
                                    module.title(), module.description(), module.priority(), module.targetDepth())));
            for (TrainingKnowledgePoint point : plan.points()) {
                if (module.id().equals(point.moduleId())) {
                    result.put(
                            point.pointKey(),
                            new Position(
                                    point.title(),
                                    module.moduleKey(),
                                    point.sortOrder(),
                                    java.util.Arrays.asList(
                                            point.title(),
                                            point.objective(),
                                            point.recommendedDifficulty(),
                                            point.isKeyPoint())));
                }
            }
        }
        return result;
    }

    private TrainingViews.Point point(TrainingTask task, TrainingKnowledgePoint point) {
        TrainingMastery row = task.activePlanVersion() == null
                ? null
                : mastery.findMastery(task.ownerUserId(), task.id(), point.pointKey())
                        .orElse(null);
        return new TrainingViews.Point(
                id(point.id()),
                point.pointKey(),
                point.title(),
                point.objective(),
                point.recommendedDifficulty(),
                point.isKeyPoint(),
                row == null ? "NOT_STARTED" : row.trainingStatus(),
                row == null ? "UNASSESSED" : row.masteryLevel());
    }

    public TrainingViews.Workspace workspace(long owner, long id) {
        // 聚合查询沿用知识库、任务锁顺序，避免跨事务拼接不同版本。
        TrainingLocalAccess.Locked locked = owned(owner, id);
        TrainingViews.Plan plan = activePlan(locked);
        TrainingViews.State state = state(locked);
        TrainingViews.Question question = null;
        if (state.currentTurnId() != null
                && (locked.task().status() == TrainingTaskStatus.TRAINING
                        || locked.task().status() == TrainingTaskStatus.PAUSED)) {
            TrainingTurn turn =
                    turns.findTurn(owner, Long.valueOf(state.currentTurnId())).orElseThrow();
            TrainingQuestionCheckpoint.QuestionView visible = null;
            if (state.sourceAvailable()) {
                try {
                    visible = questions.currentQuestion(owner, id).orElse(null);
                } catch (TrainingAdmission.Rejected ex) {
                    if (ex.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw ex;
                }
            }
            question = new TrainingViews.Question(
                    id(turn.id()),
                    turn.status(),
                    visible == null ? null : visible.question(),
                    visible == null ? null : visible.difficulty(),
                    turn.actualSourceMode(),
                    visible == null
                            ? List.of()
                            : visible.sources().stream()
                                    .map(TrainingQueryService::source)
                                    .toList(),
                    state.assessmentDisposition(),
                    turn.userAnswer(),
                    turn.userAnswer() == null
                            ? null
                            : Objects.toString(
                                    qualification.resolve(owner, turn).qualification(), "LEGACY_UNKNOWN"));
        }
        return new TrainingViews.Workspace(detail(locked, plan), state, plan, question);
    }

    private static TrainingViews.Source source(TrainingQuestionCheckpoint.Source s) {
        return new TrainingViews.Source(
                s.id(), id(s.knowledgeBaseId()), id(s.documentId()), id(s.indexVersionId()), id(s.chunkId()));
    }

    static String id(Long value) {
        return value == null ? null : value.toString();
    }

    public TrainingViews.State state(long owner, long id) {
        return state(owned(owner, id));
    }

    private TrainingViews.State state(TrainingLocalAccess.Locked locked) {
        TrainingTask task = locked.task();
        long owner = task.ownerUserId();
        long id = task.id();
        TrainingExecution active = executions.findActive(owner, id).orElse(null);
        TrainingExecution latest = executions.findLatest(owner, id).orElse(null);
        Long turnId = turns.currentTurnId(task);
        TrainingTurn turn =
                turnId == null ? null : turns.findTurn(owner, turnId).orElseThrow();
        TrainingKnowledgePoint point = task.currentPointId() == null
                ? null
                : plans.findKnowledgePoint(owner, task.currentPointId()).orElseThrow();
        Integer draft =
                plans.currentDraft(owner, id).map(item -> item.plan().version()).orElse(null);
        boolean available = locked.sourceAvailable();
        if (available && "LOCAL".equals(task.sourceMode()) && task.activePlanVersion() != null) {
            try {
                planService.requirePlanSource(task, task.activePlanVersion(), true);
                if (turn != null && task.status() == TrainingTaskStatus.TRAINING)
                    local.orElseThrow().questionDependencies(task, turn);
            } catch (TrainingAdmission.Rejected ex) {
                if (ex.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw ex;
                available = false;
            }
        }
        boolean general = point != null && available && planService.general(task, point);
        String disposition = turn != null && turn.status() == TrainingTurnStatus.ANSWERED
                ? turns.isAbandonedAssessment(owner, turn) ? "ABANDONED" : "PENDING"
                : null;
        List<String> actions = new ArrayList<>();
        UUID completion = null;
        UUID rejection = null;
        if (task.status() == TrainingTaskStatus.PLANNING || task.status() == TrainingTaskStatus.PLAN_REVIEW)
            actions.add("CANCEL_TASK");
        if (task.status() == TrainingTaskStatus.TRAINING) actions.add("PAUSE");
        if (active != null && active.status() != TrainingExecutionStatus.CANCEL_REQUESTED)
            actions.add("CANCEL_EXECUTION");
        if (active == null) {
            if (task.status() != TrainingTaskStatus.CANCELLED && TrainingBudget.hasLedger(task.budget())) {
                TrainingBudget ledger = TrainingBudget.readTask(task.budget());
                if (ledger.remaining(TrainingBudget.Resource.CHAT) <= 0) actions.add("ADD_CHAT_ALLOWANCE");
                if (ledger.remaining(TrainingBudget.Resource.TOKENS) <= 0
                        || latest != null
                                && "BUDGET_EXCEEDED".equals(latest.errorCode())
                                && ledger.remaining(TrainingBudget.Resource.TOKENS) < 24000)
                    actions.add("ADD_TOKEN_ALLOWANCE");
            }
            if (task.status() == TrainingTaskStatus.PAUSED) actions.add("RESUME");
            if (task.status() == TrainingTaskStatus.PAUSED || task.status() == TrainingTaskStatus.TRAINING)
                actions.add("EARLY_FINISH");
            if (locked.sourceAvailable() && !turns.hasUnprocessedAnswer(owner, id)) {
                if (TrainingStateRules.canAdjustPlan(task, null)) {
                    actions.add("ADJUST_PLAN");
                    if (draft != null) actions.addAll(List.of("EDIT_PLAN", "REJECT_PLAN", "CONFIRM_PLAN"));
                }
                if (task.status() == TrainingTaskStatus.PLANNING
                        && latest != null
                        && planService.exhausted(latest, task, executions.databaseTime())) actions.add("ADJUST_PLAN");
                if (task.status() == TrainingTaskStatus.PLAN_REVIEW && draft == null) {
                    if (latest != null && "REJECT_PLAN_DRAFT".equals(latest.action())) rejection = latest.requestId();
                }
            }
            if (policy.enabled()
                    && locked.sourceAvailable()
                    && (task.status() == TrainingTaskStatus.TRAINING || task.status() == TrainingTaskStatus.COMPLETED))
                actions.add("CHALLENGE");
            if (policy.enabled() && TrainingStateRules.canTrain(task, null)) {
                TrainingExecution first = TrainingDraftContinuation.resolve(task, executions, plans, turns);
                if ("LOCAL".equals(task.sourceMode()) && available) {
                    if (general) actions.add("REVOKE_GENERAL");
                    else if (first != null && "LOCAL_INSUFFICIENT_EVIDENCE".equals(first.errorCode())
                            || latest != null && "LOCAL_INSUFFICIENT_EVIDENCE".equals(latest.errorCode())
                            || turn != null && "GENERAL".equals(turn.actualSourceMode()))
                        actions.add("AUTHORIZE_GENERAL");
                }
                if (available && first != null && "LOCAL_INSUFFICIENT_EVIDENCE".equals(first.errorCode()))
                    actions.add("SKIP");
                if (available && !"PENDING".equals(disposition) && first == null) {
                    boolean processed = mastery.findMastery(owner, id, point.pointKey())
                            .map(row -> Set.of("COMPLETED", "SKIPPED").contains(row.trainingStatus()))
                            .orElse(false);
                    actions.add("NAVIGATE");
                    if (!processed) {
                        actions.addAll(List.of("CONTINUE", "SKIP"));
                        // 通用题的正式回答须显式携带本次来源，不能由意图分类隐式切换。
                        if (turn == null || task.sourceMode().equals(turn.actualSourceMode())) actions.add("FREE_TEXT");
                        if (turn == null || task.sourceMode().equals(turn.actualSourceMode()) || general)
                            actions.addAll(List.of("QUESTION", "EXPLAIN"));
                        if (turn != null && turn.status() == TrainingTurnStatus.WAITING_ANSWER) {
                            if (task.sourceMode().equals(turn.actualSourceMode()) || general) actions.add("HINT");
                            if (allowance.canAssess(task, point.pointKey())
                                    && (task.sourceMode().equals(turn.actualSourceMode()) || general))
                                actions.add("ANSWER");
                        }
                        if (turn != null
                                && turn.status() == TrainingTurnStatus.ASSESSED
                                && task.sourceMode().equals(turn.actualSourceMode())) actions.add("REANSWER");
                        if (!allowance.canAssess(task, point.pointKey())) actions.add("ADD_POINT_ALLOWANCE");
                    }
                }
            }
            if (task.status() == TrainingTaskStatus.TRAINING
                    && latest != null
                    && latest.result() != null
                    && JSON.readTree(latest.result()).has("completionCandidate")) {
                try {
                    statistics.requireCompletion(task, latest, null);
                    completion = UUID.fromString(JSON.readTree(latest.result())
                            .path("completionCandidate")
                            .path("candidateId")
                            .asText());
                    actions.add("NORMAL_FINISH");
                } catch (TrainingAdmission.Rejected invalid) {
                    completion = null;
                }
            }
            if ("PENDING".equals(disposition))
                latest = executions
                        .findAssessmentLeaf(task, turn.id(), turn.answerExecutionId())
                        .orElse(latest);
            else if (task.status() == TrainingTaskStatus.TRAINING) {
                TrainingExecution first = questions.firstQuestionSource(task);
                if (first != null) latest = first;
                else latest = executions.findLatestPendingContinuation(task).orElse(latest);
            }
        }
        return new TrainingViews.State(
                task.status(),
                id(task.stateVersion()),
                id(task.outcomeVersion()),
                id(task.lastInteractionSequence()),
                execution(locked, active, false),
                execution(locked, latest, active == null),
                actions,
                draft,
                completion,
                policy.enabled(),
                general,
                available,
                point == null ? null : point.pointKey(),
                id(turnId),
                disposition,
                rejection);
    }

    public TrainingViews.Execution execution(long owner, long taskId, long executionId) {
        TrainingLocalAccess.Locked locked = owned(owner, taskId);
        TrainingExecution row = executions.lockOwned(owner, taskId, executionId).orElseThrow();
        return execution(locked, row, executions.findActive(owner, taskId).isEmpty());
    }

    private TrainingViews.Execution execution(TrainingLocalAccess.Locked locked, TrainingExecution row, boolean idle) {
        if (row == null) return null;
        List<String> recovery = new ArrayList<>();
        if (idle
                && (row.status() == TrainingExecutionStatus.FAILED
                        || row.status() == TrainingExecutionStatus.CANCELLED)) {
            TrainingTask task = locked.task();
            OffsetDateTime now = executions.databaseTime();
            if (policy.enabled() && TrainingRetry.assessmentStep(row) && row.turnId() != null) {
                TrainingTurn turn =
                        turns.findTurn(task.ownerUserId(), row.turnId()).orElseThrow();
                if (executions
                        .findAssessmentLeaf(task, turn.id(), turn.answerExecutionId())
                        .filter(leaf -> leaf.id().equals(row.id()))
                        .isPresent()) {
                    if (dispositions.canAbandon(locked, row, turn)) recovery.add("ABANDON_ASSESSMENT");
                    if (locked.sourceAvailable() && task.status() == TrainingTaskStatus.TRAINING) {
                        recovery.add(
                                TrainingRetry.assessmentChainExhausted(row, now, null) ? "RESUME_ASSESSMENT" : "RETRY");
                        if ("LOCAL".equals(task.sourceMode())) {
                            TrainingKnowledgePoint point = plans.findKnowledgePoint(
                                            task.ownerUserId(), task.currentPointId())
                                    .orElseThrow();
                            String mode = planService.general(task, point) ? "GENERAL" : "LOCAL";
                            if (!mode.equals(row.actualSourceMode()))
                                recovery.add((TrainingRetry.assessmentChainExhausted(row, now, mode)
                                                ? "RESUME_ASSESSMENT_"
                                                : "RETRY_ASSESSMENT_")
                                        + mode);
                        }
                    }
                }
            } else if (locked.permits(row) && queue.eligible(task, row) && !executions.hasRetry(row)) {
                if (TrainingQuestionCheckpoint.isFirstQuestion(row)) {
                    long minimum = TrainingQuestioningNode.minimumRequestTokens(task, questions.position(task));
                    recovery.add(questions.canRetryFirst(task, row, now, minimum) ? "RETRY" : "RESTART_FIRST_QUESTION");
                } else if (TrainingRetry.decisionPending(task, row) && policy.enabled()) {
                    recovery.add(TrainingRetry.canCarry(task, row, now) ? "RETRY" : "RESUME_CONTINUATION");
                    recovery.add("ABANDON_CONTINUATION");
                } else if ("FINISH_TRAINING".equals(row.action())) {
                    if (now.isBefore(row.deadlineAt())
                            && TrainingBudget.readExecution(row.budget()).hasReportCallBudget()) recovery.add("RETRY");
                    else recovery.add("RESTART_FIRST_REPORT");
                } else if (now.isBefore(row.deadlineAt())
                        && (!TrainingPlanService.isPlanning(row) || planService.canRetryPlanning(task, row))) {
                    recovery.add("RETRY");
                }
            }
        }
        return new TrainingViews.Execution(
                id(row.id()),
                row.action(),
                row.status(),
                row.currentStep(),
                row.result() == null
                        ? row.actualSourceMode()
                        : JSON.readTree(row.result())
                                .path("deliveredSourceMode")
                                .asText(row.actualSourceMode()),
                row.errorCode(),
                id(row.turnId()),
                id(row.retryOfExecutionId()),
                id(row.runVersion()),
                row.updatedAt(),
                row.requestId(),
                recovery);
    }

    public TrainingViews.Evidence evidence(
            long owner, long taskId, long target, String revision, String citation, boolean turn) {
        TrainingLocalAccess.Locked locked = owned(owner, taskId);
        if (turn
                && events(locked).stream()
                        .noneMatch(event -> id(target).equals(event.turnId())
                                && Objects.equals(revision, event.revisionId())
                                && event.citationIds().contains(citation)))
            throw new java.util.NoSuchElementException();
        TrainingQuestionCheckpoint.EvidenceView value = (turn
                        ? questions.turnEvidence(owner, taskId, target, revision, citation)
                        : questions.explanationEvidence(owner, taskId, target, citation))
                .orElseThrow();
        return new TrainingViews.Evidence(
                source(value.source()), value.content(), value.headingPath(), value.sourceStart(), value.sourceEnd());
    }

    public TrainingViews.History history(long owner, long id, Long before, int limit, UUID point) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        if (point != null && plans.confirmedPoints(owner, id).stream().noneMatch(p -> point.equals(p.pointKey())))
            throw new java.util.NoSuchElementException();
        List<TrainingViews.Event> events = events(locked).stream()
                .filter(e -> before == null || Long.parseLong(e.sequence()) < before)
                .filter(e -> point == null || point.equals(e.pointKey()))
                .toList();
        boolean more = events.size() > limit;
        List<TrainingViews.Event> items = events.subList(Math.max(0, events.size() - limit), events.size());
        return new TrainingViews.History(items, more, more ? items.getFirst().sequence() : null);
    }

    private List<TrainingViews.Event> events(TrainingLocalAccess.Locked locked) {
        TrainingTask task = locked.task();
        long owner = task.ownerUserId();
        long id = task.id();
        List<TrainingTurn> rows = turns.findTurnCandidates(owner, id, 0, task.lastInteractionSequence());
        List<TrainingExecution> runs = executions.findHistoryExecutions(task);
        Map<Long, TrainingTurn> byTurn = new java.util.HashMap<>();
        Map<Long, TrainingExecution> byEvent = new java.util.HashMap<>();
        Map<String, TrainingExecution> deliveries = new java.util.HashMap<>();
        Map<String, TrainingExecution> challenges = new java.util.HashMap<>();
        for (TrainingTurn turn : rows) byTurn.put(turn.id(), turn);
        for (TrainingExecution run : runs) {
            if (run.result() == null) continue;
            JsonNode result = JSON.readTree(run.result());
            // 续步重试会继承原评价结果，只有写入评价的执行才是该修订的诊断入口。
            JsonNode review = result.path("challengeReview");
            JsonNode continuation = result.path("decisionContinuation");
            if (run.turnId() != null
                    && run.turnId().equals(result.path("assessedTurnId").asLong())
                    && result.hasNonNull("assessmentRevisionId")
                    && (!continuation.has("sourceExecutionId")
                            || run.id()
                                    .equals(continuation
                                            .path("sourceExecutionId")
                                            .asLong()))) {
                deliveries.put(result.path("assessmentRevisionId").asText(), run);
            } else if (run.turnId() != null
                    && run.turnId().equals(review.path("turnId").asLong())
                    && review.hasNonNull("replacementRevisionId")) {
                deliveries.put(review.path("replacementRevisionId").asText(), run);
            }
            for (JsonNode event : result.path("events"))
                byEvent.put(event.path("interactionSequence").asLong(), run);
            if (result.has("challenge"))
                challenges.put(result.path("challenge").path("revisionId").asText(), run);
        }
        List<TrainingViews.Event> result = new ArrayList<>();
        boolean canReview = policy.enabled()
                && locked.sourceAvailable()
                && executions.findActive(owner, id).isEmpty()
                && (task.status() == TrainingTaskStatus.COMPLETED || task.status() == TrainingTaskStatus.TRAINING);
        // 先合并完整依赖范围，再截取页面。跨页失效修订也必须参与资格判断。
        for (TrainingHistory.Entry entry : TrainingHistory.merge(task, planService, rows, runs)) {
            TrainingTurn turn = byTurn.get(entry.turnId());
            TrainingExecution run = byEvent.get(entry.sequence());
            String text = entry.text();
            String revision = null;
            boolean effective = false;
            JsonNode evaluation = null;
            String mode = run == null ? (turn == null ? null : turn.actualSourceMode()) : run.actualSourceMode();
            if (turn != null && "QUESTION".equals(entry.type())) mode = turn.actualSourceMode();
            List<String> citations = new ArrayList<>();
            boolean visible = authorized(locked, entry, turn);
            if (!visible) text = null;
            if ("ASSESSMENT".equals(entry.type()) && turn != null) {
                JsonNode record = entry.source();
                if (record != null && record.hasNonNull("revisionId")) {
                    revision = record.path("revisionId").asText();
                    TrainingExecution delivery = deliveries.get(revision);
                    run = delivery != null && turn.id().equals(delivery.turnId()) ? delivery : null;
                    effective = revision.equals(entry.revision());
                    mode = record.path("actualSourceMode").asText(mode);
                    if (visible
                            && (effective
                                    || (!record.hasNonNull("correctionReason")
                                            && !"VALID"
                                                    .equals(record.path("validityReason")
                                                            .asText())
                                            && record.hasNonNull("validityReason")
                                            && !record.path("valid").asBoolean()))) {
                        JsonNode content = questions
                                .assessmentContent(owner, id, turn.id(), revision)
                                .orElse(null);
                        if (content != null) {
                            ObjectNode fields = JSON.createObjectNode();
                            for (String field : List.of(
                                    "result",
                                    "qualification",
                                    "validityReason",
                                    "independentEvidence",
                                    "independentPositiveEvidence",
                                    "assessment",
                                    "mastery",
                                    "correctionReason",
                                    "replacesRevisionId"))
                                if (content.has(field)) fields.set(field, content.get(field));
                            evaluation = fields;
                            text = content.path("assessment").path("feedback").asText(null);
                            if (effective)
                                content.path("grounding")
                                        .path("evidenceIds")
                                        .forEach(ref -> citations.add(ref.asText()));
                        }
                    }
                }
            } else if (visible && text != null && "QUESTION".equals(entry.type()) && turn != null) {
                JSON.readTree(turn.question()).path("evidenceIds").forEach(ref -> citations.add(ref.asText()));
            } else if (visible
                    && text != null
                    && run != null
                    && Set.of("EXPLANATION", "ASSISTANCE").contains(entry.type())) {
                mode = JSON.readTree(run.result()).path("deliveredSourceMode").asText(mode);
                JSON.readTree(run.result())
                        .path("explanationEvidence")
                        .path("citedEvidenceIds")
                        .forEach(ref -> citations.add(ref.asText()));
            }
            TrainingExecution receipt = challenges.get(revision);
            String reviewStatus = null;
            if (receipt != null) {
                List<TrainingExecution> reviews = executions.findReviews(task, receipt.id());
                reviewStatus = reviews.isEmpty()
                        ? "PENDING_REVIEW"
                        : reviews.getFirst().status().name();
            }
            result.add(new TrainingViews.Event(
                    "event:" + entry.sequence(),
                    Long.toString(entry.sequence()),
                    entry.type(),
                    entry.point(),
                    id(entry.turnId()),
                    run == null ? null : id(run.id()),
                    text,
                    revision,
                    effective,
                    evaluation,
                    mode,
                    citations,
                    canReview
                            && effective
                            && visible
                            && receipt == null
                            && task.sourceMode().equals(turn.actualSourceMode()),
                    receipt == null ? null : id(receipt.id()),
                    reviewStatus));
        }
        return result;
    }

    private boolean authorized(TrainingLocalAccess.Locked locked, TrainingHistory.Entry entry, TrainingTurn turn) {
        TrainingTask task = locked.task();
        if (entry.source() == null || !"LOCAL".equals(task.sourceMode())) return true;
        if (!locked.sourceAvailable() || local.isEmpty()) return false;
        try {
            if (entry.target() != null)
                planService.requireHistoricalPlanSource(task, entry.target().planVersion());
            else if (turn != null) planService.requireHistoricalPlanSource(task, turn.planVersion());
            if (entry.source().has("sourceDependencies"))
                local.orElseThrow().historicalRevisionDependencies(task, entry.source());
            else local.orElseThrow().verifyQuestionHistory(task, entry.source().toString());
            return true;
        } catch (TrainingAdmission.Rejected ex) {
            if (ex.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw ex;
            return false;
        }
    }

    public TrainingViews.Mastery mastery(long owner, long id, UUID key) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        if (plans.confirmedPoints(owner, id).stream().noneMatch(p -> key.equals(p.pointKey())))
            throw new java.util.NoSuchElementException();
        TrainingMastery row = mastery.findMastery(owner, id, key).orElse(null);
        List<TrainingViews.Event> revisions = events(locked).stream()
                .filter(e -> key.equals(e.pointKey()) && e.revisionId() != null)
                .toList();
        Set<String> visible = new java.util.HashSet<>();
        for (TrainingViews.Event event : revisions)
            if (event.effective() && event.evaluation() != null) visible.add(event.revisionId());
        tools.jackson.databind.node.ArrayNode weaknesses = JSON.createArrayNode();
        tools.jackson.databind.node.ArrayNode strengths = JSON.createArrayNode();
        if (row != null) {
            for (JsonNode item : TrainingWeakness.projection(row).path("weaknesses")) {
                ObjectNode safe = weaknesses
                        .addObject()
                        .put("weaknessKey", item.path("weaknessKey").asText())
                        .put("status", item.path("status").asText());
                if (visible.contains(item.path("revisionId").asText()))
                    safe.put("description", item.path("description").asText());
            }
            if (row.strengths() != null)
                for (JsonNode item : JSON.readTree(row.strengths()).path("items"))
                    if (visible.contains(item.path("revisionId").asText()))
                        strengths.add(item.path("content").asText());
        }
        return new TrainingViews.Mastery(
                key,
                row == null ? "NOT_STARTED" : row.trainingStatus(),
                row == null ? "UNASSESSED" : row.masteryLevel(),
                row == null ? "0" : id(row.assessmentCount()),
                Long.toString(turns.countFormalAssessments(owner, id, key)),
                weaknesses,
                strengths,
                revisions);
    }

    public TrainingViews.Report report(long owner, long id) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        TrainingTask task = locked.task();
        TrainingReport row = reports.findReport(owner, id).orElseThrow();
        TrainingReportCheckpoint.View view = reporting.read(owner, id).orElseThrow();
        List<String> maintenance = new ArrayList<>();
        if (locked.sourceAvailable() && executions.findActive(owner, id).isEmpty()) {
            for (TrainingReportCheckpoint.Action action : TrainingReportCheckpoint.Action.values())
                if (TrainingReportCheckpoint.updateEligible(action, task, row)) maintenance.add(action.name());
        }
        ObjectNode stats = view.statistics() == null ? null : (ObjectNode) JSON.readTree(view.statistics());
        if (stats != null) stats.put("outcomeVersion", id(row.sourceOutcomeVersion()));
        ObjectNode content = null;
        if (view.content() != null && !view.stale()) {
            JsonNode raw = JSON.readTree(view.content());
            content = JSON.createObjectNode();
            for (String field : List.of("summary", "strengths", "weaknesses", "suggestions"))
                if (raw.has(field)) content.set(field, raw.get(field));
        }
        List<TrainingViews.Event> records = events(locked).stream()
                .filter(e -> e.effective() && !view.stale())
                .toList();
        List<String> modes = turns.findTurnCandidates(owner, id, 0, task.lastInteractionSequence()).stream()
                .map(TrainingTurn::actualSourceMode)
                .distinct()
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        for (TrainingViews.Event event : records)
            if (!modes.contains(event.actualSourceMode())) modes.add(event.actualSourceMode());
        return new TrainingViews.Report(
                id(task.id()),
                row.planVersion(),
                id(row.sourceOutcomeVersion()),
                row.generatedAt().toInstant().toString(),
                view.quality(),
                view.stale(),
                view.degradationReason(),
                stats,
                content,
                maintenance,
                records,
                modes);
    }

    public TrainingViews.Export export(long owner, long id, String generatedAt, long outcome) {
        TrainingViews.Report report = report(owner, id);
        if (!report.generatedAt().equals(generatedAt)
                || !report.sourceOutcomeVersion().equals(Long.toString(outcome)))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.STALE_STATE);
        TrainingLocalAccess.Locked locked = owned(owner, id);
        TrainingViews.Plan plan = activePlan(locked);
        return new TrainingViews.Export(
                "training-" + id + ".md",
                "text/markdown",
                TrainingReportMarkdownRenderer.render(report, detail(locked, plan), plan));
    }

    public TrainingViews.Trace trace(long owner, long id, long executionId) {
        TrainingLocalAccess.Locked locked = owned(owner, id);
        TrainingExecution row = executions.lockOwned(owner, id, executionId).orElseThrow();
        List<JsonNode> calls = new ArrayList<>();
        if (TrainingBudget.hasLedger(row.budget())) {
            for (JsonNode call : TrainingBudget.readExecution(row.budget()).calls) {
                if (call.path("execution").asLong() != executionId) continue;
                ObjectNode item = JSON.createObjectNode();
                for (String key : List.of(
                        "generation",
                        "sequence",
                        "tokens",
                        "actualInput",
                        "actualOutput",
                        "feeMicros",
                        "elapsedMillis"))
                    if (call.has(key)) item.put(key, call.path(key).asText());
                for (String key :
                        List.of("node", "step", "resource", "attempt", "outcome", "feeKind", "model", "promptVersion"))
                    if (call.has(key)) item.put(key, call.path(key).asText());
                calls.add(item);
            }
        }
        ObjectNode decision = JSON.createObjectNode();
        List<String> citations = new ArrayList<>();
        if (locked.sourceAvailable() && row.result() != null) {
            JsonNode result = JSON.readTree(row.result());
            JsonNode action = result.path("decision");
            List<TrainingViews.Event> history = events(locked);
            if (action.isObject()
                    && (!"LOCAL".equals(locked.task().sourceMode())
                            || history.stream()
                                    .anyMatch(event -> event.effective()
                                            && event.evaluation() != null
                                            && event.revisionId()
                                                    .equals(result.path("assessmentRevisionId")
                                                            .asText())))) {
                for (String key : List.of("suggestedAction", "appliedAction", "difficulty", "allowedActions"))
                    if (action.has(key)) decision.set(key, action.get(key));
            }
            if ("LOCAL".equals(locked.task().sourceMode())) {
                for (TrainingViews.Event event : history) {
                    if (id(row.id()).equals(event.executionId())
                            || "QUESTION".equals(event.type())
                                    && event.turnId()
                                            .equals(result.path("deliveredTurnId")
                                                    .asText())) citations.addAll(event.citationIds());
                }
            }
        }
        String elapsed = row.finishedAt() == null || row.startedAt() == null
                ? null
                : Long.toString(java.time.Duration.between(row.startedAt(), row.finishedAt())
                        .toMillis());
        return new TrainingViews.Trace(
                execution(locked, row, false),
                calls,
                decision,
                citations,
                elapsed,
                calls.isEmpty() ? null : calls.getLast().path("promptVersion").asText(null),
                calls.isEmpty() ? null : calls.getLast().path("model").asText(null));
    }
}
