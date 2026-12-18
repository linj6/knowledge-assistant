package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository.Aggregate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class TrainingPointIdentity {
    record Pending(UUID candidateKey, List<UUID> possibleContinuations) {}

    record Origin(UUID pointKey, int planVersion, String title, String objective) {}

    record Review(List<Pending> pending, List<Origin> origins) {
        static Review empty() {
            return new Review(List.of(), List.of());
        }
    }

    private final Map<UUID, TrainingKnowledgePoint> eligible = new LinkedHashMap<>();
    private final List<TrainingKnowledgePoint> history;
    private final Set<UUID> activeKeys = new HashSet<>();
    private final Set<UUID> historicalKeys = new HashSet<>();
    private final Map<UUID, Pending> inherited = new HashMap<>();
    private final Map<UUID, Origin> origins = new LinkedHashMap<>();
    private final Set<UUID> used = new HashSet<>();
    private final Set<UUID> claims = new HashSet<>();
    private final Map<UUID, Set<UUID>> pending = new LinkedHashMap<>();

    TrainingPointIdentity(
            Aggregate baseline, Aggregate active, List<TrainingKnowledgePoint> history, Review priorReview) {
        this.history = history;
        history.forEach(point -> historicalKeys.add(point.pointKey()));
        if (active != null) {
            active.points().forEach(point -> {
                activeKeys.add(point.pointKey());
                eligible.put(point.pointKey(), point);
            });
        }
        if (baseline != null) {
            baseline.points().forEach(point -> {
                if (!historicalKeys.contains(point.pointKey()) || activeKeys.contains(point.pointKey())) {
                    eligible.put(point.pointKey(), point);
                }
            });
        }
        priorReview.pending().forEach(item -> inherited.put(item.candidateKey(), item));
        priorReview.origins().forEach(origin -> {
            if (mayContinue(origin.pointKey())) origins.put(origin.pointKey(), origin);
        });
        eligible.values()
                .forEach(point -> origins.put(
                        point.pointKey(),
                        new Origin(point.pointKey(), point.planVersion(), point.title(), point.objective())));
    }

    UUID resolve(TrainingPlanCandidate.Point candidate, UUID reference) {
        UUID exact = exact(candidate.title(), candidate.objective(), origins.values());
        if (reference != null && !eligible.containsKey(reference)) throw invalid();
        if (exact != null && reference != null && !exact.equals(reference)) throw invalid();
        UUID claim = exact == null ? reference : exact;
        if (claim != null && !claims.add(claim)) throw invalid();
        UUID selected = exact;
        if (selected != null) {
            if (!used.add(selected)) throw invalid();
            Pending previous = inherited.get(selected);
            if (previous != null) pending.put(selected, new HashSet<>(previous.possibleContinuations()));
            return selected;
        }
        UUID newKey = UUID.randomUUID();
        used.add(newKey);
        if (!eligible.isEmpty()) {
            Set<UUID> alternatives = new HashSet<>();
            eligible.keySet().forEach(key -> {
                Pending previous = inherited.get(key);
                if (previous == null) alternatives.add(key);
                else alternatives.addAll(previous.possibleContinuations());
            });
            pending.put(newKey, alternatives);
        }
        return newKey;
    }

    Review review() {
        List<Pending> unresolved = pending.entrySet().stream()
                .map(entry -> new Pending(
                        entry.getKey(),
                        entry.getValue().stream()
                                .filter(key -> !used.contains(key))
                                .filter(this::mayContinue)
                                .sorted()
                                .toList()))
                .toList();
        Set<UUID> requiredOrigins = new HashSet<>();
        unresolved.forEach(item -> requiredOrigins.addAll(item.possibleContinuations()));
        return new Review(
                unresolved,
                origins.values().stream()
                        .filter(origin -> requiredOrigins.contains(origin.pointKey()))
                        .toList());
    }

    // 对历史已移除的身份保守拒绝，避免通过新的 UUID 重置其成果。
    private UUID exact(String title, String objective, java.util.Collection<Origin> priorOrigins) {
        Set<UUID> matches = new HashSet<>();
        for (TrainingKnowledgePoint previous : history) {
            if (sameContent(previous, title, objective)) {
                if (!activeKeys.contains(previous.pointKey())) throw invalid();
                matches.add(previous.pointKey());
            }
        }
        if (matches.size() > 1) throw invalid();
        if (!matches.isEmpty()) return matches.iterator().next();
        for (Origin previous : priorOrigins) {
            if (mayContinue(previous.pointKey())
                    && TrainingPlanCandidate.key(previous.title()).equals(TrainingPlanCandidate.key(title))
                    && sameObjective(previous.objective(), objective)) matches.add(previous.pointKey());
        }
        if (matches.size() > 1) throw invalid();
        return matches.stream().findFirst().orElse(null);
    }

    private static boolean sameContent(TrainingKnowledgePoint point, String title, String objective) {
        return TrainingPlanCandidate.key(point.title()).equals(TrainingPlanCandidate.key(title))
                && sameObjective(point.objective(), objective);
    }

    private static boolean sameObjective(String previous, String current) {
        return TrainingPlanCandidate.key(previous).equals(TrainingPlanCandidate.key(current));
    }

    private boolean mayContinue(UUID key) {
        return !historicalKeys.contains(key) || activeKeys.contains(key);
    }

    List<Pending> validateDraft(Aggregate draft, Review review) {
        Map<UUID, Pending> unresolved = new LinkedHashMap<>();
        review.pending().forEach(item -> {
            if (unresolved.putIfAbsent(item.candidateKey(), item) != null) throw invalid();
        });
        Set<UUID> keys = new HashSet<>();
        for (TrainingKnowledgePoint point : draft.points()) {
            if (!keys.add(point.pointKey()) || !mayContinue(point.pointKey())) throw invalid();
            UUID exact = exact(point.title(), point.objective(), review.origins());
            if (exact != null) {
                if (!exact.equals(point.pointKey()) && historicalKeys.contains(point.pointKey())) throw invalid();
                if (unresolved.containsKey(point.pointKey())) throw invalid();
                continue;
            }
            // 兼容整改前已存在的草稿，仍须对无法确定的身份执行人工裁决。
            if (!eligible.isEmpty() && !unresolved.containsKey(point.pointKey())) {
                unresolved.put(
                        point.pointKey(),
                        new Pending(
                                point.pointKey(),
                                eligible.keySet().stream().sorted().toList()));
            }
        }
        if (!keys.containsAll(unresolved.keySet())) throw invalid();
        Set<UUID> fixed = new HashSet<>();
        for (TrainingKnowledgePoint point : draft.points()) {
            if (unresolved.containsKey(point.pointKey())) continue;
            UUID exact = exact(point.title(), point.objective(), review.origins());
            if (!fixed.add(exact == null ? point.pointKey() : exact)) throw invalid();
        }
        return unresolved.values().stream()
                .map(item -> new Pending(
                        item.candidateKey(),
                        item.possibleContinuations().stream()
                                .filter(key -> !fixed.contains(key))
                                .filter(this::mayContinue)
                                .distinct()
                                .sorted()
                                .toList()))
                .toList();
    }

    List<TrainingKnowledgePoint> adjudicate(
            Aggregate draft, Review review, List<TrainingQuestionCheckpoint.IdentityDecision> decisions) {
        Map<UUID, Pending> unresolved = new HashMap<>();
        validateDraft(draft, review).forEach(item -> unresolved.put(item.candidateKey(), item));
        Map<UUID, TrainingQuestionCheckpoint.IdentityDecision> byKey = new HashMap<>();
        for (TrainingQuestionCheckpoint.IdentityDecision decision : decisions) {
            if (decision == null
                    || decision.candidateKey() == null
                    || byKey.putIfAbsent(decision.candidateKey(), decision) != null) throw invalid();
        }
        if (!unresolved.keySet().equals(byKey.keySet())) throw invalid();
        List<TrainingKnowledgePoint> resolved = new ArrayList<>();
        Set<UUID> assigned = new HashSet<>();
        for (TrainingKnowledgePoint point : draft.points()) {
            UUID key = point.pointKey();
            TrainingQuestionCheckpoint.IdentityDecision decision = byKey.get(key);
            UUID exact = exact(point.title(), point.objective(), review.origins());
            if (exact != null) key = exact;
            if (decision != null) {
                UUID continuation = decision.continuedKey();
                if (continuation != null) {
                    if (!unresolved.get(key).possibleContinuations().contains(continuation)) throw invalid();
                    key = continuation;
                } else if (historicalKeys.contains(key)) {
                    key = UUID.randomUUID();
                }
            }
            if (!assigned.add(key)) throw invalid();
            resolved.add(
                    Objects.equals(key, point.pointKey())
                            ? point
                            : new TrainingKnowledgePoint(
                                    point.id(),
                                    point.taskId(),
                                    point.planVersion(),
                                    point.moduleId(),
                                    key,
                                    point.title(),
                                    point.objective(),
                                    point.recommendedDifficulty(),
                                    point.sortOrder()));
        }
        return List.copyOf(resolved);
    }

    private static TrainingAdmission.Rejected invalid() {
        return new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_PLAN);
    }
}
