package com.lnjecit.knowledge.assistant.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.model.RagError;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace.Phase;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace.State;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class RagTraceTests {
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final ChatModel model = mock(ChatModel.class);
    private final RetrievalResult result = new CitationValidationTests().result();
    private final RagService service;

    RagTraceTests() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("chat", model);
        service = new RagService(
                retrieval,
                new ContextBuilder(new ContextProperties()),
                new AnswerGenerator(beans.getBeanProvider(ChatModel.class)),
                new QueryRewriter(beans.getBeanProvider(ChatModel.class)),
                true);
        when(retrieval.search(
                        eq(1L), any(), eq(List.of(RetrievalStrategy.HYBRID_RRF)), eq(RetrievalParameters.defaults())))
                .thenReturn(List.of(result));
        when(retrieval.search(
                        eq(1L),
                        any(),
                        eq(List.of(RetrievalStrategy.HYBRID_RRF)),
                        eq(RetrievalParameters.defaults()),
                        any()))
                .thenAnswer(invocation -> {
                    BiConsumer<RetrievalDiagnostics.Phase, List<RankedChunk>> observer = invocation.getArgument(4);
                    observer.accept(RetrievalDiagnostics.Phase.FUSION, result.chunks());
                    return List.of(result);
                });
    }

    @Test
    void basicEvaluationCapturesAllStagesWithoutDetailedPayload() {
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(true, "[\"E1\"]")));
        RagService.RagExecutionResult execution = service.executeWithTrace(1L, "question", null, null);
        RagTrace trace = execution.trace();
        assertThat(execution.answer().status()).isEqualTo(RagStatus.ANSWERED);
        assertThat(trace.mode()).isEqualTo(RagTrace.Mode.BASIC);
        assertThat(trace.stages()).hasSize(6).allSatisfy((phase, stage) -> assertThat(stage.state())
                .isEqualTo(State.COMPLETED));
        assertThat(trace.retrieval().diagnostics()).isSameAs(result.diagnostics());
        assertThat(trace.retrieval().parameters()).isEqualTo(RetrievalParameters.defaults());
        assertThat(trace.context().evidence()).isNotEmpty();
        assertThat(trace.candidateTexts()).isEmpty();
        assertThat(trace.modelCalls()).singleElement().satisfies(call -> {
            assertThat(call.messages()).isEmpty();
            assertThat(call.responses()).isEmpty();
            assertThat(call.estimatedInputTokens()).isPositive();
        });
        verify(model).call(any(Prompt.class));
    }

    @Test
    void detailedTraceContainsActualRewriteAndAnswerMessagesWithFinalContext() {
        String rewrite = "{\"standaloneQuery\":\"rewritten question\"}";
        String answer = CitationValidationTests.json(true, "[\"E1\"]");
        when(model.call(any(Prompt.class))).thenReturn(response(rewrite), response(answer));
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        service.answer(
                1L,
                "original question",
                null,
                null,
                List.of(new HistoryTurn("past", "answer")),
                List.of(new RecalledMemory(7L, MemoryType.BACKGROUND, "profile")),
                RagTrace.Mode.DETAILED,
                captured::set);

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        RagTrace trace = captured.get();
        assertThat(trace.captureFailures()).isEmpty();
        assertThat(trace.query().effective()).isEqualTo("rewritten question");
        assertThat(trace.candidateTexts().get(RetrievalDiagnostics.Phase.FUSION))
                .isNotEmpty();
        assertThat(trace.modelCalls())
                .extracting(RagTrace.ModelCall::phase)
                .containsExactly(Phase.QUERY, Phase.GENERATION);
        for (int i = 0; i < 2; i++) {
            assertThat(trace.modelCalls().get(i).messages())
                    .extracting(message -> message.content().value())
                    .containsExactlyElementsOf(prompts.getAllValues().get(i).getInstructions().stream()
                            .map(message -> message.getText())
                            .toList());
        }
        assertThat(trace.modelCalls().getFirst().responses()).containsExactly(new RagTrace.Text(rewrite, false));
        RagTrace.ModelCall generated = trace.modelCalls().getLast();
        assertThat(generated.responses()).containsExactly(new RagTrace.Text(answer, false));
        assertThat(generated.injectedHistory()).isEqualTo(1);
        assertThat(generated.injectedMemoryIds()).containsExactly("7");
    }

    @Test
    void refusalAndValidationFailureKeepTheActualResponse() {
        when(model.call(any(Prompt.class)))
                .thenReturn(response(CitationValidationTests.json(false, "[]")), response("invalid output"));
        RagTrace refusal = service.executeWithTrace(1L, "q", null, null).trace();
        RagTrace failed = service.executeWithTrace(1L, "q", null, null, ignored -> {}, RagTrace.Mode.DETAILED)
                .trace();
        assertThat(refusal.overall().status()).isEqualTo(RagStatus.INSUFFICIENT_EVIDENCE);
        assertThat(failed.overall().error()).isEqualTo(RagError.OUTPUT_INVALID);
        assertThat(failed.stages().get(Phase.VALIDATION).state()).isEqualTo(State.FAILED);
        assertThat(failed.modelCalls().getFirst().responses())
                .containsExactly(new RagTrace.Text("invalid output", false));
    }

    @Test
    void cancellationPreservesCompletedStagesAndDoesNotEnterValidation() {
        ModelCallCancellation cancellation = new ModelCallCancellation();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            cancellation.cancel();
            throw new IllegalStateException("connection interrupted");
        });
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        assertThatThrownBy(() -> cancellation.run(() -> service.answer(
                        1L, "q", null, null, List.of(), List.of(), RagTrace.Mode.DETAILED, captured::set)))
                .isInstanceOf(CancellationException.class);
        RagTrace trace = captured.get();
        assertThat(trace.stages().get(Phase.RETRIEVAL).state()).isEqualTo(State.COMPLETED);
        assertThat(trace.stages().get(Phase.GENERATION).state()).isEqualTo(State.CANCELLED);
        assertThat(trace.stages().get(Phase.VALIDATION).state()).isEqualTo(State.NOT_EXECUTED);
        assertThat(trace.stages().get(Phase.OVERALL).state()).isEqualTo(State.CANCELLED);
        assertThat(trace.modelCalls().getFirst().messages()).hasSize(2);
        assertThat(trace.modelCalls().getFirst().responses()).isEmpty();
    }

    @Test
    void collectionAndConsumerFailuresDoNotBecomeBusinessFailures() {
        RagTraceCapture capture = new RagTraceCapture(RagTrace.Mode.BASIC);
        capture.record(Phase.CONTEXT, () -> {
            throw new IllegalStateException("private detail");
        });
        assertThat(capture.snapshot(null, null, System.nanoTime()).captureFailures())
                .containsExactly(Phase.CONTEXT);
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(true, "[\"E1\"]")));
        assertThat(service.answer(1L, "q", null, null, List.of(), List.of(), RagTrace.Mode.BASIC, ignored -> {
                            throw new IllegalStateException("unavailable consumer");
                        })
                        .status())
                .isEqualTo(RagStatus.ANSWERED);
    }

    @Test
    void detailedPayloadIsRedactedAndBounded() {
        when(model.call(any(Prompt.class))).thenReturn(response("api-key=placeholder-secret " + "x".repeat(300_000)));
        RagTrace trace = service.executeWithTrace(1L, "q", null, null, ignored -> {}, RagTrace.Mode.DETAILED)
                .trace();
        RagTrace.Text output = trace.modelCalls().getFirst().responses().getFirst();
        assertThat(output.value()).startsWith("api-key=[REDACTED]").doesNotContain("placeholder-secret");
        assertThat(output.value().length()).isLessThan(300_000);
        assertThat(output.truncated()).isTrue();
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
