package com.lnjecit.knowledge.assistant.study.exploring;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Limits;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Result;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.Status;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class StudyDynamicExploration {
    private final ObjectProvider<ChatModel> models;
    private final StudyKnowledgeTools tools;
    private final ObjectProvider<StudyWebTools> webTools;
    private final boolean mcpEnabled;
    private final Duration webWait;
    private final String multiContract = StudySynthesisModel.loadPrompt(StudyExplorationLoop.MULTI_PROMPT_VERSION);
    private final String hybridContract = StudySynthesisModel.loadPrompt(StudyExplorationLoop.HYBRID_PROMPT_VERSION);
    private final JsonMapper json = JsonMapper.builder().build();
    private final TokenEstimator estimator = new TokenEstimator(0);
    private final String contract = StudySynthesisModel.loadPrompt(StudyExplorationLoop.PROMPT_VERSION);

    public StudyDynamicExploration(ObjectProvider<ChatModel> models, StudyKnowledgeTools tools) {
        this(models, tools, null, false, Duration.ZERO);
    }

    @Autowired
    public StudyDynamicExploration(
            ObjectProvider<ChatModel> models,
            StudyKnowledgeTools tools,
            ObjectProvider<StudyWebTools> webTools,
            @Value("${spring.ai.mcp.client.enabled:false}") boolean mcpEnabled,
            @Value("${spring.ai.mcp.client.request-timeout:15s}") Duration webWait) {
        this.models = models;
        this.tools = tools;
        this.webTools = webTools;
        this.mcpEnabled = mcpEnabled;
        this.webWait = webWait;
    }

    public boolean webToolsAvailable() {
        return availableWebTools() != null;
    }

    private StudyWebTools availableWebTools() {
        return mcpEnabled && webTools != null ? webTools.getIfAvailable() : null;
    }

    StudyWebTools requireWebTools() {
        StudyWebTools available = availableWebTools();
        if (available == null) throw new StudyExplorer.ExplorationException("STUDY_WEB_UNAVAILABLE");
        return available;
    }

    ExplorationResult run(
            StudyRequest request,
            StudyPlan plan,
            ExplorationResult initial,
            ExplorationContext context,
            StudyChatBudget budget,
            long started) {
        StudySourceMode source = request.sourceMode();
        StudyWebTools web = source == StudySourceMode.LOCAL ? null : requireWebTools();
        ChatModel model = models.getIfAvailable();
        StudyExplorationLoop exploration =
                model == null ? null : new StudyExplorationLoop(model, tools, web, source, webWait, System::nanoTime);
        List<QueryInput> queries = initial.queries().stream()
                .map(query -> new QueryInput(
                        query.query(),
                        query.subtopicIndexes(),
                        query.diagnostics().status().name(),
                        query.hits().stream()
                                .map(QueryRetrievalResult.Hit::evidenceId)
                                .toList()))
                .toList();
        List<EvidenceInput> selected = new ArrayList<>();
        List<String> excluded =
                new ArrayList<>(initial.evidence().stream().map(Evidence::id).toList());
        int excludedIndex = 0;
        // 依检索顺序尝试完整正文，同时核对正文配额和包含工具定义的完整请求预算。
        for (Evidence item : initial.evidence()) {
            selected.add(new EvidenceInput(item.id(), item.content()));
            excluded.remove(excludedIndex);
            if (estimator.estimate(json.writeValueAsString(selected)).estimatedTokens() > budget.initialEvidenceLimit()
                    || (exploration != null
                            && !exploration.fitsInitial(
                                    prompt(request, plan, queries, selected, excluded, context.web()), budget))) {
                selected.removeLast();
                excluded.add(excludedIndex++, item.id());
            }
        }
        List<String> injected = selected.stream().map(EvidenceInput::evidenceId).toList();
        Prompt prompt = prompt(request, plan, queries, selected, excluded, context.web());
        Result loop = exploration == null
                ? new Result(
                        Stop.MODEL_FAILURE,
                        0,
                        0,
                        0,
                        0,
                        0,
                        List.of(),
                        "MODEL_NOT_CONFIGURED",
                        List.of(),
                        false,
                        List.of(),
                        null)
                : exploration.run(prompt, context, budget, Limits.defaults(), initial.queries(), injected, excluded);
        List<QueryRetrievalResult> allQueries = new ArrayList<>(initial.queries());
        allQueries.addAll(context.dynamicRetrievals());
        List<Evidence> evidence = context.collector().evidence();
        boolean failed = (source == StudySourceMode.HYBRID
                        && (initial.status() == Status.FAILED || initial.status() == Status.PARTIAL))
                || loop.toolFailure()
                || switch (loop.reason()) {
                    case MODEL_FAILURE, INVALID_TOOL_CALL, FRAMEWORK_FAILURE -> true;
                    default -> false;
                };
        Status status = evidence.isEmpty()
                ? (failed ? Status.FAILED : Status.EMPTY_RESULT)
                : (failed ? Status.PARTIAL : Status.SUCCESS);
        return new ExplorationResult(
                evidence,
                allQueries,
                initial.snapshotHash(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                initial.status() == Status.PARTIAL && status == Status.SUCCESS ? Status.PARTIAL : status,
                StudyExplorationLoop.summary(
                        loop,
                        initial.evidence().stream().map(Evidence::id).toList(),
                        evidence.stream().map(Evidence::id).toList(),
                        injected,
                        excluded));
    }

    private Prompt prompt(
            StudyRequest request,
            StudyPlan plan,
            List<QueryInput> queries,
            List<EvidenceInput> selected,
            List<String> excluded,
            StudyWebState web) {
        String user = json.writeValueAsString(new Input(
                request.topic(),
                request.learningGoal(),
                plan,
                request.sourceMode() == StudySourceMode.HYBRID ? null : queries,
                selected.size() + excluded.size(),
                selected.size(),
                selected.stream().map(EvidenceInput::evidenceId).toList(),
                excluded,
                selected,
                request.sourceMode() == StudySourceMode.HYBRID ? web.authorizedQueries() : null));
        String system =
                switch (request.sourceMode()) {
                    case LOCAL -> contract;
                    case WEB -> multiContract;
                    case HYBRID -> hybridContract;
                };
        return new Prompt(List.of(new SystemMessage(system), new UserMessage(user)));
    }

    private record Input(
            String topic,
            String learningGoal,
            StudyPlan plan,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<QueryInput> initialRetrievals,
            int matchedEvidenceCount,
            int providedEvidenceCount,
            List<String> providedEvidenceIds,
            List<String> notProvidedEvidenceIds,
            List<EvidenceInput> evidence,
            @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> authorizedWebQueries) {}

    private record QueryInput(
            String query, List<Integer> subtopicIndexes, String status, List<String> matchedEvidenceIds) {}

    private record EvidenceInput(String evidenceId, String content) {}
}
