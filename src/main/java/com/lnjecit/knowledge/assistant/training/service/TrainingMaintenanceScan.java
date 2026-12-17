package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingExecutionMapper.ScanPosition;
import com.lnjecit.knowledge.assistant.training.repository.TrainingExecutionRepository;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class TrainingMaintenanceScan {
    private final TrainingExecutionRepository executions;
    private final TrainingRecovery recovery;
    private final TrainingDispatch dispatch;
    private ScanPosition after;

    TrainingMaintenanceScan(
            TrainingExecutionRepository executions, TrainingRecovery recovery, TrainingDispatch dispatch) {
        this.executions = executions;
        this.recovery = recovery;
        this.dispatch = dispatch;
    }

    @Scheduled(fixedDelayString = "${training.maintenance-scan-delay:PT30S}")
    public void scan() {
        for (long id : executions.maintenanceIds()) {
            recovery.maintain(id);
        }
        // 清理不依赖节点；可换代候选单独推进，避免未实现步骤长期占住扫描窗口。
        List<TrainingExecution> page = executions.scanCandidates(true, after);
        if (page.isEmpty() && after != null) {
            after = null;
            page = executions.scanCandidates(true, null);
        }
        for (TrainingExecution candidate : page) {
            if (recovery.maintain(candidate.id())
                    && dispatch.hasWorker()
                    && dispatch.offerRecovery(candidate, recovery) == TrainingDispatch.OfferResult.REJECTED) {
                // 保留前一条位置，恢复次数只在再次投递并实际领取后增加。
                break;
            }
            after = new ScanPosition(candidate.id(), candidate.createdAt());
        }
    }
}
