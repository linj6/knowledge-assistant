<script setup lang="ts">
import { computed } from 'vue';
import { useRead } from '../../management';
import { tasks, label, type Event } from '../../training';
import Markdown from '../../Markdown.vue';
const props = defineProps<{
    taskId: string;
    traceId?: string;
    pointKey?: string;
    event?: Event;
    citation?: string;
    canNavigate?: boolean;
}>();
const emit = defineEmits<{ close: []; navigate: [] }>();
type Trace = {
    execution: {
        id: string;
        clientRequestId: string;
        status: string;
        currentStep: string;
        action: string;
        errorCode: string;
        actualSourceMode: string;
    };
    calls: Record<string, string>[];
    decision: Record<string, string>;
    citations: string[];
    elapsedMillis: string | null;
};
type Mastery = {
    trainingStatus: string;
    level: string;
    assessmentCount: string;
    formalAssessments: string;
    strengths: string[];
    weaknesses: { weaknessKey: string; status: string; description?: string }[];
    revisions: Event[];
};
type Evidence = {
    content: string;
    headingPath: string;
    source: { documentId: string; indexVersionId: string; chunkId: string };
};
const root = computed(() => tasks + '/' + props.taskId);
const trace = useRead<Trace>(
    computed(() => (props.traceId ? root.value + '/executions/' + props.traceId + '/trace' : '')),
);
const mastery = useRead<Mastery>(
    computed(() => (props.pointKey ? root.value + '/points/' + props.pointKey + '/mastery' : '')),
);
const evidence = useRead<Evidence>(
    computed(() => {
        const event = props.event;
        if (!event || !props.citation) return '';
        const target =
            event.type === 'EXPLANATION' || event.type === 'ASSISTANCE'
                ? '/executions/' + event.executionId
                : '/turns/' + event.turnId;
        return (
            root.value +
            target +
            '/evidence/' +
            encodeURIComponent(props.citation) +
            (event.revisionId ? '?revisionId=' + encodeURIComponent(event.revisionId) : '')
        );
    }),
);
const error = computed(() => trace.error.value || mastery.error.value || evidence.error.value);
</script>
<template>
    <el-drawer
        :model-value="true"
        :title="traceId ? '执行详情' : pointKey ? '掌握与薄弱点' : '来源详情'"
        size="min(560px, 100%)"
        @close="emit('close')"
    >
        <p class="error" v-if="error" role="alert">{{ error }}</p>
        <p v-else-if="trace.loading.value || mastery.loading.value || evidence.loading.value">正在加载…</p>
        <section v-else-if="mastery.data.value" class="training-stack">
            <h2>{{ label(mastery.data.value.level) }} · {{ label(mastery.data.value.trainingStatus) }}</h2>
            <el-button
                v-if="canNavigate && !['COMPLETED', 'SKIPPED'].includes(mastery.data.value.trainingStatus)"
                type="primary"
                @click="emit('navigate')"
                >切换到此知识点</el-button
            >
            <p>
                正式考察 {{ mastery.data.value.formalAssessments }} 次 · 有效评价
                {{ mastery.data.value.assessmentCount }} 次
            </p>
            <h3>优势</h3>
            <p v-for="item in mastery.data.value.strengths" :key="item">{{ item }}</p>
            <h3>薄弱点</h3>
            <p v-for="item in mastery.data.value.weaknesses" :key="item.weaknessKey">
                {{ label(item.status) }} · {{ item.description || '内容不可访问' }}
            </p>
            <h3>历史变化</h3>
            <div v-for="item in mastery.data.value.revisions" :key="item.id">
                <p>
                    {{ item.effective ? '有效' : '无效或已替代' }} ·
                    {{ label(item.evaluation?.mastery?.previousLevel) }} →
                    {{ label(item.evaluation?.mastery?.appliedLevel) }}
                </p>
                <p>{{ item.evaluation?.mastery?.reason }}</p>
            </div>
        </section>
        <section v-else-if="evidence.data.value" class="training-stack">
            <h2>{{ evidence.data.value.headingPath || '引用片段' }}</h2>
            <p>
                文档 {{ evidence.data.value.source.documentId }} · 版本
                {{ evidence.data.value.source.indexVersionId }} · 片段 {{ evidence.data.value.source.chunkId }}
            </p>
            <Markdown training :text="evidence.data.value.content" />
        </section>
        <section v-else-if="trace.data.value" class="training-stack">
            <h2>
                {{ label(trace.data.value.execution.currentStep) }} · {{ label(trace.data.value.execution.status) }}
            </h2>
            <p>
                执行 {{ traceId }} · {{ label(trace.data.value.execution.actualSourceMode) }} ·
                {{ trace.data.value.elapsedMillis ?? '未知' }} ms
            </p>
            <p>请求 {{ trace.data.value.execution.clientRequestId }}</p>
            <p v-if="trace.data.value.execution.errorCode">{{ label(trace.data.value.execution.errorCode) }}</p>
            <p v-if="trace.data.value.decision.appliedAction">
                建议 {{ label(trace.data.value.decision.suggestedAction) }} · 实际
                {{ label(trace.data.value.decision.appliedAction) }} · {{ trace.data.value.decision.difficulty }}
            </p>
            <p v-if="trace.data.value.citations.length">引用 {{ trace.data.value.citations.join('、') }}</p>
            <div v-for="(call, index) in trace.data.value.calls" :key="index" class="training-card">
                <h3>{{ label(call.node) }} · {{ call.resource }} · {{ call.attempt }}</h3>
                <p>
                    代次 {{ call.generation }} · {{ call.outcome }} · {{ call.model || '模型未知' }} ·
                    {{ call.promptVersion || '版本未知' }}
                </p>
                <p>
                    预占 {{ call.tokens }} · 输入 {{ call.actualInput ?? '未知' }} · 输出
                    {{ call.actualOutput ?? '未知' }} Tokens
                </p>
                <p>
                    费用 {{ call.feeKind || '未知' }} {{ call.feeMicros ?? '' }} · 耗时
                    {{ call.elapsedMillis ?? '未知' }} ms
                </p>
            </div>
        </section>
    </el-drawer>
</template>
