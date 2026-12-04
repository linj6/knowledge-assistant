package com.lnjecit.knowledge.assistant.study.validating;

import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyReport.Content;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult;
import com.lnjecit.knowledge.assistant.study.model.ValidationResult.Status;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class StudyReportValidator {
    public ValidationResult validate(StudyPlan plan, ExplorationResult exploration, GenerationResult generation) {
        StudyReport report = generation.report();
        if (report == null || report.content() == null) return invalid();
        Content content = report.content();
        Set<String> injected = StudyCoverage.evidenceIds(generation.injectedEvidence());
        StudyOutline structure = content.structure();
        StudyOutline details = new StudyOutline(
                content.overview(),
                content.details(),
                content.relationships(),
                content.learningOrder(),
                content.gaps());
        // 两处子主题说明均独立校验，引用只允许使用生成请求实际注入的证据。
        if (!StudyCoverage.valid(structure, plan, exploration, injected)
                || !StudyCoverage.valid(details, plan, exploration, injected)
                || !StudyCoverage.validDetails(content.details(), content.topics())
                || !report.sources().equals(StudyReport.resolveSources(content, generation.injectedEvidence())))
            return invalid();

        boolean incomplete = !content.gaps().isEmpty() || exploration.status() != ExplorationResult.Status.SUCCESS;
        return new ValidationResult(incomplete ? Status.PARTIAL : Status.COMPLETE, report, null);
    }

    private static ValidationResult invalid() {
        return new ValidationResult(Status.INVALID, null, "INVALID_STUDY_REPORT");
    }
}
