package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.evaluation.metrics.EvidenceMetrics.Source;
import com.lnjecit.knowledge.assistant.evaluation.runner.P3Ret01Tests.Input;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.RerankConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.Reranker;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.rag.RagService.RagExecutionResult;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.rerank.RerankProperties;
import com.lnjecit.knowledge.assistant.retrieval.rerank.RerankService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class P3Ret02Tests {
    private static final Path OUTPUT = Path.of("target/evaluation/p3-ret-02");
    private static final String ENDPOINT =
            "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
    private static final RetrievalParameters TOP20 = new RetrievalParameters(20, 20, 60, 20, 20);
    private static final TokenEstimator INPUT_ESTIMATOR = new TokenEstimator(0);
    private static final AnswerGenerator GENERATOR = new AnswerGenerator(null);

    @Test
    @EnabledIfSystemProperty(named = "p3.ret02", matches = "preflight|first|remaining|offline")
    void runExperiment() throws Exception {
        String mode = System.getProperty("p3.ret02");
        JsonNode baseline = P3Ret01Tests.read(Path.of("evaluation/p3-baseline-01b/results.json"));
        List<Input> inputs = P3Ret01Tests.loadInputs(baseline);
        JsonNode ret01 = P3Ret01Tests.read(Path.of("evaluation/p3-ret-01/results.json"));
        assertEquals(baseline.path("snapshotHash"), ret01.path("snapshotHash"));
        Map<String, List<RankedChunk>> pools = new HashMap<>();
        JsonNode rrf = ret01.path("configurations")
                .valueStream()
                .filter(c -> c.path("strategy").asText().equals("HYBRID_RRF")
                        && c.path("parameters").path("rrfK").asInt() == 60
                        && c.path("parameters").path("finalTopK").asInt() == 20)
                .findFirst()
                .orElseThrow();
        long tokens = 0;
        for (int index = 0; index < inputs.size(); index++) {
            Input input = inputs.get(index);
            List<RankedChunk> pool = P3BaselineRunner.fusedPool(input.trace(), input.chunks());
            assertEquals(20, pool.size());
            assertEquals(ids(pool), ids(rrf.path("questions").get(index).path("finalIds")));
            pools.put(input.question().questionId(), pool);
            tokens += estimatedInput(input, pool);
        }
        Files.createDirectories(OUTPUT);
        if (mode.equals("offline")) {
            offline(inputs, pools, ret01);
            return;
        }

        RerankProperties properties = configuration();
        if (mode.equals("preflight")) {
            System.out.printf(
                    "model=%s endpoint=DashScope-Beijing requests=10 estimatedInputTokens=%d estimatedCny=%.6f%n",
                    properties.getModel(), tokens, tokens * 0.5 / 1_000_000);
            return;
        }
        Reranker reranker = new RerankConfiguration().reranker(properties);
        @SuppressWarnings("unchecked")
        ObjectProvider<Reranker> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(reranker);
        RerankService service = new RerankService(provider);
        if (mode.equals("remaining"))
            readRanking(
                    inputs.getFirst(), pools.get(inputs.getFirst().question().questionId()));
        for (Input input : mode.equals("first") ? inputs.subList(0, 1) : inputs.subList(1, inputs.size())) {
            List<RankedChunk> pool = pools.get(input.question().questionId());
            if (Files.exists(resultPath(input))) {
                readRanking(input, pool);
                continue;
            }
            // 先独占写入尝试记录。超时、异常或进程中断也占用一次授权，不重试。
            Files.writeString(
                    OUTPUT.resolve(input.question().questionId() + ".attempt"), "", StandardOpenOption.CREATE_NEW);
            long start = System.nanoTime();
            List<RankedChunk> ranked;
            try {
                ranked = service.rerank(input.question().query(), pool, TOP20);
            } catch (RuntimeException failure) {
                String kind = ModelFailures.classify(failure).name();
                Files.writeString(
                        OUTPUT.resolve(input.question().questionId() + ".failure"),
                        kind + " elapsedMs=" + (System.nanoTime() - start) / 1_000_000,
                        StandardOpenOption.CREATE_NEW);
                throw new IllegalStateException("RET02 Rerank failed: " + kind);
            }
            ObjectNode result = LiveEvaluationRunner.JSON.createObjectNode();
            result.put("questionId", input.question().questionId());
            result.put("archiveSha256", input.baseline().path("archiveSha256").asText());
            result.put("model", properties.getModel());
            result.put("elapsedMs", (System.nanoTime() - start) / 1_000_000);
            result.put("estimatedInputTokens", estimatedInput(input, pool));
            result.set("inputIds", LiveEvaluationRunner.JSON.valueToTree(ids(pool)));
            ArrayNode ranking = result.putArray("ranking");
            for (RankedChunk chunk : ranked) {
                ranking.addObject().put("id", chunk.chunkId().toString()).put("score", chunk.rerankScore());
            }
            Files.writeString(
                    resultPath(input),
                    LiveEvaluationRunner.JSON.writeValueAsString(result),
                    StandardOpenOption.CREATE_NEW);
            readRanking(input, pool);
            System.out.printf(
                    "%s verified 20 results, elapsedMs=%d%n",
                    input.question().questionId(), result.path("elapsedMs").asLong());
        }
    }

    private static RerankProperties configuration() throws Exception {
        StandardEnvironment env = new StandardEnvironment();
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        RerankProperties properties = Binder.get(env)
                .bind("assistant.rerank", RerankProperties.class)
                .orElseThrow(() -> new IllegalStateException("Missing Rerank configuration"));
        assertTrue(ENDPOINT.equals(properties.getEndpoint()), "Expected Beijing DashScope endpoint");
        assertEquals("qwen3-rerank", properties.getModel());
        assertTrue(
                properties.getApiKey() != null
                        && !properties.getApiKey().isBlank()
                        && !properties.getApiKey().contains("REPLACE"),
                "Missing local Rerank credential");
        properties.setEnabled(true);
        properties.afterPropertiesSet();
        return properties;
    }

    private static Path resultPath(Input input) {
        return OUTPUT.resolve(input.question().questionId() + ".json");
    }

    private static long estimatedInput(Input input, List<RankedChunk> pool) {
        return pool.stream()
                .mapToLong(c -> INPUT_ESTIMATOR
                        .estimate(input.question().query() + c.content())
                        .estimatedTokens())
                .sum();
    }

    private static List<String> ids(List<RankedChunk> chunks) {
        return chunks.stream().map(c -> c.chunkId().toString()).toList();
    }

    private static List<String> ids(JsonNode array) {
        return array.valueStream().map(JsonNode::asText).toList();
    }

    private static JsonNode readRanking(Input input, List<RankedChunk> pool) throws Exception {
        JsonNode result = P3Ret01Tests.read(resultPath(input));
        assertEquals(input.question().questionId(), result.path("questionId").asText());
        assertEquals(input.baseline().path("archiveSha256"), result.path("archiveSha256"));
        assertEquals("qwen3-rerank", result.path("model").asText());
        assertEquals(ids(pool), ids(result.path("inputIds")));
        List<String> ranked = result.path("ranking")
                .valueStream()
                .map(c -> c.path("id").asText())
                .toList();
        assertEquals(20, ranked.size());
        assertEquals(new TreeSet<>(ids(pool)), new TreeSet<>(ranked));
        double previous = 1;
        for (JsonNode item : result.path("ranking")) {
            double score = item.path("score").asDouble(Double.NaN);
            assertTrue(score >= 0 && score <= previous);
            previous = score;
        }
        return result;
    }

    private static void offline(List<Input> inputs, Map<String, List<RankedChunk>> pools, JsonNode ret01)
            throws Exception {
        List<Source> sources = P3Ret01Tests.sources();
        ObjectNode result = LiveEvaluationRunner.JSON.createObjectNode();
        result.set("snapshotHash", ret01.path("snapshotHash"));
        result.set("goldSha256", ret01.path("goldSha256"));
        result.set("archiveHashes", ret01.path("archiveHashes"));
        ArrayNode calls = result.putArray("rerankCalls");
        ArrayNode rows = result.putArray("rows");
        for (Input input : inputs) {
            List<RankedChunk> pool = pools.get(input.question().questionId());
            JsonNode ranking = Files.exists(resultPath(input)) ? readRanking(input, pool) : null;
            if (ranking != null) calls.add(ranking);
            for (RetrievalStrategy strategy :
                    List.of(RetrievalStrategy.VECTOR, RetrievalStrategy.HYBRID_RRF, RetrievalStrategy.HYBRID_RERANK)) {
                List<RankedChunk> ordered =
                        switch (strategy) {
                            case VECTOR -> P3BaselineRunner.replay(input.trace(), input.chunks(), strategy, TOP20);
                            case HYBRID_RRF -> pool;
                            case HYBRID_RERANK -> ranking == null
                                    ? List.of()
                                    : ranking.path("ranking")
                                            .valueStream()
                                            .map(c -> input.chunks()
                                                    .get(c.path("id").asLong()))
                                            .toList();
                            default -> throw new IllegalStateException();
                        };
                if (ordered.isEmpty()) continue;
                for (int topK : List.of(5, 10, 15, 20)) {
                    List<RankedChunk> candidates = P3BaselineRunner.finalPrefix(ordered, topK);
                    // A 使用原预算和四档 Final；B 固定 Top 20 后改变 Evidence Token 限额。
                    for (int budget : topK == 20 ? List.of(4000, 6000, 8000) : List.of(4000)) {
                        ObjectNode row = evaluate(input, sources, candidates, budget, 16000);
                        row.put("strategy", strategy.name());
                        rows.add(row);
                    }
                }
            }
        }
        LiveEvaluationRunner.JSON
                .writerWithDefaultPrettyPrinter()
                .writeValue(OUTPUT.resolve("replay.json").toFile(), result);
    }

    private static ObjectNode evaluate(
            Input input, List<Source> sources, List<RankedChunk> candidates, int budget, int maxCharacters) {
        ContextProperties properties = new ContextProperties();
        properties.setEstimatedTokenBudget(budget);
        properties.setMaxCharacters(maxCharacters);
        AssembledContext context = new ContextBuilder(properties).build(candidates);
        ObjectNode row = LiveEvaluationRunner.JSON.createObjectNode();
        row.put("questionId", input.question().questionId());
        row.put("finalTopK", candidates.size());
        row.put("evidenceBudget", budget);
        row.put("maxCharacters", maxCharacters);
        row.set("finalIds", LiveEvaluationRunner.JSON.valueToTree(ids(candidates)));
        row.set(
                "contextIds",
                LiveEvaluationRunner.JSON.valueToTree(context.selectedEvidence().stream()
                        .map(e -> e.chunkId().toString())
                        .toList()));
        row.put("evidenceEstimatedTokens", context.usage().estimatedTokens());
        row.put("evidenceCharacters", context.contextText().length());
        row.put("budgetExcluded", context.excludedByBudget());
        assertEquals(
                candidates.size(),
                context.excludedByBudget() + context.selectedEvidence().size());
        ContextProperties tokenOnly = new ContextProperties();
        tokenOnly.setEstimatedTokenBudget(budget);
        tokenOnly.setMaxCharacters(Integer.MAX_VALUE);
        AssembledContext withoutCharLimit = new ContextBuilder(tokenOnly).build(candidates);
        row.put(
                "characterLimitChangedSelection",
                !context.selectedEvidence().equals(withoutCharLimit.selectedEvidence()));
        row.set(
                "gold",
                LiveEvaluationRunner.JSON.valueToTree(P3BaselineRunner.scoreQuestion(
                        new RagExecutionResult(
                                new RetrievalResult(
                                        candidates, input.trace().retrieval().diagnostics()),
                                context,
                                null,
                                null),
                        input.question(),
                        sources,
                        candidates.size())));

        // 实际走生产单轮 Prompt 的预算校验，空 History/Memory，不实例化 Chat 客户端。
        try {
            Prompt prompt = GENERATOR.prompt(input.question().query(), context, null);
            String messages = String.join(
                    "", prompt.getInstructions().stream().map(Message::getText).toList());
            row.put(
                    "requestEstimatedTokensWithOutput",
                    new TokenEstimator(64).estimate(messages).estimatedTokens() + AnswerGenerator.MAX_OUTPUT_TOKENS);
            row.put("requestFits", true);
        } catch (AnswerGenerator.GenerationException failure) {
            assertEquals("INPUT_BUDGET_EXCEEDED", failure.error().name());
            row.put("requestFits", false);
        }
        return row;
    }
}
