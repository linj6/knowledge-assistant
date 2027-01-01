package com.lnjecit.knowledge.assistant.training.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecutionStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingReportRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingReportCheckpoint {
    public enum Action {
        FINISH_TRAINING,
        RESTART_FIRST_REPORT,
        REGENERATE_REPORT,
        SUPPLEMENT_REPORT,
        UPDATE_REPORT
    }

    public record Request(
            Action action,
            long stateVersion,
            String completionReason,
            @JsonInclude(JsonInclude.Include.NON_NULL) UUID candidateId,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long previousOutcomeVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL) String previousGeneratedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long sourceExecutionId) {
        public Request(Action action, long stateVersion, String completionReason, UUID candidateId) {
            this(action, stateVersion, completionReason, candidateId, null, null, null);
        }

        public Request(Action action, long stateVersion, String completionReason) {
            this(action, stateVersion, completionReason, null);
        }
    }

    public record View(String quality, boolean stale, String statistics, String content, String degradationReason) {}

    record Scope(TrainingTask task, JsonNode statistics, TrainingReport previous) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int REPORT_PROTOCOL_VERSION = 1;
    private final TrainingReportRepository reports;
    private final TrainingTaskRepository tasks;
    private final TrainingLocalAccess localAccess;
    private final TrainingExecutionRepository executions;
    private final TrainingDispatch dispatch;
    private final TrainingTurnRepository turns;
    private final TrainingStatisticsService statistics;
    private final TrainingPlanService plans;
    private final Optional<TrainingLocalContext> local;

    TrainingReportCheckpoint(
            TrainingReportRepository reports,
            TrainingTaskRepository tasks,
            TrainingLocalAccess localAccess,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingDispatch dispatch,
            TrainingStatisticsService statistics,
            TrainingPlanService plans,
            Optional<TrainingLocalContext> local) {
        this.statistics = statistics;
        this.plans = plans;
        this.local = local;
        this.reports = reports;
        this.tasks = tasks;
        this.localAccess = localAccess;
        this.executions = executions;
        this.dispatch = dispatch;
        this.turns = turns;
    }

    @Transactional
    public TrainingExecution admit(long owner, long taskId, UUID requestId, Request request) {
        Objects.requireNonNull(requestId);
        TrainingLocalAccess.Locked source = localAccess.lock(owner, taskId).orElseThrow();
        TrainingTask task = source.task();
        TrainingRequestIdentity.Canonical identity = reportIdentity(request);
        TrainingExecution existing = executions.findRequest(owner, taskId, requestId);
        if (existing != null) {
            // 重放按已受理请求的编码比较，旧请求保留原指纹和原始业务前置条件。
            if (!matchesRequest(existing, identity)
                    && !matchesRequest(existing, TrainingRequestIdentity.canonical("REPORT", request))) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.REQUEST_CONFLICT);
            }
            return existing;
        }
        if (request.action() == null
                || (request.candidateId() != null
                        && (request.action() != Action.FINISH_TRAINING || !"NORMAL".equals(request.completionReason())))
                || task.stateVersion() != request.stateVersion()
                || executions.findActive(owner, taskId).isPresent()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingReport previous = reports.findReport(owner, taskId).orElse(null);
        if (request.previousOutcomeVersion() != null
                && (previous == null
                        || !request.previousOutcomeVersion().equals(previous.sourceOutcomeVersion())
                        || !previous.generatedAt().toInstant().toString().equals(request.previousGeneratedAt())))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.STALE_STATE);
        TrainingExecution original = null;
        if (request.action() == Action.RESTART_FIRST_REPORT) {
            original = requireRestart(task, request, previous);
            if (request.sourceExecutionId() != null && !original.id().equals(request.sourceExecutionId()))
                throw TrainingPlanService.ineligible();
        } else if (request.action() == Action.FINISH_TRAINING) {
            if (!TrainingStateRules.canTransitionTask(task.status(), TrainingTaskStatus.FINISHING)
                    || previous != null
                    || !("EARLY_FINISH".equals(request.completionReason())
                            || "NORMAL".equals(request.completionReason()))) {
                throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
            }
            if ("NORMAL".equals(request.completionReason())) {
                TrainingExecution receipt =
                        executions.findLatest(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
                statistics.requireCompletion(task, receipt, request.candidateId());
            }
            // 提前结束保留已受理答卷，关闭未答题和不再适用的续步。
            executions.abandonAssessmentContinuations(task);
            if (turns.currentTurnId(task) != null) {
                TrainingTurn turn = turns.lockOwned(owner, taskId, turns.currentTurnId(task))
                        .orElseThrow();
                if (turn.status() == TrainingTurnStatus.WAITING_ANSWER) {
                    turns.finishUnanswered(owner, taskId, turn.id(), TrainingTurnStatus.CLOSED);
                }
            }
            tasks.beginReport(task, request.completionReason());
            task = tasks.findTask(owner, taskId).orElseThrow();
        } else if (task.status() != TrainingTaskStatus.COMPLETED
                || request.completionReason() != null
                || !updateEligible(request.action(), task, previous)) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        boolean independent = statisticsOnly(task.sourceMode(), source.sourceAvailable(), request.action());
        if (!independent && "LOCAL".equals(task.sourceMode())) {
            try {
                plans.requirePlanSource(task, task.activePlanVersion(), true);
            } catch (TrainingAdmission.Rejected rejected) {
                if (request.action() != Action.FINISH_TRAINING
                        || rejected.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw rejected;
                independent = true;
            }
        }
        OffsetDateTime now = executions.databaseTime();
        ObjectNode result = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()) && !independent)
                .put("statisticsOnly", independent)
                .put("reportProtocolVersion", REPORT_PROTOCOL_VERSION);
        if (original != null) {
            JsonNode prior = JSON.readTree(original.result());
            // 旧续步只有范围绑定。仅在原计划、位置、成果版本全部匹配时补齐快照。
            result.set("reportStatistics", scope(task, original).statistics());
            result.put("statisticsOnly", prior.path("statisticsOnly").asBoolean());
            result.set("requiresLocalAccess", prior.path("requiresLocalAccess"));
        } else if (request.action() == Action.REGENERATE_REPORT || request.action() == Action.SUPPLEMENT_REPORT) {
            JsonNode fixed = JSON.readTree(previous.statistics());
            if (!fixed.equals(authoritative(task))) throw TrainingPlanService.ineligible();
            result.set("reportStatistics", fixed);
        } else {
            result.set("reportStatistics", statistics.snapshot(task));
        }
        if (previous != null)
            result.put("previousGeneratedAt", previous.generatedAt().toInstant().toString());
        if (!TrainingStatisticsService.safe(result.path("reportStatistics"))) throw TrainingPlanService.ineligible();
        result.set(
                "continuation",
                original == null
                        ? JSON.valueToTree(new TrainingContinuation(
                                task.activePlanVersion(),
                                task.currentModuleId(),
                                task.currentPointId(),
                                turns.currentTurnId(task),
                                task.outcomeVersion()))
                        : JSON.readTree(original.result()).path("continuation"));
        long executionId = tasks.nextId();
        TrainingExecution row = new TrainingExecution(
                executionId,
                taskId,
                owner,
                turns.currentTurnId(task),
                requestId,
                identity.fingerprint(),
                original == null ? request.action().name() : Action.FINISH_TRAINING.name(),
                TrainingExecutionStatus.PENDING,
                task.stateVersion(),
                "REPORTING",
                0L,
                null,
                task.sourceMode(),
                identity.input(),
                result.toString(),
                null,
                TrainingBudget.initialExecution(executionId),
                0,
                0,
                now.plusSeconds(900),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                null,
                null);
        TrainingAdmission.insertContinuation(executions, row);
        dispatch.afterCommit(row.id());
        return row;
    }

    TrainingExecution requireRestart(TrainingTask task, Request request, TrainingReport previous) {
        if (task.status() != TrainingTaskStatus.FINISHING || previous != null || request.completionReason() != null) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingExecution latest = executions
                .findLatest(task.ownerUserId(), task.id())
                .filter(row -> Action.FINISH_TRAINING.name().equals(row.action()))
                .filter(row -> "REPORTING".equals(row.currentStep()))
                .filter(row -> row.status() == TrainingExecutionStatus.FAILED
                        || row.status() == TrainingExecutionStatus.CANCELLED)
                .filter(row -> task.stateVersion().equals(row.expectedStateVersion()))
                .filter(row -> TrainingContinuation.matches(task, row, turns.currentTurnId(task)))
                .orElseThrow(() -> new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE));

        // 优先沿原续步恢复。只有固定期限或逻辑执行的报告调用额度已耗尽，才允许另行发起。
        if (executions.databaseTime().isBefore(latest.deadlineAt())
                && TrainingBudget.readExecution(latest.budget()).hasReportCallBudget()) {
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.INELIGIBLE);
        }
        TrainingBudget.readTask(task.budget())
                .require(TrainingBudget.Resource.CHAT, TrainingBudget.Node.REPORTING.output + 1L);
        return latest;
    }

    static boolean statisticsOnly(String mode, boolean available, Action action) {
        if (available) return false;
        if (!"LOCAL".equals(mode) || action != Action.FINISH_TRAINING) throw TrainingPlanService.ineligible();
        return true;
    }

    static boolean updateEligible(Action action, TrainingTask task, TrainingReport previous) {
        if (previous == null
                || !Objects.equals(previous.completionReason(), task.completionReason())
                || !Objects.equals(previous.planVersion(), task.activePlanVersion())) {
            return false;
        }
        return switch (action) {
            case REGENERATE_REPORT -> previous.sourceOutcomeVersion().equals(task.outcomeVersion());
            case SUPPLEMENT_REPORT -> "DEGRADED".equals(previous.reportQuality())
                    && previous.sourceOutcomeVersion().equals(task.outcomeVersion());
            case UPDATE_REPORT -> previous.sourceOutcomeVersion() < task.outcomeVersion();
            case FINISH_TRAINING, RESTART_FIRST_REPORT -> false;
        };
    }

    @Transactional
    public Optional<View> read(long owner, long taskId) {
        TrainingLocalAccess.Locked source =
                localAccess.lock(owner, taskId).orElseThrow(TrainingPlanService::ineligible);
        TrainingTask task = source.task();
        return reports.findReport(owner, taskId).map(report -> {
            boolean stale = !report.sourceOutcomeVersion().equals(task.outcomeVersion());
            JsonNode snapshot = JSON.readTree(report.statistics());
            boolean valid = TrainingStatisticsService.safe(snapshot)
                    && task.id().toString().equals(snapshot.path("taskId").asText())
                    && report.planVersion() == snapshot.path("planVersion").asInt()
                    && report.sourceOutcomeVersion()
                            == snapshot.path("outcomeVersion").asLong()
                    && Objects.equals(
                            report.completionReason(),
                            snapshot.path("completionReason").asText());
            String content = visibleContent(source, report);
            String reason = report.degradationReason();
            if ("LOCAL".equals(task.sourceMode()) && !TrainingReportingNode.safeReason(reason)) reason = null;
            return new View(report.reportQuality(), stale, valid ? report.statistics() : null, content, reason);
        });
    }

    private String visibleContent(TrainingLocalAccess.Locked source, TrainingReport report) {
        if ("DEGRADED".equals(report.reportQuality())
                && TrainingReportingNode.safeDegraded().equals(JSON.readTree(report.content())))
            return report.content();
        if (!"LOCAL".equals(source.task().sourceMode())) return report.content();
        if (!source.sourceAvailable() || local.isEmpty()) return null;
        JsonNode content = JSON.readTree(report.content());
        if (!content.path("sourceDependencies").isArray()
                || content.path("sourceDependencies").isEmpty()) return null;
        try {
            plans.requireHistoricalPlanSource(source.task(), report.planVersion());
            local.orElseThrow().historicalRevisionDependencies(source.task(), content);
            return report.content();
        } catch (TrainingAdmission.Rejected rejected) {
            if (rejected.reason() != TrainingAdmission.Rejection.LOCAL_SOURCE_UNAVAILABLE) throw rejected;
            return null;
        }
    }

    private JsonNode authoritative(TrainingTask task) {
        // 与 JSONB 读回使用相同的数字节点类型，避免小整数在 Long 和 Integer 之间误判。
        return JSON.readTree(statistics.snapshot(task).toString());
    }

    // 受理、恢复和提交都在任务锁内比对原范围及有效成果，避免同源副本互证。
    Scope scope(TrainingTask task, TrainingExecution generation) {
        JsonNode result = JSON.readTree(generation.result());
        boolean first = Action.FINISH_TRAINING.name().equals(generation.action());
        boolean localTask = "LOCAL".equals(task.sourceMode());
        Long turnId = turns.currentTurnId(task);
        if (!TrainingActionMatrix.reporting(generation.action(), generation.currentStep())
                || !task.id().equals(generation.taskId())
                || !task.ownerUserId().equals(generation.ownerUserId())
                || !task.stateVersion().equals(generation.expectedStateVersion())
                || !task.sourceMode().equals(generation.actualSourceMode())
                || !Objects.equals(generation.turnId(), turnId)
                || task.status() != (first ? TrainingTaskStatus.FINISHING : TrainingTaskStatus.COMPLETED)
                || !result.path("schemaVersion").equals(JSON.getNodeFactory().numberNode(1))
                || !result.path("requiresLocalAccess").isBoolean()
                || !TrainingContinuation.matches(task, generation, turnId)
                || !result.path("continuation")
                        .equals(JSON.readTree(JSON.writeValueAsString(new TrainingContinuation(
                                task.activePlanVersion(),
                                task.currentModuleId(),
                                task.currentPointId(),
                                turnId,
                                task.outcomeVersion()))))) throw TrainingPlanService.ineligible();
        TrainingReport previous =
                reports.findReport(task.ownerUserId(), task.id()).orElse(null);
        if (first ? previous != null : !updateEligible(Action.valueOf(generation.action()), task, previous))
            throw TrainingPlanService.ineligible();
        if (legacyProtocol(task, generation)) {
            if (result.size() != 3 || result.path("requiresLocalAccess").asBoolean() != localTask)
                throw TrainingPlanService.ineligible();
            // 旧版首报只推进 stateVersion，直接沿用原 continuation 绑定的成果版本。
            return new Scope(task, authoritative(task), null);
        }
        boolean only = result.path("statisticsOnly").asBoolean();
        JsonNode snapshot = result.path("reportStatistics");
        if (result.size() != (first ? 6 : 7)
                || !result.path("reportProtocolVersion")
                        .equals(JSON.getNodeFactory().numberNode(REPORT_PROTOCOL_VERSION))
                || !result.path("statisticsOnly").isBoolean()
                || (only && (!localTask || !first))
                || result.path("requiresLocalAccess").asBoolean() != (localTask && !only)
                || !TrainingStatisticsService.safe(snapshot)
                || !snapshot.equals(authoritative(task))
                || !first
                        && !previous.generatedAt()
                                .toInstant()
                                .toString()
                                .equals(result.path("previousGeneratedAt").asText())
                || !first
                        && !Action.UPDATE_REPORT.name().equals(generation.action())
                        && !snapshot.equals(JSON.readTree(previous.statistics())))
            throw TrainingPlanService.ineligible();
        return new Scope(task, snapshot, previous);
    }

    private static TrainingRequestIdentity.Canonical reportIdentity(Request request) {
        ObjectNode input = JSON.valueToTree(request);
        input.put("reportProtocolVersion", REPORT_PROTOCOL_VERSION);
        return TrainingRequestIdentity.canonical("REPORT", input);
    }

    // 重试沿原链核验每个请求，协议由根请求及其指纹确定。重启是独立的新报告请求。
    private boolean legacyProtocol(TrainingTask task, TrainingExecution generation) {
        java.util.Set<Long> visited = new java.util.HashSet<>();
        long chainId = TrainingBudget.readExecution(generation.budget()).chainId;
        while (generation.retryOfExecutionId() != null) {
            long parentId = generation.retryOfExecutionId();
            if (!visited.add(parentId)
                    || !matchesRequest(
                            generation,
                            TrainingRequestIdentity.canonical(
                                    "RETRY", new TrainingRetry.Request(parentId, generation.expectedStateVersion()))))
                throw TrainingPlanService.ineligible();
            TrainingExecution parent = executions
                    .findExecution(generation.ownerUserId(), parentId)
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!parent.taskId().equals(generation.taskId())
                    || !parent.expectedStateVersion().equals(generation.expectedStateVersion())
                    || !parent.action().equals(generation.action())
                    || !Objects.equals(parent.turnId(), generation.turnId())
                    || !parent.actualSourceMode().equals(generation.actualSourceMode())
                    || TrainingBudget.readExecution(parent.budget()).chainId != chainId
                    || !"REPORTING".equals(parent.currentStep())
                    || !(parent.status() == TrainingExecutionStatus.FAILED
                            || parent.status() == TrainingExecutionStatus.CANCELLED)
                    || !JSON.readTree(parent.result()).equals(JSON.readTree(generation.result())))
                throw TrainingPlanService.ineligible();
            generation = parent;
        }
        if (generation.id() != chainId) throw TrainingPlanService.ineligible();
        long version = generation.expectedStateVersion();
        Action action = Action.valueOf(generation.action());
        Request request = new Request(action, version, null);
        JsonNode stored = JSON.readTree(generation.input()).path("request");
        if (stored.has("previousOutcomeVersion") || stored.has("previousGeneratedAt")) {
            if (action == Action.FINISH_TRAINING
                    || !stored.path("previousOutcomeVersion").isIntegralNumber()
                    || !stored.path("previousGeneratedAt").isTextual()) throw TrainingPlanService.ineligible();
            request = new Request(
                    action,
                    version,
                    null,
                    null,
                    stored.path("previousOutcomeVersion").asLong(),
                    stored.path("previousGeneratedAt").asText(),
                    null);
            TrainingReport previous =
                    reports.findReport(task.ownerUserId(), task.id()).orElseThrow(TrainingPlanService::ineligible);
            if (!previous.sourceOutcomeVersion().equals(request.previousOutcomeVersion())
                    || !previous.generatedAt().toInstant().toString().equals(request.previousGeneratedAt()))
                throw TrainingPlanService.ineligible();
        }
        if (action == Action.FINISH_TRAINING) {
            JsonNode candidate =
                    JSON.readTree(generation.input()).path("request").path("candidateId");
            UUID candidateId = null;
            if (!candidate.isMissingNode()) {
                if (!"NORMAL".equals(task.completionReason()) || !candidate.isTextual())
                    throw TrainingPlanService.ineligible();
                try {
                    candidateId = UUID.fromString(candidate.asText());
                } catch (IllegalArgumentException invalid) {
                    throw TrainingPlanService.ineligible();
                }
            }
            request = new Request(action, version - 1, task.completionReason(), candidateId);
            Request restart = new Request(Action.RESTART_FIRST_REPORT, version, null);
            if (stored.has("sourceExecutionId")) {
                if (!stored.path("sourceExecutionId").isIntegralNumber()) throw TrainingPlanService.ineligible();
                restart = new Request(
                        Action.RESTART_FIRST_REPORT,
                        version,
                        null,
                        null,
                        null,
                        null,
                        stored.path("sourceExecutionId").asLong());
            }
            if (matchesRequest(generation, reportIdentity(restart))) return false;
            if ("EARLY_FINISH".equals(task.completionReason())
                    && (matchesRequest(generation, TrainingRequestIdentity.canonical("REPORT", request))
                            || matchesRequest(generation, TrainingRequestIdentity.canonical("REPORT", restart))))
                return true;
        }
        if (!matchesRequest(generation, reportIdentity(request))) throw TrainingPlanService.ineligible();
        return false;
    }

    private static boolean matchesRequest(TrainingExecution generation, TrainingRequestIdentity.Canonical expected) {
        return expected.fingerprint().equals(generation.requestFingerprint())
                && JSON.readTree(expected.input()).equals(JSON.readTree(generation.input()));
    }

    public TrainingWorker.StepResult result(TrainingExecution generation, TrainingReport report) {
        String patch = JSON.createObjectNode()
                .put("reportOutcomeVersion", report.sourceOutcomeVersion())
                .toString();
        return new TrainingWorker.StepResult("FINISHED", patch, true, task -> {
            if (!"REPORTING".equals(generation.currentStep())
                    || !task.id().equals(report.taskId())
                    || !Objects.equals(task.completionReason(), report.completionReason())
                    || !Objects.equals(task.activePlanVersion(), report.planVersion())
                    || !task.outcomeVersion().equals(report.sourceOutcomeVersion())) {
                throw new IllegalStateException("Training report scope has changed");
            }
            JsonNode bound = JSON.readTree(generation.result());
            TrainingExecution persisted = executions
                    .lockOwned(task.ownerUserId(), task.id(), generation.id())
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!bound.equals(JSON.readTree(persisted.result()))
                    || !generation.action().equals(persisted.action())) throw TrainingPlanService.ineligible();
            Scope scope = scope(task, persisted);
            TrainingReport previous = scope.previous();
            boolean first = previous == null;
            if (!scope.statistics().equals(JSON.readTree(report.statistics()))
                    || !first && !"FULL".equals(report.reportQuality())
                    || bound.path("statisticsOnly").asBoolean() && !"DEGRADED".equals(report.reportQuality()))
                throw TrainingPlanService.ineligible();
            if ("DEGRADED".equals(report.reportQuality())
                    && (!TrainingReportingNode.safeDegraded().equals(JSON.readTree(report.content()))
                            || !TrainingReportingNode.safeReason(report.degradationReason())))
                throw TrainingPlanService.ineligible();
            if ("LOCAL".equals(task.sourceMode()) && "FULL".equals(report.reportQuality())) {
                if (TrainingLocalAccess.explicitlyIndependent(generation.result()))
                    throw TrainingPlanService.ineligible();
                JsonNode content = JSON.readTree(report.content());
                if (!content.path("sourceDependencies").isArray()
                        || content.path("sourceDependencies").isEmpty()) throw TrainingPlanService.ineligible();
                local.orElseThrow(TrainingPlanService::ineligible).revisionDependencies(task, content);
            }
            reports.save(report, previous);
            if (first) {
                tasks.completeReport(task, generation.id());
            } else {
                tasks.advanceStateVersion(task);
            }
        });
    }
}
