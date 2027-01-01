package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Intent 的短引用只在一次已冻结的请求内有意义。 */
final class TrainingIntentTargets {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Entry(
            String ref,
            TrainingIntentCandidate.TargetType type,
            TrainingIntentCandidate.Selector position,
            long id,
            int planVersion,
            Long turnId,
            String revisionId,
            String label) {}

    record Basis(
            long owner,
            long taskId,
            int planVersion,
            long stateVersion,
            Long moduleId,
            Long pointId,
            Long turnId,
            TrainingTurnStatus turnStatus,
            TrainingAnswerQualification.Impact assistance,
            String question,
            List<Entry> candidates) {}

    private final TrainingCheckpoint checkpoint;
    private final TrainingPlanRepository plans;
    private final TrainingTurnRepository turns;
    private final TrainingPlanService planService;
    private final TrainingAnswerQualification qualification;
    private final Optional<TrainingLocalContext> local;
    private final TransactionTemplate transaction;

    TrainingIntentTargets(
            TrainingCheckpoint checkpoint,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns,
            TrainingPlanService planService,
            TrainingAnswerQualification qualification,
            Optional<TrainingLocalContext> local,
            PlatformTransactionManager manager) {
        this.checkpoint = checkpoint;
        this.plans = plans;
        this.turns = turns;
        this.planService = planService;
        this.qualification = qualification;
        this.local = local;
        this.transaction = new TransactionTemplate(manager);
    }

    boolean supportsSource(TrainingExecution row) {
        return TrainingActionMatrix.sources(row, local.isPresent());
    }

    Basis read(TrainingExecution execution, String raw) {
        return transaction.execute(status -> {
            TrainingCheckpoint.Locked locked = checkpoint.lock(execution).orElseThrow(TrainingPlanService::ineligible);
            return basis(locked.task(), locked.execution(), raw);
        });
    }

    private Basis basis(TrainingTask task, TrainingExecution execution, String raw) {
        if (!TrainingStateRules.canTrain(task, null)
                || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())
                || !Objects.equals(execution.turnId(), turns.currentTurnId(task)))
            throw TrainingPlanService.ineligible();
        TrainingPlanRepository.Aggregate plan = plans.aggregate(task.ownerUserId(), task.id(), task.activePlanVersion())
                .orElseThrow(TrainingPlanService::ineligible);
        if (plan.plan().status() != TrainingPlanStatus.CONFIRMED) throw TrainingPlanService.ineligible();
        planService.requirePlanSource(task, task.activePlanVersion(), true);
        List<Entry> candidates = new ArrayList<>();
        List<TrainingModule> modules = plan.modules().stream()
                .sorted(Comparator.comparingInt(TrainingModule::sortOrder))
                .toList();
        List<TrainingKnowledgePoint> points = plan.points().stream()
                .sorted(Comparator.comparingInt((TrainingKnowledgePoint p) -> modules.stream()
                                .filter(m -> m.id().equals(p.moduleId()))
                                .findFirst()
                                .orElseThrow()
                                .sortOrder())
                        .thenComparingInt(TrainingKnowledgePoint::sortOrder))
                .toList();
        int moduleIndex = modules.stream().map(TrainingModule::id).toList().indexOf(task.currentModuleId());
        int pointIndex =
                points.stream().map(TrainingKnowledgePoint::id).toList().indexOf(task.currentPointId());
        if (moduleIndex < 0 || pointIndex < 0) throw TrainingPlanService.ineligible();
        for (int i = 0; i < modules.size(); i++) {
            TrainingModule module = modules.get(i);
            candidates.add(new Entry(
                    "M" + (i + 1),
                    TrainingIntentCandidate.TargetType.MODULE,
                    position(i, moduleIndex),
                    module.id(),
                    module.planVersion(),
                    null,
                    null,
                    module.title()));
        }
        for (int i = 0; i < points.size(); i++) {
            TrainingKnowledgePoint point = points.get(i);
            candidates.add(new Entry(
                    "P" + (i + 1),
                    TrainingIntentCandidate.TargetType.KNOWLEDGE_POINT,
                    position(i, pointIndex),
                    point.id(),
                    point.planVersion(),
                    null,
                    null,
                    point.title()));
        }
        String question = null;
        TrainingTurnStatus turnStatus = null;
        TrainingTurn current = null;
        if (execution.turnId() != null) {
            current = turns.lockOwned(task.ownerUserId(), task.id(), execution.turnId())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!turns.isCurrent(task, current, current.status())) throw TrainingPlanService.ineligible();
            question = question(task, current);
            turnStatus = current.status();
            candidates.add(new Entry(
                    "T1",
                    TrainingIntentCandidate.TargetType.TURN,
                    TrainingIntentCandidate.Selector.CURRENT,
                    current.id(),
                    current.planVersion(),
                    current.id(),
                    null,
                    question));
        }
        // 只选择最近相关题目及其实际评价修订，不注入历史原答、反馈或参考答案。
        TrainingKnowledgePoint currentPoint = points.get(pointIndex);
        String mentioned = TrainingPlanCandidate.key(raw);
        List<UUID> relevant = points.stream()
                .filter(point -> point.pointKey().equals(currentPoint.pointKey())
                        || mentioned.contains(TrainingPlanCandidate.key(point.title())))
                .map(TrainingKnowledgePoint::pointKey)
                .distinct()
                .toList();
        List<TrainingTurn> history = new ArrayList<>();
        if (current != null) history.add(current);
        history.addAll(turns.findRecentIntentTurns(task.ownerUserId(), task.id(), relevant, execution.turnId()));
        boolean previous = true;
        for (TrainingTurn turn : history) {
            String label;
            try {
                label = Objects.equals(turn.id(), execution.turnId()) ? question : question(task, turn);
            } catch (TrainingAdmission.Rejected unavailable) {
                // 历史来源无法访问的候选不进入模型上下文。
                if (Objects.equals(turn.id(), execution.turnId())) throw unavailable;
                continue;
            }
            String ref = "T"
                    + (candidates.stream()
                                    .filter(e -> e.type() == TrainingIntentCandidate.TargetType.TURN)
                                    .count()
                            + 1);
            if (!Objects.equals(turn.id(), execution.turnId())) {
                candidates.add(new Entry(
                        ref,
                        TrainingIntentCandidate.TargetType.TURN,
                        previous && (current == null || turn.sequence() < current.sequence())
                                ? TrainingIntentCandidate.Selector.PREVIOUS
                                : null,
                        turn.id(),
                        turn.planVersion(),
                        turn.id(),
                        null,
                        label));
                if (current == null || turn.sequence() < current.sequence()) previous = false;
            }
            if (turn.assessment() != null) {
                JsonNode assessment = JSON.readTree(turn.assessment());
                JsonNode revisions = assessment.path("revisions");
                for (int index = 0; index < revisions.size(); index++) {
                    JsonNode revision = revisions.get(index);
                    if (!revision.path("revisionId").isTextual()
                            || revision.path("revisionId").asText().isBlank()) continue;
                    if ("LOCAL".equals(turn.actualSourceMode())) {
                        try {
                            local.orElseThrow().revisionDependencies(task, revision);
                        } catch (TrainingAdmission.Rejected unavailable) {
                            continue;
                        }
                    }
                    candidates.add(new Entry(
                            "R"
                                    + (candidates.stream()
                                                    .filter(e -> e.type()
                                                            == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION)
                                                    .count()
                                            + 1),
                            TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION,
                            Objects.equals(turn.id(), execution.turnId())
                                            && (revisions.size() == 1
                                                    || revision.path("revisionId")
                                                            .equals(assessment.path("effectiveRevisionId")))
                                    ? TrainingIntentCandidate.Selector.CURRENT
                                    : null,
                            turn.id(),
                            turn.planVersion(),
                            turn.id(),
                            revision.path("revisionId").asText(),
                            label + " (评价修订 " + (index + 1) + ")"));
                }
            }
        }
        return new Basis(
                task.ownerUserId(),
                task.id(),
                task.activePlanVersion(),
                task.stateVersion(),
                task.currentModuleId(),
                task.currentPointId(),
                execution.turnId(),
                turnStatus,
                current == null ? null : qualification.currentImpact(task, current),
                question,
                List.copyOf(candidates));
    }

    List<TrainingLocalContext.Evidence> dependencies(TrainingExecution execution, Basis basis) {
        return transaction.execute(status -> {
            TrainingTask task = checkpoint
                    .lock(execution)
                    .orElseThrow(TrainingPlanService::ineligible)
                    .task();
            List<TrainingLocalContext.Evidence> dependencies = new ArrayList<>();
            if (!"LOCAL".equals(task.sourceMode())) return dependencies;
            dependencies.addAll(planService.requirePlanSource(task, task.activePlanVersion(), true));
            for (Entry entry : basis.candidates()) {
                if (entry.turnId() == null) continue;
                TrainingTurn turn =
                        turns.findTurn(task.ownerUserId(), entry.turnId()).orElseThrow(TrainingPlanService::ineligible);
                dependencies.addAll(planService.requirePlanSource(task, turn.planVersion(), true));
                dependencies.addAll(local.orElseThrow().questionDependencies(task, turn));
                if (entry.revisionId() != null) {
                    for (JsonNode revision : JSON.readTree(turn.assessment()).path("revisions"))
                        if (entry.revisionId()
                                .equals(revision.path("revisionId").asText()))
                            dependencies.addAll(local.orElseThrow().revisionDependencies(task, revision));
                }
            }
            return TrainingLocalContext.distinctDependencies(dependencies);
        });
    }

    private String question(TrainingTask task, TrainingTurn turn) {
        if ("LOCAL".equals(turn.actualSourceMode())) {
            planService.requirePlanSource(task, turn.planVersion(), true);
            local.orElseThrow(TrainingPlanService::ineligible).verifyQuestionSource(task, turn.evidence());
        } else if ("GENERAL".equals(turn.actualSourceMode()) && "LOCAL".equals(task.sourceMode())) {
            planService.requirePlanSource(task, turn.planVersion(), true);
            local.orElseThrow().questionDependencies(task, turn);
        } else if (!"GENERAL".equals(turn.actualSourceMode())) {
            throw TrainingPlanService.ineligible();
        }
        JsonNode body = JSON.readTree(turn.question()).path("question");
        if (!body.isTextual() || body.asText().isBlank()) throw TrainingPlanService.ineligible();
        return body.asText();
    }

    private static TrainingIntentCandidate.Selector position(int index, int current) {
        if (index == current) return TrainingIntentCandidate.Selector.CURRENT;
        if (index == current + 1) return TrainingIntentCandidate.Selector.NEXT;
        if (index == current - 1) return TrainingIntentCandidate.Selector.PREVIOUS;
        return null;
    }

    Optional<Entry> bind(TrainingIntentCandidate candidate, Basis sent, Basis complete) {
        TrainingIntentCandidate.Target target = candidate.target();
        if (target == null) {
            TrainingIntentCandidate.TargetType defaultType =
                    switch (candidate.intent()) {
                        case ANSWER, HINT, REANSWER -> TrainingIntentCandidate.TargetType.TURN;
                        case SKIP -> TrainingIntentCandidate.TargetType.KNOWLEDGE_POINT;
                        default -> null;
                    };
            if (defaultType != null)
                target = new TrainingIntentCandidate.Target(
                        defaultType, TrainingIntentCandidate.Selector.CURRENT, null, null);
        }
        if (target == null || target.selector() == TrainingIntentCandidate.Selector.UNRESOLVED) return Optional.empty();
        TrainingIntentCandidate.Target requested = target;
        List<Entry> matching = sent.candidates().stream()
                .filter(e -> e.type() == requested.type())
                .filter(e -> requested.selector() == TrainingIntentCandidate.Selector.CANDIDATE
                        ? e.ref().equals(requested.candidateRef())
                        : e.position() == requested.selector())
                .toList();
        if (requested.selector() == TrainingIntentCandidate.Selector.CANDIDATE && matching.isEmpty())
            throw TrainingPlanService.ineligible();
        if (matching.size() != 1) return Optional.empty();
        Entry entry = matching.getFirst();
        if (candidate.intent() == TrainingIntentCandidate.Intent.CHALLENGE
                && entry.type() == TrainingIntentCandidate.TargetType.TURN) {
            long questionId = entry.id();
            List<Entry> revisions = complete.candidates().stream()
                    .filter(item -> item.type() == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION
                            && Objects.equals(item.turnId(), questionId))
                    .toList();
            if (revisions.size() != 1 || !sent.candidates().contains(revisions.getFirst())) return Optional.empty();
            entry = revisions.getFirst();
        }
        boolean eligible =
                switch (candidate.intent()) {
                    case ANSWER -> entry.type() == TrainingIntentCandidate.TargetType.TURN
                            && Objects.equals(entry.turnId(), sent.turnId())
                            && sent.turnStatus() == TrainingTurnStatus.WAITING_ANSWER;
                    case HINT -> entry.type() == TrainingIntentCandidate.TargetType.TURN
                            && Objects.equals(entry.turnId(), sent.turnId());
                    case NAVIGATE -> entry.type() == TrainingIntentCandidate.TargetType.MODULE
                            || entry.type() == TrainingIntentCandidate.TargetType.KNOWLEDGE_POINT;
                    case REANSWER -> entry.type() == TrainingIntentCandidate.TargetType.TURN;
                    case SKIP -> entry.type() == TrainingIntentCandidate.TargetType.KNOWLEDGE_POINT;
                    case CHALLENGE -> entry.type() == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION;
                    case EXPLAIN, QUESTION -> entry.type() != TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION;
                    case CONTINUE, CLARIFY -> false;
                };
        return eligible ? Optional.of(entry) : Optional.empty();
    }

    void revalidate(TrainingTask task, TrainingExecution execution, Basis sent, String raw) {
        Basis current = basis(task, execution, raw);
        if (sent.owner() != current.owner()
                || sent.taskId() != current.taskId()
                || sent.planVersion() != current.planVersion()
                || sent.stateVersion() != current.stateVersion()
                || !Objects.equals(sent.moduleId(), current.moduleId())
                || !Objects.equals(sent.pointId(), current.pointId())
                || !Objects.equals(sent.turnId(), current.turnId())
                || sent.turnStatus() != current.turnStatus()
                || sent.assistance() != current.assistance()
                || !Objects.equals(sent.question(), current.question())
                || !current.candidates().containsAll(sent.candidates())) throw TrainingPlanService.ineligible();
    }
}
