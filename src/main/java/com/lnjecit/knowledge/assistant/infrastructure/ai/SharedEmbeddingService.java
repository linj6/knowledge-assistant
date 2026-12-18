package com.lnjecit.knowledge.assistant.infrastructure.ai;

import com.lnjecit.knowledge.assistant.infrastructure.persistence.VectorSchema;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@ConditionalOnProperty(
        name = {"assistant.model.enabled", "assistant.model.online-authorized"},
        havingValue = "true")
public class SharedEmbeddingService {
    private final EmbeddingModel model;

    public SharedEmbeddingService(EmbeddingModel model) {
        this.model = model;
    }

    public static final String MODEL_ID = "text-embedding-v4";
    public static final int MAX_BATCH_SIZE = 10;

    public float[] embed(String text) {
        validateText(text);
        return call(List.of(text), "EMBEDDING_SINGLE").getFirst();
    }

    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty() || texts.size() > MAX_BATCH_SIZE)
            throw new IllegalArgumentException("EMBEDDING_BATCH_SIZE");
        texts.forEach(SharedEmbeddingService::validateText);
        return call(List.copyOf(texts), "EMBEDDING_BATCH");
    }

    private static void validateText(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("EMBEDDING_TEXT_REQUIRED");
    }

    private List<float[]> call(List<String> texts, String stage) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.getResourceMap().isEmpty())
            throw new IllegalStateException("QUERY_EMBEDDING_TRANSACTION_FORBIDDEN");
        validateConfiguration();
        try {
            // 单次调用，不覆盖客户端的超时、编码及零重试选项。
            EmbeddingRequest request = new EmbeddingRequest(texts, null);
            AiCallControl control = AiCallControl.Scope.current();
            EmbeddingResponse response = control == null
                    ? model.call(request)
                    : control.call(AiCallControl.Resource.EMBEDDING, timeout -> model.call(request));
            ModelResponseChecks.embeddings(response, texts.size(), VectorSchema.DIMENSION);
            float[][] ordered = new float[texts.size()][];
            response.getResults().forEach(result -> {
                ModelResponseChecks.nonzero(result.getOutput());
                ordered[result.getIndex()] = result.getOutput().clone();
            });
            return List.copyOf(Arrays.asList(ordered));
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException failure) {
            AiCallControl.Scope.propagate(failure);
            ModelFailures.restoreInterrupt(failure);
            throw ModelFailures.safe(stage, failure);
        }
    }

    public void validateConfiguration() {
        // 校验实际客户端，不能仅凭配置或相同维度认定向量空间兼容。
        if (!(model instanceof OpenAiEmbeddingModel client))
            throw ModelFailures.safe("CONFIGURATION", new IllegalStateException("Embedding client type mismatch"));
        OpenAiEmbeddingOptions options = client.getOptions();
        if (!MODEL_ID.equals(options.getModel())
                || !Integer.valueOf(VectorSchema.DIMENSION).equals(options.getDimensions())
                || !Integer.valueOf(0).equals(options.getMaxRetries())
                || options.getEncodingFormat() != OpenAiEmbeddingOptions.EncodingFormat.FLOAT)
            throw ModelFailures.safe(
                    "CONFIGURATION",
                    new IllegalStateException(
                            "Embedding options require text-embedding-v4 dimensions=1024 maxRetries=0 encoding=FLOAT"));
    }
}
