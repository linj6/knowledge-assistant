package com.lnjecit.knowledge.assistant.memory.dto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 近期历史仅包含用户问题，按由近到远排列。 */
public record MemoryRecallRequest(long userId, String query, List<String> recentUserQuestions) {
    public MemoryRecallRequest {
        Objects.requireNonNull(query, "query");
        recentUserQuestions = Collections.unmodifiableList(new ArrayList<>(recentUserQuestions));
    }
}
