package com.lnjecit.knowledge.assistant.memory.mapper;

import com.lnjecit.knowledge.assistant.memory.entity.UserMemory;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserMemoryEmbeddingMapper {
    UserMemory findOwned(@Param("userId") long userId, @Param("id") long id);

    int writeReady(
            @Param("userId") long userId,
            @Param("id") long id,
            @Param("revision") long revision,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("generatedAt") Instant generatedAt);
}
