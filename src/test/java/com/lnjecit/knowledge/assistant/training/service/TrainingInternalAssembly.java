package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

/** 仅供真实事务测试显式装配未开放的内部能力。 */
public final class TrainingInternalAssembly {
    private TrainingInternalAssembly() {}

    public static TrainingAdmission.Accepted accept(
            TrainingAdmission admission, long owner, UUID key, TrainingAdmission.Command command) {
        return admission.acceptInternal(owner, key, command);
    }

    public static void registerInternalPolicy(AnnotationConfigApplicationContext app) {
        app.registerBean(TrainingExecutionPolicy.class, () -> new TrainingExecutionPolicy(false, true));
    }

    public static String budget() {
        return TrainingBudget.initialTask();
    }

    public static TrainingExecution interact(
            AnnotationConfigApplicationContext app,
            long owner,
            UUID requestId,
            long taskId,
            long stateVersion,
            String action,
            Long pointId,
            Long turnId,
            String revisionId,
            String text) {
        return interactions(app)
                .accept(
                        owner,
                        requestId,
                        new TrainingInteraction.Command(
                                taskId,
                                stateVersion,
                                TrainingInteraction.Action.valueOf(action),
                                pointId,
                                turnId,
                                revisionId,
                                text));
    }

    private static TrainingInteraction interactions(AnnotationConfigApplicationContext app) {
        return new TrainingInteraction(
                app.getBean(com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository.class),
                app.getBean(TrainingTurnRepository.class),
                app.getBean(TrainingExecutionRepository.class),
                app.getBean(TrainingPlanRepository.class),
                app.getBean(TrainingPlanService.class),
                java.util.Optional.ofNullable(
                        app.getBeanProvider(TrainingLocalContext.class).getIfAvailable()),
                app.getBean(TrainingLocalAccess.class),
                app.getBean(TrainingAssessmentAllowance.class),
                app.getBean(com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository.class),
                app.getBean(TrainingDispatch.class),
                app.getBean(PlatformTransactionManager.class));
    }

    public static java.util.Optional<TrainingExecution> deliver(
            TrainingCheckpoint checkpoint,
            TrainingExecution generation,
            TrainingWorker.StepResult result,
            TrainingAnswerQualification.DeliveredContent kind) {
        return checkpoint.commitAssistance(
                generation, result, kind, TrainingAnswerQualification.Impact.NONE, "delivered content");
    }

    public static void registerIntent(AnnotationConfigApplicationContext app) {
        registerIntent(app, false);
    }

    public static void registerIntent(AnnotationConfigApplicationContext app, boolean dynamic) {
        app.register(TrainingModelGateway.class);
        app.registerBean(
                "intentRecognition",
                TrainingWorker.Node.class,
                () -> new TrainingIntentNode(
                        app.getBean(TrainingModelGateway.class),
                        targets(app),
                        app.getBean(TrainingExecutionRepository.class),
                        app.getBean(TrainingFreeTextAnswer.class),
                        dynamic ? interactions(app) : null));
    }

    public static void registerAssessing(AnnotationConfigApplicationContext app) {
        registerAssessing(app, execution -> {});
    }

    public static void registerAssessing(
            AnnotationConfigApplicationContext app, java.util.function.Consumer<TrainingExecution> before) {
        app.register(TrainingModelGateway.class);
        app.registerBean(
                "dynamicQuestioning",
                TrainingWorker.Node.class,
                () -> beforeNode(
                        new TrainingDynamicQuestioningNode(
                                app.getBean(TrainingModelGateway.class),
                                app.getBean(
                                        com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository
                                                .class),
                                app.getBean(TrainingTurnRepository.class),
                                app.getBean(TrainingExecutionRepository.class),
                                app.getBean(TrainingQuestionCheckpoint.class),
                                app.getBean(TrainingPlanService.class),
                                java.util.Optional.ofNullable(app.getBeanProvider(TrainingLocalContext.class)
                                        .getIfAvailable())),
                        before));
        app.registerBean(
                "explaining",
                TrainingWorker.Node.class,
                () -> beforeNode(
                        new TrainingExplainingNode(
                                app.getBean(TrainingModelGateway.class),
                                app.getBean(
                                        com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository
                                                .class),
                                app.getBean(
                                        com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository
                                                .class),
                                app.getBean(TrainingTurnRepository.class),
                                app.getBean(TrainingPlanRepository.class),
                                app.getBean(TrainingPlanService.class),
                                java.util.Optional.ofNullable(app.getBeanProvider(TrainingLocalContext.class)
                                        .getIfAvailable())),
                        before));
        app.registerBean(
                "assessing",
                TrainingWorker.Node.class,
                () -> beforeNode(
                        new TrainingAssessingNode(
                                app.getBean(TrainingCheckpoint.class),
                                app.getBean(TrainingAssessmentCheckpoint.class),
                                app.getBean(TrainingModelGateway.class),
                                app.getBean(TrainingTurnRepository.class),
                                app.getBean(TrainingExecutionRepository.class),
                                app.getBean(TrainingPlanRepository.class),
                                app.getBean(
                                        com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository
                                                .class),
                                app.getBean(TrainingAnswerQualification.class),
                                app.getBean(PlatformTransactionManager.class),
                                app.getBean(TrainingPlanService.class),
                                java.util.Optional.ofNullable(app.getBeanProvider(TrainingLocalContext.class)
                                        .getIfAvailable())),
                        before));
    }

    private static TrainingWorker.Node beforeNode(
            TrainingWorker.Node delegate, java.util.function.Consumer<TrainingExecution> before) {
        return new TrainingWorker.Node() {
            public boolean supports(String action, String step) {
                return delegate.supports(action, step);
            }

            public boolean supports(TrainingExecution execution) {
                return delegate.supports(execution);
            }

            public TrainingWorker.StepResult execute(TrainingWorker.ExecutionContext context) {
                before.accept(context.generation());
                return delegate.execute(context);
            }
        };
    }

    public static void runAssessing(AnnotationConfigApplicationContext app, TrainingExecution generation) {
        new TrainingWorker(
                        app.getBean(TrainingCheckpoint.class),
                        app.getBean(TrainingCancellation.class),
                        app.getBean(TrainingCancellationSignals.class),
                        app.getBeanProvider(TrainingWorker.Node.class),
                        app.getBean(TrainingBudgetedCall.class),
                        app.getBean(TrainingLocalDependency.class),
                        app.getBean(TrainingExecutionPolicy.class),
                        app.getBeanProvider(TrainingContextBuilder.class))
                .execute(generation);
    }

    public static TrainingWorker.StepResult assessed(
            AnnotationConfigApplicationContext app, TrainingExecution generation, String candidate) {
        TrainingTurnRepository turns = app.getBean(TrainingTurnRepository.class);
        com.lnjecit.knowledge.assistant.training.entity.TrainingTurn answer =
                turns.findTurn(generation.ownerUserId(), generation.turnId()).orElseThrow();
        com.lnjecit.knowledge.assistant.training.entity.TrainingTask task = app.getBean(
                        com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository.class)
                .findTask(generation.ownerUserId(), generation.taskId())
                .orElseThrow();
        com.lnjecit.knowledge.assistant.training.entity.TrainingMastery prior = app.getBean(
                        com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository.class)
                .findMastery(task.ownerUserId(), task.id(), answer.pointKey())
                .orElse(null);
        TrainingAnswerQualification.Resolved qualification =
                app.getBean(TrainingAnswerQualification.class).resolve(task.ownerUserId(), answer);
        TrainingAssessmentCandidate parsed = TrainingAssessmentCandidate.parse(candidate, qualification);
        List<TrainingVerificationTargets.Target> targets =
                TrainingVerificationTargets.read(answer, task.ownerUserId(), turns);
        TrainingAssessmentOutcome.Result outcome = TrainingAssessmentOutcome.decide(
                task,
                answer,
                prior,
                qualification,
                parsed,
                List.of(),
                TrainingVerificationTargets.resolve(targets, parsed, qualification));
        return app.getBean(TrainingAssessmentCheckpoint.class)
                .assessed(
                        generation,
                        answer,
                        outcome.revisionId(),
                        outcome.assessment(),
                        prior,
                        outcome.mastery(),
                        row -> {});
    }

    private static TrainingIntentTargets targets(AnnotationConfigApplicationContext app) {
        return new TrainingIntentTargets(
                app.getBean(TrainingCheckpoint.class),
                app.getBean(TrainingPlanRepository.class),
                app.getBean(TrainingTurnRepository.class),
                app.getBean(TrainingPlanService.class),
                app.getBean(TrainingAnswerQualification.class),
                java.util.Optional.ofNullable(
                        app.getBeanProvider(TrainingLocalContext.class).getIfAvailable()),
                app.getBean(PlatformTransactionManager.class));
    }

    public static void verifyHistoricalTargets(
            AnnotationConfigApplicationContext context, TrainingExecution generation, Runnable revoke) {
        TrainingIntentTargets targets = targets(context);
        TrainingIntentTargets.Basis before = targets.read(generation, "point");
        assertThat(before.candidates().stream()
                        .filter(entry -> entry.type() == TrainingIntentCandidate.TargetType.TURN)
                        .map(TrainingIntentTargets.Entry::id)
                        .toList())
                .containsExactly(51L, 57L, 56L, 55L, 54L, 53L);
        TrainingIntentTargets.Entry turn = before.candidates().stream()
                .filter(entry -> entry.type() == TrainingIntentCandidate.TargetType.TURN && entry.id() == 56)
                .findFirst()
                .orElseThrow();
        List<TrainingIntentTargets.Entry> revisions = before.candidates().stream()
                .filter(entry ->
                        entry.type() == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION && entry.id() == 56)
                .toList();
        assertThat(revisions)
                .extracting(TrainingIntentTargets.Entry::revisionId)
                .containsExactly("r1", "r2");
        assertThat(targets.bind(challenge("TURN", turn.ref()), before, before)).isEmpty();
        assertThat(targets.bind(
                        challenge("ASSESSMENT_REVISION", revisions.getFirst().ref()), before, before))
                .contains(revisions.getFirst());
        revoke.run();
        TrainingIntentTargets.Basis after = targets.read(generation, "point");
        assertThat(after.candidates())
                .noneMatch(entry -> entry.type() == TrainingIntentCandidate.TargetType.TURN && entry.id() == 56
                        || entry.type() == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION && entry.id() == 56);
        assertThatThrownBy(() -> context.getBean(TrainingCheckpoint.class)
                        .commit(
                                generation,
                                new TrainingWorker.StepResult(
                                        "FINISHED",
                                        "{}",
                                        true,
                                        task -> targets.revalidate(task, generation, before, "point"))))
                .hasMessage("INELIGIBLE");
    }

    private static TrainingIntentCandidate challenge(String type, String ref) {
        return TrainingIntentCandidate.parse(
                "{\"schemaVersion\":1,\"intent\":\"CHALLENGE\",\"secondaryIntents\":[],\"reason\":\"stub\",\"clarificationQuestion\":null,\"target\":{\"type\":\""
                        + type + "\",\"selector\":\"CANDIDATE\",\"candidateRef\":\"" + ref + "\"}}");
    }

    public static void verifyTargetFences(AnnotationConfigApplicationContext context, TrainingExecution generation) {
        TrainingIntentTargets targets = targets(context);
        TrainingIntentTargets.Basis basis = targets.read(generation, "point");
        TrainingCheckpoint checkpoint = context.getBean(TrainingCheckpoint.class);
        for (TrainingIntentTargets.Basis invalid : List.of(
                new TrainingIntentTargets.Basis(
                        2,
                        basis.taskId(),
                        basis.planVersion(),
                        basis.stateVersion(),
                        basis.moduleId(),
                        basis.pointId(),
                        basis.turnId(),
                        basis.turnStatus(),
                        basis.assistance(),
                        basis.question(),
                        basis.candidates()),
                new TrainingIntentTargets.Basis(
                        basis.owner(),
                        12,
                        basis.planVersion(),
                        basis.stateVersion(),
                        basis.moduleId(),
                        basis.pointId(),
                        basis.turnId(),
                        basis.turnStatus(),
                        basis.assistance(),
                        basis.question(),
                        basis.candidates()),
                new TrainingIntentTargets.Basis(
                        basis.owner(),
                        basis.taskId(),
                        basis.planVersion() + 1,
                        basis.stateVersion(),
                        basis.moduleId(),
                        basis.pointId(),
                        basis.turnId(),
                        basis.turnStatus(),
                        basis.assistance(),
                        basis.question(),
                        basis.candidates()))) {
            assertThatThrownBy(() -> checkpoint.commit(
                            generation,
                            new TrainingWorker.StepResult(
                                    "FINISHED",
                                    "{}",
                                    true,
                                    task -> targets.revalidate(task, generation, invalid, "point"))))
                    .hasMessage("INELIGIBLE");
        }
        assertThat(checkpoint.commit(
                        generation,
                        new TrainingWorker.StepResult(
                                "FINISHED", "{}", true, task -> targets.revalidate(task, generation, basis, "point"))))
                .isPresent();
    }
}
