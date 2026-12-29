package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class TrainingWeaknessTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void effectiveBlockingFactsFollowBothEndsOfTheVerification() {
        java.util.UUID point = java.util.UUID.randomUUID();
        com.lnjecit.knowledge.assistant.training.entity.TrainingTurn origin =
                org.mockito.Mockito.mock(com.lnjecit.knowledge.assistant.training.entity.TrainingTurn.class);
        com.lnjecit.knowledge.assistant.training.entity.TrainingTurn verification =
                org.mockito.Mockito.mock(com.lnjecit.knowledge.assistant.training.entity.TrainingTurn.class);
        for (com.lnjecit.knowledge.assistant.training.entity.TrainingTurn turn :
                java.util.List.of(origin, verification)) {
            org.mockito.Mockito.when(turn.pointKey()).thenReturn(point);
            org.mockito.Mockito.when(turn.taskId()).thenReturn(11L);
        }
        org.mockito.Mockito.when(origin.id()).thenReturn(51L);
        org.mockito.Mockito.when(verification.id()).thenReturn(52L);
        org.mockito.Mockito.when(origin.lastInteractionSequence()).thenReturn(3L);
        org.mockito.Mockito.when(verification.lastInteractionSequence()).thenReturn(6L);
        String created =
                """
                {"effectiveRevisionId":"R1","revisions":[{"revisionId":"R1","valid":true,
                "blockingFindings":[{"taskId":"11","pointKey":"%s","sourceTurnId":"51","sourceRevisionId":"R1",
                "findingRef":"F1","content":"gap","focus":"snapshot"}]}]}
                """
                        .formatted(point);
        String verified =
                """
                {"effectiveRevisionId":"R2","revisions":[{"revisionId":"R2","valid":true,
                "independentPositiveEvidence":true,"resolvedBlockingFindings":[{"taskId":"11","pointKey":"%s",
                "sourceTurnId":"51","sourceRevisionId":"R1","findingRef":"F1","verificationTurnId":"52",
                "verificationRevisionId":"R2"}]}]}
                """
                        .formatted(point);
        org.mockito.Mockito.when(origin.assessment()).thenReturn(created);
        org.mockito.Mockito.when(verification.assessment()).thenReturn(verified);
        java.util.List<com.lnjecit.knowledge.assistant.training.entity.TrainingTurn> history =
                java.util.List.of(origin, verification);
        assertThat(TrainingVerificationTargets.active(history, verification, verified))
                .isEmpty();
        String revoked = verified.replace("\"valid\":true", "\"valid\":false")
                .replace("\"effectiveRevisionId\":\"R2\"", "\"effectiveRevisionId\":null");
        assertThat(TrainingVerificationTargets.active(history, verification, revoked))
                .hasSize(1);
        org.mockito.Mockito.when(origin.assessment())
                .thenReturn(created.replace("\"valid\":true", "\"valid\":false")
                        .replace("\"effectiveRevisionId\":\"R1\"", "\"effectiveRevisionId\":null"));
        assertThat(TrainingVerificationTargets.active(history, verification, revoked))
                .isEmpty();
    }

    private TrainingMastery mastery(String weaknesses) {
        return new TrainingMastery(
                1L, null, "IN_PROGRESS", "WEAK", 1L, 0L, null, null, null, null, weaknesses, null, null, null, null);
    }

    private ObjectNode revision(String turn, String ref, boolean positive) {
        ObjectNode doc = JSON.createObjectNode()
                .put("turnId", turn)
                .put("revisionId", "r" + turn)
                .put("result", positive ? "CORRECT" : "INCORRECT")
                .put("independentPositiveEvidence", positive);
        doc.putArray("weaknessSuggestions")
                .addObject()
                .put("type", "MISCONCEPTION")
                .put("description", "快照时点")
                .put("existingWeaknessKey", ref)
                .put("action", positive ? "RESOLVE" : "OPEN");
        return doc;
    }

    @Test
    void replayResolvesOnlyAnObservedIdentityAfterExactDuplicateExposure() {
        ObjectNode first = revision("1", null, false);
        ObjectNode later = revision("2", null, false);
        ((ObjectNode) later.path("weaknessSuggestions").get(0)).put("description", "  快照时点  ");
        TrainingWeakness.apply(null, first);
        TrainingMastery opened = mastery(TrainingWeakness.apply(null, later));
        String key = first.path("weaknessChanges").get(0).path("weaknessKey").asText();
        String laterKey =
                later.path("weaknessChanges").get(0).path("weaknessKey").asText();
        assertThat(laterKey).isNotEqualTo(key);
        ObjectNode resolved = revision("3", laterKey, true);
        TrainingWeakness.apply(opened, resolved);

        ArrayNode items = JSON.createArrayNode();
        Map<String, String> replayKeys = new HashMap<>();
        TrainingWeakness.replayChanges(items, replayKeys, first, false);
        TrainingWeakness.replayChanges(items, replayKeys, resolved, true);
        assertThat(items.get(0).path("status").asText()).isEqualTo("OPEN");
        TrainingWeakness.replayChanges(items, replayKeys, later, false);
        TrainingWeakness.replayChanges(items, replayKeys, resolved, false);
        assertThat(items.get(0).path("status").asText()).isEqualTo("OPEN");
        TrainingWeakness.replayChanges(items, replayKeys, resolved, true);
        assertThat(items.size()).isOne();
        assertThat(items.get(0).path("weaknessKey").asText()).isEqualTo(key);
        assertThat(items.get(0).path("firstRevisionId").asText()).isEqualTo("r1");
        assertThat(items.get(0).path("status").asText()).isEqualTo("RESOLVED");
        assertThat(items.get(0).path("resolvedTurnId").asText()).isEqualTo("3");
        assertThat(later.path("weaknessChanges").get(0).path("weaknessKey").asText())
                .isEqualTo(laterKey);
    }

    @Test
    void retainsFirstIdentityAcrossExplanationResolutionAndReopening() {
        ObjectNode first = revision("1", null, false);
        TrainingMastery opened = mastery(TrainingWeakness.apply(null, first));
        String key = first.path("weaknessChanges").get(0).path("weaknessKey").asText();
        TrainingMastery explained = mastery(
                TrainingWeakness.explained(opened, JSON.createArrayNode().add(key)));
        assertThat(TrainingWeakness.candidates(explained).get(0).path("status").asText())
                .isEqualTo("UNVERIFIED");
        TrainingMastery resolved = mastery(TrainingWeakness.apply(explained, revision("2", key, true)));
        assertThat(TrainingWeakness.candidates(resolved).get(0).path("status").asText())
                .isEqualTo("RESOLVED");
        TrainingMastery reopened = mastery(TrainingWeakness.apply(resolved, revision("3", null, false)));
        assertThat(TrainingWeakness.candidates(reopened).size()).isOne();
        assertThat(TrainingWeakness.candidates(reopened).get(0).path("ref").asText())
                .isEqualTo(key);
        assertThat(TrainingWeakness.candidates(reopened).get(0).path("status").asText())
                .isEqualTo("OPEN");
        assertThat(TrainingWeakness.projection(reopened)
                        .path("weaknesses")
                        .get(0)
                        .path("firstDetectedTurnId")
                        .asText())
                .isEqualTo("1");
        assertThatThrownBy(() -> TrainingWeakness.apply(opened, revision("4", "foreign", true)))
                .isInstanceOf(IllegalArgumentException.class);
        ObjectNode assisted = revision("5", key, true).put("independentPositiveEvidence", false);
        assertThatThrownBy(() -> TrainingWeakness.apply(opened, assisted)).isInstanceOf(IllegalArgumentException.class);
    }
}
