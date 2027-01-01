package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class TrainingInput {
    private TrainingInput() {}

    static TrainingAdmission.Create normalize(TrainingAdmission.Create value) {
        if (value == null) throw invalid();
        String source = choice(value.sourceMode(), null, Set.of("GENERAL", "LOCAL"));
        Long base = value.knowledgeBaseId();
        if ("LOCAL".equals(source) ? base == null || base <= 0 : base != null) throw invalid();
        return new TrainingAdmission.Create(
                text(value.topic(), 200, true, true),
                text(value.goal(), 1000, false, false),
                choice(value.knowledgeLevel(), "AUTO", Set.of("AUTO", "BEGINNER", "INTERMEDIATE", "ADVANCED")),
                text(value.requirements(), 2000, false, false),
                value.difficulty() == null ? null : difficulty(value.difficulty()),
                source,
                base,
                choice(value.targetMastery(), "GOOD", Set.of("WEAK", "PARTIAL", "GOOD", "PROFICIENT")));
    }

    static TrainingAdmission.Create fromTask(TrainingTask task) {
        return new TrainingAdmission.Create(
                task.topic(),
                task.trainingGoal(),
                task.initialKnowledgeLevel(),
                task.supplementalRequirements(),
                task.initialDifficulty(),
                task.sourceMode(),
                task.knowledgeBaseId(),
                task.targetMasteryLevel());
    }

    // 从原始持久请求验证两层指纹，再使用规范化快照，保留旧请求事实。
    static TrainingAdmission.Create persisted(TrainingTask task, TrainingExecution original) {
        try {
            if (original == null
                    || !task.id().equals(original.taskId())
                    || !task.ownerUserId().equals(original.ownerUserId())
                    || !task.createRequestId().equals(original.requestId())) throw invalid();
            JsonMapper json = JsonMapper.builder().build();
            JsonNode envelope = json.readTree(original.input());
            JsonNode initial = envelope.path("request");
            if ("REUSE_PLAN".equals(original.action())) {
                TrainingAdmission.ReusedInput input = json.treeToValue(initial, TrainingAdmission.ReusedInput.class);
                TrainingRequestIdentity.Canonical receipt = TrainingRequestIdentity.canonical("REUSE_PLAN", input);
                if (!envelope.equals(json.readTree(receipt.input()))
                        || !original.requestFingerprint().equals(receipt.fingerprint())
                        || !task.createRequestFingerprint()
                                .equals(TrainingRequestIdentity.canonical("reuse", input.source())
                                        .fingerprint())
                        || !normalize(fromTask(task)).equals(input.create())) throw invalid();
                return input.create();
            }
            if (!"GENERATE_PLAN".equals(original.action())) throw invalid();
            JsonNode stored = initial.path("request");
            if (!stored.isObject()
                    || !initial.path("taskId").isIntegralNumber()
                    || initial.path("taskId").asLong() != task.id()
                    || !"GENERATE_PLAN".equals(initial.path("action").asText())
                    || !initial.path("expectedStateVersion").isIntegralNumber()
                    || initial.path("expectedStateVersion").asLong() != 0
                    || !envelope.equals(json.readTree(TrainingRequestIdentity.canonical("initial-execution", initial)
                            .input()))
                    || !original.requestFingerprint()
                            .equals(TrainingRequestIdentity.canonical("initial-execution", initial)
                                    .fingerprint())
                    || !task.createRequestFingerprint()
                            .equals(TrainingRequestIdentity.canonical("create", stored)
                                    .fingerprint())) throw invalid();
            TrainingAdmission.Create request = normalize(json.treeToValue(stored, TrainingAdmission.Create.class));
            if (!request.equals(normalize(fromTask(task)))) throw invalid();
            return request;
        } catch (RuntimeException failure) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
    }

    static String difficulty(String value) {
        return choice(value, null, Set.of("D1", "D2", "D3", "D4"));
    }

    static String choice(String value, String fallback, Set<String> allowed) {
        String resolved = value == null ? fallback : value;
        if (resolved == null || !allowed.contains(resolved)) throw invalid();
        return resolved;
    }

    static String text(String value, int maximum, boolean required, boolean singleLine) {
        if (value == null) {
            if (required) throw invalid();
            return null;
        }
        String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized
                .codePoints()
                .anyMatch(c -> (Character.isISOControl(c) && c != '\n' && c != '\t')
                        || (c >= 0xD800 && c <= 0xDFFF)
                        || (singleLine && (c == '\n' || c == 0x2028 || c == 0x2029)))) throw invalid();
        normalized = normalized.strip();
        if (normalized.isEmpty()) {
            if (required) throw invalid();
            return null;
        }
        if (normalized.codePointCount(0, normalized.length()) > maximum) throw invalid();
        return normalized;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("INVALID_TRAINING_INPUT");
    }
}
