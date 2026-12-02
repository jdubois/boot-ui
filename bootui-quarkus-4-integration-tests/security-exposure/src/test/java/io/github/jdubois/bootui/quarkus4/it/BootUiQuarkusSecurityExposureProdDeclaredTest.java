package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.smallrye.config.SmallRyeConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Production-profile always-include declarations, inactive in this test run, and global Kafka credentials inherited
 * by the channel with the default PLAINTEXT protocol.
 */
@QuarkusTest
@TestProfile(BootUiQuarkusSecurityExposureProdDeclaredTest.ProdDeclaredProfile.class)
class BootUiQuarkusSecurityExposureProdDeclaredTest extends SecurityExposureScanAssertions {

    public static final class ProdDeclaredProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return scenario("prod-declared");
        }
    }

    @Override
    boolean uiAlwaysIncludedForProduction() {
        return true;
    }

    @Override
    String unencryptedKafkaProtocol() {
        return "PLAINTEXT";
    }

    @Test
    void productionDeclarationsAreInactiveAndCredentialsAreOnlyGlobal() {
        assertThat(config.unwrap(SmallRyeConfig.class).getProfiles()).doesNotContain("prod");
        for (String key : List.of(
                "quarkus.swagger-ui.always-include",
                "quarkus.smallrye-graphql.ui.always-include",
                "quarkus.smallrye-health.ui.always-include")) {
            assertThat(config.getOptionalValue(key, Boolean.class)).as(key).isNotEqualTo(Optional.of(true));
        }
        assertThat(config.getOptionalValue("kafka.sasl.jaas.config", String.class))
                .isPresent();
        for (String key : List.of(
                "mp.messaging.outgoing.orders.sasl.jaas.config",
                "mp.messaging.outgoing.orders.security.protocol",
                "mp.messaging.connector.smallrye-kafka.security.protocol",
                "kafka.security.protocol")) {
            assertThat(config.getOptionalValue(key, String.class)).as(key).isEmpty();
        }
    }
}
