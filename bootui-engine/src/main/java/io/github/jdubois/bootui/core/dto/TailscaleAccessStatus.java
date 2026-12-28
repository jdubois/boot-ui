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
        Refusals refusals,
        int port,
        String apiPath) {
    public TailscaleAccessStatus {
        allowedUsers = DtoCollections.immutableCopy(allowedUsers);
        readiness = DtoCollections.immutableCopy(readiness);
    }

    public record Request(String origin, String login) {}

    public record Readiness(String id, String severity, String message, String fix) {}

    public record Refusal(long time, String method, String path, String reason) {}

    public record Refusals(Map<String, Long> byReason, List<Refusal> recent) {
        public Refusals {
            byReason = DtoCollections.immutableCopy(byReason);
            recent = DtoCollections.immutableCopy(recent);
        }
    }
}
