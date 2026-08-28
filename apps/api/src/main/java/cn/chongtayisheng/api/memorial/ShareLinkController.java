package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ShareLinkController {
    private final ShareLinkService service;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public ShareLinkController(ShareLinkService service, CurrentActorProvider actors, AuditService audit) {
        this.service = service;
        this.actors = actors;
        this.audit = audit;
    }

    @PostMapping("/memorials/{memorialId}/share-links")
    public ResponseEntity<ApiResponse<ShareLinkService.CreatedShareLink>> create(
            @PathVariable UUID memorialId,
            @Valid @RequestBody CreateShareLinkRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var created = service.create(actor.actorId(), memorialId,
                new ShareLinkService.CreateShareLinkCommand(body.scope(), body.expiration(), body.selectedEntryIds()));
        audit.record(request, actor, "SHARE_LINK_CREATE", "SHARE_LINK", created.id().toString(), "SUCCESS");
        return ResponseEntity.created(URI.create("/api/v1/memorials/" + memorialId + "/share-links/" + created.id()))
                .body(ApiResponse.success(requestId(request), created));
    }

    @GetMapping("/memorials/{memorialId}/share-links")
    public ApiResponse<List<ShareLinkService.ShareLinkView>> list(
            @PathVariable UUID memorialId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        return ApiResponse.success(requestId(request), service.list(actor.actorId(), memorialId));
    }

    @DeleteMapping("/memorials/{memorialId}/share-links/{linkId}")
    public ResponseEntity<Void> revoke(
            @PathVariable UUID memorialId,
            @PathVariable UUID linkId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        service.revoke(actor.actorId(), memorialId, linkId);
        audit.record(request, actor, "SHARE_LINK_REVOKE", "SHARE_LINK", linkId.toString(), "SUCCESS");
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/public/shares/{token}")
    public ApiResponse<ShareLinkService.PublicMemorialView> publicView(
            @PathVariable @Size(min = 32, max = 128) String token,
            HttpServletRequest request) {
        return ApiResponse.success(requestId(request), service.publicView(token));
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record CreateShareLinkRequest(
            @NotBlank @Size(max = 24) String scope,
            @NotBlank @Size(max = 16) String expiration,
            @Size(max = 100) List<UUID> selectedEntryIds) {}
}
