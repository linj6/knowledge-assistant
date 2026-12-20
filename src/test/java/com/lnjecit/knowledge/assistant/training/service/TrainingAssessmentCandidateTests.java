package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.training.service.TrainingAnswerQualification.Qualification;
import com.lnjecit.knowledge.assistant.training.service.TrainingAnswerQualification.Resolution;
import com.lnjecit.knowledge.assistant.training.service.TrainingAnswerQualification.Resolved;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TrainingAssessmentCandidateTests {
    private static final Resolved INDEPENDENT = new Resolved(Resolution.SNAPSHOT, Qualification.INDEPENDENT);

    @ParameterizedTest
    @EnumSource(Outcome.class)
    void validityMatrix(Outcome outcome) {
        for (Qualification qualification : Qualification.values()) {
            Resolved resolved = new Resolved(Resolution.SNAPSHOT, qualification);
            TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(json(outcome), resolved);
            assertThat(candidate.outcome()).isEqualTo(outcome);
            assertThat(TrainingAssessmentCandidate.valid(outcome, resolved))
                    .isEqualTo(outcome != Outcome.INSUFFICIENT && qualification != Qualification.ANSWER_EXPOSED);
            assertThat(candidate.independentPositive(resolved))
                    .isEqualTo(outcome == Outcome.CORRECT && qualification == Qualification.INDEPENDENT);
        }
        Resolved legacy = new Resolved(Resolution.LEGACY_UNKNOWN, null);
        TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(json(outcome), legacy);
        assertThat(TrainingAssessmentCandidate.valid(outcome, legacy)).isFalse();
        assertThat(candidate.independentPositive(legacy)).isFalse();
    }

    @Test
    void strictStructure() {
        String raw = json(Outcome.CORRECT);
        for (String invalid : new String[] {
            raw.replace("CORRECT", "NOT_ASSESSED"),
            raw.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
            raw.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
            raw.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"valid\":true"),
            raw + "{}",
            raw.replace("\"feedback\":\"feedback\"", "\"feedback\":null"),
            raw.replace("\"feedback\"", "\"unrecognized\"")
        }) {
            assertThatThrownBy(() -> TrainingAssessmentCandidate.parse(invalid, INDEPENDENT))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void effectiveNegativeRequiresBlocking() {
        String raw = json(Outcome.UNKNOWN)
                .replace("{\"findingRef\":\"f1\",\"type\":\"UNKNOWN\",\"content\":\"gap\",\"focus\":\"goal\"}", "");
        assertThatThrownBy(() -> TrainingAssessmentCandidate.parse(raw, INDEPENDENT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("qualificationCases")
    void blockingResolutionRequiresTrustedTargetAndIndependentCorrect(Resolved qualification, boolean correct) {
        TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(
                json(Outcome.CORRECT).replace("\"resolvedBlockingRefs\":[]", "\"resolvedBlockingRefs\":[\"V1\"]"),
                qualification);
        var target = new TrainingVerificationTargets.Target("V1", "point", 1, "revision", "finding", "gap", "goal");
        assertThat(TrainingVerificationTargets.resolve(java.util.List.of(target), candidate, qualification))
                .hasSize(correct && qualification.qualification() == Qualification.INDEPENDENT ? 1 : 0);
        assertThatThrownBy(() -> TrainingVerificationTargets.resolve(java.util.List.of(), candidate, qualification))
                .isInstanceOf(TrainingAdmission.Rejected.class);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> qualificationCases() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(INDEPENDENT, true),
                org.junit.jupiter.params.provider.Arguments.of(
                        new Resolved(Resolution.SNAPSHOT, Qualification.ASSISTED), false),
                org.junit.jupiter.params.provider.Arguments.of(
                        new Resolved(Resolution.SNAPSHOT, Qualification.ANSWER_EXPOSED), false),
                org.junit.jupiter.params.provider.Arguments.of(new Resolved(Resolution.LEGACY_UNKNOWN, null), false));
    }

    @Test
    void duplicateTrustedTargetIdentityIsRejectedBeforeFactCreation() {
        var first = new TrainingVerificationTargets.Target("V1", "point", 51, "r1", "F1", "gap", "goal");
        var duplicate = new TrainingVerificationTargets.Target("V2", "point", 51, "r1", "F1", "gap", "goal");
        TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(
                json(Outcome.CORRECT)
                        .replace("\"resolvedBlockingRefs\":[]", "\"resolvedBlockingRefs\":[\"V1\",\"V2\"]"),
                INDEPENDENT);
        assertThatThrownBy(() -> TrainingVerificationTargets.resolve(
                        java.util.List.of(first, duplicate), candidate, INDEPENDENT))
                .isInstanceOf(TrainingAdmission.Rejected.class);
    }

    @Test
    void distinctTrustedTargetIdentitiesRemainResolvable() {
        var first = new TrainingVerificationTargets.Target("V1", "point", 51, "r1", "F1", "gap", "goal");
        var second = new TrainingVerificationTargets.Target("V2", "point", 52, "r2", "F2", "other", "goal");
        TrainingAssessmentCandidate candidate = TrainingAssessmentCandidate.parse(
                json(Outcome.CORRECT)
                        .replace("\"resolvedBlockingRefs\":[]", "\"resolvedBlockingRefs\":[\"V1\",\"V2\"]"),
                INDEPENDENT);
        assertThat(TrainingVerificationTargets.resolve(java.util.List.of(first, second), candidate, INDEPENDENT))
                .containsExactly(first, second);
    }

    private static String json(Outcome outcome) {
        String finding =
                switch (outcome) {
                    case UNKNOWN -> "{\"findingRef\":\"f1\",\"type\":\"UNKNOWN\",\"content\":\"gap\",\"focus\":\"goal\"}";
                    case INCORRECT -> "{\"findingRef\":\"f1\",\"type\":\"MISCONCEPTION\",\"content\":\"gap\",\"focus\":\"goal\"}";
                    default -> "";
                };
        return """
                {"schemaVersion":1,
                 "assessment":{"outcome":"%s","correctPoints":[],"missingPoints":[],"incorrectPoints":[],"feedback":"feedback"},
                 "masterySuggestion":{"proposedLevel":"PARTIAL","reason":"reason"},
                 "weaknessSuggestions":[],
                 "decisionSuggestion":{"action":"WAIT_USER","focus":"goal","difficultyAdjustment":"KEEP","reason":"reason"},
                 "blockingFindings":[%s],"resolvedBlockingRefs":[],
                 "grounding":{"basis":"GENERAL","evidenceIds":[]}}
                """
                .formatted(outcome, finding);
    }
}
