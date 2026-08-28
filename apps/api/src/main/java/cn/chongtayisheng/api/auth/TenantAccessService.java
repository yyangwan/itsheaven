package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.common.api.BusinessException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TenantAccessService {
    private final NamedParameterJdbcTemplate jdbc;

    public TenantAccessService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public StaffScope requireInstitutionOperator(CurrentActor actor, UUID organizationId, UUID storeId) {
        if (actor.type() != CurrentActor.ActorType.STAFF) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号缺少机构操作权限", 403);
        }
        var staff = findStaffScope(actor.actorId());
        if (staff == null || !"ACTIVE".equals(staff.status())) {
            throw new BusinessException("PERMISSION_DENIED", "当前后台账号不可用", 403);
        }
        var roles = roles(staff.roles());
        if (roles.contains("PLATFORM_ADMIN")) {
            ensureOrganizationActive(organizationId);
            ensureStoreBelongsToOrganization(storeId, organizationId);
            return staff;
        }
        if (!staff.organizationId().equals(organizationId)) {
            throw new BusinessException("PERMISSION_DENIED", "不能访问其他机构的数据", 403);
        }
        if (roles.contains("ORG_ADMIN")) {
            ensureOrganizationActive(organizationId);
            ensureStoreBelongsToOrganization(storeId, organizationId);
            return staff;
        }
        if (roles.contains("ORG_STAFF")) {
            if (storeId == null) {
                throw new BusinessException("STORE_REQUIRED", "门店员工必须选择所属门店", 422);
            }
            if (staff.storeId() != null && !staff.storeId().equals(storeId)) {
                throw new BusinessException("PERMISSION_DENIED", "不能访问其他门店的数据", 403);
            }
            ensureStoreBelongsToOrganization(storeId, organizationId);
            return staff;
        }
        throw new BusinessException("PERMISSION_DENIED", "当前账号缺少机构操作权限", 403);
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
        if (storeId == null) {
            return;
        }
        var count = jdbc.queryForObject("""
                SELECT count(*) FROM org_store
                 WHERE id = :storeId AND organization_id = :organizationId AND status <> 'CLOSED'
                """, Map.of("storeId", storeId, "organizationId", organizationId), Integer.class);
        if (count == null || count != 1) {
            throw new BusinessException("STORE_NOT_FOUND", "门店不存在或不属于当前机构", 404);
        }
    }

    private StaffScope findStaffScope(UUID staffId) {
        try {
            return jdbc.queryForObject("""
                    SELECT organization_id, store_id, roles, status
                      FROM org_staff
                     WHERE id = :staffId
                    """, Map.of("staffId", staffId), (rs, row) -> new StaffScope(
                    rs.getObject("organization_id", UUID.class),
                    rs.getObject("store_id", UUID.class),
                    rs.getString("roles"),
                    rs.getString("status")));
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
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

    public record StaffScope(UUID organizationId, UUID storeId, String roles, String status) {
    }
}
