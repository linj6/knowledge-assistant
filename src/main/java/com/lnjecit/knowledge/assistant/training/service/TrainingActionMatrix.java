package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 持久 Action/Step 契约。 */
final class TrainingActionMatrix {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> ASSESSMENT_CHAINS =
            Set.of("ANSWER", "FREE_TEXT", "RESUME_ASSESSMENT", "RESUME_CONTINUATION");
    private static final Set<String> MOVEMENTS = Set.of("CONTINUE", "SKIP", "NAVIGATE");
    private static final Set<String> ASSISTANCE = Set.of("HINT", "EXPLAIN", "QUESTION");

    record Combination(String action, String step) {}

    static java.util.List<Combination> dynamicCombinations() {
        return Set.of(
                        "ANSWER",
                        "REVIEW_CHALLENGE",
                        "FREE_TEXT",
                        "RESUME_ASSESSMENT",
                        "RESUME_CONTINUATION",
                        "CONTINUE",
                        "SKIP",
                        "NAVIGATE",
                        "HINT",
                        "EXPLAIN",
                        "QUESTION")
                .stream()
                .flatMap(action -> Set.of(
                                "ANSWER",
                                "FREE_TEXT",
                                "ASSESSING_FORMAL_ANSWER",
                                "REVIEWING_HISTORICAL_ASSESSMENT",
                                "GENERATING_FOLLOW_UP",
                                "GENERATING_QUESTION",
                                "EXPLAINING")
                        .stream()
                        .filter(step -> dynamic(action, step))
                        .map(step -> new Combination(action, step)))
                .toList();
    }

    private TrainingActionMatrix() {}

    static boolean planning(String action, String step) {
        return "GENERATE_PLAN".equals(action) && "GENERATE_PLAN".equals(step)
                || Set.of("REGENERATE_PLAN", "REPLAN").contains(action) && "GENERATING_PLAN_CANDIDATE".equals(step);
    }

    static boolean firstQuestion(String action, String step) {
        return TrainingQuestionCheckpoint.supportsFirstQuestion(action, step);
    }

    static boolean intent(String action, String step) {
        return "FREE_TEXT".equals(action) && "FREE_TEXT".equals(step);
    }

    static boolean assessing(String action, String step) {
        return "ANSWER".equals(action) && "ANSWER".equals(step)
                || Set.of("FREE_TEXT", "RESUME_ASSESSMENT").contains(action) && "ASSESSING_FORMAL_ANSWER".equals(step);
    }

    static boolean questioning(String action, String step) {
        return ASSESSMENT_CHAINS.contains(action) && "GENERATING_FOLLOW_UP".equals(step)
                || (ASSESSMENT_CHAINS.contains(action) || MOVEMENTS.contains(action))
                        && "GENERATING_QUESTION".equals(step);
    }

    static boolean explaining(String action, String step) {
        return (ASSESSMENT_CHAINS.contains(action) || ASSISTANCE.contains(action)) && "EXPLAINING".equals(step);
    }

    static boolean reviewing(String action, String step) {
        return "REVIEW_CHALLENGE".equals(action) && "REVIEWING_HISTORICAL_ASSESSMENT".equals(step);
    }

    static boolean dynamic(String action, String step) {
        return reviewing(action, step)
                || intent(action, step)
                || assessing(action, step)
                || questioning(action, step)
                || explaining(action, step);
    }

    static boolean reporting(String action, String step) {
        return "REPORTING".equals(step)
                && Set.of("FINISH_TRAINING", "REGENERATE_REPORT", "SUPPLEMENT_REPORT", "UPDATE_REPORT")
                        .contains(action);
    }

    static boolean worker(String action, String step) {
        return planning(action, step)
                || firstQuestion(action, step)
                || dynamic(action, step)
                || reporting(action, step);
    }

    static boolean business(String action, String step) {
        return worker(action, step);
    }

    static boolean next(String action, String step, String next) {
        return intent(action, step)
                        && ("ASSESSING_FORMAL_ANSWER".equals(next)
                                || "GENERATING_QUESTION".equals(next)
                                || "EXPLAINING".equals(next))
                || assessing(action, step)
                        && ("GENERATING_FOLLOW_UP".equals(next)
                                || "GENERATING_QUESTION".equals(next)
                                || "EXPLAINING".equals(next));
    }

    static boolean sources(TrainingExecution row, boolean localAvailable) {
        return ("GENERAL".equals(row.actualSourceMode()) || "LOCAL".equals(row.actualSourceMode()))
                && (localAvailable
                        || ("GENERAL".equals(row.actualSourceMode())
                                && (row.result() == null
                                        || !JSON.readTree(row.result())
                                                .path("requiresLocalAccess")
                                                .asBoolean())));
    }

    static boolean pendingDecision(TrainingExecution row) {
        if (row.result() == null) return false;
        JsonNode decision = JSON.readTree(row.result()).path("decisionContinuation");
        if (decision.path("schemaVersion").asInt(-1) != 1
                || !"PENDING".equals(decision.path("status").asText())) return false;
        String action = decision.path("action").asText();
        return switch (row.currentStep()) {
            case "GENERATING_FOLLOW_UP" -> "FOLLOW_UP".equals(action) && decision.hasNonNull("sourceRevisionId");
            case "GENERATING_QUESTION" -> TrainingContinuation.userQuestion(row)
                    || (Set.of("NEW_QUESTION", "NEXT_POINT", "NEXT_MODULE").contains(action)
                            && decision.hasNonNull("sourceRevisionId"));
            case "EXPLAINING" -> decision.hasNonNull("sourceRevisionId")
                    ? "EXPLAIN".equals(action)
                    : ASSISTANCE.contains(action)
                            && ("FREE_TEXT".equals(row.action()) || row.action().equals(action));
            default -> false;
        };
    }
}
