package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class TrainingActionMatrixTests {
    @Test
    void onlyImplementedActionsAndStepsAreSupported() {
        assertThat(TrainingActionMatrix.dynamicCombinations()).hasSize(22);
        for (String action : Set.of("ANSWER", "FREE_TEXT", "RESUME_ASSESSMENT", "RESUME_CONTINUATION")) {
            assertThat(TrainingActionMatrix.worker(action, "GENERATING_FOLLOW_UP"))
                    .isTrue();
            assertThat(TrainingActionMatrix.worker(action, "GENERATING_QUESTION"))
                    .isTrue();
            assertThat(TrainingActionMatrix.worker(action, "EXPLAINING")).isTrue();
        }
        for (String action : Set.of("CONTINUE", "SKIP", "NAVIGATE")) {
            assertThat(TrainingActionMatrix.worker(action, "GENERATING_QUESTION"))
                    .isTrue();
            assertThat(TrainingActionMatrix.worker(action, "GENERATING_FOLLOW_UP"))
                    .isFalse();
        }
        for (String action : Set.of("HINT", "EXPLAIN", "QUESTION")) {
            assertThat(TrainingActionMatrix.worker(action, "EXPLAINING")).isTrue();
            assertThat(TrainingActionMatrix.worker(action, "ANSWER")).isFalse();
        }
        assertThat(TrainingActionMatrix.worker("RESUME_CONTINUATION", "ASSESSING_FORMAL_ANSWER"))
                .isFalse();
        assertThat(TrainingActionMatrix.worker("ANSWER", "UNIMPLEMENTED")).isFalse();
        assertThat(TrainingActionMatrix.worker("ABANDON_ASSESSMENT", "FINISHED"))
                .isFalse();
        assertThat(TrainingActionMatrix.worker("REANSWER", "GENERATING_QUESTION"))
                .isFalse();
        assertThat(TrainingActionMatrix.worker("FINISH_TRAINING", "REPORTING")).isFalse();
        assertThat(TrainingActionMatrix.business("FINISH_TRAINING", "REPORTING"))
                .isTrue();
        assertThat(TrainingActionMatrix.worker("CONFIRM_PLAN", "GENERATING_FIRST_QUESTION"))
                .isTrue();
        assertThat(TrainingActionMatrix.worker("REPLAN", "GENERATING_PLAN_CANDIDATE"))
                .isTrue();
        assertThat(TrainingActionMatrix.next("FREE_TEXT", "FREE_TEXT", "ASSESSING_FORMAL_ANSWER"))
                .isTrue();
        assertThat(TrainingActionMatrix.next("RESUME_CONTINUATION", "EXPLAINING", "ASSESSING_FORMAL_ANSWER"))
                .isFalse();
    }
}
