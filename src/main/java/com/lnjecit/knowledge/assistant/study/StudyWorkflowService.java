package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.generating.StudyReportGenerator;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.PlanningResult;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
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
import org.springframework.stereotype.Service;

@Service
public class StudyWorkflowService {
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
        return execute(request, new StudyChatBudget());
    }

    public StudyWorkflowResult execute(StudyRequest request, StudyChatBudget budget) {
        Context context = new Context(budget);
        try {
            context.planning = planner.plan(request, context.budget);
            context.finish("SUCCESS", null);

            context.exploration =
                    explorer.explore(request.ownerUserId(), request.knowledgeBaseId(), context.planning.plan());
            ExplorationResult.Status retrieval = context.exploration.status();
            context.finish(retrieval.name(), retrieval == ExplorationResult.Status.FAILED ? "RETRIEVAL_FAILED" : null);
            // 部分检索成功时保留原始证据和诊断，空结果则在下一次 Chat 前结束。
            if (retrieval == ExplorationResult.Status.EMPTY_RESULT) {
                return context.result(Status.INSUFFICIENT_EVIDENCE, null);
            }
            if (retrieval == ExplorationResult.Status.FAILED) return context.result(Status.FAILED, null);

            context.outlining = outliner.outline(context.planning.plan(), context.exploration, context.budget);
            context.finish("SUCCESS", null);

            GenerationResult generation = generator.generate(
                    context.planning.plan(), context.exploration, context.outlining.outline(), context.budget);
            context.finish("SUCCESS", null);

            ValidationResult validation = validator.validate(context.planning.plan(), generation, budget);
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
            String error = failure instanceof PlanningException
                            || failure instanceof StudySynthesisModel.SynthesisException
                            || failure instanceof ExplorationException
                    ? failure.getMessage()
                    : failure.getClass().getSimpleName();
            context.finish("FAILED", error);
            return context.result(Status.FAILED, null);
        }
    }

    private static final class Context {
        private final UUID taskId = UUID.randomUUID();
        private final long started = System.nanoTime();
        private long nodeStarted = started;
        private final StudyChatBudget budget;

        private Context(StudyChatBudget budget) {
            this.budget = budget;
        }

        private final List<Node> nodes = new ArrayList<>();
        private PlanningResult planning;
        private ExplorationResult exploration;
        private OutlineResult outlining;
        private ValidationResult.Status validation;

        private void finish(String status, String error) {
            Stage stage = Stage.values()[nodes.size()];
            StudyChatBudget.Charge call =
                    switch (stage) {
                        case PLANNING, OUTLINING, GENERATING -> budget.takeLastCall();
                        default -> null;
                    };
            long now = System.nanoTime();
            nodes.add(new Node(stage, status, (now - nodeStarted) / 1_000_000, error, call));
            nodeStarted = now;
        }

        private StudyWorkflowResult result(Status status, StudyReport report) {
            long calls = 0;
            long actual = 0;
            long estimated = 0;
            long unknown = 0;
            long reserved = 0;
            for (Node node : nodes) {
                if (node.chat() == null) continue;
                calls++;
                switch (node.chat().source()) {
                    case ACTUAL -> actual += node.chat().tokens();
                    case ESTIMATED -> estimated += node.chat().tokens();
                    case UNKNOWN -> {
                        unknown++;
                        reserved += node.chat().tokens();
                    }
                }
            }
            while (nodes.size() < Stage.values().length) {
                nodes.add(new Node(Stage.values()[nodes.size()], "SKIPPED", 0, null, null));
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
                            calls,
                            actual,
                            estimated,
                            unknown,
                            reserved,
                            planning,
                            exploration,
                            outlining,
                            validation));
        }
    }
}
