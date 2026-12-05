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
        List<EvidenceInput> selected = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        // 按原有编号顺序尝试加入完整正文，未注入的证据仍可供后续节点选择。
        for (Evidence item : initial.evidence()) {
            selected.add(new EvidenceInput(item.id(), item.content()));
            if (estimator.estimate(json.writeValueAsString(selected)).estimatedTokens()
                    > budget.initialEvidenceLimit()) {
                selected.removeLast();
                excluded.add(item.id());
            }
        }
        List<String> injected = selected.stream().map(EvidenceInput::evidenceId).toList();
        List<QueryInput> queries = initial.queries().stream()
                .map(query -> new QueryInput(
                        query.query(),
                        query.subtopicIndexes(),
                        query.diagnostics().status().name(),
                        query.hits().stream()
                                .map(QueryRetrievalResult.Hit::evidenceId)
                                .toList()))
                .toList();
        String user = json.writeValueAsString(new Input(
                request.topic(),
                request.learningGoal(),
                plan,
                queries,
                initial.evidence().size(),
                selected.size(),
                injected,
                excluded,
                selected));
        Prompt prompt = new Prompt(List.of(new SystemMessage(contract), new UserMessage(user)));
        ChatModel model = models.getIfAvailable();
        Result loop = model == null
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
                        List.of())
                : new StudyExplorationLoop(model, tools)
                        .run(prompt, context, budget, Limits.defaults(), initial.queries(), injected, excluded);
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
