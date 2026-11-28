package com.lnjecit.knowledge.assistant.ingestion.upload;

import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.entity.Document;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.storage.ObjectKeyPrefixes;
import com.lnjecit.knowledge.assistant.infrastructure.storage.OriginalFileStore;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingConfig;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingProperties;
import com.lnjecit.knowledge.assistant.ingestion.chunk.ChunkingStrategy;
import com.lnjecit.knowledge.assistant.ingestion.dto.ImportTaskResponse;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Selection;
import com.lnjecit.knowledge.assistant.ingestion.git.GitImportRepository.Submission;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.DocumentGitSource;
import com.lnjecit.knowledge.assistant.ingestion.git.entity.GitImportStatus;
import com.lnjecit.knowledge.assistant.ingestion.task.ImportEvents;
import com.lnjecit.knowledge.assistant.ingestion.task.entity.ImportTask;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class DocumentImportService {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentImportService.class);
    private final DocumentImportRepository repository;
    private final KnowledgeBaseService knowledge;
    private final OriginalFileStore store;
    private final UploadProperties upload;
    private final ChunkingProperties chunking;
    private final JsonMapper json;
    private final ModelProperties model;
    private final TransactionTemplate transaction;
    private final GitImportRepository git;

    public DocumentImportService(
            DocumentImportRepository repository,
            KnowledgeBaseService knowledge,
            OriginalFileStore store,
            UploadProperties upload,
            ChunkingProperties chunking,
            JsonMapper json,
            ModelProperties model,
            PlatformTransactionManager manager,
            GitImportRepository git) {
        this.git = git;
        this.repository = repository;
        this.knowledge = knowledge;
        this.store = store;
        this.upload = upload;
        this.chunking = chunking;
        this.json = json;
        this.model = model;
        transaction = new TransactionTemplate(manager);
    }

    public record Outcome(ImportTaskResponse task, boolean duplicate) {}

    /** 由已完成授权的 HTTP 入口或可信内部调用接收导入。 */
    public Outcome receive(Long kbId, MultipartFile file) throws Exception {
        return receive(kbId, file, null, null, null);
    }

    public Outcome receive(
            Long kbId, MultipartFile file, ChunkingStrategy strategy, Integer chunkSize, Integer chunkOverlap)
            throws Exception {
        requireOutsideTransaction();
        long started = System.nanoTime();
        knowledge.get(kbId);
        ValidatedUpload fileContents = validateAndRead(file);
        return receiveValidated(kbId, fileContents, strategy, chunkSize, chunkOverlap, null, started)
                .outcome();
    }

    public record GitOutcome(GitImportStatus status, Outcome outcome) {}

    /** 字节由内部调用方从批次固定提交读取，文件名取自已确认清单。 */
    public GitOutcome receiveGit(Long kbId, Submission submission, byte[] bytes) throws Exception {
        requireOutsideTransaction();
        long started = System.nanoTime();
        String path = git.requirePending(kbId, submission).item().getPath();
        String filename = path.substring(path.lastIndexOf('/') + 1);
        validateFilename(filename);
        byte[] contents = bytes.clone();
        validateBytes(contents);
        return receiveValidated(kbId, new ValidatedUpload(filename, contents), null, null, null, submission, started);
    }

    private static void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Upload cannot execute inside transaction");
    }

    private GitOutcome receiveValidated(
            Long kbId,
            ValidatedUpload upload,
            ChunkingStrategy strategy,
            Integer chunkSize,
            Integer chunkOverlap,
            Submission submission,
            long started)
            throws Exception {
        // 每个缺省字段独立继承服务端配置，校验完整组合后再进入去重和上传流程。
        ChunkingConfig config;
        try {
            config = chunking.snapshot(strategy, chunkSize, chunkOverlap);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        String filename = upload.filename();
        byte[] bytes = upload.bytes();
        String hash =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        CreatedImport existing = findExistingUnderLock(kbId, hash, submission);
        if (existing != null) return gitOutcome(existing, started);
        // 在上传前校验并捕获模型参数，后续配置变化不得改写该版本快照。
        String embeddingModel = model.getEmbeddingModel();
        Integer dimensions = model.getDimensions();
        if (embeddingModel == null || embeddingModel.isBlank() || dimensions == null || dimensions <= 0) {
            throw new IllegalStateException("Invalid embedding model configuration");
        }
        String snapshot = json.writeValueAsString(config);
        String stagingKey = ObjectKeyPrefixes.STAGING + UUID.randomUUID();
        String finalKey = ObjectKeyPrefixes.ORIGINALS + UUID.randomUUID();
        // 上传、复制和补偿均在 PG 事务之外；每个请求只处理自己的随机 Key。
        try {
            uploadOriginal(stagingKey, finalKey, bytes);
            return createTask(
                    kbId, filename, hash, finalKey, snapshot, embeddingModel, dimensions, submission, started);
        } finally {
            // 临时对象删除失败不改变已经提交的业务结果，残留交给 staging 生命周期规则。
            cleanup(stagingKey);
        }
    }

    private void uploadOriginal(String stagingKey, String finalKey, byte[] bytes) {
        try {
            store.put(stagingKey, bytes);
            store.copy(stagingKey, finalKey);
        } catch (RuntimeException ex) {
            // 复制可能已经完成但响应丢失，仍须补偿本请求的目标对象。
            cleanup(finalKey);
            throw ex;
        }
    }

    private record CreatedImport(ImportTask task, GitImportStatus status) {}

    private GitOutcome createTask(
            Long kbId,
            String filename,
            String hash,
            String finalKey,
            String snapshot,
            String embeddingModel,
            int dimensions,
            Submission submission,
            long started) {
        try {
            CreatedImport result = transaction.execute(status -> {
                // 同 KB 创建先锁知识库，锁内重复内容优先于容量拒绝。
                repository.lockCapacity(kbId);
                Selection selection = submission == null ? null : git.requirePending(kbId, submission);
                CreatedImport existing = findExisting(kbId, hash, selection);
                if (existing != null) return existing;
                repository.checkCapacity(kbId);
                ImportTask task =
                        repository.create(kbId, filename, hash, finalKey, snapshot, embeddingModel, dimensions);
                if (selection != null) {
                    git.link(selection, task.getDocumentId());
                    git.complete(selection, GitImportStatus.CREATED, task);
                }
                return new CreatedImport(task, GitImportStatus.CREATED);
            });
            // 锁内去重的请求未使用自己的正式对象，提交后按原引用保护规则补偿。
            if (result.status() != GitImportStatus.CREATED) cleanupUnreferencedOriginal(finalKey);
            return gitOutcome(result, started);
        } catch (RuntimeException ex) {
            // 提交异常不等于已回滚，必须先查主库是否引用了对象，再决定是否删除。
            cleanupUnreferencedOriginal(finalKey);
            if (ex instanceof DuplicateKeyException) {
                CreatedImport winner = findExistingUnderLock(kbId, hash, submission);
                if (winner != null) return gitOutcome(winner, started);
            }
            throw ex;
        }
    }

    private CreatedImport findExistingUnderLock(Long kbId, String hash, Submission submission) {
        return transaction.execute(status -> {
            // 文档删除也先锁知识库，锁内读取才能安全复用现有任务。
            repository.lockCapacity(kbId);
            Selection selection = submission == null ? null : git.requirePending(kbId, submission);
            return findExisting(kbId, hash, selection);
        });
    }

    private CreatedImport findExisting(Long kbId, String hash, Selection selection) {
        // 来源变更优先于内容去重，即使新正文已被其他文档导入也跳过。
        DocumentGitSource source = selection == null ? null : git.findSource(selection);
        ImportTask task;
        if (source != null) {
            Document document = repository.findDocument(source.getDocumentId());
            if (!hash.equals(document.getContentHash())) {
                git.complete(selection, GitImportStatus.SOURCE_CHANGED, null);
                return new CreatedImport(null, GitImportStatus.SOURCE_CHANGED);
            }
            task = repository.findDocumentTask(document.getId());
        } else {
            task = repository.findExisting(kbId, hash);
            if (task == null) return null;
            if (selection != null) git.link(selection, task.getDocumentId());
        }
        if (selection != null) git.complete(selection, GitImportStatus.REUSED, task);
        return new CreatedImport(task, GitImportStatus.REUSED);
    }

    private GitOutcome gitOutcome(CreatedImport result, long started) {
        Outcome response = result.task() == null
                ? null
                : outcome(result.task(), result.status() == GitImportStatus.REUSED, started);
        return new GitOutcome(result.status(), response);
    }

    private void cleanupUnreferencedOriginal(String finalKey) {
        try {
            if (!repository.isObjectReferenced(finalKey)) cleanup(finalKey);
            else ImportEvents.warn(LOG, "code=ORIGINAL_OBJECT_REFERENCED_AFTER_COMMIT_ERROR objectKey={}", finalKey);
        } catch (RuntimeException checkFailure) {
            FailureLog.error(LOG, "DocumentImportService", checkFailure);
            // 查询本身失败时保留对象，避免误删已经提交的业务文件。
            ImportEvents.warn(LOG, "code=ORIGINAL_OBJECT_REFERENCE_UNKNOWN objectKey={}", finalKey);
        }
    }

    private record ValidatedUpload(String filename, byte[] bytes) {}

    private ValidatedUpload validateAndRead(MultipartFile file) throws Exception {
        String filename = file.getOriginalFilename();
        validateFilename(filename);
        if (file.isEmpty() || file.getSize() > upload.getMaxFileBytes()) invalid();
        byte[] bytes;
        // 按上限读取，避免依赖上传方声明的大小；BOM 原样保留且纳入哈希。
        try (InputStream stream = file.getInputStream()) {
            bytes = stream.readNBytes(upload.getMaxFileBytes() + 1);
        }
        validateBytes(bytes);
        return new ValidatedUpload(filename, bytes);
    }

    private static void validateFilename(String filename) {
        if (filename == null
                || filename.isBlank()
                || filename.length() > 255
                || filename.contains("/")
                || filename.contains("\\")
                || filename.codePoints().anyMatch(Character::isISOControl)
                || !(filename.toLowerCase(Locale.ROOT).endsWith(".md")
                        || filename.toLowerCase(Locale.ROOT).endsWith(".txt"))) invalid();
    }

    private void validateBytes(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > upload.getMaxFileBytes()) invalid();
        try {
            StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
        } catch (CharacterCodingException ex) {
            invalid();
        }
    }

    private Outcome outcome(ImportTask task, boolean duplicate, long started) {
        ImportEvents.info(
                LOG,
                "event={} taskId={} documentId={} indexVersionId={} attemptCount={} elapsedMs={}",
                duplicate ? "IMPORT_DUPLICATE" : "IMPORT_RECEIVED",
                task.getId(),
                task.getDocumentId(),
                task.getIndexVersionId(),
                task.getAttemptCount(),
                ImportEvents.elapsed(started));
        return new Outcome(response(task), duplicate);
    }

    private ImportTaskResponse response(ImportTask task) {
        ChunkingConfig config =
                json.readValue(repository.findChunkingConfig(task.getIndexVersionId()), ChunkingConfig.class);
        return ImportTaskResponse.from(task, config);
    }

    private void cleanup(String key) {
        try {
            store.delete(key);
        } catch (RuntimeException ex) {
            FailureLog.error(LOG, "MINIO_COMPENSATION", ex);
            ImportEvents.warn(
                    LOG,
                    "code={} objectKey={}",
                    key.startsWith(ObjectKeyPrefixes.ORIGINALS)
                            ? "ORIGINAL_OBJECT_CLEANUP_FAILED"
                            : "STAGING_OBJECT_CLEANUP_FAILED",
                    key);
        }
    }

    private static void invalid() {
        throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }

    /** 用户查询按任务关联的文档校验知识库所有权。 */
    public ImportTaskResponse getOwned(Long id, long userId) {
        ImportTask task = repository.find(id);
        if (task == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        Document document = repository.findDocument(task.getDocumentId());
        if (document == null || document.getDeletedAt() != null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        try {
            knowledge.requireOwned(document.getKnowledgeBaseId(), userId);
        } catch (BusinessException ex) {
            if (ex.getErrorCode() != CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND) throw ex;
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        return response(task);
    }

    public ImportTaskResponse retryOwned(Long id, long userId) {
        return transaction.execute(status -> {
            ImportTask task = repository.find(id);
            if (task == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
            Document document = repository.findDocument(task.getDocumentId());
            if (document == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
            // 与删除共用知识库行锁，后续按发布流程的顺序获取文档、版本和任务锁。
            try {
                knowledge.lockOwnedActive(document.getKnowledgeBaseId(), userId);
            } catch (BusinessException ex) {
                if (ex.getErrorCode() != CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND) throw ex;
                throw new BusinessException(CommonErrorCode.NOT_FOUND);
            }
            ImportTask pending = repository.retry(task);
            try {
                return response(pending);
            } catch (JacksonException ex) {
                // 无法读取原切分快照时回滚任务重置，避免调度无法构建的任务。
                throw new BusinessException(CommonErrorCode.IMPORT_VERSION_NOT_RECOVERABLE);
            }
        });
    }

    /** 供可信内部调用按 ID 查询任务。 */
    public ImportTaskResponse get(Long id) {
        ImportTask task = repository.find(id);
        if (task == null) throw new BusinessException(CommonErrorCode.NOT_FOUND);
        return response(task);
    }
}
