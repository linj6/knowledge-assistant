package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.evaluation.runner.McpSpikeLiveRunner.Binding;
import com.lnjecit.knowledge.assistant.evaluation.runner.McpSpikeLiveRunner.Client;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.mcp.client.common.autoconfigure.McpClientAutoConfiguration;
import org.springframework.ai.mcp.client.common.autoconfigure.McpToolCallbackAutoConfiguration;
import org.springframework.ai.mcp.client.common.autoconfigure.StdioTransportAutoConfiguration;
import org.springframework.ai.mcp.client.common.autoconfigure.annotations.McpClientAnnotationScannerAutoConfiguration;
import org.springframework.ai.mcp.client.httpclient.autoconfigure.SseHttpClientTransportAutoConfiguration;
import org.springframework.ai.mcp.client.httpclient.autoconfigure.StreamableHttpHttpClientTransportAutoConfiguration;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class McpSpikeOfflineTests {
    private static final String MYSQL_PAGE = "https://dev.mysql.com/doc/refman/8.4/en/innodb-transaction-model.html";
    private static final String BODY = "正文样本：InnoDB 结合多版本控制与行锁。";
    private static final String KEY = "fixture-secret";
    private static final String PAGE = "https://example.org/docs";
    private static final String QUERY = "{\"query\":\"public docs\"}";
    private static final Binding SEARCH = new Binding("web_search", "query", "remote_search", "q");
    private static final Binding FETCH = new Binding("web_fetch", "url", "remote_fetch", "target");
    private static final JsonMapper JSON = new JsonMapper();

    /** 仅用回环 Stub 对比 Maven Exec 与独立 JVM 的退出行为。 */
    public static final class ExitProbe {
        public static void main(String[] args) throws Exception {
            try (Stub stub = new Stub("slow")) {
                Client client = stub.client(SEARCH, 1, Duration.ofSeconds(2));
                assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                        .hasMessageContaining("超时");
            }
            System.out.println("MCP_STUB_CLOSED");
        }
    }

    @Test
    void qwenExperimentUsesSearchCandidatesAndInjectsFetchedBody(@TempDir Path output) throws Exception {
        try (Stub search = new Stub("qwen-search");
                Stub fetch = new Stub("qwen-fetch")) {
            ChatModel model = mock(ChatModel.class);
            when(model.call(any(Prompt.class)))
                    .thenReturn(withUsage(tool("search-id", "searchWeb", QUERY)))
                    .thenAnswer(call -> {
                        Prompt prompt = call.getArgument(0);
                        ToolResponseMessage response =
                                (ToolResponseMessage) prompt.getInstructions().getLast();
                        assertThat(response.getResponses().getFirst().responseData())
                                .contains(MYSQL_PAGE);
                        return withUsage(
                                tool("fetch-id", "fetchWebPage", JSON.writeValueAsString(Map.of("url", MYSQL_PAGE))));
                    })
                    .thenAnswer(call -> {
                        Prompt prompt = call.getArgument(0);
                        ToolResponseMessage response =
                                (ToolResponseMessage) prompt.getInstructions().getLast();
                        assertThat(response.getResponses().getFirst().id()).isEqualTo("fetch-id");
                        assertThat(response.getResponses().getFirst().responseData())
                                .contains(MYSQL_PAGE, BODY);
                        return withUsage(
                                new ChatResponse(List.of(new Generation(new AssistantMessage("来源 " + MYSQL_PAGE)))));
                    });
            new McpSpikeQwenRun(new McpSpikeLiveRunner(output), List.of(KEY))
                    .execute(
                            model,
                            search.client(SEARCH, 1, Duration.ofSeconds(3)),
                            SEARCH,
                            fetch.client(FETCH, 1, Duration.ofSeconds(3)),
                            FETCH);
            assertThat(search.arguments).containsExactly("public docs");
            assertThat(fetch.arguments).containsExactly(MYSQL_PAGE);
            assertThat(Files.readString(output.resolve("chat-3-attempt.json"))).contains(BODY);
            org.mockito.ArgumentCaptor<Prompt> prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
            org.mockito.Mockito.verify(model, org.mockito.Mockito.times(3)).call(prompts.capture());
            assertThat(prompts.getAllValues()).allSatisfy(prompt -> {
                org.springframework.ai.openai.OpenAiChatOptions options =
                        (org.springframework.ai.openai.OpenAiChatOptions) prompt.getOptions();
                assertThat(options.getModel()).isEqualTo("qwen-plus");
                assertThat(options.getExtraBody()).containsEntry("enable_thinking", false);
                assertThat(options.getMaxRetries()).isZero();
            });
            assertThat(JSON.readTree(Files.readString(output.resolve("answer.json")))
                            .path("chatCalls")
                            .asInt())
                    .isEqualTo(3);
        }
    }

    private static ChatResponse withUsage(ChatResponse response) {
        return new ChatResponse(
                response.getResults(),
                ChatResponseMetadata.builder().usage(new DefaultUsage(100, 20)).build());
    }

    @Test
    void legacySearchAndDefaultFetchSendMatchingProtocolHeadersAndBodies() throws Exception {
        try (Stub search = new Stub("unsupported-version");
                Stub fetch = new Stub("ok")) {
            McpSpikeConfiguration.Connection endpoint = search.connection();
            Map<String, McpSpikeConfiguration.Connection> connections = Map.of(
                    McpSpikeConfiguration.SEARCH,
                    new McpSpikeConfiguration.Connection(endpoint.endpoint(), KEY, true),
                    McpSpikeConfiguration.FETCH,
                    fetch.connection());
            try (AnnotationConfigApplicationContext context =
                    McpSpikeConfiguration.open(connections, Duration.ofSeconds(3))) {
                io.modelcontextprotocol.client.McpSyncClient searchClient =
                        McpSpikeConfiguration.client(context, McpSpikeConfiguration.SEARCH);
                io.modelcontextprotocol.client.McpSyncClient fetchClient =
                        McpSpikeConfiguration.client(context, McpSpikeConfiguration.FETCH);
                assertThat(searchClient.initialize().protocolVersion()).isEqualTo("2024-11-05");
                assertThat(fetchClient.initialize().protocolVersion()).isEqualTo("2025-03-26");
                assertThat(search.protocolRequests).containsExactly("2024-11-05");
                assertThat(search.protocolHeaders).containsExactly("2024-11-05");
                assertThat(fetch.protocolRequests).containsExactly("2025-11-25");
                assertThat(fetch.protocolHeaders).containsExactly("2025-11-25");
                assertThat(McpSpikeLiveRunner.selectBinding(searchClient.listTools(), "web_search", "query"))
                        .isEqualTo(SEARCH);
                assertThat(McpSpikeLiveRunner.selectBinding(fetchClient.listTools(), "web_fetch", "url"))
                        .isEqualTo(FETCH);
            }
            assertThat(search.closed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(fetch.closed.await(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void unsupportedVersionRetainsProtocolAndRedactsErrorData() throws Exception {
        try (Stub stub = new Stub("unsupported-version")) {
            stub.context = McpSpikeConfiguration.open(
                    Map.of(McpSpikeConfiguration.SEARCH, stub.connection()), Duration.ofSeconds(3));
            assertThatThrownBy(() -> McpSpikeConfiguration.client(stub.context, McpSpikeConfiguration.SEARCH)
                            .initialize())
                    .isInstanceOfSatisfying(RuntimeException.class, failure -> {
                        Map<String, Object> diagnostic = McpSpikeLiveRunner.diagnostic(failure);
                        assertThat(diagnostic).containsEntry("serverProtocolVersion", "2024-11-05");
                        JsonNode tree = JSON.valueToTree(diagnostic);
                        JsonNode error = tree.path("causes").path(1).path("jsonRpcError");
                        assertThat(error.path("code").asInt()).isEqualTo(-32602);
                        assertThat(error.path("message").asString()).isEqualTo("Unsupported protocol version");
                        assertThat(error.path("data").asString()).endsWith("2024-11-05");
                        assertThat(tree.path("causes").path(0).path("type").asString())
                                .isEqualTo("RuntimeException");
                    });
            assertThat(stub.protocolRequests).containsExactly(McpSpikeConfiguration.requestedProtocolVersion());
            assertThat(stub.methods).doesNotContain("notifications/initialized", "tools/list", "tools/call");
        }
        JsonNode sensitive = JSON.valueToTree(Map.of(
                "authorization",
                "opaque",
                "nested",
                Map.of("mcp-session-id", "private-session", "text", "echo " + KEY)));
        assertThat(JSON.writeValueAsString(McpSpikeLiveRunner.redacted(sensitive, List.of(KEY))))
                .contains("[REDACTED]")
                .doesNotContain("opaque", "private-session", KEY);
    }

    @Test
    void disabledContextNeedsNoCredentials() {
        try (AnnotationConfigApplicationContext context = McpSpikeConfiguration.open(Map.of(), Duration.ofSeconds(3))) {
            assertThat(context.containsBean("mcpSyncClients")).isFalse();
            assertThat(context.containsBean("streamableHttpHttpClientTransports"))
                    .isFalse();
            assertThat(context.getBeansOfType(ToolCallbackProvider.class)).isEmpty();
        }
    }

    @Test
    void applicationDefaultsDisableStarterEvenWithConfiguredEndpoint() throws IOException {
        List<PropertySource<?>> defaults =
                new YamlPropertySourceLoader().load("application-defaults", new ClassPathResource("application.yml"));
        new ApplicationContextRunner()
                .withInitializer(
                        context -> defaults.forEach(context.getEnvironment().getPropertySources()::addLast))
                .withConfiguration(AutoConfigurations.of(
                        McpClientAutoConfiguration.class,
                        McpToolCallbackAutoConfiguration.class,
                        StdioTransportAutoConfiguration.class,
                        McpClientAnnotationScannerAutoConfiguration.class,
                        SseHttpClientTransportAutoConfiguration.class,
                        StreamableHttpHttpClientTransportAutoConfiguration.class))
                .withPropertyValues("spring.ai.mcp.client.streamable-http.connections.unused.url=http://127.0.0.1:1")
                .run(context -> assertThat(context)
                        .hasNotFailed()
                        .doesNotHaveBean(McpClientAutoConfiguration.class)
                        .doesNotHaveBean(McpToolCallbackAutoConfiguration.class)
                        .doesNotHaveBean(StdioTransportAutoConfiguration.class)
                        .doesNotHaveBean(McpClientAnnotationScannerAutoConfiguration.class)
                        .doesNotHaveBean(SseHttpClientTransportAutoConfiguration.class)
                        .doesNotHaveBean(StreamableHttpHttpClientTransportAutoConfiguration.class)
                        .doesNotHaveBean("mcpSyncClients"));
    }

    @Test
    void namedClientsInitializeOnDemandAndKeepCredentialsSeparate() throws Exception {
        try (Stub search = new Stub("ok", "search-fixture");
                Stub fetch = new Stub("ok", "fetch-fixture")) {
            Map<String, McpSpikeConfiguration.Connection> connections = Map.of(
                    McpSpikeConfiguration.SEARCH, search.connection(),
                    McpSpikeConfiguration.FETCH, fetch.connection());
            try (AnnotationConfigApplicationContext context =
                    McpSpikeConfiguration.open(connections, Duration.ofSeconds(3))) {
                assertThat(context.getBeansOfType(ToolCallbackProvider.class)).isEmpty();
                Client searchClient =
                        new Client(McpSpikeConfiguration.client(context, McpSpikeConfiguration.SEARCH), 2, List.of());
                Client fetchClient =
                        new Client(McpSpikeConfiguration.client(context, McpSpikeConfiguration.FETCH), 1, List.of());
                assertThat(search.methods).isEmpty();
                assertThat(fetch.methods).isEmpty();

                searchClient.initialize(SEARCH);
                ToolCallback searchTool = searchClient.callback(SEARCH, Set.of());
                assertThat(searchTool.call(QUERY)).isEqualTo("ok");
                assertThat(searchTool.call(QUERY)).isEqualTo("ok");
                assertThat(search.methods)
                        .filteredOn(method -> !"GET".equals(method))
                        .containsExactly(
                                "initialize", "notifications/initialized", "tools/list", "tools/call", "tools/call");
                assertThat(fetch.methods).isEmpty();

                fetchClient.initialize(FETCH);
                assertThat(fetchClient.callback(FETCH, Set.of(PAGE)).call("{\"url\":\"" + PAGE + "\"}"))
                        .isEqualTo("ok");
                assertThat(fetch.methods)
                        .filteredOn(method -> !"GET".equals(method))
                        .containsExactly("initialize", "notifications/initialized", "tools/list", "tools/call");
                assertThat(search.arguments).containsExactly("public docs", "public docs");
                assertThat(fetch.arguments).containsExactly(PAGE);
            }
            assertThat(search.closed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(fetch.closed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(search.validHeaders).isTrue();
            assertThat(fetch.validHeaders).isTrue();
        }
    }

    @Test
    void directProtocolMapsArgumentsAndClosesSession() throws Exception {
        try (Stub stub = new Stub("text")) {
            Client client = stub.client(SEARCH, 1, Duration.ofSeconds(3));
            String output = client.callback(SEARCH, Set.of()).call(QUERY);
            assertThat(output).hasSize(8000).startsWith("[REDACTED] ");
            assertThat(stub.arguments).containsExactly("public docs");
            assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                    .hasMessageContaining("预算");
            assertThat(stub.methods)
                    .containsSubsequence("initialize", "notifications/initialized", "tools/list", "tools/call");
            stub.context.close();
            assertThat(stub.closed.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(stub.validHeaders).isTrue();
        }
    }

    @Test
    void rejectsInvalidArgumentsAndToolsBeforeSpendingBudget() throws Exception {
        try (Stub stub = new Stub("ok")) {
            Client client = stub.client(FETCH, 1, Duration.ofSeconds(3));
            ToolCallback fetch = client.callback(FETCH, Set.of(PAGE));
            for (String input : List.of(
                    "{}",
                    "{\"url\":1}",
                    "{\"url\":\"https://example.org/other\"}",
                    "{\"url\":\"https://127.0.0.1\"}",
                    "{\"url\":\"https://u:p@example.org/docs\"}",
                    "{\"url\":\"https://example.org/docs\",\"url\":\"https://example.org/docs\"}",
                    "{\"url\":\"https://example.org/docs\"} {}")) {
                assertThatThrownBy(() -> fetch.call(input)).isInstanceOf(IllegalArgumentException.class);
            }
            assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                    .hasMessageContaining("白名单");
            assertThat(stub.arguments).isEmpty();
            assertThat(fetch.call("{\"url\":\"" + PAGE + "\"}")).isEqualTo("ok");
            assertThat(stub.arguments).containsExactly(PAGE);
        }
    }

    @Test
    void providerFailuresAreRedactedAndConsumeBudget() throws Exception {
        for (String mode : List.of("tool-error", "rpc-error", "401", "429")) {
            try (Stub stub = new Stub(mode)) {
                Client client = stub.client(SEARCH, 1, Duration.ofSeconds(3));
                ToolCallback callback = client.callback(SEARCH, Set.of());
                assertThatThrownBy(() -> callback.call(QUERY))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("MCP")
                        .hasMessageNotContaining(KEY);
                assertThatThrownBy(() -> callback.call(QUERY)).hasMessageContaining("预算");
                assertThat(stub.arguments).containsExactly("public docs");
            }
        }
    }

    @Test
    void vendorBusinessFailuresRejectApparentEvidenceAndConsumeBudget() throws Exception {
        try (Stub search = new Stub("search-business-error");
                Stub fetch = new Stub("fetch-business-error")) {
            Client searchClient = search.client(SEARCH, 1, Duration.ofSeconds(3));
            Client fetchClient = fetch.client(FETCH, 1, Duration.ofSeconds(3));
            String page = JSON.writeValueAsString(Map.of("url", MYSQL_PAGE));
            assertThatThrownBy(() -> McpSpikeQwenRun.officialCandidates(
                            searchClient.callResult(SEARCH, Set.of(), QUERY), List.of(KEY)))
                    .hasMessageContaining("业务响应异常");
            assertThatThrownBy(() -> McpSpikeQwenRun.pageForModel(
                            fetchClient.callResult(FETCH, Set.of(MYSQL_PAGE), page), MYSQL_PAGE, List.of(KEY)))
                    .hasMessageContaining("未取得有效正文");
            assertThatThrownBy(() -> searchClient.callResult(SEARCH, Set.of(), QUERY))
                    .hasMessageContaining("预算");
            assertThatThrownBy(() -> fetchClient.callResult(FETCH, Set.of(MYSQL_PAGE), page))
                    .hasMessageContaining("预算");
            assertThat(search.arguments).containsExactly("public docs");
            assertThat(fetch.arguments).containsExactly(MYSQL_PAGE);
        }
    }

    @Test
    void timeoutAndInterruptAbortLocalWaitWithoutRepeatingRequest() throws Exception {
        try (Stub stub = new Stub("slow")) {
            Client client = stub.client(SEARCH, 1, Duration.ofMillis(700));
            assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                    .hasMessageContaining("超时");
            assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                    .hasMessageContaining("预算");
            assertThat(stub.arguments).containsExactly("public docs");
        }
        try (Stub stub = new Stub("slow")) {
            Client client = stub.client(SEARCH, 1, Duration.ofSeconds(5));
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread worker = Thread.ofVirtual().start(() -> {
                try {
                    client.callback(SEARCH, Set.of()).call(QUERY);
                } catch (IllegalStateException failure) {
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            try {
                assertThat(stub.callArrived.await(3, TimeUnit.SECONDS)).isTrue();
                worker.interrupt();
                assertThat(worker.join(Duration.ofSeconds(2))).isTrue();
                assertThat(interrupted).isTrue();
                assertThatThrownBy(() -> client.callback(SEARCH, Set.of()).call(QUERY))
                        .hasMessageContaining("预算");
                assertThat(stub.arguments).containsExactly("public docs");
            } finally {
                worker.interrupt();
                stub.release.countDown();
            }
        }
    }

    @Test
    void cancellationAfterModelReturnsFetchCallPreventsDispatch() throws Exception {
        try (Stub search = new Stub("ok");
                Stub fetch = new Stub("ok")) {
            Client searchClient = search.client(SEARCH, 1, Duration.ofSeconds(3));
            Client fetchClient = fetch.client(FETCH, 1, Duration.ofSeconds(3));
            ChatModel model = mock(ChatModel.class);
            when(model.call(any(Prompt.class)))
                    .thenReturn(tool("search-id", "web_search", QUERY))
                    .thenAnswer(call -> {
                        Thread.currentThread().interrupt();
                        return tool("fetch-id", "web_fetch", JSON.writeValueAsString(Map.of("url", PAGE)));
                    });
            try {
                assertThatThrownBy(() -> McpSpikeLiveRunner.runToolCalling(
                                model,
                                List.of(new UserMessage("读取公开资料")),
                                searchClient.callback(SEARCH, Set.of()),
                                fetchClient.callback(FETCH, Set.of(PAGE))))
                        .hasMessageContaining("已中断");
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
            org.mockito.Mockito.verify(model, org.mockito.Mockito.times(2)).call(any(Prompt.class));
            assertThat(search.arguments).containsExactly("public docs");
            assertThat(fetch.arguments).isEmpty();
        }
    }

    @Test
    void mockModelContinuesSearchFetchAndAnswerMessages() throws Exception {
        try (Stub search = new Stub("ok");
                Stub fetch = new Stub("ok")) {
            Client searchClient = search.client(SEARCH, 1, Duration.ofSeconds(3));
            Client fetchClient = fetch.client(FETCH, 1, Duration.ofSeconds(3));
            ChatModel model = mock(ChatModel.class);
            when(model.call(any(Prompt.class)))
                    .thenAnswer(call -> {
                        assertThat(call.<Prompt>getArgument(0).getInstructions())
                                .hasSize(1);
                        return tool("search-1", "web_search", QUERY);
                    })
                    .thenAnswer(call -> {
                        assertHistory(call.getArgument(0), 3, "search-1", "web_search");
                        return tool("fetch-1", "web_fetch", "{\"url\":\"" + PAGE + "\"}");
                    })
                    .thenAnswer(call -> {
                        assertHistory(call.getArgument(0), 5, "fetch-1", "web_fetch");
                        return new ChatResponse(List.of(new Generation(new AssistantMessage("公开资料摘要"))));
                    });
            assertThat(McpSpikeLiveRunner.runToolCalling(
                            model,
                            List.of(new UserMessage("读取公开资料")),
                            searchClient.callback(SEARCH, Set.of()),
                            fetchClient.callback(FETCH, Set.of(PAGE))))
                    .isEqualTo("公开资料摘要");
            assertThat(search.arguments).containsExactly("public docs");
            assertThat(fetch.arguments).containsExactly(PAGE);
        }
    }

    @Test
    void rejectsRemoteNameOrWrongStageBeforeSending() throws Exception {
        try (Stub stub = new Stub("ok")) {
            Client client = stub.client(SEARCH, 1, Duration.ofSeconds(3));
            for (String invalidName : List.of("remote_search", "web_fetch")) {
                ChatModel model = mock(ChatModel.class);
                when(model.call(any(Prompt.class))).thenReturn(tool("id", invalidName, QUERY));
                assertThatThrownBy(() -> McpSpikeLiveRunner.runToolCalling(
                                model,
                                List.of(new UserMessage("搜索")),
                                client.callback(SEARCH, Set.of()),
                                client.callback(FETCH, Set.of(PAGE))))
                        .hasMessageContaining("非预期");
            }
            assertThat(stub.arguments).isEmpty();
        }
    }

    @Test
    void entryRequiresExplicitAuthorization() {
        assertThatThrownBy(() -> McpSpikeLiveRunner.main(new String[0]))
                .hasMessage("AUTHORIZATION_REQUIRED: --authorize-online-cost");
        assertThatThrownBy(() -> McpSpikeLiveRunner.main(
                        new String[] {"--authorize-online-cost", "--output=.local/evaluation/spike-01b-05"}))
                .hasMessage("INVALID_MCP_RUNNER_OUTPUT");
    }

    private static ChatResponse tool(String id, String name, String arguments) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, arguments)))
                .build())));
    }

    private static void assertHistory(Prompt prompt, int size, String id, String name) {
        assertThat(prompt.getInstructions()).hasSize(size);
        assertThat(prompt.getInstructions().get(size - 2)).isInstanceOf(AssistantMessage.class);
        ToolResponseMessage result =
                (ToolResponseMessage) prompt.getInstructions().getLast();
        assertThat(result.getResponses()).singleElement().satisfies(response -> {
            assertThat(response.id()).isEqualTo(id);
            assertThat(response.name()).isEqualTo(name);
            assertThat(response.responseData()).isEqualTo("ok");
        });
    }

    private static final class Stub implements AutoCloseable {
        private final HttpServer server;
        private final java.util.concurrent.ExecutorService executor =
                java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        private final String mode;
        private final String key;
        private final CountDownLatch closed = new CountDownLatch(1);
        private AnnotationConfigApplicationContext context;
        private final List<String> methods = new CopyOnWriteArrayList<>();
        private final List<String> protocolRequests = new CopyOnWriteArrayList<>();
        private final List<String> protocolHeaders = new CopyOnWriteArrayList<>();
        private final List<String> arguments = new CopyOnWriteArrayList<>();
        private final AtomicBoolean validHeaders = new AtomicBoolean(true);
        private final CountDownLatch callArrived = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        Stub(String mode) throws IOException {
            this(mode, KEY);
        }

        Stub(String mode, String key) throws IOException {
            this.mode = mode;
            this.key = key;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/mcp", this::handle);
            server.setExecutor(executor);
            server.start();
        }

        McpSpikeConfiguration.Connection connection() {
            return new McpSpikeConfiguration.Connection(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp"), key);
        }

        Client client(Binding binding, int budget, Duration timeout) {
            String name = binding == SEARCH ? McpSpikeConfiguration.SEARCH : McpSpikeConfiguration.FETCH;
            context = McpSpikeConfiguration.open(Map.of(name, connection()), timeout);
            Client result = new Client(McpSpikeConfiguration.client(context, name), budget, List.of(key));
            result.initialize(binding);
            return result;
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                JsonNode request = "POST".equals(exchange.getRequestMethod())
                        ? JSON.readTree(exchange.getRequestBody())
                        : JSON.createObjectNode();
                String method = request.path("method").asString(exchange.getRequestMethod());
                methods.add(method);
                if (!("Bearer " + key).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        || (!"initialize".equals(method)
                                && !"fixture-session"
                                        .equals(exchange.getRequestHeaders().getFirst("Mcp-Session-Id")))) {
                    validHeaders.set(false);
                }
                switch (method) {
                    case "initialize" -> {
                        protocolHeaders.add(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"));
                        protocolRequests.add(
                                request.path("params").path("protocolVersion").asString());
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "fixture-session");
                        reply(
                                exchange,
                                request,
                                "result",
                                """
                                {"protocolVersion":"%s","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}
                                """
                                        .formatted("unsupported-version".equals(mode) ? "2024-11-05" : "2025-03-26"));
                    }
                    case "notifications/initialized" -> exchange.sendResponseHeaders(202, -1);
                    case "DELETE" -> {
                        exchange.sendResponseHeaders(202, -1);
                        closed.countDown();
                    }
                    case "tools/list" -> reply(
                            exchange,
                            request,
                            "result",
                            """
                            {"tools":[
                            {"name":"remote_search","inputSchema":{"type":"object","properties":{"q":{"type":"string"}},"required":["q"]}},
                            {"name":"remote_fetch","inputSchema":{"type":"object","properties":{"target":{"type":"string"}},"required":["target"]}}
                            ]}
                            """);
                    case "tools/call" -> call(exchange, request);
                    default -> exchange.sendResponseHeaders(405, -1);
                }
            }
        }

        private void call(HttpExchange exchange, JsonNode request) throws IOException {
            JsonNode params = request.path("params");
            String expectedArg = "remote_search".equals(params.path("name").asString()) ? "q" : "target";
            arguments.add(params.path("arguments").path(expectedArg).asString());
            callArrived.countDown();
            switch (mode) {
                case "slow" -> {
                    try {
                        release.await(8, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                case "rpc-error" -> reply(
                        exchange,
                        request,
                        "error",
                        JSON.writeValueAsString(java.util.Map.of("code", -32603, "message", "Bearer " + KEY)));
                case "401", "429" -> exchange.sendResponseHeaders(Integer.parseInt(mode), -1);
                case "tool-error" -> reply(
                        exchange,
                        request,
                        "result",
                        "{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"" + KEY + "\"}]}");
                default -> {
                    String result =
                            switch (mode) {
                                case "text" -> KEY + " " + "x".repeat(9000);
                                case "qwen-search", "search-business-error" -> JSON.writeValueAsString(Map.of(
                                        "status",
                                        "qwen-search".equals(mode) ? 0 : 500,
                                        "pages",
                                        List.of(Map.of(
                                                "url",
                                                MYSQL_PAGE,
                                                "title",
                                                "InnoDB Transaction Model",
                                                "snippet",
                                                "摘要"))));
                                case "qwen-fetch" -> JSON.writeValueAsString(
                                        Map.of("target_status_code", 200, "content", BODY));
                                case "fetch-business-error" -> JSON.writeValueAsString(
                                        Map.of("target_status_code", 403, "content", BODY));
                                default -> "ok";
                            };
                    reply(
                            exchange,
                            request,
                            "result",
                            "{\"content\":[{\"type\":\"text\",\"text\":" + JSON.writeValueAsString(result) + "}]}");
                }
            }
        }

        private static void reply(HttpExchange exchange, JsonNode request, String field, String payload)
                throws IOException {
            byte[] bytes = ("{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"" + field + "\":" + payload + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        @Override
        public void close() throws InterruptedException {
            release.countDown();
            try {
                if (context != null) {
                    context.close();
                    // Starter 异步发送 DELETE，Stub 先接收关闭请求再停止监听。
                    if (methods.contains("initialize")) {
                        assertThat(closed.await(3, TimeUnit.SECONDS)).isTrue();
                    }
                }
            } finally {
                server.stop(0);
                executor.shutdownNow();
            }
        }
    }
}
