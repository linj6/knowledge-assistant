export const taskPath = '/api/v1/study/tasks';

export const statusLabels = {
    PENDING: '等待执行',
    RUNNING: '执行中',
    CANCEL_REQUESTED: '正在取消',
    SUCCESS: '学习完成',
    PARTIAL: '部分完成',
    INSUFFICIENT_EVIDENCE: '证据不足',
    FAILED: '执行失败',
    CANCELLED: '已取消',
};
export type Status = keyof typeof statusLabels;
export const activeStatuses: Status[] = ['PENDING', 'RUNNING', 'CANCEL_REQUESTED'];
export const isActive = (task: StudyTask) => activeStatuses.includes(task.status);

export const stages = {
    PLANNING: '学习规划',
    EXPLORING: '资料探索',
    OUTLINING: '构建大纲',
    GENERATING: '生成报告',
    VALIDATING: '报告校验',
};

export const sourceLabels = {
    LOCAL: '仅知识库',
    WEB: '仅公开网页',
    HYBRID: '知识库和公开网页',
};
export type SourceMode = keyof typeof sourceLabels;

export type Mode = 'FIXED' | 'DYNAMIC';
export type NodeProgress = { status: string; elapsedMillis?: string | number | null; error?: string | null };
export type StudyTask = {
    id: string;
    knowledgeBaseId: string | null;
    knowledgeBaseName: string | null;
    sourceMode?: SourceMode;
    topic: string;
    learningGoal: string | null;
    explorationMode: Mode;
    status: Status;
    currentStage: keyof typeof stages | null;
    progress: Partial<Record<keyof typeof stages, NodeProgress>>;
    errorMessage: string | null;
    errorCode: string | null;
    createdAt: string;
};
export type Claim = { text: string; evidenceIds: string[] };
type Topic = { subtopicIndex: number; coverage: 'COVERED' | 'PARTIAL' | 'MISSING'; claims: Claim[] };
export type StudyReport = {
    content?: {
        overview: Claim[];
        topics: Topic[];
        details: Topic[];
        relationships: Claim[];
        learningOrder: number[];
        gaps: { subtopicIndex: number; missingKnowledge: string }[];
    };
    sections?: unknown[];
    sources?: StudySource[];
};

type WebMetadata = {
    requestedUrl: string;
    title: string | null;
    fetchedAt: string;
    contentSha256: string;
    completeness: 'UNKNOWN' | 'TRUNCATED_BY_APPLICATION';
};

type StudySource = { evidenceId: string } & (
    | { source?: 'LOCAL_KNOWLEDGE' }
    | { source: 'WEB'; web: WebMetadata }
);

export type StudyEvidence =
    | {
          source?: 'LOCAL_KNOWLEDGE';
          filename: string;
          chunkId: string;
          headingPath: string | null;
          sourceStart: number | null;
          sourceEnd: number | null;
          content: string;
      }
    | { source: 'WEB'; evidenceId: string; content: string; web: WebMetadata };
