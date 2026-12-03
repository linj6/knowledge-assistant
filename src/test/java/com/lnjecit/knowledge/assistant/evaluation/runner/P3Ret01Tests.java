package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lnjecit.knowledge.assistant.evaluation.metrics.EvidenceMetrics.Source;
import com.lnjecit.knowledge.assistant.evaluation.runner.P3BaselineRunner.Question;
import com.lnjecit.knowledge.assistant.evaluation.runner.P3BaselineRunner.QuestionScores;
import com.lnjecit.knowledge.assistant.rag.RagService.RagExecutionResult;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.context.ContextProperties;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class P3Ret01Tests {
    private static final Path GOLD = Path.of("evaluation/p3-baseline-01a");
    private static final Path ARCHIVES = Path.of(".local/evaluation/p3-baseline-01b");
    private static final Path OUTPUT = Path.of(".local/evaluation/p3-ret-01");
    private static final ContextBuilder BUILDER = new ContextBuilder(new ContextProperties());

    record Input(
            Question question,
            JsonNode baseline,
            RagTrace trace,
            Map<Long, RankedChunk> chunks,
            JsonNode originalContext) {}

    @Test
    @EnabledIfSystemProperty(named = "p3.ret01", matches = "true")
    void replayFrozenMatrix() throws Exception {
        JsonNode baseline = read(Path.of("evaluation/p3-baseline-01b/results.json"));
        List<Input> inputs = loadInputs(baseline);
        List<Source> sources = sources();
        // 十题基准全部通过后，才执行其他配置。
        ObjectNode output = LiveEvaluationRunner.JSON.createObjectNode();
        output.put("snapshotHash", baseline.path("snapshotHash").asText());
        output.put("goldSha256", baseline.path("goldSha256").asText());
        ObjectNode hashes = output.putObject("archiveHashes");
        for (Input input : inputs) {
            hashes.put(
                    input.question().questionId(),
                    input.baseline().path("archiveSha256").asText());
        }
        ArrayNode configs = output.putArray("configurations");
        configs.add(run(inputs, sources, RetrievalStrategy.HYBRID_RRF, 60, 5, true));
        for (RetrievalStrategy strategy :
                List.of(RetrievalStrategy.VECTOR, RetrievalStrategy.BM25, RetrievalStrategy.HYBRID_RRF)) {
            for (int rrfK : strategy == RetrievalStrategy.HYBRID_RRF ? List.of(20, 60) : List.of(60)) {
                for (int topK : List.of(5, 10, 15, 20)) {
                    if (strategy == RetrievalStrategy.HYBRID_RRF && rrfK == 60 && topK == 5) continue;
                    configs.add(run(inputs, sources, strategy, rrfK, topK, false));
                }
            }
        }
        assertEquals(16, configs.size());
        Files.createDirectories(OUTPUT);
        LiveEvaluationRunner.JSON
                .writerWithDefaultPrettyPrinter()
                .writeValue(OUTPUT.resolve("replay.json").toFile(), output);
    }

    static List<Source> sources() throws Exception {
        return read(GOLD.resolve("published-snapshot.json"))
                .path("documents")
                .valueStream()
                .map(doc -> new Source(
                        doc.path("documentId").asLong(),
                        doc.path("indexVersionId").asLong(),
                        doc.path("path").asText(),
                        doc.path("sourceSha256").asText()))
                .toList();
    }

    static List<Input> loadInputs(JsonNode baseline) throws Exception {
        Path goldFile = GOLD.resolve("gold.json");
        assertEquals(baseline.path("goldSha256").asText(), sha256(Files.readAllBytes(goldFile)));
        List<Question> questions = P3BaselineRunner.load(goldFile).questions();
        assertEquals(10, questions.size());
        List<Input> inputs = new ArrayList<>();
        for (Question question : questions) {
            JsonNode expected = baseline.path("questions").get(inputs.size());
            assertEquals(question.questionId(), expected.path("questionId").asText());
            assertEquals(question.query(), expected.path("query").asText());
            byte[] bytes = readArchive(ARCHIVES.resolve(question.questionId() + ".json"));
            assertEquals(expected.path("archiveSha256").asText(), sha256(bytes));
            JsonNode archive = LiveEvaluationRunner.JSON.readTree(bytes);
            assertEquals(question.questionId(), archive.path("questionId").asText());
            JsonNode execution = archive.path("execution");
            RagTrace trace = LiveEvaluationRunner.JSON.treeToValue(execution.path("trace"), RagTrace.class);
            assertEquals(
                    baseline.path("snapshotHash").asText(),
                    trace.retrieval().diagnostics().snapshotHash());
            assertEquals(RetrievalParameters.defaults(), trace.retrieval().parameters());
            assertEquals(
                    RetrievalStrategy.HYBRID_RRF,
                    trace.retrieval().diagnostics().actualStrategy());
            Map<Long, RankedChunk> chunks = new TreeMap<>();
            for (JsonNode chunk : archive.path("sourceChunks")) {
                RankedChunk ranked = LiveEvaluationRunner.JSON.treeToValue(chunk, RankedChunk.class);
                assertTrue(chunks.putIfAbsent(ranked.chunkId(), ranked) == null);
            }
            for (RetrievalDiagnostics.Stage stage :
                    trace.retrieval().diagnostics().stages()) {
                if (stage.phase() != RetrievalDiagnostics.Phase.VECTOR
                        && stage.phase() != RetrievalDiagnostics.Phase.BM25) continue;
                assertEquals(20, stage.candidates().size());
                assertEquals(
                        20,
                        stage.candidates().stream()
                                .map(RetrievalDiagnostics.Candidate::chunkId)
                                .distinct()
                                .count());
                for (int index = 0; index < 20; index++) {
                    RetrievalDiagnostics.Candidate candidate =
                            stage.candidates().get(index);
                    assertEquals(index + 1, candidate.rank());
                    assertTrue(chunks.containsKey(candidate.chunkId()));
                }
            }
            inputs.add(new Input(question, expected, trace, chunks, execution.path("context")));
        }

        return List.copyOf(inputs);
    }

    private static ObjectNode run(
            List<Input> inputs,
            List<Source> sources,
            RetrievalStrategy strategy,
            int rrfK,
            int topK,
            boolean baselineCheck) {
        RetrievalParameters parameters = new RetrievalParameters(20, 20, rrfK, 20, topK);
        ObjectNode config = LiveEvaluationRunner.JSON.createObjectNode();
        config.put("strategy", strategy.name());
        config.set("parameters", LiveEvaluationRunner.JSON.valueToTree(parameters));
        ArrayNode rows = config.putArray("questions");
        for (Input input : inputs) {
            List<RankedChunk> ranked = P3BaselineRunner.replay(input.trace(), input.chunks(), strategy, parameters);
            assertEquals(topK, ranked.size());
            AssembledContext context = BUILDER.build(ranked);
            RetrievalResult retrieval =
                    new RetrievalResult(ranked, input.trace().retrieval().diagnostics());
            QuestionScores score = P3BaselineRunner.scoreQuestion(
                    new RagExecutionResult(retrieval, context, null, null), input.question(), sources, topK);
            ObjectNode row = rows.addObject();
            row.put("questionId", input.question().questionId());
            row.set(
                    "finalIds",
                    LiveEvaluationRunner.JSON.valueToTree(ranked.stream()
                            .map(chunk -> chunk.chunkId().toString())
                            .toList()));
            row.set(
                    "contextIds",
                    LiveEvaluationRunner.JSON.valueToTree(context.selectedEvidence().stream()
                            .map(evidence -> evidence.chunkId().toString())
                            .toList()));
            row.put("evidenceEstimatedTokens", context.usage().estimatedTokens());
            row.put("evidenceCharacters", context.contextText().length());
            row.put("budgetExcluded", context.excludedByBudget());
            row.set("gold", LiveEvaluationRunner.JSON.valueToTree(score));
            assertEquals(topK, context.selectedEvidence().size() + context.excludedByBudget());
            if (baselineCheck) {
                assertEquals(input.baseline().path("budgetExcluded").asInt(), context.excludedByBudget());
                assertEquals(input.originalContext().path("contextText").asText(), context.contextText());
                assertEquals(
                        input.originalContext().path("selectedEvidence"),
                        LiveEvaluationRunner.JSON.valueToTree(context.selectedEvidence()));
                assertEquals(
                        input.originalContext()
                                .path("usage")
                                .path("estimatedTokens")
                                .asInt(),
                        context.usage().estimatedTokens());
                assertEquals(
                        input.baseline()
                                .path("candidateIds")
                                .path("FINAL")
                                .valueStream()
                                .map(JsonNode::asText)
                                .toList(),
                        row.path("finalIds").valueStream().map(JsonNode::asText).toList());
                JsonNode coverage = input.baseline().path("automaticCoverage");
                assertEquals(coverage.path("FINAL").path("recall").asDouble(), score.finalRecall());
                assertEquals(coverage.path("CONTEXT").path("recall").asDouble(), score.contextRecall());
                assertEquals(coverage.path("FINAL").path("cec").asInt(), score.finalCec());
                assertEquals(coverage.path("CONTEXT").path("cec").asInt(), score.contextCec());
            }
        }
        return config;
    }

    static byte[] readArchive(Path path) throws IOException {
        try {
            return Files.readAllBytes(path);
        } catch (NoSuchFileException missing) {
            throw new IOException("缺少实验原始归档：" + path + "。请从已核验的备份恢复该文件后重试。", missing);
        }
    }

    static JsonNode read(Path path) throws Exception {
        return LiveEvaluationRunner.JSON.readTree(Files.readAllBytes(path));
    }

    static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
