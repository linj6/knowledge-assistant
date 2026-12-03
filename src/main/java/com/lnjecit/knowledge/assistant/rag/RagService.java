package com.lnjecit.knowledge.assistant.rag;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryTrace;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.generation.RawGenerationResult;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.model.RagCitation;
import com.lnjecit.knowledge.assistant.rag.model.RagError;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace.Phase;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.rag.validation.CitationValidator;
import com.lnjecit.knowledge.assistant.rag.validation.StructuredOutputParser;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;

@Service
public class RagService {
    private static final Logger log = LoggerFactory.getLogger(RagService.class);
    public static final int MAX_QUESTION_LENGTH = 4000;
    private final RetrievalService retrieval;
    private final ContextBuilder contexts;
    private final AnswerGenerator generator;
    private final QueryRewriter rewriter;
    private final boolean queryRewriteEnabled;
    private final RetrievalStrategy defaultStrategy;
    private final StructuredOutputParser parser = new StructuredOutputParser();
    private final CitationValidator validator = new CitationValidator();

    public RagService(RetrievalService retrieval, ContextBuilder contexts, AnswerGenerator generator) {
        this(retrieval, contexts, generator, null, false);
    }

    public RagService(
            RetrievalService retrieval,
            ContextBuilder contexts,
            AnswerGenerator generator,
            QueryRewriter rewriter,
            boolean queryRewriteEnabled) {
        this(retrieval, contexts, generator, rewriter, queryRewriteEnabled, RetrievalStrategy.HYBRID_RRF);
    }

    @Autowired
    public RagService(
            RetrievalService retrieval,
            ContextBuilder contexts,
            AnswerGenerator generator,
            QueryRewriter rewriter,
            @Value("${assistant.rag.query-rewrite.enabled:false}") boolean queryRewriteEnabled,
            @Value("${assistant.retrieval.default-strategy:HYBRID_RRF}") RetrievalStrategy defaultStrategy) {
        this.retrieval = retrieval;
        this.contexts = contexts;
        this.generator = generator;
        this.rewriter = rewriter;
        this.queryRewriteEnabled = queryRewriteEnabled;
        this.defaultStrategy = defaultStrategy;
    }

    public RagAnswer answer(
            Long knowledgeBaseId, String question, RetrievalStrategy strategy, RetrievalParameters parameters) {
        return answer(knowledgeBaseId, question, strategy, parameters, List.of());
    }

    public RagAnswer answer(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> history) {
        return answer(knowledgeBaseId, question, strategy, parameters, history, List.of());
    }

    public RagAnswer answer(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> history,
            List<RecalledMemory> memory) {
        return answer(
                knowledgeBaseId, question, strategy, parameters, history, memory, RagTrace.Mode.BASIC, trace -> {});
    }

    public boolean isQueryRewriteEnabled() {
        return queryRewriteEnabled;
    }

    public RagTrace.Configuration resolveTurnConfiguration(RetrievalStrategy strategy, Boolean rewriteEnabled) {
        return new RagTrace.Configuration(
                strategy == null ? defaultStrategy : strategy,
                strategy == null
                        ? RagTrace.ConfigurationSource.SYSTEM_DEFAULT
                        : RagTrace.ConfigurationSource.USER_OVERRIDE,
                rewriteEnabled == null ? queryRewriteEnabled : rewriteEnabled,
                rewriteEnabled == null
                        ? RagTrace.ConfigurationSource.SYSTEM_DEFAULT
                        : RagTrace.ConfigurationSource.USER_OVERRIDE);
    }

    public RagAnswer answerTurn(
            Long knowledgeBaseId,
            String question,
            RagTrace.Configuration configuration,
            List<HistoryTurn> rewriteHistory,
            List<HistoryTurn> generationHistory,
            List<RecalledMemory> memory,
            RagTrace.Mode mode,
            Consumer<RagTrace> traceConsumer) {
        Observation observation = new Observation(mode);
        observation.configuration = configuration;
        observation.capture.configuration(configuration);
        return run(
                knowledgeBaseId,
                question,
                configuration.strategy(),
                null,
                rewriteHistory,
                generationHistory,
                memory,
                observation,
                traceConsumer);
    }

    /** 共用执行流程，并在成功、失败或取消离开时交付本轮快照。 */
    public RagAnswer answer(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> history,
            List<RecalledMemory> memory,
            RagTrace.Mode mode,
            Consumer<RagTrace> traceConsumer) {
        return answer(knowledgeBaseId, question, strategy, parameters, history, history, memory, mode, traceConsumer);
    }

    public RagAnswer answer(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> rewriteHistory,
            List<HistoryTurn> generationHistory,
            List<RecalledMemory> memory,
            RagTrace.Mode mode,
            Consumer<RagTrace> traceConsumer) {
        Observation observation = new Observation(mode);
        return run(
                knowledgeBaseId,
                question,
                strategy,
                parameters,
                rewriteHistory,
                generationHistory,
                memory,
                observation,
                traceConsumer);
    }

    private RagAnswer run(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> rewriteHistory,
            List<HistoryTurn> generationHistory,
            List<RecalledMemory> memory,
            Observation observation,
            Consumer<RagTrace> traceConsumer) {
        long started = System.nanoTime();
        RagAnswer outcome = null;
        RuntimeException error = null;
        try {
            outcome = execute(
                    knowledgeBaseId,
                    question,
                    strategy,
                    parameters,
                    rewriteHistory,
                    generationHistory,
                    memory,
                    observation);
            return outcome;
        } catch (RuntimeException failure) {
            error = failure;
            throw failure;
        } finally {
            try {
                observation.trace = observation.capture.snapshot(outcome, error, started);
                traceConsumer.accept(observation.trace);
            } catch (RuntimeException captureFailure) {
                // Trace 消费者故障不改变业务结果，也不记录可能含有用户原文的异常。
            }
            // 程序缺陷继续传播，全局处理器负责唯一的 ERROR 堆栈。
            try {
                log.info(
                        "requestId={} stage=OVERALL elapsedMillis={} status={} error={} requestedStrategy={} actualStrategy={} degraded={} selectedEvidenceCount={} citationCount={}",
                        RequestIdContext.current(),
                        (System.nanoTime() - started) / 1_000_000,
                        outcome == null ? null : outcome.status(),
                        outcome == null ? null : outcome.error(),
                        outcome == null ? strategy : outcome.requestedStrategy(),
                        outcome == null ? null : outcome.actualStrategy(),
                        outcome == null ? null : outcome.degraded(),
                        observation.selectedCount,
                        outcome == null ? null : outcome.citations().size());
            } catch (RuntimeException loggingFailure) {
                // 日志后端故障不改变领域返回。
            }
        }
    }

    /** 评估专用入口：复用同次执行，未到达的阶段保持 null，不补发检索或模型请求。 */
    public RagExecutionResult executeWithTrace(
            Long knowledgeBaseId, String question, RetrievalStrategy strategy, RetrievalParameters parameters) {
        return executeWithTrace(knowledgeBaseId, question, strategy, parameters, result -> {});
    }

    /** 检索完成后、构建上下文及生成前执行局部校验；普通问答不安装校验。 */
    public RagExecutionResult executeWithTrace(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            Consumer<RetrievalResult> retrievalCheck) {
        return executeWithTrace(knowledgeBaseId, question, strategy, parameters, retrievalCheck, RagTrace.Mode.BASIC);
    }

    public RagExecutionResult executeWithTrace(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            Consumer<RetrievalResult> retrievalCheck,
            RagTrace.Mode mode) {
        Observation observation = new Observation(mode);
        observation.retrievalCheck = retrievalCheck;
        try {
            RagAnswer answer = run(
                    knowledgeBaseId,
                    question,
                    strategy,
                    parameters,
                    List.of(),
                    List.of(),
                    List.of(),
                    observation,
                    trace -> {});
            return new RagExecutionResult(observation.retrieval, observation.context, answer, null, observation.trace);
        } catch (RuntimeException failure) {
            // 只记录异常类型，不把供应商异常中的凭据或敏感原文带入评估产物。
            return new RagExecutionResult(
                    observation.retrieval,
                    observation.context,
                    null,
                    failure.getClass().getSimpleName(),
                    observation.trace);
        }
    }

    public record RagExecutionResult(
            RetrievalResult retrieval, AssembledContext context, RagAnswer answer, String failureType, RagTrace trace) {
        public RagExecutionResult(
                RetrievalResult retrieval, AssembledContext context, RagAnswer answer, String failureType) {
            this(retrieval, context, answer, failureType, null);
        }
    }

    private static final class Observation {
        private final RagTraceCapture capture;
        private RagTrace trace;
        private RagTrace.Configuration configuration;

        private Observation(RagTrace.Mode mode) {
            capture = new RagTraceCapture(mode);
        }

        private Consumer<RetrievalResult> retrievalCheck = result -> {};
        private int selectedCount;
        private RetrievalResult retrieval;
        private AssembledContext context;
    }

    public static void validateQuestion(String question) {
        if (question == null || question.isBlank() || question.length() > MAX_QUESTION_LENGTH) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
    }

    private RagAnswer execute(
            Long knowledgeBaseId,
            String question,
            RetrievalStrategy strategy,
            RetrievalParameters parameters,
            List<HistoryTurn> rewriteHistory,
            List<HistoryTurn> generationHistory,
            List<RecalledMemory> memory,
            Observation observation) {
        if (knowledgeBaseId == null || knowledgeBaseId <= 0) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        validateQuestion(question);
        RetrievalStrategy requested = strategy == null ? defaultStrategy : strategy;
        RetrievalParameters resolved = parameters == null ? RetrievalParameters.defaults() : parameters;
        try {
            resolved.validate(requested);
        } catch (IllegalArgumentException failure) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        // 改写结果只用于检索，生成仍接收原始问题和会话历史。
        RagTraceCapture capture = observation.capture;
        capture.query(new RagTrace.Query(question, null, null));
        boolean rewriteEnabled = observation.configuration == null
                ? queryRewriteEnabled
                : observation.configuration.queryRewriteEnabled();
        String retrievalQuery =
                capture.measure(Phase.QUERY, () -> retrievalQuery(question, rewriteHistory, rewriteEnabled, capture));
        capture.retrieval(new RagTrace.Retrieval(requested, resolved, null, List.of()));
        // timed 在进入检索前检查取消，包括改写刚完成时收到的取消。
        RetrievalResult result = timed("RETRIEVAL", capture, Phase.RETRIEVAL, () -> (capture.detailed()
                        ? retrieval.search(
                                knowledgeBaseId, retrievalQuery, List.of(requested), resolved, capture::candidates)
                        : retrieval.search(knowledgeBaseId, retrievalQuery, List.of(requested), resolved))
                .getFirst());
        observation.retrieval = result;
        capture.retrieval(result);
        observation.retrievalCheck.accept(result);
        RetrievalDiagnostics diagnostics = result.diagnostics();
        if (diagnostics.status() == RetrievalStatus.EMPTY_RESULT)
            return response(result, RagStatus.INSUFFICIENT_EVIDENCE, null, List.of(), null, null);
        if (diagnostics.status() == RetrievalStatus.FAILED) {
            capture.failed(Phase.RETRIEVAL);
            return response(result, RagStatus.FAILED, null, List.of(), RagError.RETRIEVAL_FAILED, null);
        }

        // 同次请求只构建一次上下文，后续校验沿用这一份证据映射。
        AssembledContext context;
        try {
            context = timed("CONTEXT_BUILD", capture, Phase.CONTEXT, () -> contexts.build(result.chunks()));
        } catch (ContextBuilder.InconsistentEvidenceException failure) {
            logContextFailure(RagError.CONTEXT_DATA_INCONSISTENT, failure);
            return response(result, RagStatus.FAILED, null, List.of(), RagError.CONTEXT_DATA_INCONSISTENT, null);
        } catch (JacksonException failure) {
            logContextFailure(RagError.CONTEXT_BUILD_FAILED, failure);
            return response(result, RagStatus.FAILED, null, List.of(), RagError.CONTEXT_BUILD_FAILED, null);
        }
        observation.context = context;
        capture.context(context);
        observation.selectedCount = context.selectedCount();
        if (context.selectedCount() == 0) {
            capture.failed(Phase.CONTEXT);
            return response(result, RagStatus.FAILED, null, List.of(), RagError.CONTEXT_BUDGET_EXCEEDED, null);
        }
        RawGenerationResult raw;
        try {
            raw = timed(
                    "GENERATION",
                    capture,
                    Phase.GENERATION,
                    () -> generator.generate(question, context, generationHistory, memory, capture));
        } catch (AnswerGenerator.GenerationException failure) {
            return response(result, RagStatus.FAILED, null, List.of(), failure.error(), failure.usage());
        }
        try {
            StructuredOutputParser.ParsedOutput parsed =
                    timed("OUTPUT_PARSE", capture, Phase.VALIDATION, () -> parser.parse(raw));
            List<RagCitation> citations = timed(
                    "CITATION_VALIDATE",
                    capture,
                    Phase.VALIDATION,
                    () -> validator.validate(parsed, knowledgeBaseId, context, result));
            return response(
                    result,
                    parsed.answerable() ? RagStatus.ANSWERED : RagStatus.INSUFFICIENT_EVIDENCE,
                    parsed.answer(),
                    citations,
                    null,
                    raw.usage(),
                    parsed.answerable() ? raw.memoryTrace() : null);
        } catch (StructuredOutputParser.InvalidOutputException failure) {
            if (memory.isEmpty()) {
                FailureLog.error(log, "RAG_OUTPUT errorCode=OUTPUT_INVALID", failure);
            } else {
                // 解析异常可能包含模型回显的记忆正文。
                log.error(
                        "event=RAG_OUTPUT_INVALID requestId={} failureType={}",
                        RequestIdContext.current(),
                        failure.getClass().getSimpleName());
            }
            return response(
                    result,
                    RagStatus.FAILED,
                    null,
                    List.of(),
                    RagError.OUTPUT_INVALID,
                    raw == null ? null : raw.usage());
        } catch (CitationValidator.InvalidCitationException failure) {
            FailureLog.error(log, "RAG_CITATION errorCode=CITATION_INVALID", failure);
            return response(result, RagStatus.FAILED, null, List.of(), RagError.CITATION_INVALID, raw.usage());
        }
    }

    private String retrievalQuery(
            String question, List<HistoryTurn> history, boolean rewriteEnabled, RagTraceCapture capture) {
        QueryRewriter.Status status = QueryRewriter.Status.SKIPPED;
        String query = question;
        long elapsedMillis = 0;
        RagTrace.RewriteSkipReason skipReason = null;
        if (!rewriteEnabled) {
            skipReason = RagTrace.RewriteSkipReason.DISABLED;
        } else if (history.isEmpty()) {
            skipReason = RagTrace.RewriteSkipReason.EMPTY_HISTORY;
        } else {
            long started = System.nanoTime();
            QueryRewriter.Result result = rewriter.rewrite(question, history, capture);
            elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            status = result.status();
            if (status == QueryRewriter.Status.REWRITTEN) query = result.retrievalQuery();
        }
        try {
            log.info(
                    "stage=QUERY_REWRITE enabled={} status={} elapsedMillis={} originalLength={} retrievalLength={}",
                    rewriteEnabled,
                    status,
                    elapsedMillis,
                    question.length(),
                    query.length());
        } catch (RuntimeException loggingFailure) {
            // 日志后端故障不影响检索。
        }
        capture.query(new RagTrace.Query(question, query, status, skipReason));
        return query;
    }

    private <T> T timed(String stage, RagTraceCapture capture, Phase phase, Supplier<T> action) {
        ModelCallCancellation.checkpoint();
        long started = System.nanoTime();
        try {
            return capture.measure(phase, action);
        } finally {
            try {
                log.info(
                        "requestId={} stage={} elapsedMillis={}",
                        RequestIdContext.current(),
                        stage,
                        (System.nanoTime() - started) / 1_000_000);
            } catch (RuntimeException loggingFailure) {
                // 不让观测改变业务语义，也不递归记录日志故障。
            }
        }
    }

    private RagAnswer response(
            RetrievalResult result,
            RagStatus status,
            String answer,
            List<RagCitation> citations,
            RagError error,
            RawGenerationResult.Usage usage) {
        return response(result, status, answer, citations, error, usage, null);
    }

    private RagAnswer response(
            RetrievalResult result,
            RagStatus status,
            String answer,
            List<RagCitation> citations,
            RagError error,
            RawGenerationResult.Usage usage,
            MemoryTrace memoryTrace) {
        RetrievalDiagnostics d = result.diagnostics();
        return new RagAnswer(
                status,
                answer,
                citations,
                d.requestedStrategy(),
                d.actualStrategy(),
                d.degraded(),
                error,
                new RagAnswer.Diagnostics(d.status(), d.error(), d.snapshotHash(), usage),
                memoryTrace);
    }

    private void logContextFailure(RagError error, RuntimeException failure) {
        FailureLog.error(log, "RAG_CONTEXT errorCode=" + error, failure);
    }
}
