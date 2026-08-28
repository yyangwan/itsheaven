package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShareLinkService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> SCOPES = Set.of("VIEW_ONLY", "VIEW_COMMENT", "VIEW_SELECTED", "NFC_VIEW");

    private final NamedParameterJdbcTemplate jdbc;
    private final MemorialApplicationService memorials;
    private final IdGenerator idGenerator;
    private final TextCipher cipher;
    private final ObjectMapper objectMapper;
    private final ObjectStorageUploadGateway storage;
    private final VisitorInteractionService visitorInteractions;
    private final ShareProperties properties;
    private final Clock clock;

    public ShareLinkService(
            NamedParameterJdbcTemplate jdbc,
            MemorialApplicationService memorials,
            IdGenerator idGenerator,
            TextCipher cipher,
            ObjectMapper objectMapper,
            ObjectStorageUploadGateway storage,
            VisitorInteractionService visitorInteractions,
            ShareProperties properties,
            Clock clock) {
        this.jdbc = jdbc;
        this.memorials = memorials;
        this.idGenerator = idGenerator;
        this.cipher = cipher;
        this.objectMapper = objectMapper;
        this.storage = storage;
        this.visitorInteractions = visitorInteractions;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public CreatedShareLink create(UUID ownerId, UUID memorialId, CreateShareLinkCommand command) {
        memorials.getOwned(memorialId, ownerId);
        validate(command);
        var scope = command.scope().trim().toUpperCase(Locale.ROOT);
        var selectedIds = normalized(command.selectedEntryIds());
        if (scope.equals("VIEW_SELECTED")) {
            ensureEntriesBelong(memorialId, ownerId, selectedIds);
        }
        var token = randomToken();
        var id = idGenerator.next();
        var now = clock.instant();
        var expiresAt = expiration(command.expiration(), now);
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("memorialId", memorialId);
        params.put("tokenHash", hash(token));
        params.put("scope", scope);
        params.put("selectedIds", scope.equals("VIEW_SELECTED") ? json(selectedIds) : null);
        params.put("expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt));
        params.put("ownerId", ownerId);
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO share_link (
                    id, memorial_id, token_hash, scope, selected_ids,
                    expires_at, created_by, created_at, updated_at)
                VALUES (
                    :id, :memorialId, :tokenHash, :scope, CAST(:selectedIds AS jsonb),
                    :expiresAt, :ownerId, :now, :now)
                """, params);
        jdbc.update("""
                UPDATE memorial
                   SET status = CASE WHEN status = 'DRAFT' THEN 'ACTIVE' ELSE status END,
                       privacy_level = 'LINK', updated_at = :now, version = version + 1
                 WHERE id = :memorialId
                """, params);
        return new CreatedShareLink(
                id, memorialId, scope, expiresAt, "ACTIVE", token, "/s/" + token, now, 0);
    }

    public List<ShareLinkView> list(UUID ownerId, UUID memorialId) {
        memorials.getOwned(memorialId, ownerId);
        var now = clock.instant();
        return jdbc.query("""
                SELECT id, memorial_id, scope, expires_at, revoked_at, created_at, version
                  FROM share_link
                 WHERE memorial_id = :memorialId AND created_by = :ownerId
                 ORDER BY created_at DESC
                """, Map.of("memorialId", memorialId, "ownerId", ownerId), (rs, rowNum) -> {
            var expiresAt = rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant();
            var revokedAt = rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant();
            var status = revokedAt != null ? "REVOKED" : expiresAt != null && !now.isBefore(expiresAt) ? "EXPIRED" : "ACTIVE";
            return new ShareLinkView(
                    (UUID) rs.getObject("id"), (UUID) rs.getObject("memorial_id"),
                    rs.getString("scope"), expiresAt, revokedAt, status,
                    rs.getTimestamp("created_at").toInstant(), rs.getInt("version"));
        });
    }

    @Transactional
    public void revoke(UUID ownerId, UUID memorialId, UUID linkId) {
        memorials.getOwned(memorialId, ownerId);
        var now = Timestamp.from(clock.instant());
        var updated = jdbc.update("""
                UPDATE share_link
                   SET revoked_at = :now, updated_at = :now, version = version + 1
                 WHERE id = :linkId AND memorial_id = :memorialId AND created_by = :ownerId
                   AND revoked_at IS NULL
                """, Map.of(
                "linkId", linkId, "memorialId", memorialId, "ownerId", ownerId, "now", now));
        if (updated != 1) {
            throw new BusinessException("SHARE_LINK_NOT_FOUND", "分享链接不存在或已撤销", 404);
        }
        var active = jdbc.queryForObject("""
                SELECT count(*) FROM share_link
                 WHERE memorial_id = :memorialId AND revoked_at IS NULL
                   AND (expires_at IS NULL OR expires_at > now())
                """, Map.of("memorialId", memorialId), Integer.class);
        if (active == null || active == 0) {
            jdbc.update("""
                    UPDATE memorial
                       SET privacy_level = 'PRIVATE', updated_at = :now, version = version + 1
                     WHERE id = :memorialId
                    """, Map.of("memorialId", memorialId, "now", now));
        }
    }

    @Transactional(readOnly = true)
    public PublicMemorialView publicView(String token) {
        if (token == null || token.length() < 32 || token.length() > 128) {
            throw invalidShare();
        }
        var links = jdbc.query("""
                SELECT s.id AS share_id, s.memorial_id, s.scope, s.selected_ids,
                       s.expires_at, m.status AS memorial_status,
                       p.name_ciphertext, p.species, p.breed_ciphertext, p.sex,
                       p.birth_value, p.death_value, p.epitaph_ciphertext,
                       cover.object_key AS cover_object_key
                  FROM share_link s
                  JOIN memorial m ON m.id = s.memorial_id
                  JOIN pet_profile p ON p.memorial_id = m.id
                  LEFT JOIN media_asset cover
                    ON cover.id = p.cover_media_id
                   AND cover.status = 'READY' AND cover.moderation_status = 'PASSED'
                 WHERE s.token_hash = :tokenHash
                   AND s.revoked_at IS NULL
                   AND (s.expires_at IS NULL OR s.expires_at > now())
                   AND m.status = 'ACTIVE'
                   AND m.privacy_level = 'LINK'
                """, Map.of("tokenHash", hash(token)), (rs, rowNum) -> new PublicLinkRow(
                (UUID) rs.getObject("share_id"),
                (UUID) rs.getObject("memorial_id"),
                rs.getString("scope"),
                rs.getString("selected_ids"),
                rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant(),
                cipher.decrypt(rs.getBytes("name_ciphertext")),
                rs.getString("species"),
                cipher.decrypt(rs.getBytes("breed_ciphertext")),
                rs.getString("sex"),
                rs.getObject("birth_value", java.time.LocalDate.class),
                rs.getObject("death_value", java.time.LocalDate.class),
                cipher.decrypt(rs.getBytes("epitaph_ciphertext")),
                rs.getString("cover_object_key")));
        if (links.isEmpty()) {
            throw invalidShare();
        }
        var link = links.getFirst();
        var entries = publicEntries(link);
        var interactions = visitorInteractions.publicSummary(link.memorialId());
        return new PublicMemorialView(
                link.shareId(), link.memorialId(), link.scope(), link.expiresAt(),
                new PublicPetView(
                        link.name(), link.species(), link.breed(), link.sex(), link.birthDate(), link.deathDate(),
                        link.epitaph(), link.coverObjectKey() == null ? null : storage.displayUrl(link.coverObjectKey())),
                entries, interactions);
    }

    private List<PublicEntryView> publicEntries(PublicLinkRow link) {
        var selected = selectedIds(link.selectedIdsJson());
        var entries = jdbc.query("""
                SELECT id, entry_type, title_ciphertext, body_ciphertext, occurred_on, created_at
                  FROM memorial_entry
                 WHERE memorial_id = :memorialId
                   AND status = 'PUBLISHED'
                   AND moderation_status = 'PASSED'
                 ORDER BY occurred_on DESC NULLS LAST, created_at DESC
                 LIMIT 100
                """, Map.of("memorialId", link.memorialId()), (rs, rowNum) -> new PublicEntryView(
                (UUID) rs.getObject("id"), rs.getString("entry_type"),
                cipher.decrypt(rs.getBytes("title_ciphertext")), cipher.decrypt(rs.getBytes("body_ciphertext")),
                rs.getObject("occurred_on", java.time.LocalDate.class), List.of(),
                rs.getTimestamp("created_at").toInstant()));
        if (link.scope().equals("VIEW_SELECTED")) {
            entries = entries.stream().filter(entry -> selected.contains(entry.id())).toList();
        }
        if (entries.isEmpty()) {
            return entries;
        }
        var ids = entries.stream().map(PublicEntryView::id).toList();
        var rows = jdbc.query("""
                SELECT em.entry_id, m.id, m.media_type, m.object_key, m.content_type,
                       m.width, m.height, m.duration_seconds
                  FROM memorial_entry_media em
                  JOIN media_asset m ON m.id = em.media_id
                 WHERE em.entry_id IN (:entryIds)
                   AND m.status = 'READY' AND m.moderation_status = 'PASSED'
                 ORDER BY em.sort_order
                """, Map.of("entryIds", ids), (rs, rowNum) -> Map.entry(
                (UUID) rs.getObject("entry_id"),
                new PublicMediaView(
                        (UUID) rs.getObject("id"), rs.getString("media_type"),
                        storage.displayUrl(rs.getString("object_key")), rs.getString("content_type"),
                        (Integer) rs.getObject("width"), (Integer) rs.getObject("height"),
                        (Integer) rs.getObject("duration_seconds"))));
        var grouped = new HashMap<UUID, List<PublicMediaView>>();
        for (var row : rows) {
            grouped.computeIfAbsent(row.getKey(), ignored -> new ArrayList<>()).add(row.getValue());
        }
        return entries.stream().map(entry -> entry.withMedia(grouped.getOrDefault(entry.id(), List.of()))).toList();
    }

    private void ensureEntriesBelong(UUID memorialId, UUID ownerId, List<UUID> ids) {
        if (ids.isEmpty()) {
            throw new BusinessException("VALIDATION_FAILED", "选择性分享至少需要一条时间线", 422);
        }
        var count = jdbc.queryForObject("""
                SELECT count(*) FROM memorial_entry
                 WHERE id IN (:ids) AND memorial_id = :memorialId AND owner_id = :ownerId
                   AND status <> 'DELETED'
                """, Map.of("ids", ids, "memorialId", memorialId, "ownerId", ownerId), Integer.class);
        if (count == null || count != ids.size()) {
            throw new BusinessException("MEMORIAL_ENTRY_NOT_FOUND", "选择的时间线不属于当前纪念空间", 404);
        }
    }

    private byte[] hash(String token) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.tokenPepper().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(token.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to hash share token", exception);
        }
    }

    private static String randomToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String json(List<UUID> ids) {
        try {
            return objectMapper.writeValueAsString(ids);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to serialize selected entries", exception);
        }
    }

    private List<UUID> selectedIds(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to read selected entries", exception);
        }
    }

    private static List<UUID> normalized(List<UUID> ids) {
        return ids == null ? List.of() : ids.stream().distinct().toList();
    }

    private static Instant expiration(String code, Instant now) {
        return switch (code.trim().toUpperCase(Locale.ROOT)) {
            case "24H" -> now.plus(24, ChronoUnit.HOURS);
            case "7D" -> now.plus(7, ChronoUnit.DAYS);
            case "30D" -> now.plus(30, ChronoUnit.DAYS);
            case "PERMANENT" -> null;
            default -> throw new BusinessException("VALIDATION_FAILED", "分享有效期只支持24H、7D、30D或PERMANENT", 422);
        };
    }

    private static void validate(CreateShareLinkCommand command) {
        if (command == null || command.scope() == null || command.expiration() == null) {
            throw new BusinessException("VALIDATION_FAILED", "分享范围和有效期不能为空", 422);
        }
        if (!SCOPES.contains(command.scope().trim().toUpperCase(Locale.ROOT))) {
            throw new BusinessException("VALIDATION_FAILED", "分享范围无效", 422);
        }
        if (normalized(command.selectedEntryIds()).size() > 100) {
            throw new BusinessException("VALIDATION_FAILED", "单个链接最多选择100条时间线", 422);
        }
    }

    private static BusinessException invalidShare() {
        return new BusinessException("SHARE_LINK_INVALID", "分享链接无效、已过期或已撤销", 410);
    }

    public record CreateShareLinkCommand(String scope, String expiration, List<UUID> selectedEntryIds) {}
    public record CreatedShareLink(
            UUID id, UUID memorialId, String scope, Instant expiresAt, String status,
            String token, String path, Instant createdAt, int version) {}
    public record ShareLinkView(
            UUID id, UUID memorialId, String scope, Instant expiresAt, Instant revokedAt,
            String status, Instant createdAt, int version) {}
    public record PublicMemorialView(
            UUID shareId, UUID memorialId, String scope, Instant expiresAt,
            PublicPetView pet, List<PublicEntryView> entries,
            VisitorInteractionService.PublicInteractionView interactions) {}
    public record PublicPetView(
            String name, String species, String breed, String sex,
            java.time.LocalDate birthDate, java.time.LocalDate deathDate,
            String epitaph, String coverUrl) {}
    public record PublicEntryView(
            UUID id, String entryType, String title, String body,
            java.time.LocalDate occurredOn, List<PublicMediaView> media, Instant createdAt) {
        PublicEntryView withMedia(List<PublicMediaView> next) {
            return new PublicEntryView(id, entryType, title, body, occurredOn, List.copyOf(next), createdAt);
        }
    }
    public record PublicMediaView(
            UUID id, String mediaType, String url, String contentType,
            Integer width, Integer height, Integer durationSeconds) {}

    private record PublicLinkRow(
            UUID shareId, UUID memorialId, String scope, String selectedIdsJson, Instant expiresAt,
            String name, String species, String breed, String sex,
            java.time.LocalDate birthDate, java.time.LocalDate deathDate,
            String epitaph, String coverObjectKey) {}
}
