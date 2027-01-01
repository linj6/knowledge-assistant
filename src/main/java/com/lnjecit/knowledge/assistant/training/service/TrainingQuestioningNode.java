package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingQuestioningNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TrainingBudget.Node NODE = TrainingBudget.Node.QUESTIONING;
    private static final String CONTRACT = prompt("training-questioning-v1");
    private static final String REPAIR_CONTRACT = prompt("training-questioning-repair-v1");
    private final TrainingModelGateway model;
    private final TrainingTaskRepository tasks;
    private final TrainingQuestionCheckpoint questions;
    private final TrainingPlanService plans;
    private final Optional<TrainingLocalContext> local;

    TrainingQuestioningNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingQuestionCheckpoint questions,
            TrainingPlanService plans,
            Optional<TrainingLocalContext> local) {
        this.model = model;
        this.tasks = tasks;
        this.questions = questions;
        this.plans = plans;
        this.local = local;
    }

    @Override
    public boolean supports(String action, String step) {
        return TrainingQuestionCheckpoint.supportsFirstQuestion(action, step);
    }

    @Override
    public boolean supports(TrainingExecution execution) {
        return supports(execution.action(), execution.currentStep())
                && model.available()
                && ("GENERAL".equals(execution.actualSourceMode())
                        || ("LOCAL".equals(execution.actualSourceMode()) && local.isPresent()));
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution row = context.generation();
        TrainingTask task =
                tasks.findTask(row.ownerUserId(), row.taskId()).orElseThrow(TrainingPlanService::ineligible);
        if (!supports(row) || !task.sourceMode().equals(row.actualSourceMode())) throw TrainingPlanService.ineligible();
        TrainingQuestionCheckpoint.Position position = questions.position(task);
        java.util.List<TrainingLocalContext.Evidence> planSources =
                plans.requirePlanSource(task, position.plan().version(), false);
        ObjectNode payload = input(task, position);
        context.addMastery(payload, position.point().pointKey());
        boolean general = questions.general(task, position.point());
        if (general) payload.put("sourceMode", "GENERAL");
        String input = payload.toString();
        TrainingLocalContext.Context sources = "LOCAL".equals(task.sourceMode()) && !general
                ? local.orElseThrow()
                        .questioning(
                                context,
                                task,
                                CONTRACT,
                                input,
                                model,
                                position.point().title(),
                                position.point().objective(),
                                current -> {
                                    if (!position.equals(questions.position(current)))
                                        throw TrainingPlanService.ineligible();
                                    plans.requirePlanSource(
                                            current, position.plan().version(), true);
                                })
                : null;
        if (sources != null) payload = (ObjectNode) JSON.readTree(sources.input());
        TrainingContextBuilder.Prepared prepared =
                context.prepare(NODE, CONTRACT, payload, position.point().pointKey(), null, planSources);
        input = payload.toString();

        TrainingModelGateway.Reply reply = call(context, task, CONTRACT, input, TrainingBudget.Attempt.NORMAL, sources);
        if (reply.transientFailure())
            reply = call(context, task, CONTRACT, input, TrainingBudget.Attempt.TRANSIENT_RETRY, sources);
        TrainingQuestionCandidate candidate;
        try {
            candidate = parse(reply);
        } catch (IllegalArgumentException malformed) {
            // 只修复结构一次，原输入及实际资料仍受完整请求预算约束。
            ObjectNode repair = JSON.createObjectNode();
            repair.set("request", JSON.readTree(input));
            repair.put("candidate", reply.text());
            try {
                candidate = parse(call(
                        context,
                        task,
                        CONTRACT + "\n" + REPAIR_CONTRACT,
                        repair.toString(),
                        TrainingBudget.Attempt.STRUCTURE_REPAIR,
                        sources));
            } catch (IllegalArgumentException invalidRepair) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_QUESTION);
            }
        }
        candidate.requireEvidence(sources);
        return questions.result(context.generation(), position, candidate, sources, prepared);
    }

    static long minimumRequestTokens(TrainingTask task, TrainingQuestionCheckpoint.Position position) {
        ObjectNode input = input(task, position);
        // 首题的掌握状态与必要证据都计入最小请求，实际正文按发送内容预占。
        input.put("previousLevel", "UNASSESSED");
        if ("LOCAL".equals(task.sourceMode()))
            input.putArray("evidence").addObject().put("id", "E1").put("content", "x");
        return TrainingModelGateway.inputTokens(CONTRACT, input.toString()) + NODE.output;
    }

    private static ObjectNode input(TrainingTask task, TrainingQuestionCheckpoint.Position position) {
        return JSON.createObjectNode()
                .put("topic", task.topic())
                .put("trainingGoal", task.trainingGoal())
                .put("initialKnowledgeLevel", task.initialKnowledgeLevel())
                .put("supplementalRequirements", task.supplementalRequirements())
                .put("targetMasteryLevel", task.targetMasteryLevel())
                .put("sourceMode", task.sourceMode())
                .put("planObjective", position.plan().objective())
                .put("module", position.module().title())
                .put("moduleScope", position.module().description())
                .put("targetDepth", position.module().targetDepth())
                .put("point", position.point().title())
                .put("pointObjective", position.point().objective())
                .put("difficulty", position.difficulty())
                .put("generationMode", "INITIAL");
    }

    private TrainingModelGateway.Reply call(
            TrainingWorker.ExecutionContext context,
            TrainingTask task,
            String system,
            String input,
            TrainingBudget.Attempt attempt,
            TrainingLocalContext.Context sources) {
        return model.call(context, NODE, attempt, system, input, () -> {
            if (sources == null && "LOCAL".equals(task.sourceMode())) {
                TrainingQuestionCheckpoint.Position current = questions.position(task);
                if (!questions.general(task, current.point())) throw TrainingPlanService.ineligible();
                plans.requirePlanSource(task, task.activePlanVersion(), true);
            }
            if (sources != null) {
                local.orElseThrow().verify(context.generation(), sources.snapshot(), sources.evidence(), current -> {
                    if (!java.util.Objects.equals(current.activePlanVersion(), task.activePlanVersion()))
                        throw TrainingPlanService.ineligible();
                    plans.requirePlanSource(current, current.activePlanVersion(), true);
                });
            }
        });
    }

    private static TrainingQuestionCandidate parse(TrainingModelGateway.Reply reply) {
        reply.requireCompleted();
        if (reply.text() == null || reply.text().isBlank()) throw TrainingQuestionCandidate.invalid();
        return TrainingQuestionCandidate.parse(reply.text());
    }

    private static String prompt(String version) {
        try {
            return new ClassPathResource("prompts/" + version + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Training Prompt resource unavailable", failure);
        }
    }
}
