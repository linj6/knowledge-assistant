import { onBeforeUnmount, ref, shallowRef, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ApiError, errorMessage, request } from './http';
import { account } from './auth';

export const tasks = '/api/v1/training/tasks';
export type Stats = {
    progress: number;
    coverage: number;
    attainment: number;
    total: number;
    completed: number;
    skipped: number;
    covered: number;
    targetReached: number;
    formalAssessments: number;
    effectiveAssessments: number;
    levelDistribution: Record<string, number>;
    weaknessCounts: Record<string, number>;
    moduleKey?: string;
};
export type Statistics = { topic: Stats; modules: Stats[]; completionReason: string };
export type Task = {
    id: string;
    topic: string;
    status: string;
    sourceMode: string;
    knowledgeBaseName: string | null;
    stateVersion: string;
    outcomeVersion: string;
    activePlanVersion: number | null;
    currentModule: string | null;
    currentPoint: string | null;
    updatedAt: string;
    completionReason: string | null;
    statistics: Statistics | null;
    deletable: boolean;
    reusable: boolean;
    sourceAvailable: boolean;
};
export type Receipt = { taskId: string; executionId: string; executionStatus: string; stateVersion: string };
export type Execution = {
    id: string;
    clientRequestId: string;
    action: string;
    status: string;
    currentStep: string;
    errorCode: string | null;
    turnId: string | null;
    actualSourceMode: string;
    recoveryActions: string[];
    runVersion: string;
    updatedAt: string;
};
export type State = {
    taskStatus: string;
    stateVersion: string;
    outcomeVersion: string;
    latestHistorySequence: string;
    activeExecution: Execution | null;
    latestExecution: Execution | null;
    availableActions: string[];
    pendingPlanVersion: number | null;
    completionCandidate: string | null;
    dynamicEnabled: boolean;
    generalAuthorized: boolean;
    sourceAvailable: boolean;
    currentPointKey: string | null;
    currentTurnId: string | null;
    assessmentDisposition: string | null;
    rejectionRequestId: string | null;
};
export type Point = {
    id: string;
    pointKey: string;
    title: string;
    objective: string;
    isKeyPoint: boolean;
    recommendedDifficulty: string;
    masteryLevel: string;
    trainingStatus: string;
};
export type Module = {
    id: string;
    moduleKey: string;
    title: string;
    description: string;
    priority: string;
    targetDepth: string;
    points: Point[];
};
export type Plan = {
    version: number;
    draftRevision: string;
    objective: string;
    changeReason: string | null;
    modules: Module[];
    identityRequiresRebuild: boolean;
    changes: { title: string; changes: string[] }[];
    identityReview: { kind: string; candidateKey: string; possibleContinuations: string[] }[];
    identityOrigins: { kind: string; key: string; title: string; objective: string }[];
};
export type Workspace = {
    task: Task;
    state: State;
    activePlan: Plan | null;
    currentTurn: {
        id: string;
        question: string | null;
        status: string;
        answer: string | null;
        qualification: string | null;
        disposition: string | null;
        actualSourceMode: string;
        difficulty: string;
        sources: { id: string }[];
    } | null;
};
export type Event = {
    id: string;
    type: string;
    pointKey: string;
    turnId: string | null;
    executionId: string | null;
    content: string | null;
    revisionId: string | null;
    effective: boolean;
    actualSourceMode: string;
    citationIds: string[];
    challengeable: boolean;
    reviewReceiptId: string | null;
    reviewStatus: string | null;
    evaluation: {
        result: string;
        qualification: string;
        validityReason: string;
        correctionReason?: string;
        independentPositiveEvidence: boolean;
        mastery: { previousLevel: string; appliedLevel: string; reason: string };
        assessment: {
            correctPoints: string[];
            missingPoints: string[];
            incorrectPoints: { userClaim: string; correction: string }[];
        };
    } | null;
};
export type History = { items: Event[]; hasMore: boolean; nextCursor: string | null };
export type Report = {
    planVersion: number;
    generatedAt: string;
    sourceOutcomeVersion: string;
    stale: boolean;
    quality: 'FULL' | 'DEGRADED';
    degradationReason: string | null;
    statistics: Statistics | null;
    maintenance: string[];
    records: Event[];
    actualSources: string[];
    content: { summary: string; strengths?: Statement[]; weaknesses?: Statement[]; suggestions?: Statement[] } | null;
};
export type Statement = { pointKey: string; revisionId: string | null; text: string };
export const labels: Record<string, string> = {
    PLANNING: '生成计划',
    PLAN_REVIEW: '确认计划',
    TRAINING: '训练中',
    PAUSED: '已暂停',
    FINISHING: '生成报告',
    COMPLETED: '已完成',
    CANCELLED: '已取消',
    PENDING: '等待处理',
    RUNNING: '处理中',
    FAILED: '执行失败',
    CANCEL_REQUESTED: '正在取消',
    SUCCESS: '已完成',
    SKIPPED: '已跳过',
    NOT_STARTED: '未开始',
    IN_PROGRESS: '进行中',
    UNASSESSED: '未评估',
    WEAK: '薄弱',
    PARTIAL: '部分掌握',
    GOOD: '良好',
    PROFICIENT: '熟练',
    LOCAL: '本地资料',
    GENERAL: '通用知识',
    OPEN: '待强化',
    UNVERIFIED: '待验证',
    RESOLVED: '已解决',
    ANSWER: '回答',
    QUESTION: '提问',
    ASSESSMENT: '评价',
    EXPLANATION: '讲解',
    ASSISTANCE: '教学辅助',
    FREE_TEXT: '自由输入',
    CLARIFICATION: '待澄清',
    CHALLENGE: '质疑',
    CHALLENGE_REVIEW: '复核',
    INVALIDATION: '评价失效',
    PENDING_REVIEW: '等待复核',
    FINISHED: '执行结束',
    MODEL_FAILED: '模型调用失败',
    BUDGET_EXCEEDED: '训练额度不足',
    ASSESSMENT_LIMIT: '本知识点的考察次数已用完',
    WAITING_ANSWER: '等待回答',
    ANSWERED: '已提交',
    ASSESSED: '已评价',
    ABANDONED: '已放弃评估',
    INDEPENDENT: '独立作答',
    ASSISTED: '辅助作答',
    ANSWER_EXPOSED: '已见答案',
    LEGACY_UNKNOWN: '历史资格未知',
    CORRECT: '正确',
    PARTIALLY_CORRECT: '部分正确',
    UNKNOWN: '明确不会',
    INCORRECT: '错误',
    INSUFFICIENT: '回答不足',
    LOCAL_INSUFFICIENT_EVIDENCE: '资料不足，可选择通用知识、跳过或暂停',
    LOCAL_SOURCE_UNAVAILABLE: '资料不可访问',
    LOCAL_RETRIEVAL_FAILED: '检索失败',
    LOCAL_RETRIEVAL_TIMEOUT: '检索超时',
    RETRY: '重试',
    RESTART_FIRST_QUESTION: '重新启动首题',
    RESTART_FIRST_REPORT: '重新启动首报',
    RESUME_ASSESSMENT: '恢复评估',
    RESUME_CONTINUATION: '恢复后续步骤',
    RETRY_ASSESSMENT_GENERAL: '用通用知识重试评估',
    RESUME_ASSESSMENT_GENERAL: '用通用知识恢复评估',
    RETRY_ASSESSMENT_LOCAL: '用本地资料重试评估',
    RESUME_ASSESSMENT_LOCAL: '用本地资料恢复评估',
    ABANDON_ASSESSMENT: '放弃本次评估',
    ABANDON_CONTINUATION: '放弃后续步骤',
    REGENERATE_REPORT: '重新生成',
    SUPPLEMENT_REPORT: '补充分析',
    UPDATE_REPORT: '按纠正结果更新',
    GENERATE_PLAN: '生成计划',
    GENERATING_FIRST_QUESTION: '生成首题',
    GENERATING_QUESTION: '生成新题',
    GENERATING_FOLLOW_UP: '生成追问',
    ASSESSING_FORMAL_ANSWER: '评估回答',
    EXPLAINING: '生成讲解',
    REPORTING: '生成报告',
    REVIEWING_HISTORICAL_ASSESSMENT: '复核评价',
};
export const label = (key: string | null | undefined) => (key ? (labels[key] ?? key) : '—');
export const percent = (value: number) => (value * 100).toFixed(1) + '%';
export function routeFor(task: Pick<Task, 'id' | 'status'>) {
    const suffix = ['PLANNING', 'PLAN_REVIEW'].includes(task.status)
        ? '/plan'
        : ['FINISHING', 'COMPLETED'].includes(task.status)
          ? '/report'
          : '';
    return '/training/' + task.id + suffix;
}

type Submission = { path: string; method: 'POST' | 'PUT'; body: Record<string, unknown> };
export function useTraining(loadExtra?: (path: string, snapshot: Workspace, signal: AbortSignal) => Promise<void>) {
    const route = useRoute();
    const router = useRouter();
    const workspace = shallowRef<Workspace>();
    const error = ref('');
    const busy = ref(false);
    const uncertain = shallowRef<Submission>();
    let page: AbortController;
    let read: AbortController | undefined;
    let timer: number | undefined;
    let delay = 1500;
    let target = '';
    let path = '';

    function clearRead() {
        window.clearTimeout(timer);
        read?.abort();
    }
    function stop() {
        clearRead();
        page?.abort();
    }
    async function refresh(force = true) {
        clearRead();
        const current = (read = new AbortController());
        const signal = current.signal;
        const root = path;
        const previous = workspace.value;
        try {
            const state = force || !previous ? undefined : await request<State>(root + '/state', { signal });
            if (signal.aborted) return;
            if (state && previous && BigInt(state.stateVersion) < BigInt(previous.state.stateVersion)) return;
            if (!state || JSON.stringify(state) !== JSON.stringify(previous?.state) || !state.activeExecution) {
                const next = await request<Workspace>(root + '/workspace', { signal });
                if (
                    signal.aborted ||
                    next.task.id !== route.params.id ||
                    (previous && BigInt(next.state.stateVersion) < BigInt(previous.state.stateVersion))
                )
                    return;
                workspace.value = next;
                target = next.state.activeExecution?.id ?? '';
                if (loadExtra) await loadExtra(root, next, signal);
            }
            if (signal.aborted) return;
            error.value = '';
            delay = 1500;
        } catch (failure) {
            if (signal.aborted) return;
            error.value = errorMessage(failure);
            delay = delay === 1500 ? 3000 : Math.min(delay * 2, 10000);
            if (failure instanceof ApiError && failure.status && failure.status < 500) {
                target = '';
                delay = 1500;
                return;
            }
        } finally {
            if (!signal.aborted && (target || delay > 1500))
                timer = window.setTimeout(() => void refresh(delay > 1500), delay);
        }
    }
    watch(
        () => [account.value?.id, route.params.id],
        () => {
            stop();
            page = new AbortController();
            workspace.value = undefined;
            error.value = '';
            uncertain.value = undefined;
            busy.value = false;
            target = '';
            delay = 1500;
            path = tasks + '/' + route.params.id;
            if (account.value && route.params.id) void refresh();
        },
        { immediate: true },
    );
    onBeforeUnmount(stop);

    async function submit(
        suffix: string,
        fields: Record<string, unknown> = {},
        method: 'POST' | 'PUT' = 'POST',
        keyed = true,
    ) {
        if (!workspace.value || busy.value || uncertain.value) return;
        const body = {
            expectedStateVersion: workspace.value.state.stateVersion,
            ...fields,
            ...(keyed ? { clientRequestId: crypto.randomUUID() } : {}),
        };
        return send({ path: path + suffix, method, body });
    }
    async function send(input: Submission) {
        if (busy.value) return;
        busy.value = true;
        const signal = page.signal;
        clearRead();
        try {
            const result = await request<Receipt>(input.path, { method: input.method, body: input.body, signal });
            if (signal.aborted) return;
            uncertain.value = undefined;
            await refresh();
            return result;
        } catch (failure) {
            if (signal.aborted) return;
            const message = errorMessage(failure);
            if (
                failure instanceof ApiError &&
                (['network', 'protocol'].includes(failure.kind) || failure.status === 500) &&
                input.body.clientRequestId
            )
                uncertain.value = input;
            await refresh();
            if (!signal.aborted) error.value = message;
        } finally {
            if (!signal.aborted) busy.value = false;
        }
    }
    async function recover(action: string) {
        const run = workspace.value?.state.latestExecution;
        if (!run) return;
        if (action.startsWith('ABANDON_')) {
            if (
                !window.confirm(
                    action === 'ABANDON_ASSESSMENT'
                        ? '保留原答和考察次数，放弃这次评估？'
                        : '放弃后续步骤，保留已提交的评价？',
                )
            )
                return;
            await submit('/interactions', {
                interactionType: action,
                executionId: run.id,
                ...(action === 'ABANDON_ASSESSMENT' ? { turnId: run.turnId, userConfirmed: true } : {}),
            });
        } else await submit('/executions/' + run.id + '/retry', { action });
    }
    return {
        workspace,
        error,
        busy,
        uncertain,
        refresh,
        submit,
        recover,
        resend: () => uncertain.value && send(uncertain.value),
        router,
    };
}
