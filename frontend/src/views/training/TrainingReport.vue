<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue';
import { request, errorMessage } from '../../http';
import { copy } from '../../feedback';
import { useTraining, label, percent, tasks, type Report, type Event } from '../../training';
import Markdown from '../../Markdown.vue';
import TrainingStatus from './TrainingStatus.vue';
import TrainingDetails from './TrainingDetails.vue';
import './training.css';

const report = ref<Report>();
const trace = ref('');
const source = ref<{ event: Event; citation: string }>();
const exporting = ref(false);
const { workspace, error, busy, uncertain, refresh, submit, recover, resend } = useTraining(async (path, w, signal) => {
    if (w.task.status !== 'COMPLETED') return;
    report.value = undefined;
    source.value = undefined;
    const data = await request<Report>(path + '/report', { signal });
    if (!signal.aborted) report.value = data;
});
let exportRequest: AbortController | undefined;
watch(
    () => workspace.value?.task.id,
    () => {
        report.value = undefined;
        trace.value = '';
        source.value = undefined;
        exportRequest?.abort();
        exporting.value = false;
    },
);
onBeforeUnmount(() => exportRequest?.abort());
async function exportReport(save: boolean) {
    const current = report.value;
    if (!current || !workspace.value || exporting.value) return;
    const controller = (exportRequest = new AbortController());
    exporting.value = true;
    try {
        const query = new URLSearchParams({
            generatedAt: current.generatedAt,
            sourceOutcomeVersion: current.sourceOutcomeVersion,
        });
        const data = await request<{ filename: string; mediaType: string; content: string }>(
            tasks + '/' + workspace.value.task.id + '/report/export?' + query,
            { signal: controller.signal },
        );
        if (controller.signal.aborted || current !== report.value) return;
        if (!save) await copy(data.content);
        else {
            const url = URL.createObjectURL(new Blob([data.content], { type: data.mediaType + ';charset=utf-8' }));
            const anchor = document.createElement('a');
            anchor.download = data.filename;
            anchor.href = url;
            anchor.click();
            window.setTimeout(() => URL.revokeObjectURL(url), 1000);
        }
    } catch (ex) {
        if (!controller.signal.aborted) error.value = errorMessage(ex);
    } finally {
        if (!controller.signal.aborted) exporting.value = false;
    }
}
</script>
<template>
    <main class="training">
        <header>
            <h1>训练报告</h1>
            <RouterLink to="/training">任务列表</RouterLink>
        </header>
        <p v-if="!workspace">{{ error || '正在加载报告…' }}</p>
        <template v-else>
            <header>
                <h2>{{ workspace.task.topic }}</h2>
                <RouterLink :to="'/training/' + workspace.task.id">查看训练记录</RouterLink>
            </header>
            <TrainingStatus
                :state="workspace.state"
                :busy="busy"
                :error="error"
                :uncertain="!!uncertain"
                @refresh="refresh()"
                @recover="recover"
                @resend="resend"
                @trace="trace = $event"
                @cancel="submit('/executions/' + workspace.state.activeExecution?.id + '/cancel', {}, 'POST', false)"
            />
            <p v-if="workspace.task.status === 'COMPLETED' && !report && !error">正在读取报告…</p>
            <template v-if="report">
                <section class="surface training-stack">
                    <header>
                        <h2>
                            {{ report.quality === 'FULL' ? '完整报告' : '降级报告' }} ·
                            {{ workspace.task.completionReason === 'NORMAL' ? '正常完成' : '提前结束' }}
                        </h2>
                        <div class="training-actions">
                            <el-button :disabled="exporting" @click="exportReport(false)">复制报告</el-button>
                            <el-button :disabled="exporting" @click="exportReport(true)">导出 Markdown</el-button>
                        </div>
                    </header>
                    <p v-if="report.stale" class="error">报告已过时。以下统计来自纠正前的成果版本，请更新报告。</p>
                    <p v-if="report.degradationReason">{{ label(report.degradationReason) }}</p>
                    <p class="muted">
                        计划 v{{ report.planVersion }} · 成果版本 {{ report.sourceOutcomeVersion }} ·
                        {{ new Date(report.generatedAt).toLocaleString() }}
                    </p>
                    <p>
                        任务来源 {{ label(workspace.task.sourceMode) }} · 实际来源
                        {{ report.actualSources.map(label).join('、') || '暂无训练记录' }}
                    </p>
                    <div class="training-actions">
                        <el-button
                            v-for="action in report.maintenance"
                            :key="action"
                            type="primary"
                            :disabled="busy || !!uncertain || !!workspace.state.activeExecution"
                            @click="
                                submit('/report/regenerate', {
                                    action,
                                    sourceOutcomeVersion: report.sourceOutcomeVersion,
                                    generatedAt: report.generatedAt,
                                })
                            "
                            >{{ label(action) }}</el-button
                        >
                    </div>
                </section>
                <section v-if="report.statistics" class="surface training-stack">
                    <h2>训练统计</h2>
                    <div
                        v-for="(stats, i) in [report.statistics.topic, ...report.statistics.modules]"
                        :key="i"
                        class="training-block"
                    >
                        <h3>
                            {{
                                i === 0
                                    ? '全部知识点'
                                    : workspace.activePlan?.modules.find((m) => m.moduleKey === stats.moduleKey)
                                          ?.title || '模块 ' + i
                            }}
                        </h3>
                        <div class="training-metrics">
                            <span
                                ><strong>{{ percent(stats.progress) }}</strong
                                >处理进度 · {{ stats.completed + stats.skipped }} / {{ stats.total }}</span
                            >
                            <span
                                ><strong>{{ percent(stats.coverage) }}</strong
                                >有效覆盖 · {{ stats.covered }} / {{ stats.total }}</span
                            >
                            <span
                                ><strong>{{ percent(stats.attainment) }}</strong
                                >目标达成 · {{ stats.targetReached }} / {{ stats.total }}</span
                            >
                        </div>
                        <p>
                            完成 {{ stats.completed }} · 跳过 {{ stats.skipped }} · 正式考察
                            {{ stats.formalAssessments }} · 有效评价 {{ stats.effectiveAssessments }}
                        </p>
                        <p>
                            <span v-for="(count, key) in stats.levelDistribution" :key="key"
                                >{{ label(key) }} {{ count }}　</span
                            >
                        </p>
                        <p>
                            <span v-for="(count, key) in stats.weaknessCounts" :key="key"
                                >{{ label(key) }} {{ count }}　</span
                            >
                        </p>
                    </div>
                </section>
                <section v-if="report.content" class="surface training-stack">
                    <Markdown training :text="report.content.summary" />
                    <div
                        v-for="(name, key) in { strengths: '优势', weaknesses: '薄弱点', suggestions: '学习建议' }"
                        :key="key"
                    >
                        <h3 v-if="report.content[key]?.length">{{ name }}</h3>
                        <div v-for="(item, i) in report.content[key]" :key="i" class="training-card">
                            <Markdown training :text="item.text" />
                            <details
                                v-for="event in report.records.filter((e) => e.revisionId === item.revisionId)"
                                :key="event.id"
                            >
                                <summary>查看评价记录</summary>
                                <p>{{ label(event.evaluation?.result) }} · {{ event.content }}</p>
                                <el-button
                                    v-for="citation in event.citationIds"
                                    :key="citation"
                                    @click="source = { event, citation }"
                                    >{{ citation }}</el-button
                                >
                            </details>
                        </div>
                    </div>
                </section>
            </template>
            <TrainingDetails
                v-if="trace || source"
                :task-id="workspace.task.id"
                :trace-id="trace"
                :event="source?.event"
                :citation="source?.citation"
                @close="
                    trace = '';
                    source = undefined;
                "
            />
        </template>
    </main>
</template>
