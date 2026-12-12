package io.github.jdubois.bootui.engine.vulnerabilities;

/**
 * Immutable configuration for {@link NexusIqVulnerabilityProvider}.
 */
public record NexusIqScanSettings(String baseUri, String username, String token, String applicationId, String stageId) {

    public NexusIqScanSettings {
        baseUri = trimToNull(baseUri);
        username = trimToNull(username);
        token = trimToNull(token);
        applicationId = trimToNull(applicationId);
        stageId = trimToNull(stageId);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
