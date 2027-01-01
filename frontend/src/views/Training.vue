<script setup lang="ts">
import { computed, ref, onBeforeUnmount } from 'vue';
import { useRouter } from 'vue-router';
import { useRead } from '../management';
import { request, errorMessage } from '../http';
import { confirmDelete } from '../feedback';
import { tasks, label, percent, routeFor, type Task } from '../training';
import './training/training.css';

const router = useRouter();
const keyword = ref('');
const status = ref('');
const source = ref('');
const page = ref(1);
const busy = ref(false);
const error = ref('');
const controller = new AbortController();
onBeforeUnmount(() => controller.abort());
const history = useRead<{ items: Task[]; total: number }>(
    computed(() => {
        const query = new URLSearchParams({ page: String(page.value) });
        if (keyword.value.trim()) query.set('keyword', keyword.value.trim());
        if (status.value) query.set('status', status.value);
        if (source.value) query.set('sourceMode', source.value);
        return tasks + '?' + query;
    }),
);
async function remove(task: Task) {
    if (busy.value || !(await confirmDelete(task.topic, '训练记录和报告将一并删除。'))) return;
    busy.value = true;
    error.value = '';
    try {
        await request(tasks + '/' + task.id + '?expectedStateVersion=' + task.stateVersion, {
            method: 'DELETE',
            signal: controller.signal,
        });
        if (page.value > 1 && history.data.value?.items.length === 1) page.value--;
        else history.reload();
    } catch (ex) {
        error.value = errorMessage(ex);
        history.reload();
    } finally {
        busy.value = false;
    }
}
</script>
<template>
    <main class="training">
        <header>
            <h1>知识训练</h1>
            <el-button type="primary" @click="router.push('/training/new')">新建训练</el-button>
        </header>
        <div class="training-bar">
            <el-input v-model="keyword" clearable placeholder="搜索训练主题" maxlength="200" @input="page = 1" />
            <el-select v-model="status" clearable placeholder="全部状态" @change="page = 1">
                <el-option
                    v-for="s in [
                        'PLANNING',
                        'PLAN_REVIEW',
                        'TRAINING',
                        'PAUSED',
                        'FINISHING',
                        'COMPLETED',
                        'CANCELLED',
                    ]"
                    :key="s"
                    :value="s"
                    :label="label(s)"
                />
            </el-select>
            <el-select v-model="source" clearable placeholder="全部来源" @change="page = 1">
                <el-option v-for="s in ['GENERAL', 'LOCAL']" :key="s" :value="s" :label="label(s)" />
            </el-select>
            <el-button @click="history.reload">刷新</el-button>
        </div>
        <p v-if="error || history.error.value" class="error" role="alert">{{ error || history.error.value }}</p>
        <p v-if="history.loading.value" class="muted">正在加载训练任务…</p>
        <p v-else-if="!history.data.value?.items.length && !history.error.value" class="muted">
            暂无符合条件的训练任务
        </p>
        <article v-for="task in history.data.value?.items" :key="task.id" class="surface training-row">
            <div>
                <h2>
                    <RouterLink :to="routeFor(task)">{{ task.topic }}</RouterLink>
                </h2>
                <p class="muted">
                    {{ label(task.sourceMode) }} {{ task.knowledgeBaseName }} · {{ label(task.status) }} ·
                    {{ new Date(task.updatedAt).toLocaleString() }}
                </p>
                <p v-if="task.currentPoint">{{ task.currentModule }} / {{ task.currentPoint }}</p>
                <p v-if="task.statistics">
                    处理进度 {{ percent(task.statistics.topic.progress) }} · 目标达成
                    {{ percent(task.statistics.topic.attainment) }}
                </p>
            </div>
            <div class="training-actions">
                <el-button @click="router.push(routeFor(task))">{{
                    task.status === 'COMPLETED' ? '查看报告' : '查看任务'
                }}</el-button>
                <el-button
                    v-if="task.reusable"
                    @click="router.push({ path: '/training/new', query: { reuse: task.id } })"
                    >复用计划</el-button
                >
                <el-button v-if="task.deletable" type="danger" plain :disabled="busy" @click="remove(task)"
                    >删除</el-button
                >
            </div>
        </article>
        <el-pagination
            v-if="history.data.value && history.data.value.total > 20"
            v-model:current-page="page"
            :page-size="20"
            :total="history.data.value.total"
            layout="prev, pager, next"
        />
    </main>
</template>
