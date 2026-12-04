package com.lnjecit.knowledge.assistant.study.model;

import java.util.List;

public record StudyOutline(
        List<Claim> overview,
        List<Topic> topics,
        List<Claim> relationships,
        List<Integer> learningOrder,
        List<Gap> gaps) {
    public StudyOutline {
        overview = List.copyOf(overview);
        topics = List.copyOf(topics);
        relationships = List.copyOf(relationships);
        learningOrder = List.copyOf(learningOrder);
        gaps = List.copyOf(gaps);
    }

    public enum Coverage {
        COVERED,
        PARTIAL,
        MISSING
    }

    public record Claim(String text, List<String> evidenceIds) {
        public Claim {
            evidenceIds = List.copyOf(evidenceIds);
        }
    }

    public record Topic(int subtopicIndex, Coverage coverage, List<Claim> claims) {
        public Topic {
            claims = List.copyOf(claims);
        }
    }

    public record Gap(int subtopicIndex, String missingKnowledge) {}
}
