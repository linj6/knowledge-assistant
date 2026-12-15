package com.lnjecit.knowledge.assistant.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import com.lnjecit.knowledge.assistant.evaluation.dataset.Sha256;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.memory.MemoryV2EvaluationTests.Dataset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import tools.jackson.databind.JsonNode;

class MemoryV2EmbeddingExperimentTests {
    private static final List<String> SPLITS = List.of("tuning", "acceptance", "historical");
    private static final int BATCH = SharedEmbeddingService.MAX_BATCH_SIZE;
    private static final int LIMIT = 100;

    record Budget(String split, int memoryInputs, int memoryRequests, int queryInputsAndRequests) {
        int requests() {
            return memoryRequests + queryInputsAndRequests;
        }
    }

    record Freeze(String datasetSha256, String tuningReportSha256, String strategy, double threshold) {}

    @Test
    void printsRequestPlan() throws Exception {
        Map<String, Boolean> known = new HashMap<>();
        int total = 0;
        for (String split : SPLITS) {
            Map<String, Boolean> pending = pending(MemoryV2EvaluationTests.load(split), split, known);
            Budget budget = budget(split, pending);
            System.out.println(budget + " requests=" + budget.requests());
            total += budget.requests();
            pending.forEach((input, memory) -> known.put(MemoryV2EvaluationTests.key(input), memory));
        }
        if (total > LIMIT) throw new IllegalStateException("D8 request budget exceeded");
        System.out.println("MEM-04B planned requests=" + total + ", MEM-04 remaining=" + (LIMIT - total));
    }

    @Test
    @EnabledIfSystemProperty(named = "memory.eval.pgvector-test", matches = "true")
    void scoresWithRealPgVector() throws Exception {
        try (MemoryEvaluationPgVector pgvector = new MemoryEvaluationPgVector()) {
            pgvector.start();
            assertEquals(.6, pgvector.applyAsDouble(new float[] {1, 0}, new float[] {3, 4}), 1e-12);
            assertEquals(0, pgvector.applyAsDouble(new float[] {1, 0}, new float[] {0, 1}));
        }
    }

    @Test
    void runsExplicitlyAuthorizedPhase() throws Exception {
        String split = System.getProperty("memory.eval.phase", "");
        if (split.isBlank()) return;
        if (!SPLITS.contains(split) || !split.equals(System.getProperty("memory.eval.live-authorized"))) {
            throw new IllegalStateException("Explicit LIVE authorization for this split is required");
        }
        Path root = Path.of(System.getProperty("memory.eval.output"))
                .toAbsolutePath()
                .normalize();
        if (!root.startsWith(Path.of("target").toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("Experiment output must be under target");
        }
        Files.createDirectories(root);
        Dataset data = MemoryV2EvaluationTests.load(split);
        Map<String, float[]> vectors = new HashMap<>();
        double threshold = .60; // 调参使用固定网格，此值仅供不参与扫描的 S0 输出。
        if (!"tuning".equals(split)) {
            Freeze freeze = MemoryV2EvaluationTests.JSON.readValue(
                    root.resolve("freeze.json").toFile(), Freeze.class);
            if (!MemoryV2EvaluationTests.FROZEN.equals(freeze.datasetSha256())
                    || !Sha256.file(root.resolve("tuning-report.json")).equals(freeze.tuningReportSha256())
                    || !"S3".equals(freeze.strategy())
                    || !MemoryV2EvaluationTests.THRESHOLDS.contains(freeze.threshold())) {
                throw new IllegalStateException("Invalid calibration freeze");
            }
            threshold = freeze.threshold();
            loadVectors(root, "tuning", vectors);
            if ("historical".equals(split)) {
                if (!Sha256.file(root.resolve("freeze.json"))
                        .equals(Files.readString(root.resolve("acceptance-freeze.sha256")))) {
                    throw new IllegalStateException("Acceptance must use the same calibration freeze");
                }
                loadVectors(root, "acceptance", vectors);
            }
        }
        Map<String, Boolean> pending = pending(data, split, vectors);
        Budget budget = budget(split, pending);
        Path ledger = root.resolve("requests.jsonl");
        long used = Files.isRegularFile(ledger)
                ? Files.readAllLines(ledger).stream()
                        .filter(line -> !line.isBlank())
                        .map(MemoryV2EvaluationTests.JSON::readTree)
                        .filter(event -> "attempt".equals(event.get("status").asText()))
                        .count()
                : 0;
        if (used + budget.requests() > LIMIT) throw new IllegalStateException("D8 request budget exceeded");
        ModelProperties properties = new ModelProperties();
        properties.setEnabled(true);
        properties.setApiKey(System.getenv("DASHSCOPE_API_KEY"));
        properties.setEmbeddingModel(SharedEmbeddingService.MODEL_ID);
        properties.setDimensions(1024);
        OpenAiEmbeddingModel model = spy(new ModelConfiguration().embeddingModel(properties));
        SharedEmbeddingService embedding = new SharedEmbeddingService(model);
        embedding.validateConfiguration();

        try (MemoryEvaluationPgVector pgvector = new MemoryEvaluationPgVector()) {
            pgvector.start();
            // 同一个实验目录按阶段执行一次。失败后保留账本，避免默认重发或覆盖首次结果。
            Files.writeString(
                    root.resolve(split + ".started"), Instant.now().toString(), StandardOpenOption.CREATE_NEW);
            if ("acceptance".equals(split)) {
                Files.writeString(
                        root.resolve("acceptance-freeze.sha256"),
                        Sha256.file(root.resolve("freeze.json")),
                        StandardOpenOption.CREATE_NEW);
            }
            log(
                    ledger,
                    Map.of(
                            "phase",
                            split,
                            "status",
                            "configuration",
                            "model",
                            properties.getEmbeddingModel(),
                            "dimensions",
                            1024,
                            "encoding",
                            "FLOAT",
                            "maxRetries",
                            0,
                            "timeoutSeconds",
                            properties.getTimeoutSeconds(),
                            "datasetSha256",
                            MemoryV2EvaluationTests.FROZEN,
                            "endpoint",
                            properties.getBaseUrl(),
                            "plannedRequests",
                            budget.requests()));
            doAnswer(call -> {
                        EmbeddingRequest request = call.getArgument(0);
                        List<String> hashes = request.getInstructions().stream()
                                .map(MemoryV2EvaluationTests::key)
                                .toList();
                        long start = System.nanoTime();
                        log(
                                ledger,
                                Map.of(
                                        "phase",
                                        split,
                                        "status",
                                        "attempt",
                                        "inputs",
                                        hashes,
                                        "at",
                                        Instant.now().toString()));
                        EmbeddingResponse response = (EmbeddingResponse) call.callRealMethod();
                        Map<String, Object> outcome = new LinkedHashMap<>();
                        outcome.put("phase", split);
                        outcome.put("status", "response");
                        outcome.put("inputs", hashes);
                        outcome.put("elapsedMs", (System.nanoTime() - start) / 1_000_000);
                        if (response.getMetadata() != null
                                && response.getMetadata().getUsage() != null) {
                            outcome.put("usage", response.getMetadata().getUsage());
                        }
                        log(ledger, outcome);
                        return response;
                    })
                    .when(model)
                    .call(any(EmbeddingRequest.class));

            List<String> memoryInputs = pending.entrySet().stream()
                    .filter(Map.Entry::getValue)
                    .map(Map.Entry::getKey)
                    .toList();
            for (int offset = 0; offset < memoryInputs.size(); offset += BATCH) {
                List<String> batch = memoryInputs.subList(offset, Math.min(memoryInputs.size(), offset + BATCH));
                List<float[]> result = embedding.embedBatch(batch);
                for (int index = 0; index < batch.size(); index++) {
                    vectors.put(MemoryV2EvaluationTests.key(batch.get(index)), result.get(index));
                }
            }
            for (Map.Entry<String, Boolean> entry : pending.entrySet()) {
                if (!entry.getValue())
                    vectors.put(MemoryV2EvaluationTests.key(entry.getKey()), embedding.embed(entry.getKey()));
            }
            Path vectorFile = root.resolve(split + "-vectors.json");
            MemoryV2EvaluationTests.JSON.writeValue(vectorFile.toFile(), vectors);
            Map<String, Object> report = MemoryV2EvaluationTests.evaluate(data, split, vectors, threshold, pgvector);
            report.put("vectorCacheSha256", Sha256.file(vectorFile));
            MemoryV2EvaluationTests.JSON
                    .writerWithDefaultPrettyPrinter()
                    .writeValue(root.resolve(split + "-report.json").toFile(), report);
        }
    }

    private static Budget budget(String split, Map<String, Boolean> pending) {
        int memories =
                (int) pending.values().stream().filter(Boolean::booleanValue).count();
        return new Budget(split, memories, (memories + BATCH - 1) / BATCH, pending.size() - memories);
    }

    private static Map<String, Boolean> pending(Dataset data, String split, Map<String, ?> known) {
        Map<String, Boolean> pending = new LinkedHashMap<>();
        MemoryV2EvaluationTests.inputs(data, split).forEach((input, memory) -> {
            if (!known.containsKey(MemoryV2EvaluationTests.key(input))) pending.put(input, memory);
        });
        return pending;
    }

    private static void loadVectors(Path root, String split, Map<String, float[]> vectors) throws Exception {
        Path path = root.resolve(split + "-vectors.json");
        JsonNode report = MemoryV2EvaluationTests.JSON.readTree(
                root.resolve(split + "-report.json").toFile());
        if (!Sha256.file(path).equals(report.path("vectorCacheSha256").asText())
                || !MemoryV2EvaluationTests.FROZEN.equals(
                        report.path("datasetSha256").asText())
                || !split.equals(report.path("split").asText())) {
            throw new IllegalStateException("Vector cache provenance mismatch");
        }
        JsonNode data = MemoryV2EvaluationTests.JSON.readTree(path.toFile());
        for (String hash : data.propertyNames()) {
            float[] vector = MemoryV2EvaluationTests.JSON.treeToValue(data.get(hash), float[].class);
            double norm = 0;
            for (float value : vector) norm += (double) value * value;
            if (!hash.matches("[a-f0-9]{64}") || vector.length != 1024 || !Double.isFinite(norm) || norm == 0) {
                throw new IllegalStateException("Invalid cached vector");
            }
            vectors.put(hash, vector);
        }
    }

    private static void log(Path ledger, Map<String, ?> event) throws Exception {
        Files.writeString(
                ledger,
                MemoryV2EvaluationTests.JSON.writeValueAsString(event) + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }
}
