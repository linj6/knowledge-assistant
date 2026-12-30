package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TrainingContextTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void watermarkStopsAtMissingOrUnstableInteraction() {
        var question = new TrainingHistory.Entry(1, "QUESTION", null, 1L, "q", null, true, null);
        var lecture = new TrainingHistory.Entry(2, "EXPLANATION", null, null, "help", null, true, null);
        var pending = new TrainingHistory.Entry(3, "FREE_TEXT", null, null, "input", null, false, null);
        var later = new TrainingHistory.Entry(4, "ANSWER", null, 2L, "a", null, true, null);
        assertThat(TrainingHistory.stablePrefix(List.of(question, lecture, pending, later), 0))
                .containsExactly(question, lecture);
        assertThat(TrainingHistory.stablePrefix(List.of(question, lecture, later), 1))
                .containsExactly(lecture);
        assertThat(TrainingHistory.stablePrefix(List.of(question, lecture, pending, later), 2))
                .isEmpty();
    }

    @Test
    void modelCannotSetWatermarkOrInventPoint() {
        String valid =
                """
                {"schemaVersion":1,"summary":"prior","knowledgeObservations":[],"recentTrainingFocus":"next"}
                """;
        assertThat(TrainingContextBuilder.parseSummary(valid, List.of())
                        .path("summary")
                        .asText())
                .isEqualTo("prior");
        for (String raw : List.of(
                valid.replace("\"summary\"", "\"summaryThroughInteractionSequence\":99,\"summary\""),
                valid.replace(
                        "[]",
                        """
                        [{"pointKey":"untrusted","understood":"a","unresolved":"b"}]
                        """),
                valid + "{}")) {
            assertThatThrownBy(() -> TrainingContextBuilder.parseSummary(raw, List.of()))
                    .isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void supplementReservesSpaceForFreshEvidenceAtExactRequestLimit() {
        var model = new TrainingModelGateway(null);
        var node = TrainingBudget.Node.QUESTIONING;
        var old = new TrainingLocalContext.Evidence("E1", 1, 2, 3, 4, "old");
        var fresh = new TrainingLocalContext.Evidence("", 1, 2, 3, 5, "new");
        var payload = JSON.createObjectNode().put("core", "x".repeat(5000));
        payload.putArray("evidence").addObject().put("id", "E1").put("content", "new");
        while (model.fits(node, "", payload.toString()))
            payload.put("core", payload.path("core").asText() + "x");
        String core = payload.path("core").asText();
        payload.put("core", core.substring(1));
        assertThat(TrainingLocalContext.fitEvidence(payload, List.of(old, fresh), List.of(old), true, model, node, ""))
                .containsExactly(fresh.withId("E1"));
        assertThat(payload.path("evidence").get(0).path("content").asText()).isEqualTo("new");
        assertThat(model.fits(node, "", payload.toString())).isTrue();
        payload.put("core", core);
        assertThatThrownBy(() -> TrainingLocalContext.fitEvidence(
                        payload, List.of(old, fresh), List.of(old), true, model, node, ""))
                .hasMessage("BUDGET_EXCEEDED");
        payload.put("core", core + "x".repeat(100));
        assertThatThrownBy(() ->
                        TrainingLocalContext.fitEvidence(payload, List.of(old), List.of(), false, model, node, ""))
                .hasMessage("BUDGET_EXCEEDED");
    }

    @Test
    void supplementChecksAllDistinctCandidatesBeforeDisplacingMoreOldEvidence() {
        var model = new TrainingModelGateway(null);
        var node = TrainingBudget.Node.QUESTIONING;
        List<TrainingLocalContext.Evidence> old = java.util.stream.IntStream.rangeClosed(1, 8)
                .mapToObj(i -> new TrainingLocalContext.Evidence("E" + i, 1, 2, 3, i, "old"))
                .toList();
        var large = new TrainingLocalContext.Evidence("", 1, 2, 3, 9, "x".repeat(1200));
        var small = new TrainingLocalContext.Evidence("", 1, 2, 3, 10, "new");
        var payload = JSON.createObjectNode().put("core", "x".repeat(5000));
        for (var item : old)
            payload.withArray("evidence").addObject().put("id", item.id()).put("content", item.content());
        while (model.fits(node, "", payload.toString()))
            payload.put("core", payload.path("core").asText() + "x");
        String core = payload.path("core").asText();
        payload.put("core", core.substring(1));
        for (var candidates : List.of(List.of(large, large, small), List.of(small, large))) {
            var matched = new java.util.ArrayList<>(old);
            matched.addAll(candidates);
            var injected = TrainingLocalContext.fitEvidence(payload, matched, old, true, model, node, "");
            assertThat(injected).hasSize(8);
            assertThat(injected.subList(0, 7)).containsExactlyElementsOf(old.subList(0, 7));
            assertThat(injected.getLast()).isEqualTo(small.withId("E8"));
            assertThat(payload.path("evidence").get(7).toString()).isEqualTo("{\"id\":\"E8\",\"content\":\"new\"}");
            assertThat(model.fits(node, "", payload.toString())).isTrue();
        }
        var matched = new java.util.ArrayList<>(old);
        matched.addAll(List.of(large, small));
        payload.put("core", core + "x".repeat(300));
        assertThatThrownBy(() -> TrainingLocalContext.fitEvidence(payload, matched, old, true, model, node, ""))
                .hasMessage("BUDGET_EXCEEDED");
    }

    @Test
    void localQuestionRequiresEveryStatementAndExactUnionWhileLegacyReadsRemainValid() {
        var sources = new TrainingLocalContext.Context(
                null,
                List.of(
                        new TrainingLocalContext.Evidence("E1", 1, 2, 3, 4, "a"),
                        new TrainingLocalContext.Evidence("E2", 1, 2, 3, 5, "b")),
                "");
        String base =
                """
                {"schemaVersion":2,"question":"q","expectedKeyPoints":["A","B"],"commonMisconceptions":[],
                "referenceExplanation":"A and B","verificationTargetRefs":[],"evidenceIds":["E1","E2"]}
                """;
        String valid = base.replace(
                "]}",
                """
                ],"claims":[{"statement":"A","basis":"LOCAL_EVIDENCE","evidenceIds":["E1"]},
                {"statement":"B","basis":"LOCAL_EVIDENCE","evidenceIds":["E2"]},
                {"statement":"A and B","basis":"LOCAL_EVIDENCE","evidenceIds":["E1","E2"]}]}
                """);
        TrainingQuestionCandidate.parse(valid, 2).requireEvidence(sources);
        for (String raw : List.of(
                base,
                valid.replace("\"B\"", "\"C\"").replace("[\"A\",\"C\"]", "[\"A\",\"B\"]"),
                valid.replace("\"A and B\"", "\"C\"")
                        .replace("\"referenceExplanation\":\"C\"", "\"referenceExplanation\":\"A and B\""),
                valid.replace("[\"E2\"]", "[]"),
                valid.replace("[\"E2\"]", "[\"E3\"]"),
                valid.replace("\"evidenceIds\":[\"E1\",\"E2\"],\"claims\"", "\"evidenceIds\":[\"E1\"],\"claims\""))) {
            assertThatThrownBy(() -> TrainingQuestionCandidate.parse(raw, 2).requireEvidence(sources))
                    .isInstanceOf(TrainingAdmission.Rejected.class);
        }
        TrainingQuestionCandidate.parse(base.replace("\"schemaVersion\":2", "\"schemaVersion\":1")
                        .replace("\"verificationTargetRefs\":[],", ""))
                .requireEvidence(sources);
    }

    @Test
    void groundingChecksEveryClaimAndForbidsImplicitDowngrade() {
        var mixed = JSON.readTree(
                """
                {"basis":"LOCAL_EVIDENCE","evidenceIds":["E1"],"claims":[
                  {"statement":"fact","basis":"LOCAL_EVIDENCE","evidenceIds":["E1"]},
                  {"statement":"general","basis":"GENERAL","evidenceIds":[]}]}
                """);
        TrainingGrounding.require(mixed, List.of("E1"), true);
        assertThatThrownBy(() -> TrainingGrounding.require(mixed, List.of("E1"), false))
                .isInstanceOf(TrainingAdmission.Rejected.class);
        var missing = JSON.readTree(
                """
                {"basis":"LOCAL_EVIDENCE","evidenceIds":["E1"],"claims":[
                  {"statement":"fact","basis":"LOCAL_EVIDENCE","evidenceIds":[]}]}
                """);
        assertThatThrownBy(() -> TrainingGrounding.require(missing, List.of("E1"), false))
                .isInstanceOf(TrainingAdmission.Rejected.class);
        assertThatThrownBy(() -> TrainingGrounding.require(mixed, List.of("E2"), true))
                .isInstanceOf(TrainingAdmission.Rejected.class);
    }
}
