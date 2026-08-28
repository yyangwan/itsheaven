package cn.chongtayisheng.api.memorial;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.share")
public record ShareProperties(String tokenPepper) {
    public ShareProperties {
        if (tokenPepper == null || tokenPepper.length() < 32) {
            throw new IllegalArgumentException("app.share.token-pepper must contain at least 32 characters");
        }
    }
}
