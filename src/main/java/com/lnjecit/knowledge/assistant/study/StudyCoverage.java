package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.study.StudyChatBudget.Violation;
import com.lnjecit.knowledge.assistant.study.model.Evidence;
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

public final class StudyCoverage {
    private StudyCoverage() {}

    public static Set<String> evidenceIds(List<Evidence> evidence) {
        Set<String> ids = new LinkedHashSet<>();
        evidence.forEach(item -> ids.add(item.id()));
        return ids;
    }

    public static Set<Integer> requiredGaps(StudyPlan plan, Set<String> injected) {
        if (!injected.isEmpty()) return Set.of();
        Set<Integer> required = new LinkedHashSet<>();
        for (int index = 0; index < plan.subtopics().size(); index++) required.add(index);
        return required;
    }

    public static Violation violation(StudyOutline outline, StudyPlan plan, Set<String> injected, String topicsPath) {
        int count = plan.subtopics().size();
        Violation error = claimViolation(outline.overview(), injected, "/overview");
        if (error != null) return error;
        error = claimViolation(outline.relationships(), injected, "/relationships");
        if (error != null) return error;
        if (outline.learningOrder().size() != count
                || new HashSet<>(outline.learningOrder()).size() != count
                || outline.learningOrder().stream().anyMatch(index -> !validIndex(index, count))) {
            return new Violation("INVALID_LEARNING_ORDER", "/learningOrder");
        }

        Set<Integer> gaps = new HashSet<>();
        for (int i = 0; i < outline.gaps().size(); i++) {
            Gap gap = outline.gaps().get(i);
            if (!validIndex(gap.subtopicIndex(), count)) {
                return new Violation("INVALID_SUBTOPIC_INDEX", "/gaps/" + i + "/subtopicIndex");
            }
            if (!hasText(gap.missingKnowledge())) {
                return new Violation("REQUIRED_TEXT", "/gaps/" + i + "/missingKnowledge");
            }
            gaps.add(gap.subtopicIndex());
        }

        Set<Integer> seen = new HashSet<>();
        if (outline.topics().size() != count) return new Violation("EXPECTED_ONE_PER_SUBTOPIC", topicsPath);
        for (int i = 0; i < outline.topics().size(); i++) {
            Topic topic = outline.topics().get(i);
            int index = topic.subtopicIndex();
            String path = topicsPath + "/" + i;
            if (!validIndex(index, count) || !seen.add(index)) {
                return new Violation("INVALID_OR_DUPLICATE_SUBTOPIC_INDEX", path + "/subtopicIndex");
            }
            // 没有任何注入证据时，所有子主题都须说明证据不足。
            if (injected.isEmpty() && (topic.coverage() != Coverage.MISSING || !gaps.contains(index))) {
                return new Violation("NO_INJECTED_EVIDENCE_REQUIRES_MISSING_AND_GAP", path + "/coverage");
            }
            if ((topic.coverage() == Coverage.COVERED) == gaps.contains(index)) {
                return new Violation("COVERAGE_GAP_MISMATCH", path + "/coverage");
            }
            if ((topic.coverage() == Coverage.MISSING) != topic.claims().isEmpty()) {
                return new Violation("COVERAGE_CLAIMS_MISMATCH", path + "/claims");
            }
            error = claimViolation(topic.claims(), injected, path + "/claims");
            if (error != null) return error;
        }
        return null;
    }

    public static Violation detailsViolation(List<Topic> details, List<Topic> topics) {
        Map<Integer, Coverage> coverage = new HashMap<>();
        topics.forEach(topic -> coverage.put(topic.subtopicIndex(), topic.coverage()));
        for (int i = 0; i < details.size(); i++) {
            Topic detail = details.get(i);
            if (coverage.get(detail.subtopicIndex()) != detail.coverage()) {
                return new Violation("DETAIL_COVERAGE_MISMATCH", "/details/" + i + "/coverage");
            }
        }
        return null;
    }

    public static Set<String> references(StudyOutline outline) {
        Set<String> ids = new LinkedHashSet<>();
        outline.overview().forEach(claim -> ids.addAll(claim.evidenceIds()));
        outline.topics().forEach(topic -> topic.claims().forEach(claim -> ids.addAll(claim.evidenceIds())));
        outline.relationships().forEach(claim -> ids.addAll(claim.evidenceIds()));
        return ids;
    }

    private static Violation claimViolation(List<Claim> claims, Set<String> allowed, String path) {
        for (int i = 0; i < claims.size(); i++) {
            Claim claim = claims.get(i);
            if (!hasText(claim.text())) return new Violation("REQUIRED_TEXT", path + "/" + i + "/text");
            List<String> ids = claim.evidenceIds();
            if (ids.isEmpty() || new HashSet<>(ids).size() != ids.size()) {
                return new Violation("REQUIRED_UNIQUE_CITATIONS", path + "/" + i + "/evidenceIds");
            }
            for (int j = 0; j < ids.size(); j++) {
                if (!allowed.contains(ids.get(j))) {
                    return new Violation("CITATION_NOT_INJECTED", path + "/" + i + "/evidenceIds/" + j);
                }
            }
        }
        return null;
    }

    private static boolean validIndex(int index, int count) {
        return index >= 0 && index < count;
    }

    private static boolean hasText(String text) {
        return text != null && !text.matches("(?U)\\s*");
    }
}
