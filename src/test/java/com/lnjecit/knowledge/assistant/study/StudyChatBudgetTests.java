package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Charge;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Limits;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Source;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class StudyChatBudgetTests {
    @Test
    void configuresFixedAndDynamicBudgets() {
        assertLimits(new StudyChatBudget(), 56000, 0, 0, 24000, 4096, 24000, 6144);
        assertLimits(StudyChatBudget.liveExperiment(artifact -> {}), 200000, 0, 0, 80000, 8192, 100000, 12288);
        assertLimits(StudyChatBudget.dynamic(), 100000, 40000, 16000, 24000, 4096, 24000, 6144);
        assertLimits(StudyChatBudget.liveDynamic(), 300000, 100000, 32000, 80000, 8192, 100000, 12288);
        Duration timeout = Duration.ofSeconds(180);
        assertLimits(StudyChatBudget.business(false, timeout, null), 120000, 0, 0, 50000, 6144, 80000, 10240);
        assertLimits(StudyChatBudget.business(true, timeout, null), 200000, 40000, 24000, 50000, 6144, 80000, 10240);
    }

    @Test
    void limitsBusinessGeneratingRequestToSharedRemainingBudget() {
        StudyChatBudget budget = StudyChatBudget.business(false, Duration.ofSeconds(180), null);
        invoke(budget, Stage.OUTLINING, 100, () -> measured(45000));
        assertThat(budget.limit(budget.generatingLimits().requestTokens())).isEqualTo(75000);
    }

    @Test
    void settlesSequentialCallsAndPreservesUnknownReservation() {
        StudyChatBudget budget = StudyChatBudget.dynamic();
        invoke(budget, Stage.PLANNING, 100, () -> {
            assertThat(budget.remaining()).isEqualTo(97852);
            assertThat(budget.charges()).isEmpty();
            return measured(75000);
        });
        List<Charge> snapshot = budget.charges();
        assertThat(budget.remaining()).isEqualTo(25000);
        assertThat(budget.exploringAvailable()).isEqualTo(16000);

        invoke(budget, Stage.EXPLORING, 100, () -> measured(14000));
        assertThat(budget.exploringAvailable()).isEqualTo(11000);
        assertThatThrownBy(() -> invoke(budget, Stage.EXPLORING, 3000, () -> {
                    throw new IllegalStateException("offline failure");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(budget.exploringAvailable()).isEqualTo(5952);
        assertThat(budget.charges())
                .extracting(Charge::source)
                .containsExactly(Source.ACTUAL, Source.ACTUAL, Source.UNKNOWN);
        assertThat(budget.charges()).extracting(Charge::sequence).containsExactly(1, 1, 2);
        assertThat(budget.charges()).extracting(Charge::tokens).containsExactly(75000L, 14000L, 5048L);
        assertThat(snapshot).hasSize(1);
        assertThatThrownBy(snapshot::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void capsExploringByCumulativeChargesAndRejectsWithoutCalling() {
        StudyChatBudget budget = StudyChatBudget.dynamic();
        invoke(budget, Stage.EXPLORING, 100, () -> measured(39000));
        assertThat(budget.exploringAvailable()).isEqualTo(1000);
        assertThatThrownBy(() -> invoke(budget, Stage.EXPLORING, 100, () -> fail("request must not start")))
                .hasMessage("REQUEST_BUDGET_EXCEEDED");
        assertThat(budget.charges()).hasSize(1);
        assertThat(budget.remaining()).isEqualTo(61000);

        StudyChatBudget exhausted = new StudyChatBudget();
        invoke(exhausted, Stage.PLANNING, 100, () -> measured(57000));
        assertThat(exhausted.remaining()).isZero();
        assertThatThrownBy(() -> invoke(exhausted, Stage.OUTLINING, 100, () -> fail("request must not start")))
                .hasMessage("REQUEST_BUDGET_EXCEEDED");
        assertThat(exhausted.charges()).extracting(Charge::tokens).containsExactly(57000L);
    }

    @Test
    void estimatesTextAndToolCallsWhenUsageIsMissing() {
        StudyChatBudget budget = StudyChatBudget.dynamic();
        invoke(budget, Stage.EXPLORING, 100, () -> response(new AssistantMessage("hello")));
        AssistantMessage toolOnly = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("id1", "function", "search", "{}")))
                .build();
        invoke(budget, Stage.EXPLORING, 100, () -> response(toolOnly));
        invoke(
                budget,
                Stage.EXPLORING,
                100,
                () -> new ChatResponse(
                        response(toolOnly).getResults(),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(8, 2))
                                .build()));

        assertThat(budget.charges())
                .extracting(Charge::source)
                .containsExactly(Source.ESTIMATED, Source.ESTIMATED, Source.ACTUAL);
        assertThat(budget.charges()).extracting(Charge::tokens).containsExactly(106L, 123L, 10L);
    }

    private static void assertLimits(
            StudyChatBudget budget,
            int total,
            int exploringTotal,
            int exploringRequest,
            int outliningRequest,
            int outliningOutput,
            int generatingRequest,
            int generatingOutput) {
        assertThat(budget.initialTokens()).isEqualTo(total);
        assertThat(budget.planningLimits()).isEqualTo(new Limits(8000, 2048));
        assertThat(budget.exploringTotalLimit()).isEqualTo(exploringTotal);
        assertThat(budget.exploringLimits()).isEqualTo(new Limits(exploringRequest, exploringTotal == 0 ? 0 : 2048));
        assertThat(budget.exploringAvailable()).isEqualTo(exploringRequest);
        assertThat(budget.outliningLimits()).isEqualTo(new Limits(outliningRequest, outliningOutput));
        assertThat(budget.generatingLimits()).isEqualTo(new Limits(generatingRequest, generatingOutput));
    }

    private static void invoke(StudyChatBudget budget, Stage stage, long input, Supplier<ChatResponse> request) {
        budget.invoke(
                stage,
                new StudyModelCall("stub", "test", null, null, 0, input, 2048),
                List.of(),
                List.of(),
                24000,
                new Prompt("test"),
                request);
    }

    private static ChatResponse measured(int tokens) {
        return new ChatResponse(
                response(new AssistantMessage("ok")).getResults(),
                ChatResponseMetadata.builder()
                        .usage(new DefaultUsage(tokens - 1, 1))
                        .build());
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }
}
