package com.lnjecit.knowledge.assistant.study.exploring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.exploring.StudyWebState.Limits;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools.Status;
import com.lnjecit.knowledge.assistant.study.model.Evidence.Completeness;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService.FetchResult;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.Candidate;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.SearchResult;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StudyWebToolsTests {
    private static final String URL = "https://EXAMPLE.com/a%2fb";
    private static final String OTHER = "https://example.org/";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final WebSearchService search = mock(WebSearchService.class);
    private final WebFetchService fetch = mock(WebFetchService.class);
    private final StudyWebTools tools = new StudyWebTools(search, fetch);
    private final ExplorationContext task = ExplorationContext.webOnly(1, new StudyWebState());
    private final ToolContext context = toolContext(task);

    @Test
    void validatesInputsAndSeparatesEmptyResultsFromDispatchFailures() {
        assertThat(tools.searchWeb(" ", BigDecimal.ONE, context).status()).isEqualTo(Status.INVALID_ARGUMENT);
        assertThat(tools.searchWeb("a".repeat(501), BigDecimal.ONE, context).status())
                .isEqualTo(Status.INVALID_ARGUMENT);
        assertThat(tools.searchWeb("q", new BigDecimal("1.5"), context).status())
                .isEqualTo(Status.INVALID_ARGUMENT);
        assertThat(tools.searchWeb("q", BigDecimal.valueOf(11), context).status())
                .isEqualTo(Status.INVALID_ARGUMENT);
        assertThat(tools.fetchWebPage(" " + URL, context).status()).isEqualTo(Status.INVALID_ARGUMENT);
        verifyNoInteractions(search, fetch);

        when(search.search("q", 1))
                .thenReturn(new SearchResult(List.of(), null))
                .thenThrow(new WebServiceException(Kind.TIMEOUT));
        assertThat(tools.searchWeb("q", BigDecimal.ONE, context).status()).isEqualTo(Status.EMPTY_RESULT);
        assertThat(tools.searchWeb("q", BigDecimal.ONE, context).failureKind()).isEqualTo(Kind.TIMEOUT);
        assertThat(tools.searchWeb("q", BigDecimal.ONE, context).status()).isEqualTo(Status.BUDGET_EXHAUSTED);
        assertThat(task.web().searchDispatches()).isEqualTo(2);
    }

    @Test
    void onlyCommittedDeliveredCandidatesAuthorizeExactUrlAndFetchIsReused() {
        Candidate candidate = new Candidate("first", URL, "snippet");
        when(search.search("q", 4))
                .thenReturn(new SearchResult(
                        List.of(
                                candidate,
                                new Candidate("second", URL, "snippet"),
                                new Candidate("private", "https://localhost/", null),
                                new Candidate(null, OTHER, null)),
                        "provider-id"));
        List<Candidate> items =
                tools.searchWeb("q", BigDecimal.valueOf(4), context).items();
        assertThat(items).extracting(Candidate::url).containsExactly(URL, OTHER);
        assertThat(items.getFirst().title()).isEqualTo("first");
        assertThat(task.collector().evidence()).isEmpty();
        assertThat(tools.fetchWebPage(URL, context).status()).isEqualTo(Status.UNAUTHORIZED_URL);
        task.web().commitBatch(List.of(items.getFirst()));
        assertThat(tools.fetchWebPage(OTHER, context).status()).isEqualTo(Status.UNAUTHORIZED_URL);
        assertThat(tools.fetchWebPage(URL.toLowerCase(java.util.Locale.ROOT), context)
                        .status())
                .isEqualTo(Status.UNAUTHORIZED_URL);
        assertThat(tools.fetchWebPage(URL, toolContext(ExplorationContext.webOnly(1, new StudyWebState())))
                        .status())
                .isEqualTo(Status.UNAUTHORIZED_URL);
        verifyNoInteractions(fetch);

        when(fetch.fetch(URL)).thenReturn(new FetchResult(URL, "body", NOW, 200));
        StudyWebTools.Response<StudyWebTools.FetchItem> response = tools.fetchWebPage(URL, context);
        assertThat(response.items()).containsExactly(new StudyWebTools.FetchItem("E1", URL, "first", "body"));
        assertThat(tools.fetchWebPage(URL, context)).isEqualTo(response);
        assertThat(task.collector().find("E1").web().completeness()).isEqualTo(Completeness.UNKNOWN);
        assertThat(task.web().fetchDispatches()).isEqualTo(1);
        verify(fetch).fetch(URL);
    }

    @Test
    void accumulatesCandidatesWithinCapacityAndPreservesFirstValidTitle() {
        StudyWebState web = new StudyWebState(new Limits(2, 4, 2, 3000), () -> {});
        web.commitBatch(web.stage(List.of(new Candidate(" ", URL, null))));
        web.commitBatch(web.stage(List.of(
                new Candidate("first valid", URL, null),
                new Candidate(null, OTHER, null),
                new Candidate(null, "https://example.net/", null))));
        assertThat(web.authorized(URL).title()).isEqualTo("first valid");
        assertThat(web.authorized(OTHER)).isNotNull();
        assertThat(web.authorized("https://example.net/")).isNull();
        web.stage(List.of(new Candidate("discarded", OTHER, null)));
        web.discardBatch();
        assertThat(web.authorized(OTHER).title()).isNull();

        ExplorationContext localTask = ExplorationContext.webOnly(1, web);
        when(search.search("q", 1)).thenThrow(new WebServiceException(Kind.PROVIDER_ERROR));
        assertThat(tools.searchWeb("q", BigDecimal.ONE, toolContext(localTask)).status())
                .isEqualTo(Status.FAILED);
        assertThat(web.authorized(URL).title()).isEqualTo("first valid");
    }

    @Test
    void invalidFetchesDoNotCreateEvidenceOrRefundBudget() {
        task.web()
                .commitBatch(
                        task.web().stage(List.of(new Candidate(null, URL, null), new Candidate(null, OTHER, null))));
        when(fetch.fetch(URL))
                .thenReturn(
                        new FetchResult(URL, " ", NOW, 200),
                        new FetchResult(URL, "\uD800", NOW, 200),
                        new FetchResult(OTHER, "body", NOW, 200),
                        new FetchResult(URL, "body", NOW, 404));
        for (int i = 0; i < 3; i++) {
            assertThat(tools.fetchWebPage(URL, context).failureKind()).isEqualTo(Kind.INVALID_RESPONSE);
        }
        assertThat(tools.fetchWebPage(URL, context).failureKind()).isEqualTo(Kind.TARGET_HTTP);
        assertThat(tools.fetchWebPage(URL, context).failureKind()).isEqualTo(Kind.TARGET_HTTP);
        assertThat(tools.fetchWebPage(OTHER, context).status()).isEqualTo(Status.BUDGET_EXHAUSTED);
        assertThat(task.web().fetchDispatches()).isEqualTo(4);
        assertThat(task.collector().evidence()).isEmpty();
    }

    @Test
    void truncatesByCodePointAndHashesTheSavedUtf8Snapshot() throws Exception {
        authorize(task);
        String saved = "a".repeat(2999) + "😀";
        when(fetch.fetch(URL)).thenReturn(new FetchResult(URL, saved + "tail", NOW, 200));
        assertThat(tools.fetchWebPage(URL, context).items().getFirst().content())
                .isEqualTo(saved);
        assertThat(task.collector().find("E1").web().completeness()).isEqualTo(Completeness.TRUNCATED_BY_APPLICATION);
        assertThat(task.collector().find("E1").web().contentSha256())
                .isEqualTo(HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256").digest(saved.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void propagatesCancellationInterruptionAndLateResults() {
        ModelCallCancellation cancellation = new ModelCallCancellation();
        when(search.search("q", 1)).thenAnswer(call -> {
            cancellation.cancel();
            return new SearchResult(List.of(new Candidate(null, URL, null)), null);
        });
        assertThatThrownBy(() -> cancellation.run(() -> tools.searchWeb("q", BigDecimal.ONE, context)))
                .isInstanceOf(CancellationException.class);
        task.web().commitBatch(List.of(new Candidate(null, URL, null)));
        assertThat(task.web().authorized(URL)).isNull();
        assertThat(task.web().searchDispatches()).isEqualTo(1);

        authorize(task);
        when(fetch.fetch(URL)).thenThrow(new RuntimeException(new InterruptedException()));
        try {
            assertThatThrownBy(() -> tools.fetchWebPage(URL, context))
                    .isInstanceOf(ExplorationException.class)
                    .hasMessage("EXPLORATION_INTERRUPTED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        AtomicBoolean expired = new AtomicBoolean();
        ExplorationContext late = ExplorationContext.webOnly(1, new StudyWebState(Limits.defaults(), () -> {
            if (expired.get()) throw new ExplorationException("DEADLINE");
        }));
        authorize(late);
        doAnswer(call -> {
                    expired.set(true);
                    return new FetchResult(URL, "late", NOW, 200);
                })
                .when(fetch)
                .fetch(URL);
        assertThatThrownBy(() -> tools.fetchWebPage(URL, toolContext(late))).hasMessage("DEADLINE");
        assertThat(late.collector().evidence()).isEmpty();
        assertThat(late.web().fetchDispatches()).isEqualTo(1);
        assertThatThrownBy(() -> tools.fetchWebPage(URL, toolContext(late))).hasMessage("DEADLINE");
        assertThat(late.web().fetchDispatches()).isEqualTo(1);
    }

    @Test
    void callbacksSerializeItemsForExistingResponseBounder() {
        when(search.search("q", 1)).thenReturn(new SearchResult(List.of(new Candidate("title", URL, null)), null));
        when(fetch.fetch(URL)).thenReturn(new FetchResult(URL, "body", NOW, 200));
        JsonMapper json = JsonMapper.builder().build();
        Map<String, ToolCallback> callbacks = new java.util.HashMap<>();
        for (ToolCallback callback : ToolCallbacks.from(tools)) {
            callbacks.put(callback.getToolDefinition().name(), callback);
        }
        JsonNode result = json.readTree(callbacks.get("searchWeb").call("{\"query\":\"q\",\"count\":1}", context));
        assertThat(result.path("items").get(0).path("url").asString()).isEqualTo(URL);
        assertThat(result.path("items").get(0).has("evidenceId")).isFalse();
        authorize(task);
        JsonNode page = json.readTree(callbacks.get("fetchWebPage").call("{\"url\":\"" + URL + "\"}", context));
        assertThat(page.path("items").get(0).path("evidenceId").asString()).isEqualTo("E1");
        assertThat(page.path("items").get(0).path("content").asString()).isEqualTo("body");
    }

    private static void authorize(ExplorationContext context) {
        context.web().commitBatch(context.web().stage(List.of(new Candidate(null, URL, null))));
    }

    private static ToolContext toolContext(ExplorationContext context) {
        return new ToolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, context));
    }
}
