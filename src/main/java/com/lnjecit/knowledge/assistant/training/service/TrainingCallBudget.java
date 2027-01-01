package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Attempt;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Call;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Outcome;
import com.lnjecit.knowledge.assistant.training.service.TrainingBudget.Resource;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class TrainingCallBudget {
    public enum FeeKind {
        ACTUAL,
        ESTIMATED,
        UNKNOWN
    }

    public record Fee(FeeKind kind, Long micros) {
        public Fee {
            if (kind == null || (kind == FeeKind.UNKNOWN ? micros != null : micros == null || micros < 0)) {
                throw TrainingBudget.invalid();
            }
        }
    }

    public record Usage(long input, long output, Fee fee) {
        public Usage {
            if (input < 0 || output < 0 || fee == null) {
                throw TrainingBudget.invalid();
            }
            Math.addExact(input, output);
        }
    }

    public record Permit(long chain, String key, Duration timeout) {}

    private final TrainingCheckpoint checkpoint;
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;
    private final TrainingAssessmentAllowance assessmentAllowance;

    TrainingCallBudget(
            TrainingCheckpoint checkpoint,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingAssessmentAllowance assessmentAllowance) {
        this.checkpoint = checkpoint;
        this.tasks = tasks;
        this.executions = executions;
        this.assessmentAllowance = assessmentAllowance;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = TrainingBudget.Exhausted.class)
    public Optional<Permit> reserve(TrainingExecution generation, Call call) {
        TrainingCheckpoint.Locked locked = checkpoint.lock(generation).orElseThrow(CancellationException::new);
        if (call.node() == TrainingBudget.Node.QUESTIONING) {
            assessmentAllowance.requireCurrentPoint(locked.task());
        }
        TrainingExecution row = locked.execution();
        TrainingBudget task = TrainingBudget.readTask(locked.task().budget());
        TrainingBudget chain = TrainingBudget.readExecution(row.budget());
        String key =
                TrainingBudget.key(row.id(), row.runVersion(), row.currentStep(), call.sequence(), call.resource());
        if (chain.calls.has(key)) {
            return Optional.empty();
        }
        if (call.attempt() != Attempt.NORMAL) {
            for (JsonNode entry : chain.calls) {
                if (row.currentStep().equals(entry.get("step").asText())
                        && call.node().name().equals(entry.get("node").asText())
                        && call.attempt().name().equals(entry.get("attempt").asText())) {
                    throw new TrainingBudget.Exhausted("Training node attempt exhausted");
                }
            }
        }
        long tokens = Math.addExact(call.input(), call.output());
        try {
            task.require(call.resource(), tokens);
            chain.require(call.resource(), tokens);
        } catch (TrainingBudget.Exhausted exhausted) {
            // 记录实际未获预占的必要调用，让续步恢复区分资源耗尽与普通节点失败。
            // 补证、修复和瞬时重试不证明下一次普通调用一定无法执行。
            boolean assessment = TrainingRetry.assessmentStep(row) && call.node() == TrainingBudget.Node.ASSESSING;
            boolean continuation = row.result() != null
                    && tools.jackson.databind.json.JsonMapper.builder()
                            .build()
                            .readTree(row.result())
                            .path("decisionContinuation")
                            .hasNonNull("sourceRevisionId");
            if (call.node() != TrainingBudget.Node.COMPACTION
                    && (assessment || continuation)
                    && call.attempt() == Attempt.NORMAL
                    && (call.resource() == Resource.CHAT ? call.sequence() == 0 : call.sequence() < 100)) {
                chain.data
                        .putObject(assessment ? "blockedAssessmentCall" : "blockedContinuationCall")
                        .put("schemaVersion", 1)
                        .put("executionId", row.id())
                        .put("runVersion", row.runVersion())
                        .put("step", row.currentStep())
                        .put("resource", call.resource().name())
                        .put("tokens", tokens);
                executions.writeBudget(row, chain.data.toString());
            }
            throw exhausted;
        }

        OffsetDateTime now = executions.databaseTime();
        OffsetDateTime end = row.runDeadlineAt().isBefore(row.deadlineAt()) ? row.runDeadlineAt() : row.deadlineAt();
        Duration remaining = Duration.between(now, end);
        if (remaining.isNegative() || remaining.isZero()) {
            throw new CancellationException();
        }
        Duration cap = Duration.ofSeconds(call.resource() == Resource.CHAT ? 120 : 30);
        Duration timeout = remaining.compareTo(cap) < 0 ? remaining : cap;

        // 旧代次已失去结算资格，未决调用按原预占量转入未知消耗。
        converge(task, chain, row, false);
        task.account("pending", call.resource(), 1, tokens);
        chain.account("pending", call.resource(), 1, tokens);
        chain.calls
                .putObject(key)
                .put("execution", row.id())
                .put("generation", row.runVersion())
                .put("step", row.currentStep())
                .put("sequence", call.sequence())
                .put("node", call.node().name())
                .put("resource", call.resource().name())
                .put("attempt", call.attempt().name())
                .put("tokens", tokens)
                .put("outcome", Outcome.PENDING.name());
        if (call.resource() == Resource.CHAT) {
            // 节点和步骤决定已部署的模板版本。仅记录标识，不保存 Prompt 正文。
            String version =
                    switch (call.node()) {
                        case PLANNING -> "GENERATE_PLAN".equals(row.currentStep())
                                ? "training-planning-v2"
                                : "training-replanning-v2";
                        case QUESTIONING -> "GENERATING_FIRST_QUESTION".equals(row.currentStep())
                                ? "training-questioning-v1"
                                : "training-questioning-v2";
                        case ASSESSING -> "REVIEWING_HISTORICAL_ASSESSMENT".equals(row.currentStep())
                                ? "training-historical-assessment-v1"
                                : "training-assessing-v1";
                        case EXPLAINING -> "training-explaining-v1";
                        case INTENT_RECOGNITION -> "training-intent-v1";
                        case REPORTING -> "training-report-v1";
                        default -> null;
                    };
            if (version != null) TrainingBudget.object(chain.calls.get(key)).put("promptVersion", version);
        }
        write(locked.task(), row, task, chain);
        return Optional.of(new Permit(chain.chainId, key, timeout));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean settle(TrainingExecution generation, Permit permit, Outcome outcome, Usage usage) {
        return settle(generation, permit, outcome, usage, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean settle(
            TrainingExecution generation,
            Permit permit,
            Outcome outcome,
            Usage usage,
            Long elapsedMillis,
            String model) {
        if (outcome == null || outcome == Outcome.PENDING || (outcome == Outcome.KNOWN) != (usage != null)) {
            throw TrainingBudget.invalid();
        }
        TrainingCheckpoint.Locked locked = settlementLock(generation);
        if (locked == null) {
            return false;
        }
        TrainingExecution row = locked.execution();
        TrainingBudget chain = TrainingBudget.readExecution(row.budget());
        JsonNode entry = chain.calls.get(permit.key());
        if (chain.chainId != permit.chain()
                || !(entry instanceof ObjectNode call)
                || !Outcome.PENDING.name().equals(call.get("outcome").asText())
                || row.id() != call.get("execution").asLong()
                || row.runVersion() != call.get("generation").asLong()
                || !row.currentStep().equals(call.get("step").asText())) {
            return false;
        }
        TrainingBudget task = TrainingBudget.readTask(locked.task().budget());
        if (elapsedMillis != null) call.put("elapsedMillis", elapsedMillis);
        if (model != null && model.matches("[a-zA-Z0-9._:/-]{1,100}")) call.put("model", model);
        settle(task, chain, call, outcome, usage);
        write(locked.task(), row, task, chain);
        return true;
    }

    private TrainingCheckpoint.Locked settlementLock(TrainingExecution generation) {
        TrainingCheckpoint.Locked eligible = checkpoint.lock(generation).orElse(null);
        if (eligible != null) {
            return eligible;
        }
        // 取消清理窗口内仅允许当前代次记录消耗，业务 Checkpoint 仍按原守卫裁决。
        long owner = generation.ownerUserId();
        TrainingTask task = tasks.lockOwned(owner, generation.taskId()).orElse(null);
        if (task == null) {
            return null;
        }
        return executions
                .lockOwned(owner, task.id(), generation.id())
                .filter(row -> row.status() == TrainingExecutionStatus.CANCEL_REQUESTED
                        && row.runVersion().equals(generation.runVersion())
                        && row.expectedStateVersion().equals(generation.expectedStateVersion())
                        && row.currentStep().equals(generation.currentStep()))
                .filter(row -> {
                    OffsetDateTime now = executions.databaseTime();
                    return now.isBefore(row.deadlineAt())
                            && now.isBefore(row.runDeadlineAt())
                            && now.isBefore(row.cancelRequestedAt().plusSeconds(60));
                })
                .map(row -> new TrainingCheckpoint.Locked(task, row, false))
                .orElse(null);
    }

    // 调用方持有 Task 和 Execution 行锁，并在同一事务结束代次或续步。
    static String retire(
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingTask taskRow,
            TrainingExecution row) {
        if (row.budget() == null || !TrainingBudget.hasLedger(row.budget())) {
            return row.budget();
        }
        TrainingBudget chain = TrainingBudget.readExecution(row.budget());
        // 没有供应商调用待收尾时，允许旧任务完成纯业务状态迁移。
        if (!chain.hasPendingCalls()) {
            return row.budget();
        }
        TrainingBudget task = TrainingBudget.readTask(taskRow.budget());
        if (converge(task, chain, row, true)) {
            tasks.writeBudget(taskRow, task.data.toString());
            executions.writeBudget(row, chain.data.toString());
        }
        return chain.data.toString();
    }

    private static boolean converge(TrainingBudget task, TrainingBudget chain, TrainingExecution row, boolean all) {
        boolean changed = false;
        for (JsonNode entry : chain.calls) {
            ObjectNode call = TrainingBudget.object(entry);
            if (Outcome.PENDING.name().equals(call.get("outcome").asText())
                    && (all
                            || row.id() != call.get("execution").asLong()
                            || row.runVersion() != call.get("generation").asLong())) {
                settle(task, chain, call, Outcome.UNKNOWN, null);
                changed = true;
            }
        }
        return changed;
    }

    private static void settle(
            TrainingBudget task, TrainingBudget chain, ObjectNode call, Outcome outcome, Usage usage) {
        Resource resource = Resource.valueOf(call.get("resource").asText());
        long reserved = call.get("tokens").asLong();
        task.account("pending", resource, -1, -reserved);
        chain.account("pending", resource, -1, -reserved);
        switch (outcome) {
            case UNKNOWN -> {
                task.account("unknown", resource, 1, reserved);
                chain.account("unknown", resource, 1, reserved);
                call.put("feeKind", FeeKind.UNKNOWN.name());
            }
            case KNOWN -> {
                long tokens = Math.addExact(usage.input(), usage.output());
                if (resource != Resource.CHAT && tokens != 0) {
                    throw TrainingBudget.invalid();
                }
                task.account("known", resource, 1, tokens);
                chain.account("known", resource, 1, tokens);
                call.put("actualInput", usage.input()).put("actualOutput", usage.output());
                call.put("feeKind", usage.fee().kind().name());
                if (usage.fee().micros() != null) {
                    call.put("feeMicros", usage.fee().micros());
                }
            }
            case RELEASED -> {}
            case PENDING -> throw TrainingBudget.invalid();
        }
        call.put("outcome", outcome.name());
    }

    private void write(TrainingTask taskRow, TrainingExecution row, TrainingBudget task, TrainingBudget chain) {
        tasks.writeBudget(taskRow, task.data.toString());
        executions.writeBudget(row, chain.data.toString());
    }
}
