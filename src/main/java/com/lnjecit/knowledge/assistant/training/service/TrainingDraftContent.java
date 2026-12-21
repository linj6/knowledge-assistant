package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository.Aggregate;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

record TrainingDraftContent(
        TrainingPlanCandidate plan, String reason, Map<Integer, UUID> moduleKeys, Map<String, UUID> pointKeys) {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    record Members(List<TrainingModule> modules, List<TrainingKnowledgePoint> points, TrainingIdentity.Review review) {}

    static TrainingDraftContent initial(TrainingPlanCandidate plan) {
        return new TrainingDraftContent(plan, null, Map.of(), Map.of());
    }

    static TrainingDraftContent parse(String raw, boolean ai) {
        try {
            if (!(JSON.readTree(raw) instanceof ObjectNode root)) throw TrainingPlanCandidate.invalid();
            JsonNode why = root.remove("changeReason");
            if (ai && (why == null || !why.isTextual())) throw TrainingPlanCandidate.invalid();
            if (!ai && why != null) throw TrainingPlanCandidate.invalid();
            String reason = ai ? TrainingInput.text(why.asText(), 600, true, false) : null;
            Map<Integer, UUID> modules = new HashMap<>();
            Map<String, UUID> points = new HashMap<>();
            Set<UUID> seenModules = new HashSet<>();
            Set<UUID> seenPoints = new HashSet<>();
            int m = 0;
            for (JsonNode item : root.path("modules")) {
                if (!(item instanceof ObjectNode module)) throw TrainingPlanCandidate.invalid();
                UUID key = reference(module.remove("existingModuleKey"), seenModules);
                if (key != null) modules.put(m, key);
                int p = 0;
                for (JsonNode child : module.path("points")) {
                    if (!(child instanceof ObjectNode point)) throw TrainingPlanCandidate.invalid();
                    UUID pointKey = reference(point.remove("existingPointKey"), seenPoints);
                    if (pointKey != null) points.put(m + ":" + p, pointKey);
                    p++;
                }
                m++;
            }
            return new TrainingDraftContent(
                    TrainingPlanCandidate.parse(root.toString()), reason, Map.copyOf(modules), Map.copyOf(points));
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException failure) {
            throw TrainingPlanCandidate.invalid();
        }
    }

    private static UUID reference(JsonNode value, Set<UUID> seen) {
        if (value == null) throw TrainingPlanCandidate.invalid();
        if (value.isNull()) return null;
        if (!value.isTextual()) throw TrainingPlanCandidate.invalid();
        UUID id = UUID.fromString(value.asText());
        if (!id.toString().equalsIgnoreCase(value.asText()) || !seen.add(id)) throw TrainingPlanCandidate.invalid();
        return id;
    }

    void requireReferences(Aggregate baseline) {
        Set<UUID> allowedModules = new HashSet<>();
        Set<UUID> allowedPoints = new HashSet<>();
        if (baseline != null) {
            baseline.modules().forEach(module -> allowedModules.add(module.moduleKey()));
            baseline.points().forEach(point -> allowedPoints.add(point.pointKey()));
        }
        if (!allowedModules.containsAll(moduleKeys.values()) || !allowedPoints.containsAll(pointKeys.values())) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_PLAN);
        }
    }

    Members materialize(
            TrainingTaskRepository tasks,
            long task,
            int version,
            Aggregate baseline,
            boolean edit,
            TrainingIdentity identity) {
        requireReferences(baseline);
        Map<UUID, TrainingModule> oldModules = new HashMap<>();
        Map<UUID, TrainingKnowledgePoint> oldPoints = new HashMap<>();
        if (baseline != null) {
            baseline.modules().forEach(module -> oldModules.put(module.moduleKey(), module));
            baseline.points().forEach(point -> oldPoints.put(point.pointKey(), point));
        }
        List<TrainingModule> modules = new ArrayList<>();
        List<TrainingKnowledgePoint> points = new ArrayList<>();
        int m = 0;
        for (TrainingPlanCandidate.Module module : plan.modules()) {
            UUID moduleKey = identity.resolveModule(module, moduleKeys.get(m));
            TrainingModule old = oldModules.get(moduleKey);
            long id = edit && old != null ? old.id() : tasks.nextId();
            modules.add(new TrainingModule(
                    id,
                    task,
                    version,
                    moduleKey,
                    module.title(),
                    module.description(),
                    module.priority(),
                    module.targetDepth(),
                    m));
            int p = 0;
            for (TrainingPlanCandidate.Point point : module.points()) {
                UUID key = identity.resolvePoint(point, pointKeys.get(m + ":" + p));
                TrainingKnowledgePoint previous = oldPoints.get(key);
                points.add(new TrainingKnowledgePoint(
                        edit && previous != null ? previous.id() : tasks.nextId(),
                        task,
                        version,
                        id,
                        key,
                        point.title(),
                        point.objective(),
                        point.recommendedDifficulty(),
                        p++,
                        point.isKeyPoint()));
            }
            m++;
        }
        long revision = edit ? baseline.plan().draftRevision() + 1 : 0;
        return new Members(
                List.copyOf(modules), List.copyOf(points), identity.review(task, version, revision, modules, points));
    }
}
