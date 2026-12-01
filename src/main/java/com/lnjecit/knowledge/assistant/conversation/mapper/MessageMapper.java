package com.lnjecit.knowledge.assistant.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lnjecit.knowledge.assistant.conversation.dto.HistoryTurn;
import com.lnjecit.knowledge.assistant.conversation.entity.Message;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MessageMapper extends BaseMapper<Message> {
    @Insert(
            """
            INSERT INTO rag_trace (assistant_message_id, trace)
            SELECT id, CAST(#{trace} AS jsonb) FROM chat_message
            WHERE id = #{assistantId} AND role = 'ASSISTANT' AND status = #{status}
              AND status IN ('ANSWERED', 'INSUFFICIENT_EVIDENCE', 'FAILED', 'CANCELLED')
            ON CONFLICT (assistant_message_id) DO NOTHING
            """)
    int insertTrace(
            @Param("assistantId") Long assistantId, @Param("status") String status, @Param("trace") String trace);

    @Select(
            """
            SELECT t.trace::text FROM rag_trace t JOIN chat_message m ON m.id = t.assistant_message_id
            WHERE m.id = #{assistantId} AND m.conversation_id = #{conversationId} AND m.role = 'ASSISTANT'
            """)
    String findTrace(@Param("conversationId") Long conversationId, @Param("assistantId") Long assistantId);

    List<HistoryTurn> selectRecentAnsweredTurns(
            @Param("conversationId") Long conversationId, @Param("currentTurnId") UUID currentTurnId);

    List<Message> selectHistory(
            @Param("conversationId") Long conversationId, @Param("limit") int limit, @Param("offset") long offset);
}
