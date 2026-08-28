package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MediaModerationService {
    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator idGenerator;
    private final TextCipher cipher;
    private final Clock clock;

    public MediaModerationService(
            NamedParameterJdbcTemplate jdbc,
            IdGenerator idGenerator,
            TextCipher cipher,
            Clock clock) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
        this.cipher = cipher;
        this.clock = clock;
    }

    @Transactional
    public ModerationResultView record(UUID actorId, UUID mediaId, ModerationResultCommand command) {
        validate(command);
        var media = jdbc.query("""
                SELECT memorial_id, status
                  FROM media_asset
                 WHERE id = :mediaId AND status <> 'DELETED'
                 FOR UPDATE
                """, Map.of("mediaId", mediaId), (rs, rowNum) -> new MediaRow(
                (UUID) rs.getObject("memorial_id"), rs.getString("status")));
        if (media.isEmpty()) {
            throw new BusinessException("MEDIA_NOT_FOUND", "媒体不存在", 404);
        }
        var decision = command.decision().trim().toUpperCase(Locale.ROOT);
        var riskLevel = command.riskLevel().trim().toUpperCase(Locale.ROOT);
        var source = command.source() == null || command.source().isBlank()
                ? "MANUAL" : command.source().trim().toUpperCase(Locale.ROOT);
        var now = clock.instant();
        var params = new HashMap<String, Object>();
        params.put("mediaId", mediaId);
        params.put("status", decision.equals("PASSED") ? "READY" : "REJECTED");
        params.put("decision", decision);
        params.put("riskLevel", riskLevel);
        params.put("source", source);
        params.put("reasonCiphertext", encryptNullable(command.reason()));
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                UPDATE media_asset
                   SET status = :status, moderation_status = :decision,
                       moderation_risk_level = :riskLevel, moderation_source = :source,
                       rejection_reason_ciphertext = :reasonCiphertext,
                       moderated_at = :now, updated_at = :now, version = version + 1
                 WHERE id = :mediaId
                """, params);
        if (decision.equals("REJECTED")) {
            jdbc.update("""
                    UPDATE pet_profile
                       SET cover_media_id = NULL, updated_at = :now
                     WHERE cover_media_id = :mediaId
                    """, params);
        }
        params.put("eventId", idGenerator.next());
        params.put("actorId", actorId);
        params.put("ruleVersion", blankToNull(command.ruleVersion()));
        params.put("providerResultDigest", blankToNull(command.providerResultDigest()));
        jdbc.update("""
                INSERT INTO media_moderation_event (
                    id, media_id, actor_id, source, decision, risk_level,
                    reason_ciphertext, rule_version, provider_result_digest, created_at)
                VALUES (
                    :eventId, :mediaId, :actorId, :source, :decision, :riskLevel,
                    :reasonCiphertext, :ruleVersion, :providerResultDigest, :now)
                """, params);
        return new ModerationResultView(mediaId, decision, riskLevel, source, command.reason(), now);
    }

    private byte[] encryptNullable(String value) {
        return value == null || value.isBlank() ? null : cipher.encrypt(value.trim());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void validate(ModerationResultCommand command) {
        if (command == null || command.decision() == null || command.riskLevel() == null) {
            throw new BusinessException("VALIDATION_FAILED", "审核决定和风险等级不能为空", 422);
        }
        var decision = command.decision().trim().toUpperCase(Locale.ROOT);
        var risk = command.riskLevel().trim().toUpperCase(Locale.ROOT);
        if (!decision.equals("PASSED") && !decision.equals("REJECTED")) {
            throw new BusinessException("VALIDATION_FAILED", "审核决定只支持PASSED或REJECTED", 422);
        }
        if (!java.util.Set.of("L0", "L1", "L2", "L3", "C1").contains(risk)) {
            throw new BusinessException("VALIDATION_FAILED", "风险等级无效", 422);
        }
        if (decision.equals("PASSED") && !risk.equals("L0")) {
            throw new BusinessException("VALIDATION_FAILED", "只有L0内容可以审核通过", 422);
        }
        if (decision.equals("REJECTED") && (command.reason() == null || command.reason().isBlank())) {
            throw new BusinessException("VALIDATION_FAILED", "驳回时必须填写面向主人的原因", 422);
        }
        if (command.reason() != null && command.reason().length() > 500) {
            throw new BusinessException("VALIDATION_FAILED", "审核原因不能超过500个字符", 422);
        }
        if (command.source() != null && command.source().length() > 32) {
            throw new BusinessException("VALIDATION_FAILED", "审核来源不能超过32个字符", 422);
        }
    }

    public record ModerationResultCommand(
            String decision,
            String riskLevel,
            String reason,
            String source,
            String ruleVersion,
            String providerResultDigest) {
    }

    public record ModerationResultView(
            UUID mediaId,
            String decision,
            String riskLevel,
            String source,
            String reason,
            Instant moderatedAt) {
    }

    private record MediaRow(UUID memorialId, String status) {
    }
}
