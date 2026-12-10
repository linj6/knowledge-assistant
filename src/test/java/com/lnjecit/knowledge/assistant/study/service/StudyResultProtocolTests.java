package com.lnjecit.knowledge.assistant.study.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lnjecit.knowledge.assistant.auth.service.AuthPrincipal;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.document.entity.DocumentChunk;
import com.lnjecit.knowledge.assistant.document.service.DocumentQueryService;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.controller.StudyEvidenceController;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.exploring.StudyDynamicExploration;
import com.lnjecit.knowledge.assistant.study.exploring.StudyEvidenceCollector;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.StudyExplorationMode;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Claim;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

class StudyResultProtocolTests {
    private final JsonMapper json = new JsonMapper();
    private final StudyResultProtocol protocol = new StudyResultProtocol(json);

    @Test
    void validatesFourSourceCombinationsAndRequiresConfirmation() {
        for (StudySourceMode source : StudySourceMode.values()) {
            for (StudyExplorationMode exploration : StudyExplorationMode.values()) {
                for (Long base : new Long[] {null, 0L, -1L, 7L}) {
                    StudyRequest request = new StudyRequest(1, base, "topic", null, exploration, source);
                    boolean expected =
                            switch (source) {
                                case LOCAL -> Long.valueOf(7).equals(base);
                                case HYBRID -> exploration == StudyExplorationMode.DYNAMIC
                                        && Long.valueOf(7).equals(base);
                                case WEB -> exploration == StudyExplorationMode.DYNAMIC && base == null;
                            };
                    if (expected) StudyRequest.validate(request);
                    else
                        assertThatThrownBy(() -> StudyRequest.validate(request)).hasMessage("INVALID_STUDY_SCOPE");
                }
            }
        }
        StudyTaskMapper tasks = mock(StudyTaskMapper.class);
        RedissonClient redis = mock(RedissonClient.class);
        StudyTaskExecutor executor = mock(StudyTaskExecutor.class);
        StudyTaskService service = new StudyTaskService(
                tasks,
                mock(StudyTaskResultMapper.class),
                mock(KnowledgeBaseService.class),
                redis,
                mock(PlatformTransactionManager.class),
                json,
                executor,
                mock(StudyDynamicExploration.class));
        StudyRequest web = new StudyRequest(1, null, "topic", null, StudyExplorationMode.DYNAMIC, StudySourceMode.WEB);
        assertThatThrownBy(() -> service.create(web)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(tasks, redis, executor);
        StudyRequest hybrid =
                new StudyRequest(1, 7L, "topic", null, StudyExplorationMode.DYNAMIC, StudySourceMode.HYBRID);
        assertThatThrownBy(() -> service.create(hybrid)).isInstanceOf(BusinessException.class);
    }

    @Test
    void collectsAndRoundTripsMixedEvidenceWithSharedIds() {
        StudyEvidenceCollector collector = new StudyEvidenceCollector(7L);
        String url = "https://example.org/p";
        assertThat(collector.addWeb(url, null, Instant.EPOCH, "摘要", Evidence.Completeness.UNKNOWN))
                .isEqualTo("E1");
        DocumentChunk chunk = new DocumentChunk();
        chunk.setId(3L);
        chunk.setKnowledgeBaseId(7L);
        chunk.setDocumentId(9007199254740993L);
        chunk.setIndexVersionId(2L);
        chunk.setSourceStart(0);
        chunk.setSourceEnd(1);
        chunk.setContent("本");
        assertThat(collector.add(chunk)).isEqualTo("E2");
        assertThat(collector.addWeb(
                        url, "新标题", Instant.EPOCH.plusSeconds(1), "摘要", Evidence.Completeness.TRUNCATED_BY_APPLICATION))
                .isEqualTo("E1");
        assertThat(collector.addWeb(url, null, Instant.EPOCH, "续", Evidence.Completeness.UNKNOWN))
                .isEqualTo("E3");
        assertThat(collector.add(chunk)).isEqualTo("E2");
        chunk.setContent("错");
        assertThatThrownBy(() -> collector.add(chunk)).hasMessage("EXPLORATION_EVIDENCE_CONFLICT");

        StudyTask task = task();
        StudyTaskResult result = new StudyTaskResult();
        result.setTaskId(task.getId());
        result.setSchemaVersion(2);
        List<Evidence> evidence = collector.evidence();
        String encoded = protocol.encodeEvidence(task, evidence);
        result.setEvidence(encoded);
        StudyReport.Content content = new StudyReport.Content(
                List.of(new Claim("结论", List.of("E2"))), List.of(), List.of(), List.of(), List.of(), List.of());
        result.setReport(
                json.writeValueAsString(new StudyReport(content, StudyReport.resolveSources(content, evidence))));
        assertThat(protocol.parse(task, result).evidence()).containsExactlyElementsOf(evidence);

        StudyReport.Content mixed = new StudyReport.Content(
                List.of(new Claim("结论", List.of("E1", "E2"))), List.of(), List.of(), List.of(), List.of(), List.of());
        StudyTaskResult mixedResult = protocol.encodeV2(
                task, new StudyReport(mixed, StudyReport.resolveSources(mixed, evidence)), null, evidence);
        assertThat(protocol.parse(task, mixedResult).report().path("sources").size())
                .isEqualTo(2);
        assertThat(protocol.parse(task, mixedResult).evidence()).containsExactlyElementsOf(evidence);

        result.setReport(result.getReport().replace("9007199254740993", "9007199254740992"));
        assertThatThrownBy(() -> protocol.parse(task, result)).hasMessageContaining("/report/sources/0/identity");
        result.setReport(null);
        for (String invalid : List.of(
                "null",
                "{}",
                encoded.replace("摘要", "篡改"),
                encoded.replace("9007199254740993", "\"9007199254740993\""),
                encoded.replace("\"E3\"", "\"E1\""),
                encoded.replace("\"WEB\"", "\"LOCAL_KNOWLEDGE\""))) {
            result.setEvidence(invalid);
            assertThatThrownBy(() -> protocol.parse(task, result))
                    .hasMessageContaining("STUDY_RESULT_PROTOCOL_INVALID");
        }
        result.setEvidence(encoded);
        task.setSourceMode(StudySourceMode.LOCAL);
        assertThatThrownBy(() -> protocol.parse(task, result)).hasMessageContaining("/evidence/0/source");
        result.setSchemaVersion(9);
        assertThatThrownBy(() -> protocol.parse(task, result)).hasMessageContaining("STUDY_RESULT_VERSION_UNSUPPORTED");
    }

    @Test
    void roundTripsWebSourcesAndRejectsForgedLocators() {
        StudyTask task = task();
        task.setSourceMode(StudySourceMode.WEB);
        task.setKnowledgeBaseId(null);
        task.setKnowledgeBaseName(null);
        Evidence cited =
                Evidence.web("E1", "正文", "https://example.org/p", "标题", Instant.EPOCH, Evidence.Completeness.UNKNOWN);
        Evidence uncited =
                Evidence.web("E2", "补充", "https://example.org/q", null, Instant.EPOCH, Evidence.Completeness.UNKNOWN);
        List<Evidence> snapshot = List.of(cited, uncited);
        StudyReport.Content content = new StudyReport.Content(
                List.of(new Claim("结论", List.of("E1"))), List.of(), List.of(), List.of(), List.of(), List.of());
        StudyTaskResult result = protocol.encodeV2(
                task, new StudyReport(content, StudyReport.resolveSources(content, snapshot)), null, snapshot);
        assertThat(protocol.parse(task, result).evidence()).containsExactly(cited, uncited);
        String report = result.getReport();
        for (String invalid : List.of(
                report.replace("/p", "/forged"),
                report.replace(cited.web().contentSha256(), "0".repeat(64)),
                report.replace("\"WEB\"", "\"LOCAL_KNOWLEDGE\""),
                report.replace("\"E1\"", "\"E99\""))) {
            result.setReport(invalid);
            assertThatThrownBy(() -> protocol.parse(task, result))
                    .hasMessageContaining("STUDY_RESULT_PROTOCOL_INVALID");
        }
    }

    @Test
    void preservesLocalSourceShapeForV1AndAcceptsLocalOnlyHybridV2() {
        StudyTask task = task();
        Evidence local =
                Evidence.local("E1", "正文", new Evidence.LocalMetadata(7L, 9007199254740993L, 2L, 3L, null, 0, 1));
        StudyReport.Content content = new StudyReport.Content(
                List.of(new Claim("结论", List.of("E1"))), List.of(), List.of(), List.of(), List.of(), List.of());
        StudyReport report = new StudyReport(content, StudyReport.resolveSources(content, List.of(local)));
        var v2 = protocol.encodeV2(task, report, null, List.of(local));
        assertThat(protocol.parse(task, v2).evidence()).containsExactly(local);
        var historical = new StudyTaskResult();
        historical.setTaskId(task.getId());
        historical.setSchemaVersion(1);
        historical.setReport(json.writeValueAsString(report));
        task.setSourceMode(StudySourceMode.LOCAL);
        var source = protocol.parse(task, historical).report().path("sources").get(0);
        assertThat(source.has("web")).isFalse();
        assertThat(source.path("documentId").longValue()).isEqualTo(9007199254740993L);
    }

    @Test
    void rejectsResultsFromAnotherTaskForBothVersions() {
        StudyTask task = task();
        StudyTaskResult result = new StudyTaskResult();
        result.setTaskId(task.getId() - 1);
        for (int version : List.of(1, 2)) {
            result.setSchemaVersion(version);
            assertThatThrownBy(() -> protocol.parse(task, result)).hasMessageContaining("/taskId");
        }
    }

    @Test
    void exposesOnlyDeliveredReportReferencesAndKeepsWebSnapshotsTaskScoped() {
        StudyTaskMapper tasks = mock(StudyTaskMapper.class);
        StudyTaskResultMapper results = mock(StudyTaskResultMapper.class);
        KnowledgeBaseService bases = mock(KnowledgeBaseService.class);
        DocumentQueryService documents = mock(DocumentQueryService.class);
        StudyDynamicExploration exploration = mock(StudyDynamicExploration.class);
        StudyTaskService service = new StudyTaskService(
                tasks,
                results,
                bases,
                mock(RedissonClient.class),
                mock(PlatformTransactionManager.class),
                json,
                mock(StudyTaskExecutor.class),
                exploration);
        StudyEvidenceController controller = new StudyEvidenceController(service, bases, documents);
        var user = UsernamePasswordAuthenticationToken.authenticated(new AuthPrincipal(1L, "owner"), null, null);
        StudyTask first = task();
        StudyTask second = task();
        second.setId(2L);
        long big = 9007199254740993L;
        Evidence local =
                Evidence.local("E2", "已收集的本地正文", new Evidence.LocalMetadata(7L, big, big + 1, big + 2, null, 0, 1));
        var trace = json.readTree("{\"nodes\":[]}");
        for (StudyTask task : List.of(first, second)) {
            task.setStatus(StudyTaskStatus.PARTIAL);
            List<Evidence> evidence = List.of(
                    Evidence.web(
                            "E1",
                            "快照 " + task.getId(),
                            "https://example.org/cited",
                            null,
                            Instant.EPOCH,
                            Evidence.Completeness.UNKNOWN),
                    local,
                    Evidence.web(
                            "E3",
                            "未引用正文",
                            "https://example.org/uncited",
                            null,
                            Instant.EPOCH,
                            Evidence.Completeness.UNKNOWN));
            StudyReport.Content content = new StudyReport.Content(
                    List.of(new Claim("结论", List.of("E1", "E2"))),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of());
            StudyReport report = new StudyReport(content, StudyReport.resolveSources(content, evidence));
            when(tasks.selectOwned(task.getId(), 1L)).thenReturn(task);
            when(results.selectById(task.getId())).thenReturn(protocol.encodeV2(task, report, trace, evidence));
        }

        when(bases.requireOwned(7L, 1L)).thenThrow(new BusinessException(CommonErrorCode.KNOWLEDGE_BASE_NOT_FOUND));
        var report = service.result(big, 1L, false);
        assertThat(report.at("/sources/1/documentId").isString()).isTrue();
        assertThat(report.at("/sources/1/documentId").asString()).isEqualTo(Long.toString(big));
        assertThat(report.at("/sources/1/indexVersionId").asString()).isEqualTo(Long.toString(big + 1));
        assertThat(report.at("/sources/1/chunkId").asString()).isEqualTo(Long.toString(big + 2));
        assertThat(report.at("/sources/1/knowledgeBaseId").asString()).isEqualTo("7");
        assertThat(report.at("/sources/0/chunkId").isMissingNode()).isTrue();
        assertThat(report.toString()).doesNotContain("快照", "未引用正文", "已收集的本地正文");
        assertThat(service.result(big, 1L, true)).isEqualTo(trace);
        for (long id : List.of(big, 2L)) {
            var response = json.valueToTree(controller.evidence(id, "E1", user));
            assertThat(response.at("/data/source").asString()).isEqualTo("WEB");
            assertThat(response.at("/data/content").asString()).isEqualTo("快照 " + id);
            assertThat(response.at("/data/web/requestedUrl").asString()).isEqualTo("https://example.org/cited");
        }
        assertThatThrownBy(() -> controller.evidence(big, "E2", user)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> controller.evidence(big, "E3", user)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.evidence(big, 2L, "E1")).isInstanceOf(BusinessException.class);
        for (StudyTaskStatus status :
                List.of(StudyTaskStatus.FAILED, StudyTaskStatus.CANCELLED, StudyTaskStatus.INSUFFICIENT_EVIDENCE)) {
            first.setStatus(status);
            assertThatThrownBy(() -> service.result(big, 1L, false)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service.evidence(big, 1L, "E1")).isInstanceOf(BusinessException.class);
            assertThat(service.result(big, 1L, true)).isEqualTo(trace);
        }
        verifyNoInteractions(documents, exploration);
    }

    private static StudyTask task() {
        StudyTask task = new StudyTask();
        task.setId(9007199254740993L);
        task.setSourceMode(StudySourceMode.HYBRID);
        task.setExplorationMode(StudyExplorationMode.DYNAMIC);
        task.setKnowledgeBaseId(7L);
        task.setKnowledgeBaseName("本地");
        return task;
    }
}
