package com.lnjecit.knowledge.assistant.training.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TrainingRequestIdentityTests {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void canonicalizesObjectKeysAndPreservesBusinessContent() {
        String original =
                """
                {"expectedStateVersion":1,"text":"  原答  ","options":{"z":1,"a":[1,2]}}
                """;
        String reordered =
                """
                {"options":{"a":[1,2],"z":1},"text":"  原答  ","expectedStateVersion":1}
                """;
        var identity = identity("execution", original);
        assertThat(identity).isEqualTo(identity("execution", reordered));
        assertThat(identity.fingerprint()).matches("v1:[a-f0-9]{64}");
        assertThat(identity.input()).contains("  原答  ");
        assertThat(identity.fingerprint())
                .isNotEqualTo(identity("execution", original.replace("[1,2]", "[2,1]"))
                        .fingerprint())
                .isNotEqualTo(
                        identity("execution", original.replace("  原答  ", "原答")).fingerprint())
                .isNotEqualTo(identity("execution", original.replace("Version\":1", "Version\":2"))
                        .fingerprint())
                .isNotEqualTo(identity("create", original).fingerprint());
    }

    private TrainingRequestIdentity.Canonical identity(String kind, String input) {
        return TrainingRequestIdentity.canonical(kind, json.readTree(input));
    }
}
