package com.lnjecit.knowledge.assistant.study.exploring.tool;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.study.exploring.ExplorationContext;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.exploring.StudyWebState;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.web.PublicWebUrl;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService.FetchResult;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.Candidate;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.SearchResult;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class StudyWebTools {
    public enum Status {
        SUCCESS,
        EMPTY_RESULT,
        INVALID_ARGUMENT,
        UNAUTHORIZED_URL,
        UNAUTHORIZED_QUERY,
        SOURCE_MODE_MISMATCH,
        DUPLICATE_CALL,
        BUDGET_EXHAUSTED,
        TIMEOUT,
        FAILED
    }

    public record Response<T>(Status status, List<T> items, Kind failureKind) {}

    public record FetchItem(String evidenceId, String url, String title, String content) {}

    private final WebSearchService search;
    private final WebFetchService fetch;

    public StudyWebTools(WebSearchService search, WebFetchService fetch) {
        this.search = Objects.requireNonNull(search);
        this.fetch = Objects.requireNonNull(fetch);
    }

    @Tool(description = "搜索公开网页，返回供后续批次读取的候选。")
    public Response<Candidate> searchWeb(
            @ToolParam(description = "非空搜索词，最多 500 个 UTF-16 代码单元") String query,
            @ToolParam(description = "候选数量，1 到 10 的整数") BigDecimal count,
            ToolContext toolContext) {
        ExplorationContext context = context(toolContext);
        StudyWebState web = context.web();
        if (web.source() != StudySourceMode.WEB) return rejected(Status.SOURCE_MODE_MISMATCH);
        int size = count(count);
        if (query == null || query.isBlank() || query.length() > 500 || size == 0) {
            return rejected(Status.INVALID_ARGUMENT);
        }

        return dispatchSearch(web, query, size, null);
    }

    @Tool(description = "选择规划阶段已授权的公开网页搜索词。")
    public Response<Candidate> searchAuthorizedWeb(
            @ToolParam(description = "规划阶段分配的查询 ID") String queryId, ToolContext toolContext) {
        StudyWebState web = context(toolContext).web();
        if (web.source() != StudySourceMode.HYBRID) return rejected(Status.SOURCE_MODE_MISMATCH);
        String query = web.authorizedQuery(queryId);
        if (query == null) return rejected(Status.UNAUTHORIZED_QUERY);
        if (web.selected(queryId)) return rejected(Status.DUPLICATE_CALL);
        return dispatchSearch(web, query, 5, queryId);
    }

    private Response<Candidate> dispatchSearch(StudyWebState web, String query, int size, String queryId) {
        SearchResult result;
        if (!web.tryDispatchSearch()) return rejected(Status.BUDGET_EXHAUSTED);
        if (queryId != null) web.recordSelection(queryId);
        try {
            result = search.search(query, size);
        } catch (RuntimeException failure) {
            return failed(web, failure);
        }
        web.checkpoint();
        if (result == null || result.candidates().size() > size) return failure(Kind.INVALID_RESPONSE);
        List<Candidate> items = web.stage(result.candidates());
        if (!items.isEmpty()) web.recordSnapshotQuery(query);
        return new Response<>(items.isEmpty() ? Status.EMPTY_RESULT : Status.SUCCESS, items, null);
    }

    @Tool(description = "读取先前批次已返回的公开网页候选，返回网页证据。")
    public Response<FetchItem> fetchWebPage(
            @ToolParam(description = "搜索候选返回的原始 URL") String url, ToolContext toolContext) {
        ExplorationContext context = context(toolContext);
        StudyWebState web = context.web();
        if (web.source() == StudySourceMode.LOCAL) return rejected(Status.SOURCE_MODE_MISMATCH);
        if (!PublicWebUrl.accepts(url)) return rejected(Status.INVALID_ARGUMENT);
        Candidate candidate = web.authorized(url);
        if (candidate == null) return rejected(Status.UNAUTHORIZED_URL);
        if (web.failedPage(url)) return failure(Kind.TARGET_HTTP);
        String saved = web.fetchedEvidenceId(url);
        if (saved != null) return fetched(context.collector().find(saved));

        FetchResult result;
        if (!web.tryDispatchFetch(url)) return rejected(Status.BUDGET_EXHAUSTED);
        try {
            result = fetch.fetch(candidate.url());
        } catch (RuntimeException failure) {
            Response<FetchItem> response = failed(web, failure);
            if (response.failureKind() == Kind.TARGET_HTTP) web.markFailedPage(url);
            return response;
        }
        web.checkpoint();
        if (result == null
                || !url.equals(result.requestedUrl())
                || result.targetStatusCode() < 100
                || result.targetStatusCode() > 599
                || result.fetchedAt() == null) {
            return failure(Kind.INVALID_RESPONSE);
        }
        if (result.targetStatusCode() != 200) {
            web.markFailedPage(url);
            return failure(Kind.TARGET_HTTP);
        }
        String content = result.content();
        if (content == null
                || content.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            return failure(Kind.INVALID_RESPONSE);
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > 128 * 1024) return failure(Kind.RESPONSE_TOO_LARGE);

        boolean truncated = content.codePointCount(0, content.length()) > web.snapshotCodePoints();
        if (truncated) content = WebSnapshotExcerpt.select(content, web.snapshotCodePoints(), web.snapshotQueries());
        if (content.isBlank()) return failure(Kind.INVALID_RESPONSE);
        web.checkpoint();
        String id = context.collector()
                .addWeb(
                        url,
                        candidate.title(),
                        result.fetchedAt(),
                        content,
                        truncated ? Evidence.Completeness.TRUNCATED_BY_APPLICATION : Evidence.Completeness.UNKNOWN);
        web.recordFetched(url, id);
        return fetched(context.collector().find(id));
    }

    private static Response<FetchItem> fetched(Evidence evidence) {
        return new Response<>(
                Status.SUCCESS,
                List.of(new FetchItem(
                        evidence.id(),
                        evidence.web().requestedUrl(),
                        evidence.web().title(),
                        evidence.content())),
                null);
    }

    private static int count(BigDecimal count) {
        if (count == null || count.compareTo(BigDecimal.ONE) < 0 || count.compareTo(BigDecimal.TEN) > 0) return 0;
        try {
            return count.intValueExact();
        } catch (ArithmeticException invalid) {
            return 0;
        }
    }

    private static ExplorationContext context(ToolContext toolContext) {
        if (toolContext != null
                && toolContext.getContext().get(ExplorationContext.TOOL_CONTEXT_KEY)
                        instanceof ExplorationContext context) {
            context.web().checkpoint();
            context.recordToolExecution();
            return context;
        }
        throw new ExplorationException("EXPLORATION_CONTEXT_MISSING");
    }

    private static <T> Response<T> failed(StudyWebState web, RuntimeException failure) {
        ModelFailures.restoreInterrupt(failure);
        web.checkpoint();
        Kind kind = null;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof CancellationException cancelled) throw cancelled;
            if (cause instanceof ExplorationException fatal) throw fatal;
            if (cause instanceof WebServiceException remote) {
                if (remote.kind() == Kind.INTERRUPTED) {
                    Thread.currentThread().interrupt();
                    throw new ExplorationException("EXPLORATION_INTERRUPTED");
                }
                if (kind == null) kind = remote.kind();
            }
        }
        return failure(kind);
    }

    private static <T> Response<T> failure(Kind kind) {
        return new Response<>(kind == Kind.TIMEOUT ? Status.TIMEOUT : Status.FAILED, List.of(), kind);
    }

    private static <T> Response<T> rejected(Status status) {
        return new Response<>(status, List.of(), null);
    }
}
