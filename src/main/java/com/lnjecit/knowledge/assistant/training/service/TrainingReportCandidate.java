package com.lnjecit.knowledge.assistant.training.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 定性陈述只允许引用本次实际注入的知识点和有效修订。 */
final class TrainingReportCandidate {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    static ObjectNode parse(String raw, JsonNode input) {
        if (raw == null || raw.isBlank()) throw TrainingAssessmentCandidate.invalid();
        ObjectNode result;
        try {
            JsonNode root = JSON.readTree(raw);
            TrainingAssessmentCandidate.fields(
                    root, "schemaVersion", "summary", "strengths", "weaknesses", "suggestions");
            TrainingAssessmentCandidate.requireVersion(root);
            result = (ObjectNode) root;
        } catch (JacksonException invalid) {
            throw TrainingAssessmentCandidate.invalid();
        }
        TrainingAssessmentCandidate.text(result.path("summary"), 1600);
        Set<String> points = new HashSet<>();
        for (JsonNode point : input.path("points"))
            points.add(point.path("pointKey").asText());
        Map<String, String> revisions = new HashMap<>();
        for (JsonNode evaluation : input.path("evaluations"))
            revisions.put(
                    evaluation.path("revisionId").asText(),
                    evaluation.path("pointKey").asText());
        for (String field : java.util.List.of("strengths", "weaknesses", "suggestions")) {
            JsonNode statements = result.path(field);
            if (!statements.isArray()
                    || statements.size() > 24
                    || ("suggestions".equals(field) && statements.isEmpty()))
                throw TrainingAssessmentCandidate.invalid();
            for (JsonNode statement : statements) {
                TrainingAssessmentCandidate.fields(statement, "pointKey", "revisionId", "text");
                String point = statement.path("pointKey").textValue();
                TrainingAssessmentCandidate.text(statement.path("text"), 600);
                if (point == null || !points.contains(point)) throw TrainingAssessmentCandidate.invalid();
                JsonNode revision = statement.path("revisionId");
                if (revision.isNull() && "suggestions".equals(field)) continue;
                if (!revision.isTextual() || !point.equals(revisions.get(revision.textValue())))
                    throw TrainingAssessmentCandidate.invalid();
            }
        }
        return result;
    }
}
