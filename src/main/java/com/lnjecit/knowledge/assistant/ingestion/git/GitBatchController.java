package com.lnjecit.knowledge.assistant.ingestion.git;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.Batch;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.CreateRequest;
import com.lnjecit.knowledge.assistant.ingestion.git.GitBatchService.Detail;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Submission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/knowledge-bases/{kbId}/git-import-batches")
public class GitBatchController {
    private final GitBatchService batches;
    private final GitImportService imports;

    public GitBatchController(GitBatchService batches, GitImportService imports) {
        this.batches = batches;
        this.imports = imports;
    }

    public record SubmitRequest(@NotNull @PositiveOrZero Long revision) {}

    @PostMapping
    public Result<Detail> create(
            @PathVariable Long kbId, @Valid @RequestBody CreateRequest request, Authentication authentication) {
        long userId = AuthPrincipal.requireUserId(authentication);
        return Result.success(batches.detail(kbId, userId, batches.create(kbId, userId, request)));
    }

    @GetMapping
    public Result<List<Batch>> recent(@PathVariable Long kbId, Authentication authentication) {
        return Result.success(batches.recent(kbId, AuthPrincipal.requireUserId(authentication)));
    }

    @GetMapping("/{batchId}")
    public Result<Detail> detail(@PathVariable Long kbId, @PathVariable Long batchId, Authentication authentication) {
        return Result.success(batches.detail(kbId, AuthPrincipal.requireUserId(authentication), batchId));
    }

    @PostMapping("/{batchId}/items/{itemId}:submit")
    public Result<Detail> submit(
            @PathVariable Long kbId,
            @PathVariable Long batchId,
            @PathVariable Long itemId,
            @Valid @RequestBody SubmitRequest request,
            Authentication authentication)
            throws Exception {
        long userId = AuthPrincipal.requireUserId(authentication);
        imports.submit(kbId, userId, new Submission(batchId, itemId, request.revision()));
        return Result.success(batches.detail(kbId, userId, batchId));
    }
}
