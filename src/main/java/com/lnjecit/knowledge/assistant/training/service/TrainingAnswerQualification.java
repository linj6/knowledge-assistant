package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingAnswerQualification {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Impact {
        NONE,
        PARTIAL,
        FULL
    }

    public enum Qualification {
        INDEPENDENT,
        ASSISTED,
        ANSWER_EXPOSED
    }

    public enum Resolution {
        SNAPSHOT,
        LEGACY_RECONSTRUCTED,
        LEGACY_UNKNOWN
    }

    public enum DeliveredContent {
        QUESTION_CLARIFICATION,
        HINT,
        RELATED_EXPLANATION,
        COMPLETE_ANSWER,
        UNCERTAIN
    }

    public record Resolved(Resolution resolution, Qualification qualification) {
        public Resolved {
            Objects.requireNonNull(resolution);
            if ((resolution == Resolution.LEGACY_UNKNOWN) != (qualification == null)) throw invalid();
        }
    }

    private record Fact(long sequence, Impact impact) {}

    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;

    public TrainingAnswerQualification(TrainingExecutionRepository executions, TrainingTurnRepository turns) {
        this.executions = executions;
        this.turns = turns;
    }

    static Impact impact(DeliveredContent content, Impact proposed) {
        Impact minimum =
                switch (content) {
                    case QUESTION_CLARIFICATION -> Impact.NONE;
                    case HINT, RELATED_EXPLANATION -> Impact.PARTIAL;
                    case COMPLETE_ANSWER, UNCERTAIN -> Impact.FULL;
                };
        return proposed == null || minimum.compareTo(proposed) >= 0 ? minimum : proposed;
    }

    // 仅由已校验内容、目标及来源的真实交付 Checkpoint 写入；事件本身与交付同事务。
    static String delivery(TrainingTurn turn, DeliveredContent kind, Impact proposed, String content) {
        String body = TrainingInput.text(content, 8000, true, false);
        ObjectNode result = JSON.createObjectNode().put("schemaVersion", 1);
        result.putArray("events")
                .addObject()
                .put("schemaVersion", 2)
                .put("type", "ASSISTANCE")
                .put("turnId", turn.id().toString())
                .put("contentKind", kind.name())
                .put("impact", impact(kind, proposed).name())
                .put("content", body);
        return result.toString();
    }

    String freeze(TrainingTask task, TrainingTurn turn, TrainingExecution original, String request) {
        long sequence = Math.addExact(task.lastInteractionSequence(), 1);
        List<Fact> facts = facts(task.ownerUserId(), turn, sequence);
        ObjectNode snapshot = JSON.createObjectNode()
                .put("schemaVersion", 2)
                .put("qualification", qualification(facts).name())
                .put("answerInteractionSequence", sequence)
                .put("originalExecutionId", original.id().toString())
                .put("requestFingerprint", original.requestFingerprint());
        snapshot.set("request", JSON.readTree(request));
        snapshot.set(
                "auxiliaryEventSequences",
                JSON.valueToTree(facts.stream().map(Fact::sequence).toList()));
        return snapshot.toString();
    }

    public Resolved resolve(long owner, TrainingTurn turn) {
        if (turns.findTurn(owner, turn.id()).filter(turn::equals).isEmpty()) throw invalid();
        if (turn.answerSnapshot() == null || turn.answerInteractionSequence() == null) throw invalid();
        JsonNode snapshot = JSON.readTree(turn.answerSnapshot());
        JsonNode version = snapshot.path("schemaVersion");
        if (!version.isIntegralNumber() || !version.canConvertToInt()) throw invalid();
        if (version.intValue() == 2) {
            List<Fact> facts = facts(owner, turn, turn.answerInteractionSequence());
            Qualification frozen;
            try {
                frozen = Qualification.valueOf(snapshot.path("qualification").asText());
            } catch (IllegalArgumentException failure) {
                throw invalid();
            }
            TrainingExecution root = originalExecution(owner, turn);
            if (!root.taskId().equals(turn.taskId())
                    || !Objects.equals(root.turnId(), turn.id())
                    || !snapshot.path("originalExecutionId")
                            .asText()
                            .equals(root.id().toString())
                    || !snapshot.path("requestFingerprint").asText().equals(root.requestFingerprint())
                    || !snapshot.path("request").equals(JSON.readTree(root.input()))
                    || !Objects.equals(
                            turn.userAnswer(),
                            snapshot.path("request")
                                    .path("request")
                                    .path("text")
                                    .asText(null))
                    || !snapshot.path("answerInteractionSequence").isIntegralNumber()
                    || !snapshot.path("answerInteractionSequence").canConvertToLong()
                    || snapshot.path("answerInteractionSequence").asLong() != turn.answerInteractionSequence()
                    || frozen != qualification(facts)
                    || snapshot.size() != 7
                    || !matchesSequences(snapshot.path("auxiliaryEventSequences"), facts)) throw invalid();
            return new Resolved(Resolution.SNAPSHOT, frozen);
        }
        if (version.intValue() != 1
                || snapshot.has("qualification")
                || snapshot.has("answerInteractionSequence")
                || snapshot.has("originalExecutionId")
                || snapshot.has("requestFingerprint")) throw invalid();
        boolean legacyRequest = "execution".equals(snapshot.path("kind").asText())
                && snapshot.path("request").path("text").isTextual()
                && Objects.equals(
                        turn.userAnswer(), snapshot.path("request").path("text").asText());
        boolean legacyMode = snapshot.path("mode").isTextual()
                && (!snapshot.has("auxiliaryEventSequences")
                        || snapshot.path("auxiliaryEventSequences").isArray());
        if (!legacyRequest && !legacyMode) throw invalid();
        if (legacyRequest) {
            TrainingExecution root = originalExecution(owner, turn);
            if (!snapshot.equals(JSON.readTree(root.input()))
                    || !root.requestFingerprint()
                            .equals(TrainingRequestIdentity.canonical("execution", snapshot.path("request"))
                                    .fingerprint())) throw invalid();
        }
        // M1 仅保存原请求，没有正式辅助交付能力或可证明完整性的旧资格协议。
        return new Resolved(Resolution.LEGACY_UNKNOWN, null);
    }

    private TrainingExecution originalExecution(long owner, TrainingTurn turn) {
        TrainingExecution root = executions
                .findExecution(owner, turn.answerExecutionId())
                .orElseThrow(TrainingAnswerQualification::invalid);
        while (root.retryOfExecutionId() != null) {
            if (!root.taskId().equals(turn.taskId()) || !Objects.equals(root.turnId(), turn.id())) throw invalid();
            root = executions
                    .findExecution(owner, root.retryOfExecutionId())
                    .orElseThrow(TrainingAnswerQualification::invalid);
        }
        if (!root.taskId().equals(turn.taskId())
                || !Objects.equals(root.turnId(), turn.id())
                || !("ANSWER".equals(root.action()) || "FREE_TEXT".equals(root.action()))) throw invalid();
        return root;
    }

    private List<Fact> facts(long owner, TrainingTurn turn, long before) {
        List<Fact> facts = new ArrayList<>();
        if (turn.retryOfTurnId() != null) {
            TrainingTurn original =
                    turns.findTurn(owner, turn.retryOfTurnId()).orElseThrow(TrainingAnswerQualification::invalid);
            if (!original.taskId().equals(turn.taskId())
                    || !original.pointKey().equals(turn.pointKey())
                    || original.sequence() >= turn.sequence()) throw invalid();
            facts.addAll(facts(owner, original, before));
            if (original.assessment() != null) {
                // 纠正会推进 Turn 的最新序号。重答只继承答题前实际交付的最后一份反馈，失效也不能撤销曝光。
                JsonNode assessment = JSON.readTree(original.assessment());
                long feedbackSequence = 0;
                for (JsonNode revision : assessment.path("revisions")) {
                    if (!revision.path("assessment").path("feedback").isTextual()) continue;
                    JsonNode sequence = revision.path("interactionSequence");
                    if (original.answerInteractionSequence() == null
                            || !sequence.isIntegralNumber()
                            || !sequence.canConvertToLong()
                            || sequence.longValue() <= original.answerInteractionSequence()
                            || sequence.longValue() > original.lastInteractionSequence()) throw invalid();
                    if (sequence.longValue() < before)
                        feedbackSequence = Math.max(feedbackSequence, sequence.longValue());
                }
                if (feedbackSequence > 0) facts.add(new Fact(feedbackSequence, Impact.FULL));
            }
        }
        for (TrainingExecution execution : executions.findExecutionCandidates(
                owner, turn.taskId(), turn.questionInteractionSequence(), before - 1)) {
            if (execution.result() == null || !Objects.equals(execution.turnId(), turn.id())) continue;
            JsonNode result = JSON.readTree(execution.result());
            if (!result.path("schemaVersion").isIntegralNumber()
                    || !result.path("schemaVersion").canConvertToInt()
                    || result.path("schemaVersion").intValue() != 1) continue;
            for (JsonNode event : result.path("events")) {
                if (!event.path("turnId").isTextual()
                        || !turn.id().toString().equals(event.path("turnId").asText())
                        || !event.path("interactionSequence").isIntegralNumber()
                        || !event.path("interactionSequence").canConvertToLong()) continue;
                long sequence = event.path("interactionSequence").asLong();
                if (sequence <= turn.questionInteractionSequence() || sequence >= before) continue;
                if ("ASSISTANCE".equals(event.path("type").asText())) {
                    try {
                        Impact applied = Impact.valueOf(event.path("impact").asText());
                        DeliveredContent kind = DeliveredContent.valueOf(
                                event.path("contentKind").asText());
                        if (!event.path("deliveryRunVersion").isIntegralNumber()
                                || !event.path("deliveryRunVersion").canConvertToLong()
                                || event.path("deliveryRunVersion").asLong() <= 0
                                || event.path("deliveryRunVersion").asLong() > execution.runVersion()
                                || !event.path("schemaVersion").isIntegralNumber()
                                || !event.path("schemaVersion").canConvertToInt()
                                || event.path("schemaVersion").intValue() != 2
                                || !event.path("interactionSequence").canConvertToLong()
                                || execution.firstInteractionSequence() == null
                                || execution.lastInteractionSequence() == null
                                || sequence < execution.firstInteractionSequence()
                                || sequence > execution.lastInteractionSequence()
                                || !event.path("content").isTextual()
                                || event.path("content").asText().isBlank()
                                || impact(kind, applied) != applied) throw invalid();
                        facts.add(new Fact(sequence, applied));
                    } catch (IllegalArgumentException failure) {
                        throw invalid();
                    }
                }
            }
        }
        return facts.stream().sorted(Comparator.comparingLong(Fact::sequence)).toList();
    }

    private static boolean matchesSequences(JsonNode node, List<Fact> facts) {
        if (!node.isArray() || node.size() != facts.size()) return false;
        for (int index = 0; index < facts.size(); index++) {
            if (!node.get(index).isIntegralNumber()
                    || !node.get(index).canConvertToLong()
                    || node.get(index).longValue() != facts.get(index).sequence()) return false;
        }
        return true;
    }

    Impact currentImpact(TrainingTask task, TrainingTurn turn) {
        return maximumImpact(facts(task.ownerUserId(), turn, Math.addExact(task.lastInteractionSequence(), 1)));
    }

    private static Impact maximumImpact(List<Fact> facts) {
        return facts.stream().map(Fact::impact).max(Comparator.naturalOrder()).orElse(Impact.NONE);
    }

    private static Qualification qualification(List<Fact> facts) {
        Impact impact = maximumImpact(facts);
        return switch (impact) {
            case NONE -> Qualification.INDEPENDENT;
            case PARTIAL -> Qualification.ASSISTED;
            case FULL -> Qualification.ANSWER_EXPOSED;
        };
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("INVALID_TRAINING_ANSWER_QUALIFICATION");
    }
}
