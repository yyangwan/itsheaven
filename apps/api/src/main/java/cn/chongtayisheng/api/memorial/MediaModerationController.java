package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.api.auth.AuditService;
import cn.chongtayisheng.api.auth.AuthService;
import cn.chongtayisheng.api.auth.CurrentActorProvider;
import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import cn.chongtayisheng.common.api.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/media")
public class MediaModerationController {
    private final MediaModerationService service;
    private final CurrentActorProvider actors;
    private final AuthService auth;
    private final AuditService audit;

    public MediaModerationController(
            MediaModerationService service,
            CurrentActorProvider actors,
            AuthService auth,
            AuditService audit) {
        this.service = service;
        this.actors = actors;
        this.auth = auth;
        this.audit = audit;
    }

    @PostMapping("/{mediaId}/moderation-results")
    public ApiResponse<MediaModerationService.ModerationResultView> record(
            @PathVariable UUID mediaId,
            @Valid @RequestBody ModerationResultRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaff(request, "PLATFORM_ADMIN");
        if (!auth.isHighPrivilegeActive(actor)) {
            throw new BusinessException("REAUTH_REQUIRED", "请先完成后台二次验证", 403);
        }
        var result = service.record(actor.actorId(), mediaId, new MediaModerationService.ModerationResultCommand(
                body.decision(), body.riskLevel(), body.reason(), body.source(),
                body.ruleVersion(), body.providerResultDigest()));
        audit.record(request, actor, "MEDIA_MODERATION_RESULT", "MEDIA", mediaId.toString(), "SUCCESS");
        return ApiResponse.success((String) request.getAttribute(RequestIdFilter.ATTRIBUTE), result);
    }

    public record ModerationResultRequest(
            @NotBlank @Size(max = 24) String decision,
            @NotBlank @Size(max = 8) String riskLevel,
            @Size(max = 500) String reason,
            @Size(max = 32) String source,
            @Size(max = 64) String ruleVersion,
            @Size(max = 128) String providerResultDigest) {
    }
}
