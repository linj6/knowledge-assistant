package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository.Aggregate;
import com.lnjecit.knowledge.assistant.training.service.TrainingPlanService.IdentityKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 模块和知识点共用裁决生命周期，各自维护稳定身份及合法延续范围。 */
final class TrainingIdentity {
    record Key(IdentityKind kind, UUID key) {}

    record Member(IdentityKind kind, UUID key, int planVersion, String title, String objective) {
        Key identity() {
            return new Key(kind, key);
        }
    }

    record Pending(IdentityKind kind, UUID candidateKey, List<UUID> possibleContinuations) {
        Key identity() {
            return new Key(kind, candidateKey);
        }
    }

    record Review(
            int schemaVersion,
            Long taskId,
            Integer planVersion,
            Long draftRevision,
            List<Member> candidates,
            List<Member> origins,
            List<Pending> pending,
            boolean legacyFresh) {
        static Review legacy(List<Member> origins, List<Pending> pending) {
            return new Review(1, null, null, null, List.of(), origins, pending, false);
        }

        static Review empty() {
            return legacy(List.of(), List.of());
        }

        void requireBinding(Aggregate draft) {
            if (schemaVersion == 1) return;
            if (schemaVersion != 2
                    || !Objects.equals(taskId, draft.plan().taskId())
                    || !Objects.equals(planVersion, draft.plan().version())
                    || !Objects.equals(draftRevision, draft.plan().draftRevision())
                    || !indexed(candidates).equals(indexed(members(draft.modules(), draft.points())))) throw invalid();
            Map<Key, Member> original = indexed(origins);
            Set<Key> seen = new HashSet<>();
            for (Pending item : pending) {
                if (item.kind() == null
                        || item.candidateKey() == null
                        || !seen.add(item.identity())
                        || item.possibleContinuations().stream()
                                .anyMatch(key -> key == null || !original.containsKey(new Key(item.kind(), key))))
                    throw invalid();
            }
        }
    }

    record Validation(List<Pending> pending, Map<Key, UUID> fixed, boolean requiresRebuild) {}

    private final Resolver modules;
    private final Resolver points;

    TrainingIdentity(
            Aggregate baseline,
            Aggregate active,
            List<TrainingModule> historicalModules,
            List<TrainingKnowledgePoint> historicalPoints,
            Review prior,
            boolean legacyDraft) {
        modules = new Resolver(
                IdentityKind.MODULE,
                moduleMembers(baseline),
                moduleMembers(active),
                historicalModules.stream().map(TrainingIdentity::member).toList(),
                prior,
                legacyDraft
                        && (active != null
                                || prior.origins().stream().anyMatch(member -> member.kind() == IdentityKind.MODULE)));
        points = new Resolver(
                IdentityKind.POINT,
                pointMembers(baseline),
                pointMembers(active),
                historicalPoints.stream().map(TrainingIdentity::member).toList(),
                prior,
                false);
    }

    UUID resolveModule(TrainingPlanCandidate.Module module, UUID reference) {
        return modules.resolve(module.title(), module.description(), reference);
    }

    UUID resolvePoint(TrainingPlanCandidate.Point point, UUID reference) {
        return points.resolve(point.title(), point.objective(), reference);
    }

    Review review(
            long taskId,
            int version,
            long revision,
            List<TrainingModule> modules,
            List<TrainingKnowledgePoint> points) {
        List<Pending> pending = new ArrayList<>(this.modules.pending());
        pending.addAll(this.points.pending());
        List<Member> origins = new ArrayList<>(this.modules.retainedOrigins(pending));
        origins.addAll(this.points.retainedOrigins(pending));
        return new Review(
                2,
                taskId,
                version,
                revision,
                members(modules, points),
                List.copyOf(origins),
                List.copyOf(pending),
                false);
    }

    Validation validateDraft(Aggregate draft, Review review) {
        review.requireBinding(draft);
        boolean originalInitialDraft = review.legacyFresh()
                || (draft.plan().version() == 1 && draft.plan().draftRevision() == 0);
        Validation module = modules.validate(moduleMembers(draft), review, originalInitialDraft);
        Validation point = points.validate(pointMembers(draft), review, false);
        List<Pending> pending = new ArrayList<>(module.pending());
        pending.addAll(point.pending());
        Map<Key, UUID> fixed = new HashMap<>(module.fixed());
        fixed.putAll(point.fixed());
        return new Validation(List.copyOf(pending), Map.copyOf(fixed), module.requiresRebuild());
    }

    Aggregate adjudicate(Aggregate draft, Review review, List<TrainingQuestionCheckpoint.IdentityDecision> decisions) {
        Validation validation = validateDraft(draft, review);
        if (validation.requiresRebuild()) throw invalid();
        Map<Key, Pending> pending = new HashMap<>();
        validation.pending().forEach(item -> pending.put(item.identity(), item));
        Map<Key, UUID> resolved = new HashMap<>(validation.fixed());
        for (TrainingQuestionCheckpoint.IdentityDecision decision : decisions) {
            Key key = new Key(decision.effectiveKind(), decision.candidateKey());
            Pending item = pending.remove(key);
            if (item == null) throw invalid();
            UUID continuation = decision.continuedKey();
            if (continuation != null && !item.possibleContinuations().contains(continuation)) throw invalid();
            if (continuation == null) {
                Resolver resolver = key.kind() == IdentityKind.MODULE ? modules : points;
                continuation = resolver.historicalKeys.contains(key.key()) ? UUID.randomUUID() : key.key();
            }
            resolved.put(key, continuation);
        }
        if (!pending.isEmpty()) throw invalid();
        Set<Key> assigned = new HashSet<>();
        for (Map.Entry<Key, UUID> entry : resolved.entrySet()) {
            if (!assigned.add(new Key(entry.getKey().kind(), entry.getValue()))) throw invalid();
        }
        List<TrainingModule> finalModules = draft.modules().stream()
                .map(module -> {
                    UUID key = resolved.get(member(module).identity());
                    return key.equals(module.moduleKey())
                            ? module
                            : new TrainingModule(
                                    module.id(),
                                    module.taskId(),
                                    module.planVersion(),
                                    key,
                                    module.title(),
                                    module.description(),
                                    module.priority(),
                                    module.targetDepth(),
                                    module.sortOrder());
                })
                .toList();
        List<TrainingKnowledgePoint> finalPoints = draft.points().stream()
                .map(point -> {
                    UUID key = resolved.get(member(point).identity());
                    return key.equals(point.pointKey())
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
                                    point.sortOrder(),
                                    point.isKeyPoint());
                })
                .toList();
        return new Aggregate(draft.plan(), finalModules, finalPoints);
    }

    private static List<Member> members(List<TrainingModule> modules, List<TrainingKnowledgePoint> points) {
        List<Member> result = new ArrayList<>();
        modules.forEach(module -> result.add(member(module)));
        points.forEach(point -> result.add(member(point)));
        return List.copyOf(result);
    }

    private static List<Member> moduleMembers(Aggregate aggregate) {
        return aggregate == null
                ? List.of()
                : aggregate.modules().stream().map(TrainingIdentity::member).toList();
    }

    private static List<Member> pointMembers(Aggregate aggregate) {
        return aggregate == null
                ? List.of()
                : aggregate.points().stream().map(TrainingIdentity::member).toList();
    }

    private static Member member(TrainingModule module) {
        return new Member(
                IdentityKind.MODULE, module.moduleKey(), module.planVersion(), module.title(), module.description());
    }

    private static Member member(TrainingKnowledgePoint point) {
        return new Member(IdentityKind.POINT, point.pointKey(), point.planVersion(), point.title(), point.objective());
    }

    private static Map<Key, Member> indexed(List<Member> members) {
        Map<Key, Member> result = new HashMap<>();
        for (Member member : members) {
            if (member.kind() == null
                    || member.key() == null
                    || member.title() == null
                    || result.putIfAbsent(member.identity(), member) != null) throw invalid();
        }
        return result;
    }

    private static final class Resolver {
        private final IdentityKind kind;
        private final List<Member> history;
        private final Set<UUID> activeKeys = new HashSet<>();
        private final Set<UUID> historicalKeys = new HashSet<>();
        private final Map<UUID, Member> origins = new LinkedHashMap<>();
        private final Map<UUID, Member> baseline = new LinkedHashMap<>();
        private final Map<UUID, Pending> inherited = new HashMap<>();
        private final Map<UUID, UUID> aliases = new HashMap<>();
        private final Set<UUID> used = new HashSet<>();
        private final Set<UUID> claims = new HashSet<>();
        private final Map<UUID, Set<UUID>> pending = new LinkedHashMap<>();

        Resolver(
                IdentityKind kind,
                List<Member> baseline,
                List<Member> active,
                List<Member> history,
                Review prior,
                boolean legacyModule) {
            this.kind = kind;
            this.history = history;
            history.forEach(member -> historicalKeys.add(member.key()));
            active.forEach(member -> {
                activeKeys.add(member.key());
                origins.put(member.key(), member);
            });
            prior.origins().stream().filter(member -> member.kind() == kind).forEach(member -> {
                if (mayContinue(member.key())) origins.putIfAbsent(member.key(), member);
            });
            prior.pending().stream().filter(item -> item.kind() == kind).forEach(item -> {
                if (inherited.putIfAbsent(item.candidateKey(), item) != null) throw invalid();
            });
            for (Member member : baseline) {
                this.baseline.put(member.key(), member);
                if (legacyModule) {
                    UUID exact = legacyModuleMatch(member);
                    if (exact != null && (!historicalKeys.contains(member.key()) || exact.equals(member.key())))
                        aliases.put(member.key(), exact);
                    else inherited.put(member.key(), new Pending(kind, member.key(), List.copyOf(origins.keySet())));
                } else if (mayContinue(member.key()) && !inherited.containsKey(member.key())) {
                    origins.put(member.key(), member);
                }
            }
        }

        private UUID legacyModuleMatch(Member member) {
            try {
                return exact(member.title(), member.objective());
            } catch (TrainingAdmission.Rejected invalidLegacyIdentity) {
                // 旧草稿中无法恢复的身份可通过重新编辑移除，不能直接确认。
                return null;
            }
        }

        UUID resolve(String title, String objective, UUID reference) {
            UUID exact = exact(title, objective);
            UUID referred = reference == null ? null : aliases.getOrDefault(reference, reference);
            if (reference != null && (!baseline.containsKey(reference) || !mayContinue(referred))) throw invalid();
            if (exact != null && referred != null && !exact.equals(referred)) {
                Pending previous = inherited.get(referred);
                if (kind != IdentityKind.MODULE
                        || previous == null
                        || historicalKeys.contains(referred)
                        || !previous.possibleContinuations().contains(exact)) throw invalid();
            }
            // 未裁决候选原样编辑时，延续其暂定身份和原裁决范围。
            boolean provisional = exact == null;
            if (exact == null) {
                exact = unique(baseline.values().stream()
                        .filter(member -> inherited.containsKey(member.key()))
                        .filter(member -> same(member, title, objective) && !historicalKeys.contains(member.key()))
                        .map(Member::key)
                        .toList());
                if (exact != null && referred != null && !exact.equals(referred)) throw invalid();
            }
            UUID claim = exact == null ? referred : exact;
            if (claim != null && !claims.add(claim)) throw invalid();
            if (exact != null) {
                if (!used.add(exact)) throw invalid();
                Pending previous = provisional ? inherited.get(exact) : null;
                if (previous != null) pending.put(exact, new HashSet<>(previous.possibleContinuations()));
                return exact;
            }
            UUID key = UUID.randomUUID();
            used.add(key);
            if (!origins.isEmpty() || !inherited.isEmpty()) pending.put(key, new HashSet<>(origins.keySet()));
            return key;
        }

        List<Pending> pending() {
            return pending.entrySet().stream()
                    .map(entry -> new Pending(
                            kind,
                            entry.getKey(),
                            entry.getValue().stream()
                                    .filter(key -> !used.contains(key) && mayContinue(key) && origins.containsKey(key))
                                    .sorted()
                                    .toList()))
                    // 所有旧模块均已确定延续时，独立新增无需人工裁决；点保留既有显式裁决约束。
                    .filter(item -> kind == IdentityKind.POINT
                            || !item.possibleContinuations().isEmpty())
                    .toList();
        }

        List<Member> retainedOrigins(List<Pending> pending) {
            Set<UUID> required = new HashSet<>(used);
            pending.stream()
                    .filter(item -> item.kind() == kind)
                    .forEach(item -> required.addAll(item.possibleContinuations()));
            return origins.values().stream()
                    .filter(member -> required.contains(member.key()))
                    .toList();
        }

        private UUID exact(String title, String objective) {
            Set<UUID> matches = new HashSet<>();
            boolean removedModuleMatch = false;
            for (Member previous : history) {
                if (same(previous, title, objective)) {
                    if (activeKeys.contains(previous.key())) {
                        matches.add(previous.key());
                    } else {
                        if (kind == IdentityKind.POINT) throw invalid();
                        removedModuleMatch = true;
                    }
                }
            }
            // 旧版重新规划可能为同内容模块生成新 UUID，唯一合法生效身份仍可延续。
            // 只有已移除的历史模块匹配时，继续拒绝复活该身份。
            if (removedModuleMatch && matches.isEmpty()) throw invalid();
            if (!matches.isEmpty()) return unique(matches.stream().toList());
            return unique(origins.values().stream()
                    .filter(member -> mayContinue(member.key()) && same(member, title, objective))
                    .map(Member::key)
                    .toList());
        }

        private boolean mayContinue(UUID key) {
            return !historicalKeys.contains(key) || activeKeys.contains(key);
        }

        Validation validate(List<Member> draft, Review review, boolean originalInitialDraft) {
            Map<UUID, Pending> unresolved = new LinkedHashMap<>();
            review.pending().stream().filter(item -> item.kind() == kind).forEach(item -> {
                if (unresolved.putIfAbsent(item.candidateKey(), item) != null) throw invalid();
            });
            Set<UUID> keys = new HashSet<>();
            Map<Key, UUID> fixed = new HashMap<>();
            boolean rebuild = false;
            for (Member member : draft) {
                UUID key = member.key();
                if (!keys.add(key)) throw invalid();
                boolean legacyModule = review.schemaVersion() == 1 && kind == IdentityKind.MODULE;
                UUID exact = legacyModule ? legacyModuleMatch(member) : exact(member.title(), member.objective());
                if (legacyModule
                        && (!mayContinue(key)
                                || (exact != null && !exact.equals(key) && historicalKeys.contains(key)))) {
                    rebuild = true;
                    fixed.put(member.identity(), key);
                    continue;
                }
                if (!mayContinue(key)) throw invalid();
                if (exact != null) {
                    if (unresolved.containsKey(key)
                            || (!exact.equals(key) && (review.schemaVersion() == 2 || historicalKeys.contains(key))))
                        throw invalid();
                    fixed.put(member.identity(), exact);
                } else if (review.schemaVersion() == 1 && kind == IdentityKind.MODULE) {
                    if (!activeKeys.isEmpty() || !originalInitialDraft) rebuild = true;
                    fixed.put(member.identity(), key);
                } else if (review.schemaVersion() == 1 && !activeKeys.isEmpty() && !unresolved.containsKey(key)) {
                    unresolved.put(
                            key,
                            new Pending(
                                    kind,
                                    key,
                                    origins.keySet().stream().sorted().toList()));
                } else if (!unresolved.containsKey(key)) {
                    if (historicalKeys.contains(key)) throw invalid();
                    fixed.put(member.identity(), key);
                }
            }
            if (!keys.containsAll(unresolved.keySet())) throw invalid();
            Set<UUID> assigned = new HashSet<>(fixed.values());
            if (assigned.size() != fixed.size()) throw invalid();
            List<Pending> pending = new ArrayList<>();
            for (Pending item : unresolved.values()) {
                List<UUID> allowed = item.possibleContinuations().stream()
                        .filter(key -> !assigned.contains(key) && mayContinue(key) && origins.containsKey(key))
                        .distinct()
                        .sorted()
                        .toList();
                if (review.schemaVersion() == 2
                        && (historicalKeys.contains(item.candidateKey())
                                || allowed.size()
                                        != item.possibleContinuations().size())) throw invalid();
                pending.add(new Pending(kind, item.candidateKey(), allowed));
            }
            return new Validation(List.copyOf(pending), Map.copyOf(fixed), rebuild);
        }
    }

    private static boolean same(Member member, String title, String objective) {
        return member.objective() != null
                && objective != null
                && TrainingPlanCandidate.key(member.title()).equals(TrainingPlanCandidate.key(title))
                && TrainingPlanCandidate.key(member.objective()).equals(TrainingPlanCandidate.key(objective));
    }

    private static UUID unique(List<UUID> matches) {
        Set<UUID> distinct = new HashSet<>(matches);
        if (distinct.size() > 1) throw invalid();
        return distinct.stream().findFirst().orElse(null);
    }

    private static TrainingAdmission.Rejected invalid() {
        return new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_PLAN);
    }
}
