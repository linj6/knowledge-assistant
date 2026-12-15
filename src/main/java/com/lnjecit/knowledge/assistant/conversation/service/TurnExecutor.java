package com.lnjecit.knowledge.assistant.conversation.service;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.dto.TurnResponse;
import com.lnjecit.knowledge.assistant.conversation.entity.Message;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageStatus;
import com.lnjecit.knowledge.assistant.conversation.repository.ConversationRepository;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryRecallRequest;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryTrace;
import com.lnjecit.knowledge.assistant.memory.dto.RecalledMemory;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.trace.RagTraceCapture;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
@DependsOnDatabaseInitialization
public class TurnExecutor {
    private static final Logger log = LoggerFactory.getLogger(TurnExecutor.class);
    private final RagService rag;
    private final ConversationRepository repository;
    private final TurnHistoryService historyService;
    private final JsonMapper json;
    private final MemoryRecallService memoryRecall;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            4,
            4,
            0L,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32),
            Thread.ofPlatform().name("conversation-turn-", 1).factory());
    private final ConcurrentMap<Long, TurnTask> tasks = new ConcurrentHashMap<>();

    public TurnExecutor(
            RagService rag,
            ConversationRepository repository,
            TurnHistoryService historyService,
            JsonMapper json,
            MemoryRecallService memoryRecall) {
        this.rag = rag;
        this.repository = repository;
        this.historyService = historyService;
        this.json = json;
        this.memoryRecall = memoryRecall;
    }

    @PostConstruct
    void recoverInterruptedTurns() {
        int recovered = repository.recoverInterruptedTurns();
        log.info("event=TURN_STARTUP_RECOVERY recovered={}", recovered);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized MessageStatus dispatch(
            long userId, Long knowledgeBaseId, Long conversationId, TurnResponse turn) {
        return dispatch(userId, knowledgeBaseId, conversationId, turn, RagTrace.Mode.BASIC);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized MessageStatus dispatch(
            long userId, Long knowledgeBaseId, Long conversationId, TurnResponse turn, RagTrace.Mode mode) {
        return dispatch(userId, knowledgeBaseId, conversationId, turn, mode, trace -> {});
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized MessageStatus dispatch(
            long userId,
            Long knowledgeBaseId,
            Long conversationId,
            TurnResponse turn,
            RagTrace.Mode mode,
            Consumer<RagTrace> traceConsumer) {
        return dispatch(userId, knowledgeBaseId, conversationId, turn, mode, null, null, traceConsumer);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized MessageStatus dispatch(
            long userId,
            Long knowledgeBaseId,
            Long conversationId,
            TurnResponse turn,
            RagTrace.Mode mode,
            RetrievalStrategy strategy,
            Boolean rewriteEnabled,
            Consumer<RagTrace> traceConsumer) {
        // 受理时解析本轮配置，排队及运行期间使用同一份快照。
        RagTrace.Configuration configuration = rag.resolveTurnConfiguration(strategy, rewriteEnabled);
        Long assistantId = turn.assistantMessageId();
        TurnTask task = new TurnTask(
                userId,
                knowledgeBaseId,
                conversationId,
                turn,
                RequestIdContext.current(),
                mode,
                configuration,
                traceConsumer);
        // 投递与取消互斥。取消先于投递时，由提交请求保留本轮的采集模式。
        MessageStatus status = repository.turnStatus(assistantId);
        if (status == MessageStatus.CANCEL_REQUESTED && finishCancellation(assistantId)) {
            status = MessageStatus.CANCELLED;
        }
        if (status != MessageStatus.PROCESSING) {
            if (status == MessageStatus.CANCELLED) {
                task.persistCancellation();
            }
            return status;
        }
        tasks.put(assistantId, task);
        try {
            executor.execute(task);
            return MessageStatus.PROCESSING;
        } catch (RejectedExecutionException rejected) {
            tasks.remove(assistantId, task);
            task.finishWithoutRag(rejected);
            log.warn("event=TURN_TASK_REJECTED assistantMessageId={}", assistantId);
            if (repository.completeTurn(assistantId, failed("TURN_EXECUTOR_REJECTED"))) {
                persistTrace(assistantId, MessageStatus.FAILED, task.trace);
                return MessageStatus.FAILED;
            }
            if (finishCancellation(assistantId)) {
                task.persistCancellation();
                return MessageStatus.CANCELLED;
            }
            return repository.turnStatus(assistantId);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized void cancel(Long assistantId) {
        TurnTask task = tasks.get(assistantId);
        if (task != null) {
            task.cancellation.cancel();
            if (!executor.remove(task)) {
                // 已出队的任务由工作线程确认结束并写回。
                return;
            }
            tasks.remove(assistantId, task);
            task.finishWithoutRag(new CancellationException());
        }
        if (finishCancellation(assistantId) && task != null) {
            task.persistCancellation();
        }
    }

    private boolean finishCancellation(Long assistantId) {
        try {
            if (repository.completeCancellation(assistantId)) {
                log.info("event=TURN_CANCELLED assistantMessageId={}", assistantId);
                return true;
            }
        } catch (RuntimeException failure) {
            log.error(
                    "event=TURN_CANCEL_WRITE_FAILED assistantMessageId={} failureType={}",
                    assistantId,
                    failure.getClass().getSimpleName());
        }
        return false;
    }

    private void persistTrace(Long assistantId, MessageStatus status, RagTrace trace) {
        if (trace == null) return;
        try {
            // 终态更新已经提交。写入失败只记录异常类型，避免泄漏 Trace 正文。
            repository.insertTrace(assistantId, status, json.writeValueAsString(trace));
        } catch (RuntimeException failure) {
            log.warn(
                    "event=TURN_TRACE_WRITE_FAILED assistantMessageId={} failureType={}",
                    assistantId,
                    failure.getClass().getSimpleName());
        }
    }

    private final class TurnTask implements Runnable {
        private final long userId;
        private final Long knowledgeBaseId;
        private final Long conversationId;
        private final TurnResponse turn;
        private final String requestId;
        private final RagTrace.Mode mode;
        private final RagTrace.Configuration configuration;
        private final Consumer<RagTrace> traceConsumer;
        private final long submitted = System.nanoTime();
        private RagTrace trace;
        private final ModelCallCancellation cancellation = new ModelCallCancellation();

        private TurnTask(
                long userId,
                Long knowledgeBaseId,
                Long conversationId,
                TurnResponse turn,
                String requestId,
                RagTrace.Mode mode,
                RagTrace.Configuration configuration,
                Consumer<RagTrace> traceConsumer) {
            this.userId = userId;
            this.knowledgeBaseId = knowledgeBaseId;
            this.conversationId = conversationId;
            this.turn = turn;
            this.requestId = requestId;
            this.mode = mode;
            this.configuration = configuration;
            this.traceConsumer = traceConsumer;
        }

        private void deliverTrace(RagTrace trace) {
            this.trace = trace;
            traceConsumer.accept(trace);
        }

        private void finishWithoutRag(RuntimeException failure) {
            if (trace != null) return;
            try {
                RagTraceCapture capture = new RagTraceCapture(mode);
                capture.configuration(configuration);
                deliverTrace(capture.snapshot(null, failure, submitted));
            } catch (RuntimeException captureFailure) {
                // 未进入 RAG 的轮次也沿用同一 Trace 结构，采集故障不影响轮次终态。
            }
        }

        private void persistCancellation() {
            finishWithoutRag(new CancellationException());
            if (trace == null) return;
            // 取消可能晚于模型返回，但仍早于终态写入。保留已采集的阶段及模型负载。
            Map<RagTrace.Phase, RagTrace.Stage> stages = new EnumMap<>(RagTrace.Phase.class);
            stages.putAll(trace.stages());
            stages.put(
                    RagTrace.Phase.OVERALL,
                    new RagTrace.Stage(
                            RagTrace.State.CANCELLED, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - submitted)));
            RagTrace cancelled = new RagTrace(
                    trace.schemaVersion(),
                    trace.mode(),
                    Map.copyOf(stages),
                    trace.captureFailures(),
                    trace.query(),
                    trace.retrieval(),
                    trace.context(),
                    trace.modelCalls(),
                    new RagTrace.Overall(null, null, CancellationException.class.getSimpleName(), 0),
                    trace.candidateTexts(),
                    trace.configuration(),
                    trace.fallback() == null ? null : trace.fallback().cancelled());
            persistTrace(turn.assistantMessageId(), MessageStatus.CANCELLED, cancelled);
        }

        @Override
        public void run() {
            if (requestId != null) {
                RequestIdContext.set(requestId);
            }
            try {
                cancellation.run(() -> {
                    MessageStatus status = repository.turnStatus(turn.assistantMessageId());
                    if (status == MessageStatus.PROCESSING) {
                        execute(this);
                    } else if (status == MessageStatus.CANCEL_REQUESTED || status == MessageStatus.CANCELLED) {
                        finishWithoutRag(new CancellationException());
                    }
                    return null;
                });
            } catch (CancellationException cancelled) {
                finishWithoutRag(cancelled);
            } catch (RuntimeException failure) {
                finishWithoutRag(failure);
                throw failure;
            } finally {
                Long assistantId = turn.assistantMessageId();
                try {
                    boolean cancelled;
                    synchronized (TurnExecutor.this) {
                        // 清理任务与确认取消互斥，运行过的任务优先保留其实际采集结果。
                        tasks.remove(assistantId, this);
                        cancelled = repository.turnStatus(assistantId) == MessageStatus.CANCEL_REQUESTED
                                && finishCancellation(assistantId);
                    }
                    if (cancelled) {
                        persistCancellation();
                    }
                } catch (RuntimeException failure) {
                    log.error(
                            "event=TURN_CANCEL_STATUS_READ_FAILED assistantMessageId={} failureType={}",
                            assistantId,
                            failure.getClass().getSimpleName());
                } finally {
                    RequestIdContext.clear();
                }
            }
        }
    }

    private void execute(TurnTask task) {
        TurnResponse turn = task.turn;
        Message result;
        try {
            // 提交后在工作线程读取历史，读完再进入检索和生成。
            ModelCallCancellation.checkpoint();
            List<HistoryTurn> generationHistory = historyService.select(task.conversationId, turn.turnId());
            ModelCallCancellation.checkpoint();
            List<HistoryTurn> rewriteHistory = task.configuration.queryRewriteEnabled()
                    ? historyService.selectForRewrite(task.conversationId, turn.turnId())
                    : List.of();
            ModelCallCancellation.checkpoint();
            // 使用提交事务中已校验会话归属的用户 ID，工作线程无需安全上下文。
            MemoryRecallRequest recallRequest = new MemoryRecallRequest(
                    task.userId,
                    turn.question(),
                    generationHistory.reversed().stream()
                            .map(HistoryTurn::question)
                            .toList());
            List<RecalledMemory> memory;
            try {
                memory = memoryRecall.recall(recallRequest);
            } catch (MemoryRecallService.StorageUnavailableException failure) {
                ModelCallCancellation.checkpoint();
                log.warn(
                        "event=TURN_MEMORY_RECALL_DEGRADED assistantMessageId={} failureType={}",
                        turn.assistantMessageId(),
                        failure.getCause().getClass().getSimpleName());
                memory = List.of();
            }
            ModelCallCancellation.checkpoint();
            RagAnswer answer = rag.answerTurn(
                    task.knowledgeBaseId,
                    turn.question(),
                    task.configuration,
                    rewriteHistory,
                    generationHistory,
                    memory,
                    task.mode,
                    task::deliverTrace);
            ModelCallCancellation.checkpoint();
            log.debug(
                    "event=TURN_MEMORY_INJECTION assistantMessageId={} recalled={} injected={}",
                    turn.assistantMessageId(),
                    memory.size(),
                    answer.memoryTrace() == null ? 0 : answer.memoryTrace().injectedCount());
            result = new Message();
            result.setStatus(MessageStatus.valueOf(answer.status().name()));
            result.setContent(answer.answer());
            result.setCitations(json.writeValueAsString(answer.citations()));
            result.setErrorCode(answer.error() == null ? null : answer.error().name());
            if (result.getStatus() == MessageStatus.ANSWERED) {
                MemoryTrace trace = answer.memoryTrace() == null ? MemoryTrace.from(List.of()) : answer.memoryTrace();
                result.setMemoryTrace(json.writeValueAsString(trace));
            }
            result.setCompletedAt(Instant.now());
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            ModelCallCancellation.checkpoint();
            task.finishWithoutRag(failure);
            log.error(
                    "event=TURN_EXECUTION_FAILED assistantMessageId={} failureType={}",
                    turn.assistantMessageId(),
                    failure.getClass().getSimpleName());
            result = failed("TURN_EXECUTION_FAILED");
        }
        try {
            if (repository.completeTurn(turn.assistantMessageId(), result)) {
                persistTrace(turn.assistantMessageId(), result.getStatus(), task.trace);
            } else {
                log.debug("event=TURN_RESULT_DISCARDED assistantMessageId={}", turn.assistantMessageId());
            }
        } catch (RuntimeException failure) {
            log.error(
                    "event=TURN_RESULT_WRITE_FAILED assistantMessageId={} failureType={}",
                    turn.assistantMessageId(),
                    failure.getClass().getSimpleName());
        }
    }

    private static Message failed(String errorCode) {
        Message result = new Message();
        result.setStatus(MessageStatus.FAILED);
        result.setErrorCode(errorCode);
        result.setCitations("[]");
        result.setCompletedAt(Instant.now());
        return result;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
