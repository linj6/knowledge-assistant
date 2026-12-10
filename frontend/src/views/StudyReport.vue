<script setup lang="ts">
import { computed } from 'vue';
import Markdown from '../Markdown.vue';
import type { StudyReport } from '../study';

const props = defineProps<{ report: StudyReport; titles?: string[] }>();
const emit = defineEmits<{ evidence: [id: string] }>();
function citationLabel(id: string) {
    const source = props.report.sources?.find((item) => item.evidenceId === id);
    return '[' + id + '] ' + (source?.source === 'WEB' ? '网页快照' : '知识库');
}

const legacySections = computed(() =>
    Array.isArray(props.report.sections)
        ? props.report.sections.filter((section): section is string => typeof section === 'string' && !!section.trim())
        : [],
);
const coverage = { COVERED: '已覆盖', PARTIAL: '部分覆盖', MISSING: '缺少证据' };
</script>

<template>
    <article v-if="report.content" class="surface study-report">
        <section
            v-for="(section, index) in [
                { title: '专题概览', claims: report.content.overview },
                { title: '核心知识结构', topics: report.content.topics },
                { title: '详细原理', topics: report.content.details },
                { title: '知识点之间的关系', claims: report.content.relationships },
                { title: '推荐学习顺序', order: report.content.learningOrder },
                { title: '知识缺口', gaps: report.content.gaps },
            ]"
            :key="section.title"
        >
            <h2>{{ section.title }}</h2>
            <template v-for="claim in section.claims" :key="claim.text">
                <Markdown :text="claim.text" :citation-ids="claim.evidenceIds" @citation="emit('evidence', $event)" />
                <button v-for="id in claim.evidenceIds" :key="id" class="text-btn" @click="emit('evidence', id)">
                    {{ citationLabel(id) }}
                </button>
            </template>
            <div v-for="topic in section.topics" :key="topic.subtopicIndex" class="study-topic">
                <h3>
                    {{ titles?.[topic.subtopicIndex] ?? '子主题 ' + (topic.subtopicIndex + 1) }}
                    <small class="muted">{{ coverage[topic.coverage] }}</small>
                </h3>
                <template v-for="claim in topic.claims" :key="claim.text">
                    <Markdown
                        :text="claim.text"
                        :citation-ids="claim.evidenceIds"
                        @citation="emit('evidence', $event)"
                    />
                    <button v-for="id in claim.evidenceIds" :key="id" class="text-btn" @click="emit('evidence', id)">
                        {{ citationLabel(id) }}
                    </button>
                </template>
            </div>
            <ol v-if="section.order?.length">
                <li v-for="item in section.order" :key="item">{{ titles?.[item] ?? '子主题 ' + (item + 1) }}</li>
            </ol>
            <div v-for="gap in section.gaps" :key="gap.subtopicIndex">
                <strong>{{ titles?.[gap.subtopicIndex] ?? '子主题 ' + (gap.subtopicIndex + 1) }}</strong>
                <Markdown :text="gap.missingKnowledge" />
            </div>
            <p
                v-if="
                    !(section.claims?.length || section.topics?.length || section.order?.length || section.gaps?.length)
                "
                class="muted"
            >
                {{ index === 5 ? '报告未记录知识缺口。' : '报告未记录此部分。' }}
            </p>
        </section>
    </article>
    <article v-else-if="legacySections.length" class="surface study-report">
        <h2>学习报告</h2>
        <Markdown v-for="(section, index) in legacySections" :key="index" :text="section" />
    </article>
    <p v-else class="surface empty">学习报告暂无内容。</p>
</template>

<style scoped>
.study-report {
    padding: 24px 30px;
}
.study-report section + section {
    border-top: 1px solid var(--line);
    margin-top: 26px;
    padding-top: 18px;
}
.study-report h2 {
    font-size: 20px;
    margin: 0 0 14px;
}
.study-topic h3 {
    font-size: 16px;
}
.study-topic small {
    margin-left: 8px;
    font-weight: normal;
}
</style>
