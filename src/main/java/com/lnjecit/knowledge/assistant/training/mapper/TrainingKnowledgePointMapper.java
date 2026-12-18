package com.lnjecit.knowledge.assistant.training.mapper;

import com.lnjecit.knowledge.assistant.training.entity.TrainingKnowledgePoint;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingKnowledgePointMapper {
    TrainingKnowledgePoint findKnowledgePoint(@Param("owner") long owner, @Param("id") Long id);

    java.util.List<TrainingKnowledgePoint> list(@Param("taskId") long taskId, @Param("version") int version);

    void shiftOrders(@Param("taskId") long taskId, @Param("version") int version);

    int update(@Param("row") TrainingKnowledgePoint row);

    int delete(@Param("row") TrainingKnowledgePoint row);

    int insertKnowledgePoint(@Param("row") TrainingKnowledgePoint row);
}
