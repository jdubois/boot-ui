package io.github.jdubois.bootui.engine.vulnerabilities;

import java.time.Duration;

/**
 * Framework-neutral configuration for {@link EngineOsvVulnerabilityScanner}.
 *
 * <p>Adapters may back this with live mutable properties (Spring {@code BootUiProperties}) or an
 * immutable startup record (Quarkus {@code QuarkusVulnerabilitySettings}).</p>
 */
public interface OsvScanSettings {

    Duration requestTimeout();

    Duration scanTimeout();

    int maxPackages();

    int maxAdvisories();

    boolean epssEnabled();

    static OsvScanSettings of(
            Duration requestTimeout, Duration scanTimeout, int maxPackages, int maxAdvisories, boolean epssEnabled) {
        return new OsvScanSettings() {
            @Override
            public Duration requestTimeout() {
                return requestTimeout;
            }

            @Override
            public Duration scanTimeout() {
                return scanTimeout;
            }

            @Override
            public int maxPackages() {
                return maxPackages;
            }

            @Override
            public int maxAdvisories() {
                return maxAdvisories;
            }

            @Override
            public boolean epssEnabled() {
                return epssEnabled;
            }
        };
    }
}
