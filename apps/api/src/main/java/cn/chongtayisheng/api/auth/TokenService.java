package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.common.api.BusinessException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

@Service
public class TokenService {
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
    private final AuthProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public TokenService(AuthProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public String issueAccessToken(CurrentActor actor) {
        var expiresAt = clock.instant().plus(properties.accessTokenTtl());
        var payload = new LinkedHashMap<String, Object>();
        payload.put("sub", actor.actorId().toString());
        payload.put("typ", actor.type().name());
        payload.put("sid", actor.sessionId().toString());
        payload.put("roles", actor.roles() == null ? List.of() : actor.roles());
        payload.put("exp", expiresAt.getEpochSecond());
        return sign(Map.of("alg", "HS256", "typ", "JWT"), payload);
    }

    public CurrentActor verifyAccessToken(String token) {
        try {
            var parts = token.split("\\.");
            if (parts.length != 3) {
                throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
            }
            var signed = parts[0] + "." + parts[1];
            var expected = URL_ENCODER.encodeToString(hmac(signed.getBytes(StandardCharsets.UTF_8)));
            if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), parts[2].getBytes(StandardCharsets.UTF_8))) {
                throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
            }
            Map<String, Object> payload = objectMapper.readValue(
                    URL_DECODER.decode(parts[1]), new TypeReference<>() {});
            var expiresAt = Instant.ofEpochSecond(((Number) payload.get("exp")).longValue());
            if (!expiresAt.isAfter(clock.instant())) {
                throw new BusinessException("AUTH_REQUIRED", "会话已过期，请重新登录", 401);
            }
            @SuppressWarnings("unchecked")
            var roles = (List<String>) payload.getOrDefault("roles", List.of());
            return new CurrentActor(
                    CurrentActor.ActorType.valueOf((String) payload.get("typ")),
                    UUID.fromString((String) payload.get("sub")),
                    UUID.fromString((String) payload.get("sid")),
                    List.copyOf(roles));
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
        }
    }

    public String newRefreshToken() {
        var bytes = new byte[32];
        random.nextBytes(bytes);
        return "rft_" + URL_ENCODER.encodeToString(bytes);
    }

    public byte[] hashToken(String token) {
        return sha256(token);
    }

    public Instant accessExpiresAt() {
        return clock.instant().plus(properties.accessTokenTtl());
    }

    public Instant refreshExpiresAt() {
        return clock.instant().plus(properties.refreshTokenTtl());
    }

    public long accessTokenTtlSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }

    private String sign(Object header, Object payload) {
        try {
            var encodedHeader = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(header));
            var encodedPayload = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(payload));
            var signed = encodedHeader + "." + encodedPayload;
            return signed + "." + URL_ENCODER.encodeToString(hmac(signed.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not issue access token", exception);
        }
    }

    private byte[] hmac(byte[] value) {
        var key = properties.tokenSigningKey();
        if (key == null || key.length() < 32) {
            throw new IllegalStateException("APP_TOKEN_SIGNING_KEY must be at least 32 characters");
        }
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not sign token", exception);
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
