package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlan;
import com.lnjecit.knowledge.assistant.training.entity.TrainingPlanStatus;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTaskStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class TrainingPlanCheckpoint {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingPlanService planService;
    private final TrainingPlanRepository plans;
    private final TrainingTaskRepository tasks;
    private final TrainingExecutionRepository executions;

    TrainingPlanCheckpoint(
            TrainingPlanRepository plans,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingPlanService planService) {
        this.planService = planService;
        this.plans = plans;
        this.tasks = tasks;
        this.executions = executions;
    }

    TrainingWorker.StepResult result(
            TrainingExecution row,
            TrainingDraftContent candidate,
            TrainingPlanService.Basis basis,
            TrainingLocalContext.Context sources,
            TrainingLocalContext local,
            TrainingContextBuilder.Prepared prepared) {
        boolean revision = "REPLAN".equals(row.action());
        int version = revision
                ? Math.incrementExact(basis.latestVersion())
                : basis.version() == null ? 1 : Math.incrementExact(basis.version());
        ObjectNode patch = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("draftPlanVersion", version)
                .put("draftRevision", 0);
        if (sources != null) {
            ObjectNode audit = patch.putObject("planningEvidence")
                    .put("schemaVersion", 1)
                    .put("snapshotHash", sources.snapshot().snapshotHash());
            audit.set("actualEvidence", JSON.valueToTree(sources.evidence()));
            TrainingTask task =
                    tasks.findTask(row.ownerUserId(), row.taskId()).orElseThrow(TrainingPlanService::ineligible);
            List<TrainingLocalContext.Evidence> inherited =
                    new java.util.ArrayList<>(planService.requireBasisSource(task, basis, revision, false));
            inherited.addAll(prepared.sources());
            inherited = TrainingLocalContext.distinctDependencies(inherited);
            prepared.record(audit);
            audit.set("matchedEvidence", JSON.valueToTree(sources.matched()));
            List<TrainingLocalContext.Evidence> actual = TrainingLocalContext.distinctDependencies(sources.evidence());
            audit.set(
                    "derivedDependencies",
                    JSON.valueToTree(inherited.stream()
                            .filter(item -> !actual.contains(item))
                            .toList()));
        }
        return new TrainingWorker.StepResult(row.currentStep(), patch.toString(), true, task -> {
            if ((!revision && task.activePlanVersion() != null)
                    || !task.sourceMode().equals(row.actualSourceMode())
                    || ("LOCAL".equals(task.sourceMode()) != (sources != null))
                    || !TrainingPlanService.isPlanning(row)
                    || plans.latestVersion(task.id()) != version - 1) {
                throw TrainingPlanService.ineligible();
            }
            java.util.Optional<TrainingPlanRepository.Aggregate> draft =
                    plans.currentDraft(task.ownerUserId(), task.id());
            TrainingPlanRepository.Aggregate baseline = null;
            if (revision) {
                if (task.status() != TrainingTaskStatus.TRAINING
                        || !java.util.Objects.equals(task.activePlanVersion(), basis.version())
                        || !java.util.Objects.equals(
                                draft.map(d -> d.plan().version()).orElse(null), basis.draftVersion())
                        || !java.util.Objects.equals(
                                draft.map(d -> d.plan().draftRevision()).orElse(null), basis.draftRevision())) {
                    throw TrainingPlanService.ineligible();
                }
                baseline = planService.loadBasis(task, basis, true);
                planService.requirePlanSource(task, basis.version(), true);
            } else if (basis.version() == null) {
                if (task.status() != TrainingTaskStatus.PLANNING || draft.isPresent())
                    throw TrainingPlanService.ineligible();
            } else {
                if (task.status() != TrainingTaskStatus.PLAN_REVIEW) throw TrainingPlanService.ineligible();
                if (basis.rejected()) {
                    TrainingPlan rejected = plans.findPlan(task.ownerUserId(), task.id(), basis.version())
                            .orElseThrow(TrainingPlanService::ineligible);
                    if (draft.isPresent()
                            || rejected.status() != TrainingPlanStatus.REJECTED
                            || !rejected.draftRevision().equals(basis.revision()))
                        throw TrainingPlanService.ineligible();
                } else {
                    baseline = draft.filter(d -> d.plan().version().equals(basis.version())
                                    && d.plan().draftRevision().equals(basis.revision()))
                            .orElseThrow(TrainingPlanService::ineligible);
                }
            }
            if (sources != null) local.verifyEvidence(sources.snapshot(), sources.evidence());
            TrainingDraftContent.Members tree = candidate.materialize(
                    tasks, task.id(), version, baseline, false, planService.identity(task, baseline));
            if (baseline != null)
                planService.requirePlanSource(task, baseline.plan().version(), true);
            draft.ifPresent(previous -> plans.reject(previous.plan()));
            plans.insertPlan(new TrainingPlan(
                    task.id(),
                    version,
                    1,
                    TrainingPlanStatus.DRAFT,
                    0L,
                    candidate.plan().objective(),
                    candidate.reason(),
                    executions.databaseTime(),
                    null));
            tree.modules().forEach(plans::insertModule);
            tree.points().forEach(plans::insertPoint);
            if (basis.version() == null) tasks.completeInitialPlan(task, row.id(), row.runVersion());
            else tasks.advanceStateVersion(task);
            ObjectNode event = JSON.createObjectNode();
            TrainingPlanService.recordIdentityReview(event, tree.review());
            event.putArray("events")
                    .addObject()
                    .put("type", "PLAN_DRAFT_CREATED")
                    .put("planVersion", version);
            executions.saveExecutionEvent(
                    task.ownerUserId(), task.id(), row.id(), row.runVersion(), event.toString(), false);
        });
    }
}
