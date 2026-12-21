package com.lnjecit.knowledge.assistant.training.service;

import static com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TrainingDecisionTests {
    @ParameterizedTest
    @CsvSource({
        "2,false,false,GOOD,true",
        "3,false,false,GOOD,false",
        "2,true,false,GOOD,false",
        "2,false,true,GOOD,false"
    })
    void followUpGuard(int depth, boolean exposed, boolean pending, Level level, boolean expected) {
        TrainingDecision.Facts facts = new TrainingDecision.Facts(
                false, 2, 1, level, Level.GOOD, false, pending, true, depth, true, false, false);
        TrainingDecision.Result result = TrainingDecision.decide(
                facts, Outcome.CORRECT, !exposed, exposed, Action.FOLLOW_UP, Adjustment.KEEP, "D2");
        assertThat(result.allowedActions().contains(Action.FOLLOW_UP)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void depletedBudgetKeepsOnlySafeActions() {
        TrainingDecision.Facts facts = new TrainingDecision.Facts(
                true, 1, 0, Level.WEAK, Level.GOOD, true, false, true, 0, false, false, false, false, false);
        TrainingDecision.Result result = TrainingDecision.decide(
                facts, Outcome.UNKNOWN, true, false, Action.NEW_QUESTION, Adjustment.DECREASE, "D2");
        assertThat(result.allowedActions()).containsExactly(Action.WAIT_USER);
        assertThat(result.reason()).isEqualTo("BUDGET_GUARD");
    }

    @ParameterizedTest
    @CsvSource({
        "false,1,1,false,true",
        "true,1,1,false,false",
        "true,2,1,false,false",
        "true,2,2,false,true",
        "true,2,2,true,false"
    })
    void progressionRequiresIndependentEvidence(
            boolean key, int formal, int independent, boolean blocked, boolean allowed) {
        TrainingDecision.Facts facts = new TrainingDecision.Facts(
                key, formal, independent, Level.GOOD, Level.GOOD, blocked, false, true, 0, true, false, false);
        TrainingDecision.Result result =
                TrainingDecision.decide(facts, Outcome.CORRECT, true, false, Action.NEXT_POINT, Adjustment.KEEP, "D2");
        assertThat(result.allowedActions().contains(Action.NEXT_POINT)).isEqualTo(allowed);
        assertThat(result.appliedAction()).isEqualTo(allowed ? Action.NEXT_POINT : Action.NEW_QUESTION);
    }

    @ParameterizedTest
    @CsvSource({
        "CORRECT,true,D2,INCREASE,D3",
        "CORRECT,false,D2,INCREASE,D2",
        "CORRECT,true,D4,INCREASE,D4",
        "UNKNOWN,false,D2,DECREASE,D1",
        "UNKNOWN,false,D1,DECREASE,D1"
    })
    void boundsDifficultyAndPreventsAutomaticIncreaseWithAssistance(
            Outcome outcome, boolean independent, String difficulty, Adjustment suggestion, String expected) {
        TrainingDecision.Facts facts = new TrainingDecision.Facts(
                false, 8, 1, Level.GOOD, Level.GOOD, true, false, false, 3, true, false, false);
        TrainingDecision.Result result =
                TrainingDecision.decide(facts, outcome, independent, false, Action.FOLLOW_UP, suggestion, difficulty);
        assertThat(result.allowedActions()).doesNotContain(Action.FOLLOW_UP, Action.NEW_QUESTION, Action.NEXT_POINT);
        assertThat(result.difficulty()).isEqualTo(expected);
    }
}
