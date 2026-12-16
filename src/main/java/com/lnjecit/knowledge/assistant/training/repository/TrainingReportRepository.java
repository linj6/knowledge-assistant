package com.lnjecit.knowledge.assistant.training.repository;

import com.lnjecit.knowledge.assistant.training.entity.TrainingReport;
import com.lnjecit.knowledge.assistant.training.mapper.TrainingReportMapper;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class TrainingReportRepository {
    private final TrainingReportMapper reportMapper;

    public TrainingReportRepository(TrainingReportMapper reportMapper) {
        this.reportMapper = reportMapper;
    }

    public Optional<TrainingReport> findReport(long owner, Long taskId) {
        return Optional.ofNullable(reportMapper.findReport(owner, taskId));
    }
}
