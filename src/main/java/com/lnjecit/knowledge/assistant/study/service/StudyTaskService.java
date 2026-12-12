package com.lnjecit.knowledge.assistant.study.service;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.common.error.BusinessException;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.knowledge.service.KnowledgeBaseService;
import com.lnjecit.knowledge.assistant.study.dto.StudyTaskResponse;
import com.lnjecit.knowledge.assistant.study.entity.StudyTask;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskResult;
import com.lnjecit.knowledge.assistant.study.entity.StudyTaskStatus;
import com.lnjecit.knowledge.assistant.study.exploring.StudyDynamicExploration;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskMapper;
import com.lnjecit.knowledge.assistant.study.mapper.StudyTaskResultMapper;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.StudyRequest;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.LongCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class StudyTaskService {
    private static final Logger LOG = LoggerFactory.getLogger(StudyTaskService.class);
    private final StudyTaskMapper tasks;
    private final StudyTaskResultMapper results;
    private final KnowledgeBaseService bases;
    private final RedissonClient redis;
    private final TransactionTemplate submission;
    private final JsonMapper json;
    private final StudyResultProtocol resultProtocol;
    private final StudyTaskExecutor executor;
    private final StudyDynamicExploration exploration;

    public StudyTaskService(
            StudyTaskMapper tasks,
            StudyTaskResultMapper results,
            KnowledgeBaseService bases,
            RedissonClient redis,
            PlatformTransactionManager transactions,
            JsonMapper json,
            StudyTaskExecutor executor,
            StudyDynamicExploration exploration) {
        this.tasks = tasks;
        this.results = results;
        this.bases = bases;
        this.redis = redis;
        this.json = json;
        this.resultProtocol = new StudyResultProtocol(json);
        this.executor = executor;
        this.exploration = exploration;
        submission = new TransactionTemplate(transactions);
        submission.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public StudyTaskResponse create(StudyRequest request) {
        return create(request, false);
    }

    public StudyTaskResponse create(StudyRequest request, boolean webEgressConfirmed) {
        try {
            StudyRequest.validate(request);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        if (request.sourceMode() != StudySourceMode.LOCAL) {
            if (!webEgressConfirmed) throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
            // 获取提交锁之前仅检查本地工具装配，避免创建已知无法执行的任务。
            if (!exploration.webToolsAvailable()) throw new BusinessException(CommonErrorCode.STUDY_WEB_UNAVAILABLE);
        }
        RLock lock = acquire(request.ownerUserId());
        StudyTask task;
        boolean unlocked = false;
        try {
            // 独立事务实际提交或回滚后 execute 才返回，随后释放同一线程持有的锁。
            task = submission.execute(status -> insertPending(request));
        } finally {
            try {
                lock.unlock();
                unlocked = true;
            } catch (RedisException | IllegalMonitorStateException ex) {
                // 释放结果未知时停止投递。
                LOG.warn("专题学习提交锁释放失败");
            }
        }
        LOG.info("event=STUDY_TASK_CREATED requestId={} taskId={}", RequestIdContext.current(), task.getId());
        if (!unlocked) {
            long taskId = task.getId();
            submission.executeWithoutResult(
                    status -> tasks.failPending(taskId, "TASK_SUBMISSION_UNLOCK_FAILED", "专题学习提交锁释放失败"));
            task = tasks.selectOwned(taskId, request.ownerUserId());
        } else if (!executor.submit(task.getId())) {
            task = tasks.selectOwned(task.getId(), request.ownerUserId());
        }
        return StudyTaskResponse.from(task, json);
    }

    private RLock acquire(long ownerUserId) {
        try {
            RLock lock = redis.getLock("knowledge-assistant:study:submit:" + ownerUserId);
            // 仅指定等待时间，由 Redisson 看门狗为持有中的锁续期。
            if (!lock.tryLock(1, TimeUnit.SECONDS)) {
                throw new BusinessException(CommonErrorCode.STUDY_SUBMISSION_BUSY);
            }
            return lock;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(CommonErrorCode.STUDY_SUBMISSION_UNAVAILABLE);
        } catch (RedisException ex) {
            throw new BusinessException(CommonErrorCode.STUDY_SUBMISSION_UNAVAILABLE);
        }
    }

    private StudyTask insertPending(StudyRequest request) {
        long owner = request.ownerUserId();
        Long baseId = request.knowledgeBaseId();
        String baseName = null;
        if (request.sourceMode() != StudySourceMode.WEB) {
            // 与知识库删除共用行锁，确保任务提交期间知识库有效。
            bases.lockOwnedActive(baseId, owner);
            baseName = bases.requireOwned(baseId, owner).getName();
        }
        if (tasks.existsActiveByOwner(owner)) {
            throw new BusinessException(CommonErrorCode.STUDY_TASK_ACTIVE);
        }
        StudyTask task = new StudyTask();
        task.setOwnerUserId(owner);
        task.setKnowledgeBaseId(baseId);
        task.setKnowledgeBaseName(baseName);
        task.setTopic(request.topic().strip());
        task.setLearningGoal(
                request.learningGoal() == null ? null : request.learningGoal().strip());
        task.setExplorationMode(request.explorationMode());
        task.setSourceMode(request.sourceMode());
        task.setStatus(StudyTaskStatus.PENDING);
        tasks.insert(task);
        return tasks.selectOwned(task.getId(), owner);
    }

    public StudyTaskResponse.Page list(
            long owner,
            String keyword,
            Long baseId,
            StudyTaskStatus status,
            StudySourceMode sourceMode,
            int page,
            int pageSize) {
        String filter = keyword == null || keyword.isBlank() ? null : keyword.strip();
        List<StudyTaskResponse> items =
                tasks
                        .selectHistory(owner, filter, baseId, status, sourceMode, pageSize, (page - 1L) * pageSize)
                        .stream()
                        .map(task -> StudyTaskResponse.from(task, json))
                        .toList();
        return new StudyTaskResponse.Page(
                items, page, pageSize, tasks.countHistory(owner, filter, baseId, status, sourceMode));
    }

    public StudyTaskResponse get(long id, long owner) {
        return StudyTaskResponse.from(requireOwned(id, owner), json);
    }

    public StudyTaskResponse cancel(long id, long owner) {
        // 独立事务提交后再通知工作实例，Redis 故障不会撤销数据库状态。
        StudyTask task = submission.execute(tx -> {
            tasks.cancelOwned(id, owner);
            return requireOwned(id, owner);
        });
        if (task.getStatus() == StudyTaskStatus.CANCEL_REQUESTED || task.getStatus() == StudyTaskStatus.CANCELLED) {
            executor.cancelLocal(id);
            try {
                redis.getTopic(StudyTaskMaintenance.CANCEL_CHANNEL, LongCodec.INSTANCE)
                        .publish(id);
            } catch (RedisException failure) {
                LOG.warn("专题学习取消广播失败 taskId={}", id);
            }
        }
        return StudyTaskResponse.from(task, json);
    }

    public JsonNode result(long id, long owner, boolean trace) {
        StudyTask task = requireOwned(id, owner);
        StudyTaskResult result = results.selectById(id);
        if (trace) {
            // 诊断 Trace 也可用于没有交付报告的任务。
            JsonNode content =
                    result == null ? null : resultProtocol.parse(task, result).trace();
            if (content == null) throw new BusinessException(CommonErrorCode.STUDY_TRACE_NOT_FOUND);
            return content;
        }
        JsonNode report = requireReport(task, result).report();
        if (result.getSchemaVersion() == StudyResultProtocol.V1) return report;

        ObjectNode response = json.createObjectNode();
        response.set("content", report.path("content"));
        ArrayNode sources = response.putArray("sources");
        for (JsonNode source : report.path("sources")) {
            ObjectNode projected = sources.addObject();
            projected.set("evidenceId", source.get("evidenceId"));
            projected.set("source", source.get("source"));
            if (Evidence.Source.WEB.name().equals(source.path("source").asString())) {
                ObjectNode web = projected.putObject("web");
                copyFields(
                        source.path("web"),
                        web,
                        List.of("requestedUrl", "title", "fetchedAt", "contentSha256", "completeness"));
            } else {
                for (String field : List.of("knowledgeBaseId", "documentId", "indexVersionId", "chunkId")) {
                    projected.put(field, Long.toString(source.path(field).longValue()));
                }
                copyFields(source, projected, List.of("headingPath", "sourceStart", "sourceEnd"));
            }
        }
        return response;
    }

    private static void copyFields(JsonNode source, ObjectNode target, List<String> fields) {
        for (String field : fields) {
            if (source.has(field)) target.set(field, source.get(field));
        }
    }

    public EvidenceReference evidence(long id, long owner, String evidenceId) {
        StudyTask task = requireOwned(id, owner);
        StudyResultProtocol.Parsed parsed = requireReport(task, results.selectById(id));
        // 先检查报告引用，再从同一任务的已校验快照中查找 WEB 正文。
        for (JsonNode source : parsed.report().path("sources")) {
            if (!evidenceId.equals(source.path("evidenceId").asString())) continue;
            Evidence snapshot = parsed.evidence().stream()
                    .filter(item -> item.source() == Evidence.Source.WEB && evidenceId.equals(item.id()))
                    .findFirst()
                    .orElse(null);
            return new EvidenceReference(source, snapshot);
        }
        throw new BusinessException(CommonErrorCode.NOT_FOUND);
    }

    public record EvidenceReference(JsonNode source, Evidence webSnapshot) {}

    private StudyResultProtocol.Parsed requireReport(StudyTask task, StudyTaskResult result) {
        if (result != null
                && (task.getStatus() == StudyTaskStatus.SUCCESS || task.getStatus() == StudyTaskStatus.PARTIAL)) {
            StudyResultProtocol.Parsed parsed = resultProtocol.parse(task, result);
            if (parsed.report() != null) return parsed;
        }
        throw new BusinessException(CommonErrorCode.STUDY_REPORT_NOT_FOUND);
    }

    public void delete(long id, long owner) {
        // 删除条件与写入在同一条 SQL 中判断，数据库负责级联删除结果。
        if (tasks.deleteOwnedTerminal(id, owner) == 0) {
            requireOwned(id, owner);
            throw new BusinessException(CommonErrorCode.STUDY_TASK_ACTIVE);
        }
    }

    private StudyTask requireOwned(long id, long owner) {
        StudyTask task = tasks.selectOwned(id, owner);
        if (task == null) throw new BusinessException(CommonErrorCode.STUDY_TASK_NOT_FOUND);
        return task;
    }
}
