package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.KnowledgeAssistantApplication;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.service.TurnHistoryService;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.embedding.QueryEmbeddingService;
import com.lnjecit.knowledge.assistant.retrieval.fusion.RrfFusionService;
import com.lnjecit.knowledge.assistant.retrieval.keyword.KeywordRetriever;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.rerank.RerankService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.vector.VectorRetriever;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class P3Query02Tests {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Path ROOT = Path.of("evaluation/p3-query-02");
    private static final Path OUTPUT = Path.of(".local/evaluation/p3-query-02");
    private static final long HISTORICAL_CONVERSATION = 2127608296576913409L;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();

    private record Scenario(
            String id,
            String source,
            long knowledgeBaseId,
            String question,
            List<HistoryTurn> rewriteHistory,
            List<HistoryTurn> generationHistory,
            String expected,
            String forbidden,
            boolean compare) {}

    private record Rewrite(RagTrace.Query query, List<RagTrace.ModelCall> calls) {}

    private record EmbeddingUse(
            String query, String model, Integer inputTokens, Integer totalTokens, long elapsedMillis) {}

    private record Comparison(RagAnswer answer, RagTrace trace, EmbeddingUse embedding) {}

    @Test
    @EnabledIfSystemProperty(named = "p3.query02", matches = "preflight|first|remaining|rag")
    void compare() throws Exception {
        String stage = System.getProperty("p3.query02");
        List<Scenario> scenarios =
                List.of(JSON.readValue(ROOT.resolve("cases.json").toFile(), Scenario[].class));
        assertThat(scenarios.stream().map(Scenario::id))
                .containsExactly("independent", "follow-up", "rag-q04", "topic-switch", "multi-turn");
        Files.createDirectories(OUTPUT);
        SpringApplication app = new SpringApplication(KnowledgeAssistantApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        // 已发布快照和历史只读。延迟初始化避免创建会恢复历史轮次的执行器。
        try (ConfigurableApplicationContext context = app.run(
                "--spring.profiles.active=local",
                "--spring.main.lazy-initialization=true",
                "--spring.flyway.enabled=false",
                "--spring.sql.init.mode=never",
                "--spring.datasource.hikari.read-only=true",
                "--spring.datasource.hikari.connection-init-sql=SET default_transaction_read_only = on",
                "--assistant.worker.enabled=false",
                "--assistant.model.enabled=false",
                "--assistant.rerank.enabled=false",
                "--assistant.elasticsearch.enabled=false")) {
            ModelProperties properties = Binder.get(context.getEnvironment())
                    .bind("assistant.model", ModelProperties.class)
                    .get();
            assertThat(properties.getBaseUrl()).isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1");
            assertThat(properties.getChatModel()).isEqualTo("qwen-plus");
            assertThat(properties.getEmbeddingModel()).isEqualTo("text-embedding-v4");
            assertThat(properties.getDimensions()).isEqualTo(1024);

            OpenAiChatModel chat = new ModelConfiguration().chatModel(properties);
            OpenAiEmbeddingModel embedding = new ModelConfiguration().embeddingModel(properties);
            assertThat(chat.getOptions().getMaxRetries()).isZero();
            assertThat(embedding.getOptions().getMaxRetries()).isZero();
            assertThat(PARAMETERS.finalTopK()).isEqualTo(5);

            Scenario q04 = scenarios.get(2);
            verifyHistoricalHistory(context, q04);
            for (Scenario scenario :
                    scenarios.stream().filter(Scenario::compare).toList()) {
                assertThat(context.getBean(PublishedVersionSnapshotService.class)
                                .read(scenario.knowledgeBaseId())
                                .snapshotHash())
                        .isEqualTo(snapshot(scenario));
            }

            switch (stage) {
                case "preflight" -> checkRewrite(scenarios.getFirst(), null);
                case "first" -> {
                    readRewrite(scenarios.getFirst());
                    checkRewrite(scenarios.get(1), chat);
                }
                case "remaining" -> {
                    readRewrite(scenarios.get(1));
                    for (Scenario scenario : scenarios.subList(2, 5)) checkRewrite(scenario, chat);
                }
                case "rag" -> {
                    for (Scenario scenario : scenarios) readRewrite(scenario);
                    for (Scenario scenario :
                            scenarios.stream().filter(Scenario::compare).toList()) {
                        runComparison(context, scenario, false, chat, embedding);
                        runComparison(context, scenario, true, chat, embedding);
                    }
                }
                default -> throw new IllegalArgumentException("Unrecognized stage");
            }
        }
    }

    private static String snapshot(Scenario scenario) throws IOException {
        return "topic-switch".equals(scenario.id())
                ? JSON.readTree(Path.of("evaluation/p3-ret-05/published-snapshots.json")
                                .toFile())
                        .path(Long.toString(scenario.knowledgeBaseId()))
                        .path("snapshotHash")
                        .asString()
                : "72066f15a7f3b6ab8f70da01c3ed37097754da3a59c73ed93f40a96db91e0531";
    }

    private static void verifyHistoricalHistory(ConfigurableApplicationContext context, Scenario scenario) {
        JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
        assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class))
                .isEqualTo("on");
        UUID turn = jdbc.queryForObject(
                """
                SELECT turn_id FROM chat_message
                WHERE conversation_id = ? AND role = 'USER' AND content = ?
                """,
                UUID.class,
                HISTORICAL_CONVERSATION,
                scenario.question());
        TurnHistoryService history = context.getBean(TurnHistoryService.class);
        assertThat(history.selectForRewrite(HISTORICAL_CONVERSATION, turn)).isEqualTo(scenario.rewriteHistory());
        assertThat(history.select(HISTORICAL_CONVERSATION, turn)).isEqualTo(scenario.generationHistory());
        JsonNode oldTrace = JSON.readTree(jdbc.queryForObject(
                """
                SELECT r.trace::text FROM rag_trace r JOIN chat_message m ON m.id = r.assistant_message_id
                WHERE m.conversation_id = ? AND m.turn_id = ?
                """,
                String.class,
                HISTORICAL_CONVERSATION,
                turn));
        assertThat(oldTrace.path("query").path("rewriteStatus").asString()).isEqualTo("SKIPPED");
        assertThat(oldTrace.path("query").path("effective").asString()).isEqualTo(scenario.question());
    }

    private static void checkRewrite(Scenario scenario, OpenAiChatModel chat) throws IOException {
        boolean independent = scenario.rewriteHistory().isEmpty();
        RetrievalService stopAtRetrieval = mock(RetrievalService.class);
        AtomicReference<String> observedQuery = new AtomicReference<>();
        when(stopAtRetrieval.search(any(), any(), any(), any(), any())).thenAnswer(call -> {
            observedQuery.set(call.getArgument(1));
            throw new StopAfterQuery();
        });

        ChatModel model = independent ? mock(ChatModel.class) : guardedChat(chat, "rewrite-" + scenario.id());
        RagService rag = rag(stopAtRetrieval, model, mock(ChatModel.class), true);
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        try {
            run(rag, scenario, captured);
            throw new IllegalStateException("Query-only experiment reached generation");
        } catch (StopAfterQuery expected) {
            // 检索入口停止，在线额度只计 Query 阶段的实际请求。
        }
        RagTrace trace = captured.get();
        Rewrite rewrite = new Rewrite(trace.query(), trace.modelCalls());
        write("rewrite-" + scenario.id(), rewrite);
        assertThat(observedQuery.get()).isEqualTo(rewrite.query().effective());
        assertThat(trace.captureFailures()).isEmpty();
        if (independent) {
            assertThat(rewrite.query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.EMPTY_HISTORY);
            assertThat(rewrite.query().rewriteStatus()).isEqualTo(QueryRewriter.Status.SKIPPED);
            assertThat(rewrite.query().effective()).isEqualTo(scenario.question());
            assertThat(rewrite.calls()).isEmpty();
        } else {
            assertThat(rewrite.query().rewriteStatus())
                    .isIn(QueryRewriter.Status.REWRITTEN, QueryRewriter.Status.UNCHANGED);
            assertThat(rewrite.calls()).singleElement().satisfies(call -> {
                assertThat(call.phase()).isEqualTo(RagTrace.Phase.QUERY);
                assertThat(call.promptVersion()).isEqualTo("query-rewrite-v1");
                assertThat(call.injectedHistory())
                        .isEqualTo(scenario.rewriteHistory().size());
                assertPayload(call, scenario.question(), scenario.rewriteHistory());
                assertThat(call.responses()).singleElement().satisfies(response -> assertThat(response.truncated())
                        .isFalse());
                assertThat(call.usage()).isNotNull();
            });
        }
    }

    private static void runComparison(
            ConfigurableApplicationContext context,
            Scenario scenario,
            boolean enabled,
            OpenAiChatModel chat,
            OpenAiEmbeddingModel embedding)
            throws IOException {
        String key = scenario.id() + (enabled ? "-on" : "-off");
        Rewrite prior = readRewrite(scenario);
        assertThat(prior.query().rewriteStatus()).isIn(QueryRewriter.Status.REWRITTEN, QueryRewriter.Status.UNCHANGED);
        String expectedQuery = enabled ? prior.query().effective() : scenario.question();
        AtomicReference<EmbeddingUse> embeddingUse = new AtomicReference<>();
        OpenAiEmbeddingModel recordedEmbedding = spy(embedding);
        doAnswer(call -> {
                    reserve("embedding-" + key);
                    EmbeddingRequest request = call.getArgument(0);
                    assertThat(request.getInstructions()).containsExactly(expectedQuery);
                    long started = System.nanoTime();
                    EmbeddingResponse response = (EmbeddingResponse) call.callRealMethod();
                    var usage = response.getMetadata().getUsage();
                    embeddingUse.set(new EmbeddingUse(
                            expectedQuery,
                            response.getMetadata().getModel(),
                            usage == null ? null : usage.getPromptTokens(),
                            usage == null ? null : usage.getTotalTokens(),
                            (System.nanoTime() - started) / 1_000_000));
                    return response;
                })
                .when(recordedEmbedding)
                .call(any(EmbeddingRequest.class));

        RetrievalService retrieval = new RetrievalService(
                context.getBean(PublishedVersionSnapshotService.class),
                provider(
                        QueryEmbeddingService.class,
                        new QueryEmbeddingService(new SharedEmbeddingService(recordedEmbedding))),
                context.getBean(VectorRetriever.class),
                context.getBeanProvider(KeywordRetriever.class),
                context.getBean(RrfFusionService.class),
                context.getBean(RerankService.class));

        ChatModel replay = mock(ChatModel.class);
        if (enabled) {
            RagTrace.ModelCall liveCall = prior.calls().getFirst();
            when(replay.call(any(Prompt.class))).thenAnswer(call -> {
                Prompt prompt = call.getArgument(0);
                assertThat(prompt.getInstructions().stream().map(message -> message.getText()))
                        .containsExactlyElementsOf(liveCall.messages().stream()
                                .map(message -> message.content().value())
                                .toList());
                return new ChatResponse(List.of(new Generation(
                        new AssistantMessage(liveCall.responses().getFirst().value()))));
            });
        }
        RagService rag = rag(retrieval, replay, guardedChat(chat, "answer-" + key), enabled);
        AtomicReference<RagTrace> captured = new AtomicReference<>();
        RagAnswer answer = run(rag, scenario, captured);
        RagTrace trace = captured.get();
        write(key, new Comparison(answer, trace, embeddingUse.get()));
        assertThat(trace.captureFailures()).isEmpty();
        assertThat(trace.query().effective()).isEqualTo(expectedQuery);
        if (enabled)
            assertThat(trace.query().rewriteStatus()).isEqualTo(prior.query().rewriteStatus());
        else assertThat(trace.query().skipReason()).isEqualTo(RagTrace.RewriteSkipReason.DISABLED);
        assertThat(trace.retrieval().diagnostics().snapshotHash()).isEqualTo(snapshot(scenario));
        assertThat(trace.retrieval().diagnostics().actualStrategy()).isEqualTo(RetrievalStrategy.VECTOR);
        assertThat(trace.context().tokenBudget()).isEqualTo(4000);
        assertThat(embeddingUse.get()).isNotNull();
        assertThat(trace.modelCalls().stream().filter(call -> call.phase() == RagTrace.Phase.GENERATION))
                .singleElement()
                .satisfies(call -> assertPayload(call, scenario.question(), scenario.generationHistory()));
    }

    private static void assertPayload(RagTrace.ModelCall call, String question, List<HistoryTurn> history) {
        assertThat(call.messages())
                .allSatisfy(message -> assertThat(message.content().truncated()).isFalse());
        JsonNode user = JSON.readTree(call.messages().getLast().content().value());
        assertThat(user.path("question").asString()).isEqualTo(question);
        if (!history.isEmpty()) assertThat(user.path("history")).isEqualTo(JSON.valueToTree(history));
        else assertThat(user.path("history").size()).isZero();
        assertThat(user.path("memory").size()).isZero();
    }

    private static RagAnswer run(RagService rag, Scenario scenario, AtomicReference<RagTrace> captured) {
        return rag.answer(
                scenario.knowledgeBaseId(),
                scenario.question(),
                RetrievalStrategy.VECTOR,
                PARAMETERS,
                scenario.rewriteHistory(),
                scenario.generationHistory(),
                List.of(),
                RagTrace.Mode.DETAILED,
                captured::set);
    }

    private static RagService rag(RetrievalService retrieval, ChatModel query, ChatModel answer, boolean enabled) {
        ContextProperties properties = new ContextProperties();
        properties.setEstimatedTokenBudget(4000);
        return new RagService(
                retrieval,
                new ContextBuilder(properties),
                new AnswerGenerator(provider(ChatModel.class, answer)),
                new QueryRewriter(provider(ChatModel.class, query)),
                enabled,
                RetrievalStrategy.VECTOR);
    }

    private static <T> ObjectProvider<T> provider(Class<T> type, T instance) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("experiment", instance);
        return factory.getBeanProvider(type);
    }

    private static ChatModel guardedChat(OpenAiChatModel model, String key) {
        OpenAiChatModel guarded = spy(model);
        doAnswer(call -> {
                    reserve(key);
                    return call.callRealMethod();
                })
                .when(guarded)
                .call(any(Prompt.class));
        return guarded;
    }

    private static void reserve(String key) throws IOException {
        // 在发请求前占用单次配额，含连接失败的尝试；重跑也不能重复发起。
        Files.createFile(OUTPUT.resolve(key + ".attempt"));
    }

    private static Rewrite readRewrite(Scenario scenario) {
        return JSON.readValue(
                OUTPUT.resolve("rewrite-" + scenario.id() + ".json").toFile(), Rewrite.class);
    }

    private static void write(String key, Object value) throws IOException {
        JSON.writerWithDefaultPrettyPrinter()
                .writeValue(OUTPUT.resolve(key + ".json").toFile(), value);
    }

    private static class StopAfterQuery extends RuntimeException {}
}
