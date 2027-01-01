<script setup lang="ts">
import { ref } from 'vue';
import { label, type Event } from '../../training';
import Markdown from '../../Markdown.vue';
defineProps<{ items: Event[]; busy: boolean; canReview: boolean }>();
const emit = defineEmits<{
    challenge: [event: Event, text: string];
    review: [id: string];
    source: [event: Event, citation: string];
    trace: [id: string];
}>();
const target = ref<Event>();
const reason = ref('');
</script>
<template>
    <article v-for="event in items" :key="event.id" class="training-card" :class="{ answer: event.type === 'ANSWER' }">
        <h3>
            {{ label(event.type) }} · {{ label(event.actualSourceMode) }}
            <span v-if="event.revisionId">{{ event.effective ? '有效评价' : '无效或已替代' }}</span>
        </h3>
        <template v-if="event.evaluation">
            <p v-if="event.evaluation.correctionReason">纠正原因 · {{ event.evaluation.correctionReason }}</p>
            <p v-if="event.evaluation.mastery?.reason">
                {{ label(event.evaluation.mastery.previousLevel) }} →
                {{ label(event.evaluation.mastery.appliedLevel) }} · {{ event.evaluation.mastery.reason }}
            </p>
            <p>
                {{ label(event.evaluation.result) }} · {{ label(event.evaluation.qualification) }} ·
                {{ event.evaluation.independentPositiveEvidence ? '独立正向证据' : '无独立正向证据' }}
            </p>
            <p v-if="event.evaluation.assessment.correctPoints.length">
                正确要点 · {{ event.evaluation.assessment.correctPoints.join('、') }}
            </p>
            <p v-for="item in event.evaluation.assessment.incorrectPoints" :key="item.userClaim">
                错误 · {{ item.userClaim }} → {{ item.correction }}
            </p>
            <p v-if="event.evaluation.assessment.missingPoints.length">
                遗漏 · {{ event.evaluation.assessment.missingPoints.join('、') }}
            </p>
        </template>
        <Markdown
            v-if="event.content"
            training
            :text="event.content"
            :citation-ids="event.citationIds"
            @citation="emit('source', event, $event)"
        />
        <p v-else-if="event.type === 'QUESTION' || event.type === 'ASSESSMENT'" class="muted">正文不可用</p>
        <div class="training-actions">
            <el-button v-for="cite in event.citationIds" :key="cite" @click="emit('source', event, cite)">{{
                cite
            }}</el-button>
            <el-button v-if="event.executionId" @click="emit('trace', event.executionId)">执行详情</el-button>
            <el-button
                v-if="event.challengeable && canReview"
                :disabled="busy"
                @click="
                    target = event;
                    reason = '';
                "
                >质疑评价</el-button
            >
            <el-button
                v-if="event.reviewReceiptId && event.reviewStatus === 'PENDING_REVIEW' && event.effective && canReview"
                :disabled="busy"
                @click="emit('review', event.reviewReceiptId)"
                >发起复核</el-button
            >
            <small v-if="event.reviewStatus">{{ label(event.reviewStatus) }}</small>
        </div>
    </article>
    <el-dialog :model-value="!!target" title="质疑历史评价" @close="target = undefined">
        <el-input v-model="reason" type="textarea" maxlength="8000" placeholder="说明原题或评价中需要复核的内容" />
        <template #footer>
            <el-button
                :disabled="busy || !reason.trim()"
                type="primary"
                @click="
                    target && emit('challenge', target, reason);
                    target = undefined;
                "
                >提交质疑</el-button
            >
        </template>
    </el-dialog>
</template>
