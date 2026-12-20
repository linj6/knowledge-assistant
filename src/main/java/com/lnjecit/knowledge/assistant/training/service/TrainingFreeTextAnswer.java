package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class TrainingFreeTextAnswer {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingCheckpoint checkpoint;
    private final TrainingExecutionRepository executions;
    private final TrainingTurnRepository turns;
    private final TrainingTaskRepository tasks;
    private final TrainingAssessmentAllowance allowance;
    private final TrainingAnswerQualification qualification;

    TrainingFreeTextAnswer(
            TrainingCheckpoint checkpoint,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingTaskRepository tasks,
            TrainingAssessmentAllowance allowance,
            TrainingAnswerQualification qualification) {
        this.checkpoint = checkpoint;
        this.executions = executions;
        this.turns = turns;
        this.tasks = tasks;
        this.allowance = allowance;
        this.qualification = qualification;
    }

    // 意图识别已确认是正式回答时调用。作答文本只取自原始请求。
    public Optional<TrainingExecution> acceptRecognizedAnswer(TrainingExecution generation) {
        return recognizedAnswer(generation).flatMap(result -> checkpoint.commit(generation, result));
    }

    public Optional<TrainingWorker.StepResult> recognizedAnswer(TrainingExecution generation) {
        if (!"FREE_TEXT".equals(generation.action())
                || !"FREE_TEXT".equals(generation.currentStep())
                || generation.turnId() == null) {
            return Optional.empty();
        }
        TrainingExecution original = executions
                .findExecution(generation.ownerUserId(), generation.id())
                .orElseThrow();
        while (original.retryOfExecutionId() != null) {
            original = executions
                    .findExecution(generation.ownerUserId(), original.retryOfExecutionId())
                    .orElseThrow();
        }
        TrainingExecution root = original;
        if (!root.taskId().equals(generation.taskId())
                || !java.util.Objects.equals(root.turnId(), generation.turnId())
                || !"FREE_TEXT".equals(root.action())) throw TrainingPlanService.ineligible();
        String snapshot = root.input();
        JsonNode answer = JSON.readTree(snapshot).path("request").path("text");
        if (!answer.isTextual() || answer.asText().isBlank()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        return Optional.of(new TrainingWorker.StepResult("ASSESSING_FORMAL_ANSWER", "{}", false, task -> {
            TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), generation.turnId())
                    .orElseThrow();
            if (!TrainingStateRules.canTrain(task, null)
                    || turns.hasUnprocessedAnswer(task.ownerUserId(), task.id())
                    || !turns.isCurrent(task, turn, TrainingTurnStatus.WAITING_ANSWER)) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
            }
            allowance.require(task, turn.pointKey());
            String frozen = qualification.freeze(task, turn, root, snapshot);
            turns.acceptAnswer(task.ownerUserId(), task.id(), turn.id(), generation.id(), answer.asText(), frozen);
            tasks.advanceOutcome(task);
        }));
    }
}
