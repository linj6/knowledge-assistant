package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics.Failure;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

@Component
public class StudySynthesisModel {
    private static final int REQUEST_BUDGET = 24000;
    private static final double TEMPERATURE = 0.1;
    private final ObjectProvider<ChatModel> models;
    private final TokenEstimator estimator = new TokenEstimator(64);
    private final JsonMapper mapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(
                    LogicalType.Enum, config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
            .withCoercionConfig(
                    LogicalType.Integer, config -> config.setCoercion(CoercionInputShape.String, CoercionAction.Fail))
            .withCoercionConfig(
                    LogicalType.Textual, config -> config.setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                            .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                            .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    public StudySynthesisModel(ObjectProvider<ChatModel> models) {
        this.models = models;
    }

    public static String loadPrompt(String version) {
        try {
            return new ClassPathResource("prompts/" + version + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("STUDY_SYNTHESIS_PROMPT_RESOURCE_MISSING", failure);
        }
    }

    public <T> Result<T> call(
            String version,
            String contract,
            int maxOutput,
            StudyPlan plan,
            ExplorationResult exploration,
            StudyOutline outline,
            Set<String> preferred,
            Class<T> outputType) {
        long started = System.nanoTime();
        List<Evidence> selected = new ArrayList<>();
        String user = serialize(plan, exploration, outline, selected);
        long estimated = estimate(contract, user);
        if (estimated + maxOutput > REQUEST_BUDGET) throw new SynthesisException("REQUEST_BUDGET_EXCEEDED");

        // 稳定分组保留 WF-02 的组内顺序，逐个尝试注入完整 Chunk。
        List<Evidence> ordered = new ArrayList<>(exploration.evidence());
        ordered.sort(Comparator.comparing(evidence -> !preferred.contains(evidence.id())));
        for (Evidence evidence : ordered) {
            selected.add(evidence);
            String candidate = serialize(plan, exploration, outline, selected);
            long candidateTokens = estimate(contract, candidate);
            if (candidateTokens + maxOutput <= REQUEST_BUDGET) {
                user = candidate;
                estimated = candidateTokens;
            } else {
                selected.removeLast();
            }
        }

        ChatResponse response;
        ChatOptions options;
        try {
            ChatModel model = models.getIfAvailable();
            if (model == null) throw new SynthesisException("MODEL_NOT_CONFIGURED");
            options = model instanceof OpenAiChatModel openAi
                    ? openAi.getOptions()
                            .mutate()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .maxRetries(0)
                            .build()
                    : ChatOptions.builder()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .build();
            Prompt prompt = new Prompt(List.of(new SystemMessage(contract), new UserMessage(user)), options);
            ModelCallCancellation.checkpoint();
            response = ModelCallCancellation.duringModelCall(() -> model.call(prompt));
            ModelCallCancellation.checkpoint();
        } catch (SynthesisException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            ModelCallCancellation.checkpoint();
            // 供应商错误只保留安全分类，避免传播请求内容和凭据。
            throw new SynthesisException(
                    "MODEL_" + ModelFailures.classify(failure).name());
        }

        Generation generation = response == null ? null : response.getResult();
        String finish = generation == null || generation.getMetadata() == null
                ? null
                : generation.getMetadata().getFinishReason();
        if ("length".equalsIgnoreCase(finish)) throw new SynthesisException("MODEL_RESPONSE_TRUNCATED");
        String text = generation == null || generation.getOutput() == null
                ? null
                : generation.getOutput().getText();
        if (text == null || text.isBlank()) throw new SynthesisException("MODEL_RESPONSE_EMPTY");

        T output;
        try {
            output = mapper.readValue(text, outputType);
        } catch (JacksonException failure) {
            throw new SynthesisException("INVALID_STUDY_STRUCTURE");
        }
        if (output == null) throw new SynthesisException("INVALID_STUDY_STRUCTURE");

        String modelName =
                response.getMetadata() == null ? null : response.getMetadata().getModel();
        if (modelName == null || modelName.isBlank()) modelName = options.getModel();
        Usage source =
                response.getMetadata() == null ? null : response.getMetadata().getUsage();
        TokenUsage usage = source == null || source instanceof EmptyUsage
                ? null
                : new TokenUsage(source.getPromptTokens(), source.getCompletionTokens(), source.getTotalTokens());
        StudyModelCall call = new StudyModelCall(
                modelName, version, usage, finish, (System.nanoTime() - started) / 1_000_000, estimated, maxOutput);
        return new Result<>(output, List.copyOf(selected), ordered.size() - selected.size(), call);
    }

    private long estimate(String contract, String user) {
        return estimator.estimate(contract + user).estimatedTokens();
    }

    private String serialize(
            StudyPlan plan, ExplorationResult exploration, StudyOutline outline, List<Evidence> selected) {
        Set<String> ids = StudyCoverage.evidenceIds(selected);
        List<QueryInput> queries = exploration.queries().stream()
                .map(query -> new QueryInput(
                        query.query(),
                        query.subtopicIndexes(),
                        query.diagnostics().status(),
                        query.diagnostics().error(),
                        query.hits().size(),
                        query.hits().stream()
                                .map(QueryRetrievalResult.Hit::evidenceId)
                                .filter(ids::contains)
                                .toList()))
                .toList();
        List<EvidenceInput> evidence = selected.stream()
                .map(item -> new EvidenceInput(item.id(), item.content()))
                .toList();
        return mapper.writeValueAsString(new Input(
                plan, outline, exploration.status(), queries, StudyCoverage.requiredGaps(exploration, ids), evidence));
    }

    private record Input(
            StudyPlan plan,
            StudyOutline outline,
            ExplorationResult.Status retrievalStatus,
            List<QueryInput> queries,
            Set<Integer> requiredGapIndexes,
            List<EvidenceInput> evidence) {}

    private record QueryInput(
            String query,
            List<Integer> subtopicIndexes,
            RetrievalStatus status,
            Failure failure,
            int retrievedHitCount,
            List<String> evidenceIds) {}

    private record EvidenceInput(String id, String content) {}

    public record Result<T>(T output, List<Evidence> evidence, int budgetExcludedCount, StudyModelCall call) {}

    public static final class SynthesisException extends IllegalStateException {
        public SynthesisException(String code) {
            super(code);
        }
    }
}
