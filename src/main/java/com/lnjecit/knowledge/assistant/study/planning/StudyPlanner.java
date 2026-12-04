package com.lnjecit.knowledge.assistant.study.planning;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult.TokenUsage;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import tools.jackson.databind.json.JsonMapper;

@Component
public class StudyPlanner {
    public static final String PROMPT_VERSION = "study-planning-v1";
    private static final int MAX_TOPIC_LENGTH = 200;
    private static final int MAX_GOAL_LENGTH = 1000;
    private static final int REQUEST_BUDGET = 8000;
    private static final int MAX_OUTPUT_TOKENS = 2048;
    private static final double TEMPERATURE = 0.1;
    private static final Logger log = LoggerFactory.getLogger(StudyPlanner.class);

    private final KnowledgeBaseService knowledgeBases;
    private final ObjectProvider<ChatModel> models;
    private final String contract;
    private final StudyPlanParser parser = new StudyPlanParser();
    private final TokenEstimator estimator = new TokenEstimator(64);
    private final JsonMapper mapper = JsonMapper.builder().build();

    public StudyPlanner(KnowledgeBaseService knowledgeBases, ObjectProvider<ChatModel> models) {
        this.knowledgeBases = knowledgeBases;
        this.models = models;
        try {
            contract = new ClassPathResource("prompts/" + PROMPT_VERSION + ".txt")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("STUDY_PLANNING_PROMPT_RESOURCE_MISSING", failure);
        }
    }

    public PlanningResult plan(StudyRequest request) {
        return plan(request, new StudyChatBudget());
    }

    public PlanningResult plan(StudyRequest request, StudyChatBudget budget) {
        // 输入和归属校验均在获取模型之前执行，账号及知识库 ID 不发送给模型。
        validate(request);
        knowledgeBases.requireOwned(request.knowledgeBaseId(), request.ownerUserId());

        long started = System.nanoTime();
        String modelName = null;
        String error = null;
        try {
            String user = mapper.writeValueAsString(new PlanningInput(request.topic(), request.learningGoal()));
            // 完整序列化输入与预留输出共同计入本地估算预算。
            long estimated = estimator.estimate(contract + user).estimatedTokens();
            int requestLimit = budget.limit(REQUEST_BUDGET);
            if (estimated + MAX_OUTPUT_TOKENS > requestLimit) {
                throw new PlanningException("REQUEST_BUDGET_EXCEEDED");
            }

            ChatModel model = models.getIfAvailable();
            if (model == null) throw new PlanningException("MODEL_NOT_CONFIGURED");

            // 从 OpenAI 客户端配置派生参数，保留供应商配置和超时，关闭 SDK 重试。
            ChatOptions options = model instanceof OpenAiChatModel openAi
                    ? openAi.getOptions()
                            .mutate()
                            .temperature(TEMPERATURE)
                            .maxTokens(MAX_OUTPUT_TOKENS)
                            .maxRetries(0)
                            .build()
                    : ChatOptions.builder()
                            .temperature(TEMPERATURE)
                            .maxTokens(MAX_OUTPUT_TOKENS)
                            .build();
            modelName = options.getModel();
            Prompt prompt = new Prompt(List.of(new SystemMessage(contract), new UserMessage(user)), options);
            ModelCallCancellation.checkpoint();
            StudyModelCall pending =
                    new StudyModelCall(modelName, PROMPT_VERSION, null, null, 0, estimated, MAX_OUTPUT_TOKENS);
            ChatResponse response = ModelCallCancellation.duringModelCall(
                    () -> budget.invoke(pending, List.of(), List.of(), requestLimit, prompt, () -> model.call(prompt)));
            if (response != null && response.getMetadata() != null) {
                String reportedModel = response.getMetadata().getModel();
                if (reportedModel != null && !reportedModel.isBlank()) modelName = reportedModel;
            }

            Generation generation = response == null ? null : response.getResult();
            String finish = generation == null || generation.getMetadata() == null
                    ? null
                    : generation.getMetadata().getFinishReason();
            String text = generation == null || generation.getOutput() == null
                    ? null
                    : generation.getOutput().getText();
            Usage source = response == null || response.getMetadata() == null
                    ? null
                    : response.getMetadata().getUsage();
            TokenUsage usage = source == null || source instanceof EmptyUsage
                    ? null
                    : new TokenUsage(source.getPromptTokens(), source.getCompletionTokens(), source.getTotalTokens());
            budget.received(
                    new StudyModelCall(
                            modelName,
                            PROMPT_VERSION,
                            usage,
                            finish,
                            budget.requestElapsedMillis(),
                            estimated,
                            MAX_OUTPUT_TOKENS),
                    text);
            ModelCallCancellation.checkpoint();
            if ("length".equalsIgnoreCase(finish)) throw new PlanningException("MODEL_RESPONSE_TRUNCATED");
            if (text == null || text.isBlank()) throw new PlanningException("MODEL_RESPONSE_EMPTY");
            StudyPlan plan = parser.parse(text);
            return new PlanningResult(plan, modelName, PROMPT_VERSION, usage, finish, elapsedMillis(started));
        } catch (PlanningException failure) {
            error = failure.getMessage();
            budget.diagnostic(PROMPT_VERSION, failure.violation);
            throw failure;
        } catch (RuntimeException failure) {
            error = "MODEL_" + ModelFailures.classify(failure).name();
            ModelCallCancellation.checkpoint();
            // 供应商异常可能包含请求内容或凭据，只传播安全分类。
            throw new PlanningException(error);
        } finally {
            String safeModel = modelName != null && modelName.matches("[a-zA-Z0-9._:/-]{1,120}")
                    ? FailureLog.redact(modelName)
                    : "unavailable";
            log.info(
                    "stage=STUDY_PLANNING elapsedMillis={} model={} promptVersion={} error={}",
                    elapsedMillis(started),
                    safeModel,
                    PROMPT_VERSION,
                    error);
        }
    }

    private static void validate(StudyRequest request) {
        if (request == null
                || request.ownerUserId() <= 0
                || request.knowledgeBaseId() == null
                || request.knowledgeBaseId() <= 0) throw new IllegalArgumentException("INVALID_STUDY_SCOPE");
        String topic = request.topic();
        if (topic == null || topic.matches("(?U)\\s*") || topic.codePointCount(0, topic.length()) > MAX_TOPIC_LENGTH) {
            throw new IllegalArgumentException("INVALID_STUDY_TOPIC");
        }
        String goal = request.learningGoal();
        if (goal != null && (goal.matches("(?U)\\s*") || goal.codePointCount(0, goal.length()) > MAX_GOAL_LENGTH)) {
            throw new IllegalArgumentException("INVALID_STUDY_LEARNING_GOAL");
        }
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private record PlanningInput(String topic, String learningGoal) {}

    public static final class PlanningException extends IllegalStateException {
        private final StudyChatBudget.Violation violation;

        PlanningException(String error) {
            this(error, error, "/");
        }

        PlanningException(String error, String rule, String path) {
            super(error);
            this.violation = new StudyChatBudget.Violation(rule, path);
        }
    }
}
