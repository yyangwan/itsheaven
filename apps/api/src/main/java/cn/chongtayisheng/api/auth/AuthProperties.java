package cn.chongtayisheng.api.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.security")
public record AuthProperties(
        String dataEncryptionKey,
        String tokenSigningKey,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        String wechatLoginMode,
        String wechatAppId,
        String wechatAppSecret,
        String wechatApiBaseUrl,
        Duration wechatRequestTimeout) {
    public AuthProperties {
        if (accessTokenTtl == null) {
            accessTokenTtl = Duration.ofMinutes(15);
        }
        if (refreshTokenTtl == null) {
            refreshTokenTtl = Duration.ofDays(30);
        }
        if (wechatLoginMode == null || wechatLoginMode.isBlank()) {
            wechatLoginMode = "local";
        }
        if (wechatAppId == null || wechatAppId.isBlank()) {
            wechatAppId = "local-miniapp";
        }
        if (wechatApiBaseUrl == null || wechatApiBaseUrl.isBlank()) {
            wechatApiBaseUrl = "https://api.weixin.qq.com";
        }
        if (wechatRequestTimeout == null) {
            wechatRequestTimeout = Duration.ofSeconds(3);
        }
    }
}
