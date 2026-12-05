package io.github.jdubois.bootui.autoconfigure.safety;

import java.util.Locale;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.cloud.CloudPlatform;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/** Mirrors Boot's explicit strategy and cloud-platform native-forwarding default. */
public final class NativeForwarding {

    private NativeForwarding() {}

    public static boolean enabled(Environment environment) {
        Binder binder = Binder.get(environment);
        String forwardedStrategy = binder.bind("server.request.header.forwarded.strategy", String.class)
                .orElse(null);
        if (forwardedStrategy != null && !forwardedStrategy.isBlank()) {
            String normalized =
                    forwardedStrategy.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            return "webserver".equals(normalized);
        }
        String legacyStrategy =
                binder.bind("server.forward-headers-strategy", String.class).orElse(null);
        if (legacyStrategy != null && !legacyStrategy.isBlank()) {
            return "native".equalsIgnoreCase(legacyStrategy.trim());
        }
        CloudPlatform platform = CloudPlatform.getActive(environment);
        return platform != null && platform.isUsingForwardHeaders();
    }

    public static String frameworkStrategySetting() {
        return frameworkStrategySetting(SpringBootVersion.getVersion());
    }

    public static String frameworkStrategySetting(String bootVersion) {
        return isBootAtLeast(bootVersion, 4, 2)
                ? "server.request.header.forwarded.strategy=framework"
                : "server.forward-headers-strategy=FRAMEWORK";
    }

    public static boolean isBootAtLeast(String bootVersion, int major, int minor) {
        int[] parsed = parseMajorMinor(bootVersion);
        return parsed != null && (parsed[0] > major || (parsed[0] == major && parsed[1] >= minor));
    }

    private static int[] parseMajorMinor(String version) {
        if (version == null) {
            return null;
        }
        String trimmed = version.trim();
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || dot + 1 >= trimmed.length()) {
            return null;
        }
        int minorEnd = dot + 1;
        while (minorEnd < trimmed.length() && Character.isDigit(trimmed.charAt(minorEnd))) {
            minorEnd++;
        }
        if (minorEnd == dot + 1) {
            return null;
        }
        try {
            int parsedMajor = Integer.parseInt(trimmed.substring(0, dot));
            int parsedMinor = Integer.parseInt(trimmed.substring(dot + 1, minorEnd));
            return parsedMajor >= 0 && parsedMinor >= 0 ? new int[] {parsedMajor, parsedMinor} : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
