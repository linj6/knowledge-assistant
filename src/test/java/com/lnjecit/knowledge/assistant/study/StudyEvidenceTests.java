package com.lnjecit.knowledge.assistant.study;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.controller.StudyEvidenceController;
import com.lnjecit.knowledge.assistant.study.service.StudyTaskService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

class StudyEvidenceTests {
    private final StudyTaskService tasks = mock(StudyTaskService.class);
    private final KnowledgeBaseService libraries = mock(KnowledgeBaseService.class);
    private final DocumentQueryService documents = mock(DocumentQueryService.class);
    private final StudyEvidenceController controller = new StudyEvidenceController(tasks, libraries, documents);
    private final Authentication user =
            UsernamePasswordAuthenticationToken.authenticated(new AuthPrincipal(1L, "user"), null, null);

    @Test
    void rejectsAnotherUsersTaskBeforeReadingSources() {
        when(tasks.result(10L, 1L, false)).thenThrow(new BusinessException(CommonErrorCode.STUDY_TASK_NOT_FOUND));
        assertThatThrownBy(() -> controller.evidence(10L, "E1", user)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(libraries, documents);
    }

    @Test
    void rejectsInaccessibleLibraryAndUnknownEvidence() {
        savedReport();
        when(libraries.requireOwned(20L, 1L))
                .thenThrow(new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND));
        assertThatThrownBy(() -> controller.evidence(10L, "E1", user)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.evidence(10L, "E2", user)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(documents);
    }

    @Test
    void readsPersistedIdentityWithoutLosingLongPrecision() {
        savedReport();
        controller.evidence(10L, "E1", user);
        verify(libraries).requireOwned(20L, 1L);
        verify(documents).publishedEvidence(20L, 9007199254740993L, 30L, 40L);
    }

    private void savedReport() {
        when(tasks.result(10L, 1L, false))
                .thenReturn(
                        new JsonMapper()
                                .readTree(
                                        """
                    {"sources":[{"evidenceId":"E1","knowledgeBaseId":"20",
                    "documentId":9007199254740993,"indexVersionId":"30","chunkId":40}]}
                    """));
    }
}
