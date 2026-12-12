package com.lnjecit.knowledge.assistant.infrastructure.storage;

import com.lnjecit.knowledge.assistant.ingestion.task.TaskExecutionException;
import com.lnjecit.knowledge.assistant.ingestion.upload.UploadProperties;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MinioOriginalFileStore implements OriginalFileStore {
    private final MinioClient client;
    private final String bucket;
    private final int maxFileBytes;
    private final String missingCredential;

    public MinioOriginalFileStore(String endpoint, String accessKey, String secretKey, String bucket) {
        this(endpoint, accessKey, secretKey, bucket, new UploadProperties());
    }

    @Autowired
    public MinioOriginalFileStore(
            @Value("${assistant.minio.endpoint}") String endpoint,
            @Value("${assistant.minio.access-key}") String accessKey,
            @Value("${assistant.minio.secret-key}") String secretKey,
            @Value("${assistant.minio.bucket}") String bucket,
            UploadProperties uploads) {
        uploads.afterPropertiesSet();
        this.maxFileBytes = uploads.getMaxFileBytes();
        this.bucket = bucket;
        // 未配置凭据时允许离线启动，实际上传明确失败；构造客户端不进行网络请求。
        this.missingCredential = accessKey.isBlank()
                ? "assistant.minio.access-key"
                : secretKey.isBlank() ? "assistant.minio.secret-key" : null;
        this.client = missingCredential != null
                ? null
                : MinioClient.builder()
                        .endpoint(endpoint)
                        .credentials(accessKey, secretKey)
                        .httpClient(new okhttp3.OkHttpClient.Builder()
                                .connectTimeout(Duration.ofSeconds(5))
                                .readTimeout(Duration.ofSeconds(30))
                                .writeTimeout(Duration.ofSeconds(30))
                                .callTimeout(Duration.ofSeconds(60))
                                .build())
                        .build();
    }

    private MinioClient client() {
        if (client == null) throw new IllegalStateException("Object storage requires " + missingCredential);
        return client;
    }

    public void copy(String sourceKey, String targetKey) {
        if (sourceKey == null
                || !sourceKey.startsWith(ObjectKeyPrefixes.STAGING)
                || targetKey == null
                || !targetKey.startsWith(ObjectKeyPrefixes.ORIGINALS)
                || sourceKey.length() == ObjectKeyPrefixes.STAGING.length()
                || targetKey.length() == ObjectKeyPrefixes.ORIGINALS.length())
            throw new IllegalArgumentException("Invalid object copy prefixes");
        try {
            client().copyObject(CopyObjectArgs.builder()
                    .bucket(bucket)
                    .object(targetKey)
                    .source(CopySource.builder()
                            .bucket(bucket)
                            .object(sourceKey)
                            .build())
                    .build());
        } catch (Exception ex) {
            throw new IllegalStateException("Object copy failed", ex);
        }
    }

    public void put(String key, byte[] bytes) {
        try {
            client().putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(
                            new ByteArrayInputStream(bytes), bytes.length, -1)
                    .contentType("application/octet-stream")
                    .build());
        } catch (Exception ex) {
            throw new IllegalStateException("Object upload failed", ex);
        }
    }

    public byte[] read(String key) {
        try (InputStream stream = client().getObject(
                        GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            return readLimited(stream, maxFileBytes);
        } catch (Exception ex) {
            if (ex instanceof io.minio.errors.ErrorResponseException storage
                    && "NoSuchKey".equals(storage.errorResponse().code())) throw new MissingObjectException();
            if (ex instanceof SocketTimeoutException || ex instanceof ConnectException)
                throw new TaskExecutionException(TaskExecutionException.Code.INFRASTRUCTURE_TEMPORARY, ex);
            throw new IllegalStateException("Object read failed", ex);
        }
    }

    // 多读一个字节即可判定超限，避免损坏或异常对象耗尽堆内存。
    static byte[] readLimited(InputStream stream, int maximum) throws IOException {
        byte[] bytes = stream.readNBytes(maximum + 1);
        if (bytes.length > maximum) throw new IllegalStateException("Object exceeds upload limit");
        return bytes;
    }

    public void delete(String key) {
        try {
            client().removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(key)
                    .build());
        } catch (Exception ex) {
            throw new IllegalStateException("Object cleanup failed", ex);
        }
    }
}
