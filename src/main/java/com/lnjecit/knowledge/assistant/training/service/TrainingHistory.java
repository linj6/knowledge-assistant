package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 展开已提交的交互事实。轮次顺序、修订顺序和事件顺序分别保留。 */
final class TrainingHistory {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Entry(
            long sequence,
            String type,
            UUID point,
            Long turnId,
            String text,
            String revision,
            boolean stable,
            JsonNode source,
            TrainingKnowledgePoint target) {
        Entry(
                long sequence,
                String type,
                UUID point,
                Long turnId,
                String text,
                String revision,
                boolean stable,
                JsonNode source) {
            this(sequence, type, point, turnId, text, revision, stable, source, null);
        }

        ObjectNode prompt() {
            return JSON.createObjectNode().put("type", type).put("content", text);
        }
    }

    static List<Entry> merge(
            TrainingTask task,
            TrainingPlanService plans,
            List<TrainingTurn> turns,
            List<TrainingExecution> executions) {
        Map<Long, TrainingTurn> byTurn = new HashMap<>();
        java.util.Set<Long> answers = new java.util.HashSet<>();
        Map<Long, Entry> ordered = new TreeMap<>();
        Map<String, Long> effective = new HashMap<>();
        for (TrainingTurn turn : turns) {
            byTurn.put(turn.id(), turn);
            boolean stable =
                    turn.status() != TrainingTurnStatus.WAITING_ANSWER && turn.status() != TrainingTurnStatus.ANSWERED;
            JsonNode question = JSON.readTree(turn.question());
            JsonNode audit = turn.evidence() == null ? null : JSON.readTree(turn.evidence());
            if ("LOCAL".equals(turn.actualSourceMode()) && audit == null) audit = JSON.createObjectNode();
            put(
                    ordered,
                    new Entry(
                            turn.questionInteractionSequence(),
                            "QUESTION",
                            turn.pointKey(),
                            turn.id(),
                            question.path("question").asText(null),
                            null,
                            stable,
                            audit));
            if (turn.answerInteractionSequence() != null) {
                put(
                        ordered,
                        new Entry(
                                turn.answerInteractionSequence(),
                                "ANSWER",
                                turn.pointKey(),
                                turn.id(),
                                turn.userAnswer(),
                                null,
                                stable,
                                null));
                answers.add(turn.answerExecutionId());
                if (turn.answerSnapshot() != null) {
                    JsonNode original = JSON.readTree(turn.answerSnapshot()).path("originalExecutionId");
                    if (original.isTextual()) answers.add(original.asLong());
                }
            }
            if (turn.assessment() == null) continue;
            JsonNode document = JSON.readTree(turn.assessment());
            JsonNode current = TrainingAssessmentOutcome.effective(document);
            if (current != null) effective.put(current.path("revisionId").asText(), turn.id());
            for (JsonNode revision : document.path("revisions")) {
                long sequence = revision.path("interactionSequence").asLong();
                if (sequence <= 0) continue;
                boolean valid = revision.equals(current);
                put(
                        ordered,
                        new Entry(
                                sequence,
                                "ASSESSMENT",
                                turn.pointKey(),
                                turn.id(),
                                valid
                                        ? revision.path("assessment")
                                                .path("feedback")
                                                .asText(null)
                                        : null,
                                valid ? revision.path("revisionId").asText() : null,
                                true,
                                revision));
            }
            // 纯失效会推进末尾序号，但不会追加一条伪评价。
            if (!ordered.containsKey(turn.lastInteractionSequence()) && current == null)
                put(
                        ordered,
                        new Entry(
                                turn.lastInteractionSequence(),
                                "INVALIDATION",
                                turn.pointKey(),
                                turn.id(),
                                null,
                                null,
                                true,
                                null));
        }
        for (TrainingExecution execution : executions) {
            if (execution.result() == null) continue;
            JsonNode result = JSON.readTree(execution.result());
            TrainingTurn turn = byTurn.get(execution.turnId());
            UUID boundPoint = turn == null ? null : turn.pointKey();
            boolean terminal =
                    switch (execution.status()) {
                        case SUCCESS, FAILED, CANCELLED -> true;
                        default -> false;
                    };
            for (JsonNode event : result.path("events")) {
                long sequence = event.path("interactionSequence").asLong();
                String type = event.path("type").asText();
                boolean input = Long.valueOf(sequence).equals(execution.inputInteractionSequence());
                UUID point = boundPoint;
                TrainingKnowledgePoint target = null;
                String text = null;
                JsonNode source = null;
                String revision = null;
                if (input && !answers.contains(execution.id())) {
                    text = JSON.readTree(execution.input())
                            .path("request")
                            .path("text")
                            .asText(null);
                } else if ("ASSISTANCE".equals(type) || "EXPLANATION".equals(type)) {
                    JsonNode explanation = result.path("explanation");
                    if ("EXPLANATION".equals(type)) {
                        // 讲解的业务目标与执行绑定的当前轮次可以不同。旧记录按原目标 ID 恢复。
                        TrainingTurn targetTurn = "TURN"
                                        .equals(explanation.path("targetType").asText())
                                ? byTurn.get(explanation.path("targetId").asLong())
                                : null;
                        target = plans.explanationTarget(task, explanation, targetTurn);
                        point = target == null ? null : target.pointKey();
                        if (target == null
                                && java.util.Set.of("TURN", "KNOWLEDGE_POINT")
                                        .contains(explanation.path("targetType").asText()))
                            explanation = JSON.createObjectNode();
                    }
                    text = ("ASSISTANCE".equals(type) ? event : explanation)
                            .path("content")
                            .asText(null);
                    source = "ASSISTANCE".equals(type)
                            ? event.path("evidenceAudit")
                            : result.path("explanationEvidence");
                    revision = result.path("decisionContinuation")
                            .path("sourceRevisionId")
                            .asText(null);
                } else if ("CLARIFICATION".equals(type)) {
                    JsonNode intent = result.path("intentRecognition");
                    text = intent.path("clarificationQuestion").asText(null);
                    source = intent;
                    if (text == null) {
                        text = result.path("clarification").asText(null);
                        revision = result.path("assessmentRevisionId").asText(null);
                        source = result.path("decisionContinuation");
                    }
                }
                if ("CHALLENGE_REVIEW".equals(type)) {
                    source = result.path("challengeReview");
                    text = source.path("reason").asText(null);
                }
                if (source != null
                        && "GENERAL".equals(execution.actualSourceMode())
                        && !source.has("sourceDependencies")) source = result;
                put(
                        ordered,
                        new Entry(
                                sequence,
                                type,
                                point,
                                execution.turnId(),
                                text,
                                revision,
                                !input || terminal || answers.contains(execution.id()),
                                source,
                                target));
            }
        }
        // 失效修订的派生讲解和旧题不再进入上下文。保留序号和原答，避免水位跨过未知事件。
        for (Entry entry : ordered.values()) {
            if (entry.text() == null) continue;
            boolean invalid = entry.revision() != null && !effective.containsKey(entry.revision());
            if (invalid
                    || !currentRevisions(
                            entry.source(), (turnId, revisionId) -> Objects.equals(effective.get(revisionId), turnId)))
                ordered.put(
                        entry.sequence(),
                        new Entry(
                                entry.sequence(),
                                entry.type(),
                                entry.point(),
                                entry.turnId(),
                                null,
                                null,
                                entry.stable(),
                                null));
        }
        return List.copyOf(ordered.values());
    }

    // 历史注入与直接回查使用同一修订身份，原始交互和答卷仍保留。
    static boolean currentRevisions(JsonNode source, java.util.function.BiPredicate<Long, String> effective) {
        if (source == null) return true;
        for (JsonNode ref : source.path("contextRevisions"))
            if (!effective.test(
                    ref.path("turnId").asLong(), ref.path("revisionId").asText())) return false;
        return true;
    }

    private static void put(Map<Long, Entry> entries, Entry item) {
        if (item.sequence() <= 0 || entries.putIfAbsent(item.sequence(), item) != null)
            throw TrainingPlanService.ineligible();
    }

    static List<Entry> stablePrefix(List<Entry> history, long through) {
        int start = 0;
        while (start < history.size() && history.get(start).sequence() <= through) start++;
        int end = start;
        while (end < history.size()
                && history.get(end).sequence() == through + 1
                && history.get(end).stable()) {
            through++;
            end++;
        }
        return history.subList(start, end);
    }
}
