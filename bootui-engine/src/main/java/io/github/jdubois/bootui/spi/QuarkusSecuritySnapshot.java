package io.github.jdubois.bootui.spi;

import java.util.List;

/**
 * Framework-neutral snapshot of a Quarkus application's effective security posture, collected by the
 * Quarkus adapter from MicroProfile config plus build-time annotation counts. Consumed by the engine
 * {@code QuarkusSecurityScanner} to evaluate the Quarkus-native ruleset (see {@code docs/QUARKUS-CHECKS.md}).
 *
 * <p>This carries only neutral values (booleans, strings, counts, and {@link QuarkusSecurityPermission}
 * records) so it never leaks an {@code io.quarkus.*} or framework type into the engine. The internal
 * {@code evidence} carrier distinguishes unsupported and failed observations; primitive fallback values
 * must never be interpreted without their rule completeness.</p>
 *
 * @param oidcConfigured whether {@code quarkus-oidc} is configured with an auth-server URL, public key, or
 *     certificate chain, either declared by the application or provisioned by Dev Services for the running
 *     dev or test profile
 * @param jwtConfigured whether SmallRye JWT verification is configured
 * @param basicAuth whether {@code quarkus.http.auth.basic} is enabled
 * @param formAuth whether {@code quarkus.http.auth.form} is enabled
 * @param mtls whether mutual-TLS client auth is requested or required
 * @param insecureRequests effective {@code quarkus.http.insecure-requests} ({@code enabled}/{@code redirect}/{@code disabled})
 * @param sslConfigured whether the main HTTP listener has an HTTPS keystore/TLS registry configured
 * @param corsEnabled whether {@code quarkus.http.cors} is enabled
 * @param corsOrigins the configured allowed origins, or {@code null} (same-origin only)
 * @param corsCredentials whether CORS allows credentials
 * @param hstsHeader whether a Strict-Transport-Security response header is configured
 * @param cspHeader whether a Content-Security-Policy response header is configured
 * @param oidcTlsVerificationNone whether OIDC TLS verification is disabled
 * @param swaggerUiAlwaysInclude whether Swagger UI is always included
 * @param openApiAlwaysInclude legacy compatibility fact; Quarkus 3.33 has no matching configuration property
 * @param csrfPresent whether the CSRF reactive extension is present
 * @param permissions configured HTTP permission policies
 * @param rolesAllowedCount number of {@code @RolesAllowed} sites in app classes
 * @param permitAllCount number of {@code @PermitAll} sites
 * @param denyAllCount number of {@code @DenyAll} sites
 * @param authenticatedCount number of {@code @Authenticated} sites
 * @param endpointCount discovered JAX-RS endpoint methods
 * @param securedEndpointCount endpoints carrying an authorization annotation
 * @param suspectedSecretKeys config keys that look like literal secrets (already masked names)
 * @param behindProxy whether proxy address forwarding is enabled; this does not prove that a proxy terminates TLS
 * @param jwtIssuerConfigured whether a JWT issuer ({@code mp.jwt.verify.issuer}) is configured
 * @param proactiveAuthDisabled whether {@code quarkus.http.auth.proactive=false}
 * @param oidcAudienceConfigured whether every service/hybrid default or named OIDC tenant validates token audience
 * @param oidcApplicationType the {@code quarkus.oidc.application-type} (service/web-app/hybrid; may be empty)
 * @param oidcCookieForceSecure whether OIDC forces the Secure flag on its session cookie
 * @param tlsTrustAll whether certificate validation is disabled on a default or named TLS registry bucket
 * @param corsMethods the configured {@code quarkus.http.cors.methods}, or {@code null}
 * @param corsHeaders the configured {@code quarkus.http.cors.headers}, or {@code null}
 * @param hstsHeaderValue the raw Strict-Transport-Security header value, or {@code null}
 * @param cspHeaderValue the raw Content-Security-Policy header value, or {@code null}
 * @param xFrameOptionsHeader whether an X-Frame-Options response header is configured
 * @param xContentTypeOptionsHeader whether an X-Content-Type-Options response header is configured
 * @param denyUnannotatedEndpoints whether {@code quarkus.security.jaxrs.deny-unannotated-endpoints=true}
 * @param managementEnabled whether the separate management interface is enabled
 * @param managementHostNonLoopback whether a literal (unresolved) {@code quarkus.management.host} or
 *     {@code %prod.quarkus.management.host} key pins a non-loopback host; read as a raw config key rather
 *     than the profile-resolved value because Quarkus's own built-in default for {@code host} is
 *     profile-dependent ({@code localhost} in dev/test, {@code 0.0.0.0} in prod) and BootUI's Quarkus
 *     advisor only ever runs in dev/test {@code LaunchMode}, so a resolved read would never observe the
 *     prod default it is trying to catch
 * @param managementHostUnpinnedForProd whether the management interface is enabled but neither a literal
 *     {@code quarkus.management.host} nor {@code %prod.quarkus.management.host} key exists at all, meaning
 *     a real prod deployment would silently fall back to Quarkus's own {@code 0.0.0.0} prod default
 * @param jwtAlgorithmUnpinnedForRemoteJwks legacy compatibility fact for retired rule QS-AUTH-006; MicroProfile
 *     JWT 2.1 defaults an absent algorithm property to RS256
 * @param jdbcClearPasswordMapperEnabled whether a JDBC principal-query uses the clear-password mapper
 * @param embeddedUsersEnabled whether {@code quarkus.security.users.embedded.enabled=true}
 * @param jwtAudiencesConfigured whether {@code mp.jwt.verify.audiences} is configured
 * @param jwtInlinePublicKey whether {@code mp.jwt.verify.publickey} selects a static trust anchor that may rotate out of band
 * @param referrerPolicyHeader whether a Referrer-Policy response header is configured
 * @param permissionsPolicyHeader whether a Permissions-Policy response header is configured
 * @param nonApplicationRootPath the effective {@code quarkus.http.non-application-root-path} (health/metrics/
 *     openapi endpoints), default relative path {@code q}
 * @param grpcReflectionEnabledInProd whether the gRPC server reflection service is enabled for the prod profile
 *     (Quarkus-specific; Spring has no first-party gRPC equivalent)
 * @param graphqlPresent whether the SmallRye GraphQL capability is present
 * @param graphqlIntrospectionEnabled whether GraphQL schema introspection is enabled (Quarkus-specific;
 *     Spring has no first-party GraphQL equivalent)
 * @param graphqlUiAlwaysInclude whether the GraphQL UI is always included, even outside dev/test
 * @param insecureMessagingChannels the specific Kafka/Reactive-Messaging channel key prefixes that configure
 *     SASL credentials without an encrypted (SASL_SSL/SSL) security protocol, evaluated independently per
 *     channel so one channel's secure protocol can't mask another channel's insecure one (Quarkus-specific;
 *     Spring has no first-party reactive-messaging equivalent); empty when none are insecure
 * @param formCookieHttpOnly whether the form-auth cookie has {@code http-only-cookie} set (Quarkus defaults
 *     this to {@code false}, unlike most frameworks)
 * @param formCookieSameSiteNone whether the form-auth cookie's {@code cookie-same-site} was weakened to {@code none}
 * @param formSessionTimeoutExcessive whether the form-auth idle {@code timeout} reaches the eight-hour review threshold
 * @param oidcHasClientSecret whether supported client-credential, provider or JWT client-auth metadata is declared
 * @param oidcPkceRequired whether {@code quarkus.oidc.authentication.pkce-required=true}
 * @param healthUiAlwaysInclude whether {@code quarkus.smallrye-health.ui.always-include=true}
 * @param insecureIdentityProviderUrl whether a configured OIDC auth-server or remote JWT key URL uses plain HTTP
 * @param oidcIssuerAny whether OIDC token issuer validation is explicitly bypassed with {@code token.issuer=any}
 * @param oidcServiceTokenConsumer whether any default or named OIDC tenant consumes service bearer tokens
 * @param embeddedUsersPlainText whether embedded users explicitly store passwords in plain text
 * @param tlsHostnameVerificationDisabled TLS registry buckets or OIDC tenants that disable hostname verification
 * @param nonApplicationRootPathMerged whether non-application endpoints are merged into the HTTP root path
 * @param quarkusAuthorizationAnnotationCount number of {@code @PermissionsAllowed}/{@code @AuthorizationPolicy}
 *     sites in application classes
 * @param defaultRolesAllowed whether a default role requirement protects otherwise-unannotated JAX-RS endpoints
 * @param legacyTlsProtocols value-free labels of HTTP SSL or TLS registry declarations enabling TLSv1, TLSv1.1, or SSLv3
 * @param oidcTokenEncryptionDisabled whether an active web-app/hybrid OIDC tenant disables Quarkus-managed session
 *     token encryption
 * @param forwardedHeadersTrustAnyProxy whether supported production declarations process forwarded headers without
 *     restricting the trusted proxy addresses
 * @param insecureOidcClientEndpoints value-free labels of active {@code quarkus.oidc-client} endpoints using plain HTTP
 *     or {@code tls.verification=none}
 * @param invalidProdPermissionPaths value-free labels of production HTTP permission path declarations ending in {@code /**}
 * @param ignoredManagementAuthPolicies value-free labels of management permission or role policies declared while
 *     {@code quarkus.management.auth.enabled} is {@code false}
 * @param formSessionEncryptionKeyShort whether {@code quarkus.http.auth.session.encryption-key} is shorter than 16
 *     characters while form authentication is enabled
 * @param formCookieSameSiteLax whether the form-auth cookie's {@code cookie-same-site} was weakened to {@code lax}
 * @param tlsTrustAllDeclarations value-free labels of default or named TLS registry buckets setting
 *     {@code trust-all=true}, noting when a named bucket is not referenced by static {@code tls-configuration-name}
 *     properties
 * @param oidcMissingTokenEncryptionSecrets value-free labels of active web-app/hybrid OIDC tenants without a shared
 *     symmetric client secret or explicit {@code token-state-manager.encryption-secret}
 * @param evidence internal completeness and direct endpoint declarations, not part of the public report DTO
 */
public record QuarkusSecuritySnapshot(
        boolean oidcConfigured,
        boolean jwtConfigured,
        boolean basicAuth,
        boolean formAuth,
        boolean mtls,
        String insecureRequests,
        boolean sslConfigured,
        boolean corsEnabled,
        String corsOrigins,
        boolean corsCredentials,
        boolean hstsHeader,
        boolean cspHeader,
        boolean oidcTlsVerificationNone,
        boolean swaggerUiAlwaysInclude,
        boolean openApiAlwaysInclude,
        boolean csrfPresent,
        List<QuarkusSecurityPermission> permissions,
        int rolesAllowedCount,
        int permitAllCount,
        int denyAllCount,
        int authenticatedCount,
        int endpointCount,
        int securedEndpointCount,
        List<String> suspectedSecretKeys,
        boolean behindProxy,
        boolean jwtIssuerConfigured,
        boolean proactiveAuthDisabled,
        boolean oidcAudienceConfigured,
        String oidcApplicationType,
        boolean oidcCookieForceSecure,
        boolean tlsTrustAll,
        String corsMethods,
        String corsHeaders,
        String hstsHeaderValue,
        String cspHeaderValue,
        boolean xFrameOptionsHeader,
        boolean xContentTypeOptionsHeader,
        boolean denyUnannotatedEndpoints,
        boolean managementEnabled,
        boolean managementHostNonLoopback,
        boolean managementHostUnpinnedForProd,
        boolean jwtAlgorithmUnpinnedForRemoteJwks,
        boolean jdbcClearPasswordMapperEnabled,
        boolean embeddedUsersEnabled,
        boolean jwtAudiencesConfigured,
        boolean jwtInlinePublicKey,
        boolean referrerPolicyHeader,
        boolean permissionsPolicyHeader,
        String nonApplicationRootPath,
        boolean grpcReflectionEnabledInProd,
        boolean graphqlPresent,
        boolean graphqlIntrospectionEnabled,
        boolean graphqlUiAlwaysInclude,
        List<String> insecureMessagingChannels,
        boolean formCookieHttpOnly,
        boolean formCookieSameSiteNone,
        boolean formSessionTimeoutExcessive,
        boolean oidcHasClientSecret,
        boolean oidcPkceRequired,
        boolean healthUiAlwaysInclude,
        boolean insecureIdentityProviderUrl,
        boolean oidcIssuerAny,
        boolean oidcServiceTokenConsumer,
        boolean embeddedUsersPlainText,
        List<String> tlsHostnameVerificationDisabled,
        boolean nonApplicationRootPathMerged,
        int quarkusAuthorizationAnnotationCount,
        boolean defaultRolesAllowed,
        List<String> legacyTlsProtocols,
        boolean oidcTokenEncryptionDisabled,
        boolean forwardedHeadersTrustAnyProxy,
        List<String> insecureOidcClientEndpoints,
        List<String> invalidProdPermissionPaths,
        List<String> ignoredManagementAuthPolicies,
        boolean formSessionEncryptionKeyShort,
        boolean formCookieSameSiteLax,
        List<String> tlsTrustAllDeclarations,
        List<String> oidcMissingTokenEncryptionSecrets,
        QuarkusSecurityEvidence evidence) {

    public static final String UNREFERENCED_TLS_BUCKET_SUFFIX =
            " (not referenced by static HTTP/OIDC/REST-client tls-configuration-name;"
                    + " may still be selected programmatically via TlsConfigurationRegistry)";

    public QuarkusSecuritySnapshot {
        evidence = evidence == null ? QuarkusSecurityEvidence.LEGACY : evidence;
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
        suspectedSecretKeys = suspectedSecretKeys == null ? List.of() : List.copyOf(suspectedSecretKeys);
        oidcApplicationType = oidcApplicationType == null ? "" : oidcApplicationType;
        nonApplicationRootPath =
                nonApplicationRootPath == null || nonApplicationRootPath.isBlank() ? "q" : nonApplicationRootPath;
        insecureMessagingChannels =
                insecureMessagingChannels == null ? List.of() : List.copyOf(insecureMessagingChannels);
        tlsHostnameVerificationDisabled =
                tlsHostnameVerificationDisabled == null ? List.of() : List.copyOf(tlsHostnameVerificationDisabled);
        legacyTlsProtocols = legacyTlsProtocols == null ? List.of() : List.copyOf(legacyTlsProtocols);
        insecureOidcClientEndpoints =
                insecureOidcClientEndpoints == null ? List.of() : List.copyOf(insecureOidcClientEndpoints);
        invalidProdPermissionPaths =
                invalidProdPermissionPaths == null ? List.of() : List.copyOf(invalidProdPermissionPaths);
        ignoredManagementAuthPolicies =
                ignoredManagementAuthPolicies == null ? List.of() : List.copyOf(ignoredManagementAuthPolicies);
        tlsTrustAllDeclarations = tlsTrustAllDeclarations == null ? List.of() : List.copyOf(tlsTrustAllDeclarations);
        oidcMissingTokenEncryptionSecrets =
                oidcMissingTokenEncryptionSecrets == null ? List.of() : List.copyOf(oidcMissingTokenEncryptionSecrets);
    }

    public static boolean isUnreferencedTlsBucketSample(String sample) {
        return sample != null && sample.endsWith(UNREFERENCED_TLS_BUCKET_SUFFIX);
    }

    public QuarkusSecuritySnapshot(
            boolean oidcConfigured,
            boolean jwtConfigured,
            boolean basicAuth,
            boolean formAuth,
            boolean mtls,
            String insecureRequests,
            boolean sslConfigured,
            boolean corsEnabled,
            String corsOrigins,
            boolean corsCredentials,
            boolean hstsHeader,
            boolean cspHeader,
            boolean oidcTlsVerificationNone,
            boolean swaggerUiAlwaysInclude,
            boolean openApiAlwaysInclude,
            boolean csrfPresent,
            List<QuarkusSecurityPermission> permissions,
            int rolesAllowedCount,
            int permitAllCount,
            int denyAllCount,
            int authenticatedCount,
            int endpointCount,
            int securedEndpointCount,
            List<String> suspectedSecretKeys,
            boolean behindProxy,
            boolean jwtIssuerConfigured,
            boolean proactiveAuthDisabled,
            boolean oidcAudienceConfigured,
            String oidcApplicationType,
            boolean oidcCookieForceSecure,
            boolean tlsTrustAll,
            String corsMethods,
            String corsHeaders,
            String hstsHeaderValue,
            String cspHeaderValue,
            boolean xFrameOptionsHeader,
            boolean xContentTypeOptionsHeader,
            boolean denyUnannotatedEndpoints,
            boolean managementEnabled,
            boolean managementHostNonLoopback,
            boolean managementHostUnpinnedForProd,
            boolean jwtAlgorithmUnpinnedForRemoteJwks,
            boolean jdbcClearPasswordMapperEnabled,
            boolean embeddedUsersEnabled,
            boolean jwtAudiencesConfigured,
            boolean jwtInlinePublicKey,
            boolean referrerPolicyHeader,
            boolean permissionsPolicyHeader,
            String nonApplicationRootPath,
            boolean grpcReflectionEnabledInProd,
            boolean graphqlPresent,
            boolean graphqlIntrospectionEnabled,
            boolean graphqlUiAlwaysInclude,
            List<String> insecureMessagingChannels,
            boolean formCookieHttpOnly,
            boolean formCookieSameSiteNone,
            boolean formSessionTimeoutExcessive,
            boolean oidcHasClientSecret,
            boolean oidcPkceRequired,
            boolean healthUiAlwaysInclude,
            boolean insecureIdentityProviderUrl,
            boolean oidcIssuerAny,
            boolean oidcServiceTokenConsumer,
            boolean embeddedUsersPlainText,
            List<String> tlsHostnameVerificationDisabled,
            boolean nonApplicationRootPathMerged,
            int quarkusAuthorizationAnnotationCount,
            boolean defaultRolesAllowed,
            List<String> legacyTlsProtocols,
            boolean oidcTokenEncryptionDisabled,
            boolean forwardedHeadersTrustAnyProxy,
            List<String> insecureOidcClientEndpoints,
            List<String> invalidProdPermissionPaths,
            List<String> ignoredManagementAuthPolicies,
            boolean formSessionEncryptionKeyShort,
            QuarkusSecurityEvidence evidence) {
        this(
                oidcConfigured,
                jwtConfigured,
                basicAuth,
                formAuth,
                mtls,
                insecureRequests,
                sslConfigured,
                corsEnabled,
                corsOrigins,
                corsCredentials,
                hstsHeader,
                cspHeader,
                oidcTlsVerificationNone,
                swaggerUiAlwaysInclude,
                openApiAlwaysInclude,
                csrfPresent,
                permissions,
                rolesAllowedCount,
                permitAllCount,
                denyAllCount,
                authenticatedCount,
                endpointCount,
                securedEndpointCount,
                suspectedSecretKeys,
                behindProxy,
                jwtIssuerConfigured,
                proactiveAuthDisabled,
                oidcAudienceConfigured,
                oidcApplicationType,
                oidcCookieForceSecure,
                tlsTrustAll,
                corsMethods,
                corsHeaders,
                hstsHeaderValue,
                cspHeaderValue,
                xFrameOptionsHeader,
                xContentTypeOptionsHeader,
                denyUnannotatedEndpoints,
                managementEnabled,
                managementHostNonLoopback,
                managementHostUnpinnedForProd,
                jwtAlgorithmUnpinnedForRemoteJwks,
                jdbcClearPasswordMapperEnabled,
                embeddedUsersEnabled,
                jwtAudiencesConfigured,
                jwtInlinePublicKey,
                referrerPolicyHeader,
                permissionsPolicyHeader,
                nonApplicationRootPath,
                grpcReflectionEnabledInProd,
                graphqlPresent,
                graphqlIntrospectionEnabled,
                graphqlUiAlwaysInclude,
                insecureMessagingChannels,
                formCookieHttpOnly,
                formCookieSameSiteNone,
                formSessionTimeoutExcessive,
                oidcHasClientSecret,
                oidcPkceRequired,
                healthUiAlwaysInclude,
                insecureIdentityProviderUrl,
                oidcIssuerAny,
                oidcServiceTokenConsumer,
                embeddedUsersPlainText,
                tlsHostnameVerificationDisabled,
                nonApplicationRootPathMerged,
                quarkusAuthorizationAnnotationCount,
                defaultRolesAllowed,
                legacyTlsProtocols,
                oidcTokenEncryptionDisabled,
                forwardedHeadersTrustAnyProxy,
                insecureOidcClientEndpoints,
                invalidProdPermissionPaths,
                ignoredManagementAuthPolicies,
                formSessionEncryptionKeyShort,
                false,
                List.of(),
                List.of(),
                evidence);
    }

    public QuarkusSecuritySnapshot(
            boolean oidcConfigured,
            boolean jwtConfigured,
            boolean basicAuth,
            boolean formAuth,
            boolean mtls,
            String insecureRequests,
            boolean sslConfigured,
            boolean corsEnabled,
            String corsOrigins,
            boolean corsCredentials,
            boolean hstsHeader,
            boolean cspHeader,
            boolean oidcTlsVerificationNone,
            boolean swaggerUiAlwaysInclude,
            boolean openApiAlwaysInclude,
            boolean csrfPresent,
            List<QuarkusSecurityPermission> permissions,
            int rolesAllowedCount,
            int permitAllCount,
            int denyAllCount,
            int authenticatedCount,
            int endpointCount,
            int securedEndpointCount,
            List<String> suspectedSecretKeys,
            boolean behindProxy,
            boolean jwtIssuerConfigured,
            boolean proactiveAuthDisabled,
            boolean oidcAudienceConfigured,
            String oidcApplicationType,
            boolean oidcCookieForceSecure,
            boolean tlsTrustAll,
            String corsMethods,
            String corsHeaders,
            String hstsHeaderValue,
            String cspHeaderValue,
            boolean xFrameOptionsHeader,
            boolean xContentTypeOptionsHeader,
            boolean denyUnannotatedEndpoints,
            boolean managementEnabled,
            boolean managementHostNonLoopback,
            boolean managementHostUnpinnedForProd,
            boolean jwtAlgorithmUnpinnedForRemoteJwks,
            boolean jdbcClearPasswordMapperEnabled,
            boolean embeddedUsersEnabled,
            boolean jwtAudiencesConfigured,
            boolean jwtInlinePublicKey,
            boolean referrerPolicyHeader,
            boolean permissionsPolicyHeader,
            String nonApplicationRootPath,
            boolean grpcReflectionEnabledInProd,
            boolean graphqlPresent,
            boolean graphqlIntrospectionEnabled,
            boolean graphqlUiAlwaysInclude,
            List<String> insecureMessagingChannels,
            boolean formCookieHttpOnly,
            boolean formCookieSameSiteNone,
            boolean formSessionTimeoutExcessive,
            boolean oidcHasClientSecret,
            boolean oidcPkceRequired,
            boolean healthUiAlwaysInclude,
            boolean insecureIdentityProviderUrl,
            boolean oidcIssuerAny,
            boolean oidcServiceTokenConsumer,
            boolean embeddedUsersPlainText,
            List<String> tlsHostnameVerificationDisabled,
            boolean nonApplicationRootPathMerged,
            int quarkusAuthorizationAnnotationCount,
            boolean defaultRolesAllowed,
            List<String> legacyTlsProtocols,
            boolean oidcTokenEncryptionDisabled,
            boolean forwardedHeadersTrustAnyProxy,
            QuarkusSecurityEvidence evidence) {
        this(
                oidcConfigured,
                jwtConfigured,
                basicAuth,
                formAuth,
                mtls,
                insecureRequests,
                sslConfigured,
                corsEnabled,
                corsOrigins,
                corsCredentials,
                hstsHeader,
                cspHeader,
                oidcTlsVerificationNone,
                swaggerUiAlwaysInclude,
                openApiAlwaysInclude,
                csrfPresent,
                permissions,
                rolesAllowedCount,
                permitAllCount,
                denyAllCount,
                authenticatedCount,
                endpointCount,
                securedEndpointCount,
                suspectedSecretKeys,
                behindProxy,
                jwtIssuerConfigured,
                proactiveAuthDisabled,
                oidcAudienceConfigured,
                oidcApplicationType,
                oidcCookieForceSecure,
                tlsTrustAll,
                corsMethods,
                corsHeaders,
                hstsHeaderValue,
                cspHeaderValue,
                xFrameOptionsHeader,
                xContentTypeOptionsHeader,
                denyUnannotatedEndpoints,
                managementEnabled,
                managementHostNonLoopback,
                managementHostUnpinnedForProd,
                jwtAlgorithmUnpinnedForRemoteJwks,
                jdbcClearPasswordMapperEnabled,
                embeddedUsersEnabled,
                jwtAudiencesConfigured,
                jwtInlinePublicKey,
                referrerPolicyHeader,
                permissionsPolicyHeader,
                nonApplicationRootPath,
                grpcReflectionEnabledInProd,
                graphqlPresent,
                graphqlIntrospectionEnabled,
                graphqlUiAlwaysInclude,
                insecureMessagingChannels,
                formCookieHttpOnly,
                formCookieSameSiteNone,
                formSessionTimeoutExcessive,
                oidcHasClientSecret,
                oidcPkceRequired,
                healthUiAlwaysInclude,
                insecureIdentityProviderUrl,
                oidcIssuerAny,
                oidcServiceTokenConsumer,
                embeddedUsersPlainText,
                tlsHostnameVerificationDisabled,
                nonApplicationRootPathMerged,
                quarkusAuthorizationAnnotationCount,
                defaultRolesAllowed,
                legacyTlsProtocols,
                oidcTokenEncryptionDisabled,
                forwardedHeadersTrustAnyProxy,
                List.of(),
                List.of(),
                List.of(),
                false,
                evidence);
    }

    public QuarkusSecuritySnapshot(
            boolean oidcConfigured,
            boolean jwtConfigured,
            boolean basicAuth,
            boolean formAuth,
            boolean mtls,
            String insecureRequests,
            boolean sslConfigured,
            boolean corsEnabled,
            String corsOrigins,
            boolean corsCredentials,
            boolean hstsHeader,
            boolean cspHeader,
            boolean oidcTlsVerificationNone,
            boolean swaggerUiAlwaysInclude,
            boolean openApiAlwaysInclude,
            boolean csrfPresent,
            List<QuarkusSecurityPermission> permissions,
            int rolesAllowedCount,
            int permitAllCount,
            int denyAllCount,
            int authenticatedCount,
            int endpointCount,
            int securedEndpointCount,
            List<String> suspectedSecretKeys,
            boolean behindProxy,
            boolean jwtIssuerConfigured,
            boolean proactiveAuthDisabled,
            boolean oidcAudienceConfigured,
            String oidcApplicationType,
            boolean oidcCookieForceSecure,
            boolean tlsTrustAll,
            String corsMethods,
            String corsHeaders,
            String hstsHeaderValue,
            String cspHeaderValue,
            boolean xFrameOptionsHeader,
            boolean xContentTypeOptionsHeader,
            boolean denyUnannotatedEndpoints,
            boolean managementEnabled,
            boolean managementHostNonLoopback,
            boolean managementHostUnpinnedForProd,
            boolean jwtAlgorithmUnpinnedForRemoteJwks,
            boolean jdbcClearPasswordMapperEnabled,
            boolean embeddedUsersEnabled,
            boolean jwtAudiencesConfigured,
            boolean jwtInlinePublicKey,
            boolean referrerPolicyHeader,
            boolean permissionsPolicyHeader,
            String nonApplicationRootPath,
            boolean grpcReflectionEnabledInProd,
            boolean graphqlPresent,
            boolean graphqlIntrospectionEnabled,
            boolean graphqlUiAlwaysInclude,
            List<String> insecureMessagingChannels,
            boolean formCookieHttpOnly,
            boolean formCookieSameSiteNone,
            boolean formSessionTimeoutExcessive,
            boolean oidcHasClientSecret,
            boolean oidcPkceRequired,
            boolean healthUiAlwaysInclude,
            boolean insecureIdentityProviderUrl,
            boolean oidcIssuerAny,
            boolean oidcServiceTokenConsumer,
            boolean embeddedUsersPlainText,
            List<String> tlsHostnameVerificationDisabled,
            boolean nonApplicationRootPathMerged,
            int quarkusAuthorizationAnnotationCount,
            boolean defaultRolesAllowed) {
        this(
                oidcConfigured,
                jwtConfigured,
                basicAuth,
                formAuth,
                mtls,
                insecureRequests,
                sslConfigured,
                corsEnabled,
                corsOrigins,
                corsCredentials,
                hstsHeader,
                cspHeader,
                oidcTlsVerificationNone,
                swaggerUiAlwaysInclude,
                openApiAlwaysInclude,
                csrfPresent,
                permissions,
                rolesAllowedCount,
                permitAllCount,
                denyAllCount,
                authenticatedCount,
                endpointCount,
                securedEndpointCount,
                suspectedSecretKeys,
                behindProxy,
                jwtIssuerConfigured,
                proactiveAuthDisabled,
                oidcAudienceConfigured,
                oidcApplicationType,
                oidcCookieForceSecure,
                tlsTrustAll,
                corsMethods,
                corsHeaders,
                hstsHeaderValue,
                cspHeaderValue,
                xFrameOptionsHeader,
                xContentTypeOptionsHeader,
                denyUnannotatedEndpoints,
                managementEnabled,
                managementHostNonLoopback,
                managementHostUnpinnedForProd,
                jwtAlgorithmUnpinnedForRemoteJwks,
                jdbcClearPasswordMapperEnabled,
                embeddedUsersEnabled,
                jwtAudiencesConfigured,
                jwtInlinePublicKey,
                referrerPolicyHeader,
                permissionsPolicyHeader,
                nonApplicationRootPath,
                grpcReflectionEnabledInProd,
                graphqlPresent,
                graphqlIntrospectionEnabled,
                graphqlUiAlwaysInclude,
                insecureMessagingChannels,
                formCookieHttpOnly,
                formCookieSameSiteNone,
                formSessionTimeoutExcessive,
                oidcHasClientSecret,
                oidcPkceRequired,
                healthUiAlwaysInclude,
                insecureIdentityProviderUrl,
                oidcIssuerAny,
                oidcServiceTokenConsumer,
                embeddedUsersPlainText,
                tlsHostnameVerificationDisabled,
                nonApplicationRootPathMerged,
                quarkusAuthorizationAnnotationCount,
                defaultRolesAllowed,
                List.of(),
                false,
                false,
                QuarkusSecurityEvidence.LEGACY);
    }

    public QuarkusSecuritySnapshot(
            boolean oidcConfigured,
            boolean jwtConfigured,
            boolean basicAuth,
            boolean formAuth,
            boolean mtls,
            String insecureRequests,
            boolean sslConfigured,
            boolean corsEnabled,
            String corsOrigins,
            boolean corsCredentials,
            boolean hstsHeader,
            boolean cspHeader,
            boolean oidcTlsVerificationNone,
            boolean swaggerUiAlwaysInclude,
            boolean openApiAlwaysInclude,
            boolean csrfPresent,
            List<QuarkusSecurityPermission> permissions,
            int rolesAllowedCount,
            int permitAllCount,
            int denyAllCount,
            int authenticatedCount,
            int endpointCount,
            int securedEndpointCount,
            List<String> suspectedSecretKeys,
            boolean behindProxy,
            boolean jwtIssuerConfigured,
            boolean proactiveAuthDisabled,
            boolean oidcAudienceConfigured,
            String oidcApplicationType,
            boolean oidcCookieForceSecure,
            boolean tlsTrustAll,
            String corsMethods,
            String corsHeaders,
            String hstsHeaderValue,
            String cspHeaderValue,
            boolean xFrameOptionsHeader,
            boolean xContentTypeOptionsHeader,
            boolean denyUnannotatedEndpoints,
            boolean managementEnabled,
            boolean managementHostNonLoopback,
            boolean managementHostUnpinnedForProd,
            boolean jwtAlgorithmUnpinnedForRemoteJwks,
            boolean jdbcClearPasswordMapperEnabled,
            boolean embeddedUsersEnabled,
            boolean jwtAudiencesConfigured,
            boolean jwtInlinePublicKey,
            boolean referrerPolicyHeader,
            boolean permissionsPolicyHeader,
            String nonApplicationRootPath,
            boolean grpcReflectionEnabledInProd,
            boolean graphqlPresent,
            boolean graphqlIntrospectionEnabled,
            boolean graphqlUiAlwaysInclude,
            List<String> insecureMessagingChannels,
            boolean formCookieHttpOnly,
            boolean formCookieSameSiteNone,
            boolean formSessionTimeoutExcessive,
            boolean oidcHasClientSecret,
            boolean oidcPkceRequired,
            boolean healthUiAlwaysInclude,
            boolean insecureIdentityProviderUrl,
            boolean oidcIssuerAny,
            boolean oidcServiceTokenConsumer) {
        this(
                oidcConfigured,
                jwtConfigured,
                basicAuth,
                formAuth,
                mtls,
                insecureRequests,
                sslConfigured,
                corsEnabled,
                corsOrigins,
                corsCredentials,
                hstsHeader,
                cspHeader,
                oidcTlsVerificationNone,
                swaggerUiAlwaysInclude,
                openApiAlwaysInclude,
                csrfPresent,
                permissions,
                rolesAllowedCount,
                permitAllCount,
                denyAllCount,
                authenticatedCount,
                endpointCount,
                securedEndpointCount,
                suspectedSecretKeys,
                behindProxy,
                jwtIssuerConfigured,
                proactiveAuthDisabled,
                oidcAudienceConfigured,
                oidcApplicationType,
                oidcCookieForceSecure,
                tlsTrustAll,
                corsMethods,
                corsHeaders,
                hstsHeaderValue,
                cspHeaderValue,
                xFrameOptionsHeader,
                xContentTypeOptionsHeader,
                denyUnannotatedEndpoints,
                managementEnabled,
                managementHostNonLoopback,
                managementHostUnpinnedForProd,
                jwtAlgorithmUnpinnedForRemoteJwks,
                jdbcClearPasswordMapperEnabled,
                embeddedUsersEnabled,
                jwtAudiencesConfigured,
                jwtInlinePublicKey,
                referrerPolicyHeader,
                permissionsPolicyHeader,
                nonApplicationRootPath,
                grpcReflectionEnabledInProd,
                graphqlPresent,
                graphqlIntrospectionEnabled,
                graphqlUiAlwaysInclude,
                insecureMessagingChannels,
                formCookieHttpOnly,
                formCookieSameSiteNone,
                formSessionTimeoutExcessive,
                oidcHasClientSecret,
                oidcPkceRequired,
                healthUiAlwaysInclude,
                insecureIdentityProviderUrl,
                oidcIssuerAny,
                oidcServiceTokenConsumer,
                false,
                List.of(),
                false,
                0,
                false);
    }

    public QuarkusSecuritySnapshot(
            boolean oidcConfigured,
            boolean jwtConfigured,
            boolean basicAuth,
            boolean formAuth,
            boolean mtls,
            String insecureRequests,
            boolean sslConfigured,
            boolean corsEnabled,
            String corsOrigins,
            boolean corsCredentials,
            boolean hstsHeader,
            boolean cspHeader,
            boolean oidcTlsVerificationNone,
            boolean swaggerUiAlwaysInclude,
            boolean openApiAlwaysInclude,
            boolean csrfPresent,
            List<QuarkusSecurityPermission> permissions,
            int rolesAllowedCount,
            int permitAllCount,
            int denyAllCount,
            int authenticatedCount,
            int endpointCount,
            int securedEndpointCount,
            List<String> suspectedSecretKeys,
            boolean behindProxy,
            boolean jwtIssuerConfigured,
            boolean proactiveAuthDisabled,
            boolean oidcAudienceConfigured,
            String oidcApplicationType,
            boolean oidcCookieForceSecure,
            boolean tlsTrustAll,
            String corsMethods,
            String corsHeaders,
            String hstsHeaderValue,
            String cspHeaderValue,
            boolean xFrameOptionsHeader,
            boolean xContentTypeOptionsHeader,
            boolean denyUnannotatedEndpoints,
            boolean managementEnabled,
            boolean managementHostNonLoopback,
            boolean managementHostUnpinnedForProd,
            boolean jwtAlgorithmUnpinnedForRemoteJwks,
            boolean jdbcClearPasswordMapperEnabled,
            boolean embeddedUsersEnabled,
            boolean jwtAudiencesConfigured,
            boolean jwtInlinePublicKey,
            boolean referrerPolicyHeader,
            boolean permissionsPolicyHeader,
            String nonApplicationRootPath,
            boolean grpcReflectionEnabledInProd,
            boolean graphqlPresent,
            boolean graphqlIntrospectionEnabled,
            boolean graphqlUiAlwaysInclude,
            List<String> insecureMessagingChannels,
            boolean formCookieHttpOnly,
            boolean formCookieSameSiteNone,
            boolean formSessionTimeoutExcessive,
            boolean oidcHasClientSecret,
            boolean oidcPkceRequired,
            boolean healthUiAlwaysInclude) {
        this(
                oidcConfigured,
                jwtConfigured,
                basicAuth,
                formAuth,
                mtls,
                insecureRequests,
                sslConfigured,
                corsEnabled,
                corsOrigins,
                corsCredentials,
                hstsHeader,
                cspHeader,
                oidcTlsVerificationNone,
                swaggerUiAlwaysInclude,
                openApiAlwaysInclude,
                csrfPresent,
                permissions,
                rolesAllowedCount,
                permitAllCount,
                denyAllCount,
                authenticatedCount,
                endpointCount,
                securedEndpointCount,
                suspectedSecretKeys,
                behindProxy,
                jwtIssuerConfigured,
                proactiveAuthDisabled,
                oidcAudienceConfigured,
                oidcApplicationType,
                oidcCookieForceSecure,
                tlsTrustAll,
                corsMethods,
                corsHeaders,
                hstsHeaderValue,
                cspHeaderValue,
                xFrameOptionsHeader,
                xContentTypeOptionsHeader,
                denyUnannotatedEndpoints,
                managementEnabled,
                managementHostNonLoopback,
                managementHostUnpinnedForProd,
                jwtAlgorithmUnpinnedForRemoteJwks,
                jdbcClearPasswordMapperEnabled,
                embeddedUsersEnabled,
                jwtAudiencesConfigured,
                jwtInlinePublicKey,
                referrerPolicyHeader,
                permissionsPolicyHeader,
                nonApplicationRootPath,
                grpcReflectionEnabledInProd,
                graphqlPresent,
                graphqlIntrospectionEnabled,
                graphqlUiAlwaysInclude,
                insecureMessagingChannels,
                formCookieHttpOnly,
                formCookieSameSiteNone,
                formSessionTimeoutExcessive,
                oidcHasClientSecret,
                oidcPkceRequired,
                healthUiAlwaysInclude,
                false,
                false,
                oidcConfigured
                        && (oidcApplicationType == null
                                || oidcApplicationType.isBlank()
                                || "service".equalsIgnoreCase(oidcApplicationType)
                                || "hybrid".equalsIgnoreCase(oidcApplicationType)));
    }

    public boolean anyAuthMechanism() {
        return oidcConfigured || jwtConfigured || basicAuth || formAuth || mtls;
    }

    public int protectiveAnnotationCount() {
        return rolesAllowedCount + denyAllCount + authenticatedCount + quarkusAuthorizationAnnotationCount;
    }
}
