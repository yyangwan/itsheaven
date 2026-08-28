package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.IdempotencyService;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import cn.chongtayisheng.memorial.application.CreateMemorialCommand;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import cn.chongtayisheng.memorial.application.UpdateMemorialCommand;
import cn.chongtayisheng.memorial.domain.Memorial;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/memorials")
public class MemorialController {
    private final MemorialApplicationService service;
    private final IdempotencyService idempotency;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public MemorialController(
            MemorialApplicationService service,
            IdempotencyService idempotency,
            CurrentActorProvider actors,
            AuditService audit) {
        this.service = service;
        this.idempotency = idempotency;
        this.actors = actors;
        this.audit = audit;
    }

    @PostMapping
    @Transactional
    public ResponseEntity<ApiResponse<MemorialView>> create(
            @org.springframework.web.bind.annotation.RequestHeader(name = "Idempotency-Key", required = false)
            String idempotencyKey,
            @Valid @RequestBody CreateMemorialRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var created = idempotency.execute(
                idempotencyKey,
                actor.actorId(),
                "MEMORIAL_CREATE",
                body,
                () -> service.create(new CreateMemorialCommand(
                        actor.actorId(), body.name(), body.species(), body.breed(), body.sex(),
                        body.birthDate(), body.deathDate(), body.epitaph())),
                Memorial::id,
                id -> service.getOwned(id, actor.actorId()));
        audit.record(request, actor, "MEMORIAL_CREATE", "MEMORIAL", created.id().toString(), "SUCCESS");
        return ResponseEntity.created(URI.create("/api/v1/memorials/" + created.id()))
                .body(ApiResponse.success(requestId(request), MemorialView.from(created)));
    }

    @GetMapping
    public ApiResponse<List<MemorialView>> list(HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var memorials = service.listOwned(actor.actorId()).stream().map(MemorialView::from).toList();
        audit.record(request, actor, "MEMORIAL_LIST", "USER", actor.actorId().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), memorials);
    }

    @GetMapping("/{id}")
    public ApiResponse<MemorialView> get(
            @PathVariable UUID id,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var memorial = service.getOwned(id, actor.actorId());
        audit.record(request, actor, "MEMORIAL_READ", "MEMORIAL", id.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), MemorialView.from(memorial));
    }

    @PatchMapping("/{id}")
    public ApiResponse<MemorialView> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateMemorialRequest body,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        var memorial = service.updateOwned(new UpdateMemorialCommand(
                id,
                actor.actorId(),
                body.name(),
                body.species(),
                body.breed(),
                body.sex(),
                body.birthDate(),
                body.deathDate(),
                body.epitaph()));
        audit.record(request, actor, "MEMORIAL_UPDATE", "MEMORIAL", id.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), MemorialView.from(memorial));
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record CreateMemorialRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 40) String species,
            @Size(max = 120) String breed,
            @Size(max = 16) String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            @Size(max = 500) String epitaph) {
    }

    public record UpdateMemorialRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Size(max = 40) String species,
            @Size(max = 120) String breed,
            @Size(max = 16) String sex,
            LocalDate birthDate,
            LocalDate deathDate,
            @Size(max = 500) String epitaph) {
    }

    public record MemorialView(
            UUID id,
            String status,
            String privacy,
            String plan,
            java.time.Instant retentionUntil,
            int version,
            PetView pet) {
        static MemorialView from(Memorial memorial) {
            return new MemorialView(
                    memorial.id(), memorial.status().name(), memorial.privacyLevel().name(),
                    memorial.planType().name(), memorial.retentionUntil(), memorial.version(),
                    new PetView(memorial.pet().name(), memorial.pet().species(), memorial.pet().breed(),
                            memorial.pet().sex(), memorial.pet().birthDate(), memorial.pet().deathDate(),
                            memorial.pet().epitaph()));
        }
    }

    public record PetView(
            String name, String species, String breed, String sex,
            LocalDate birthDate, LocalDate deathDate, String epitaph) {
    }
}
