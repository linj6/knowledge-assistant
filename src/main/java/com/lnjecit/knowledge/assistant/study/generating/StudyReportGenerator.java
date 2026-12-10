package com.lnjecit.knowledge.assistant.study.generating;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.Result;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.SynthesisException;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyReport.Content;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import org.springframework.stereotype.Component;

@Component
public class StudyReportGenerator {
    public static final String PROMPT_VERSION = "study-report-v3";
    private final String contract = StudySynthesisModel.loadPrompt(PROMPT_VERSION);
    private final StudySynthesisModel model;

    public StudyReportGenerator(StudySynthesisModel model) {
        this.model = model;
    }

    public GenerationResult generate(StudyPlan plan, ExplorationResult exploration, StudyOutline outline) {
        return generate(plan, exploration, outline, new StudyChatBudget());
    }

    public GenerationResult generate(
            StudyPlan plan, ExplorationResult exploration, StudyOutline outline, StudyChatBudget budget) {
        return generate(plan, exploration, outline, budget, StudySourceMode.LOCAL);
    }

    public GenerationResult generate(
            StudyPlan plan,
            ExplorationResult exploration,
            StudyOutline outline,
            StudyChatBudget budget,
            StudySourceMode source) {
        Result<Content> result = model.call(
                Stage.GENERATING,
                PROMPT_VERSION,
                contract,
                budget.generatingLimits(),
                plan,
                exploration,
                outline,
                StudyCoverage.references(outline),
                Content.class,
                budget,
                source);
        Content content = result.output();
        // 大纲中已记录的缺口必须保留，避免生成阶段静默提高覆盖状态。
        if (!content.gaps().containsAll(outline.gaps())) {
            budget.diagnostic(PROMPT_VERSION, new StudyChatBudget.Violation("MISSING_OUTLINE_GAPS", "/gaps"));
            throw new SynthesisException("MISSING_OUTLINE_GAPS");
        }
        StudyReport report = new StudyReport(content, StudyReport.resolveSources(content, result.evidence()));
        return new GenerationResult(report, result.evidence(), result.budgetExcludedCount(), result.call());
    }
}
