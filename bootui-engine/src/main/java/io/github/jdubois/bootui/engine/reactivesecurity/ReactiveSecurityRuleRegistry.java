package io.github.jdubois.bootui.engine.reactivesecurity;

import java.util.List;

final class ReactiveSecurityRuleRegistry {

    static final int RULE_COUNT = 39;

    private static final List<ReactiveSecurityRule> ACTIVE_RULES = List.of(
            // Authentication
            new ReactiveNoOpPasswordEncoderRule(),
            new ReactiveWeakPasswordEncoderRule(),
            new ReactiveWeakBcryptStrengthRule(),
            new ReactiveDefaultInMemoryUserRule(),
            new ReactiveGeneratedUserInProductionRule(),
            // Authorization
            new ReactiveAuthorizationFilterRule(),
            // AUTHZ-002 and AUTHZ-003 remain reserved: duplicate missing-filter evidence.
            new ReactiveCatchAllOrderRule(),
            new ReactiveAuthorizationRuleShadowedRule(),
            // CSRF
            new ReactiveCsrfDisabledLoginRule(),
            new ReactiveBasicCsrfRule(),
            // CORS
            new ReactiveCorsWildcardOriginRule(),
            new ReactiveCorsWildcardWithCredentialsRule(),
            new ReactiveBroadCorsOriginPatternRule(),
            // Transport & security headers
            new ReactiveHstsHeaderRule(),
            new ReactiveFrameOptionsRule(),
            new ReactiveContentTypeOptionsRule(),
            new ReactiveContentSecurityPolicyRule(),
            new ReactiveHeadersDisabledRule(),
            new ReactiveWeakHstsPolicyRule(),
            new ReactiveWeakContentSecurityPolicyRule(),
            // Method security
            new ReactiveMethodSecurityAnnotationsIgnoredRule(),
            // Actuator exposure
            new ReactiveActuatorWildcardExposureRule(),
            new ReactiveActuatorSensitiveExposureRule(),
            new ReactiveActuatorAuthorizationReviewRule(),
            new ReactiveManagementPortIsolationRule(),
            new ReactiveActuatorShowValuesRule(),
            // OAuth2 / JWT
            new ReactiveJwtStaticKeyRule(),
            new ReactiveInsecureJwtMetadataUrlRule(),
            new ReactiveInsecureOpaqueTokenIntrospectionUrlRule(),
            new ReactiveInsecureOAuth2ClientEndpointRule(),
            new ReactiveJwtAudienceValidationRule(),
            // Configuration hygiene
            new ReactiveHttpsEnforcementRule(),
            new ReactiveHardcodedSecretPropertyRule(),
            new ReactiveSecurityDebugLoggingProductionRule(),
            new ReactiveForwardedHeadersProxyTrustRule(),
            // Session management
            new ReactiveMixedBearerAndLoginRule(),
            new ReactiveSessionCookieSecureRule(),
            new ReactiveSessionCookieHttpOnlyRule(),
            new ReactiveSessionCookieSameSiteRule());

    private ReactiveSecurityRuleRegistry() {}

    static List<ReactiveSecurityRule> activeRules() {
        return ACTIVE_RULES;
    }
}
