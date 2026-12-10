package com.lnjecit.knowledge.assistant.study.outlining;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget;
import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.Result;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.SynthesisException;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class StudyOutliner {
    public static final String PROMPT_VERSION = "study-outlining-v3";
    private final String contract = StudySynthesisModel.loadPrompt(PROMPT_VERSION);
    private final StudySynthesisModel model;

    public StudyOutliner(StudySynthesisModel model) {
        this.model = model;
    }

    public OutlineResult outline(StudyPlan plan, ExplorationResult exploration) {
        return outline(plan, exploration, new StudyChatBudget());
    }

    public OutlineResult outline(StudyPlan plan, ExplorationResult exploration, StudyChatBudget budget) {
        return outline(plan, exploration, budget, StudySourceMode.LOCAL);
    }

    public OutlineResult outline(
            StudyPlan plan, ExplorationResult exploration, StudyChatBudget budget, StudySourceMode source) {
        Result<StudyOutline> result = model.call(
                Stage.OUTLINING,
                PROMPT_VERSION,
                contract,
                budget.outliningLimits(),
                plan,
                exploration,
                null,
                Set.of(),
                StudyOutline.class,
                budget,
                source);
        StudyChatBudget.Violation violation =
                StudyCoverage.violation(result.output(), plan, StudyCoverage.evidenceIds(result.evidence()), "/topics");
        if (violation != null) {
            budget.diagnostic(PROMPT_VERSION, violation);
            throw new SynthesisException("INVALID_STUDY_OUTLINE");
        }
        return new OutlineResult(result.output(), result.evidence(), result.budgetExcludedCount(), result.call());
    }
}
