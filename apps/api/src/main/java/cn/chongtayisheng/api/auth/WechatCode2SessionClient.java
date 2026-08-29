package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.common.api.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Locale;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class WechatCode2SessionClient {
    private final AuthProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public WechatCode2SessionClient(AuthProperties properties, ObjectMapper objectMapper) {
        this(properties, restClient(properties), objectMapper);
    }

    WechatCode2SessionClient(AuthProperties properties, RestClient restClient, ObjectMapper objectMapper) {
        this.properties = properties;
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    public WechatSession exchange(String code) {
        if (code == null || code.isBlank()) {
            throw new BusinessException("VALIDATION_FAILED", "微信登录 code 不能为空", 422);
        }
        var mode = properties.wechatLoginMode().trim().toLowerCase(Locale.ROOT);
        if ("local".equals(mode)) {
            return new WechatSession(
                    "local:" + properties.wechatAppId() + ":" + code.trim(),
                    "local-session-key:" + code.trim(),
                    null);
        }
        if (!"wechat".equals(mode)) {
            throw new IllegalStateException("Unsupported wechat login mode: " + properties.wechatLoginMode());
        }
        requireWechatCredentials();
        try {
            var responseBody = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/sns/jscode2session")
                            .queryParam("appid", properties.wechatAppId())
                            .queryParam("secret", properties.wechatAppSecret())
                            .queryParam("js_code", code.trim())
                            .queryParam("grant_type", "authorization_code")
                            .build())
                    .retrieve()
                    .body(String.class);
            var response = parseResponse(responseBody);
            if (response.errcode() != null && response.errcode() != 0) {
                throw mapWechatError(response);
            }
            if (response.openid() == null || response.openid().isBlank()
                    || response.sessionKey() == null || response.sessionKey().isBlank()) {
                throw new BusinessException("WECHAT_LOGIN_UNAVAILABLE", "微信登录返回数据不完整", 503);
            }
            return new WechatSession(response.openid(), response.sessionKey(), response.unionid());
        } catch (BusinessException exception) {
            throw exception;
        } catch (RestClientException exception) {
            if (hasTimeoutCause(exception)) {
                throw new BusinessException("WECHAT_LOGIN_TIMEOUT", "微信登录超时，请稍后再试", 504);
            }
            throw new BusinessException("WECHAT_LOGIN_UNAVAILABLE", "微信登录暂时不可用，请稍后再试", 503);
        }
    }

    private WechatResponse parseResponse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new BusinessException("WECHAT_LOGIN_UNAVAILABLE", "微信登录暂时不可用，请稍后再试", 503);
        }
        try {
            return objectMapper.readValue(responseBody, WechatResponse.class);
        } catch (JsonProcessingException exception) {
            throw new BusinessException("WECHAT_LOGIN_UNAVAILABLE", "微信登录返回数据无法识别", 503);
        }
    }

    private void requireWechatCredentials() {
        if (properties.wechatAppId() == null || properties.wechatAppId().isBlank()
                || properties.wechatAppSecret() == null || properties.wechatAppSecret().isBlank()) {
            throw new IllegalStateException("APP_WECHAT_APP_ID and APP_WECHAT_APP_SECRET are required in wechat mode");
        }
    }

    private static BusinessException mapWechatError(WechatResponse response) {
        return switch (response.errcode()) {
            case -1, 45011 -> new BusinessException(
                    "WECHAT_LOGIN_RETRY_LATER",
                    "微信登录繁忙，请稍后再试",
                    503);
            case 40029, 40163 -> new BusinessException(
                    "WECHAT_CODE_INVALID",
                    "微信登录凭证无效，请重新打开小程序后再试",
                    401);
            default -> new BusinessException(
                    "WECHAT_LOGIN_FAILED",
                    "微信登录失败，请稍后再试",
                    502);
        };
    }

    private static boolean hasTimeoutCause(Throwable throwable) {
        var cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static RestClient restClient(AuthProperties properties) {
        var timeout = properties.wechatRequestTimeout() == null
                ? Duration.ofSeconds(3)
                : properties.wechatRequestTimeout();
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(timeout);
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder()
                .baseUrl(properties.wechatApiBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    public record WechatSession(String openid, String sessionKey, String unionid) {
    }

    record WechatResponse(
            String openid,
            @com.fasterxml.jackson.annotation.JsonProperty("session_key") String sessionKey,
            String unionid,
            Integer errcode,
            String errmsg) {
    }
}
