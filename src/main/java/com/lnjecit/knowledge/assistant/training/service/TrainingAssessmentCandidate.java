package com.lnjecit.knowledge.assistant.training.service;

import java.util.HashSet;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Assessing 的模型建议，业务身份及有效性由 Java 另行裁决。 */
record TrainingAssessmentCandidate(JsonNode document, Outcome outcome, Level proposedLevel) {
    enum Outcome {
        CORRECT,
        PARTIALLY_CORRECT,
        INCORRECT,
        UNKNOWN,
        INSUFFICIENT
    }

    enum Level {
        UNASSESSED,
        WEAK,
        PARTIAL,
        GOOD,
        PROFICIENT
    }

    enum Action {
        FOLLOW_UP,
        NEW_QUESTION,
        EXPLAIN,
        CLARIFY,
        NEXT_POINT,
        NEXT_MODULE,
        WAIT_USER,
        COMPLETE
    }

    enum Adjustment {
        INCREASE,
        KEEP,
        DECREASE
    }

    enum FindingType {
        MISCONCEPTION,
        CORE_OMISSION,
        UNKNOWN
    }

    enum Grounding {
        GENERAL,
        LOCAL_EVIDENCE,
        INSUFFICIENT_EVIDENCE
    }

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    static TrainingAssessmentCandidate parse(String raw, TrainingAnswerQualification.Resolved qualification) {
        try {
            JsonNode root = JSON.readTree(raw);
            JsonNode refsUsed = root.path("contentRefs");
            if (!refsUsed.isMissingNode()) {
                strings(refsUsed, 5, 64);
                ((tools.jackson.databind.node.ObjectNode) root).remove("contentRefs");
            }
            fields(
                    root,
                    "schemaVersion",
                    "assessment",
                    "masterySuggestion",
                    "weaknessSuggestions",
                    "decisionSuggestion",
                    "blockingFindings",
                    "resolvedBlockingRefs",
                    "grounding");
            requireVersion(root);
            JsonNode assessment = root.path("assessment");
            fields(assessment, "outcome", "correctPoints", "missingPoints", "incorrectPoints", "feedback");
            Outcome outcome = value(assessment.path("outcome"), Outcome.class);
            strings(assessment.path("correctPoints"), 8, 300);
            strings(assessment.path("missingPoints"), 8, 300);
            for (JsonNode item : array(assessment.path("incorrectPoints"), 8)) {
                fields(item, "userClaim", "correction");
                text(item.path("userClaim"), 300);
                text(item.path("correction"), 300);
            }
            text(assessment.path("feedback"), 800);
            JsonNode mastery = root.path("masterySuggestion");
            fields(mastery, "proposedLevel", "reason");
            Level level = value(mastery.path("proposedLevel"), Level.class);
            text(mastery.path("reason"), 300);
            TrainingWeakness.validate(array(root.path("weaknessSuggestions"), 5));
            JsonNode decision = root.path("decisionSuggestion");
            fields(decision, "action", "focus", "difficultyAdjustment", "reason");
            value(decision.path("action"), Action.class);
            text(decision.path("focus"), 300);
            value(decision.path("difficultyAdjustment"), Adjustment.class);
            text(decision.path("reason"), 300);
            Set<String> refs = new HashSet<>();
            JsonNode findings = array(root.path("blockingFindings"), 8);
            for (JsonNode item : findings) {
                fields(item, "findingRef", "type", "content", "focus");
                if (!refs.add(text(item.path("findingRef"), 64))) throw invalid();
                FindingType type = value(item.path("type"), FindingType.class);
                text(item.path("content"), 300);
                text(item.path("focus"), 300);
                if (outcome == Outcome.CORRECT
                        || outcome == Outcome.INSUFFICIENT
                        || (type == FindingType.UNKNOWN && outcome != Outcome.UNKNOWN)
                        || (outcome == Outcome.UNKNOWN && type != FindingType.UNKNOWN)) throw invalid();
            }
            if (valid(outcome, qualification)
                    && (outcome == Outcome.INCORRECT || outcome == Outcome.UNKNOWN)
                    && findings.isEmpty()) throw invalid();
            strings(root.path("resolvedBlockingRefs"), 8, 64);
            JsonNode grounding = root.path("grounding");
            if (grounding.has("claims")) fields(grounding, "basis", "evidenceIds", "claims");
            else fields(grounding, "basis", "evidenceIds");
            value(grounding.path("basis"), Grounding.class);
            strings(grounding.path("evidenceIds"), 8, 64);
            if (!refsUsed.isMissingNode()) ((tools.jackson.databind.node.ObjectNode) root).set("contentRefs", refsUsed);
            return new TrainingAssessmentCandidate(root, outcome, level);
        } catch (JacksonException | IllegalArgumentException failure) {
            throw invalid();
        }
    }

    static boolean valid(Outcome outcome, TrainingAnswerQualification.Resolved qualification) {
        return outcome != Outcome.INSUFFICIENT
                && (qualification.qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT
                        || qualification.qualification() == TrainingAnswerQualification.Qualification.ASSISTED);
    }

    boolean independentPositive(TrainingAnswerQualification.Resolved qualification) {
        return outcome == Outcome.CORRECT
                && valid(outcome, qualification)
                && qualification.qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT;
    }

    // 仅接受绑定实际考察目标及评价内容的阻塞候选，语义是否准确仍由评价质量验收验证。
    void requireFindingScope(JsonNode question, String objective) {
        for (JsonNode item : document.path("blockingFindings")) {
            String focus = item.path("focus").asText();
            boolean withinScope = focus.equals(objective);
            for (JsonNode key : question.path("expectedKeyPoints")) {
                if (focus.equals(key.asText())) withinScope = true;
            }
            if (!withinScope) throw invalid();
            String content = item.path("content").asText();
            FindingType type = value(item.path("type"), FindingType.class);
            boolean supported = type == FindingType.UNKNOWN;
            if (type == FindingType.CORE_OMISSION) {
                for (JsonNode missing : document.path("assessment").path("missingPoints"))
                    if (content.equals(missing.asText())) supported = true;
            }
            if (type == FindingType.MISCONCEPTION) {
                for (JsonNode incorrect : document.path("assessment").path("incorrectPoints"))
                    if (content.equals(incorrect.path("userClaim").asText())) supported = true;
            }
            if (!supported) throw invalid();
        }
    }

    static void requireVersion(JsonNode root) {
        JsonNode version = root.path("schemaVersion");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1) throw invalid();
    }

    static void fields(JsonNode node, String... names) {
        if (!node.isObject() || node.size() != names.length) throw invalid();
        for (String name : names) if (!node.has(name)) throw invalid();
    }

    private static JsonNode array(JsonNode node, int maximum) {
        if (!node.isArray() || node.size() > maximum) throw invalid();
        return node;
    }

    private static void strings(JsonNode node, int maximum, int length) {
        Set<String> seen = new HashSet<>();
        for (JsonNode item : array(node, maximum)) {
            if (!seen.add(text(item, length))) throw invalid();
        }
    }

    static String text(JsonNode node, int maximum) {
        if (!node.isTextual()) throw invalid();
        String raw = node.asText();
        if (raw.codePointCount(0, raw.length()) > maximum) throw invalid();
        return TrainingInput.text(raw, maximum, true, false);
    }

    static <E extends Enum<E>> E value(JsonNode node, Class<E> type) {
        if (!node.isTextual()) throw invalid();
        return Enum.valueOf(type, node.asText());
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("INVALID_TRAINING_ASSESSMENT");
    }
}
