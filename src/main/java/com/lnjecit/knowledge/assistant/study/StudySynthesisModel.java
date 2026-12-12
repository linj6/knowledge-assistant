package com.lnjecit.knowledge.assistant.study;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics.Failure;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Invocation;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Violation;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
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
import tools.jackson.databind.exc.UnrecognizedPropertyException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

@Component
public class StudySynthesisModel {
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
        StudyChatBudget budget = new StudyChatBudget();
        return call(
                outline == null ? Stage.OUTLINING : Stage.GENERATING,
                version,
                contract,
                new StudyChatBudget.Limits(budget.outliningLimits().requestTokens(), maxOutput),
                plan,
                exploration,
                outline,
                preferred,
                outputType,
                budget,
                StudySourceMode.LOCAL);
    }

    public <T> Result<T> call(
            Stage stage,
            String version,
            String contract,
            StudyChatBudget.Limits limits,
            StudyPlan plan,
            ExplorationResult exploration,
            StudyOutline outline,
            Set<String> preferred,
            Class<T> outputType,
            StudyChatBudget budget,
            StudySourceMode source) {
        int requestBudget = budget.limit(limits.requestTokens());
        int maxOutput = limits.outputTokens();
        boolean includesWeb = exploration.evidence().stream().anyMatch(item -> item.web() != null);
        String system = includesWeb ? contract.replace("原始 Chunk", "原始证据正文") : contract;
        List<Evidence> selected = new ArrayList<>();
        String user = serialize(plan, exploration, outline, selected, includesWeb);
        long estimated = estimate(system, user);
        if (estimated + maxOutput > requestBudget) {
            budget.diagnostic(version, new StudyChatBudget.Violation("REQUEST_BUDGET_EXCEEDED", "/"));
            throw new SynthesisException("REQUEST_BUDGET_EXCEEDED");
        }

        // 稳定分组保留 WF-02 的组内顺序，逐个尝试注入完整 Chunk。
        List<Evidence> ordered = new ArrayList<>(exploration.evidence());
        ordered.sort(Comparator.comparing(evidence -> !preferred.contains(evidence.id())));
        for (Evidence evidence : ordered) {
            selected.add(evidence);
            String candidate = serialize(plan, exploration, outline, selected, includesWeb);
            long candidateTokens = estimate(system, candidate);
            if (candidateTokens + maxOutput <= requestBudget) {
                user = candidate;
                estimated = candidateTokens;
            } else {
                selected.removeLast();
            }
        }

        Invocation invocation;
        ChatOptions options;
        List<String> evidenceIds = selected.stream().map(Evidence::id).toList();
        Set<String> selectedIds = StudyCoverage.evidenceIds(selected);
        // 预算筛选可能排除大纲引用的证据，缺少原始证据时不能沿用这些断言生成报告。
        if (outline != null && !selectedIds.containsAll(StudyCoverage.references(outline))) {
            Violation citation = StudyCoverage.violation(outline, plan, selectedIds, "/topics");
            budget.diagnostic(version, new Violation("OUTLINE_EVIDENCE_NOT_INJECTED", "/outline" + citation.path()));
            throw new SynthesisException("OUTLINE_EVIDENCE_NOT_INJECTED");
        }
        List<String> excludedIds = ordered.stream()
                .map(Evidence::id)
                .filter(id -> !selectedIds.contains(id))
                .toList();
        ModelCallLog modelLog = budget.logScope(version);
        try {
            ChatModel model = models.getIfAvailable();
            if (model == null) throw new SynthesisException("MODEL_NOT_CONFIGURED");
            options = model instanceof OpenAiChatModel openAi
                    ? budget.chatOptions(openAi.getOptions())
                            .mutate()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .maxRetries(0)
                            .toolCallbacks(List.of())
                            .toolContext(null)
                            .toolChoice(null)
                            .build()
                    : ChatOptions.builder()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .build();
            Prompt prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(user)), options);
            ModelCallCancellation.checkpoint();
            StudyModelCall pending =
                    new StudyModelCall(options.getModel(), version, null, null, 0, estimated, maxOutput);
            invocation = ModelCallCancellation.duringModelCall(() -> budget.invoke(
                    stage,
                    pending,
                    evidenceIds,
                    excludedIds,
                    requestBudget,
                    prompt,
                    () -> model.call(prompt),
                    source == StudySourceMode.LOCAL));
        } catch (SynthesisException failure) {
            throw failure;
        } catch (CancellationException stopped) {
            throw stopped;
        } catch (RuntimeException failure) {
            budget.checkpoint();
            ModelCallCancellation.checkpoint();
            budget.logModelFailure(LoggerFactory.getLogger(StudySynthesisModel.class), version, failure);
            throw new SynthesisException(
                    "MODEL_" + ModelFailures.classify(failure).name(), failure);
        } finally {
            modelLog.close();
        }

        StudyModelCall call = invocation.call();
        String text = invocation.text();
        String finish = call.finishReason();
        ModelCallCancellation.checkpoint();
        if ("length".equalsIgnoreCase(finish)) {
            budget.diagnostic(version, new StudyChatBudget.Violation("MODEL_RESPONSE_TRUNCATED", "/"));
            throw new SynthesisException("MODEL_RESPONSE_TRUNCATED");
        }
        if (text == null || text.isBlank()) {
            budget.diagnostic(version, new StudyChatBudget.Violation("MODEL_RESPONSE_EMPTY", "/"));
            throw new SynthesisException("MODEL_RESPONSE_EMPTY");
        }

        T output = parseOutput(text, outputType, version, budget);
        return new Result<>(output, List.copyOf(selected), ordered.size() - selected.size(), call);
    }

    <T> T parseOutput(String text, Class<T> outputType, String version, StudyChatBudget budget) {
        T output;
        try {
            output = mapper.readValue(text, outputType);
        } catch (JacksonException failure) {
            // 未知属性名来自模型输出，诊断只记录到已知的父级路径。
            int pathSize = failure.getPath().size();
            int knownPathSize = failure instanceof UnrecognizedPropertyException ? Math.max(0, pathSize - 1) : pathSize;
            budget.diagnostic(
                    version,
                    new StudyChatBudget.Violation(
                            failure.getClass().getSimpleName(),
                            knownPathSize == 0
                                    ? "/"
                                    : failure.getPath().stream()
                                            .limit(knownPathSize)
                                            .map(ref -> ref.getPropertyName() == null
                                                    ? Integer.toString(ref.getIndex())
                                                    : ref.getPropertyName()
                                                            .replace("~", "~0")
                                                            .replace("/", "~1"))
                                            .collect(java.util.stream.Collectors.joining("/", "/", ""))));
            throw new SynthesisException("INVALID_STUDY_STRUCTURE");
        }
        if (output == null) {
            budget.diagnostic(version, new StudyChatBudget.Violation("EXPECTED_OBJECT", "/"));
            throw new SynthesisException("INVALID_STUDY_STRUCTURE");
        }
        return output;
    }

    private long estimate(String contract, String user) {
        return estimator.estimate(contract + user).estimatedTokens();
    }

    private String serialize(
            StudyPlan plan,
            ExplorationResult exploration,
            StudyOutline outline,
            List<Evidence> selected,
            boolean includesWeb) {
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
                .map(item -> new EvidenceInput(
                        item.id(),
                        item.content(),
                        includesWeb ? item.source() : null,
                        includesWeb ? item.local() : null,
                        item.web()))
                .toList();
        return mapper.writeValueAsString(new Input(
                plan, outline, exploration.status(), queries, StudyCoverage.requiredGaps(plan, ids), evidence));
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

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record EvidenceInput(
            String id,
            String content,
            Evidence.Source source,
            Evidence.LocalMetadata local,
            Evidence.WebMetadata web) {}

    public record Result<T>(T output, List<Evidence> evidence, int budgetExcludedCount, StudyModelCall call) {}

    public static final class SynthesisException extends IllegalStateException {
        private SynthesisException(String code, Throwable cause) {
            super(code, cause);
        }

        public SynthesisException(String code) {
            super(code);
        }
    }
}
