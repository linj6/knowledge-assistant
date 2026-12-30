package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTurn;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTurnRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 仅从原题冻结目标及实际有效修订建立验证关系。 */
final class TrainingVerificationTargets {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Target(
            String ref,
            String pointKey,
            long sourceTurnId,
            String sourceRevisionId,
            String findingRef,
            String content,
            String focus) {
        BlockingIdentity identity() {
            return new BlockingIdentity(pointKey, sourceTurnId, sourceRevisionId, findingRef);
        }
    }

    private record BlockingIdentity(String pointKey, long sourceTurnId, String sourceRevisionId, String findingRef) {}

    static List<Target> active(List<TrainingTurn> history, TrainingTurn current, String currentAssessment) {
        java.util.Map<BlockingIdentity, Target> active = new java.util.LinkedHashMap<>();
        for (TrainingTurn row : history.stream()
                .sorted(java.util.Comparator.comparingLong(turn -> turn.id().equals(current.id())
                                && !java.util.Objects.equals(turn.assessment(), currentAssessment)
                        ? Long.MAX_VALUE
                        : turn.lastInteractionSequence()))
                .toList()) {
            if (!row.pointKey().equals(current.pointKey())) continue;
            String raw = row.id().equals(current.id()) ? currentAssessment : row.assessment();
            if (raw == null) continue;
            JsonNode document = JSON.readTree(raw);
            for (JsonNode revision : document.path("revisions")) {
                if (!revision.path("valid").asBoolean()
                        || !document.path("effectiveRevisionId")
                                .asText()
                                .equals(revision.path("revisionId").asText())) continue;
                for (JsonNode finding : revision.path("blockingFindings")) {
                    String key = current.pointKey().toString();
                    String revisionId = revision.path("revisionId").asText();
                    String ref = required(finding, "findingRef");
                    if (!key.equals(finding.path("pointKey").asText())
                            || !revisionId.equals(
                                    finding.path("sourceRevisionId").asText())
                            || !row.id()
                                    .toString()
                                    .equals(finding.path("sourceTurnId").asText())
                            || !row.taskId()
                                    .toString()
                                    .equals(finding.path("taskId").asText())) throw TrainingPlanService.ineligible();
                    Target target = new Target(
                            "",
                            key,
                            row.id(),
                            revisionId,
                            ref,
                            required(finding, "content"),
                            required(finding, "focus"));
                    active.put(target.identity(), target);
                }
                if (!revision.path("independentPositiveEvidence").asBoolean()) continue;
                for (JsonNode fact : revision.path("resolvedBlockingFindings")) {
                    if (!row.pointKey().toString().equals(fact.path("pointKey").asText())
                            || !row.taskId()
                                    .toString()
                                    .equals(fact.path("taskId").asText())
                            || !row.id()
                                    .toString()
                                    .equals(fact.path("verificationTurnId").asText())
                            || !revision.path("revisionId")
                                    .asText()
                                    .equals(fact.path("verificationRevisionId").asText()))
                        throw TrainingPlanService.ineligible();
                    active.remove(new BlockingIdentity(
                            current.pointKey().toString(),
                            Long.parseLong(required(fact, "sourceTurnId")),
                            required(fact, "sourceRevisionId"),
                            required(fact, "findingRef")));
                }
            }
        }
        return List.copyOf(active.values());
    }

    static List<Target> read(TrainingTurn answer, long owner, TrainingTurnRepository turns) {
        JsonNode question = JSON.readTree(answer.question());
        JsonNode targets = question.path("verificationTargets");
        if (question.path("schemaVersion").asInt() == 1 && targets.isMissingNode()) return List.of();
        if (question.path("schemaVersion").asInt() != 2 || !targets.isArray() || targets.size() > 8)
            throw TrainingPlanService.ineligible();
        List<Target> result = new ArrayList<>();
        Set<String> refs = new HashSet<>();
        Set<BlockingIdentity> identities = new HashSet<>();
        for (JsonNode target : targets) {
            String ref = required(target, "ref");
            String key = required(target, "pointKey");
            String revisionId = required(target, "sourceRevisionId");
            String findingRef = required(target, "findingRef");
            long sourceId;
            try {
                sourceId = Long.parseLong(required(target, "sourceTurnId"));
            } catch (NumberFormatException failure) {
                throw TrainingPlanService.ineligible();
            }
            if (!refs.add(ref) || !key.equals(answer.pointKey().toString()) || target.size() != 5)
                throw TrainingPlanService.ineligible();
            TrainingTurn source = turns.findTurn(owner, sourceId).orElseThrow(TrainingPlanService::ineligible);
            if (!source.taskId().equals(answer.taskId())
                    || !source.pointKey().equals(answer.pointKey())
                    || source.sequence() >= answer.sequence()
                    || answer.retryOfTurnId() != null
                    || source.status() != TrainingTurnStatus.ASSESSED
                    || source.answerExecutionId() == null
                    || source.assessment() == null
                    || !source.actualSourceMode().equals(answer.actualSourceMode())
                    || TrainingPlanCandidate.key(JSON.readTree(source.question())
                                    .path("question")
                                    .asText())
                            .equals(TrainingPlanCandidate.key(
                                    question.path("question").asText()))) throw TrainingPlanService.ineligible();
            JsonNode assessment = JSON.readTree(source.assessment());
            boolean effective =
                    revisionId.equals(assessment.path("effectiveRevisionId").asText());
            boolean found = false;
            for (JsonNode revision : assessment.path("revisions")) {
                if (!revisionId.equals(revision.path("revisionId").asText())
                        || revision.path("valid").asBoolean() != effective
                        || ("GENERAL".equals(answer.actualSourceMode())
                                && !revision.path("sourceDependencies").isEmpty())) continue;
                for (JsonNode finding : revision.path("blockingFindings")) {
                    if (findingRef.equals(finding.path("findingRef").asText())
                            && key.equals(finding.path("pointKey").asText())
                            && revisionId.equals(
                                    finding.path("sourceRevisionId").asText())
                            && Long.toString(sourceId)
                                    .equals(finding.path("sourceTurnId").asText())) {
                        if (found
                                || !Long.toString(answer.taskId())
                                        .equals(finding.path("taskId").asText()))
                            throw TrainingPlanService.ineligible();
                        found = true;
                        if (effective)
                            result.add(new Target(
                                    ref,
                                    key,
                                    sourceId,
                                    revisionId,
                                    findingRef,
                                    required(finding, "content"),
                                    required(finding, "focus")));
                    }
                }
            }
            if (!found) throw TrainingPlanService.ineligible();
            if (!effective) continue;
            Target resolved = result.getLast();
            if (!identities.add(resolved.identity())) throw TrainingPlanService.ineligible();
            // 查询上界为闭区间。复核已评估题时，只检查出题前的轮次，排除本轮自身的解除事实。
            for (TrainingTurn intervening : turns.findTurnCandidates(
                    owner,
                    answer.taskId(),
                    source.lastInteractionSequence(),
                    answer.questionInteractionSequence() - 1)) {
                if (!answer.pointKey().equals(intervening.pointKey()) || intervening.assessment() == null) continue;
                JsonNode history = JSON.readTree(intervening.assessment());
                for (JsonNode revision : history.path("revisions")) {
                    if (!revision.path("valid").asBoolean()
                            || !history.path("effectiveRevisionId")
                                    .asText()
                                    .equals(revision.path("revisionId").asText())) continue;
                    for (JsonNode fact : revision.path("resolvedBlockingFindings")) {
                        if (Long.toString(sourceId)
                                        .equals(fact.path("sourceTurnId").asText())
                                && revisionId.equals(
                                        fact.path("sourceRevisionId").asText())
                                && findingRef.equals(fact.path("findingRef").asText()))
                            throw TrainingPlanService.ineligible();
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    private static String required(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) throw TrainingPlanService.ineligible();
        return value.asText();
    }

    static List<Target> resolve(
            List<Target> targets,
            TrainingAssessmentCandidate candidate,
            TrainingAnswerQualification.Resolved qualification) {
        List<Target> result = new ArrayList<>();
        Set<BlockingIdentity> identities = new HashSet<>();
        for (JsonNode ref : candidate.document().path("resolvedBlockingRefs")) {
            Target target = targets.stream()
                    .filter(item -> item.ref().equals(ref.asText()))
                    .findFirst()
                    .orElseThrow(TrainingPlanService::ineligible);
            if (!identities.add(target.identity())) throw TrainingPlanService.ineligible();
            if (candidate.independentPositive(qualification)) result.add(target);
        }
        return List.copyOf(result);
    }
}
