package com.lnjecit.knowledge.assistant.evaluation.runner;

import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyWorkflowService;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public final class LiveStudyRunner {
    private LiveStudyRunner() {}

    public static void main(String[] args) throws Exception {
        Options options = parse(args);
        Files.createDirectories(options.output().getParent());
        Files.createDirectory(options.output());
        JsonMapper json = JsonMapper.builder().build();
        StudyChatBudget budget =
                StudyChatBudget.liveExperiment(artifact -> writeArtifact(options.output(), json, artifact));
        try (ConfigurableApplicationContext context = LiveEvaluationRunner.openReadOnly(true, true)) {
            FailureLog.registerCredentials(context.getEnvironment());
            StudyWorkflowResult result =
                    context.getBean(StudyWorkflowService.class).execute(options.request(), budget);
            Files.writeString(
                    options.output().resolve("trace.json"),
                    serialize(json, new RunTrace(result.status(), result.trace())));
            if (result.report() != null) {
                Files.writeString(options.output().resolve("report.json"), serialize(json, result.report()));
            }
            System.out.printf(
                    "LIVE %s, Chat calls=%d, actual tokens=%d, estimated tokens=%d, unknown calls=%d, reserved tokens=%d%n",
                    result.status(),
                    result.trace().chatCalls(),
                    result.trace().actualChatTokens(),
                    result.trace().estimatedChatTokens(),
                    result.trace().unknownChatCalls(),
                    result.trace().reservedChatTokens());
        }
    }

    static void writeArtifact(Path directory, JsonMapper json, StudyChatBudget.Artifact artifact) {
        Path output = directory.resolve(artifact.stage() + "-" + artifact.kind() + ".json");
        try {
            Files.writeString(output, serialize(json, artifact.content()), StandardOpenOption.CREATE_NEW);
        } catch (IOException failure) {
            throw new UncheckedIOException("STUDY_ARTIFACT_WRITE_FAILED", failure);
        }
    }

    private static String serialize(JsonMapper json, Object content) {
        return json.writerWithDefaultPrettyPrinter().writeValueAsString(redact(json.valueToTree(content)));
    }

    private static JsonNode redact(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.properties().forEach(field -> field.setValue(redact(field.getValue())));
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i, redact(array.get(i)));
        } else if (node.isString()) {
            return JsonNodeFactory.instance.stringNode(FailureLog.redact(node.asString()));
        }
        return node;
    }

    static Options parse(String[] args) {
        Set<String> keys = Set.of("--user-id", "--knowledge-base-id", "--topic", "--goal", "--output");
        Map<String, String> values = new HashMap<>();
        boolean authorized = false;
        for (String arg : args) {
            if (arg.equals("--authorize-online-cost") && !authorized) {
                authorized = true;
                continue;
            }
            String[] pair = arg.split("=", 2);
            if (pair.length != 2
                    || !keys.contains(pair[0])
                    || pair[1].isBlank()
                    || values.putIfAbsent(pair[0], pair[1]) != null) {
                throw new IllegalArgumentException("INVALID_STUDY_RUNNER_ARGUMENT");
            }
        }
        if (!authorized) throw new IllegalArgumentException("AUTHORIZATION_REQUIRED: --authorize-online-cost");
        if (!values.keySet().equals(keys)) throw new IllegalArgumentException("MISSING_STUDY_RUNNER_ARGUMENT");
        long user = Long.parseLong(values.get("--user-id"));
        long knowledgeBase = Long.parseLong(values.get("--knowledge-base-id"));
        String topic = values.get("--topic");
        String goal = values.get("--goal");
        if (user <= 0
                || knowledgeBase <= 0
                || topic.matches("(?U)\\s*")
                || goal.matches("(?U)\\s*")
                || topic.codePointCount(0, topic.length()) > 200
                || goal.codePointCount(0, goal.length()) > 1000) {
            throw new IllegalArgumentException("INVALID_STUDY_RUNNER_ARGUMENT");
        }
        Path root = Path.of(".local/evaluation").toAbsolutePath().normalize();
        Path output = Path.of(values.get("--output")).toAbsolutePath().normalize();
        if (!root.equals(output.getParent()) || !output.getFileName().toString().matches("wf-04[abcd]-live-.+")) {
            throw new IllegalArgumentException("INVALID_STUDY_RUNNER_OUTPUT");
        }
        return new Options(new StudyRequest(user, knowledgeBase, topic, goal), output);
    }

    record Options(StudyRequest request, Path output) {}

    record RunTrace(StudyWorkflowResult.Status status, StudyWorkflowResult.Trace trace) {}
}
