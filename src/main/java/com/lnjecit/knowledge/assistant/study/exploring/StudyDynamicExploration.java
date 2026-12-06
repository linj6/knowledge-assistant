package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.infrastructure.ai.TokenEstimator;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Limits;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Result;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Stop;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult.Status;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class StudyDynamicExploration {
    private final ObjectProvider<ChatModel> models;
    private final StudyKnowledgeTools tools;
    private final JsonMapper json = JsonMapper.builder().build();
    private final TokenEstimator estimator = new TokenEstimator(0);
    private final String contract = StudySynthesisModel.loadPrompt(StudyExplorationLoop.PROMPT_VERSION);

    public StudyDynamicExploration(ObjectProvider<ChatModel> models, StudyKnowledgeTools tools) {
        this.models = models;
        this.tools = tools;
    }

    ExplorationResult run(
            StudyRequest request,
            StudyPlan plan,
            ExplorationResult initial,
            ExplorationContext context,
            StudyChatBudget budget,
            long started) {
        ChatModel model = models.getIfAvailable();
        StudyExplorationLoop exploration = model == null ? null : new StudyExplorationLoop(model, tools);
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
                            && !exploration.fitsInitial(prompt(request, plan, queries, selected, excluded), budget))) {
                selected.removeLast();
                excluded.add(excludedIndex++, item.id());
            }
        }
        List<String> injected = selected.stream().map(EvidenceInput::evidenceId).toList();
        Prompt prompt = prompt(request, plan, queries, selected, excluded);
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
        boolean failed = loop.toolFailure()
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
            List<String> excluded) {
        String user = json.writeValueAsString(new Input(
                request.topic(),
                request.learningGoal(),
                plan,
                queries,
                selected.size() + excluded.size(),
                selected.size(),
                selected.stream().map(EvidenceInput::evidenceId).toList(),
                excluded,
                selected));
        return new Prompt(List.of(new SystemMessage(contract), new UserMessage(user)));
    }

    private record Input(
            String topic,
            String learningGoal,
            StudyPlan plan,
            List<QueryInput> initialRetrievals,
            int matchedEvidenceCount,
            int providedEvidenceCount,
            List<String> providedEvidenceIds,
            List<String> notProvidedEvidenceIds,
            List<EvidenceInput> evidence) {}

    private record QueryInput(
            String query, List<Integer> subtopicIndexes, String status, List<String> matchedEvidenceIds) {}

    private record EvidenceInput(String evidenceId, String content) {}
}
