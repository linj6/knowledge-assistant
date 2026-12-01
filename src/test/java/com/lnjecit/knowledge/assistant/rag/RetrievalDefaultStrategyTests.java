package com.lnjecit.knowledge.assistant.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.rag.context.ContextBuilder;
import com.lnjecit.knowledge.assistant.rag.generation.AnswerGenerator;
import com.lnjecit.knowledge.assistant.rag.rewrite.QueryRewriter;
import com.lnjecit.knowledge.assistant.retrieval.RetrievalService;
import com.lnjecit.knowledge.assistant.retrieval.controller.RetrievalController;
import com.lnjecit.knowledge.assistant.retrieval.dto.RetrievalSearchRequest;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalResult;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class RetrievalDefaultStrategyTests {
    @Test
    void configurationAndExplicitStrategiesReachRetrievalAndTrace() {
        verifyProfile("prod", RetrievalStrategy.HYBRID_RRF);
        verifyProfile("local", RetrievalStrategy.VECTOR);
    }

    private void verifyProfile(String profile, RetrievalStrategy expectedDefault) {
        RetrievalService retrieval = mock(RetrievalService.class);
        RetrievalParameters parameters = RetrievalParameters.defaults();
        when(retrieval.search(eq(1L), eq("question"), anyList(), eq(parameters)))
                .thenAnswer(call -> {
                    List<RetrievalStrategy> requested = call.getArgument(2);
                    RetrievalStrategy strategy = requested.getFirst();
                    return List.of(new RetrievalResult(
                            List.of(),
                            new RetrievalDiagnostics(
                                    strategy,
                                    strategy,
                                    false,
                                    RetrievalStatus.EMPTY_RESULT,
                                    "snapshot",
                                    parameters,
                                    List.of(),
                                    null)));
                });

        new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=" + profile)
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(RetrievalService.class, () -> retrieval)
                .withBean(ContextBuilder.class, () -> mock(ContextBuilder.class))
                .withBean(AnswerGenerator.class, () -> mock(AnswerGenerator.class))
                .withBean(QueryRewriter.class, () -> mock(QueryRewriter.class))
                .withBean(KnowledgeBaseService.class, () -> mock(KnowledgeBaseService.class))
                .withUserConfiguration(RagService.class, RetrievalController.class)
                .run(context -> {
                    RagService rag = context.getBean(RagService.class);
                    RetrievalController controller = context.getBean(RetrievalController.class);
                    UsernamePasswordAuthenticationToken authentication =
                            UsernamePasswordAuthenticationToken.authenticated(
                                    new AuthPrincipal(1L, "owner"), null, List.of());
                    assertThat(controller
                                    .search(new RetrievalSearchRequest(1L, "question", null, null), authentication)
                                    .data()
                                    .results())
                            .singleElement()
                            .satisfies(result -> assertThat(result.diagnostics().requestedStrategy())
                                    .isEqualTo(expectedDefault));
                    assertTrace(rag.executeWithTrace(1L, "question", null, null), expectedDefault, parameters);
                    for (RetrievalStrategy explicit : RetrievalStrategy.values()) {
                        assertTrace(rag.executeWithTrace(1L, "question", explicit, null), explicit, parameters);
                    }
                });
    }

    private void assertTrace(
            RagService.RagExecutionResult result, RetrievalStrategy strategy, RetrievalParameters parameters) {
        assertThat(result.trace().retrieval().strategy()).isEqualTo(strategy);
        assertThat(result.trace().retrieval().diagnostics().actualStrategy()).isEqualTo(strategy);
        assertThat(result.trace().retrieval().parameters()).isEqualTo(parameters);
    }
}
