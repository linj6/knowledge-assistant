package com.lnjecit.knowledge.assistant.evaluation.runner;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.mcp.client.common.autoconfigure.McpClientAutoConfiguration;
import org.springframework.ai.mcp.client.common.autoconfigure.McpToolCallbackAutoConfiguration;
import org.springframework.ai.mcp.client.httpclient.autoconfigure.StreamableHttpHttpClientTransportAutoConfiguration;
import org.springframework.ai.mcp.customizer.McpClientCustomizer;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

/** 只装配实验所需的 MCP 自动配置，连接及凭据由调用方显式提供。 */
@Configuration(proxyBeanMethods = false)
@ImportAutoConfiguration({
    StreamableHttpHttpClientTransportAutoConfiguration.class,
    McpClientAutoConfiguration.class,
    McpToolCallbackAutoConfiguration.class
})
class McpSpikeConfiguration {
    static final String SEARCH = "web-search";
    static final String FETCH = "web-fetch";
    static final String LEGACY_PROTOCOL = "2024-11-05";
    private static final String PREFIX = "spring.ai.mcp.client.";

    record Connection(URI endpoint, String key, boolean legacyProtocol) {
        Connection(URI endpoint, String key) {
            this(endpoint, key, false);
        }

        String requestedProtocolVersion() {
            // 未显式配置时由 SDK 2.1.0 选择其默认最新版本。
            return legacyProtocol ? LEGACY_PROTOCOL : McpSpikeConfiguration.requestedProtocolVersion();
        }
    }

    record Settings(Map<String, Connection> connections, Duration timeout) {}

    static String requestedProtocolVersion() {
        return "2025-11-25";
    }

    static AnnotationConfigApplicationContext open(Map<String, Connection> connections, Duration timeout) {
        Settings settings = new Settings(Map.copyOf(connections), timeout);
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(PREFIX + "enabled", !connections.isEmpty());
        properties.put(PREFIX + "type", "SYNC");
        properties.put(PREFIX + "initialized", false);
        properties.put(PREFIX + "toolcallback.enabled", false);
        properties.put(PREFIX + "annotation-scanner.enabled", false);
        settings.connections().forEach((name, connection) -> {
            URI endpoint = connection.endpoint();
            String prefix = PREFIX + "streamable-http.connections." + name + ".";
            properties.put(prefix + "url", endpoint.getScheme() + "://" + endpoint.getRawAuthority());
            properties.put(prefix + "endpoint", endpoint.getRawPath());
        });
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        // 避免系统属性或环境变量向独立实验上下文注入额外连接。
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("mcp-spike", properties));
        context.registerBean(Settings.class, () -> settings);
        context.register(McpSpikeConfiguration.class);
        try {
            context.refresh();
            return context;
        } catch (RuntimeException failure) {
            context.close();
            throw failure;
        }
    }

    static McpSyncClient client(AnnotationConfigApplicationContext context, String name) {
        // Starter 将连接名写入客户端 title，按名称查找，避免依赖列表顺序。
        List<?> clients = context.getBean("mcpSyncClients", List.class);
        List<McpSyncClient> matches = clients.stream()
                .map(McpSyncClient.class::cast)
                .filter(client -> name.equals(client.getClientInfo().title()))
                .toList();
        if (matches.size() != 1) throw new IllegalStateException("MCP 连接配置不唯一或缺失");
        return matches.getFirst();
    }

    @Bean
    McpClientCustomizer<HttpClientStreamableHttpTransport.Builder> spikeTransportCustomizer(Settings settings) {
        return (name, builder) -> {
            Connection connection = settings.connections().get(name);
            if (connection == null
                    || connection.key() == null
                    || connection.key().isBlank()) {
                throw new IllegalStateException("MCP 连接缺少认证配置");
            }
            if (connection.legacyProtocol()) {
                builder.supportedProtocolVersions(List.of(LEGACY_PROTOCOL));
            }
            builder.connectTimeout(settings.timeout())
                    .openConnectionOnStartup(false)
                    .resumableStreams(false)
                    .maxResponseSize(256 * 1024)
                    .addHttpRequestCustomizer((request, method, uri, body, transportContext) -> request.timeout(
                                    settings.timeout().multipliedBy(2))
                            .setHeader("Authorization", "Bearer " + connection.key()));
        };
    }

    @Bean
    McpClientCustomizer<McpClient.SyncSpec> spikeClientCustomizer(Settings settings) {
        return (name, spec) -> spec.requestTimeout(settings.timeout()).initializationTimeout(settings.timeout());
    }
}
