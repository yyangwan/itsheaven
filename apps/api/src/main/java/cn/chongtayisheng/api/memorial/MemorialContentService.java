package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemorialContentService {
    private static final int MAX_ENTRY_MEDIA = 9;

    private final NamedParameterJdbcTemplate jdbc;
    private final MemorialApplicationService memorials;
    private final IdGenerator idGenerator;
    private final TextCipher cipher;
    private final Clock clock;
    private final ObjectStorageUploadGateway storage;
    private final StorageProperties storageProperties;

    public MemorialContentService(
            NamedParameterJdbcTemplate jdbc,
            MemorialApplicationService memorials,
            IdGenerator idGenerator,
            TextCipher cipher,
            Clock clock,
            ObjectStorageUploadGateway storage,
            StorageProperties storageProperties) {
        this.jdbc = jdbc;
        this.memorials = memorials;
        this.idGenerator = idGenerator;
        this.cipher = cipher;
        this.clock = clock;
        this.storage = storage;
        this.storageProperties = storageProperties;
    }

    @Transactional
    public UploadIntentView prepareUpload(UUID ownerId, UUID memorialId, PrepareUploadCommand command) {
        memorials.getOwned(memorialId, ownerId);
        validate(command);
        var now = clock.instant();
        var intentId = idGenerator.next();
        var expiresAt = now.plus(storageProperties.uploadIntentTtl());
        var objectKey = objectKey(memorialId, intentId, command.originalFilename(), command.contentType());
        var mediaType = command.mediaType().trim().toUpperCase(Locale.ROOT);
        var params = new HashMap<String, Object>();
        params.put("id", intentId);
        params.put("memorialId", memorialId);
        params.put("ownerId", ownerId);
        params.put("mediaType", mediaType);
        params.put("objectKey", objectKey);
        params.put("originalFilenameCiphertext", encryptNullable(command.originalFilename()));
        params.put("contentType", command.contentType().trim());
        params.put("byteSize", command.byteSize());
        params.put("width", command.width());
        params.put("height", command.height());
        params.put("durationSeconds", command.durationSeconds());
        params.put("storageProvider", storageProperties.provider());
        params.put("expiresAt", Timestamp.from(expiresAt));
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO media_upload_intent (
                    id, memorial_id, owner_id, media_type, object_key,
                    original_filename_ciphertext, content_type, byte_size,
                    width, height, duration_seconds, storage_provider, status,
                    expires_at, created_at, updated_at)
                VALUES (
                    :id, :memorialId, :ownerId, :mediaType, :objectKey,
                    :originalFilenameCiphertext, :contentType, :byteSize,
                    :width, :height, :durationSeconds, :storageProvider, 'CREATED',
                    :expiresAt, :now, :now)
                """, params);
        var prepared = storage.prepare(intentId, objectKey, command.contentType().trim(), command.byteSize(), expiresAt);
        return new UploadIntentView(
                intentId, memorialId, mediaType, objectKey, prepared.provider(), prepared.uploadUrl(),
                prepared.uploadHeaders(), prepared.completionProof(), expiresAt, "CREATED", null);
    }

    @Transactional
    public MediaView completeUpload(
            UUID ownerId,
            UUID memorialId,
            UUID intentId,
            CompleteUploadCommand command) {
        memorials.getOwned(memorialId, ownerId);
        var intent = findUploadIntentForUpdate(ownerId, memorialId, intentId);
        storage.verifyCompletion(
                intent.id(), intent.objectKey(), intent.byteSize(), intent.expiresAt(),
                command == null ? null : command.completionProof());
        if ("COMPLETED".equals(intent.status()) && intent.completedMediaId() != null) {
            return findMedia(intent.completedMediaId(), ownerId);
        }
        if (!"CREATED".equals(intent.status())) {
            throw new BusinessException("UPLOAD_INTENT_INVALID_STATE", "上传意图当前状态不能完成", 409);
        }
        var now = clock.instant();
        if (!now.isBefore(intent.expiresAt())) {
            throw new BusinessException("UPLOAD_INTENT_EXPIRED", "上传意图已过期，请重新申请", 409);
        }
        var mediaId = idGenerator.next();
        var params = new HashMap<String, Object>();
        params.put("id", mediaId);
        params.put("intentId", intentId);
        params.put("memorialId", memorialId);
        params.put("ownerId", ownerId);
        params.put("mediaType", intent.mediaType());
        params.put("objectKey", intent.objectKey());
        params.put("originalFilenameCiphertext", intent.originalFilenameCiphertext());
        params.put("contentType", intent.contentType());
        params.put("byteSize", intent.byteSize());
        params.put("width", intent.width());
        params.put("height", intent.height());
        params.put("durationSeconds", intent.durationSeconds());
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO media_asset (
                    id, memorial_id, owner_id, media_type, object_key,
                    original_filename_ciphertext, content_type, byte_size,
                    width, height, duration_seconds, status, moderation_status,
                    created_at, updated_at)
                VALUES (
                    :id, :memorialId, :ownerId, :mediaType, :objectKey,
                    :originalFilenameCiphertext, :contentType, :byteSize,
                    :width, :height, :durationSeconds, 'UPLOADED', 'PENDING',
                    :now, :now)
                """, params);
        jdbc.update("""
                UPDATE media_upload_intent
                   SET status = 'COMPLETED', completed_media_id = :id,
                       updated_at = :now, version = version + 1
                 WHERE id = :intentId
                """, params);
        jdbc.update("""
                UPDATE memorial
                   SET image_count = image_count + CASE WHEN :mediaType = 'IMAGE' THEN 1 ELSE 0 END,
                       video_count = video_count + CASE WHEN :mediaType = 'VIDEO' THEN 1 ELSE 0 END,
                       storage_bytes = storage_bytes + :byteSize,
                       updated_at = :now,
                       version = version + 1
                 WHERE id = :memorialId
                """, params);
        enqueueModeration(mediaId, memorialId, intent);
        return findMedia(mediaId, ownerId);
    }

    @Transactional
    public MediaView registerMedia(UUID ownerId, UUID memorialId, RegisterMediaCommand command) {
        memorials.getOwned(memorialId, ownerId);
        validate(command);
        var now = clock.instant();
        var id = idGenerator.next();
        var mediaType = command.mediaType().trim().toUpperCase(Locale.ROOT);
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("memorialId", memorialId);
        params.put("ownerId", ownerId);
        params.put("mediaType", mediaType);
        params.put("objectKey", command.objectKey().trim());
        params.put("originalFilenameCiphertext", encryptNullable(command.originalFilename()));
        params.put("contentType", command.contentType().trim());
        params.put("byteSize", command.byteSize());
        params.put("width", command.width());
        params.put("height", command.height());
        params.put("durationSeconds", command.durationSeconds());
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO media_asset (
                    id, memorial_id, owner_id, media_type, object_key,
                    original_filename_ciphertext, content_type, byte_size,
                    width, height, duration_seconds, status, moderation_status,
                    created_at, updated_at)
                VALUES (
                    :id, :memorialId, :ownerId, :mediaType, :objectKey,
                    :originalFilenameCiphertext, :contentType, :byteSize,
                    :width, :height, :durationSeconds, 'READY', 'PENDING',
                    :now, :now)
                """, params);
        jdbc.update("""
                UPDATE memorial
                   SET image_count = image_count + CASE WHEN :mediaType = 'IMAGE' THEN 1 ELSE 0 END,
                       video_count = video_count + CASE WHEN :mediaType = 'VIDEO' THEN 1 ELSE 0 END,
                       storage_bytes = storage_bytes + :byteSize,
                       updated_at = :now,
                       version = version + 1
                 WHERE id = :memorialId
                """, params);
        return findMedia(id, ownerId);
    }

    public List<MediaView> listMedia(UUID ownerId, UUID memorialId) {
        memorials.getOwned(memorialId, ownerId);
        return jdbc.query("""
                SELECT id, memorial_id, media_type, object_key, content_type, byte_size,
                       width, height, duration_seconds, status, moderation_status,
                       moderation_risk_level, rejection_reason_ciphertext, moderated_at,
                       EXISTS (
                           SELECT 1 FROM pet_profile p
                            WHERE p.memorial_id = media_asset.memorial_id
                              AND p.cover_media_id = media_asset.id
                       ) AS is_cover,
                       created_at, version
                  FROM media_asset
                 WHERE memorial_id = :memorialId
                   AND owner_id = :ownerId
                   AND status <> 'DELETED'
                 ORDER BY created_at DESC
                """, Map.of("memorialId", memorialId, "ownerId", ownerId), this::mapMedia);
    }

    @Transactional
    public MediaView setCover(UUID ownerId, UUID memorialId, UUID mediaId) {
        memorials.getOwned(memorialId, ownerId);
        var eligible = jdbc.queryForObject("""
                SELECT count(*)
                  FROM media_asset
                 WHERE id = :mediaId
                   AND memorial_id = :memorialId
                   AND owner_id = :ownerId
                   AND media_type = 'IMAGE'
                   AND status = 'READY'
                   AND moderation_status = 'PASSED'
                """, Map.of("mediaId", mediaId, "memorialId", memorialId, "ownerId", ownerId), Integer.class);
        if (eligible == null || eligible != 1) {
            throw new BusinessException("COVER_MEDIA_NOT_ELIGIBLE", "封面必须是当前纪念空间内审核通过的图片", 409);
        }
        var now = Timestamp.from(clock.instant());
        jdbc.update("""
                UPDATE pet_profile
                   SET cover_media_id = :mediaId, updated_at = :now
                 WHERE memorial_id = :memorialId
                """, Map.of("mediaId", mediaId, "memorialId", memorialId, "now", now));
        jdbc.update("""
                UPDATE memorial SET updated_at = :now, version = version + 1 WHERE id = :memorialId
                """, Map.of("memorialId", memorialId, "now", now));
        return findMedia(mediaId, ownerId);
    }

    @Transactional
    public void deleteMedia(UUID ownerId, UUID memorialId, UUID mediaId) {
        memorials.getOwned(memorialId, ownerId);
        var rows = jdbc.query("""
                SELECT media_type, byte_size, object_key
                  FROM media_asset
                 WHERE id = :mediaId AND memorial_id = :memorialId AND owner_id = :ownerId
                   AND status <> 'DELETED'
                 FOR UPDATE
                """, Map.of("mediaId", mediaId, "memorialId", memorialId, "ownerId", ownerId),
                (rs, rowNum) -> new DeleteMediaRow(
                        rs.getString("media_type"), rs.getLong("byte_size"), rs.getString("object_key")));
        if (rows.isEmpty()) {
            throw new BusinessException("MEDIA_NOT_FOUND", "媒体不存在或不属于该纪念空间", 404);
        }
        var media = rows.getFirst();
        var now = Timestamp.from(clock.instant());
        jdbc.update("DELETE FROM memorial_entry_media WHERE media_id = :mediaId", Map.of("mediaId", mediaId));
        jdbc.update("""
                UPDATE pet_profile
                   SET cover_media_id = NULL, updated_at = :now
                 WHERE memorial_id = :memorialId AND cover_media_id = :mediaId
                """, Map.of("mediaId", mediaId, "memorialId", memorialId, "now", now));
        jdbc.update("""
                UPDATE media_asset
                   SET status = 'DELETED', updated_at = :now, version = version + 1
                 WHERE id = :mediaId
                """, Map.of("mediaId", mediaId, "now", now));
        jdbc.update("""
                UPDATE memorial
                   SET image_count = GREATEST(0, image_count - CASE WHEN :mediaType = 'IMAGE' THEN 1 ELSE 0 END),
                       video_count = GREATEST(0, video_count - CASE WHEN :mediaType = 'VIDEO' THEN 1 ELSE 0 END),
                       storage_bytes = GREATEST(0, storage_bytes - :byteSize),
                       updated_at = :now, version = version + 1
                 WHERE id = :memorialId
                """, Map.of(
                "mediaType", media.mediaType(), "byteSize", media.byteSize(),
                "now", now, "memorialId", memorialId));
        enqueueObjectDeletion(mediaId, memorialId, media.objectKey());
    }

    @Transactional
    public EntryView createEntry(UUID ownerId, UUID memorialId, CreateEntryCommand command) {
        memorials.getOwned(memorialId, ownerId);
        validate(command);
        var now = clock.instant();
        var id = idGenerator.next();
        var mediaIds = normalizedMediaIds(command.mediaIds());
        if (!mediaIds.isEmpty()) {
            ensureOwnedMedia(ownerId, memorialId, mediaIds);
        }
        var params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("memorialId", memorialId);
        params.put("ownerId", ownerId);
        params.put("entryType", command.entryType().trim().toUpperCase(Locale.ROOT));
        params.put("titleCiphertext", encryptNullable(command.title()));
        params.put("bodyCiphertext", cipher.encrypt(command.body().trim()));
        params.put("occurredOn", command.occurredOn());
        params.put("now", Timestamp.from(now));
        jdbc.update("""
                INSERT INTO memorial_entry (
                    id, memorial_id, owner_id, entry_type, title_ciphertext,
                    body_ciphertext, occurred_on, status, created_at, updated_at)
                VALUES (
                    :id, :memorialId, :ownerId, :entryType, :titleCiphertext,
                    :bodyCiphertext, :occurredOn, 'PUBLISHED', :now, :now)
                """, params);
        for (int index = 0; index < mediaIds.size(); index++) {
            jdbc.update("""
                    INSERT INTO memorial_entry_media (entry_id, media_id, sort_order)
                    VALUES (:entryId, :mediaId, :sortOrder)
                    """, Map.of("entryId", id, "mediaId", mediaIds.get(index), "sortOrder", index));
        }
        jdbc.update("""
                UPDATE memorial
                   SET updated_at = :now,
                       version = version + 1
                 WHERE id = :memorialId
                """, params);
        enqueueEntryModeration(id, memorialId, 0);
        return findEntry(id, ownerId);
    }

    public List<EntryView> listEntries(UUID ownerId, UUID memorialId) {
        memorials.getOwned(memorialId, ownerId);
        var entries = jdbc.query("""
                SELECT id, memorial_id, entry_type, title_ciphertext, body_ciphertext,
                       occurred_on, status, moderation_status, moderation_risk_level,
                       rejection_reason_ciphertext, moderated_at,
                       created_at, updated_at, version
                  FROM memorial_entry
                 WHERE memorial_id = :memorialId
                   AND owner_id = :ownerId
                   AND status <> 'DELETED'
                 ORDER BY created_at DESC
                """, Map.of("memorialId", memorialId, "ownerId", ownerId), this::mapEntryWithoutMedia);
        if (entries.isEmpty()) {
            return entries;
        }
        var entryIds = entries.stream().map(EntryView::id).toList();
        var mediaByEntry = mediaByEntry(entryIds);
        return entries.stream()
                .map(entry -> entry.withMedia(mediaByEntry.getOrDefault(entry.id(), List.of())))
                .toList();
    }

    @Transactional
    public EntryView updateEntry(
            UUID ownerId,
            UUID memorialId,
            UUID entryId,
            CreateEntryCommand command) {
        memorials.getOwned(memorialId, ownerId);
        validate(command);
        var exists = jdbc.queryForObject("""
                SELECT count(*) FROM memorial_entry
                 WHERE id = :entryId AND memorial_id = :memorialId AND owner_id = :ownerId
                   AND status <> 'DELETED'
                """, Map.of("entryId", entryId, "memorialId", memorialId, "ownerId", ownerId), Integer.class);
        if (exists == null || exists != 1) {
            throw new BusinessException("MEMORIAL_ENTRY_NOT_FOUND", "时间线内容不存在", 404);
        }
        var mediaIds = normalizedMediaIds(command.mediaIds());
        if (!mediaIds.isEmpty()) {
            ensureOwnedMedia(ownerId, memorialId, mediaIds);
        }
        var now = Timestamp.from(clock.instant());
        var params = new HashMap<String, Object>();
        params.put("entryId", entryId);
        params.put("memorialId", memorialId);
        params.put("entryType", command.entryType().trim().toUpperCase(Locale.ROOT));
        params.put("titleCiphertext", encryptNullable(command.title()));
        params.put("bodyCiphertext", cipher.encrypt(command.body().trim()));
        params.put("occurredOn", command.occurredOn());
        params.put("now", now);
        jdbc.update("""
                UPDATE memorial_entry
                   SET entry_type = :entryType, title_ciphertext = :titleCiphertext,
                       body_ciphertext = :bodyCiphertext, occurred_on = :occurredOn,
                       moderation_status = 'PENDING', moderation_risk_level = NULL,
                       rejection_reason_ciphertext = NULL, moderated_at = NULL,
                       updated_at = :now, version = version + 1
                 WHERE id = :entryId
                """, params);
        jdbc.update("DELETE FROM memorial_entry_media WHERE entry_id = :entryId", Map.of("entryId", entryId));
        for (int index = 0; index < mediaIds.size(); index++) {
            jdbc.update("""
                    INSERT INTO memorial_entry_media (entry_id, media_id, sort_order)
                    VALUES (:entryId, :mediaId, :sortOrder)
                    """, Map.of("entryId", entryId, "mediaId", mediaIds.get(index), "sortOrder", index));
        }
        jdbc.update("""
                UPDATE memorial SET updated_at = :now, version = version + 1 WHERE id = :memorialId
                """, params);
        var version = jdbc.queryForObject(
                "SELECT version FROM memorial_entry WHERE id = :entryId",
                Map.of("entryId", entryId), Integer.class);
        enqueueEntryModeration(entryId, memorialId, version == null ? 1 : version);
        return findEntry(entryId, ownerId);
    }

    @Transactional
    public void deleteEntry(UUID ownerId, UUID memorialId, UUID entryId) {
        memorials.getOwned(memorialId, ownerId);
        var now = Timestamp.from(clock.instant());
        var updated = jdbc.update("""
                UPDATE memorial_entry
                   SET status = 'DELETED', updated_at = :now, version = version + 1
                 WHERE id = :entryId AND memorial_id = :memorialId AND owner_id = :ownerId
                   AND status <> 'DELETED'
                """, Map.of(
                "entryId", entryId, "memorialId", memorialId, "ownerId", ownerId, "now", now));
        if (updated != 1) {
            throw new BusinessException("MEMORIAL_ENTRY_NOT_FOUND", "时间线内容不存在", 404);
        }
        jdbc.update("DELETE FROM memorial_entry_media WHERE entry_id = :entryId", Map.of("entryId", entryId));
        jdbc.update("""
                UPDATE memorial SET updated_at = :now, version = version + 1 WHERE id = :memorialId
                """, Map.of("memorialId", memorialId, "now", now));
    }

    private MediaView findMedia(UUID id, UUID ownerId) {
        return jdbc.queryForObject("""
                SELECT id, memorial_id, media_type, object_key, content_type, byte_size,
                       width, height, duration_seconds, status, moderation_status,
                       moderation_risk_level, rejection_reason_ciphertext, moderated_at,
                       EXISTS (
                           SELECT 1 FROM pet_profile p
                            WHERE p.memorial_id = media_asset.memorial_id
                              AND p.cover_media_id = media_asset.id
                       ) AS is_cover,
                       created_at, version
                  FROM media_asset
                 WHERE id = :id AND owner_id = :ownerId
                """, Map.of("id", id, "ownerId", ownerId), this::mapMedia);
    }

    private UploadIntentRow findUploadIntentForUpdate(UUID ownerId, UUID memorialId, UUID intentId) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, media_type, object_key, original_filename_ciphertext,
                           content_type, byte_size, width, height, duration_seconds,
                           status, expires_at, completed_media_id
                      FROM media_upload_intent
                     WHERE id = :id AND memorial_id = :memorialId AND owner_id = :ownerId
                     FOR UPDATE
                    """, Map.of("id", intentId, "memorialId", memorialId, "ownerId", ownerId),
                    (rs, rowNum) -> new UploadIntentRow(
                            (UUID) rs.getObject("id"),
                            rs.getString("media_type"),
                            rs.getString("object_key"),
                            rs.getBytes("original_filename_ciphertext"),
                            rs.getString("content_type"),
                            rs.getLong("byte_size"),
                            (Integer) rs.getObject("width"),
                            (Integer) rs.getObject("height"),
                            (Integer) rs.getObject("duration_seconds"),
                            rs.getString("status"),
                            rs.getTimestamp("expires_at").toInstant(),
                            (UUID) rs.getObject("completed_media_id")));
        } catch (EmptyResultDataAccessException exception) {
            throw new BusinessException("UPLOAD_INTENT_NOT_FOUND", "上传意图不存在或不属于该纪念空间", 404);
        }
    }

    private void enqueueModeration(UUID mediaId, UUID memorialId, UploadIntentRow intent) {
        var taskId = idGenerator.next();
        var payload = """
                {"media_id":"%s","memorial_id":"%s","object_key":"%s","media_type":"%s"}
                """.formatted(mediaId, memorialId, intent.objectKey(), intent.mediaType()).trim();
        jdbc.update("""
                INSERT INTO async_task (
                    id, task_type, idempotency_key, payload, status, run_after, created_at, updated_at)
                VALUES (
                    :id, 'MEDIA_MODERATION_REQUESTED', :idempotencyKey,
                    CAST(:payload AS jsonb), 'PENDING', now(), now(), now())
                ON CONFLICT (idempotency_key) DO NOTHING
                """, Map.of(
                "id", taskId,
                "idempotencyKey", "media-moderation:" + mediaId,
                "payload", payload));
    }

    private void enqueueObjectDeletion(UUID mediaId, UUID memorialId, String objectKey) {
        var taskId = idGenerator.next();
        var payload = """
                {"media_id":"%s","memorial_id":"%s","object_key":"%s"}
                """.formatted(mediaId, memorialId, objectKey).trim();
        jdbc.update("""
                INSERT INTO async_task (
                    id, task_type, idempotency_key, payload, status, run_after, created_at, updated_at)
                VALUES (
                    :id, 'MEDIA_OBJECT_DELETE_REQUESTED', :idempotencyKey,
                    CAST(:payload AS jsonb), 'PENDING', now(), now(), now())
                ON CONFLICT (idempotency_key) DO NOTHING
                """, Map.of(
                "id", taskId,
                "idempotencyKey", "media-object-delete:" + mediaId,
                "payload", payload));
    }

    private void enqueueEntryModeration(UUID entryId, UUID memorialId, int version) {
        var taskId = idGenerator.next();
        var payload = """
                {"entry_id":"%s","memorial_id":"%s","content_version":%d}
                """.formatted(entryId, memorialId, version).trim();
        jdbc.update("""
                INSERT INTO async_task (
                    id, task_type, idempotency_key, payload, status, run_after, created_at, updated_at)
                VALUES (
                    :id, 'MEMORIAL_ENTRY_MODERATION_REQUESTED', :idempotencyKey,
                    CAST(:payload AS jsonb), 'PENDING', now(), now(), now())
                ON CONFLICT (idempotency_key) DO NOTHING
                """, Map.of(
                "id", taskId,
                "idempotencyKey", "entry-moderation:" + entryId + ":" + version,
                "payload", payload));
    }

    private static String objectKey(
            UUID memorialId,
            UUID intentId,
            String originalFilename,
            String contentType) {
        var extension = extension(originalFilename, contentType);
        return "memorials/" + memorialId + "/" + intentId + extension;
    }

    private static String extension(String originalFilename, String contentType) {
        if (originalFilename != null) {
            var dot = originalFilename.lastIndexOf('.');
            if (dot >= 0 && dot < originalFilename.length() - 1) {
                var candidate = originalFilename.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (candidate.matches("[a-z0-9]{1,10}")) {
                    return "." + candidate;
                }
            }
        }
        return switch (contentType == null ? "" : contentType.toLowerCase(Locale.ROOT)) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "video/mp4" -> ".mp4";
            default -> "";
        };
    }

    private EntryView findEntry(UUID id, UUID ownerId) {
        var entry = jdbc.queryForObject("""
                SELECT id, memorial_id, entry_type, title_ciphertext, body_ciphertext,
                       occurred_on, status, moderation_status, moderation_risk_level,
                       rejection_reason_ciphertext, moderated_at,
                       created_at, updated_at, version
                  FROM memorial_entry
                 WHERE id = :id AND owner_id = :ownerId
                """, Map.of("id", id, "ownerId", ownerId), this::mapEntryWithoutMedia);
        return entry.withMedia(mediaByEntry(List.of(id)).getOrDefault(id, List.of()));
    }

    private Map<UUID, List<MediaView>> mediaByEntry(List<UUID> entryIds) {
        var rows = jdbc.query("""
                SELECT em.entry_id, m.id, m.memorial_id, m.media_type, m.object_key, m.content_type,
                       m.byte_size, m.width, m.height, m.duration_seconds, m.status,
                       m.moderation_status, m.moderation_risk_level,
                       m.rejection_reason_ciphertext, m.moderated_at,
                       EXISTS (
                           SELECT 1 FROM pet_profile p
                            WHERE p.memorial_id = m.memorial_id AND p.cover_media_id = m.id
                       ) AS is_cover,
                       m.created_at, m.version
                  FROM memorial_entry_media em
                  JOIN media_asset m ON m.id = em.media_id
                 WHERE em.entry_id IN (:entryIds)
                   AND m.status <> 'DELETED'
                 ORDER BY em.sort_order ASC
                """, Map.of("entryIds", entryIds), (rs, rowNum) -> Map.entry(
                (UUID) rs.getObject("entry_id"),
                mapMedia(rs, rowNum)));
        var grouped = new HashMap<UUID, List<MediaView>>();
        for (var row : rows) {
            grouped.computeIfAbsent(row.getKey(), ignored -> new ArrayList<>()).add(row.getValue());
        }
        return grouped;
    }

    private void ensureOwnedMedia(UUID ownerId, UUID memorialId, List<UUID> mediaIds) {
        var count = jdbc.queryForObject("""
                SELECT count(*)
                  FROM media_asset
                 WHERE id IN (:mediaIds)
                   AND memorial_id = :memorialId
                   AND owner_id = :ownerId
                   AND status <> 'DELETED'
                """, Map.of("mediaIds", mediaIds, "memorialId", memorialId, "ownerId", ownerId), Integer.class);
        if (count == null || count != mediaIds.size()) {
            throw new BusinessException("MEDIA_NOT_FOUND", "媒体不存在或不属于该纪念空间", 404);
        }
    }

    private static List<UUID> normalizedMediaIds(List<UUID> mediaIds) {
        if (mediaIds == null || mediaIds.isEmpty()) {
            return List.of();
        }
        return mediaIds.stream().distinct().toList();
    }

    private byte[] encryptNullable(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return cipher.encrypt(value.trim());
    }

    private static void validate(RegisterMediaCommand command) {
        if (command == null) {
            throw new BusinessException("VALIDATION_FAILED", "媒体信息不能为空", 422);
        }
        var mediaType = command.mediaType() == null ? "" : command.mediaType().trim().toUpperCase(Locale.ROOT);
        if (!mediaType.equals("IMAGE") && !mediaType.equals("VIDEO")) {
            throw new BusinessException("VALIDATION_FAILED", "媒体类型只支持IMAGE或VIDEO", 422);
        }
        if (command.objectKey() == null || command.objectKey().isBlank() || command.objectKey().length() > 512) {
            throw new BusinessException("VALIDATION_FAILED", "媒体对象键不能为空且不能超过512个字符", 422);
        }
        if (command.contentType() == null || command.contentType().isBlank() || command.contentType().length() > 120) {
            throw new BusinessException("VALIDATION_FAILED", "媒体Content-Type不能为空且不能超过120个字符", 422);
        }
        if (command.byteSize() < 0) {
            throw new BusinessException("VALIDATION_FAILED", "媒体大小不能为负数", 422);
        }
        if (command.width() != null && command.width() <= 0) {
            throw new BusinessException("VALIDATION_FAILED", "图片宽度必须为正数", 422);
        }
        if (command.height() != null && command.height() <= 0) {
            throw new BusinessException("VALIDATION_FAILED", "图片高度必须为正数", 422);
        }
        if (command.durationSeconds() != null && command.durationSeconds() < 0) {
            throw new BusinessException("VALIDATION_FAILED", "视频时长不能为负数", 422);
        }
    }

    private static void validate(PrepareUploadCommand command) {
        if (command == null) {
            throw new BusinessException("VALIDATION_FAILED", "上传信息不能为空", 422);
        }
        var mediaType = command.mediaType() == null ? "" : command.mediaType().trim().toUpperCase(Locale.ROOT);
        if (!mediaType.equals("IMAGE") && !mediaType.equals("VIDEO")) {
            throw new BusinessException("VALIDATION_FAILED", "媒体类型只支持IMAGE或VIDEO", 422);
        }
        if (command.originalFilename() != null && command.originalFilename().length() > 160) {
            throw new BusinessException("VALIDATION_FAILED", "原文件名不能超过160个字符", 422);
        }
        if (command.contentType() == null || command.contentType().isBlank() || command.contentType().length() > 120) {
            throw new BusinessException("VALIDATION_FAILED", "媒体Content-Type不能为空且不能超过120个字符", 422);
        }
        if (command.byteSize() < 0) {
            throw new BusinessException("VALIDATION_FAILED", "媒体大小不能为负数", 422);
        }
        if (command.width() != null && command.width() <= 0) {
            throw new BusinessException("VALIDATION_FAILED", "图片宽度必须为正数", 422);
        }
        if (command.height() != null && command.height() <= 0) {
            throw new BusinessException("VALIDATION_FAILED", "图片高度必须为正数", 422);
        }
        if (command.durationSeconds() != null && command.durationSeconds() < 0) {
            throw new BusinessException("VALIDATION_FAILED", "视频时长不能为负数", 422);
        }
    }

    private static void validate(CreateEntryCommand command) {
        if (command == null) {
            throw new BusinessException("VALIDATION_FAILED", "时间线内容不能为空", 422);
        }
        var entryType = command.entryType() == null ? "" : command.entryType().trim().toUpperCase(Locale.ROOT);
        if (!entryType.equals("NOTE") && !entryType.equals("MILESTONE")) {
            throw new BusinessException("VALIDATION_FAILED", "时间线类型只支持NOTE或MILESTONE", 422);
        }
        if (command.title() != null && command.title().length() > 120) {
            throw new BusinessException("VALIDATION_FAILED", "标题不能超过120个字符", 422);
        }
        if (command.body() == null || command.body().isBlank() || command.body().length() > 2000) {
            throw new BusinessException("VALIDATION_FAILED", "正文不能为空且不能超过2000个字符", 422);
        }
        if (normalizedMediaIds(command.mediaIds()).size() > MAX_ENTRY_MEDIA) {
            throw new BusinessException("VALIDATION_FAILED", "单条时间线最多关联9个媒体", 422);
        }
    }

    private EntryView mapEntryWithoutMedia(ResultSet rs, int rowNum) throws SQLException {
        return new EntryView(
                (UUID) rs.getObject("id"),
                (UUID) rs.getObject("memorial_id"),
                rs.getString("entry_type"),
                cipher.decrypt(rs.getBytes("title_ciphertext")),
                cipher.decrypt(rs.getBytes("body_ciphertext")),
                rs.getObject("occurred_on", LocalDate.class),
                rs.getString("status"),
                rs.getString("moderation_status"),
                rs.getString("moderation_risk_level"),
                cipher.decrypt(rs.getBytes("rejection_reason_ciphertext")),
                rs.getTimestamp("moderated_at") == null ? null : rs.getTimestamp("moderated_at").toInstant(),
                List.of(),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getInt("version"));
    }

    private MediaView mapMedia(ResultSet rs, int rowNum) throws SQLException {
        return new MediaView(
                (UUID) rs.getObject("id"),
                (UUID) rs.getObject("memorial_id"),
                rs.getString("media_type"),
                rs.getString("object_key"),
                rs.getString("content_type"),
                rs.getLong("byte_size"),
                (Integer) rs.getObject("width"),
                (Integer) rs.getObject("height"),
                (Integer) rs.getObject("duration_seconds"),
                rs.getString("status"),
                rs.getString("moderation_status"),
                rs.getString("moderation_risk_level"),
                cipher.decrypt(rs.getBytes("rejection_reason_ciphertext")),
                rs.getTimestamp("moderated_at") == null ? null : rs.getTimestamp("moderated_at").toInstant(),
                rs.getBoolean("is_cover"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getInt("version"));
    }

    public record RegisterMediaCommand(
            String mediaType,
            String objectKey,
            String originalFilename,
            String contentType,
            long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds) {
    }

    public record PrepareUploadCommand(
            String mediaType,
            String originalFilename,
            String contentType,
            long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds) {
    }

    public record CompleteUploadCommand(String completionProof) {
    }

    public record UploadIntentView(
            UUID id,
            UUID memorialId,
            String mediaType,
            String objectKey,
            String storageProvider,
            String uploadUrl,
            Map<String, String> uploadHeaders,
            String completionProof,
            Instant expiresAt,
            String status,
            UUID completedMediaId) {
    }

    public record CreateEntryCommand(
            String entryType,
            String title,
            String body,
            LocalDate occurredOn,
            List<UUID> mediaIds) {
    }

    public record MediaView(
            UUID id,
            UUID memorialId,
            String mediaType,
            String objectKey,
            String contentType,
            long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds,
            String status,
            String moderationStatus,
            String moderationRiskLevel,
            String rejectionReason,
            Instant moderatedAt,
            boolean cover,
            Instant createdAt,
            int version) {
    }

    public record EntryView(
            UUID id,
            UUID memorialId,
            String entryType,
            String title,
            String body,
            LocalDate occurredOn,
            String status,
            String moderationStatus,
            String moderationRiskLevel,
            String rejectionReason,
            Instant moderatedAt,
            List<MediaView> media,
            Instant createdAt,
            Instant updatedAt,
            int version) {
        EntryView withMedia(List<MediaView> media) {
            return new EntryView(
                    id, memorialId, entryType, title, body, occurredOn, status,
                    moderationStatus, moderationRiskLevel, rejectionReason, moderatedAt,
                    List.copyOf(media), createdAt, updatedAt, version);
        }
    }

    private record UploadIntentRow(
            UUID id,
            String mediaType,
            String objectKey,
            byte[] originalFilenameCiphertext,
            String contentType,
            long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds,
            String status,
            Instant expiresAt,
            UUID completedMediaId) {
    }

    private record DeleteMediaRow(String mediaType, long byteSize, String objectKey) {
    }
}
