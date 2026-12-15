package com.lnjecit.knowledge.assistant.memory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.evaluation.dataset.Sha256;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryTrace;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.generation.RawGenerationResult;
import com.lnjecit.knowledge.assistant.rag.validation.CitationValidator;
import com.lnjecit.knowledge.assistant.rag.validation.StructuredOutputParser;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MemoryChatExperimentTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path INPUT = Path.of("evaluation/memory-v2");
    private static final Path ARCHIVE = Path.of(".local/evaluation/mem-04b");
    private static final List<String> QUESTIONS = List.of("M13", "M15", "M17", "M21", "M25", "M27", "M28", "M30");
    private static final List<String> ARMS = List.of("A", "B", "C");
    private static final int LIMIT = 24;
    private static final String EVIDENCE_HASH = "6327afc6d9516d4732f1326f924e44180738cc3956bdb195eb424c066a4daeaf";
    private static final String STUB = "{\"answerable\":true,\"answer\":\"离线占位答案\",\"citations\":[\"E1\"]}";

    record Input(
            String questionId,
            String question,
            List<HistoryTurn> history,
            String evidence,
            String arm,
            String anonymousId,
            List<Long> candidates,
            List<RecalledMemory> selected) {}

    record Review(String questionId, String anonymousId, boolean answerable, String answer, List<String> citations) {}

    record Audit(
            String anonymousId,
            String model,
            String prompt,
            RawGenerationResult.Usage usage,
            long elapsedMillis,
            long estimatedInputTokens,
            MemoryTrace memoryTrace,
            String protocolStatus,
            String billingStatus) {}

    private List<Input> inputs() throws Exception {
        MemoryV2EvaluationTests.Dataset data = MemoryV2EvaluationTests.load("acceptance");
        for (String line : Files.readAllLines(INPUT.resolve("mem-04b-originals.sha256"))) {
            String[] entry = line.split("  ", 2);
            assertEquals(entry[0], Sha256.file(ARCHIVE.resolve(entry[1])), entry[1]);
        }
        assertEquals(
                "49f135d50968a23eb363c793de6d2ed3e233bbdcf186055d6719f89a0639f2c3",
                Sha256.file(ARCHIVE.resolve("freeze.json")));
        assertEquals(Sha256.file(ARCHIVE.resolve("freeze.json")), Sha256.file(INPUT.resolve("mem-04b-freeze.json")));
        assertEquals(EVIDENCE_HASH, Sha256.file(INPUT.resolve("mem-04c-evidence.json")));
        JsonNode evidence = JSON.readTree(INPUT.resolve("mem-04c-evidence.json").toFile());
        JsonNode report =
                JSON.readTree(ARCHIVE.resolve("acceptance-report.json").toFile());
        assertEquals(
                MemoryV2EvaluationTests.FROZEN, report.path("datasetSha256").asText());
        assertEquals(.60, report.path("S3").path("threshold").asDouble());
        List<Input> inputs = new ArrayList<>();
        for (String id : QUESTIONS) {
            MemoryV2EvaluationTests.Question question = data.questions().stream()
                    .filter(q -> q.id().equals(id))
                    .findFirst()
                    .orElseThrow();
            List<HistoryTurn> history = question.history().stream()
                    .map(text -> new HistoryTurn(text, "已记录当前讨论主题。"))
                    .toList();
            for (String arm : ARMS) {
                JsonNode strategy = report.path(arm.equals("B") ? "S0" : "S3");
                List<Long> candidates = arm.equals("A") ? List.of() : ids(strategy, "candidateRecall", id);
                List<Long> selectedIds = arm.equals("A") ? List.of() : ids(strategy, "budgetSelection", id);
                assertTrue(candidates.containsAll(selectedIds));
                List<RecalledMemory> selected = selectedIds.stream()
                        .map(memoryId -> data.corpus().stream()
                                .filter(memory -> memory.getId().equals(memoryId))
                                .findFirst()
                                .map(memory -> new RecalledMemory(memoryId, memory.getType(), memory.getContent()))
                                .orElseThrow())
                        .toList();
                String anonymousId = digest("mem-04c/" + id + "/" + arm).substring(0, 12);
                inputs.add(new Input(
                        id,
                        question.text(),
                        history,
                        evidence.required(id).asText(),
                        arm,
                        anonymousId,
                        candidates,
                        selected));
            }
        }
        assertEquals(LIMIT, inputs.size());
        assertEquals(LIMIT, inputs.stream().map(Input::anonymousId).distinct().count());
        return inputs.stream().sorted(Comparator.comparing(Input::anonymousId)).toList();
    }

    private static List<Long> ids(JsonNode strategy, String stage, String question) {
        for (JsonNode row : strategy.required(stage).required("rows")) {
            if (!row.required("id").asText().equals(question)) continue;
            List<Long> ids = new ArrayList<>();
            row.required("ids").forEach(id -> ids.add(id.asLong()));
            return List.copyOf(ids);
        }
        throw new IllegalStateException("Missing archived stage row");
    }

    @Test
    void offline() throws Exception {
        List<Input> inputs = inputs();
        Path output = Path.of("target/mem-04c-offline");
        Files.createDirectories(output);
        List<Review> reviews = new ArrayList<>();
        for (Input input : inputs) {
            reviews.add(generate(input, stub(STUB), null, null, false));
        }
        assertEquals(LIMIT, reviews.size());
        write(output.resolve("inputs-private.json"), inputs);
        write(output.resolve("review-example.json"), reviews);
        assertThrows(
                CitationValidator.InvalidCitationException.class,
                () -> generate(inputs.getFirst(), stub(STUB.replace("E1", "E2")), null, null, false));
        assertThrows(
                StructuredOutputParser.InvalidOutputException.class,
                () -> generate(inputs.getFirst(), stub("{}"), null, null, false));
    }

    @Test
    void live() throws Exception {
        if (!"true".equals(System.getProperty("mem04c.live"))) return;
        List<Input> inputs = inputs();
        for (Input input : inputs) generate(input, stub(STUB), null, null, false);
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setChatModel("qwen-plus");
        properties.setApiKey(System.getenv("DASHSCOPE_API_KEY"));
        OpenAiChatModel model = new ModelConfiguration().chatModel(properties);

        run(inputs, () -> model, Path.of("target/mem-04c-live"));
    }

    @Test
    void journalsBudgetAndStopsOnProtocolFailure(@TempDir Path temporary) throws Exception {
        List<Input> inputs = inputs();
        Path completed = temporary.resolve("completed");
        run(inputs, () -> stub(STUB), completed);
        Path ledger = completed.resolve("requests-private.jsonl");
        assertEquals(2 * LIMIT, Files.readAllLines(ledger).size());
        assertEquals(
                LIMIT,
                JSON.readTree(completed.resolve("blind-review.json").toFile()).size());
        assertThrows(IllegalStateException.class, () -> reserve(ledger, LIMIT + 1, "extra"));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> run(inputs, () -> stub(STUB), completed));
        Path failed = temporary.resolve("failed");
        assertThrows(IllegalStateException.class, () -> run(inputs, () -> stub("{}"), failed));
        assertEquals(
                2, Files.readAllLines(failed.resolve("requests-private.jsonl")).size());
        assertFalse(Files.exists(failed.resolve("blind-review.json")));
    }

    private void run(List<Input> inputs, Supplier<OpenAiChatModel> models, Path directory) throws Exception {
        // 创建独占目录。中断后保留账本和已完成结果，整批不可用同一入口重发。
        Path output = Files.createDirectory(directory);
        write(output.resolve("inputs-private.json"), inputs);
        Path ledger = Files.createFile(output.resolve("requests-private.jsonl"));
        List<Review> reviews = new ArrayList<>();
        int used = 0;
        for (Input input : inputs) {
            if (Thread.currentThread().isInterrupted()) break;
            Path audit = output.resolve(input.anonymousId() + "-audit-private.json");
            try {
                reserve(ledger, ++used, input.anonymousId());
                reviews.add(generate(
                        input, models.get(), audit, output.resolve(input.anonymousId() + "-review.json"), true));
                append(ledger, Map.of("id", input.anonymousId(), "state", "completed"));
            } catch (Exception | AssertionError failure) {
                append(
                        ledger,
                        Map.of(
                                "id",
                                input.anonymousId(),
                                "state",
                                "failed-or-unknown",
                                "failure",
                                failure.getClass().getSimpleName()));
                throw new IllegalStateException("MEM-04C stopped at " + input.anonymousId());
            }
        }
        assertEquals(LIMIT, reviews.size());
        write(output.resolve("blind-review.json"), reviews);
    }

    private static void reserve(Path ledger, int ordinal, String id) throws Exception {
        if (ordinal < 1 || ordinal > LIMIT) throw new IllegalStateException("Chat budget exhausted");
        append(ledger, Map.of("id", id, "state", "reserved", "ordinal", ordinal));
    }

    private Review generate(Input input, OpenAiChatModel model, Path audit, Path review, boolean live)
            throws Exception {
        RankedChunk evidence = new RankedChunk(
                1L,
                1L,
                1L,
                1L,
                input.evidence(),
                0,
                input.evidence().length(),
                input.questionId(),
                null,
                null,
                null,
                null,
                null,
                null,
                1);
        AssembledContext context = new ContextBuilder(new ContextProperties()).build(List.of(evidence));
        assertEquals(1, context.selectedCount());
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("chat", model);
        AnswerGenerator generator = new AnswerGenerator(beans.getBeanProvider(ChatModel.class));
        RawGenerationResult raw;
        long started = System.nanoTime();
        try {
            raw = generator.generate(input.question(), context, input.history(), input.selected());
        } catch (AnswerGenerator.GenerationException failure) {
            if (live)
                write(
                        audit,
                        new Audit(
                                input.anonymousId(),
                                "qwen-plus",
                                version(input),
                                failure.usage(),
                                (System.nanoTime() - started) / 1_000_000,
                                0,
                                null,
                                failure.error().name(),
                                "unconfirmed"));
            throw failure;
        }
        if (live) {
            // 保留供应商返回的模型文本，包括后续无法通过结构化校验的文本。
            Files.writeString(
                    review.resolveSibling(input.anonymousId() + "-raw-private.txt"),
                    raw.rawText(),
                    StandardOpenOption.CREATE_NEW);
        }
        // 离线捕获完整请求，对照实际发送数据与 AnswerGenerator 返回的注入快照。
        assertEquals(MemoryTrace.from(input.selected()), raw.memoryTrace());
        assertEquals(version(input), raw.promptVersion());
        Prompt prompt = null;
        if (!live) {
            ArgumentCaptor<Prompt> captured = ArgumentCaptor.forClass(Prompt.class);
            verify(model).call(captured.capture());
            prompt = captured.getValue();
            verifyPrompt(input, context.contextText(), prompt);
        }
        if (live) {
            // 仅用相同配置的本地桩重建请求估算，不发起额外 HTTP 调用。
            OpenAiChatModel local = stub(STUB);
            OpenAiChatOptions options = model.getOptions();
            when(local.getOptions()).thenReturn(options);
            generate(input, local, null, null, false);
            ArgumentCaptor<Prompt> captured = ArgumentCaptor.forClass(Prompt.class);
            verify(local).call(captured.capture());
            prompt = captured.getValue();
        }
        long estimated = new TokenEstimator(64)
                .estimate(prompt.getInstructions().getFirst().getText()
                        + prompt.getInstructions().getLast().getText())
                .estimatedTokens();
        String protocol = "passed";
        try {
            StructuredOutputParser.ParsedOutput parsed = new StructuredOutputParser().parse(raw);
            new CitationValidator().validate(parsed, 1L, context, RetrievalStatus.SUCCESS, List.of(evidence));
            Review result = new Review(
                    input.questionId(), input.anonymousId(), parsed.answerable(), parsed.answer(), parsed.citations());
            if (live) write(review, result);
            return result;
        } catch (RuntimeException failure) {
            protocol = failure.getClass().getSimpleName();
            throw failure;
        } finally {
            if (live)
                write(
                        audit,
                        new Audit(
                                input.anonymousId(),
                                raw.modelId(),
                                raw.promptVersion(),
                                raw.usage(),
                                raw.generationElapsedMillis(),
                                estimated,
                                raw.memoryTrace(),
                                protocol,
                                "unconfirmed"));
        }
    }

    private static void verifyPrompt(Input input, String evidence, Prompt prompt) {
        JsonNode payload = JSON.readTree(prompt.getInstructions().getLast().getText());
        assertEquals(input.question(), payload.required("question").asText());
        assertEquals(JSON.readTree(evidence), payload.required("evidence"));
        assertEquals(
                JSON.valueToTree(input.history()),
                payload.path("history").isMissingNode() ? JSON.createArrayNode() : payload.required("history"));
        if (input.selected().isEmpty()) assertFalse(payload.has("memory"));
        else assertEquals(JSON.valueToTree(input.selected()), payload.required("memory"));
        OpenAiChatOptions options = (OpenAiChatOptions) prompt.getOptions();
        assertEquals("qwen-plus", options.getModel());
        assertEquals(1024, options.getMaxTokens());
        assertEquals(0.1, options.getTemperature());
        assertEquals(0, options.getMaxRetries());
    }

    private static String version(Input input) {
        if (!input.selected().isEmpty()) return "rag-answer-v3";
        return input.history().isEmpty() ? "rag-answer-v1" : "rag-answer-v2";
    }

    private static OpenAiChatModel stub(String response) {
        OpenAiChatModel model = mock(OpenAiChatModel.class);
        when(model.getOptions())
                .thenReturn(OpenAiChatOptions.builder().model("qwen-plus").build());
        when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(response)))));
        return model;
    }

    private static void write(Path path, Object data) throws Exception {
        Files.writeString(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(data));
    }

    private static void append(Path path, Object data) throws Exception {
        Files.writeString(
                path, JSON.writeValueAsString(data) + "\n", StandardOpenOption.APPEND, StandardOpenOption.SYNC);
    }

    private static String digest(String text) {
        return Sha256.digest(text.getBytes(StandardCharsets.UTF_8));
    }
}
