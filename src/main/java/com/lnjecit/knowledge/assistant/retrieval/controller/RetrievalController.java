package com.lnjecit.knowledge.assistant.retrieval.controller;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.dto.RetrievalSearchRequest;
import com.lnjecit.knowledge.assistant.retrieval.dto.RetrievalSearchResponse;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/retrieval")
public class RetrievalController {
    private final RetrievalService service;

    private final KnowledgeBaseService knowledgeBases;

    private final RetrievalStrategy defaultStrategy;

    public RetrievalController(RetrievalService service, KnowledgeBaseService knowledgeBases) {
        this(service, knowledgeBases, RetrievalStrategy.HYBRID_RRF);
    }

    @Autowired
    public RetrievalController(
            RetrievalService service,
            KnowledgeBaseService knowledgeBases,
            @Value("${assistant.retrieval.default-strategy:HYBRID_RRF}") RetrievalStrategy defaultStrategy) {
        this.defaultStrategy = defaultStrategy;
        this.service = service;
        this.knowledgeBases = knowledgeBases;
    }

    @PostMapping("/search")
    public Result<RetrievalSearchResponse> search(
            @Valid @RequestBody RetrievalSearchRequest request, Authentication authentication) {
        Long knowledgeBaseId = request.knowledgeBaseId();
        // 在进入业务链路前，使用登录身份校验知识库归属。
        knowledgeBases.requireOwned(knowledgeBaseId, AuthPrincipal.requireUserId(authentication));
        List<RetrievalStrategy> strategies =
                request.strategies() == null ? List.of(defaultStrategy) : request.strategies();
        return Result.success(new RetrievalSearchResponse(
                service.search(knowledgeBaseId, request.query(), strategies, request.resolvedParameters())));
    }
}
