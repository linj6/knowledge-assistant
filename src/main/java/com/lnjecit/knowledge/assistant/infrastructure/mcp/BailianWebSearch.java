package com.lnjecit.knowledge.assistant.infrastructure.mcp;

import com.lnjecit.knowledge.assistant.study.web.PublicWebUrl;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import io.modelcontextprotocol.client.McpSyncClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

record BailianWebSearch(McpSyncClient client) implements WebSearchService {
    @Override
    public SearchResult search(String query, int count) {
        if (query == null || query.isBlank() || query.length() > 500 || count < 1 || count > 10) {
            throw new WebServiceException(Kind.INVALID_INPUT);
        }
        return BailianWebResponse.invoke(
                client,
                "bailian_web_search",
                Map.of("query", query, "count", count),
                payload -> parse(payload, count),
                SearchResult::requestId);
    }

    private static SearchResult parse(JsonNode payload, int count) {
        int status = BailianWebResponse.integer(payload.path("status"));
        if (status != 0) {
            throw new WebServiceException(Kind.PROVIDER_ERROR, status, null);
        }
        JsonNode pages = payload.path("pages");
        if (!pages.isArray()) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }

        // 保留供应商排序，跳过不符合公开 HTTPS 边界的候选。
        List<Candidate> candidates = new ArrayList<>();
        for (JsonNode page : pages) {
            if (!page.isObject()) {
                throw new WebServiceException(Kind.INVALID_RESPONSE);
            }
            String title = optionalText(page.path("title"), 300);
            String snippet = optionalText(page.path("snippet"), 1000);
            JsonNode url = page.path("url");
            if (!url.isString() || url.asString().isBlank()) {
                throw new WebServiceException(Kind.INVALID_RESPONSE);
            }
            if (candidates.size() < count && PublicWebUrl.accepts(url.asString())) {
                candidates.add(new Candidate(title, url.asString(), snippet));
            }
        }
        JsonNode id = payload.path("request_id");
        String requestId = id.isString() ? id.asString() : null;
        if (requestId != null && !requestId.matches("[A-Za-z0-9_-]{1,128}")) {
            requestId = null;
        }
        return new SearchResult(candidates, requestId);
    }

    private static String optionalText(JsonNode node, int limit) {
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw new WebServiceException(Kind.INVALID_RESPONSE);
        }
        String value = node.asString();
        if (value.length() <= limit) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(limit - 1)) ? limit - 1 : limit;
        return value.substring(0, end);
    }
}
