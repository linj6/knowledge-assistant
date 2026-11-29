package com.lnjecit.knowledge.assistant.ingestion.verification;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.ScrollResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.json.JsonData;
import com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.EsChunkDocument;
import com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.EsChunkFields;
import com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.EsIndexNames;
import com.lnjecit.knowledge.assistant.infrastructure.elasticsearch.EsIndexRepository;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonValue;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** 只验证传入快照，不读取 PG，不修复 ES，也不转换业务状态。 */
@Service
@ConditionalOnProperty(name = "assistant.elasticsearch.enabled", havingValue = "true")
public class EsIntegrityService {
    public static final int MAX_CHUNKS = 10000;
    private final ElasticsearchClient client;
    private final EsIndexRepository indexRepository;

    public EsIntegrityService(ElasticsearchClient client, EsIndexRepository indexRepository) {
        this.client = client;
        this.indexRepository = indexRepository;
    }

    public record Result(int expectedChunkCount, int esChunkCount) {}

    public Result verify(
            Long knowledgeBaseId, Long documentId, Long indexVersionId, List<EsChunkDocument> expectedChunks) {
        return verifyIndex(EsIndexNames.CHUNKS, knowledgeBaseId, documentId, indexVersionId, expectedChunks);
    }

    // 显式索引入口供随机隔离索引测试使用；业务默认索引复用 M1-07 常量。
    public Result verifyIndex(
            String indexName,
            Long knowledgeBaseId,
            Long documentId,
            Long indexVersionId,
            List<EsChunkDocument> expectedChunks) {
        String stage = "expected_snapshot";
        String scrollId = null;
        Throwable verificationFailure = null;
        try {
            Map<String, EsChunkDocument> expectedChunksById =
                    validateExpectedChunks(knowledgeBaseId, documentId, indexVersionId, expectedChunks);
            stage = "index_exists";
            // 缺少索引直接失败，不能因调用现有 ensureIndex 而创建一个空索引。
            if (!client.indices().exists(r -> r.index(indexName)).value()) fail("index_missing");
            stage = "mapping";
            indexRepository.validateIndex(indexName);
            stage = "refresh";
            int failedShards = client.indices()
                    .refresh(r -> r.index(indexName))
                    .shards()
                    .failed()
                    .intValue();
            if (failedShards != 0) fail("failedShards=" + failedShards);
            stage = "snapshot_search";
            Query ownershipFilter = buildOwnershipFilter(knowledgeBaseId, documentId, indexVersionId);
            SearchResponse<JsonData> first = client.search(
                    r -> r.index(indexName)
                            .size(100)
                            .scroll(t -> t.time("1m"))
                            .sort(s -> s.field(f -> f.field("_doc")))
                            .allowPartialSearchResults(false)
                            .query(ownershipFilter),
                    JsonData.class);
            scrollId = first.scrollId();
            if (first.timedOut() || first.shards().failed().intValue() != 0 || scrollId == null)
                fail("timedOut=" + first.timedOut() + " failedShards="
                        + first.shards().failed() + " missingScrollId=" + (scrollId == null));
            List<Hit<JsonData>> page = first.hits().hits();
            Set<String> actualChunkIds = new HashSet<>();
            // Scroll 固定读取快照，始终读到空页；硬上限同时限制内存和请求次数。
            for (int pages = 0; ; pages++) {
                stage = "snapshot_compare";
                if (pages > MAX_CHUNKS / 100 + 1) fail("page_limit seenCount=" + actualChunkIds.size());
                comparePage(page, expectedChunksById, actualChunkIds);
                if (page.isEmpty()) break;
                stage = "snapshot_scroll";
                String cursor = scrollId;
                ScrollResponse<JsonData> next =
                        client.scroll(r -> r.scrollId(cursor).scroll(t -> t.time("1m")), JsonData.class);
                if (next.scrollId() != null) scrollId = next.scrollId();
                if (next.timedOut() || next.shards().failed().intValue() != 0)
                    fail("timedOut=" + next.timedOut() + " failedShards="
                            + next.shards().failed());
                page = next.hits().hits();
            }
            if (!actualChunkIds.equals(expectedChunksById.keySet()))
                fail("chunk_count_mismatch expectedCount=" + expectedChunksById.size() + " actualCount="
                        + actualChunkIds.size());
            return new Result(expectedChunksById.size(), actualChunkIds.size());
        } catch (IOException | RuntimeException failure) {
            verificationFailure = failure;
            throw verificationFailure(indexName, documentId, indexVersionId, stage, failure);
        } finally {
            if (scrollId != null) {
                String cursor = scrollId;
                try {
                    if (!client.clearScroll(r -> r.scrollId(cursor)).succeeded()) fail("clear_scroll_unsuccessful");
                } catch (IOException | RuntimeException failure) {
                    // 原始验证失败优先；只有验证成功时才让清理错误决定本次结果。
                    if (verificationFailure == null) {
                        throw verificationFailure(indexName, documentId, indexVersionId, "clear_scroll", failure);
                    } else if (failure != verificationFailure) {
                        verificationFailure.addSuppressed(failure);
                    }
                }
            }
        }
    }

    // 同时检查来源字段、稳定 ID 和完整六字段值，禁止仅凭数量判断成功。
    private static void comparePage(
            List<Hit<JsonData>> page, Map<String, EsChunkDocument> expectedChunksById, Set<String> actualChunkIds) {
        for (Hit<JsonData> hit : page) {
            if (hit.source() == null
                    || !hit.source().toJson().asJsonObject().keySet().containsAll(EsChunkFields.ALL_FIELDS))
                fail("invalid_source chunkId=" + hit.id());
            JsonObject source = hit.source().toJson().asJsonObject();
            for (String field : List.of(
                    EsChunkFields.CHUNK_ID,
                    EsChunkFields.KNOWLEDGE_BASE_ID,
                    EsChunkFields.DOCUMENT_ID,
                    EsChunkFields.INDEX_VERSION_ID,
                    EsChunkFields.CONTENT))
                if (source.get(field).getValueType() != JsonValue.ValueType.STRING)
                    fail("invalid_source_field chunkId=" + hit.id() + " field=" + field);
            if (!(source.get(EsChunkFields.CHUNK_ORDER) instanceof JsonNumber order) || !order.isIntegral())
                fail("invalid_chunk_order chunkId=" + hit.id());
            EsChunkDocument actual = hit.source().to(EsChunkDocument.class);
            EsChunkDocument expected = expectedChunksById.get(hit.id());
            if (!hit.id().equals(actual.chunk_id()) || expected == null || !actualChunkIds.add(hit.id()))
                fail("chunk_id_mismatch chunkId=" + hit.id() + " expectedCount=" + expectedChunksById.size()
                        + " seenCount=" + actualChunkIds.size());
            if (!actual.knowledge_base_id().equals(expected.knowledge_base_id())
                    || !actual.document_id().equals(expected.document_id())
                    || !actual.index_version_id().equals(expected.index_version_id()))
                fail("chunk_ownership_mismatch chunkId=" + hit.id());
            if (actual.chunk_order() != expected.chunk_order())
                fail("chunk_order_mismatch chunkId=" + hit.id() + " expectedOrder=" + expected.chunk_order()
                        + " actualOrder=" + actual.chunk_order());
            if (!actual.content().equals(expected.content()))
                fail("chunk_content_mismatch chunkId=" + hit.id() + " expectedLength="
                        + expected.content().length() + " actualLength="
                        + actual.content().length());
        }
    }

    private static Map<String, EsChunkDocument> validateExpectedChunks(
            Long knowledgeBaseId, Long documentId, Long indexVersionId, List<EsChunkDocument> expectedChunks) {
        if (knowledgeBaseId == null
                || documentId == null
                || indexVersionId == null
                || expectedChunks == null
                || expectedChunks.isEmpty()
                || expectedChunks.size() > MAX_CHUNKS)
            fail("invalid_expected_snapshot expectedCount=" + (expectedChunks == null ? null : expectedChunks.size()));
        Map<String, EsChunkDocument> expectedChunksById = new HashMap<>();
        for (EsChunkDocument expectedChunk : expectedChunks) {
            if (expectedChunk == null
                    || expectedChunk.chunk_id() == null
                    || !expectedChunk.chunk_id().matches("[1-9][0-9]*")
                    || !knowledgeBaseId.toString().equals(expectedChunk.knowledge_base_id())
                    || !documentId.toString().equals(expectedChunk.document_id())
                    || !indexVersionId.toString().equals(expectedChunk.index_version_id())
                    || expectedChunk.chunk_order() < 0
                    || expectedChunk.content() == null
                    || expectedChunk.content().isBlank()
                    || expectedChunksById.put(expectedChunk.chunk_id(), expectedChunk) != null)
                fail("invalid_expected_chunk");
            Long.parseLong(expectedChunk.chunk_id());
        }
        return expectedChunksById;
    }

    private static Query buildOwnershipFilter(Long knowledgeBaseId, Long documentId, Long indexVersionId) {
        return Query.of(q -> q.bool(b -> b.filter(f ->
                        f.term(t -> t.field(EsChunkFields.KNOWLEDGE_BASE_ID).value(knowledgeBaseId.toString())))
                .filter(f -> f.term(t -> t.field(EsChunkFields.DOCUMENT_ID).value(documentId.toString())))
                .filter(f -> f.term(t -> t.field(EsChunkFields.INDEX_VERSION_ID).value(indexVersionId.toString())))));
    }

    private static IllegalStateException verificationFailure(
            String indexName, Long documentId, Long indexVersionId, String stage, Throwable cause) {
        boolean connectionFailure = cause instanceof SocketTimeoutException
                || cause instanceof ConnectException
                || cause instanceof UnknownHostException
                || cause instanceof SocketException;
        String code = connectionFailure ? "ES_CONNECTION_OUTCOME_UNKNOWN" : "ES_VERIFICATION_FAILED";
        String context = "indexName=" + indexName + " documentId=" + documentId + " indexVersionId=" + indexVersionId
                + " stage=" + stage;
        return new IllegalStateException(code, new IllegalStateException(context, cause));
    }

    private static void fail(String reason) {
        throw new IllegalStateException(reason);
    }
}
