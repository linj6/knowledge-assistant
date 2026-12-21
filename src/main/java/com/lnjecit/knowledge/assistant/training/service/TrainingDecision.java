package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Action;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Adjustment;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Level;
import com.lnjecit.knowledge.assistant.training.service.TrainingAssessmentCandidate.Outcome;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 依据实际训练事实裁决模型建议，所有推进条件必须同时成立。 */
final class TrainingDecision {
    record Facts(
            boolean keyPoint,
            long formalAssessments,
            int independentQuestions,
            Level mastery,
            Level targetMastery,
            boolean blocked,
            boolean pendingAnswer,
            boolean canAssess,
            int followUpDepth,
            boolean nextPoint,
            boolean nextModule,
            boolean completionEligible,
            boolean canExplain,
            boolean questionBudget) {
        Facts(
                boolean keyPoint,
                long formalAssessments,
                int independentQuestions,
                Level mastery,
                Level targetMastery,
                boolean blocked,
                boolean pendingAnswer,
                boolean canAssess,
                int followUpDepth,
                boolean nextPoint,
                boolean nextModule,
                boolean completionEligible) {
            this(
                    keyPoint,
                    formalAssessments,
                    independentQuestions,
                    mastery,
                    targetMastery,
                    blocked,
                    pendingAnswer,
                    canAssess,
                    followUpDepth,
                    nextPoint,
                    nextModule,
                    completionEligible,
                    true,
                    true);
        }

        boolean canAdvance() {
            int minimum = keyPoint ? 2 : 1;
            return formalAssessments >= minimum
                    && independentQuestions >= minimum
                    && mastery.compareTo(targetMastery) >= 0
                    && !blocked
                    && !pendingAnswer;
        }
    }

    record Result(
            Set<Action> allowedActions,
            Action suggestedAction,
            Action appliedAction,
            Adjustment suggestedAdjustment,
            Adjustment appliedAdjustment,
            String difficulty,
            String reason) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static Facts facts(
            TrainingTask task,
            TrainingTurn answer,
            TrainingKnowledgePoint point,
            List<TrainingTurn> history,
            String assessment,
            TrainingMastery mastery,
            boolean pending,
            boolean nextPoint,
            boolean nextModule,
            boolean completionEligible,
            boolean questionBudget,
            boolean explanationBudget) {
        Set<String> positive = new HashSet<>();
        long formal = 0;
        for (TrainingTurn turn : history) {
            if (!turn.pointKey().equals(answer.pointKey())) continue;
            if (turn.answerExecutionId() != null) formal++;
            String raw = turn.id().equals(answer.id()) ? assessment : turn.assessment();
            if (raw == null || turn.retryOfTurnId() != null) continue;
            JsonNode document = JSON.readTree(raw);
            for (JsonNode revision : document.path("revisions")) {
                if (revision.path("valid").asBoolean()
                        && revision.path("independentPositiveEvidence").asBoolean()
                        && document.path("effectiveRevisionId")
                                .asText()
                                .equals(revision.path("revisionId").asText())
                        && "INDEPENDENT".equals(revision.path("qualification").asText())
                        && "CORRECT".equals(revision.path("result").asText())) {
                    String question =
                            JSON.readTree(turn.question()).path("question").asText();
                    if (!question.isBlank()) positive.add(TrainingPlanCandidate.key(question));
                }
            }
        }
        int depth = 0;
        Long parent = answer.parentTurnId();
        while (parent != null && depth < 3) {
            Long id = parent;
            TrainingTurn row = history.stream()
                    .filter(turn -> id.equals(turn.id()))
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible);
            depth++;
            parent = row.parentTurnId();
        }
        boolean blocked =
                !TrainingVerificationTargets.active(history, answer, assessment).isEmpty();
        return new Facts(
                Boolean.TRUE.equals(point.isKeyPoint()),
                formal,
                positive.size(),
                mastery == null ? Level.UNASSESSED : Level.valueOf(mastery.masteryLevel()),
                Level.valueOf(task.targetMasteryLevel() == null ? "GOOD" : task.targetMasteryLevel()),
                blocked,
                pending,
                formal < 8 + (mastery == null ? 0 : mastery.additionalAssessmentAllowance()),
                depth,
                nextPoint,
                nextModule,
                completionEligible,
                explanationBudget,
                questionBudget);
    }

    static Result decide(
            Facts facts,
            Outcome outcome,
            boolean independent,
            boolean answerExposed,
            Action suggested,
            Adjustment adjustment,
            String difficulty) {
        EnumSet<Action> allowed = EnumSet.of(Action.WAIT_USER);
        if (!facts.pendingAnswer()) {
            if (outcome == Outcome.INSUFFICIENT) allowed.add(Action.CLARIFY);
            else if (facts.canExplain()) allowed.add(Action.EXPLAIN);
            if (facts.canAssess() && facts.questionBudget()) {
                allowed.add(Action.NEW_QUESTION);
                if (facts.followUpDepth() < 3 && !answerExposed && outcome != Outcome.INSUFFICIENT)
                    allowed.add(Action.FOLLOW_UP);
            }
            if (facts.canAdvance() && outcome != Outcome.INSUFFICIENT && !answerExposed) {
                if (facts.nextPoint()) allowed.add(Action.NEXT_POINT);
                if (facts.nextModule()) allowed.add(Action.NEXT_MODULE);
                if (facts.completionEligible()) allowed.add(Action.COMPLETE);
            }
        }
        Action applied = suggested;
        if (!allowed.contains(suggested)) {
            applied = switch (outcome) {
                case INCORRECT, UNKNOWN -> allowed.contains(Action.EXPLAIN) ? Action.EXPLAIN : Action.WAIT_USER;
                case INSUFFICIENT -> allowed.contains(Action.CLARIFY) ? Action.CLARIFY : Action.WAIT_USER;
                default -> allowed.contains(Action.NEW_QUESTION) ? Action.NEW_QUESTION : Action.WAIT_USER;
            };
        }
        int current = Integer.parseInt(TrainingInput.difficulty(difficulty).substring(1));
        Adjustment actual =
                switch (adjustment) {
                    case INCREASE -> independent && outcome == Outcome.CORRECT && current < 4
                            ? Adjustment.INCREASE
                            : Adjustment.KEEP;
                    case DECREASE -> (outcome == Outcome.INCORRECT || outcome == Outcome.UNKNOWN) && current > 1
                            ? Adjustment.DECREASE
                            : Adjustment.KEEP;
                    case KEEP -> Adjustment.KEEP;
                };
        int adjusted = current + (actual == Adjustment.INCREASE ? 1 : actual == Adjustment.DECREASE ? -1 : 0);
        String reason;
        if (applied != suggested) {
            if (facts.pendingAnswer()) reason = "PENDING_ASSESSMENT";
            else if ((suggested == Action.FOLLOW_UP || suggested == Action.NEW_QUESTION) && !facts.canAssess())
                reason = "ASSESSMENT_LIMIT";
            else if ((suggested == Action.FOLLOW_UP || suggested == Action.NEW_QUESTION) && !facts.questionBudget())
                reason = "BUDGET_GUARD";
            else if (suggested == Action.EXPLAIN && !facts.canExplain()) reason = "BUDGET_GUARD";
            else if (suggested == Action.FOLLOW_UP && facts.followUpDepth() >= 3) reason = "FOLLOW_UP_LIMIT";
            else if (Set.of(Action.NEXT_POINT, Action.NEXT_MODULE, Action.COMPLETE)
                    .contains(suggested)) reason = "PROGRESSION_GUARD";
            else reason = "ACTION_GUARD";
        } else reason = actual == adjustment ? "ACCEPTED" : "DIFFICULTY_GUARD";
        return new Result(
                java.util.Collections.unmodifiableSet(allowed),
                suggested,
                applied,
                adjustment,
                actual,
                "D" + adjusted,
                reason);
    }
}
