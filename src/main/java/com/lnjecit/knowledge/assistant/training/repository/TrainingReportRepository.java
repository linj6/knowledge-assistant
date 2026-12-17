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

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void save(TrainingReport row, TrainingReport previous) {
        TrainingWrites.requireWrite(
                previous == null ? reportMapper.insertReport(row) : reportMapper.replaceReport(row, previous));
    }

    public Optional<TrainingReport> findReport(long owner, Long taskId) {
        return Optional.ofNullable(reportMapper.findReport(owner, taskId));
    }
}
