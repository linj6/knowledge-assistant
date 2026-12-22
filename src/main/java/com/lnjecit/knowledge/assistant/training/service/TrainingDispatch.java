package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import jakarta.annotation.PreDestroy;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;

@Component
public class TrainingDispatch {
    private static final Logger LOG = LoggerFactory.getLogger(TrainingDispatch.class);
    private final ObjectProvider<Worker> workers;
    private final TrainingPendingQueue queue;
    private final TrainingExecutionPolicy policy;

    enum OfferResult {
        SUBMITTED,
        ALREADY_SCHEDULED,
        UNSUPPORTED,
        UNAVAILABLE,
        REJECTED,
        FAILED
    }

    OfferResult offerRecovery(TrainingExecution candidate, TrainingRecovery recovery) {
        long id = candidate.id();
        return offer(new Delivery(id, true), candidate, worker -> recovery.recover(id, worker::supports)
                .ifPresent(worker::execute));
    }

    OfferResult offerCandidate(TrainingExecution candidate) {
        return offerPending(candidate.id(), candidate);
    }

    private record Delivery(long id, boolean recovery) {}

    private final Set<Delivery> scheduled = new HashSet<>();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(
            2,
            2,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8),
            new CustomizableThreadFactory("training-worker-"),
            new ThreadPoolExecutor.AbortPolicy());

    public interface Worker {
        void execute(TrainingExecution execution);

        default boolean available() {
            return true;
        }

        default boolean supportsDynamicChain() {
            return false;
        }

        default boolean supports(TrainingExecution execution) {
            // 正式受理与领取必须由 Worker 显式声明支持的 Action/Step。
            return false;
        }
    }

    public TrainingDispatch(
            ObjectProvider<Worker> workers, TrainingPendingQueue queue, TrainingExecutionPolicy policy) {
        this.workers = workers;
        this.queue = queue;
        this.policy = policy;
    }

    boolean formalDynamicEnabled() {
        return policy.enabled();
    }

    void requireDynamicOperation() {
        if (!policy.permitsDynamic()) throw TrainingPlanService.ineligible();
    }

    boolean canAdmit(TrainingExecution row) {
        if (!TrainingActionMatrix.business(row.action(), row.currentStep())) return false;
        if (!TrainingActionMatrix.dynamic(row.action(), row.currentStep())) return true;
        if (policy.internal()) return true;
        if (!policy.enabled()) return false;
        Worker worker = workers.getIfAvailable();
        return worker != null && worker.available() && worker.supportsDynamicChain() && worker.supports(row);
    }

    void requireSupported(TrainingExecution row) {
        if (!canAdmit(row)) throw TrainingPlanService.ineligible();
    }

    boolean hasWorker() {
        Worker worker = workers.getIfAvailable();
        return worker != null && worker.available();
    }

    void afterCommit(long id) {
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        offer(id);
                    }
                });
    }

    void offer(long id) {
        offerPending(id, null);
    }

    private OfferResult offerPending(long id, TrainingExecution candidate) {
        return offer(new Delivery(id, false), candidate, worker -> queue.claim(id, worker::supports)
                .ifPresent(worker::execute));
    }

    private synchronized OfferResult offer(
            Delivery id, TrainingExecution candidate, java.util.function.Consumer<Worker> work) {
        try {
            Worker worker = workers.getIfAvailable();
            if (worker == null || !worker.available() || pool.isShutdown()) {
                return OfferResult.UNAVAILABLE;
            }
            // 扫描快照只用于避免无效投递，领取事务仍核对最新动作和步骤。
            if (candidate != null && !worker.supports(candidate)) {
                return OfferResult.UNSUPPORTED;
            }
            if (!scheduled.add(id)) {
                return OfferResult.ALREADY_SCHEDULED;
            }
            try {
                pool.execute(() -> run(id, () -> work.accept(worker)));
                return OfferResult.SUBMITTED;
            } catch (RuntimeException ex) {
                scheduled.remove(id);
                logDeferred(id, ex);
                return ex instanceof RejectedExecutionException ? OfferResult.REJECTED : OfferResult.FAILED;
            }
        } catch (RuntimeException ex) {
            logDeferred(id, ex);
            return OfferResult.FAILED;
        }
    }

    private void logDeferred(Delivery id, RuntimeException ex) {
        LOG.warn(
                "Training dispatch deferred, executionId={}, type={}",
                id.id(),
                ex.getClass().getSimpleName());
    }

    private void run(Delivery id, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException ex) {
            LOG.warn(
                    "Training execution interrupted, executionId={}, type={}",
                    id.id(),
                    ex.getClass().getSimpleName());
        } finally {
            synchronized (this) {
                scheduled.remove(id);
            }
        }
    }

    @PreDestroy
    void stop() {
        // 尚未开始的任务未被领取，关闭后继续由数据库补扫。
        pool.shutdownNow();
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            scheduled.clear();
        }
    }
}
