package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/memorials/{memorialId}")
public class MemorialContentController {
    private final MemorialContentService service;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public MemorialContentController(
            MemorialContentService service,
            CurrentActorProvider actors,
            AuditService audit) {
        this.service = service;
        this.actors = actors;
        this.audit = audit;
    }

    @PostMapping("/media/upload-intents")
    public ResponseEntity<ApiResponse<MemorialContentService.UploadIntentView>> prepareUpload(
            @PathVariable UUID memorialId,
            @Valid @RequestBody PrepareUploadRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var intent = service.prepareUpload(actor.actorId(), memorialId, new MemorialContentService.PrepareUploadCommand(
                body.mediaType(),
                body.originalFilename(),
                body.contentType(),
                body.byteSize(),
                body.width(),
                body.height(),
                body.durationSeconds()));
        audit.record(request, actor, "MEDIA_UPLOAD_PREPARE", "MEMORIAL", memorialId.toString(), "SUCCESS");
        return ResponseEntity.created(URI.create(
                        "/api/v1/memorials/" + memorialId + "/media/upload-intents/" + intent.id()))
                .body(ApiResponse.success(requestId(request), intent));
    }

    @PostMapping("/media/upload-intents/{intentId}/complete")
    public ApiResponse<MemorialContentService.MediaView> completeUpload(
            @PathVariable UUID memorialId,
            @PathVariable UUID intentId,
            @Valid @RequestBody CompleteUploadRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var media = service.completeUpload(
                actor.actorId(), memorialId, intentId,
                new MemorialContentService.CompleteUploadCommand(body.completionProof()));
        audit.record(request, actor, "MEDIA_UPLOAD_COMPLETE", "MEDIA", media.id().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), media);
    }

    @PostMapping("/media")
    public ResponseEntity<ApiResponse<MemorialContentService.MediaView>> registerMedia(
            @PathVariable UUID memorialId,
            @Valid @RequestBody RegisterMediaRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var media = service.registerMedia(actor.actorId(), memorialId, new MemorialContentService.RegisterMediaCommand(
                body.mediaType(),
                body.objectKey(),
                body.originalFilename(),
                body.contentType(),
                body.byteSize(),
                body.width(),
                body.height(),
                body.durationSeconds()));
        audit.record(request, actor, "MEDIA_REGISTER", "MEMORIAL", memorialId.toString(), "SUCCESS");
        return ResponseEntity.created(URI.create("/api/v1/memorials/" + memorialId + "/media/" + media.id()))
                .body(ApiResponse.success(requestId(request), media));
    }

    @GetMapping("/media")
    public ApiResponse<List<MemorialContentService.MediaView>> listMedia(
            @PathVariable UUID memorialId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var media = service.listMedia(actor.actorId(), memorialId);
        audit.record(request, actor, "MEDIA_LIST", "MEMORIAL", memorialId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), media);
    }

    @PutMapping("/media/{mediaId}/cover")
    public ApiResponse<MemorialContentService.MediaView> setCover(
            @PathVariable UUID memorialId,
            @PathVariable UUID mediaId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var media = service.setCover(actor.actorId(), memorialId, mediaId);
        audit.record(request, actor, "MEMORIAL_COVER_SET", "MEDIA", mediaId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), media);
    }

    @DeleteMapping("/media/{mediaId}")
    public ResponseEntity<Void> deleteMedia(
            @PathVariable UUID memorialId,
            @PathVariable UUID mediaId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        service.deleteMedia(actor.actorId(), memorialId, mediaId);
        audit.record(request, actor, "MEDIA_DELETE", "MEDIA", mediaId.toString(), "SUCCESS");
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/entries")
    public ResponseEntity<ApiResponse<MemorialContentService.EntryView>> createEntry(
            @PathVariable UUID memorialId,
            @Valid @RequestBody CreateEntryRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var entry = service.createEntry(actor.actorId(), memorialId, new MemorialContentService.CreateEntryCommand(
                body.entryType(),
                body.title(),
                body.body(),
                body.occurredOn(),
                body.mediaIds()));
        audit.record(request, actor, "MEMORIAL_ENTRY_CREATE", "MEMORIAL", memorialId.toString(), "SUCCESS");
        return ResponseEntity.created(URI.create("/api/v1/memorials/" + memorialId + "/entries/" + entry.id()))
                .body(ApiResponse.success(requestId(request), entry));
    }

    @GetMapping("/entries")
    public ApiResponse<List<MemorialContentService.EntryView>> listEntries(
            @PathVariable UUID memorialId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var entries = service.listEntries(actor.actorId(), memorialId);
        audit.record(request, actor, "MEMORIAL_ENTRY_LIST", "MEMORIAL", memorialId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), entries);
    }

    @PatchMapping("/entries/{entryId}")
    public ApiResponse<MemorialContentService.EntryView> updateEntry(
            @PathVariable UUID memorialId,
            @PathVariable UUID entryId,
            @Valid @RequestBody CreateEntryRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var entry = service.updateEntry(actor.actorId(), memorialId, entryId,
                new MemorialContentService.CreateEntryCommand(
                        body.entryType(), body.title(), body.body(), body.occurredOn(), body.mediaIds()));
        audit.record(request, actor, "MEMORIAL_ENTRY_UPDATE", "MEMORIAL_ENTRY", entryId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), entry);
    }

    @DeleteMapping("/entries/{entryId}")
    public ResponseEntity<Void> deleteEntry(
            @PathVariable UUID memorialId,
            @PathVariable UUID entryId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        service.deleteEntry(actor.actorId(), memorialId, entryId);
        audit.record(request, actor, "MEMORIAL_ENTRY_DELETE", "MEMORIAL_ENTRY", entryId.toString(), "SUCCESS");
        return ResponseEntity.noContent().build();
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record RegisterMediaRequest(
            @NotBlank @Size(max = 16) String mediaType,
            @NotBlank @Size(max = 512) String objectKey,
            @Size(max = 160) String originalFilename,
            @NotBlank @Size(max = 120) String contentType,
            @PositiveOrZero long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds) {
    }

    public record PrepareUploadRequest(
            @NotBlank @Size(max = 16) String mediaType,
            @Size(max = 160) String originalFilename,
            @NotBlank @Size(max = 120) String contentType,
            @PositiveOrZero long byteSize,
            Integer width,
            Integer height,
            Integer durationSeconds) {
    }

    public record CompleteUploadRequest(
            @NotBlank @Size(max = 256) String completionProof) {
    }

    public record CreateEntryRequest(
            @NotBlank @Size(max = 24) String entryType,
            @Size(max = 120) String title,
            @NotBlank @Size(max = 2000) String body,
            LocalDate occurredOn,
            List<UUID> mediaIds) {
    }
}
