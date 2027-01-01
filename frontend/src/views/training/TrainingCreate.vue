<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ApiError, errorMessage, request } from '../../http';
import { librariesPath, useRead, type Library } from '../../management';
import { tasks, type Task, type Receipt } from '../../training';
import './training.css';

const route = useRoute();
const router = useRouter();
const source = ref('GENERAL');
const topic = ref('');
const goal = ref('');
const requirements = ref('');
const base = ref('');
const level = ref('AUTO');
const difficulty = ref('');
const busy = ref(false);
const error = ref('');
const controller = new AbortController();
onBeforeUnmount(() => controller.abort());
const original = useRead<Task>(
    computed(() => (route.query.reuse ? tasks + '/' + encodeURIComponent(String(route.query.reuse)) : '')),
);
const libraries = useRead<Library[]>(computed(() => (source.value === 'LOCAL' ? librariesPath : '')));
const pending = ref<Record<string, unknown>>();
async function create() {
    if (busy.value) return;
    const previous = original.data.value;
    if (route.query.reuse && !previous?.reusable) return;
    if (!pending.value)
        pending.value = {
            clientRequestId: crypto.randomUUID(),
            ...(previous
                ? {
                      reuse: {
                          taskId: previous.id,
                          planVersion: previous.activePlanVersion,
                          stateVersion: previous.stateVersion,
                      },
                  }
                : {
                      topic: topic.value,
                      trainingGoal: goal.value || null,
                      supplementalRequirements: requirements.value || null,
                      sourceMode: source.value,
                      knowledgeBaseId: source.value === 'LOCAL' ? base.value : null,
                      initialKnowledgeLevel: level.value,
                      initialDifficulty: difficulty.value || null,
                  }),
        };
    busy.value = true;
    error.value = '';
    try {
        const result = await request<Receipt>(tasks, {
            method: 'POST',
            body: pending.value,
            signal: controller.signal,
        });
        if (controller.signal.aborted) return;
        await router.replace('/training/' + result.taskId + '/plan');
    } catch (ex) {
        if (controller.signal.aborted) return;
        error.value = errorMessage(ex);
        if (ex instanceof ApiError && !['network', 'protocol'].includes(ex.kind) && (ex.status ?? 0) < 500)
            pending.value = undefined;
    } finally {
        busy.value = false;
    }
}
</script>
<template>
    <main class="training">
        <header>
            <h1>{{ route.query.reuse ? '复用计划' : '新建训练' }}</h1>
            <RouterLink to="/training">返回列表</RouterLink>
        </header>
        <form class="surface training-form" @submit.prevent="create">
            <template v-if="route.query.reuse">
                <p v-if="original.data.value">
                    {{ original.data.value.topic }} · 计划 v{{ original.data.value.activePlanVersion }}
                </p>
                <p v-if="original.data.value?.reusable">新任务将从独立草稿开始，重新确认计划后出题。</p>
                <p v-else-if="original.data.value">当前计划不可复用。</p>
            </template>
            <template v-else>
                <label
                    >训练主题<el-input
                        v-model="topic"
                        maxlength="200"
                        :disabled="!!pending"
                        placeholder="例如 MySQL 事务与锁机制"
                /></label>
                <label>训练目标（可选）<el-input v-model="goal" maxlength="1000" :disabled="!!pending" /></label>
                <label
                    >知识来源<el-select v-model="source" :disabled="!!pending">
                        <el-option label="通用知识" value="GENERAL" /><el-option
                            label="本地知识库"
                            value="LOCAL"
                        /> </el-select
                ></label>
                <label v-if="source === 'LOCAL'"
                    >知识库<el-select v-model="base" :disabled="!!pending">
                        <el-option
                            v-for="item in libraries.data.value"
                            :key="item.id"
                            :label="item.name"
                            :value="item.id"
                        /> </el-select
                ></label>
                <label
                    >初始知识水平<el-select v-model="level" :disabled="!!pending">
                        <el-option
                            v-for="(name, key) in {
                                AUTO: '自动',
                                BEGINNER: '入门',
                                INTERMEDIATE: '中级',
                                ADVANCED: '高级',
                            }"
                            :key="key"
                            :label="name"
                            :value="key"
                        /> </el-select
                ></label>
                <label
                    >初始难度<el-select v-model="difficulty" :disabled="!!pending" placeholder="自适应" clearable>
                        <el-option v-for="d in ['D1', 'D2', 'D3', 'D4']" :key="d" :label="d" :value="d" /> </el-select
                ></label>
                <label
                    >补充要求（可选）<el-input
                        v-model="requirements"
                        type="textarea"
                        maxlength="2000"
                        :disabled="!!pending"
                /></label>
            </template>
            <p class="muted">训练会按配置将必要的回答、相关资料及已启用的记忆发送给模型处理。</p>
            <p class="error" role="alert" v-if="error || original.error.value || libraries.error.value">
                {{ error || original.error.value || libraries.error.value }}
            </p>
            <el-button
                native-type="submit"
                type="primary"
                :loading="busy"
                :disabled="
                    route.query.reuse ? !original.data.value?.reusable : !topic.trim() || (source === 'LOCAL' && !base)
                "
                >{{ pending ? '重试原请求' : '创建任务' }}</el-button
            >
        </form>
    </main>
</template>
