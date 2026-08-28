package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.CurrentActor;
import cn.chongtayisheng.api.auth.TenantAccessService;
import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemorialInviteService {
    private static final Period FREE_RETENTION = Period.ofYears(1);
    private static final Period INVITE_TTL = Period.ofDays(30);

    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator idGenerator;
    private final TextCipher cipher;
    private final TenantAccessService tenants;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public MemorialInviteService(
            NamedParameterJdbcTemplate jdbc,
            IdGenerator idGenerator,
            TextCipher cipher,
            TenantAccessService tenants,
            Clock clock) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
        this.cipher = cipher;
        this.tenants = tenants;
        this.clock = clock;
    }

    @Transactional
    public CreatedInvite create(
            CurrentActor actor,
            UUID organizationId,
            UUID storeId,
            CreateInviteCommand command) {
        tenants.requireInstitutionOperator(actor, organizationId, storeId);
        validate(command);

        var now = clock.instant();
        var memorialId = idGenerator.next();
        var inviteId = idGenerator.next();
        var claimToken = newClaimToken();
        var parameters = new HashMap<String, Object>();
        parameters.put("memorialId", memorialId);
        parameters.put("organizationId", organizationId);
        parameters.put("storeId", storeId);
        parameters.put("retentionUntil", Timestamp.from(now.atZone(clock.getZone()).plus(FREE_RETENTION).toInstant()));
        parameters.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO memorial (
                    id, owner_id, source_type, source_store_id, status, privacy_level,
                    plan_type, retention_until, created_at, updated_at, version)
                VALUES (
                    :memorialId, NULL, 'ORG', :storeId, 'DRAFT', 'PRIVATE',
                    'FREE', :retentionUntil, :now, :now, 0)
                """, parameters);

        var petParams = new HashMap<String, Object>();
        petParams.put("memorialId", memorialId);
        petParams.put("name", cipher.encrypt(command.name().trim()));
        petParams.put("species", command.species().trim().toUpperCase(Locale.ROOT));
        petParams.put("breed", cipher.encrypt(trimToNull(command.breed())));
        petParams.put("sex", trimToNull(command.sex()));
        petParams.put("birthDate", command.birthDate() == null ? null : Date.valueOf(command.birthDate()));
        petParams.put("birthPrecision", command.birthDate() == null ? null : "DAY");
        petParams.put("deathDate", command.deathDate() == null ? null : Date.valueOf(command.deathDate()));
        petParams.put("deathPrecision", command.deathDate() == null ? null : "DAY");
        petParams.put("epitaph", cipher.encrypt(trimToNull(command.epitaph())));
        petParams.put("updatedAt", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO pet_profile (
                    memorial_id, name_ciphertext, species, breed_ciphertext, sex,
                    birth_value, birth_precision, death_value, death_precision,
                    epitaph_ciphertext, updated_at)
                VALUES (
                    :memorialId, :name, :species, :breed, :sex,
                    :birthDate, :birthPrecision,
                    :deathDate, :deathPrecision, :epitaph, :updatedAt)
                """, petParams);

        var inviteParams = new HashMap<String, Object>();
        inviteParams.put("inviteId", inviteId);
        inviteParams.put("organizationId", organizationId);
        inviteParams.put("storeId", storeId);
        inviteParams.put("memorialId", memorialId);
        inviteParams.put("staffId", actor.actorId());
        inviteParams.put("claimTokenHash", sha256(claimToken));
        inviteParams.put("expiresAt", Timestamp.from(now.atZone(clock.getZone()).plus(INVITE_TTL).toInstant()));
        inviteParams.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO memorial_invite (
                    id, organization_id, store_id, memorial_id, created_by_staff_id,
                    claim_token_hash, status, expires_at, created_at, updated_at, version)
                VALUES (
                    :inviteId, :organizationId, :storeId, :memorialId, :staffId,
                    :claimTokenHash, 'ACTIVE', :expiresAt, :now, :now, 0)
                """, inviteParams);
        jdbc.update("""
                UPDATE memorial
                   SET source_invite_id = :inviteId
                 WHERE id = :memorialId
                """, Map.of("inviteId", inviteId, "memorialId", memorialId));

        return new CreatedInvite(findInvite(inviteId), claimToken, "/claim?token=" + claimToken);
    }

    @Transactional(readOnly = true)
    public InviteView getForReplay(UUID inviteId) {
        return findInvite(inviteId);
    }

    @Transactional
    public ClaimedInvite claim(CurrentActor actor, String claimToken) {
        if (actor.type() != CurrentActor.ActorType.USER) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号不能认领纪念空间", 403);
        }
        if (claimToken == null || claimToken.isBlank()) {
            throw new BusinessException("VALIDATION_FAILED", "认领凭证不能为空", 422);
        }
        var invite = findActiveInviteByToken(claimToken);
        if (invite == null || invite.expiresAt().isBefore(clock.instant())) {
            throw new BusinessException("INVITE_NOT_FOUND", "邀请不存在或已失效", 404);
        }
        var updated = jdbc.update("""
                UPDATE memorial
                   SET owner_id = :ownerId, updated_at = now(), version = version + 1
                 WHERE id = :memorialId
                   AND owner_id IS NULL
                """, Map.of("ownerId", actor.actorId(), "memorialId", invite.memorialId()));
        if (updated != 1) {
            throw new BusinessException("INVITE_ALREADY_CLAIMED", "该纪念空间已被认领", 409);
        }
        jdbc.update("""
                UPDATE memorial_invite
                   SET status = 'CLAIMED',
                       claimed_by_user_id = :ownerId,
                       claimed_at = now(),
                       updated_at = now(),
                       version = version + 1
                 WHERE id = :inviteId
                   AND status = 'ACTIVE'
                """, Map.of("ownerId", actor.actorId(), "inviteId", invite.id()));
        return new ClaimedInvite(findInvite(invite.id()), memorial(invite.memorialId()));
    }

    private InviteView findInvite(UUID inviteId) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, organization_id, store_id, memorial_id, created_by_staff_id,
                           status, expires_at, claimed_by_user_id, claimed_at, created_at, updated_at, version
                      FROM memorial_invite
                     WHERE id = :inviteId
                    """, Map.of("inviteId", inviteId), (rs, row) -> new InviteView(
                    rs.getObject("id", UUID.class),
                    rs.getObject("organization_id", UUID.class),
                    rs.getObject("store_id", UUID.class),
                    rs.getObject("memorial_id", UUID.class),
                    rs.getObject("created_by_staff_id", UUID.class),
                    rs.getString("status"),
                    rs.getTimestamp("expires_at").toInstant(),
                    rs.getObject("claimed_by_user_id", UUID.class),
                    rs.getTimestamp("claimed_at") == null ? null : rs.getTimestamp("claimed_at").toInstant(),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("updated_at").toInstant(),
                    rs.getLong("version")));
        } catch (EmptyResultDataAccessException exception) {
            throw new BusinessException("INVITE_NOT_FOUND", "邀请不存在", 404);
        }
    }

    private InviteForClaim findActiveInviteByToken(String claimToken) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, memorial_id, expires_at
                      FROM memorial_invite
                     WHERE claim_token_hash = :hash
                       AND status = 'ACTIVE'
                     FOR UPDATE
                    """, Map.of("hash", sha256(claimToken)), (rs, row) -> new InviteForClaim(
                    rs.getObject("id", UUID.class),
                    rs.getObject("memorial_id", UUID.class),
                    rs.getTimestamp("expires_at").toInstant()));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private MemorialSnapshot memorial(UUID memorialId) {
        return jdbc.queryForObject("""
                SELECT m.id, m.owner_id, m.source_type, m.status, m.privacy_level,
                       m.plan_type, m.retention_until, m.version,
                       p.name_ciphertext, p.species, p.breed_ciphertext, p.sex,
                       p.birth_value, p.death_value, p.epitaph_ciphertext
                  FROM memorial m
                  JOIN pet_profile p ON p.memorial_id = m.id
                 WHERE m.id = :memorialId
                """, Map.of("memorialId", memorialId), (rs, row) -> new MemorialSnapshot(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("source_type"),
                rs.getString("status"),
                rs.getString("privacy_level"),
                rs.getString("plan_type"),
                rs.getTimestamp("retention_until").toInstant(),
                rs.getInt("version"),
                new PetSnapshot(
                        cipher.decrypt(rs.getBytes("name_ciphertext")),
                        rs.getString("species"),
                        cipher.decrypt(rs.getBytes("breed_ciphertext")),
                        rs.getString("sex"),
                        rs.getObject("birth_value", LocalDate.class),
                        rs.getObject("death_value", LocalDate.class),
                        cipher.decrypt(rs.getBytes("epitaph_ciphertext")))));
    }

    private String newClaimToken() {
        var bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void validate(CreateInviteCommand command) {
        if (command.name() == null || command.name().isBlank() || command.name().length() > 80) {
            throw new BusinessException("VALIDATION_FAILED", "宠物名字不能为空且不能超过80个字符", 422);
        }
        if (command.species() == null || command.species().isBlank() || command.species().length() > 40) {
            throw new BusinessException("VALIDATION_FAILED", "宠物类型不能为空且不能超过40个字符", 422);
        }
        if (command.birthDate() != null && command.deathDate() != null
                && command.birthDate().isAfter(command.deathDate())) {
            throw new BusinessException("VALIDATION_FAILED", "出生日期不能晚于离世日期", 422);
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public record CreateInviteCommand(
            String name,
            String species,
            String breed,
            String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            String epitaph) {
    }

    public record CreatedInvite(InviteView invite, String claimToken, String claimPath) {
    }

    public record ClaimedInvite(InviteView invite, MemorialSnapshot memorial) {
    }

    public record InviteView(
            UUID id,
            UUID organizationId,
            UUID storeId,
            UUID memorialId,
            UUID createdByStaffId,
            String status,
            Instant expiresAt,
            UUID claimedByUserId,
            Instant claimedAt,
            Instant createdAt,
            Instant updatedAt,
            long version) {
    }

    public record MemorialSnapshot(
            UUID id,
            UUID ownerId,
            String sourceType,
            String status,
            String privacy,
            String plan,
            Instant retentionUntil,
            int version,
            PetSnapshot pet) {
    }

    public record PetSnapshot(
            String name,
            String species,
            String breed,
            String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            String epitaph) {
    }

    private record InviteForClaim(UUID id, UUID memorialId, Instant expiresAt) {
    }
}
