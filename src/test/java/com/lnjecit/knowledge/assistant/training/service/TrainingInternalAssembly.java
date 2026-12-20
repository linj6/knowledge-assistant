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

    public static String budget() {
        return TrainingBudget.initialTask();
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
        app.register(TrainingModelGateway.class);
        app.registerBean(
                TrainingWorker.Node.class,
                () -> new TrainingIntentNode(
                        app.getBean(TrainingModelGateway.class),
                        targets(app),
                        app.getBean(TrainingExecutionRepository.class),
                        app.getBean(TrainingFreeTextAnswer.class)));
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
