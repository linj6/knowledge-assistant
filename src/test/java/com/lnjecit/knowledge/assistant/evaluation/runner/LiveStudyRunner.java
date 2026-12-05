package com.lnjecit.knowledge.assistant.evaluation.runner;

import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyWorkflowService;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.ai.chat.model.ChatModel;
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
        StudyChatBudget budget = budget(
                options.request().explorationMode(), artifact -> writeArtifact(options.output(), json, artifact));
        try (ConfigurableApplicationContext context = LiveEvaluationRunner.openReadOnly(true, true)) {
            FailureLog.registerCredentials(context.getEnvironment());
            ChatModel model = context.getBean(ChatModel.class);
            System.out.printf(
                    "LIVE mode=%s model=%s user=%d knowledgeBase=%d budget=%d exploration=%d request=%d output=%s%n",
                    options.request().explorationMode(),
                    model.getOptions().getModel(),
                    options.request().ownerUserId(),
                    options.request().knowledgeBaseId(),
                    budget.initialTokens(),
                    budget.exploringTotalLimit(),
                    budget.exploringLimits().requestTokens(),
                    options.output());
            StudyWorkflowResult result =
                    context.getBean(StudyWorkflowService.class).execute(options.request(), budget);
            write(
                    options.output().resolve("trace.json"),
                    serialize(json, new RunTrace(result.status(), result.trace())));
            if (result.report() != null) {
                write(options.output().resolve("report.json"), serialize(json, result.report()));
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

    static StudyChatBudget budget(StudyExplorationMode mode, Consumer<StudyChatBudget.Artifact> artifacts) {
        return mode == StudyExplorationMode.DYNAMIC
                ? StudyChatBudget.liveDynamic(artifacts)
                : StudyChatBudget.liveExperiment(artifacts);
    }

    static void writeArtifact(Path directory, JsonMapper json, StudyChatBudget.Artifact artifact) {
        boolean round = artifact.stage().startsWith("exploring-round-");
        Path parent = round ? directory.resolve(artifact.stage()) : directory;
        Path output = parent.resolve((round ? "" : artifact.stage() + "-") + artifact.kind() + ".json");
        try {
            Files.createDirectories(parent);
            write(output, serialize(json, artifact.content()), StandardOpenOption.CREATE_NEW);
        } catch (IOException failure) {
            throw new UncheckedIOException("STUDY_ARTIFACT_WRITE_FAILED", failure);
        }
    }

    private static void write(Path path, String content, StandardOpenOption... options) throws IOException {
        // 中断任务仍需落盘诊断，写入结束后恢复调用线程原有的中断状态。
        boolean interrupted = Thread.interrupted();
        try {
            Files.writeString(path, content, options);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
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
                    || !(keys.contains(pair[0]) || pair[0].equals("--mode"))
                    || pair[1].isBlank()
                    || values.putIfAbsent(pair[0], pair[1]) != null) {
                throw new IllegalArgumentException("INVALID_STUDY_RUNNER_ARGUMENT");
            }
        }
        if (!authorized) throw new IllegalArgumentException("AUTHORIZATION_REQUIRED: --authorize-online-cost");
        if (!values.keySet().containsAll(keys)) throw new IllegalArgumentException("MISSING_STUDY_RUNNER_ARGUMENT");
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
        StudyExplorationMode mode = StudyExplorationMode.valueOf(
                values.getOrDefault("--mode", "FIXED").toUpperCase(Locale.ROOT));
        return new Options(new StudyRequest(user, knowledgeBase, topic, goal, mode), output);
    }

    record Options(StudyRequest request, Path output) {}

    record RunTrace(StudyWorkflowResult.Status status, StudyWorkflowResult.Trace trace) {}
}
