package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record GenerationResult(
        StudyReport report, List<Evidence> injectedEvidence, int budgetExcludedCount, StudyModelCall modelCall) {
    public GenerationResult {
        injectedEvidence = List.copyOf(injectedEvidence);
    }
}
