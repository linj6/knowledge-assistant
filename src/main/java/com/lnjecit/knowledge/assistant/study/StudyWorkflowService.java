package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Charge;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorationLoop.Round;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.generating.StudyReportGenerator;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.EvidenceFlow;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Node;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Status;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Trace;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult;
import com.lnjecit.knowledge.assistant.study.outlining.StudyOutliner;
import com.lnjecit.knowledge.assistant.study.planning.StudyPlanner;
import com.lnjecit.knowledge.assistant.study.planning.StudyPlanner.PlanningException;
import com.lnjecit.knowledge.assistant.study.validating.StudyReportValidator;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class StudyWorkflowService {
    private static final Logger LOG = LoggerFactory.getLogger(StudyWorkflowService.class);
    private final StudyPlanner planner;
    private final StudyExplorer explorer;
    private final StudyOutliner outliner;
    private final StudyReportGenerator generator;
    private final StudyReportValidator validator;

    public StudyWorkflowService(
            StudyPlanner planner,
            StudyExplorer explorer,
            StudyOutliner outliner,
            StudyReportGenerator generator,
            StudyReportValidator validator) {
        this.planner = planner;
        this.explorer = explorer;
        this.outliner = outliner;
        this.generator = generator;
        this.validator = validator;
    }

    public StudyWorkflowResult execute(StudyRequest request) {
        return execute(
                request,
                request.explorationMode() == StudyExplorationMode.DYNAMIC
                        ? StudyChatBudget.dynamic()
                        : new StudyChatBudget());
    }

    public StudyWorkflowResult execute(StudyRequest request, StudyChatBudget budget) {
        return execute(request, budget, new StudyExecutionObserver() {});
    }

    public StudyWorkflowResult execute(StudyRequest request, StudyChatBudget budget, StudyExecutionObserver observer) {
        StudyRequest.validate(request);
        boolean multiSource = request.sourceMode() != StudySourceMode.LOCAL;
        boolean dynamic = request.explorationMode() == StudyExplorationMode.DYNAMIC;
        if (dynamic != (budget.exploringTotalLimit() > 0)) {
            throw new IllegalArgumentException("EXPLORATION_BUDGET_MODE_MISMATCH");
        }
        Context context = new Context(budget, observer);
        try {
            context.begin(Stage.PLANNING);
            if (multiSource) explorer.requireDynamic(request, budget);
            StudyPlanner.Prepared prepared = multiSource ? planner.prepare(request, budget) : null;
            context.planning = multiSource ? prepared.planning() : planner.plan(request, budget);
            context.finish("SUCCESS", null);

            context.begin(Stage.EXPLORING);
            context.exploration = dynamic
                    ? (multiSource
                            ? explorer.exploreDynamicSources(request, context.planning.plan(), budget, prepared.web())
                            : explorer.exploreDynamic(request, context.planning.plan(), budget))
                    : explorer.explore(request.ownerUserId(), request.knowledgeBaseId(), context.planning.plan());
            ExplorationResult.Status retrieval = context.exploration.status();
            String explorationError = null;
            if (retrieval == ExplorationResult.Status.FAILED) {
                explorationError = context.exploration.dynamic() == null
                        ? "RETRIEVAL_FAILED"
                        : context.exploration.dynamic().stop().name();
            }
            context.finish(retrieval.name(), explorationError);
            // 部分检索成功时保留原始证据和诊断，空结果则在下一次 Chat 前结束。
            if (retrieval == ExplorationResult.Status.EMPTY_RESULT) {
                return context.result(Status.INSUFFICIENT_EVIDENCE, null);
            }
            if (retrieval == ExplorationResult.Status.FAILED) return context.result(Status.FAILED, null);

            if (dynamic) {
                ModelCallCancellation.checkpoint();
                if (Thread.currentThread().isInterrupted()) throw new ExplorationException("EXPLORATION_INTERRUPTED");
            }
            context.begin(Stage.OUTLINING);
            context.outlining = outliner.outline(
                    context.planning.plan(), context.exploration, context.budget, request.sourceMode());
            context.finish("SUCCESS", null);

            context.begin(Stage.GENERATING);
            GenerationResult generation = generator.generate(
                    context.planning.plan(),
                    context.exploration,
                    context.outlining.outline(),
                    context.budget,
                    request.sourceMode());
            context.finish("SUCCESS", null);

            context.begin(Stage.VALIDATING);
            ValidationResult validation =
                    validator.validate(context.planning.plan(), context.exploration, generation, budget);
            context.validation = validation.status();
            context.finish(validation.status().name(), validation.error());
            // 只交付通过校验的报告。
            return switch (validation.status()) {
                case COMPLETE -> context.result(Status.SUCCESS, validation.report());
                case PARTIAL -> validation.report().sources().isEmpty()
                        ? context.result(Status.INSUFFICIENT_EVIDENCE, null)
                        : context.result(Status.PARTIAL, validation.report());
                case INVALID -> context.result(Status.FAILED, null);
            };
        } catch (RuntimeException failure) {
            String error = errorCode(failure);
            Stage failedStage = context.active;
            if (failedStage == Stage.EXPLORING && context.exploration == null) {
                context.exploration = budget.failedExploration();
            }
            if (failedStage != null) {
                budget.workflowFailure(
                        failedStage, error, failure, (System.nanoTime() - context.nodeStarted) / 1_000_000);
                context.recordNode("FAILED", error);
            }
            return context.result(Status.FAILED, null);
        }
    }

    private static String errorCode(RuntimeException failure) {
        if (failure instanceof StudyExecutionObserver.Stopped stop) return stop.code();
        if (failure instanceof CancellationException) return "EXECUTION_CANCELLED";
        if (failure instanceof PlanningException
                || failure instanceof StudySynthesisModel.SynthesisException
                || failure instanceof ExplorationException) return failure.getMessage();
        return failure.getClass().getSimpleName();
    }

    private static final class Context {
        private final UUID taskId = UUID.randomUUID();
        private final long started = System.nanoTime();
        private long nodeStarted = started;
        private final StudyChatBudget budget;

        private final StudyExecutionObserver observer;
        private Stage active;

        private Context(StudyChatBudget budget, StudyExecutionObserver observer) {
            this.budget = budget;
            this.observer = observer;
        }

        private void begin(Stage stage) {
            observer.checkpoint();
            // 清除前一次执行遗留的诊断，当前节点只保留首条违规。
            budget.takeNodeDiagnostic();
            active = stage;
            nodeStarted = System.nanoTime();
            observer.started(stage);
        }

        private final List<Node> nodes = new ArrayList<>();
        private PlanningResult planning;
        private ExplorationResult exploration;
        private OutlineResult outlining;
        private ValidationResult.Status validation;

        private void finish(String status, String error) {
            observer.checkpoint();
            observer.completed(recordNode(status, error));
        }

        private Node recordNode(String status, String error) {
            Stage stage = active;
            List<Charge> calls = budget.charges().stream()
                    .filter(charge -> charge.stage() == stage)
                    .toList();
            long now = System.nanoTime();
            nodes.add(new Node(
                    stage, status, (now - nodeStarted) / 1_000_000, error, calls, budget.takeNodeDiagnostic()));
            if (LOG.isDebugEnabled()
                    && stage == Stage.EXPLORING
                    && exploration != null
                    && exploration.dynamic() != null) {
                for (Round round : exploration.dynamic().rounds()) {
                    Charge charge = calls.get(round.chargeSequence() - 1);
                    LOG.debug(
                            "taskId={} explorationRound={} elapsedMillis={} tokens={} source={}",
                            taskId,
                            round.chargeSequence(),
                            charge.call().elapsedMillis(),
                            charge.tokens(),
                            charge.source());
                    round.tools()
                            .forEach(tool -> LOG.debug(
                                    "taskId={} explorationRound={} tool={} status={} elapsedMillis={} error={}",
                                    taskId,
                                    round.chargeSequence(),
                                    "NOT_EXECUTED".equals(tool.status()) ? null : tool.name(),
                                    tool.status(),
                                    tool.elapsedMillis(),
                                    tool.failureType()));
                }
            }
            active = null;
            return nodes.getLast();
        }

        private EvidenceFlow evidenceFlow(StudyReport report) {
            if (exploration == null || exploration.dynamic() == null) return null;
            List<String> added = exploration.dynamic().addedEvidenceIds();
            List<String> outlineIds = injectedDynamicIds(Stage.OUTLINING, added);
            List<String> generationIds = injectedDynamicIds(Stage.GENERATING, added);
            List<String> cited = report == null
                    ? List.of()
                    : report.sources().stream()
                            .map(StudyReport.Source::evidenceId)
                            .filter(added::contains)
                            .toList();
            return new EvidenceFlow(outlineIds, generationIds, cited);
        }

        private List<String> injectedDynamicIds(Stage stage, List<String> added) {
            return budget.charges().stream()
                    .filter(charge -> charge.stage() == stage)
                    .flatMap(charge -> charge.evidenceIds().stream())
                    .filter(added::contains)
                    .distinct()
                    .toList();
        }

        private StudyWorkflowResult result(Status status, StudyReport report) {
            List<Charge> calls = budget.charges();
            long actual = 0;
            long estimated = 0;
            long unknown = 0;
            long reserved = 0;
            for (Charge call : calls) {
                switch (call.source()) {
                    case ACTUAL -> actual += call.tokens();
                    case ESTIMATED -> estimated += call.tokens();
                    case UNKNOWN -> {
                        unknown++;
                        reserved += call.tokens();
                    }
                }
            }
            while (nodes.size() < Stage.values().length) {
                nodes.add(new Node(Stage.values()[nodes.size()], "SKIPPED", 0, null, List.of(), null));
            }
            return new StudyWorkflowResult(
                    status,
                    report,
                    new Trace(
                            taskId,
                            (System.nanoTime() - started) / 1_000_000,
                            List.copyOf(nodes),
                            budget.initialTokens(),
                            budget.remaining(),
                            calls.size(),
                            actual,
                            estimated,
                            unknown,
                            reserved,
                            planning,
                            exploration,
                            outlining,
                            validation,
                            evidenceFlow(report)));
        }
    }
}
