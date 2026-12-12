package com.lnjecit.knowledge.assistant.study.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StudyPlannerTests {
    private static final String SUBTOPIC =
            """
            {"title":"Basics","objective":"Learn Redis","queries":[" Redis  Cache ","ＲＥＤＩＳ cache","Redis TTL"]}""";
    private static final String PLAN = planWithTopics(SUBTOPIC);
    private static final StudyRequest REQUEST = new StudyRequest(10L, 20L, "Redis", null);

    private final ChatModel model = mock(ChatModel.class);
    private final KnowledgeBaseService knowledgeBases = mock(KnowledgeBaseService.class);
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final StudyPlanner planner = new StudyPlanner(knowledgeBases, beans.getBeanProvider(ChatModel.class));

    @Test
    void sendsOneRequestAndRecordsMetadata() {
        beans.addBean("model", model);
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            assertThat(prompt.getInstructions().getFirst().getText()).startsWith("Prompt-Version: study-planning-v1");
            JsonNode input = JsonMapper.builder()
                    .build()
                    .readTree(prompt.getInstructions().getLast().getText());
            assertThat(input.propertyNames()).containsExactlyInAnyOrder("topic", "learningGoal");
            assertThat(input.get("topic").asString()).isEqualTo("Redis");
            assertThat(input.get("learningGoal").isNull()).isTrue();
            assertThat(prompt.getOptions().getMaxTokens()).isEqualTo(2048);
            assertThat(prompt.getOptions().getTemperature()).isEqualTo(0.1);
            return response(planWithTopics(SUBTOPIC + "," + SUBTOPIC.replace("Basics", "Advanced")), "stop", true);
        });

        PlanningResult result = planner.plan(REQUEST);
        assertThat(result.plan().learningObjective()).isEqualTo("Learn caching");
        assertThat(result.plan().subtopics()).extracting(topic -> topic.title()).containsExactly("Basics", "Advanced");
        assertThat(result.plan().subtopics().getFirst().queries()).containsExactly("Redis  Cache", "Redis TTL");
        assertThat(result.modelName()).isEqualTo("stub-model");
        assertThat(result.promptVersion()).isEqualTo("study-planning-v1");
        assertThat(result.usage()).isEqualTo(new TokenUsage(7, 3, 10));
        assertThat(result.finishReason()).isEqualTo("stop");
        assertThat(result.elapsedMillis()).isNotNegative();
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(knowledgeBases, model);
        order.verify(knowledgeBases).requireOwned(20L, 10L);
        order.verify(model).call(any(Prompt.class));
        org.mockito.Mockito.verifyNoMoreInteractions(model);
    }

    @Test
    void inheritsOpenAiProviderOptionsAndDisablesRetries() {
        OpenAiChatModel openAi = mock(OpenAiChatModel.class);
        OpenAiChatOptions defaults = OpenAiChatOptions.builder()
                .model("configured-model")
                .baseUrl("https://example.invalid")
                .timeout(Duration.ofSeconds(17))
                .maxRetries(3)
                .maxTokens(128)
                .build();
        when(openAi.getOptions()).thenReturn(defaults);
        beans.addBean("model", openAi);
        when(openAi.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            OpenAiChatOptions options = (OpenAiChatOptions) prompt.getOptions();
            assertThat(options.getBaseUrl()).isEqualTo(defaults.getBaseUrl());
            assertThat(options.getTimeout()).isEqualTo(defaults.getTimeout());
            assertThat(options.getMaxRetries()).isZero();
            assertThat(options.getMaxTokens()).isEqualTo(2048);
            assertThat(options.getTemperature()).isEqualTo(0.1);
            assertThat(prompt.getInstructions().getLast().getText()).contains("Learn TTL");
            return response(PLAN, "stop", false);
        });
        PlanningResult result = planner.plan(new StudyRequest(10L, 20L, "Redis", "Learn TTL"));
        assertThat(result.modelName()).isEqualTo("configured-model");
        assertThat(defaults.getMaxRetries()).isEqualTo(3);
        org.mockito.Mockito.verify(openAi).call(any(Prompt.class));
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsInvalidInputBeforeOwnershipOrModel(StudyRequest request) {
        beans.addBean("model", model);
        assertThatThrownBy(() -> planner.plan(request)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(knowledgeBases, model);
    }

    static Stream<StudyRequest> invalidRequests() {
        return Stream.of(
                null,
                new StudyRequest(0L, 20L, "Redis", null),
                new StudyRequest(10L, null, "Redis", null),
                new StudyRequest(10L, 20L, " ", null),
                new StudyRequest(10L, 20L, "\u00A0", null),
                new StudyRequest(10L, 20L, "a".repeat(201), null),
                new StudyRequest(10L, 20L, "Redis", " "),
                new StudyRequest(10L, 20L, "Redis", "\u00A0"),
                new StudyRequest(10L, 20L, "Redis", "a".repeat(1001)));
    }

    @Test
    void rejectsUnownedKnowledgeBaseBeforeModel() {
        beans.addBean("model", model);
        IllegalArgumentException denied = new IllegalArgumentException("not owned");
        doThrow(denied).when(knowledgeBases).requireOwned(20L, 10L);
        assertThatThrownBy(() -> planner.plan(REQUEST)).isSameAs(denied);
        verifyNoInteractions(model);
    }

    @Test
    void rejectsSerializedInputOverBudget() {
        beans.addBean("model", model);
        assertError(
                new StudyRequest(10L, 20L, "Redis", String.valueOf((char) 1).repeat(1000)), "REQUEST_BUDGET_EXCEEDED");
        verifyNoInteractions(model);
    }

    @ParameterizedTest
    @MethodSource("invalidPlans")
    void rejectsInvalidPlanWithoutRetry(String text) {
        beans.addBean("model", model);
        when(model.call(any(Prompt.class))).thenReturn(response(text, "stop", false));
        assertError(REQUEST, "INVALID_PLAN");
        org.mockito.Mockito.verify(model).call(any(Prompt.class));
    }

    static Stream<String> invalidPlans() {
        return Stream.of(
                "{",
                PLAN + " {}",
                PLAN.replace("\"Learn caching\"", "123"),
                PLAN.replace("\"Learn caching\"", "\" \""),
                PLAN.replace("\"Learn caching\"", "\"\u00A0\""),
                PLAN.replace("\"Basics\"", "null"),
                PLAN.replace("\"Learn Redis\"", "\"\""),
                PLAN.replace("\"Redis TTL\"", "true"),
                PLAN.replace("\"Redis TTL\"", "\" " + "a".repeat(200) + "\""),
                PLAN.replace("\"Redis TTL\"", "\"Redis TTL\",\"fourth\""),
                planWithTopics(SUBTOPIC.replace("[\" Redis  Cache \",\"ＲＥＤＩＳ cache\",\"Redis TTL\"]", "[]")),
                planWithTopics(""),
                planWithTopics(String.join(",", java.util.Collections.nCopies(7, SUBTOPIC))),
                PLAN.replace("\"title\":", "\"extra\":\"unexpected\",\"title\":"),
                PLAN.replace("\"title\":", "\"title\":\"duplicate\",\"title\":"));
    }

    @Test
    void failsWhenModelIsMissing() {
        assertError(REQUEST, "MODEL_NOT_CONFIGURED");
    }

    @Test
    void classifiesProviderExceptionWithoutLeakingItsMessageOrRetrying() {
        beans.addBean("model", model);
        when(model.call(any(Prompt.class)))
                .thenThrow(new IllegalStateException(
                        "sensitive", new java.net.SocketTimeoutException("sensitive timeout")));
        assertThatThrownBy(() -> planner.plan(REQUEST))
                .hasMessage("MODEL_TIMEOUT")
                .hasRootCauseInstanceOf(java.net.SocketTimeoutException.class);
        org.mockito.Mockito.verify(model).call(any(Prompt.class));
    }

    @Test
    void rejectsEmptyAndTruncatedResponses() {
        beans.addBean("model", model);
        when(model.call(any(Prompt.class)))
                .thenReturn(null, response(" ", "stop", false), response(PLAN, "length", false));
        assertError(REQUEST, "MODEL_RESPONSE_EMPTY");
        assertError(REQUEST, "MODEL_RESPONSE_EMPTY");
        assertError(REQUEST, "MODEL_RESPONSE_TRUNCATED");
        org.mockito.Mockito.verify(model, org.mockito.Mockito.times(3)).call(any(Prompt.class));
    }

    @Test
    void leavesMissingUsageAbsent() {
        beans.addBean("model", model);
        when(model.call(any(Prompt.class))).thenReturn(response(PLAN, "stop", false));
        assertThat(planner.plan(REQUEST).usage()).isNull();
    }

    private void assertError(StudyRequest request, String error) {
        assertThatThrownBy(() -> planner.plan(request))
                .isInstanceOf(StudyPlanner.PlanningException.class)
                .hasMessage(error)
                .hasNoCause();
    }

    private static String planWithTopics(String topics) {
        return "{\"learningObjective\":\"Learn caching\",\"subtopics\":[" + topics + "]}";
    }

    private static ChatResponse response(String text, String finish, boolean withUsage) {
        Generation generation = new Generation(
                new AssistantMessage(text),
                ChatGenerationMetadata.builder().finishReason(finish).build());
        return withUsage
                ? new ChatResponse(
                        List.of(generation),
                        ChatResponseMetadata.builder()
                                .model("stub-model")
                                .usage(new DefaultUsage(7, 3))
                                .build())
                : new ChatResponse(List.of(generation));
    }
}
