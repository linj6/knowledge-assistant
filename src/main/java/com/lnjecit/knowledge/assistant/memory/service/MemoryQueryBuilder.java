package com.lnjecit.knowledge.assistant.memory.service;

import com.lnjecit.knowledge.assistant.memory.dto.MemoryRecallRequest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class MemoryQueryBuilder {
    private static final int MAX_CODE_POINTS = 800;
    private static final int MAX_HISTORY = 2;
    private static final Pattern TOPIC_SWITCH = Pattern.compile(
            "^(?:换个话题|切换话题|另一个问题|另外(?:问|一个问题)|先不谈|转而|接下来聊|new topic\\b|switch(?:ing)? topics?\\b|unrelated question\\b)");
    private static final Pattern CONTEXT_DEPENDENT =
            Pattern.compile("^(?:这(?:个|些|种|里|样)|那(?:个|些|种|里|样)|它(?:们)?|上述|上面|刚才|前面|那[，,]|"
                    + "继续|接着|下一步|然后|再举|还有呢|为什么[？?]?$|怎么(?:做|用|实现)[？?]?$|"
                    + "如何(?:使用|实现)[？?]?$|(?:and |what about |how about )|"
                    + "why[?]?$|next steps?[?]?$)|"
                    + "(?:这个|那个|上述|刚才的|上面的)|\\b(?:it|this|that|these|those|them)\\s*[?.!]?$");

    private MemoryQueryBuilder() {}

    public static String build(MemoryRecallRequest request) {
        String query = request.query();
        int remaining = MAX_CODE_POINTS - query.codePointCount(0, query.length());
        if (remaining <= 0) {
            return query.substring(0, query.offsetByCodePoints(0, MAX_CODE_POINTS));
        }
        String normalized = normalize(query);
        if (normalized.isEmpty()
                || TOPIC_SWITCH.matcher(normalized).find()
                || !CONTEXT_DEPENDENT.matcher(normalized).find()) {
            return query;
        }

        // 当前问题原样保留。只追加完整且不重复的近期用户问题，优先保留较近的历史。
        Set<String> seen = new HashSet<>();
        seen.add(normalized);
        StringBuilder input = new StringBuilder(query);
        int included = 0;
        for (String question : request.recentUserQuestions()) {
            if (question == null || question.isBlank() || !seen.add(normalize(question))) {
                continue;
            }
            String history = question.strip();
            int cost = 1 + history.codePointCount(0, history.length());
            if (cost > remaining) {
                break;
            }
            input.append('\n').append(history);
            remaining -= cost;
            if (++included == MAX_HISTORY) {
                break;
            }
        }
        return input.toString();
    }

    private static String normalize(String question) {
        return question.strip().toLowerCase(Locale.ROOT);
    }
}
