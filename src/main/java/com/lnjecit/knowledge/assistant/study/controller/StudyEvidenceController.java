package com.lnjecit.knowledge.assistant.study.controller;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.CitationEvidenceResponse;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskService;
import jakarta.validation.constraints.Positive;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/v1/study/tasks")
public class StudyEvidenceController {
    private final StudyTaskService service;
    private final KnowledgeBaseService knowledgeBases;
    private final DocumentQueryService documents;

    public StudyEvidenceController(
            StudyTaskService service, KnowledgeBaseService knowledgeBases, DocumentQueryService documents) {
        this.service = service;
        this.knowledgeBases = knowledgeBases;
        this.documents = documents;
    }

    @GetMapping("/{id}/evidence/{evidenceId}")
    public Result<CitationEvidenceResponse> evidence(
            @PathVariable @Positive long id, @PathVariable String evidenceId, Authentication authentication) {
        long userId = AuthPrincipal.requireUserId(authentication);
        // 先验证任务归属，证据的资料身份只从已保存的报告中获取。
        JsonNode report = service.result(id, userId, false);
        for (JsonNode source : report.path("sources")) {
            if (!evidenceId.equals(source.path("evidenceId").asString())) continue;
            long kbId = source.path("knowledgeBaseId").asLong(0);
            long documentId = source.path("documentId").asLong(0);
            long versionId = source.path("indexVersionId").asLong(0);
            long chunkId = source.path("chunkId").asLong(0);
            if (kbId <= 0 || documentId <= 0 || versionId <= 0 || chunkId <= 0) break;
            knowledgeBases.requireOwned(kbId, userId);
            return Result.success(documents.publishedEvidence(kbId, documentId, versionId, chunkId));
        }
        throw new BusinessException(CommonErrorCode.NOT_FOUND);
    }
}
