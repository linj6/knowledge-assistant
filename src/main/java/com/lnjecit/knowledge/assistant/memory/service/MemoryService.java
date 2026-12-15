package com.lnjecit.knowledge.assistant.memory.service;

import com.lnjecit.knowledge.assistant.auth.entity.User;
import com.lnjecit.knowledge.assistant.auth.repository.UserRepository;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelFailures;
import com.lnjecit.knowledge.assistant.infrastructure.ai.SharedEmbeddingService;
import com.lnjecit.knowledge.assistant.memory.dto.MemoryBackfillResponse;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryEmbeddingStatus;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.memory.repository.UserMemoryRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MemoryService {
    private static final int MAX_MEMORIES = 50;

    private static final Logger LOGGER = LoggerFactory.getLogger(MemoryService.class);

    private final UserMemoryRepository memories;
    private final ObjectProvider<SharedEmbeddingService> embeddings;
    private final TransactionTemplate transaction;
    private final UserRepository users;

    public MemoryService(
            UserMemoryRepository memories,
            UserRepository users,
            ObjectProvider<SharedEmbeddingService> embeddings,
            PlatformTransactionManager transactionManager) {
        this.embeddings = embeddings;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.memories = memories;
        this.users = users;
    }

    public List<UserMemory> list(long userId) {
        return memories.listOwned(userId);
    }

    public UserMemory create(long userId, MemoryType type, String content, String keywords) {
        return create(userId, type, content, keywords, true);
    }

    public UserMemory create(long userId, MemoryType type, String content, String keywords, boolean enabled) {
        requireOutsideTransaction();
        String normalized = validate(type, content, keywords);
        UserMemory saved = transaction.execute(status -> insert(userId, type, normalized, keywords, enabled));
        return complete(saved, enabled && !type.isGlobal());
    }

    private UserMemory insert(long userId, MemoryType type, String normalized, String keywords, boolean enabled) {

        // 同一用户的新增请求先锁定用户行，后获得锁的事务会看到前一个事务已提交的新增记录。
        if (!users.lockById(userId)) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        if (memories.countOwned(userId) >= MAX_MEMORIES) {
            throw new BusinessException(CommonErrorCode.MEMORY_LIMIT_REACHED);
        }

        Instant now = Instant.now();
        UserMemory memory = new UserMemory();
        memory.setUserId(userId);
        memory.setType(type);
        memory.setContent(normalized);
        memory.setKeywords(keywords);
        memory.setSourceType("MANUAL");
        memory.setEnabled(enabled);
        memory.setCreatedAt(now);
        memory.setUpdatedAt(now);
        try {
            memories.insert(memory);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(CommonErrorCode.MEMORY_DUPLICATE);
        }
        return memory;
    }

    public UserMemory update(long userId, long id, MemoryType type, String content, String keywords, boolean enabled) {
        requireOutsideTransaction();
        String normalized = validate(type, content, keywords);
        Saved saved = transaction.execute(status -> {
            UserMemory previous = requirePresent(memories.lockOwned(userId, id));
            boolean changed = previous.getType().isGlobal() != type.isGlobal()
                    || (!type.isGlobal()
                            && !embeddingInput(previous.getContent(), previous.getKeywords())
                                    .equals(embeddingInput(normalized, keywords)));
            boolean reenabled = enabled && !previous.getEnabled();
            boolean newAttempt = reenabled
                    && !type.isGlobal()
                    && !changed
                    && (previous.getEmbeddingStatus() == MemoryEmbeddingStatus.PENDING
                            || previous.getEmbeddingStatus() == MemoryEmbeddingStatus.FAILED)
                    && embeddings.getIfAvailable() != null
                    && getSettings(userId);
            Long nextRevision = changed || newAttempt ? previous.getEmbeddingRevision() + 1 : null;
            try {
                requireMemory(memories.updateOwned(
                        userId, id, type, normalized, keywords, enabled, Instant.now(), nextRevision));
            } catch (DuplicateKeyException exception) {
                throw new BusinessException(CommonErrorCode.MEMORY_DUPLICATE);
            }
            return new Saved(
                    requirePresent(memories.findOwned(userId, id)),
                    enabled && !type.isGlobal() && (changed || newAttempt));
        });
        return complete(saved.memory(), saved.generate());
    }

    public UserMemory regenerate(long userId, long id) {
        requireOutsideTransaction();
        Saved saved = transaction.execute(status -> {
            UserMemory memory = requirePresent(memories.lockOwned(userId, id));
            if (!isEnabledTopic(memory)
                    || !getSettings(userId)
                    || (memory.getEmbeddingStatus() == MemoryEmbeddingStatus.READY
                            && SharedEmbeddingService.MODEL_ID.equals(memory.getEmbeddingModel()))
                    || recoveryEmbedding() == null) {
                return new Saved(memory, false);
            }
            return new Saved(startAttempt(memory), true);
        });
        return complete(saved.memory(), saved.generate());
    }

    public MemoryBackfillResponse backfill(long userId) {
        requireOutsideTransaction();
        SharedEmbeddingService embedding = getSettings(userId) ? recoveryEmbedding() : null;
        List<UserMemory> current = new ArrayList<>();
        if (embedding != null) {
            // 先提交每条记录的新代次，再从当前状态核对实际发送的批次。
            List<UserMemory> reserved = transaction.execute(
                    status -> memories.lockPendingOwned(userId, SharedEmbeddingService.MAX_BATCH_SIZE).stream()
                            .map(this::startAttempt)
                            .toList());
            if (getSettings(userId)) {
                for (UserMemory memory : reserved) {
                    UserMemory latest = memories.findOwned(userId, memory.getId());
                    if (latest != null && canSend(latest, memory.getEmbeddingRevision())) {
                        current.add(latest);
                    }
                }
            }
        }

        int ready = 0;
        int failed = 0;
        int skipped = 0;
        int unconfirmed = 0;
        if (!current.isEmpty() && getSettings(userId)) {
            List<float[]> vectors = null;
            try {
                vectors = embedding.embedBatch(current.stream()
                        .map(memory -> embeddingInput(memory.getContent(), memory.getKeywords()))
                        .toList());
            } catch (ModelFailures.SafeModelException failure) {
                LOGGER.warn("Memory embedding batch failed kind={} count={}", failure.kind(), current.size());
                if (failure.kind() == ModelFailures.Kind.CONFIGURATION) {
                    current.clear();
                }
            }
            // 每条独立提交。一个条目失效或写回失败不影响其他条目。
            for (int index = 0; index < current.size(); index++) {
                UserMemory memory = current.get(index);
                try {
                    if (writeEmbedding(memory, vectors == null ? null : vectors.get(index)) == 0) {
                        skipped++;
                    } else if (vectors == null) {
                        failed++;
                    } else {
                        ready++;
                    }
                } catch (TransientDataAccessException
                        | RecoverableDataAccessException
                        | DataAccessResourceFailureException
                        | DataIntegrityViolationException
                        | TransactionException failure) {
                    logUnconfirmed(memory, failure);
                    unconfirmed++;
                }
            }
        } else {
            current.clear();
        }
        Integer remaining = null;
        try {
            remaining = Math.toIntExact(memories.countPendingOwned(userId));
        } catch (TransientDataAccessException
                | RecoverableDataAccessException
                | DataAccessResourceFailureException failure) {
            LOGGER.warn(
                    "Memory pending count unconfirmed error={}",
                    failure.getClass().getSimpleName());
        }
        return new MemoryBackfillResponse(current.size(), ready, failed, skipped, unconfirmed, remaining);
    }

    private SharedEmbeddingService recoveryEmbedding() {
        SharedEmbeddingService embedding = embeddings.getIfAvailable();
        if (embedding != null) {
            try {
                embedding.validateConfiguration();
            } catch (ModelFailures.SafeModelException failure) {
                LOGGER.warn("Memory recovery unavailable kind={}", failure.kind());
                return null;
            }
        }
        return embedding;
    }

    private UserMemory startAttempt(UserMemory memory) {
        long revision = memory.getEmbeddingRevision() + 1;
        requireMemory(memories.startEmbeddingAttempt(memory.getUserId(), memory.getId(), revision));
        memory.setEmbeddingRevision(revision);
        memory.setEmbeddingStatus(MemoryEmbeddingStatus.PENDING);
        memory.setEmbeddingModel(null);
        return memory;
    }

    private static boolean isEnabledTopic(UserMemory memory) {
        return memory.getEnabled() && !memory.getType().isGlobal();
    }

    private static boolean canSend(UserMemory memory, long revision) {
        return isEnabledTopic(memory)
                && memory.getEmbeddingStatus() == MemoryEmbeddingStatus.PENDING
                && memory.getEmbeddingRevision() == revision;
    }

    private int writeEmbedding(UserMemory memory, float[] vector) {
        long userId = memory.getUserId();
        long id = memory.getId();
        long revision = memory.getEmbeddingRevision();
        return transaction.execute(status -> vector == null
                ? memories.writeFailedEmbedding(userId, id, revision)
                : memories.writeReadyEmbedding(
                        userId, id, revision, vector, SharedEmbeddingService.MODEL_ID, Instant.now()));
    }

    private static void logUnconfirmed(UserMemory memory, RuntimeException failure) {
        LOGGER.warn(
                "Memory embedding status unconfirmed memoryId={} revision={} error={}",
                memory.getId(),
                memory.getEmbeddingRevision(),
                failure.getClass().getSimpleName());
    }

    private record Saved(UserMemory memory, boolean generate) {}

    private UserMemory complete(UserMemory saved, boolean generate) {
        if (!generate) {
            return saved;
        }
        long userId = saved.getUserId();
        long id = saved.getId();
        long revision = saved.getEmbeddingRevision();
        try {
            SharedEmbeddingService embedding = embeddings.getIfAvailable();
            if (embedding == null) {
                return saved;
            }
            // 业务事务已提交。发请求前重新核对当前条目和账号开关。
            UserMemory current = requirePresent(memories.findOwned(userId, id));
            if (!canSend(current, revision) || !getSettings(userId)) {
                return confirm(saved, current);
            }

            float[] vector;
            try {
                vector = embedding.embed(embeddingInput(current.getContent(), current.getKeywords()));
            } catch (ModelFailures.SafeModelException failure) {
                LOGGER.warn("Memory embedding failed kind={} memoryId={} revision={}", failure.kind(), id, revision);
                if (failure.kind() != ModelFailures.Kind.CONFIGURATION) {
                    writeEmbedding(saved, null);
                }
                return confirm(saved, requirePresent(memories.findOwned(userId, id)));
            }
            writeEmbedding(saved, vector);
            return confirm(saved, requirePresent(memories.findOwned(userId, id)));
        } catch (DataAccessException | TransactionException failure) {
            logUnconfirmed(saved, failure);
            saved.setEmbeddingStatus(null);
            return saved;
        }
    }

    private static UserMemory confirm(UserMemory saved, UserMemory current) {
        if (!saved.getEmbeddingRevision().equals(current.getEmbeddingRevision())) {
            saved.setEmbeddingStatus(null);
        } else {
            saved.setEmbeddingStatus(current.getEmbeddingStatus());
            saved.setEmbeddingModel(current.getEmbeddingModel());
        }
        return saved;
    }

    private static UserMemory requirePresent(UserMemory memory) {
        requireMemory(memory == null ? 0 : 1);
        return memory;
    }

    private static void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.getResourceMap().isEmpty()) {
            throw new IllegalStateException("MEMORY_WRITE_REQUIRES_NON_TRANSACTIONAL_CALLER");
        }
    }

    private static String embeddingInput(String content, String keywords) {
        String normalized = keywords == null
                ? ""
                : Arrays.stream(keywords.split(","))
                        .map(String::strip)
                        .filter(keyword -> !keyword.isEmpty())
                        .collect(Collectors.joining(","));
        return normalized.isEmpty() ? content.strip() : content.strip() + "\n关键词：" + normalized;
    }

    public void delete(long userId, long id) {
        requireMemory(memories.deleteOwned(userId, id));
    }

    public boolean getSettings(long userId) {
        User user = users.find(userId);
        if (user == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        return user.getMemoryEnabled();
    }

    public boolean updateSettings(long userId, boolean enabled) {
        if (!users.updateMemoryEnabled(userId, enabled)) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        return enabled;
    }

    private static void requireMemory(int affectedRows) {
        if (affectedRows == 0) {
            throw new BusinessException(CommonErrorCode.MEMORY_NOT_FOUND);
        }
    }

    private static String validate(MemoryType type, String content, String keywords) {
        String normalized = content == null ? "" : content.strip();
        if (type == null
                || normalized.isEmpty()
                || normalized.codePointCount(0, normalized.length()) > 500
                || (keywords != null && keywords.codePointCount(0, keywords.length()) > 200)
                || normalized.indexOf(0) >= 0
                || (keywords != null && keywords.indexOf(0) >= 0)) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        return normalized;
    }
}
