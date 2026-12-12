package com.lnjecit.knowledge.assistant.infrastructure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.study.web.WebServiceException;
import com.lnjecit.knowledge.assistant.study.web.WebServiceException.Kind;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

class BailianWebServicesTests {
    private static final String URL = "https://dev.mysql.com/doc/";
    private static final JsonMapper JSON = new JsonMapper();
    private final McpSyncClient client = mock(McpSyncClient.class);
    private final BailianWebSearch search = new BailianWebSearch(client);
    private final BailianWebFetch fetch = new BailianWebFetch(client);

    @Test
    void searchUsesDefaultCountAndParsesBoundedCandidates() {
        respond(
                false,
                JSON.writeValueAsString(Map.of(
                        "status",
                        0,
                        "request_id",
                        "fixture-1",
                        "pages",
                        List.of(
                                Map.of("url", "https://127.0.0.1/"),
                                Map.of("url", URL, "title", "a".repeat(299) + "😀", "snippet", "b".repeat(1001)),
                                Map.of("url", "https://docs.oracle.com/")))));
        var result = search.search("fixture");
        assertThat(result.requestId()).isEqualTo("fixture-1");
        assertThat(result.candidates()).hasSize(2);
        assertThat(result.candidates().getFirst().title()).hasSize(299);
        assertThat(result.candidates().getFirst().snippet()).hasSize(1000);
        assertThat(result.candidates().getLast().title()).isNull();
        assertThat(result.candidates().getLast().snippet()).isNull();
        assertRequest("bailian_web_search", Map.of("query", "fixture", "count", 5));
    }

    @Test
    void limitsCandidatesToRequestedCount() {
        respond(
                false,
                """
                {"status":0,"pages":[{"url":"https://dev.mysql.com/"},{"url":"https://docs.oracle.com/"}]}
                """);
        assertThat(search.search("fixture", 1).candidates()).hasSize(1);
        assertRequest("bailian_web_search", Map.of("query", "fixture", "count", 1));
    }

    @Test
    void distinguishesEmptyResultFromInvalidStructure() {
        respond(false, "{\"status\":0,\"pages\":[]}");
        assertThat(search.search("fixture").candidates()).isEmpty();
        respond(false, "{\"status\":0,\"pages\":[false]}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
        respond(false, "{\"status\":0,\"pages\":[{}]}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
        respond(false, "{\"status\":0,\"pages\":[{\"url\":123}]}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
        respond(false, "{\"status\":0,\"pages\":[{\"url\":\" \"}]}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
        respond(false, "{\"status\":0,\"pages\":[{\"url\":\"https://localhost/\"}]}");
        assertThat(search.search("fixture").candidates()).isEmpty();
        respond(false, "{\"status\":0}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
        respond(false, "{\"status\":0,\"pages\":[]} {}");
        fails(Kind.INVALID_RESPONSE, () -> search.search("fixture"));
    }

    @Test
    void separatesToolProviderAndTargetErrors() {
        respond(true, "untrusted error");
        fails(Kind.TOOL_ERROR, () -> search.search("fixture"));
        respond(false, "{\"status\":42}");
        fails(Kind.PROVIDER_ERROR, () -> search.search("fixture"));
        respond(false, "{\"target_status_code\":403}");
        fails(Kind.TARGET_HTTP, () -> fetch.fetch(URL));
        respond(null, "{\"target_status_code\":200,\"content\":\"fixture\"}");
        fails(Kind.INVALID_RESPONSE, () -> fetch.fetch(URL));
        respond(false, "{\"target_status_code\":200,\"content\":\"  \"}");
        fails(Kind.INVALID_RESPONSE, () -> fetch.fetch(URL));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logsPageAndMcpFailuresWithDistinctStatusAndCorrelation(CapturedOutput output) {
        String url = URL + "?private=fixture-query#fixture-fragment";
        try (MDC.MDCCloseable task = MDC.putCloseable("taskId", "123");
                MDC.MDCCloseable call = MDC.putCloseable("toolCallId", "fetch-404")) {
            respond(
                    true,
                    """
                    {"target_status_code":404,"code":"PAGE_NOT_FOUND","request_id":"provider-1",
                    "message":"Page not found; token=fixture-secret"}
                    """);
            fails(Kind.TARGET_HTTP, () -> fetch.fetch(url));
        }
        try (MDC.MDCCloseable task = MDC.putCloseable("taskId", "123");
                MDC.MDCCloseable call = MDC.putCloseable("toolCallId", "fetch-503")) {
            respond(
                    true,
                    """
                    {"status":503,"request_id":"provider-2","message":"Service unavailable"}
                    """);
            fails(Kind.TOOL_ERROR, () -> fetch.fetch(url));
        }
        assertThat(output.getAll())
                .contains(
                        "result=TARGET_HTTP taskId=123 toolCallId=fetch-404 targetUrl=" + URL
                                + " providerCode=PAGE_NOT_FOUND providerRequestId=provider-1 targetStatus=404",
                        "Page not found",
                        "result=TOOL_ERROR taskId=123 toolCallId=fetch-503 targetUrl=" + URL
                                + " providerCode=503 providerRequestId=provider-2 targetStatus=null",
                        "Service unavailable")
                .doesNotContain("fixture-query", "fixture-fragment", "fixture-secret");
    }

    @Test
    void fetchPreservesExactBodyAndEnforcesDecodedUtf8Limit() {
        String content = "中".repeat(43690) + "ab";
        respond(false, JSON.writeValueAsString(Map.of("target_status_code", 200, "content", content)));
        Instant before = Instant.now();
        var result = fetch.fetch(URL);
        assertThat(result.requestedUrl()).isEqualTo(URL);
        assertThat(result.content()).isEqualTo(content);
        assertThat(result.content().getBytes(StandardCharsets.UTF_8)).hasSize(128 * 1024);
        assertThat(result.fetchedAt()).isBetween(before, Instant.now());
        assertThat(result.targetStatusCode()).isEqualTo(200);
        assertRequest("web_fetch", Map.of("url", URL));
        respond(false, JSON.writeValueAsString(Map.of("target_status_code", 200, "content", content + "中")));
        fails(Kind.RESPONSE_TOO_LARGE, () -> fetch.fetch(URL));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://example.com/",
                "https://user:pass@example.com/",
                "https://localhost/",
                "https://example.internal/",
                "https://example.com:0/",
                "https://example.com:/",
                "https://example.com:65536/",
                "https://2130706433/",
                "https://0177.0.0.1/",
                "https://0x7f000001/",
                "https://169.254.169.254/",
                "https://192.168.1.1/",
                "https://100.64.0.1/",
                "https://[::1]/",
                "https://[::ffff:127.0.0.1]/",
                "https://[fc00::1]/",
                "https://[fe80::1%25eth0]/"
            })
    void rejectsUnsafeUrlBeforeCallingMcp(String url) {
        fails(Kind.INVALID_INPUT, () -> fetch.fetch(url));
        verifyNoInteractions(client);
    }

    @Test
    void rejectsOutOfBoundsInputsBeforeCallingMcp() {
        fails(Kind.INVALID_INPUT, () -> fetch.fetch(URL + "x".repeat(2000)));
        fails(Kind.INVALID_INPUT, () -> search.search(" "));
        fails(Kind.INVALID_INPUT, () -> search.search("x".repeat(501)));
        fails(Kind.INVALID_INPUT, () -> search.search("fixture", 0));
        fails(Kind.INVALID_INPUT, () -> search.search("fixture", 11));
        verifyNoInteractions(client);
    }

    @Test
    void preInterruptedCallSendsNoRequest() {
        Thread.currentThread().interrupt();
        try {
            fails(Kind.INTERRUPTED, () -> fetch.fetch(URL));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(client);
    }

    @Test
    void mapsTimeoutWithoutRetryAndOmitsRawCauseMessage() {
        when(client.callTool(any(CallToolRequest.class)))
                .thenThrow(new IllegalStateException("sensitive request", new TimeoutException("sensitive response")));
        assertThatThrownBy(() -> search.search("fixture"))
                .isInstanceOfSatisfying(WebServiceException.class, failure -> {
                    assertThat(failure.kind()).isEqualTo(Kind.TIMEOUT);
                    assertThat(failure.getCause()).hasMessage(TimeoutException.class.getName());
                })
                .hasStackTraceContaining("TimeoutException")
                .hasStackTraceContaining("BailianWebResponse");
        verify(client).callTool(any(CallToolRequest.class));
    }

    @Test
    void retainsInterruptSemanticsWhenSdkWrapsClearedInterrupt() {
        when(client.callTool(any(CallToolRequest.class)))
                .thenThrow(new IllegalStateException(new InterruptedException()));
        try {
            fails(Kind.INTERRUPTED, () -> fetch.fetch(URL));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(client).callTool(any(CallToolRequest.class));
    }

    private void respond(Boolean error, String payload) {
        when(client.callTool(any(CallToolRequest.class)))
                .thenReturn(new CallToolResult(List.of(new TextContent(payload)), error, null, null));
    }

    private void assertRequest(String name, Map<String, Object> arguments) {
        ArgumentCaptor<CallToolRequest> request = ArgumentCaptor.forClass(CallToolRequest.class);
        verify(client).callTool(request.capture());
        assertThat(request.getValue().name()).isEqualTo(name);
        assertThat(request.getValue().arguments()).isEqualTo(arguments);
    }

    private static void fails(Kind kind, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(WebServiceException.class, failure -> assertThat(failure.kind())
                        .isEqualTo(kind));
    }
}
