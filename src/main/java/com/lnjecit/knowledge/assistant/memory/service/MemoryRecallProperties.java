package com.lnjecit.knowledge.assistant.memory.service;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties("assistant.memory.recall")
public class MemoryRecallProperties {
    private double similarityThreshold = 0.60;

    public double getSimilarityThreshold() {
        return similarityThreshold;
    }

    public void setSimilarityThreshold(double similarityThreshold) {
        if (!Double.isFinite(similarityThreshold) || similarityThreshold < 0 || similarityThreshold > 1)
            throw new IllegalArgumentException("MEMORY_RECALL_SIMILARITY_THRESHOLD_INVALID");
        this.similarityThreshold = similarityThreshold;
    }

    private int maxMemories = 10;
    private int estimatedTokenBudget = 1000;
    private int globalMaxMemories = 3;
    private int globalEstimatedTokenBudget = 300;

    @PostConstruct
    public void validateBudgets() {
        // 绑定完成后校验，上限配置不依赖属性绑定顺序。
        if (globalMaxMemories > maxMemories || globalEstimatedTokenBudget > estimatedTokenBudget) {
            throw new IllegalArgumentException("MEMORY_RECALL_GLOBAL_BUDGET_EXCEEDS_TOTAL");
        }
    }

    public int getGlobalMaxMemories() {
        return globalMaxMemories;
    }

    public void setGlobalMaxMemories(int globalMaxMemories) {
        if (globalMaxMemories < 0) throw new IllegalArgumentException("MEMORY_RECALL_GLOBAL_LIMIT_INVALID");
        this.globalMaxMemories = globalMaxMemories;
    }

    public int getGlobalEstimatedTokenBudget() {
        return globalEstimatedTokenBudget;
    }

    public void setGlobalEstimatedTokenBudget(int globalEstimatedTokenBudget) {
        if (globalEstimatedTokenBudget < 0) throw new IllegalArgumentException("MEMORY_RECALL_GLOBAL_BUDGET_INVALID");
        this.globalEstimatedTokenBudget = globalEstimatedTokenBudget;
    }

    public int getMaxMemories() {
        return maxMemories;
    }

    public void setMaxMemories(int maxMemories) {
        if (maxMemories < 1 || maxMemories > 10) throw new IllegalArgumentException("MEMORY_RECALL_LIMIT_INVALID");
        this.maxMemories = maxMemories;
    }

    public int getEstimatedTokenBudget() {
        return estimatedTokenBudget;
    }

    public void setEstimatedTokenBudget(int estimatedTokenBudget) {
        if (estimatedTokenBudget < 1 || estimatedTokenBudget > 1000)
            throw new IllegalArgumentException("MEMORY_RECALL_BUDGET_INVALID");
        this.estimatedTokenBudget = estimatedTokenBudget;
    }
}
