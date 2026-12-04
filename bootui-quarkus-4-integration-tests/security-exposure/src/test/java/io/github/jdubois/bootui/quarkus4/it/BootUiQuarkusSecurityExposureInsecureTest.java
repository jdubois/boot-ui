package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Unprofiled always-include declarations and channel-level SASL_PLAINTEXT credentials. */
@QuarkusTest
@TestProfile(BootUiQuarkusSecurityExposureInsecureTest.InsecureProfile.class)
class BootUiQuarkusSecurityExposureInsecureTest extends SecurityExposureScanAssertions {

    public static final class InsecureProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return scenario("insecure");
        }
    }

    @Override
    boolean uiAlwaysIncludedForProduction() {
        return true;
    }

    @Override
    String unencryptedKafkaProtocol() {
        return "SASL_PLAINTEXT";
    }

    @Test
    void scenarioDeclarationsAreActive() {
        assertThat(config.getValue("quarkus.swagger-ui.always-include", Boolean.class))
                .isTrue();
        assertThat(config.getValue("quarkus.smallrye-graphql.ui.always-include", Boolean.class))
                .isTrue();
        assertThat(config.getValue("quarkus.smallrye-health.ui.always-include", Boolean.class))
                .isTrue();
        assertThat(config.getValue("mp.messaging.outgoing.orders.security.protocol", String.class))
                .isEqualTo("SASL_PLAINTEXT");
    }

    @Test
    void includedUisAreServed() {
        BootUiHttpProbe probe = probe();
        assertThat(probe.get("/q/swagger-ui/").status()).isEqualTo(200);
        assertThat(probe.get("/q/graphql-ui/").status()).isEqualTo(200);
        assertThat(probe.get("/q/health-ui/").status()).isEqualTo(200);
    }
}
