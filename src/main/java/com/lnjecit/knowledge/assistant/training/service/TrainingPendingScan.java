package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper.ScanPosition;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class TrainingPendingScan {
    private final TrainingPendingQueue queue;
    private final TrainingDispatch dispatch;
    private ScanPosition after;

    public TrainingPendingScan(TrainingPendingQueue queue, TrainingDispatch dispatch) {
        this.queue = queue;
        this.dispatch = dispatch;
    }

    @Scheduled(fixedDelayString = "${training.pending-scan-delay:PT5S}")
    public void scan() {
        for (long id : queue.expiredCandidates()) {
            queue.expire(id);
        }
        if (dispatch.hasWorker()) {
            List<TrainingExecution> page = queue.candidates(after);
            if (page.isEmpty() && after != null) {
                after = null;
                page = queue.candidates(null);
            }
            for (TrainingExecution candidate : page) {
                // 查询排除游标本身，拒绝时保留前一条位置供下一轮重查。
                if (dispatch.offerCandidate(candidate) == TrainingDispatch.OfferResult.REJECTED) {
                    break;
                }
                after = new ScanPosition(candidate.id(), candidate.createdAt());
            }
        }
    }
}
