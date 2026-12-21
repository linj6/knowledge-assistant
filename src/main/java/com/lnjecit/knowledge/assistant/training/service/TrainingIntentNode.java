package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** B.1 内部节点，B.5 完成后继矩阵后才能注册到生产 Worker。 */
final class TrainingIntentNode implements TrainingWorker.Node {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TrainingBudget.Node NODE = TrainingBudget.Node.INTENT_RECOGNITION;
    private static final String CONTRACT = prompt("training-intent-v1");
    private static final String REPAIR = prompt("training-intent-repair-v1");
    private final TrainingModelGateway model;
    private final TrainingIntentTargets targets;
    private final TrainingExecutionRepository executions;
    private final TrainingFreeTextAnswer answers;
    private final boolean dynamic;
    private final TrainingInteraction interactions;

    TrainingIntentNode(
            TrainingModelGateway model,
            TrainingIntentTargets targets,
            TrainingExecutionRepository executions,
            TrainingFreeTextAnswer answers) {
        this(model, targets, executions, answers, null);
    }

    TrainingIntentNode(
            TrainingModelGateway model,
            TrainingIntentTargets targets,
            TrainingExecutionRepository executions,
            TrainingFreeTextAnswer answers,
            TrainingInteraction interactions) {
        this.model = model;
        this.targets = targets;
        this.executions = executions;
        this.answers = answers;
        this.dynamic = interactions != null;
        this.interactions = interactions;
    }

    @Override
    public boolean supports(String action, String step) {
        return "FREE_TEXT".equals(action) && "FREE_TEXT".equals(step);
    }

    @Override
    public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
        TrainingExecution execution = context.generation();
        if (!supports(execution.action(), execution.currentStep())) throw TrainingPlanService.ineligible();
        TrainingExecution original = execution;
        while (original.retryOfExecutionId() != null) {
            original = executions
                    .findExecution(execution.ownerUserId(), original.retryOfExecutionId())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!original.taskId().equals(execution.taskId()) || !"FREE_TEXT".equals(original.action()))
                throw TrainingPlanService.ineligible();
        }
        JsonNode raw = JSON.readTree(original.input()).path("request").path("text");
        if (!raw.isTextual() || raw.asText().isBlank()) throw TrainingPlanService.ineligible();
        TrainingIntentTargets.Basis basis = targets.read(execution, raw.asText());
        ObjectNode input =
                JSON.createObjectNode().put("userInput", raw.asText()).put("currentQuestion", basis.question());
        input.put(
                "currentTurnStatus",
                basis.turnStatus() == null ? null : basis.turnStatus().name());
        input.put(
                "assistanceImpact",
                basis.assistance() == null ? null : basis.assistance().name());
        input.set(
                "allowedIntents",
                JSON.valueToTree(Arrays.stream(TrainingIntentCandidate.Intent.values())
                        .filter(intent -> intent != TrainingIntentCandidate.Intent.ANSWER
                                || basis.turnStatus() == TrainingTurnStatus.WAITING_ANSWER)
                        .toList()));
        List<TrainingIntentTargets.Entry> sent = new ArrayList<>(basis.candidates());
        // 优先保留当前位置及相邻目标，完整请求预算内再保留其他候选。
        String mentioned = TrainingPlanCandidate.key(raw.asText());
        sent.sort(Comparator.comparingInt(entry -> {
            if (entry.position() == TrainingIntentCandidate.Selector.CURRENT) return 0;
            if (mentioned.contains(TrainingPlanCandidate.key(entry.label()))) return 1;
            return entry.position() != null ? 2 : 3;
        }));
        while (true) {
            input.putArray("candidates");
            for (TrainingIntentTargets.Entry entry : sent) {
                ObjectNode item = input.withArray("candidates")
                        .addObject()
                        .put("ref", entry.ref())
                        .put("type", entry.type().name())
                        .put(
                                "label",
                                entry.position() == TrainingIntentCandidate.Selector.CURRENT
                                                && entry.type() == TrainingIntentCandidate.TargetType.TURN
                                        ? "CURRENT"
                                        : entry.label());
                if (entry.position() != null)
                    item.put("selector", entry.position().name());
            }
            if (model.fits(NODE, CONTRACT, input.toString())) break;
            if (sent.isEmpty() || sent.getLast().position() == TrainingIntentCandidate.Selector.CURRENT)
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.BUDGET_EXCEEDED);
            sent.removeLast();
        }
        TrainingIntentTargets.Basis actual = new TrainingIntentTargets.Basis(
                basis.owner(),
                basis.taskId(),
                basis.planVersion(),
                basis.stateVersion(),
                basis.moduleId(),
                basis.pointId(),
                basis.turnId(),
                basis.turnStatus(),
                basis.assistance(),
                basis.question(),
                List.copyOf(sent));
        List<TrainingLocalContext.Evidence> dependencies = targets.dependencies(execution, actual);
        String user = input.toString();
        Runnable verify = () -> {
            TrainingIntentTargets.Basis current = targets.read(execution, raw.asText());
            if (!basis.equals(current) || !dependencies.equals(targets.dependencies(execution, actual)))
                throw TrainingPlanService.ineligible();
        };
        TrainingModelGateway.Reply reply =
                model.call(context, NODE, TrainingBudget.Attempt.NORMAL, CONTRACT, user, verify);
        if (reply.transientFailure())
            reply = model.call(context, NODE, TrainingBudget.Attempt.TRANSIENT_RETRY, CONTRACT, user, verify);
        TrainingIntentCandidate candidate;
        try {
            candidate = parse(reply);
        } catch (IllegalArgumentException malformed) {
            ObjectNode repair = JSON.createObjectNode();
            repair.set("request", input);
            repair.put("candidate", reply.text());
            try {
                candidate = parse(model.call(
                        context,
                        NODE,
                        TrainingBudget.Attempt.STRUCTURE_REPAIR,
                        CONTRACT + "\n" + REPAIR,
                        repair.toString(),
                        verify));
            } catch (IllegalArgumentException invalid) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INVALID_INTENT);
            }
        }
        Optional<TrainingIntentTargets.Entry> bound = targets.bind(candidate, actual, basis);
        boolean answer = candidate.intent() == TrainingIntentCandidate.Intent.ANSWER && bound.isPresent();
        ObjectNode receipt = JSON.createObjectNode();
        ObjectNode intent = receipt.putObject("intentRecognition").put("schemaVersion", 1);
        ObjectNode candidateJson = JSON.valueToTree(candidate);
        candidateJson.put("schemaVersion", 1);
        intent.set("candidate", candidateJson);
        intent.set("sourceDependencies", JSON.valueToTree(dependencies));
        ObjectNode savedBasis = JSON.valueToTree(actual);
        savedBasis.remove("question");
        for (JsonNode entry : savedBasis.path("candidates")) ((ObjectNode) entry).remove("label");
        intent.set("basis", savedBasis);
        bound.ifPresent(entry -> {
            ObjectNode binding = JSON.valueToTree(entry);
            binding.remove("label");
            intent.set("boundTarget", binding);
        });
        boolean targetRequired =
                switch (candidate.intent()) {
                    case ANSWER, HINT, NAVIGATE, REANSWER, SKIP, CHALLENGE -> true;
                    default -> candidate.target() != null;
                };
        boolean clarify =
                candidate.intent() == TrainingIntentCandidate.Intent.CLARIFY || (targetRequired && bound.isEmpty());
        intent.put("status", answer ? "ANSWER_ACCEPTED" : clarify ? "CLARIFY" : "RECOGNIZED");
        if (clarify)
            intent.put(
                    "clarificationQuestion",
                    candidate.clarificationQuestion() == null ? "请明确你要操作的题目或训练位置。" : candidate.clarificationQuestion());
        TrainingWorker.StepResult answerStep =
                answer ? answers.recognizedAnswer(execution).orElseThrow(TrainingPlanService::ineligible) : null;
        TrainingWorker.StepResult movement = dynamic
                        && !clarify
                        && java.util.Set.of(
                                        TrainingIntentCandidate.Intent.CONTINUE,
                                        TrainingIntentCandidate.Intent.SKIP,
                                        TrainingIntentCandidate.Intent.NAVIGATE,
                                        TrainingIntentCandidate.Intent.REANSWER)
                                .contains(candidate.intent())
                ? interactions.intentMovement(execution, candidate.intent(), bound.orElse(null))
                : null;
        if (movement != null) receipt.setAll((ObjectNode) JSON.readTree(movement.patch()));
        TrainingWorker.StepResult next = answerStep == null ? movement : answerStep;
        boolean explain = dynamic
                && !clarify
                && basis.turnId() != null
                && java.util.Set.of(
                                TrainingIntentCandidate.Intent.HINT,
                                TrainingIntentCandidate.Intent.EXPLAIN,
                                TrainingIntentCandidate.Intent.QUESTION)
                        .contains(candidate.intent())
                && (bound.isEmpty()
                        || java.util.Objects.equals(bound.get().turnId(), basis.turnId())
                        || bound.get().type() == TrainingIntentCandidate.TargetType.MODULE
                        || bound.get().type() == TrainingIntentCandidate.TargetType.KNOWLEDGE_POINT);
        if (explain) {
            receipt.put("continuationSchemaVersion", 2);
            receipt.set(
                    "continuation",
                    JSON.valueToTree(new TrainingContinuation(
                            basis.planVersion(), basis.moduleId(), basis.pointId(), basis.turnId(), null)));
            ObjectNode explanation = receipt.putObject("decisionContinuation")
                    .put("schemaVersion", 1)
                    .put("status", "PENDING")
                    .put("action", candidate.intent().name())
                    .put("focus", raw.asText());
            bound.ifPresent(
                    entry -> explanation.put("targetType", entry.type().name()).put("targetId", entry.id()));
        }
        if (dynamic
                && !clarify
                && candidate.intent() == TrainingIntentCandidate.Intent.CHALLENGE
                && bound.isPresent()) {
            TrainingIntentTargets.Entry entry = bound.get();
            receipt.putObject("challenge")
                    .put("schemaVersion", 1)
                    .put("status", "PENDING_REVIEW")
                    .put("turnId", String.valueOf(entry.turnId()))
                    .put("revisionId", entry.revisionId())
                    .put("text", raw.asText());
        }
        return new TrainingWorker.StepResult(
                next != null ? next.nextStep() : explain ? "EXPLAINING" : "FINISHED",
                receipt.toString(),
                next != null ? next.finished() : !explain,
                task -> {
                    targets.revalidate(task, execution, actual, raw.asText());
                    if (!dependencies.equals(targets.dependencies(execution, actual)))
                        throw TrainingPlanService.ineligible();
                    if (next != null) next.write().accept(task);
                    else if (explain) executions.supersedeAssessmentContinuations(task);
                });
    }

    private static TrainingIntentCandidate parse(TrainingModelGateway.Reply reply) {
        reply.requireCompleted();
        if (reply.text() == null || reply.text().isBlank()) throw TrainingIntentCandidate.invalid();
        return TrainingIntentCandidate.parse(reply.text());
    }

    private static String prompt(String name) {
        try {
            return new ClassPathResource("prompts/" + name + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("Training Prompt resource unavailable", failure);
        }
    }
}
