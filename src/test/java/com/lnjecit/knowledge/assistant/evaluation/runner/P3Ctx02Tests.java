package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.infrastructure.logging.CredentialEnvironmentPostProcessor;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
import tools.jackson.databind.json.JsonMapper;

class P3Ctx02Tests {
    private static final Path DESIGN = Path.of("evaluation/p3-ctx-02");
    private static final Path OUT = Path.of(".local/evaluation/p3-ctx-02");
    private static final JsonMapper JSON = LiveEvaluationRunner.JSON;
    private static final String PILOT = "PART-REDIS";

    @Test
    @EnabledIfSystemProperty(named = "p3.ctx02", matches = "preflight|first|remaining")
    void compareAnswerability() throws Exception {
        String mode = System.getProperty("p3.ctx02");
        boolean preflight = mode.equals("preflight");
        Path casesPath = DESIGN.resolve("cases.json");
        String casesText = Files.readString(casesPath);
        JsonNode cases = JSON.readTree(casesText);
        assertEquals(8, cases.size());
        String baseline = Files.readString(Path.of("src/main/resources/prompts/rag-answer-v1.txt"));
        String candidate = Files.readString(DESIGN.resolve("rag-answer-v1-ctx-02.txt"))
                .replace("Prompt-Version: rag-answer-v1-ctx-02", "Prompt-Version: rag-answer-v1");
        Files.createDirectories(OUT);
        Path stamp = OUT.resolve("preflight.json");
        if (!preflight)
            assertEquals(casesText, P3Ret01Tests.read(stamp).path("cases").asText());
        if (mode.equals("remaining")) assertTrue(Files.isRegularFile(OUT.resolve("pilot.ok")));

        StandardEnvironment env = new StandardEnvironment();
        env.setActiveProfiles("local");
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        new CredentialEnvironmentPostProcessor().postProcessEnvironment(env, null);
        ModelProperties properties =
                Binder.get(env).bind("assistant.model", ModelProperties.class).get();
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1", properties.getBaseUrl());
        assertEquals("qwen-plus", properties.getChatModel());
        if (preflight) properties.setApiKey("offline-model-stub");
        OpenAiChatModel model = new ModelConfiguration().chatModel(properties);
        var summary = JSON.createObjectNode();
        summary.put("cases", casesText);
        summary.put("baseline", baseline);
        summary.put("candidate", candidate);
        var inputs = summary.putObject("inputs");
        if (!preflight) {
            assertEquals(candidate, P3Ret01Tests.read(stamp).path("candidate").asText());
            assertEquals(baseline, P3Ret01Tests.read(stamp).path("baseline").asText());
        }
        for (JsonNode spec : cases) {
            String id = spec.path("id").asText();
            if (mode.equals("first") && !id.equals(PILOT) || mode.equals("remaining") && id.equals(PILOT)) continue;
            Fixture fixture = fixture(spec);
            inputs.put(id, fixture.user());
            if (!preflight)
                assertEquals(
                        fixture.user(),
                        P3Ret01Tests.read(stamp).path("inputs").path(id).asText());
            evaluate(spec, fixture, "original", baseline, model, preflight);
            evaluate(spec, fixture, "candidate", candidate, model, preflight);
        }
        if (preflight) JSON.writeValue(stamp.toFile(), summary);
        if (mode.equals("first")) Files.createFile(OUT.resolve("pilot.ok"));
    }

    private record Fixture(RetrievalResult retrieval, String question, String user, JsonNode original) {}

    private Fixture fixture(JsonNode spec) throws Exception {
        JsonNode archive = archive(spec.path("archive").asText());
        JsonNode execution = archive.path("execution");
        JsonNode original = generation(execution);
        String user = message(original, 1);
        var payload = (tools.jackson.databind.node.ObjectNode) JSON.readTree(user);
        if (spec.has("questionFrom")) {
            payload.put(
                    "question",
                    JSON.readTree(message(
                                    generation(archive(spec.path("questionFrom").asText())
                                            .path("execution")),
                                    1))
                            .path("question")
                            .asText());
        }
        String question =
                payload.path("question").asText() + spec.path("suffix").asText("");
        payload.put("question", question);
        RetrievalResult retrieval = JSON.treeToValue(execution.path("retrieval"), RetrievalResult.class);
        if (spec.path("kind").asText().equals("EMPTY")) {
            RetrievalDiagnostics diagnostics = retrieval.diagnostics();
            retrieval = new RetrievalResult(
                    List.of(),
                    new RetrievalDiagnostics(
                            RetrievalStrategy.VECTOR,
                            RetrievalStrategy.VECTOR,
                            false,
                            RetrievalStatus.EMPTY_RESULT,
                            diagnostics.snapshotHash(),
                            diagnostics.parameters(),
                            List.of(),
                            null));
            payload.putArray("evidence");
        }
        return new Fixture(retrieval, question, JSON.writeValueAsString(payload), original);
    }

    private void evaluate(
            JsonNode spec, Fixture fixture, String arm, String system, OpenAiChatModel configured, boolean preflight)
            throws Exception {
        String id = spec.path("id").asText();
        String kind = spec.path("kind").asText();
        boolean empty = kind.equals("EMPTY");
        boolean reused = kind.equals("FULL") && arm.equals("original");
        boolean stub = preflight || empty || reused;
        String name = id + "-" + arm;
        OpenAiChatModel model = configured;
        if (stub) {
            model = mock(OpenAiChatModel.class);
            if (!empty) {
                when(model.getOptions()).thenReturn(configured.getOptions());
                when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
                    checkRequest(invocation.getArgument(0), fixture, system);
                    boolean answerable = spec.path("expectedAnswerable").asBoolean();
                    String response = answerable
                            ? "{\"answerable\":true,\"answer\":\"预检占位\",\"citations\":[\"E1\"]}"
                            : "{\"answerable\":false,\"answer\":\"证据不足\",\"citations\":[]}";
                    if (reused) {
                        JsonNode archived = fixture.original().path("responses").get(0);
                        response = archived.has("content")
                                ? archived.path("content").path("value").asText()
                                : archived.path("value").asText();
                    }
                    return new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
                });
            }
        }

        // 仅在当前测试 JVM 覆盖资源，原始模板与候选均由生产加载器读取。
        Path resource = Path.of(getClass()
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .toURI())
                .resolve("prompts/rag-answer-v1.txt");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, system, StandardOpenOption.CREATE_NEW);
        try {
            var beans = new DefaultListableBeanFactory();
            beans.registerSingleton("chatModel", model);
            AnswerGenerator generator = new AnswerGenerator(beans.getBeanProvider(ChatModel.class));
            ContextProperties budget = new ContextProperties();
            budget.setEstimatedTokenBudget(4000);
            budget.setMaxCharacters(16000);
            ContextBuilder contexts = new ContextBuilder(budget);
            RetrievalService retrieval = mock(RetrievalService.class);
            when(retrieval.search(any(), any(), any(), any(), any())).thenReturn(List.of(fixture.retrieval()));
            if (!empty)
                checkRequest(
                        generator.prompt(
                                fixture.question(),
                                contexts.build(fixture.retrieval().chunks()),
                                model),
                        fixture,
                        system);
            if (!stub) Files.createFile(OUT.resolve(name + ".attempt"));
            long kb = empty ? 1L : fixture.retrieval().chunks().getFirst().knowledgeBaseId();
            var result = new RagService(retrieval, contexts, generator)
                    .executeWithTrace(
                            kb,
                            fixture.question(),
                            RetrievalStrategy.VECTOR,
                            RetrievalParameters.defaults(),
                            ignored -> {},
                            RagTrace.Mode.DETAILED);
            var record = JSON.createObjectNode();
            record.set("result", JSON.valueToTree(result));
            record.put("historicalReuse", reused);
            if (reused) record.set("originalGeneration", fixture.original());
            if (!preflight) JSON.writeValue(OUT.resolve(name + ".json").toFile(), record);
            assertNotNull(result.answer(), result.failureType());
            RagStatus status = result.answer().status();
            assertTrue(status == RagStatus.ANSWERED || status == RagStatus.INSUFFICIENT_EVIDENCE);
            if (empty) {
                assertEquals(RagStatus.INSUFFICIENT_EVIDENCE, status);
                assertTrue(result.trace().modelCalls().isEmpty());
                verifyNoInteractions(model);
            } else {
                assertEquals(1, result.trace().modelCalls().size());
                RagTrace.ModelCall call = result.trace().modelCalls().getFirst();
                assertEquals(system, call.messages().getFirst().content().value());
                assertEquals(fixture.user(), call.messages().getLast().content().value());
                assertTrue(call.messages().stream()
                        .noneMatch(message -> message.content().truncated()));
                assertEquals(12000, call.requestBudget());
                assertEquals(1024, call.outputReserve());
                assertTrue(call.estimatedInputTokens() + call.outputReserve() <= call.requestBudget());
                if (!stub) assertNotNull(call.usage());
                System.out.printf("%s %s inputEstimate=%d%n", name, status, call.estimatedInputTokens());
            }
        } finally {
            Files.delete(resource);
        }
    }

    private void checkRequest(Prompt prompt, Fixture fixture, String system) {
        assertEquals(2, prompt.getInstructions().size());
        assertEquals(system, prompt.getInstructions().getFirst().getText());
        assertEquals(fixture.user(), prompt.getInstructions().getLast().getText());
        OpenAiChatOptions options = (OpenAiChatOptions) prompt.getOptions();
        assertEquals("qwen-plus", options.getModel());
        assertEquals(0.1, options.getTemperature());
        assertEquals(1024, options.getMaxTokens());
        assertEquals(0, options.getMaxRetries());
    }

    private JsonNode archive(String id) throws Exception {
        return P3Ret01Tests.read(Path.of(".local/evaluation/p3-ret-05/" + id + "-B.json"));
    }

    private JsonNode generation(JsonNode execution) {
        return execution
                .path("trace")
                .path("modelCalls")
                .valueStream()
                .filter(call -> call.path("phase").asText().equals("GENERATION"))
                .findFirst()
                .orElseThrow();
    }

    private String message(JsonNode call, int index) {
        JsonNode content = call.path("messages").get(index).path("content");
        assertFalse(content.path("truncated").asBoolean());
        return content.path("value").asText();
    }
}
