package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.service.TrainingAdmission.Rejection;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Attempt;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Node;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public final class TrainingReportingNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PROMPT = prompt();
    private final TrainingReportCheckpoint reports;
    private final TrainingCheckpoint checkpoint;
    private final TrainingContextBuilder builder;
    private final TrainingModelGateway model;
    private final TransactionTemplate transactions;

    TrainingReportingNode(
            TrainingReportCheckpoint reports,
            TrainingCheckpoint checkpoint,
            TrainingContextBuilder builder,
            TrainingModelGateway model,
            PlatformTransactionManager manager) {
        this.reports = reports;
        this.checkpoint = checkpoint;
        this.builder = builder;
        this.model = model;
        this.transactions = new TransactionTemplate(manager);
    }

    private static String prompt() {
        try {
            return new ClassPathResource("prompts/training-report-v1.txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Training report prompt unavailable", failure);
        }
    }

    @Override
    public boolean supports(String action, String step) {
        return TrainingActionMatrix.reporting(action, step);
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution generation = context.generation();
        TrainingReportCheckpoint.Scope scope = transactions.execute(status -> {
            TrainingCheckpoint.Locked locked = checkpoint.lock(generation).orElseThrow(CancellationException::new);
            return reports.scope(locked.task(), locked.execution());
        });
        TrainingTask task = scope.task();
        JsonNode statistics = scope.statistics();
        JsonNode bound = JSON.readTree(generation.result());
        boolean first = "FINISH_TRAINING".equals(generation.action());
        if (bound.path("statisticsOnly").asBoolean()) {
            if (!first || !TrainingLocalAccess.explicitlyIndependent(generation.result()))
                throw TrainingPlanService.ineligible();
            return degraded(generation, task, statistics, Rejection.LOCAL_SOURCE_UNAVAILABLE);
        }
        if ("LOCAL".equals(task.sourceMode()) && TrainingLocalAccess.explicitlyIndependent(generation.result()))
            throw TrainingPlanService.ineligible();
        ObjectNode input = JSON.createObjectNode();
        input.set("statistics", statistics);
        TrainingContextBuilder.Prepared prepared = builder.prepareReport(generation, PROMPT, input);
        ObjectNode content;
        try {
            content = generate(context, prepared, input);
        } catch (TrainingBudget.Exhausted exhausted) {
            if (!first) throw exhausted;
            return verified(prepared, degraded(generation, task, statistics, Rejection.BUDGET_EXCEEDED));
        } catch (TrainingAdmission.Rejected failure) {
            if (!first
                    || !switch (failure.reason()) {
                        case MODEL_UNAVAILABLE,
                                MODEL_TIMEOUT,
                                MODEL_RATE_LIMITED,
                                MODEL_FAILED,
                                BUDGET_EXCEEDED -> true;
                        default -> false;
                    }) throw failure;
            return verified(prepared, degraded(generation, task, statistics, failure.reason()));
        }
        content.put("promptVersion", "training-report-v1");
        content.set("sourceDependencies", JSON.valueToTree(prepared.sources()));
        prepared.record(content);
        return verified(prepared, reports.result(generation, report(task, statistics, content, null)));
    }

    // 模型失败仍须复核本次准备的全部来源。只有受理时已证明独立的纯统计路径无需此检查。
    private static TrainingWorker.StepResult verified(
            TrainingContextBuilder.Prepared prepared, TrainingWorker.StepResult delivery) {
        return new TrainingWorker.StepResult(delivery.nextStep(), delivery.patch(), true, locked -> {
            prepared.verify().run();
            delivery.write().accept(locked);
        });
    }

    private ObjectNode generate(
            TrainingWorker.ExecutionContext context, TrainingContextBuilder.Prepared prepared, ObjectNode input) {
        String user = input.toString();
        TrainingModelGateway.Reply reply =
                model.call(context, Node.REPORTING, Attempt.NORMAL, PROMPT, user, prepared.verify());
        if (reply.transientFailure()) {
            reply = model.call(context, Node.REPORTING, Attempt.TRANSIENT_RETRY, PROMPT, user, prepared.verify());
        }
        reply.requireCompleted();
        try {
            return TrainingReportCandidate.parse(reply.text(), input);
        } catch (IllegalArgumentException invalid) {
            String repair = PROMPT + "\n上次结构或引用不合法，请按原始输入重新生成，只输出符合约束的 JSON。";
            TrainingModelGateway.Reply fixed =
                    model.call(context, Node.REPORTING, Attempt.STRUCTURE_REPAIR, repair, user, prepared.verify());
            fixed.requireCompleted();
            try {
                return TrainingReportCandidate.parse(fixed.text(), input);
            } catch (IllegalArgumentException rejected) {
                throw new TrainingAdmission.Rejected(Rejection.MODEL_FAILED);
            }
        }
    }

    static boolean safeReason(String reason) {
        return reason != null
                && java.util.Set.of(
                                "MODEL_UNAVAILABLE",
                                "MODEL_FAILED",
                                "MODEL_TIMEOUT",
                                "MODEL_RATE_LIMITED",
                                "BUDGET_EXCEEDED",
                                "LOCAL_SOURCE_UNAVAILABLE")
                        .contains(reason);
    }

    static ObjectNode safeDegraded() {
        return JSON.createObjectNode().put("schemaVersion", 1).put("summary", "训练统计已保存，定性分析待补充。");
    }

    private TrainingWorker.StepResult degraded(
            TrainingExecution generation, TrainingTask task, JsonNode statistics, Rejection reason) {
        return reports.result(generation, report(task, statistics, safeDegraded(), reason.name()));
    }

    private TrainingReport report(TrainingTask task, JsonNode statistics, ObjectNode content, String reason) {
        return new TrainingReport(
                task.id(),
                1,
                task.activePlanVersion(),
                task.outcomeVersion(),
                task.completionReason(),
                reason == null ? "FULL" : "DEGRADED",
                statistics.toString(),
                content.toString(),
                reason,
                java.time.OffsetDateTime.now());
    }
}
