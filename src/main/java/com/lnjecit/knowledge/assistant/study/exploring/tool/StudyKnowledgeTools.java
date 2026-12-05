package com.lnjecit.knowledge.assistant.study.exploring.tool;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.DocumentListResponse;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService.PublishedChunkPage;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics.Failure;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshotService.SnapshotChangedException;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.SnapshotInvalidException;
import com.lnjecit.knowledge.assistant.study.StudyQuery;
import com.lnjecit.knowledge.assistant.study.exploring.ExplorationContext;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult.Hit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Component;

@Component
public class StudyKnowledgeTools {
    private static final int DOCUMENT_PAGE_SIZE = 20;
    private static final int CHUNK_PAGE_SIZE = 3;
    private final KnowledgeBaseService knowledgeBases;
    private final PublishedVersionSnapshotService snapshots;
    private final RetrievalService retrieval;
    private final DocumentQueryService documents;
    private final RetrievalStrategy strategy;

    public StudyKnowledgeTools(
            KnowledgeBaseService knowledgeBases,
            PublishedVersionSnapshotService snapshots,
            RetrievalService retrieval,
            DocumentQueryService documents,
            @Value("${assistant.retrieval.default-strategy:HYBRID_RRF}") RetrievalStrategy strategy) {
        this.knowledgeBases = knowledgeBases;
        this.snapshots = snapshots;
        this.retrieval = retrieval;
        this.documents = documents;
        this.strategy = strategy;
    }

    public enum Status {
        SUCCESS,
        EMPTY_RESULT,
        INVALID_ARGUMENT,
        NOT_FOUND,
        TIMEOUT,
        FAILED
    }

    public record SearchItem(String evidenceId, String documentId, String headingPath, String content) {}

    public record SearchResponse(Status status, List<SearchItem> items) {}

    public record DocumentItem(String documentId, String filename, long chunkCount) {}

    public record DocumentsResponse(
            Status status, Integer page, int pageSize, long total, boolean hasMore, List<DocumentItem> items) {}

    public record ChunkItem(String evidenceId, int chunkOrder, String headingPath, String content) {}

    public record ChunksResponse(
            Status status,
            String documentId,
            String filename,
            Integer page,
            int pageSize,
            boolean hasMore,
            List<ChunkItem> items) {}

    @Tool(description = "搜索任务知识库中的已发布知识，返回相关证据。")
    public SearchResponse searchKnowledge(
            @ToolParam(description = "检索词，最多 200 个 Unicode 码点") String query, ToolContext toolContext) {
        ExplorationContext context = context(toolContext);
        if (query == null
                || query.codePointCount(0, query.length()) > 200
                || StudyQuery.key(query).isEmpty()) {
            return new SearchResponse(Status.INVALID_ARGUMENT, List.of());
        }
        String text = query.strip();
        long started = System.nanoTime();
        return read(
                context,
                () -> retrieval
                        .searchWithSnapshot(
                                context.knowledgeBaseId(),
                                text,
                                List.of(strategy),
                                RetrievalParameters.defaults(),
                                context.snapshot())
                        .getFirst(),
                result -> searchResponse(context, text, result, started),
                status -> {
                    context.recordRetrieval(new QueryRetrievalResult(
                            text,
                            List.of(),
                            List.of(),
                            new RetrievalDiagnostics(
                                    strategy,
                                    null,
                                    false,
                                    RetrievalStatus.FAILED,
                                    context.snapshot().snapshotHash(),
                                    RetrievalParameters.defaults(),
                                    List.of(),
                                    status == Status.TIMEOUT ? Failure.TIMEOUT : Failure.INTERNAL_ERROR),
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
                    return new SearchResponse(status, List.of());
                });
    }

    private SearchResponse searchResponse(
            ExplorationContext context, String query, RetrievalResult result, long started) {
        String hash = result.diagnostics().snapshotHash();
        if (result.diagnostics().error() == Failure.SNAPSHOT_INVALID
                || (hash != null && !context.snapshot().snapshotHash().equals(hash))) {
            throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
        }
        List<Hit> hits = new ArrayList<>();
        List<SearchItem> items = new ArrayList<>();
        for (RankedChunk chunk : result.chunks()) {
            if (chunk.finalRank() == null) throw new ExplorationException("EXPLORATION_RANK_MISSING");
            String id = context.collector().add(chunk);
            hits.add(new Hit(id, chunk.finalRank()));
            items.add(new SearchItem(id, chunk.documentId().toString(), chunk.headingPath(), chunk.content()));
        }
        context.recordRetrieval(new QueryRetrievalResult(
                query,
                List.of(),
                hits,
                result.diagnostics(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
        return new SearchResponse(
                result.diagnostics().error() == Failure.TIMEOUT
                        ? Status.TIMEOUT
                        : Status.valueOf(result.diagnostics().status().name()),
                List.copyOf(items));
    }

    @Tool(description = "分页列出任务知识库中的已发布文档。")
    public DocumentsResponse listDocuments(
            @ToolParam(description = "文件名关键词", required = false) String keyword,
            @ToolParam(description = "从 1 开始的页码") BigDecimal page,
            ToolContext toolContext) {
        ExplorationContext context = context(toolContext);
        Integer pageNumber = pageNumber(page);
        if (pageNumber == null) return emptyDocuments(Status.INVALID_ARGUMENT, null);
        return read(
                context,
                () -> documents.listPublished(context.snapshot(), pageNumber, DOCUMENT_PAGE_SIZE, keyword),
                result -> documentResponse(context, pageNumber, result),
                status -> emptyDocuments(status, pageNumber));
    }

    private DocumentsResponse documentResponse(ExplorationContext context, int page, DocumentListResponse result) {
        List<DocumentItem> items = result.items().stream()
                .map(document -> {
                    requireDocument(
                            context, document.knowledgeBaseId(), document.documentId(), document.activeVersionId());
                    return new DocumentItem(
                            document.documentId().toString(), document.filename(), document.chunkCount());
                })
                .toList();
        return new DocumentsResponse(
                pageStatus(items),
                page,
                DOCUMENT_PAGE_SIZE,
                result.total(),
                (long) page * DOCUMENT_PAGE_SIZE < result.total(),
                items);
    }

    private static DocumentsResponse emptyDocuments(Status status, Integer page) {
        return new DocumentsResponse(status, page, DOCUMENT_PAGE_SIZE, 0, false, List.of());
    }

    @Tool(description = "按正文顺序分页读取任务知识库中一篇已发布文档的片段。")
    public ChunksResponse readDocumentChunks(
            @ToolParam(description = "文档 ID，以十进制字符串表示") String documentId,
            @ToolParam(description = "从 1 开始的页码") BigDecimal page,
            ToolContext toolContext) {
        ExplorationContext context = context(toolContext);
        Long id = parseDocumentId(documentId);
        Integer pageNumber = pageNumber(page);
        if (id == null || pageNumber == null) return emptyChunks(Status.INVALID_ARGUMENT, pageNumber);
        Long version = versionFor(context, id);
        return read(
                context,
                () -> version == null
                        ? null
                        : documents.publishedChunks(context.snapshot(), id, version, pageNumber, CHUNK_PAGE_SIZE),
                result -> chunkResponse(context, id, version, pageNumber, result),
                status -> emptyChunks(status, pageNumber));
    }

    private ChunksResponse chunkResponse(
            ExplorationContext context, Long documentId, Long version, int page, PublishedChunkPage result) {
        if (result == null) return emptyChunks(Status.NOT_FOUND, page);
        List<ChunkItem> items = new ArrayList<>();
        for (DocumentChunk chunk : result.chunks()) {
            if (!documentId.equals(chunk.getDocumentId()) || !version.equals(chunk.getIndexVersionId())) {
                throw new ExplorationException("EXPLORATION_EVIDENCE_SNAPSHOT_MISMATCH");
            }
            String id = context.collector().add(chunk);
            items.add(new ChunkItem(id, chunk.getChunkOrder(), chunk.getHeadingPath(), chunk.getContent()));
        }
        return new ChunksResponse(
                pageStatus(items),
                documentId.toString(),
                result.filename(),
                page,
                CHUNK_PAGE_SIZE,
                (long) page * CHUNK_PAGE_SIZE < result.total(),
                List.copyOf(items));
    }

    private static ChunksResponse emptyChunks(Status status, Integer page) {
        return new ChunksResponse(status, null, null, page, CHUNK_PAGE_SIZE, false, List.of());
    }

    private static Integer pageNumber(BigDecimal page) {
        if (page == null || page.signum() <= 0) return null;
        try {
            return page.intValueExact();
        } catch (ArithmeticException invalid) {
            return null;
        }
    }

    private static Long parseDocumentId(String text) {
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static Long versionFor(ExplorationContext context, Long id) {
        for (PublishedDocument document : context.snapshot().documents()) {
            if (id.equals(document.documentId())) return document.indexVersionId();
        }
        return null;
    }

    private static void requireDocument(ExplorationContext context, Long kb, Long id, Long version) {
        if (!context.knowledgeBaseId().equals(kb) || version == null || !version.equals(versionFor(context, id))) {
            throw new ExplorationException("EXPLORATION_DOCUMENT_SNAPSHOT_MISMATCH");
        }
    }

    private static Status pageStatus(List<?> items) {
        return items.isEmpty() ? Status.EMPTY_RESULT : Status.SUCCESS;
    }

    private static ExplorationContext context(ToolContext toolContext) {
        checkInterrupted(null);
        if (toolContext != null
                && toolContext.getContext().get(ExplorationContext.TOOL_CONTEXT_KEY)
                        instanceof ExplorationContext context) return context;
        throw new ExplorationException("EXPLORATION_CONTEXT_MISSING");
    }

    private <T, R> R read(
            ExplorationContext context, Supplier<T> query, Function<T, R> response, Function<Status, R> rejected) {
        T result;
        try {
            checkInterrupted(null);
            context.recordToolExecution();
            requireAccess(context);
            try {
                result = query.get();
            } catch (RuntimeException failure) {
                checkInterrupted(failure);
                rethrowFatal(failure);
                requireAccess(context);
                throw failure;
            }
            // 任何正文、元数据或证据编号交付前，使用事务外的新读取复核任务边界。
            requireAccess(context);
        } catch (RuntimeException failure) {
            checkInterrupted(failure);
            rethrowFatal(failure);
            return rejected.apply(
                    failure instanceof QueryTimeoutException
                                    || ModelFailures.classify(failure) == ModelFailures.Kind.TIMEOUT
                            ? Status.TIMEOUT
                            : Status.FAILED);
        }
        return response.apply(result);
    }

    private static void rethrowFatal(RuntimeException failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof ExplorationException fatal) throw fatal;
            if (cause instanceof CancellationException cancelled) throw cancelled;
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw new ExplorationException("EXPLORATION_INTERRUPTED");
            }
            if (cause instanceof SnapshotInvalidException || cause instanceof SnapshotChangedException) {
                throw new ExplorationException("EXPLORATION_SNAPSHOT_MISMATCH");
            }
            if (cause instanceof BusinessException business
                    && business.getErrorCode() == CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND) {
                throw new ExplorationException("EXPLORATION_KNOWLEDGE_BASE_ACCESS_LOST");
            }
        }
    }

    private void requireAccess(ExplorationContext context) {
        checkInterrupted(null);
        knowledgeBases.requireOwned(context.knowledgeBaseId(), context.ownerUserId());
        snapshots.requireCurrent(context.snapshot());
        checkInterrupted(null);
    }

    private static void checkInterrupted(Throwable failure) {
        ModelFailures.restoreInterrupt(failure);
        ModelCallCancellation.checkpoint();
        if (Thread.currentThread().isInterrupted()) throw new ExplorationException("EXPLORATION_INTERRUPTED");
    }
}
