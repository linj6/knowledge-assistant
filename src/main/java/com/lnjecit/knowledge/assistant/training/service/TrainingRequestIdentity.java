package com.lnjecit.knowledge.assistant.training.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class TrainingRequestIdentity {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    // v1 的编码保留为已受理请求的比较协议，新增版本时按已存指纹前缀选择编码器。
    private static final String VERSION = "v1:";

    record Canonical(String input, String fingerprint) {}

    static Canonical canonical(String kind, Object request) {
        ObjectNode root = JSON.createObjectNode();
        root.put("schemaVersion", 1);
        root.put("kind", kind);
        root.set("request", JSON.valueToTree(request));
        String input = JSON.writeValueAsString(sorted(root));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return new Canonical(input, VERSION + HexFormat.of().formatHex(hash));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JSON.createObjectNode();
            TreeMap<String, JsonNode> keys = new TreeMap<>();
            node.properties().forEach(entry -> keys.put(entry.getKey(), entry.getValue()));
            keys.forEach((key, value) -> result.set(key, sorted(value)));
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JSON.createArrayNode();
            node.forEach(value -> result.add(sorted(value)));
            return result;
        }
        return node;
    }
}
