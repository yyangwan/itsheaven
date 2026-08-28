package cn.chongtayisheng.api.memorial;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.storage")
public record StorageProperties(
        String provider,
        String uploadBaseUrl,
        String displayBaseUrl,
        String callbackSigningKey,
        Duration uploadIntentTtl) {
    public StorageProperties {
        if (provider == null || provider.isBlank()) {
            provider = "local";
        }
        if (uploadBaseUrl == null || uploadBaseUrl.isBlank()) {
            uploadBaseUrl = "local://uploads";
        }
        if (displayBaseUrl == null || displayBaseUrl.isBlank()) {
            displayBaseUrl = "local://media";
        }
        if (callbackSigningKey == null || callbackSigningKey.length() < 32) {
            throw new IllegalArgumentException("app.storage.callback-signing-key must contain at least 32 characters");
        }
        if (uploadIntentTtl == null) {
            uploadIntentTtl = Duration.ofMinutes(15);
        }
        if (uploadIntentTtl.isZero() || uploadIntentTtl.isNegative()) {
            throw new IllegalArgumentException("app.storage.upload-intent-ttl must be positive");
        }
    }
}
