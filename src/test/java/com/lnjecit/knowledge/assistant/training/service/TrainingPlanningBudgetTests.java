package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

class TrainingPlanningBudgetTests {
    @Test
    void minimumRequestIncludesActualInputAndOutputReservation() {
        TrainingPlanningNode.Request request = TrainingPlanningNode.initialRequest(
                new TrainingAdmission.Create("topic", "goal", "AUTO", "context", null, "GENERAL", null, "GOOD"));
        TrainingBudget budget = TrainingBudget.readTask(TrainingBudget.initialTask());
        long minimum = request.minimumTokens();
        assertThat(minimum).isGreaterThan(4096);
        ObjectNode known = (ObjectNode) budget.data.get("known");
        long limit = budget.remaining(TrainingBudget.Resource.TOKENS);
        known.put("TOKENS", limit - minimum + 1);
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
        known.put("TOKENS", limit - minimum);
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isTrue();
        known.put("CHAT", budget.remaining(TrainingBudget.Resource.CHAT));
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
    }

    @Test
    void localBudgetRequiresBothRetrievalAndEmbeddingAndApplicableRerank() {
        TrainingPlanningNode.Request request = TrainingPlanningNode.initialRequest(
                new TrainingAdmission.Create("topic", "goal", "AUTO", null, null, "LOCAL", 3L, "GOOD"));
        TrainingBudget budget = TrainingBudget.readTask(TrainingBudget.initialTask());
        ObjectNode known = (ObjectNode) budget.data.get("known");
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RERANK))
                .isTrue();
        known.put("RERANK", budget.remaining(TrainingBudget.Resource.RERANK));
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RERANK))
                .isFalse();
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isTrue();
        known.put("EMBEDDING", budget.remaining(TrainingBudget.Resource.EMBEDDING));
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
        known.put("EMBEDDING", 0);
        known.put("RETRIEVAL", budget.remaining(TrainingBudget.Resource.RETRIEVAL));
        assertThat(budget.permitsPlanning(request, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
    }

    @Test
    void nodeHardLimitDoesNotManufactureChainTokenExhaustion() {
        TrainingPlanningNode.Request oversized =
                new TrainingPlanningNode.Request(TrainingBudget.Node.REPLANNING, "contract", "x".repeat(70000), false);
        TrainingBudget chain = TrainingBudget.readExecution(TrainingBudget.initialExecution(1));
        assertThat(oversized.minimumTokens()).isGreaterThan(TrainingBudget.Node.REPLANNING.total);
        assertThat(chain.permitsPlanning(oversized, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
        assertThat(chain.planningExhausted(oversized, RetrievalStrategy.HYBRID_RRF))
                .isFalse();
    }
}
