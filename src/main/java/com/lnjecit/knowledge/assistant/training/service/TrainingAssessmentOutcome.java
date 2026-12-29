package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingMastery;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 普通评估修订及稳定知识点成果的确定性裁决。 */
final class TrainingAssessmentOutcome {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Result(UUID revisionId, String assessment, TrainingMastery mastery) {}

    static JsonNode effective(JsonNode document) {
        JsonNode effective = null;
        for (JsonNode revision : document.path("revisions")) {
            if (!revision.path("valid").asBoolean()) continue;
            if (effective != null
                    || !revision.path("revisionId").isTextual()
                    || !revision.path("revisionId").equals(document.path("effectiveRevisionId")))
                throw TrainingPlanService.ineligible();
            effective = revision;
        }
        if (effective == null && document.hasNonNull("effectiveRevisionId")) throw TrainingPlanService.ineligible();
        return effective;
    }

    static Result decide(
            TrainingTask task,
            TrainingTurn turn,
            TrainingMastery previous,
            TrainingAnswerQualification.Resolved qualification,
            TrainingAssessmentCandidate candidate,
            List<TrainingLocalContext.Evidence> dependencies,
            List<TrainingVerificationTargets.Target> verified) {
        return decide(task, turn, previous, qualification, candidate, dependencies, verified, null, null);
    }

    static Result decide(
            TrainingTask task,
            TrainingTurn turn,
            TrainingMastery previous,
            TrainingAnswerQualification.Resolved qualification,
            TrainingAssessmentCandidate candidate,
            List<TrainingLocalContext.Evidence> dependencies,
            List<TrainingVerificationTargets.Target> verified,
            String correctionReason,
            ObjectNode historicalWeaknesses) {
        boolean valid = TrainingAssessmentCandidate.valid(candidate.outcome(), qualification);
        boolean independent =
                valid && qualification.qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT;
        TrainingAssessmentCandidate.Level before = previous == null
                ? TrainingAssessmentCandidate.Level.UNASSESSED
                : TrainingAssessmentCandidate.Level.valueOf(previous.masteryLevel());
        TrainingAssessmentCandidate.Level applied = candidate.proposedLevel();
        if (!valid
                || applied == TrainingAssessmentCandidate.Level.UNASSESSED
                || (!independent
                        && applied.compareTo(TrainingAssessmentCandidate.Level.PARTIAL) > 0
                        && applied.compareTo(before) > 0)
                || (candidate.outcome() == TrainingAssessmentCandidate.Outcome.PARTIALLY_CORRECT
                        && applied.compareTo(TrainingAssessmentCandidate.Level.PARTIAL) > 0
                        && applied.compareTo(before) > 0)
                || ((candidate.outcome() == TrainingAssessmentCandidate.Outcome.INCORRECT
                                || candidate.outcome() == TrainingAssessmentCandidate.Outcome.UNKNOWN)
                        && applied.compareTo(before) > 0
                        && applied != TrainingAssessmentCandidate.Level.WEAK)) {
            applied = before;
        }
        UUID revisionId = UUID.randomUUID();
        ObjectNode document = turn.assessment() == null
                ? JSON.createObjectNode().put("schemaVersion", 1)
                : (ObjectNode) JSON.readTree(turn.assessment());
        if (correctionReason == null
                && (document.path("revisions").size() != 0 || document.hasNonNull("effectiveRevisionId")))
            throw TrainingPlanService.ineligible();
        JsonNode replaced = correctionReason == null ? null : effective(document);
        if (correctionReason != null && (replaced == null || !valid)) throw TrainingPlanService.ineligible();
        ObjectNode revision = document.withArray("revisions")
                .addObject()
                .put("schemaVersion", 2)
                .put("revisionId", revisionId.toString())
                .put("turnId", turn.id().toString())
                .put("pointKey", turn.pointKey().toString())
                .put("result", candidate.outcome().name())
                .put("valid", valid)
                .put("qualificationResolution", qualification.resolution().name())
                .put(
                        "qualification",
                        qualification.qualification() == null
                                ? null
                                : qualification.qualification().name())
                .put(
                        "validityReason",
                        valid
                                ? "VALID"
                                : qualification.qualification() == null
                                        ? "LEGACY_UNKNOWN"
                                        : qualification.qualification()
                                                        == TrainingAnswerQualification.Qualification.ANSWER_EXPOSED
                                                ? "ANSWER_EXPOSED"
                                                : "INSUFFICIENT")
                .put("independentEvidence", independent)
                .put("independentPositiveEvidence", candidate.independentPositive(qualification))
                .put("outcomeVersion", task.outcomeVersion() + 1);
        if (replaced != null) {
            ((ObjectNode) replaced).put("valid", false);
            revision.put("replacesRevisionId", replaced.path("revisionId").asText())
                    .put("correctionReason", correctionReason);
        }
        revision.set("assessment", candidate.document().path("assessment"));
        revision.set("weaknessSuggestions", candidate.document().path("weaknessSuggestions"));
        revision.set("decisionSuggestion", candidate.document().path("decisionSuggestion"));
        revision.set("grounding", candidate.document().path("grounding"));
        revision.putObject("mastery")
                .put("previousLevel", before.name())
                .put("proposedLevel", candidate.proposedLevel().name())
                .put("appliedLevel", applied.name())
                .put(
                        "reason",
                        candidate
                                .document()
                                .path("masterySuggestion")
                                .path("reason")
                                .asText())
                .put(
                        "applicationReason",
                        !valid
                                ? "INVALID_ASSESSMENT"
                                : applied == candidate.proposedLevel() ? "ACCEPTED" : "LEVEL_GUARD");
        revision.putArray("blockingFindings");
        if (valid) {
            for (JsonNode finding : candidate.document().path("blockingFindings")) {
                ObjectNode fact = ((ObjectNode) finding).deepCopy();
                fact.put("schemaVersion", 1)
                        .put("taskId", task.id().toString())
                        .put("pointKey", turn.pointKey().toString())
                        .put("sourceTurnId", turn.id().toString())
                        .put("sourceRevisionId", revisionId.toString());
                revision.withArray("blockingFindings").add(fact);
            }
        }
        revision.putArray("resolvedBlockingFindings");
        java.util.Set<String> verifiedIdentities = new java.util.HashSet<>();
        for (TrainingVerificationTargets.Target target : verified) {
            String identity = target.pointKey() + "\0" + target.sourceTurnId() + "\0" + target.sourceRevisionId() + "\0"
                    + target.findingRef();
            if (!verifiedIdentities.add(identity)) throw TrainingPlanService.ineligible();
            revision.withArray("resolvedBlockingFindings")
                    .addObject()
                    .put("schemaVersion", 1)
                    .put("taskId", task.id().toString())
                    .put("pointKey", target.pointKey())
                    .put("sourceTurnId", Long.toString(target.sourceTurnId()))
                    .put("sourceRevisionId", target.sourceRevisionId())
                    .put("findingRef", target.findingRef())
                    .put("verificationTargetRef", target.ref())
                    .put("verificationTurnId", turn.id().toString())
                    .put("verificationRevisionId", revisionId.toString());
        }
        revision.set("sourceDependencies", JSON.valueToTree(dependencies));
        if (!valid) return new Result(revisionId, document.toString(), null);
        document.put("effectiveRevisionId", revisionId.toString());
        ObjectNode basis = previous == null
                ? JSON.createObjectNode().put("schemaVersion", 1)
                : (ObjectNode) JSON.readTree(previous.effectiveBasis());
        basis.withArray("items")
                .addObject()
                .put("turnId", turn.id().toString())
                .put("revisionId", revisionId.toString())
                .put(
                        "independentPositiveEvidence",
                        turn.retryOfTurnId() == null
                                && revision.path("independentPositiveEvidence").asBoolean());
        ObjectNode strengths = previous == null
                ? JSON.createObjectNode().put("schemaVersion", 1)
                : (ObjectNode) JSON.readTree(previous.strengths());
        for (JsonNode point : revision.path("assessment").path("correctPoints"))
            strengths
                    .withArray("items")
                    .addObject()
                    .put("content", point.asText())
                    .put("revisionId", revisionId.toString())
                    .put("independent", independent);
        String weaknesses = historicalWeaknesses == null
                ? TrainingWeakness.apply(previous, revision)
                : TrainingWeakness.applyToProjection(historicalWeaknesses, revision, replaced);
        TrainingMastery next = new TrainingMastery(
                task.id(),
                turn.pointKey(),
                previous == null || "NOT_STARTED".equals(previous.trainingStatus())
                        ? "IN_PROGRESS"
                        : previous.trainingStatus(),
                applied.name(),
                previous == null ? 1L : previous.assessmentCount() + 1,
                previous == null ? 0L : previous.additionalAssessmentAllowance(),
                turn.id(),
                revisionId,
                basis.toString(),
                strengths.toString(),
                weaknesses,
                revision.path("mastery").path("reason").asText(),
                previous == null ? turn.answeredAt() : previous.firstTrainedAt(),
                null,
                null);
        return new Result(revisionId, document.toString(), next);
    }
}
