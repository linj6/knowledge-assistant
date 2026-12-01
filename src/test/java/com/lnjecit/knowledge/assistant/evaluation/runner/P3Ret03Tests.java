package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lnjecit.knowledge.assistant.evaluation.runner.P3Ret01Tests.Input;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.infrastructure.logging.CredentialEnvironmentPostProcessor;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.generation.RawGenerationResult;
import com.lnjecit.knowledge.assistant.rag.model.RagCitation;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.rag.validation.CitationValidator;
import com.lnjecit.knowledge.assistant.rag.validation.StructuredOutputParser;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class P3Ret03Tests {
    private static final Path OUTPUT = Path.of("target/evaluation/p3-ret-03");

    private record Variant(String name, int topK, int budget) {}

    private static final List<Variant> VARIANTS = List.of(new Variant("B", 5, 4000), new Variant("C", 20, 8000));

    @Test
    @EnabledIfSystemProperty(named = "p3.ret03", matches = "preflight|first|remaining")
    void compareFrozenAnswers() throws Exception {
        String mode = System.getProperty("p3.ret03");
        JsonNode baseline = P3Ret01Tests.read(Path.of("evaluation/p3-baseline-01b/results.json"));
        JsonNode ret02 = P3Ret01Tests.read(Path.of("evaluation/p3-ret-02/results.json"));
        assertEquals(baseline.path("snapshotHash"), ret02.path("snapshotHash"));
        assertEquals(
                baseline.path("goldSha256").asText(), ret02.path("goldSha256").asText());
        List<Input> inputs = P3Ret01Tests.loadInputs(baseline);
        assertEquals(10, inputs.size());
        StandardEnvironment env = new StandardEnvironment();
        env.setActiveProfiles("local");
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        new CredentialEnvironmentPostProcessor().postProcessEnvironment(env, null);
        ModelProperties properties =
                Binder.get(env).bind("assistant.model", ModelProperties.class).get();
        assertTrue("https://dashscope.aliyuncs.com/compatible-mode/v1".equals(properties.getBaseUrl()));
        assertEquals("qwen-plus", properties.getChatModel());
        OpenAiChatModel model = new ModelConfiguration().chatModel(properties);
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("chatModel", model);
        AnswerGenerator generator = new AnswerGenerator(beans.getBeanProvider(ChatModel.class));
        Files.createDirectories(OUTPUT);
        long tokens = 0;
        for (int index = 0; index < inputs.size(); index++) {
            Input input = inputs.get(index);
            for (Variant variant : VARIANTS) {
                JsonNode row = ret02.path("rows")
                        .valueStream()
                        .filter(r -> r.path("questionId")
                                        .asText()
                                        .equals(input.question().questionId())
                                && r.path("strategy").asText().equals("VECTOR")
                                && r.path("finalTopK").asInt() == variant.topK()
                                && r.path("evidenceBudget").asInt() == variant.budget())
                        .findFirst()
                        .orElseThrow();
                List<RankedChunk> ranked = P3BaselineRunner.replay(
                        input.trace(),
                        input.chunks(),
                        RetrievalStrategy.VECTOR,
                        new RetrievalParameters(20, 20, 60, 20, variant.topK()));
                assertEquals(
                        row.path("finalIds"),
                        LiveEvaluationRunner.JSON.valueToTree(
                                ranked.stream().map(c -> c.chunkId().toString()).toList()));
                ContextProperties budget = new ContextProperties();
                budget.setEstimatedTokenBudget(variant.budget());
                budget.setMaxCharacters(16000);
                AssembledContext context = new ContextBuilder(budget).build(ranked);
                assertEquals(
                        row.path("contextIds"),
                        LiveEvaluationRunner.JSON.valueToTree(context.selectedEvidence().stream()
                                .map(e -> e.chunkId().toString())
                                .toList()));
                assertEquals(
                        row.path("evidenceEstimatedTokens").asLong(),
                        context.usage().estimatedTokens());
                assertEquals(
                        row.path("evidenceCharacters").asInt(),
                        context.contextText().length());
                assertEquals(row.path("budgetExcluded").asInt(), context.excludedByBudget());
                String question = input.question().query();
                Prompt prompt = generator.prompt(question, context, model);
                List<String> messages =
                        prompt.getInstructions().stream().map(Message::getText).toList();
                RagTrace.ModelCall original = input.trace().modelCalls().stream()
                        .filter(call -> call.phase() == RagTrace.Phase.GENERATION)
                        .findFirst()
                        .orElseThrow();
                assertEquals(original.messages().getFirst().content().value(), messages.getFirst());
                assertEquals("rag-answer-v1", original.promptVersion());
                assertEquals(12000, original.requestBudget());
                assertEquals(1024, original.outputReserve());
                assertEquals(original.outputReserve(), prompt.getOptions().getMaxTokens());
                assertEquals(0.1, prompt.getOptions().getTemperature());
                assertEquals(
                        0, ((org.springframework.ai.openai.OpenAiChatOptions) prompt.getOptions()).getMaxRetries());
                JsonNode user = LiveEvaluationRunner.JSON.readTree(messages.getLast());
                assertEquals(2, user.size());
                assertEquals(question, user.path("question").asText());
                assertEquals(LiveEvaluationRunner.JSON.readTree(context.contextText()), user.path("evidence"));
                long estimated = new TokenEstimator(64)
                        .estimate(String.join("", messages))
                        .estimatedTokens();
                assertEquals(row.path("requestEstimatedTokensWithOutput").asLong(), estimated + 1024);
                tokens += estimated;

                Path file = OUTPUT.resolve(input.question().questionId() + "-" + variant.name() + ".json");
                if (mode.equals("preflight")) continue;
                if (mode.equals("remaining") && index == 0) {
                    assertTrue(P3Ret01Tests.read(file).path("citationValidated").asBoolean());
                    continue;
                }
                if (mode.equals("first") && index != 0) continue;
                // 每题每组只允许一次尝试，失败和中断也占用调用额度。
                Files.writeString(
                        file.resolveSibling(file.getFileName() + ".attempt"), "", StandardOpenOption.CREATE_NEW);
                RagTraceCapture capture = new RagTraceCapture(RagTrace.Mode.DETAILED);
                long started = System.nanoTime();
                RawGenerationResult raw = generator.generate(question, context, List.of(), List.of(), capture);
                RagTrace.ModelCall call =
                        capture.snapshot(null, null, started).modelCalls().getFirst();
                ObjectNode result = LiveEvaluationRunner.JSON.createObjectNode();
                result.put("variant", variant.name());
                result.set("assembly", row);
                result.set("request", LiveEvaluationRunner.JSON.valueToTree(call));
                result.set("generation", LiveEvaluationRunner.JSON.valueToTree(raw));
                // 先保存原始响应，解析或引用校验失败时仍可审核。
                LiveEvaluationRunner.JSON.writeValue(file.toFile(), result);
                assertEquals(
                        messages,
                        call.messages().stream().map(m -> m.content().value()).toList());
                assertTrue(call.messages().stream().noneMatch(m -> m.content().truncated()));
                assertEquals(0, call.injectedHistory());
                assertTrue(call.injectedMemoryIds().isEmpty());
                assertNotNull(raw.usage());
                StructuredOutputParser.ParsedOutput parsed = new StructuredOutputParser().parse(raw);
                List<RagCitation> citations = new CitationValidator()
                        .validate(
                                parsed,
                                ranked.getFirst().knowledgeBaseId(),
                                context,
                                new RetrievalResult(
                                        ranked, input.trace().retrieval().diagnostics()));
                result.set("answer", LiveEvaluationRunner.JSON.valueToTree(parsed));
                result.set("citations", LiveEvaluationRunner.JSON.valueToTree(citations));
                result.put("citationValidated", true);
                LiveEvaluationRunner.JSON.writeValue(file.toFile(), result);
                System.out.printf("%s %s validated%n", input.question().questionId(), variant.name());
            }
        }
        System.out.printf(
                "20 requests, estimated input=%d, reserved output=20480, estimated CNY=%.6f / %.6f%n",
                tokens, (tokens * 0.8 + 20480 * 2) / 1e6, (tokens * 0.8 + 20480 * 8) / 1e6);
    }
}
