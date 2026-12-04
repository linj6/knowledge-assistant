package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStatus;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
import com.lnjecit.knowledge.assistant.study.model.ExplorationResult;
import com.lnjecit.knowledge.assistant.study.model.QueryRetrievalResult;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Claim;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Coverage;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Gap;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Topic;
import com.lnjecit.knowledge.assistant.study.model.StudyPlan;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

public final class StudyCoverage {
    private StudyCoverage() {}

    public static Set<String> evidenceIds(List<Evidence> evidence) {
        Set<String> ids = new LinkedHashSet<>();
        evidence.forEach(item -> ids.add(item.id()));
        return ids;
    }

    public static Set<Integer> requiredGaps(ExplorationResult exploration, Set<String> ids) {
        Set<Integer> required = new LinkedHashSet<>();
        for (QueryRetrievalResult query : exploration.queries()) {
            // 检索失败、无命中或预算排除了查询命中的证据时，保守地保留子主题缺口。
            if (query.diagnostics().status() == RetrievalStatus.FAILED
                    || query.hits().isEmpty()
                    || query.hits().stream().anyMatch(hit -> !ids.contains(hit.evidenceId()))) {
                required.addAll(query.subtopicIndexes());
            }
        }
        return required;
    }

    public static boolean valid(
            StudyOutline outline, StudyPlan plan, ExplorationResult exploration, Set<String> injected) {
        int count = plan.subtopics().size();
        if (count == 0
                || !validClaims(outline.overview(), injected)
                || !validClaims(outline.relationships(), injected)
                || outline.learningOrder().size() != count
                || new HashSet<>(outline.learningOrder()).size() != count
                || outline.learningOrder().stream().anyMatch(index -> !validIndex(index, count))) return false;

        Set<Integer> gaps = new HashSet<>();
        for (Gap gap : outline.gaps()) {
            if (!validIndex(gap.subtopicIndex(), count) || !hasText(gap.missingKnowledge())) return false;
            gaps.add(gap.subtopicIndex());
        }
        if (!gaps.containsAll(requiredGaps(exploration, injected))) return false;

        Map<Integer, Set<String>> associations = new HashMap<>();
        for (QueryRetrievalResult query : exploration.queries()) {
            for (Integer index : query.subtopicIndexes()) {
                Set<String> related = associations.computeIfAbsent(index, ignored -> new HashSet<>());
                query.hits().stream()
                        .map(QueryRetrievalResult.Hit::evidenceId)
                        .filter(injected::contains)
                        .forEach(related::add);
            }
        }

        Set<Integer> seen = new HashSet<>();
        for (Topic topic : outline.topics()) {
            int index = topic.subtopicIndex();
            if (!validIndex(index, count)
                    || !seen.add(index)
                    || !validClaims(topic.claims(), associations.getOrDefault(index, Set.of()))
                    || (topic.coverage() == Coverage.COVERED) == gaps.contains(index)
                    || (topic.coverage() == Coverage.MISSING) != topic.claims().isEmpty()) return false;
        }
        return seen.size() == count
                && (!outline.overview().isEmpty()
                        || outline.topics().stream().allMatch(topic -> topic.coverage() == Coverage.MISSING));
    }

    public static boolean validDetails(List<Topic> details, List<Topic> topics) {
        if (details.size() != topics.size()) return false;
        Map<Integer, Topic> byIndex = new HashMap<>();
        details.forEach(detail -> byIndex.put(detail.subtopicIndex(), detail));
        return IntStream.range(0, topics.size()).allMatch(index -> {
            Topic topic = topics.get(index);
            Topic detail = byIndex.get(topic.subtopicIndex());
            return detail != null && detail.coverage() == topic.coverage();
        });
    }

    public static Set<String> references(StudyOutline outline) {
        Set<String> ids = new LinkedHashSet<>();
        outline.overview().forEach(claim -> ids.addAll(claim.evidenceIds()));
        outline.topics().forEach(topic -> topic.claims().forEach(claim -> ids.addAll(claim.evidenceIds())));
        outline.relationships().forEach(claim -> ids.addAll(claim.evidenceIds()));
        return ids;
    }

    private static boolean validClaims(List<Claim> claims, Set<String> allowed) {
        return claims.stream()
                .allMatch(claim -> hasText(claim.text())
                        && !claim.evidenceIds().isEmpty()
                        && allowed.containsAll(claim.evidenceIds())
                        && new HashSet<>(claim.evidenceIds()).size()
                                == claim.evidenceIds().size());
    }

    private static boolean validIndex(int index, int count) {
        return index >= 0 && index < count;
    }

    private static boolean hasText(String text) {
        return text != null && !text.matches("(?U)\\s*");
    }
}
