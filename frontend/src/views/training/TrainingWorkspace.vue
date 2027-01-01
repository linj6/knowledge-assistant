<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue';
import { request, errorMessage } from '../../http';
import { useTraining, label, percent, tasks, type Event, type History } from '../../training';
import TrainingStatus from './TrainingStatus.vue';
import TrainingHistory from './TrainingHistory.vue';
import TrainingDetails from './TrainingDetails.vue';
import Markdown from '../../Markdown.vue';
import './training.css';

const history = ref<History>();
const text = ref('');
const trace = ref('');
const point = ref('');
const source = ref<{ event: Event; citation: string }>();
const loading = ref(false);
const { workspace, error, busy, uncertain, refresh, submit, recover, resend, router } = useTraining(
    async (path, w, signal) => {
        const data = await request<History>(path + '/history', { signal });
        if (signal.aborted) return;
        history.value = data;
        if (!w.state.sourceAvailable) close();
        if (w.task.status === 'FINISHING' && !w.state.activeExecution)
            await router.replace('/training/' + w.task.id + '/report');
    },
);
const state = computed(() => workspace.value?.state);
const task = computed(() => workspace.value?.task);
const base = computed(() => '/training/' + task.value?.id);
const turn = computed(() => workspace.value?.currentTurn);
const can = (action: string) => !!state.value?.availableActions.includes(action) && !busy.value && !uncertain.value;
const current = computed(() =>
    workspace.value?.activePlan?.modules
        .flatMap((m) => m.points)
        .find((p) => p.pointKey === state.value?.currentPointKey),
);
let older: AbortController | undefined;
onBeforeUnmount(() => older?.abort());
watch(
    () => [task.value?.id, state.value?.currentTurnId],
    () => {
        older?.abort();
        loading.value = false;
        text.value = '';
        close();
        if (!task.value) history.value = undefined;
    },
);
function close() {
    trace.value = '';
    point.value = '';
    source.value = undefined;
}
async function olderHistory() {
    const first = history.value;
    if (!first?.nextCursor || !task.value || loading.value) return;
    loading.value = true;
    const controller = (older = new AbortController());
    try {
        const data = await request<History>(
            tasks + '/' + task.value.id + '/history?beforeSequence=' + first.nextCursor,
            { signal: controller.signal },
        );
        if (!controller.signal.aborted && history.value === first)
            history.value = { ...data, items: [...data.items, ...first.items] };
    } catch (ex) {
        if (!controller.signal.aborted) error.value = errorMessage(ex);
    } finally {
        if (!controller.signal.aborted) loading.value = false;
    }
}
function interact(interactionType: string, fields: Record<string, unknown> = {}) {
    return submit('/interactions', { interactionType, ...fields });
}
async function send(action: string) {
    if (!text.value.trim()) return;
    const content = text.value;
    const result = await interact(action, {
        content,
        turnId: state.value?.currentTurnId,
        ...(action === 'ANSWER' && state.value?.generalAuthorized ? { actualSourceMode: 'GENERAL' } : {}),
    });
    if (result && text.value === content) text.value = '';
}
async function finish(normal: boolean) {
    if (!window.confirm(normal ? '确认结束训练并生成报告？' : '提前结束将保留已提交答卷和成果，确认结束？')) return;
    const result = await submit('/finish', {
        completionReason: normal ? 'NORMAL' : 'EARLY_FINISH',
        candidateId: normal ? state.value?.completionCandidate : null,
    });
    if (result) await router.push(base.value + '/report');
}
async function authorize() {
    if (
        !state.value?.generalAuthorized &&
        !window.confirm('本知识点将使用通用知识。仍需验证已使用的本地资料权限，确认授权？')
    )
        return;
    await interact(state.value?.generalAuthorized ? 'REVOKE_GENERAL' : 'AUTHORIZE_GENERAL', {
        planVersion: task.value?.activePlanVersion,
        targetPointKey: state.value?.currentPointKey,
        userConfirmed: true,
    });
}
</script>
<template>
    <main class="training">
        <header>
            <h1>{{ task?.topic || '知识训练' }}</h1>
            <RouterLink to="/training">任务列表</RouterLink>
        </header>
        <p v-if="!workspace || !state || !task">{{ error || '正在加载训练…' }}</p>
        <template v-else>
            <div class="training-actions">
                <strong>{{ label(task.status) }} · {{ label(task.sourceMode) }}</strong>
                <span v-if="state.generalAuthorized">当前点已授权通用知识</span>
                <RouterLink v-if="task.activePlanVersion && task.status === 'TRAINING'" :to="base + '/plan'"
                    >学习计划</RouterLink
                >
                <RouterLink v-if="['COMPLETED', 'FINISHING'].includes(task.status)" :to="base + '/report'"
                    >训练报告</RouterLink
                >
                <el-button v-if="can('PAUSE')" @click="submit('/pause', {}, 'POST', false)">暂停</el-button>
                <el-button v-if="can('RESUME')" @click="submit('/resume', {}, 'POST', false)">恢复</el-button>
                <el-button v-if="can('NORMAL_FINISH')" type="primary" @click="finish(true)">完成训练</el-button>
                <el-button v-if="can('EARLY_FINISH')" @click="finish(false)">提前结束</el-button>
            </div>
            <TrainingStatus
                :state="state"
                :busy="busy"
                :error="error"
                :uncertain="!!uncertain"
                @refresh="refresh()"
                @resend="resend"
                @recover="recover"
                @trace="
                    close();
                    trace = $event;
                "
                @cancel="submit('/executions/' + state.activeExecution?.id + '/cancel', {}, 'POST', false)"
            />
            <div class="training-grid">
                <aside class="surface training-stack">
                    <h2>训练目录</h2>
                    <p v-if="task.statistics">
                        处理 {{ percent(task.statistics.topic.progress) }} · 覆盖
                        {{ percent(task.statistics.topic.coverage) }} · 达标
                        {{ percent(task.statistics.topic.attainment) }}
                    </p>
                    <div v-for="module in workspace.activePlan?.modules" :key="module.id">
                        <h3>{{ module.title }}</h3>
                        <button
                            v-for="p in module.points"
                            :key="p.id"
                            class="training-point"
                            :class="{ current: p.pointKey === state.currentPointKey }"
                            @click="
                                close();
                                point = p.pointKey;
                            "
                        >
                            {{ p.title }}<small>{{ label(p.trainingStatus) }} · {{ label(p.masteryLevel) }}</small>
                        </button>
                    </div>
                </aside>
                <section class="surface training-stack">
                    <header>
                        <h2>{{ current?.title || '训练记录' }}</h2>
                        <el-button
                            v-if="current"
                            @click="
                                close();
                                point = current.pointKey;
                            "
                            >掌握与薄弱点</el-button
                        >
                    </header>
                    <p v-if="current" class="muted">{{ current.objective }}</p>
                    <el-button v-if="history?.hasMore" :loading="loading" @click="olderHistory">加载更早记录</el-button>
                    <TrainingHistory
                        :items="history?.items || []"
                        :busy="busy || !!uncertain"
                        :can-review="can('CHALLENGE')"
                        @challenge="
                            (event, content) =>
                                interact('CHALLENGE', { turnId: event.turnId, revisionId: event.revisionId, content })
                        "
                        @review="(id) => interact('REVIEW_CHALLENGE', { receiptId: id })"
                        @trace="
                            close();
                            trace = $event;
                        "
                        @source="
                            (event, citation) => {
                                close();
                                source = { event, citation };
                            }
                        "
                    />
                    <div v-if="turn" class="training-block training-stack">
                        <h3>
                            当前题目 · {{ label(turn.status) }} · {{ turn.difficulty }} ·
                            {{ label(turn.actualSourceMode) }}
                        </h3>
                        <Markdown v-if="turn.question" training :text="turn.question" />
                        <p v-else>题目内容不可访问</p>
                        <p v-if="turn.answer">
                            原答 · {{ turn.answer }} · {{ label(turn.qualification) }} {{ label(turn.disposition) }}
                        </p>
                    </div>
                    <div class="training-actions">
                        <el-button v-if="can('HINT')" @click="interact('HINT', { turnId: turn?.id })">提示</el-button>
                        <el-button
                            v-if="can('EXPLAIN')"
                            @click="interact('EXPLAIN', { turnId: turn?.id, content: text || '讲解当前知识点' })"
                            >讲解</el-button
                        >
                        <el-button v-if="can('CONTINUE')" @click="interact('CONTINUE')">继续</el-button>
                        <el-button v-if="can('REANSWER')" @click="interact('REANSWER', { turnId: turn?.id })"
                            >重答</el-button
                        >
                        <el-button v-if="can('SKIP')" @click="interact('SKIP')">跳过知识点</el-button>
                        <el-button v-if="can('AUTHORIZE_GENERAL') || can('REVOKE_GENERAL')" @click="authorize">{{
                            state.generalAuthorized ? '撤销通用知识授权' : '授权通用知识'
                        }}</el-button>
                        <el-button
                            v-if="can('ADD_POINT_ALLOWANCE')"
                            @click="interact('ADD_ALLOWANCE', { targetPointKey: current?.pointKey, delta: 1 })"
                            >追加一次考察</el-button
                        >
                        <el-button
                            v-if="can('ADD_CHAT_ALLOWANCE')"
                            @click="interact('ADD_ALLOWANCE', { resource: 'CHAT', delta: 1 })"
                            >追加一次模型调用</el-button
                        >
                        <el-button
                            v-if="can('ADD_TOKEN_ALLOWANCE')"
                            @click="interact('ADD_ALLOWANCE', { resource: 'TOKENS', delta: 12000 })"
                            >追加 12000 Tokens</el-button
                        >
                    </div>
                    <template v-if="can('FREE_TEXT') || can('ANSWER')">
                        <el-input
                            v-model="text"
                            type="textarea"
                            :rows="4"
                            placeholder="输入回答、疑问或需要讲解的内容"
                            maxlength="8000"
                        />
                        <div class="training-actions">
                            <el-button
                                v-if="can('FREE_TEXT')"
                                type="primary"
                                :disabled="!text.trim()"
                                @click="send('FREE_TEXT')"
                                >发送</el-button
                            >
                            <el-button v-if="can('ANSWER')" :disabled="!text.trim()" @click="send('ANSWER')"
                                >作为正式回答提交</el-button
                            >
                        </div>
                    </template>
                </section>
            </div>
            <TrainingDetails
                v-if="trace || point || source"
                :task-id="task.id"
                :trace-id="trace"
                :point-key="point"
                :event="source?.event"
                :citation="source?.citation"
                :can-navigate="can('NAVIGATE') && point !== state.currentPointKey"
                @navigate="
                    interact('NAVIGATE', { targetPointKey: point, planVersion: task.activePlanVersion });
                    close();
                "
                @close="close"
            />
        </template>
    </main>
</template>
