import type { TraceText } from './trace';

type Entry = Record<string, unknown>;

function isEntry(value: unknown): value is Entry {
    return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function readContextSnapshot(snapshot?: TraceText) {
    if (!snapshot) return { state: 'missing' } as const;
    if (snapshot.truncated) return { state: 'truncated' } as const;
    try {
        const value: unknown = JSON.parse(snapshot.value);
        if (isEntry(value) && typeof value.question === 'string' && Array.isArray(value.evidence)) {
            const evidence = value.evidence.filter(isEntry);
            // 区分明确为空的证据列表与全部条目都无法使用的快照。
            if (value.evidence.length > 0 && evidence.length === 0) return { state: 'invalid' } as const;
            return {
                state: 'ready',
                evidence,
                history: Array.isArray(value.history) ? value.history.filter(isEntry) : undefined,
                memory: Array.isArray(value.memory) ? value.memory.filter(isEntry) : undefined,
            } as const;
        }
    } catch {
        // 脱敏可能改变 JSON 语法，原始消息仍可从模型页签查看。
    }
    return { state: 'invalid' } as const;
}

export function readRewriteHistory(snapshot?: TraceText) {
    if (!snapshot || snapshot.truncated) return undefined;
    try {
        const value: unknown = JSON.parse(snapshot.value);
        if (isEntry(value) && Array.isArray(value.history)) return value.history.filter(isEntry);
    } catch {
        // 无法拆分的正文可在模型页签查看。
    }
    return undefined;
}

export function contextText(value: unknown): TraceText | undefined {
    return typeof value === 'string' ? { value, truncated: false } : undefined;
}
