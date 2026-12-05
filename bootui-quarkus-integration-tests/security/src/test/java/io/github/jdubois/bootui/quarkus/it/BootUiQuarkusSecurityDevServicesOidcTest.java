package io.github.jdubois.bootui.quarkus.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.quarkus.security.QuarkusSecuritySnapshotProviderImpl;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigValue;
import org.junit.jupiter.api.Test;

/**
 * Real-boot proof that an identity provider provisioned by Dev Services is never read as the application's
 * declaration. The container-free OIDC Dev Service starts an in-process server and supplies a plain-HTTP
 * {@code quarkus.oidc.auth-server-url}, which would otherwise be reported as an insecure identity provider. An
 * insecure setting the application declares for that provisioned tenant is still evaluated and reported.
 */
@QuarkusTest
@TestProfile(BootUiQuarkusSecurityDevServicesOidcTest.DevServicesOidcProfile.class)
class BootUiQuarkusSecurityDevServicesOidcTest {

    public static class DevServicesOidcProfile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            // Explicitly select the in-process OIDC Dev Service so the fixture never needs a container runtime.
            return Map.of(
                    "quarkus.oidc.devservices.enabled", "true",
                    "quarkus.oidc.tenant-enabled", "true",
                    "quarkus.oidc.token.issuer", "any",
                    "quarkus.keycloak.devservices.enabled", "false");
        }
    }

    static final List<String> IDENTITY_RULES = List.of("QS-AUTH-001", "QS-AUTHZ-001", "QS-AUTHZ-004");
    static final List<String> TENANT_RULES = List.of(
            "QS-OIDC-001",
            "QS-OIDC-002",
            "QS-OIDC-003",
            "QS-OIDC-004",
            "QS-OIDC-005",
            "QS-OIDC-007",
            "QS-DEV-001",
            "QS-TLS-004",
            "QS-TLS-005");

    static final String DECLARED_RULE = "QS-OIDC-004";
    static final List<String> UNPROVEN_TENANT_RULES =
            TENANT_RULES.stream().filter(rule -> !rule.equals(DECLARED_RULE)).toList();

    static final int MAX_LIMITATIONS = 20;

    @TestHTTPResource
    URL baseUrl;

    @Inject
    Config config;

    @Test
    void devServicesSuppliesThePlainHttpIdentityProvider() {
        ConfigValue authServer = config.getConfigValue("quarkus.oidc.auth-server-url");
        assertThat(authServer.getValue()).startsWith("http://");
        assertThat(authServer.getSourceName()).contains("DevServices");
    }

    @Test
    void provisionedIdentityProviderLeavesUndeclaredRulesUnknownAndReportsDeclaredViolations() {
        QuarkusSecuritySnapshot snapshot = new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
        assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
        assertThat(snapshot.evidence().unknownRules()).containsAll(IDENTITY_RULES);
        assertThat(snapshot.evidence().violationOnlyRules()).containsAll(TENANT_RULES);
        assertThat(snapshot.evidence().incomplete()).contains("Dev Services identity provider provisioning");
        assertThat(snapshot.evidence().failures()).isEmpty();
        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.oidcIssuerAny()).isTrue();

        String authServer = config.getValue("quarkus.oidc.auth-server-url", String.class);
        BootUiHttpProbe probe = new BootUiHttpProbe(baseUrl.toExternalForm());
        BootUiHttpProbe.Response scan =
                probe.post("/bootui/api/security/scan", Map.of("Content-Type", "application/json"));
        assertThat(scan.status()).isEqualTo(200);
        assertThat(scan.json().path("scan").path("status").asText()).isEqualTo("PARTIAL");
        assertThat(scan.json().path("evidence").path("coverageComplete").asBoolean(true))
                .isFalse();
        assertThat(scan.body()).doesNotContain(authServer);
        List<String> reported = StreamSupport.stream(scan.json().path("results").spliterator(), false)
                .map(result -> result.path("id").asText())
                .toList();
        assertThat(reported)
                .contains(DECLARED_RULE)
                .doesNotContainAnyElementsOf(IDENTITY_RULES)
                .doesNotContainAnyElementsOf(UNPROVEN_TENANT_RULES);
        List<String> limitations = StreamSupport.stream(
                        scan.json().path("evidence").path("limitations").spliterator(), false)
                .map(JsonNode::asText)
                .toList();
        // The evidence contract keeps at most MAX_LIMITATIONS entries and lists unknown rules in ID order, so a
        // rule may only be absent when the list is full and it sorts after the last listed rule.
        String lastListed = limitations.isEmpty() ? "" : limitations.get(limitations.size() - 1);
        assertThat(limitations).noneMatch(limitation -> limitation.startsWith(DECLARED_RULE + ":"));
        assertThat(UNPROVEN_TENANT_RULES)
                .allSatisfy(rule -> assertThat(
                                limitations.stream().anyMatch(limitation -> limitation.startsWith(rule + ":"))
                                        || (limitations.size() == MAX_LIMITATIONS && rule.compareTo(lastListed) > 0))
                        .as("%s is listed or truncated by the evidence bound", rule)
                        .isTrue());
    }
}
