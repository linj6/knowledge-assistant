package com.lnjecit.knowledge.assistant.study.exploring.tool;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class WebSnapshotExcerpt {
    private static final Pattern HEADING =
            Pattern.compile("(?m)^(?: {0,3}|[ \\t]*(?:[-+*]|[0-9]{1,9}[.)])[ \\t]+)#{1,6}[ \\t]+([^\\r\\n]+)");
    private static final Pattern LINK =
            Pattern.compile("\\[([^\\]\\r\\n]+)\\]\\((?:[^()\\r\\n]|\\([^()\\r\\n]*\\))*\\)");
    private static final Pattern METHOD_SIGNATURE = Pattern.compile(
            "(?U)^(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)\\s+)*+"
                    + "(\\S(?:.*?\\S)?)\\s+([\\p{L}_$][\\p{L}\\p{N}_$]*)\\s*\\(([^()]*)\\)",
            Pattern.DOTALL);
    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("(?>\\R)[ \\t]*\\R");
    private static final Pattern TERM = Pattern.compile("[\\p{L}\\p{N}_]+");
    private static final String OMITTED = "\n\n[…原文省略…]\n\n";
    private static final int SECTION_BUDGET = 400;

    private record Section(int start, int length, Set<String> hits, String signature) {}

    private WebSnapshotExcerpt() {}

    static String select(String content, int limit, List<String> queries) {
        Set<String> queryTerms = new HashSet<>();
        queries.forEach(query -> queryTerms.addAll(terms(query)));
        List<Section> sections = matchingSections(content, queryTerms);
        if (sections.isEmpty() || limit < SECTION_BUDGET) {
            return content.substring(0, content.offsetByCodePoints(0, limit));
        }

        // 先保留命中查询词的方法详情，再按关键词覆盖补充其他小节。
        Map<String, Integer> frequencies = new HashMap<>();
        sections.forEach(section -> section.hits().forEach(term -> frequencies.merge(term, 1, Integer::sum)));
        sections.sort(Comparator.comparing((Section section) -> section.signature() == null)
                .thenComparing(Comparator.comparingDouble((Section section) -> section.hits().stream()
                                .mapToDouble(term -> 1.0 / frequencies.get(term))
                                .sum())
                        .reversed()));
        List<Section> selected = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        Set<String> signatures = new HashSet<>();
        long methodLength = 0;
        for (Section section : sections) {
            if (section.signature() != null) {
                if (!signatures.add(section.signature())) continue;
                methodLength += section.length();
            } else {
                if (covered.containsAll(section.hits())) continue;
                if (methodLength > 0
                        && methodLength + (selected.size() + 2L) * OMITTED.length() + SECTION_BUDGET > limit) break;
            }
            selected.add(section);
            covered.addAll(section.hits());
            if (selected.size() == limit / SECTION_BUDGET) break;
        }

        // 短小节先分配，剩余空间再平分给较长小节。预算包含省略标记。
        int remaining = limit - (selected.size() + 1) * OMITTED.length();
        selected.sort(Comparator.comparingInt(Section::length));
        Map<Integer, Integer> ends = new HashMap<>();
        for (int i = 0; i < selected.size(); i++) {
            Section section = selected.get(i);
            int count = Math.min(section.length(), remaining / (selected.size() - i));
            ends.put(section.start(), content.offsetByCodePoints(section.start(), count));
            remaining -= count;
        }
        selected.sort(Comparator.comparingInt(Section::start));
        // 相邻且完整的小节之间无需省略标记，将预留空间还给被截短的方法详情。
        int used = 0;
        int previousEnd = 0;
        for (Section section : selected) {
            if (section.start() > previousEnd) used += OMITTED.length();
            previousEnd = ends.get(section.start());
            used += content.codePointCount(section.start(), previousEnd);
        }
        if (previousEnd < content.length()) used += OMITTED.length();
        int available = limit - used;
        for (Section section : selected) {
            if (available == 0) break;
            if (section.signature() == null) continue;
            int end = ends.get(section.start());
            int additional = Math.min(available, section.length() - content.codePointCount(section.start(), end));
            ends.put(section.start(), content.offsetByCodePoints(end, additional));
            available -= additional;
        }

        StringBuilder excerpt = new StringBuilder();
        previousEnd = 0;
        for (Section section : selected) {
            if (section.start() > previousEnd) excerpt.append(OMITTED);
            previousEnd = ends.get(section.start());
            excerpt.append(content, section.start(), previousEnd);
        }
        if (previousEnd < content.length()) excerpt.append(OMITTED);
        return excerpt.toString();
    }

    private static List<Section> matchingSections(String content, Set<String> queryTerms) {
        List<Section> sections = new ArrayList<>();
        Matcher headings = HEADING.matcher(content);
        int start = 0;
        int bodyStart = 0;
        String title = "";
        while (headings.find()) {
            addSection(sections, content, start, bodyStart, headings.start(), title, queryTerms);
            start = headings.start();
            bodyStart = headings.end();
            title = headings.group(1).strip();
        }
        addSection(sections, content, start, bodyStart, content.length(), title, queryTerms);
        return sections;
    }

    private static void addSection(
            List<Section> sections,
            String content,
            int start,
            int bodyStart,
            int end,
            String title,
            Set<String> queryTerms) {
        Set<String> hits = terms(title);
        hits.retainAll(queryTerms);
        if (hits.isEmpty()) return;

        // 仅从标题后的首段提取签名，保持正文中的链接和换行原样输出。
        String body = content.substring(bodyStart, end).stripLeading();
        String firstParagraph = PARAGRAPH_BREAK.split(body, 2)[0];
        String declaration = LINK.matcher(firstParagraph).replaceAll("$1").replace("`", "");
        Matcher method = METHOD_SIGNATURE.matcher(declaration);
        String signature = null;
        if (method.find() && method.group(2).equals(title.replace("`", ""))) {
            signature = (method.group(2) + "(" + method.group(3) + ")").replaceAll("(?U)\\s+", "");
            hits.addAll(terms(method.group(3)));
            hits.retainAll(queryTerms);
        }
        sections.add(new Section(start, content.codePointCount(start, end), hits, signature));
    }

    private static Set<String> terms(String text) {
        Set<String> terms = new HashSet<>();
        Matcher words = TERM.matcher(text);
        while (words.find()) {
            String word = words.group();
            if (word.codePointCount(0, word.length()) >= 3 && word.codePoints().anyMatch(Character::isLetter)) {
                terms.add(word.toLowerCase(Locale.ROOT));
            }
        }
        return terms;
    }
}
