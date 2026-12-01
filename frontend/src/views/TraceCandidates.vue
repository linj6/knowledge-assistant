<script setup lang="ts">
import { computed } from 'vue';
import { headingLabel } from '../model';
import type { RagTrace, TraceText as Snapshot } from '../trace';
import TraceText from './TraceText.vue';

const props = defineProps<{ trace: RagTrace }>();
const phaseLabels: Record<string, string> = {
    EMBEDDING: '向量化',
    VECTOR: '初始召回 · VECTOR',
    BM25: '初始召回 · BM25',
    FUSION: '融合排序 · RRF',
    RERANK: '重排 · RERANK',
};
const snapshots = computed(() => {
    const byChunk = new Map<string, Snapshot>();
    for (const candidates of Object.values(props.trace.candidateTexts ?? {})) {
        for (const { chunkId, content } of candidates) {
            const key = String(chunkId);
            const current = byChunk.get(key);
            if (!current || (current.truncated && (!content.truncated || content.value.length > current.value.length))) {
                byChunk.set(key, content);
            }
        }
    }
    return byChunk;
});

const groups = computed(() => {
    const retrieval = props.trace.retrieval;
    const stages = retrieval?.diagnostics?.stages ?? [];
    const finalStage = [...stages].reverse().find((stage) => stage.candidates.length);
    const finalScores = new Map(finalStage?.candidates.map(({ chunkId, score }) => [String(chunkId), score]));
    return [
        ...stages.map((stage) => ({
            key: stage.phase,
            label: phaseLabels[stage.phase] ?? stage.phase,
            elapsed: stage.elapsedMillis,
            scoreLabel: stage.phase === 'VECTOR' ? '距离' : '分数',
            rows: stage.candidates.map((row) => ({ ...row, evidenceId: undefined as string | undefined })),
        })),
        {
            key: 'final',
            label: '最终候选 · Final Candidate',
            scoreLabel: finalStage?.phase === 'VECTOR' ? '距离' : '分数',
            rows: (retrieval?.finalChunkIds ?? []).map((chunkId, index) => ({
                chunkId, rank: index + 1, score: finalScores.get(String(chunkId)), evidenceId: undefined,
            })),
        },
        {
            key: 'selected',
            label: '实际注入 · Selected Evidence',
            scoreLabel: '',
            rows: (props.trace.context?.evidence ?? []).map(({ chunkId, evidenceId }) => ({
                chunkId, evidenceId, rank: undefined, score: undefined,
            })),
        },
    ].map((group) => ({
        ...group,
        rows: group.rows.map((row) => ({
            ...row,
            source: props.trace.candidateSources?.[String(row.chunkId)],
            snapshot: snapshots.value.get(String(row.chunkId)),
        })),
    }));
});

function summary(text: string) {
    const normalized = text.trim().replace(/\s+/g, ' ');
    const characters = Array.from(normalized);
    return characters.length > 140 ? characters.slice(0, 140).join('') + '…' : normalized;
}
</script>

<template>
    <p v-if="trace.candidateSources" class="muted">文档名称和章节来自可查的 Chunk 来源记录。正文取自执行快照。</p>
    <details v-for="group in groups" :key="group.key" class="candidate-group" :open="group.key === 'final'">
        <summary>
            {{ group.label }} · {{ group.rows.length }} 项
            <span v-if="'elapsed' in group"> · {{ group.elapsed }} ms</span>
        </summary>
        <p v-if="!group.rows.length" class="muted">无记录。</p>
        <ul v-else class="candidate-list">
            <li v-for="row in group.rows" :key="row.evidenceId ?? row.chunkId" class="surface evidence">
                <strong>{{ row.source?.filename ?? '文档来源不可用' }}</strong>
                <p v-if="row.source" class="muted">{{ headingLabel(row.source.headingPath) }}</p>
                <p class="muted">
                    <span v-if="row.evidenceId">{{ row.evidenceId }} · </span>
                    <span v-if="row.rank">排名 {{ row.rank }} · </span>
                    <span v-if="group.scoreLabel">{{ group.scoreLabel }} {{ row.score ?? '未记录' }} · </span>
                    Chunk {{ row.chunkId }}
                </p>
                <p v-if="row.snapshot?.value">{{ summary(row.snapshot.value) }}</p>
                <TraceText v-if="row.snapshot" label="候选正文快照" :snapshot="row.snapshot" />
                <p v-else class="muted">未记录候选正文快照。</p>
            </li>
        </ul>
    </details>
</template>

<style scoped>
.candidate-group {
    margin-block: 12px;
}
.candidate-list {
    list-style: none;
    padding: 0;
}
.candidate-list li {
    margin-block: 8px;
    overflow-wrap: anywhere;
}
</style>
