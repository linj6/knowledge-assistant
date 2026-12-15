package com.lnjecit.knowledge.assistant.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.evaluation.dataset.Sha256;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.memory.MemoryEvaluationMetrics.Average;
import com.lnjecit.knowledge.assistant.memory.MemoryEvaluationMetrics.Counts;
import com.lnjecit.knowledge.assistant.memory.MemoryEvaluationMetrics.Gold;
import com.lnjecit.knowledge.assistant.memory.MemoryEvaluationReplay.Stages;
import com.lnjecit.knowledge.assistant.memory.MemoryEvaluationReplay.Strategy;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToDoubleBiFunction;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class MemoryV2EvaluationTests {
    static final String FROZEN = "8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5";
    static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path DATASET = Path.of("evaluation/memory-v2");
    static final List<Double> THRESHOLDS = List.of(.50, .55, .60, .65, .70, .75, .80);

    record Question(
            String id,
            String scenario,
            String text,
            List<String> history,
            Gold gold,
            boolean emptyTopic,
            Set<Long> s4Unavailable,
            Set<Long> priorTopic) {
        List<String> recent() {
            List<String> recent = new ArrayList<>(history);
            Collections.reverse(recent);
            return recent;
        }
    }

    record Dataset(List<UserMemory> corpus, List<Question> questions) {}

    record Row(
            String id,
            String scenario,
            boolean expectedEmptyTopic,
            List<Long> ids,
            List<Long> topicIds,
            List<Long> recalledPriorTopicIds,
            Counts topic,
            Counts all,
            long estimatedTokens) {}

    record Summary(
            Average precision,
            Average requiredRecall,
            Average f1,
            Counts micro,
            Double microPrecision,
            Double microRequiredRecall,
            Double microF1,
            long completelyMissedRequired,
            long correctEmptyTopic,
            long expectedEmptyTopic,
            Double noHitAccuracy,
            int irrelevant,
            int returned,
            Double irrelevantRatio) {}

    @Test
    void validatesD8Boundaries() {
        Gold both = new Gold(Set.of(1L), Set.of(2L));
        Counts empty = MemoryEvaluationMetrics.counts(List.of(), both);
        assertNull(empty.precision());
        assertEquals(0.0, empty.recall());
        assertNull(empty.f1());
        Counts zero = MemoryEvaluationMetrics.counts(List.of(3L), both);
        assertEquals(0.0, zero.f1());
        Counts optional = MemoryEvaluationMetrics.counts(List.of(2L), new Gold(Set.of(), Set.of(2L)));
        assertEquals(1.0, optional.precision());
        assertNull(optional.recall());
        assertNull(optional.f1());
        Counts irrelevant = MemoryEvaluationMetrics.counts(List.of(), new Gold(Set.of(), Set.of()));
        assertNull(irrelevant.precision());
        assertNull(irrelevant.recall());
        assertNull(irrelevant.f1());
        Counts positive = MemoryEvaluationMetrics.counts(List.of(1L, 3L), both);
        assertEquals(2.0 / 3, positive.f1());
        List<Counts> rows = List.of(empty, zero, optional, irrelevant, positive);
        assertEquals(new Average(.5, 3, 2), MemoryEvaluationMetrics.macro(rows, Counts::precision));
        assertEquals(new Average(1.0 / 3, 3, 2), MemoryEvaluationMetrics.macro(rows, Counts::recall));
        assertEquals(new Average(1.0 / 3, 2, 3), MemoryEvaluationMetrics.macro(rows, Counts::f1));
        assertEquals(new Counts(4, 2, 3, 1), MemoryEvaluationMetrics.micro(rows));
    }

    @Test
    void replaysFrozenDataOffline() throws Exception {
        for (String split : List.of("tuning", "acceptance", "historical")) {
            Dataset data = load(split);
            Map<String, float[]> vectors = new HashMap<>();
            for (String input : inputs(data, split).keySet()) {
                float[] vector = new float[1024];
                vector[0] = 1;
                vectors.put(key(input), vector);
            }
            evaluate(data, split, vectors, .60);
        }
        Dataset history = load("historical");
        List<List<Long>> expected = List.of(
                List.of(104L, 105L, 101L, 102L),
                List.of(103L, 101L, 102L),
                List.of(106L, 101L, 102L),
                List.of(107L, 101L, 102L),
                List.of(101L, 102L),
                List.of(109L, 101L, 102L));
        assertEquals(
                expected,
                history.questions().stream()
                        .map(q -> ids(MemoryEvaluationReplay.baseline(history.corpus(), q.text())
                                .selected()))
                        .toList());
        Dataset acceptance = load("acceptance");
        Question s4 = acceptance.questions().stream()
                .filter(q -> !q.s4Unavailable().isEmpty())
                .findFirst()
                .orElseThrow();
        float[] query = {1, 0};
        float[] below = {0, 1};
        Map<Long, float[]> ready = new HashMap<>();
        acceptance.corpus().forEach(memory -> ready.put(memory.getId(), below));
        assertTrue(!ids(MemoryEvaluationReplay.semantic(acceptance.corpus(), s4.text(), s4.recent(), query, ready, .60)
                        .candidates())
                .contains(224L));
        ready.remove(224L);
        assertTrue(ids(MemoryEvaluationReplay.semantic(acceptance.corpus(), s4.text(), s4.recent(), query, ready, .60)
                        .candidates())
                .contains(224L));
    }

    static Dataset load(String split) throws Exception {
        StringBuilder manifest = new StringBuilder();
        for (String name : List.of("cases.json", "corpus.json", "review.md")) {
            manifest.append(Sha256.file(DATASET.resolve(name)))
                    .append("  ")
                    .append(name)
                    .append('\n');
        }
        if (!FROZEN.equals(key(manifest.toString()))) throw new IllegalStateException("Frozen dataset mismatch");
        boolean historical = "historical".equals(split);
        Path corpus = historical ? Path.of("evaluation/mem-05a/samples.json") : DATASET.resolve("corpus.json");
        if (historical
                && !"df2be4f6f74dfc8a5d7a3cf8db0d43ac6ed1d36228266c587b2c40fcfe48cbaf"
                        .equals(key(Files.readString(corpus).replace("\r\n", "\n")))) {
            throw new IllegalStateException("Historical dataset mismatch");
        }
        List<UserMemory> memories = new ArrayList<>();
        JSON.readTree(corpus.toFile())
                .get("memories")
                .forEach(node -> memories.add(JSON.treeToValue(node, UserMemory.class)));
        List<Question> questions = new ArrayList<>();
        JSON.readTree(DATASET.resolve("cases.json").toFile())
                .get(historical ? "historical" : "newQuestions")
                .forEach(node -> {
                    if (!split.equals(node.get("split").asText())) return;
                    List<String> history = new ArrayList<>();
                    node.get("history")
                            .forEach(entry -> history.add(entry.get("content").asText()));
                    Gold gold = new Gold(
                            goldIds(node.get("gold").get("REQUIRED")),
                            goldIds(node.get("gold").get("OPTIONAL")));
                    Set<Long> s4 = new LinkedHashSet<>();
                    node.path("s4CandidateUnavailableIds").forEach(id -> s4.add(id.asLong()));
                    Set<Long> priorTopic = new LinkedHashSet<>();
                    node.path("priorTopicMemoryIds").forEach(id -> priorTopic.add(id.asLong()));
                    questions.add(new Question(
                            node.get("id").asText(),
                            node.path("scenario").asText("历史"),
                            node.get("question").asText(),
                            history,
                            gold,
                            node.path("expectedEmptyTopic").asBoolean(),
                            s4,
                            priorTopic));
                });
        int expected =
                switch (split) {
                    case "tuning" -> 12;
                    case "acceptance" -> 18;
                    case "historical" -> 6;
                    default -> throw new IllegalArgumentException("Unknown split");
                };
        assertEquals(expected, questions.size());
        return new Dataset(memories, questions);
    }

    private static Set<Long> goldIds(JsonNode labels) {
        return labels.propertyNames().stream().map(Long::valueOf).collect(Collectors.toSet());
    }

    static String key(String text) {
        return Sha256.digest(text.getBytes(StandardCharsets.UTF_8));
    }

    static Map<String, Boolean> inputs(Dataset data, String split) {
        Map<String, Boolean> inputs = new LinkedHashMap<>();
        data.corpus().stream()
                .filter(UserMemory::getEnabled)
                .filter(memory -> !memory.getType().isGlobal())
                .map(MemoryEvaluationReplay::memoryInput)
                .forEach(input -> inputs.put(input, true));
        for (Question q : data.questions()) {
            List<Strategy> strategies =
                    "tuning".equals(split) ? List.of(Strategy.S1, Strategy.S2, Strategy.S3) : List.of(Strategy.S3);
            for (Strategy strategy : strategies) {
                inputs.putIfAbsent(MemoryEvaluationReplay.query(strategy, q.text(), q.recent()), false);
            }
        }
        return inputs;
    }

    static Map<String, Object> evaluate(Dataset data, String split, Map<String, float[]> vectors, double threshold) {
        return evaluate(data, split, vectors, threshold, MemoryEvaluationReplay::similarity);
    }

    static Map<String, Object> evaluate(
            Dataset data,
            String split,
            Map<String, float[]> vectors,
            double threshold,
            ToDoubleBiFunction<float[], float[]> scorer) {
        Set<Long> topic = data.corpus().stream()
                .filter(memory -> !memory.getType().isGlobal())
                .map(UserMemory::getId)
                .collect(Collectors.toSet());
        Map<Long, float[]> ready = new HashMap<>();
        data.corpus().stream()
                .filter(UserMemory::getEnabled)
                .filter(memory -> topic.contains(memory.getId()))
                .forEach(memory ->
                        ready.put(memory.getId(), vector(vectors, MemoryEvaluationReplay.memoryInput(memory))));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("datasetSha256", FROZEN);
        report.put("split", split);
        report.put(
                "injectionContext",
                "Production AnswerGenerator with stub Chat, empty evidence and synthetic assistant history");
        report.put("S0", replay(data, Strategy.S0, threshold, vectors, ready, topic, scorer));
        if ("tuning".equals(split)) {
            for (Strategy strategy : List.of(Strategy.S1, Strategy.S2, Strategy.S3)) {
                Map<String, Object> thresholds = new LinkedHashMap<>();
                for (double candidate : THRESHOLDS) {
                    thresholds.put(
                            Double.toString(candidate),
                            replay(data, strategy, candidate, vectors, ready, topic, scorer));
                }
                report.put(strategy.name(), thresholds);
            }
        } else {
            report.put("S3", replay(data, Strategy.S3, threshold, vectors, ready, topic, scorer));
            if ("acceptance".equals(split))
                report.put("S4", replay(data, Strategy.S4, threshold, vectors, ready, topic, scorer));
        }
        return report;
    }

    private static Map<String, Object> replay(
            Dataset data,
            Strategy strategy,
            double threshold,
            Map<String, float[]> vectors,
            Map<Long, float[]> ready,
            Set<Long> topic,
            ToDoubleBiFunction<float[], float[]> scorer) {
        Map<String, List<Row>> stages = new LinkedHashMap<>();
        stages.put("candidateRecall", new ArrayList<>());
        stages.put("budgetSelection", new ArrayList<>());
        stages.put("actualInjection", new ArrayList<>());
        Map<String, String> queryInputs = new LinkedHashMap<>();
        for (Question q : data.questions()) {
            if (strategy == Strategy.S4 && q.s4Unavailable().isEmpty()) continue;
            Stages result;
            if (strategy == Strategy.S0) {
                queryInputs.put(q.id(), key(q.text()));
                result = MemoryEvaluationReplay.baseline(data.corpus(), q.text());
            } else {
                Map<Long, float[]> available = new HashMap<>(ready);
                if (strategy == Strategy.S4) q.s4Unavailable().forEach(available::remove);
                String query = MemoryEvaluationReplay.query(strategy, q.text(), q.recent());
                queryInputs.put(q.id(), key(query));
                result = MemoryEvaluationReplay.semantic(
                        data.corpus(), q.text(), q.recent(), vector(vectors, query), available, threshold, scorer);
            }
            stages.get("candidateRecall").add(row(q, result.candidates(), topic));
            stages.get("budgetSelection").add(row(q, result.selected(), topic));
            stages.get("actualInjection").add(row(q, injected(q, result.selected()), topic));
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("threshold", strategy == Strategy.S0 ? "not-applicable" : threshold);
        report.put("queryInputSha256", queryInputs);
        stages.forEach((stage, rows) -> {
            Map<String, Summary> scenarios = new LinkedHashMap<>();
            rows.stream()
                    .collect(Collectors.groupingBy(Row::scenario, LinkedHashMap::new, Collectors.toList()))
                    .forEach((scenario, samples) -> scenarios.put(scenario, summarize(samples)));
            report.put(stage, Map.of("rows", rows, "summary", summarize(rows), "byScenario", scenarios));
        });
        return report;
    }

    private static float[] vector(Map<String, float[]> vectors, String input) {
        float[] vector = vectors.get(key(input));
        if (vector == null) throw new IllegalArgumentException("Missing cached vector: " + key(input));
        return vector;
    }

    private static List<RecalledMemory> injected(Question question, List<RecalledMemory> selected) {
        ChatModel chat = mock(ChatModel.class);
        when(chat.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("{}")))));
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("offlineChat", chat);
        AssembledContext context =
                new AssembledContext("[]", List.of(), Map.of(), new TokenEstimator(0).estimate("[]"), 0, 0, 0);
        List<HistoryTurn> history = question.history().stream()
                .map(text -> new HistoryTurn(text, "离线占位回答"))
                .toList();
        List<Long> ids = new AnswerGenerator(beans.getBeanProvider(ChatModel.class))
                .generate(question.text(), context, history, selected).memoryTrace().memories().stream()
                        .map(item -> Long.parseLong(item.id()))
                        .toList();
        return selected.stream().filter(memory -> ids.contains(memory.id())).toList();
    }

    private static Row row(Question q, List<RecalledMemory> result, Set<Long> topic) {
        List<Long> ids = ids(result);
        List<Long> topics = ids.stream().filter(topic::contains).toList();
        Gold topicGold = new Gold(
                q.gold().required().stream().filter(topic::contains).collect(Collectors.toSet()),
                q.gold().optional().stream().filter(topic::contains).collect(Collectors.toSet()));
        return new Row(
                q.id(),
                q.scenario(),
                q.emptyTopic(),
                ids,
                topics,
                topics.stream().filter(q.priorTopic()::contains).toList(),
                MemoryEvaluationMetrics.counts(topics, topicGold),
                MemoryEvaluationMetrics.counts(ids, q.gold()),
                MemoryEvaluationReplay.tokens(result));
    }

    private static List<Long> ids(List<RecalledMemory> result) {
        return result.stream().map(RecalledMemory::id).toList();
    }

    private static Summary summarize(List<Row> rows) {
        List<Counts> counts = rows.stream().map(Row::topic).toList();
        Counts micro = MemoryEvaluationMetrics.micro(counts);
        Counts all = MemoryEvaluationMetrics.micro(rows.stream().map(Row::all).toList());
        int expectedEmpty = (int) rows.stream().filter(Row::expectedEmptyTopic).count();
        long correctEmpty = rows.stream()
                .filter(Row::expectedEmptyTopic)
                .filter(row -> row.topicIds().isEmpty())
                .count();
        long missed = counts.stream()
                .filter(count -> count.required() > 0 && count.requiredFound() == 0)
                .count();
        int irrelevant = all.returned() - all.relevant();
        return new Summary(
                MemoryEvaluationMetrics.macro(counts, Counts::precision),
                MemoryEvaluationMetrics.macro(counts, Counts::recall),
                MemoryEvaluationMetrics.macro(counts, Counts::f1),
                micro,
                micro.precision(),
                micro.recall(),
                micro.f1(),
                missed,
                correctEmpty,
                expectedEmpty,
                MemoryEvaluationMetrics.ratio(correctEmpty, expectedEmpty),
                irrelevant,
                all.returned(),
                MemoryEvaluationMetrics.ratio(irrelevant, all.returned()));
    }
}
