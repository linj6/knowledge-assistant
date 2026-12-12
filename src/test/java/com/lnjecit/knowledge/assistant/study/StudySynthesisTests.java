package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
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
import com.lnjecit.knowledge.assistant.study.exploring.ExplorationContext;
import com.lnjecit.knowledge.assistant.study.exploring.StudyDynamicExploration;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer;
import com.lnjecit.knowledge.assistant.study.exploring.StudyWebState;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools;
import com.lnjecit.knowledge.assistant.study.generating.StudyReportGenerator;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Coverage;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Gap;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Status;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult;
import com.lnjecit.knowledge.assistant.study.outlining.StudyOutliner;
import com.lnjecit.knowledge.assistant.study.planning.StudyPlanner;
import com.lnjecit.knowledge.assistant.study.validating.StudyReportValidator;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService.FetchResult;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.Candidate;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.SearchResult;
import com.sun.net.httpserver.HttpServer;
import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StudySynthesisTests {
    private static final StudyPlan PLAN = new StudyPlan(
            "Understand indexes", List.of(new Subtopic("Indexes", "Understand lookup", List.of("index"))));
    private static final String CLAIM = """
            {"text":"Indexes speed lookups","evidenceIds":["E2"]}""";
    private static final String TOPIC =
            """
            {"subtopicIndex":0,"coverage":"COVERED","claims":[%s]}""".formatted(CLAIM);
    private static final String OUTLINE =
            """
            {"overview":[%s],"topics":[%s],"relationships":[],"learningOrder":[0],"gaps":[]}"""
                    .formatted(CLAIM, TOPIC);
    private static final String REPORT =
            OUTLINE.replace("\"relationships\"", "\"details\":[" + TOPIC + "],\"relationships\"");
    private final ChatModel chat = mock(ChatModel.class);
    private final StudySynthesisModel model = new StudySynthesisModel(
            new StaticListableBeanFactory(java.util.Map.of("chat", chat)).getBeanProvider(ChatModel.class));
    private final StudyOutliner outliner = new StudyOutliner(model);
    private final StudyReportGenerator generator = new StudyReportGenerator(model);
    private final StudyReportValidator validator = new StudyReportValidator();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void replaysFocusedWebSnapshotThroughOutliningAndGeneration(boolean includesReturnContract) {
        String url = "https://example.com/future#intro";
        String defaultContract =
                "If pending at the deadline, completeOnTimeout completes normally with the default value.";
        String exceptionContract =
                "If pending at the deadline, orTimeout completes exceptionally with TimeoutException.";
        String returnContract = "Both methods return the same CompletableFuture instance on which they were invoked.";
        String filler = "Background 😀. ".repeat(260) + "\n\n";
        String body = "# Introduction\n" + filler
                + "## completeOnTimeout\n" + defaultContract + "\n\n" + filler
                + "## orTimeout\n" + exceptionContract + "\n"
                + (includesReturnContract ? returnContract + "\n\n" : "\n") + filler;
        StudyWebState web = new StudyWebState();
        ExplorationContext task = ExplorationContext.webOnly(1L, web);
        ToolContext context = new ToolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, task));
        StudyWebTools tools = new StudyWebTools(
                (query, count) -> new SearchResult(List.of(new Candidate("Timeout guide", url, null)), null),
                requested -> new FetchResult(requested, body, Instant.EPOCH, 200));
        web.commitBatch(tools.searchWeb("completeOnTimeout orTimeout", BigDecimal.ONE, context)
                .items());
        String toolContent = tools.fetchWebPage(url, context).items().getFirst().content();

        Evidence evidence = task.collector().evidence().getFirst();
        String saved = evidence.content();
        assertThat(saved).isEqualTo(toolContent).startsWith("\n\n[…原文省略…]");
        assertThat(saved.codePointCount(0, saved.length())).isLessThanOrEqualTo(3000);
        assertThat(saved)
                .containsSubsequence(
                        "## completeOnTimeout\n" + defaultContract, "[…原文省略…]", "## orTimeout\n" + exceptionContract);
        assertThat(evidence.web().requestedUrl()).isEqualTo(url);
        assertThat(evidence.web().completeness()).isEqualTo(Evidence.Completeness.TRUNCATED_BY_APPLICATION);
        if (includesReturnContract) {
            assertThat(saved).contains(returnContract);
        } else {
            assertThat(saved).doesNotContain("same CompletableFuture instance");
        }

        StudyPlan plan = new StudyPlan(
                "Compare timeout methods",
                List.of(new Subtopic("Timeouts", "Compare contracts", List.of("completeOnTimeout orTimeout"))));
        ExplorationResult exploration = exploration(List.of(evidence), List.of(), false);
        String outlineJson = OUTLINE.replace("E2", "E1").replace("Indexes speed lookups", defaultContract);
        String reportJson = REPORT.replace("E2", "E1").replace("Indexes speed lookups", defaultContract);
        when(chat.call(any(Prompt.class))).thenReturn(response(outlineJson, "stop"), response(reportJson, "stop"));
        StudyChatBudget budget = new StudyChatBudget();
        OutlineResult outline = outliner.outline(plan, exploration, budget, StudySourceMode.WEB);
        GenerationResult generation =
                generator.generate(plan, exploration, outline.outline(), budget, StudySourceMode.WEB);

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chat, times(2)).call(prompts.capture());
        for (Prompt prompt : prompts.getAllValues()) {
            JsonNode input = JsonMapper.builder()
                    .build()
                    .readTree(prompt.getUserMessage().getText());
            assertThat(input.path("evidence").get(0).path("content").asString()).isEqualTo(saved);
        }
        assertThat(generation.report().sources().getFirst().evidenceId()).isEqualTo(evidence.id());
    }

    @Test
    void buildsReportWithOriginalEvidenceAndJavaSourcesInTwoCalls() {
        Evidence evidence = evidence("E2", "Raw index chunk");
        ExplorationResult exploration = exploration(List.of(evidence), List.of(query(false, "E2")), false);
        when(chat.call(any(Prompt.class))).thenReturn(response(OUTLINE, "stop"), response(REPORT, "stop"));

        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());
        ValidationResult validation = validator.validate(PLAN, exploration, generation);

        assertThat(outline.outline().topics().getFirst().coverage()).isEqualTo(Coverage.COVERED);
        assertThat(generation.modelCall().usage()).isNull();
        assertThat(validation.status()).isEqualTo(ValidationResult.Status.COMPLETE);
        assertThat(validation.report().sources().getFirst().documentId()).isEqualTo(7L);
        ArgumentCaptor<Prompt> calls = ArgumentCaptor.forClass(Prompt.class);
        verify(chat, times(2)).call(calls.capture());
        Prompt prompt = calls.getValue();
        JsonNode input =
                JsonMapper.builder().build().readTree(prompt.getUserMessage().getText());
        assertThat(input.path("plan").path("learningObjective").asString()).isEqualTo("Understand indexes");
        assertThat(input.path("outline").path("topics").size()).isEqualTo(1);
        assertThat(input.path("evidence").get(0).path("content").asString()).isEqualTo(evidence.content());
        assertThat(prompt.getOptions().getTemperature()).isEqualTo(0.1);
        assertThat(prompt.getOptions().getMaxTokens()).isEqualTo(6144);
    }

    @Test
    void prefersOutlineEvidenceAndRejectsCitationToBudgetExcludedChunk() {
        Evidence first = evidence("E1", "a".repeat(8800));
        Evidence preferred = evidence("E2", "b".repeat(6200));
        ExplorationResult exploration =
                exploration(List.of(first, preferred), List.of(query(false, "E1", "E2")), false);
        String gaps =
                """
                [{"subtopicIndex":0,"missingKnowledge":"Insufficient injected evidence for update cost"}]""";
        String partial = REPORT.replace("COVERED", "PARTIAL").replace("\"gaps\":[]", "\"gaps\":" + gaps);
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(OUTLINE, "stop"),
                        response(partial.replace("E2", "E1"), "stop"),
                        response(REPORT, "stop"),
                        response(partial, "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());

        assertThat(outline.injectedEvidence()).containsExactly(first, preferred);
        assertThat(generation.injectedEvidence()).containsExactly(preferred);
        assertThat(generation.budgetExcludedCount()).isEqualTo(1);
        assertThat(generation.modelCall().estimatedInputTokens() + 6144).isLessThanOrEqualTo(24000);
        assertThat(validator.validate(PLAN, exploration, generation).status())
                .isEqualTo(ValidationResult.Status.INVALID);
        assertThat(validator.validate(PLAN, exploration, generation).report()).isNull();

        GenerationResult withoutGap = generator.generate(PLAN, exploration, outline.outline());
        assertThat(validator.validate(PLAN, exploration, withoutGap).status())
                .isEqualTo(ValidationResult.Status.COMPLETE);
        GenerationResult withGap = generator.generate(PLAN, exploration, outline.outline());
        assertThat(validator.validate(PLAN, exploration, withGap).status()).isEqualTo(ValidationResult.Status.PARTIAL);
    }

    @ParameterizedTest
    @EnumSource(StudyExplorationMode.class)
    void stopsBeforeGeneratingWhenBudgetCannotFitAllOutlineEvidence(StudyExplorationMode mode) {
        StudyChatBudget budget =
                mode == StudyExplorationMode.DYNAMIC ? StudyChatBudget.dynamic() : new StudyChatBudget();
        List<Evidence> evidence = IntStream.rangeClosed(1, 34)
                .mapToObj(index -> evidence("E" + index, "a".repeat(index == 34 ? 3750 : 300)))
                .toList();
        String[] ids = evidence.stream().map(Evidence::id).toArray(String[]::new);
        ExplorationResult exploration = exploration(evidence, List.of(query(false, ids)), false);
        String references = JsonMapper.builder().build().writeValueAsString(ids);
        String fullOutline = OUTLINE.replace("[\"E2\"]", references);
        when(chat.call(any(Prompt.class))).thenReturn(measured(fullOutline, 100), measured(REPORT, 100));

        OutlineResult outline = outliner.outline(PLAN, exploration, budget);
        assertThat(outline.injectedEvidence()).containsExactlyElementsOf(evidence);
        assertThat(StudyCoverage.references(outline.outline())).containsExactly(ids);
        assertThatThrownBy(() -> generator.generate(PLAN, exploration, outline.outline(), budget))
                .hasMessage("OUTLINE_EVIDENCE_NOT_INJECTED");
        assertThat(budget.takeNodeDiagnostic())
                .isEqualTo(new StudyChatBudget.Violation(
                        "OUTLINE_EVIDENCE_NOT_INJECTED", "/outline/overview/0/evidenceIds/33"));
        verify(chat).call(any(Prompt.class));

        StudyOutline shorterOutline =
                JsonMapper.builder().build().readValue(fullOutline.replace(",\"E34\"", ""), StudyOutline.class);
        GenerationResult generation = generator.generate(PLAN, exploration, shorterOutline, budget);
        assertThat(generation.injectedEvidence()).containsExactlyElementsOf(evidence.subList(0, 33));
        assertThat(validator.validate(PLAN, generation, budget).status()).isEqualTo(ValidationResult.Status.COMPLETE);
    }

    @Test
    void stopsBeforeGeneratingWhenOutlineEvidenceIsAbsentFromExploration() {
        StudyChatBudget budget = new StudyChatBudget();
        StudyOutline outline = JsonMapper.builder().build().readValue(OUTLINE, StudyOutline.class);
        ExplorationResult exploration = exploration(List.of(), List.of(), false);

        assertThatThrownBy(() -> generator.generate(PLAN, exploration, outline, budget))
                .hasMessage("OUTLINE_EVIDENCE_NOT_INJECTED");
        org.mockito.Mockito.verifyNoInteractions(chat);
    }

    @ParameterizedTest
    @EnumSource(StudyExplorationMode.class)
    void businessGeneratingBudgetFitsAll34OutlineReferences(StudyExplorationMode mode) {
        StudyChatBudget budget =
                StudyChatBudget.business(mode == StudyExplorationMode.DYNAMIC, Duration.ofSeconds(180), null);
        List<Evidence> evidence = IntStream.rangeClosed(1, 34)
                .mapToObj(index -> evidence("E" + index, "a".repeat(990)))
                .toList();
        String[] ids = evidence.stream().map(Evidence::id).toArray(String[]::new);
        ExplorationResult exploration = exploration(evidence, List.of(query(false, ids)), false);
        String references = JsonMapper.builder().build().writeValueAsString(ids);
        String fullOutline = OUTLINE.replace("[\"E2\"]", references).replace("Indexes speed lookups", "b".repeat(3500));
        when(chat.call(any(Prompt.class))).thenReturn(measured(fullOutline, 43000), measured(REPORT, 100));

        OutlineResult outline = outliner.outline(PLAN, exploration, budget);
        assertThat(outline.injectedEvidence()).containsExactlyElementsOf(evidence);
        long requestLimit = budget.limit(budget.generatingLimits().requestTokens());
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline(), budget);

        assertThat(generation.injectedEvidence()).containsExactlyElementsOf(evidence);
        assertThat(generation.modelCall().maxOutputTokens()).isEqualTo(10240);
        assertThat(generation.modelCall().estimatedInputTokens()
                        + generation.modelCall().maxOutputTokens())
                .isGreaterThan(60000L)
                .isLessThanOrEqualTo(requestLimit);
        assertThat(validator.validate(PLAN, generation, budget).status()).isEqualTo(ValidationResult.Status.COMPLETE);
    }

    @Test
    void preservesPartialCoverageAfterRetrievalFailure() {
        ExplorationResult exploration =
                exploration(List.of(evidence("E2", "raw")), List.of(query(false, "E2"), query(true)), true);
        String gaps =
                """
                [{"subtopicIndex":0,"missingKnowledge":"Insufficient evidence for update cost"}]""";
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(
                                OUTLINE.replace("COVERED", "PARTIAL").replace("\"gaps\":[]", "\"gaps\":" + gaps),
                                "stop"),
                        response(REPORT.replace("COVERED", "PARTIAL"), "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());
        assertThat(generation.report().content().gaps())
                .containsExactly(new Gap(0, "Insufficient evidence for update cost"));
        assertThat(generation.report().sources()).isNotEmpty();
        assertThat(validator.validate(PLAN, exploration, generation).status())
                .isEqualTo(ValidationResult.Status.PARTIAL);
    }

    @Test
    void mergesReportGapsByExactEquality() {
        ExplorationResult exploration = exploration(List.of(evidence("E2", "raw")), List.of(), false);
        String original = """
                {"subtopicIndex":0,"missingKnowledge":"Update cost"}""";
        String additional = """
                {"subtopicIndex":0,"missingKnowledge":"Storage cost"}""";
        String reportGaps = "[" + original + "," + additional + "," + additional + "]";
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(
                                OUTLINE.replace("COVERED", "PARTIAL")
                                        .replace("\"gaps\":[]", "\"gaps\":[" + original + "]"),
                                "stop"),
                        response(
                                REPORT.replace("COVERED", "PARTIAL").replace("\"gaps\":[]", "\"gaps\":" + reportGaps),
                                "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());
        assertThat(generation.report().content().gaps())
                .containsExactly(new Gap(0, "Update cost"), new Gap(0, "Storage cost"));
    }

    @Test
    void rejectsCoveredTopicWithInheritedGap() {
        ExplorationResult exploration = exploration(List.of(evidence("E2", "raw")), List.of(), false);
        String outlineJson = OUTLINE.replace("COVERED", "PARTIAL")
                .replace(
                        "\"gaps\":[]",
                        """
                        "gaps":[{"subtopicIndex":0,"missingKnowledge":"Update cost"}]""");
        when(chat.call(any(Prompt.class))).thenReturn(response(outlineJson, "stop"), response(REPORT, "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());
        StudyChatBudget budget = new StudyChatBudget();
        ValidationResult validation = validator.validate(PLAN, exploration, generation, budget);
        assertThat(validation.status()).isEqualTo(ValidationResult.Status.INVALID);
        assertThat(budget.takeNodeDiagnostic())
                .isEqualTo(new StudyChatBudget.Violation("COVERAGE_GAP_MISMATCH", "/topics/0/coverage"));
    }

    @Test
    void requiresGapWhenBudgetRemovesAllEvidence() {
        ExplorationResult exploration =
                exploration(List.of(evidence("E2", "x".repeat(25000))), List.of(query(false, "E2")), false);
        String missing =
                """
                {"overview":[],"topics":[{"subtopicIndex":0,"coverage":"MISSING","claims":[]}],
                "relationships":[],"learningOrder":[0],
                "gaps":[{"subtopicIndex":0,"missingKnowledge":"Insufficient injected evidence"}]}""";
        when(chat.call(any(Prompt.class))).thenReturn(response(missing, "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        assertThat(outline.injectedEvidence()).isEmpty();
        assertThat(outline.budgetExcludedCount()).isEqualTo(1);
        assertThat(outline.outline().topics().getFirst().coverage()).isEqualTo(Coverage.MISSING);
    }

    @Test
    void experimentWidensRequestsAndKeepsFailureArtifactsInExecutionOrder() {
        Evidence first = evidence("E2", "a".repeat(16000));
        Evidence second = evidence("E3", "b".repeat(16000));
        ExplorationResult exploration = exploration(List.of(first, second), List.of(query(false, "E2", "E3")), false);
        List<StudyChatBudget.Artifact> artifacts = new java.util.ArrayList<>();
        StudyChatBudget budget = StudyChatBudget.liveExperiment(artifacts::add);
        String invalidReport = REPORT.replace("\"coverage\":\"COVERED\"", "\"coverage\":0");
        when(chat.call(any(Prompt.class))).thenReturn(measured(OUTLINE, 100), measured(invalidReport, 200));

        OutlineResult outline = outliner.outline(PLAN, exploration, budget);
        assertThat(outline.injectedEvidence()).containsExactly(first, second);
        assertThatThrownBy(() -> generator.generate(PLAN, exploration, outline.outline(), budget))
                .hasMessage("INVALID_STUDY_STRUCTURE");
        assertThat(artifacts)
                .extracting(StudyChatBudget.Artifact::kind)
                .containsExactly("request", "response", "request", "response", "diagnostic");
        StudyChatBudget.Request outlining =
                (StudyChatBudget.Request) artifacts.get(0).content();
        assertThat(outlining.requestLimit()).isEqualTo(80000);
        assertThat(outlining.call().maxOutputTokens()).isEqualTo(8192);
        assertThat(outlining.remainingBefore()).isEqualTo(200000);
        StudyChatBudget.Request generating =
                (StudyChatBudget.Request) artifacts.get(2).content();
        assertThat(generating.requestLimit()).isEqualTo(100000);
        assertThat(generating.call().maxOutputTokens()).isEqualTo(12288);
        assertThat(generating.user()).contains(second.content());
        assertThat(generating.excludedEvidenceIds()).isEmpty();
        StudyChatBudget.Response response =
                (StudyChatBudget.Response) artifacts.get(3).content();
        assertThat(response.text()).isEqualTo(invalidReport);
        assertThat(response.usage().tokens()).isEqualTo(200);
        assertThat(response.remainingAfter()).isEqualTo(199700);
        StudyChatBudget.Violation error =
                (StudyChatBudget.Violation) artifacts.get(4).content();
        assertThat(error.path()).isEqualTo("/topics/0/coverage");
    }

    @Test
    void reportsSpecificCitationRuleAfterSavingOutline() {
        ExplorationResult exploration =
                exploration(List.of(evidence("E2", "raw")), List.of(query(false, "E2"), query(true)), true);
        List<StudyChatBudget.Artifact> artifacts = new java.util.ArrayList<>();
        StudyChatBudget budget = StudyChatBudget.liveExperiment(artifacts::add);
        when(chat.call(any(Prompt.class)))
                .thenReturn(response(OUTLINE, "stop"), response(OUTLINE.replace("E2", "E99"), "stop"));

        assertThat(outliner.outline(PLAN, exploration, budget).outline().gaps()).isEmpty();
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration, budget)).hasMessage("INVALID_STUDY_OUTLINE");
        assertThat(artifacts.get(3).kind()).isEqualTo("response");
        assertThat(artifacts.get(4).content())
                .isEqualTo(new StudyChatBudget.Violation("CITATION_NOT_INJECTED", "/overview/0/evidenceIds/0"));
    }

    @Test
    void sharesInjectedEvidenceAcrossTopicsWithoutForcingRetrievalGaps() {
        StudyPlan plan = new StudyPlan(
                "Understand index updates",
                List.of(PLAN.subtopics().getFirst(), new Subtopic("Updates", "Understand updates", List.of("update"))));
        QueryRetrievalResult failed = query(true);
        ExplorationResult exploration = exploration(
                List.of(evidence("E2", "Index lookup and update evidence")),
                List.of(
                        query(false, "E2"),
                        new QueryRetrievalResult("update", List.of(1), List.of(), failed.diagnostics(), 0)),
                true);
        String topics = TOPIC + "," + TOPIC.replace("subtopicIndex\":0", "subtopicIndex\":1");
        String outlineJson =
                """
                {"overview":[%s],"topics":[%s],"relationships":[%s],"learningOrder":[0,1],"gaps":[]}"""
                        .formatted(CLAIM, topics, CLAIM);
        String reportJson = outlineJson.replace("\"relationships\"", "\"details\":[" + topics + "],\"relationships\"");
        when(chat.call(any(Prompt.class))).thenReturn(response(outlineJson, "stop"), response(reportJson, "stop"));

        OutlineResult outlined = outliner.outline(plan, exploration);
        GenerationResult generated = generator.generate(plan, exploration, outlined.outline());
        assertThat(outlined.outline().gaps()).isEmpty();
        assertThat(validator.validate(plan, exploration, generated).status())
                .isEqualTo(ValidationResult.Status.COMPLETE);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chat, times(2)).call(prompts.capture());
        for (Prompt prompt : prompts.getAllValues()) {
            JsonNode input = JsonMapper.builder()
                    .build()
                    .readTree(prompt.getUserMessage().getText());
            assertThat(input.path("requiredGapIndexes").isEmpty()).isTrue();
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "study.replay.v3", matches = "true")
    void revalidatesCompleteSavedV3OutlineWithoutInvokingAChatModel() throws Exception {
        java.nio.file.Path directory = java.nio.file.Path.of(".local/evaluation/wf-04c-live-mysql-transactions-v3");
        JsonMapper json = JsonMapper.builder().build();
        JsonNode request =
                json.readTree(java.nio.file.Files.readString(directory.resolve("study-outlining-v2-request.json")));
        JsonNode response =
                json.readTree(java.nio.file.Files.readString(directory.resolve("study-outlining-v2-response.json")));
        JsonNode trace = json.readTree(java.nio.file.Files.readString(directory.resolve("trace.json")))
                .path("trace");
        JsonNode diagnostic =
                json.readTree(java.nio.file.Files.readString(directory.resolve("study-outlining-v2-diagnostic.json")));
        JsonNode input = json.readTree(request.path("user").asString());
        StudyPlan plan = json.treeToValue(input.path("plan"), StudyPlan.class);
        assertThat(input.path("plan")).isEqualTo(trace.path("planning").path("plan"));

        java.util.Set<String> injected = new java.util.LinkedHashSet<>();
        for (JsonNode item : input.path("evidence"))
            injected.add(item.path("id").asString());
        assertThat(injected).hasSize(41);
        JsonNode outliningNode = trace.path("nodes").path(2);
        // P4.2 的旧归档使用单个 chat 字段，后续归档使用 chatCalls。
        JsonNode outliningCharge =
                outliningNode.has("chatCalls") ? outliningNode.path("chatCalls").path(0) : outliningNode.path("chat");
        assertThat(request.path("injectedEvidenceIds"))
                .isEqualTo(outliningCharge.path("evidenceIds"))
                .isEqualTo(json.valueToTree(injected));
        assertThat(response.path("usage").path("call").path("finishReason").asString())
                .isEqualToIgnoringCase("STOP");

        StudyOutline outline = model.parseOutput(
                response.path("text").asString(), StudyOutline.class, "study-outlining-v2", new StudyChatBudget());
        assertThat(diagnostic.path("path").asString()).isEqualTo("/topics/0/claims/0/evidenceIds/2");
        assertThat(outline.topics().getFirst().claims().getFirst().evidenceIds().get(2))
                .isEqualTo("E6");
        assertThat(outline.topics()).hasSize(6);
        assertThat(StudyCoverage.violation(outline, plan, injected, "/topics")).isNull();
        verify(chat, times(0)).call(any(Prompt.class));
    }

    @Test
    void rejectsInvalidOutlineAssociationsAndUnknownEvidence() {
        ExplorationResult exploration = exploration(List.of(evidence("E2", "raw")), List.of(query(false, "E2")), false);
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(OUTLINE.replace("subtopicIndex\":0", "subtopicIndex\":1"), "stop"),
                        response(OUTLINE.replace("E2", "E99"), "stop"),
                        response(OUTLINE.replace("\"COVERED\"", "0"), "stop"));
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("INVALID_STUDY_OUTLINE");
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("INVALID_STUDY_OUTLINE");
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("INVALID_STUDY_STRUCTURE");
    }

    @Test
    void classifiesModelFailuresWithoutRetry() {
        ExplorationResult exploration = exploration(List.of(), List.of(), false);
        when(chat.call(any(Prompt.class))).thenThrow(new IllegalStateException("secret text"));
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessageStartingWith("MODEL_");
        verify(chat).call(any(Prompt.class));
    }

    @Test
    void planningAndOutliningOmitToolFieldsInHttpRequests() throws Exception {
        String plan =
                """
                {"learningObjective":"Learn indexes","subtopics":[{"title":"Indexes","objective":"Understand lookup","queries":["index"]}]}
                """
                        .strip();
        List<String> replies = List.of(
                plan, plan.substring(0, plan.length() - 1) + ",\"externalQueries\":[\"database index\"]}", OUTLINE);
        JsonMapper json = JsonMapper.builder().build();
        List<JsonNode> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                JsonNode request = json.readTree(exchange.getRequestBody().readAllBytes());
                int position = requests.size();
                requests.add(request);
                boolean hasTools = request.has("tools") || request.has("tool_choice");
                Object body = hasTools
                        ? Map.of("error", Map.of("message", "unexpected tool fields", "code", "invalid_parameter"))
                        : Map.of(
                                "id",
                                "study-stub",
                                "object",
                                "chat.completion",
                                "created",
                                1,
                                "model",
                                "local-stub",
                                "choices",
                                List.of(Map.of(
                                        "index",
                                        0,
                                        "finish_reason",
                                        "stop",
                                        "message",
                                        Map.of("role", "assistant", "content", replies.get(position)))));
                byte[] response = json.writeValueAsBytes(body);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(hasTools ? 400 : 200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            ModelProperties properties = new ModelProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setApiKey("fixture-study-tool-key");
            properties.setChatModel("local-stub");
            OpenAiChatModel configured = new ModelConfiguration().chatModel(properties);
            OpenAiChatModel client = OpenAiChatModel.builder()
                    .options(configured
                            .getOptions()
                            .mutate()
                            .toolCallbacks(List.of(mock(ToolCallback.class)))
                            .toolChoice("auto")
                            .build())
                    .build();
            ObjectProvider<ChatModel> models =
                    new StaticListableBeanFactory(Map.of("chat", client)).getBeanProvider(ChatModel.class);
            StudyPlanner planner = new StudyPlanner(mock(KnowledgeBaseService.class), models);
            planner.prepare(
                    new StudyRequest(1, null, "Indexes", null, StudyExplorationMode.DYNAMIC, StudySourceMode.WEB),
                    StudyChatBudget.dynamic());
            planner.prepare(
                    new StudyRequest(1, 7L, "Indexes", null, StudyExplorationMode.DYNAMIC, StudySourceMode.HYBRID),
                    StudyChatBudget.dynamic());
            new StudyOutliner(new StudySynthesisModel(models))
                    .outline(
                            PLAN,
                            exploration(
                                    List.of(evidence("E2", "Raw index chunk")), List.of(query(false, "E2")), false));

            assertThat(requests).hasSize(3).allSatisfy(request -> {
                assertThat(request.has("tools")).isFalse();
                assertThat(request.has("tool_choice")).isFalse();
            });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void logsHttp400OnceForStudyFailureAndRewriteFallback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] body =
                        """
                        {"error":{"code":"invalid_parameter","message":"unsupported parameter fake-loopback-key Authorization: Bearer fixture-response-token","type":"invalid_request_error"}}
                        """
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("x-request-id", "vendor-400");
                exchange.sendResponseHeaders(400, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        Logger root = (Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
        server.start();
        RequestIdContext.set("local-400");
        try {
            ModelProperties properties = new ModelProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setApiKey("fake-loopback-key");
            properties.setChatModel("local-stub");
            ChatModel client = new ModelConfiguration().chatModel(properties);
            org.springframework.beans.factory.ObjectProvider<ChatModel> provider =
                    new StaticListableBeanFactory(Map.of("chat", client)).getBeanProvider(ChatModel.class);
            StudyOutliner localOutliner = new StudyOutliner(new StudySynthesisModel(provider));
            StudyChatBudget budget =
                    StudyChatBudget.business(false, Duration.ofSeconds(10), new StudyExecutionObserver() {}, 42L);

            assertThatThrownBy(() -> localOutliner.outline(PLAN, exploration(List.of(), List.of(), false), budget))
                    .hasMessage("MODEL_REQUEST_REJECTED")
                    .hasRootCauseInstanceOf(com.openai.errors.BadRequestException.class);
            ChatModel wrappedClient = org.mockito.Mockito.spy(client);
            org.mockito.Mockito.doAnswer(invocation -> {
                        try {
                            return invocation.callRealMethod();
                        } catch (com.openai.errors.BadRequestException failure) {
                            throw new IllegalStateException(
                                    "adapter rejection api_key=fixture-exception-key Authorization: Bearer fixture-exception-token",
                                    failure);
                        }
                    })
                    .when(wrappedClient)
                    .call(any(Prompt.class));
            QueryRewriter.Result rewrite = new QueryRewriter(
                            new StaticListableBeanFactory(Map.of("chat", wrappedClient))
                                    .getBeanProvider(ChatModel.class))
                    .rewrite(
                            "follow-up",
                            List.of(new HistoryTurn(
                                    "history fake-loopback-key Authorization: Bearer fixture-request-token",
                                    "answer")));
            assertThat(rewrite).isEqualTo(new QueryRewriter.Result("follow-up", QueryRewriter.Status.FALLBACK));
            assertThat(requests.get()).isEqualTo(2);

            List<String> diagnostics = logs.list.stream()
                    .filter(event -> event.getLevel() == ch.qos.logback.classic.Level.ERROR)
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();
            assertThat(diagnostics).hasSize(2);
            assertThat(diagnostics.getFirst()).contains("taskId=42", "outlining");
            assertThat(diagnostics.getLast()).contains("RAG_REWRITE");
            assertThat(diagnostics.getLast()).contains("IllegalStateException", "Caused by");
            assertThat(diagnostics).allSatisfy(message -> assertThat(message)
                    .contains(
                            "event=MODEL_FAILURE",
                            "requestId=local-400",
                            "httpStatus=400",
                            "model=local-stub",
                            "BadRequestException",
                            "\n\tat "));
            List<String> wire = logs.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(message -> message.contains("event=MODEL_INPUT") || message.contains("event=MODEL_OUTPUT"))
                    .toList();
            assertThat(wire).hasSize(4);
            assertThat(wire.get(2)).contains("RAG_REWRITE", "model=local-stub");
            assertThat(wire.get(3)).contains("RAG_REWRITE", "httpStatus=400");
            for (int i = 0; i < diagnostics.size(); i++) {
                String callId = diagnostics.get(i).split("callId=")[1].split(" ")[0];
                assertThat(wire.subList(i * 2, i * 2 + 2))
                        .allSatisfy(message -> assertThat(message).contains(callId));
            }
            assertThat(logs.list.stream().map(ILoggingEvent::getFormattedMessage))
                    .allSatisfy(message -> assertThat(message)
                            .doesNotContain(
                                    "fake-loopback-key",
                                    "fixture-request-token",
                                    "fixture-response-token",
                                    "fixture-exception-key",
                                    "fixture-exception-token",
                                    "adapter rejection",
                                    "invalid_parameter",
                                    "unsupported parameter",
                                    "vendor-400",
                                    "history fake",
                                    "max_tokens"));
        } finally {
            RequestIdContext.clear();
            root.detachAppender(logs);
            logs.stop();
            server.stop(0);
        }
    }

    @Test
    void classifiesSdkCallTimeoutAndRetainsSafeDiagnostics() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            try {
                exchange.getRequestBody().readAllBytes();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            ModelProperties properties = new ModelProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setApiKey("fake-loopback-key");
            properties.setChatModel("local-stub");
            properties.setChatTimeoutSeconds(1);
            ChatModel client = new ModelConfiguration().chatModel(properties);
            StudyOutliner localOutliner = new StudyOutliner(new StudySynthesisModel(
                    new StaticListableBeanFactory(Map.of("chat", client)).getBeanProvider(ChatModel.class)));
            StudyChatBudget budget = new StudyChatBudget();

            assertThatThrownBy(() -> localOutliner.outline(PLAN, exploration(List.of(), List.of(), false), budget))
                    .hasMessage("MODEL_TIMEOUT")
                    .hasCauseInstanceOf(com.openai.errors.OpenAIIoException.class);
            StudyChatBudget.Charge charge = budget.charges().getFirst();
            assertThat(charge.source()).isEqualTo(StudyChatBudget.Source.UNKNOWN);
            assertThat(charge.failure().configuredTimeoutMillis()).isEqualTo(1000);
            assertThat(charge.failure().exceptionTypes()).contains(InterruptedIOException.class.getName());
            assertThat(charge.call().elapsedMillis()).isGreaterThanOrEqualTo(900);
            assertThat(requests.get()).isEqualTo(1);
            assertThat(ModelFailures.classify(new InterruptedIOException("interrupted")))
                    .isEqualTo(ModelFailures.Kind.CONNECTION);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void rejectsEmptyAndTruncatedResponsesWithoutRetry() {
        ExplorationResult exploration = exploration(List.of(), List.of(), false);
        when(chat.call(any(Prompt.class))).thenReturn(null, response(OUTLINE, "length"));
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("MODEL_RESPONSE_EMPTY");
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("MODEL_RESPONSE_TRUNCATED");
        verify(chat, times(2)).call(any(Prompt.class));
    }

    private static final String WORKFLOW_PLAN =
            """
            {"learningObjective":"Understand indexes","subtopics":[
            {"title":"Indexes","objective":"Understand lookup","queries":["index","update"]}]}""";
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final KnowledgeBaseService knowledgeBases = mock(KnowledgeBaseService.class);
    private final StudyWorkflowService workflow = new StudyWorkflowService(
            new StudyPlanner(
                    knowledgeBases,
                    new StaticListableBeanFactory(java.util.Map.of("chat", chat)).getBeanProvider(ChatModel.class)),
            new StudyExplorer(knowledgeBases, retrieval, RetrievalStrategy.BM25),
            outliner,
            generator,
            validator);

    @Test
    void runsFiveStagesWithThreeCallsAndOriginalEvidence() {
        search("index", RetrievalStatus.SUCCESS);
        search("update", RetrievalStatus.SUCCESS);
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        measured(WORKFLOW_PLAN, 100),
                        measured(OUTLINE.replace("E2", "E1"), 200),
                        measured(REPORT.replace("E2", "E1"), 300));

        StudyWorkflowResult result = runWorkflow();

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        assertThat(result.report().sources().getFirst().documentId()).isEqualTo(11L);
        assertThat(result.trace().nodes())
                .extracting(StudyWorkflowResult.Node::status)
                .containsExactly("SUCCESS", "SUCCESS", "SUCCESS", "SUCCESS", "COMPLETE");
        assertThat(result.trace().nodes().get(3).chatCalls().getFirst().evidenceIds())
                .containsExactly("E1");
        assertThat(result.trace().nodes())
                .extracting(node -> node.chatCalls().size())
                .containsExactly(1, 0, 1, 1, 0);
        assertThat(result.trace().actualChatTokens()).isEqualTo(600);
        assertThat(result.trace().remainingChatTokens()).isEqualTo(55400);
        assertThat(result.trace().chatCalls()).isEqualTo(3);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chat, times(3)).call(prompts.capture());
        assertThat(prompts.getValue().getUserMessage().getText()).contains("Raw workflow chunk");
    }

    @Test
    void keepsCompletedModelUsageWhenTheExecutionCheckpointStopsPlanning() {
        StudyExecutionObserver observer = new StudyExecutionObserver() {
            private int checks;

            @Override
            public void checkpoint() {
                if (++checks == 3) throw new Stopped("TASK_TIMEOUT");
            }
        };
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100));
        StudyChatBudget budget = StudyChatBudget.business(false, Duration.ofSeconds(180), observer);
        StudyWorkflowResult result = workflow.execute(new StudyRequest(1, 7L, "Indexes", null), budget, observer);

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().actualChatTokens()).isEqualTo(100);
        assertThat(result.trace().nodes().getFirst().error()).isEqualTo("TASK_TIMEOUT");
        assertThat(result.trace().nodes().getFirst().chatCalls()).hasSize(1);
    }

    @Test
    void tracesMultipleExploringChargesWhenNodeFails() {
        StudyChatBudget budget = StudyChatBudget.dynamic();
        StudyExplorer failingExplorer = mock(StudyExplorer.class);
        when(failingExplorer.exploreDynamic(any(StudyRequest.class), any(StudyPlan.class), eq(budget)))
                .thenAnswer(invocation -> {
                    StudyModelCall call = new StudyModelCall("stub", "exploring", null, null, 0, 100, 2048);
                    Prompt prompt = new Prompt("offline exploration");
                    budget.invoke(
                            Stage.EXPLORING,
                            call,
                            List.of(),
                            List.of(),
                            budget.exploringAvailable(),
                            prompt,
                            () -> measured("first", 200));
                    return budget.invoke(
                            Stage.EXPLORING, call, List.of(), List.of(), budget.exploringAvailable(), prompt, () -> {
                                throw new IllegalStateException();
                            });
                });
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100));
        StudyWorkflowService service = new StudyWorkflowService(
                new StudyPlanner(
                        knowledgeBases,
                        new StaticListableBeanFactory(Map.of("chat", chat)).getBeanProvider(ChatModel.class)),
                failingExplorer,
                outliner,
                generator,
                validator);

        StudyWorkflowResult result = service.execute(dynamicRequest(), budget);

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().nodes().get(1).status()).isEqualTo("FAILED");
        assertThat(result.trace().nodes().get(1).chatCalls())
                .containsExactlyElementsOf(budget.charges().subList(1, 3));
        assertThat(result.trace().chatCalls()).isEqualTo(3);
        assertThat(result.trace().actualChatTokens()).isEqualTo(300);
        assertThat(result.trace().unknownChatCalls()).isEqualTo(1);
        assertThat(result.trace().reservedChatTokens()).isEqualTo(2148);
    }

    @Test
    void continuesPartialRetrievalAndRetainsDiagnostics() {
        search("index", RetrievalStatus.SUCCESS);
        search("update", RetrievalStatus.FAILED);
        String gaps = """
                [{"subtopicIndex":0,"missingKnowledge":"Update evidence unavailable"}]""";
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(WORKFLOW_PLAN, "stop"),
                        response(
                                OUTLINE.replace("E2", "E1")
                                        .replace("COVERED", "PARTIAL")
                                        .replace("\"gaps\":[]", "\"gaps\":" + gaps),
                                "stop"),
                        response(
                                REPORT.replace("E2", "E1")
                                        .replace("COVERED", "PARTIAL")
                                        .replace("\"gaps\":[]", "\"gaps\":" + gaps),
                                "stop"));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.PARTIAL);
        assertThat(result.trace().exploration().queries().get(1).diagnostics().error())
                .isEqualTo(RetrievalDiagnostics.Failure.BM25_FAILED);
        assertThat(result.trace().estimatedChatTokens()).isPositive();
        verify(chat, times(3)).call(any(Prompt.class));
    }

    @Test
    void stopsAfterEmptyEvidence() {
        search("index", RetrievalStatus.EMPTY_RESULT);
        search("update", RetrievalStatus.EMPTY_RESULT);
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.report()).isNull();
        assertThat(result.trace().nodes())
                .extracting(StudyWorkflowResult.Node::status)
                .containsExactly("SUCCESS", "EMPTY_RESULT", "SKIPPED", "SKIPPED", "SKIPPED");
        verify(chat).call(any(Prompt.class));
    }

    @Test
    void stopsWhenRemainingBudgetCannotFitAnotherCall() {
        search("index", RetrievalStatus.SUCCESS);
        search("update", RetrievalStatus.SUCCESS);
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 55000));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().remainingChatTokens()).isEqualTo(1000);
        assertThat(result.trace().nodes().get(2).error()).isEqualTo("REQUEST_BUDGET_EXCEEDED");
        assertThat(result.trace().nodes().get(2).chatCalls()).isEmpty();
        verify(chat).call(any(Prompt.class));
    }

    @Test
    void recordsUsageEvenWhenOutlineParsingFails() {
        search("index", RetrievalStatus.SUCCESS);
        search("update", RetrievalStatus.SUCCESS);
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100), measured("invalid", 200));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().planning()).isNotNull();
        assertThat(result.trace().exploration().evidence()).hasSize(1);
        assertThat(result.trace().nodes().get(2).error()).isEqualTo("INVALID_STUDY_STRUCTURE");
        assertThat(result.trace().actualChatTokens()).isEqualTo(300);
        assertThat(result.trace().nodes().get(3).status()).isEqualTo("SKIPPED");
        verify(chat, times(2)).call(any(Prompt.class));
    }

    @Test
    void separatesUnknownConsumptionFromEstimatesWhenCallThrows() {
        when(chat.call(any(Prompt.class))).thenThrow(new IllegalStateException("sensitive provider detail"));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().chatCalls()).isEqualTo(1);
        assertThat(result.trace().unknownChatCalls()).isEqualTo(1);
        assertThat(result.trace().reservedChatTokens()).isGreaterThan(2048);
        assertThat(result.trace().estimatedChatTokens()).isZero();
        assertThat(result.trace().actualChatTokens()).isZero();
        assertThat(result.trace().nodes().getFirst().error()).startsWith("MODEL_");
        assertThat(result.trace().nodes().get(1).status()).isEqualTo("SKIPPED");
        verify(chat).call(any(Prompt.class));
    }

    @Test
    void withholdsGapOnlyReportWhenNoClaimUsesEvidence() {
        search("index", RetrievalStatus.SUCCESS);
        List<Integer> indexes = IntStream.range(0, 6).boxed().toList();
        String subtopics = String.join(
                ",",
                indexes.stream()
                        .map(index ->
                                """
                        {"title":"Topic %d","objective":"Understand lookup","queries":["index"]}"""
                                        .formatted(index))
                        .toList());
        String plan =
                """
                {"learningObjective":"Understand indexes","subtopics":[%s]}""".formatted(subtopics);
        String topics = String.join(
                ",",
                indexes.stream()
                        .map(index ->
                                """
                        {"subtopicIndex":%d,"coverage":"MISSING","claims":[]}"""
                                        .formatted(index))
                        .toList());
        String gaps = String.join(
                ",",
                indexes.stream()
                        .map(index ->
                                """
                        {"subtopicIndex":%d,"missingKnowledge":"Insufficient injected evidence"}"""
                                        .formatted(index))
                        .toList());
        String structure =
                """
                {"overview":[],"topics":[%s],"relationships":[],"learningOrder":%s,"gaps":[%s]}""";
        String outline = structure.formatted(topics, indexes, gaps);
        String report = structure
                .formatted(topics, indexes, "")
                .replace("\"relationships\"", "\"details\":[" + topics + "],\"relationships\"");
        when(chat.call(any(Prompt.class)))
                .thenReturn(measured(plan, 100), measured(outline, 200), measured(report, 300));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(result.report()).isNull();
        assertThat(result.trace().validationStatus()).isEqualTo(ValidationResult.Status.PARTIAL);
    }

    @Test
    void withholdsInvalidReport() {
        search("index", RetrievalStatus.SUCCESS);
        search("update", RetrievalStatus.SUCCESS);
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        measured(WORKFLOW_PLAN, 100),
                        measured(OUTLINE.replace("E2", "E1"), 200),
                        measured(REPORT, 300));
        StudyWorkflowResult result = runWorkflow();
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.report()).isNull();
        assertThat(result.trace().validationStatus()).isEqualTo(ValidationResult.Status.INVALID);
        verify(chat, times(3)).call(any(Prompt.class));
    }

    private final PublishedVersionSnapshotService snapshots = mock(PublishedVersionSnapshotService.class);
    private final PublishedVersionSnapshot snapshot =
            PublishedVersionSnapshot.of(7L, List.of(new PublishedDocument(11L, 12L)));

    @Test
    void dynamicWorkflowUsesOneSnapshotAndCitesToolEvidenceAfterModelFailure() {
        StudyWorkflowService service = dynamicWorkflow();
        sharedSearch("index", RetrievalStatus.EMPTY_RESULT, List.of());
        sharedSearch("update", RetrievalStatus.EMPTY_RESULT, List.of());
        sharedSearch(
                "lookup",
                RetrievalStatus.SUCCESS,
                List.of(new RankedChunk(
                        1L,
                        11L,
                        12L,
                        7L,
                        "Dynamic workflow chunk",
                        0,
                        22,
                        "heading",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        1)));
        when(chat.call(any(Prompt.class)))
                .thenReturn(measured(WORKFLOW_PLAN, 100), toolSearch())
                .thenThrow(new IllegalStateException("offline model failure"))
                .thenReturn(measured(OUTLINE.replace("E2", "E1"), 200), measured(REPORT.replace("E2", "E1"), 300));
        StudyChatBudget budget = StudyChatBudget.dynamic();
        StudyWorkflowResult result = service.execute(dynamicRequest(), budget);

        assertThat(result.status()).isEqualTo(Status.SUCCESS);
        assertThat(result.trace().exploration().snapshotHash()).isEqualTo(snapshot.snapshotHash());
        assertThat(result.trace().exploration().queries())
                .extracting(QueryRetrievalResult::query)
                .containsExactly("index", "update", "lookup");
        assertThat(result.trace().exploration().dynamic().stop()).isEqualTo(Stop.MODEL_FAILURE);
        assertThat(result.trace().exploration().dynamic().addedEvidenceIds()).containsExactly("E1");
        assertThat(result.trace().exploration().dynamic().visibleIds()).containsExactly("E1");
        assertThat(result.trace().dynamicEvidenceFlow().outliningIds()).containsExactly("E1");
        assertThat(result.trace().dynamicEvidenceFlow().generatingIds()).containsExactly("E1");
        assertThat(result.trace().dynamicEvidenceFlow().citedIds()).containsExactly("E1");
        assertThat(result.trace().nodes().get(3).chatCalls().getFirst().evidenceIds())
                .containsExactly("E1");
        assertThat(result.trace().remainingChatTokens())
                .isEqualTo(budget.initialTokens()
                        - budget.charges().stream()
                                .mapToLong(StudyChatBudget.Charge::tokens)
                                .sum());
        assertThat(result.trace().nodes().get(1).chatCalls()).hasSize(2);
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chat, times(5)).call(prompts.capture());
        assertThat(prompts.getAllValues().get(2).getInstructions().getLast())
                .isInstanceOfSatisfying(ToolResponseMessage.class, message -> {
                    assertThat(message.getResponses()).singleElement().satisfies(response -> {
                        assertThat(response.id()).isEqualTo("lookup-1");
                        assertThat(response.responseData()).contains("Dynamic workflow chunk");
                    });
                });
        verify(snapshots, times(4)).requireCurrent(snapshot);
    }

    @Test
    void selectsCompleteInitialEvidenceUnderNormalAndLiveLimits() {
        StudyWorkflowService service = dynamicWorkflow();
        String body = "文".repeat(3800);
        sharedSearch("index", RetrievalStatus.SUCCESS, List.of(initialChunk(1L, body, 1), initialChunk(2L, body, 2)));
        sharedSearch("update", RetrievalStatus.EMPTY_RESULT, List.of());
        List<JsonNode> inputs = new java.util.ArrayList<>();
        JsonMapper json = JsonMapper.builder().build();
        when(chat.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            if (prompt.getUserMessage().getText().contains("initialRetrievals")) {
                inputs.add(json.readTree(prompt.getUserMessage().getText()));
                return measured("done", 10);
            }
            return measured(WORKFLOW_PLAN, 100);
        });

        ExplorationResult normal = service.execute(dynamicRequest(), StudyChatBudget.dynamic())
                .trace()
                .exploration();
        ExplorationResult live = service.execute(dynamicRequest(), StudyChatBudget.liveDynamic())
                .trace()
                .exploration();
        assertThat(inputs).hasSize(2);
        JsonNode normalInput = inputs.getFirst();
        assertThat(normalInput.path("matchedEvidenceCount").asInt()).isEqualTo(2);
        assertThat(normalInput.path("providedEvidenceCount").asInt()).isEqualTo(1);
        assertThat(normalInput.path("providedEvidenceIds")).isEqualTo(json.valueToTree(List.of("E1")));
        assertThat(normalInput.path("notProvidedEvidenceIds")).isEqualTo(json.valueToTree(List.of("E2")));
        assertThat(normalInput.path("initialRetrievals").get(0).path("matchedEvidenceIds"))
                .isEqualTo(json.valueToTree(List.of("E1", "E2")));
        assertThat(normalInput.path("initialRetrievals").get(0).has("evidenceIds"))
                .isFalse();
        assertThat(normalInput.path("evidence")).hasSize(1);
        assertThat(normalInput.path("evidence").get(0).path("content").asString())
                .isEqualTo(body);
        assertThat(inputs.getLast().path("providedEvidenceCount").asInt()).isEqualTo(2);
        assertThat(inputs.getLast().path("notProvidedEvidenceIds").isEmpty()).isTrue();
        assertThat(normal.dynamic().initialInjectedIds()).containsExactly("E1");
        assertThat(normal.dynamic().initialExcludedIds()).containsExactly("E2");
        assertThat(normal.evidence()).extracting(Evidence::id).containsExactly("E1", "E2");
        assertThat(live.dynamic().initialInjectedIds()).containsExactly("E1", "E2");
        assertThat(live.dynamic().initialExcludedIds()).isEmpty();
        assertThat(live.dynamic().visibleIds()).containsExactly("E1", "E2");
    }

    private static RankedChunk initialChunk(long id, String content, int rank) {
        return new RankedChunk(
                id, 11L, 12L, 7L, content, 0, content.length(), "heading", null, null, null, null, null, null, rank);
    }

    @Test
    void dynamicWorkflowSkipsModelAfterFailedInitialRetrieval() {
        StudyWorkflowService service = dynamicWorkflow();
        sharedSearch("index", RetrievalStatus.FAILED, List.of());
        sharedSearch("update", RetrievalStatus.FAILED, List.of());
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100));
        StudyWorkflowResult result = service.execute(dynamicRequest());
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().exploration().dynamic().stop()).isEqualTo(Stop.INITIAL_RETRIEVAL_FAILED);
        verify(chat).call(any(Prompt.class));
    }

    @Test
    void dynamicWorkflowDistinguishesEmptyEvidenceFromModelFailure() {
        StudyWorkflowService service = dynamicWorkflow();
        sharedSearch("index", RetrievalStatus.EMPTY_RESULT, List.of());
        sharedSearch("update", RetrievalStatus.EMPTY_RESULT, List.of());
        when(chat.call(any(Prompt.class)))
                .thenReturn(measured(WORKFLOW_PLAN, 100), measured("empty", 10), measured(WORKFLOW_PLAN, 100))
                .thenThrow(new IllegalStateException("offline model failure"));
        assertThat(service.execute(dynamicRequest()).status()).isEqualTo(Status.INSUFFICIENT_EVIDENCE);
        assertThat(service.execute(dynamicRequest()).status()).isEqualTo(Status.FAILED);
        verify(chat, times(4)).call(any(Prompt.class));
    }

    @Test
    void dynamicWorkflowChecksSnapshotAfterModelFinishes() {
        StudyWorkflowService service = dynamicWorkflow();
        sharedSearch("index", RetrievalStatus.EMPTY_RESULT, List.of());
        sharedSearch("update", RetrievalStatus.EMPTY_RESULT, List.of());
        org.mockito.Mockito.doNothing()
                .doThrow(new PublishedVersionSnapshotService.SnapshotChangedException())
                .when(snapshots)
                .requireCurrent(snapshot);
        when(chat.call(any(Prompt.class))).thenReturn(measured(WORKFLOW_PLAN, 100), measured("empty", 10));
        StudyWorkflowResult result = service.execute(dynamicRequest());
        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.trace().nodes().get(2).status()).isEqualTo("SKIPPED");
        assertThat(result.trace().nodes().get(1).chatCalls()).hasSize(1);
    }

    @Test
    void dynamicWorkflowDoesNotOutlineAfterInterruption() {
        StudyWorkflowService service = dynamicWorkflow();
        sharedSearch("index", RetrievalStatus.SUCCESS, List.of(initialChunk(1L, "Evidence", 1)));
        sharedSearch("update", RetrievalStatus.EMPTY_RESULT, List.of());
        when(chat.call(any(Prompt.class)))
                .thenReturn(measured(WORKFLOW_PLAN, 100))
                .thenAnswer(invocation -> {
                    Thread.currentThread().interrupt();
                    return measured("done", 10);
                });
        try {
            StudyWorkflowResult result = service.execute(dynamicRequest());
            assertThat(result.status()).isEqualTo(Status.FAILED);
            assertThat(result.trace().nodes().get(2).status()).isEqualTo("SKIPPED");
            assertThat(result.trace().nodes().get(1).chatCalls()).hasSize(1);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void defaultsToFixedAndRejectsMismatchedBudgets() {
        StudyRequest fixed = new StudyRequest(1, 7L, "Indexes", "Understand lookup");
        assertThat(fixed.explorationMode()).isEqualTo(StudyExplorationMode.FIXED);
        assertThatThrownBy(() -> workflow.execute(fixed, StudyChatBudget.dynamic()))
                .hasMessage("EXPLORATION_BUDGET_MODE_MISMATCH");
        assertThatThrownBy(() -> workflow.execute(dynamicRequest(), new StudyChatBudget()))
                .hasMessage("EXPLORATION_BUDGET_MODE_MISMATCH");
    }

    StudyWorkflowService executionFixture(
            long baseId, StudyExplorationMode mode, Runnable beforePlanning, RetrievalStatus retrievalStatus) {
        StudyWorkflowService service = mode == StudyExplorationMode.DYNAMIC ? dynamicWorkflow() : workflow;
        List<RankedChunk> chunks = configureFixedSearch(baseId, "index", retrievalStatus);
        configureFixedSearch(baseId, "update", retrievalStatus);
        if (mode == StudyExplorationMode.DYNAMIC) {
            PublishedVersionSnapshot taskSnapshot = PublishedVersionSnapshot.of(baseId, snapshot.documents());
            when(snapshots.read(baseId)).thenReturn(taskSnapshot);
            sharedSearch(taskSnapshot, "index", retrievalStatus, chunks);
            sharedSearch(taskSnapshot, "update", retrievalStatus, chunks);
        }
        when(chat.call(any(Prompt.class)))
                .thenAnswer(invocation -> {
                    beforePlanning.run();
                    return measured(WORKFLOW_PLAN, 100);
                })
                .thenReturn(
                        mode == StudyExplorationMode.DYNAMIC
                                ? measured("done", 100)
                                : measured(OUTLINE.replace("E2", "E1"), 200),
                        mode == StudyExplorationMode.DYNAMIC
                                ? measured(OUTLINE.replace("E2", "E1"), 200)
                                : measured(REPORT.replace("E2", "E1"), 300),
                        measured(REPORT.replace("E2", "E1"), 300));
        return service;
    }

    StudyWorkflowService invalidOutlineFixture(long baseId) {
        StudyWorkflowService service =
                executionFixture(baseId, StudyExplorationMode.FIXED, () -> {}, RetrievalStatus.SUCCESS);
        when(chat.call(any(Prompt.class)))
                .thenReturn(measured(WORKFLOW_PLAN, 100), measured(OUTLINE.replace("E2", "E999"), 200));
        return service;
    }

    private StudyWorkflowService dynamicWorkflow() {
        when(snapshots.read(7L)).thenReturn(snapshot);
        RetrievalStrategy strategy = RetrievalStrategy.BM25;
        StudyKnowledgeTools tools = new StudyKnowledgeTools(
                knowledgeBases, snapshots, retrieval, mock(DocumentQueryService.class), strategy);
        org.springframework.beans.factory.ObjectProvider<ChatModel> models =
                new StaticListableBeanFactory(Map.of("chat", chat)).getBeanProvider(ChatModel.class);
        return new StudyWorkflowService(
                new StudyPlanner(knowledgeBases, models),
                new StudyExplorer(
                        knowledgeBases, retrieval, strategy, snapshots, new StudyDynamicExploration(models, tools)),
                outliner,
                generator,
                validator);
    }

    private static StudyRequest dynamicRequest() {
        return new StudyRequest(1, 7L, "Indexes", "Understand lookup", StudyExplorationMode.DYNAMIC);
    }

    private static ChatResponse toolSearch() {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                .toolCalls(List.of(new ToolCall("lookup-1", "function", "searchKnowledge", "{\"query\":\"lookup\"}")))
                .build())));
    }

    private void sharedSearch(String query, RetrievalStatus status, List<RankedChunk> chunks) {
        sharedSearch(snapshot, query, status, chunks);
    }

    private void sharedSearch(
            PublishedVersionSnapshot snapshot, String query, RetrievalStatus status, List<RankedChunk> chunks) {
        RetrievalStrategy strategy = RetrievalStrategy.BM25;
        RetrievalParameters parameters = RetrievalParameters.defaults();
        when(retrieval.searchWithSnapshot(snapshot.knowledgeBaseId(), query, List.of(strategy), parameters, snapshot))
                .thenReturn(List.of(new RetrievalResult(
                        chunks,
                        new RetrievalDiagnostics(
                                strategy,
                                status == RetrievalStatus.FAILED ? null : strategy,
                                false,
                                status,
                                snapshot.snapshotHash(),
                                parameters,
                                List.of(),
                                status == RetrievalStatus.FAILED ? RetrievalDiagnostics.Failure.BM25_FAILED : null))));
    }

    private StudyWorkflowResult runWorkflow() {
        return workflow.execute(new StudyRequest(1, 7L, "Indexes", "Understand lookup"));
    }

    private void search(String query, RetrievalStatus status) {
        configureFixedSearch(7L, query, status);
    }

    private List<RankedChunk> configureFixedSearch(long baseId, String query, RetrievalStatus status) {
        RetrievalStrategy strategy = RetrievalStrategy.BM25;
        RetrievalParameters parameters = RetrievalParameters.defaults();
        List<RankedChunk> chunks = status == RetrievalStatus.SUCCESS
                ? List.of(new RankedChunk(
                        1L,
                        11L,
                        12L,
                        baseId,
                        "Raw workflow chunk",
                        0,
                        18,
                        "heading",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        1))
                : List.of();
        boolean failed = status == RetrievalStatus.FAILED;
        RetrievalDiagnostics diagnostics = new RetrievalDiagnostics(
                strategy,
                failed ? null : strategy,
                false,
                status,
                "snapshot",
                parameters,
                List.of(),
                failed ? RetrievalDiagnostics.Failure.BM25_FAILED : null);
        when(retrieval.search(baseId, query, List.of(strategy), parameters))
                .thenReturn(List.of(new RetrievalResult(chunks, diagnostics)));
        return chunks;
    }

    private static ChatResponse measured(String text, int tokens) {
        return new ChatResponse(
                List.of(response(text, "stop").getResult()),
                ChatResponseMetadata.builder()
                        .model("workflow-stub")
                        .usage(new DefaultUsage(tokens - 1, 1))
                        .build());
    }

    private static Evidence evidence(String id, String content) {
        return Evidence.local(id, content, new Evidence.LocalMetadata(1L, 7L, 2L, 3L, "heading", 0, content.length()));
    }

    private static QueryRetrievalResult query(boolean failed, String... evidenceIds) {
        RetrievalStrategy strategy = RetrievalStrategy.BM25;
        RetrievalDiagnostics diagnostics = new RetrievalDiagnostics(
                strategy,
                failed ? null : strategy,
                false,
                failed ? RetrievalStatus.FAILED : RetrievalStatus.SUCCESS,
                "snapshot",
                RetrievalParameters.defaults(),
                List.of(),
                failed ? RetrievalDiagnostics.Failure.BM25_FAILED : null);
        return new QueryRetrievalResult(
                "index",
                List.of(0),
                java.util.stream.IntStream.range(0, evidenceIds.length)
                        .mapToObj(index -> new QueryRetrievalResult.Hit(evidenceIds[index], index + 1))
                        .toList(),
                diagnostics,
                0);
    }

    private static ExplorationResult exploration(
            List<Evidence> evidence, List<QueryRetrievalResult> queries, boolean partial) {
        return new ExplorationResult(
                evidence,
                queries,
                "snapshot",
                0,
                partial ? ExplorationResult.Status.PARTIAL : ExplorationResult.Status.SUCCESS);
    }

    private static ChatResponse response(String text, String finish) {
        return new ChatResponse(List.of(new Generation(
                new AssistantMessage(text),
                ChatGenerationMetadata.builder().finishReason(finish).build())));
    }
}
