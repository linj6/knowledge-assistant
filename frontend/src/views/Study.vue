<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ApiError, errorMessage, request } from '../http';
import { librariesPath, useRead, type Library } from '../management';
import { dateLabel, headingLabel } from '../model';
import {
    activeStatuses,
    isActive,
    stages,
    sourceLabels,
    statusLabels,
    taskPath,
    type Mode,
    type SourceMode,
    type Status,
    type StudyEvidence,
    type StudyReport,
    type StudyTask,
} from '../study';
import StudyReportView from './StudyReport.vue';
import StudyTrace from './StudyTrace.vue';

const route = useRoute();
const router = useRouter();
const selected = computed(() => (typeof route.params.id === 'string' ? route.params.id : ''));
const detailPath = computed(() => (selected.value ? taskPath + '/' + encodeURIComponent(selected.value) : ''));
const keyword = ref('');
const library = ref('');
const status = ref<Status | ''>('');
const source = ref<SourceMode | ''>('');
watch(
    source,
    (mode) => {
        if (mode === 'WEB') library.value = '';
    },
    { flush: 'sync' },
);
const page = ref(1);
const pageSize = 10;
watch(
    [keyword, library, status, source],
    () => {
        page.value = 1;
    },
    { flush: 'sync' },
);
const historyPath = computed(() => {
    const query = new URLSearchParams({ page: String(page.value), pageSize: String(pageSize) });
    if (keyword.value.trim()) query.set('keyword', keyword.value.trim());
    if (library.value) query.set('knowledgeBaseId', library.value);
    if (status.value) query.set('status', status.value);
    if (source.value) query.set('sourceMode', source.value);
    return taskPath + '?' + query;
});
type TaskPage = { items: StudyTask[]; total: string | number };
const history = useRead<TaskPage>(historyPath, 200);
const libraries = useRead<Library[]>(computed(() => librariesPath));
const active = ref<StudyTask>();
const activeError = ref('');
const activeLoading = ref(false);
const actionError = ref('');
const task = ref<StudyTask>();
const detailError = ref('');
const refreshing = ref(0);
const busy = ref(false);
const mutation = new AbortController();
let activeRequest: AbortController | undefined;
let initialSelection = true;

async function findActive() {
    activeRequest?.abort();
    const controller = new AbortController();
    activeRequest = controller;
    activeLoading.value = true;
    activeError.value = '';
    try {
        const results = await Promise.all(
            activeStatuses.map((state) =>
                request<TaskPage>(taskPath + '?pageSize=1&status=' + state, { signal: controller.signal }),
            ),
        );
        if (controller.signal.aborted) return;
        // 查询可能跨越状态切换，按真实任务详情继续跟踪。
        active.value = results.flatMap((result) => result.items)[0];
        if (initialSelection && !selected.value && active.value) await router.replace('/study/' + active.value.id);
        initialSelection = false;
    } catch (failure) {
        if (!controller.signal.aborted) activeError.value = errorMessage(failure);
    } finally {
        if (!controller.signal.aborted) activeLoading.value = false;
    }
}

const traceOpen = ref(false);
const evidenceId = ref('');
const evidenceOpen = computed({
    get: () => Boolean(evidenceId.value),
    set: (open) => {
        if (!open) evidenceId.value = '';
    },
});
const report = useRead<StudyReport>(
    computed(() =>
        task.value?.status === 'SUCCESS' || task.value?.status === 'PARTIAL' ? detailPath.value + '/report' : '',
    ),
);
type Trace = Record<string, unknown> & { planning?: { plan?: { subtopics?: { title: string }[] } } };
const trace = useRead<Trace>(
    computed(() =>
        task.value && !isActive(task.value) && (traceOpen.value || report.data.value)
            ? detailPath.value + '/trace'
            : '',
    ),
);
const evidenceSource = computed(() =>
    report.data.value?.sources?.find((item) => item.evidenceId === evidenceId.value)?.source,
);
const evidence = useRead<StudyEvidence>(
    computed(() =>
        evidenceId.value && report.data.value
            ? detailPath.value + '/evidence/' + encodeURIComponent(evidenceId.value)
            : '',
    ),
    0,
    (failure) =>
        failure instanceof ApiError && [403, 404].includes(failure.status ?? 0)
            ? evidenceSource.value === 'WEB'
                ? '该网页快照不可用。'
                : '该引用已失效。原文档、知识库或索引版本已删除或不可访问。'
            : errorMessage(failure),
);

const webEvidence = computed(() =>
    evidence.data.value?.source === 'WEB' ? evidence.data.value : undefined,
);
const webUrl = computed(() => {
    if (!webEvidence.value) return '';
    try {
        const url = new URL(webEvidence.value.web.requestedUrl);
        return url.protocol === 'https:' && !url.username && !url.password ? url.href : '';
    } catch {
        return '';
    }
});

watch(
    [detailPath, refreshing],
    ([url], previous, cleanup) => {
        const controller = new AbortController();
        let timer: number | undefined;
        if (url !== previous?.[0]) {
            task.value = undefined;
            traceOpen.value = false;
            evidenceId.value = '';
            actionError.value = '';
        }
        detailError.value = '';
        cleanup(() => {
            controller.abort();
            window.clearTimeout(timer);
        });
        if (!url) return;

        async function poll() {
            // 下一次读取在当前请求结束后安排，切换任务时丢弃旧响应。
            try {
                const result = await request<StudyTask>(url, { signal: controller.signal });
                if (controller.signal.aborted) return;
                const becameTerminal =
                    !isActive(result) && ((task.value && isActive(task.value)) || active.value?.id === result.id);
                task.value = result;
                detailError.value = '';
                if (isActive(result)) active.value = result;
                else if (becameTerminal) {
                    if (active.value?.id === result.id) active.value = undefined;
                    history.reload();
                    void findActive();
                }
            } catch (failure) {
                if (controller.signal.aborted) return;
                detailError.value = errorMessage(failure);
                if (failure instanceof ApiError && [403, 404].includes(failure.status ?? 0)) {
                    task.value = undefined;
                    return;
                }
            }
            if (!controller.signal.aborted && (!task.value || isActive(task.value))) {
                timer = window.setTimeout(() => void poll(), 3000);
            }
        }
        void poll();
    },
    { immediate: true, flush: 'sync' },
);
void findActive();
onBeforeUnmount(() => {
    mutation.abort();
    activeRequest?.abort();
});

const dialog = ref<'create' | 'repeat' | 'delete'>();
const dialogOpen = computed({
    get: () => Boolean(dialog.value),
    set: (open) => {
        if (!open && !busy.value) dialog.value = undefined;
    },
});
const target = ref<StudyTask>();
const form = ref({
    sourceMode: 'LOCAL' as SourceMode,
    knowledgeBaseId: '',
    topic: '',
    learningGoal: '',
    explorationMode: 'FIXED' as Mode,
    webEgressConfirmed: false,
});
const dialogError = ref('');
const hasLibrary = (id: string | null) => libraries.data.value?.some((item) => item.id === id);
const modeLabels = { FIXED: '固定探索', DYNAMIC: '动态探索' };
const modeDescriptions = {
    FIXED: '按学习计划检索资料并生成报告。',
    DYNAMIC: '根据检索结果调整探索路径，可能增加模型调用次数和执行时间。',
};
const usesWeb = computed(() => form.value.sourceMode !== 'LOCAL');
const needsLibrary = computed(() => form.value.sourceMode !== 'WEB');
const topicLength = computed(() => Array.from(form.value.topic.trim()).length);
const goalLength = computed(() => Array.from(form.value.learningGoal.trim()).length);
const canSubmit = computed(
    () =>
        !active.value &&
        topicLength.value > 0 &&
        topicLength.value <= 200 &&
        goalLength.value <= 1000 &&
        (!needsLibrary.value ||
            (!libraries.loading.value && !libraries.error.value && hasLibrary(form.value.knowledgeBaseId))) &&
        (!usesWeb.value || form.value.webEgressConfirmed),
);

function selectSource(mode: SourceMode) {
    form.value.sourceMode = mode;
    form.value.webEgressConfirmed = false;
    form.value.explorationMode = mode === 'LOCAL' ? 'FIXED' : 'DYNAMIC';
    if (mode === 'WEB') form.value.knowledgeBaseId = '';
    dialogError.value = '';
}

function sourceDescription(task: StudyTask) {
    const mode = task.sourceMode ?? 'LOCAL';
    const name = task.knowledgeBaseName;
    return mode !== 'WEB' && name ? sourceLabels[mode] + ' · ' + name : sourceLabels[mode];
}

function openDialog(kind: NonNullable<typeof dialog.value>, item?: StudyTask) {
    target.value = item;
    form.value = {
        sourceMode: item?.sourceMode ?? 'LOCAL',
        knowledgeBaseId: item?.knowledgeBaseId ?? '',
        topic: item?.topic ?? '',
        learningGoal: item?.learningGoal ?? '',
        explorationMode: item?.explorationMode ?? 'FIXED',
        webEgressConfirmed: false,
    };
    dialogError.value = '';
    dialog.value = kind;
    if (kind !== 'delete' && needsLibrary.value) libraries.reload();
}
async function save() {
    const item = target.value;
    const deleting = dialog.value === 'delete';
    if (busy.value || (deleting ? !item : !canSubmit.value)) return;
    busy.value = true;
    dialogError.value = '';
    try {
        if (deleting && item) {
            await request(taskPath + '/' + item.id, { method: 'DELETE', signal: mutation.signal });
            if (selected.value === item.id) await router.replace('/study');
            if (history.data.value?.items.length === 1 && page.value > 1) page.value--;
        } else {
            const created = await request<StudyTask>(taskPath, {
                method: 'POST',
                signal: mutation.signal,
                body: {
                    sourceMode: form.value.sourceMode,
                    explorationMode: form.value.explorationMode,
                    ...(needsLibrary.value ? { knowledgeBaseId: form.value.knowledgeBaseId } : {}),
                    ...(usesWeb.value ? { webEgressConfirmed: form.value.webEgressConfirmed } : {}),
                    topic: form.value.topic.trim(),
                    learningGoal: form.value.learningGoal.trim() || null,
                },
            });
            activeRequest?.abort();
            activeLoading.value = false;
            active.value = created;
            page.value = 1;
            await router.push('/study/' + created.id);
        }
        history.reload();
        dialog.value = undefined;
    } catch (failure) {
        if (mutation.signal.aborted) return;
        dialogError.value =
            failure instanceof ApiError && failure.code === 50302
                ? '联网研究暂不可用，请稍后重试，或使用仅知识库来源。' +
                  (failure.requestId ? '（请求 ID：' + failure.requestId + '）' : '')
                : errorMessage(failure);
        if (failure instanceof ApiError && failure.code === 40912) void findActive();
        if (failure instanceof ApiError && failure.status === 404) libraries.reload();
    } finally {
        busy.value = false;
    }
}
async function cancel() {
    if (!task.value || busy.value || !['PENDING', 'RUNNING'].includes(task.value.status)) return;
    const url = detailPath.value;
    busy.value = true;
    actionError.value = '';
    try {
        const result = await request<StudyTask>(url + '/cancel', { method: 'POST', signal: mutation.signal });
        if (detailPath.value === url) {
            // 轮询可能已经看到了更晚的终态，取消响应不能将其恢复成活动状态。
            if (task.value && isActive(task.value)) task.value = result;
            refreshing.value++;
        }
        history.reload();
        void findActive();
    } catch (failure) {
        if (!mutation.signal.aborted && detailPath.value === url) actionError.value = errorMessage(failure);
    } finally {
        busy.value = false;
    }
}
function viewActive() {
    if (!active.value) return;
    dialog.value = undefined;
    void router.push('/study/' + active.value.id);
}
const messages: Partial<Record<Status, string>> = {
    PENDING: '任务已提交，等待开始。',
    CANCEL_REQUESTED: '已收到取消请求，正在结束执行。',
    PARTIAL: '报告存在覆盖不足，请查看知识缺口。',
    INSUFFICIENT_EVIDENCE: '可用证据不足，未能生成学习报告。',
    FAILED: '任务执行失败。',
    CANCELLED: '任务已取消。',
};
const nodeLabels: Record<string, string> = {
    RUNNING: '执行中',
    SUCCESS: '已完成',
    SKIPPED: '已跳过',
    FAILED: '失败',
    PARTIAL: '部分完成',
    EMPTY_RESULT: '无检索结果',
    COMPLETE: '校验通过',
    INVALID: '校验失败',
};
</script>

<template>
    <div class="chat-layout study-layout">
        <aside class="history" aria-label="学习任务历史">
            <div class="heading-row"><strong>专题学习</strong></div>
            <el-button type="primary" @click="openDialog('create')">新建学习</el-button>
            <div v-if="active" class="study-notice">
                存在未结束的任务
                <button class="text-btn" @click="viewActive">查看活动任务</button>
            </div>
            <p v-else-if="activeError" class="error">
                {{ activeError }} <button class="text-btn" @click="findActive">重试</button>
            </p>
            <el-input v-model="keyword" placeholder="搜索学习主题" aria-label="搜索学习主题" clearable />
            <el-select v-model="source" placeholder="全部来源" aria-label="筛选研究来源" clearable>
                <el-option v-for="(label, mode) in sourceLabels" :key="mode" :label="label" :value="mode" />
            </el-select>
            <el-select
                v-model="library"
                placeholder="全部知识库"
                aria-label="筛选知识库"
                :disabled="source === 'WEB'"
                clearable
            >
                <el-option v-for="item in libraries.data.value" :key="item.id" :label="item.name" :value="item.id" />
            </el-select>
            <p v-if="libraries.error.value" class="error">
                {{ libraries.error.value }}
                <button class="text-btn" @click="libraries.reload">重试</button>
            </p>
            <el-select v-model="status" placeholder="全部状态" aria-label="筛选状态" clearable>
                <el-option v-for="(label, value) in statusLabels" :key="value" :label="label" :value="value" />
            </el-select>
            <div class="history-items study-history" aria-live="polite">
                <p v-if="history.loading.value" class="muted">正在加载任务…</p>
                <p v-else-if="history.error.value" class="error">
                    {{ history.error.value }}
                    <button class="text-btn" @click="history.reload">重试</button>
                </p>
                <p v-else-if="!history.data.value?.items.length" class="muted">没有符合条件的学习任务。</p>
                <div
                    v-for="item in history.data.value?.items"
                    :key="item.id"
                    class="history-row"
                    :class="{ selected: item.id === selected }"
                >
                    <RouterLink :to="'/study/' + item.id">
                        <span :title="item.topic">{{ item.topic }}</span>
                        <small class="muted"
                            >{{ sourceDescription(item) }} ·
                            {{ statusLabels[item.id === task?.id ? task.status : item.status] }}</small
                        >
                    </RouterLink>
                </div>
            </div>
            <el-pagination
                v-if="Number(history.data.value?.total) > pageSize"
                v-model:current-page="page"
                :page-size="pageSize"
                :total="Number(history.data.value?.total)"
                layout="prev, pager, next"
                :pager-count="3"
                small
            />
        </aside>

        <section class="page study-detail">
            <p v-if="detailError" role="alert" class="error">
                {{ detailError }} <button class="text-btn" @click="refreshing++">重试</button>
            </p>
            <div v-if="!selected" class="surface empty">
                {{ activeLoading ? '正在查找活动任务…' : '新建学习，或从历史中选择一个任务。' }}
            </div>
            <div v-else-if="!task && !detailError" class="surface empty">正在加载任务详情…</div>
            <template v-if="task">
                <header class="page-heading">
                    <div class="heading-row study-heading">
                        <div>
                            <h1>{{ task.topic }}</h1>
                            <p class="muted">
                                {{ sourceDescription(task) }} · {{ modeLabels[task.explorationMode] }} ·
                                {{ new Date(task.createdAt).toLocaleString() }}
                            </p>
                        </div>
                        <span class="pill">{{ statusLabels[task.status] }}</span>
                    </div>
                    <p v-if="task.learningGoal" class="study-goal">{{ task.learningGoal }}</p>
                    <div class="study-actions">
                        <el-button
                            v-if="task.status === 'PENDING' || task.status === 'RUNNING'"
                            :loading="busy"
                            @click="cancel"
                            >取消任务</el-button
                        >
                        <template v-if="!isActive(task)">
                            <el-button @click="traceOpen = true">执行详情</el-button>
                            <el-button
                                :disabled="busy || (task.sourceMode !== 'WEB' && !hasLibrary(task.knowledgeBaseId))"
                                @click="openDialog('repeat', task)"
                                >重新学习</el-button
                            >
                            <el-button :disabled="busy" type="danger" plain @click="openDialog('delete', task)"
                                >删除</el-button
                            >
                        </template>
                    </div>
                </header>
                <p
                    v-if="!isActive(task) && task.sourceMode !== 'WEB' && libraries.data.value && !hasLibrary(task.knowledgeBaseId)"
                    class="muted"
                >
                    原知识库已删除或不可访问，无法重新学习。
                </p>
                <p v-if="actionError" class="error" role="alert">{{ actionError }}</p>
                <p v-if="messages[task.status]" class="study-notice" role="status">{{ messages[task.status] }}</p>
                <p v-if="task.errorMessage || task.errorCode" class="error">
                    {{ task.errorMessage }} {{ task.errorCode }}
                </p>
                <section class="surface study-progress">
                    <h2>执行进度</h2>
                    <ol>
                        <li
                            v-for="(label, stage) in stages"
                            :key="stage"
                            :class="{ current: task.currentStage === stage }"
                            :aria-current="task.currentStage === stage ? 'step' : undefined"
                        >
                            <strong>{{ label }}</strong>
                            <small>{{
                                task.progress?.[stage]?.status === 'RUNNING' && !isActive(task)
                                    ? '已中止'
                                    : (nodeLabels[task.progress?.[stage]?.status ?? ''] ??
                                      task.progress?.[stage]?.status ??
                                      '未开始')
                            }}</small>
                            <small v-if="task.progress?.[stage]?.elapsedMillis != null"
                                >{{ task.progress[stage]?.elapsedMillis }} ms</small
                            >
                            <small v-if="task.progress?.[stage]?.error" class="error">{{
                                task.progress[stage]?.error
                            }}</small>
                        </li>
                    </ol>
                </section>
                <div v-if="report.loading.value" class="surface empty">正在加载学习报告…</div>
                <div v-else-if="report.error.value" class="surface empty" role="alert">
                    {{ report.error.value }}
                    <button class="text-btn" @click="report.reload">重试</button>
                </div>
                <StudyReportView
                    v-else-if="report.data.value"
                    :report="report.data.value"
                    :titles="trace.data.value?.planning?.plan?.subtopics?.map((entry) => entry.title)"
                    @evidence="evidenceId = $event"
                />
                <p v-else-if="task.status === 'SUCCESS' || task.status === 'PARTIAL'" class="surface empty">
                    学习报告暂无内容。
                </p>
            </template>
        </section>

        <el-dialog
            v-model="dialogOpen"
            :title="dialog === 'delete' ? '删除学习任务' : dialog === 'repeat' ? '重新学习' : '新建学习'"
            width="min(520px, 95%)"
            :close-on-click-modal="!busy"
            :close-on-press-escape="!busy"
            :show-close="!busy"
        >
            <form class="form" @submit.prevent="save">
                <template v-if="dialog === 'create'">
                    <fieldset class="study-modes">
                        <legend>研究来源</legend>
                        <label v-for="(label, mode) in sourceLabels" :key="mode" class="mode-option">
                            <input
                                type="radio"
                                name="study-source"
                                :checked="form.sourceMode === mode"
                                @change="selectSource(mode)"
                            />
                            {{ label }}
                        </label>
                    </fieldset>
                    <template v-if="needsLibrary">
                        <label
                            >知识库
                            <el-select v-model="form.knowledgeBaseId" placeholder="选择知识库" aria-label="选择知识库">
                                <el-option
                                    v-for="item in libraries.data.value"
                                    :key="item.id"
                                    :label="item.name"
                                    :value="item.id"
                                />
                            </el-select>
                        </label>
                        <p v-if="libraries.error.value" class="error">
                            {{ libraries.error.value }}
                            <button type="button" class="text-btn" @click="libraries.reload">重试</button>
                        </p>
                        <p v-else-if="libraries.loading.value" class="muted">正在加载知识库…</p>
                        <p v-else-if="!libraries.data.value?.length" class="muted">暂无可用知识库。</p>
                    </template>
                    <label>学习主题 <el-input v-model="form.topic" required /></label>
                    <label>学习目标（选填） <el-input v-model="form.learningGoal" type="textarea" /></label>
                    <p v-if="topicLength > 200 || goalLength > 1000" class="error" role="alert">
                        学习主题最多 200 字，学习目标最多 1000 字。
                    </p>
                    <fieldset v-if="!usesWeb" class="study-modes">
                        <legend>探索模式</legend>
                        <label v-for="(label, mode) in modeLabels" :key="mode" class="mode-option">
                            <input v-model="form.explorationMode" type="radio" :value="mode" name="study-mode" />
                            <span
                                ><strong>{{ label }}</strong
                                ><small>{{ modeDescriptions[mode] }}</small></span
                            >
                        </label>
                    </fieldset>
                    <p v-else class="muted">联网研究使用动态探索，可能增加模型调用次数和执行时间。</p>
                </template>
                <template v-else-if="dialog === 'repeat'">
                    <p>使用原参数为「{{ target?.topic }}」创建新任务？</p>
                    <p class="muted">{{ target && sourceDescription(target) }} · {{ modeLabels[form.explorationMode] }}</p>
                    <p v-if="form.learningGoal">{{ form.learningGoal }}</p>
                    <template v-if="needsLibrary">
                        <p v-if="libraries.loading.value" class="muted">正在检查原知识库…</p>
                        <p v-else-if="libraries.error.value" class="error">
                            {{ libraries.error.value }}
                            <button type="button" class="text-btn" @click="libraries.reload">重试</button>
                        </p>
                        <p v-else-if="!hasLibrary(form.knowledgeBaseId)" class="error">原知识库已删除或不可访问。</p>
                    </template>
                </template>
                <p v-else>确定删除「{{ target?.topic }}」及其学习报告和执行详情？</p>
                <fieldset v-if="dialog !== 'delete' && usesWeb" class="study-modes">
                    <legend>联网搜索确认</legend>
                    <p id="study-egress-description" class="muted">
                        系统会根据学习主题和目标生成搜索词，并将搜索词发送给外部搜索服务。请勿在主题或目标中填写敏感信息。
                    </p>
                    <label class="mode-option">
                        <input
                            v-model="form.webEgressConfirmed"
                            type="checkbox"
                            aria-describedby="study-egress-description"
                        />
                        同意本次任务将搜索词发送给外部服务
                    </label>
                </fieldset>
                <div v-if="dialog !== 'delete' && active" class="study-notice">
                    存在未结束的任务。<button type="button" class="text-btn" @click="viewActive">查看活动任务</button>
                </div>
                <p v-if="dialogError" class="error" role="alert">{{ dialogError }}</p>
                <p v-if="dialog !== 'delete' && activeError" class="error">
                    {{ activeError }}
                    <button type="button" class="text-btn" @click="findActive">重试查询活动任务</button>
                </p>
                <div class="dialog-actions">
                    <el-button :disabled="busy" @click="dialogOpen = false">返回</el-button>
                    <el-button
                        native-type="submit"
                        :loading="busy"
                        :type="dialog === 'delete' ? 'danger' : 'primary'"
                        :disabled="busy || (dialog !== 'delete' && !canSubmit)"
                    >
                        {{ dialog === 'delete' ? '确认删除' : dialog === 'repeat' ? '确认重新学习' : '开始学习' }}
                    </el-button>
                </div>
            </form>
        </el-dialog>

        <el-drawer v-model="traceOpen" title="执行详情" size="min(640px, 100%)">
            <p v-if="trace.loading.value" class="muted">正在加载执行详情…</p>
            <p v-else-if="trace.error.value" class="error" role="alert">
                {{ trace.error.value }}
                <button class="text-btn" @click="trace.reload">重试</button>
            </p>
            <StudyTrace v-else-if="trace.data.value" :trace="trace.data.value" />
            <p v-else class="muted">暂无执行详情。</p>
        </el-drawer>
        <el-drawer v-model="evidenceOpen" :title="'引用证据 ' + evidenceId" size="min(520px, 100%)">
            <p v-if="evidence.loading.value" class="muted">正在加载引用证据…</p>
            <p v-else-if="evidence.error.value" class="error" role="alert">
                {{ evidence.error.value }}
                <button class="text-btn" @click="evidence.reload">重试</button>
            </p>
            <article v-else-if="webEvidence" class="surface evidence">
                <p class="muted">公开网页快照</p>
                <strong>{{ webEvidence.web.title || '无标题网页' }}</strong>
                <p class="study-goal">
                    <a v-if="webUrl" :href="webUrl" target="_blank" rel="noopener noreferrer">
                        {{ webEvidence.web.requestedUrl }}
                    </a>
                    <span v-else>{{ webEvidence.web.requestedUrl }}</span>
                </p>
                <p class="muted">抓取时间 {{ dateLabel(webEvidence.web.fetchedAt) }}</p>
                <p class="muted">
                    {{ webEvidence.web.completeness === 'TRUNCATED_BY_APPLICATION' ? '正文已截断' : '正文完整性未知' }}
                </p>
                <pre>{{ webEvidence.content }}</pre>
            </article>
            <article v-else-if="evidence.data.value && evidence.data.value.source !== 'WEB'" class="surface evidence">
                <p class="muted">知识库证据</p>
                <strong>{{ evidence.data.value.filename }}</strong>
                <p class="muted">{{ headingLabel(evidence.data.value.headingPath) }}</p>
                <p class="muted">
                    Chunk {{ evidence.data.value.chunkId }} · 来源区间 [{{ evidence.data.value.sourceStart }},
                    {{ evidence.data.value.sourceEnd }})
                </p>
                <pre>{{ evidence.data.value.content }}</pre>
            </article>
            <p v-else class="muted">该引用已失效。</p>
        </el-drawer>
    </div>
</template>

<style scoped>
.study-layout {
    grid-template-columns: 260px minmax(0, 1fr);
}
.study-history {
    padding-bottom: 0;
}
.study-history a {
    display: grid;
    gap: 4px;
}
.study-history small {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}
.study-detail {
    overflow: auto;
    min-height: 0;
    width: 100%;
    margin-block: 0;
}
.study-heading {
    gap: 16px;
    align-items: flex-start;
    overflow-wrap: anywhere;
}
.study-heading h1 {
    margin-top: 0;
}
.study-heading .pill {
    flex-shrink: 0;
}
.study-actions {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
}
.study-actions :deep(.el-button) {
    margin-left: 0;
}
.study-goal {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.study-notice {
    border-radius: 8px;
    background: var(--blue-soft);
    padding: 10px 12px;
    font-size: 14px;
}
.study-progress {
    padding: 16px;
    margin-bottom: 18px;
}
.study-progress h2 {
    font-size: 16px;
    margin: 0 0 12px;
}
.study-progress ol {
    padding: 0;
    margin: 0;
    list-style: none;
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
    gap: 8px;
}
.study-progress li {
    display: grid;
    align-content: start;
    gap: 4px;
    border: 1px solid var(--line);
    border-radius: 8px;
    padding: 8px;
    overflow-wrap: anywhere;
}
.study-progress li.current {
    background: var(--blue-soft);
}
.study-progress small {
    color: var(--muted);
}
.evidence pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.study-modes {
    border: 1px solid var(--line);
    border-radius: 8px;
    padding: 12px;
}
form.form .study-modes > label.mode-option {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    margin-top: 8px;
}
.study-modes small {
    display: block;
    color: var(--muted);
}
</style>
