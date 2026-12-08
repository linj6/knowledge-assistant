package com.lnjecit.knowledge.assistant.evaluation.runner;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import reactor.core.Exceptions;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 单进程串行实验，真实入口通过 Starter 装配客户端并执行直连验证。 */
public final class McpSpikeLiveRunner {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_RESULT = 8_000;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private static final Path OUTPUT_ROOT = Path.of(".local", "evaluation");
    private static final Pattern UNSUPPORTED_VERSION =
            Pattern.compile("Unsupported protocol version from the server: ([0-9]{4}-[0-9]{2}-[0-9]{2})");
    private static final Set<String> DOCUMENT_HOSTS =
            Set.of("dev.mysql.com", "docs.oracle.com", "mariadb.com", "www.percona.com", "planet.mysql.com");

    private final Path output;

    McpSpikeLiveRunner(Path output) {
        this.output = output;
    }

    public static void main(String[] args) {
        Path output = parseOutput(args);
        LoggerContext logging = (LoggerContext) LoggerFactory.getILoggerFactory();
        // 入口独占进程，关闭期间的异步日志也可能包含远端地址。
        logging.getLogger("io.modelcontextprotocol").setLevel(Level.OFF);
        logging.getLogger("org.springframework").setLevel(Level.OFF);
        try {
            new McpSpikeLiveRunner(output)
                    .runDirect(System.getenv(), List.of(args).contains("--qwen"));
        } catch (RuntimeException | IOException failure) {
            // 供应商异常和 Spring 绑定错误可能包含地址、请求头或正文。
            throw new IllegalStateException("MCP 直连实验失败 (" + failure.getClass().getSimpleName() + ")");
        }
    }

    static Path parseOutput(String[] args) {
        List<String> arguments = List.of(args);
        if (!arguments.contains("--authorize-online-cost")) {
            throw new IllegalArgumentException("AUTHORIZATION_REQUIRED: --authorize-online-cost");
        }
        if (arguments.size() != (arguments.contains("--qwen") ? 3 : 2)) {
            throw new IllegalArgumentException("INVALID_MCP_RUNNER_OUTPUT");
        }
        String output = arguments.stream()
                .filter(argument -> argument.startsWith("--output="))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("INVALID_MCP_RUNNER_OUTPUT"));
        String path = output.substring("--output=".length());
        if (!path.matches("\\.local/evaluation/mcp-live-[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("INVALID_MCP_RUNNER_OUTPUT");
        }
        return Path.of(path);
    }

    private void runDirect(Map<String, String> env, boolean qwen) throws IOException {
        String key = required(env, "DASHSCOPE_API_KEY");
        String searchEndpoint = required(env, "SPIKE_MCP_SEARCH_ENDPOINT");
        String fetchEndpoint = required(env, "SPIKE_MCP_FETCH_ENDPOINT");
        URI searchUri = https(searchEndpoint, true);
        URI fetchUri = https(fetchEndpoint, true);
        List<String> secrets = List.of(key, searchEndpoint, fetchEndpoint, searchUri.getHost(), fetchUri.getHost());
        String query = "MySQL 8.4 InnoDB MVCC consistent nonlocking reads";

        Files.createDirectories(OUTPUT_ROOT);
        Files.createDirectory(output);
        // 在任何握手前占用本轮运行预算，失败后也不得再次启动。
        writeArtifact(
                "live-attempt",
                Map.of("searchHandshakeMax", 1, "fetchHandshakeMax", 1, "chatMax", qwen ? 3 : 0),
                secrets);
        McpSpikeConfiguration.Connection searchConnection = new McpSpikeConfiguration.Connection(searchUri, key, true);
        // 两个百炼连接均使用已验证的兼容协议，每个连接只握手一次。
        McpSpikeConfiguration.Connection fetchConnection = new McpSpikeConfiguration.Connection(fetchUri, key, true);
        Map<String, McpSpikeConfiguration.Connection> connections =
                Map.of(McpSpikeConfiguration.SEARCH, searchConnection, McpSpikeConfiguration.FETCH, fetchConnection);
        try (AnnotationConfigApplicationContext context = McpSpikeConfiguration.open(connections, TIMEOUT)) {
            Client search = new Client(McpSpikeConfiguration.client(context, McpSpikeConfiguration.SEARCH), 1, secrets);
            Client fetch = new Client(McpSpikeConfiguration.client(context, McpSpikeConfiguration.FETCH), 1, secrets);
            try {
                initialize(search, "search", searchConnection, secrets);
                Binding searchTool = discover(search, "search", "web_search", "query", secrets);
                initialize(fetch, "fetch-legacy", fetchConnection, secrets);
                Binding fetchTool = discover(fetch, "fetch-legacy", "web_fetch", "url", secrets);
                executeTools(search, searchTool, fetch, fetchTool, query, secrets, qwen);
            } catch (RuntimeException failure) {
                writeArtifact("run-failure", diagnostic(failure), secrets);
                throw failure;
            } finally {
                closeRecorded(search.client, "search", secrets);
                closeRecorded(fetch.client, "fetch-legacy", secrets);
            }
        }
    }

    private void executeTools(
            Client search,
            Binding searchTool,
            Client fetch,
            Binding fetchTool,
            String query,
            List<String> secrets,
            boolean qwen)
            throws IOException {
        if (qwen) {
            new McpSpikeQwenRun(this, secrets).execute(search, searchTool, fetch, fetchTool);
            return;
        }
        validateValue(searchTool, query, Set.of());
        writeArtifact("search-attempt", Map.of("query", query), secrets);
        long start = System.nanoTime();
        McpSchema.CallToolResult hits =
                search.callResult(searchTool, Set.of(), JSON.writeValueAsString(Map.of("query", query)));
        writeArtifact("search-result", Map.of("elapsedMs", elapsed(start), "result", hits), secrets);
        String page = pickDocument(hits);
        validateValue(fetchTool, page, Set.of(page));
        writeArtifact("fetch-attempt", Map.of("url", page), secrets);
        start = System.nanoTime();
        McpSchema.CallToolResult body =
                fetch.callResult(fetchTool, Set.of(page), JSON.writeValueAsString(Map.of("url", page)));
        writeArtifact("fetch-result", Map.of("elapsedMs", elapsed(start), "url", page, "result", body), secrets);
        fetchBody(body);
    }

    private void initialize(
            Client client, String name, McpSpikeConfiguration.Connection connection, List<String> secrets)
            throws IOException {
        long start = System.nanoTime();
        // SDK 的 initialize 成功返回前已发送 initialized 通知。
        McpSchema.InitializeResult info;
        try {
            info = client.client.initialize();
        } catch (RuntimeException failure) {
            Map<String, Object> details = diagnostic(failure);
            details.put("elapsedMs", elapsed(start));
            details.put("requestedProtocolVersion", connection.requestedProtocolVersion());
            writeArtifact(name + "-initialize", details, secrets);
            throw failure;
        }
        writeArtifact(
                name + "-initialize",
                Map.of(
                        "elapsedMs",
                        elapsed(start),
                        "requestedProtocolVersion",
                        connection.requestedProtocolVersion(),
                        "serverProtocolVersion",
                        info.protocolVersion(),
                        "initializedNotificationCompleted",
                        true,
                        "result",
                        info),
                secrets);
    }

    private Binding discover(Client client, String name, String localName, String parameter, List<String> secrets)
            throws IOException {
        long start = System.nanoTime();
        McpSchema.ListToolsResult tools = client.client.listTools();
        writeArtifact(name + "-tools", Map.of("elapsedMs", elapsed(start), "result", tools), secrets);
        Binding binding = selectBinding(tools, localName, parameter);
        client.allow(binding, tools);
        writeArtifact(name + "-binding", binding, secrets);
        return binding;
    }

    static Binding selectBinding(McpSchema.ListToolsResult tools, String localName, String parameter) {
        Set<String> possibleNames = "query".equals(parameter)
                ? Set.of("query", "q", "search_query", "searchQuery", "keyword")
                : Set.of("url", "target", "target_url", "targetUrl");
        List<Binding> candidates = new ArrayList<>();
        for (McpSchema.Tool tool : tools.tools()) {
            for (String remoteParameter : possibleNames) {
                if (acceptsStringArgument(tool.inputSchema(), remoteParameter)) {
                    candidates.add(new Binding(localName, parameter, tool.name(), remoteParameter));
                }
            }
        }
        if (candidates.size() != 1) throw new IllegalStateException("无法从工具清单确定唯一的单字符串映射");
        return candidates.getFirst();
    }

    private static boolean acceptsStringArgument(Map<String, Object> schema, String parameter) {
        return schema != null
                && "object".equals(schema.get("type"))
                && schema.get("properties") instanceof Map<?, ?> properties
                && properties.get(parameter) instanceof Map<?, ?> property
                && "string".equals(property.get("type"))
                && (!schema.containsKey("required")
                        || (schema.get("required") instanceof List<?> required
                                && Set.of(parameter).containsAll(required)));
    }

    private void closeRecorded(McpSyncClient client, String name, List<String> secrets) throws IOException {
        long start = System.nanoTime();
        boolean completed = client.closeGracefully();
        writeArtifact(name + "-close", Map.of("elapsedMs", elapsed(start), "completed", completed), secrets);
    }

    private static long elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    static Map<String, Object> diagnostic(RuntimeException failure) {
        Map<String, Object> diagnostic = new LinkedHashMap<>();
        List<Map<String, Object>> causes = new ArrayList<>();
        for (Throwable cause = failure; cause != null && causes.size() < 8; cause = cause.getCause()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", cause.getClass().getSimpleName());
            item.put("message", cause.getMessage());
            if (cause instanceof McpError mcp && mcp.getJsonRpcError() != null) {
                McpSchema.JSONRPCResponse.JSONRPCError error = mcp.getJsonRpcError();
                item.put("jsonRpcError", error);
                if (error.code() == -32602 && error.data() instanceof String data) {
                    Matcher version = UNSUPPORTED_VERSION.matcher(data);
                    if (version.matches()) diagnostic.put("serverProtocolVersion", version.group(1));
                }
            }
            causes.add(item);
        }
        diagnostic.put("causes", causes);
        return diagnostic;
    }

    void writeArtifact(String name, Object value, List<String> secrets) throws IOException {
        JsonNode tree = JSON.valueToTree(value);
        Files.writeString(
                output.resolve(name + ".json"),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(redacted(tree, secrets)),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
    }

    static JsonNode redacted(JsonNode node, List<String> secrets) {
        if (node instanceof tools.jackson.databind.node.ObjectNode object) {
            tools.jackson.databind.node.ObjectNode safe = JSON.createObjectNode();
            object.properties().forEach(field -> {
                String name = field.getKey();
                if (name.matches(
                        "(?i)authorization|proxy-authorization|cookie|set-cookie|mcp-session-id|api[-_]?key|(?:access[-_]?)?token")) {
                    safe.put(name, "[REDACTED]");
                } else {
                    safe.set(redact(name, secrets), redacted(field.getValue(), secrets));
                }
            });
            return safe;
        } else if (node instanceof tools.jackson.databind.node.ArrayNode array) {
            for (int i = 0; i < array.size(); i++) array.set(i, redacted(array.get(i), secrets));
        } else if (node.isString()) {
            return JSON.valueToTree(redact(node.asString(), secrets));
        }
        return node;
    }

    static String redact(String text, List<String> secrets) {
        for (String secret : secrets) {
            text = text.replace(secret, "[REDACTED]")
                    .replace(URLEncoder.encode(secret, StandardCharsets.UTF_8), "[REDACTED]");
        }
        return FailureLog.redact(text);
    }

    private static String pickDocument(McpSchema.CallToolResult hits) {
        String candidate = null;
        for (JsonNode page : searchPages(hits)) {
            String url = page.path("url").asString("");
            URI uri;
            try {
                uri = https(url, false);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            if ("dev.mysql.com".equals(uri.getHost()) && uri.getPath().startsWith("/doc/")) return url;
            if (candidate == null
                    && DOCUMENT_HOSTS.contains(uri.getHost())
                    && !uri.getPath().isBlank()) {
                candidate = url;
            }
        }
        if (candidate == null) throw new IllegalStateException("搜索结果没有可读取的公开技术文档");
        return candidate;
    }

    static JsonNode searchPages(McpSchema.CallToolResult result) {
        JsonNode payload = toolPayload(result);
        JsonNode status = payload.path("status");
        JsonNode pages = payload.path("pages");
        if (!status.isIntegralNumber() || status.asInt() != 0 || !pages.isArray()) {
            throw new IllegalStateException("WebSearch 供应商业务响应异常");
        }
        return pages;
    }

    static String fetchBody(McpSchema.CallToolResult result) {
        JsonNode payload = toolPayload(result);
        JsonNode status = payload.path("target_status_code");
        JsonNode content = payload.path("content");
        if (!status.isIntegralNumber()
                || status.asInt() != 200
                || !content.isString()
                || content.asString().isBlank()) {
            throw new IllegalStateException("WebFetch 未取得有效正文");
        }
        return content.asString();
    }

    private static JsonNode toolPayload(McpSchema.CallToolResult result) {
        if (Boolean.TRUE.equals(result.isError())
                || result.content().size() != 1
                || !(result.content().getFirst() instanceof McpSchema.TextContent text)) {
            throw new IllegalStateException("MCP 工具响应结构异常");
        }
        return JSON.readTree(text.text());
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("MCP 调用已中断");
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("缺少配置 " + name);
        return value;
    }

    static URI https(String value, boolean service) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("URL 格式无效");
        }
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme())
                || host == null
                || uri.getPort() != -1
                || !host.matches("[a-zA-Z][a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}")
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.getRawQuery() != null
                || (service && !(host.equals("dashscope.aliyuncs.com") || host.endsWith(".maas.aliyuncs.com")))
                || (service && !uri.getPath().endsWith("/mcp"))) {
            throw new IllegalArgumentException("URL 不符合实验约束");
        }
        return uri;
    }

    private static void validateValue(Binding binding, String value, Set<String> allowedPages) {
        if (value.isBlank()
                || value.length() > ("url".equals(binding.parameter()) ? 2048 : 200)
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("工具参数无效");
        }
        if ("url".equals(binding.parameter())) {
            https(value, false);
            if (!allowedPages.contains(value)) throw new IllegalArgumentException("网页不在白名单");
        }
    }

    record Binding(String localName, String parameter, String remoteName, String remoteParameter) {
        Binding {
            if (!("web_search".equals(localName) && "query".equals(parameter))
                    && !("web_fetch".equals(localName) && "url".equals(parameter))) {
                throw new IllegalArgumentException("工具映射无效");
            }
            if (!remoteName.matches("[A-Za-z0-9_.-]{1,128}") || !remoteParameter.matches("[A-Za-z0-9_.-]{1,128}")) {
                throw new IllegalArgumentException("远端工具映射无效");
            }
        }
    }

    static final class Client {
        private final McpSyncClient client;
        private final List<String> secrets;
        private Binding allowedTool;
        private int remaining;

        Client(McpSyncClient client, int budget, List<String> secrets) {
            this.client = client;
            this.secrets = List.copyOf(secrets);
            remaining = budget;
        }

        void initialize(Binding binding) {
            client.initialize();
            allow(binding, client.listTools());
        }

        void allow(Binding binding, McpSchema.ListToolsResult listed) {
            boolean matched = listed.tools().stream()
                    .anyMatch(tool -> tool.name().equals(binding.remoteName())
                            && acceptsStringArgument(tool.inputSchema(), binding.remoteParameter()));
            if (!matched) throw new IllegalStateException("工具清单未发现兼容映射");
            allowedTool = binding;
        }

        ToolCallback callback(Binding binding, Set<String> allowedPages) {
            Set<String> pages = Set.copyOf(allowedPages);
            ToolDefinition definition = ToolDefinition.builder()
                    .name(binding.localName())
                    .description("query".equals(binding.parameter()) ? "搜索公开资料" : "读取已允许的公开文档")
                    .inputSchema(
                            """
                            {"type":"object","properties":{"%s":{"type":"string"}},"required":["%s"],"additionalProperties":false}
                            """
                                    .formatted(binding.parameter(), binding.parameter()))
                    .build();
            return new ToolCallback() {
                @Override
                public ToolDefinition getToolDefinition() {
                    return definition;
                }

                @Override
                public String call(String arguments) {
                    return invoke(binding, pages, arguments);
                }
            };
        }

        private String invoke(Binding binding, Set<String> allowedPages, String arguments) {
            McpSchema.CallToolResult result = callResult(binding, allowedPages, arguments);
            if (Boolean.TRUE.equals(result.isError())) throw new IllegalStateException("MCP 工具返回错误");
            StringBuilder body = new StringBuilder();
            for (McpSchema.Content content : result.content()) {
                if (content instanceof McpSchema.TextContent text)
                    body.append(text.text()).append('\n');
            }
            String clean = redact(body.toString().strip(), secrets);
            if (clean.isBlank()) throw new IllegalStateException("MCP 工具未返回文本");
            int end = clean.offsetByCodePoints(0, Math.min(MAX_RESULT, clean.codePointCount(0, clean.length())));
            return clean.substring(0, end);
        }

        synchronized McpSchema.CallToolResult callResult(Binding binding, Set<String> allowedPages, String arguments) {
            if (!binding.equals(allowedTool)) throw new IllegalArgumentException("MCP 工具不在白名单");
            if (arguments == null || arguments.length() > 4096) throw new IllegalArgumentException("工具参数无效");
            JsonNode input;
            try {
                input = JSON.readTree(arguments);
            } catch (RuntimeException malformed) {
                throw new IllegalArgumentException("工具参数 JSON 无效");
            }
            if (input == null
                    || !input.isObject()
                    || input.size() != 1
                    || !input.path(binding.parameter()).isString()) {
                throw new IllegalArgumentException("工具参数不匹配");
            }
            String value = input.path(binding.parameter()).asString();
            validateValue(binding, value, allowedPages);
            checkInterrupted();
            if (remaining <= 0) throw new IllegalStateException("MCP 调用预算耗尽");

            // 发送前扣减，超时和结果未知的请求均占用预算。
            remaining--;
            McpSchema.CallToolResult result;
            try {
                result = client.callTool(McpSchema.CallToolRequest.builder()
                        .name(binding.remoteName())
                        .arguments(Map.of(binding.remoteParameter(), value))
                        .build());
            } catch (RuntimeException failure) {
                Throwable cause = Exceptions.unwrap(failure);
                if (cause instanceof InterruptedException
                        || Thread.currentThread().isInterrupted()) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("MCP 调用已中断");
                }
                if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                    throw new IllegalStateException("MCP 请求超时");
                }
                throw new IllegalStateException("MCP 请求失败");
            }
            if (result == null) throw new IllegalStateException("MCP 工具未返回结果");
            checkInterrupted();
            return result;
        }
    }

    static String runToolCalling(ChatModel model, List<Message> initial, ToolCallback search, ToolCallback fetch) {
        ToolCallingManager manager = ToolCallingManager.builder()
                .resolutionFallbackEnabled(false)
                .toolExecutionExceptionProcessor(failure -> {
                    throw failure;
                })
                .build();
        List<Message> history = List.copyOf(initial);
        for (ToolCallback stage : List.of(search, fetch)) {
            checkInterrupted();
            Prompt prompt = new Prompt(
                    history,
                    OpenAiChatOptions.builder()
                            .toolCallbacks(List.of(stage))
                            .parallelToolCalls(false)
                            .maxRetries(0)
                            .n(1)
                            .maxTokens(512)
                            .build());
            ChatResponse response = model.call(prompt);
            checkInterrupted();
            List<AssistantMessage.ToolCall> calls =
                    response.getResult().getOutput().getToolCalls();
            if (calls.size() != 1
                    || !stage.getToolDefinition().name().equals(calls.getFirst().name())
                    || !"function".equals(calls.getFirst().type())
                    || calls.getFirst().id() == null
                    || calls.getFirst().id().isBlank()) {
                throw new IllegalStateException("模型返回了非预期工具调用");
            }
            history = manager.executeToolCalls(prompt, response).conversationHistory();
            if (!(history.getLast() instanceof ToolResponseMessage result)
                    || result.getResponses().size() != 1
                    || !calls.getFirst()
                            .id()
                            .equals(result.getResponses().getFirst().id())) {
                throw new IllegalStateException("工具响应 ID 与调用不匹配");
            }
        }
        checkInterrupted();
        ChatResponse answer = model.call(new Prompt(
                history,
                OpenAiChatOptions.builder().maxRetries(0).n(1).maxTokens(512).build()));
        checkInterrupted();
        AssistantMessage output = answer.getResult().getOutput();
        if (!output.getToolCalls().isEmpty()
                || output.getText() == null
                || output.getText().isBlank()) {
            throw new IllegalStateException("回答阶段输出无效");
        }
        return output.getText();
    }
}
