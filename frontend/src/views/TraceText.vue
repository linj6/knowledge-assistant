<script setup lang="ts">
import { copy } from '../feedback';
import type { TraceText } from '../trace';

defineProps<{ label: string; snapshot: TraceText }>();
</script>

<template>
    <details class="trace-text">
        <summary>
            {{ label }}
            <span v-if="snapshot.value.includes('[REDACTED]')" class="pill">已脱敏</span>
            <span v-if="snapshot.truncated" class="pill">已截断</span>
        </summary>
        <div class="surface evidence">
            <el-button v-if="snapshot.value" text @click="copy(snapshot.value)">复制快照</el-button>
            <pre v-if="snapshot.value">{{ snapshot.value }}</pre>
            <p v-else class="muted">{{ snapshot.truncated ? '快照预算已用尽。' : '空文本。' }}</p>
        </div>
    </details>
</template>

<style scoped>
.trace-text {
    margin-block: 8px;
}
</style>
