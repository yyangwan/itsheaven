package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations/{organizationId}/staff")
public class StaffAdminController {
    private final StaffManagementService staff;
    private final CurrentActorProvider actors;
    private final AuditService audit;

    public StaffAdminController(StaffManagementService staff, CurrentActorProvider actors, AuditService audit) {
        this.staff = staff;
        this.actors = actors;
        this.audit = audit;
    }

    @GetMapping
    public ApiResponse<List<StaffManagementService.StaffView>> list(
            @PathVariable UUID organizationId,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN");
        var result = staff.list(actor, organizationId);
        audit.record(request, actor, "STAFF_LIST", "ORGANIZATION", organizationId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<StaffManagementService.StaffCreated> create(
            @PathVariable UUID organizationId,
            @Valid @RequestBody CreateStaffRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN");
        var result = staff.create(
                actor,
                organizationId,
                body.username(),
                body.displayName(),
                body.password(),
                body.roles(),
                body.storeId(),
                body.requireTotp());
        audit.record(request, actor, "STAFF_CREATE", "STAFF", result.staff().id().toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    @PatchMapping("/{staffId}/roles")
    public ApiResponse<StaffManagementService.StaffView> updateRoles(
            @PathVariable UUID organizationId,
            @PathVariable UUID staffId,
            @Valid @RequestBody UpdateRolesRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN");
        var result = staff.updateRoles(actor, organizationId, staffId, body.roles());
        audit.record(request, actor, "STAFF_UPDATE_ROLES", "STAFF", staffId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    @PatchMapping("/{staffId}/status")
    public ApiResponse<StaffManagementService.StaffView> updateStatus(
            @PathVariable UUID organizationId,
            @PathVariable UUID staffId,
            @Valid @RequestBody UpdateStatusRequest body,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN");
        var result = staff.updateStatus(actor, organizationId, staffId, body.status());
        audit.record(request, actor, "STAFF_UPDATE_STATUS", "STAFF", staffId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    @PostMapping("/{staffId}/totp/reset")
    public ApiResponse<StaffManagementService.TotpSetup> resetTotp(
            @PathVariable UUID organizationId,
            @PathVariable UUID staffId,
            HttpServletRequest request) {
        var actor = actors.requireStaffAny(request, "PLATFORM_ADMIN", "ORG_ADMIN");
        var result = staff.resetTotp(actor, organizationId, staffId);
        audit.record(request, actor, "STAFF_RESET_TOTP", "STAFF", staffId.toString(), "SUCCESS");
        return ApiResponse.success(requestId(request), result);
    }

    private static String requestId(HttpServletRequest request) {
        return (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
    }

    public record CreateStaffRequest(
            @NotBlank @Size(max = 80) String username,
            @NotBlank @Size(max = 120) String displayName,
            @NotBlank @Size(min = 8, max = 256) String password,
            @NotEmpty List<@NotBlank @Size(max = 40) String> roles,
            UUID storeId,
            boolean requireTotp) {
    }

    public record UpdateRolesRequest(@NotEmpty List<@NotBlank @Size(max = 40) String> roles) {
    }

    public record UpdateStatusRequest(@NotBlank @Size(max = 24) String status) {
    }
}
