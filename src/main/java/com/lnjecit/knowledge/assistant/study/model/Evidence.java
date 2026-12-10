package com.lnjecit.knowledge.assistant.study.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

public record Evidence(String id, Source source, String content, LocalMetadata local, WebMetadata web) {
    public enum Source {
        LOCAL_KNOWLEDGE,
        WEB
    }

    public enum Completeness {
        UNKNOWN,
        TRUNCATED_BY_APPLICATION
    }

    public record LocalMetadata(
            Long knowledgeBaseId,
            Long documentId,
            Long indexVersionId,
            Long chunkId,
            String headingPath,
            int sourceStart,
            int sourceEnd) {
        public LocalMetadata {
            if (!positive(knowledgeBaseId)
                    || !positive(documentId)
                    || !positive(indexVersionId)
                    || !positive(chunkId)
                    || sourceStart < 0
                    || sourceEnd <= sourceStart) {
                throw new IllegalArgumentException("INVALID_LOCAL_EVIDENCE_METADATA");
            }
        }

        private static boolean positive(Long value) {
            return value != null && value > 0;
        }
    }

    public record WebMetadata(
            String requestedUrl,
            String title,
            @JsonFormat(shape = JsonFormat.Shape.STRING) Instant fetchedAt,
            String contentSha256,
            Completeness completeness) {
        public WebMetadata {
            URI url = parseRequestedUrl(requestedUrl);
            if (!("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))
                    || url.getHost() == null
                    || fetchedAt == null
                    || completeness == null
                    || contentSha256 == null
                    || !contentSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("INVALID_WEB_EVIDENCE_METADATA");
            }
        }

        private static URI parseRequestedUrl(String requestedUrl) {
            try {
                return new URI(requestedUrl == null ? "" : requestedUrl);
            } catch (URISyntaxException ex) {
                throw new IllegalArgumentException("INVALID_WEB_EVIDENCE_REQUESTED_URL");
            }
        }
    }

    public Evidence {
        if (id == null || !id.matches("E[1-9][0-9]*") || content == null) {
            throw new IllegalArgumentException("INVALID_EVIDENCE");
        }
        if (!((source == Source.LOCAL_KNOWLEDGE && local != null && web == null)
                || (source == Source.WEB && local == null && web != null))) {
            throw new IllegalArgumentException("EVIDENCE_SOURCE_METADATA_MISMATCH");
        }
        if (web != null && !web.contentSha256().equals(sha256(content))) {
            throw new IllegalArgumentException("EVIDENCE_CONTENT_HASH_MISMATCH");
        }
    }

    public static Evidence local(String id, String content, LocalMetadata metadata) {
        return new Evidence(id, Source.LOCAL_KNOWLEDGE, content, metadata, null);
    }

    public static Evidence web(
            String id,
            String content,
            String requestedUrl,
            String title,
            Instant fetchedAt,
            Completeness completeness) {
        return new Evidence(
                id,
                Source.WEB,
                content,
                null,
                new WebMetadata(requestedUrl, title, fetchedAt, sha256(content), completeness));
    }

    private static String sha256(String content) {
        if (content == null) throw new IllegalArgumentException("INVALID_EVIDENCE");
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // 本地消费者沿用原有定位字段。
    public Long knowledgeBaseId() {
        return local.knowledgeBaseId();
    }

    public Long documentId() {
        return local.documentId();
    }

    public Long indexVersionId() {
        return local.indexVersionId();
    }

    public Long chunkId() {
        return local.chunkId();
    }

    public String headingPath() {
        return local.headingPath();
    }

    public int sourceStart() {
        return local.sourceStart();
    }

    public int sourceEnd() {
        return local.sourceEnd();
    }
}
