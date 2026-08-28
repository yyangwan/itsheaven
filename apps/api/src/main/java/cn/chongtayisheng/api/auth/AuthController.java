package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService auth;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public AuthController(AuthService auth, CurrentActorProvider actors, AuditService audit) {
        this.auth = auth;
        this.actors = actors;
        this.audit = audit;
    }

    @PostMapping("/wechat-miniapp/login")
    public ApiResponse<TokenView> wechatMiniappLogin(
            @Valid @RequestBody WechatMiniappLoginRequest body,
            HttpServletRequest request) {
        var result = auth.loginMiniapp(body.code(), body.nickname(), request.getHeader("User-Agent"), remoteIp(request));
        audit.record(request, null, "AUTH_WECHAT_LOGIN", "SESSION", null, "SUCCESS");
        return ApiResponse.success(requestId(request), TokenView.from(result));
    }

    @PostMapping("/staff/login")
    public ApiResponse<TokenView> staffLogin(
            @Valid @RequestBody StaffLoginRequest body,
            HttpServletRequest request) {
        var result = auth.loginStaff(
                body.username(), body.password(), body.totpCode(), request.getHeader("User-Agent"), remoteIp(request));
        audit.record(request, null, "AUTH_STAFF_LOGIN", "SESSION", null, "SUCCESS");
        return ApiResponse.success(requestId(request), TokenView.from(result));
    }

    @PostMapping("/staff/reauth")
    public ApiResponse<ReauthView> staffReauth(
            @Valid @RequestBody StaffReauthRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request);
        var result = auth.reauthenticateStaff(actor, body.password(), body.totpCode());
        audit.record(request, actor, "AUTH_STAFF_REAUTH", "SESSION", actor.sessionId().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), ReauthView.from(result));
    }

    @PostMapping("/refresh")
    public ApiResponse<TokenView> refresh(
            @Valid @RequestBody RefreshRequest body,
            HttpServletRequest request) {
        var result = auth.refresh(body.refreshToken(), request.getHeader("User-Agent"), remoteIp(request));
        audit.record(request, null, "AUTH_REFRESH", "SESSION", null, "SUCCESS");
        return ApiResponse.success(requestId(request), TokenView.from(result));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest request) {
        var actor = actors.requireActor(request);
        auth.logout(actor);
        audit.record(request, actor, "AUTH_LOGOUT", "SESSION", actor.sessionId().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), null);
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    private static String remoteIp(HttpServletRequest request) {
        var forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    public record WechatMiniappLoginRequest(
            @NotBlank @Size(max = 256) String code,
            @Size(max = 80) String nickname) {
    }

    public record StaffLoginRequest(
            @NotBlank @Size(max = 80) String username,
            @NotBlank @Size(max = 256) String password,
            @Size(min = 6, max = 6) String totpCode) {
    }

    public record RefreshRequest(@NotBlank @Size(max = 256) String refreshToken) {
    }

    public record StaffReauthRequest(
            @NotBlank @Size(max = 256) String password,
            @Size(min = 6, max = 6) String totpCode) {
    }

    public record TokenView(String accessToken, String refreshToken, String tokenType, long expiresIn) {
        static TokenView from(AuthService.AuthTokens tokens) {
            return new TokenView(tokens.accessToken(), tokens.refreshToken(), tokens.tokenType(), tokens.expiresIn());
        }
    }

    public record ReauthView(java.time.Instant privilegedUntil) {
        static ReauthView from(AuthService.ReauthResult result) {
            return new ReauthView(result.privilegedUntil());
        }
    }
}
