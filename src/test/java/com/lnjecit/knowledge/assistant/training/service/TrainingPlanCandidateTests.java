package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class TrainingPlanCandidateTests {
    private static final String POINT =
            """
            {"title":"Point","objective":"Understand it","recommendedDifficulty":"D1"}
            """
                    .strip();
    private static final String MODULE =
            """
            {"title":"Module","description":"Scope","priority":"HIGH","targetDepth":"CONCEPT","points":[%s]}
            """
                    .strip()
                    .formatted(POINT);
    private static final String PLAN = "{\"schemaVersion\":1,\"objective\":\"Goal\",\"modules\":[" + MODULE + "]}";

    @Test
    void validatesAndNormalizes() {
        assertThat(TrainingPlanCandidate.parse(PLAN.replace("Goal", " Goal ")).objective())
                .isEqualTo("Goal");
        assertThat(TrainingPlanCandidate.parse(
                                PLAN.replace(POINT, POINT + "," + POINT.replace("Understand it", "Apply it")))
                        .modules()
                        .getFirst()
                        .points())
                .hasSize(2);
    }

    @Test
    void distinguishesLegacyAndKeyPointProtocol() {
        assertThat(TrainingPlanCandidate.parse(PLAN)
                        .modules()
                        .getFirst()
                        .points()
                        .getFirst()
                        .isKeyPoint())
                .isFalse();
        String v2 = PLAN.replace("\"schemaVersion\":1", "\"schemaVersion\":2");
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(v2)).hasMessage("INVALID_TRAINING_PLAN");
        String keyPoint = v2.replace(POINT, POINT.replace("}", ",\"isKeyPoint\":true}"));
        assertThat(TrainingPlanCandidate.parse(keyPoint)
                        .modules()
                        .getFirst()
                        .points()
                        .getFirst()
                        .isKeyPoint())
                .isTrue();
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(keyPoint.replace("true", "\"true\"")))
                .hasMessage("INVALID_TRAINING_PLAN");
    }

    @ParameterizedTest
    @MethodSource("malformed")
    void rejectsMalformedCandidates(String raw) {
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(raw)).hasMessage("INVALID_TRAINING_PLAN");
    }

    static Stream<String> malformed() {
        return Stream.of(
                PLAN + " trailing",
                PLAN.substring(0, PLAN.length() - 1),
                PLAN.replace("\"Goal\"", "42"),
                PLAN.replace("\"Goal\"", "null"),
                PLAN.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                PLAN.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
                PLAN.replace(POINT, POINT.replace("{", "{\"pointKey\":\"illegal\",")),
                PLAN.replace("HIGH", "UNKNOWN"),
                PLAN.replace(MODULE, ""),
                PLAN.replace(POINT, ""),
                PLAN.replace(MODULE, MODULE + "," + MODULE),
                PLAN.replace(POINT, POINT + "," + POINT));
    }

    @Test
    void validatesAllThreeSizeBounds() {
        assertThat(TrainingPlanCandidate.parse(plan(8, 10)).modules()).hasSize(8);
        assertThat(TrainingPlanCandidate.parse(plan(12, 1)).modules()).hasSize(12);
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(plan(13, 1))).hasMessage("INVALID_TRAINING_PLAN");
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(plan(1, 11))).hasMessage("INVALID_TRAINING_PLAN");
        assertThatThrownBy(() -> TrainingPlanCandidate.parse(plan(9, 9))).hasMessage("INVALID_TRAINING_PLAN");
    }

    private static String plan(int modules, int points) {
        return "{\"schemaVersion\":1,\"objective\":\"Goal\",\"modules\":["
                + java.util.stream.IntStream.range(0, modules)
                        .mapToObj(module -> MODULE.replace("Module", "Module " + module)
                                .replace(
                                        POINT,
                                        java.util.stream.IntStream.range(0, points)
                                                .mapToObj(point ->
                                                        POINT.replace("Point", "Point " + module + "/" + point))
                                                .collect(java.util.stream.Collectors.joining(","))))
                        .collect(java.util.stream.Collectors.joining(","))
                + "]}";
    }

    @Test
    void normalizesCreateAndEnforcesCodePointLimitAndSource() {
        TrainingAdmission.Create normalized = TrainingInput.normalize(
                new TrainingAdmission.Create("  😀 ", " a\r\nb ", null, " ", null, "GENERAL", null, null));
        assertThat(normalized.topic()).isEqualTo("😀");
        assertThat(normalized.goal()).isEqualTo("a\nb");
        assertThat(normalized.knowledgeLevel()).isEqualTo("AUTO");
        assertThat(normalized.requirements()).isNull();
        assertThat(normalized.targetMastery()).isEqualTo("GOOD");
        assertThat(TrainingInput.text("😀".repeat(200), 200, true, true)).hasSize(400);
        assertThatThrownBy(() -> TrainingInput.text("😀".repeat(201), 200, true, true))
                .hasMessage("INVALID_TRAINING_INPUT");
        assertThatThrownBy(() -> TrainingInput.normalize(
                        new TrainingAdmission.Create("Topic", null, null, null, null, "LOCAL", null, null)))
                .hasMessage("INVALID_TRAINING_INPUT");
        assertThatThrownBy(() -> TrainingInput.normalize(
                        new TrainingAdmission.Create("Topic", null, null, null, null, "GENERAL", 1L, null)))
                .hasMessage("INVALID_TRAINING_INPUT");
    }
}
