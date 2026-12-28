package io.github.jdubois.bootui.core.dto;

import java.util.List;
import java.util.Map;

/** Passive, request-scoped view of BootUI's access policy, not the state of the Tailscale daemon. */
public record TailscaleAccessStatus(
        boolean enabled,
        String configuredMode,
        boolean overridden,
        boolean vetoed,
        boolean locked,
        boolean canToggle,
        Request request,
        int allowedUserCount,
        List<String> allowedUsers,
        List<Readiness> readiness,
        AccessLog accessLog,
        int port,
        String apiPath) {
    public TailscaleAccessStatus {
        allowedUsers = DtoCollections.immutableCopy(allowedUsers);
        readiness = DtoCollections.immutableCopy(readiness);
    }

    public record Request(String origin, String login) {}

    public record Readiness(String id, String severity, String message, String fix) {}

    public record AccessEvent(long time, String login, String method, String path, boolean allowed, String reason) {}

    public record AccessLog(long allowed, long denied, Map<String, Long> byReason, List<AccessEvent> recent) {
        public AccessLog {
            byReason = DtoCollections.immutableCopy(byReason);
            recent = DtoCollections.immutableCopy(recent);
        }
    }
}
