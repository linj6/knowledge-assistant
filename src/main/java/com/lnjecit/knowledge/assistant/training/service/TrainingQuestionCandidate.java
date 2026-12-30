package com.lnjecit.knowledge.assistant.training.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record TrainingQuestionCandidate(
        String question,
        List<String> expectedKeyPoints,
        List<String> commonMisconceptions,
        String referenceExplanation,
        List<String> evidenceIds,
        List<String> verificationTargetRefs,
        JsonNode claims,
        int schemaVersion) {
    TrainingQuestionCandidate(
            String question,
            List<String> expectedKeyPoints,
            List<String> commonMisconceptions,
            String referenceExplanation,
            List<String> evidenceIds) {
        this(question, expectedKeyPoints, commonMisconceptions, referenceExplanation, evidenceIds, List.of(), null, 1);
    }

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    static TrainingQuestionCandidate parse(String raw) {
        return parse(raw, 1);
    }

    static TrainingQuestionCandidate parse(String raw, int version) {
        try {
            JsonNode root = JSON.readTree(raw);
            if (!root.isObject()
                    || root.size() != (version == 2 ? 7 : 6) + (root.has("claims") ? 1 : 0)
                    || !root.path("schemaVersion").isIntegralNumber()
                    || !root.path("schemaVersion").canConvertToInt()
                    || root.path("schemaVersion").intValue() != version) throw invalid();
            return new TrainingQuestionCandidate(
                    text(root.path("question"), 1200),
                    list(root.path("expectedKeyPoints"), 1, 8, 240, true),
                    list(root.path("commonMisconceptions"), 0, 6, 240, true),
                    text(root.path("referenceExplanation"), 1600),
                    list(root.path("evidenceIds"), 0, 8, 64, false),
                    version == 2 ? list(root.path("verificationTargetRefs"), 0, 8, 64, false) : List.of(),
                    root.get("claims"),
                    version);
        } catch (JacksonException | IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static String text(JsonNode node, int maximum) {
        if (!node.isTextual()) throw invalid();
        return TrainingInput.text(node.asText(), maximum, true, false);
    }

    private static List<String> list(JsonNode node, int minimum, int maximum, int length, boolean normalize) {
        if (!node.isArray() || node.size() < minimum || node.size() > maximum) throw invalid();
        List<String> items = new ArrayList<>();
        Set<String> distinct = new HashSet<>();
        for (JsonNode item : node) {
            String value = text(item, length);
            if (!distinct.add(normalize ? TrainingPlanCandidate.key(value) : value)) throw invalid();
            items.add(value);
        }
        return List.copyOf(items);
    }

    void requireEvidence(TrainingLocalContext.Context sources) {
        // 来源引用属于业务资格，非法引用直接拒绝，无结构修复机会。
        if (schemaVersion == 2 && sources != null && claims == null)
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_QUESTION_EVIDENCE);
        if (claims != null) {
            var grounding = JSON.createObjectNode().put("basis", sources == null ? "GENERAL" : "LOCAL_EVIDENCE");
            grounding.set("evidenceIds", JSON.valueToTree(evidenceIds));
            grounding.set("claims", claims);
            Set<String> statements = TrainingGrounding.require(
                    grounding,
                    sources == null
                            ? List.of()
                            : sources.evidence().stream()
                                    .map(TrainingLocalContext.Evidence::id)
                                    .toList(),
                    sources == null,
                    schemaVersion == 2 ? 1600 : 800);
            // 新版按原文核对每个评估要点、误区和参考解释，语义支持由离线评审判断。
            if (schemaVersion == 2
                    && sources != null
                    && (!statements.containsAll(expectedKeyPoints)
                            || !statements.containsAll(commonMisconceptions)
                            || !statements.contains(referenceExplanation)))
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_QUESTION_EVIDENCE);
        }
        if (sources == null
                ? !evidenceIds.isEmpty()
                : evidenceIds.isEmpty()
                        || evidenceIds.stream().anyMatch(id -> sources.evidence().stream()
                                .noneMatch(item -> item.id().equals(id)))) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_QUESTION_EVIDENCE);
        }
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("INVALID_TRAINING_QUESTION");
    }
}
