package com.lnjecit.knowledge.assistant.memory.mapper;

import com.lnjecit.knowledge.assistant.memory.dto.SemanticMemoryCandidate;
import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserMemoryEmbeddingMapper {
    UserMemory findOwned(@Param("userId") long userId, @Param("id") long id);

    List<Long> listEligibleIds(@Param("userId") long userId, @Param("model") String model);

    List<SemanticMemoryCandidate> searchEligibleCandidates(
            @Param("userId") long userId,
            @Param("model") String model,
            @Param("embedding") String embedding,
            @Param("threshold") double threshold);

    List<UserMemory> checkRecallCandidates(
            @Param("userId") long userId,
            @Param("ids") List<Long> ids,
            @Param("semanticIds") List<Long> semanticIds,
            @Param("model") String model);

    int writeReady(
            @Param("userId") long userId,
            @Param("id") long id,
            @Param("revision") long revision,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("generatedAt") Instant generatedAt);
}
