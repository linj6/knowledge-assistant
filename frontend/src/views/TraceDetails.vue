<script setup lang="ts">
import { ElTabs, ElTabPane } from 'element-plus';
import { computed, ref, toRef, watch } from 'vue';
import { useTrace } from '../trace';
import TraceText from './TraceText.vue';

const props = defineProps<{ path: string }>();
const { trace, state, error, reload } = useTrace(toRef(props, 'path'));
const tab = ref('overview');
watch(() => props.path, () => (tab.value = 'overview'));

const phases = {
    QUERY: '问题处理',
    RETRIEVAL: '检索',
    CONTEXT: '上下文',
    GENERATION: '生成',
    VALIDATION: '校验',
    OVERALL: '总体',
} as const;
const states: Record<string, string> = {
    NOT_EXECUTED: '未执行',
    COMPLETED: '已完成',
    FAILED: '失败',
    CANCELLED: '已取消',
};
const candidateTexts = computed(() =>
    new Map(Object.entries(trace.value?.candidateTexts ?? {}).map(([phase, candidates]) =>
        [phase, new Map(candidates.map(({ chunkId, content }) => [chunkId, content]))],
    )),
);
</script>

<template>
    <p v-if="state === 'loading'" role="status">正在加载执行详情…</p>
    <template v-else-if="state === 'missing' || state === 'error'">
        <p v-if="state === 'missing'" role="status">暂无执行详情。历史消息可能未记录，刚结束的轮次可能仍在写入。</p>
        <p v-else class="error" role="alert">执行详情加载失败。{{ error }}</p>
        <el-button @click="reload">刷新执行详情</el-button>
    </template>
    <template v-else-if="trace">
        <div class="heading-row">
            <span class="pill">{{ trace.mode === 'DETAILED' ? '详细 Trace' : '基础 Trace' }}</span>
            <el-button text @click="reload">刷新执行详情</el-button>
        </div>
        <p class="muted">
            {{ trace.mode === 'DETAILED'
                ? '正文为经过脱敏处理的文本快照，超出预算的内容会截断。'
                : '基础模式仅提供执行信息。开启详细 Trace 后，新提交的轮次可记录正文快照。' }}
        </p>
        <el-tabs v-model="tab">
            <el-tab-pane label="概览" name="overview" lazy>
                <p>执行结果 {{ trace.overall.status ?? states[trace.stages.OVERALL.state] ?? '未记录' }}</p>
                <p>模型调用 {{ trace.modelCalls.length }} 次 · 引用 {{ trace.overall.citationCount }} 条</p>
                <p v-if="trace.overall.error || trace.overall.failureType">
                    异常 {{ [trace.overall.error, trace.overall.failureType].filter(Boolean).join(' · ') }}
                </p>
                <ul>
                    <li v-for="(label, phase) in phases" :key="phase">
                        {{ label }} · {{ states[trace.stages[phase]?.state] ?? '未记录' }}
                        <span v-if="trace.stages[phase] && trace.stages[phase].state !== 'NOT_EXECUTED'">
                            · {{ trace.stages[phase].elapsedMillis }} ms
                        </span>
                        <span v-if="trace.captureFailures.includes(phase)"> · 采集失败</span>
                    </li>
                </ul>
            </el-tab-pane>
            <el-tab-pane label="检索" name="retrieval" lazy>
                <div v-if="trace.query" class="evidence">
                    <strong>原始问题</strong><pre>{{ trace.query.original }}</pre>
                    <strong>生效查询（{{ trace.query.rewriteStatus }}）</strong>
                    <pre>{{ trace.query.effective ?? '未记录' }}</pre>
                    <span v-if="[trace.query.original, trace.query.effective].some(text => text?.includes('[REDACTED]'))" class="pill">已脱敏</span>
                </div>
                <template v-if="trace.retrieval">
                    <p>请求策略 {{ trace.retrieval.strategy }} · 实际策略 {{ trace.retrieval.diagnostics?.actualStrategy ?? '未记录' }}</p>
                    <p v-if="trace.retrieval.diagnostics?.status">检索状态 {{ trace.retrieval.diagnostics.status }}</p>
                    <p v-if="trace.retrieval.diagnostics?.snapshotHash" class="trace-hash">
                        发布快照 {{ trace.retrieval.diagnostics.snapshotHash }}
                    </p>
                    <p v-if="trace.retrieval.diagnostics?.error">检索错误 {{ trace.retrieval.diagnostics.error }}</p>
                    <dl class="trace-fields">
                        <template v-for="(value, key) in trace.retrieval.parameters" :key="key">
                            <dt>{{ key }}</dt><dd>{{ value ?? '—' }}</dd>
                        </template>
                    </dl>
                    <p>最终候选 {{ trace.retrieval.finalChunkIds.join('、') || '无' }}</p>
                    <details v-for="stage in trace.retrieval.diagnostics?.stages" :key="stage.phase">
                        <summary>{{ stage.phase }} · {{ stage.elapsedMillis }} ms · {{ stage.candidates.length }} 项</summary>
                        <ol class="trace-candidates">
                            <li v-for="candidate in stage.candidates" :key="candidate.chunkId">
                                排名 {{ candidate.rank }} · Chunk {{ candidate.chunkId }} · 分数 {{ candidate.score ?? '未记录' }}
                                <TraceText
                                    v-if="candidateTexts.get(stage.phase)?.has(candidate.chunkId)"
                                    label="候选正文快照"
                                    :snapshot="candidateTexts.get(stage.phase)!.get(candidate.chunkId)!"
                                />
                            </li>
                        </ol>
                    </details>
                </template>
                <p v-else class="muted">未记录检索结果。</p>
            </el-tab-pane>
            <el-tab-pane label="上下文" name="context" lazy>
                <template v-if="trace.context">
                    <p>Evidence {{ trace.context.evidence.length }} 条 · 因预算排除 {{ trace.context.excludedByBudget }} 条</p>
                    <p>估算 {{ trace.context.estimatedTokens }} Token · 预算 {{ trace.context.tokenBudget }} Token / {{ trace.context.characterBudget }} 字符</p>
                    <ul>
                        <li v-for="item in trace.context.evidence" :key="item.evidenceId">
                            {{ item.evidenceId }} · Chunk {{ item.chunkId }} · 文档 {{ item.documentId }} · 版本 {{ item.indexVersionId }}
                        </li>
                    </ul>
                </template>
                <p v-else class="muted">未记录 Evidence 上下文。</p>
                <div v-for="(call, index) in trace.modelCalls" :key="index">
                    <h4>{{ phases[call.phase] }} · 调用 {{ index + 1 }}</h4>
                    <p>History 注入 {{ call.injectedHistory }} / {{ call.availableHistory }} 条</p>
                    <p>Memory 注入 {{ call.injectedMemoryIds.length }} / {{ call.availableMemory }} 条</p>
                    <p v-if="call.injectedMemoryIds.length">注入记忆 ID {{ call.injectedMemoryIds.join('、') }}</p>
                    <p>估算输入 {{ call.estimatedInputTokens }} Token · 请求预算 {{ call.requestBudget }} Token · 输出预留 {{ call.outputReserve }} Token</p>
                </div>
                <el-button v-if="trace.modelCalls.some(call => call.messages.length)" text @click="tab = 'model'">
                    查看包含实际注入内容的请求消息快照
                </el-button>
            </el-tab-pane>
            <el-tab-pane label="模型" name="model" lazy>
                <p>校验阶段 · {{ states[trace.stages.VALIDATION.state] }} · 引用 {{ trace.overall.citationCount }} 条</p>
                <p v-if="trace.overall.error">轮次错误 {{ trace.overall.error }}</p>
                <p v-if="!trace.modelCalls.length" class="muted">未记录模型调用。</p>
                <article v-for="(call, index) in trace.modelCalls" :key="index" class="surface evidence">
                    <strong>{{ phases[call.phase] }} · {{ call.model || '模型未记录' }}</strong>
                    <p>Prompt {{ call.promptVersion || '未记录' }} · {{ states[call.state] }} · {{ call.elapsedMillis }} ms</p>
                    <p v-if="call.usage">Usage · 输入 {{ call.usage.inputTokens ?? '—' }} · 输出 {{ call.usage.outputTokens ?? '—' }} · 合计 {{ call.usage.totalTokens ?? '—' }} Token</p>
                    <p v-else class="muted">Usage 未记录。</p>
                    <p v-if="call.finishReason">结束原因 {{ call.finishReason }}</p>
                    <TraceText v-for="(message, index) in call.messages" :key="'message-' + index"
                        :label="'请求消息快照 ' + (index + 1) + ' · ' + message.role" :snapshot="message.content" />
                    <TraceText v-for="(response, index) in call.responses" :key="'response-' + index"
                        :label="'原始响应快照 ' + (index + 1)" :snapshot="response" />
                    <p v-if="!call.messages.length && !call.responses.length" class="muted">未记录请求或响应快照。</p>
                </article>
            </el-tab-pane>
        </el-tabs>
    </template>
</template>

<style scoped>
.trace-hash {
    overflow-wrap: anywhere;
}
.trace-fields {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 4px 12px;
}
.trace-fields dd {
    margin: 0;
}
.trace-candidates {
    padding-left: 20px;
}
.trace-candidates li,
article {
    margin-block: 8px;
}
</style>
