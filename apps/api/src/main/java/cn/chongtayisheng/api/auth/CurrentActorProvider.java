package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.common.api.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class CurrentActorProvider {
    public static final String ATTRIBUTE = "currentActor";

    public CurrentActor requireUser(HttpServletRequest request) {
        var actor = requireActor(request);
        if (actor.type() != CurrentActor.ActorType.USER) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号不能访问主人端资源", 403);
        }
        return actor;
    }

    public CurrentActor requireStaff(HttpServletRequest request, String role) {
        return requireStaffAny(request, role);
    }

    public CurrentActor requireStaffAny(HttpServletRequest request, String... roles) {
        var actor = requireActor(request);
        if (actor.type() != CurrentActor.ActorType.STAFF) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号缺少后台权限", 403);
        }
        for (var role : roles) {
            if (actor.hasRole(role)) {
                return actor;
            }
        }
        if (roles.length > 0) {
            throw new BusinessException("PERMISSION_DENIED", "当前账号缺少后台权限", 403);
        }
        return actor;
    }

    public CurrentActor requireActor(HttpServletRequest request) {
        var actor = (CurrentActor) request.getAttribute(ATTRIBUTE);
        if (actor == null) {
            throw new BusinessException("AUTH_REQUIRED", "请先登录", 401);
        }
        return actor;
    }
}
