package com.lnjecit.knowledge.assistant.training.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

record TrainingPlanCandidate(int schemaVersion, String objective, List<Module> modules) {
    record Module(String title, String description, String priority, String targetDepth, List<Point> points) {}

    record Point(String title, String objective, String recommendedDifficulty, boolean isKeyPoint) {
        Point(String title, String objective, String recommendedDifficulty) {
            this(title, objective, recommendedDifficulty, false);
        }
    }

    private record PointIdentity(String title, String objective) {}

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    static TrainingPlanCandidate parse(String raw) {
        try {
            // Jackson 的 String 反序列化可能接受数字，需要先校验节点类型。
            JsonNode root = JSON.readTree(raw);
            if (!root.isObject()
                    || !root.path("schemaVersion").isIntegralNumber()
                    || !root.path("schemaVersion").canConvertToInt()
                    || !Set.of(1, 2).contains(root.path("schemaVersion").asInt())) throw invalid();
            int version = root.path("schemaVersion").asInt();
            requireText(root, "objective");
            if (!root.path("modules").isArray()) throw invalid();
            for (JsonNode module : root.path("modules")) {
                requireText(module, "title", "description", "priority", "targetDepth");
                if (!module.path("points").isArray()) throw invalid();
                for (JsonNode point : module.path("points")) {
                    requireText(point, "title", "objective", "recommendedDifficulty");
                    if (version == 1 && !point.has("isKeyPoint")) {
                        ((tools.jackson.databind.node.ObjectNode) point).put("isKeyPoint", false);
                    } else if (version != 2 || !point.path("isKeyPoint").isBoolean()) {
                        throw invalid();
                    }
                }
            }
            return validate(JSON.treeToValue(root, TrainingPlanCandidate.class));
        } catch (JacksonException | IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static void requireText(JsonNode node, String... fields) {
        for (String field : fields) {
            if (!node.path(field).isTextual()) throw invalid();
        }
    }

    static TrainingPlanCandidate validate(TrainingPlanCandidate candidate) {
        if (candidate.modules().isEmpty() || candidate.modules().size() > 12) throw invalid();
        Set<String> moduleNames = new HashSet<>();
        Set<PointIdentity> pointNames = new HashSet<>();
        List<Module> modules = new ArrayList<>();
        for (Module module : candidate.modules()) {
            String title = TrainingInput.text(module.title(), 160, true, true);
            if (!moduleNames.add(key(title))
                    || module.points().isEmpty()
                    || module.points().size() > 10) {
                throw invalid();
            }
            List<Point> points = new ArrayList<>();
            for (Point point : module.points()) {
                String name = TrainingInput.text(point.title(), 160, true, true);
                String objective = TrainingInput.text(point.objective(), 500, true, false);
                if (!pointNames.add(new PointIdentity(key(name), key(objective))) || pointNames.size() > 80) {
                    throw invalid();
                }
                points.add(new Point(
                        name, objective, TrainingInput.difficulty(point.recommendedDifficulty()), point.isKeyPoint()));
            }
            modules.add(new Module(
                    title,
                    TrainingInput.text(module.description(), 600, true, false),
                    TrainingInput.choice(module.priority(), null, Set.of("HIGH", "MEDIUM", "LOW")),
                    TrainingInput.choice(
                            module.targetDepth(), null, Set.of("CONCEPT", "MECHANISM", "APPLICATION", "SYNTHESIS")),
                    List.copyOf(points)));
        }
        return new TrainingPlanCandidate(
                candidate.schemaVersion(),
                TrainingInput.text(candidate.objective(), 1000, true, false),
                List.copyOf(modules));
    }

    static String key(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFC)
                .replaceAll("(?U)\\s+", " ")
                .strip()
                .toLowerCase(Locale.ROOT);
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("INVALID_TRAINING_PLAN");
    }
}
