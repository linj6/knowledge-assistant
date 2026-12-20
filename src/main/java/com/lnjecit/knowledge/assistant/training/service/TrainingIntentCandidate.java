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

record TrainingIntentCandidate(
        Intent intent, List<Intent> secondaryIntents, Target target, String reason, String clarificationQuestion) {
    enum Intent {
        ANSWER,
        HINT,
        EXPLAIN,
        QUESTION,
        CHALLENGE,
        CONTINUE,
        REANSWER,
        SKIP,
        NAVIGATE,
        CLARIFY
    }

    enum TargetType {
        MODULE,
        KNOWLEDGE_POINT,
        TURN,
        ASSESSMENT_REVISION
    }

    enum Selector {
        CURRENT,
        NEXT,
        PREVIOUS,
        CANDIDATE,
        UNRESOLVED
    }

    record Target(TargetType type, Selector selector, String candidateRef, String mention) {}

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    static TrainingIntentCandidate parse(String raw) {
        try {
            JsonNode root = JSON.readTree(raw);
            fields(
                    root,
                    Set.of("schemaVersion", "intent", "secondaryIntents", "target", "reason", "clarificationQuestion"));
            if (!root.path("schemaVersion").isIntegralNumber()
                    || root.path("schemaVersion").asInt(-1) != 1
                    || !root.path("schemaVersion").canConvertToInt()) throw invalid();
            Intent intent = value(root.path("intent"), Intent.class);
            JsonNode secondary = root.path("secondaryIntents");
            if (!secondary.isArray() || secondary.size() > 9) throw invalid();
            List<Intent> items = new ArrayList<>();
            Set<Intent> seen = new HashSet<>();
            seen.add(intent);
            for (JsonNode node : secondary) {
                Intent item = value(node, Intent.class);
                if (!seen.add(item)) throw invalid();
                items.add(item);
            }
            Target target = null;
            if (root.hasNonNull("target")) {
                JsonNode node = root.get("target");
                fields(node, Set.of("type", "selector", "candidateRef", "mention"));
                Selector selector = value(node.path("selector"), Selector.class);
                String ref = optionalText(node.get("candidateRef"), 64);
                if ((selector == Selector.CANDIDATE) != (ref != null)
                        || (ref != null && !ref.equals(node.path("candidateRef").asText()))) throw invalid();
                target = new Target(
                        value(node.path("type"), TargetType.class),
                        selector,
                        ref,
                        optionalText(node.get("mention"), 300));
            }
            String clarification = optionalText(root.get("clarificationQuestion"), 300);
            if (!root.has("clarificationQuestion") || (intent == Intent.CLARIFY && clarification == null))
                throw invalid();
            return new TrainingIntentCandidate(
                    intent, List.copyOf(items), target, text(root.path("reason"), 300), clarification);
        } catch (JacksonException | IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        if (!node.isObject() || node.properties().stream().anyMatch(entry -> !allowed.contains(entry.getKey())))
            throw invalid();
    }

    private static <E extends Enum<E>> E value(JsonNode node, Class<E> type) {
        if (!node.isTextual()) throw invalid();
        return Enum.valueOf(type, node.asText());
    }

    private static String text(JsonNode node, int limit) {
        if (!node.isTextual()) throw invalid();
        return TrainingInput.text(node.asText(), limit, true, false);
    }

    private static String optionalText(JsonNode node, int limit) {
        return node == null || node.isNull() ? null : text(node, limit);
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("INVALID_TRAINING_INTENT");
    }
}
