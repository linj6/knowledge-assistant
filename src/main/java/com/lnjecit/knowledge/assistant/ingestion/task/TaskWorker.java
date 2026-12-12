package com.lnjecit.knowledge.assistant.ingestion.task;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class TaskWorker {
    private static final Logger LOG = LoggerFactory.getLogger(TaskWorker.class);
    private final TaskService tasks;
    private final TaskProcessor processor;
    private final Duration duration;

    public TaskWorker(TaskService tasks, TaskProcessor processor) {
        this(tasks, processor, new WorkerProperties());
    }

    public TaskWorker(TaskService tasks, TaskProcessor processor, WorkerProperties properties) {
        this.duration = properties.getMaxTaskDuration();
        this.tasks = tasks;
        this.processor = processor;
    }

    public void execute(ClaimedTask task) {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Worker cannot execute inside transaction");
        long started = System.nanoTime();
        ModelCallLog modelLog = ModelCallLog.open("EMBEDDING_BATCH", task.taskId());
        try {
            TaskExecutionContext context = new TaskExecutionContext(duration);
            context.checkTimeout();
            // 发布必须是处理器最后一步；返回后不再按截止时间尝试失败转换。
            processor.process(task, context);
        } catch (RuntimeException failure) {
            // 永不持久化异常正文；条件更新只允许当前且未过期的执行者报告失败。
            TaskExecutionException.Code code = failure instanceof TaskExecutionException known
                    ? known.code()
                    : TaskExecutionException.Code.EXECUTION_FAILED;
            String boundary = "TaskWorker errorCode=" + code.name() + " taskId=" + task.taskId() + " documentId="
                    + task.documentId() + " indexVersionId=" + task.indexVersionId();
            if (failure.getCause() instanceof ModelFailures.SafeModelException
                    || failure instanceof ModelFailures.SafeModelException) {
                FailureLog.model(LOG, "EMBEDDING_BATCH " + boundary, failure);
            } else {
                FailureLog.error(LOG, boundary, failure);
            }
            try {
                tasks.fail(task, code);
            } catch (RuntimeException updateFailure) {
                ImportEvents.warn(
                        LOG,
                        "event=IMPORT_TASK_FAILURE_UPDATE_FAILED taskId={} documentId={} indexVersionId={} errorCode={} exceptionType={} updateExceptionType={} elapsedMs={}",
                        task.taskId(),
                        task.documentId(),
                        task.indexVersionId(),
                        code.name(),
                        failure.getClass().getName(),
                        updateFailure.getClass().getName(),
                        ImportEvents.elapsed(started));
                throw updateFailure;
            }
            ImportEvents.warn(
                    LOG,
                    "event=IMPORT_TASK_FAILED taskId={} documentId={} indexVersionId={} errorCode={} exceptionType={} elapsedMs={}",
                    task.taskId(),
                    task.documentId(),
                    task.indexVersionId(),
                    code.name(),
                    failure.getClass().getName(),
                    ImportEvents.elapsed(started));
        } finally {
            modelLog.close();
        }
        // 处理器返回不代表已发布，不允许在这里标记 SUCCEEDED。
    }
}
