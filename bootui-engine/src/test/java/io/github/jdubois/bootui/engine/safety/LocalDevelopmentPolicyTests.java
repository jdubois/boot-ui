package io.github.jdubois.bootui.engine.safety;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class LocalDevelopmentPolicyTests {

    @Test
    void automaticMcpNeedsPositiveDevelopmentEvidenceAndNoRemoteTrust() {
        assertThat(LocalDevelopmentPolicy.defaultMcpEnabled(true, false, List.of(), List.of()))
                .isTrue();
        assertThat(LocalDevelopmentPolicy.defaultMcpEnabled(false, false, List.of(), List.of()))
                .isFalse();
        assertThat(LocalDevelopmentPolicy.defaultMcpEnabled(true, true, List.of("dev"), List.of()))
                .isFalse();
    }

    @Test
    void aDisabledOrProductionProfileWinsEvenAlongsideDevelopment() {
        for (String profile : List.of("prod", "PRODUCTION", "staging")) {
            assertThat(LocalDevelopmentPolicy.defaultMcpEnabled(
                            true, false, List.of("dev", profile), List.of("staging")))
                    .isFalse();
        }
    }
}
