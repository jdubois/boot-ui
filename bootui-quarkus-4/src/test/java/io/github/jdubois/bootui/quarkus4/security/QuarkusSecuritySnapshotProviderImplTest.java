package io.github.jdubois.bootui.quarkus4.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.engine.quarkussecurity.QuarkusSecurityScanner;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import io.quarkus.vertx.http.runtime.PolicyMappingConfig;
import io.quarkus.vertx.http.runtime.cors.CORSConfig;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.EnvConfigSource;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SecretKeysHandler;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.SysPropConfigSource;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

class QuarkusSecuritySnapshotProviderImplTest {

    @Test
    void permissionsKeepTheirPlainConfigurationNameAndNeverEchoAQuotedOne() {
        assertThat(QuarkusSecuritySnapshotProviderImpl.permissionLabel("insights-payroll"))
                .isEqualTo("insights-payroll");
        assertThat(QuarkusSecuritySnapshotProviderImpl.permissionLabel("\"token=s3cr3t\""))
                .isEqualTo("unnamed permission");
        assertThat(QuarkusSecuritySnapshotProviderImpl.permissionLabel("a".repeat(65)))
                .isEqualTo("unnamed permission");
    }

    @Test
    void detectsPlainHttpOidcAndJwtEndpointsWithoutRetainingTheirValues() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "http://identity.internal/realms/app",
                "mp.jwt.verify.publickey.location", "http://keys.internal/jwks.json"));

        assertThat(snapshot.insecureIdentityProviderUrl()).isTrue();
    }

    @Test
    void acceptsHttpsIdentityEndpoints() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                "mp.jwt.verify.publickey.location", "https://identity.example/jwks.json"));

        assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
    }

    @Test
    void detectsExplicitIssuerAnyBypass() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                "quarkus.oidc.token.issuer", "any"));

        assertThat(snapshot.oidcIssuerAny()).isTrue();
    }

    @Test
    void includesNamedOidcTenantsInSecurityChecks() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.partner.auth-server-url", "http://identity.internal/realms/partner",
                "quarkus.oidc.partner.application-type", "service",
                "quarkus.oidc.partner.token.issuer", "any"));

        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.oidcServiceTokenConsumer()).isTrue();
        assertThat(snapshot.oidcAudienceConfigured()).isFalse();
        assertThat(snapshot.insecureIdentityProviderUrl()).isTrue();
        assertThat(snapshot.oidcIssuerAny()).isTrue();
    }

    @Test
    void namedWebAppTenantDoesNotRequireResourceServerAudience() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.portal.auth-server-url", "https://identity.example/realms/portal",
                "quarkus.oidc.portal.application-type", "web-app"));

        assertThat(snapshot.oidcServiceTokenConsumer()).isFalse();
        assertThat(snapshot.oidcAudienceConfigured()).isTrue();
    }

    @Test
    void aggregatesNamedWebAppHardeningSettings() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.portal.auth-server-url", "https://identity.example/realms/portal",
                "quarkus.oidc.portal.application-type", "web-app",
                "quarkus.oidc.portal.tls.verification", "none"));

        assertThat(snapshot.oidcApplicationType()).isEqualTo("web-app");
        assertThat(snapshot.oidcTlsVerificationNone()).isFalse();
        assertThat(snapshot.oidcCookieForceSecure()).isFalse();
        assertThat(snapshot.oidcHasClientSecret()).isFalse();
        assertThat(snapshot.oidcPkceRequired()).isFalse();
    }

    @Test
    void ignoresExplicitlyDisabledNamedTenant() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.legacy.auth-server-url", "http://identity.internal/realms/legacy",
                "quarkus.oidc.legacy.tenant-enabled", "false",
                "quarkus.oidc.legacy.token.issuer", "any"));

        assertThat(snapshot.oidcConfigured()).isFalse();
        assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
        assertThat(snapshot.oidcIssuerAny()).isFalse();
    }

    @Test
    void discoversOidcTenantsConfiguredForLocalPublicKeyVerification() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.oidc.public-key", "public-key",
                "quarkus.oidc.partner.public-key", "partner-public-key"));

        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.oidcServiceTokenConsumer()).isTrue();
        assertThat(snapshot.oidcAudienceConfigured()).isFalse();
    }

    @Test
    void derivesEffectiveInsecureRequestDefaultFromClientAuthentication() {
        QuarkusSecuritySnapshot required = snapshot(Map.of("quarkus.http.ssl.client-auth", "required"));
        QuarkusSecuritySnapshot requested = snapshot(Map.of("quarkus.http.ssl.client-auth", "request"));
        QuarkusSecuritySnapshot explicit = snapshot(
                Map.of("quarkus.http.ssl.client-auth", "required", "quarkus.http.insecure-requests", "enabled"));

        assertThat(required.mtls()).isTrue();
        assertThat(required.insecureRequests()).isEqualTo("disabled");
        assertThat(requested.mtls()).isTrue();
        assertThat(requested.insecureRequests()).isEqualTo("enabled");
        assertThat(explicit.insecureRequests()).isEqualTo("enabled");
    }

    @Test
    void requiresProxyAddressForwardingBeforeReportingProxyAwareness() {
        QuarkusSecuritySnapshot allowForwardedOnly = snapshot(Map.of("quarkus.http.proxy.allow-forwarded", "true"));
        QuarkusSecuritySnapshot proxyAddressForwarding =
                snapshot(Map.of("quarkus.http.proxy.proxy-address-forwarding", "true"));

        assertThat(allowForwardedOnly.behindProxy()).isFalse();
        assertThat(proxyAddressForwarding.behindProxy()).isTrue();
    }

    @Test
    void recognizesImplicitBasicAuthForEmbeddedUsersUnlessExplicitlyDisabled() {
        QuarkusSecuritySnapshot inferred = snapshot(Map.of("quarkus.security.users.embedded.enabled", "true"));
        QuarkusSecuritySnapshot disabled =
                snapshot(Map.of("quarkus.security.users.embedded.enabled", "true", "quarkus.http.auth.basic", "false"));

        assertThat(inferred.basicAuth()).isTrue();
        assertThat(disabled.basicAuth()).isFalse();
    }

    @Test
    void recognizesImplicitBasicAuthOnlyForAnEnabledJdbcIdentityStore() {
        QuarkusSecuritySnapshot enabled = snapshot(Map.of("quarkus.security.jdbc.enabled", "true"));
        QuarkusSecuritySnapshot disabled = snapshot(Map.of(
                "quarkus.security.jdbc.enabled",
                "false",
                "quarkus.security.jdbc.principal-query.sql",
                "select password from users"));

        assertThat(enabled.basicAuth()).isTrue();
        assertThat(disabled.basicAuth()).isFalse();
    }

    @Test
    void countsOnlyTlsRegistryBucketsSelectedByTheHttpServer() {
        QuarkusSecuritySnapshot defaultJks = snapshot(Map.of("quarkus.tls.key-store.jks.path", "server.jks"));
        QuarkusSecuritySnapshot unrelatedNamed =
                snapshot(Map.of("quarkus.tls.rest-client.key-store.p12.path", "client.p12"));
        QuarkusSecuritySnapshot selectedNamed = snapshot(Map.of(
                "quarkus.http.tls-configuration-name",
                "server",
                "quarkus.tls.server.key-store.pem.0.cert",
                "server.crt",
                "quarkus.tls.server.key-store.pem.0.key",
                "server.key"));
        QuarkusSecuritySnapshot passwordOnly = snapshot(Map.of("quarkus.tls.key-store.p12.password", "not-a-keystore"));

        assertThat(defaultJks.sslConfigured()).isTrue();
        assertThat(unrelatedNamed.sslConfigured()).isFalse();
        assertThat(selectedNamed.sslConfigured()).isTrue();
        assertThat(selectedNamed.evidence().unknownRules()).doesNotContain("QS-TLS-002");
        assertThat(passwordOnly.sslConfigured()).isFalse();
    }

    @Test
    void tlsOptionDefaultsAreNotMaterialAndDoNotMakeTlsObservationUnknown() {
        var snapshot = snapshot(Map.of(
                "quarkus.tls.key-store.p12.password", "${UNRESOLVED_KEYSTORE_PASSWORD}",
                "quarkus.tls.key-store.jks.alias", "default",
                "quarkus.tls.key-store.pem.order", "server",
                "quarkus.tls.key-store.pem.server.password", "${UNRESOLVED_PEM_PASSWORD}"));
        assertThat(snapshot.sslConfigured()).isFalse();
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-TLS-002");
        assertThat(snapshot.evidence().failures()).isEmpty();
        assertThat(snapshot.evidence().incomplete()).noneMatch(category -> category.contains("TLS"));
    }

    @Test
    void excludesExplicitlyDisabledPermissionPolicies() {
        QuarkusSecuritySnapshot disabled = snapshot(Map.of(
                "quarkus.http.auth.permission.open.policy",
                "permit",
                "quarkus.http.auth.permission.open.paths",
                "/*",
                "quarkus.http.auth.permission.open.enabled",
                "false"));
        QuarkusSecuritySnapshot enabled = snapshot(Map.of(
                "quarkus.http.auth.permission.open.policy", "permit",
                "quarkus.http.auth.permission.open.paths", "/*"));
        QuarkusSecuritySnapshot missingPaths = snapshot(Map.of("quarkus.http.auth.permission.open.policy", "permit"));

        assertThat(disabled.permissions()).isEmpty();
        assertThat(enabled.permissions()).hasSize(1);
        assertThat(missingPaths.permissions()).isEmpty();
    }

    @Test
    void detectsOnlyLiteralSecretsFromApplicationConfiguration() {
        ConfigSource application = new PropertiesConfigSource(
                Map.of(
                        "quarkus.datasource.password",
                        "db-secret",
                        "quarkus.oidc.token.issuer",
                        "https://issuer.example",
                        "app.api-token",
                        "literal-token",
                        "app.external-secret",
                        "${EXTERNAL_SECRET}",
                        "%dev.app.password",
                        "dev-only",
                        "%prod.app.password",
                        "prod-secret"),
                "application.properties",
                1000);
        ConfigSource environment = new PropertiesConfigSource(
                Map.of("EXTERNAL_SECRET", "from-env", "app.access-token", "env-token"), "EnvConfigSource", 1100);

        QuarkusSecuritySnapshot snapshot = snapshot(application, environment);

        assertThat(snapshot.suspectedSecretKeys())
                .containsExactly("%prod.app.password", "app.api-token", "quarkus.datasource.password");
    }

    @Test
    void ignoresSystemPropertySecretValues() {
        QuarkusSecuritySnapshot snapshot = snapshot(
                new PropertiesConfigSource(Map.of("app.client-secret", "runtime-secret"), "SysPropConfigSource", 1000));

        assertThat(snapshot.suspectedSecretKeys()).isEmpty();
    }

    @Test
    void stillDetectsApplicationLiteralOverriddenByAnEnvironmentValue() {
        ConfigSource application =
                new PropertiesConfigSource(Map.of("app.password", "committed-secret"), "application.properties", 1000);
        ConfigSource environment =
                new PropertiesConfigSource(Map.of("app.password", "runtime-secret"), "EnvConfigSource", 1100);

        QuarkusSecuritySnapshot snapshot = snapshot(application, environment);

        assertThat(snapshot.suspectedSecretKeys()).containsExactly("app.password");
    }

    @Test
    void detectsPlainTextEmbeddedPasswordsOnlyWhenExplicitlyEnabled() {
        assertThat(snapshot(Map.of(
                                "quarkus.security.users.embedded.enabled",
                                "true",
                                "quarkus.security.users.embedded.plain-text",
                                "true"))
                        .embeddedUsersPlainText())
                .isTrue();
        assertThat(snapshot(Map.of("quarkus.security.users.embedded.enabled", "true"))
                        .embeddedUsersPlainText())
                .isFalse();
    }

    @Test
    void embeddedIdentityStoreReviewReadsProductionDeclarationsNotTheDevRuntime() {
        QuarkusSecuritySnapshot devOnly = snapshot(Map.of(
                "%dev.quarkus.security.users.embedded.enabled", "true",
                "%dev.quarkus.security.users.embedded.plain-text", "true"));
        assertThat(devOnly.embeddedUsersEnabled()).isFalse();
        assertThat(devOnly.embeddedUsersPlainText()).isFalse();

        QuarkusSecuritySnapshot prodDisabled = snapshot(Map.of(
                "quarkus.security.users.embedded.enabled", "true",
                "quarkus.security.users.embedded.plain-text", "true",
                "%prod.quarkus.security.users.embedded.enabled", "false"));
        assertThat(prodDisabled.embeddedUsersEnabled()).isFalse();
        assertThat(prodDisabled.embeddedUsersPlainText()).isFalse();
        assertThat(prodDisabled.basicAuth()).isTrue();

        QuarkusSecuritySnapshot prodOnly = snapshot(Map.of(
                "%prod.quarkus.security.users.embedded.enabled", "true",
                "%prod.quarkus.security.users.embedded.plain-text", "true"));
        assertThat(prodOnly.embeddedUsersEnabled()).isTrue();
        assertThat(prodOnly.embeddedUsersPlainText()).isTrue();
    }

    @Test
    void detectsLegacyTlsProtocolsAcrossHttpAndRegistryDeclarations() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.http.ssl.protocols", "TLSv1.2,TLSv1",
                "quarkus.tls.protocols", "TLSv1.3",
                "quarkus.tls.\"legacy-peer\".protocols[0]", "TLSv1.2",
                "quarkus.tls.\"legacy-peer\".protocols[1]", "tlsv1.1",
                "quarkus.tls.modern.protocols", "TLSv1.3,TLSv1.2",
                "quarkus.tls.compat.protocols", "SSLv2Hello,TLSv1.2"));

        assertThat(snapshot.legacyTlsProtocols())
                .containsExactly("HTTP server SSL declaration (TLSv1)", "named TLS registry declaration (tlsv1.1)");
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-TLS-006");
    }

    @Test
    void selectedTlsRegistryOwnsListenerProtocolsAndUnresolvedListsAreUnknown() {
        QuarkusSecuritySnapshot selected = snapshot(Map.of(
                "quarkus.http.tls-configuration-name", "https",
                "quarkus.http.ssl.protocols", "TLSv1"));
        assertThat(selected.legacyTlsProtocols()).isEmpty();
        QuarkusSecuritySnapshot defaultBucket = snapshot(Map.of(
                "quarkus.tls.key-store.p12.path", "server.p12",
                "quarkus.http.ssl.protocols", "TLSv1"));
        assertThat(defaultBucket.legacyTlsProtocols()).isEmpty();

        QuarkusSecuritySnapshot unresolved = snapshot(Map.of("quarkus.tls.protocols", "${TLS_PROTOCOLS}"));
        assertThat(unresolved.legacyTlsProtocols()).isEmpty();
        assertThat(unresolved.evidence().unknownRules()).contains("QS-TLS-006");
    }

    @Test
    void detectsDisabledOidcTokenEncryptionOnlyForActiveWebTenants() {
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                                "quarkus.oidc.application-type", "web-app",
                                "quarkus.oidc.token-state-manager.encryption-required", "false"))
                        .oidcTokenEncryptionDisabled())
                .isTrue();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.portal.auth-server-url", "https://identity.example/realms/portal",
                                "quarkus.oidc.portal.application-type", "hybrid",
                                "quarkus.oidc.portal.token-state-manager.encryption-required", "false"))
                        .oidcTokenEncryptionDisabled())
                .isTrue();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                                "quarkus.oidc.application-type", "service",
                                "quarkus.oidc.token-state-manager.encryption-required", "false"))
                        .oidcTokenEncryptionDisabled())
                .isFalse();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.portal.auth-server-url", "https://identity.example/realms/portal",
                                "quarkus.oidc.portal.application-type", "web-app",
                                "quarkus.oidc.portal.tenant-enabled", "false",
                                "quarkus.oidc.portal.token-state-manager.encryption-required", "false"))
                        .oidcTokenEncryptionDisabled())
                .isFalse();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                                "quarkus.oidc.application-type", "web-app"))
                        .oidcTokenEncryptionDisabled())
                .isFalse();
    }

    @Test
    void forwardedHeaderTrustMirrorsQuarkusProxyDefaults() {
        String forwarding = "quarkus.http.proxy.proxy-address-forwarding";
        assertThat(snapshot(Map.of(forwarding, "true")).forwardedHeadersTrustAnyProxy())
                .isTrue();
        assertThat(snapshot(Map.of(forwarding, "true", "quarkus.http.proxy.trusted-proxies", "10.0.0.0/8"))
                        .forwardedHeadersTrustAnyProxy())
                .isFalse();
        assertThat(snapshot(Map.of(forwarding, "true", "quarkus.http.proxy.trusted-proxies", "10.0.0.1,0.0.0.0/0"))
                        .forwardedHeadersTrustAnyProxy())
                .isTrue();
        assertThat(snapshot(Map.of(forwarding, "true", "%prod.quarkus.http.proxy.trusted-proxies[0]", "127.0.0.1"))
                        .forwardedHeadersTrustAnyProxy())
                .isFalse();
        assertThat(snapshot(Map.of(
                                forwarding,
                                "true",
                                "quarkus.http.proxy.allow-forwarded",
                                "true",
                                "quarkus.http.proxy.allow-x-forwarded",
                                "false"))
                        .forwardedHeadersTrustAnyProxy())
                .isTrue();
        assertThat(snapshot(Map.of(
                                forwarding,
                                "true",
                                "quarkus.http.proxy.allow-forwarded",
                                "false",
                                "quarkus.http.proxy.allow-x-forwarded",
                                "false"))
                        .forwardedHeadersTrustAnyProxy())
                .isFalse();
        assertThat(snapshot(Map.of("%dev." + forwarding, "true")).forwardedHeadersTrustAnyProxy())
                .isFalse();
        assertThat(snapshot(Map.of("%prod." + forwarding, "true")).forwardedHeadersTrustAnyProxy())
                .isTrue();
        assertThat(snapshot(Map.of(forwarding, "true", "%prod." + forwarding, "false"))
                        .forwardedHeadersTrustAnyProxy())
                .isFalse();
        QuarkusSecuritySnapshot unresolved = snapshot(Map.of(forwarding, "${FORWARDING}"));
        assertThat(unresolved.forwardedHeadersTrustAnyProxy()).isFalse();
        assertThat(unresolved.evidence().unknownRules()).contains("QS-PROXY-001");
    }

    @Test
    void secretHygieneCoversSymmetricKeysAndInlinePrivateKeysButNotPublicKeys() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.http.auth.session.encryption-key", "form-cookie-key-literal",
                "quarkus.rest-csrf.token-signature-key", "csrf-hmac-key-literal",
                "smallrye.jwt.verify.secretkey", "hmac-literal",
                "smallrye.jwt.sign.key", "-----BEGIN PRIVATE KEY-----",
                "quarkus.oidc.portal.credentials.jwt.key", "-----BEGIN PRIVATE KEY-----",
                "mp.jwt.verify.publickey", "-----BEGIN PUBLIC KEY-----",
                "smallrye.jwt.sign.key.location", "privateKey.pem",
                "quarkus.oidc.credentials.jwt.key-file", "key.pem"));

        assertThat(snapshot.suspectedSecretKeys())
                .containsExactly(
                        "quarkus.http.auth.session.encryption-key",
                        "quarkus.oidc.portal.credentials.jwt.key",
                        "quarkus.rest-csrf.token-signature-key",
                        "smallrye.jwt.sign.key",
                        "smallrye.jwt.verify.secretkey");
    }

    @Test
    void detectsTlsHostnameVerificationDisabledAcrossRegistryWithoutRemovedOidcSettings() {
        QuarkusSecuritySnapshot snapshot = snapshot(Map.of(
                "quarkus.tls.hostname-verification-algorithm",
                "NONE",
                "quarkus.tls.client.hostname-verification-algorithm",
                "none",
                "quarkus.oidc.partner.auth-server-url",
                "https://identity.example/realms/partner",
                "quarkus.oidc.partner.tls.verification",
                "certificate-validation"));

        assertThat(snapshot.tlsHostnameVerificationDisabled())
                .containsExactlyInAnyOrder(
                        "default TLS registry bucket",
                        "quarkus.tls.client.hostname-verification-algorithm=NONE"
                                + QuarkusSecuritySnapshot.UNREFERENCED_TLS_BUCKET_SUFFIX);
    }

    @Test
    void distinguishesStaticallyReferencedAndUnreferencedNamedTlsBucketsForTls003AndTls005() {
        var unreferencedOnly = snapshot(Map.of(
                "quarkus.tls.unused.trust-all", "true",
                "quarkus.tls.unused.hostname-verification-algorithm", "NONE",
                "quarkus.oidc.disabled.auth-server-url", "https://identity.example/realms/disabled",
                "quarkus.oidc.disabled.tenant-enabled", "false",
                "quarkus.oidc.disabled.tls.tls-configuration-name", "unused"));
        var unreferencedReport = QuarkusSecurityScanner.usingSnapshot(() -> unreferencedOnly, Clock.systemUTC())
                .scan();
        assertThat(unreferencedReport.results())
                .filteredOn(result -> Set.of("QS-TLS-003", "QS-TLS-005").contains(result.id()))
                .hasSize(2)
                .allSatisfy(result -> {
                    assertThat(result.severity()).isEqualTo("MEDIUM");
                    assertThat(result.sampleViolations())
                            .singleElement()
                            .asString()
                            .endsWith(QuarkusSecuritySnapshot.UNREFERENCED_TLS_BUCKET_SUFFIX);
                });

        var referencedByRestClient = snapshot(Map.of(
                "quarkus.tls.partner.trust-all", "true",
                "quarkus.tls.partner.hostname-verification-algorithm", "NONE",
                "quarkus.rest-client.partner-api.tls-configuration-name", "partner"));
        var referencedReport = QuarkusSecurityScanner.usingSnapshot(() -> referencedByRestClient, Clock.systemUTC())
                .scan();
        assertThat(referencedReport.results())
                .filteredOn(result -> Set.of("QS-TLS-003", "QS-TLS-005").contains(result.id()))
                .hasSize(2)
                .allSatisfy(result -> {
                    assertThat(result.severity()).isEqualTo("HIGH");
                    assertThat(result.sampleViolations())
                            .singleElement()
                            .asString()
                            .contains("(referenced by tls-configuration-name)");
                });
    }

    @Test
    void removedOidcTlsVerificationIsIgnoredForDefaultAndNamedTenants() {
        for (String prefix : java.util.List.of("quarkus.oidc", "quarkus.oidc.partner")) {
            for (String verification : java.util.List.of("none", "certificate-validation", "${REMOVED_TLS_VALUE}")) {
                var snapshot = snapshot(Map.of(
                        prefix + ".auth-server-url",
                        "https://identity.example/realms/app",
                        prefix + ".tls.verification",
                        verification));

                assertThat(snapshot.oidcConfigured()).isTrue();
                assertThat(snapshot.oidcTlsVerificationNone()).isFalse();
                assertThat(snapshot.tlsHostnameVerificationDisabled()).isEmpty();
                assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-DEV-001", "QS-TLS-005");
                assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                                .scan()
                                .results())
                        .noneMatch(result -> Set.of("QS-DEV-001", "QS-TLS-005").contains(result.id()));
            }
        }
    }

    @Test
    void currentTlsRegistryFindingsRemainIndependentOfRemovedOidcVerification() {
        var snapshot = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://identity.example/realms/app",
                "quarkus.oidc.tls.verification", "none",
                "quarkus.oidc.tls.tls-configuration-name", "client",
                "quarkus.oidc-client.partner.auth-server-url", "https://identity.example/realms/partner",
                "quarkus.oidc-client.partner.tls.verification", "none",
                "quarkus.oidc-client.partner.tls.tls-configuration-name", "client",
                "quarkus.tls.client.trust-all", "true",
                "quarkus.tls.client.hostname-verification-algorithm", "NONE"));

        assertThat(snapshot.oidcTlsVerificationNone()).isFalse();
        assertThat(snapshot.insecureOidcClientEndpoints()).isEmpty();
        assertThat(snapshot.tlsTrustAll()).isTrue();
        assertThat(snapshot.tlsHostnameVerificationDisabled())
                .containsExactly(
                        "quarkus.tls.client.hostname-verification-algorithm=NONE (referenced by tls-configuration-name)");
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                        .scan()
                        .results())
                .extracting(result -> result.id())
                .contains("QS-TLS-003", "QS-TLS-005")
                .doesNotContain("QS-DEV-001", "QS-OIDC-006");
    }

    @Test
    void detectsNonApplicationEndpointsMergedIntoCustomHttpRoot() {
        QuarkusSecuritySnapshot defaults = snapshot(Map.of());
        QuarkusSecuritySnapshot merged = snapshot(Map.of(
                "quarkus.http.root-path", "/api",
                "quarkus.http.non-application-root-path", "${quarkus.http.root-path}"));
        QuarkusSecuritySnapshot sameRelativeSegment =
                snapshot(Map.of("quarkus.http.root-path", "/q", "quarkus.http.non-application-root-path", "q"));

        assertThat(defaults.nonApplicationRootPath()).isEqualTo("q");
        assertThat(defaults.nonApplicationRootPathMerged()).isFalse();
        assertThat(merged.nonApplicationRootPath()).isEqualTo("/api");
        assertThat(merged.nonApplicationRootPathMerged()).isTrue();
        assertThat(sameRelativeSegment.nonApplicationRootPathMerged()).isFalse();
    }

    @Test
    void productionDefaultRolesDoNotRewriteCurrentRuntime() {
        QuarkusSecuritySnapshot snapshot =
                snapshot(Map.of("%prod.quarkus.security.jaxrs.default-roles-allowed", "admin"));

        assertThat(snapshot.defaultRolesAllowed()).isFalse();
    }

    @Test
    void soleUniversalRegexIsTheWildcardOriginAndDefaultsCredentialsToFalse() {
        var sole = snapshot(Map.of("quarkus.http.cors.enabled", "true", "quarkus.http.cors.origins", "/.*/"));
        assertThat(sole.corsCredentials()).isFalse();
        var results = QuarkusSecurityScanner.usingSnapshot(() -> sole, Clock.systemUTC())
                .scan()
                .results();
        assertThat(results).noneMatch(result -> result.id().equals("QS-CORS-002"));
        assertThat(results).anyMatch(result -> result.id().equals("QS-CORS-001"));

        var anchored = snapshot(Map.of("quarkus.http.cors.enabled", "true", "quarkus.http.cors.origins", "/^.*$/"));
        assertThat(anchored.corsCredentials()).isTrue();
        var explicit = snapshot(Map.of(
                "quarkus.http.cors.enabled",
                "true",
                "quarkus.http.cors.origins",
                "/.*/",
                "quarkus.http.cors.access-control-allow-credentials",
                "true"));
        assertThat(explicit.corsCredentials()).isTrue();
    }

    @Test
    void regexOriginsDefaultToCredentialsAndExplicitFalseWins() {
        var regex = snapshot(
                Map.of("quarkus.http.cors.enabled", "true", "quarkus.http.cors.origins", "/.*/,https://app.example"));
        assertThat(regex.corsCredentials()).isTrue();
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> regex, Clock.systemUTC())
                        .scan()
                        .results())
                .anyMatch(result -> result.id().equals("QS-CORS-002"));
        var explicit = snapshot(Map.of(
                "quarkus.http.cors.enabled",
                "true",
                "quarkus.http.cors.origins",
                "/.*/",
                "quarkus.http.cors.access-control-allow-credentials",
                "false"));
        assertThat(explicit.corsCredentials()).isFalse();
        assertThat(snapshot(Map.of("quarkus.http.cors", "true", "quarkus.http.cors.enabled", "false"))
                        .corsEnabled())
                .isFalse();
    }

    @Test
    void legacyCorsEnablementDoesNotOverrideTheNativeDefaultOrCurrentKey() {
        var legacy = new SmallRyeConfigBuilder()
                .withMapping(NativeCors.class)
                .withValidateUnknown(false)
                .withSources(new PropertiesConfigSource(
                        Map.of(
                                "quarkus.http.cors", "true",
                                "quarkus.http.cors.origins", "/.*/",
                                "quarkus.http.cors.access-control-allow-credentials", "true"),
                        "application.properties",
                        1000))
                .withSources(flags())
                .build();
        var snapshot = new QuarkusSecuritySnapshotProviderImpl(legacy).snapshot();
        assertThat(legacy.getConfigMapping(NativeCors.class).enabled()).isFalse();
        assertThat(snapshot.corsEnabled()).isFalse();
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                        .scan()
                        .results())
                .noneMatch(result -> Set.of("QS-CORS-001", "QS-CORS-002").contains(result.id()));

        var current = snapshot(Map.of(
                "quarkus.http.cors", "false",
                "quarkus.http.cors.enabled", "true",
                "quarkus.http.cors.origins", "*"));
        assertThat(current.corsEnabled()).isTrue();
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> current, Clock.systemUTC())
                        .scan()
                        .results())
                .anyMatch(result -> result.id().equals("QS-CORS-001"));
    }

    @Test
    void literalWildcardInsideListIsNotUniversalButRegexIs() {
        var mixed = snapshot(
                Map.of("quarkus.http.cors.enabled", "true", "quarkus.http.cors.origins", "*,https://app.example"));
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> mixed, Clock.systemUTC())
                        .scan()
                        .results())
                .noneMatch(result ->
                        result.id().equals("QS-CORS-001") || result.id().equals("QS-CORS-002"));
    }

    @Test
    void oidcSentinelsAreExactAndAudienceAnyMustBeSingleton() {
        var sentinel = snapshot(Map.of(
                "quarkus.oidc.public-key",
                "public-key",
                "quarkus.oidc.token.issuer",
                "ANY",
                "quarkus.oidc.token.audience",
                "any"));
        assertThat(sentinel.oidcIssuerAny()).isFalse();
        assertThat(sentinel.oidcAudienceConfigured()).isFalse();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.public-key", "public-key", "quarkus.oidc.token.audience", "any,service"))
                        .oidcAudienceConfigured())
                .isTrue();
        assertThat(snapshot(Map.of("quarkus.oidc.public-key", "public-key", "quarkus.oidc.token.audience", "any,"))
                        .oidcAudienceConfigured())
                .isFalse();
    }

    @Test
    void indexedAudiencePermissionsAndHeaderMethodsPreserveListSemantics() {
        var snapshot = snapshot(Map.of(
                "quarkus.oidc.public-key", "public-key",
                "quarkus.oidc.token.audience[0]", "service",
                "quarkus.http.auth.permission.api.policy", "authenticated",
                "quarkus.http.auth.permission.api.paths[0]", "/api/*",
                "quarkus.http.auth.permission.api.methods[0]", "GET",
                "quarkus.http.header.\"X-Content-Type-Options\".value", "nosniff",
                "quarkus.http.header.\"X-Content-Type-Options\".methods[0]", "GET"));
        assertThat(snapshot.oidcAudienceConfigured()).isTrue();
        assertThat(snapshot.permissions()).singleElement().satisfies(permission -> {
            assertThat(permission.paths()).isEqualTo("/api/*");
            assertThat(permission.methods()).isEqualTo("GET");
        });
        assertThat(snapshot.evidence().unknownRules()).contains("QS-HDR-006");
    }

    @Test
    void staleOidcAndJwtConfigurationWithAbsentCapabilityIsIgnored() {
        var disabled = snapshot(Map.of(
                "bootui.internal.sec.oidc-present",
                "false",
                "bootui.internal.sec.jwt-present",
                "false",
                "quarkus.oidc.auth-server-url",
                "http://issuer.invalid",
                "mp.jwt.verify.publickey.location",
                "http://keys.invalid"));
        assertThat(disabled.oidcConfigured()).isFalse();
        assertThat(disabled.jwtConfigured()).isFalse();
        assertThat(disabled.insecureIdentityProviderUrl()).isFalse();
    }

    @Test
    void alternateSmallRyeKeyLocationOverridesMicroProfileLocation() {
        var secure = snapshot(Map.of(
                "mp.jwt.verify.publickey.location",
                "http://ignored.invalid",
                "smallrye.jwt.verify.key.location",
                "https://keys.example/jwks"));
        assertThat(secure.jwtConfigured()).isTrue();
        assertThat(secure.insecureIdentityProviderUrl()).isFalse();
        assertThat(snapshot(Map.of("smallrye.jwt.verify.key.location", "http://keys.invalid"))
                        .insecureIdentityProviderUrl())
                .isTrue();
    }

    @Test
    void oidcCredentialProvidersAndJwtAuthenticationAreNotPublicClients() {
        for (String setting : java.util.List.of(
                "credentials.client-secret.provider.key",
                "credentials.jwt.key-file",
                "credentials.jwt.secret-provider.key")) {
            var configured = snapshot(Map.of(
                    "quarkus.oidc.public-key",
                    "public-key",
                    "quarkus.oidc.application-type",
                    "web-app",
                    "quarkus.oidc." + setting,
                    "${REMOTE_SECRET}"));
            assertThat(configured.oidcHasClientSecret()).as(setting).isTrue();
            assertThat(configured.oidcPkceRequired()).as(setting).isTrue();
        }
    }

    @Test
    void providerPresetsContributeTypePkceAndIssuerDefaultsWithoutFactoryCalls() {
        var spotify = snapshot(Map.of("quarkus.oidc.provider", "spotify"));
        assertThat(spotify.oidcConfigured()).isTrue();
        assertThat(spotify.oidcApplicationType()).isEqualTo("web-app");
        assertThat(spotify.oidcPkceRequired()).isTrue();
        assertThat(snapshot(Map.of(
                                "quarkus.oidc.provider",
                                "twitter",
                                "quarkus.oidc.authentication.pkce-required",
                                "false"))
                        .oidcPkceRequired())
                .isFalse();
        assertThat(snapshot(Map.of("quarkus.oidc.provider", "microsoft")).oidcIssuerAny())
                .isTrue();
        assertThat(snapshot(Map.of("quarkus.oidc.provider", "unknown"))
                        .evidence()
                        .unknownRules())
                .contains("QS-OIDC-003");
    }

    @Test
    void incompleteListenerMaterialIsNotHttpsAndCookieDependsOnAcceptedHttp() {
        var incomplete = snapshot(Map.of("quarkus.http.ssl.certificate.files", "server.crt"));
        assertThat(incomplete.sslConfigured()).isFalse();
        assertThat(incomplete.evidence().unknownRules()).contains("QS-HDR-003").doesNotContain("QS-TLS-002");
        var cookie = snapshot(Map.of(
                "quarkus.http.ssl.certificate.key-store-file",
                "server.p12",
                "quarkus.oidc.public-key",
                "public-key",
                "quarkus.oidc.application-type",
                "web-app",
                "quarkus.http.insecure-requests",
                "enabled"));
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> cookie, Clock.systemUTC())
                        .scan()
                        .results())
                .anyMatch(result -> result.id().equals("QS-OIDC-002"));
    }

    @Test
    void productionFalseOverridesBaseTrueAndDoesNotChangeCurrentDefaults() {
        var snapshot = snapshot(Map.of(
                "bootui.internal.sec.grpc-present", "true",
                "quarkus.grpc.server.enable-reflection-service", "true",
                "%prod.quarkus.grpc.server.enable-reflection-service", "false",
                "quarkus.swagger-ui.always-include", "true",
                "%prod.quarkus.swagger-ui.always-include", "false",
                "quarkus.management.enabled", "true",
                "%prod.quarkus.management.enabled", "false",
                "%prod.quarkus.security.jaxrs.deny-unannotated-endpoints", "true"));
        assertThat(snapshot.grpcReflectionEnabledInProd()).isFalse();
        assertThat(snapshot.swaggerUiAlwaysInclude()).isFalse();
        assertThat(snapshot.managementHostUnpinnedForProd()).isFalse();
        assertThat(snapshot.denyUnannotatedEndpoints()).isFalse();
    }

    @Test
    void headersAreCaseInsensitiveValueValidatedAndScopeRemainsUnknown() {
        var invalid = snapshot(Map.of(
                "quarkus.http.header.\"x-content-type-options\".value", "incorrect",
                "quarkus.http.header.\"content-security-policy\".value", "script-src 'self'",
                "quarkus.http.header.\"x-frame-options\".value", "ALLOWALL"));
        assertThat(invalid.cspHeader()).isTrue();
        assertThat(invalid.xFrameOptionsHeader()).isFalse();
        assertThat(invalid.xContentTypeOptionsHeader()).isFalse();
        var scoped = snapshot(Map.of(
                "quarkus.http.header.\"X-Content-Type-Options\".value",
                "nosniff",
                "quarkus.http.header.\"X-Content-Type-Options\".methods",
                "GET"));
        assertThat(scoped.evidence().unknownRules()).contains("QS-HDR-006");
        assertThat(snapshot(Map.of("quarkus.http.header.\"x-content-type-options\".value", "NoSnIfF"))
                        .xContentTypeOptionsHeader())
                .isTrue();
    }

    @Test
    void cspEnforcementAndCustomWriterOrderingAreEstablishedOutsideTheParser() {
        var both = snapshot(Map.of(
                "quarkus.http.header.\"Content-Security-Policy\".value", "script-src 'self'; frame-ancestors 'none'",
                "quarkus.http.header.\"Content-Security-Policy-Report-Only\".value", "script-src *"));
        assertThat(both.cspHeaderValue()).isEqualTo("script-src 'self'; frame-ancestors 'none'");
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> both, Clock.systemUTC())
                        .scan()
                        .results())
                .noneMatch(result -> result.id().equals("QS-HDR-002"));
        assertThat(snapshot(Map.of(
                                "quarkus.http.header.\"Content-Security-Policy-Report-Only\".value",
                                "script-src 'self'; frame-ancestors 'none'"))
                        .cspHeader())
                .isFalse();
        var custom = snapshot(Map.of(
                "bootui.internal.sec.custom-headers",
                "true",
                "quarkus.http.header.\"Strict-Transport-Security\".value",
                "max-age=60",
                "quarkus.http.header.\"Content-Security-Policy\".value",
                "script-src *"));
        assertThat(custom.evidence().unknownRules())
                .contains("QS-HDR-001", "QS-HDR-002", "QS-HDR-003", "QS-HDR-004", "QS-HDR-005", "QS-HDR-006");
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> custom, Clock.systemUTC())
                        .scan()
                        .results())
                .noneMatch(result -> Set.of("QS-HDR-001", "QS-HDR-002").contains(result.id()));
    }

    @Test
    void cspReportOnlyAndMultiplePolicyDeclarationsKeepTheirEvidenceSemantics() {
        Map<String, String> document = Map.of(
                "bootui.internal.sec.endpoints", "1",
                "bootui.internal.sec.endpoint.0.path", "/page",
                "bootui.internal.sec.endpoint.0.method", "GET",
                "bootui.internal.sec.endpoint.0.access", "RESTRICTED",
                "bootui.internal.sec.endpoint.0.document", "true",
                "quarkus.http.auth.form.enabled", "true",
                "bootui.internal.sec.csrf-present", "true");
        for (var declaration : java.util.List.of(
                Map.<String, String>of(),
                Map.of("quarkus.http.header.\"Content-Security-Policy-Report-Only\".value", "script-src 'self'"))) {
            Map<String, String> properties = new java.util.HashMap<>(document);
            properties.putAll(declaration);
            var observed = snapshot(properties);
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> observed, Clock.systemUTC())
                            .scan()
                            .results())
                    .filteredOn(result -> Set.of("QS-HDR-002", "QS-HDR-004").contains(result.id()))
                    .singleElement()
                    .satisfies(result -> {
                        assertThat(result.id()).isEqualTo("QS-HDR-004");
                        assertThat(result.severity()).isEqualTo("LOW");
                    });
        }
        Map<String, String> properties = new java.util.HashMap<>(document);
        properties.put("quarkus.http.header.\"Content-Security-Policy\".value", "script-src *, script-src 'self'");
        var ambiguous = snapshot(properties);
        assertThat(ambiguous.evidence().unknownRules()).contains("QS-HDR-002");
        var report = QuarkusSecurityScanner.usingSnapshot(() -> ambiguous, Clock.systemUTC())
                .scan();
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.results())
                .noneMatch(result -> Set.of("QS-HDR-002", "QS-HDR-004").contains(result.id()));
    }

    @Test
    void exactJdbcNamespaceAndActiveStoreAreRequired() {
        assertThat(snapshot(Map.of("unrelated.principal-query.clear-password-mapper.enabled", "true"))
                        .jdbcClearPasswordMapperEnabled())
                .isFalse();
        assertThat(snapshot(Map.of(
                                "quarkus.security.jdbc.enabled",
                                "true",
                                "quarkus.security.jdbc.principal-query.users.clear-password-mapper.enabled",
                                "true"))
                        .jdbcClearPasswordMapperEnabled())
                .isTrue();
        assertThat(snapshot(Map.of(
                                "quarkus.security.jdbc.enabled",
                                "false",
                                "quarkus.security.jdbc.principal-query.clear-password-mapper.enabled",
                                "true"))
                        .jdbcClearPasswordMapperEnabled())
                .isFalse();
    }

    @Test
    void idleTimeoutBoundaryAndInvalidDurationAreExplicit() {
        assertThat(snapshot(Map.of("quarkus.http.auth.form.timeout", "PT7H59M59S"))
                        .formSessionTimeoutExcessive())
                .isFalse();
        assertThat(snapshot(Map.of("quarkus.http.auth.form.timeout", "8h")).formSessionTimeoutExcessive())
                .isTrue();
        var invalid = snapshot(
                Map.of("quarkus.http.auth.form.timeout", "secret-invalid-duration", "quarkus.http.auth.basic", "true"));
        var report = QuarkusSecurityScanner.usingSnapshot(() -> invalid, Clock.systemUTC())
                .scan();
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.results()).anyMatch(result -> result.id().equals("QS-AUTH-002"));
        assertThat(report.analysisErrors())
                .isNotEmpty()
                .allMatch(result -> result.status().equals("ERROR"));
        assertThat(report.toString()).doesNotContain("secret-invalid-duration");
    }

    @Test
    void kafkaInheritanceUsesChannelThenConnectorThenGlobalAndSkipsOtherConnectors() {
        var inherited = snapshot(Map.of(
                "mp.messaging.incoming.orders.connector", "smallrye-kafka",
                "kafka.sasl.jaas.config", "${BROKER_CREDENTIAL}",
                "kafka.security.protocol", "SASL_SSL",
                "mp.messaging.connector.smallrye-kafka.security.protocol", "SASL_PLAINTEXT",
                "mp.messaging.incoming.events.connector", "smallrye-amqp",
                "mp.messaging.incoming.events.sasl.password", "ignored"));
        assertThat(inherited.insecureMessagingChannels()).containsExactly("Kafka channel declaration (SASL_PLAINTEXT)");
        var overridden = snapshot(Map.of(
                "mp.messaging.incoming.orders.connector", "smallrye-kafka",
                "kafka.sasl.jaas.config", "${BROKER_CREDENTIAL}",
                "kafka.security.protocol", "SASL_PLAINTEXT",
                "mp.messaging.incoming.orders.security.protocol", "SASL_SSL"));
        assertThat(overridden.insecureMessagingChannels()).isEmpty();
    }

    @Test
    void customSourcesAreNeverEnumeratedForSecretHygiene() {
        AtomicInteger enumerations = new AtomicInteger();
        AtomicInteger credentialReads = new AtomicInteger();
        ConfigSource custom = new ConfigSource() {
            public String getName() {
                return "custom-remote";
            }

            public Map<String, String> getProperties() {
                enumerations.incrementAndGet();
                return Map.of();
            }

            public Set<String> getPropertyNames() {
                enumerations.incrementAndGet();
                return Set.of();
            }

            public String getValue(String key) {
                if (key.endsWith(".secret") || key.endsWith(".password")) credentialReads.incrementAndGet();
                return null;
            }
        };
        var config = new SmallRyeConfigBuilder().withSources(custom).build();
        enumerations.set(0);
        credentialReads.set(0);
        var snapshot = new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
        assertThat(enumerations).hasValue(0);
        assertThat(credentialReads).hasValue(0);
        assertThat(snapshot.evidence().incomplete()).contains("custom configuration source inventory");
        assertThat(snapshot.evidence().unknownRules()).contains("QS-AUTH-001");
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                        .scan()
                        .results())
                .noneMatch(result -> result.id().equals("QS-AUTH-001"));
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void nativeSystemPropertiesDiscoverOidcWithoutBecomingLocalSecretHygiene() {
        String urlKey = "quarkus.oidc.auth-server-url";
        String secretKey = "advisor.fixture.password";
        String oldUrl = System.getProperty(urlKey);
        String oldSecret = System.getProperty(secretKey);
        try {
            System.setProperty(urlKey, "https://identity.example/realm");
            System.setProperty(secretKey, "not-a-local-file-secret");
            var config = new SmallRyeConfigBuilder()
                    .withSources(flags(), new SysPropConfigSource())
                    .build();
            assertThat(config.getValue(urlKey, String.class)).isEqualTo("https://identity.example/realm");
            var snapshot = new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
            assertThat(snapshot.oidcConfigured()).isTrue();
            assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-AUTH-001");
            assertThat(snapshot.suspectedSecretKeys()).isEmpty();
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                            .scan()
                            .results())
                    .noneMatch(result -> result.id().equals("QS-AUTH-001"));
        } finally {
            if (oldUrl == null) System.clearProperty(urlKey);
            else System.setProperty(urlKey, oldUrl);
            if (oldSecret == null) System.clearProperty(secretKey);
            else System.setProperty(secretKey, oldSecret);
        }
    }

    @Test
    void nativeEnvironmentNamesDiscoverDefaultAndNamedTenantsWithoutSecretHygiene() {
        for (String tenant : java.util.List.of("", "PARTNER_")) {
            var snapshot = snapshot(new EnvConfigSource(
                    Map.of(
                            "QUARKUS_OIDC_" + tenant + "AUTH_SERVER_URL",
                            "https://identity.example/realm",
                            "ADVISOR_FIXTURE_PASSWORD",
                            "not-a-local-file-secret"),
                    300));
            assertThat(snapshot.oidcConfigured()).isTrue();
            assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-AUTH-001");
            assertThat(snapshot.suspectedSecretKeys()).isEmpty();
        }
        var disabled = snapshot(new EnvConfigSource(
                Map.of(
                        "QUARKUS_OIDC_AUTH_SERVER_URL", "https://identity.example/realm",
                        "QUARKUS_OIDC_TENANT_ENABLED", "false"),
                300));
        assertThat(disabled.oidcConfigured()).isFalse();
        var absent = snapshot(new EnvConfigSource(Map.of("ADVISOR_FIXTURE_PASSWORD", "not-a-local-file-secret"), 300));
        assertThat(absent.oidcConfigured()).isFalse();
        assertThat(absent.evidence().unknownRules()).doesNotContain("QS-AUTH-001");
    }

    @Test
    void nativePolicyMappingUppercaseDefaultRemainsARecognizedScope() {
        var config = new SmallRyeConfigBuilder()
                .withMapping(NativePermissions.class)
                .withSources(
                        flags(),
                        new PropertiesConfigSource(
                                Map.of(
                                        "quarkus.http.auth.permission.wide.policy", "permit",
                                        "quarkus.http.auth.permission.wide.paths", "/*"),
                                "application.properties",
                                1000))
                .build();
        assertThat(config.getConfigMapping(NativePermissions.class)
                        .permission()
                        .get("wide")
                        .appliesTo()
                        .name())
                .isEqualTo("ALL");
        assertThat(config.getValue("quarkus.http.auth.permission.wide.applies-to", String.class))
                .isEqualTo("ALL");
        var snapshot = new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
        assertThat(snapshot.permissions())
                .singleElement()
                .satisfies(permission -> assertThat(permission.appliesTo()).isEqualTo("all"));
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                        .scan()
                        .results())
                .anyMatch(result -> result.id().equals("QS-AUTHZ-002"));
    }

    @Test
    void nativeBootstrapRegistryDoesNotInvalidateOrdinaryDeclarationInventoryOrRunUnrelatedFactories() {
        var registry = io.quarkus.runtime.ValueRegistryImpl.builder().build();
        AtomicInteger calls = new AtomicInteger();
        registry.registerInfo(io.quarkus.value.registry.ValueRegistry.RuntimeKey.key("advisor.unrelated"), ignored -> {
            calls.incrementAndGet();
            return "unused";
        });
        var builder = new SmallRyeConfigBuilder().withSources(flags());
        io.quarkus.runtime.ValueRegistryConfigSource.customizer(registry).configBuilder(builder);
        var snapshot = new QuarkusSecuritySnapshotProviderImpl(builder.build()).snapshot();
        assertThat(calls).hasValue(0);
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-AUTH-001");
        assertThat(snapshot.evidence().incomplete()).doesNotContain("custom configuration source inventory");
    }

    @Test
    void devServicesProvisionedValuesAreNotDeclarationsAndOnlyIdentityProvisioningLimitsAuthenticationRules()
            throws ClassNotFoundException {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var overrides = devServicesSource(
                "io.quarkus.devservice.runtime.config.DevServicesOverrideConfigSource",
                Map.of("kafka.bootstrap.servers", "localhost:9092"));
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(
                    Map.of("quarkus.datasource.password", "quarkus"));
            var provisioned = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), devServices, overrides)
                            .build())
                    .snapshot();
            assertThat(provisioned.evidence().incomplete())
                    .doesNotContain(
                            "custom configuration source inventory", "Dev Services identity provider provisioning");
            assertThat(provisioned.evidence().unknownRules())
                    .doesNotContain("QS-DEV-002", "QS-DEV-003", "QS-AUTH-001", "QS-AUTHZ-001", "QS-GRPC-001");
            assertThat(provisioned.suspectedSecretKeys()).isEmpty();

            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of(
                    "quarkus.oidc.auth-server-url", "http://localhost:8180/realms/quarkus",
                    "quarkus.oidc.credentials.secret", "secret"));
            var identity = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), devServices, overrides)
                            .build())
                    .snapshot();
            assertThat(identity.evidence().incomplete()).contains("Dev Services identity provider provisioning");
            assertThat(identity.evidence().unknownRules())
                    .contains("QS-AUTH-001", "QS-AUTHZ-001", "QS-AUTHZ-004")
                    .doesNotContain("QS-DEV-002", "QS-DEV-003")
                    .doesNotContainAnyElementsOf(DEV_SERVICES_TENANT_RULES);
            assertThat(identity.evidence().violationOnlyRules())
                    .containsExactlyInAnyOrderElementsOf(DEV_SERVICES_TENANT_RULES);
            assertThat(identity.insecureIdentityProviderUrl()).isFalse();
            assertThat(identity.suspectedSecretKeys()).isEmpty();
            // The provisioned tenant counts as configured OIDC, which proves no rule without a declaration of its own.
            assertThat(identity.oidcConfigured()).isTrue();
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> identity, Clock.systemUTC())
                            .scan()
                            .results())
                    .extracting(result -> result.id())
                    .doesNotContainAnyElementsOf(DEV_SERVICES_TENANT_RULES)
                    .doesNotContain("QS-AUTH-001", "QS-AUTHZ-001", "QS-AUTHZ-004");
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    private static final List<String> DEV_SERVICES_TENANT_RULES = List.of(
            "QS-OIDC-001", "QS-OIDC-002", "QS-OIDC-003", "QS-OIDC-004", "QS-OIDC-005", "QS-OIDC-007", "QS-TLS-004");

    @Test
    void devServicesProvisionedTenantKeepsViolationsProvenByDeclaredTenants() {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var application = new PropertiesConfigSource(
                Map.of(
                        "quarkus.oidc.partner.auth-server-url", "https://idp.example/realms/partner",
                        "quarkus.oidc.partner.application-type", "web-app",
                        "quarkus.oidc.partner.token-state-manager.encryption-required", "false"),
                "application.properties",
                250);
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(
                    Map.of("quarkus.oidc.auth-server-url", "http://localhost:8180/realms/quarkus"));
            var snapshot = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), application, devServices)
                            .build())
                    .snapshot();
            assertThat(snapshot.oidcTokenEncryptionDisabled()).isTrue();
            assertThat(snapshot.evidence().violationOnlyRules()).contains("QS-OIDC-005", "QS-OIDC-004");
            assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-OIDC-005", "QS-OIDC-004");

            var report = QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                    .scan();
            assertThat(report.results()).extracting(result -> result.id()).contains("QS-OIDC-005");
            assertThat(report.results()).noneMatch(result -> result.id().equals("QS-OIDC-004"));
            assertThat(report.evidence().limitations())
                    .contains("QS-OIDC-004: Required security observations are unavailable.")
                    .noneMatch(limitation -> limitation.startsWith("QS-OIDC-005:"));
            assertThat(report.scan().status()).isEqualTo("PARTIAL");
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    @Test
    void devServicesProvisionedTenantReportsOnlyTheInsecureSettingsDeclaredForIt() {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var application = new PropertiesConfigSource(
                Map.of(
                        "quarkus.oidc.application-type", "web-app",
                        "quarkus.oidc.token.issuer", "any",
                        "quarkus.oidc.token-state-manager.encryption-required", "false"),
                "application.properties",
                250);
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of(
                    "quarkus.oidc.auth-server-url", "http://localhost:8180/realms/quarkus",
                    "quarkus.oidc.credentials.secret", "secret"));
            var snapshot = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), application, devServices)
                            .build())
                    .snapshot();
            assertThat(snapshot.oidcConfigured()).isTrue();
            assertThat(snapshot.oidcApplicationType()).isEqualTo("web-app");
            assertThat(snapshot.oidcIssuerAny()).isTrue();
            assertThat(snapshot.oidcTokenEncryptionDisabled()).isTrue();
            // The provisioned tenant need not exist in production, so a setting it lacks proves nothing.
            assertThat(snapshot.oidcCookieForceSecure()).isTrue();
            assertThat(snapshot.oidcHasClientSecret()).isTrue();
            assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();

            var report = QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                    .scan();
            assertThat(report.results())
                    .extracting(result -> result.id())
                    .contains("QS-OIDC-004", "QS-OIDC-005")
                    .doesNotContain("QS-OIDC-001", "QS-OIDC-002", "QS-OIDC-003", "QS-TLS-004");
            assertThat(report.evidence().limitations())
                    .anyMatch(limitation -> limitation.startsWith("QS-OIDC-002:"))
                    .anyMatch(limitation -> limitation.startsWith("QS-OIDC-003:"))
                    .noneMatch(limitation ->
                            limitation.startsWith("QS-OIDC-004:") || limitation.startsWith("QS-OIDC-005:"));
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    @Test
    void devServicesValueForAProdOnlyTenantMarkerDoesNotHideNamedTenantViolations() {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var application = new PropertiesConfigSource(
                Map.of(
                        "%prod.quarkus.oidc.auth-server-url", "https://idp.example/realms/prod",
                        "quarkus.oidc.partner.auth-server-url", "https://idp.example/realms/partner",
                        "quarkus.oidc.partner.token.issuer", "any"),
                "application.properties",
                250);
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(
                    Map.of("quarkus.oidc.auth-server-url", "http://localhost:8180/realms/quarkus"));
            var snapshot = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withProfile("dev")
                            .withSources(flags(), application, devServices)
                            .build())
                    .snapshot();
            assertThat(snapshot.oidcIssuerAny()).isTrue();
            assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
            assertThat(snapshot.evidence().incomplete()).doesNotContain("Dev Services provisioned value");
            assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-OIDC-004", "QS-TLS-004");
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                            .scan()
                            .results())
                    .extracting(result -> result.id())
                    .contains("QS-OIDC-004")
                    .doesNotContain("QS-TLS-004");
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    @Test
    void devServicesIdentityProviderLeavesOnlyTheTenantsItSuppliesCredentialsForUnproven() {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var publicPartner = new PropertiesConfigSource(
                Map.of(
                        "quarkus.oidc.partner.auth-server-url", "https://idp.example/realms/partner",
                        "quarkus.oidc.partner.application-type", "web-app"),
                "application.properties",
                250);
        var webDefault = Map.of("quarkus.oidc.public-key", "MIIB", "quarkus.oidc.application-type", "web-app");
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of(
                    "quarkus.oidc.auth-server-url", "http://localhost:8180/realms/quarkus",
                    "quarkus.oidc.credentials.secret", "secret"));
            var provisioned = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), publicPartner, devServices)
                            .build())
                    .snapshot();
            assertThat(provisioned.oidcHasClientSecret()).isFalse();
            assertThat(provisioned.oidcPkceRequired()).isFalse();
            assertThat(provisioned.evidence().unknownRules()).doesNotContain("QS-OIDC-003");
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> provisioned, Clock.systemUTC())
                            .scan()
                            .results())
                    .extracting(result -> result.id())
                    .contains("QS-OIDC-003");

            // The default tenant is declared, but Dev Services supplies its secret for this runtime only.
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(
                    Map.of("quarkus.oidc.credentials.secret", "secret"));
            var supplied = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(
                                    flags(),
                                    new PropertiesConfigSource(webDefault, "application.properties", 250),
                                    devServices)
                            .build())
                    .snapshot();
            assertThat(supplied.evidence().unknownRules()).contains("QS-OIDC-003");

            var mixed = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(
                                    flags(),
                                    new PropertiesConfigSource(webDefault, "application.properties", 250),
                                    publicPartner,
                                    devServices)
                            .build())
                    .snapshot();
            assertThat(mixed.evidence().unknownRules()).doesNotContain("QS-OIDC-003");
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    @Test
    void devServicesProvisionedValueCompletingADeclarationLeavesItsRuleUnknown() {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var application = new PropertiesConfigSource(
                Map.of(
                        "quarkus.oidc-client.client-id", "backend",
                        "quarkus.http.auth.form.enabled", "true"),
                "application.properties",
                250);
        try {
            // Keycloak Dev Services supplies the URL the application leaves undeclared, always over plain HTTP; no Dev
            // Service supplies a session key, but the guard is shared.
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of(
                    "quarkus.oidc-client.auth-server-url", "http://localhost:32768/realms/quarkus",
                    "quarkus.oidc-client.credentials.secret", "secret",
                    "quarkus.http.auth.session.encryption-key", "short-secret"));
            var snapshot = new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .withSources(flags(), application, devServices)
                            .build())
                    .snapshot();
            assertThat(snapshot.insecureOidcClientEndpoints()).isEmpty();
            assertThat(snapshot.formSessionEncryptionKeyShort()).isFalse();
            assertThat(snapshot.evidence().unknownRules())
                    .contains("QS-OIDC-006", "QS-SESSION-004")
                    .doesNotContain("QS-OIDC-004", "QS-TLS-004", "QS-AUTH-001", "QS-AUTHZ-001", "QS-AUTHZ-004");
            assertThat(snapshot.evidence().violationOnlyRules()).isEmpty();
            assertThat(snapshot.evidence().incomplete())
                    .contains("Dev Services provisioned value")
                    .doesNotContain("Dev Services identity provider provisioning");
            assertThat(snapshot.toString()).doesNotContain("short-secret");
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    @Test
    void oidcClientExpressionOverADevServicesUrlLeavesItsRuleUnknown() {
        var snapshot = snapshotOverDevServices(
                Map.of("quarkus.oidc.auth-server-url", "http://localhost:32768/realms/quarkus"),
                Map.of(
                        "%dev.quarkus.oidc-client.auth-server-url", "${quarkus.oidc.auth-server-url}",
                        "quarkus.oidc-client.client-id", "backend"));
        assertThat(snapshot.insecureOidcClientEndpoints()).isEmpty();
        assertThat(snapshot.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(snapshot)).doesNotContain("QS-OIDC-006");
    }

    @Test
    void tenantExpressionOverADevServicesUrlStaysDeclaredWithOnlyItsSchemeUnknown() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc.partner.auth-server-url", "${keycloak.url}/realms/partner",
                        "quarkus.oidc.partner.token.issuer", "any"));
        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.oidcIssuerAny()).isTrue();
        assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
        assertThat(snapshot.evidence().unknownRules())
                .contains("QS-TLS-004")
                .doesNotContain("QS-AUTH-001", "QS-OIDC-001", "QS-OIDC-004", "QS-DEV-001");
        assertThat(snapshot.evidence().violationOnlyRules()).isEmpty();
        assertThat(findings(snapshot)).contains("QS-OIDC-004").doesNotContain("QS-TLS-004");
    }

    @Test
    void jwtExpressionsOverADevServicesUrlStayDeclaredWithOnlyTheirSchemeUnknown() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "mp.jwt.verify.publickey.location",
                        "${keycloak.url}/realms/quarkus/protocol/openid-connect/certs",
                        "mp.jwt.verify.issuer",
                        "${keycloak.url}/realms/quarkus",
                        "mp.jwt.verify.audiences",
                        "account",
                        // As with a literal location, the declared location is reviewed instead of the inline key.
                        "mp.jwt.verify.publickey",
                        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA"));
        assertThat(snapshot.jwtConfigured()).isTrue();
        assertThat(snapshot.jwtIssuerConfigured()).isTrue();
        assertThat(snapshot.jwtInlinePublicKey()).isFalse();
        assertThat(snapshot.insecureIdentityProviderUrl()).isFalse();
        assertThat(snapshot.evidence().unknownRules())
                .contains("QS-TLS-004")
                .doesNotContain("QS-AUTH-001", "QS-AUTH-004", "QS-AUTH-008", "QS-AUTH-009");
        assertThat(findings(snapshot)).doesNotContain("QS-TLS-004", "QS-AUTH-004", "QS-AUTH-009");
    }

    @Test
    void expressionOverAnApplicationValueIsStillEvaluatedBesideDevServices() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "idp.base", "http://idp.example.com",
                        "quarkus.oidc.partner.auth-server-url", "${idp.base}/realms/partner"));
        assertThat(snapshot.insecureIdentityProviderUrl()).isTrue();
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-TLS-004");
        assertThat(findings(snapshot)).contains("QS-TLS-004");
    }

    @Test
    void composedExpressionNameOverADevServicesKeyLeavesItsRuleUnknown() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "idp.ref", "keycloak.url",
                        "quarkus.oidc-client.auth-server-url", "${${idp.ref}}/realms/quarkus",
                        "quarkus.oidc-client.client-id", "backend"));
        assertThat(snapshot.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(snapshot)).doesNotContain("QS-OIDC-006");
    }

    @Test
    void expressionDefaultOverADevServicesKeyCountsOnlyWhenItsNameIsAbsent() {
        Map<String, String> provisioned = Map.of("keycloak.url", "http://localhost:32768");
        String endpoint = "${idp.url:${keycloak.url}}/realms/quarkus";
        var fallback = snapshotOverDevServices(
                provisioned,
                Map.of("quarkus.oidc-client.auth-server-url", endpoint, "quarkus.oidc-client.client-id", "backend"));
        var declared = snapshotOverDevServices(
                provisioned,
                Map.of(
                        "idp.url", "http://idp.example.com",
                        "quarkus.oidc-client.auth-server-url", endpoint,
                        "quarkus.oidc-client.client-id", "backend"));
        assertThat(fallback.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(fallback)).doesNotContain("QS-OIDC-006");
        assertThat(declared.insecureOidcClientEndpoints()).isNotEmpty();
        assertThat(findings(declared)).contains("QS-OIDC-006");
    }

    @Test
    void expressionTooLargeToFollowIsNotTakenAsIndependentOfDevServices() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc-client.auth-server-url",
                        "${keycloak.url:" + "x".repeat(9000) + "}",
                        "quarkus.oidc-client.client-id",
                        "backend"));
        assertThat(snapshot.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(snapshot)).doesNotContain("QS-OIDC-006");
    }

    @Test
    void literalInsecureTenantIsStillReportedBesideADerivedOne() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc.auth-server-url", "${keycloak.url}/realms/quarkus",
                        "quarkus.oidc.partner.auth-server-url", "http://idp.example.com/realms/partner"));
        assertThat(snapshot.insecureIdentityProviderUrl()).isTrue();
        assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-TLS-004");
        assertThat(findings(snapshot)).contains("QS-TLS-004");
    }

    @Test
    void tenantTypeOverADevServicesValueIsNotTakenAsTheServiceDefault() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768", "idp.type", "web-app"),
                Map.of(
                        "quarkus.oidc.auth-server-url", "https://idp.example.com/realms/quarkus",
                        "quarkus.oidc.application-type", "${idp.type}",
                        "quarkus.oidc.token-state-manager.encryption-required", "false"));
        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.oidcServiceTokenConsumer()).isFalse();
        assertThat(snapshot.evidence().unknownRules()).contains("QS-OIDC-001", "QS-OIDC-005");
        assertThat(findings(snapshot)).doesNotContain("QS-OIDC-001");
    }

    @Test
    void composedNameBuiltFromASecretHandlerIsNotTakenAsIndependentOfDevServices() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc-client.auth-server-url", "${${identity::keycloak.url}}/realms/quarkus",
                        "quarkus.oidc-client.client-id", "backend"),
                identityHandler());
        assertThat(snapshot.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(snapshot)).doesNotContain("QS-OIDC-006");
    }

    @Test
    void secretHandlerOutsideANameIsStillEvaluatedBesideDevServices() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc-client.auth-server-url", "http://${identity::idp.example.com}/realms/quarkus",
                        "quarkus.oidc-client.client-id", "backend"),
                identityHandler());
        assertThat(snapshot.insecureOidcClientEndpoints()).isNotEmpty();
        assertThat(findings(snapshot)).contains("QS-OIDC-006");
    }

    @Test
    void declaredExpressionThatCannotBeExpandedLeavesItsRulesUnknown() {
        var snapshot = snapshotOverDevServices(
                Map.of("keycloak.url", "http://localhost:32768"),
                Map.of(
                        "quarkus.oidc.auth-server-url", "${keycloak.url}/${idp.realm}",
                        "quarkus.oidc-client.auth-server-url", "${idp.base}/realms/quarkus",
                        "quarkus.oidc-client.client-id", "backend"));
        assertThat(snapshot.oidcConfigured()).isTrue();
        assertThat(snapshot.evidence().unknownRules()).contains("QS-TLS-004", "QS-OIDC-006");
        assertThat(findings(snapshot)).doesNotContain("QS-TLS-004", "QS-OIDC-006");
    }

    @Test
    void sessionKeyExpressionOverADevServicesValueLeavesItsRuleUnknown() {
        var derived = snapshotOverDevServices(
                Map.of("dev.session.key", "short"),
                Map.of(
                        "quarkus.http.auth.form.enabled", "true",
                        "quarkus.http.auth.session.encryption-key", "${dev.session.key}"));
        var declared = snapshotOverDevServices(
                Map.of("dev.session.key", "short"),
                Map.of(
                        "app.session.key", "short",
                        "quarkus.http.auth.form.enabled", "true",
                        "quarkus.http.auth.session.encryption-key", "${app.session.key}"));
        assertThat(derived.formSessionEncryptionKeyShort()).isFalse();
        assertThat(derived.evidence().unknownRules()).contains("QS-SESSION-004");
        assertThat(findings(derived)).doesNotContain("QS-SESSION-004");
        assertThat(declared.formSessionEncryptionKeyShort()).isTrue();
        assertThat(findings(declared)).contains("QS-SESSION-004");
    }

    @Test
    void referenceEscapesFollowSmallRyeConfig4() {
        Map<String, String> provisioned = Map.of("keycloak.url", "http://localhost:32768");
        // SmallRye Config 4 escapes only \${; $${ is a literal $ followed by a live reference.
        var reference = snapshotOverDevServices(
                provisioned, Map.of("quarkus.oidc.partner.auth-server-url", "$${keycloak.url}/realms/partner"));
        var escaped = snapshotOverDevServices(
                provisioned, Map.of("quarkus.oidc.partner.auth-server-url", "\\${keycloak.url}/realms/partner"));
        assertThat(reference.oidcConfigured()).isTrue();
        assertThat(reference.evidence().incomplete()).contains("Dev Services provisioned value");
        assertThat(escaped.oidcConfigured()).isFalse();
        assertThat(escaped.evidence().incomplete())
                .contains("unresolved or oversized configuration")
                .doesNotContain("Dev Services provisioned value");
    }

    @Test
    void expressionChainTooDeepToFollowIsNotTakenAsIndependentOfDevServices() {
        Map<String, String> provisioned = Map.of("keycloak.url", "http://localhost:32768");
        var followed = snapshotOverDevServices(provisioned, oidcClientOverChain(8));
        var tooDeep = snapshotOverDevServices(provisioned, oidcClientOverChain(9));
        assertThat(followed.insecureOidcClientEndpoints()).isNotEmpty();
        assertThat(findings(followed)).contains("QS-OIDC-006");
        assertThat(tooDeep.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(tooDeep)).doesNotContain("QS-OIDC-006");
    }

    @Test
    void expressionOverTooManyNamesIsNotTakenAsIndependentOfDevServices() {
        Map<String, String> provisioned = Map.of("keycloak.url", "http://localhost:32768");
        var followed = snapshotOverDevServices(provisioned, oidcClientOverNames(63));
        var tooBroad = snapshotOverDevServices(provisioned, oidcClientOverNames(64));
        assertThat(followed.insecureOidcClientEndpoints()).isNotEmpty();
        assertThat(findings(followed)).contains("QS-OIDC-006");
        assertThat(tooBroad.evidence().unknownRules()).contains("QS-OIDC-006");
        assertThat(findings(tooBroad)).doesNotContain("QS-OIDC-006");
    }

    // A plain-HTTP client endpoint that reaches an application value through the given number of chained names.
    private static Map<String, String> oidcClientOverChain(int links) {
        var declared = new HashMap<String, String>();
        declared.put("quarkus.oidc-client.client-id", "backend");
        declared.put("quarkus.oidc-client.auth-server-url", "${idp.link1}/realms/quarkus");
        for (int link = 1; link < links; link++) {
            declared.put("idp.link" + link, "${idp.link" + (link + 1) + "}");
        }
        declared.put("idp.link" + links, "http://idp.example.com");
        return declared;
    }

    // A plain-HTTP client endpoint composed of the given number of names, each an expression over an application value.
    private static Map<String, String> oidcClientOverNames(int names) {
        var declared = new HashMap<String, String>();
        var endpoint = new StringBuilder("http://idp.example.com/realms/");
        for (int name = 0; name < names; name++) {
            endpoint.append("${idp.part").append(name).append('}');
            declared.put("idp.part" + name, "${idp.segment}");
        }
        declared.put("idp.segment", "q");
        declared.put("quarkus.oidc-client.client-id", "backend");
        declared.put("quarkus.oidc-client.auth-server-url", endpoint.toString());
        return declared;
    }

    private static QuarkusSecuritySnapshot snapshotOverDevServices(
            Map<String, String> provisioned, Map<String, String> declared, SecretKeysHandler... handlers) {
        var devServices = new io.quarkus.devservice.runtime.config.DevServicesConfigSource();
        var application = new PropertiesConfigSource(declared, "application.properties", 250);
        try {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(provisioned);
            // Resolve profiles and expand expressions as Quarkus does, so references reach provisioned values.
            return new QuarkusSecuritySnapshotProviderImpl(new SmallRyeConfigBuilder()
                            .addDefaultInterceptors()
                            .withProfile("dev")
                            .withSources(flags(), application, devServices)
                            .withSecretKeysHandlers(handlers)
                            .build())
                    .snapshot();
        } finally {
            io.quarkus.devservice.runtime.config.DevServicesConfigSource.setConfig(Map.of());
        }
    }

    private static List<String> findings(QuarkusSecuritySnapshot snapshot) {
        return QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC()).scan().results().stream()
                .map(result -> result.id())
                .toList();
    }

    private static SecretKeysHandler identityHandler() {
        return new SecretKeysHandler() {
            @Override
            public String decode(String secret) {
                return secret;
            }

            @Override
            public String getName() {
                return "identity";
            }
        };
    }

    // Quarkus 4 deprecates DevServicesOverrideConfigSource for removal, and the provider recognizes it by name. An
    // inline mock of the class loaded by name keeps that exact runtime class without compiling against it, so its
    // removal fails only this test.
    private static ConfigSource devServicesSource(String className, Map<String, String> values)
            throws ClassNotFoundException {
        Class<? extends ConfigSource> type = Class.forName(className).asSubclass(ConfigSource.class);
        ConfigSource source = mock(type);
        assertThat(source.getClass()).isEqualTo(type);
        when(source.getName()).thenReturn(type.getSimpleName());
        when(source.getOrdinal()).thenReturn(ConfigSource.DEFAULT_ORDINAL);
        when(source.getPropertyNames()).thenReturn(values.keySet());
        when(source.getProperties()).thenReturn(values);
        when(source.getValue(anyString())).thenAnswer(invocation -> values.get(invocation.<String>getArgument(0)));
        return source;
    }

    @Test
    void explicitJaxrsScopeIsKnownAndUnsupportedScopeIsIncomplete() {
        var known = snapshot(Map.of(
                "quarkus.http.auth.permission.rest.policy",
                "permit",
                "quarkus.http.auth.permission.rest.paths",
                "/*",
                "quarkus.http.auth.permission.rest.applies-to",
                "JAXRS"));
        assertThat(known.permissions())
                .singleElement()
                .satisfies(permission -> assertThat(permission.appliesTo()).isEqualTo("jaxrs"));
        assertThat(known.evidence().incomplete()).doesNotContain("unsupported HTTP permission scope");
        var unknown = snapshot(Map.of(
                "quarkus.http.auth.permission.rest.policy",
                "permit",
                "quarkus.http.auth.permission.rest.paths",
                "/*",
                "quarkus.http.auth.permission.rest.applies-to",
                "UNSUPPORTED"));
        assertThat(unknown.evidence().incomplete()).contains("unsupported HTTP permission scope");
        assertThat(unknown.evidence().unknownRules()).contains("QS-AUTHZ-002", "QS-AUTHZ-004");
        var report = QuarkusSecurityScanner.usingSnapshot(() -> unknown, Clock.systemUTC())
                .scan();
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.results()).noneMatch(result -> result.id().equals("QS-AUTHZ-002"));
    }

    @Test
    void nonDefaultListenerPrefixesCannotProveRawEndpointCoverage() {
        for (String key : java.util.List.of("quarkus.http.root-path", "quarkus.rest.path")) {
            var prefixed = snapshot(Map.of(key, "/api"));
            assertThat(prefixed.evidence().incomplete()).contains("non-default REST listener prefix");
            assertThat(prefixed.evidence().unknownRules()).contains("QS-AUTH-001", "QS-AUTHZ-001", "QS-AUTHZ-004");
            var ordinary = snapshot(Map.of(key, "/"));
            assertThat(ordinary.evidence().incomplete()).doesNotContain("non-default REST listener prefix");
        }
    }

    @Test
    void detectsInsecureOidcClientEndpointsWhileIgnoringDisabledClientsAndRemovedTlsVerification() {
        var flagged = snapshot(Map.of(
                "quarkus.oidc-client.auth-server-url", "http://idp.internal/realms/app",
                "quarkus.oidc-client.partner.token-path", "http://partner.internal/oauth/token",
                "quarkus.oidc-client.partner.tls.verification", "none",
                "quarkus.oidc-client.disabled.auth-server-url", "http://disabled.internal/realms/app",
                "quarkus.oidc-client.disabled.client-enabled", "false"));
        assertThat(flagged.insecureOidcClientEndpoints())
                .containsExactly(
                        "quarkus.oidc-client.auth-server-url uses plain HTTP",
                        "quarkus.oidc-client.partner.token-path uses plain HTTP");
        assertThat(flagged.toString()).doesNotContain("idp.internal", "partner.internal", "disabled.internal");

        var secure = snapshot(Map.of(
                "quarkus.oidc-client.auth-server-url", "https://idp.example/realms/app",
                "quarkus.oidc-client.token-path", "/protocol/openid-connect/token"));
        assertThat(secure.insecureOidcClientEndpoints()).isEmpty();

        ConfigSource envSource = new EnvConfigSource(
                Map.of(
                        "QUARKUS_OIDC_CLIENT_AUTH_SERVER_URL", "http://env-idp.internal/realms/app",
                        "QUARKUS_OIDC_CLIENT_TLS_VERIFICATION", "none"),
                300);
        var fromEnv = snapshot(envSource);
        assertThat(fromEnv.insecureOidcClientEndpoints())
                .containsExactly("quarkus.oidc-client.auth-server-url uses plain HTTP");
    }

    @Test
    void removedOidcClientTlsVerificationDoesNotCreateAnInsecureEndpoint() {
        for (String prefix : java.util.List.of("quarkus.oidc-client", "quarkus.oidc-client.partner")) {
            for (String verification : java.util.List.of("none", "certificate-validation", "${REMOVED_TLS_VALUE}")) {
                var snapshot = snapshot(Map.of(
                        prefix + ".auth-server-url",
                        "https://identity.example/realms/app",
                        prefix + ".tls.verification",
                        verification));

                assertThat(snapshot.insecureOidcClientEndpoints()).isEmpty();
                assertThat(snapshot.evidence().unknownRules()).doesNotContain("QS-OIDC-006");
                assertThat(QuarkusSecurityScanner.usingSnapshot(() -> snapshot, Clock.systemUTC())
                                .scan()
                                .results())
                        .noneMatch(result -> result.id().equals("QS-OIDC-006"));
            }
            assertThat(snapshot(Map.of(prefix + ".tls.verification", "none")).insecureOidcClientEndpoints())
                    .isEmpty();
        }
    }

    @Test
    void detectsProdPermissionDoubleStarPathsManagementPoliciesWithoutAuthAndShortSessionEncryptionKey() {
        var flagged = snapshot(Map.of(
                "%prod.quarkus.http.auth.permission.admin.paths", "/admin/**",
                "%prod.quarkus.http.auth.permission.admin.policy", "authenticated",
                "%dev.quarkus.http.auth.permission.devonly.paths", "/dev/**",
                "quarkus.management.auth.permission.ops.paths", "/q/*",
                "quarkus.management.auth.permission.ops.policy", "admin-role",
                "quarkus.management.auth.policy.admin-role.roles-allowed", "admin",
                "quarkus.http.auth.form.enabled", "true",
                "quarkus.http.auth.session.encryption-key", "short-secret"));
        assertThat(flagged.invalidProdPermissionPaths()).containsExactly("quarkus.http.auth.permission.admin.paths");
        assertThat(flagged.ignoredManagementAuthPolicies())
                .containsExactly("quarkus.management.auth.permission.ops", "quarkus.management.auth.policy.admin-role");
        assertThat(flagged.formSessionEncryptionKeyShort()).isTrue();
        assertThat(flagged.toString()).doesNotContain("short-secret");

        var resolved = snapshot(Map.of(
                "%prod.quarkus.http.auth.permission.admin.paths", "/admin/*",
                "quarkus.management.auth.basic", "true",
                "quarkus.management.auth.permission.ops.paths", "/q/*",
                "quarkus.management.auth.permission.ops.policy", "authenticated",
                "quarkus.http.auth.form.enabled", "true",
                "quarkus.http.auth.session.encryption-key", "0123456789abcdef0123456789abcdef"));
        assertThat(resolved.invalidProdPermissionPaths()).isEmpty();
        assertThat(resolved.ignoredManagementAuthPolicies()).isEmpty();
        assertThat(resolved.formSessionEncryptionKeyShort()).isFalse();

        var prodScopedMgmt = snapshot(Map.of(
                "quarkus.management.auth.permission.ops.enabled", "false",
                "%prod.quarkus.management.auth.permission.ops.enabled", "true",
                "%prod.quarkus.management.auth.permission.ops.paths", "/q/*",
                "%prod.quarkus.management.auth.permission.ops.policy", "authenticated",
                "%prod.quarkus.management.auth.enabled", "true"));
        assertThat(prodScopedMgmt.ignoredManagementAuthPolicies()).isEmpty();
    }

    @Test
    void formAuthCsrfSeverityTracksCookieSameSiteSetting() {
        var defaultStrict = snapshot(Map.of(
                "quarkus.http.auth.form.enabled", "true",
                "bootui.internal.sec.csrf-present", "false"));
        assertThat(defaultStrict.formCookieSameSiteLax()).isFalse();
        assertThat(defaultStrict.formCookieSameSiteNone()).isFalse();
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> defaultStrict, Clock.systemUTC())
                        .scan()
                        .results())
                .filteredOn(result -> result.id().equals("QS-AUTH-003"))
                .singleElement()
                .satisfies(result -> assertThat(result.severity()).isEqualTo("LOW"));

        for (String relaxed : java.util.List.of("lax", "none")) {
            var weakened = snapshot(Map.of(
                    "quarkus.http.auth.form.enabled", "true",
                    "quarkus.http.auth.form.cookie-same-site", relaxed,
                    "bootui.internal.sec.csrf-present", "false"));
            assertThat(QuarkusSecurityScanner.usingSnapshot(() -> weakened, Clock.systemUTC())
                            .scan()
                            .results())
                    .filteredOn(result -> result.id().equals("QS-AUTH-003"))
                    .singleElement()
                    .satisfies(result -> assertThat(result.severity()).isEqualTo("MEDIUM"));
        }
    }

    @Test
    void detectsWebAppTenantsWithoutExplicitTokenEncryptionSecretWhenSymmetricClientSecretIsAbsent() {
        var jwtAndMtls = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://idp.example/realms/app",
                "quarkus.oidc.application-type", "web-app",
                "quarkus.oidc.credentials.jwt.key-file", "privateKey.pem",
                "quarkus.oidc.portal.auth-server-url", "https://idp.example/realms/portal",
                "quarkus.oidc.portal.application-type", "hybrid",
                "quarkus.oidc.portal.tls.tls-configuration-name", "mtls-client",
                "quarkus.tls.mtls-client.key-store.p12.path", "client.p12"));
        assertThat(jwtAndMtls.oidcMissingTokenEncryptionSecrets())
                .containsExactly(
                        "quarkus.oidc.portal.token-state-manager.encryption-secret absent",
                        "quarkus.oidc.token-state-manager.encryption-secret absent");
        assertThat(QuarkusSecurityScanner.usingSnapshot(() -> jwtAndMtls, Clock.systemUTC())
                        .scan()
                        .results())
                .filteredOn(result -> result.id().equals("QS-OIDC-007"))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.severity()).isEqualTo("MEDIUM");
                    assertThat(result.violationCount()).isEqualTo(2);
                });

        var withExplicitEncryptionSecret = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://idp.example/realms/app",
                "quarkus.oidc.application-type", "web-app",
                "quarkus.oidc.credentials.jwt.key-file", "privateKey.pem",
                "quarkus.oidc.token-state-manager.encryption-secret", "${OIDC_SESSION_ENCRYPTION_SECRET}"));
        assertThat(withExplicitEncryptionSecret.oidcMissingTokenEncryptionSecrets())
                .isEmpty();

        var withSymmetricClientSecret = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://idp.example/realms/app",
                "quarkus.oidc.application-type", "web-app",
                "quarkus.oidc.credentials.client-secret.provider.key", "oidc-client-secret"));
        assertThat(withSymmetricClientSecret.oidcMissingTokenEncryptionSecrets())
                .isEmpty();

        var serviceAndEncryptionDisabled = snapshot(Map.of(
                "quarkus.oidc.auth-server-url", "https://idp.example/realms/service",
                "quarkus.oidc.application-type", "service",
                "quarkus.oidc.portal.auth-server-url", "https://idp.example/realms/portal",
                "quarkus.oidc.portal.application-type", "web-app",
                "quarkus.oidc.portal.token-state-manager.encryption-required", "false"));
        assertThat(serviceAndEncryptionDisabled.oidcMissingTokenEncryptionSecrets())
                .isEmpty();
    }

    @ConfigMapping(prefix = "quarkus.http.auth")
    interface NativePermissions {
        Map<String, PolicyMappingConfig> permission();
    }

    @ConfigMapping(prefix = "quarkus.http.cors")
    interface NativeCors extends CORSConfig {}

    private static QuarkusSecuritySnapshot snapshot(Map<String, String> properties) {
        return snapshot(new PropertiesConfigSource(properties, "application.properties", 1000));
    }

    private static QuarkusSecuritySnapshot snapshot(ConfigSource... sources) {
        var config = new SmallRyeConfigBuilder()
                .withSources(sources)
                .withSources(flags())
                .build();
        return new QuarkusSecuritySnapshotProviderImpl(config).snapshot();
    }

    private static ConfigSource flags() {
        return new PropertiesConfigSource(
                Map.ofEntries(
                        Map.entry("bootui.internal.sec.security-present", "true"),
                        Map.entry("bootui.internal.sec.oidc-present", "true"),
                        Map.entry("bootui.internal.sec.oidc-client-present", "true"),
                        Map.entry("bootui.internal.sec.jwt-present", "true"),
                        Map.entry("bootui.internal.sec.jdbc-present", "true"),
                        Map.entry("bootui.internal.sec.properties-present", "true"),
                        Map.entry("bootui.internal.sec.kafka-present", "true"),
                        Map.entry("bootui.internal.sec.openapi-present", "true"),
                        Map.entry("bootui.internal.sec.health-present", "true"),
                        Map.entry("bootui.internal.sec.grpc-services", "true"),
                        Map.entry("bootui.internal.sec.endpoint-metadata", "true")),
                "application.properties",
                1);
    }
}
