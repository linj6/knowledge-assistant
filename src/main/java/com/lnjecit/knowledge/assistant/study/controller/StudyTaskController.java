package com.lnjecit.knowledge.assistant.study.controller;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.study.dto.CreateStudyTaskRequest;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskResponse;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/v1/study/tasks")
public class StudyTaskController {
    private final StudyTaskService service;

    public StudyTaskController(StudyTaskService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<StudyTaskResponse> create(
            @Valid @RequestBody CreateStudyTaskRequest request,
            Authentication authentication,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        StudyTaskResponse task = service.create(
                new StudyRequest(
                        AuthPrincipal.requireUserId(authentication),
                        request.knowledgeBaseId(),
                        request.topic(),
                        request.learningGoal(),
                        request.explorationMode(),
                        request.sourceMode()),
                request.confirmsWebEgress());
        httpResponse.setHeader(
                "Location",
                ServletUriComponentsBuilder.fromRequestUri(httpRequest)
                        .path("/{id}")
                        .buildAndExpand(task.id())
                        .toUri()
                        .getRawPath());
        return Result.success(task);
    }

    @GetMapping
    public Result<StudyTaskResponse.Page> list(
            Authentication authentication,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) @Positive Long knowledgeBaseId,
            @RequestParam(required = false) StudyTaskStatus status,
            @RequestParam(required = false) StudySourceMode sourceMode,
            @RequestParam(defaultValue = "1") @Positive int page,
            @RequestParam(defaultValue = "20") @Positive @Max(100) int pageSize) {
        return Result.success(service.list(
                AuthPrincipal.requireUserId(authentication),
                keyword,
                knowledgeBaseId,
                status,
                sourceMode,
                page,
                pageSize));
    }

    @GetMapping("/{id}")
    public Result<StudyTaskResponse> get(@PathVariable @Positive long id, Authentication authentication) {
        return Result.success(service.get(id, AuthPrincipal.requireUserId(authentication)));
    }

    @PostMapping("/{id}/cancel")
    public Result<StudyTaskResponse> cancel(@PathVariable @Positive long id, Authentication authentication) {
        return Result.success(service.cancel(id, AuthPrincipal.requireUserId(authentication)));
    }

    @GetMapping("/{id}/report")
    public Result<JsonNode> report(@PathVariable @Positive long id, Authentication authentication) {
        return Result.success(service.result(id, AuthPrincipal.requireUserId(authentication), false));
    }

    @GetMapping("/{id}/trace")
    public Result<JsonNode> trace(@PathVariable @Positive long id, Authentication authentication) {
        return Result.success(service.result(id, AuthPrincipal.requireUserId(authentication), true));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable @Positive long id, Authentication authentication) {
        service.delete(id, AuthPrincipal.requireUserId(authentication));
        return Result.success(null);
    }
}
