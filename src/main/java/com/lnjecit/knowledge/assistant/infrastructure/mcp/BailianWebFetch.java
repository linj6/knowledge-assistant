package com.lnjecit.knowledge.assistant.infrastructure.mcp;

import com.lnjecit.knowledge.assistant.study.web.PublicWebUrl;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import io.modelcontextprotocol.client.McpSyncClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import tools.jackson.databind.JsonNode;

record BailianWebFetch(McpSyncClient client) implements WebFetchService {
    @Override
    public FetchResult fetch(String url) {
        if (!PublicWebUrl.accepts(url)) {
            throw new WebServiceException(Kind.INVALID_INPUT);
        }
        return BailianWebResponse.invoke(
                client, "web_fetch", Map.of("url", url), payload -> parse(url, payload), result -> null);
    }

    private static FetchResult parse(String url, JsonNode payload) {
        int status = BailianWebResponse.integer(payload.path("target_status_code"));
        if (status < 100 || status > 599) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        if (status != 200) {
            throw new WebServiceException(Kind.TARGET_HTTP, status, null);
        }
        JsonNode body = payload.path("content");
        if (!body.isString() || body.asString().isBlank()) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        String content = body.asString();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > 128 * 1024) {
            throw new WebServiceException(Kind.RESPONSE_TOO_LARGE);
        }
        return new FetchResult(url, content, Instant.now(), status);
    }
}
