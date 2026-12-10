package com.lnjecit.knowledge.assistant.study.planning;

import com.lnjecit.knowledge.assistant.study.StudyQuery;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    record Parsed(StudyPlan plan, List<String> externalQueries) {}

    StudyPlan parse(String text) {
        return parse(text, false).plan();
    }

    Parsed parse(String text, boolean hybrid) {
        JsonNode root;
        try {
            root = mapper.readTree(text);
        } catch (JacksonException invalidJson) {
            throw invalidPlan(invalidJson.getClass().getSimpleName(), "/");
        }
        requireObject(root, hybrid ? 3 : 2, "/");
        List<String> external = new ArrayList<>();
        if (hybrid) {
            JsonNode queries = root.path("externalQueries");
            requireArray(queries, 6, "/externalQueries");
            Set<String> keys = new HashSet<>();
            for (JsonNode query : queries) {
                String value = requiredText(query, "/externalQueries");
                String key = StudyQuery.key(value);
                if (query.asString().length() > 500
                        || key.isEmpty()
                        || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                        || query.asString().codePoints().anyMatch(Character::isISOControl)
                        || !keys.add(key)) {
                    throw invalidPlan("INVALID_EXTERNAL_QUERY", "/externalQueries");
                }
                external.add(value);
            }
        }
        String learningObjective = requiredText(root.path("learningObjective"), "/learningObjective");
        JsonNode topics = root.path("subtopics");
        requireArray(topics, MAX_SUBTOPICS, "/subtopics");

        List<Subtopic> subtopics = new ArrayList<>();
        for (int i = 0; i < topics.size(); i++) {
            JsonNode topic = topics.get(i);
            String path = "/subtopics/" + i;
            requireObject(topic, 3, path);
            String title = requiredText(topic.path("title"), path + "/title");
            String objective = requiredText(topic.path("objective"), path + "/objective");
            JsonNode queries = topic.path("queries");
            requireArray(queries, MAX_QUERIES, path + "/queries");

            // 先校验原始条数和每条查询，再按规范化键去重，保留首条查询及其原有顺序。
            Map<String, String> unique = new LinkedHashMap<>();
            for (int j = 0; j < queries.size(); j++) {
                JsonNode query = queries.get(j);
                String queryPath = path + "/queries/" + j;
                String value = requiredText(query, queryPath);
                if (query.asString().codePointCount(0, query.asString().length()) > MAX_QUERY_LENGTH) {
                    throw invalidPlan("QUERY_TOO_LONG", queryPath);
                }
                String key = StudyQuery.key(value);
                if (key.isEmpty()) throw invalidPlan("EXPECTED_NON_BLANK_TEXT", queryPath);
                unique.putIfAbsent(key, value);
            }
            subtopics.add(new Subtopic(title, objective, List.copyOf(unique.values())));
        }
        return new Parsed(new StudyPlan(learningObjective, subtopics), List.copyOf(external));
    }

    private static String requiredText(JsonNode field, String path) {
        if (!field.isString()
                || WHITESPACE.matcher(field.asString()).matches()
                || field.asString().isEmpty()) {
            throw invalidPlan("EXPECTED_NON_BLANK_TEXT", path);
        }
        return field.asString().strip();
    }

    private static void requireObject(JsonNode node, int fields, String path) {
        if (node == null || !node.isObject() || node.size() != fields) {
            throw invalidPlan("UNEXPECTED_OBJECT_FIELDS", path);
        }
    }

    private static void requireArray(JsonNode node, int max, String path) {
        if (!node.isArray() || node.size() < 1 || node.size() > max) {
            throw invalidPlan("INVALID_ARRAY_SIZE_OR_TYPE", path);
        }
    }

    private static StudyPlanner.PlanningException invalidPlan(String rule, String path) {
        return new StudyPlanner.PlanningException("INVALID_PLAN", rule, path);
    }
}
