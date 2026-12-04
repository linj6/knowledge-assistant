package com.lnjecit.knowledge.assistant.study.model;

import com.lnjecit.knowledge.assistant.study.StudyCoverage;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Claim;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Gap;
import com.lnjecit.knowledge.assistant.study.model.StudyOutline.Topic;
import java.util.List;
import java.util.Set;

public record StudyReport(Content content, List<Source> sources) {
    public StudyReport {
        sources = List.copyOf(sources);
    }

    public static List<Source> resolveSources(Content content, List<Evidence> evidence) {
        Set<String> references = StudyCoverage.references(content.structure());
        content.details().forEach(topic -> topic.claims().forEach(claim -> references.addAll(claim.evidenceIds())));
        return evidence.stream()
                .filter(item -> references.contains(item.id()))
                .map(Source::from)
                .toList();
    }

    public record Content(
            List<Claim> overview,
            List<Topic> topics,
            List<Topic> details,
            List<Claim> relationships,
            List<Integer> learningOrder,
            List<Gap> gaps) {
        public Content {
            overview = List.copyOf(overview);
            topics = List.copyOf(topics);
            details = List.copyOf(details);
            relationships = List.copyOf(relationships);
            learningOrder = List.copyOf(learningOrder);
            gaps = List.copyOf(gaps);
        }

        public StudyOutline structure() {
            return new StudyOutline(overview, topics, relationships, learningOrder, gaps);
        }
    }

    public record Source(
            String evidenceId,
            Evidence.Source source,
            Long knowledgeBaseId,
            Long documentId,
            Long indexVersionId,
            Long chunkId,
            String headingPath,
            int sourceStart,
            int sourceEnd) {
        public static Source from(Evidence evidence) {
            return new Source(
                    evidence.id(),
                    evidence.source(),
                    evidence.knowledgeBaseId(),
                    evidence.documentId(),
                    evidence.indexVersionId(),
                    evidence.chunkId(),
                    evidence.headingPath(),
                    evidence.sourceStart(),
                    evidence.sourceEnd());
        }
    }
}
