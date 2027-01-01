<script setup lang="ts">
import { computed } from 'vue';
import { label, type State } from '../../training';
const props = defineProps<{ state: State; busy: boolean; error: string; uncertain: boolean }>();
const emit = defineEmits<{ refresh: []; recover: [action: string]; cancel: []; resend: []; trace: [id: string] }>();
const run = computed(() => props.state.activeExecution ?? props.state.latestExecution);
</script>
<template>
    <div class="training-stack">
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="!state.sourceAvailable" class="error">训练资料不可访问，受限内容已隐藏。</p>
        <p v-if="!state.dynamicEnabled && state.taskStatus === 'TRAINING'" class="muted">当前环境未启用动态训练。</p>
        <div v-if="run" class="training-actions">
            <span>{{ label(run.currentStep) }} · {{ label(run.status) }}</span>
            <span v-if="run.errorCode" class="error">{{ label(run.errorCode) }}</span>
            <el-button
                v-if="state.availableActions.includes('CANCEL_EXECUTION')"
                :disabled="busy || uncertain"
                @click="emit('cancel')"
                >取消执行</el-button
            >
            <el-button
                v-for="action in run.recoveryActions"
                :key="action"
                :disabled="busy || uncertain"
                @click="emit('recover', action)"
                >{{ label(action) }}</el-button
            >
            <el-button @click="emit('trace', run.id)">执行详情</el-button>
        </div>
        <div v-if="uncertain" class="training-actions">
            <span>提交结果未确认</span><el-button :disabled="busy" @click="emit('resend')">重发原请求</el-button>
        </div>
        <el-button v-if="error && !busy" @click="emit('refresh')">重新加载</el-button>
    </div>
</template>
