package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record OutlineResult(
        StudyOutline outline, List<Evidence> injectedEvidence, int budgetExcludedCount, StudyModelCall modelCall) {
    public OutlineResult {
        injectedEvidence = List.copyOf(injectedEvidence);
    }
}
