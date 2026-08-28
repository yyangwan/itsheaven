package cn.chongtayisheng.api.config;

import cn.chongtayisheng.common.api.BusinessException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class IdempotencyService {
    private final NamedParameterJdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public IdempotencyService(
            NamedParameterJdbcTemplate jdbc,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public <T> T execute(
            String key,
            UUID actorId,
            String operation,
            Object request,
            Supplier<T> action,
            Function<T, UUID> targetId,
            Function<UUID, T> replay) {
        validateKey(key);
        var requestHash = hash(request);
        var parameters = Map.<String, Object>of(
                "key", key,
                "actorId", actorId,
                "operation", operation,
                "requestHash", requestHash);
        jdbc.update("""
                INSERT INTO idempotency_record (
                    idempotency_key, actor_id, operation, request_hash, expires_at)
                VALUES (:key, :actorId, :operation, :requestHash, now() + interval '24 hours')
                ON CONFLICT (idempotency_key) DO NOTHING
                """, parameters);

        var record = jdbc.queryForObject("""
                SELECT actor_id, operation, request_hash, target_id
                  FROM idempotency_record
                 WHERE idempotency_key = :key
                 FOR UPDATE
                """, Map.of("key", key), (resultSet, rowNumber) -> new Record(
                resultSet.getObject("actor_id", UUID.class),
                resultSet.getString("operation"),
                resultSet.getBytes("request_hash"),
                resultSet.getObject("target_id", UUID.class)));
        if (record == null) {
            throw new IllegalStateException("Idempotency record was not created");
        }
        if (!record.actorId().equals(actorId)
                || !record.operation().equals(operation)
                || !Arrays.equals(record.requestHash(), requestHash)) {
            throw new BusinessException(
                    "IDEMPOTENCY_KEY_REUSED",
                    "该幂等键已用于其他请求，请更换后重试",
                    409);
        }
        if (record.targetId() != null) {
            return replay.apply(record.targetId());
        }

        var result = action.get();
        jdbc.update("""
                UPDATE idempotency_record
                   SET target_id = :targetId, response_status = 201,
                       response_body = CAST(:responseBody AS jsonb)
                 WHERE idempotency_key = :key
                """, Map.of(
                "targetId", targetId.apply(result),
                "responseBody", "{\"completed\":true}",
                "key", key));
        return result;
    }

    private byte[] hash(Object request) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(objectMapper.writeValueAsBytes(request));
        } catch (NoSuchAlgorithmException | java.io.IOException exception) {
            throw new IllegalStateException("Could not calculate idempotency request hash", exception);
        }
    }

    private static void validateKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128
                || !key.matches("[A-Za-z0-9._:-]+")) {
            throw new BusinessException(
                    "IDEMPOTENCY_KEY_REQUIRED",
                    "写请求必须提供有效的 Idempotency-Key",
                    400);
        }
    }

    private record Record(UUID actorId, String operation, byte[] requestHash, UUID targetId) {
    }
}
