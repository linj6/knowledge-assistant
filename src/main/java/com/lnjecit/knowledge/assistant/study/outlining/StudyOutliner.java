package com.lnjecit.knowledge.assistant.study.outlining;

import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.Result;
import com.lnjecit.knowledge.assistant.study.StudySynthesisModel.SynthesisException;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.OutlineResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class StudyOutliner {
    public static final String PROMPT_VERSION = "study-outlining-v1";
    private static final int MAX_OUTPUT_TOKENS = 4096;
    private final String contract = StudySynthesisModel.loadPrompt(PROMPT_VERSION);
    private final StudySynthesisModel model;

    public StudyOutliner(StudySynthesisModel model) {
        this.model = model;
    }

    public OutlineResult outline(StudyPlan plan, ExplorationResult exploration) {
        Result<StudyOutline> result = model.call(
                PROMPT_VERSION, contract, MAX_OUTPUT_TOKENS, plan, exploration, null, Set.of(), StudyOutline.class);
        if (!StudyCoverage.valid(result.output(), plan, exploration, StudyCoverage.evidenceIds(result.evidence()))) {
            throw new SynthesisException("INVALID_STUDY_OUTLINE");
        }
        return new OutlineResult(result.output(), result.evidence(), result.budgetExcludedCount(), result.call());
    }
}
