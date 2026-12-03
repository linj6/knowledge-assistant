package com.lnjecit.knowledge.assistant.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.conversation.dto.TurnResponse;
import com.lnjecit.knowledge.assistant.conversation.entity.MessageStatus;
import com.lnjecit.knowledge.assistant.conversation.repository.ConversationRepository;
import com.lnjecit.knowledge.assistant.conversation.service.TurnExecutor;
import com.lnjecit.knowledge.assistant.conversation.service.TurnHistoryService;
import com.lnjecit.knowledge.assistant.memory.service.MemoryRecallService;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TurnTraceTests {
    @Test
    void queuedCancellationDeliversTraceWithoutExecutingRag() throws InterruptedException {
        ConversationRepository repository = mock(ConversationRepository.class);
        TurnHistoryService history = mock(TurnHistoryService.class);
        when(repository.turnStatus(anyLong())).thenReturn(MessageStatus.PROCESSING);
        CountDownLatch workersEntered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        when(history.select(anyLong(), any())).thenAnswer(invocation -> {
            workersEntered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return List.of();
        });
        RagService rag = mock(RagService.class);
        RagTrace.Configuration original = new RagTrace.Configuration(
                RetrievalStrategy.VECTOR,
                RagTrace.ConfigurationSource.SYSTEM_DEFAULT,
                false,
                RagTrace.ConfigurationSource.SYSTEM_DEFAULT);
        RagTrace.Configuration changed = new RagTrace.Configuration(
                RetrievalStrategy.BM25,
                RagTrace.ConfigurationSource.USER_OVERRIDE,
                true,
                RagTrace.ConfigurationSource.USER_OVERRIDE);
        when(rag.resolveTurnConfiguration(null, null)).thenReturn(original);
        TurnExecutor executor = new TurnExecutor(
                rag, repository, history, JsonMapper.builder().build(), mock(MemoryRecallService.class));

        try {
            for (long id = 1; id <= 4; id++) executor.dispatch(1L, 1L, 1L, turn(id));
            assertThat(workersEntered.await(5, TimeUnit.SECONDS)).isTrue();
            AtomicReference<RagTrace> captured = new AtomicReference<>();
            executor.dispatch(1L, 1L, 1L, turn(5L), RagTrace.Mode.BASIC, captured::set);
            when(rag.resolveTurnConfiguration(null, null)).thenReturn(changed);
            executor.cancel(5L);

            RagTrace trace = captured.get();
            assertThat(trace.configuration()).isEqualTo(original);
            assertThat(trace.stages().get(RagTrace.Phase.OVERALL).state()).isEqualTo(RagTrace.State.CANCELLED);
            assertThat(trace.stages().get(RagTrace.Phase.QUERY).state()).isEqualTo(RagTrace.State.NOT_EXECUTED);
            assertThat(trace.modelCalls()).isEmpty();
            verify(repository).completeCancellation(5L);
        } finally {
            for (long id = 1; id <= 4; id++) executor.cancel(id);
            release.countDown();
            executor.shutdown();
        }
    }

    private static TurnResponse turn(long id) {
        return new TurnResponse(
                UUID.randomUUID(), MessageStatus.PROCESSING, "q", null, null, null, null, null, id, null, null);
    }
}
