package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.rag.validation.CitationValidator;
import com.lnjecit.knowledge.assistant.rag.validation.StructuredOutputParser;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.JsonNode;

class P3Ctx01Tests {
    private static final Path EVAL = Path.of("target/evaluation");
    private static final Path OUT = EVAL.resolve("p3-ctx-01b");
    private static final Path DESIGN = Path.of("evaluation/p3-ctx-01a");
    private static final List<String> IDS = List.of(
            "P3-MYSQL-06", "P3-MYSQL-04", "P3-MYSQL-05", "P3-MYSQL-09", "SPRING-01", "SPRING-02", "JAVA-01", "JAVA-02");

    @Test
    @EnabledIfSystemProperty(named = "p3.ctx01", matches = "preflight|first|remaining")
    void compareFrozenAnswers() throws Exception {
        String mode = System.getProperty("p3.ctx01");
        String candidate = Files.readString(DESIGN.resolve("rag-answer-v1-ctx-01a.txt"))
                .replace("Prompt-Version: rag-answer-v1-ctx-01a", "Prompt-Version: rag-answer-v1");
        Path resource = Path.of(getClass()
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .resolve("prompts/rag-answer-v1.txt");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, candidate, StandardOpenOption.CREATE_NEW);
        try {
            run(mode, candidate);
        } finally {
            Files.delete(resource);
        }
    }

    private void run(String mode, String candidate) throws Exception {
        boolean offline = mode.equals("preflight");
        StandardEnvironment env = new StandardEnvironment();
        env.setActiveProfiles("local");
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        ModelProperties properties =
                Binder.get(env).bind("assistant.model", ModelProperties.class).get();
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", properties.getBaseUrl());
        assertEquals("qwen-plus", properties.getChatModel());
        if (offline) properties.setApiKey("offline-model-stub");
        OpenAiChatModel configured = new ModelConfiguration().chatModel(properties);
        var json = LiveEvaluationRunner.JSON;
        var inputs = P3Ret01Tests.loadInputs(P3Ret01Tests.read(Path.of("evaluation/p3-baseline-01b/results.json")));
        var index = Files.readAllLines(DESIGN.resolve("frozen-inputs.md"));
        var budget = new ContextProperties();
        budget.setEstimatedTokenBudget(4000);
        budget.setMaxCharacters(16000);
        Files.createDirectories(OUT);
        if (!offline) assertTrue(Files.isRegularFile(OUT.resolve("preflight.ok")));
        if (mode.equals("remaining")) assertTrue(Files.isRegularFile(OUT.resolve("pilot.ok")));
        for (String id : IDS) {
            boolean pilot = id.equals(IDS.getFirst());
            if ((mode.equals("first") && !pilot) || (mode.equals("remaining") && pilot)) continue;
            boolean mysql = id.startsWith("P3-");
            String relative = (mysql ? "p3-ret-03/" : "p3-ret-05/") + id + "-B.json";
            JsonNode archived = P3Ret01Tests.read(EVAL.resolve(relative));
            JsonNode original;
            RetrievalResult retrieval;
            if (mysql) {
                var input = inputs.stream()
                        .filter(row -> row.question().questionId().equals(id))
                        .findFirst()
                        .orElseThrow();
                var ranked = P3BaselineRunner.replay(
                        input.trace(),
                        input.chunks(),
                        RetrievalStrategy.VECTOR,
                        new RetrievalParameters(20, 20, 60, 20, 5));
                retrieval =
                        new RetrievalResult(ranked, input.trace().retrieval().diagnostics());
                original = archived.path("request");
            } else {
                retrieval = json.treeToValue(archived.path("execution").path("retrieval"), RetrievalResult.class);
                original = archived.path("execution")
                        .path("trace")
                        .path("modelCalls")
                        .valueStream()
                        .filter(call -> call.path("phase").asText().equals("GENERATION"))
                        .findFirst()
                        .orElseThrow();
            }
            AssembledContext context = new ContextBuilder(budget).build(retrieval.chunks());
            String user = original.path("messages")
                    .get(1)
                    .path("content")
                    .path("value")
                    .asText();
            String sha = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(user.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            assertTrue(index.stream().anyMatch(line -> line.contains(relative) && line.contains(sha)));
            JsonNode payload = json.readTree(user);
            assertEquals(2, payload.size());
            assertEquals(payload.path("evidence"), json.readTree(context.contextText()));
            JsonNode response = original.path("responses").get(0);
            if (response.has("content")) response = response.path("content");
            assertFalse(response.path("truncated").asBoolean());
            String originalText = response.path("value").asText();

            OpenAiChatModel model = configured;
            if (offline) {
                model = mock(OpenAiChatModel.class);
                when(model.getOptions()).thenReturn(configured.getOptions());
                when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
                    assertRequest(invocation.getArgument(0), candidate, user, original);
                    return new ChatResponse(List.of(new Generation(new AssistantMessage(originalText))));
                });
            }
            var beans = new DefaultListableBeanFactory();
            beans.registerSingleton("chatModel", model);
            var generator = new AnswerGenerator(beans.getBeanProvider(ChatModel.class));
            String question = payload.path("question").asText();
            assertRequest(generator.prompt(question, context, model), candidate, user, original);
            if (!offline) Files.createFile(OUT.resolve(id + ".attempt"));
            var capture = new RagTraceCapture(RagTrace.Mode.DETAILED);
            long started = System.nanoTime();
            var raw = generator.generate(question, context, List.of(), List.of(), capture);
            var call = capture.snapshot(null, null, started).modelCalls().getFirst();
            var record = json.createObjectNode();
            record.put("inputSha256", sha);
            record.set("request", json.valueToTree(call));
            record.set("generation", json.valueToTree(raw));
            if (!offline) json.writeValue(OUT.resolve(id + ".json").toFile(), record);
            assertEquals(candidate, call.messages().getFirst().content().value());
            assertEquals(user, call.messages().getLast().content().value());
            assertTrue(call.messages().stream()
                    .noneMatch(message -> message.content().truncated()));
            assertEquals(0, call.injectedHistory());
            assertTrue(call.injectedMemoryIds().isEmpty());
            var parsed = new StructuredOutputParser().parse(raw);
            var citations = new CitationValidator()
                    .validate(parsed, context.selectedEvidence().getFirst().knowledgeBaseId(), context, retrieval);
            if (offline) {
                assertEquals(originalText, raw.rawText());
                verify(model).call(any(Prompt.class));
            } else {
                assertNotNull(raw.usage());
                record.set("answer", json.valueToTree(parsed));
                record.set("citations", json.valueToTree(citations));
                record.put("citationValidated", true);
                json.writeValue(OUT.resolve(id + ".json").toFile(), record);
            }
            System.out.println(mode + " " + id + " validated");
        }
        if (offline) Files.writeString(OUT.resolve("preflight.ok"), "");
        if (mode.equals("first")) Files.createFile(OUT.resolve("pilot.ok"));
    }

    private void assertRequest(Prompt prompt, String candidate, String user, JsonNode original) {
        assertEquals(2, prompt.getInstructions().size());
        assertEquals(candidate, prompt.getInstructions().getFirst().getText());
        assertEquals(user, prompt.getInstructions().getLast().getText());
        var options = (OpenAiChatOptions) prompt.getOptions();
        assertEquals(original.path("model").asText(), options.getModel());
        assertEquals(0.1, options.getTemperature());
        assertEquals(0, options.getMaxRetries());
        assertEquals(original.path("outputReserve").asInt(), options.getMaxTokens());
        assertEquals(original.path("requestBudget").asInt(), AnswerGenerator.REQUEST_BUDGET);
    }
}
