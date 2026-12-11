package io.github.jdubois.bootui.engine.vulnerabilities;

/**
 * Immutable configuration for {@link DependencyTrackVulnerabilityProvider}.
 */
public record DependencyTrackScanSettings(
        String baseUri,
        String apiKey,
        String projectUuid,
        String projectName,
        String projectVersion,
        boolean uploadBom,
        boolean autoCreate,
        boolean includeSuppressed) {

    public DependencyTrackScanSettings {
        baseUri = trimToNull(baseUri);
        apiKey = trimToNull(apiKey);
        projectUuid = trimToNull(projectUuid);
        projectName = trimToNull(projectName);
        projectVersion = trimToNull(projectVersion);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
