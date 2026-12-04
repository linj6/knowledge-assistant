package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.study.generating.StudyReportGenerator;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Coverage;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.Subtopic;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult;
import com.lnjecit.knowledge.assistant.study.outlining.StudyOutliner;
import com.lnjecit.knowledge.assistant.study.validating.StudyReportValidator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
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
                .isEqualTo(ValidationResult.Status.INVALID);
        GenerationResult withGap = generator.generate(PLAN, exploration, outline.outline());
        assertThat(validator.validate(PLAN, exploration, withGap).status()).isEqualTo(ValidationResult.Status.PARTIAL);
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
                        response(
                                REPORT.replace("COVERED", "PARTIAL").replace("\"gaps\":[]", "\"gaps\":" + gaps),
                                "stop"));
        OutlineResult outline = outliner.outline(PLAN, exploration);
        GenerationResult generation = generator.generate(PLAN, exploration, outline.outline());
        assertThat(outline.outline().gaps()).hasSize(1);
        assertThat(validator.validate(PLAN, exploration, generation).status())
                .isEqualTo(ValidationResult.Status.PARTIAL);
    }

    @Test
    void requiresGapWhenBudgetRemovesAnEntireQuery() {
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
    void rejectsEmptyAndTruncatedResponsesWithoutRetry() {
        ExplorationResult exploration = exploration(List.of(), List.of(), false);
        when(chat.call(any(Prompt.class))).thenReturn(null, response(OUTLINE, "length"));
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("MODEL_RESPONSE_EMPTY");
        assertThatThrownBy(() -> outliner.outline(PLAN, exploration)).hasMessage("MODEL_RESPONSE_TRUNCATED");
        verify(chat, times(2)).call(any(Prompt.class));
    }

    private static Evidence evidence(String id, String content) {
        return new Evidence(
                id, Evidence.Source.LOCAL_KNOWLEDGE, 1L, 7L, 2L, 3L, "heading", 0, content.length(), content);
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
