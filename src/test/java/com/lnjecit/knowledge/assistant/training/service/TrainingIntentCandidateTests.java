package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TrainingIntentCandidateTests {
    private static final String ANSWER =
            """
            {"schemaVersion":1,"intent":"ANSWER","secondaryIntents":["QUESTION"],"reason":"real answer","clarificationQuestion":null}
            """;

    @ParameterizedTest
    @EnumSource(TrainingIntentCandidate.Intent.class)
    void parsesEveryIntent(TrainingIntentCandidate.Intent intent) {
        String candidate =
                ANSWER.replace("\"ANSWER\"", "\"" + intent.name() + "\"").replace("[\"QUESTION\"]", "[]");
        if (intent == TrainingIntentCandidate.Intent.CLARIFY) candidate = candidate.replace("null", "\"which point?\"");
        assertThat(TrainingIntentCandidate.parse(candidate).intent()).isEqualTo(intent);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"\"answer\":\"rewritten\",", "\"confidence\":0.95,", "\"schemaVersion\":1,", "\"extra\":null,"})
    void rejectsAddedFieldsOrDuplicate(String field) {
        assertThatThrownBy(() -> TrainingIntentCandidate.parse(ANSWER.replace("{", "{" + field)))
                .hasMessage("INVALID_TRAINING_INTENT");
    }

    @Test
    void rejectsInvalidTypesAndTargets() {
        for (String candidate : List.of(
                ANSWER + "{}",
                ANSWER.replace("[\"QUESTION\"]", "[\"ANSWER\"]"),
                ANSWER.replace("[\"QUESTION\"]", "[\"QUESTION\",\"QUESTION\"]"),
                ANSWER.replace("1,", "1.0,"),
                ANSWER.replace("\"ANSWER\"", "\"OTHER\""),
                ANSWER.replace("null", "42"),
                ANSWER.replace("\"reason\"", "\"target\":{\"type\":\"TURN\",\"selector\":\"CANDIDATE\"},\"reason\""))) {
            assertThatThrownBy(() -> TrainingIntentCandidate.parse(candidate)).hasMessage("INVALID_TRAINING_INTENT");
        }
    }

    @Test
    void bindsOnlySentCandidatesAndNeverUsesMentionAsIdentity() {
        TrainingIntentTargets targets = new TrainingIntentTargets(
                null,
                null,
                null,
                null,
                null,
                Optional.empty(),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager());
        TrainingIntentTargets.Entry current = new TrainingIntentTargets.Entry(
                "T1",
                TrainingIntentCandidate.TargetType.TURN,
                TrainingIntentCandidate.Selector.CURRENT,
                51,
                1,
                51L,
                null,
                "question");
        TrainingIntentTargets.Basis basis = new TrainingIntentTargets.Basis(
                1,
                11,
                1,
                0,
                21L,
                31L,
                51L,
                TrainingTurnStatus.WAITING_ANSWER,
                TrainingAnswerQualification.Impact.NONE,
                "question",
                List.of(current));
        assertThat(targets.bind(TrainingIntentCandidate.parse(ANSWER), basis, basis))
                .contains(current);
        String candidate = ANSWER.replace(
                "\"reason\"",
                "\"target\":{\"type\":\"TURN\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"T1\",\"mention\":\"999\"},\"reason\"");
        assertThat(targets.bind(TrainingIntentCandidate.parse(candidate), basis, basis))
                .contains(current);
        assertThatThrownBy(
                        () -> targets.bind(TrainingIntentCandidate.parse(candidate.replace("T1", "T99")), basis, basis))
                .hasMessage("INELIGIBLE");
        assertThat(targets.bind(
                        TrainingIntentCandidate.parse(
                                candidate.replace("\"CANDIDATE\",\"candidateRef\":\"T1\"", "\"UNRESOLVED\"")),
                        basis,
                        basis))
                .isEmpty();
    }

    @Test
    void challengeKeepsRevisionIdentityAndNeverGuessesWhenCandidatesAreTrimmed() {
        TrainingIntentTargets targets = new TrainingIntentTargets(
                null,
                null,
                null,
                null,
                null,
                Optional.empty(),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager());
        TrainingIntentTargets.Entry turn = new TrainingIntentTargets.Entry(
                "T1",
                TrainingIntentCandidate.TargetType.TURN,
                TrainingIntentCandidate.Selector.CURRENT,
                51,
                1,
                51L,
                null,
                "question");
        TrainingIntentTargets.Entry first = new TrainingIntentTargets.Entry(
                "R1",
                TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION,
                null,
                51,
                1,
                51L,
                "revision-one",
                "question");
        TrainingIntentTargets.Entry second = new TrainingIntentTargets.Entry(
                "R2",
                TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION,
                TrainingIntentCandidate.Selector.CURRENT,
                51,
                1,
                51L,
                "revision-two",
                "question");
        TrainingIntentTargets.Basis sent = new TrainingIntentTargets.Basis(
                1,
                11,
                1,
                0,
                21L,
                31L,
                51L,
                TrainingTurnStatus.ASSESSED,
                TrainingAnswerQualification.Impact.NONE,
                "question",
                List.of(turn, first));
        TrainingIntentTargets.Basis all = new TrainingIntentTargets.Basis(
                1,
                11,
                1,
                0,
                21L,
                31L,
                51L,
                TrainingTurnStatus.ASSESSED,
                TrainingAnswerQualification.Impact.NONE,
                "question",
                List.of(turn, first, second));
        String challenge =
                "{\"schemaVersion\":1,\"intent\":\"CHALLENGE\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null,\"target\":{\"type\":\"TURN\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"T1\"}}";
        assertThat(targets.bind(TrainingIntentCandidate.parse(challenge), sent, all))
                .isEmpty();
        assertThat(targets.bind(
                        TrainingIntentCandidate.parse(
                                challenge.replace("TURN", "ASSESSMENT_REVISION").replace("T1", "R1")),
                        sent,
                        all))
                .contains(first);
        assertThat(targets.bind(TrainingIntentCandidate.parse(ANSWER), all, all))
                .isEmpty();
    }

    @Test
    void completeRequestBudgetAndAssistanceMinimums() {
        assertThat(TrainingBudget.Node.INTENT_RECOGNITION.total).isEqualTo(4000);
        assertThat(TrainingBudget.Node.INTENT_RECOGNITION.output).isEqualTo(512);
        assertThat(new TrainingBudget.Call(
                        TrainingBudget.Resource.CHAT,
                        TrainingBudget.Node.INTENT_RECOGNITION,
                        TrainingBudget.Attempt.NORMAL,
                        0,
                        3488,
                        512))
                .isNotNull();
        assertThatThrownBy(() -> new TrainingBudget.Call(
                        TrainingBudget.Resource.CHAT,
                        TrainingBudget.Node.INTENT_RECOGNITION,
                        TrainingBudget.Attempt.NORMAL,
                        0,
                        3489,
                        512))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(TrainingAnswerQualification.impact(
                        TrainingAnswerQualification.DeliveredContent.HINT, TrainingAnswerQualification.Impact.NONE))
                .isEqualTo(TrainingAnswerQualification.Impact.PARTIAL);
        assertThat(TrainingAnswerQualification.impact(
                        TrainingAnswerQualification.DeliveredContent.UNCERTAIN,
                        TrainingAnswerQualification.Impact.PARTIAL))
                .isEqualTo(TrainingAnswerQualification.Impact.FULL);
    }
}
