package com.lnjecit.knowledge.assistant.study.planning;

import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class StudyPlanParser {
    private static final int MAX_SUBTOPICS = 6;
    private static final int MAX_QUERIES = 3;
    private static final int MAX_QUERY_LENGTH = 200;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private final JsonMapper mapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    StudyPlan parse(String text) {
        JsonNode root;
        try {
            root = mapper.readTree(text);
        } catch (JacksonException invalidJson) {
            throw invalidPlan();
        }
        requireObject(root, 2);
        String learningObjective = requiredText(root.path("learningObjective"));
        JsonNode topics = root.path("subtopics");
        requireArray(topics, MAX_SUBTOPICS);

        List<Subtopic> subtopics = new ArrayList<>();
        for (JsonNode topic : topics) {
            requireObject(topic, 3);
            String title = requiredText(topic.path("title"));
            String objective = requiredText(topic.path("objective"));
            JsonNode queries = topic.path("queries");
            requireArray(queries, MAX_QUERIES);

            // 先校验原始条数和每条查询，再按规范化键去重，保留首条查询及其原有顺序。
            Map<String, String> unique = new LinkedHashMap<>();
            for (JsonNode query : queries) {
                String value = requiredText(query);
                if (query.asString().codePointCount(0, query.asString().length()) > MAX_QUERY_LENGTH) {
                    throw invalidPlan();
                }
                String key = WHITESPACE
                        .matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                        .replaceAll(" ")
                        .strip()
                        .toLowerCase(Locale.ROOT);
                if (key.isEmpty()) throw invalidPlan();
                unique.putIfAbsent(key, value);
            }
            subtopics.add(new Subtopic(title, objective, List.copyOf(unique.values())));
        }
        return new StudyPlan(learningObjective, subtopics);
    }

    private static String requiredText(JsonNode field) {
        if (!field.isString()
                || WHITESPACE.matcher(field.asString()).matches()
                || field.asString().isEmpty()) {
            throw invalidPlan();
        }
        return field.asString().strip();
    }

    private static void requireObject(JsonNode node, int fields) {
        if (node == null || !node.isObject() || node.size() != fields) throw invalidPlan();
    }

    private static void requireArray(JsonNode node, int max) {
        if (!node.isArray() || node.size() < 1 || node.size() > max) throw invalidPlan();
    }

    private static StudyPlanner.PlanningException invalidPlan() {
        return new StudyPlanner.PlanningException("INVALID_PLAN");
    }
}
