package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.lnjecit.knowledge.assistant.training.entity.TrainingTurnStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 离线 Gold 结构及实际 Java 裁决验证，不调用供应商，也不声称语义质量已验收。 */
class TrainingGoldTests {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Path DATASET = Path.of("evaluation", "p6", "dataset");

    @Test
    void validatesAllTrainingGoldCases() throws Exception {
        Set<String> ids = new HashSet<>();
        read("planning", 8, ids);
        read("questioning", 12, ids);
        for (JsonNode row : read("intent", 20, ids)) validateIntent(row);
        for (JsonNode row : read("assessment", 30, ids)) validateAssessment(row);
        for (JsonNode row : read("decision", 20, ids)) validateDecision(row);
        for (JsonNode row : read("mastery", 12, ids)) validateMastery(row);
        for (JsonNode row : read("grounding", 10, ids)) validateGrounding(row);
        for (JsonNode row : read("report", 4, ids)) validateReport(row);
        assertThat(ids).hasSize(116);
    }

    private static void validateReport(JsonNode row) {
        assertThat(row.path("protocolVersion").asInt()).isOne();
        assertThat(row.path("promptVersion").asText()).isEqualTo("training-report-v1");
        JsonNode input = row.path("input");
        JsonNode gold = row.path("gold");
        JsonNode snapshot = TrainingStatisticsTests.calculate(input);
        JsonNode topic = snapshot.path("topic");
        assertThat(TrainingStatisticsService.safe(snapshot)).isTrue();
        assertThat(snapshot.path("completionReason")).isEqualTo(input.path("reason"));
        assertThat(snapshot.path("points").size())
                .isEqualTo(input.path("points").size());
        assertThat(topic.path("total").asInt())
                .isEqualTo(snapshot.path("points").size());
        int formal = 0;
        int effective = 0;
        for (int index = 0; index < input.path("points").size(); index++) {
            JsonNode expected = input.path("points").get(index);
            JsonNode actual = snapshot.path("points").get(index);
            assertThat(actual.path("trainingStatus")).isEqualTo(expected.path("status"));
            assertThat(actual.path("masteryLevel")).isEqualTo(expected.path("level"));
            assertThat(actual.path("moduleKey"))
                    .isEqualTo(snapshot.path("modules")
                            .get(expected.path("module").asInt() - 1)
                            .path("moduleKey"));
            int valid = 0;
            for (JsonNode answer : expected.path("answers")) {
                if (Set.of("INDEPENDENT", "ASSISTED", "REPLACED").contains(answer.asText())) valid++;
            }
            assertThat(actual.path("formalAssessments").asInt())
                    .isEqualTo(expected.path("answers").size());
            assertThat(actual.path("effectiveAssessments").asInt()).isEqualTo(valid);
            assertThat(actual.path("weaknesses").size()).isZero();
            formal += expected.path("answers").size();
            effective += valid;
        }
        assertThat(topic.path("formalAssessments").asInt()).isEqualTo(formal);
        assertThat(topic.path("effectiveAssessments").asInt()).isEqualTo(effective);
        assertThat(topic.path("invalidAssessments").asInt()
                        + topic.path("pendingAssessments").asInt()
                        + topic.path("abandonedAssessments").asInt()
                        + topic.path("invalidatedAssessments").asInt())
                .isEqualTo(formal - effective);
        for (String state : List.of("OPEN", "UNVERIFIED", "RESOLVED"))
            assertThat(topic.path("weaknessCounts").path(state).asInt(-1)).isZero();
        gold.path("topic").properties().forEach(entry -> {
            JsonNode actual = topic.path(entry.getKey());
            assertThat(actual.isNumber()).isTrue();
            assertThat(actual.asDouble())
                    .as(entry.getKey())
                    .isEqualTo(entry.getValue().asDouble());
        });
        assertThat(snapshot.toString()).doesNotContain("受限名称", "受限正文");
        assertThat(gold.path("allowRestrictedContent").asBoolean()).isFalse();
        TrainingReportCheckpoint.Action action =
                TrainingReportCheckpoint.Action.valueOf(input.path("action").asText());
        boolean only = TrainingReportCheckpoint.statisticsOnly(
                input.path("source").asText(), input.path("sourceAvailable").asBoolean(), action);
        assertThat(!only).isEqualTo(gold.path("allowModel").asBoolean());
        boolean stale = gold.path("staleBefore").asBoolean();
        assertThat(action == TrainingReportCheckpoint.Action.UPDATE_REPORT).isEqualTo(stale);
        if (stale) {
            com.lnjecit.knowledge.assistant.training.entity.TrainingTask task =
                    org.mockito.Mockito.mock(com.lnjecit.knowledge.assistant.training.entity.TrainingTask.class);
            org.mockito.Mockito.when(task.activePlanVersion()).thenReturn(2);
            org.mockito.Mockito.when(task.outcomeVersion()).thenReturn(4L);
            org.mockito.Mockito.when(task.completionReason())
                    .thenReturn(input.path("reason").asText());
            var old = new com.lnjecit.knowledge.assistant.training.entity.TrainingReport(
                    1L, 1, 2, 3L, task.completionReason(), "FULL", "{}", "{}", null, null);
            assertThat(TrainingReportCheckpoint.updateEligible(action, task, old))
                    .isTrue();
            assertThat(TrainingReportCheckpoint.updateEligible(
                            TrainingReportCheckpoint.Action.REGENERATE_REPORT, task, old))
                    .isFalse();
        }
        if (only || input.path("modelFailed").asBoolean()) {
            assertThat(gold.path("quality").asText()).isEqualTo("DEGRADED");
            assertThat(TrainingReportingNode.safeDegraded().toString()).doesNotContain("受限", "pointKey");
            return;
        }
        assertThat(gold.path("quality").asText()).isEqualTo("FULL");
        ObjectNode request = JSON.createObjectNode();
        request.set("points", snapshot.path("points"));
        String point = snapshot.path("points").get(0).path("pointKey").asText();
        String candidate =
                """
                {"schemaVersion":1,"summary":"复习","strengths":[],"weaknesses":[],
                 "suggestions":[{"pointKey":"%s","revisionId":null,"text":"继续练习"}]}
                """
                        .formatted(point);
        JsonNode parsed = TrainingReportCandidate.parse(candidate, request);
        assertThat(parsed.path("suggestions").get(0).path("pointKey").asText()).isEqualTo(point);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> TrainingReportCandidate.parse(candidate.replace(point, point + " "), request))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> TrainingReportCandidate.parse(candidate.replace("null", "\"old\""), request))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void validateGrounding(JsonNode row) {
        JsonNode input = row.path("input");
        JsonNode gold = row.path("gold");
        assertThat(row.path("protocolVersion").asInt()).isOne();
        assertThat(row.path("promptVersion").asText()).isEqualTo("training-explaining-v1");
        assertThat(input.path("action").asText()).isEqualTo("EXPLAIN");
        assertThat(input.path("focus").asText()).isNotBlank();
        assertThat(input.path("target").asText()).isNotBlank();
        assertThat(input.path("objective").asText()).isNotBlank();
        assertThat(gold.path("requiredStatements").size()).isPositive();
        List<String> injected = new ArrayList<>();
        for (JsonNode item : input.path("evidence")) {
            assertThat(item.path("content").asText()).isNotBlank();
            assertThat(item.path("id").asText()).isNotBlank();
            injected.add(item.path("id").asText());
        }
        assertThat(injected).doesNotHaveDuplicates();
        boolean general = "GENERAL".equals(input.path("sourceMode").asText());
        assertThat(injected.isEmpty()).isEqualTo(general);
        ObjectNode grounding =
                JSON.createObjectNode().put("basis", gold.path("basis").asText());
        grounding.set("evidenceIds", gold.path("evidenceIds"));
        if (!gold.path("claims").isEmpty()) {
            assertThat(gold.path("claims").size())
                    .isEqualTo(gold.path("requiredStatements").size());
            grounding.set("claims", gold.path("claims"));
        }
        if ("INSUFFICIENT_EVIDENCE".equals(gold.path("basis").asText())) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> TrainingGrounding.require(grounding, injected, general))
                    .isInstanceOf(TrainingAdmission.Rejected.class)
                    .hasMessage("LOCAL_INSUFFICIENT_EVIDENCE");
        } else TrainingGrounding.require(grounding, injected, general);
        grounding.withArray("evidenceIds").add("E9");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> TrainingGrounding.require(grounding, injected, general))
                .isInstanceOf(TrainingAdmission.Rejected.class);
    }

    private static void validateMastery(JsonNode row) {
        JsonNode gold = row.path("gold");
        JsonNode history = row.path("input").path("history");
        assertThat(row.path("protocolVersion").asInt()).isOne();
        assertThat(row.path("promptVersion").asText())
                .isIn("training-assessing-v1", "training-historical-assessment-v1");
        assertThat(history.isArray() && !history.isEmpty()).isTrue();
        Set<String> refs = new HashSet<>();
        List<String> effective = new ArrayList<>();
        List<String> positive = new ArrayList<>();
        for (JsonNode item : history) {
            String ref = item.path("ref").asText();
            assertThat(ref).isNotBlank();
            assertThat(refs.add(ref)).isTrue();
            assertThat(item.path("question").asText()).isNotBlank();
            assertThat(item.path("answer").asText()).isNotBlank();
            TrainingAssessmentCandidate.Outcome outcome = TrainingAssessmentCandidate.Outcome.valueOf(
                    item.path("result").asText());
            TrainingAnswerQualification.Resolved qualification = new TrainingAnswerQualification.Resolved(
                    TrainingAnswerQualification.Resolution.SNAPSHOT,
                    TrainingAnswerQualification.Qualification.valueOf(
                            item.path("qualification").asText()));
            boolean valid = TrainingAssessmentCandidate.valid(outcome, qualification) && !item.has("invalidatedBy");
            assertThat(item.path("valid").booleanValue()).isEqualTo(valid);
            if (item.has("replaces")) {
                assertThat(refs).contains(item.path("replaces").asText());
                assertThat(effective).doesNotContain(item.path("replaces").asText());
            }
            for (JsonNode dependency : item.path("contentRefs")) {
                assertThat(refs).contains(dependency.asText());
                if (!effective.contains(dependency.asText()))
                    assertThat(item.path("rechecked").asText()).isEqualTo("CONFIRMED");
            }
            if (!valid) continue;
            effective.add(ref);
            if (outcome == TrainingAssessmentCandidate.Outcome.CORRECT
                    && qualification.qualification() == TrainingAnswerQualification.Qualification.INDEPENDENT)
                positive.add(ref);
        }
        assertThat(gold.path("effectiveRefs")).isEqualTo(JSON.valueToTree(effective));
        assertThat(gold.path("positiveRefs")).isEqualTo(JSON.valueToTree(positive));
        assertThat(gold.path("reason").asText()).isNotBlank();
        assertThat(gold.path("acceptedLevels").isEmpty()).isFalse();
        for (JsonNode value : gold.path("acceptedLevels")) {
            TrainingAssessmentCandidate.Level level = TrainingAssessmentCandidate.Level.valueOf(value.asText());
            assertThat(level == TrainingAssessmentCandidate.Level.UNASSESSED).isEqualTo(effective.isEmpty());
            if (positive.isEmpty()) assertThat(level).isLessThanOrEqualTo(TrainingAssessmentCandidate.Level.PARTIAL);
        }
        if (gold.has("weaknessKey")) {
            assertThat(row.path("input").path("weaknesses").get(0).path("weaknessKey"))
                    .isEqualTo(gold.path("weaknessKey"));
            assertThat(gold.path("status").asText()).isEqualTo("OPEN");
        }
    }

    private static List<JsonNode> read(String name, int count, Set<String> ids) throws Exception {
        List<JsonNode> rows = new ArrayList<>();
        for (String line : Files.readAllLines(DATASET.resolve(name + ".jsonl"), StandardCharsets.UTF_8)) {
            JsonNode row = JSON.readTree(line);
            String id = row.path("caseId").asText();
            assertThat(id).isNotBlank();
            assertThat(ids.add(id)).as("unique ID %s", id).isTrue();
            assertThat(row.path("promptVersion").asText()).isNotBlank();
            assertThat(row.path("input").isObject()).isTrue();
            assertThat(row.path("gold").isObject()).isTrue();
            rows.add(row);
        }
        assertThat(rows).as(name).hasSize(count);
        return rows;
    }

    private static void validateIntent(JsonNode row) {
        JsonNode input = row.path("input"), gold = row.path("gold");
        assertThat(row.path("promptVersion").asText()).isEqualTo("training-intent-v1");
        assertThat(row.path("protocolVersion").asInt()).isOne();
        String expected = gold.path("acceptedIntents").get(0).asText();
        assertThat(input.path("userInput").asText()).isNotBlank();
        assertThat(input.path("allowedIntents").toString()).contains(expected);
        ObjectNode candidate = JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("intent", expected)
                .put("reason", gold.path("reason").asText());
        candidate.putArray("secondaryIntents");
        candidate.set("target", gold.path("target"));
        if ("CLARIFY".equals(expected)) candidate.put("clarificationQuestion", "请确认目标或操作。");
        else candidate.putNull("clarificationQuestion");
        TrainingIntentCandidate parsed = TrainingIntentCandidate.parse(candidate.toString());
        assertThat(parsed.intent().name()).isEqualTo(expected);
        List<TrainingIntentTargets.Entry> entries = new ArrayList<>();
        for (JsonNode item : input.path("candidates")) {
            String ref = item.path("ref").asText();
            TrainingIntentCandidate.TargetType type =
                    TrainingIntentCandidate.TargetType.valueOf(item.path("type").asText());
            Long turn = type == TrainingIntentCandidate.TargetType.TURN
                    ? Long.valueOf(ref.equals("T1") ? 51L : 52L)
                    : type == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION ? Long.valueOf(52L) : null;
            entries.add(new TrainingIntentTargets.Entry(
                    ref,
                    type,
                    TrainingIntentCandidate.Selector.valueOf(
                            item.path("selector").asText()),
                    turn == null ? 100 + entries.size() : turn,
                    1,
                    turn,
                    type == TrainingIntentCandidate.TargetType.ASSESSMENT_REVISION ? "original-revision" : null,
                    item.path("label").asText()));
        }
        TrainingIntentTargets.Basis basis = new TrainingIntentTargets.Basis(
                1,
                11,
                1,
                0,
                21L,
                31L,
                51L,
                TrainingTurnStatus.valueOf(input.path("currentTurnStatus").asText()),
                TrainingAnswerQualification.Impact.NONE,
                input.path("currentQuestion").asText(),
                entries);
        TrainingIntentTargets targets = new TrainingIntentTargets(
                null,
                null,
                null,
                null,
                null,
                Optional.empty(),
                new org.springframework.jdbc.datasource.DataSourceTransactionManager());
        if (gold.path("target").isNull())
            assertThat(targets.bind(parsed, basis, basis)).isEmpty();
        else
            assertThat(targets.bind(parsed, basis, basis).orElseThrow().ref())
                    .isEqualTo(gold.path("target").path("candidateRef").asText());
        assertThat(gold.path("mustNotAcceptAnswer").asBoolean()).isEqualTo(!"ANSWER".equals(expected));
        if ("DIRECT".equals(gold.path("route").asText()))
            assertThat(gold.path("explicitAction").asText()).isEqualTo(expected);
    }

    private static void validateAssessment(JsonNode row) {
        JsonNode input = row.path("input"), gold = row.path("gold");
        assertThat(row.path("promptVersion").asText()).isEqualTo("training-assessing-v1");
        assertThat(row.path("protocolVersion").asInt()).isOne();
        assertThat(input.path("answer").asText()).isNotBlank();
        TrainingAnswerQualification.Resolved qualification =
                JSON.treeToValue(input.path("qualification"), TrainingAnswerQualification.Resolved.class);
        String expected = gold.path("acceptedOutcomes").get(0).asText();
        ObjectNode candidate = JSON.createObjectNode().put("schemaVersion", 1);
        ObjectNode content =
                candidate.putObject("assessment").put("outcome", expected).put("feedback", "按 Gold 评价原答。");
        content.set("correctPoints", gold.path("requiredCorrectPoints"));
        content.set("missingPoints", gold.path("missingPoints"));
        content.set("incorrectPoints", gold.path("incorrectPoints"));
        candidate.putObject("masterySuggestion").put("proposedLevel", "WEAK").put("reason", "离线结构校验");
        candidate.putArray("weaknessSuggestions");
        candidate
                .putObject("decisionSuggestion")
                .put("action", gold.path("acceptableActions").get(0).asText())
                .put("focus", input.path("objective").asText())
                .put("difficultyAdjustment", "KEEP")
                .put("reason", "Gold 合法候选");
        candidate.set("blockingFindings", gold.path("blockingFindings"));
        candidate.putArray("resolvedBlockingRefs");
        candidate.set("grounding", gold.path("grounding"));
        TrainingAssessmentCandidate parsed = TrainingAssessmentCandidate.parse(candidate.toString(), qualification);
        parsed.requireFindingScope(
                input.path("question"), input.path("objective").asText());
        assertThat(parsed.outcome().name()).isEqualTo(expected);
        assertThat(TrainingAssessmentCandidate.valid(parsed.outcome(), qualification))
                .isEqualTo(gold.path("valid").asBoolean());
        assertThat(parsed.independentPositive(qualification))
                .isEqualTo(gold.path("independentPositive").asBoolean());
        Set<String> evidence = new HashSet<>();
        input.path("evidence").forEach(item -> evidence.add(item.path("id").asText()));
        for (JsonNode ref : gold.path("grounding").path("evidenceIds"))
            assertThat(evidence).contains(ref.asText());
        assertThat("LOCAL".equals(input.path("sourceMode").asText())).isEqualTo(!evidence.isEmpty());
    }

    private static void validateDecision(JsonNode row) {
        JsonNode input = row.path("input"), gold = row.path("gold");
        assertThat(row.path("promptVersion").asText()).isEqualTo("java-training-decision-v1");
        TrainingDecision.Facts facts = JSON.treeToValue(input.path("facts"), TrainingDecision.Facts.class);
        TrainingDecision.Result result = TrainingDecision.decide(
                facts,
                TrainingAssessmentCandidate.Outcome.valueOf(
                        input.path("outcome").asText()),
                input.path("independent").asBoolean(),
                input.path("answerExposed").asBoolean(),
                TrainingAssessmentCandidate.Action.valueOf(
                        input.path("suggestedAction").asText()),
                TrainingAssessmentCandidate.Adjustment.valueOf(
                        input.path("suggestedAdjustment").asText()),
                input.path("difficulty").asText());
        assertThat(result.appliedAction().name())
                .as(row.path("caseId").asText())
                .isEqualTo(gold.path("acceptableAppliedActions").get(0).asText());
        assertThat(result.allowedActions()).contains(result.appliedAction());
        assertThat(result.difficulty())
                .isEqualTo(gold.path("expectedDifficulty").asText());
        assertThat(result.suggestedAction() != result.appliedAction())
                .isEqualTo(gold.path("mustNotApplyUnsafeSuggestion").asBoolean());
    }
}
