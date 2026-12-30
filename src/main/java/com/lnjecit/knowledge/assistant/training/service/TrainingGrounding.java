package com.lnjecit.knowledge.assistant.training.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** 只校验来源声明、陈述覆盖和引用身份。资料是否真正支持陈述由离线评审判断。 */
final class TrainingGrounding {
    private TrainingGrounding() {}

    static void require(JsonNode grounding, List<String> injected, boolean generalAllowed) {
        require(grounding, injected, generalAllowed, 800);
    }

    static Set<String> require(JsonNode grounding, List<String> injected, boolean generalAllowed, int maxStatement) {
        String basis = grounding.path("basis").asText();
        JsonNode claims = grounding.path("claims");
        Set<String> refs = references(grounding.path("evidenceIds"), injected);
        if ("INSUFFICIENT_EVIDENCE".equals(basis))
            throw new TrainingAdmission.Rejected(TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
        if ("GENERAL".equals(basis)) {
            if (!generalAllowed || !refs.isEmpty()) throw TrainingPlanService.ineligible();
        } else if (!"LOCAL_EVIDENCE".equals(basis) || refs.isEmpty()) throw TrainingPlanService.ineligible();
        if (claims.isMissingNode()) return Set.of();
        if (!claims.isArray() || claims.isEmpty() || claims.size() > 24) throw TrainingPlanService.ineligible();
        Set<String> cited = new HashSet<>();
        Set<String> statements = new HashSet<>();
        for (JsonNode claim : claims) {
            TrainingAssessmentCandidate.fields(claim, "statement", "basis", "evidenceIds");
            String statement = TrainingAssessmentCandidate.text(claim.path("statement"), maxStatement);
            if (!statements.add(statement)) throw TrainingPlanService.ineligible();
            Set<String> ids = references(claim.path("evidenceIds"), injected);
            switch (claim.path("basis").asText()) {
                case "LOCAL_EVIDENCE" -> {
                    if (ids.isEmpty()) throw TrainingPlanService.ineligible();
                    cited.addAll(ids);
                }
                case "GENERAL" -> {
                    if (!generalAllowed || !ids.isEmpty()) throw TrainingPlanService.ineligible();
                }
                case "INSUFFICIENT_EVIDENCE" -> throw new TrainingAdmission.Rejected(
                        TrainingAdmission.Rejection.LOCAL_INSUFFICIENT_EVIDENCE);
                default -> throw TrainingPlanService.ineligible();
            }
        }
        if (!refs.equals(cited)) throw TrainingPlanService.ineligible();
        if ("GENERAL".equals(basis) && !cited.isEmpty()) throw TrainingPlanService.ineligible();
        return statements;
    }

    private static Set<String> references(JsonNode refs, List<String> injected) {
        if (!refs.isArray() || refs.size() > 8) throw TrainingPlanService.ineligible();
        Set<String> ids = new HashSet<>();
        for (JsonNode ref : refs)
            if (!ref.isTextual() || !injected.contains(ref.asText()) || !ids.add(ref.asText()))
                throw TrainingPlanService.ineligible();
        return ids;
    }
}
