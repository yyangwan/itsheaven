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
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class VisitorInteractionController {
    private static final String GUEST_HEADER = "X-Guest-Session";

    private final VisitorInteractionService service;
    private final CurrentActorProvider actors;
    private final AuthService auth;
    private final AuditService audit;

    public VisitorInteractionController(
            VisitorInteractionService service,
            CurrentActorProvider actors,
            AuthService auth,
            AuditService audit) {
        this.service = service;
        this.actors = actors;
        this.auth = auth;
        this.audit = audit;
    }

    @PostMapping("/public/shares/{token}/guest-sessions")
    public ApiResponse<VisitorInteractionService.GuestSessionView> createSession(
            @PathVariable @Size(min = 32, max = 128) String token,
            HttpServletRequest request) {
        var result = service.createSession(token, request.getRemoteAddr(), request.getHeader(HttpHeaders.USER_AGENT));
        return ApiResponse.success(requestId(request), result);
    }

    @PostMapping("/public/interactions/candles")
    public ApiResponse<VisitorInteractionService.CandleView> offerCandle(
            @RequestHeader(GUEST_HEADER) @Size(min = 32, max = 128) String guestToken,
            HttpServletRequest request) {
        return ApiResponse.success(requestId(request), service.offerCandle(guestToken));
    }

    @PostMapping("/public/interactions/messages")
    public ResponseEntity<ApiResponse<VisitorInteractionService.CreatedMessageView>> createMessage(
            @RequestHeader(GUEST_HEADER) @Size(min = 32, max = 128) String guestToken,
            @Valid @RequestBody CreateMessageRequest body,
            HttpServletRequest request) {
        var created = service.createMessage(guestToken, body.nickname(), body.body());
        return ResponseEntity.accepted().body(ApiResponse.success(requestId(request), created));
    }

    @PostMapping("/public/interactions/messages/{messageId}/reports")
    public ApiResponse<VisitorInteractionService.ReportView> reportMessage(
            @RequestHeader(GUEST_HEADER) @Size(min = 32, max = 128) String guestToken,
            @PathVariable UUID messageId,
            @Valid @RequestBody ReportMessageRequest body,
            HttpServletRequest request) {
        return ApiResponse.success(requestId(request), service.reportMessage(guestToken, messageId, body.reason()));
    }

    @GetMapping("/memorials/{memorialId}/visitor-messages")
    public ApiResponse<List<VisitorInteractionService.OwnerMessageView>> ownerMessages(
            @PathVariable UUID memorialId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        return ApiResponse.success(requestId(request), service.ownerMessages(actor.actorId(), memorialId));
    }

    @DeleteMapping("/memorials/{memorialId}/visitor-messages/{messageId}")
    public ResponseEntity<Void> deleteMessage(
            @PathVariable UUID memorialId,
            @PathVariable UUID messageId,
            HttpServletRequest request) {
        var actor = actors.requireUser(request);
        service.deleteMessage(actor.actorId(), memorialId, messageId);
        audit.record(request, actor, "VISITOR_MESSAGE_DELETE", "VISITOR_MESSAGE", messageId.toString(), "SUCCESS");
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/admin/visitor-messages/{messageId}/moderation-results")
    public ApiResponse<VisitorInteractionService.ModerationView> moderate(
            @PathVariable UUID messageId,
            @Valid @RequestBody ModerationRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaff(request, "PLATFORM_ADMIN");
        if (!auth.isHighPrivilegeActive(actor)) {
            throw new BusinessException("REAUTH_REQUIRED", "请先完成后台二次验证", 403);
        }
        var result = service.moderate(actor.actorId(), messageId,
                new VisitorInteractionService.ModerationCommand(
                        body.decision(), body.riskLevel(), body.reason(), body.ruleVersion()));
        audit.record(request, actor, "VISITOR_MESSAGE_MODERATION_RESULT", "VISITOR_MESSAGE", messageId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record CreateMessageRequest(
            @Size(max = 20) String nickname,
            @NotBlank @Size(max = 300) String body) {}

    public record ReportMessageRequest(@Size(max = 200) String reason) {}

    public record ModerationRequest(
            @NotBlank @Size(max = 24) String decision,
            @NotBlank @Size(max = 8) String riskLevel,
            @Size(max = 500) String reason,
            @Size(max = 64) String ruleVersion) {}
}
