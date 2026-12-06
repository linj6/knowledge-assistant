import { ref, watch, type Ref } from 'vue';
import { ApiError, errorMessage, request } from './http';

type Phase = 'QUERY' | 'RETRIEVAL' | 'CONTEXT' | 'GENERATION' | 'VALIDATION' | 'OVERALL';
type Stage = { state: string; elapsedMillis: string | number };
type Id = string | number;
export type TraceText = { value: string; truncated: boolean };
type Candidate = { chunkId: Id; rank: number; score: number | null };
type Usage = { inputTokens: number | null; outputTokens: number | null; totalTokens: number | null };
type Outcome = { status: string; error: string | null };
type ModelCall = Stage & {
    phase: Phase;
    model: string;
    promptVersion: string;
    estimatedInputTokens: Id;
    requestBudget: number;
    outputReserve: number;
    availableHistory: number;
    injectedHistory: number;
    availableMemory: number;
    injectedMemoryIds: string[];
    usage: Usage | null;
    finishReason: string | null;
    messages: { role: string; content: TraceText }[];
    responses: TraceText[];
};

export type RagTrace = {
    schemaVersion: number;
    mode: 'BASIC' | 'DETAILED';
    stages: Record<Phase, Stage>;
    captureFailures: Phase[];
    configuration?: {
        strategy: string;
        strategySource: string;
        queryRewriteEnabled: boolean;
        queryRewriteSource: string;
    } | null;
    query: { original: string; effective: string | null; rewriteStatus: string | null; skipReason?: string | null } | null;
    retrieval: {
        strategy: string;
        parameters: Record<string, unknown>;
        diagnostics: {
            status: string;
            actualStrategy: string | null;
            snapshotHash: string | null;
            error: string | null;
            stages: { phase: string; elapsedMillis: Id; candidateCount?: number; candidates: Candidate[] }[];
        } | null;
        finalChunkIds: Id[];
    } | null;
    context: {
        evidence: { evidenceId: string; chunkId: Id; documentId: Id; indexVersionId: Id }[];
        estimatedTokens: Id;
        tokenBudget: number;
        characterBudget: number;
        excludedByBudget: number;
    } | null;
    fallback?: {
        context: RagTrace['context'];
        modelCallStartIndex: number;
        first: Outcome;
        second: Outcome | null;
        reason?: string;
        deliveredRound?: number | null;
        elapsedMillis?: Id;
        candidates?: { chunkId: Id; vectorRank: number | null; bm25Rank: number | null }[];
        extraUsage?: Usage | null;
    } | null;
    modelCalls: ModelCall[];
    overall: { status: string | null; error: string | null; failureType: string | null; citationCount: number };
    candidateSources?: Record<string, { filename: string; headingPath: string | null }>;
    candidateTexts: Record<string, { chunkId: Id; content: TraceText }[]>;
};

export const retrievalStrategies = ['VECTOR', 'BM25', 'HYBRID_RRF', 'HYBRID_RERANK'] as const;
export type RetrievalStrategy = typeof retrievalStrategies[number];

export function useTurnPreference<T extends string>(name: string, options: readonly T[]) {
    const preference = ref<T | ''>('');
    const key = 'knowledge-assistant.' + name;
    try {
        const saved = localStorage.getItem(key);
        preference.value = options.find(option => option === saved) ?? '';
    } catch {
        // 持久化不可用时仍保留本页选择。
    }
    watch(preference, value => {
        try {
            localStorage.setItem(key, value);
        } catch {
            // 保留本页选择。
        }
    });
    return preference;
}

export function turnRequestOptions(strategy: RetrievalStrategy | '', rewrite: 'on' | 'off' | '', detailedTrace: boolean) {
    return {
        detailedTrace,
        strategy: strategy || undefined,
        queryRewriteEnabled: rewrite === '' ? undefined : rewrite === 'on',
    };
}

const preferenceKey = 'knowledge-assistant.detailedTrace';

export function useDetailedTrace() {
    const enabled = ref(false);
    try {
        enabled.value = localStorage.getItem(preferenceKey) === 'true';
    } catch {
        // 浏览器禁止持久化时仍允许在当前页面切换。
    }
    watch(enabled, (value) => {
        try {
            localStorage.setItem(preferenceKey, String(value));
        } catch {
            // 保留当前页面的选择。
        }
    });
    return enabled;
}

export function useTrace(path: Readonly<Ref<string>>) {
    const trace = ref<RagTrace>();
    const state = ref<'idle' | 'loading' | 'ready' | 'missing' | 'error'>('idle');
    const error = ref('');
    const revision = ref(0);

    watch([path, revision], async ([url], _, cleanup) => {
        trace.value = undefined;
        error.value = '';
        state.value = url ? 'loading' : 'idle';
        if (!url) return;
        const controller = new AbortController();
        const { signal } = controller;
        cleanup(() => controller.abort());
        try {
            const result = await request<RagTrace>(url, { signal });
            if (signal.aborted) return;
            if (result?.schemaVersion !== 1 && result?.schemaVersion !== 2) throw new Error('无法读取此版本的 Trace。');
            trace.value = result;
            state.value = 'ready';
        } catch (cause) {
            if (signal.aborted) return;
            state.value = cause instanceof ApiError && cause.status === 404 ? 'missing' : 'error';
            error.value = errorMessage(cause);
        }
    }, { immediate: true, flush: 'sync' });

    return { trace, state, error, reload: () => revision.value++ };
}
