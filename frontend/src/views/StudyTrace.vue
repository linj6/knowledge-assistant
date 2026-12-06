<script setup lang="ts">
import { computed } from 'vue';
import { stages, type NodeProgress } from '../study';

const props = defineProps<{ trace: Record<string, unknown> }>();
type TraceNode = NodeProgress & {
    stage: keyof typeof stages;
    chatCalls?: unknown[];
    diagnostic?: { rule: string; path: string } | null;
};
const nodes = computed(() =>
    Array.isArray(props.trace.nodes) ? (props.trace.nodes as TraceNode[]) : [],
);
const execution = computed(() => props.trace.exploration as Record<string, unknown> | undefined);
const dynamic = computed(() => execution.value?.dynamic as Record<string, unknown> | undefined);
const counters = {
    elapsedMillis: '总耗时（ms）',
    chatCalls: '模型调用次数',
    actualChatTokens: '实际 Token',
    estimatedChatTokens: '估算 Token',
    unknownChatCalls: '用量未知的调用',
    initialChatTokens: '初始 Token 预算',
    remainingChatTokens: '剩余 Token 预算',
    reservedChatTokens: '预留 Token',
};
const sections = computed(() => [
    { label: '学习计划', value: props.trace.planning },
    { label: '检索诊断', value: execution.value?.queries },
    { label: '检索到的证据', value: execution.value?.evidence },
    { label: '大纲及注入证据', value: props.trace.outlining },
    { label: 'Evidence 流转', value: props.trace.dynamicEvidenceFlow },
    { label: '动态工具调用', value: dynamic.value },
    { label: '校验结果', value: props.trace.validationStatus },
]);
</script>

<template>
    <div class="study-trace">
        <section class="surface trace-block">
            <h3>执行统计</h3>
            <dl>
                <template v-for="(label, key) in counters" :key="key">
                    <dt>{{ label }}</dt>
                    <dd>{{ trace[key] ?? '未记录' }}</dd>
                </template>
            </dl>
        </section>
        <section class="surface trace-block">
            <h3>节点与模型调用</h3>
            <p v-if="!nodes.length" class="muted">未记录节点详情。</p>
            <details v-for="node in nodes" :key="node.stage">
                <summary>
                    {{ stages[node.stage] ?? node.stage }} · {{ node.status ?? '未记录状态' }}
                    <span v-if="node.status !== 'SKIPPED' && node.elapsedMillis != null">
                        · {{ node.elapsedMillis }} ms</span
                    >
                </summary>
                <p v-if="node.error" class="error">{{ node.error }}</p>
                <dl v-if="node.diagnostic">
                    <dt>违规规则</dt>
                    <dd><code>{{ node.diagnostic.rule }}</code></dd>
                    <dt>字段路径</dt>
                    <dd><code>{{ node.diagnostic.path }}</code></dd>
                </dl>
                <pre v-if="node.chatCalls?.length">{{ JSON.stringify(node.chatCalls, null, 2) }}</pre>
                <p v-else class="muted">此节点无已记录的模型调用。</p>
            </details>
        </section>
        <details v-for="section in sections" :key="section.label" class="surface trace-block">
            <summary>{{ section.label }}</summary>
            <p v-if="section.value == null" class="muted">未记录。</p>
            <p v-else-if="Array.isArray(section.value) && !section.value.length" class="muted">无记录。</p>
            <pre v-else>{{
                typeof section.value === 'string' ? section.value : JSON.stringify(section.value, null, 2)
            }}</pre>
        </details>
    </div>
</template>

<style scoped>
.study-trace {
    display: grid;
    gap: 12px;
}
.trace-block {
    padding: 12px 16px;
}
.trace-block h3 {
    margin-top: 0;
}
.trace-block summary {
    cursor: pointer;
}
.trace-block details {
    padding-block: 5px;
}
.trace-block pre {
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.trace-block dl {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 6px 16px;
    margin-bottom: 0;
}
.trace-block dd {
    margin: 0;
}
</style>
