<script setup lang="ts">
import { ElBreadcrumb, ElBreadcrumbItem, ElCheckbox, ElCheckboxGroup, ElProgress, ElTable, ElTableColumn, ElTag } from 'element-plus';
import { FileText, Folder } from 'lucide-vue-next';
import { computed, ref, watch, onScopeDispose } from 'vue';
import { ApiError, errorMessage, request } from '../http';
import { dateLabel } from '../model';
import { failureLabel, statusLabels, taskPath, useTaskPolling, type Task } from '../management';
import { submitGitItems } from '../git-submission';

const props = defineProps<{
    base: string;
    repositories: { repositoryKey: string; name: string }[];
}>();
const emit = defineEmits<{ changed: [] }>();
const open = defineModel<boolean>({ required: true });
type Snapshot = {
    snapshotId: string;
    repositoryKey: string;
    branch: string;
    commitSha: string;
};
type Entry = { path: string; directory: boolean };
type Batch = {
    id: string;
    repositoryKey: string;
    branch: string;
    commitSha: string;
    createdAt: string;
};
type Item = {
    id: string;
    path: string;
    revision: string;
    status: keyof typeof receipts;
    failureReason: string | null;
    documentStatus: keyof typeof availability | null;
    task: Task | null;
};
type Detail = {
    batch: Batch;
    items: Item[];
    submitted: number;
    submissionFailed: number;
    indexing: number;
    published: number;
    indexFailed: number;
};
const receipts = {
    PENDING: '待提交',
    CREATED: '已提交',
    REUSED: '内容复用',
    SOURCE_CHANGED: '来源变化，已跳过',
};
const availability = {
    PUBLISHED: '文档可用',
    UNPUBLISHED: '文档未发布',
    DELETED: '文档已删除',
};
const endpoint = computed(() => props.base + '/git-import-batches');
const recent = ref<Batch[]>([]);
const snapshot = ref<Snapshot>();
const repository = ref('');
const directory = ref('');
const entries = ref<Entry[]>([]);
const selection = ref<string[]>([]);
const manifest = ref<Entry[]>([]);
const detail = ref<Detail>();
const batchId = ref('');
const busy = ref(false);
const error = ref('');
const createRequestId = ref('');
const crumbs = computed(() => (directory.value ? directory.value.split('/') : []));
let session = new AbortController();
let refreshVersion = 0;

function stop() {
    session.abort();
    busy.value = false;
}
function closeDialog(done: () => void) {
    // Element Plus 在离场动画结束后才更新 v-model，点击关闭时立即中止提交序列。
    stop();
    done();
}
watch(
    () => props.base,
    () => {
        stop();
        open.value = false;
        reset();
    },
    { flush: 'sync' },
);
onScopeDispose(stop);
watch(
    open,
    (visible) => {
        stop();
        if (!visible) return;
        session = new AbortController();
        void run(async (signal) => {
            recent.value = await request<Batch[]>(endpoint.value, { signal });
            if (batchId.value) await refresh(signal);
        });
    },
    { flush: 'sync' },
);

async function run(action: (signal: AbortSignal) => Promise<void>) {
    if (busy.value || session.signal.aborted) return;
    const { signal } = session;
    busy.value = true;
    error.value = '';
    try {
        await action(signal);
    } catch (failure) {
        if (!signal.aborted) error.value = errorMessage(failure);
    } finally {
        if (!signal.aborted) busy.value = false;
    }
}
function reset() {
    error.value = '';
    snapshot.value = undefined;
    repository.value = '';
    directory.value = '';
    entries.value = [];
    selection.value = [];
    manifest.value = [];
    createRequestId.value = '';
    batchId.value = '';
    detail.value = undefined;
}
const snapshotPath = computed(() => '/api/v1/git-snapshots/' + snapshot.value?.snapshotId);
async function browse(path: string, signal: AbortSignal) {
    entries.value = await request<Entry[]>(snapshotPath.value + '/entries?path=' + encodeURIComponent(path), {
        signal,
    });
    directory.value = path;
}
function selectRepository(key: string) {
    void run(async (signal) => {
        reset();
        repository.value = key;
        snapshot.value = await request<Snapshot>('/api/v1/git-repositories/' + encodeURIComponent(key) + '/snapshots', {
            method: 'POST',
            signal,
        });
        await browse('', signal);
    });
}
function preview() {
    void run(async (signal) => {
        manifest.value = await request<Entry[]>(snapshotPath.value + '/manifest:preview', {
            method: 'POST',
            body: { paths: selection.value },
            signal,
        });
        if (!manifest.value.length) error.value = '所选目录没有可导入的 Markdown 文件';
    });
}
async function refresh(signal: AbortSignal, managed = true) {
    const id = batchId.value;
    const version = ++refreshVersion;
    const result = await request<Detail>(endpoint.value + '/' + id, { signal });
    if (!signal.aborted && version === refreshVersion && id === batchId.value && (managed || !busy.value)) {
        detail.value = result;
    }
    return result;
}
function showBatch(id: string) {
    void run(async (signal) => {
        reset();
        batchId.value = id;
        await refresh(signal);
    });
}
function create() {
    void run(async (signal) => {
        createRequestId.value ||= Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) =>
            byte.toString(16).padStart(2, '0'),
        ).join('');
        const result = await request<Detail>(endpoint.value, {
            method: 'POST',
            body: {
                requestId: createRequestId.value,
                snapshotId: snapshot.value?.snapshotId,
                paths: manifest.value.map(({ path }) => path),
            },
            signal,
        });
        detail.value = result;
        batchId.value = result.batch.id;
        recent.value = [result.batch, ...recent.value.filter(({ id }) => id !== result.batch.id)].slice(0, 20);
        await submitPending(signal);
    });
}
async function submitPending(signal: AbortSignal) {
    const current = await refresh(signal);
    const url = endpoint.value + '/' + current.batch.id;
    await submitGitItems(
        current.items.filter(({ status }) => status === 'PENDING'),
        signal,
        async (item) => {
            detail.value = await request<Detail>(url + '/items/' + item.id + ':submit', {
                method: 'POST',
                body: { revision: item.revision },
                signal,
            });
            emit('changed');
        },
        async (id) => {
            const receipt = (await refresh(signal)).items.find((item) => item.id === id);
            emit('changed');
            return receipt;
        },
        (failure) => !(failure instanceof ApiError) || ![401, 403].includes(failure.status ?? 0),
    );
}
const tasks = computed(() => {
    if (!open.value || busy.value) return [];
    return [
        ...new Map(
            detail.value?.items.flatMap(({ task, documentStatus }) =>
                task && documentStatus !== 'DELETED' ? [[task.importTaskId, task] as const] : [],
            ),
        ).values(),
    ];
});
const { pollError, resumePolling } = useTaskPolling(tasks, () => {
    const { signal } = session;
    if (open.value && !busy.value)
        void refresh(signal, false).then(
            () => {
                if (!signal.aborted) emit('changed');
            },
            (failure) => {
                if (!signal.aborted) error.value = errorMessage(failure);
            },
        );
});
function retry(task: Task) {
    void run(async (signal) => {
        try {
            await request(taskPath(task.importTaskId) + ':retry', {
                method: 'POST',
                signal,
            });
        } finally {
            if (!signal.aborted) {
                await refresh(signal);
                emit('changed');
            }
        }
    });
}
</script>

<template>
    <el-dialog v-model="open" title="从本地 Git 导入" width="min(880px, 95vw)" :before-close="closeDialog">
        <div class="form">
            <div class="toolbar">
                <el-select
                    :model-value="batchId"
                    placeholder="最近批次"
                    aria-label="最近批次"
                    :disabled="busy"
                    style="width: 340px"
                    @change="showBatch"
                >
                    <el-option
                        v-if="detail && !recent.some(({ id }) => id === batchId)"
                        :value="batchId"
                        :label="detail.batch.repositoryKey + ' · ' + dateLabel(Date.parse(detail.batch.createdAt))"
                    />
                    <el-option
                        v-for="batch in recent"
                        :key="batch.id"
                        :value="batch.id"
                        :label="
                            batch.repositoryKey + ' · ' + batch.branch + ' · ' + dateLabel(Date.parse(batch.createdAt))
                        "
                    />
                </el-select>
                <el-button :disabled="busy" @click="reset">新建批次</el-button>
            </div>

            <template v-if="batchId">
                <template v-if="detail">
                    <div>
                        <strong>{{ detail.batch.repositoryKey }} · {{ detail.batch.branch }}</strong>
                        <div class="muted git-path">
                            <code>{{ detail.batch.commitSha }}</code>
                        </div>
                    </div>
                    <div class="git-progress">
                        <div>
                            文件提交 {{ detail.submitted }} / {{ detail.items.length }} · 失败
                            {{ detail.submissionFailed }}
                        </div>
                        <el-progress :percentage="Math.round((100 * detail.submitted) / detail.items.length)" />
                        <div>
                            新建索引已发布 {{ detail.published }} / {{ detail.indexing }} · 失败
                            {{ detail.indexFailed }}
                        </div>
                        <el-progress
                            v-if="detail.indexing"
                            :percentage="Math.round((100 * detail.published) / detail.indexing)"
                        />
                    </div>
                    <el-table :data="detail.items" max-height="390" row-key="id">
                        <el-table-column prop="path" label="路径" min-width="220" />
                        <el-table-column label="提交结果" min-width="170">
                            <template #default="{ row }">
                                <el-tag
                                    :type="
                                        row.failureReason
                                            ? 'danger'
                                            : row.status === 'SOURCE_CHANGED'
                                              ? 'warning'
                                              : 'info'
                                    "
                                >
                                    {{ row.failureReason ? '提交失败' : receipts[row.status as Item['status']] }}
                                </el-tag>
                                <div v-if="row.failureReason" class="error">
                                    {{ row.failureReason }}
                                </div>
                            </template>
                        </el-table-column>
                        <el-table-column label="文档和索引" min-width="180">
                            <template #default="{ row }">
                                <div v-if="row.documentStatus">
                                    {{ availability[row.documentStatus as keyof typeof availability] }}
                                </div>
                                <template v-if="row.task">
                                    <span class="muted">{{ statusLabels[row.task.status as Task['status']] }}</span>
                                    <div v-if="failureLabel(row.task)" class="error">
                                        {{ failureLabel(row.task) }}
                                    </div>
                                    <el-button
                                        v-if="row.task.status === 'FAILED' && row.documentStatus !== 'DELETED'"
                                        link
                                        type="primary"
                                        :disabled="busy"
                                        @click="retry(row.task)"
                                        >重试索引</el-button
                                    >
                                </template>
                            </template>
                        </el-table-column>
                    </el-table>
                    <div class="toolbar">
                        <el-button
                            type="primary"
                            :loading="busy"
                            :disabled="!detail.items.some(({ status }) => status === 'PENDING')"
                            @click="run(submitPending)"
                            >继续提交</el-button
                        >
                        <el-button :disabled="busy" @click="resumePolling">刷新回执</el-button>
                    </div>
                </template>
                <el-button v-else :disabled="busy" @click="showBatch(batchId)">重新加载批次</el-button>
            </template>

            <template v-else>
                <el-select
                    :model-value="repository"
                    placeholder="选择本地仓库"
                    no-data-text="暂无可选的本地仓库"
                    aria-label="选择本地仓库"
                    :disabled="busy || !!createRequestId"
                    @change="selectRepository"
                >
                    <el-option
                        v-for="repo in repositories"
                        :key="repo.repositoryKey"
                        :value="repo.repositoryKey"
                        :label="repo.name"
                    />
                </el-select>
                <template v-if="snapshot">
                    <div class="muted git-path">
                        {{ snapshot.branch }} · <code>{{ snapshot.commitSha }}</code>
                    </div>
                    <template v-if="!manifest.length">
                        <el-breadcrumb separator="/">
                            <el-breadcrumb-item>
                                <el-button link :disabled="busy" @click="run((signal) => browse('', signal))"
                                    >仓库根目录</el-button
                                >
                            </el-breadcrumb-item>
                            <el-breadcrumb-item v-for="(part, index) in crumbs" :key="index">
                                <el-button
                                    link
                                    :disabled="busy"
                                    @click="run((signal) => browse(crumbs.slice(0, index + 1).join('/'), signal))"
                                >
                                    {{ part }}
                                </el-button>
                            </el-breadcrumb-item>
                        </el-breadcrumb>
                        <el-checkbox-group v-model="selection" :disabled="busy">
                            <div class="git-entries">
                                <div v-if="!directory && entries.length" class="git-entry">
                                    <el-checkbox value="">递归选择整个仓库</el-checkbox>
                                </div>
                                <div v-for="entry in entries" :key="entry.path" class="git-entry">
                                    <el-checkbox
                                        :value="entry.path"
                                        :aria-label="(entry.directory ? '递归选择 ' : '选择 ') + entry.path"
                                    />
                                    <el-button
                                        v-if="entry.directory"
                                        class="git-directory"
                                        link
                                        type="primary"
                                        :disabled="busy"
                                        @click="run((signal) => browse(entry.path, signal))"
                                    >
                                        <Folder :size="17" aria-hidden="true" />
                                        <span>{{ entry.path.split('/').at(-1) }}/</span>
                                    </el-button>
                                    <span v-else class="git-file">
                                        <FileText :size="17" aria-hidden="true" />
                                        <span>{{ entry.path.split('/').at(-1) }}</span>
                                    </span>
                                </div>
                                <p v-if="!entries.length" class="muted">此目录没有 Markdown 文件或子目录</p>
                            </div>
                        </el-checkbox-group>
                        <div class="toolbar">
                            <el-button :disabled="busy || !selection.length" @click="selection = []"
                                >清空选择</el-button
                            >
                            <el-button type="primary" :loading="busy" :disabled="!selection.length" @click="preview">
                                预览清单（{{ selection.length }} 项选择）
                            </el-button>
                        </div>
                    </template>
                    <template v-else>
                        <div class="muted">确认清单 {{ manifest.length }} / 30 个 Markdown 文件</div>
                        <el-table :data="manifest" max-height="360" row-key="path">
                            <el-table-column prop="path" label="完整相对路径" />
                            <el-table-column label="操作" width="85">
                                <template #default="{ $index }">
                                    <el-button
                                        link
                                        type="danger"
                                        :disabled="busy || !!createRequestId"
                                        @click="manifest.splice($index, 1)"
                                    >
                                        移除
                                    </el-button>
                                </template>
                            </el-table-column>
                        </el-table>
                        <div class="toolbar">
                            <el-button :disabled="busy || !!createRequestId" @click="manifest = []">返回选择</el-button>
                            <el-button type="primary" :loading="busy" @click="create">
                                {{ createRequestId ? '找回或确认批次' : '确认并提交' }}
                            </el-button>
                        </div>
                    </template>
                </template>
            </template>
            <div v-if="error || pollError" class="error" role="alert">
                {{ error || pollError }}
            </div>
        </div>
    </el-dialog>
</template>

<style scoped>
.git-path {
    overflow-wrap: anywhere;
}
.git-progress {
    display: grid;
    gap: 6px;
}
.git-entries {
    max-height: 300px;
    overflow: auto;
    border-top: 1px solid var(--el-border-color-light);
}
.git-entry {
    display: flex;
    align-items: center;
    gap: 10px;
    min-height: 42px;
    padding: 4px 10px;
    border-bottom: 1px solid var(--el-border-color-light);
}
.git-entry :deep(.el-checkbox) {
    margin-right: 0;
    flex: none;
    --el-checkbox-input-border: 1px solid #71839e;
    --el-checkbox-input-width: 16px;
    --el-checkbox-input-height: 16px;
}
.git-directory > :deep(span),
.git-file {
    display: inline-flex;
    align-items: center;
    gap: 7px;
}
.git-directory,
.git-file {
    min-width: 0;
    text-align: left;
    white-space: normal;
    overflow-wrap: anywhere;
}
.git-entry svg {
    flex: none;
}
</style>
