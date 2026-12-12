package com.lnjecit.knowledge.assistant.study.generating;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.Result;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.GenerationResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Gap;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyReport.Content;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
        Content generated = result.output();
        // 先保留大纲缺口原文，再追加新缺口，由报告校验检查合并后的覆盖状态。
        Set<Gap> gaps = new LinkedHashSet<>(outline.gaps());
        gaps.addAll(generated.gaps());
        Content content = new Content(
                generated.overview(),
                generated.topics(),
                generated.details(),
                generated.relationships(),
                generated.learningOrder(),
                List.copyOf(gaps));
        StudyReport report = new StudyReport(content, StudyReport.resolveSources(content, result.evidence()));
        return new GenerationResult(report, result.evidence(), result.budgetExcludedCount(), result.call());
    }
}
