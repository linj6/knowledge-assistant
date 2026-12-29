package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 点内弱点投影。历史事件保留首次身份，当前归因只取有效证据。 */
final class TrainingWeakness {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    enum Type {
        KNOWLEDGE_GAP,
        MISCONCEPTION,
        UNVERIFIED_KNOWLEDGE
    }

    enum Action {
        OPEN,
        RESOLVE
    }

    static ObjectNode projection(TrainingMastery previous) {
        ObjectNode doc = previous == null
                ? JSON.createObjectNode().put("schemaVersion", 1)
                : (ObjectNode) JSON.readTree(previous.weaknesses());
        doc.withArray("weaknesses");
        return doc;
    }

    static JsonNode find(JsonNode items, String key) {
        for (JsonNode item : items) if (key.equals(item.path("weaknessKey").asText())) return item;
        return null;
    }

    static ArrayNode candidates(TrainingMastery previous) {
        ArrayNode result = JSON.createArrayNode();
        for (JsonNode item : projection(previous).path("weaknesses")) {
            result.addObject()
                    .put("ref", item.path("weaknessKey").asText())
                    .put("type", item.path("type").asText())
                    .put("status", item.path("status").asText())
                    .put("description", item.path("description").asText());
        }
        return result;
    }

    // 弱点描述来源于历史评价，重新注入前核验实际归因及其受限内容。
    static ArrayNode authorized(
            TrainingMastery previous,
            com.lnjecit.knowledge.assistant.training.entity.TrainingTask task,
            com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository turns,
            TrainingLocalContext local,
            java.util.List<TrainingLocalContext.Evidence> sources) {
        ArrayNode candidates = candidates(previous);
        if (candidates.isEmpty()) return candidates;
        Set<String> pending = new HashSet<>();
        for (JsonNode item : projection(previous).path("weaknesses"))
            pending.add(item.path("revisionId").asText());
        for (com.lnjecit.knowledge.assistant.training.entity.TrainingTurn turn :
                turns.findTurnCandidates(task.ownerUserId(), task.id(), 0, task.lastInteractionSequence())) {
            if (!previous.pointKey().equals(turn.pointKey()) || turn.assessment() == null) continue;
            JsonNode revision = TrainingAssessmentOutcome.effective(JSON.readTree(turn.assessment()));
            if (revision == null) continue;
            if (pending.remove(revision.path("revisionId").asText()))
                sources.addAll(local.revisionDependencies(task, revision));
        }
        if (!pending.isEmpty()) throw TrainingPlanService.ineligible();
        return candidates;
    }

    static void validate(JsonNode suggestions) {
        for (JsonNode item : suggestions) {
            if (item.isTextual()) {
                TrainingAssessmentCandidate.text(item, 300);
                continue;
            }
            TrainingAssessmentCandidate.fields(item, "type", "description", "existingWeaknessKey", "action");
            TrainingAssessmentCandidate.value(item.path("type"), Type.class);
            TrainingAssessmentCandidate.value(item.path("action"), Action.class);
            TrainingAssessmentCandidate.text(item.path("description"), 300);
            if (!item.path("existingWeaknessKey").isNull())
                TrainingAssessmentCandidate.text(item.path("existingWeaknessKey"), 64);
        }
    }

    static String apply(TrainingMastery previous, ObjectNode revision) {
        return applyToProjection(projection(previous), revision, null);
    }

    static String applyToProjection(ObjectNode projection, ObjectNode revision, JsonNode replaced) {
        ArrayNode items = projection.withArray("weaknesses");
        Set<String> seen = new HashSet<>();
        Set<String> descriptions = new HashSet<>();
        for (JsonNode suggestion : revision.path("weaknessSuggestions")) {
            boolean legacy = suggestion.isTextual();
            String description = legacy
                    ? suggestion.asText()
                    : suggestion.path("description").asText();
            String type = legacy ? "KNOWLEDGE_GAP" : suggestion.path("type").asText();
            String ref = suggestion.path("existingWeaknessKey").asText("");
            String normalized = TrainingPlanCandidate.key(description);
            if (!descriptions.add(type + ":" + normalized)) throw TrainingAssessmentCandidate.invalid();
            boolean resolve = "RESOLVE".equals(suggestion.path("action").asText());
            JsonNode existing = find(items, ref);
            if (!ref.isEmpty()
                    && (existing == null || !type.equals(existing.path("type").asText())))
                throw TrainingAssessmentCandidate.invalid();
            JsonNode matched = matchDescription(items, type, normalized);
            if (matched != null) {
                if (existing != null && !existing.equals(matched)) throw TrainingAssessmentCandidate.invalid();
                existing = matched;
            }
            if (resolve
                    && (ref.isEmpty()
                            || existing == null
                            || "RESOLVED".equals(existing.path("status").asText())
                            || !revision.path("independentPositiveEvidence").asBoolean()))
                throw TrainingAssessmentCandidate.invalid();
            if (!resolve && "CORRECT".equals(revision.path("result").asText()) && !"UNVERIFIED_KNOWLEDGE".equals(type))
                throw TrainingAssessmentCandidate.invalid();
            // 首次暴露被替代时，只继承原修订的身份和首次发现信息。原事件不参与重放，也不能作为解决依据。
            if (existing == null
                    && replaced != null
                    && revision.path("pointKey").equals(replaced.path("pointKey"))) {
                existing = matchDescription(replaced.path("weaknessChanges"), type, normalized);
            }
            String key = existing == null
                    ? UUID.randomUUID().toString()
                    : existing.path("weaknessKey").asText();
            if (!seen.add(key)) throw TrainingAssessmentCandidate.invalid();
            String turn = revision.path("turnId").asText();
            ObjectNode change = revision.withArray("weaknessChanges")
                    .addObject()
                    .put("weaknessKey", key)
                    .put("type", type)
                    .put("description", description)
                    .put("status", resolve ? "RESOLVED" : "OPEN")
                    .put(
                            "firstDetectedTurnId",
                            existing == null
                                    ? turn
                                    : existing.path("firstDetectedTurnId").asText())
                    .put("lastEvidenceTurnId", turn)
                    .put("revisionId", revision.path("revisionId").asText());
            if (existing != null)
                change.put("firstRevisionId", existing.path("firstRevisionId").asText());
            else change.put("firstRevisionId", revision.path("revisionId").asText());
            replay(items, change, find(items, key));
        }
        return projection.toString();
    }

    private static JsonNode matchDescription(JsonNode items, String type, String normalized) {
        JsonNode matched = null;
        for (JsonNode item : items) {
            if (type.equals(item.path("type").asText())
                    && normalized.equals(
                            TrainingPlanCandidate.key(item.path("description").asText()))) {
                if (matched != null) throw TrainingAssessmentCandidate.invalid();
                matched = item;
            }
        }
        return matched;
    }

    static void replayChanges(
            ArrayNode items, Map<String, String> replayKeys, JsonNode revision, boolean independentCorrect) {
        for (JsonNode change : revision.path("weaknessChanges")) {
            String key = change.path("weaknessKey").asText();
            JsonNode prior = find(items, replayKeys.getOrDefault(key, key));
            if ("RESOLVED".equals(change.path("status").asText())) {
                if (!independentCorrect
                        || !revision.path("independentPositiveEvidence").asBoolean()
                        || prior == null) continue;
            } else if (prior == null) {
                // 纠正可能使后续暴露与前序缺口完全重复。只在本次重放中沿用先出现的身份，
                // 让后续引用原键的讲解和解决仍能定位该缺口，保留历史事件原文。
                prior = matchDescription(
                        items,
                        change.path("type").asText(),
                        TrainingPlanCandidate.key(change.path("description").asText()));
                if (prior != null) replayKeys.put(key, prior.path("weaknessKey").asText());
            }
            replay(items, change, prior);
        }
    }

    private static void replay(ArrayNode items, JsonNode change, JsonNode prior) {
        ObjectNode current = prior == null ? items.addObject() : (ObjectNode) prior;
        if (prior == null) {
            current.put("weaknessKey", change.path("weaknessKey").asText())
                    .put("firstRevisionId", change.path("firstRevisionId").asText())
                    .put("type", change.path("type").asText())
                    .put("description", change.path("description").asText())
                    .put(
                            "firstDetectedTurnId",
                            change.path("firstDetectedTurnId").asText())
                    .put(
                            "firstEffectiveTurnId",
                            change.path("lastEvidenceTurnId").asText());
        }
        current.put("status", change.path("status").asText())
                .put("lastEvidenceTurnId", change.path("lastEvidenceTurnId").asText())
                .put("revisionId", change.path("revisionId").asText());
        if ("RESOLVED".equals(current.path("status").asText()))
            current.put("resolvedTurnId", current.path("lastEvidenceTurnId").asText());
        else current.putNull("resolvedTurnId");
    }

    static String explained(TrainingMastery previous, JsonNode refs) {
        ObjectNode doc = projection(previous);
        for (JsonNode ref : refs) {
            JsonNode item = find(doc.path("weaknesses"), ref.asText());
            if (item == null || !"OPEN".equals(item.path("status").asText())) throw TrainingPlanService.ineligible();
            ((ObjectNode) item).put("status", "UNVERIFIED");
        }
        return doc.toString();
    }
}
