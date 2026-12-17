package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.knowledge.repository.KnowledgeBaseRepository;
import com.lnjecit.knowledge.assistant.training.entity.TrainingExecution;
import com.lnjecit.knowledge.assistant.training.entity.TrainingTask;
import com.lnjecit.knowledge.assistant.training.repository.TrainingTaskRepository;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class TrainingLocalAccess {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final TrainingTaskRepository tasks;
    private final KnowledgeBaseRepository bases;

    public TrainingLocalAccess(TrainingTaskRepository tasks, KnowledgeBaseRepository bases) {
        this.tasks = tasks;
        this.bases = bases;
    }

    record Locked(TrainingTask task, boolean sourceAvailable) {
        boolean permits(TrainingExecution execution) {
            return sourceAvailable || explicitlyIndependent(execution.result());
        }
    }

    // 来源预读仅确定锁范围，取得 Task 锁后重新核对身份和来源。
    Optional<Locked> lock(long owner, long taskId) {
        TrainingTask snapshot = tasks.findTask(owner, taskId).orElse(null);
        if (snapshot == null) {
            return Optional.empty();
        }
        boolean available = snapshot.knowledgeBaseId() == null
                ? "GENERAL".equals(snapshot.sourceMode())
                : bases.lockOwnedActive(snapshot.knowledgeBaseId(), owner);
        return tasks.lockOwned(owner, taskId)
                .filter(task -> Objects.equals(task.knowledgeBaseId(), snapshot.knowledgeBaseId())
                        && task.sourceMode().equals(snapshot.sourceMode()))
                .map(task -> new Locked(task, available));
    }

    static String initial(TrainingTask task) {
        return JSON.createObjectNode()
                .put("schemaVersion", 1)
                .put("requiresLocalAccess", "LOCAL".equals(task.sourceMode()))
                .toString();
    }

    static boolean explicitlyIndependent(String result) {
        if (result == null) {
            return false;
        }
        JsonNode dependency = JSON.readTree(result).path("requiresLocalAccess");
        return dependency.isBoolean() && !dependency.asBoolean();
    }

    static long dependencyRevision(String result) {
        if (result == null) {
            return 0;
        }
        JsonNode revision = JSON.readTree(result).get("localDependencyRevision");
        if (revision == null) {
            return 0;
        }
        return revision.isIntegralNumber() && revision.canConvertToLong() && revision.asLong() >= 0
                ? revision.asLong()
                : -1;
    }

    static boolean sameDependency(String current, String snapshot) {
        long revision = dependencyRevision(current);
        return revision >= 0
                && revision == dependencyRevision(snapshot)
                && explicitlyIndependent(current) == explicitlyIndependent(snapshot);
    }
}
