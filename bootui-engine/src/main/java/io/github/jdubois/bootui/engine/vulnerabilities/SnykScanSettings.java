package io.github.jdubois.bootui.engine.vulnerabilities;

/**
 * Immutable configuration for {@link SnykVulnerabilityProvider}.
 */
public record SnykScanSettings(String baseUri, String token, String orgId, String apiVersion) {

    public static final String DEFAULT_BASE_URI = "https://api.snyk.io/rest";
    public static final String DEFAULT_API_VERSION = "2026-09-09";

    public SnykScanSettings {
        baseUri = trimToNull(baseUri);
        if (baseUri == null) {
            baseUri = DEFAULT_BASE_URI;
        }
        token = trimToNull(token);
        orgId = trimToNull(orgId);
        apiVersion = trimToNull(apiVersion);
        if (apiVersion == null) {
            apiVersion = DEFAULT_API_VERSION;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
