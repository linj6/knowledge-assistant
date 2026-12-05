package com.lnjecit.knowledge.assistant.retrieval.snapshot;

import org.springframework.stereotype.Service;

@Service
public class PublishedVersionSnapshotService {
    private final PublishedVersionSnapshotRepository repository;

    public PublishedVersionSnapshotService(PublishedVersionSnapshotRepository repository) {
        this.repository = repository;
    }
    // 每个请求仅在入口读取一次；后续 PG 和 ES 共同使用 RetrievalContext 中的快照。
    public PublishedVersionSnapshot read(Long knowledgeBaseId) {
        return repository.read(knowledgeBaseId);
    }

    public static final class SnapshotChangedException extends IllegalStateException {
        public SnapshotChangedException() {
            super("SNAPSHOT_CHANGED");
        }
    }

    /** 调用方在数据访问边界单独校验用户归属，再核对发布状态。 */
    public void requireCurrent(PublishedVersionSnapshot expected) {
        if (!expected.equals(read(expected.knowledgeBaseId()))) {
            throw new SnapshotChangedException();
        }
    }
}
