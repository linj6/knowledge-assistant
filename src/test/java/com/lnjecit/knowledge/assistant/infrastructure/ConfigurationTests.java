package com.lnjecit.knowledge.assistant.infrastructure;

import static org.assertj.core.api.Assertions.*;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelConfiguration;
import com.lnjecit.knowledge.assistant.infrastructure.config.ModelProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.*;
import org.springframework.context.annotation.Configuration;

@ExtendWith(OutputCaptureExtension.class)
class ConfigurationTests {
    @Configuration
    @EnableConfigurationProperties(ModelProperties.class)
    static class Config {}

    ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void valid() {
        runner.withPropertyValues(
                        "assistant.model.enabled=true",
                        "assistant.model.api-key=TEST_SECRET",
                        "assistant.model.timeout-seconds=15")
                .run(c -> {
                    assertThat(c).hasNotFailed();
                    assertThat(c.getBean(ModelProperties.class).getTimeoutSeconds())
                            .isEqualTo(15);
                });
    }

    @Test
    void disabled() {
        runner.run(c -> assertThat(c).hasNotFailed());
    }

    @Test
    void required() {
        runner.withUserConfiguration(ModelConfiguration.class)
                .withPropertyValues("assistant.model.enabled=true", "assistant.model.online-authorized=false")
                .run(c -> {
                    assertThat(c)
                            .hasNotFailed()
                            .doesNotHaveBean(ChatModel.class)
                            .doesNotHaveBean(EmbeddingModel.class);
                    assertThat(c.getBean(ModelProperties.class).getApiKey()).isNull();
                });
    }

    @Test
    void invalidAndSafe(CapturedOutput output) {
        runner.withPropertyValues("assistant.model.api-key=TEST_SECRET", "assistant.model.timeout-seconds=0")
                .run(c -> assertThat(c).hasFailed());
        assertThat(output.getAll()).doesNotContain("TEST_SECRET");
    }

    @Test
    void invalidType() {
        runner.withPropertyValues("assistant.model.timeout-seconds=invalid")
                .run(c -> assertThat(c).hasFailed());
    }
}
