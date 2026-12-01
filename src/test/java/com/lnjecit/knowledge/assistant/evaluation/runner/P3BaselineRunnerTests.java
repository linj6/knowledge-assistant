package com.lnjecit.knowledge.assistant.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class P3BaselineRunnerTests {
    @Test
    void goldEvidenceMatchesFrozenSource() throws Exception {
        Path root = Path.of("evaluation/p3-baseline-01a");
        P3BaselineRunner.Dataset dataset = P3BaselineRunner.load(root.resolve("gold.json"));
        assertThat(dataset.questions()).hasSize(10);
        assertThat(dataset.questions())
                .extracting(P3BaselineRunner.Question::questionId)
                .doesNotHaveDuplicates();
        for (P3BaselineRunner.Question question : dataset.questions()) {
            assertThat(question.reviewStatus()).isEqualTo("FROZEN");
            assertThat(question.evidence()).isNotEmpty();
            for (P3BaselineRunner.Span span : question.evidence()) {
                Path file = root.resolve("corpus").resolve(span.path());
                byte[] bytes = Files.readAllBytes(file);
                assertThat(HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                        .isEqualTo(span.sourceSha256());
                String source = Files.readString(file);
                assertThat(source.substring(
                                source.offsetByCodePoints(0, Math.toIntExact(span.sourceStart())),
                                source.offsetByCodePoints(0, Math.toIntExact(span.sourceEnd()))))
                        .isEqualTo(span.quote());
            }
        }
    }

    @Test
    void captureRequiresAuthorizationAndSnapshotBeforeUsingRagService() {
        assertThatThrownBy(() -> P3BaselineRunner.capture(null, 1L, "query", "snapshot", false))
                .hasMessage("P3_MODEL_AUTHORIZATION_REQUIRED");
        assertThatThrownBy(() -> P3BaselineRunner.capture(null, 1L, "query", null, true))
                .hasMessage("P3_SNAPSHOT_REQUIRED");
    }
}
