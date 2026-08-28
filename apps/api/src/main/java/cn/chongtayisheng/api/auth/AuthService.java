package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.memorial.TextCipher;
import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private static final Duration HIGH_PRIVILEGE_TTL = Duration.ofMinutes(10);
    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator idGenerator;
    private final TokenService tokens;
    private final PasswordHasher passwordHasher;
    private final TotpService totp;
    private final TextCipher cipher;
    private final WechatCode2SessionClient wechat;
    private final Clock clock;

    public AuthService(
            NamedParameterJdbcTemplate jdbc,
            IdGenerator idGenerator,
            TokenService tokens,
            PasswordHasher passwordHasher,
            TotpService totp,
            TextCipher cipher,
            WechatCode2SessionClient wechat,
            Clock clock) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
        this.tokens = tokens;
        this.passwordHasher = passwordHasher;
        this.totp = totp;
        this.cipher = cipher;
        this.wechat = wechat;
        this.clock = clock;
    }

    @Transactional
    public AuthTokens loginMiniapp(String code, String nickname, String userAgent, String ip) {
        if (code == null || code.isBlank()) {
            throw new BusinessException("VALIDATION_FAILED", "微信登录 code 不能为空", 422);
        }
        var wechatSession = wechat.exchange(code);
        var openidHash = sha256(wechatSession.openid());
        var unionidHash = wechatSession.unionid() == null || wechatSession.unionid().isBlank()
                ? null
                : sha256(wechatSession.unionid());
        var encryptedSessionKey = cipher.encrypt(wechatSession.sessionKey());
        var userId = findUserByOpenidHash(openidHash);
        if (userId == null) {
            userId = idGenerator.next();
            var parameters = new HashMap<String, Object>();
            parameters.put("id", userId);
            parameters.put("openidHash", openidHash);
            parameters.put("unionidHash", unionidHash);
            parameters.put("sessionKey", encryptedSessionKey);
            parameters.put("displayName", nickname == null || nickname.isBlank() ? null : cipher.encrypt(nickname.trim()));
            jdbc.update("""
                    INSERT INTO app_user (
                        id, status, wechat_openid_hash, wechat_unionid_hash,
                        wechat_session_key_ciphertext, display_name_ciphertext)
                    VALUES (:id, 'ACTIVE', :openidHash, :unionidHash, :sessionKey, :displayName)
                    ON CONFLICT (wechat_openid_hash) WHERE wechat_openid_hash IS NOT NULL DO NOTHING
                    """, parameters);
            userId = findUserByOpenidHash(openidHash);
        } else {
            var parameters = new HashMap<String, Object>();
            parameters.put("id", userId);
            parameters.put("unionidHash", unionidHash);
            parameters.put("sessionKey", encryptedSessionKey);
            jdbc.update("""
                    UPDATE app_user
                       SET wechat_unionid_hash = COALESCE(:unionidHash, wechat_unionid_hash),
                           wechat_session_key_ciphertext = :sessionKey,
                           updated_at = now(),
                           version = version + 1
                     WHERE id = :id
                    """, parameters);
        }
        return createSession(CurrentActor.ActorType.USER, userId, List.of(), userAgent, ip);
    }

    @Transactional
    public AuthTokens loginStaff(String username, String password, String totpCode, String userAgent, String ip) {
        var staff = findStaff(username);
        if (staff == null || !passwordHasher.verify(password, staff.passwordHash())) {
            throw new BusinessException("AUTH_FAILED", "账号或密码错误", 401);
        }
        if (!"ACTIVE".equals(staff.status())) {
            throw new BusinessException("AUTH_FAILED", "账号不可用", 401);
        }
        if (staff.requireTotp()) {
            if (totpCode == null || totpCode.isBlank()) {
                throw new BusinessException("TOTP_REQUIRED", "请输入动态验证码", 401);
            }
            var secret = cipher.decrypt(staff.totpSecretCiphertext());
            if (!totp.verify(secret, totpCode)) {
                throw new BusinessException("AUTH_FAILED", "动态验证码错误", 401);
            }
        }
        return createSession(CurrentActor.ActorType.STAFF, staff.id(), roles(staff.roles()), userAgent, ip);
    }

    @Transactional
    public ReauthResult reauthenticateStaff(CurrentActor actor, String password, String totpCode) {
        if (actor.type() != CurrentActor.ActorType.STAFF) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号不能进行后台二次验证", 403);
        }
        var staff = findStaffById(actor.actorId());
        if (staff == null || !"ACTIVE".equals(staff.status()) || !passwordHasher.verify(password, staff.passwordHash())) {
            throw new BusinessException("AUTH_FAILED", "账号或密码错误", 401);
        }
        if (staff.requireTotp()) {
            if (totpCode == null || totpCode.isBlank()) {
                throw new BusinessException("TOTP_REQUIRED", "请输入动态验证码", 401);
            }
            if (staff.totpSecretCiphertext() == null) {
                throw new BusinessException("AUTH_FAILED", "动态验证码未初始化", 401);
            }
            var secret = cipher.decrypt(staff.totpSecretCiphertext());
            if (!totp.verify(secret, totpCode)) {
                throw new BusinessException("AUTH_FAILED", "动态验证码错误", 401);
            }
        }
        var privilegedUntil = clock.instant().plus(HIGH_PRIVILEGE_TTL);
        jdbc.update("""
                UPDATE user_session
                   SET privileged_until = :privilegedUntil
                 WHERE id = :sessionId
                   AND actor_type = 'STAFF'
                   AND actor_id = :actorId
                   AND revoked_at IS NULL
                   AND access_expires_at > now()
                """, Map.of(
                "privilegedUntil", Timestamp.from(privilegedUntil),
                "sessionId", actor.sessionId(),
                "actorId", actor.actorId()));
        return new ReauthResult(privilegedUntil);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthTokens refresh(String refreshToken, String userAgent, String ip) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
        }
        var hash = tokens.hashToken(refreshToken);
        var session = findSession(hash);
        if (session == null) {
            throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
        }
        if (session.revokedAt() != null) {
            revokeFamily(session.refreshFamilyId(), "REUSE_DETECTED");
            throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
        }
        if (!session.refreshExpiresAt().isAfter(clock.instant())) {
            revokeFamily(session.refreshFamilyId(), "EXPIRED");
            throw new BusinessException("AUTH_REQUIRED", "会话已失效，请重新登录", 401);
        }
        jdbc.update("""
                UPDATE user_session
                   SET revoked_at = now(), revoke_reason = 'ROTATED'
                 WHERE id = :id AND revoked_at IS NULL
                """, Map.of("id", session.id()));
        return createSession(
                session.actorType(),
                session.actorId(),
                session.roles(),
                userAgent,
                ip,
                session.refreshFamilyId(),
                session.id());
    }

    private void revokeFamily(UUID familyId, String reason) {
        jdbc.update("""
                UPDATE user_session
                   SET revoked_at = now(), revoke_reason = :reason
                 WHERE refresh_family_id = :familyId AND revoked_at IS NULL
                """, Map.of("familyId", familyId, "reason", reason));
    }

    @Transactional
    public void logout(CurrentActor actor) {
        jdbc.update("""
                UPDATE user_session
                   SET revoked_at = now(), revoke_reason = 'LOGOUT'
                 WHERE id = :id AND revoked_at IS NULL
                """, Map.of("id", actor.sessionId()));
    }

    @Transactional(readOnly = true)
    public boolean isSessionActive(CurrentActor actor) {
        var count = jdbc.queryForObject("""
                SELECT count(*)
                  FROM user_session
                 WHERE id = :id
                   AND actor_type = :actorType
                   AND actor_id = :actorId
                   AND revoked_at IS NULL
                   AND access_expires_at > now()
                """, Map.of(
                "id", actor.sessionId(),
                "actorType", actor.type().name(),
                "actorId", actor.actorId()), Integer.class);
        return count != null && count == 1;
    }

    @Transactional(readOnly = true)
    public boolean isHighPrivilegeActive(CurrentActor actor) {
        if (actor.type() != CurrentActor.ActorType.STAFF) {
            return false;
        }
        var count = jdbc.queryForObject("""
                SELECT count(*)
                  FROM user_session
                 WHERE id = :sessionId
                   AND actor_type = 'STAFF'
                   AND actor_id = :actorId
                   AND revoked_at IS NULL
                   AND access_expires_at > now()
                   AND privileged_until > now()
                """, Map.of(
                "sessionId", actor.sessionId(),
                "actorId", actor.actorId()), Integer.class);
        return count != null && count == 1;
    }

    @Transactional
    public void revokeStaffSessions(UUID staffId, String reason) {
        jdbc.update("""
                UPDATE user_session
                   SET revoked_at = now(), revoke_reason = :reason
                 WHERE actor_type = 'STAFF'
                   AND actor_id = :staffId
                   AND revoked_at IS NULL
                """, Map.of("staffId", staffId, "reason", reason));
    }

    private AuthTokens createSession(
            CurrentActor.ActorType actorType,
            UUID actorId,
            List<String> roles,
            String userAgent,
            String ip) {
        return createSession(actorType, actorId, roles, userAgent, ip, idGenerator.next(), null);
    }

    private AuthTokens createSession(
            CurrentActor.ActorType actorType,
            UUID actorId,
            List<String> roles,
            String userAgent,
            String ip,
            UUID familyId,
            UUID rotatedFrom) {
        var sessionId = idGenerator.next();
        var refreshToken = tokens.newRefreshToken();
        var actor = new CurrentActor(actorType, actorId, sessionId, roles);
        var parameters = new HashMap<String, Object>();
        parameters.put("id", sessionId);
        parameters.put("actorType", actorType.name());
        parameters.put("actorId", actorId);
        parameters.put("refreshTokenHash", tokens.hashToken(refreshToken));
        parameters.put("familyId", familyId);
        parameters.put("userAgentHash", userAgent == null ? null : sha256(userAgent));
        parameters.put("ipHash", ip == null ? null : sha256(ip));
        parameters.put("accessExpiresAt", Timestamp.from(tokens.accessExpiresAt()));
        parameters.put("refreshExpiresAt", Timestamp.from(tokens.refreshExpiresAt()));
        parameters.put("rotatedFrom", rotatedFrom);
        jdbc.update("""
                INSERT INTO user_session (
                    id, actor_type, actor_id, refresh_token_hash, refresh_family_id,
                    user_agent_hash, ip_hash, issued_at, access_expires_at,
                    refresh_expires_at, rotated_from_session_id)
                VALUES (
                    :id, :actorType, :actorId, :refreshTokenHash, :familyId,
                    :userAgentHash, :ipHash, now(), :accessExpiresAt,
                    :refreshExpiresAt, :rotatedFrom)
                """, parameters);
        return new AuthTokens(tokens.issueAccessToken(actor), refreshToken, "Bearer", tokens.accessTokenTtlSeconds());
    }

    private UUID findUserByOpenidHash(byte[] hash) {
        try {
            return jdbc.queryForObject("""
                    SELECT id FROM app_user
                     WHERE wechat_openid_hash = :hash AND status = 'ACTIVE'
                    """, Map.of("hash", hash), UUID.class);
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private Staff findStaff(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        try {
            return jdbc.queryForObject("""
                    SELECT id, password_hash, roles, require_totp, totp_secret_ciphertext, status
                      FROM org_staff
                     WHERE username = :username
                    """, Map.of("username", username.trim()), (rs, row) -> new Staff(
                    rs.getObject("id", UUID.class),
                    rs.getString("password_hash"),
                    rs.getString("roles"),
                    rs.getBoolean("require_totp"),
                    rs.getBytes("totp_secret_ciphertext"),
                    rs.getString("status")));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private Staff findStaffById(UUID staffId) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, password_hash, roles, require_totp, totp_secret_ciphertext, status
                      FROM org_staff
                     WHERE id = :id
                    """, Map.of("id", staffId), (rs, row) -> new Staff(
                    rs.getObject("id", UUID.class),
                    rs.getString("password_hash"),
                    rs.getString("roles"),
                    rs.getBoolean("require_totp"),
                    rs.getBytes("totp_secret_ciphertext"),
                    rs.getString("status")));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private Session findSession(byte[] refreshTokenHash) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, actor_type, actor_id, refresh_family_id, revoked_at, refresh_expires_at
                      FROM user_session
                     WHERE refresh_token_hash = :hash
                     FOR UPDATE
                    """, Map.of("hash", refreshTokenHash), (rs, row) -> {
                    var type = CurrentActor.ActorType.valueOf(rs.getString("actor_type"));
                    var actorId = rs.getObject("actor_id", UUID.class);
                    return new Session(
                            rs.getObject("id", UUID.class),
                            type,
                            actorId,
                            loadRoles(type, actorId),
                            rs.getObject("refresh_family_id", UUID.class),
                            rs.getTimestamp("revoked_at") == null
                                    ? null : rs.getTimestamp("revoked_at").toInstant(),
                            rs.getTimestamp("refresh_expires_at").toInstant());
                });
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private List<String> loadRoles(CurrentActor.ActorType type, UUID actorId) {
        if (type == CurrentActor.ActorType.USER) {
            return List.of();
        }
        var roleString = jdbc.queryForObject(
                "SELECT roles FROM org_staff WHERE id = :id AND status = 'ACTIVE'",
                Map.of("id", actorId),
                String.class);
        return roles(roleString);
    }

    private static List<String> roles(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split(",")).stream()
                .map(String::trim)
                .filter(role -> !role.isBlank())
                .toList();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public record AuthTokens(String accessToken, String refreshToken, String tokenType, long expiresIn) {
    }

    public record ReauthResult(Instant privilegedUntil) {
    }

    private record Staff(
            UUID id,
            String passwordHash,
            String roles,
            boolean requireTotp,
            byte[] totpSecretCiphertext,
            String status) {
    }

    private record Session(
            UUID id,
            CurrentActor.ActorType actorType,
            UUID actorId,
            List<String> roles,
            UUID refreshFamilyId,
            java.time.Instant revokedAt,
            java.time.Instant refreshExpiresAt) {
    }
}
