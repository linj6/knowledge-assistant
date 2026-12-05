package com.lnjecit.knowledge.assistant.study.service;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyExecutionObserver;
import com.lnjecit.knowledge.assistant.study.StudyWorkflowService;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskTrace;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Node;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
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
    private final TransactionTemplate writes;
    private final Duration timeLimit;
    private final Duration chatTimeout;
    private final ThreadPoolExecutor workers;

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
        try {
            workers.execute(() -> execute(taskId));
            return true;
        } catch (RejectedExecutionException rejected) {
            writes.executeWithoutResult(tx -> tasks.failPending(taskId, "TASK_QUEUE_REJECTED", "专题学习执行队列已满或已关闭"));
            return false;
        }
    }

    @PreDestroy
    void shutdown() {
        workers.shutdown();
    }

    private void execute(long taskId) {
        boolean claimed = false;
        try {
            // 只有数据库抢占成功的工作线程才读取参数并调用模型。
            claimed = tasks.startPending(taskId) == 1;
            if (!claimed) return;
            StudyTask task = tasks.selectById(taskId);
            Progress progress = new Progress(taskId, task.getStartedAt().plus(timeLimit));
            StudyRequest request = new StudyRequest(
                    task.getOwnerUserId(),
                    task.getKnowledgeBaseId(),
                    task.getTopic(),
                    task.getLearningGoal(),
                    task.getExplorationMode());
            StudyChatBudget budget = StudyChatBudget.business(
                    task.getExplorationMode() == StudyExplorationMode.DYNAMIC, chatTimeout, progress);
            StudyWorkflowResult outcome = workflow.execute(request, budget, progress);
            StudyTaskResult result = new StudyTaskResult();
            result.setTaskId(taskId);
            result.setSchemaVersion(1);
            if (outcome.status() == StudyWorkflowResult.Status.SUCCESS
                    || outcome.status() == StudyWorkflowResult.Status.PARTIAL) {
                result.setReport(json.writeValueAsString(outcome.report()));
            }
            result.setTrace(json.writeValueAsString(StudyTaskTrace.from(outcome.trace())));
            for (Node node : outcome.trace().nodes()) {
                progress.record(node);
            }
            StudyTaskStatus status = StudyTaskStatus.valueOf(outcome.status().name());
            String error = status == StudyTaskStatus.FAILED ? progress.failureCode() : null;
            String message = error == null ? null : "TASK_TIMEOUT".equals(error) ? "专题学习执行超时" : "专题学习执行失败";
            // 进度更新先锁定活动任务行，终态和结果随后在同一事务中写入。
            writes.executeWithoutResult(tx -> {
                if (progress.save() == 0 || tasks.finishActive(taskId, status, error, message) == 0) return;
                results.insert(result);
            });
        } catch (RuntimeException failure) {
            LOG.warn("专题学习任务处理失败 taskId={} type={}", taskId, failure.getClass().getSimpleName());
            if (claimed) {
                try {
                    writes.executeWithoutResult(tx -> tasks.finishActive(
                            taskId, StudyTaskStatus.FAILED, "TASK_PERSISTENCE_FAILED", "专题学习执行结果写入失败"));
                } catch (RuntimeException recoveryFailure) {
                    LOG.warn(
                            "专题学习任务失败状态写入失败 taskId={} type={}",
                            taskId,
                            recoveryFailure.getClass().getSimpleName());
                }
            }
        }
    }

    private record NodeProgress(String status, Instant startedAt, Long elapsedMillis, String error) {}

    private final class Progress implements StudyExecutionObserver {
        private final long taskId;
        private final Instant deadline;
        private final Map<Stage, NodeProgress> nodes = new EnumMap<>(Stage.class);
        private Stage stage;

        private Progress(long taskId, Instant deadline) {
            this.taskId = taskId;
            this.deadline = deadline;
        }

        @Override
        public void checkpoint() {
            limitChatTimeout(chatTimeout);
        }

        @Override
        public Duration limitChatTimeout(Duration configured) {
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
                            node.elapsedMillis(),
                            node.error()));
            if (!"SKIPPED".equals(node.status())) stage = node.stage();
        }

        private String failureCode() {
            return nodes.values().stream().anyMatch(node -> "TASK_TIMEOUT".equals(node.error()))
                    ? "TASK_TIMEOUT"
                    : "WORKFLOW_FAILED";
        }

        private void publish() {
            if (save() == 0) throw new Stopped("TASK_INACTIVE");
        }

        private int save() {
            return tasks.updateActiveProgress(taskId, stage, json.writeValueAsString(nodes));
        }
    }
}
