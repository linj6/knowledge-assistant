<script setup lang="ts">
import { ElTabs, ElTabPane } from 'element-plus';
import { computed, ref, toRef, watch } from 'vue';
import { useTrace } from '../trace';
import TraceCandidates from './TraceCandidates.vue';
import TraceContext from './TraceContext.vue';
import TraceText from './TraceText.vue';

const props = defineProps<{ path: string }>();
const { trace, state, error, reload } = useTrace(toRef(props, 'path'));
const tab = ref('overview');
const evidenceCount = computed(() => {
    const current = trace.value;
    if (!current?.context || current.captureFailures.includes('GENERATION')) return '未记录';
    return current.modelCalls.some(call => call.phase === 'GENERATION') ? current.context.evidence.length : 0;
});
watch(() => props.path, () => (tab.value = 'overview'));

const sources: Record<string, string> = { SYSTEM_DEFAULT: '系统默认', USER_OVERRIDE: '用户显式选择' };
const skipReasons: Record<string, string> = { DISABLED: '配置关闭', EMPTY_HISTORY: '无可用改写历史' };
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
                <p>生效检索配置 {{ trace.configuration?.strategy ?? trace.retrieval?.strategy ?? '未记录' }}
                    · 来源 {{ sources[trace.configuration?.strategySource ?? ''] ?? '未记录' }}</p>
                <p>生效 Rewrite 配置 {{ trace.configuration?.queryRewriteEnabled == null ? '未记录' : trace.configuration.queryRewriteEnabled ? '开启' : '关闭' }}
                    · 来源 {{ sources[trace.configuration?.queryRewriteSource ?? ''] ?? '未记录' }}</p>
                <p>实际检索 {{ trace.retrieval?.diagnostics?.actualStrategy ?? '未记录' }}
                    · Query Rewrite {{ trace.query?.rewriteStatus ?? '未记录' }}</p>
                <p>
                    <span v-for="stage in trace.retrieval?.diagnostics?.stages" :key="stage.phase">
                        {{ stage.phase }} {{ stage.candidateCount ?? stage.candidates.length }} 条 ·
                    </span>
                    Final {{ trace.retrieval?.diagnostics ? trace.retrieval.finalChunkIds.length : '未记录' }}
                    · 实际 Evidence {{ evidenceCount }}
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
                    <p>Rewrite 状态 {{ trace.query.rewriteStatus ?? '未记录' }}
                        <span v-if="trace.query.rewriteStatus === 'SKIPPED'"> · 跳过原因 {{ skipReasons[trace.query.skipReason ?? ''] ?? '未记录' }}</span>
                    </p>
                    <strong>生效查询</strong>
                    <pre>{{ trace.query.effective ?? '未记录' }}</pre>
                    <span v-if="[trace.query.original, trace.query.effective].some(text => text?.includes('[REDACTED]'))" class="pill">已脱敏</span>
                </div>
                <p v-else class="muted">未记录问题处理信息。</p>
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
                    <TraceCandidates :trace="trace" />
                </template>
                <p v-else class="muted">未记录检索结果。</p>
            </el-tab-pane>
            <el-tab-pane label="上下文" name="context" lazy>
                <TraceContext :trace="trace" @model="tab = 'model'" />
            </el-tab-pane>
            <el-tab-pane label="模型" name="model" lazy>
                <p>校验阶段 · {{ states[trace.stages.VALIDATION.state] }} · 引用 {{ trace.overall.citationCount }} 条</p>
                <p v-if="trace.overall.error">轮次错误 {{ trace.overall.error }}</p>
                <p v-if="!trace.modelCalls.length" class="muted">未记录模型调用。</p>
                <article v-for="(call, index) in trace.modelCalls" :key="index" class="surface evidence">
                    <strong>{{ phases[call.phase] }} · {{ call.model || '模型未记录' }}</strong>
                    <p v-if="call.phase === 'QUERY' || call.phase === 'GENERATION'">{{ call.phase === 'QUERY' ? 'Rewrite History · 用于改写检索查询' : 'Generation History · 用于生成回答' }}
                        · 注入 {{ call.injectedHistory ?? '未记录' }} / 可用 {{ call.availableHistory ?? '未记录' }} 轮</p>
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
article {
    margin-block: 8px;
}
</style>
