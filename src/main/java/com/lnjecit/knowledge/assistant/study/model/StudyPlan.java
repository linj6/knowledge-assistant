package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record StudyPlan(String learningObjective, List<Subtopic> subtopics) {
    public StudyPlan {
        subtopics = List.copyOf(subtopics);
    }
}
