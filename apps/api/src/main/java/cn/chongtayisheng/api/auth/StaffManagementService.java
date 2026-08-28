package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.memorial.TextCipher;
import cn.chongtayisheng.common.api.BusinessException;
import cn.chongtayisheng.common.id.IdGenerator;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StaffManagementService {
    private static final List<String> ALLOWED_ROLES = List.of("PLATFORM_ADMIN", "ORG_ADMIN", "ORG_STAFF");
    private static final List<String> ALLOWED_STATUSES = List.of("ACTIVE", "FROZEN", "LEFT");

    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator idGenerator;
    private final PasswordHasher passwordHasher;
    private final TotpService totp;
    private final TextCipher cipher;
    private final AuthService auth;

    public StaffManagementService(
            NamedParameterJdbcTemplate jdbc,
            IdGenerator idGenerator,
            PasswordHasher passwordHasher,
            TotpService totp,
            TextCipher cipher,
            AuthService auth) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
        this.passwordHasher = passwordHasher;
        this.totp = totp;
        this.cipher = cipher;
        this.auth = auth;
    }

    @Transactional(readOnly = true)
    public List<StaffView> list(CurrentActor actor, UUID organizationId) {
        ensureManageAllowed(actor, organizationId);
        return jdbc.query("""
                SELECT id, organization_id, store_id, username, display_name, roles,
                       require_totp, totp_confirmed_at, status, created_at, updated_at, version
                  FROM org_staff
                 WHERE organization_id = :organizationId
                 ORDER BY created_at DESC
                """, Map.of("organizationId", organizationId), (rs, row) -> new StaffView(
                rs.getObject("id", UUID.class),
                rs.getObject("organization_id", UUID.class),
                rs.getObject("store_id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                roles(rs.getString("roles")),
                rs.getBoolean("require_totp"),
                instantOrNull(rs.getTimestamp("totp_confirmed_at")),
                rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version")));
    }

    @Transactional
    public StaffCreated create(
            CurrentActor actor,
            UUID organizationId,
            String username,
            String displayName,
            String password,
            List<String> requestedRoles,
            UUID storeId,
            boolean requireTotp) {
        ensureManageAllowed(actor, organizationId);
        ensureHighPrivilege(actor);
        ensureOrganizationActive(organizationId);
        if (storeId != null) {
            ensureStoreBelongsToOrganization(storeId, organizationId);
        }
        var normalizedRoles = normalizeRoles(requestedRoles);
        ensureRolesAssignable(actor, normalizedRoles);
        var id = idGenerator.next();
        var secret = requireTotp ? totp.newSecret() : null;
        var parameters = new HashMap<String, Object>();
        parameters.put("id", id);
        parameters.put("organizationId", organizationId);
        parameters.put("storeId", storeId);
        parameters.put("username", normalizeUsername(username));
        parameters.put("displayName", displayName.trim());
        parameters.put("passwordHash", passwordHasher.hash(password));
        parameters.put("roles", String.join(",", normalizedRoles));
        parameters.put("requireTotp", requireTotp);
        parameters.put("totpSecret", secret == null ? null : cipher.encrypt(secret));
        try {
            jdbc.update("""
                    INSERT INTO org_staff (
                        id, organization_id, store_id, username, display_name, password_hash,
                        roles, require_totp, totp_secret_ciphertext, status)
                    VALUES (
                        :id, :organizationId, :storeId, :username, :displayName, :passwordHash,
                        :roles, :requireTotp, :totpSecret, 'ACTIVE')
                    """, parameters);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException("STAFF_USERNAME_EXISTS", "后台账号用户名已存在", 409);
        }
        var view = findView(id);
        return new StaffCreated(view, secret, secret == null ? null : setupUri(view.username(), secret));
    }

    @Transactional
    public StaffView updateRoles(CurrentActor actor, UUID organizationId, UUID staffId, List<String> requestedRoles) {
        ensureManageAllowed(actor, organizationId);
        ensureHighPrivilege(actor);
        if (actor.actorId().equals(staffId)) {
            throw new BusinessException("SELF_ROLE_CHANGE_DENIED", "不能直接修改自己的后台角色", 403);
        }
        ensureStaffInOrganization(staffId, organizationId);
        ensureTargetManageable(actor, staffId);
        var normalizedRoles = normalizeRoles(requestedRoles);
        ensureRolesAssignable(actor, normalizedRoles);
        jdbc.update("""
                UPDATE org_staff
                   SET roles = :roles, updated_at = now(), version = version + 1
                 WHERE id = :staffId
                """, Map.of("staffId", staffId, "roles", String.join(",", normalizedRoles)));
        auth.revokeStaffSessions(staffId, "STAFF_ROLES_CHANGED");
        return findView(staffId);
    }

    @Transactional
    public StaffView updateStatus(CurrentActor actor, UUID organizationId, UUID staffId, String status) {
        ensureManageAllowed(actor, organizationId);
        ensureHighPrivilege(actor);
        if (actor.actorId().equals(staffId)) {
            throw new BusinessException("SELF_STATUS_CHANGE_DENIED", "不能冻结或离职自己的后台账号", 403);
        }
        if (status == null || !ALLOWED_STATUSES.contains(status)) {
            throw new BusinessException("VALIDATION_FAILED", "员工状态不支持", 422);
        }
        ensureStaffInOrganization(staffId, organizationId);
        ensureTargetManageable(actor, staffId);
        jdbc.update("""
                UPDATE org_staff
                   SET status = :status, updated_at = now(), version = version + 1
                 WHERE id = :staffId
                """, Map.of("staffId", staffId, "status", status));
        if (!"ACTIVE".equals(status)) {
            auth.revokeStaffSessions(staffId, "STAFF_" + status);
        }
        return findView(staffId);
    }

    @Transactional
    public TotpSetup resetTotp(CurrentActor actor, UUID organizationId, UUID staffId) {
        ensureManageAllowed(actor, organizationId);
        ensureHighPrivilege(actor);
        ensureStaffInOrganization(staffId, organizationId);
        ensureTargetManageable(actor, staffId);
        var secret = totp.newSecret();
        jdbc.update("""
                UPDATE org_staff
                   SET require_totp = true,
                       totp_secret_ciphertext = :secret,
                       totp_confirmed_at = NULL,
                       updated_at = now(),
                       version = version + 1
                 WHERE id = :staffId
                """, Map.of("staffId", staffId, "secret", cipher.encrypt(secret)));
        auth.revokeStaffSessions(staffId, "STAFF_TOTP_RESET");
        return new TotpSetup(staffId, secret, setupUri(findView(staffId).username(), secret));
    }

    private void ensureManageAllowed(CurrentActor actor, UUID organizationId) {
        var staff = findStaffScope(actor.actorId());
        if (staff == null || !"ACTIVE".equals(staff.status())) {
            throw new BusinessException("PERMISSION_DENIED", "当前后台账号不可用", 403);
        }
        var roles = roles(staff.roles());
        if (roles.contains("PLATFORM_ADMIN")) {
            return;
        }
        if (roles.contains("ORG_ADMIN") && staff.organizationId().equals(organizationId)) {
            return;
        }
        throw new BusinessException("PERMISSION_DENIED", "当前账号缺少机构员工管理权限", 403);
    }

    private void ensureHighPrivilege(CurrentActor actor) {
        if (!auth.isHighPrivilegeActive(actor)) {
            throw new BusinessException("REAUTH_REQUIRED", "请先完成后台二次验证", 403);
        }
    }

    private void ensureRolesAssignable(CurrentActor actor, List<String> requestedRoles) {
        var actorScope = findStaffScope(actor.actorId());
        if (requestedRoles.contains("PLATFORM_ADMIN")
                && (actorScope == null || !roles(actorScope.roles()).contains("PLATFORM_ADMIN"))) {
            throw new BusinessException("ROLE_ESCALATION_DENIED", "机构管理员不能授予平台管理员角色", 403);
        }
    }

    private void ensureTargetManageable(CurrentActor actor, UUID targetStaffId) {
        var actorScope = findStaffScope(actor.actorId());
        if (actorScope != null && roles(actorScope.roles()).contains("PLATFORM_ADMIN")) {
            return;
        }
        var targetScope = findStaffScope(targetStaffId);
        if (targetScope != null && roles(targetScope.roles()).contains("PLATFORM_ADMIN")) {
            throw new BusinessException("STAFF_TARGET_PROTECTED", "机构管理员不能管理平台管理员账号", 403);
        }
    }

    private void ensureOrganizationActive(UUID organizationId) {
        var count = jdbc.queryForObject("""
                SELECT count(*) FROM organization
                 WHERE id = :organizationId AND status = 'ACTIVE'
                """, Map.of("organizationId", organizationId), Integer.class);
        if (count == null || count != 1) {
            throw new BusinessException("ORGANIZATION_NOT_FOUND", "机构不存在或不可用", 404);
        }
    }

    private void ensureStoreBelongsToOrganization(UUID storeId, UUID organizationId) {
        var count = jdbc.queryForObject("""
                SELECT count(*) FROM org_store
                 WHERE id = :storeId AND organization_id = :organizationId AND status <> 'CLOSED'
                """, Map.of("storeId", storeId, "organizationId", organizationId), Integer.class);
        if (count == null || count != 1) {
            throw new BusinessException("STORE_NOT_FOUND", "门店不存在或不属于当前机构", 404);
        }
    }

    private void ensureStaffInOrganization(UUID staffId, UUID organizationId) {
        var count = jdbc.queryForObject("""
                SELECT count(*) FROM org_staff
                 WHERE id = :staffId AND organization_id = :organizationId
                """, Map.of("staffId", staffId, "organizationId", organizationId), Integer.class);
        if (count == null || count != 1) {
            throw new BusinessException("STAFF_NOT_FOUND", "员工不存在或不属于当前机构", 404);
        }
    }

    private StaffScope findStaffScope(UUID staffId) {
        try {
            return jdbc.queryForObject("""
                    SELECT organization_id, roles, status
                      FROM org_staff
                     WHERE id = :staffId
                    """, Map.of("staffId", staffId), (rs, row) -> new StaffScope(
                    rs.getObject("organization_id", UUID.class),
                    rs.getString("roles"),
                    rs.getString("status")));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private StaffView findView(UUID staffId) {
        try {
            return jdbc.queryForObject("""
                    SELECT id, organization_id, store_id, username, display_name, roles,
                           require_totp, totp_confirmed_at, status, created_at, updated_at, version
                      FROM org_staff
                     WHERE id = :staffId
                    """, Map.of("staffId", staffId), (rs, row) -> new StaffView(
                    rs.getObject("id", UUID.class),
                    rs.getObject("organization_id", UUID.class),
                    rs.getObject("store_id", UUID.class),
                    rs.getString("username"),
                    rs.getString("display_name"),
                    roles(rs.getString("roles")),
                    rs.getBoolean("require_totp"),
                    instantOrNull(rs.getTimestamp("totp_confirmed_at")),
                    rs.getString("status"),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("updated_at").toInstant(),
                    rs.getLong("version")));
        } catch (EmptyResultDataAccessException exception) {
            throw new BusinessException("STAFF_NOT_FOUND", "员工不存在", 404);
        }
    }

    private static List<String> normalizeRoles(List<String> requestedRoles) {
        if (requestedRoles == null || requestedRoles.isEmpty()) {
            throw new BusinessException("VALIDATION_FAILED", "员工角色不能为空", 422);
        }
        var normalized = requestedRoles.stream()
                .map(role -> role == null ? "" : role.trim())
                .filter(role -> !role.isBlank())
                .distinct()
                .toList();
        if (normalized.isEmpty() || !ALLOWED_ROLES.containsAll(normalized)) {
            throw new BusinessException("VALIDATION_FAILED", "员工角色不支持", 422);
        }
        return normalized;
    }

    private static String normalizeUsername(String username) {
        if (username == null || username.isBlank()) {
            throw new BusinessException("VALIDATION_FAILED", "用户名不能为空", 422);
        }
        return username.trim().toLowerCase();
    }

    private static List<String> roles(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.split(",")).stream()
                .map(String::trim)
                .filter(role -> !role.isBlank())
                .toList();
    }

    private static Instant instantOrNull(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static String setupUri(String username, String secret) {
        var label = URLEncoder.encode("宠它一生:" + username, StandardCharsets.UTF_8);
        var issuer = URLEncoder.encode("宠它一生", StandardCharsets.UTF_8);
        var encodedSecret = URLEncoder.encode(secret, StandardCharsets.UTF_8);
        return "otpauth://totp/" + label + "?secret=" + encodedSecret + "&issuer=" + issuer;
    }

    private record StaffScope(UUID organizationId, String roles, String status) {
    }

    public record StaffView(
            UUID id,
            UUID organizationId,
            UUID storeId,
            String username,
            String displayName,
            List<String> roles,
            boolean requireTotp,
            Instant totpConfirmedAt,
            String status,
            Instant createdAt,
            Instant updatedAt,
            long version) {
    }

    public record StaffCreated(StaffView staff, String totpSecret, String totpSetupUri) {
    }

    public record TotpSetup(UUID staffId, String totpSecret, String totpSetupUri) {
    }
}
