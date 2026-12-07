package com.lnjecit.knowledge.assistant.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.dto.TurnResponse;
import com.lnjecit.knowledge.assistant.conversation.entity.Message;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageStatus;
import com.lnjecit.knowledge.assistant.conversation.repository.ConversationRepository;
import com.lnjecit.knowledge.assistant.conversation.service.TurnExecutor;
import com.lnjecit.knowledge.assistant.conversation.service.TurnHistoryService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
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
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RagTraceTests {
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final ChatModel model = mock(ChatModel.class);
    private final RetrievalResult result = new CitationValidationTests().result();
    private final RagService service;

    RagTraceTests() {
        service = service(true);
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

    private RagService service(boolean rewriteEnabled) {
        return service(rewriteEnabled, false, new ContextProperties());
    }

    private RagService service(boolean rewriteEnabled, boolean fallbackEnabled, ContextProperties properties) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("chat", model);
        return new RagService(
                retrieval,
                new ContextBuilder(properties),
                new AnswerGenerator(beans.getBeanProvider(ChatModel.class)),
                new QueryRewriter(beans.getBeanProvider(ChatModel.class)),
                rewriteEnabled,
                RetrievalStrategy.HYBRID_RRF,
                fallbackEnabled);
    }

    private void observeFallbackCandidates(RetrievalResult returned, List<RankedChunk> vector, List<RankedChunk> bm25) {
        when(retrieval.search(eq(1L), any(), eq(List.of(RetrievalStrategy.HYBRID_RRF)), any(), any()))
                .thenAnswer(invocation -> {
                    BiConsumer<RetrievalDiagnostics.Phase, List<RankedChunk>> observer = invocation.getArgument(4);
                    observer.accept(RetrievalDiagnostics.Phase.VECTOR, vector);
                    observer.accept(RetrievalDiagnostics.Phase.BM25, bm25);
                    return List.of(returned);
                });
    }

    private List<RankedChunk> chunks(long... ids) {
        List<RankedChunk> chunks = new ArrayList<>();
        for (long id : ids) chunks.add(new CitationValidationTests().chunk(id));
        return chunks;
    }

    @Test
    void fallbackUsesRawTopFiveInOrderAndRetainsFirstRoundTrace() {
        observeFallbackCandidates(result, chunks(2, 3, 4, 5, 6, 7), chunks(3, 2, 8, 9, 10, 11));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        response("{\"standaloneQuery\":\"rewritten\"}"),
                        responseWithUsage(CitationValidationTests.json(false, "[]"), 7),
                        responseWithUsage(CitationValidationTests.json(true, "[\"E4\"]"), 13));
        ContextProperties properties = new ContextProperties();
        properties.setMaxCharacters(350);
        RagService enabled = service(true, true, properties);
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        RagAnswer answer = enabled.answerTurn(
                1L,
                "q",
                enabled.resolveTurnConfiguration(null, null),
                List.of(new HistoryTurn("past", "answer")),
                List.of(new HistoryTurn("past", "answer")),
                List.of(),
                RagTrace.Mode.BASIC,
                captured::set);
        assertThat(answer.status()).isEqualTo(RagStatus.ANSWERED);
        assertThat(answer.diagnostics().usage().inputTokens()).isEqualTo(20);
        assertThat(answer.citations()).singleElement().satisfies(citation -> {
            assertThat(citation.chunkId()).isEqualTo(8L);
            assertThat(citation.indexVersionId()).isEqualTo(chunks(8).getFirst().indexVersionId());
        });
        verify(retrieval).search(eq(1L), eq("rewritten"), eq(List.of(RetrievalStrategy.HYBRID_RRF)), any(), any());
        verifyNoMoreInteractions(retrieval);
        verify(model, times(3)).call(any(Prompt.class));
        RagTrace trace = captured.get();
        assertThat(trace.candidateTexts()).isEmpty();
        assertThat(trace.context().evidence())
                .extracting(RagTrace.Evidence::chunkId)
                .containsExactly(result.chunks().getFirst().chunkId(), 2L);
        assertThat(trace.retrieval().finalChunkIds())
                .containsExactly(result.chunks().getFirst().chunkId(), 2L);
        assertThat(trace.fallback().proposedChunkIds()).containsExactly(3L, 4L, 5L, 8L, 9L);
        assertThat(trace.fallback().context().evidence())
                .extracting(RagTrace.Evidence::chunkId)
                .containsExactly(3L, 4L, 5L, 8L);
        assertThat(trace.modelCalls().get(1).usage().inputTokens()).isEqualTo(7);
        assertThat(trace.modelCalls().get(2).usage().inputTokens()).isEqualTo(13);
        assertThat(trace.fallback().modelCallStartIndex()).isEqualTo(2);
        assertThat(trace.fallback().first().status()).isEqualTo(RagStatus.INSUFFICIENT_EVIDENCE);
        assertThat(trace.fallback().second().status()).isEqualTo(RagStatus.ANSWERED);
        assertThat(trace.fallback().deliveredRound()).isEqualTo(2);
        assertThat(trace.fallback().elapsedMillis()).isNotNegative();
        assertThat(trace.fallback().extraUsage())
                .isEqualTo(trace.modelCalls().getLast().usage());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void turnPersistsFallbackTraceWithTheWinningMessageStatus(boolean cancelled) throws InterruptedException {
        observeFallbackCandidates(result, chunks(3), List.of());
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        response(CitationValidationTests.json(false, "[]")),
                        response(CitationValidationTests.json(true, "[\"E1\"]")));
        ConversationRepository repository = mock(ConversationRepository.class);
        when(repository.turnStatus(5L)).thenReturn(MessageStatus.PROCESSING);
        MessageStatus terminal = cancelled ? MessageStatus.CANCELLED : MessageStatus.ANSWERED;
        if (cancelled) when(repository.completeCancellation(5L)).thenReturn(true);
        when(repository.completeTurn(eq(5L), any(Message.class))).thenAnswer(call -> {
            if (cancelled) when(repository.turnStatus(5L)).thenReturn(MessageStatus.CANCEL_REQUESTED);
            return !cancelled;
        });
        CountDownLatch written = new CountDownLatch(1);
        AtomicReference<String> storedTrace = new AtomicReference<>();
        doAnswer(call -> {
                    storedTrace.set(call.getArgument(2));
                    written.countDown();
                    return null;
                })
                .when(repository)
                .insertTrace(eq(5L), eq(terminal), any());
        JsonMapper json = JsonMapper.builder().build();
        TurnExecutor executor = new TurnExecutor(
                service(false, true, new ContextProperties()),
                repository,
                mock(TurnHistoryService.class),
                json,
                mock(MemoryRecallService.class));
        try {
            TurnResponse turn = new TurnResponse(
                    UUID.randomUUID(), MessageStatus.PROCESSING, "q", null, null, null, null, null, 5L, null, null);
            executor.dispatch(1L, 1L, 1L, turn);
            assertThat(written.await(10, TimeUnit.SECONDS)).isTrue();
            ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);
            verify(repository).completeTurn(eq(5L), message.capture());
            assertThat(message.getValue().getStatus()).isEqualTo(MessageStatus.ANSWERED);
            JsonNode citation = json.readTree(message.getValue().getCitations()).get(0);
            assertThat(citation.path("evidenceId").asText()).isEqualTo("E1");
            assertThat(citation.path("chunkId").asLong()).isEqualTo(3L);
            verify(model, times(2)).call(any(Prompt.class));
            JsonNode fallback = json.readTree(storedTrace.get()).path("fallback");
            assertThat(fallback.path("second").path("status").asText()).isEqualTo("ANSWERED");
            if (cancelled) {
                assertThat(fallback.path("reason").asText()).isEqualTo("CANCELLED");
                assertThat(fallback.path("deliveredRound").isNull()).isTrue();
            } else {
                assertThat(fallback.path("deliveredRound").asInt()).isEqualTo(2);
            }
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void fallbackSkipsChatWhenNewEvidenceCannotFit() {
        RankedChunk large = new RankedChunk(
                3L, 1L, 1L, 1L, "x".repeat(1000), 0, 1000, null, null, null, null, null, null, null, null);
        observeFallbackCandidates(result, List.of(large), chunks(2));
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(false, "[]")));
        ContextProperties properties = new ContextProperties();
        properties.setMaxCharacters(200);
        RagService.RagExecutionResult execution =
                service(false, true, properties).executeWithTrace(1L, "q", null, null);
        assertThat(execution.answer().status()).isEqualTo(RagStatus.INSUFFICIENT_EVIDENCE);
        assertThat(execution.trace().fallback().context().excludedByBudget()).isEqualTo(1);
        assertThat(execution.trace().fallback().second()).isNull();
        verify(model).call(any(Prompt.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"refusal", "parse", "citation", "timeout"})
    void fallbackRetainsFirstRefusalWhenSecondCannotAnswer(String scenario) {
        observeFallbackCandidates(result, chunks(3), List.of());
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        responseWithUsage("{\"answerable\":false,\"answer\":\"first refusal\",\"citations\":[]}", 7))
                .thenAnswer(call -> switch (scenario) {
                    case "refusal" -> response(CitationValidationTests.json(false, "[]"));
                    case "parse" -> response("invalid");
                    case "citation" -> response(CitationValidationTests.json(true, "[\"E99\"]"));
                    default -> throw new IllegalStateException(new SocketTimeoutException());
                });
        RagService.RagExecutionResult execution =
                service(false, true, new ContextProperties()).executeWithTrace(1L, "q", null, null);
        assertThat(execution.answer().answer()).isEqualTo("first refusal");
        assertThat(execution.context()).isEqualTo(execution.firstContext());
        assertThat(execution.retryCandidates()).isNull();
        assertThat(execution.trace().fallback().deliveredRound()).isEqualTo(1);
        assertThat(execution.trace().modelCalls().getFirst().usage().inputTokens())
                .isEqualTo(7);
        assertThat(execution.trace().fallback().extraUsage()).isNull();
        assertThat(execution.answer().diagnostics().usage()).isNull();
        assertThat(execution.trace().fallback().second().error())
                .isEqualTo(
                        switch (scenario) {
                            case "parse" -> RagError.OUTPUT_INVALID;
                            case "citation" -> RagError.CITATION_INVALID;
                            case "timeout" -> RagError.MODEL_TIMEOUT;
                            default -> null;
                        });
        assertThat(execution.trace().modelCalls()).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "answered", "parse", "citation", "vector"})
    void fallbackOnlyRunsAfterAnEnabledHybridRefusal(String scenario) {
        observeFallbackCandidates(result, chunks(3), List.of());
        when(retrieval.search(1L, "q", List.of(RetrievalStrategy.VECTOR), RetrievalParameters.defaults()))
                .thenReturn(List.of(result));
        when(model.call(any(Prompt.class)))
                .thenReturn(response(
                        switch (scenario) {
                            case "answered" -> CitationValidationTests.json(true, "[\"E1\"]");
                            case "parse" -> "invalid";
                            case "citation" -> CitationValidationTests.json(true, "[\"E99\"]");
                            default -> CitationValidationTests.json(false, "[]");
                        }));
        RagService.RagExecutionResult execution = service(false, !scenario.equals("disabled"), new ContextProperties())
                .executeWithTrace(1L, "q", scenario.equals("vector") ? RetrievalStrategy.VECTOR : null, null);
        if (scenario.equals("disabled"))
            assertThat(execution.trace().fallback()).isNull();
        else
            assertThat(execution.trace().fallback().reason())
                    .isEqualTo(scenario.equals("vector") ? "STRATEGY_INELIGIBLE" : "FIRST_ROUND_INELIGIBLE");
        verify(model).call(any(Prompt.class));
    }

    @Test
    void cancellationDuringFallbackPreservesBothModelCalls() {
        observeFallbackCandidates(result, chunks(3), List.of());
        ModelCallCancellation cancellation = new ModelCallCancellation();
        when(model.call(any(Prompt.class)))
                .thenReturn(response(CitationValidationTests.json(false, "[]")))
                .thenAnswer(call -> {
                    cancellation.cancel();
                    return response(CitationValidationTests.json(false, "[]"));
                });
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        RagService enabled = service(false, true, new ContextProperties());
        assertThatThrownBy(() -> cancellation.run(() ->
                        enabled.answer(1L, "q", null, null, List.of(), List.of(), RagTrace.Mode.BASIC, captured::set)))
                .isInstanceOf(CancellationException.class);
        assertThat(captured.get().stages().get(Phase.OVERALL).state()).isEqualTo(State.CANCELLED);
        assertThat(captured.get().modelCalls()).hasSize(2);
        assertThat(captured.get().fallback().reason()).isEqualTo("CANCELLED");
        assertThat(captured.get().fallback().deliveredRound()).isNull();
    }

    @ParameterizedTest
    @EnumSource(RetrievalStrategy.class)
    void explicitTurnStrategyAndFalseRewriteOverrideDefaults(RetrievalStrategy strategy) {
        RagTrace.Configuration resolved = service.resolveTurnConfiguration(strategy, false);
        when(retrieval.search(1L, "q", List.of(strategy), RetrievalParameters.defaults()))
                .thenReturn(List.of(result));
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(true, "[\"E1\"]")));
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        service.answerTurn(
                1L,
                "q",
                resolved,
                List.of(new HistoryTurn("past", "answer")),
                List.of(),
                List.of(),
                RagTrace.Mode.BASIC,
                captured::set);
        verify(retrieval).search(1L, "q", List.of(strategy), RetrievalParameters.defaults());
        verify(model).call(any(Prompt.class));
        RagTrace trace = captured.get();
        assertThat(trace.query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.DISABLED);
        assertThat(trace.configuration())
                .isEqualTo(new RagTrace.Configuration(
                        strategy,
                        RagTrace.ConfigurationSource.USER_OVERRIDE,
                        false,
                        RagTrace.ConfigurationSource.USER_OVERRIDE));
        JsonMapper json = new JsonMapper();
        assertThat(json.readValue(json.writeValueAsString(trace), RagTrace.class)
                        .configuration())
                .isEqualTo(resolved);
        assertThat(json.readValue("{\"schemaVersion\":1,\"mode\":\"BASIC\"}", RagTrace.class)
                        .configuration())
                .isNull();
    }

    @Test
    void omittedTurnOptionsUseConfiguredDefaults() {
        assertThat(service(false).resolveTurnConfiguration(null, null))
                .isEqualTo(new RagTrace.Configuration(
                        RetrievalStrategy.HYBRID_RRF,
                        RagTrace.ConfigurationSource.SYSTEM_DEFAULT,
                        false,
                        RagTrace.ConfigurationSource.SYSTEM_DEFAULT));
        assertThat(service.resolveTurnConfiguration(null, null).queryRewriteEnabled())
                .isTrue();
    }

    @Test
    void basicEvaluationCapturesAllStagesWithoutDetailedPayload() {
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(true, "[\"E1\"]")));
        RagService.RagExecutionResult execution = service.executeWithTrace(1L, "question", null, null);
        RagTrace trace = execution.trace();
        assertThat(execution.answer().status()).isEqualTo(RagStatus.ANSWERED);
        assertThat(trace.mode()).isEqualTo(RagTrace.Mode.BASIC);
        assertThat(trace.query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.EMPTY_HISTORY);
        verify(retrieval).search(1L, "question", List.of(RetrievalStrategy.HYBRID_RRF), RetrievalParameters.defaults());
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
        RagService disabledByDefault = service(false);
        disabledByDefault.answerTurn(
                1L,
                "original question",
                disabledByDefault.resolveTurnConfiguration(null, true),
                List.of(new HistoryTurn("past", "answer")),
                List.of(new HistoryTurn("past", "answer")),
                List.of(new RecalledMemory(7L, MemoryType.BACKGROUND, "profile")),
                RagTrace.Mode.DETAILED,
                captured::set);

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        RagTrace trace = captured.get();
        assertThat(trace.captureFailures()).isEmpty();
        assertThat(trace.query().effective()).isEqualTo("rewritten question");
        assertThat(trace.configuration())
                .isEqualTo(new RagTrace.Configuration(
                        RetrievalStrategy.HYBRID_RRF,
                        RagTrace.ConfigurationSource.SYSTEM_DEFAULT,
                        true,
                        RagTrace.ConfigurationSource.USER_OVERRIDE));
        verifyDetailedSearch("rewritten question");
        JsonMapper json = new JsonMapper();
        JsonNode rewritten =
                json.readTree(prompts.getAllValues().getFirst().getUserMessage().getText());
        JsonNode generatedPayload =
                json.readTree(prompts.getValue().getUserMessage().getText());
        assertThat(rewritten.get("history").get(0).get("answer").asString()).isEqualTo("answer");
        assertThat(generatedPayload.get("history")).isEqualTo(rewritten.get("history"));
        assertThat(generatedPayload.get("question").asString()).isEqualTo("original question");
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
    void ragQ04UsesRefusedQuestionsOnlyForRewriteAndSendsOriginalToGeneration() {
        String original = "那它的实现原理是什么？";
        String rewritten = "MySQL 事务的实现原理是什么？";
        HistoryTurn refused = new HistoryTurn("MySQL 事务", "");
        List<RecalledMemory> memory = List.of(new RecalledMemory(7L, MemoryType.BACKGROUND, "profile"));
        ChatResponse answer = response(CitationValidationTests.json(true, "[\"E1\"]"));
        when(model.call(any(Prompt.class)))
                .thenReturn(answer, response("{\"standaloneQuery\":\"" + rewritten + "\"}"), answer);
        AtomicReference<RagTrace> captured = new AtomicReference<>();

        service.answer(1L, original, null, null, List.of(), List.of(), memory, RagTrace.Mode.DETAILED, captured::set);
        assertThat(captured.get().query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.EMPTY_HISTORY);
        verifyDetailedSearch(original);

        service.answer(
                1L,
                original,
                null,
                null,
                List.of(refused, refused),
                List.of(),
                memory,
                RagTrace.Mode.DETAILED,
                captured::set);
        verifyDetailedSearch(rewritten);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        JsonMapper json = new JsonMapper();
        String rewritePayload = prompts.getAllValues().get(1).getUserMessage().getText();
        JsonNode query = json.readTree(rewritePayload);
        assertThat(query.get("question").asString()).isEqualTo(original);
        assertThat(query.get("history")).isEqualTo(json.valueToTree(List.of(refused, refused)));
        JsonNode generated = json.readTree(prompts.getValue().getUserMessage().getText());
        assertThat(generated.get("question").asString()).isEqualTo(original);
        assertThat(generated.get("history").size()).isZero();
        assertThat(generated.get("evidence").get(0).get("evidenceId").asString())
                .isEqualTo("E1");
        assertThat(generated.get("memory").size()).isEqualTo(1);

        RagTrace trace = captured.get();
        assertThat(trace.query().rewriteStatus()).isEqualTo(QueryRewriter.Status.REWRITTEN);
        assertThat(trace.query().skipReason()).isNull();
        assertThat(trace.modelCalls())
                .extracting(RagTrace.ModelCall::phase)
                .containsExactly(Phase.QUERY, Phase.GENERATION);
        assertThat(trace.modelCalls())
                .extracting(RagTrace.ModelCall::injectedHistory)
                .containsExactly(2, 0);
        assertThat(trace.modelCalls().getFirst().messages().getLast().content().value())
                .isEqualTo(rewritePayload);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsOriginalRetrievalQueryWhenRewriteOutputIsInvalidOrTimesOut(boolean timeout) {
        ChatResponse answer = response(CitationValidationTests.json(true, "[\"E1\"]"));
        if (timeout) {
            when(model.call(any(Prompt.class)))
                    .thenThrow(new RuntimeException(new SocketTimeoutException()))
                    .thenReturn(answer);
        } else {
            when(model.call(any(Prompt.class))).thenReturn(response("invalid"), answer);
        }
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        service.answer(
                1L,
                "How does it work?",
                null,
                null,
                List.of(new HistoryTurn("MySQL transactions", "")),
                List.of(),
                List.of(),
                RagTrace.Mode.DETAILED,
                captured::set);
        verifyDetailedSearch("How does it work?");
        assertThat(captured.get().query().rewriteStatus()).isEqualTo(QueryRewriter.Status.FALLBACK);
        verify(model, times(2)).call(any(Prompt.class));
    }

    @Test
    void preservesAnExplicitTopicSwitchWithHistory() {
        String question = "How does Redis Cache-aside handle a cache miss?";
        List<HistoryTurn> history = List.of(new HistoryTurn("MySQL transactions", "ACID"));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        response("{\"standaloneQuery\":\"" + question + "\"}"),
                        response(CitationValidationTests.json(true, "[\"E1\"]")));
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        service.answer(1L, question, null, null, history, history, List.of(), RagTrace.Mode.DETAILED, captured::set);
        verifyDetailedSearch(question);
        assertThat(captured.get().query().rewriteStatus()).isEqualTo(QueryRewriter.Status.UNCHANGED);
        assertThat(captured.get().modelCalls())
                .extracting(RagTrace.ModelCall::injectedHistory)
                .containsExactly(1, 1);
    }

    @Test
    void olderQueryTraceWithoutSkipReasonCanStillBeRead() {
        RagTrace.Query query = new JsonMapper()
                .readValue(
                        """
                {"original":"q","effective":"q","rewriteStatus":"SKIPPED"}
                """,
                        RagTrace.Query.class);
        assertThat(query.rewriteStatus()).isEqualTo(QueryRewriter.Status.SKIPPED);
        assertThat(query.skipReason()).isNull();
    }

    @Test
    void disabledRewriteUsesOriginalQueryAndStillInjectsGenerationHistory() {
        List<HistoryTurn> history = List.of(new HistoryTurn("past", "answer"));
        when(model.call(any(Prompt.class))).thenReturn(response(CitationValidationTests.json(true, "[\"E1\"]")));
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        service(false)
                .answer(1L, "original", null, null, history, history, List.of(), RagTrace.Mode.DETAILED, captured::set);
        verifyDetailedSearch("original");
        assertThat(captured.get().query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.DISABLED);
        assertThat(captured.get().modelCalls()).singleElement().satisfies(call -> {
            assertThat(call.phase()).isEqualTo(Phase.GENERATION);
            assertThat(call.injectedHistory()).isEqualTo(1);
        });
        verify(model).call(any(Prompt.class));
    }

    private void verifyDetailedSearch(String query) {
        verify(retrieval)
                .search(
                        eq(1L),
                        eq(query),
                        eq(List.of(RetrievalStrategy.HYBRID_RRF)),
                        eq(RetrievalParameters.defaults()),
                        any());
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

    private static ChatResponse responseWithUsage(String text, int input) {
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(input, 3)).build());
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
