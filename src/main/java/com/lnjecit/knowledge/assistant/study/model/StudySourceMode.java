package com.lnjecit.knowledge.assistant.study.model;

public enum StudySourceMode {
    LOCAL,
    WEB,
    HYBRID;

    public boolean allows(StudyExplorationMode explorationMode, Long knowledgeBaseId) {
        if (this != LOCAL && explorationMode != StudyExplorationMode.DYNAMIC) return false;
        return this == WEB ? knowledgeBaseId == null : knowledgeBaseId != null && knowledgeBaseId > 0;
    }

    public void requireExecutable() {
        if (this != LOCAL) throw new IllegalArgumentException("STUDY_SOURCE_MODE_UNSUPPORTED");
    }
}
