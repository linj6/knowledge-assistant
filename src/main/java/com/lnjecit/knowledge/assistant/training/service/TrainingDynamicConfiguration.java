package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingMasteryRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingPlanRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/** 按同一门禁原子装配完整动态训练链路，避免只启用部分后继。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "assistant.training", name = "dynamic-enabled", havingValue = "true")
public class TrainingDynamicConfiguration {
    @Bean
    TrainingChallengeReview trainingChallengeReview(
            TrainingLocalAccess access,
            TrainingTaskRepository tasks,
            TrainingExecutionRepository executions,
            TrainingTurnRepository turns,
            TrainingDispatch dispatch) {
        return new TrainingChallengeReview(access, tasks, executions, turns, dispatch);
    }

    @Bean
    TrainingHistoricalAssessmentNode trainingHistoricalAssessmentNode(
            TrainingCheckpoint checkpoint,
            TrainingModelGateway model,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingMasteryRepository mastery,
            TrainingAnswerQualification qualifications,
            TrainingTaskRepository tasks,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local,
            PlatformTransactionManager manager,
            TrainingPendingQueue queue) {
        return new TrainingHistoricalAssessmentNode(
                checkpoint,
                model,
                turns,
                executions,
                plans,
                mastery,
                qualifications,
                tasks,
                planService,
                local,
                manager,
                queue);
    }

    @Bean
    TrainingInteraction trainingInteraction(
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local,
            TrainingLocalAccess access,
            TrainingAssessmentAllowance allowance,
            TrainingMasteryRepository mastery,
            TrainingDispatch dispatch,
            PlatformTransactionManager manager) {
        return new TrainingInteraction(
                tasks, turns, executions, plans, planService, local, access, allowance, mastery, dispatch, manager);
    }

    @Bean
    TrainingIntentTargets trainingIntentTargets(
            TrainingCheckpoint checkpoint,
            TrainingPlanRepository plans,
            TrainingTurnRepository turns,
            TrainingPlanService planService,
            TrainingAnswerQualification qualification,
            Optional<TrainingLocalContext> local,
            PlatformTransactionManager manager) {
        return new TrainingIntentTargets(checkpoint, plans, turns, planService, qualification, local, manager);
    }

    @Bean
    TrainingIntentNode trainingIntentNode(
            TrainingModelGateway model,
            TrainingIntentTargets targets,
            TrainingExecutionRepository executions,
            TrainingFreeTextAnswer answers,
            TrainingInteraction interactions) {
        return new TrainingIntentNode(model, targets, executions, answers, interactions);
    }

    @Bean
    TrainingAssessingNode trainingAssessingNode(
            TrainingCheckpoint checkpoint,
            TrainingAssessmentCheckpoint assessment,
            TrainingModelGateway model,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingPlanRepository plans,
            TrainingMasteryRepository mastery,
            TrainingAnswerQualification qualification,
            PlatformTransactionManager manager,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local) {
        return new TrainingAssessingNode(
                checkpoint,
                assessment,
                model,
                turns,
                executions,
                plans,
                mastery,
                qualification,
                manager,
                planService,
                local);
    }

    @Bean
    TrainingDynamicQuestioningNode trainingDynamicQuestioningNode(
            TrainingModelGateway model,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingExecutionRepository executions,
            TrainingQuestionCheckpoint questions,
            TrainingPlanService plans,
            Optional<TrainingLocalContext> local) {
        return new TrainingDynamicQuestioningNode(model, tasks, turns, executions, questions, plans, local);
    }

    @Bean
    TrainingExplainingNode trainingExplainingNode(
            TrainingModelGateway model,
            TrainingMasteryRepository mastery,
            TrainingTaskRepository tasks,
            TrainingTurnRepository turns,
            TrainingPlanRepository plans,
            TrainingPlanService planService,
            Optional<TrainingLocalContext> local) {
        return new TrainingExplainingNode(model, mastery, tasks, turns, plans, planService, local);
    }
}
