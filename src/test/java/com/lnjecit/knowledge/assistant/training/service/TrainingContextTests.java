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
