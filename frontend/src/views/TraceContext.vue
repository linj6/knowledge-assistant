<script setup lang="ts">
import { computed } from 'vue';
import { headingLabel, isGlobal, memoryTypes, type MemoryType } from '../model';
import type { RagTrace } from '../trace';
import { contextText, readContextSnapshot, readRewriteHistory } from '../trace-context';
import TraceText from './TraceText.vue';

const props = defineProps<{ trace: RagTrace }>();
defineEmits<{ model: [] }>();
const rewrite = computed(() => props.trace.modelCalls.find(call => call.phase === 'QUERY'));
const rewriteHistory = computed(() => readRewriteHistory(
    rewrite.value?.messages?.find(message => message.role === 'USER')?.content,
));
const generation = computed(() => props.trace.modelCalls.find((call) => call.phase === 'GENERATION'));
const userMessage = computed(() => generation.value?.messages?.find((message) => message.role === 'USER')?.content);
const snapshot = computed(() => readContextSnapshot(userMessage.value));
const snapshotNotice = computed(() => {
    if (snapshot.value.state === 'truncated') return '生成请求快照已截断，无法拆分上下文。';
    if (snapshot.value.state === 'invalid') return '无法解析生成请求快照，可能是脱敏或历史格式所致。';
    if (snapshot.value.state === 'ready') return '';
    if (!generation.value) return '未记录生成请求。证据列表仅展示已组装的条目。';
    return props.trace.mode === 'BASIC' ? '基础 Trace 未保存生成请求正文。' : '未记录生成请求正文快照。';
});
const evidence = computed(() => {
    const records = snapshot.value.state === 'ready' ? snapshot.value.evidence : [];
    const sources = new Map((props.trace.context?.evidence ?? []).map((item) => [item.evidenceId, item]));
    const ids = new Set([...sources.keys(), ...records.flatMap(({ evidenceId }) =>
        typeof evidenceId === 'string' ? [evidenceId] : [],
    )]);
    return [...ids].map((id) => {
        const item = sources.get(id);
        const record = records.find(({ evidenceId }) => evidenceId === id);
        const source = item && props.trace.candidateSources?.[String(item.chunkId)];
        const heading = typeof record?.headingPath === 'string' ? record.headingPath : source?.headingPath;
        return { id, item, filename: source?.filename, heading, text: contextText(record?.content) };
    });
});
const history = computed(() => snapshot.value.state === 'ready' ? snapshot.value.history : undefined);
const memoryIds = computed(() => generation.value?.injectedMemoryIds ?? []);
const memories = computed(() => {
    const records = snapshot.value.state === 'ready' ? snapshot.value.memory : undefined;
    if (!records?.length) return memoryIds.value.map((id) => ({ id, type: undefined, scope: undefined, text: undefined }));
    return records.map((record, index) => {
        const type = typeof record.type === 'string' ? record.type : undefined;
        const knownType = type && Object.hasOwn(memoryTypes, type) ? type as MemoryType : undefined;
        return {
            id: records.length === memoryIds.value.length ? memoryIds.value[index] : undefined,
            type: knownType ? memoryTypes[knownType] : type,
            scope: knownType ? (isGlobal(knownType) ? '全局' : '主题') : undefined,
            text: contextText(record.content),
        };
    });
});
</script>

<template>
    <section class="trace-context">
        <h4>预算概览</h4>
        <p v-if="generation">
            生成输入估算 {{ generation.estimatedInputTokens }} Token · 请求上限 {{ generation.requestBudget }} Token
            · 输出预留 {{ generation.outputReserve }} Token
        </p>
        <p v-else class="muted">未记录生成请求预算。</p>
        <template v-if="trace.context">
            <p>Evidence 估算 {{ trace.context.estimatedTokens }} Token · 预算 {{ trace.context.tokenBudget }} Token / {{ trace.context.characterBudget }} 字符</p>
            <p>已选证据 {{ trace.context.evidence.length }} 条 · 因预算排除 {{ trace.context.excludedByBudget }} 条</p>
        </template>
        <p v-else class="muted">未记录证据预算。</p>
        <p v-if="snapshotNotice" class="muted" role="status">{{ snapshotNotice }}</p>
        <span v-if="userMessage?.value.includes('[REDACTED]')" class="pill">生成请求快照已脱敏</span>
        <el-button v-if="trace.modelCalls.some(call => call.messages?.length)" text @click="$emit('model')">
            查看模型请求消息快照
        </el-button>
    </section>

    <section class="trace-context">
        <h4>Evidence</h4>
        <p v-if="!evidence.length" class="muted">无可展示的证据条目。</p>
        <article v-for="row in evidence" :key="row.id" class="surface evidence">
            <strong>{{ row.id }} · {{ row.filename ?? '文档来源不可用' }}</strong>
            <p v-if="row.heading != null" class="muted">{{ headingLabel(row.heading) }}</p>
            <TraceText v-if="row.text" label="注入正文快照" :snapshot="row.text" />
            <p v-else class="muted">注入正文快照不可用。</p>
            <details v-if="row.item">
                <summary>技术信息</summary>
                <p>Chunk {{ row.item.chunkId }} · 文档 {{ row.item.documentId }} · 索引版本 {{ row.item.indexVersionId }}</p>
            </details>
        </article>
    </section>

    <section class="trace-context">
        <h4>Rewrite History</h4>
        <p>用于改写检索查询 · 注入 {{ rewrite?.injectedHistory ?? '未记录' }} / 可用 {{ rewrite?.availableHistory ?? '未记录' }} 轮</p>
        <article v-for="(entry, index) in rewriteHistory" :key="index" class="surface evidence">
            <strong>历史轮次 {{ index + 1 }}</strong>
            <TraceText v-if="contextText(entry.question)" label="用户问题快照" :snapshot="contextText(entry.question)!" />
            <TraceText v-if="contextText(entry.answer)" label="助手回答快照" :snapshot="contextText(entry.answer)!" />
        </article>
        <p v-if="rewrite && !rewriteHistory" class="muted">改写历史正文快照不可用。</p>
    </section>

    <section class="trace-context">
        <h4>Generation History</h4>
        <p>用于生成回答</p>
        <p v-if="generation">注入 {{ generation.injectedHistory }} / 可用 {{ generation.availableHistory }} 轮</p>
        <article v-for="(entry, index) in history" :key="index" class="surface evidence">
            <strong>历史轮次 {{ index + 1 }}</strong>
            <TraceText v-if="contextText(entry.question)" label="用户问题快照" :snapshot="contextText(entry.question)!" />
            <p v-else class="muted">用户问题快照不可用。</p>
            <TraceText v-if="contextText(entry.answer)" label="助手回答快照" :snapshot="contextText(entry.answer)!" />
            <p v-else class="muted">助手回答快照不可用。</p>
        </article>
        <p v-if="!history?.length" class="muted">
            {{ generation?.injectedHistory === 0 ? '未注入历史问答。' : '历史问答快照不可用。' }}
        </p>
    </section>

    <section class="trace-context">
        <h4>Memory</h4>
        <p v-if="generation">注入 {{ memoryIds.length }} / 召回 {{ generation.availableMemory }} 条</p>
        <article v-for="(entry, index) in memories" :key="entry.id ?? index" class="surface evidence">
            <strong>{{ entry.type ?? '记忆 ' + (index + 1) }}<template v-if="entry.scope"> · {{ entry.scope }}</template></strong>
            <p v-if="entry.id" class="muted">ID {{ entry.id }}</p>
            <TraceText v-if="entry.text" label="注入记忆快照" :snapshot="entry.text" />
            <p v-else class="muted">记忆正文快照不可用。</p>
        </article>
        <p v-if="!memories.length" class="muted">
            {{ generation ? '未注入记忆。' : '未记录记忆注入信息。' }}
        </p>
    </section>
</template>

<style scoped>
.trace-context + .trace-context {
    margin-top: 16px;
}
.trace-context article {
    margin-block: 8px;
    overflow-wrap: anywhere;
}
</style>
