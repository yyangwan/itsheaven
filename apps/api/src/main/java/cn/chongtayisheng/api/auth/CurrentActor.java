package cn.chongtayisheng.api.auth;

import java.util.List;
import java.util.UUID;

public record CurrentActor(
        ActorType type,
        UUID actorId,
        UUID sessionId,
        List<String> roles) {
    public enum ActorType { USER, STAFF }

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }
}
