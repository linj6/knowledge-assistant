<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { request } from '../../http';
import { useTraining, type Plan, type Module, type Point } from '../../training';
import TrainingStatus from './TrainingStatus.vue';
import TrainingDetails from './TrainingDetails.vue';
import './training.css';
const draft = ref<Plan>();
const adjustment = ref('');
const changed = ref(false);
const decisions = ref<Record<string, string>>({});
const trace = ref('');
const identity = ref('');
const editing = ref(false);
const conflict = ref(false);
const latest = ref<{ version: number; draftRevision: string }>();
const { workspace, error, busy, uncertain, refresh, submit, recover, resend, router } = useTraining(
    async (path, w, signal) => {
        if (!w.state.pendingPlanVersion) {
            draft.value = undefined;
            identity.value = '';
            if (w.state.rejectionRequestId)
                latest.value = (
                    await request<{ version: number; draftRevision: string }[]>(path + '/plans', { signal })
                )[0];
            return;
        }
        const next = await request<Plan>(path + '/plans/' + w.state.pendingPlanVersion, { signal });
        if (signal.aborted) return;
        const key = path + '/' + next.version + '/' + next.draftRevision;
        if (key === identity.value) return;
        if (changed.value && identity.value) {
            conflict.value = true;
            return;
        }
        draft.value = next;
        identity.value = key;
        decisions.value = {};
        editing.value = false;
        conflict.value = false;
    },
);
watch(
    () => workspace.value?.task.id,
    (id) => {
        if (!id) {
            draft.value = undefined;
            changed.value = false;
            identity.value = '';
            conflict.value = false;
            trace.value = '';
            latest.value = undefined;
        }
    },
);
const state = computed(() => workspace.value?.state);
const can = (action: string) =>
    !!state.value?.availableActions.includes(action) && !busy.value && !uncertain.value && !conflict.value;
const resolved = computed(() => draft.value?.identityReview.every((item) => decisions.value[item.candidateKey]));
function addPoint(module: Module) {
    module.points.push({
        id: '',
        pointKey: '',
        title: '',
        objective: '',
        recommendedDifficulty: 'D1',
        isKeyPoint: false,
        masteryLevel: 'UNASSESSED',
        trainingStatus: 'NOT_STARTED',
    });
    changed.value = true;
}
function addModule() {
    if (!draft.value) return;
    const module: Module = {
        id: '',
        moduleKey: '',
        title: '',
        description: '',
        priority: 'MEDIUM',
        targetDepth: 'CONCEPT',
        points: [],
    };
    addPoint(module);
    draft.value.modules.push(module);
}
function move<T>(items: T[], index: number, offset: number) {
    const moved = items.splice(index, 1)[0];
    items.splice(index + offset, 0, moved);
    changed.value = true;
}
function pointData(point: Point) {
    return {
        title: point.title,
        objective: point.objective,
        isKeyPoint: point.isKeyPoint,
        recommendedDifficulty: point.recommendedDifficulty,
        existingPointKey: point.pointKey || null,
    };
}
async function save() {
    const plan = draft.value;
    if (!plan) return;
    const candidate = {
        schemaVersion: 2,
        objective: plan.objective,
        modules: plan.modules.map((m) => ({
            title: m.title,
            description: m.description,
            priority: m.priority,
            targetDepth: m.targetDepth,
            existingModuleKey: m.moduleKey || null,
            points: m.points.map(pointData),
        })),
    };
    const result = await submit('/plans/' + plan.version, { candidate, draftRevision: plan.draftRevision }, 'PUT');
    if (result) {
        changed.value = false;
        editing.value = false;
        await refresh();
    }
}
async function confirm() {
    const plan = draft.value;
    if (!plan) return;
    const identityDecisions = plan.identityReview.map((item) => ({
        kind: item.kind,
        candidateKey: item.candidateKey,
        continuedKey: decisions.value[item.candidateKey] === 'new' ? null : decisions.value[item.candidateKey],
    }));
    const result = await submit('/plans/' + plan.version + '/confirm', {
        activePlanVersion: workspace.value?.task.activePlanVersion,
        draftRevision: plan.draftRevision,
        identityDecisions,
    });
    if (result) await router.replace('/training/' + result.taskId);
}
async function adjust() {
    const active = workspace.value?.task.activePlanVersion;
    const base = draft.value ?? latest.value;
    const fields = active
        ? { activePlanVersion: active, adjustment: adjustment.value || null }
        : base
          ? {
                planVersion: base.version,
                draftRevision: base.draftRevision,
                rejectionRequestId: state.value?.rejectionRequestId,
                adjustment: draft.value ? adjustment.value || null : null,
            }
          : {};
    if (await submit('/plans/adjust', fields)) adjustment.value = '';
}
function origin(key: string) {
    const previous = draft.value?.identityOrigins.find((item) => item.key === key);
    return previous ? previous.title + ' · ' + previous.objective : key;
}
</script>
<template>
    <main class="training">
        <header>
            <h1>学习计划</h1>
            <RouterLink to="/training">任务列表</RouterLink>
        </header>
        <p v-if="!workspace">{{ error || '正在加载计划…' }}</p>
        <template v-else>
            <h2>{{ workspace.task.topic }}</h2>
            <TrainingStatus
                :state="workspace.state"
                :busy="busy"
                :error="error"
                :uncertain="!!uncertain"
                @refresh="refresh()"
                @recover="recover"
                @resend="resend"
                @trace="trace = $event"
                @cancel="submit('/executions/' + state?.activeExecution?.id + '/cancel', {}, 'POST', false)"
            />
            <div class="training-actions">
                <RouterLink v-if="workspace.task.activePlanVersion" :to="'/training/' + workspace.task.id"
                    >返回工作台</RouterLink
                >
                <el-button v-if="can('CANCEL_TASK')" @click="submit('/cancel', {}, 'POST', false)">取消任务</el-button>
            </div>
            <p v-if="conflict" class="error">
                计划已变更，当前编辑未保存。<el-button
                    @click="
                        changed = false;
                        identity = '';
                        refresh();
                    "
                    >重新加载</el-button
                >
            </p>
            <section v-if="draft" class="surface training-stack">
                <header>
                    <h2>候选计划 v{{ draft.version }} · 修订 {{ draft.draftRevision }}</h2>
                    <el-button v-if="!editing" :disabled="!can('EDIT_PLAN')" @click="editing = true"
                        >编辑计划</el-button
                    >
                </header>
                <p v-if="draft.changeReason">{{ draft.changeReason }}</p>
                <section v-if="!editing && draft.changes?.length">
                    <h3>相对生效计划的变更</h3>
                    <p v-for="(change, index) in draft.changes" :key="index">
                        {{ change.title }} · {{ change.changes.join('、') }}
                    </p>
                </section>
                <el-input v-if="editing" v-model="draft.objective" @input="changed = true" />
                <p v-else>{{ draft.objective }}</p>
                <section
                    v-for="(module, i) in draft.modules"
                    :key="module.id || i"
                    class="training-stack training-block"
                >
                    <template v-if="editing">
                        <div class="training-bar">
                            <el-input v-model="module.title" placeholder="模块名称" @input="changed = true" />
                            <el-button :disabled="i === 0" @click="move(draft.modules, i, -1)">上移</el-button>
                            <el-button
                                @click="
                                    draft.modules.splice(i, 1);
                                    changed = true;
                                "
                                >删除模块</el-button
                            >
                        </div>
                        <el-input v-model="module.description" placeholder="模块说明" @input="changed = true" />
                        <div class="training-bar">
                            <el-select v-model="module.priority" aria-label="优先级" @change="changed = true">
                                <el-option
                                    v-for="value in ['HIGH', 'MEDIUM', 'LOW']"
                                    :key="value"
                                    :value="value"
                                    :label="({ HIGH: '高', MEDIUM: '中', LOW: '低' } as Record<string, string>)[value]"
                                />
                            </el-select>
                            <el-select v-model="module.targetDepth" aria-label="目标深度" @change="changed = true">
                                <el-option
                                    v-for="value in ['CONCEPT', 'MECHANISM', 'APPLICATION', 'SYNTHESIS']"
                                    :key="value"
                                    :value="value"
                                    :label="
                                        (
                                            {
                                                CONCEPT: '概念',
                                                MECHANISM: '机制',
                                                APPLICATION: '应用',
                                                SYNTHESIS: '综合',
                                            } as Record<string, string>
                                        )[value]
                                    "
                                />
                            </el-select>
                        </div>
                    </template>
                    <template v-else
                        ><h3>{{ module.title }}</h3>
                        <p>{{ module.description }}</p></template
                    >
                    <div v-for="(point, j) in module.points" :key="point.id || j" class="training-card">
                        <template v-if="editing">
                            <div class="training-bar">
                                <el-input v-model="point.title" placeholder="知识点" @input="changed = true" />
                                <el-select v-model="point.recommendedDifficulty" @change="changed = true"
                                    ><el-option v-for="d in ['D1', 'D2', 'D3', 'D4']" :key="d" :value="d"
                                /></el-select>
                                <el-button :disabled="j === 0" @click="move(module.points, j, -1)">上移</el-button>
                                <el-button
                                    @click="
                                        module.points.splice(j, 1);
                                        changed = true;
                                    "
                                    >删除</el-button
                                >
                            </div>
                            <el-input v-model="point.objective" placeholder="考察目标" @input="changed = true" />
                            <label
                                ><input
                                    v-model="point.isKeyPoint"
                                    type="checkbox"
                                    @change="changed = true"
                                />重点知识点</label
                            >
                        </template>
                        <template v-else>
                            <h3>
                                {{ point.title }} · {{ point.recommendedDifficulty }}
                                {{ point.isKeyPoint ? '重点' : '' }}
                            </h3>
                            <p>{{ point.objective }}</p>
                        </template>
                    </div>
                    <el-button v-if="editing" @click="addPoint(module)">添加知识点</el-button>
                </section>
                <div v-if="editing" class="training-actions">
                    <el-button @click="addModule">添加模块</el-button>
                    <el-button type="primary" :disabled="!can('EDIT_PLAN')" @click="save">保存修改</el-button>
                    <el-button
                        @click="
                            changed = false;
                            identity = '';
                            refresh();
                        "
                        >放弃编辑</el-button
                    >
                </div>
                <template v-else>
                    <p v-if="draft.identityRequiresRebuild" class="error">旧草稿身份无法确定，请重新编辑或生成。</p>
                    <div v-for="item in draft.identityReview" :key="item.candidateKey">
                        <p>
                            {{ item.kind === 'MODULE' ? '模块' : '知识点' }} ·
                            {{
                                draft.modules
                                    .flatMap((m) => [m, ...m.points])
                                    .find((p) => ('pointKey' in p ? p.pointKey : p.moduleKey) === item.candidateKey)
                                    ?.title
                            }}
                        </p>
                        <el-select v-model="decisions[item.candidateKey]" placeholder="选择身份">
                            <el-option label="作为新内容" value="new" />
                            <el-option
                                v-for="key in item.possibleContinuations"
                                :key="key"
                                :value="key"
                                :label="'延续 ' + origin(key)"
                            />
                        </el-select>
                    </div>
                    <div class="training-actions">
                        <el-button
                            type="primary"
                            :disabled="!can('CONFIRM_PLAN') || !resolved || draft.identityRequiresRebuild"
                            @click="confirm"
                            >确认计划</el-button
                        >
                        <el-button
                            :disabled="!can('REJECT_PLAN')"
                            @click="
                                submit('/plans/' + draft.version + '/reject', { draftRevision: draft.draftRevision })
                            "
                            >拒绝候选</el-button
                        >
                    </div>
                </template>
            </section>
            <section v-if="can('ADJUST_PLAN') && !editing" class="surface training-stack">
                <el-input
                    v-if="draft || workspace.activePlan"
                    v-model="adjustment"
                    maxlength="2000"
                    placeholder="调整要求（可选）"
                />
                <el-button @click="adjust">{{ workspace.activePlan ? '生成调整方案' : '重新生成计划' }}</el-button>
            </section>
            <TrainingDetails v-if="trace" :task-id="workspace.task.id" :trace-id="trace" @close="trace = ''" />
        </template>
    </main>
</template>
