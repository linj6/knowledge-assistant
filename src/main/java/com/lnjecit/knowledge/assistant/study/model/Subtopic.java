package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record Subtopic(String title, String objective, List<String> queries) {
    public Subtopic {
        queries = List.copyOf(queries);
    }
}
