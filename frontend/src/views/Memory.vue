<script setup lang="ts">
import { computed, ref } from 'vue';
import { Brain, Plus } from 'lucide-vue-next';
import { ElMessage } from 'element-plus';
import { ApiError, request } from '../http';
import { useRead } from '../management';
import { confirmDelete, showError } from '../feedback';
import { dateLabel, isGlobal, memoryTypes, type MemoryType } from '../model';
const embeddingLabels = {
    PENDING: '待生成',
    READY: '就绪',
    FAILED: '生成失败',
    UNAVAILABLE: '不可用',
} as const;
type Memory = {
    id: string;
    type: MemoryType;
    content: string;
    keywords: string | null;
    enabled: boolean;
    updatedAt: string;
    embeddingStatus: keyof typeof embeddingLabels | 'NOT_REQUIRED' | null;
    embeddingStatusConfirmed: boolean;
    operationWarning: 'MEMORY_EMBEDDING_STATUS_UNCONFIRMED' | null;
};
type Backfill = {
    attemptedCount: number;
    readyCount: number;
    failedCount: number;
    skippedCount: number;
    unconfirmedCount: number;
    remainingPendingCount: number | null;
};
type Settings = { memoryEnabled: boolean };
const path = '/api/v1/memories';
const settingsPath = '/api/v1/memory/settings';
const { data, error: listError, loading, reload } = useRead<Memory[]>(ref(path));
const {
    data: settings,
    error: settingsError,
    loading: settingsLoading,
    reload: reloadSettings,
} = useRead<Settings>(ref(settingsPath));
const items = computed(() => data.value ?? []);
const busy = ref(false);
const recovering = ref<string>();
const backfilling = ref(false);
const backfillResult = ref<Backfill>();
const canGenerate = computed(
    () =>
        settings.value?.memoryEnabled === true &&
        !settingsError.value &&
        !settingsLoading.value &&
        !settingBusy.value &&
        !loading.value &&
        !listError.value,
);
function semanticLabel(item: Memory) {
    const state = item.embeddingStatus;
    return item.embeddingStatusConfirmed && state && state !== 'NOT_REQUIRED' ? embeddingLabels[state] : '状态未确认';
}
const summary = computed(() => {
    const counts = new Map<string, number>();
    for (const item of items.value) {
        if (isGlobal(item.type)) continue;
        const label = semanticLabel(item);
        counts.set(label, (counts.get(label) ?? 0) + 1);
    }
    return Array.from(counts, ([label, count]) => label + ' ' + count).join(' · ');
});
const hasPending = computed(() =>
    items.value.some((item) => item.enabled && item.embeddingStatusConfirmed && item.embeddingStatus === 'PENDING'),
);
function canRecover(item: Memory) {
    return canGenerate.value && item.enabled && item.embeddingStatusConfirmed && !isGlobal(item.type) &&
        (item.embeddingStatus === 'PENDING' || item.embeddingStatus === 'FAILED' || item.embeddingStatus === 'UNAVAILABLE');
}
function refresh() {
    reload();
    reloadSettings();
}
function reportStatus(item: Memory, saved: boolean) {
    const prefix = saved ? '记忆已保存，' : '';
    if (!item.embeddingStatusConfirmed || item.operationWarning) {
        ElMessage.warning(prefix + '语义状态未确认，请刷新核对');
    } else if (item.embeddingStatus === 'FAILED') {
        ElMessage.warning(prefix + '语义生成失败');
    } else if (saved && (item.embeddingStatus === 'NOT_REQUIRED' || isGlobal(item.type))) {
        ElMessage.success('记忆已保存');
    } else {
        ElMessage.info(prefix + '语义状态：' + semanticLabel(item));
    }
}
const settingBusy = ref(false);
const dialog = ref(false);
const editing = ref<Memory>();
const form = ref({ type: 'ANSWER_PREFERENCE' as Memory['type'], text: '', keywords: '', enabled: true });
function open(item?: Memory) {
    if (busy.value) return;
    editing.value = item;
    form.value = item
        ? { type: item.type, text: item.content, keywords: item.keywords ?? '', enabled: item.enabled }
        : { type: 'ANSWER_PREFERENCE', text: '', keywords: '', enabled: true };
    dialog.value = true;
}
const valid = computed(() => {
    const { type, text, keywords } = form.value;
    return (
        !!text.trim() &&
        [...text.trim()].length <= 500 &&
        !text.includes('\0') &&
        (isGlobal(type) || ([...keywords].length <= 200 && !keywords.includes('\0'))) &&
        (!!editing.value || items.value.length < 50)
    );
});
async function mutate(operation: () => Promise<void>) {
    if (busy.value || settingBusy.value || loading.value) return;
    busy.value = true;
    try {
        await operation();
    } catch (error) {
        if (error instanceof ApiError &&
            (error.kind === 'network' || error.kind === 'aborted' || error.kind === 'protocol' || (error.status ?? 0) >= 500)) {
            dialog.value = false;
            ElMessage.warning('操作结果未确认，请刷新核对后再决定是否重新操作');
        } else {
            showError(error);
        }
    } finally {
        reload();
        busy.value = false;
    }
}
async function save() {
    if (!valid.value) return;
    await mutate(async () => {
        const { type, text, keywords, enabled } = form.value;
        const body = { type, content: text.trim(), keywords: isGlobal(type) ? null : keywords, enabled };
        const item = editing.value;
        const saved = await request<Memory>(item ? path + '/' + item.id : path, {
            method: item ? 'PUT' : 'POST',
            body,
        });
        dialog.value = false;
        reportStatus(saved, true);
    });
}
async function toggle(item: Memory, enabled: boolean) {
    await mutate(async () => {
        const { type, content, keywords } = item;
        const updated = await request<Memory>(path + '/' + item.id, {
            method: 'PUT',
            body: { type, content, keywords, enabled },
        });
        reportStatus(updated, true);
    });
}
async function recover(item: Memory) {
    if (!canRecover(item)) return;
    await mutate(async () => {
        recovering.value = item.id;
        try {
            reportStatus(await request<Memory>(path + '/' + item.id + '/embedding/regenerate', { method: 'POST' }), false);
        } finally {
            recovering.value = undefined;
        }
    });
}
async function backfill() {
    if (!canGenerate.value || !hasPending.value) return;
    await mutate(async () => {
        backfilling.value = true;
        backfillResult.value = undefined;
        try {
            backfillResult.value = await request<Backfill>(path + '/embeddings/backfill', { method: 'POST' });
        } finally {
            backfilling.value = false;
        }
    });
}
async function setEnabled(memoryEnabled: boolean) {
    if (settingBusy.value || settingsLoading.value || busy.value) return;
    settingBusy.value = true;
    try {
        settings.value = await request<Settings>(settingsPath, { method: 'PUT', body: { memoryEnabled } });
    } catch (error) {
        showError(error);
        reloadSettings();
    } finally {
        settingBusy.value = false;
    }
}
async function remove(item: Memory) {
    if (await confirmDelete('这条记忆')) {
        await mutate(async () => {
            await request(path + '/' + item.id, { method: 'DELETE' });
            ElMessage.success('记忆已删除');
        });
    }
}
</script>
<template>
    <section class="page">
        <header class="page-heading heading-row">
            <div>
                <h1>长期记忆</h1>
                <p>管理跨会话使用的个人背景与回答偏好。</p>
            </div>
            <el-button
                type="primary"
                :icon="Plus"
                :disabled="busy || loading || !!listError || items.length >= 50"
                @click="open()"
                >新增记忆</el-button
            >
        </header>
        <section class="surface memory-setting heading-row">
            <div class="toolbar">
                <div class="tile-icon"><Brain :size="23" /></div>
                <div>
                    <h2>账号记忆开关</h2>
                    <p class="muted">启用后，问答实际注入的记忆类型和正文可能发送给 Chat 模型。生成主题向量时，正文和关键词可能发送给 Embedding 模型。向量生成输入不含内部 ID 和状态。</p>
                    <p class="muted">多轮问答优先使用语义召回主题，在语义不可用等情况下按当前问题匹配关键词。语义召回可能向 Embedding 模型发送当前问题及必要的近期用户问题，输入不含内部 ID。</p>
                    <p class="muted">升级后账号开关关闭，请阅读说明后按需开启。关闭后停止发起新的记忆模型调用。</p>
                </div>
            </div>
            <el-switch
                :model-value="settings?.memoryEnabled ?? false"
                :disabled="!settings || !!settingsError || settingsLoading || settingBusy || busy"
                aria-label="账号记忆开关"
                @change="setEnabled(Boolean($event))"
            />
        </section>
        <div class="heading-row results-heading">
            <h2>已保存记忆</h2>
            <span class="muted">{{ items.length }} / 50 条</span>
        </div>
        <div class="toolbar results-heading">
            <el-button :disabled="busy || settingBusy || loading" @click="refresh">刷新状态</el-button>
            <el-button :disabled="busy || !canGenerate || !hasPending" :loading="backfilling" @click="backfill">
                补齐一批（最多 10 条）
            </el-button>
            <span v-if="summary" class="muted">主题语义状态：{{ summary }}</span>
        </div>
        <p v-if="backfillResult" class="muted" role="status">
            本批尝试 {{ backfillResult.attemptedCount }} 条，就绪 {{ backfillResult.readyCount }}，
            失败 {{ backfillResult.failedCount }}，跳过 {{ backfillResult.skippedCount }}，
            未确认 {{ backfillResult.unconfirmedCount }}，剩余待生成（已启用）
            {{ backfillResult.remainingPendingCount ?? '未确认' }}。
        </p>
        <p v-if="listError || settingsError" class="error" role="alert">{{ listError || settingsError }}</p>
        <div v-if="!loading && !listError && !items.length" class="surface empty">暂无记忆，可手动新增一条。</div>
        <article v-for="item in items" :key="item.id" class="surface memory-card">
            <div class="heading-row">
                <span class="pill">{{ isGlobal(item.type) ? '全局型' : '主题型' }} · {{ memoryTypes[item.type] }}</span>
                <el-switch
                    :model-value="item.enabled"
                    :disabled="busy || settingBusy || loading || !!listError"
                    :aria-label="'启用记忆 ' + item.content"
                    @change="toggle(item, Boolean($event))"
                />
            </div>
            <p class="memory-text">{{ item.content }}</p>
            <div v-if="!isGlobal(item.type)" class="toolbar">
                <small class="muted">主题关键词</small
                ><span
                    v-for="(keyword, index) in (item.keywords ?? '')
                        .split(',')
                        .map((word) => word.trim())
                        .filter(Boolean)"
                    :key="index"
                    class="keyword"
                    >{{ keyword }}</span
                ><span v-if="!item.keywords" class="muted">未设置</span>
            </div>
            <div v-if="!isGlobal(item.type)" class="toolbar">
                <small class="muted">语义状态：{{ semanticLabel(item) }}。语义不可用时可按关键词参与问答。</small>
                <el-button v-if="item.embeddingStatus !== 'READY'" size="small"
                    :disabled="busy || !canRecover(item)" :loading="recovering === item.id"
                    @click="recover(item)">恢复向量</el-button>
            </div>
            <footer class="heading-row">
                <small class="muted"
                    >更新于 {{ dateLabel(item.updatedAt) }} · {{ item.enabled ? '已启用' : '已停用' }}</small
                >
                <div class="toolbar">
                    <button class="text-btn" :disabled="busy" @click="open(item)">编辑</button
                    ><button class="text-btn danger" :disabled="busy || settingBusy || loading" @click="remove(item)">删除</button>
                </div>
            </footer>
        </article>
        <el-dialog v-model="dialog" :title="editing ? '编辑记忆' : '新增记忆'" width="510px" :close-on-click-modal="!busy" :close-on-press-escape="!busy" :show-close="!busy">
            <form v-loading="busy" class="form" @submit.prevent="save">
                <label
                    >类型<el-select v-model="form.type"
                        ><el-option
                            v-for="(label, type) in memoryTypes"
                            :key="type"
                            :value="type"
                            :label="label + (isGlobal(type) ? ' · 全局型' : ' · 主题型')" /></el-select
                ></label>
                <label
                    >记忆正文<el-input v-model="form.text" type="textarea" :rows="4" /><small class="muted"
                        >{{ [...form.text.trim()].length }} / 500 字符</small
                    ></label
                >
                <label v-if="!isGlobal(form.type)"
                    >主题关键词<el-input v-model="form.keywords" placeholder="用逗号分隔关键词" /><small class="muted"
                        >{{ [...form.keywords].length }} / 200 字符</small
                    ></label
                >
                <label class="inline"><el-switch v-model="form.enabled" />启用此条记忆</label>
                <div class="dialog-actions">
                    <el-button :disabled="busy" @click="dialog = false">取消</el-button
                    ><el-button native-type="submit" type="primary" :disabled="!valid || settingBusy || loading" :loading="busy">保存</el-button>
                </div>
            </form>
        </el-dialog>
    </section>
</template>
