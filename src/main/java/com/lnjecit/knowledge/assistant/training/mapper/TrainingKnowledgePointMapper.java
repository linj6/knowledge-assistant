package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingKnowledgePointMapper {
    TrainingKnowledgePoint findKnowledgePoint(@Param("owner") long owner, @Param("id") Long id);

    int insertKnowledgePoint(@Param("row") TrainingKnowledgePoint row);
}
