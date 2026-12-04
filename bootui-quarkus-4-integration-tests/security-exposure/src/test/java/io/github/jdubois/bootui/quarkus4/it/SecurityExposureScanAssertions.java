package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.quarkus4.security.QuarkusSecuritySnapshotProviderImpl;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import io.quarkus.test.common.http.TestHTTPResource;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.acme.exposure.OrderPublisher;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;

/**
 * Shared real-boot proof for QS-DEV-002, QS-DEV-003 and QS-MSG-001. Each concrete test profile loads one local
 * {@code application.properties} through {@code quarkus.config.locations}, because these rules read literal local
 * production declarations rather than test-profile overrides.
 */
abstract class SecurityExposureScanAssertions {

    static final String KAFKA_PASSWORD = "bootui-exposure-kafka-secret";
    static final List<String> KAFKA_INCOMPLETE_CATEGORIES = List.of(
            "implicit messaging connector",
            "custom Kafka configuration map",
            "unsupported Kafka protocol",
            "messaging result inventory limit",
            "capability metadata unavailable");

    static Map<String, String> scenario(String name) {
        return Map.of("quarkus.config.locations", "exposure/" + name + "/application.properties");
    }

    @TestHTTPResource
    URL baseUrl;

    @Inject
    Config config;

    @Inject
    OrderPublisher orders;

    /** Whether Swagger UI, GraphQL UI and Health UI are declared always-included for production. */
    abstract boolean uiAlwaysIncludedForProduction();

    /** The unencrypted protocol the Kafka channel resolves to, or {@code null} when its credentials are encrypted. */
    abstract String unencryptedKafkaProtocol();

    BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl.toExternalForm());
    }

    QuarkusSecuritySnapshot snapshot() {
        return new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
    }

    JsonNode scan() {
        BootUiHttpProbe.Response scan =
                probe().post("/bootui/api/security/scan", Map.of("Content-Type", "application/json"));
        BootUiHttpProbe.Response report = probe().get("/bootui/api/security");
        assertThat(scan.status()).isEqualTo(200);
        assertThat(report.status()).isEqualTo(200);
        assertThat(scan.body()).doesNotContain(KAFKA_PASSWORD);
        assertThat(report.body()).doesNotContain(KAFKA_PASSWORD);
        assertThat(scan.json().path("evidence").path("usable").asBoolean()).isTrue();
        assertThat(report.json().path("results")).isEqualTo(scan.json().path("results"));
        return scan.json();
    }

    static JsonNode result(JsonNode scan, String id) {
        return StreamSupport.stream(scan.path("results").spliterator(), false)
                .filter(result -> id.equals(result.path("id").asText()))
                .findFirst()
                .orElse(null);
    }

    static List<String> samples(JsonNode result) {
        return StreamSupport.stream(result.path("sampleViolations").spliterator(), false)
                .map(JsonNode::asText)
                .toList();
    }

    static List<String> limitations(JsonNode scan, String rule) {
        return StreamSupport.stream(scan.path("evidence").path("limitations").spliterator(), false)
                .map(JsonNode::asText)
                .filter(limitation -> limitation.startsWith(rule + ":"))
                .toList();
    }

    @Test
    void realExtensionsAndKafkaChannelLightUpTheCapabilityFlags() {
        for (String capability : List.of("openapi", "graphql", "health", "kafka")) {
            assertThat(config.getOptionalValue("bootui.internal.sec." + capability + "-present", String.class))
                    .as(capability + " capability flag")
                    .contains("true");
        }
        assertThat(config.getValue("mp.messaging.outgoing.orders.connector", String.class))
                .isEqualTo("smallrye-kafka");
        assertThat(orders.wired()).isTrue();
        assertThat(snapshot().graphqlPresent()).isTrue();
    }

    @Test
    void snapshotDerivesUiInclusionFromProductionDeclarations() {
        QuarkusSecuritySnapshot snapshot = snapshot();
        assertThat(snapshot.swaggerUiAlwaysInclude()).isEqualTo(uiAlwaysIncludedForProduction());
        assertThat(snapshot.graphqlUiAlwaysInclude()).isEqualTo(uiAlwaysIncludedForProduction());
        assertThat(snapshot.healthUiAlwaysInclude()).isEqualTo(uiAlwaysIncludedForProduction());
    }

    @Test
    void kafkaChannelIsEvaluatedAndReportedOnlyWithoutEncryption() {
        QuarkusSecuritySnapshot snapshot = snapshot();
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-MSG-001");
        assertThat(snapshot.evidence().incomplete()).doesNotContainAnyElementsOf(KAFKA_INCOMPLETE_CATEGORIES);
        assertThat(snapshot.evidence().failures()).isEmpty();

        JsonNode scan = scan();
        assertThat(limitations(scan, "QS-MSG-001")).isEmpty();
        JsonNode messaging = result(scan, "QS-MSG-001");
        if (unencryptedKafkaProtocol() == null) {
            assertThat(snapshot.insecureMessagingChannels()).isEmpty();
            assertThat(messaging).isNull();
        } else {
            String sample = "Kafka channel declaration (" + unencryptedKafkaProtocol() + ")";
            assertThat(snapshot.insecureMessagingChannels()).containsExactly(sample);
            assertThat(messaging).isNotNull();
            assertThat(messaging.path("severity").asText()).isEqualTo("HIGH");
            assertThat(messaging.path("violationCount").asInt()).isEqualTo(1);
            assertThat(samples(messaging)).containsExactly(sample);
        }
    }

    @Test
    void uiExposureRulesAreEvaluatedAndReportedOnlyForProductionDeclarations() {
        assertThat(snapshot().evidence().unknownRules()).doesNotContain("QS-DEV-002", "QS-DEV-003");

        JsonNode scan = scan();
        assertThat(limitations(scan, "QS-DEV-002")).isEmpty();
        assertThat(limitations(scan, "QS-DEV-003")).isEmpty();
        JsonNode ui = result(scan, "QS-DEV-002");
        JsonNode health = result(scan, "QS-DEV-003");
        if (uiAlwaysIncludedForProduction()) {
            assertThat(ui).isNotNull();
            assertThat(ui.path("violationCount").asInt()).isEqualTo(2);
            assertThat(samples(ui))
                    .containsExactly("swagger-ui.always-include=true", "smallrye-graphql.ui.always-include=true");
            assertThat(health).isNotNull();
            assertThat(samples(health)).containsExactly("quarkus.smallrye-health.ui.always-include=true");
        } else {
            assertThat(ui).isNull();
            assertThat(health).isNull();
        }
    }
}
