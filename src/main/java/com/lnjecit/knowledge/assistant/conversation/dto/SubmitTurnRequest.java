package com.lnjecit.knowledge.assistant.conversation.dto;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record SubmitTurnRequest(
        @NotNull UUID turnId,
        String question,
        Boolean detailedTrace,
        RetrievalStrategy strategy,
        Boolean queryRewriteEnabled) {}
