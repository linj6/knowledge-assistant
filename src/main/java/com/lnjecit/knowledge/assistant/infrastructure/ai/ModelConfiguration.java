package com.lnjecit.knowledge.assistant.infrastructure.ai;

import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.infrastructure.logging.ModelCallLog;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(
        name = {"assistant.model.enabled", "assistant.model.online-authorized"},
        havingValue = "true")
public class ModelConfiguration {
    public static void validate(ModelProperties p) {
        p.afterPropertiesSet();
        if (p.isEnabled() && (p.getApiKey() == null || p.getApiKey().isBlank()))
            throw new IllegalStateException("assistant.model.api-key is required when enabled");
        try {
            URI uri = URI.create(p.getBaseUrl());
            if (uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null
                    || !(uri.getScheme().equals("https") || uri.getScheme().equals("http"))) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException ex) {
            throw new IllegalStateException("assistant.model.base-url must be an HTTP endpoint without credentials");
        }
    }

    // 模型专属字段在对应客户端入口校验，Embedding 不依赖 Chat 配置。
    public static void validateChat(ModelProperties p) {
        validate(p);
        if (p.getChatModel() == null || p.getChatModel().isBlank()) {
            throw new IllegalStateException("assistant.model.chat-model is required when enabled");
        }
    }

    public static void validateEmbedding(ModelProperties p) {
        validate(p);
        if (p.getEmbeddingModel() == null || p.getEmbeddingModel().isBlank()) {
            throw new IllegalStateException("assistant.model.embedding-model is required when enabled");
        }
        if (p.getDimensions() != null && (p.getDimensions() < 1 || p.getDimensions() > 16000)) {
            throw new IllegalStateException("assistant.model.dimensions must be between 1 and 16000");
        }
    }

    @Bean
    public OpenAiChatModel chatModel(ModelProperties p) {
        validateChat(p);
        FailureLog.registerCredential(p.getApiKey());
        Duration timeout = Duration.ofSeconds(p.getChatTimeoutSeconds());
        // 使用当前版本的客户端构建路径，禁用 SDK 自动重试以限制调用次数。
        return OpenAiChatModel.builder()
                .httpClientBuilderCustomizers(List.of(
                        ModelCallCancellation.customizer(),
                        ModelCallLog.openAi("CHAT", p.getChatModel()),
                        ModelCallCancellation.singleRequestCustomizer(timeout)))
                .options(OpenAiChatOptions.builder()
                        .apiKey(p.getApiKey())
                        .baseUrl(p.getBaseUrl())
                        .model(p.getChatModel())
                        .timeout(timeout)
                        .maxRetries(0)
                        .maxTokens(128)
                        .build())
                .build();
    }

    @Bean
    public OpenAiEmbeddingModel embeddingModel(ModelProperties p) {
        validateEmbedding(p);
        FailureLog.registerCredential(p.getApiKey());
        Duration timeout = Duration.ofSeconds(p.getTimeoutSeconds());
        return OpenAiEmbeddingModel.builder()
                .httpClientBuilderCustomizers(List.of(
                        ModelCallCancellation.scopedCustomizer(),
                        ModelCallLog.openAi("EMBEDDING", p.getEmbeddingModel()),
                        ModelCallCancellation.singleRequestCustomizer(timeout)))
                .options(OpenAiEmbeddingOptions.builder()
                        .apiKey(p.getApiKey())
                        .baseUrl(p.getBaseUrl())
                        .model(p.getEmbeddingModel())
                        .timeout(timeout)
                        .maxRetries(0)
                        .dimensions(p.getDimensions())
                        .encodingFormat(OpenAiEmbeddingOptions.EncodingFormat.FLOAT)
                        .build())
                .build();
    }
}
