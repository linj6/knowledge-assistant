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

    TrainingFreeTextAnswer(
            TrainingCheckpoint checkpoint,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingTaskRepository tasks,
            TrainingAssessmentAllowance allowance) {
        this.checkpoint = checkpoint;
        this.executions = executions;
        this.turns = turns;
        this.tasks = tasks;
        this.allowance = allowance;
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
        String snapshot = original.input();
        JsonNode answer = JSON.readTree(snapshot).path("request").path("text");
        if (!answer.isTextual() || answer.asText().isBlank()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        return Optional.of(new TrainingWorker.StepResult("ASSESSING_FORMAL_ANSWER", "{}", false, task -> {
            TrainingTurn turn = turns.lockOwned(task.ownerUserId(), task.id(), generation.turnId())
                    .orElseThrow();
            if (!TrainingStateRules.canTrain(task, null)
                    || !turns.isCurrent(task, turn, TrainingTurnStatus.WAITING_ANSWER)) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
            }
            allowance.require(task, turn.pointKey());
            turns.acceptAnswer(task.ownerUserId(), task.id(), turn.id(), generation.id(), answer.asText(), snapshot);
            tasks.advanceStateVersion(task);
        }));
    }
}
