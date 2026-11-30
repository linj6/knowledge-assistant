package com.lnjecit.knowledge.assistant.conversation.service;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.dto.TurnResponse;
import com.lnjecit.knowledge.assistant.conversation.entity.Message;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageStatus;
import com.lnjecit.knowledge.assistant.conversation.repository.ConversationRepository;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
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
import java.util.List;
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
        return dispatch(userId, knowledgeBaseId, conversationId, turn, RagTrace.Mode.BASIC, trace -> {});
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public synchronized MessageStatus dispatch(
            long userId,
            Long knowledgeBaseId,
            Long conversationId,
            TurnResponse turn,
            RagTrace.Mode mode,
            Consumer<RagTrace> traceConsumer) {
        Long assistantId = turn.assistantMessageId();
        // 投递与取消互斥。若取消先于投递，已提交的状态会阻止任务启动。
        MessageStatus status = repository.turnStatus(assistantId);
        if (status != MessageStatus.PROCESSING) {
            return status;
        }
        TurnTask task = new TurnTask(
                userId, knowledgeBaseId, conversationId, turn, RequestIdContext.current(), mode, traceConsumer);
        tasks.put(assistantId, task);
        try {
            executor.execute(task);
            return MessageStatus.PROCESSING;
        } catch (RejectedExecutionException rejected) {
            tasks.remove(assistantId, task);
            task.finishWithoutRag(rejected);
            log.warn("event=TURN_TASK_REJECTED assistantMessageId={}", assistantId);
            if (repository.completeTurn(assistantId, failed("TURN_EXECUTOR_REJECTED"))) {
                return MessageStatus.FAILED;
            }
            return repository.turnStatus(assistantId);
        }
    }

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
        finishCancellation(assistantId);
    }

    private void finishCancellation(Long assistantId) {
        try {
            if (repository.completeCancellation(assistantId)) {
                log.info("event=TURN_CANCELLED assistantMessageId={}", assistantId);
            }
        } catch (RuntimeException failure) {
            log.error(
                    "event=TURN_CANCEL_WRITE_FAILED assistantMessageId={} failureType={}",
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
        private final Consumer<RagTrace> traceConsumer;
        private final long submitted = System.nanoTime();
        private boolean traceDelivered;
        private final ModelCallCancellation cancellation = new ModelCallCancellation();

        private TurnTask(
                long userId,
                Long knowledgeBaseId,
                Long conversationId,
                TurnResponse turn,
                String requestId,
                RagTrace.Mode mode,
                Consumer<RagTrace> traceConsumer) {
            this.userId = userId;
            this.knowledgeBaseId = knowledgeBaseId;
            this.conversationId = conversationId;
            this.turn = turn;
            this.requestId = requestId;
            this.mode = mode;
            this.traceConsumer = traceConsumer;
        }

        private void deliverTrace(RagTrace trace) {
            traceDelivered = true;
            traceConsumer.accept(trace);
        }

        private void finishWithoutRag(RuntimeException failure) {
            if (traceDelivered) return;
            try {
                deliverTrace(new RagTraceCapture(mode).snapshot(null, failure, submitted));
            } catch (RuntimeException captureFailure) {
                // 未进入 RAG 的轮次也沿用同一 Trace 结构，采集故障不影响轮次终态。
            }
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
                tasks.remove(assistantId, this);
                try {
                    if (repository.turnStatus(assistantId) == MessageStatus.CANCEL_REQUESTED) {
                        finishCancellation(assistantId);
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
            List<HistoryTurn> history = historyService.select(task.conversationId, turn.turnId());
            ModelCallCancellation.checkpoint();
            // 使用提交事务中已校验会话归属的用户 ID，工作线程无需安全上下文。
            List<RecalledMemory> memory;
            try {
                memory = memoryRecall.recall(task.userId, turn.question());
            } catch (MemoryRecallService.StorageUnavailableException failure) {
                log.warn(
                        "event=TURN_MEMORY_RECALL_DEGRADED assistantMessageId={} failureType={}",
                        turn.assistantMessageId(),
                        failure.getCause().getClass().getSimpleName());
                memory = List.of();
            }
            ModelCallCancellation.checkpoint();
            RagAnswer answer = rag.answer(
                    task.knowledgeBaseId,
                    turn.question(),
                    RetrievalStrategy.HYBRID_RRF,
                    null,
                    history,
                    memory,
                    task.mode,
                    task::deliverTrace);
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
            task.finishWithoutRag(failure);
            log.error(
                    "event=TURN_EXECUTION_FAILED assistantMessageId={} failureType={}",
                    turn.assistantMessageId(),
                    failure.getClass().getSimpleName());
            result = failed("TURN_EXECUTION_FAILED");
        }
        try {
            if (!repository.completeTurn(turn.assistantMessageId(), result)) {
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
