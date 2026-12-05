package com.lnjecit.knowledge.assistant.study.exploring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.DocumentListResponse;
import com.lnjecit.knowledge.assistant.document.dto.DocumentSummaryResponse;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService.PublishedChunkPage;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService.SnapshotChangedException;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyKnowledgeTools;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StudyKnowledgeToolsTests {
    private static final RetrievalStrategy STRATEGY = RetrievalStrategy.HYBRID_RRF;
    private static final RetrievalParameters PARAMETERS = RetrievalParameters.defaults();
    private final KnowledgeBaseService knowledgeBases = mock(KnowledgeBaseService.class);
    private final PublishedVersionSnapshotService snapshots = mock(PublishedVersionSnapshotService.class);
    private final RetrievalService retrieval = mock(RetrievalService.class);
    private final DocumentQueryService documents = mock(DocumentQueryService.class);
    private final PublishedVersionSnapshot snapshot =
            PublishedVersionSnapshot.of(11L, List.of(new PublishedDocument(21L, 31L)));
    private final ExplorationContext context = new ExplorationContext(7L, 11L, snapshot);
    private final ToolCallback[] callbacks =
            ToolCallbacks.from(new StudyKnowledgeTools(knowledgeBases, snapshots, retrieval, documents, STRATEGY));
    private final JsonMapper json = new JsonMapper();

    @Test
    void generatesOnlyModelParameters() {
        assertThat(callbacks).hasSize(3);
        schema("searchKnowledge", List.of("query"), Map.of("query", "string"));
        schema("listDocuments", List.of("page"), Map.of("keyword", "string", "page", "number"));
        schema("readDocumentChunks", List.of("documentId", "page"), Map.of("documentId", "string", "page", "number"));
    }

    private void schema(String name, List<String> required, Map<String, String> properties) {
        JsonNode schema = json.readTree(callback(name).getToolDefinition().inputSchema());
        System.out.println(name + " " + schema);
        assertThat(schema.get("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(properties.keySet());
        assertThat(schema.get("required").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrderElementsOf(required);
        properties.forEach((key, type) -> assertThat(
                        schema.get("properties").get(key).get("type").asString())
                .isEqualTo(type));
    }

    @Test
    void callbacksShareEvidenceWithinTaskAndKeepDiagnosticsPrivate() {
        RetrievalDiagnostics diagnostics = stubSearch(11L);
        JsonNode search =
                call("searchKnowledge", """
                {"query":"  Topic  "}
                """, context);
        assertThat(search.get("status").asString()).isEqualTo("SUCCESS");
        assertThat(search.get("items").get(0).get("evidenceId").asString()).isEqualTo("E1");
        assertThat(search.has("diagnostics")).isFalse();
        assertThat(context.dynamicRetrievals()).singleElement().satisfies(result -> {
            assertThat(result.diagnostics()).isSameAs(diagnostics);
            assertThat(result.subtopicIndexes()).isEmpty();
        });

        when(documents.publishedChunks(snapshot, 21L, 31L, 2, 3))
                .thenReturn(new PublishedChunkPage("file.md", 7, List.of(chunk(41L, 3), chunk(42L, 4))));
        JsonNode chunks = call(
                "readDocumentChunks", """
                {"documentId":"21","page":2}
                """, context);
        assertThat(chunks.get("documentId").isString()).isTrue();
        assertThat(chunks.get("hasMore").asBoolean()).isTrue();
        assertThat(chunks.get("items")
                        .valueStream()
                        .map(item -> item.get("evidenceId").asString())
                        .toList())
                .containsExactly("E1", "E2");
        assertThat(chunks.get("items")
                        .valueStream()
                        .map(item -> item.get("chunkOrder").asInt())
                        .toList())
                .containsExactly(3, 4);
        assertThat(context.dynamicRetrievals()).hasSize(1);

        ExplorationContext other = new ExplorationContext(8L, 11L, snapshot);
        call("searchKnowledge", """
                {"query":"Topic"}
                """, other);
        assertThat(other.collector().evidence()).hasSize(1);
        assertThat(context.collector().evidence()).hasSize(2);
        verify(knowledgeBases, org.mockito.Mockito.times(2)).requireOwned(11L, 8L);
    }

    @Test
    void listsOnlySnapshotMetadataWithFixedPageSize() {
        when(documents.listPublished(snapshot, 2, 20, "file"))
                .thenReturn(new DocumentListResponse(
                        List.of(new DocumentSummaryResponse(
                                21L, 11L, null, 7, "file.md", null, "PUBLISHED", 31L, null, null)),
                        2,
                        20,
                        41L));
        JsonNode result =
                call("listDocuments", """
                {"keyword":"file","page":2}
                """, context);
        assertThat(result.get("status").asString()).isEqualTo("SUCCESS");
        assertThat(result.get("pageSize").asInt()).isEqualTo(20);
        assertThat(result.get("total").asInt()).isEqualTo(41);
        assertThat(result.get("hasMore").asBoolean()).isTrue();
        assertThat(result.get("items").get(0).get("documentId").asString()).isEqualTo("21");
        assertThat(context.collector().evidence()).isEmpty();
    }

    @Test
    void rejectsInvalidArgumentsAndDocumentsOutsideSnapshot() {
        status("searchKnowledge", "{\"query\":\"　\"}", "INVALID_ARGUMENT");
        status("searchKnowledge", "{\"query\":\"" + "𠀀".repeat(201) + "\"}", "INVALID_ARGUMENT");
        status("listDocuments", "{\"page\":1.1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"+21\",\"page\":1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"9223372036854775808\",\"page\":1}", "INVALID_ARGUMENT");
        status("readDocumentChunks", "{\"documentId\":\"22\",\"page\":1}", "NOT_FOUND");
        verifyNoInteractions(documents, retrieval);
    }

    @Test
    void discardsResultsWhenOwnershipOrSnapshotChanges() {
        stubSearch(11L);
        doAnswer(invocation -> null)
                .doThrow(new SnapshotChangedException())
                .when(snapshots)
                .requireCurrent(snapshot);
        assertFatal("searchKnowledge", "{\"query\":\"Topic\"}", "EXPLORATION_SNAPSHOT_MISMATCH");
        assertThat(context.dynamicRetrievals()).isEmpty();

        AtomicBoolean queried = new AtomicBoolean();
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3)).thenAnswer(invocation -> {
            queried.set(true);
            return new PublishedChunkPage("file.md", 1, List.of(chunk(41L, 0)));
        });
        doAnswer(invocation -> null).when(snapshots).requireCurrent(snapshot);
        doAnswer(invocation -> {
                    if (queried.get()) throw new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND);
                    return null;
                })
                .when(knowledgeBases)
                .requireOwned(11L, 7L);
        assertFatal(
                "readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}", "EXPLORATION_KNOWLEDGE_BASE_ACCESS_LOST");
    }

    @Test
    void separatesRecoverableFailuresFromEvidenceViolationsAndInterruption() {
        when(documents.listPublished(snapshot, 1, 20, null))
                .thenThrow(new QueryTimeoutException("private"))
                .thenThrow(new IllegalStateException("private"));
        status("listDocuments", "{\"page\":1}", "TIMEOUT");
        status("listDocuments", "{\"page\":1}", "FAILED");
        stubSearch(12L);
        assertFatal("searchKnowledge", "{\"query\":\"Topic\"}", "EXPLORATION_EVIDENCE_KNOWLEDGE_BASE_MISMATCH");

        stubSearch(11L);
        status("searchKnowledge", "{\"query\":\"Topic\"}", "SUCCESS");
        DocumentChunk conflicting = chunk(41L, 0);
        conflicting.setContent("different");
        when(documents.publishedChunks(snapshot, 21L, 31L, 1, 3))
                .thenReturn(new PublishedChunkPage("file.md", 1, List.of(conflicting)));
        assertThatThrownBy(() -> call("readDocumentChunks", "{\"documentId\":\"21\",\"page\":1}", context))
                .hasCauseInstanceOf(ExplorationException.class)
                .hasRootCauseMessage("EXPLORATION_EVIDENCE_CONFLICT");
        assertThat(context.collector().evidence()).hasSize(1);

        ExplorationContext interrupted = new ExplorationContext(7L, 11L, snapshot);
        when(documents.listPublished(snapshot, 2, 20, null))
                .thenThrow(new IllegalStateException(new InterruptedException()));
        try {
            assertThatThrownBy(() -> call("listDocuments", "{\"page\":2}", interrupted))
                    .hasRootCauseMessage("EXPLORATION_INTERRUPTED");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private void status(String tool, String arguments, String status) {
        JsonNode response = call(tool, arguments, context);
        assertThat(response.get("status").asString()).isEqualTo(status);
        assertThat(response.toString()).doesNotContain("private");
    }

    private void assertFatal(String tool, String arguments, String code) {
        assertThatThrownBy(() -> call(tool, arguments, context))
                .isInstanceOf(ToolExecutionException.class)
                .hasCauseInstanceOf(ExplorationException.class)
                .hasRootCauseMessage(code);
        assertThat(context.collector().evidence()).isEmpty();
    }

    private ToolCallback callback(String name) {
        return Arrays.stream(callbacks)
                .filter(c -> c.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private JsonNode call(String name, String arguments, ExplorationContext task) {
        return json.readTree(
                callback(name).call(arguments, new ToolContext(Map.of(ExplorationContext.TOOL_CONTEXT_KEY, task))));
    }

    private RetrievalDiagnostics stubSearch(Long returnedKb) {
        RetrievalDiagnostics diagnostics = new RetrievalDiagnostics(
                STRATEGY,
                STRATEGY,
                false,
                RetrievalStatus.SUCCESS,
                snapshot.snapshotHash(),
                PARAMETERS,
                List.of(),
                null);
        RankedChunk chunk = new RankedChunk(
                41L, 21L, 31L, returnedKb, "body", 0, 4, "Heading", null, null, null, null, null, null, 1);
        when(retrieval.searchWithSnapshot(11L, "Topic", List.of(STRATEGY), PARAMETERS, snapshot))
                .thenReturn(List.of(new RetrievalResult(List.of(chunk), diagnostics)));
        return diagnostics;
    }

    private DocumentChunk chunk(Long id, int order) {
        DocumentChunk chunk = new DocumentChunk();
        chunk.setId(id);
        chunk.setKnowledgeBaseId(11L);
        chunk.setDocumentId(21L);
        chunk.setIndexVersionId(31L);
        chunk.setChunkOrder(order);
        chunk.setContent("body");
        chunk.setHeadingPath("Heading");
        chunk.setSourceStart(0);
        chunk.setSourceEnd(4);
        return chunk;
    }
}
