package com.lnjecit.knowledge.assistant.study.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.dto.CitationEvidenceResponse;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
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
    public Result<?> evidence(
            @PathVariable @Positive long id, @PathVariable String evidenceId, Authentication authentication) {
        long userId = AuthPrincipal.requireUserId(authentication);
        StudyTaskService.EvidenceReference reference = service.evidence(id, userId, evidenceId);
        Evidence web = reference.webSnapshot();
        if (web != null) {
            return Result.success(new WebEvidenceResponse(web.source(), web.id(), web.content(), web.web()));
        }

        JsonNode source = reference.source();
        long kbId = source.path("knowledgeBaseId").asLong(0);
        long documentId = source.path("documentId").asLong(0);
        long versionId = source.path("indexVersionId").asLong(0);
        long chunkId = source.path("chunkId").asLong(0);
        if (kbId <= 0 || documentId <= 0 || versionId <= 0 || chunkId <= 0) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        knowledgeBases.requireOwned(kbId, userId);
        return Result.success(new LocalEvidenceResponse(
                Evidence.Source.LOCAL_KNOWLEDGE, documents.publishedEvidence(kbId, documentId, versionId, chunkId)));
    }

    private record LocalEvidenceResponse(Evidence.Source source, @JsonUnwrapped CitationEvidenceResponse evidence) {}

    private record WebEvidenceResponse(
            Evidence.Source source, String evidenceId, String content, Evidence.WebMetadata web) {}
}
