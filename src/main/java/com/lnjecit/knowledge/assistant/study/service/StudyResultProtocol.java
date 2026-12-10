package com.lnjecit.knowledge.assistant.study.service;

import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.StudyReport;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 专题学习结果的内部存储协议。 */
final class StudyResultProtocol {
    static final int V1 = 1;
    static final int V2 = 2;

    // API 将 Long 序列化为字符串。V2 存储协议使用精确的 JSON 整数。
    private static final JsonMapper STORAGE_JSON = new JsonMapper();
    private final JsonMapper json;

    StudyResultProtocol(JsonMapper json) {
        this.json = json;
    }

    String encodeEvidence(StudyTask task, List<Evidence> evidence) {
        validateEvidence(task, evidence);
        ArrayNode array = json.createArrayNode();
        for (Evidence item : evidence) {
            ObjectNode node = array.addObject();
            node.put("id", item.id());
            node.put("source", item.source().name());
            node.put("content", item.content());
            if (item.local() != null) {
                node.set("local", STORAGE_JSON.valueToTree(item.local()));
            } else {
                Evidence.WebMetadata web = item.web();
                ObjectNode metadata = node.putObject("web");
                metadata.put("requestedUrl", web.requestedUrl());
                metadata.put("title", web.title());
                metadata.put("fetchedAt", web.fetchedAt().toString());
                metadata.put("contentSha256", web.contentSha256());
                metadata.put("completeness", web.completeness().name());
            }
        }
        return json.writeValueAsString(array);
    }

    StudyTaskResult encode(StudyTask task, StudyReport report, JsonNode trace, List<Evidence> evidence) {
        if (task.getSourceMode() != StudySourceMode.LOCAL) return encodeV2(task, report, trace, evidence);
        require(task.getId() != null, "/taskId");
        Map<String, Evidence> byId = validateEvidence(task, evidence);
        StudyTaskResult result = new StudyTaskResult();
        result.setTaskId(task.getId());
        result.setSchemaVersion(V1);
        if (report != null) {
            JsonNode encoded = STORAGE_JSON.valueToTree(report);
            validateReport(encoded, byId);
            result.setReport(json.writeValueAsString(report));
        }
        require(trace == null || trace.isObject(), "/trace");
        if (trace != null) result.setTrace(json.writeValueAsString(trace));
        return result;
    }

    /** V2 保留整个任务证据快照。 */
    StudyTaskResult encodeV2(StudyTask task, StudyReport report, JsonNode trace, List<Evidence> evidence) {
        require(task.getId() != null, "/taskId");
        StudyTaskResult result = new StudyTaskResult();
        result.setTaskId(task.getId());
        result.setSchemaVersion(V2);
        result.setEvidence(encodeEvidence(task, evidence));
        if (report != null) {
            JsonNode encoded = STORAGE_JSON.valueToTree(report);
            validateReport(encoded, validateEvidence(task, evidence));
            result.setReport(json.writeValueAsString(encoded));
        }
        require(trace == null || trace.isObject(), "/trace");
        if (trace != null) result.setTrace(json.writeValueAsString(trace));
        return result;
    }

    Parsed parse(StudyTask task, StudyTaskResult result) {
        require(task.getId() != null && task.getId().equals(result.getTaskId()), "/taskId");
        Integer version = result.getSchemaVersion();
        if (!Objects.equals(version, V1) && !Objects.equals(version, V2)) {
            throw new ProtocolException("STUDY_RESULT_VERSION_UNSUPPORTED", "schemaVersion=" + version);
        }
        JsonNode report = parseJson(result.getReport(), "/report");
        JsonNode trace = parseJson(result.getTrace(), "/trace");
        if (version == V1) {
            require(result.getEvidence() == null, "/evidence");
            return new Parsed(report, trace, List.of());
        }
        JsonNode array = parseJson(result.getEvidence(), "/evidence");
        require(array != null && array.isArray(), "/evidence");
        List<Evidence> evidence = new ArrayList<>();
        for (JsonNode item : array) {
            evidence.add(decode(item, "/evidence/" + evidence.size()));
        }
        Map<String, Evidence> byId = validateEvidence(task, evidence);
        if (report != null) validateReport(report, byId);
        require(trace == null || trace.isObject(), "/trace");
        return new Parsed(report, trace, List.copyOf(evidence));
    }

    private Evidence decode(JsonNode item, String path) {
        require(item.isObject(), path);
        String id = string(item, "id", path, false);
        String content = string(item, "content", path, false);
        JsonNode local = item.path("local");
        JsonNode web = item.path("web");
        try {
            Evidence.Source source = Evidence.Source.valueOf(string(item, "source", path, false));
            require(
                    source == Evidence.Source.LOCAL_KNOWLEDGE
                            ? local.isObject() && absent(web)
                            : web.isObject() && absent(local),
                    path + "/source");
            if (source == Evidence.Source.LOCAL_KNOWLEDGE) {
                return Evidence.local(id, content, localMetadata(local, path + "/local"));
            }
            String webPath = path + "/web";
            return new Evidence(id, source, content, null, webMetadata(web, webPath));
        } catch (RuntimeException ex) {
            if (ex instanceof ProtocolException protocol) throw protocol;
            String reason = "EVIDENCE_CONTENT_HASH_MISMATCH".equals(ex.getMessage())
                    ? "/web/contentSha256"
                    : " (" + ex.getClass().getSimpleName() + ")";
            throw invalid(path + reason);
        }
    }

    private Evidence.WebMetadata webMetadata(JsonNode web, String path) {
        require(web.isObject(), path);
        return new Evidence.WebMetadata(
                string(web, "requestedUrl", path, false),
                string(web, "title", path, true),
                Instant.parse(string(web, "fetchedAt", path, false)),
                string(web, "contentSha256", path, false),
                Evidence.Completeness.valueOf(string(web, "completeness", path, false)));
    }

    private Evidence.LocalMetadata localMetadata(JsonNode node, String path) {
        return new Evidence.LocalMetadata(
                integer(node, "knowledgeBaseId", path, false),
                integer(node, "documentId", path, false),
                integer(node, "indexVersionId", path, false),
                integer(node, "chunkId", path, false),
                string(node, "headingPath", path, true),
                (int) integer(node, "sourceStart", path, true),
                (int) integer(node, "sourceEnd", path, true));
    }

    private Map<String, Evidence> validateEvidence(StudyTask task, List<Evidence> evidence) {
        StudySourceMode mode = task.getSourceMode();
        require(
                mode != null
                        && task.getExplorationMode() != null
                        && mode.allows(task.getExplorationMode(), task.getKnowledgeBaseId())
                        && (mode == StudySourceMode.WEB) == (task.getKnowledgeBaseName() == null),
                "/task/sourceMode");
        Map<String, Evidence> byId = new LinkedHashMap<>();
        for (int index = 0; index < evidence.size(); index++) {
            Evidence item = evidence.get(index);
            String path = "/evidence/" + index;
            require(item != null && byId.putIfAbsent(item.id(), item) == null, path + "/id");
            if (item.source() == Evidence.Source.LOCAL_KNOWLEDGE) {
                require(mode != StudySourceMode.WEB, path + "/source");
                require(task.getKnowledgeBaseId().equals(item.knowledgeBaseId()), path + "/local/knowledgeBaseId");
            } else {
                require(mode != StudySourceMode.LOCAL, path + "/source");
            }
        }
        return byId;
    }

    private void validateReport(JsonNode report, Map<String, Evidence> evidence) {
        require(report.isObject() && report.path("sources").isArray(), "/report/sources");
        Set<String> references;
        try {
            StudyReport.Content content = json.treeToValue(report.path("content"), StudyReport.Content.class);
            references = StudyCoverage.references(content.structure());
            content.details().forEach(topic -> topic.claims().forEach(claim -> references.addAll(claim.evidenceIds())));
        } catch (RuntimeException ex) {
            throw invalid("/report/content (" + ex.getClass().getSimpleName() + ")");
        }
        // 报告来源只记录实际引用。已收集证据允许超出报告的引用集合。
        int index = 0;
        for (JsonNode source : report.path("sources")) {
            String path = "/report/sources/" + index++;
            String id = string(source, "evidenceId", path, false);
            Evidence item = evidence.get(id);
            require(references.remove(id) && item != null, path + "/evidenceId");
            require(item.source().name().equals(string(source, "source", path, false)), path + "/source");
            try {
                if (item.web() == null) {
                    require(
                            absent(source.path("web")) && item.local().equals(localMetadata(source, path)),
                            path + "/identity");
                } else {
                    for (String field :
                            List.of("knowledgeBaseId", "documentId", "indexVersionId", "chunkId", "headingPath")) {
                        require(absent(source.path(field)), path + "/" + field);
                    }
                    for (String field : List.of("sourceStart", "sourceEnd")) {
                        require(
                                absent(source.path(field)) || integer(source, field, path, true) == 0,
                                path + "/" + field);
                    }
                    require(item.web().equals(webMetadata(source.path("web"), path + "/web")), path + "/identity");
                }
            } catch (RuntimeException ex) {
                if (ex instanceof ProtocolException protocol) throw protocol;
                throw invalid(path + "/identity");
            }
        }
        require(references.isEmpty(), "/report/content evidenceIds");
    }

    private JsonNode parseJson(String value, String path) {
        if (value == null) return null;
        try {
            return json.readTree(value);
        } catch (RuntimeException ex) {
            throw invalid(path + " (" + ex.getClass().getSimpleName() + ")");
        }
    }

    private static boolean absent(JsonNode node) {
        return node.isMissingNode() || node.isNull();
    }

    private static String string(JsonNode node, String field, String path, boolean nullable) {
        JsonNode value = node.path(field);
        if (nullable && absent(value)) return null;
        require(value.isString(), path + "/" + field);
        return value.asString();
    }

    private static long integer(JsonNode node, String field, String path, boolean narrow) {
        JsonNode value = node.path(field);
        require(
                value.isIntegralNumber() && (narrow ? value.canConvertToInt() : value.canConvertToLong()),
                path + "/" + field);
        return value.longValue();
    }

    private static void require(boolean condition, String path) {
        if (!condition) throw invalid(path);
    }

    private static ProtocolException invalid(String diagnostic) {
        return new ProtocolException("STUDY_RESULT_PROTOCOL_INVALID", diagnostic);
    }

    record Parsed(JsonNode report, JsonNode trace, List<Evidence> evidence) {}

    static final class ProtocolException extends IllegalStateException {
        ProtocolException(String code, String diagnostic) {
            super(code + ": " + diagnostic);
        }
    }
}
