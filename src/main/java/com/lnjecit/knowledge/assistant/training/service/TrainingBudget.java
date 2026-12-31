package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class TrainingBudget {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Resource {
        CHAT,
        TOKENS,
        RETRIEVAL,
        EMBEDDING,
        RERANK
    }

    public enum Node {
        PLANNING(12000, 4096),
        REPLANNING(16000, 4096),
        INTENT_RECOGNITION(4000, 512),
        QUESTIONING(8000, 1536),
        ASSESSING(12000, 2048),
        EXPLAINING(12000, 3072),
        COMPACTION(16000, 2048),
        REPORTING(24000, 4096);

        final int total;
        final int output;

        Node(int total, int output) {
            this.total = total;
            this.output = output;
        }
    }

    public enum Attempt {
        NORMAL,
        TRANSIENT_RETRY,
        STRUCTURE_REPAIR,
        SUPPLEMENT
    }

    public enum Outcome {
        PENDING,
        KNOWN,
        RELEASED,
        UNKNOWN
    }

    private static final long[] TASK = {300, 3000000, 300, 1000, 1000};
    private static final long[] EXECUTION = {4, 64000, 3, 12, 6};

    public record Call(Resource resource, Node node, Attempt attempt, long sequence, long input, long output) {
        public Call {
            Objects.requireNonNull(resource);
            Objects.requireNonNull(node);
            Objects.requireNonNull(attempt);
            if (sequence < 0
                    || input < 0
                    || output < 0
                    || resource == Resource.TOKENS
                    || (resource != Resource.CHAT && (input != 0 || output != 0))
                    || (resource == Resource.CHAT
                            && (output > node.output || Math.addExact(input, output) > node.total))
                    || (attempt == Attempt.SUPPLEMENT && resource != Resource.RETRIEVAL)
                    || (attempt == Attempt.STRUCTURE_REPAIR && resource != Resource.CHAT)) {
                throw new IllegalArgumentException("Invalid training call budget");
            }
        }
    }

    final ObjectNode data;
    final ObjectNode calls;
    final long chainId;

    private TrainingBudget(ObjectNode data, ObjectNode calls, long chainId) {
        this.data = data;
        this.calls = calls;
        this.chainId = chainId;
    }

    static String initialTask() {
        return initial(TASK).toString();
    }

    static String initialExecution(long id) {
        ObjectNode budget = initial(EXECUTION).put("chainId", id);
        budget.putObject("calls");
        return budget.toString();
    }

    private static ObjectNode initial(long[] limits) {
        ObjectNode budget = JSON.createObjectNode().put("schemaVersion", 1);
        ObjectNode limit = budget.putObject("limit");
        for (Resource resource : Resource.values()) {
            limit.put(resource.name(), limits[resource.ordinal()]);
        }
        for (String field : new String[] {"added", "known", "pending", "unknown"}) {
            ObjectNode vector = budget.putObject(field);
            for (Resource resource : Resource.values()) {
                vector.put(resource.name(), 0);
            }
        }
        return budget;
    }

    static boolean hasLedger(String value) {
        return !JSON.readTree(value).equals(JSON.createObjectNode().put("schemaVersion", 1));
    }

    static TrainingBudget readTask(String value) {
        return read(value, TASK);
    }

    static TrainingBudget readExecution(String value) {
        return read(value, EXECUTION);
    }

    private static TrainingBudget read(String value, long[] limits) {
        if (value == null) {
            throw invalid();
        }
        ObjectNode budget = object(JSON.readTree(value));
        if (number(budget.get("schemaVersion")) != 1) {
            throw invalid();
        }
        boolean execution = limits == EXECUTION;
        ObjectNode calls = execution ? object(budget.get("calls")) : null;
        long chain = execution ? number(budget.get("chainId")) : 0;
        if (execution && chain == 0) {
            throw invalid();
        }
        TrainingBudget ledger = new TrainingBudget(budget, calls, chain);
        for (Resource resource : Resource.values()) {
            if (ledger.amount("limit", resource) != limits[resource.ordinal()]) {
                throw invalid();
            }
            if (execution && ledger.amount("added", resource) != 0) {
                throw invalid();
            }
            ledger.remaining(resource);
        }
        if (execution) {
            ledger.validateCalls();
        }
        return ledger;
    }

    private void validateCalls() {
        long[][] totals = new long[3][Resource.values().length];
        for (Map.Entry<String, JsonNode> entry : calls.properties()) {
            ObjectNode call = object(entry.getValue());
            Resource resource = Resource.valueOf(string(call.get("resource")));
            Outcome outcome = Outcome.valueOf(string(call.get("outcome")));
            Attempt attempt = Attempt.valueOf(string(call.get("attempt")));
            Node node = Node.valueOf(string(call.get("node")));
            String step = string(call.get("step"));
            long execution = number(call.get("execution"));
            long generation = number(call.get("generation"));
            long sequence = number(call.get("sequence"));
            long reserved = number(call.get("tokens"));
            if (execution == 0
                    || generation == 0
                    || !entry.getKey().equals(key(execution, generation, step, sequence, resource))
                    || resource == Resource.TOKENS
                    || (resource != Resource.CHAT && reserved != 0)
                    || reserved > node.total
                    || (attempt == Attempt.SUPPLEMENT && resource != Resource.RETRIEVAL)
                    || (attempt == Attempt.STRUCTURE_REPAIR && resource != Resource.CHAT)) {
                throw invalid();
            }
            if (outcome != Outcome.RELEASED) {
                int index =
                        switch (outcome) {
                            case KNOWN -> 0;
                            case PENDING -> 1;
                            case UNKNOWN -> 2;
                            case RELEASED -> throw invalid();
                        };
                long tokens = outcome == Outcome.KNOWN
                        ? Math.addExact(number(call.get("actualInput")), number(call.get("actualOutput")))
                        : reserved;
                if (outcome == Outcome.KNOWN && resource != Resource.CHAT && tokens != 0) {
                    throw invalid();
                }
                if (outcome == Outcome.KNOWN || outcome == Outcome.UNKNOWN) {
                    TrainingCallBudget.FeeKind kind = TrainingCallBudget.FeeKind.valueOf(string(call.get("feeKind")));
                    if (kind == TrainingCallBudget.FeeKind.UNKNOWN) {
                        if (call.has("feeMicros")) {
                            throw invalid();
                        }
                    } else {
                        number(call.get("feeMicros"));
                    }
                }
                totals[index][resource.ordinal()] = Math.incrementExact(totals[index][resource.ordinal()]);
                totals[index][Resource.TOKENS.ordinal()] =
                        Math.addExact(totals[index][Resource.TOKENS.ordinal()], tokens);
            }
        }
        String[] fields = {"known", "pending", "unknown"};
        for (int index = 0; index < fields.length; index++) {
            for (Resource resource : Resource.values()) {
                if (amount(fields[index], resource) != totals[index][resource.ordinal()]) {
                    throw invalid();
                }
            }
        }
    }

    static String key(long execution, long generation, String step, long sequence, Resource resource) {
        return execution + ":" + generation + ":" + step + ":" + sequence + ":" + resource;
    }

    void addAllowance(Resource resource, long delta) {
        if (delta <= 0) {
            throw invalid();
        }
        change("added", resource, delta);
        remaining(resource);
    }

    boolean permitsPlanning(TrainingPlanningNode.Request request, RetrievalStrategy strategy) {
        return hasPlanningResources(request, strategy) && remaining(Resource.TOKENS) >= request.minimumTokens();
    }

    boolean planningExhausted(TrainingPlanningNode.Request request, RetrievalStrategy strategy) {
        long minimum = request.minimumTokens();
        // 节点请求本身越过硬上限不能作为原逻辑链 Token 耗尽的依据。
        return !hasPlanningResources(request, strategy)
                || (minimum <= request.node().total && remaining(Resource.TOKENS) < minimum);
    }

    private boolean hasPlanningResources(TrainingPlanningNode.Request request, RetrievalStrategy strategy) {
        return remaining(Resource.CHAT) > 0
                && (!request.local()
                        || (remaining(Resource.RETRIEVAL) > 0
                                && remaining(Resource.EMBEDDING) > 0
                                && (strategy != RetrievalStrategy.HYBRID_RERANK || remaining(Resource.RERANK) > 0)));
    }

    static RetrievalStrategy requireTrainingStrategy(RetrievalStrategy strategy) {
        if (strategy != RetrievalStrategy.HYBRID_RRF && strategy != RetrievalStrategy.HYBRID_RERANK) {
            throw new IllegalArgumentException("Invalid assistant.training.retrieval.strategy");
        }
        return strategy;
    }

    RetrievalStrategy effectiveRetrievalStrategy(RetrievalStrategy configured) {
        JsonNode stored = data.get("retrievalStrategy");
        if (stored != null) {
            try {
                return requireTrainingStrategy(RetrievalStrategy.valueOf(stored.asText()));
            } catch (IllegalArgumentException invalid) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
            }
        }
        // 旧链已有检索事实但无法证明使用的策略时，禁止重新选策略继续调用。
        if (calls != null) {
            for (JsonNode call : calls) {
                Resource resource = Resource.valueOf(call.get("resource").asText());
                if ((resource == Resource.RETRIEVAL || resource == Resource.EMBEDDING || resource == Resource.RERANK)
                        && !Outcome.RELEASED.name().equals(call.get("outcome").asText())) {
                    throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
                }
            }
        }
        return configured;
    }

    boolean permitsQuestioning(boolean local, long minimumTokens) {
        return remaining(Resource.CHAT) > 0
                && minimumTokens <= Node.QUESTIONING.total
                && remaining(Resource.TOKENS) >= minimumTokens
                && (!local || (remaining(Resource.RETRIEVAL) > 0 && remaining(Resource.EMBEDDING) > 0));
    }

    boolean hasReportCallBudget() {
        return remaining(Resource.CHAT) > 0 && remaining(Resource.TOKENS) > Node.REPORTING.output;
    }

    boolean hasPendingCalls() {
        for (Resource resource : Resource.values()) {
            if (amount("pending", resource) != 0) {
                return true;
            }
        }
        return false;
    }

    long remaining(Resource resource) {
        long limit = Math.addExact(amount("limit", resource), amount("added", resource));
        long used = Math.addExact(
                amount("known", resource), Math.addExact(amount("pending", resource), amount("unknown", resource)));
        return limit - used;
    }

    static final class Exhausted extends IllegalStateException {
        Exhausted() {
            super("Training budget exhausted");
        }

        Exhausted(String message) {
            super(message);
        }
    }

    void require(Resource resource, long tokens) {
        if (remaining(resource) < 1 || (resource == Resource.CHAT && remaining(Resource.TOKENS) < tokens)) {
            throw new Exhausted();
        }
    }

    void account(String field, Resource resource, long count, long tokens) {
        change(field, resource, count);
        if (resource == Resource.CHAT) {
            change(field, Resource.TOKENS, tokens);
        }
        remaining(resource);
        remaining(Resource.TOKENS);
    }

    private void change(String field, Resource resource, long delta) {
        long value = Math.addExact(amount(field, resource), delta);
        if (value < 0) {
            throw invalid();
        }
        object(data.get(field)).put(resource.name(), value);
    }

    private long amount(String field, Resource resource) {
        return number(object(data.get(field)).get(resource.name()));
    }

    static ObjectNode object(JsonNode value) {
        if (!(value instanceof ObjectNode node)) {
            throw invalid();
        }
        return node;
    }

    static long number(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw invalid();
        }
        return value.asLong();
    }

    static String string(JsonNode value) {
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw invalid();
        }
        return value.asText();
    }

    static IllegalStateException invalid() {
        return new IllegalStateException("Invalid training budget protocol");
    }
}
