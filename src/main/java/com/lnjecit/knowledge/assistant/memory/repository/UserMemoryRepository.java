package com.lnjecit.knowledge.assistant.memory.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.lnjecit.knowledge.assistant.infrastructure.persistence.VectorSchema;
import com.lnjecit.knowledge.assistant.memory.dto.SemanticMemoryCandidate;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryEmbeddingStatus;
import com.lnjecit.knowledge.assistant.memory.entity.MemoryType;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import com.lnjecit.knowledge.assistant.memory.mapper.UserMemoryEmbeddingMapper;
import com.lnjecit.knowledge.assistant.memory.mapper.UserMemoryMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class UserMemoryRepository {
    private final UserMemoryMapper mapper;

    private final UserMemoryEmbeddingMapper embeddings;

    public UserMemoryRepository(UserMemoryMapper mapper, UserMemoryEmbeddingMapper embeddings) {
        this.embeddings = embeddings;
        this.mapper = mapper;
    }

    public List<UserMemory> listOwned(long userId) {
        return mapper.selectList(owned(userId).orderByDesc(UserMemory::getUpdatedAt, UserMemory::getId));
    }

    public List<UserMemory> listEnabledOwned(long userId) {
        return mapper.selectList(owned(userId)
                .eq(UserMemory::getEnabled, true)
                .orderByDesc(UserMemory::getUpdatedAt, UserMemory::getId));
    }

    public long countOwned(long userId) {
        return mapper.selectCount(owned(userId));
    }

    public UserMemory findOwned(long userId, long id) {
        return mapper.selectOne(owned(userId).eq(UserMemory::getId, id));
    }

    public UserMemory lockOwned(long userId, long id) {
        return mapper.selectOne(owned(userId).eq(UserMemory::getId, id).last("FOR UPDATE"));
    }

    public List<UserMemory> lockPendingOwned(long userId, int limit) {
        return mapper.selectList(pendingOwned(userId)
                .orderByDesc(UserMemory::getUpdatedAt, UserMemory::getId)
                .last("LIMIT " + limit + " FOR UPDATE"));
    }

    public long countPendingOwned(long userId) {
        return mapper.selectCount(pendingOwned(userId));
    }

    private static LambdaQueryWrapper<UserMemory> pendingOwned(long userId) {
        // V20 约束保证 PENDING 只用于主题。
        return owned(userId)
                .eq(UserMemory::getEnabled, true)
                .eq(UserMemory::getEmbeddingStatus, MemoryEmbeddingStatus.PENDING.name());
    }

    public int startEmbeddingAttempt(long userId, long id, long revision) {
        return mapper.update(Wrappers.<UserMemory>lambdaUpdate()
                .eq(UserMemory::getUserId, userId)
                .eq(UserMemory::getId, id)
                .set(UserMemory::getEmbeddingRevision, revision)
                .set(UserMemory::getEmbeddingStatus, MemoryEmbeddingStatus.PENDING.name())
                .setSql("embedding = NULL, embedding_model = NULL, embedding_updated_at = NULL"));
    }

    public void insert(UserMemory memory) {
        memory.setEmbeddingStatus(MemoryEmbeddingStatus.initialFor(memory.getType()));
        memory.setEmbeddingRevision(0L);
        mapper.insert(memory);
    }

    public int updateOwned(
            long userId,
            long id,
            MemoryType type,
            String content,
            String keywords,
            boolean enabled,
            Instant updatedAt,
            Long nextRevision) {
        // 显式设置关键词，允许完整更新清除原值。
        LambdaUpdateWrapper<UserMemory> update = Wrappers.<UserMemory>lambdaUpdate()
                .eq(UserMemory::getUserId, userId)
                .eq(UserMemory::getId, id)
                .set(UserMemory::getType, type.name())
                .set(UserMemory::getContent, content)
                .set(UserMemory::getKeywords, keywords)
                .set(UserMemory::getEnabled, enabled)
                .set(UserMemory::getUpdatedAt, updatedAt);
        // 输入失效与新代次随业务更新一起提交。
        if (nextRevision != null) {
            update.set(UserMemory::getEmbeddingRevision, nextRevision)
                    .set(
                            UserMemory::getEmbeddingStatus,
                            MemoryEmbeddingStatus.initialFor(type).name())
                    .setSql("embedding = NULL, embedding_model = NULL, embedding_updated_at = NULL");
        }
        return mapper.update(update);
    }

    public int writeFailedEmbedding(long userId, long id, long revision) {
        return mapper.update(Wrappers.<UserMemory>lambdaUpdate()
                .eq(UserMemory::getUserId, userId)
                .eq(UserMemory::getId, id)
                .eq(UserMemory::getEmbeddingRevision, revision)
                .eq(UserMemory::getEmbeddingStatus, MemoryEmbeddingStatus.PENDING.name())
                .set(UserMemory::getEmbeddingStatus, MemoryEmbeddingStatus.FAILED.name()));
    }

    public List<Long> listEligibleEmbeddingIds(long userId, String model) {
        return embeddings.listEligibleIds(userId, model);
    }

    public List<SemanticMemoryCandidate> searchEligibleEmbeddingCandidates(
            long userId, String model, float[] vector, double threshold) {
        return embeddings.searchEligibleCandidates(userId, model, Arrays.toString(vector), threshold);
    }

    public List<UserMemory> checkRecallCandidates(long userId, List<Long> ids, List<Long> semanticIds, String model) {
        return embeddings.checkRecallCandidates(userId, ids, semanticIds, model);
    }

    public UserMemory findOwnedEmbedding(long userId, long id) {
        return embeddings.findOwned(userId, id);
    }

    public int writeReadyEmbedding(long userId, long id, long revision, float[] vector, String model, Instant time) {
        VectorSchema.requireCompatible(vector == null ? null : vector.length);
        boolean nonzero = false;
        for (float component : vector) {
            if (!Float.isFinite(component)) {
                throw new IllegalArgumentException("记忆向量必须为有限值");
            }
            nonzero |= component != 0;
        }
        if (!nonzero || model == null || model.isBlank() || time == null) {
            throw new IllegalArgumentException("记忆向量、模型或生成时间无效");
        }
        return embeddings.writeReady(userId, id, revision, Arrays.toString(vector), model, time);
    }

    public int deleteOwned(long userId, long id) {
        return mapper.delete(owned(userId).eq(UserMemory::getId, id));
    }

    private static LambdaQueryWrapper<UserMemory> owned(long userId) {
        return Wrappers.<UserMemory>lambdaQuery().eq(UserMemory::getUserId, userId);
    }
}
