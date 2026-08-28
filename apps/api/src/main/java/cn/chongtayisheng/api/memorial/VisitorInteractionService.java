package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VisitorInteractionService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ZoneId PRODUCT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> RISK_LEVELS = Set.of("L0", "L1", "L2", "L3", "C1");

    private final NamedParameterJdbcTemplate jdbc;
    private final MemorialApplicationService memorials;
    private final IdGenerator idGenerator;
    private final TextCipher cipher;
    private final ShareProperties shareProperties;
    private final Clock clock;

    public VisitorInteractionService(
            NamedParameterJdbcTemplate jdbc,
            MemorialApplicationService memorials,
            IdGenerator idGenerator,
            TextCipher cipher,
            ShareProperties shareProperties,
            Clock clock) {
        this.jdbc = jdbc;
        this.memorials = memorials;
        this.idGenerator = idGenerator;
        this.cipher = cipher;
        this.shareProperties = shareProperties;
        this.clock = clock;
    }

    @Transactional
    public GuestSessionView createSession(String shareToken, String remoteAddress, String userAgent) {
        var link = requireCommentLink(shareToken);
        var ipHash = hash("ip:" + safe(remoteAddress, 128));
        var recent = jdbc.queryForObject("""
                SELECT count(*) FROM guest_session
                 WHERE share_link_id = :shareLinkId AND ip_hash = :ipHash
                   AND created_at > now() - interval '1 hour'
                """, Map.of("shareLinkId", link.shareLinkId(), "ipHash", ipHash), Integer.class);
        if (recent != null && recent >= 20) {
            throw rateLimited("访客会话创建过于频繁，请稍后再试");
        }
        var rawToken = randomToken();
        var id = idGenerator.next();
        var now = clock.instant();
        var expiresAt = now.plusSeconds(30 * 60);
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("shareLinkId", link.shareLinkId());
        params.put("memorialId", link.memorialId());
        params.put("tokenHash", hash("guest:" + rawToken));
        params.put("ipHash", ipHash);
        params.put("userAgentHash", hashNullable("ua:", userAgent));
        params.put("expiresAt", Timestamp.from(expiresAt));
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO guest_session (
                    id, share_link_id, memorial_id, token_hash, ip_hash, user_agent_hash,
                    expires_at, last_seen_at, created_at)
                VALUES (
                    :id, :shareLinkId, :memorialId, :tokenHash, :ipHash, :userAgentHash,
                    :expiresAt, :now, :now)
                """, params);
        return new GuestSessionView(rawToken, expiresAt, link.memorialId(), link.scope());
    }

    @Transactional
    public CandleView offerCandle(String guestToken) {
        var guest = requireGuest(guestToken);
        var today = clock.instant().atZone(PRODUCT_ZONE).toLocalDate();
        var inserted = jdbc.update("""
                INSERT INTO visitor_candle (
                    id, memorial_id, share_link_id, guest_session_id, offered_on, created_at)
                VALUES (:id, :memorialId, :shareLinkId, :guestSessionId, :offeredOn, :now)
                ON CONFLICT (memorial_id, guest_session_id, offered_on) DO NOTHING
                """, Map.of(
                "id", idGenerator.next(), "memorialId", guest.memorialId(),
                "shareLinkId", guest.shareLinkId(), "guestSessionId", guest.guestSessionId(),
                "offeredOn", today, "now", Timestamp.from(clock.instant())));
        return new CandleView(candleCount(guest.memorialId()), inserted == 0, today);
    }

    @Transactional
    public CreatedMessageView createMessage(String guestToken, String nickname, String body) {
        validateMessage(nickname, body);
        var guest = requireGuest(guestToken);
        var recent = jdbc.queryForObject("""
                SELECT count(*) FROM visitor_message
                 WHERE guest_session_id = :guestSessionId
                   AND created_at > now() - interval '1 hour'
                   AND status <> 'DELETED'
                """, Map.of("guestSessionId", guest.guestSessionId()), Integer.class);
        if (recent != null && recent >= 3) {
            throw rateLimited("每位访客每小时最多留言3次");
        }
        var id = idGenerator.next();
        var now = clock.instant();
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("memorialId", guest.memorialId());
        params.put("shareLinkId", guest.shareLinkId());
        params.put("guestSessionId", guest.guestSessionId());
        params.put("nickname", encryptNullable(nickname));
        params.put("body", cipher.encrypt(body.trim()));
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO visitor_message (
                    id, memorial_id, share_link_id, guest_session_id,
                    nickname_ciphertext, body_ciphertext, status, created_at, updated_at)
                VALUES (
                    :id, :memorialId, :shareLinkId, :guestSessionId,
                    :nickname, :body, 'PENDING', :now, :now)
                """, params);
        enqueueModeration(id, 0, "visitor-message-moderation:" + id + ":0");
        return new CreatedMessageView(id, "PENDING", "留言已提交，审核通过后会公开显示", now);
    }

    @Transactional
    public ReportView reportMessage(String guestToken, UUID messageId, String reason) {
        if (reason != null && reason.length() > 200) {
            throw validation("举报原因不能超过200个字符");
        }
        var guest = requireGuest(guestToken);
        var exists = jdbc.queryForObject("""
                SELECT count(*) FROM visitor_message
                 WHERE id = :messageId AND memorial_id = :memorialId AND status IN ('PASSED','PENDING')
                """, Map.of("messageId", messageId, "memorialId", guest.memorialId()), Integer.class);
        if (exists == null || exists == 0) {
            throw new BusinessException("VISITOR_MESSAGE_NOT_FOUND", "留言不存在", 404);
        }
        try {
            var reportParams = new HashMap<String, Object>();
            reportParams.put("id", idGenerator.next());
            reportParams.put("messageId", messageId);
            reportParams.put("guestSessionId", guest.guestSessionId());
            reportParams.put("reason", encryptNullable(reason));
            reportParams.put("now", Timestamp.from(clock.instant()));
            jdbc.update("""
                    INSERT INTO visitor_message_report (
                        id, message_id, guest_session_id, reason_ciphertext, created_at)
                    VALUES (:id, :messageId, :guestSessionId, :reason, :now)
                    """, reportParams);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException("MESSAGE_ALREADY_REPORTED", "你已经举报过这条留言", 409);
        }
        var row = jdbc.queryForMap("""
                UPDATE visitor_message
                   SET report_count = report_count + 1,
                       status = CASE WHEN report_count + 1 >= 3 THEN 'PENDING' ELSE status END,
                       version = CASE WHEN report_count + 1 >= 3 THEN version + 1 ELSE version END,
                       updated_at = now()
                 WHERE id = :messageId
                RETURNING report_count, version, status
                """, Map.of("messageId", messageId));
        var count = ((Number) row.get("report_count")).intValue();
        if (count == 3) {
            var version = ((Number) row.get("version")).intValue();
            enqueueModeration(messageId, version, "visitor-message-report-review:" + messageId + ":" + version);
        }
        return new ReportView(messageId, count, (String) row.get("status"));
    }

    @Transactional(readOnly = true)
    public PublicInteractionView publicSummary(UUID memorialId) {
        var messages = jdbc.query("""
                SELECT id, nickname_ciphertext, body_ciphertext, created_at
                  FROM visitor_message
                 WHERE memorial_id = :memorialId AND status = 'PASSED'
                 ORDER BY created_at DESC
                 LIMIT 50
                """, Map.of("memorialId", memorialId), (rs, rowNum) -> new PublicMessageView(
                (UUID) rs.getObject("id"),
                defaultNickname(cipher.decrypt(rs.getBytes("nickname_ciphertext"))),
                cipher.decrypt(rs.getBytes("body_ciphertext")),
                rs.getTimestamp("created_at").toInstant()));
        return new PublicInteractionView(candleCount(memorialId), messages);
    }

    @Transactional(readOnly = true)
    public List<OwnerMessageView> ownerMessages(UUID ownerId, UUID memorialId) {
        memorials.getOwned(memorialId, ownerId);
        return jdbc.query("""
                SELECT id, nickname_ciphertext, body_ciphertext, status,
                       moderation_risk_level, rejection_reason_ciphertext,
                       report_count, moderated_at, created_at, version
                  FROM visitor_message
                 WHERE memorial_id = :memorialId AND status <> 'DELETED'
                 ORDER BY created_at DESC
                 LIMIT 200
                """, Map.of("memorialId", memorialId), (rs, rowNum) -> new OwnerMessageView(
                (UUID) rs.getObject("id"), defaultNickname(cipher.decrypt(rs.getBytes("nickname_ciphertext"))),
                cipher.decrypt(rs.getBytes("body_ciphertext")), rs.getString("status"),
                rs.getString("moderation_risk_level"), cipher.decrypt(rs.getBytes("rejection_reason_ciphertext")),
                rs.getInt("report_count"),
                rs.getTimestamp("moderated_at") == null ? null : rs.getTimestamp("moderated_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), rs.getInt("version")));
    }

    @Transactional
    public void deleteMessage(UUID ownerId, UUID memorialId, UUID messageId) {
        memorials.getOwned(memorialId, ownerId);
        var updated = jdbc.update("""
                UPDATE visitor_message
                   SET status = 'DELETED', updated_at = now(), version = version + 1
                 WHERE id = :messageId AND memorial_id = :memorialId AND status <> 'DELETED'
                """, Map.of("messageId", messageId, "memorialId", memorialId));
        if (updated != 1) {
            throw new BusinessException("VISITOR_MESSAGE_NOT_FOUND", "留言不存在", 404);
        }
        jdbc.update("""
                INSERT INTO visitor_message_moderation_event (
                    id, message_id, actor_id, source, decision, rule_version, created_at)
                VALUES (:id, :messageId, :actorId, 'OWNER', 'DELETED', 'owner-delete-v1', now())
                """, Map.of("id", idGenerator.next(), "messageId", messageId, "actorId", ownerId));
    }

    @Transactional
    public ModerationView moderate(UUID actorId, UUID messageId, ModerationCommand command) {
        validateModeration(command);
        var decision = command.decision().trim().toUpperCase(Locale.ROOT);
        var risk = command.riskLevel().trim().toUpperCase(Locale.ROOT);
        var reason = encryptNullable(command.reason());
        var moderationParams = new HashMap<String, Object>();
        moderationParams.put("decision", decision);
        moderationParams.put("risk", risk);
        moderationParams.put("reason", reason);
        moderationParams.put("now", Timestamp.from(clock.instant()));
        moderationParams.put("messageId", messageId);
        var updated = jdbc.update("""
                UPDATE visitor_message
                   SET status = :decision, moderation_risk_level = :risk,
                       rejection_reason_ciphertext = :reason, moderated_at = :now,
                       updated_at = :now, version = version + 1
                 WHERE id = :messageId AND status <> 'DELETED'
                """, moderationParams);
        if (updated != 1) {
            throw new BusinessException("VISITOR_MESSAGE_NOT_FOUND", "留言不存在", 404);
        }
        moderationParams.put("id", idGenerator.next());
        moderationParams.put("actorId", actorId);
        moderationParams.put("ruleVersion", command.ruleVersion() == null ? "manual-v1" : command.ruleVersion());
        jdbc.update("""
                INSERT INTO visitor_message_moderation_event (
                    id, message_id, actor_id, source, decision, risk_level,
                    reason_ciphertext, rule_version, created_at)
                VALUES (
                    :id, :messageId, :actorId, 'MANUAL', :decision, :risk,
                    :reason, :ruleVersion, now())
                """, moderationParams);
        return new ModerationView(messageId, decision, risk, command.reason(), clock.instant());
    }

    private CommentLink requireCommentLink(String rawToken) {
        if (rawToken == null || rawToken.length() < 32 || rawToken.length() > 128) throw invalidShare();
        var rows = jdbc.query("""
                SELECT s.id, s.memorial_id, s.scope
                  FROM share_link s JOIN memorial m ON m.id = s.memorial_id
                 WHERE s.token_hash = :tokenHash AND s.revoked_at IS NULL
                   AND (s.expires_at IS NULL OR s.expires_at > now())
                   AND s.scope = 'VIEW_COMMENT'
                   AND m.status = 'ACTIVE' AND m.privacy_level = 'LINK'
                """, Map.of("tokenHash", hash(rawToken)), (rs, rowNum) -> new CommentLink(
                (UUID) rs.getObject("id"), (UUID) rs.getObject("memorial_id"), rs.getString("scope")));
        if (rows.isEmpty()) throw new BusinessException(
                "SHARE_INTERACTION_NOT_ALLOWED", "该分享链接不可进行访客互动", 403);
        return rows.getFirst();
    }

    private GuestRow requireGuest(String rawToken) {
        if (rawToken == null || rawToken.length() < 32 || rawToken.length() > 128) throw invalidGuest();
        var rows = jdbc.query("""
                SELECT g.id, g.share_link_id, g.memorial_id
                  FROM guest_session g
                  JOIN share_link s ON s.id = g.share_link_id
                  JOIN memorial m ON m.id = g.memorial_id
                 WHERE g.token_hash = :tokenHash AND g.revoked_at IS NULL AND g.expires_at > now()
                   AND s.revoked_at IS NULL AND (s.expires_at IS NULL OR s.expires_at > now())
                   AND s.scope = 'VIEW_COMMENT'
                   AND m.status = 'ACTIVE' AND m.privacy_level = 'LINK'
                """, Map.of("tokenHash", hash("guest:" + rawToken)), (rs, rowNum) -> new GuestRow(
                (UUID) rs.getObject("id"), (UUID) rs.getObject("share_link_id"),
                (UUID) rs.getObject("memorial_id")));
        if (rows.isEmpty()) throw invalidGuest();
        var guest = rows.getFirst();
        jdbc.update("UPDATE guest_session SET last_seen_at = now() WHERE id = :id", Map.of("id", guest.guestSessionId()));
        return guest;
    }

    private int candleCount(UUID memorialId) {
        var count = jdbc.queryForObject(
                "SELECT count(*) FROM visitor_candle WHERE memorial_id = :memorialId",
                Map.of("memorialId", memorialId), Integer.class);
        return count == null ? 0 : count;
    }

    private void enqueueModeration(UUID messageId, int version, String idempotencyKey) {
        jdbc.update("""
                INSERT INTO async_task (
                    id, task_type, idempotency_key, payload, status, run_after, created_at, updated_at)
                VALUES (
                    :id, 'VISITOR_MESSAGE_MODERATION_REQUESTED', :key,
                    jsonb_build_object('message_id', CAST(:messageId AS text), 'content_version', :version),
                    'PENDING', now(), now(), now())
                ON CONFLICT (idempotency_key) DO NOTHING
                """, Map.of(
                "id", idGenerator.next(), "key", idempotencyKey,
                "messageId", messageId, "version", version));
    }

    private byte[] hash(String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(shareProperties.tokenPepper().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to hash visitor credential", exception);
        }
    }

    private byte[] hashNullable(String prefix, String value) {
        return value == null || value.isBlank() ? null : hash(prefix + safe(value, 512));
    }

    private byte[] encryptNullable(String value) {
        return value == null || value.isBlank() ? null : cipher.encrypt(value.trim());
    }

    private static String randomToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String safe(String value, int max) {
        if (value == null) return "unknown";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String defaultNickname(String value) {
        return value == null || value.isBlank() ? "一位朋友" : value;
    }

    private static void validateMessage(String nickname, String body) {
        if (nickname != null && nickname.strip().length() > 20) throw validation("访客称呼不能超过20个字符");
        if (body == null || body.isBlank()) throw validation("留言内容不能为空");
        if (body.strip().length() > 300) throw validation("留言内容不能超过300个字符");
    }

    private static void validateModeration(ModerationCommand command) {
        if (command == null || command.decision() == null || command.riskLevel() == null) {
            throw validation("审核决定和风险等级不能为空");
        }
        var decision = command.decision().trim().toUpperCase(Locale.ROOT);
        var risk = command.riskLevel().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PASSED", "REJECTED").contains(decision) || !RISK_LEVELS.contains(risk)) {
            throw validation("审核决定或风险等级无效");
        }
        if (decision.equals("PASSED") && !risk.equals("L0")) throw validation("只有L0内容可以审核通过");
        if (decision.equals("REJECTED") && (command.reason() == null || command.reason().isBlank())) {
            throw validation("驳回时必须填写原因");
        }
        if (command.reason() != null && command.reason().length() > 500) throw validation("审核原因不能超过500个字符");
    }

    private static BusinessException validation(String message) {
        return new BusinessException("VALIDATION_FAILED", message, 422);
    }

    private static BusinessException rateLimited(String message) {
        return new BusinessException("RATE_LIMITED", message, 429);
    }

    private static BusinessException invalidShare() {
        return new BusinessException("SHARE_LINK_INVALID", "分享链接无效、已过期或已撤销", 410);
    }

    private static BusinessException invalidGuest() {
        return new BusinessException("GUEST_SESSION_INVALID", "访客会话无效或已过期，请刷新纪念页", 401);
    }

    public record GuestSessionView(String guestToken, Instant expiresAt, UUID memorialId, String scope) {}
    public record CandleView(int candleCount, boolean alreadyOfferedToday, java.time.LocalDate offeredOn) {}
    public record CreatedMessageView(UUID id, String status, String notice, Instant createdAt) {}
    public record ReportView(UUID messageId, int reportCount, String status) {}
    public record PublicInteractionView(int candleCount, List<PublicMessageView> messages) {}
    public record PublicMessageView(UUID id, String nickname, String body, Instant createdAt) {}
    public record OwnerMessageView(
            UUID id, String nickname, String body, String status, String moderationRiskLevel,
            String rejectionReason, int reportCount, Instant moderatedAt, Instant createdAt, int version) {}
    public record ModerationCommand(String decision, String riskLevel, String reason, String ruleVersion) {}
    public record ModerationView(UUID messageId, String decision, String riskLevel, String reason, Instant moderatedAt) {}

    private record CommentLink(UUID shareLinkId, UUID memorialId, String scope) {}
    private record GuestRow(UUID guestSessionId, UUID shareLinkId, UUID memorialId) {}
}
