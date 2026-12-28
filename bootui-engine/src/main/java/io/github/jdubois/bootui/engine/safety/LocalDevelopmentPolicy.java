package io.github.jdubois.bootui.engine.safety;

import java.util.Collection;

/** Startup restrictions shared by local launches and the default MCP mode. */
public final class LocalDevelopmentPolicy {

    private LocalDevelopmentPolicy() {}

    public static boolean defaultMcpEnabled(
            boolean development,
            boolean remoteAccessConfigured,
            Collection<String> profiles,
            Collection<String> disabledProfiles) {
        return development && !remoteAccessConfigured && profilesAllowed(profiles, disabledProfiles);
    }

    public static boolean profilesAllowed(Collection<String> profiles, Collection<String> disabledProfiles) {
        return profiles.stream()
                .noneMatch(profile -> "prod".equalsIgnoreCase(profile.trim())
                        || "production".equalsIgnoreCase(profile.trim())
                        || disabledProfiles.contains(profile));
    }
}
