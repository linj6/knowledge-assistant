package com.lnjecit.knowledge.assistant.infrastructure.config;

import io.modelcontextprotocol.client.McpSyncClient;

public record ResearchMcpClients(McpSyncClient webSearch, McpSyncClient webFetch) {
    public static final String WEB_SEARCH = "web-search";
    public static final String WEB_FETCH = "web-fetch";
}
