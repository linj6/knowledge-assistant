package com.lnjecit.knowledge.assistant.infrastructure.config;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpClientCommonProperties;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties.ConnectionParameters;
import org.springframework.ai.mcp.customizer.McpClientCustomizer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "spring.ai.mcp.client", name = "enabled", havingValue = "true")
public class ResearchMcpConfiguration {
    private static final List<String> CONNECTIONS =
            List.of(ResearchMcpClients.WEB_SEARCH, ResearchMcpClients.WEB_FETCH);

    @Bean
    McpClientCustomizer<HttpClientStreamableHttpTransport.Builder> researchMcpTransportCustomizer(
            McpStreamableHttpClientProperties properties, McpClientCommonProperties common, Environment environment) {
        Duration connectTimeout = timeout(environment, "assistant.mcp.connect-timeout");
        Map<String, String> tokens = Map.of(
                ResearchMcpClients.WEB_SEARCH, token(properties, environment, ResearchMcpClients.WEB_SEARCH),
                ResearchMcpClients.WEB_FETCH, token(properties, environment, ResearchMcpClients.WEB_FETCH));
        requirePositive(connectTimeout, "assistant.mcp.connect-timeout");
        requirePositive(common.getRequestTimeout(), "spring.ai.mcp.client.request-timeout");
        return (name, builder) -> {
            String token = tokens.get(name);
            if (token != null) {
                // 兼容百炼的协议版本仅应用于这两个连接。
                builder.supportedProtocolVersions(List.of("2024-11-05"))
                        .connectTimeout(connectTimeout)
                        .openConnectionOnStartup(false)
                        .resumableStreams(false)
                        .maxResponseSize(256 * 1024)
                        .addHttpRequestCustomizer((request, method, uri, body, context) -> request.timeout(
                                        common.getRequestTimeout().multipliedBy(2))
                                .setHeader("Authorization", "Bearer " + token));
            }
        };
    }

    @Bean
    McpClientCustomizer<McpClient.SyncSpec> researchMcpSyncCustomizer(Environment environment) {
        Duration initializationTimeout = timeout(environment, "assistant.mcp.initialization-timeout");
        requirePositive(initializationTimeout, "assistant.mcp.initialization-timeout");
        // 请求时限由 Starter 的原生属性设置。
        return (name, spec) -> {
            if (CONNECTIONS.contains(name)) {
                spec.initializationTimeout(initializationTimeout);
            }
        };
    }

    @Bean
    ResearchMcpClients researchMcpClients(@Qualifier("mcpSyncClients") List<McpSyncClient> clients) {
        // Starter 使用连接名作为 title，容器负责关闭原始客户端。
        return new ResearchMcpClients(
                namedClient(clients, ResearchMcpClients.WEB_SEARCH),
                namedClient(clients, ResearchMcpClients.WEB_FETCH));
    }

    private static McpSyncClient namedClient(List<McpSyncClient> clients, String name) {
        List<McpSyncClient> matches = clients.stream()
                .filter(client -> name.equals(client.getClientInfo().title()))
                .toList();
        if (matches.size() != 1) {
            throw new IllegalStateException("MCP 连接缺失或重复 [" + name + "]");
        }
        return matches.getFirst();
    }

    private static String token(McpStreamableHttpClientProperties properties, Environment environment, String name) {
        ConnectionParameters connection = properties.getConnections().get(name);
        if (connection == null || !validAddress(connection)) {
            throw new IllegalStateException("MCP 连接需要有效的 HTTP(S) 地址及端点 [" + name + "]");
        }
        String token = Binder.get(environment)
                .bind("assistant.mcp." + name + ".token", String.class)
                .orElse("");
        if (token.isBlank() || token.chars().anyMatch(character -> character <= 32 || character >= 127)) {
            throw new IllegalStateException("MCP 连接需要有效的 Bearer 凭据 [" + name + "]");
        }
        return token;
    }

    private static boolean validAddress(ConnectionParameters connection) {
        try {
            URI base = URI.create(connection.url() == null ? "" : connection.url());
            String endpoint = connection.endpoint();
            URI path = URI.create(endpoint == null ? "/mcp" : endpoint);
            return ("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                    && base.getHost() != null
                    && !base.getRawAuthority().endsWith(":")
                    && base.getPort() != 0
                    && base.getPort() <= 65535
                    && base.getRawUserInfo() == null
                    && (base.getRawPath().isEmpty() || "/".equals(base.getRawPath()))
                    && base.getRawQuery() == null
                    && base.getRawFragment() == null
                    && path.getRawAuthority() == null
                    && !path.isAbsolute()
                    && path.getRawPath().startsWith("/")
                    && path.getRawFragment() == null;
        } catch (IllegalArgumentException invalid) {
            // 地址可能包含敏感参数，仅报告连接名。
            return false;
        }
    }

    private static Duration timeout(Environment environment, String property) {
        return Binder.get(environment).bind(property, Duration.class).orElse(Duration.ofSeconds(15));
    }

    private static void requirePositive(Duration duration, String property) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalStateException(property + " 必须大于零");
        }
    }
}
