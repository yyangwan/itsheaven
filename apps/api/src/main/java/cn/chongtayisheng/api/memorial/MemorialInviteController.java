package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.IdempotencyService;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MemorialInviteController {
    private final MemorialInviteService invites;
    private final IdempotencyService idempotency;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public MemorialInviteController(
            MemorialInviteService invites,
            IdempotencyService idempotency,
            CurrentActorProvider actors,
            AuditService audit) {
        this.invites = invites;
        this.idempotency = idempotency;
        this.actors = actors;
        this.audit = audit;
    }

    @PostMapping("/api/v1/organizations/{organizationId}/memorial-invites")
    @Transactional
    public ResponseEntity<ApiResponse<MemorialInviteService.CreatedInvite>> create(
            @PathVariable UUID organizationId,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateInviteRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN", "ORG_STAFF");
        var result = idempotency.execute(
                idempotencyKey,
                actor.actorId(),
                "MEMORIAL_INVITE_CREATE",
                body,
                () -> invites.create(
                        actor,
                        organizationId,
                        body.storeId(),
                        new MemorialInviteService.CreateInviteCommand(
                                body.name(),
                                body.species(),
                                body.breed(),
                                body.sex(),
                                body.birthDate(),
                                body.deathDate(),
                                body.epitaph())),
                created -> created.invite().id(),
                id -> new MemorialInviteService.CreatedInvite(invites.getForReplay(id), null, null));
        audit.record(request, actor, "MEMORIAL_INVITE_CREATE", "INVITE", result.invite().id().toString(), "SUCCESS");
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + organizationId
                        + "/memorial-invites/" + result.invite().id()))
                .body(ApiResponse.success(requestId(request), result));
    }

    @PostMapping("/api/v1/memorial-invites/claim")
    @Transactional
    public ApiResponse<MemorialInviteService.ClaimedInvite> claim(
            @Valid @RequestBody ClaimInviteRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var result = invites.claim(actor, body.claimToken());
        audit.record(request, actor, "MEMORIAL_INVITE_CLAIM", "INVITE", result.invite().id().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record CreateInviteRequest(
            UUID storeId,
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 40) String species,
            @Size(max = 120) String breed,
            @Size(max = 16) String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            @Size(max = 500) String epitaph) {
    }

    public record ClaimInviteRequest(@NotBlank @Size(max = 256) String claimToken) {
    }
}
