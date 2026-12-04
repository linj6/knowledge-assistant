package com.lnjecit.knowledge.assistant.study.model;

public record ValidationResult(Status status, StudyReport report, String error) {
    public enum Status {
        COMPLETE,
        PARTIAL,
        INVALID
    }
}
