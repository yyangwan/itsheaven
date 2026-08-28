package cn.chongtayisheng.api.auth;

import cn.chongtayisheng.api.config.RequestIdFilter;
import cn.chongtayisheng.common.id.IdGenerator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AuditService {
    private final NamedParameterJdbcTemplate jdbc;
    private final IdGenerator idGenerator;

    public AuditService(NamedParameterJdbcTemplate jdbc, IdGenerator idGenerator) {
        this.jdbc = jdbc;
        this.idGenerator = idGenerator;
    }

    public void record(
            HttpServletRequest request,
            CurrentActor actor,
            String action,
            String targetType,
            String targetId,
            String result) {
        var parameters = new HashMap<String, Object>();
        parameters.put("id", idGenerator.next());
        parameters.put("requestId", requestId(request));
        parameters.put("actorType", actor == null ? "ANONYMOUS" : actor.type().name());
        parameters.put("actorId", actor == null ? null : actor.actorId());
        parameters.put("action", action);
        parameters.put("targetType", targetType);
        parameters.put("targetId", targetId);
        parameters.put("result", result);
        jdbc.update("""
                INSERT INTO audit_event (
                    id, request_id, actor_type, actor_id, action, target_type,
                    target_id, result, metadata)
                VALUES (
                    :id, :requestId, :actorType, :actorId, :action, :targetType,
                    :targetId, :result, '{}'::jsonb)
                """, parameters);
    }

    private static String requestId(HttpServletRequest request) {
        var requestId = request == null ? null : (String) request.getAttribute(RequestIdFilter.ATTRIBUTE);
        return requestId == null ? "req_unknown" : requestId;
    }
}
