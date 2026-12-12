package com.lnjecit.knowledge.assistant.study.planning;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Invocation;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.exploring.StudyWebState;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.StudyModelCall;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class StudyPlanner {
    public static final String PROMPT_VERSION = "study-planning-v1";
    private static final String HYBRID_VERSION = "study-planning-hybrid-v1";
    private final String hybridContract = StudySynthesisModel.loadPrompt(HYBRID_VERSION);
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
        StudyRequest.validate(request);
        return prepare(request, budget).planning();
    }

    /** 仅由已检查 Web 装配的内部探索入口使用。 */
    public Prepared prepare(StudyRequest request, StudyChatBudget budget) {
        // 输入和归属校验均在获取模型之前执行，账号及知识库 ID 不发送给模型。
        StudyRequest.validate(request);
        StudySourceMode source = request.sourceMode();
        if (source != StudySourceMode.WEB) {
            knowledgeBases.requireOwned(request.knowledgeBaseId(), request.ownerUserId());
        }
        boolean hybrid = source == StudySourceMode.HYBRID;
        String system = hybrid ? hybridContract : contract;
        String version = hybrid ? HYBRID_VERSION : PROMPT_VERSION;

        long started = System.nanoTime();
        String modelName = null;
        String error = null;
        int authorizedQueryCount = 0;
        ModelCallLog modelLog = budget.logScope("STUDY_PLANNING");
        try {
            String user = mapper.writeValueAsString(new PlanningInput(request.topic(), request.learningGoal()));
            // 完整序列化输入与预留输出共同计入本地估算预算。
            long estimated = estimator.estimate(system + user).estimatedTokens();
            int requestLimit = budget.limit(budget.planningLimits().requestTokens());
            int maxOutput = budget.planningLimits().outputTokens();
            if (estimated + maxOutput > requestLimit) {
                throw new PlanningException("REQUEST_BUDGET_EXCEEDED");
            }

            ChatModel model = models.getIfAvailable();
            if (model == null) throw new PlanningException("MODEL_NOT_CONFIGURED");

            // 从 OpenAI 客户端配置派生参数，保留供应商配置和超时，关闭 SDK 重试。
            ChatOptions options = model instanceof OpenAiChatModel openAi
                    ? budget.chatOptions(openAi.getOptions())
                            .mutate()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .maxRetries(0)
                            // 规划不调用工具，省略 tools 和 tool_choice，避免供应商拒绝无工具请求。
                            .toolCallbacks(List.of())
                            .toolContext(null)
                            .toolChoice(null)
                            .build()
                    : ChatOptions.builder()
                            .temperature(TEMPERATURE)
                            .maxTokens(maxOutput)
                            .build();
            if (source != StudySourceMode.LOCAL && options instanceof OpenAiChatOptions openAi) {
                options = openAi.mutate().n(1).build();
            }
            modelName = options.getModel();
            Prompt prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(user)), options);
            ModelCallCancellation.checkpoint();
            StudyModelCall pending = new StudyModelCall(modelName, version, null, null, 0, estimated, maxOutput);
            Invocation invocation = ModelCallCancellation.duringModelCall(() -> budget.invoke(
                    Stage.PLANNING,
                    pending,
                    List.of(),
                    List.of(),
                    requestLimit,
                    prompt,
                    () -> model.call(prompt),
                    source == StudySourceMode.LOCAL));
            StudyModelCall call = invocation.call();
            modelName = call.modelName();
            String finish = call.finishReason();
            String text = invocation.text();
            ModelCallCancellation.checkpoint();
            if ("length".equalsIgnoreCase(finish)) throw new PlanningException("MODEL_RESPONSE_TRUNCATED");
            if (text == null || text.isBlank()) throw new PlanningException("MODEL_RESPONSE_EMPTY");
            StudyPlanParser.Parsed parsed = parser.parse(text, hybrid);
            authorizedQueryCount = parsed.externalQueries().size();
            PlanningResult planning =
                    new PlanningResult(parsed.plan(), modelName, version, call.usage(), finish, elapsedMillis(started));
            return new Prepared(planning, StudyWebState.forTask(source, parsed.externalQueries()));
        } catch (PlanningException failure) {
            error = failure.getMessage();
            budget.diagnostic(version, failure.violation);
            throw failure;
        } catch (CancellationException stopped) {
            throw stopped;
        } catch (RuntimeException failure) {
            budget.checkpoint();
            error = "MODEL_" + ModelFailures.classify(failure).name();
            ModelCallCancellation.checkpoint();
            budget.logModelFailure(log, "STUDY_PLANNING", failure);
            throw (PlanningException) new PlanningException(error).initCause(failure);
        } finally {
            modelLog.close();
            String safeModel = modelName != null && modelName.matches("[a-zA-Z0-9._:/-]{1,120}")
                    ? FailureLog.redact(modelName)
                    : "unavailable";
            log.info(
                    "stage=STUDY_PLANNING elapsedMillis={} model={} promptVersion={} authorizedQueryCount={} error={}",
                    elapsedMillis(started),
                    safeModel,
                    version,
                    authorizedQueryCount,
                    error);
        }
    }

    private static long elapsedMillis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    public record Prepared(PlanningResult planning, @JsonIgnore StudyWebState web) {}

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
