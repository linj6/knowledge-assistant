package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class TrainingReportCandidateTests {
    private static final JsonNode INPUT = JsonMapper.builder()
            .build()
            .readTree(
                    """
            {"points":[{"pointKey":"P1"},{"pointKey":"P2"}],"evaluations":[{"pointKey":"P1","revisionId":"R1"}]}
            """);
    private static final String VALID =
            """
            {"schemaVersion":1,"summary":"仍需练习","strengths":[{"pointKey":"P1","revisionId":"R1","text":"能解释流程"}],
             "weaknesses":[],"suggestions":[{"pointKey":"P2","revisionId":null,"text":"尝试新题"}]}
            """;

    @Test
    void acceptsOnlyInjectedReferencesAndQualitativeFields() {
        assertThat(TrainingReportCandidate.parse(VALID, INPUT).path("summary").asText())
                .isEqualTo("仍需练习");
        for (String invalid : List.of(
                VALID + "{}",
                VALID.replace("R1", "R2"),
                VALID.replace("R1", " R1"),
                VALID.replace("R1", "R1 "),
                VALID.replace("P1", " P1"),
                VALID.replace("P1", "P1 "),
                VALID.replace("P2", "P2 "),
                VALID.replace("P1", "P2"),
                VALID.replace("P2", "P3"),
                VALID.replace("\"R1\"", "null"),
                VALID.replace("\"summary\"", "\"statistics\":{},\"summary\""),
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":1.5"),
                VALID.replace("仍需练习", " "))) {
            assertThatThrownBy(() -> TrainingReportCandidate.parse(invalid, INPUT))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
