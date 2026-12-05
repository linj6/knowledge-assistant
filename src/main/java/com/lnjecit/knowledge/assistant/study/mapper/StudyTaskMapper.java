package com.lnjecit.knowledge.assistant.study.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface StudyTaskMapper extends BaseMapper<StudyTask> {
    StudyTask selectOwned(@Param("id") long id, @Param("ownerUserId") long ownerUserId);

    boolean existsActiveByOwner(@Param("ownerUserId") long ownerUserId);

    boolean existsActiveByKnowledgeBase(@Param("knowledgeBaseId") long knowledgeBaseId);

    List<StudyTask> selectHistory(
            @Param("ownerUserId") long ownerUserId,
            @Param("keyword") String keyword,
            @Param("knowledgeBaseId") Long knowledgeBaseId,
            @Param("status") StudyTaskStatus status,
            @Param("limit") int limit,
            @Param("offset") long offset);

    long countHistory(
            @Param("ownerUserId") long ownerUserId,
            @Param("keyword") String keyword,
            @Param("knowledgeBaseId") Long knowledgeBaseId,
            @Param("status") StudyTaskStatus status);

    int startPending(@Param("id") long id);

    int updateActiveProgress(@Param("id") long id, @Param("stage") Stage stage, @Param("progress") String progress);

    /** 失败原因由调用方提供，须是可对用户展示的安全文本。 */
    int finishActive(
            @Param("id") long id,
            @Param("status") StudyTaskStatus status,
            @Param("errorCode") String errorCode,
            @Param("errorMessage") String errorMessage);

    int failPending(
            @Param("id") long id, @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage);

    int deleteOwnedTerminal(@Param("id") long id, @Param("ownerUserId") long ownerUserId);
}
