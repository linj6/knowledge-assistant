package com.lnjecit.knowledge.assistant.study.exploring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.DocumentListResponse;
import com.lnjecit.knowledge.assistant.document.dto.DocumentSummaryResponse;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService.PublishedChunkPage;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog.TaskContext;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService.SnapshotChangedException;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Charge;
import com.lnjecit.knowledge.assistant.study.StudyExecutionObserver;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.StudyWorkflowService;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Limits;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Result;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools;
import com.lnjecit.knowledge.assistant.study.generating.StudyReportGenerator;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import com.lnjecit.knowledge.assistant.study.outlining.StudyOutliner;
import com.lnjecit.knowledge.assistant.study.planning.StudyPlanner;
import com.lnjecit.knowledge.assistant.study.validating.StudyReportValidator;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService.FetchResult;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.Candidate;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.SearchResult;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public class StudyKnowledgeToolsTests {
    private static final RetrievalStrategy STRATEGY = RetrievalStrategy.HYBRID_RRF;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();
    private final KnowledgeBaseService knowledgeBases = mock(KnowledgeBaseService.class);
    private final PublishedVersionSnapshotService snapshots = mock(PublishedVersionSnapshotService.class);
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final DocumentQueryService documents = mock(DocumentQueryService.class);
    private final PublishedVersionSnapshot snapshot =
            PublishedVersionSnapshot.of(11L, List.of(new PublishedDocument(21L, 31L)));
    private final ExplorationContext context = new ExplorationContext(7L, 11L, snapshot);
    private final ToolCallback[] callbacks =
            ToolCallbacks.from(new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY));
    private final JsonMapper json = new JsonMapper();
    private final ChatModel model = mock(ChatModel.class);
    private final StudyExplorationLoop loop = new StudyExplorationLoop(
            model, new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY));

    private static final String URL = "https://example.org/one";
    private static final String OTHER = "https://example.org/two";
    private static final String THIRD = "https://example.org/three";
    private final WebSearchService webSearch = mock(WebSearchService.class);
    private final WebFetchService webFetch = mock(WebFetchService.class);
    private final StudyWebTools webTools = new StudyWebTools(webSearch, webFetch);

    @Test
    void webEntryUsesOnlyWebToolsAndFeedsFetchedEvidenceBackToChat() {
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL));
        when(webFetch.fetch(URL)).thenReturn(page(URL, "网页正文"));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(webSearch("search"), webFetch("early", URL)),
                        answer(webFetch("fetch", URL), webFetch("cache", URL)),
                        answer());
        List<StudyChatBudget.Artifact> trace = new ArrayList<>();
        ExplorationResult result = validationExplorer(true, true)
                .exploreDynamic(
                        sourceRequest(StudySourceMode.WEB),
                        new StudyPlan("objective", List.of()),
                        StudyChatBudget.liveDynamic(trace::add));

        assertThat(result.snapshotHash()).isNull();
        assertThat(json.writeValueAsString(trace)).doesNotContain(URL, "网页正文");
        assertThat(result.evidence()).extracting(Evidence::content).containsExactly("网页正文");
        assertThat(result.dynamic().visibleIds()).containsExactly("E1");
        assertThat(result.dynamic().rounds().getFirst().tools())
                .extracting(StudyExplorationLoop.ToolExecution::status)
                .containsExactly("SUCCESS", "UNAUTHORIZED_URL");
        assertThat(result.dynamic().rounds().get(1).tools().getLast().web().cacheHit())
                .isTrue();
        assertThat(result.dynamic().rounds().get(1).web().fetchDispatches()).isEqualTo(1);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        assertThat(((OpenAiChatOptions) prompts.getValue().getOptions()).getToolCallbacks())
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactlyInAnyOrder("searchWeb", "fetchWebPage");
        assertThat(prompts.getValue().getSystemMessage().getText()).doesNotContain("searchKnowledge");
        ToolResponseMessage responses =
                (ToolResponseMessage) prompts.getValue().getInstructions().getLast();
        assertThat(responses.getResponses())
                .extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactly("fetch", "cache");
        String response = responses.getResponses().getFirst().responseData();
        assertThat(json.readTree(response).path("items").get(0).path("content").asString())
                .isEqualTo("网页正文");
        assertThat(result.dynamic().rounds().get(1).tools().getFirst().web().partialIds())
                .isEmpty();
        assertThat(result.dynamic().rounds().getLast().submittedPartialIds()).isEmpty();
        reportWebView("网页正文", response);
        verify(webFetch).fetch(URL);
        verifyNoInteractions(knowledgeBases, snapshots, documents, retrieval);
    }

    @Test
    void hybridPlansInIsolationThenDispatchesOnlyFrozenQueries() {
        when(snapshots.read(11L)).thenReturn(snapshot);
        stubSearch(11L, "LOCAL_SENTINEL_145");
        when(webSearch.search("public one", 5)).thenReturn(candidates(URL));
        when(webSearch.search("public two", 5)).thenReturn(candidates(OTHER));
        when(webFetch.fetch(URL)).thenReturn(page(URL, "web body"));
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        List<String> ids = new ArrayList<>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            return switch (calls.getAndIncrement()) {
                case 0 -> {
                    assertThat(prompt.getInstructions()).hasSize(2);
                    assertThat(prompt.getSystemMessage().getText()).contains("study-planning-hybrid-v1");
                    assertThat(prompt.getUserMessage().getText())
                            .isEqualTo("{\"topic\":\"topic\",\"learningGoal\":null}");
                    yield planningAnswer("[\"public one\",\"public two\",\"public three\"]");
                }
                case 1 -> {
                    assertThat(((OpenAiChatOptions) prompt.getOptions()).getToolCallbacks())
                            .extracting(callback -> callback.getToolDefinition().name())
                            .containsExactlyInAnyOrder(
                                    "searchAuthorizedWeb",
                                    "fetchWebPage",
                                    "readDocumentChunks",
                                    "searchKnowledge",
                                    "listDocuments");
                    assertThat(prompt.getUserMessage().getText()).contains("LOCAL_SENTINEL_145");
                    json.readTree(prompt.getUserMessage().getText())
                            .path("authorizedWebQueries")
                            .propertyNames()
                            .forEach(ids::add);
                    yield answer(
                            authorized("1", "LOCAL_SENTINEL_145"),
                            authorized("2", "rewritten LOCAL_SENTINEL_145"),
                            authorized("3", "sentinel summary"));
                }
                case 2 -> answer(
                        authorized("4", "LOCAL_SENTINEL_145 + public one"),
                        authorized("5", ids.get(0)),
                        webFetch("6", URL));
                case 3 -> answer(authorized("7", ids.get(0)), authorized("8", ids.get(1)), webFetch("9", URL));
                case 4 -> answer(authorized("10", ids.get(2)));
                default -> answer();
            };
        });
        List<StudyChatBudget.Artifact> artifacts = new ArrayList<>();
        ExplorationResult result = planAndExplore(
                validationExplorer(true, true),
                sourceRequest(StudySourceMode.HYBRID),
                planner(),
                StudyChatBudget.liveDynamic(artifacts::add));
        assertThat(result.dynamic().stop()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(result.evidence())
                .extracting(Evidence::source)
                .containsExactly(Evidence.Source.LOCAL_KNOWLEDGE, Evidence.Source.WEB);
        assertThat(result.dynamic().rounds().stream().flatMap(round -> round.tools().stream()))
                .extracting(StudyExplorationLoop.ToolExecution::status)
                .containsExactly(
                        "UNAUTHORIZED_QUERY",
                        "UNAUTHORIZED_QUERY",
                        "UNAUTHORIZED_QUERY",
                        "UNAUTHORIZED_QUERY",
                        "SUCCESS",
                        "UNAUTHORIZED_URL",
                        "DUPLICATE_CALL",
                        "SUCCESS",
                        "SUCCESS",
                        "BUDGET_EXHAUSTED");
        assertThat(json.writeValueAsString(artifacts))
                .doesNotContain("LOCAL_SENTINEL_145", "sentinel summary", "web body", "public one", URL)
                .contains(ids.get(0));
        InOrder order = inOrder(webSearch, webFetch);
        order.verify(webSearch).search("public one", 5);
        order.verify(webSearch).search("public two", 5);
        order.verify(webFetch).fetch(URL);
        verifyNoMoreInteractions(webSearch, webFetch);
    }

    @Test
    void hybridTask2131403397388341249KeepsSearchAndFetchWithinRequestBudget() {
        List<String> queries =
                List.of("public one", "public two", "public three", "public four", "public five", "public six");
        StudyWebState state = StudyWebState.forTask(StudySourceMode.HYBRID, queries);
        ExplorationContext hybrid = new ExplorationContext(7L, 11L, snapshot, state);
        String localBody = "本地队列笔记" + "文".repeat(620);
        for (int i = 0; i < 7; i++) {
            DocumentChunk item = chunk(41L + i, i);
            item.setContent(localBody + i);
            hybrid.collector().add(item);
        }
        List<QueryRetrievalResult> diagnostics = new ArrayList<>();
        var legacyRetrievals = json.createArrayNode();
        RetrievalDiagnostics diagnostic = stubSearch(11L);
        for (int i = 0; i < 18; i++) {
            String query = "查".repeat(235) + i;
            diagnostics.add(new QueryRetrievalResult(query, List.of(0), List.of(), diagnostic, 0));
            var entry = legacyRetrievals.addObject().put("query", query);
            entry.putArray("subtopicIndexes").add(0);
            entry.put("status", "SUCCESS").putArray("matchedEvidenceIds");
        }
        ExplorationResult initial = new ExplorationResult(
                hybrid.collector().evidence(),
                diagnostics,
                snapshot.snapshotHash(),
                0,
                ExplorationResult.Status.SUCCESS);
        StudyPlan plan = new StudyPlan("比较队列满处理方式", List.of(new Subtopic("阻塞队列", "说明契约", List.of("队列".repeat(460)))));
        List<String> ids = List.copyOf(state.authorizedQueries().keySet());
        for (int i = 0; i < 2; i++) {
            List<Candidate> batch = new ArrayList<>();
            for (int j = 0; j < 5; j++) {
                batch.add(new Candidate("Oracle candidate", URL + "?candidate=" + i + j, "摘".repeat(650)));
            }
            when(webSearch.search(queries.get(i), 5)).thenReturn(new SearchResult(batch, null));
        }
        String selectedUrl = URL + "?candidate=00";
        String webBody = "Oracle put、offer 和限时 offer 的抓取正文";
        when(webFetch.fetch(selectedUrl)).thenReturn(page(selectedUrl, webBody));

        var models = new StaticListableBeanFactory(Map.of("model", model)).getBeanProvider(ChatModel.class);
        var webTools = new StaticListableBeanFactory(Map.of("web", new StudyWebTools(webSearch, webFetch)))
                .getBeanProvider(StudyWebTools.class);
        StudyDynamicExploration exploration = new StudyDynamicExploration(
                models,
                new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY),
                webTools,
                true,
                Duration.ofMillis(1));
        StudyChatBudget budget = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        List<Long> before = new ArrayList<>();
        List<Long> after = new ArrayList<>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var input = (tools.jackson.databind.node.ObjectNode)
                    json.readTree(prompt.getUserMessage().getText());
            List<ToolCallback> callbacks =
                    prompt.getOptions() instanceof OpenAiChatOptions options ? options.getToolCallbacks() : List.of();
            if (callbacks.isEmpty()) {
                assertThat(input.path("evidence").toString()).contains(localBody, webBody);
                return new ChatResponse(
                        List.of(
                                new Generation(
                                        new AssistantMessage(
                                                """
                        {"overview":[],"topics":[{"subtopicIndex":0,"coverage":"COVERED",
                        "claims":[{"text":"队列满处理","evidenceIds":["E1","E8"]}]}],
                        "relationships":[],"learningOrder":[0],"gaps":[]}
                        """))));
            }
            assertThat(input.has("initialRetrievals")).isFalse();
            assertThat(input.path("evidence")).hasSize(7);
            assertThat(input.path("evidence").get(0).path("content").asString()).isEqualTo(localBody + "0");
            assertThat(input.path("providedEvidenceIds")).hasSize(7);
            assertThat(input.path("authorizedWebQueries").size()).isEqualTo(6);
            long round = prompt.getInstructions().stream()
                    .filter(ToolResponseMessage.class::isInstance)
                    .count();
            if (round < 2) {
                after.add(StudyExplorationLoop.estimate(prompt, callbacks));
                // 只还原旧请求的初始检索诊断，沿用真实工具历史和同一估算器。
                input.set("initialRetrievals", legacyRetrievals);
                var messages = new ArrayList<>(prompt.getInstructions());
                messages.set(1, new UserMessage(json.writeValueAsString(input)));
                before.add(StudyExplorationLoop.estimate(new Prompt(messages, prompt.getOptions()), callbacks));
            }
            if (round == 0) {
                AssistantMessage selection = AssistantMessage.builder()
                        .content("选择两个授权查询")
                        .properties(Map.of("reasoningContent", "推".repeat(1450)))
                        .toolCalls(List.of(authorized("call-1", ids.get(0)), authorized("call-2", ids.get(1))))
                        .build();
                return new ChatResponse(
                        List.of(new Generation(selection)),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(5079, 713))
                                .build());
            }
            if (round == 1) {
                ToolResponseMessage results =
                        (ToolResponseMessage) prompt.getInstructions().getLast();
                assertThat(results.getResponses()).hasSize(2).allSatisfy(response -> assertThat(
                                json.readTree(response.responseData()).path("items"))
                        .hasSize(2));
                assertThat(results.getResponses().getFirst().responseData()).contains(selectedUrl);
                return new ChatResponse(
                        answer(webFetch("fetch", selectedUrl)).getResults(),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(5000, 100))
                                .build());
            }
            return answer();
        });

        ExplorationResult result = exploration.run(
                sourceRequest(StudySourceMode.HYBRID), plan, initial, hybrid, budget, System.nanoTime());
        assertThat(result.dynamic().stop()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(result.queries()).containsExactlyElementsOf(diagnostics);
        assertThat(result.dynamic().initialInjectedIds()).containsExactly("E1", "E2", "E3", "E4", "E5", "E6", "E7");
        assertThat(result.dynamic().rounds().getFirst().web().newlyAuthorized()).isEqualTo(4);
        verify(webSearch).search(queries.get(0), 5);
        verify(webSearch).search(queries.get(1), 5);
        verify(webFetch).fetch(selectedUrl);
        System.out.printf("Hybrid replay input tokens before=%s after=%s%n", before, after);
        assertThat(before.getFirst() + 2048).isLessThanOrEqualTo(24000);
        assertThat(before.get(1) + 2048).isGreaterThan(24000);
        assertThat(after.get(1) + 2048).isLessThanOrEqualTo(24000);
        new StudyOutliner(new StudySynthesisModel(models)).outline(plan, result, budget, StudySourceMode.HYBRID);
    }

    @Test
    void hybridRejectsFreeSearchCrossTaskIdsAndMalformedArguments() {
        StudyWebState state = StudyWebState.forTask(StudySourceMode.HYBRID, List.of("public"));
        ExplorationContext hybrid = new ExplorationContext(7L, 11L, snapshot, state);
        ToolContext toolsContext = new ToolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, hybrid));
        String id = state.authorizedQueries().keySet().iterator().next();
        String foreign = StudyWebState.forTask(StudySourceMode.HYBRID, List.of("other"))
                .authorizedQueries()
                .keySet()
                .iterator()
                .next();
        assertThat(webTools.searchWeb("local", java.math.BigDecimal.ONE, toolsContext)
                        .status()
                        .name())
                .isEqualTo("SOURCE_MODE_MISMATCH");
        assertThat(webTools.searchAuthorizedWeb(foreign, toolsContext).status().name())
                .isEqualTo("UNAUTHORIZED_QUERY");
        assertThat(webTools.searchAuthorizedWeb(null, toolsContext).status().name())
                .isEqualTo("UNAUTHORIZED_QUERY");
        assertThatThrownBy(() -> multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                        .run(initial(), hybrid, StudyChatBudget.dynamic(), Limits.defaults(), List.of()))
                .hasMessage("EXPLORATION_SOURCE_MODE_MISMATCH");
        for (ToolCall call : List.of(
                webSearch("free"),
                tool("duplicate", "searchAuthorizedWeb", "{\"queryId\":\"" + id + "\",\"queryId\":\"secret\"}"))) {
            when(model.call(any(Prompt.class))).thenReturn(answer(call));
            assertThat(multiLoop(StudySourceMode.HYBRID, new AtomicLong(), Duration.ZERO)
                            .run(initial(), hybrid, StudyChatBudget.dynamic(), Limits.defaults(), List.of())
                            .reason())
                    .isEqualTo(Stop.INVALID_TOOL_CALL);
        }
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(
                                tool("extra", "searchAuthorizedWeb", "{\"queryId\":\"" + id + "\",\"count\":5}"),
                                tool("missing", "searchAuthorizedWeb", "{}")),
                        answer());
        Result result = multiLoop(StudySourceMode.HYBRID, new AtomicLong(), Duration.ZERO)
                .run(initial(), hybrid, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.rounds().getFirst().tools())
                .extracting(StudyExplorationLoop.ToolExecution::status)
                .containsExactly("INVALID_ARGUMENT", "INVALID_ARGUMENT");
        verifyNoInteractions(webSearch, webFetch);
    }

    @Test
    void hybridRejectsInvalidPlanningBeforeExploration() {
        for (String queries : List.of(
                "null",
                "[]",
                "[1]",
                "[\" \"]",
                "[\"x\",\" X \"]",
                "[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\"]",
                "[\"" + "a".repeat(501) + "\"]",
                "[{\"query\":\"x\",\"count\":5}]")) {
            when(model.call(any(Prompt.class))).thenReturn(planningAnswer(queries));
            assertThatThrownBy(() -> planAndExplore(
                            validationExplorer(true, true),
                            sourceRequest(StudySourceMode.HYBRID),
                            planner(),
                            StudyChatBudget.dynamic()))
                    .hasMessage("INVALID_PLAN");
        }
        verify(model, times(8)).call(any(Prompt.class));
        verifyNoInteractions(snapshots, retrieval, webSearch, webFetch);
    }

    @Test
    void hybridContinuesAfterEmptySnapshotAndOrdinaryInitialFailure() {
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            if (prompt.getSystemMessage().getText().contains("study-planning-hybrid-v1")) {
                return planningAnswer("[\"public\"]");
            }
            return answer();
        });
        StudyExplorer explorer = validationExplorer(true, true);
        when(snapshots.read(11L)).thenReturn(PublishedVersionSnapshot.of(11L, List.of()));
        assertThat(planAndExplore(explorer, sourceRequest(StudySourceMode.HYBRID), planner(), StudyChatBudget.dynamic())
                        .status())
                .isEqualTo(ExplorationResult.Status.EMPTY_RESULT);
        verifyNoInteractions(retrieval);

        when(snapshots.read(11L)).thenReturn(snapshot);
        when(retrieval.searchWithSnapshot(11L, "Topic", List.of(STRATEGY), PARAMETERS, snapshot))
                .thenThrow(new IllegalStateException("sensitive failure detail"));
        ExplorationResult failed =
                planAndExplore(explorer, sourceRequest(StudySourceMode.HYBRID), planner(), StudyChatBudget.dynamic());
        assertThat(failed.status()).isEqualTo(ExplorationResult.Status.FAILED);
        assertThat(failed.queries().getFirst().diagnostics().status()).isEqualTo(RetrievalStatus.FAILED);
        assertThat(failed.dynamic().chatCalls()).isEqualTo(1);
    }

    @Test
    void hybridTerminatesOnOwnershipOrSnapshotIntegrityFailure() {
        StudyExplorer explorer = validationExplorer(true, true);
        BusinessException denied = new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
        when(knowledgeBases.requireOwned(11L, 7L)).thenThrow(denied);
        assertThatThrownBy(() -> planAndExplore(
                        explorer, sourceRequest(StudySourceMode.HYBRID), planner(), StudyChatBudget.dynamic()))
                .isSameAs(denied);
        verifyNoInteractions(model, snapshots);
        org.mockito.Mockito.reset(knowledgeBases);
        when(snapshots.read(11L)).thenReturn(snapshot);
        when(model.call(any(Prompt.class))).thenReturn(planningAnswer("[\"public\"]"));
        when(retrieval.searchWithSnapshot(11L, "Topic", List.of(STRATEGY), PARAMETERS, snapshot))
                .thenThrow(new SnapshotChangedException());
        assertThatThrownBy(() -> planAndExplore(
                        explorer, sourceRequest(StudySourceMode.HYBRID), planner(), StudyChatBudget.dynamic()))
                .hasMessage("EXPLORATION_SNAPSHOT_MISMATCH");
        verify(model).call(any(Prompt.class));
        verifyNoInteractions(webSearch, webFetch);
    }

    @Test
    void webPlanningAndExplorationAvoidLocalDependencies() {
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        """
                        {"learningObjective":"objective","subtopics":[{"title":"title","objective":"goal","queries":["Topic"]}]}
                        """)))),
                        answer(webSearch("1")),
                        answer());
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL));
        List<StudyChatBudget.Artifact> artifacts = new ArrayList<>();
        ExplorationResult result = planAndExplore(
                validationExplorer(true, true),
                sourceRequest(StudySourceMode.WEB),
                planner(),
                StudyChatBudget.liveDynamic(artifacts::add));
        assertThat(result.status()).isEqualTo(ExplorationResult.Status.EMPTY_RESULT);
        verify(model, times(4)).call(any(Prompt.class));
        verify(webSearch).search("topic", 3);
        verifyNoInteractions(webFetch);
        verifyNoInteractions(knowledgeBases, snapshots, documents, retrieval);
        assertThat(json.writeValueAsString(artifacts)).doesNotContain(URL, "learningObjective");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"WEB", "HYBRID", "HYBRID_LOCAL", "LOCAL"})
    void runsFiveNodesWithRealExplorationAndSynthesis(String scenario) {
        boolean webOnly = "WEB".equals(scenario);
        boolean fetch = webOnly || "HYBRID".equals(scenario);
        StudySourceMode source = "LOCAL".equals(scenario)
                ? StudySourceMode.LOCAL
                : webOnly ? StudySourceMode.WEB : StudySourceMode.HYBRID;
        List<StudyChatBudget.Artifact> artifacts = new ArrayList<>();
        StudyWorkflowResult result = executionFixture(scenario, 11L)
                .execute(sourceRequest(source), StudyChatBudget.liveDynamic(artifacts::add));
        if (source == StudySourceMode.LOCAL) {
            for (String stage : List.of(StudyOutliner.PROMPT_VERSION, StudyReportGenerator.PROMPT_VERSION)) {
                assertThat(artifacts.stream().filter(item -> stage.equals(item.stage())))
                        .extracting(StudyChatBudget.Artifact::kind)
                        .contains("request", "response");
            }
            assertThat(json.writeValueAsString(artifacts)).contains("RS04_TRACE_SENTINEL");
        } else {
            assertThat(artifacts)
                    .isNotEmpty()
                    .noneMatch(item -> "request".equals(item.kind()) || "response".equals(item.kind()));
            assertThat(json.writeValueAsString(artifacts)).doesNotContain("RS04_TRACE_SENTINEL", "TAIL", URL);
        }
        assertThat(result.status())
                .as("nodes %s", result.trace().nodes())
                .isEqualTo(StudyWorkflowResult.Status.SUCCESS);
        assertThat(result.trace().nodes()).hasSize(5).noneMatch(node -> "SKIPPED".equals(node.status()));
        assertThat(result.report().sources())
                .extracting(StudyReport.Source::source)
                .containsExactlyElementsOf(
                        webOnly
                                ? List.of(Evidence.Source.WEB)
                                : fetch
                                        ? List.of(Evidence.Source.LOCAL_KNOWLEDGE, Evidence.Source.WEB)
                                        : List.of(Evidence.Source.LOCAL_KNOWLEDGE));
        List<String> expectedIds = fetch && !webOnly ? List.of("E1", "E2") : List.of("E1");
        for (int node : List.of(2, 3)) {
            var charge = result.trace().nodes().get(node).chatCalls().getFirst();
            assertThat(charge.evidenceIds()).containsExactlyElementsOf(expectedIds);
            assertThat(charge.excludedEvidenceIds()).isEmpty();
        }
        if (fetch) {
            assertThat(result.trace().exploration().dynamic().rounds().stream()
                            .flatMap(round -> round.submittedPartialIds().stream()))
                    .contains(webOnly ? "E1" : "E2");
        }
        if (fetch) {
            verify(webFetch).fetch(URL);
            verify(webSearch).search(webOnly ? "topic" : "public", webOnly ? 3 : 5);
            verifyNoMoreInteractions(webSearch, webFetch);
        } else {
            verifyNoInteractions(webSearch, webFetch);
        }
        if (webOnly) verifyNoInteractions(knowledgeBases, snapshots, documents, retrieval);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"WEB_PAGE_FAILURE", "WEB_SERVICE_FAILURE"})
    void webFetchFailureScopeControlsRecoveryAndKeepsEvidenceAvailableForCitation(String scenario) {
        boolean pageFailure = "WEB_PAGE_FAILURE".equals(scenario);
        StudyWorkflowResult result = new TaskContext("123", "fixture").run(() -> executionFixture(scenario, 11L)
                .execute(sourceRequest(StudySourceMode.WEB), StudyChatBudget.dynamic()));
        assertThat(result.trace().exploration().dynamic().stop())
                .isEqualTo(pageFailure ? Stop.MODEL_FINISHED : Stop.WEB_SERVICE_FAILURE);
        assertThat(result.trace().exploration().dynamic().rounds().stream()
                        .filter(round -> round.web() != null)
                        .map(round -> round.web().fetchDispatches()))
                .containsExactly(0, 1, 2);
        assertThat(result.trace().dynamicEvidenceFlow().outliningIds()).containsExactly("E1");
        assertThat(result.trace().dynamicEvidenceFlow().generatingIds()).containsExactly("E1");
        assertThat(result.trace().dynamicEvidenceFlow().citedIds()).containsExactly("E1");
        assertThat(result.report().sources()).hasSize(1);
        verify(webFetch).fetch(URL);
        verify(webFetch).fetch(OTHER);
        verifyNoMoreInteractions(webFetch);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"WEB_RETRY_FETCH", "WEB_RETRY_STOP", "WEB_RETRY_EMPTY"})
    void webStopOffersOneFetchOnlyRound(String scenario) {
        boolean fetchSucceeds = "WEB_RETRY_FETCH".equals(scenario);
        boolean stopsAgain = "WEB_RETRY_STOP".equals(scenario);
        StudyWorkflowResult result =
                executionFixture(scenario, 11L).execute(sourceRequest(StudySourceMode.WEB), StudyChatBudget.dynamic());
        var exploration = result.trace().exploration().dynamic();
        assertThat(exploration.chatCalls()).isEqualTo(fetchSucceeds ? 5 : 3);
        assertThat(exploration.stop()).isEqualTo(Stop.MODEL_FINISHED);
        verify(webSearch, times(fetchSucceeds ? 2 : 1)).search("topic", 3);
        if (stopsAgain) {
            verifyNoInteractions(webFetch);
        } else {
            verify(webFetch).fetch(URL);
            verifyNoMoreInteractions(webFetch);
        }
        if (fetchSucceeds) {
            assertThat(exploration.rounds().get(2).tools().getFirst().status()).isEqualTo("BUDGET_EXHAUSTED");
            assertThat(exploration.rounds().getLast().tools())
                    .extracting(StudyExplorationLoop.ToolExecution::status)
                    .containsExactly("UNAUTHORIZED_URL", "SUCCESS");
            assertThat(result.status()).isEqualTo(StudyWorkflowResult.Status.SUCCESS);
            assertThat(result.trace().dynamicEvidenceFlow().outliningIds()).containsExactly("E1");
            assertThat(result.trace().dynamicEvidenceFlow().generatingIds()).containsExactly("E1");
            assertThat(result.trace().dynamicEvidenceFlow().citedIds()).containsExactly("E1");
        } else {
            assertThat(result.status()).isEqualTo(StudyWorkflowResult.Status.INSUFFICIENT_EVIDENCE);
            assertThat(result.trace().nodes().subList(2, 5)).allMatch(node -> "SKIPPED".equals(node.status()));
        }
    }

    @Test
    void hybridRetriesAnOversizedAuthorizedSearchBatchAndOutlinesFetchedEvidence() {
        StudyWorkflowResult result = executionFixture("HYBRID_BATCH_RETRY", 11L)
                .execute(sourceRequest(StudySourceMode.HYBRID), StudyChatBudget.dynamic());
        var exploration = result.trace().exploration().dynamic();
        assertThat(exploration.rounds().getFirst().tools()).hasSize(4).allSatisfy(tool -> {
            assertThat(tool.status()).isEqualTo("NOT_EXECUTED");
            assertThat(tool.failureType()).isEqualTo("MAX_TOOL_CALLS");
            assertThat(tool.accessedService()).isFalse();
        });
        assertThat(exploration.rounds().getFirst().web().searchDispatches()).isZero();
        assertThat(exploration.toolCalls()).isEqualTo(2);
        assertThat(result.trace().dynamicEvidenceFlow().outliningIds()).containsExactly("E2");
        assertThat(result.status()).isEqualTo(StudyWorkflowResult.Status.SUCCESS);
        InOrder order = inOrder(webSearch, webFetch);
        order.verify(webSearch).search("public", 5);
        order.verify(webFetch).fetch(URL);
        verifyNoMoreInteractions(webSearch, webFetch);
    }

    public StudyWorkflowService executionFixture(String scenario, long baseId) {
        boolean pageFailure = "WEB_PAGE_FAILURE".equals(scenario);
        boolean serviceFailure = "WEB_SERVICE_FAILURE".equals(scenario);
        boolean retry = scenario.startsWith("WEB_RETRY_");
        boolean hybridBatchRetry = "HYBRID_BATCH_RETRY".equals(scenario);
        boolean webOnly = "WEB".equals(scenario) || pageFailure || serviceFailure || retry;
        boolean localOnly = "LOCAL".equals(scenario);
        boolean fetch = !localOnly && !"HYBRID_LOCAL".equals(scenario);
        if (!webOnly) {
            PublishedVersionSnapshot executionSnapshot = PublishedVersionSnapshot.of(baseId, snapshot.documents());
            when(snapshots.read(baseId)).thenReturn(executionSnapshot);
            stubSearch(baseId, baseId, executionSnapshot, "RS04_TRACE_SENTINEL");
            List<RetrievalResult> hits =
                    retrieval.searchWithSnapshot(baseId, "Topic", List.of(STRATEGY), PARAMETERS, executionSnapshot);
            when(retrieval.searchWithSnapshot(
                            baseId, "RS04_TRACE_SENTINEL", List.of(STRATEGY), PARAMETERS, executionSnapshot))
                    .thenReturn(hits);
        }
        String body = "文".repeat(2996) + "TAIL";
        if (fetch) {
            when(webSearch.search(webOnly ? "topic" : "public", webOnly ? 3 : 5))
                    .thenReturn(pageFailure || serviceFailure ? candidates(URL, OTHER, THIRD) : candidates(URL));
            String evidenceUrl = pageFailure ? OTHER : URL;
            when(webFetch.fetch(evidenceUrl))
                    .thenReturn(page(evidenceUrl, "WEB_RETRY_EMPTY".equals(scenario) ? "" : body));
            if (pageFailure) {
                when(webFetch.fetch(URL)).thenAnswer(invocation -> {
                    assertThat(org.slf4j.MDC.get("taskId")).isEqualTo("123");
                    assertThat(org.slf4j.MDC.get("toolCallId")).isEqualTo("fetch");
                    throw new WebServiceException(WebServiceException.Kind.TARGET_HTTP);
                });
            }
            if (serviceFailure) {
                when(webFetch.fetch(OTHER)).thenThrow(new WebServiceException(WebServiceException.Kind.PROVIDER_ERROR));
            }
        }
        String cited = "HYBRID".equals(scenario) || hybridBatchRetry ? "[\"E1\",\"E2\"]" : "[\"E1\"]";
        String topics =
                """
                [{"subtopicIndex":0,"coverage":"COVERED","claims":[{"text":"结论","evidenceIds":%s}]}]
                """
                        .formatted(cited);
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            String input = prompt.getUserMessages().getFirst().getText();
            var data = json.readTree(input);
            if (data.has("topic") && !data.has("plan")) {
                return (webOnly || localOnly)
                        ? new ChatResponse(
                                List.of(
                                        new Generation(
                                                new AssistantMessage(
                                                        """
                                {"learningObjective":"objective","subtopics":[{"title":"title","objective":"goal","queries":["Topic"]}]}
                                """))))
                        : planningAnswer(
                                hybridBatchRetry
                                        ? "[\"public\",\"public two\",\"public three\",\"public four\"]"
                                        : "[\"public\"]");
            }
            if (prompt.getOptions() instanceof OpenAiChatOptions options
                    && !options.getToolCallbacks().isEmpty()) {
                long responses = prompt.getInstructions().stream()
                        .filter(ToolResponseMessage.class::isInstance)
                        .count();
                if (hybridBatchRetry && responses <= 1) {
                    List<String> ids = new ArrayList<>();
                    data.path("authorizedWebQueries").propertyNames().forEach(ids::add);
                    if (responses == 0) {
                        return answer(
                                authorized("one", ids.get(0)), authorized("two", ids.get(1)),
                                authorized("three", ids.get(2)), authorized("four", ids.get(3)));
                    }
                    verifyNoInteractions(webSearch, webFetch);
                    ToolResponseMessage feedback =
                            (ToolResponseMessage) prompt.getInstructions().getLast();
                    assertThat(feedback.getResponses())
                            .extracting(ToolResponseMessage.ToolResponse::id)
                            .containsExactly("one", "two", "three", "four");
                    assertThat(feedback.getResponses()).allSatisfy(response -> assertThat(response.responseData())
                            .contains(
                                    "NOT_EXECUTED", "MAX_TOOL_CALLS", "\"maxCallsPerBatch\":3", "RETRY_SMALLER_BATCH"));
                    return answer(authorized("retry", ids.get(0)));
                }
                if (hybridBatchRetry) {
                    if (responses == 2) {
                        ToolResponseMessage searchResult =
                                (ToolResponseMessage) prompt.getInstructions().getLast();
                        assertThat(searchResult.getResponses().getFirst().responseData())
                                .contains(URL);
                        return answer(webFetch("fetch", URL));
                    }
                    return answer();
                }
                if (!webOnly && responses == 0) {
                    assertThat(input).contains("RS04_TRACE_SENTINEL");
                    ToolCall localSearch = tool("local", "searchKnowledge", "{\"query\":\"RS04_TRACE_SENTINEL\"}");
                    if (!fetch) return answer(localSearch);
                    return answer(
                            localSearch,
                            authorized(
                                    "search",
                                    data.path("authorizedWebQueries")
                                            .propertyNames()
                                            .iterator()
                                            .next()));
                }
                if (!fetch) return answer();
                if (retry) {
                    if (responses < ("WEB_RETRY_FETCH".equals(scenario) ? 3 : 1)) {
                        return answer(webSearch("search-" + responses));
                    }
                    if (options.getToolCallbacks().size() > 1) return answer();
                    assertThat(options.getToolCallbacks())
                            .extracting(callback -> callback.getToolDefinition().name())
                            .containsExactly("fetchWebPage");
                    assertThat(prompt.getInstructions().getLast().getText()).contains("先前工具结果", "原始 URL");
                    return "WEB_RETRY_FETCH".equals(scenario)
                            ? answer(webFetch("rejected", OTHER), webFetch("fetch", URL))
                            : "WEB_RETRY_EMPTY".equals(scenario) ? answer(webFetch("fetch-empty", URL)) : answer();
                }
                if (responses == 0) {
                    return answer(webSearch("search"));
                }
                if (responses == 1) return answer(webFetch("fetch", URL));
                if (responses == 2 && pageFailure) {
                    assertThat(prompt.getInstructions().toString()).contains("TARGET_HTTP");
                    return answer(webFetch("duplicate", URL), webFetch("next", OTHER));
                }
                if (responses == 2 && serviceFailure) {
                    return answer(webFetch("service-error", OTHER), webFetch("skipped", THIRD));
                }
                return answer();
            }
            if (prompt.getOptions() instanceof OpenAiChatOptions options) {
                assertThat(options.getToolCallbacks()).isEmpty();
            }
            if (fetch) {
                var item = data.path("evidence").path(webOnly ? 0 : 1);
                assertThat(item.path("content").asString()).isEqualTo(body);
                assertThat(item.path("web").path("requestedUrl").asString()).isEqualTo(pageFailure ? OTHER : URL);
            }
            String details = data.path("outline").isNull() ? "" : ",\"details\":" + topics;
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    """
                    {"overview":[],"topics":%s,"relationships":[],"learningOrder":[0],"gaps":[]%s}
                    """
                            .formatted(topics, details)))));
        });
        var synthesis = new StudySynthesisModel(
                new StaticListableBeanFactory(Map.of("model", model)).getBeanProvider(ChatModel.class));
        return new StudyWorkflowService(
                planner(),
                validationExplorer(true, true),
                new StudyOutliner(synthesis),
                new StudyReportGenerator(synthesis),
                new StudyReportValidator());
    }

    public void verifySingleExecutionFetch() {
        verify(webFetch).fetch(URL);
        org.mockito.Mockito.verifyNoMoreInteractions(webFetch);
    }

    public StudyWorkflowService unavailableFixture() {
        return new StudyWorkflowService(planner(), validationExplorer(false, true), null, null, null);
    }

    private static ToolCall authorized(String id, String queryId) {
        return tool(id, "searchAuthorizedWeb", "{\"queryId\":\"" + queryId + "\"}");
    }

    private static ChatResponse planningAnswer(String queries) {
        String text =
                """
                {"learningObjective":"objective","subtopics":[{"title":"title","objective":"goal","queries":["Topic"]}],
                "externalQueries":%s}
                """
                        .formatted(queries);
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private StudyPlanner planner() {
        return new StudyPlanner(
                knowledgeBases, new StaticListableBeanFactory(Map.of("model", model)).getBeanProvider(ChatModel.class));
    }

    @Test
    void disabledOrIncompleteMcpRejectsWebAndHybrid() {
        for (StudySourceMode source : List.of(StudySourceMode.WEB, StudySourceMode.HYBRID)) {
            for (StudyExplorer explorer : List.of(validationExplorer(false, true), validationExplorer(true, false))) {
                assertThatThrownBy(() ->
                                planAndExplore(explorer, sourceRequest(source), planner(), StudyChatBudget.dynamic()))
                        .hasMessage("STUDY_WEB_UNAVAILABLE");
            }
        }
        verifyNoInteractions(model, webSearch, webFetch, knowledgeBases, snapshots);
    }

    @Test
    void onlyBudgetReturnedCandidatesAreAuthorized() {
        when(webSearch.search("topic", 3))
                .thenReturn(new SearchResult(
                        List.of(new Candidate("title", URL, "short"), new Candidate("title", OTHER, "长".repeat(2200))),
                        null));
        when(model.call(any(Prompt.class))).thenReturn(answer(webSearch("1")), answer(webFetch("2", OTHER)), answer());
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.rounds().getFirst().tools().getFirst().web().candidatesObtained())
                .isEqualTo(2);
        assertThat(result.rounds().getFirst().tools().getFirst().web().candidatesReturned())
                .isEqualTo(1);
        assertThat(result.rounds().getFirst().web().newlyAuthorized()).isEqualTo(1);
        assertThat(web.web().authorized(URL)).isNotNull();
        assertThat(web.web().authorized(OTHER)).isNull();
        verifyNoInteractions(webFetch);
    }

    @Test
    void protocolFailureDiscardsPendingCandidatesAndStopsLaterDispatchAndChat() {
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL), candidates(OTHER));
        when(webFetch.fetch(URL)).thenReturn(page(URL, "retained"));
        when(webFetch.fetch(OTHER)).thenReturn(null);
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(webSearch("1")),
                        answer(webFetch("2", URL), webSearch("3")),
                        answer(webFetch("4", OTHER), webSearch("5")));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.WEB_SERVICE_FAILURE);
        assertThat(result.visibleIds()).containsExactly("E1");
        assertThat(result.rounds().getLast().tools().getFirst().web().failureKind())
                .isEqualTo("INVALID_RESPONSE");
        assertThat(result.rounds().getLast().tools().getLast().status()).isEqualTo("NOT_EXECUTED");
        assertThat(result.rounds().getLast().web().newlyAuthorized()).isNull();
        assertThat(web.collector().evidence()).hasSize(1);
        verify(model, times(3)).call(any(Prompt.class));
    }

    @Test
    void emptySearchAllowsAnotherAttemptButProviderTimeoutStopsTheBatch() {
        when(webSearch.search("topic", 3))
                .thenReturn(candidates())
                .thenThrow(new WebServiceException(WebServiceException.Kind.TIMEOUT));
        when(model.call(any(Prompt.class))).thenReturn(answer(webSearch("1")), answer(webSearch("2"), webSearch("3")));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.WEB_SERVICE_FAILURE);
        assertThat(result.rounds().getFirst().tools().getFirst().status()).isEqualTo("EMPTY_RESULT");
        assertThat(result.rounds().getLast().tools().getFirst().status()).isEqualTo("TIMEOUT");
        assertThat(result.rounds().getLast().tools().getLast().status()).isEqualTo("NOT_EXECUTED");
        assertThat(result.toolCallCount()).isEqualTo(2);
        verify(webSearch, times(2)).search("topic", 3);
        verify(model, times(2)).call(any(Prompt.class));
    }

    @Test
    void failedBatchDoesNotCommitEarlierSearchAndKeepsNewEvidence() {
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL, OTHER), candidates(THIRD));
        when(webFetch.fetch(URL)).thenReturn(page(URL, "kept without Chat"));
        when(webFetch.fetch(OTHER)).thenReturn(null);
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(webSearch("1")), answer(webSearch("2"), webFetch("3", URL), webFetch("4", OTHER)));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.WEB_SERVICE_FAILURE);
        assertThat(web.web().authorized(THIRD)).isNull();
        assertThat(web.web().authorizedCount()).isEqualTo(2);
        assertThat(result.visibleIds()).isEmpty();
        assertThat(web.collector().evidence()).extracting(Evidence::content).containsExactly("kept without Chat");
        assertThat(result.rounds().getLast().web().fetchDispatches()).isEqualTo(2);
    }

    @Test
    void maximumSnapshotIsPartiallySubmittedAndCachePreservesIt() {
        String sample = "中文段落 \uD83D\uDE80 English\n\n```java\nString s = \"body\";\n```\n\n";
        String longBody = ("中文正文".repeat(30) + "\n\n" + sample).repeat(30);
        String snapshot = longBody.substring(0, longBody.offsetByCodePoints(0, 3000));
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL));
        when(webFetch.fetch(URL)).thenReturn(page(URL, longBody));
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(webSearch("1")), answer(webFetch("2", URL)), answer(webFetch("3", URL)), answer());
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        Evidence saved = web.collector().evidence().getFirst();
        assertThat(saved)
                .isEqualTo(Evidence.web(
                        "E1", snapshot, URL, "title", Instant.EPOCH, saved.web().completeness()));
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(4)).call(prompts.capture());
        ToolResponseMessage batch = (ToolResponseMessage)
                prompts.getAllValues().get(2).getInstructions().getLast();
        String response = batch.getResponses().getFirst().responseData();
        JsonNode item = json.readTree(response).path("items").get(0);
        String excerpt = item.path("content").asString();
        assertThat(item.path("contentTruncated").asBoolean()).isTrue();
        assertThat(snapshot).startsWith(excerpt);
        assertThat(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(excerpt))
                .isTrue();
        assertThat(excerpt.codePoints().count()).isBetween(64L, 2999L);
        reportWebView(snapshot, response);
        assertThat(result.visibleIds()).containsExactly("E1");
        assertThat(result.rounds().get(1).tools().getFirst().web().partialIds()).containsExactly("E1");
        assertThat(result.rounds().get(1).submittedPartialIds()).isEmpty();
        assertThat(result.rounds().get(2).submittedPartialIds()).containsExactly("E1");
        assertThat(result.rounds().get(2).tools().getFirst().repeatedIds()).containsExactly("E1");
        assertThat(result.rounds().get(2).tools().getFirst().web().cacheHit()).isTrue();
        verify(webFetch).fetch(URL);
    }

    @Test
    void budgetExcludedBodyCanBePartiallyLoadedFromCacheWithoutBeingSubmitted() {
        when(webSearch.search("topic", 3))
                .thenReturn(new SearchResult(
                        List.of(
                                new Candidate("title", URL, null),
                                new Candidate("title", OTHER, null),
                                new Candidate("T".repeat(350), THIRD, null)),
                        null));
        for (String url : List.of(URL, OTHER, THIRD)) {
            when(webFetch.fetch(url)).thenReturn(page(url, "文".repeat(3000)));
        }
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(webSearch("1")),
                        answer(webFetch("2", URL), webFetch("3", OTHER), webFetch("4", THIRD)),
                        answer(webFetch("5", THIRD)));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Result result = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                .run(
                        initial(),
                        web,
                        StudyChatBudget.dynamic(),
                        new Limits(3, 3, 10, 6, 2, 4, Duration.ofSeconds(180)),
                        List.of());
        assertThat(result.reason()).isEqualTo(Stop.MAX_CHAT_CALLS);
        assertThat(result.rounds().get(1).tools().getLast().excludedIds())
                .as("round trace: %s", result.rounds())
                .containsExactly("E3");
        assertThat(result.rounds().getLast().tools().getFirst().returnedIds())
                .as("round trace: %s", result.rounds())
                .containsExactly("E3");
        assertThat(result.visibleIds()).containsExactly("E1", "E2");
        assertThat(result.rounds().getLast().submittedPartialIds()).containsExactly("E1", "E2");
        assertThat(result.rounds().getLast().tools().getFirst().web().partialIds())
                .containsExactly("E3");
        assertThat(result.rounds().getLast().tools().getFirst().web().cacheHit())
                .isTrue();
        List<ToolResponseMessage> batches = result.history().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .toList();
        long total = 0;
        for (ToolResponseMessage.ToolResponse response : batches.get(1).getResponses()) {
            total += reportWebView("文".repeat(3000), response.responseData());
        }
        assertThat(total).isLessThanOrEqualTo(4000);
        reportWebView(
                "文".repeat(3000), batches.getLast().getResponses().getFirst().responseData());
        verify(webFetch).fetch(THIRD);
    }

    @Test
    void unregisteredToolRejectsWholeBatchAndInvalidWebArgumentsAllowRecovery() {
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(webSearch("1"), tool("2", "searchKnowledge", "{\"query\":\"topic\"}")));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        StudyExplorationLoop webLoop = multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO);
        assertThat(webLoop.run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of())
                        .reason())
                .isEqualTo(Stop.INVALID_TOOL_CALL);
        verifyNoInteractions(webSearch, webFetch);
        when(webSearch.search("topic", 3)).thenReturn(candidates(URL));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(tool("bad", "searchWeb", "{\"query\":[],\"count\":3}"), webSearch("good")), answer());
        Result result = webLoop.run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.toolCallCount()).isEqualTo(2);
        assertThat(result.rounds().getFirst().tools())
                .extracting(StudyExplorationLoop.ToolExecution::status)
                .containsExactly("INVALID_ARGUMENT", "SUCCESS");
        verify(webSearch).search("topic", 3);
    }

    @Test
    void deadlineRejectsExpensiveDispatchAndLateFetchCannotWriteEvidence() {
        AtomicLong nanos = new AtomicLong();
        when(model.call(any(Prompt.class))).thenReturn(answer(webSearch("1")));
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        Limits shortLimits = new Limits(5, 3, 10, 6, 2, 4, Duration.ofSeconds(2));
        Result early = multiLoop(StudySourceMode.WEB, nanos, Duration.ofSeconds(3))
                .run(initial(), web, StudyChatBudget.dynamic(), shortLimits, List.of());
        assertThat(early.reason()).isEqualTo(Stop.TIME_LIMIT);
        verifyNoInteractions(webSearch, webFetch);

        when(webSearch.search("topic", 3)).thenReturn(candidates(URL));
        when(webFetch.fetch(URL)).thenAnswer(ignored -> {
            nanos.set(Duration.ofSeconds(2).toNanos());
            return page(URL, "late");
        });
        when(model.call(any(Prompt.class))).thenReturn(answer(webSearch("1")), answer(webFetch("2", URL)));
        Result late = multiLoop(StudySourceMode.WEB, nanos, Duration.ZERO)
                .run(initial(), web, StudyChatBudget.dynamic(), shortLimits, List.of());
        assertThat(late.reason()).isEqualTo(Stop.TIME_LIMIT);
        assertThat(late.rounds().getLast().web().fetchDispatches()).isEqualTo(1);
        assertThat(web.collector().evidence()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void webCancellationAndInterruptionPropagate(boolean interrupt) {
        when(model.call(any(Prompt.class))).thenReturn(answer(webSearch("1"), webSearch("2")));
        when(webSearch.search("topic", 3)).thenAnswer(ignored -> {
            if (interrupt) {
                Thread.currentThread().interrupt();
                return candidates(URL);
            }
            throw new CancellationException("cancel");
        });
        ExplorationContext web = ExplorationContext.webOnly(7L, new StudyWebState());
        try {
            assertThatThrownBy(() -> multiLoop(StudySourceMode.WEB, new AtomicLong(), Duration.ZERO)
                            .run(initial(), web, StudyChatBudget.dynamic(), Limits.defaults(), List.of()))
                    .isInstanceOfAny(CancellationException.class, ExplorationException.class);
            assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interrupt);
        } finally {
            Thread.interrupted();
        }
        assertThat(web.web().authorizedCount()).isZero();
        verify(webSearch).search("topic", 3);
        verify(model).call(any(Prompt.class));
    }

    private long reportWebView(String snapshot, String response) {
        com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator estimator =
                new com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator(16);
        long responseTokens =
                estimator.estimate(json.writeValueAsString(response) + ",").estimatedTokens();
        assertThat(responseTokens).isLessThanOrEqualTo(2000);
        JsonNode item = json.readTree(response).path("items").path(0);
        System.out.printf(
                "RS-03D snapshot=%d bodyTokens=%d responseTokens=%d excerpt=%d truncated=%s%n",
                snapshot.codePoints().count(),
                estimator.estimate(snapshot).estimatedTokens(),
                responseTokens,
                item.path("content").asString("").codePoints().count(),
                item.path("contentTruncated").asBoolean(false));
        return responseTokens;
    }

    private static ExplorationResult planAndExplore(
            StudyExplorer explorer, StudyRequest request, StudyPlanner planner, StudyChatBudget budget) {
        explorer.requireDynamic(request, budget);
        StudyPlanner.Prepared prepared = planner.prepare(request, budget);
        return explorer.exploreDynamicSources(request, prepared.planning().plan(), budget, prepared.web());
    }

    private StudyExplorer validationExplorer(boolean enabled, boolean configured) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("model", model);
        if (configured) beans.addBean("web", webTools);
        StudyDynamicExploration exploration = new StudyDynamicExploration(
                beans.getBeanProvider(ChatModel.class),
                new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY),
                beans.getBeanProvider(StudyWebTools.class),
                enabled,
                Duration.ZERO);
        return new StudyExplorer(knowledgeBases, retrieval, STRATEGY, snapshots, exploration);
    }

    private StudyExplorationLoop multiLoop(StudySourceMode source, AtomicLong nanos, Duration wait) {
        return new StudyExplorationLoop(
                model,
                new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY),
                webTools,
                source,
                wait,
                nanos::get);
    }

    private static StudyRequest sourceRequest(StudySourceMode source) {
        return new StudyRequest(
                7L, source == StudySourceMode.WEB ? null : 11L, "topic", null, StudyExplorationMode.DYNAMIC, source);
    }

    private static SearchResult candidates(String... urls) {
        return new SearchResult(
                Arrays.stream(urls)
                        .map(url -> new Candidate("title", url, "snippet"))
                        .toList(),
                null);
    }

    private static FetchResult page(String url, String content) {
        return new FetchResult(url, content, Instant.EPOCH, 200);
    }

    private static ToolCall webSearch(String id) {
        return tool(id, "searchWeb", "{\"query\":\"topic\",\"count\":3}");
    }

    private static ToolCall webFetch(String id, String url) {
        return tool(id, "fetchWebPage", "{\"url\":\"" + url + "\"}");
    }

    @Test
    void loopPreservesOrderEvidenceAndCompleteHistory() {
        stubSearch(11L);
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3))
                .thenReturn(new PublishedChunkPage("file.md", 2, List.of(chunk(41L, 0), chunk(42L, 1))));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(
                                tool("s", "searchKnowledge", "{\"query\":\"Topic\"}"),
                                tool("r", "readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}")),
                        answer());
        StudyChatBudget budget = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        Prompt initial = new Prompt(
                List.of(initial().getSystemMessage(), new UserMessage("文".repeat(13500))),
                initial().getOptions());
        Result result = loop.run(initial, context, budget, Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(result.chatCallCount()).isEqualTo(2);
        assertThat(result.toolRoundCount()).isEqualTo(1);
        assertThat(result.toolCallCount()).isEqualTo(2);
        assertThat(result.executedToolCount()).isEqualTo(2);
        assertThat(context.collector().evidence()).extracting(Evidence::id).containsExactly("E1", "E2");
        InOrder order = inOrder(retrieval, documents);
        order.verify(retrieval).searchWithSnapshot(11L, "Topic", List.of(STRATEGY), PARAMETERS, snapshot);
        order.verify(documents).publishedChunks(snapshot, 21L, 31L, 1, 3);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        Prompt first = prompts.getAllValues().getFirst();
        Prompt second = prompts.getAllValues().getLast();
        OpenAiChatOptions options = (OpenAiChatOptions) second.getOptions();
        assertThat(options.getToolContext()).isNullOrEmpty();
        assertThat(options.getToolCallbacks()).hasSize(3);
        assertThat(options.getTimeout()).isEqualTo(Duration.ofSeconds(7));
        assertThat(options.getMaxTokens()).isEqualTo(2048);
        assertThat(second.getInstructions().subList(0, 2)).isEqualTo(first.getInstructions());
        ToolResponseMessage replies =
                (ToolResponseMessage) second.getInstructions().getLast();
        assertThat(replies.getResponses())
                .extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactly("s", "r");
        assertThat(budget.charges()).extracting(Charge::stage).containsOnly(Stage.EXPLORING);
        long initialInput = budget.charges().getFirst().call().estimatedInputTokens();
        assertThat(initialInput).isGreaterThan(StudyExplorationLoop.estimate(first, List.of()));
        AssistantMessage call = (AssistantMessage) second.getInstructions().get(2);
        assertThat(call.getToolCalls()).hasSize(2);
        long nextInput = budget.charges().getLast().call().estimatedInputTokens();
        assertThat(nextInput).isEqualTo(StudyExplorationLoop.estimate(second, options.getToolCallbacks()));
        assertThat(nextInput).isGreaterThan(initialInput);
        assertThat(nextInput + options.getMaxTokens()).isBetween(16001L, 24000L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loopBoundsWholeResponsesAndOnlyMarksDeliveredBodiesAsRepeated(boolean live) {
        StudyChatBudget budget = live ? StudyChatBudget.liveDynamic() : StudyChatBudget.dynamic();
        int bodySize = live ? 2400 : 1050;
        DocumentChunk first = largeChunk(41L, 0, bodySize);
        DocumentChunk second = largeChunk(42L, 1, bodySize);
        DocumentChunk third = largeChunk(43L, 2, bodySize);
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3))
                .thenReturn(new PublishedChunkPage("file.md", 12, List.of(first)));
        when(documents.publishedChunks(snapshot, 21L, 31L, 2, 3))
                .thenReturn(new PublishedChunkPage("file.md", 12, List.of(second)));
        when(documents.publishedChunks(snapshot, 21L, 31L, 3, 3))
                .thenReturn(new PublishedChunkPage("file.md", 12, List.of(third)));
        when(documents.publishedChunks(snapshot, 21L, 31L, 4, 3))
                .thenReturn(new PublishedChunkPage("file.md", 12, List.of(first, third)));
        when(model.call(any(Prompt.class))).thenReturn(answer(read(1), read(2), read(3)), answer(read(4)), answer());
        Result result = run(budget, Limits.defaults());

        assertThat(result.reason()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(context.collector().evidence()).extracting(Evidence::id).containsExactly("E1", "E2", "E3");
        List<ToolResponseMessage> responses = result.history().stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .toList();
        assertThat(responses).hasSize(2);
        assertThat(responses.getFirst().getResponses())
                .extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactly("read-1", "read-2", "read-3");
        for (ToolResponseMessage batch : responses) {
            long total = 0;
            for (ToolResponseMessage.ToolResponse response : batch.getResponses()) {
                long size = new com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator(16)
                        .estimate(json.writeValueAsString(response.responseData()) + ",")
                        .estimatedTokens();
                assertThat(size).isLessThanOrEqualTo(live ? 4000 : 2000);
                total += size;
            }
            assertThat(total).isLessThanOrEqualTo(live ? 8000 : 4000);
        }
        JsonNode excluded =
                json.readTree(responses.getFirst().getResponses().getLast().responseData());
        assertThat(excluded.path("budgetExcludedEvidenceIds").get(0).asString()).isEqualTo("E3");
        assertThat(excluded.path("items").isEmpty()).isTrue();
        JsonNode later =
                json.readTree(responses.getLast().getResponses().getFirst().responseData());
        assertThat(later.path("previouslyProvidedEvidenceIds").get(0).asString())
                .isEqualTo("E1");
        assertThat(later.path("items").get(0).path("content").asString()).isEqualTo(third.getContent());
        assertThat(result.visibleIds()).containsExactly("E1", "E2", "E3");
    }

    private DocumentChunk largeChunk(long id, int order, int size) {
        DocumentChunk chunk = chunk(id, order);
        chunk.setContent("文".repeat(size));
        chunk.setSourceEnd(size);
        return chunk;
    }

    private static ToolCall read(int page) {
        return tool("read-" + page, "readDocumentChunks", "{\"documentId\":\"21\",\"page\":" + page + "}");
    }

    @Test
    void loopRejectsWholeBatchForProtocolAuthorizationAndLimits() {
        ToolCall valid = tool("1", "searchKnowledge", "{\"query\":\"Topic\"}");
        Limits defaults = Limits.defaults();
        for (ToolCall invalid : List.of(
                tool("2", "unregistered", "{}"),
                tool("1", "listDocuments", "{\"page\":1}"),
                tool("", "listDocuments", "{}"),
                tool("2", "listDocuments", "[]"))) {
            when(model.call(any(Prompt.class))).thenReturn(answer(valid, invalid));
            Result result = run(StudyChatBudget.dynamic(), defaults);
            assertThat(result.reason()).isEqualTo(Stop.INVALID_TOOL_CALL);
            assertThat(result.toolRoundCount()).isZero();
            assertThat(result.rounds().getFirst().tools())
                    .extracting(StudyExplorationLoop.ToolExecution::status)
                    .containsExactly("NOT_EXECUTED", "NOT_EXECUTED");
        }
        ToolCall second = tool("2", "searchKnowledge", "{\"query\":\"Other\"}");
        for (Limits limit : List.of(
                new Limits(5, 1, 10, 6, 2, 4, defaults.time()),
                new Limits(5, 3, 1, 6, 2, 4, defaults.time()),
                new Limits(5, 3, 10, 1, 2, 4, defaults.time()))) {
            when(model.call(any(Prompt.class))).thenReturn(answer(valid, second));
            Result result = run(StudyChatBudget.dynamic(), limit);
            assertThat(result.reason()).isEqualTo(Stop.MAX_TOOL_CALLS);
            assertThat(result.toolCallCount()).isZero();
        }
        verifyNoInteractions(knowledgeBases, snapshots, documents, retrieval);
    }

    @Test
    void loopReturnsOrdinaryErrorsAndUsesFinalChatTools() {
        RetrievalDiagnostics diagnostics = stubSearch(11L);
        RankedChunk finalChunk = new RankedChunk(
                42L, 21L, 31L, 11L, "final body", 0, 10, "Heading", null, null, null, null, null, null, 1);
        when(retrieval.searchWithSnapshot(11L, "Other", List.of(STRATEGY), PARAMETERS, snapshot))
                .thenReturn(List.of(new RetrievalResult(List.of(finalChunk), diagnostics)));
        when(documents.listPublished(snapshot, 1, 20, null)).thenThrow(new QueryTimeoutException("private"));
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(
                                tool("1", "listDocuments", "{\"page\":1}"),
                                tool("2", "searchKnowledge", "{\"query\":\"Topic\"}")),
                        answer(
                                tool("3", "searchKnowledge", "{\"query\":\"ＴＯＰＩＣ\"}"),
                                tool("4", "searchKnowledge", "{\"query\":123}"),
                                tool("5", "searchKnowledge", "{\"query\":\"Other\"}")));
        Result result = run(StudyChatBudget.dynamic(), new Limits(2, 3, 10, 6, 2, 4, Duration.ofSeconds(180)));
        assertThat(result.reason()).isEqualTo(Stop.MAX_CHAT_CALLS);
        assertThat(result.chatCallCount()).isEqualTo(2);
        assertThat(result.toolCallCount()).isEqualTo(5);
        assertThat(result.executedToolCount()).isEqualTo(3);
        assertThat(result.history().stream()
                        .filter(ToolResponseMessage.class::isInstance)
                        .map(ToolResponseMessage.class::cast)
                        .flatMap(message -> message.getResponses().stream())
                        .map(response -> response.id() + ":"
                                + json.readTree(response.responseData())
                                        .path("status")
                                        .asString()))
                .containsExactly("1:TIMEOUT", "2:SUCCESS", "3:DUPLICATE_CALL", "4:INVALID_ARGUMENT", "5:SUCCESS");

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        List<org.springframework.ai.chat.messages.Message> submitted =
                prompts.getAllValues().getLast().getInstructions();
        AssistantMessage assistant = (AssistantMessage) submitted.get(submitted.size() - 2);
        ToolResponseMessage replies = (ToolResponseMessage) submitted.getLast();
        assertThat(replies.getResponses())
                .extracting(ToolResponseMessage.ToolResponse::id)
                .containsExactlyElementsOf(
                        assistant.getToolCalls().stream().map(ToolCall::id).toList());
        JsonNode search = json.readTree(replies.getResponses().getLast().responseData());
        assertThat(search.path("status").asString()).isEqualTo("SUCCESS");
        assertThat(search.path("items").get(0).path("evidenceId").asString()).isEqualTo("E1");
        assertThat(search.path("items").get(0).path("content").asString()).isEqualTo("body");
        assertThat(result.visibleIds()).containsExactly("E1");
        assertThat(context.collector().evidence()).extracting(Evidence::id).containsExactly("E1", "E2");
    }

    @Test
    void loopPropagatesWrappedFatalAndSkipsRemainingCalls() {
        stubSearch(12L);
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(
                        tool("1", "searchKnowledge", "{\"query\":\"Topic\"}"),
                        tool("2", "listDocuments", "{\"page\":1}")));
        StudyChatBudget budget = StudyChatBudget.dynamic();
        assertThatThrownBy(() -> run(budget, Limits.defaults()))
                .isInstanceOf(ExplorationException.class)
                .hasMessage("EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");
        verify(model).call(any(Prompt.class));
        verifyNoInteractions(documents);
        assertThat(budget.charges()).hasSize(1);
        assertThat(budget.failedExploration().dynamic().rounds().getFirst().tools())
                .extracting(StudyExplorationLoop.ToolExecution::status)
                .containsExactly("FAILED", "NOT_EXECUTED");
    }

    @Test
    void loopStopsForModelFailureAndKeepsPriorEvidenceAndUnknownCharge() {
        stubSearch(11L);
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(tool("1", "searchKnowledge", "{\"query\":\"Topic\"}")))
                .thenThrow(new IllegalStateException("private"));
        StudyChatBudget budget = StudyChatBudget.dynamic();
        Result result = run(budget, Limits.defaults());
        assertThat(result.reason()).isEqualTo(Stop.MODEL_FAILURE);
        assertThat(result.chatCallCount()).isEqualTo(2);
        assertThat(budget.charges().getLast().source()).isEqualTo(StudyChatBudget.Source.UNKNOWN);
        assertThat(context.collector().evidence()).hasSize(1);
    }

    @Test
    void loopRejectsNextRequestWhenToolResponseExceedsRemainingRequestSpace() {
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3))
                .thenReturn(new PublishedChunkPage("file.md", 1, List.of(largeChunk(41L, 0, 1200))));
        when(model.call(any(Prompt.class))).thenReturn(answer(read(1)));
        StudyChatBudget budget = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        Prompt initial = new Prompt(
                List.of(initial().getSystemMessage(), new UserMessage("文".repeat(16500))),
                initial().getOptions());
        Result result = loop.run(initial, context, budget, Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.REQUEST_TOKEN_LIMIT);
        assertThat(result.executedToolCount()).isEqualTo(1);
        ToolResponseMessage response = (ToolResponseMessage) result.history().getLast();
        assertThat(response.getResponses().getFirst().responseData()).contains("文".repeat(1200));
        long input = loop.estimateInput(new Prompt(result.history()));
        assertThat(result.rejectedRequest().estimatedInputTokens()).isEqualTo(input);
        assertThat(input + result.rejectedRequest().reservedOutputTokens()).isGreaterThan(24000);
        verify(model).call(any(Prompt.class));
    }

    @Test
    void loopSeparatesTimeBudgetAndSingleRequestLimits() {
        StudyChatBudget budget = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        assertThat(run(budget, new Limits(5, 3, 10, 6, 2, 4, Duration.ZERO)).reason())
                .isEqualTo(Stop.TIME_LIMIT);
        assertThat(run(new StudyChatBudget(), Limits.defaults()).reason()).isEqualTo(Stop.BUDGET_EXHAUSTED);
        Result oversized = loop.run(new Prompt("文".repeat(22000)), context, budget, Limits.defaults(), List.of());
        assertThat(oversized.reason()).isEqualTo(Stop.REQUEST_TOKEN_LIMIT);
        assertThat(oversized.rejectedRequest().estimatedInputTokens()
                        + oversized.rejectedRequest().reservedOutputTokens())
                .isGreaterThan(oversized.rejectedRequest().requestLimit());
        assertThat(oversized.rejectedRequest().reservedOutputTokens()).isEqualTo(2048);
        assertThat(oversized.rejectedRequest().requestLimit()).isEqualTo(24000);
        StudyChatBudget shared = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        shared.invoke(
                Stage.PLANNING,
                new StudyModelCall("stub", "test", null, null, 0, 100, 2048),
                List.of(),
                List.of(),
                8000,
                new Prompt("plan"),
                () -> new ChatResponse(
                        answer().getResults(),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(198999, 1))
                                .build()));
        assertThat(shared.exploringAvailable()).isEqualTo(1000);
        assertThat(run(shared, Limits.defaults()).reason()).isEqualTo(Stop.BUDGET_EXHAUSTED);
        assertThat(shared.charges()).extracting(Charge::stage).containsExactly(Stage.PLANNING);
        try {
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> run(budget, Limits.defaults())).isInstanceOf(CancellationException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(model, never()).call(any(Prompt.class));
        verifyNoInteractions(documents, retrieval);
    }

    @Test
    void loopTimeLimitDiscardsPartialBatchHistoryAndKeepsEvidence() {
        AtomicLong nanos = new AtomicLong();
        StudyExplorationLoop timed = new StudyExplorationLoop(
                model, new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY), nanos::get);
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3)).thenAnswer(invocation -> {
            nanos.set(Duration.ofSeconds(2).toNanos());
            return new PublishedChunkPage("file.md", 1, List.of(chunk(41L, 0)));
        });
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(
                        tool("1", "readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}"),
                        tool("2", "searchKnowledge", "{\"query\":\"Topic\"}")));
        Result result = timed.run(
                initial(),
                context,
                StudyChatBudget.dynamic(),
                new Limits(5, 3, 10, 6, 2, 4, Duration.ofSeconds(1)),
                List.of());
        assertThat(result.reason()).isEqualTo(Stop.TIME_LIMIT);
        assertThat(result.toolRoundCount()).isEqualTo(1);
        assertThat(result.toolCallCount()).isEqualTo(1);
        assertThat(result.executedToolCount()).isEqualTo(1);
        assertThat(result.history()).hasSize(2);
        assertThat(result.visibleIds()).isEmpty();
        assertThat(result.rounds().getFirst().tools().getFirst().addedIds()).containsExactly("E1");
        assertThat(result.rounds().getFirst().tools().getLast().failureType()).isEqualTo("TIME_LIMIT");
        assertThat(context.collector().evidence()).hasSize(1);
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        assertThat(((OpenAiChatOptions) prompt.getValue().getOptions()).getTimeout())
                .isEqualTo(Duration.ofSeconds(1));
        verifyNoInteractions(retrieval);
    }

    @Test
    void loopStopsAfterSettlingCumulativeBudget() {
        stubSearch(11L);
        ChatResponse request = answer(tool("1", "searchKnowledge", "{\"query\":\"Topic\"}"));
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(
                        request.getResults(),
                        ChatResponseMetadata.builder()
                                .usage(new DefaultUsage(39000, 1000))
                                .build()));
        StudyChatBudget budget = StudyChatBudget.business(true, Duration.ofSeconds(7), new StudyExecutionObserver() {});
        Result result = run(budget, Limits.defaults());
        assertThat(result.reason()).isEqualTo(Stop.BUDGET_EXHAUSTED);
        assertThat(result.chatCallCount()).isEqualTo(1);
        assertThat(result.executedToolCount()).isEqualTo(1);
        assertThat(budget.exploringAvailable()).isZero();
        assertThat(result.visibleIds()).isEmpty();
        StudyExplorationLoop.Round round = result.rounds().getFirst();
        assertThat(round.tools().getFirst().returnedIds()).containsExactly("E1");
        assertThat(round.chargeSequence()).isEqualTo(budget.charges().getFirst().sequence());
        assertThat(round.remainingBefore() - round.remainingAfter()).isEqualTo(40000);
        verify(model).call(any(Prompt.class));
    }

    @Test
    void loopStopsImmediatelyWhenToolInterruptsThread() {
        when(documents.listPublished(snapshot, 1, 20, null))
                .thenThrow(new IllegalStateException(new InterruptedException()));
        when(model.call(any(Prompt.class)))
                .thenReturn(answer(
                        tool("1", "listDocuments", "{\"page\":1}"),
                        tool("2", "searchKnowledge", "{\"query\":\"Topic\"}")));
        try {
            assertThatThrownBy(() -> run(StudyChatBudget.dynamic(), Limits.defaults()))
                    .isInstanceOf(ExplorationException.class)
                    .hasMessage("EXPLORATION_INTERRUPTED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(model).call(any(Prompt.class));
        verifyNoInteractions(retrieval);
    }

    @Test
    void dynamicSelectionFitsCompleteFirstRequest() {
        StudyKnowledgeTools tools = new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY);
        StudyDynamicExploration exploration = new StudyDynamicExploration(
                new StaticListableBeanFactory(Map.of("model", model)).getBeanProvider(ChatModel.class), tools);
        DocumentChunk first = chunk(41L, 0);
        first.setContent("文".repeat(5500));
        DocumentChunk second = chunk(42L, 1);
        second.setContent("短正文");
        context.collector().add(first);
        context.collector().add(second);
        QueryRetrievalResult query =
                new QueryRetrievalResult("查".repeat(9000), List.of(0), List.of(), stubSearch(11L), 0);
        ExplorationResult initial = new ExplorationResult(
                context.collector().evidence(),
                List.of(query),
                snapshot.snapshotHash(),
                0,
                ExplorationResult.Status.SUCCESS);
        when(model.call(any(Prompt.class))).thenReturn(answer());

        ExplorationResult result = exploration.run(
                new StudyRequest(7L, 11L, "topic", null),
                new StudyPlan("objective", List.of()),
                initial,
                context,
                StudyChatBudget.dynamic(),
                System.nanoTime());

        assertThat(result.dynamic().stop()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(result.dynamic().initialInjectedIds()).containsExactly("E2");
        assertThat(result.dynamic().visibleIds()).containsExactly("E2");
        assertThat(result.evidence()).isEqualTo(initial.evidence());
        verify(model).call(any(Prompt.class));
    }

    @Test
    void loopFinishesOnFirstResponseWithoutTools() {
        ToolCallback unrelated = mock(ToolCallback.class);
        when(unrelated.getToolDefinition())
                .thenReturn(ToolDefinition.builder()
                        .name("unrelated")
                        .description("unrelated")
                        .inputSchema("{}")
                        .build());
        when(model.getOptions())
                .thenReturn(OpenAiChatOptions.builder()
                        .model("offline")
                        .timeout(Duration.ofSeconds(9))
                        .toolCallbacks(List.of(unrelated))
                        .toolContext(Map.of("unrelated", new Object()))
                        .build());
        when(model.call(any(Prompt.class))).thenReturn(answer());
        Result result = loop.run(
                new Prompt("initial evidence"), context, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(result.reason()).isEqualTo(Stop.MODEL_FINISHED);
        assertThat(result.chatCallCount()).isEqualTo(1);
        assertThat(result.toolRoundCount()).isZero();
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(prompt.capture());
        OpenAiChatOptions options = (OpenAiChatOptions) prompt.getValue().getOptions();
        assertThat(options.getModel()).isEqualTo("offline");
        assertThat(options.getTimeout()).isEqualTo(Duration.ofSeconds(9));
        assertThat(options.getToolContext()).isNullOrEmpty();
        assertThat(options.getToolCallbacks())
                .extracting(callback -> callback.getToolDefinition().name())
                .containsExactlyInAnyOrder("searchKnowledge", "listDocuments", "readDocumentChunks");
        verifyNoInteractions(knowledgeBases, retrieval, documents, snapshots);
    }

    @Test
    void loopSeedsCompletedSearchAndKeepsTasksIsolated() {
        stubSearch(11L);
        QueryRetrievalResult fixed = new QueryRetrievalResult("topic", List.of(), List.of(), stubSearch(11L), 0);
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        answer(tool("1", "searchKnowledge", "{\"query\":\"Topic\"}")), answer(),
                        answer(tool("1", "searchKnowledge", "{\"query\":\"Topic\"}")), answer());
        Result seeded = loop.run(initial(), context, StudyChatBudget.dynamic(), Limits.defaults(), List.of(fixed));
        ExplorationContext other = new ExplorationContext(8L, 11L, snapshot);
        Result independent = loop.run(initial(), other, StudyChatBudget.dynamic(), Limits.defaults(), List.of());
        assertThat(seeded.executedToolCount()).isZero();
        assertThat(context.collector().evidence()).isEmpty();
        assertThat(independent.executedToolCount()).isEqualTo(1);
        assertThat(other.collector().evidence()).hasSize(1);
    }

    private Result run(StudyChatBudget budget, Limits limits) {
        return loop.run(initial(), context, budget, limits, List.of());
    }

    private static Prompt initial() {
        return new Prompt(
                List.of(new SystemMessage("contract"), new UserMessage("initial evidence")),
                OpenAiChatOptions.builder()
                        .model("offline")
                        .timeout(Duration.ofSeconds(7))
                        .build());
    }

    private static ChatResponse answer(ToolCall... calls) {
        AssistantMessage message = AssistantMessage.builder()
                .content("decision")
                .toolCalls(List.of(calls))
                .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private static ToolCall tool(String id, String name, String arguments) {
        return new ToolCall(id, "function", name, arguments);
    }

    @Test
    void generatesOnlyModelParameters() {
        assertThat(callbacks).hasSize(3);
        schema("searchKnowledge", List.of("query"), Map.of("query", "string"));
        schema("listDocuments", List.of("page"), Map.of("keyword", "string", "page", "number"));
        schema("readDocumentChunks", List.of("documentId", "page"), Map.of("documentId", "string", "page", "number"));
    }

    private void schema(String name, List<String> required, Map<String, String> properties) {
        JsonNode schema = json.readTree(callback(name).getToolDefinition().inputSchema());
        System.out.println(name + " " + schema);
        assertThat(schema.get("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(properties.keySet());
        assertThat(schema.get("required").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrderElementsOf(required);
        properties.forEach((key, type) -> assertThat(
                        schema.get("properties").get(key).get("type").asString())
                .isEqualTo(type));
    }

    @Test
    void callbacksShareEvidenceWithinTaskAndKeepDiagnosticsPrivate() {
        RetrievalDiagnostics diagnostics = stubSearch(11L);
        JsonNode search =
                call("searchKnowledge", """
                {"query":"  Topic  "}
                """, context);
        assertThat(search.get("status").asString()).isEqualTo("SUCCESS");
        assertThat(search.get("items").get(0).get("evidenceId").asString()).isEqualTo("E1");
        assertThat(search.has("diagnostics")).isFalse();
        assertThat(context.dynamicRetrievals()).singleElement().satisfies(result -> {
            assertThat(result.diagnostics()).isSameAs(diagnostics);
            assertThat(result.subtopicIndexes()).isEmpty();
        });

        when(documents.publishedChunks(snapshot, 21L, 31L, 2, 3))
                .thenReturn(new PublishedChunkPage("file.md", 7, List.of(chunk(41L, 3), chunk(42L, 4))));
        JsonNode chunks = call(
                "readDocumentChunks", """
                {"documentId":"21","page":2}
                """, context);
        assertThat(chunks.get("documentId").isString()).isTrue();
        assertThat(chunks.get("hasMore").asBoolean()).isTrue();
        assertThat(chunks.get("items")
                        .valueStream()
                        .map(item -> item.get("evidenceId").asString())
                        .toList())
                .containsExactly("E1", "E2");
        assertThat(chunks.get("items")
                        .valueStream()
                        .map(item -> item.get("chunkOrder").asInt())
                        .toList())
                .containsExactly(3, 4);
        assertThat(context.dynamicRetrievals()).hasSize(1);

        ExplorationContext other = new ExplorationContext(8L, 11L, snapshot);
        call("searchKnowledge", """
                {"query":"Topic"}
                """, other);
        assertThat(other.collector().evidence()).hasSize(1);
        assertThat(context.collector().evidence()).hasSize(2);
        verify(knowledgeBases, org.mockito.Mockito.times(2)).requireOwned(11L, 8L);
    }

    @Test
    void listsOnlySnapshotMetadataWithFixedPageSize() {
        when(documents.listPublished(snapshot, 2, 20, "file"))
                .thenReturn(new DocumentListResponse(
                        List.of(new DocumentSummaryResponse(
                                21L, 11L, null, 7, "file.md", null, "PUBLISHED", 31L, null, null)),
                        2,
                        20,
                        41L));
        JsonNode result =
                call("listDocuments", """
                {"keyword":"file","page":2}
                """, context);
        assertThat(result.get("status").asString()).isEqualTo("SUCCESS");
        assertThat(result.get("pageSize").asInt()).isEqualTo(20);
        assertThat(result.get("total").asInt()).isEqualTo(41);
        assertThat(result.get("hasMore").asBoolean()).isTrue();
        assertThat(result.get("items").get(0).get("documentId").asString()).isEqualTo("21");
        assertThat(context.collector().evidence()).isEmpty();
    }

    @Test
    void rejectsInvalidArgumentsAndDocumentsOutsideSnapshot() {
        status("searchKnowledge", "{\"query\":\"　\"}", "INVALID_ARGUMENT");
        status("searchKnowledge", "{\"query\":\"" + "𠀀".repeat(201) + "\"}", "INVALID_ARGUMENT");
        status("listDocuments", "{\"page\":1.1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"+21\",\"page\":1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"9223372036854775808\",\"page\":1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"22\",\"page\":1}", "NOT_FOUND");
        verifyNoInteractions(documents, retrieval);
    }

    @Test
    void discardsResultsWhenOwnershipOrSnapshotChanges() {
        stubSearch(11L);
        doAnswer(invocation -> null)
                .doThrow(new SnapshotChangedException())
                .when(snapshots)
                .requireCurrent(snapshot);
        assertFatal("searchKnowledge", "{\"query\":\"Topic\"}", "EXPLORATION_SNAPSHOT_MISMATCH");
        assertThat(context.dynamicRetrievals()).isEmpty();

        AtomicBoolean queried = new AtomicBoolean();
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3)).thenAnswer(invocation -> {
            queried.set(true);
            return new PublishedChunkPage("file.md", 1, List.of(chunk(41L, 0)));
        });
        doAnswer(invocation -> null).when(snapshots).requireCurrent(snapshot);
        doAnswer(invocation -> {
                    if (queried.get()) throw new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
                    return null;
                })
                .when(knowledgeBases)
                .requireOwned(11L, 7L);
        assertFatal(
                "readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}", "EXPLORATION_KNOWLEDGE_BASE_ACCESS_LOST");
    }

    @Test
    void separatesRecoverableFailuresFromEvidenceViolationsAndInterruption() {
        when(documents.listPublished(snapshot, 1, 20, null))
                .thenThrow(new QueryTimeoutException("private"))
                .thenThrow(new IllegalStateException("private"));
        status("listDocuments", "{\"page\":1}", "TIMEOUT");
        status("listDocuments", "{\"page\":1}", "FAILED");
        stubSearch(12L);
        assertFatal("searchKnowledge", "{\"query\":\"Topic\"}", "EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");

        stubSearch(11L);
        status("searchKnowledge", "{\"query\":\"Topic\"}", "SUCCESS");
        DocumentChunk conflicting = chunk(41L, 0);
        conflicting.setContent("different");
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3))
                .thenReturn(new PublishedChunkPage("file.md", 1, List.of(conflicting)));
        assertThatThrownBy(() -> call("readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}", context))
                .hasCauseInstanceOf(ExplorationException.class)
                .hasRootCauseMessage("EXPLORATION_EVIDENCE_CONFLICT");
        assertThat(context.collector().evidence()).hasSize(1);

        ExplorationContext interrupted = new ExplorationContext(7L, 11L, snapshot);
        when(documents.listPublished(snapshot, 2, 20, null))
                .thenThrow(new IllegalStateException(new InterruptedException()));
        try {
            assertThatThrownBy(() -> call("listDocuments", "{\"page\":2}", interrupted))
                    .hasRootCauseMessage("EXPLORATION_INTERRUPTED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private void status(String tool, String arguments, String status) {
        JsonNode response = call(tool, arguments, context);
        assertThat(response.get("status").asString()).isEqualTo(status);
        assertThat(response.toString()).doesNotContain("private");
    }

    private void assertFatal(String tool, String arguments, String code) {
        assertThatThrownBy(() -> call(tool, arguments, context))
                .isInstanceOf(ToolExecutionException.class)
                .hasCauseInstanceOf(ExplorationException.class)
                .hasRootCauseMessage(code);
        assertThat(context.collector().evidence()).isEmpty();
    }

    private ToolCallback callback(String name) {
        return Arrays.stream(callbacks)
                .filter(c -> c.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private JsonNode call(String name, String arguments, ExplorationContext task) {
        return json.readTree(
                callback(name).call(arguments, new ToolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, task))));
    }

    private RetrievalDiagnostics stubSearch(Long returnedKb) {
        return stubSearch(returnedKb, "body");
    }

    private RetrievalDiagnostics stubSearch(Long returnedKb, String content) {
        return stubSearch(11L, returnedKb, snapshot, content);
    }

    private RetrievalDiagnostics stubSearch(
            long baseId, Long returnedKb, PublishedVersionSnapshot snapshot, String content) {
        RetrievalDiagnostics diagnostics = new RetrievalDiagnostics(
                STRATEGY,
                STRATEGY,
                false,
                RetrievalStatus.SUCCESS,
                snapshot.snapshotHash(),
                PARAMETERS,
                List.of(),
                null);
        RankedChunk chunk = new RankedChunk(
                41L,
                21L,
                31L,
                returnedKb,
                content,
                0,
                content.length(),
                "Heading",
                null,
                null,
                null,
                null,
                null,
                null,
                1);
        when(retrieval.searchWithSnapshot(baseId, "Topic", List.of(STRATEGY), PARAMETERS, snapshot))
                .thenReturn(List.of(new RetrievalResult(List.of(chunk), diagnostics)));
        return diagnostics;
    }

    private DocumentChunk chunk(Long id, int order) {
        DocumentChunk chunk = new DocumentChunk();
        chunk.setId(id);
        chunk.setKnowledgeBaseId(11L);
        chunk.setDocumentId(21L);
        chunk.setIndexVersionId(31L);
        chunk.setChunkOrder(order);
        chunk.setContent("body");
        chunk.setHeadingPath("Heading");
        chunk.setSourceStart(0);
        chunk.setSourceEnd(4);
        return chunk;
    }
}
