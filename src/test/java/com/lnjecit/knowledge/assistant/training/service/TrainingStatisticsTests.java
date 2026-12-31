package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingModule;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class TrainingStatisticsTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void aggregatesCurrentWeaknessesByStablePointAndCurrentModule() {
        JsonNode input = JSON.readTree(
                """
                {"points":[{"module":2,"status":"COMPLETED","level":"GOOD","answers":["ASSISTED","INDEPENDENT"],
                    "weaknesses":[
                        {"weaknessKey":"00000000-0000-0000-0000-000000000031","status":"UNVERIFIED","description":"受限正文"},
                        {"weaknessKey":"00000000-0000-0000-0000-000000000032","status":"OPEN"},
                        {"weaknessKey":"00000000-0000-0000-0000-000000000033","status":"RESOLVED"}]}]}
                """);
        JsonNode snapshot = calculate(input);
        assertThat(TrainingStatisticsService.safe(snapshot)).isTrue();
        assertThat(snapshot.toString()).doesNotContain("受限正文", "description");
        JsonNode counts = snapshot.path("topic").path("weaknessCounts");
        for (String status : List.of("OPEN", "UNVERIFIED", "RESOLVED"))
            assertThat(counts.path(status).asInt()).isOne();
        assertThat(snapshot.path("modules").get(1).path("weaknessCounts")).isEqualTo(counts);
        assertThat(snapshot.path("modules")
                        .get(0)
                        .path("weaknessCounts")
                        .path("OPEN")
                        .asInt())
                .isZero();
        assertThat(snapshot.path("points")
                        .get(0)
                        .path("weaknesses")
                        .get(0)
                        .path("weaknessKey")
                        .asText())
                .isEqualTo("00000000-0000-0000-0000-000000000031");
        ((ObjectNode) input.path("points").get(0)).put("module", 1);
        JsonNode moved = calculate(input);
        assertThat(moved.path("modules").get(0).path("weaknessCounts")).isEqualTo(counts);
        assertThat(moved.path("points").get(0).path("weaknesses"))
                .isEqualTo(snapshot.path("points").get(0).path("weaknesses"));
        ((ObjectNode) input.path("points").get(0)).remove("weaknesses");
        JsonNode replacement = calculate(input);
        assertThat(replacement.path("topic").path("weaknessCounts").path("OPEN").asInt())
                .isZero();
        assertThat(replacement
                        .path("topic")
                        .path("weaknessCounts")
                        .path("UNVERIFIED")
                        .asInt())
                .isZero();
        assertThat(replacement
                        .path("topic")
                        .path("weaknessCounts")
                        .path("RESOLVED")
                        .asInt())
                .isZero();
        ((ObjectNode) moved.path("topic")).put("total", 99);
        assertThat(TrainingStatisticsService.safe(moved)).isFalse();
    }

    @Test
    void stableKeysGroupByCurrentModuleAndRejectDuplicateIdentity() {
        JsonNode input = JSON.readTree(
                """
                {"points":[{"module":2,"status":"COMPLETED","level":"GOOD","answers":["INDEPENDENT"]},
                           {"module":1,"status":"SKIPPED","level":"UNASSESSED","answers":[]},
                           {"module":2,"status":"NOT_STARTED","level":"UNASSESSED","answers":[]}]}
                """);
        JsonNode result = calculate(input);
        assertThat(result.path("topic").path("total").asInt()).isEqualTo(3);
        assertThat(result.path("topic").path("progress").asDouble()).isEqualTo(2.0 / 3);
        assertThat(result.path("modules").get(0).path("skipped").asInt()).isOne();
        assertThat(result.path("modules").get(1).path("coverage").asDouble()).isEqualTo(0.5);
        assertThat(result.path("topic")
                        .path("levelDistribution")
                        .path("UNASSESSED")
                        .asInt())
                .isEqualTo(2);
        assertThat(result.path("points").get(0).path("moduleKey"))
                .isEqualTo(result.path("modules").get(1).path("moduleKey"));
        assertThatThrownBy(() -> TrainingStatisticsService.calculate(
                        mock(TrainingTask.class), List.of(module(1), module(1)), Map.of()))
                .isInstanceOf(TrainingAdmission.Rejected.class);
    }

    private static TrainingModule module(int id) {
        return new TrainingModule((long) id, 1L, 2, new UUID(1, id), "受限名称", null, null, null, id);
    }

    static ObjectNode calculate(JsonNode input) {
        TrainingTask task = mock(TrainingTask.class);
        when(task.id()).thenReturn(1L);
        when(task.activePlanVersion()).thenReturn(2);
        when(task.outcomeVersion()).thenReturn(4L);
        when(task.completionReason()).thenReturn(input.path("reason").asText("EARLY_FINISH"));
        when(task.targetMasteryLevel()).thenReturn(input.path("target").asText("GOOD"));
        Map<UUID, TrainingStatisticsService.Point> points = new LinkedHashMap<>();
        long id = 0;
        for (JsonNode item : input.path("points")) {
            UUID key = new UUID(0, ++id);
            TrainingKnowledgePoint point = new TrainingKnowledgePoint(
                    id, 1L, 2, item.path("module").asLong(), key, "受限名称", "受限正文", "D2", (int) id);
            List<TrainingTurn> answers = new ArrayList<>();
            Set<Long> abandoned = new HashSet<>();
            int valid = 0;
            for (JsonNode value : item.path("answers")) {
                String kind = value.asText();
                TrainingTurn turn = mock(TrainingTurn.class);
                long turnId = id * 100 + answers.size();
                when(turn.id()).thenReturn(turnId);
                when(turn.retryOfTurnId()).thenReturn(null);
                when(turn.pointKey()).thenReturn(key);
                when(turn.answerExecutionId()).thenReturn(turnId);
                answers.add(turn);
                if ("PENDING".equals(kind) || "ABANDONED".equals(kind)) {
                    when(turn.status()).thenReturn(TrainingTurnStatus.ANSWERED);
                    if ("ABANDONED".equals(kind)) abandoned.add(turnId);
                } else {
                    when(turn.status()).thenReturn(TrainingTurnStatus.ASSESSED);
                    boolean effective =
                            Set.of("INDEPENDENT", "ASSISTED", "REPLACED").contains(kind);
                    ObjectNode doc = JSON.createObjectNode();
                    if ("REPLACED".equals(kind))
                        doc.withArray("revisions")
                                .addObject()
                                .put("revisionId", "old")
                                .put("valid", false);
                    doc.withArray("revisions")
                            .addObject()
                            .put("revisionId", "current")
                            .put("valid", effective)
                            .put("validityReason", "INVALIDATED".equals(kind) || effective ? "VALID" : kind)
                            .put("independentPositiveEvidence", "INDEPENDENT".equals(kind));
                    if (effective) {
                        valid++;
                        doc.put("effectiveRevisionId", "current");
                    }
                    when(turn.assessment()).thenReturn(doc.toString());
                }
            }
            TrainingMastery mastery = mock(TrainingMastery.class);
            when(mastery.trainingStatus()).thenReturn(item.path("status").asText());
            when(mastery.masteryLevel()).thenReturn(item.path("level").asText());
            when(mastery.assessmentCount()).thenReturn((long) valid);
            when(mastery.weaknesses())
                    .thenReturn(JSON.createObjectNode()
                            .set(
                                    "weaknesses",
                                    item.path("weaknesses").isArray()
                                            ? item.path("weaknesses")
                                            : JSON.createArrayNode())
                            .toString());
            points.put(key, new TrainingStatisticsService.Point(point, mastery, answers, abandoned));
        }
        return TrainingStatisticsService.calculate(task, List.of(module(1), module(2)), points);
    }
}
