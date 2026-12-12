package com.lnjecit.knowledge.assistant.study.service;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog.TaskContext;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyExecutionObserver;
import com.lnjecit.knowledge.assistant.study.StudyWorkflowService;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskTrace;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Node;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Component
public class StudyTaskExecutor {
    private static final Logger LOG = LoggerFactory.getLogger(StudyTaskExecutor.class);
    private final StudyTaskMapper tasks;
    private final StudyTaskResultMapper results;
    private final StudyWorkflowService workflow;
    private final JsonMapper json;
    private final StudyResultProtocol protocol;
    private final TransactionTemplate writes;
    private final Duration timeLimit;
    private final Duration chatTimeout;
    private final ThreadPoolExecutor workers;
    private final Map<Long, Work> local = new ConcurrentHashMap<>();

    public StudyTaskExecutor(
            StudyTaskMapper tasks,
            StudyTaskResultMapper results,
            StudyWorkflowService workflow,
            JsonMapper json,
            PlatformTransactionManager transactions,
            @Value("${assistant.study.worker-threads:1}") int threads,
            @Value("${assistant.study.queue-capacity:8}") int capacity,
            @Value("${assistant.study.execution-timeout:600s}") Duration timeLimit,
            @Value("${assistant.study.chat-timeout:180s}") Duration chatTimeout) {
        if (timeLimit.isNegative() || timeLimit.isZero() || chatTimeout.isNegative() || chatTimeout.isZero()) {
            throw new IllegalArgumentException("专题学习超时配置必须为正数");
        }
        this.tasks = tasks;
        this.results = results;
        this.workflow = workflow;
        this.json = json;
        this.protocol = new StudyResultProtocol(json);
        this.timeLimit = timeLimit;
        this.chatTimeout = chatTimeout;
        writes = new TransactionTemplate(transactions);
        writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        workers = new ThreadPoolExecutor(
                threads,
                threads,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().name("study-task-", 1).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public boolean submit(long taskId) {
        Work work = new Work(taskId);
        if (local.putIfAbsent(taskId, work) != null) return true;
        try {
            workers.execute(work);
            if (work.cancelled && workers.remove(work)) local.remove(taskId, work);
            return true;
        } catch (RejectedExecutionException rejected) {
            local.remove(taskId, work);
            writes.executeWithoutResult(tx -> tasks.failPending(taskId, "TASK_QUEUE_REJECTED", "专题学习执行队列已满或已关闭"));
            return false;
        }
    }

    void cancelLocal(long taskId) {
        Work work = local.get(taskId);
        if (work == null) return;
        work.cancelled = true;
        work.cancellation.cancel();
        if (workers.remove(work)) local.remove(taskId, work);
    }

    private final class Work implements Runnable {
        private final long id;
        private final TaskContext logContext;
        private final ModelCallCancellation cancellation = new ModelCallCancellation();
        private volatile boolean cancelled;

        private Work(long id) {
            this.id = id;
            this.logContext = new TaskContext(Long.toString(id), RequestIdContext.current());
        }

        @Override
        public void run() {
            try {
                logContext.run(() -> {
                    execute(id, cancellation);
                    return null;
                });
            } finally {
                local.remove(id, this);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        workers.shutdown();
    }

    private void execute(long taskId, ModelCallCancellation cancellation) {
        Progress progress = null;
        try {
            // 只有数据库抢占成功的工作线程才读取参数并调用模型。
            if (tasks.startPending(taskId) == 0) return;
            StudyTask task = tasks.selectById(taskId);
            Progress execution = new Progress(taskId, task);
            progress = execution;
            StudyRequest request = new StudyRequest(
                    task.getOwnerUserId(),
                    task.getKnowledgeBaseId(),
                    task.getTopic(),
                    task.getLearningGoal(),
                    task.getExplorationMode(),
                    task.getSourceMode());
            StudyRequest.validate(request);
            if (task.getId() == null
                    || task.getId() != taskId
                    || task.getSourceMode() != request.sourceMode()
                    || task.getExplorationMode() != request.explorationMode()) {
                throw new IllegalStateException("INVALID_STUDY_TASK");
            }
            StudyChatBudget budget = StudyChatBudget.business(
                    task.getExplorationMode() == StudyExplorationMode.DYNAMIC, chatTimeout, execution, taskId);
            StudyWorkflowResult outcome = cancellation.run(() -> workflow.execute(request, budget, execution));
            for (Node node : outcome.trace().nodes()) {
                progress.record(node);
                if (node.error() != null && node.diagnostic() != null) {
                    LOG.warn(
                            "event=STUDY_NODE_DIAGNOSTIC taskId={} stage={} errorCode={} rule={} path={}",
                            taskId,
                            node.stage(),
                            node.error(),
                            node.diagnostic().rule(),
                            node.diagnostic().path());
                }
            }
            StudyTaskStatus status = StudyTaskStatus.valueOf(outcome.status().name());
            String error = status == StudyTaskStatus.FAILED ? progress.failureCode() : null;
            String message = error == null ? null : "TASK_TIMEOUT".equals(error) ? "专题学习执行超时" : "专题学习执行失败";
            finish(execution, status, error, message, outcome);
        } catch (RuntimeException failure) {
            boolean cancelled = failure instanceof CancellationException;
            if (!cancelled) {
                LOG.warn(
                        "专题学习任务处理失败 taskId={} type={}",
                        taskId,
                        failure.getClass().getSimpleName());
            }
            if (progress != null) {
                try {
                    finish(progress, StudyTaskStatus.FAILED, "TASK_PERSISTENCE_FAILED", "专题学习执行结果写入失败", null);
                } catch (RuntimeException recoveryFailure) {
                    LOG.warn(
                            "专题学习任务失败状态写入失败 taskId={} type={}",
                            taskId,
                            recoveryFailure.getClass().getSimpleName());
                }
            }
        }
    }

    private void finish(
            Progress progress, StudyTaskStatus status, String error, String message, StudyWorkflowResult outcome) {
        writes.executeWithoutResult(tx -> {
            // 同一行锁串行化取消、扫描和结果提交，结果写入失败时一并回滚终态。
            StudyTask task = tasks.lockTask(progress.taskId);
            if (task == null) return;
            StudyTaskStatus finalStatus = task.getStatus();
            if (finalStatus == StudyTaskStatus.RUNNING || finalStatus == StudyTaskStatus.CANCEL_REQUESTED) {
                if (outcome != null) progress.save();
                finalStatus = tasks.finishExecution(progress.taskId, status, error, message, progress.deadline);
            } else if (!"TASK_TIMEOUT".equals(task.getErrorCode())
                    && !(finalStatus == StudyTaskStatus.CANCELLED && task.getCancelRequestedAt() != null)) {
                return;
            }
            if (outcome == null) return;
            // 数据库裁决终态后才决定是否保留报告及证据正文。
            boolean delivered = finalStatus == StudyTaskStatus.SUCCESS || finalStatus == StudyTaskStatus.PARTIAL;
            List<Evidence> evidence = delivered ? outcome.trace().exploration().evidence() : List.of();
            if (task.getId() == null
                    || task.getId() != progress.taskId
                    || !Objects.equals(task.getOwnerUserId(), progress.claimed.getOwnerUserId())
                    || task.getSourceMode() != progress.claimed.getSourceMode()
                    || task.getExplorationMode() != progress.claimed.getExplorationMode()
                    || !Objects.equals(task.getKnowledgeBaseId(), progress.claimed.getKnowledgeBaseId())) {
                throw new IllegalStateException("INVALID_STUDY_TASK");
            }
            StudyTaskResult result = protocol.encode(
                    task,
                    delivered ? Objects.requireNonNull(outcome.report()) : null,
                    json.valueToTree(StudyTaskTrace.from(outcome.trace(), task.getSourceMode())),
                    evidence);
            results.insert(result);
        });
    }

    private record NodeProgress(String status, Instant startedAt, Long elapsedMillis, String error) {}

    private final class Progress implements StudyExecutionObserver {
        private final long taskId;
        private final Instant deadline;
        private final StudyTask claimed;
        private final Map<Stage, NodeProgress> nodes = new EnumMap<>(Stage.class);
        private Stage stage;

        private Progress(long taskId, StudyTask claimed) {
            this.taskId = taskId;
            this.claimed = claimed;
            this.deadline = claimed.getStartedAt().plus(timeLimit);
        }

        @Override
        public void checkpoint() {
            limitChatTimeout(chatTimeout);
        }

        @Override
        public Duration limitChatTimeout(Duration configured) {
            StudyTask task = tasks.selectById(taskId);
            if (task == null || task.getStatus() != StudyTaskStatus.RUNNING) throw new Stopped("TASK_INACTIVE");
            ModelCallCancellation.checkpoint();
            Duration remaining = Duration.between(Instant.now(), deadline);
            if (remaining.toMillis() <= 0) throw new Stopped("TASK_TIMEOUT");
            return remaining.compareTo(configured) < 0 ? remaining : configured;
        }

        @Override
        public void started(Stage next) {
            stage = next;
            nodes.put(stage, new NodeProgress("RUNNING", Instant.now(), null, null));
            publish();
        }

        @Override
        public void completed(Node node) {
            record(node);
            // 提前结束及正常校验结束时，由最终结果事务提交最后一个节点。
            boolean terminal = node.stage() == Stage.VALIDATING
                    || (node.stage() == Stage.EXPLORING
                            && ("EMPTY_RESULT".equals(node.status()) || "FAILED".equals(node.status())));
            if (!terminal) publish();
        }

        private void record(Node node) {
            NodeProgress previous = nodes.get(node.stage());
            nodes.put(
                    node.stage(),
                    new NodeProgress(
                            node.status(),
                            previous == null ? null : previous.startedAt(),
                            "SKIPPED".equals(node.status()) ? null : node.elapsedMillis(),
                            node.error()));
            if (!"SKIPPED".equals(node.status())) stage = node.stage();
        }

        private String failureCode() {
            for (String code : List.of("TASK_TIMEOUT", "STUDY_WEB_UNAVAILABLE")) {
                if (nodes.values().stream().anyMatch(node -> code.equals(node.error()))) return code;
            }
            return "WORKFLOW_FAILED";
        }

        private void publish() {
            if (save() == 0) throw new Stopped("TASK_INACTIVE");
        }

        private int save() {
            return tasks.updateActiveProgress(taskId, stage, json.writeValueAsString(nodes));
        }
    }
}
