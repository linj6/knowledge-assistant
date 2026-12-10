package com.lnjecit.knowledge.assistant.study.validating;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Violation;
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
        return validate(plan, exploration, generation, new StudyChatBudget());
    }

    public ValidationResult validate(
            StudyPlan plan, ExplorationResult exploration, GenerationResult generation, StudyChatBudget budget) {
        if (!exploration.evidence().containsAll(generation.injectedEvidence())
                || StudyCoverage.evidenceIds(generation.injectedEvidence()).size()
                        != generation.injectedEvidence().size()) {
            return invalid(budget, new Violation("EVIDENCE_NOT_IN_TASK_SNAPSHOT", "/sources"));
        }
        return validate(plan, generation, budget);
    }

    public ValidationResult validate(StudyPlan plan, GenerationResult generation, StudyChatBudget budget) {
        StudyReport report = generation.report();
        if (report == null || report.content() == null)
            return invalid(budget, new Violation("MISSING_REPORT_CONTENT", "/"));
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
        Violation violation = StudyCoverage.violation(structure, plan, injected, "/topics");
        if (violation == null) violation = StudyCoverage.violation(details, plan, injected, "/details");
        if (violation == null) violation = StudyCoverage.detailsViolation(content.details(), content.topics());
        if (violation != null) return invalid(budget, violation);
        if (!report.sources().equals(StudyReport.resolveSources(content, generation.injectedEvidence()))) {
            return invalid(budget, new Violation("UNRESOLVED_SOURCES", "/sources"));
        }

        boolean incomplete = !content.gaps().isEmpty();
        return new ValidationResult(incomplete ? Status.PARTIAL : Status.COMPLETE, report, null);
    }

    private static ValidationResult invalid(StudyChatBudget budget, Violation violation) {
        budget.diagnostic("validating", violation);
        return new ValidationResult(Status.INVALID, null, "INVALID_STUDY_REPORT");
    }
}
