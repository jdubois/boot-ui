package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Negative control: dev-only or production-reverted always-include declarations, and channel SASL credentials
 * protected by the connector-wide SASL_SSL protocol.
 */
@QuarkusTest
@TestProfile(BootUiQuarkusSecurityExposureEncryptedTest.EncryptedProfile.class)
class BootUiQuarkusSecurityExposureEncryptedTest extends SecurityExposureScanAssertions {

    public static final class EncryptedProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return scenario("encrypted");
        }
    }

    @Override
    boolean uiAlwaysIncludedForProduction() {
        return false;
    }

    @Override
    String unencryptedKafkaProtocol() {
        return null;
    }

    @Test
    void scenarioDeclarationsAreActive() {
        assertThat(config.getValue("quarkus.smallrye-health.ui.always-include", Boolean.class))
                .isTrue();
        assertThat(config.getValue("mp.messaging.connector.smallrye-kafka.security.protocol", String.class))
                .isEqualTo("SASL_SSL");
        assertThat(config.getOptionalValue("mp.messaging.outgoing.orders.sasl.jaas.config", String.class))
                .isPresent();
        assertThat(config.getOptionalValue("mp.messaging.outgoing.orders.security.protocol", String.class))
                .isEmpty();
    }
}
