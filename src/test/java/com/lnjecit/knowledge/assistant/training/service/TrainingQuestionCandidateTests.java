package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class TrainingQuestionCandidateTests {
    private static final String VALID =
            """
            {"schemaVersion":1,"question":"  Explain?  ","expectedKeyPoints":["Key"],"commonMisconceptions":[],
             "referenceExplanation":"Reference","evidenceIds":[]}
            """;

    @Test
    void normalizesTextAndKeepsInternalReferenceAndEvidenceSeparate() {
        TrainingQuestionCandidate result = TrainingQuestionCandidate.parse(VALID);
        assertThat(result.question()).isEqualTo("Explain?");
        assertThat(result.expectedKeyPoints()).containsExactly("Key");
        assertThat(result.referenceExplanation()).isEqualTo("Reference");
        result.requireEvidence(null);
        TrainingLocalContext.Context local = new TrainingLocalContext.Context(
                null, List.of(new TrainingLocalContext.Evidence("E1", 1, 2, 3, 4, "fact")), "");
        TrainingQuestionCandidate grounded =
                TrainingQuestionCandidate.parse(VALID.replace("\"evidenceIds\":[]", "\"evidenceIds\":[\"E1\"]"));
        grounded.requireEvidence(local);
        assertThatThrownBy(() -> grounded.requireEvidence(null)).hasMessage("INVALID_QUESTION_EVIDENCE");
        assertThatThrownBy(() -> result.requireEvidence(local)).hasMessage("INVALID_QUESTION_EVIDENCE");
        assertThatThrownBy(() -> TrainingQuestionCandidate.parse(
                                VALID.replace("\"evidenceIds\":[]", "\"evidenceIds\":[\"E2\"]"))
                        .requireEvidence(local))
                .hasMessage("INVALID_QUESTION_EVIDENCE");
    }

    @ParameterizedTest
    @MethodSource("invalidCandidates")
    void rejectsInvalidStructure(String payload) {
        assertThatThrownBy(() -> TrainingQuestionCandidate.parse(payload)).hasMessage("INVALID_TRAINING_QUESTION");
    }

    static Stream<String> invalidCandidates() {
        return Stream.of(
                VALID + "{}",
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                VALID.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"difficulty\":\"D1\""),
                VALID.replace("\"question\":\"  Explain?  \"", "\"question\":null"),
                VALID.replace("\"question\":\"  Explain?  \"", "\"question\":123"),
                VALID.replace("\"question\":\"  Explain?  \"", "\"question\":\"\\u0000\""),
                VALID.replace("  Explain?  ", "😀".repeat(1201)),
                VALID.replace("[\"Key\"]", "[]"),
                VALID.replace("[\"Key\"]", "[\"Key\",\" key \"]"),
                VALID.replace("[\"Key\"]", "[null]"),
                VALID.replace("[\"Key\"]", "[123]"),
                VALID.replace("[\"Key\"]", "[\" \"]"),
                VALID.replace("\"commonMisconceptions\":[]", "\"commonMisconceptions\":[\"M\",\"m\"]"),
                VALID.replace("\"evidenceIds\":[]", "\"evidenceIds\":[\"E1\",\"E1\"]"),
                VALID.replace("\"referenceExplanation\":\"Reference\",", ""));
    }
}
