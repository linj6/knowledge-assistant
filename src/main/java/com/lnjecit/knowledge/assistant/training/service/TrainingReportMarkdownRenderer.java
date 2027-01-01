package com.lnjecit.knowledge.assistant.training.service;

import com.lnjecit.knowledge.assistant.training.dto.TrainingViews;
import java.util.List;
import tools.jackson.databind.JsonNode;

final class TrainingReportMarkdownRenderer {
    private TrainingReportMarkdownRenderer() {}

    static String render(TrainingViews.Report report, TrainingViews.Task task, TrainingViews.Plan plan) {
        StringBuilder output = new StringBuilder("# 训练报告\n\n");
        output.append("## ").append(escape(task.topic())).append("\n\n");
        output.append("任务来源 ").append(task.sourceMode()).append("\n\n");
        if (report.stale()) output.append("**已过时，以下为旧版本统计。**\n\n");
        output.append("计划版本 ")
                .append(report.planVersion())
                .append(" · 成果版本 ")
                .append(report.sourceOutcomeVersion())
                .append(" · ")
                .append(report.quality())
                .append("\n\n");
        output.append("实际来源 ")
                .append(String.join(" / ", report.actualSources()))
                .append("\n\n");
        if (report.statistics() != null) {
            JsonNode stats = report.statistics();
            output.append("结束方式 ")
                    .append(escape(stats.path("completionReason").asText()))
                    .append("\n\n");
            totals(output, stats.path("topic"));
            for (JsonNode group : stats.path("modules")) {
                String key = group.path("moduleKey").asText();
                String title = plan == null
                        ? key
                        : plan.modules().stream()
                                .filter(module -> module.moduleKey().toString().equals(key))
                                .map(TrainingViews.Module::title)
                                .findFirst()
                                .orElse(key);
                output.append("### 模块 ").append(escape(title)).append("\n\n");
                totals(output, group);
            }
        }
        if (report.content() != null) {
            output.append("## 分析\n\n")
                    .append(escape(report.content().path("summary").asText()))
                    .append("\n\n");
            for (String field : List.of("strengths", "weaknesses", "suggestions")) {
                JsonNode items = report.content().path(field);
                if (items.isEmpty()) continue;
                output.append("### ")
                        .append(
                                switch (field) {
                                    case "strengths" -> "优势";
                                    case "weaknesses" -> "薄弱点";
                                    default -> "建议";
                                })
                        .append("\n\n");
                for (JsonNode item : items) {
                    output.append("- ").append(escape(item.path("text").asText()));
                    if (item.hasNonNull("revisionId"))
                        output.append("（评价 ")
                                .append(escape(item.path("revisionId").asText()))
                                .append("）");
                    output.append("\n");
                }
                output.append("\n");
            }
        }
        if (!report.records().isEmpty()) {
            output.append("## 有效评价记录\n\n");
            for (TrainingViews.Event event : report.records()) {
                output.append("- 轮次 ").append(event.turnId()).append(" · 评价 ").append(escape(event.revisionId()));
                if (event.evaluation() != null)
                    output.append(" · ")
                            .append(escape(event.evaluation().path("result").asText()));
                output.append("\n");
            }
        }
        return output.toString();
    }

    private static void totals(StringBuilder output, JsonNode data) {
        output.append("| 处理进度 | 有效覆盖率 | 目标达成率 | 正式考察 | 有效评价 |\n").append("| --- | --- | --- | --- | --- |\n| ");
        for (String key : List.of("progress", "coverage", "attainment")) {
            output.append(String.format(
                            java.util.Locale.ROOT, "%.1f%%", data.path(key).asDouble() * 100))
                    .append(" | ");
        }
        output.append(data.path("formalAssessments").asInt())
                .append(" | ")
                .append(data.path("effectiveAssessments").asInt())
                .append(" |\n\n");
        output.append("共 ")
                .append(data.path("total").asInt())
                .append(" 个知识点，已完成 ")
                .append(data.path("completed").asInt())
                .append("，跳过 ")
                .append(data.path("skipped").asInt())
                .append("，已覆盖 ")
                .append(data.path("covered").asInt())
                .append("，达标 ")
                .append(data.path("targetReached").asInt())
                .append("。\n\n");
        for (String level : List.of("UNASSESSED", "WEAK", "PARTIAL", "GOOD", "PROFICIENT"))
            output.append(level)
                    .append(" ")
                    .append(data.path("levelDistribution").path(level).asInt())
                    .append("  ");
        output.append("\n\n");
    }

    private static String escape(String text) {
        return text.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ")
                .replaceAll("([\\p{Punct}])", "\\\\$1")
                .strip();
    }
}
