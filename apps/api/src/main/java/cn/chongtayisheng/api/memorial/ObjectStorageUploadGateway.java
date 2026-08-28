package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.common.api.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class ObjectStorageUploadGateway {
    private final StorageProperties properties;

    public ObjectStorageUploadGateway(StorageProperties properties) {
        this.properties = properties;
    }

    public PreparedUpload prepare(
            UUID intentId,
            String objectKey,
            String contentType,
            long byteSize,
            Instant expiresAt) {
        return new PreparedUpload(
                properties.provider(),
                joinUrl(properties.uploadBaseUrl(), objectKey),
                Map.of(
                        "Content-Type", contentType,
                        "X-Upload-Intent-Id", intentId.toString()),
                sign(intentId, objectKey, byteSize, expiresAt));
    }

    public void verifyCompletion(
            UUID intentId,
            String objectKey,
            long byteSize,
            Instant expiresAt,
            String completionProof) {
        if (completionProof == null || completionProof.isBlank()) {
            throw new BusinessException("UPLOAD_PROOF_INVALID", "上传完成证明不能为空", 422);
        }
        var expected = sign(intentId, objectKey, byteSize, expiresAt);
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                completionProof.getBytes(StandardCharsets.US_ASCII))) {
            throw new BusinessException("UPLOAD_PROOF_INVALID", "上传完成证明校验失败", 403);
        }
    }

    public String displayUrl(String objectKey) {
        return joinUrl(properties.displayBaseUrl(), objectKey);
    }

    private String sign(UUID intentId, String objectKey, long byteSize, Instant expiresAt) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    properties.callbackSigningKey().getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            var value = intentId + "|" + objectKey + "|" + byteSize + "|" + expiresAt.getEpochSecond();
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to sign upload intent", exception);
        }
    }

    private static String joinUrl(String baseUrl, String objectKey) {
        return baseUrl.replaceAll("/+$", "") + "/" + objectKey;
    }

    public record PreparedUpload(
            String provider,
            String uploadUrl,
            Map<String, String> uploadHeaders,
            String completionProof) {
    }
}
