package io.github.jdubois.bootui.core.dto;

import java.util.List;
import java.util.Map;

/** Passive view of BootUI's access policy and the last explicit local check, if available. */
public record TailscaleAccessStatus(
        boolean enabled,
        String configuredMode,
        boolean overridden,
        boolean vetoed,
        boolean locked,
        boolean canToggle,
        Request request,
        boolean applicationProtected,
        int applicationOnlyUserCount,
        List<String> applicationOnlyUserNames,
        int allowedUserCount,
        List<String> allowedUsers,
        List<String> allowedUserNames,
        boolean temporaryUser,
        String configuredHostname,
        TailscaleCheck lastCheck,
        List<Readiness> readiness,
        AccessLog accessLog,
        int port,
        String apiPath) {
    public TailscaleAccessStatus {
        applicationOnlyUserNames = DtoCollections.immutableCopy(applicationOnlyUserNames);
        allowedUsers = DtoCollections.immutableCopy(allowedUsers);
        allowedUserNames = DtoCollections.immutableCopy(allowedUserNames);
        readiness = DtoCollections.immutableCopy(readiness);
    }

    public record Request(String origin, String login) {}

    public record Readiness(String id, String severity, String message, String fix) {}

    public record AccessEvent(
            long time, String login, String displayName, String method, String path, boolean allowed, String reason) {}

    public record AccessLog(long allowed, long denied, Map<String, Long> byReason, List<AccessEvent> recent) {
        public AccessLog {
            byReason = DtoCollections.immutableCopy(byReason);
            recent = DtoCollections.immutableCopy(recent);
        }
    }
}
