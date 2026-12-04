package io.github.jdubois.bootui.autoconfigure.security;

import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.CorsConfigModel;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.FilterChainModel;
import io.github.jdubois.bootui.autoconfigure.security.SecurityModel.PasswordEncoderModel;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class SecurityRules {

    static final Set<String> RETIRED_RULE_IDS = SecurityRuleRegistry.RETIRED_RULE_IDS;
    static final Set<String> RETIRED_RULES = RETIRED_RULE_IDS;

    private SecurityRules() {}
}

abstract class AbstractSecurityRule implements SecurityRule {

    private final SecurityRuleDefinition definition;

    AbstractSecurityRule(SecurityRuleDefinition definition) {
        this.definition = definition;
    }

    @Override
    public final SecurityRuleDefinition definition() {
        return definition;
    }

    abstract SecurityRuleResultDto evaluateRule(SecurityContext context);

    @Override
    public final SecurityRuleResultDto evaluate(SecurityContext context) {
        context.evidence().evaluation().begin();
        SecurityRuleResultDto result = evaluateObserved(context);
        context.evidence().evaluation().finish(result);
        return result;
    }

    private SecurityRuleResultDto evaluateObserved(SecurityContext context) {
        try {
            if (definition.category() == SecurityCategory.ACTUATOR
                    && !context.actuator().errors().isEmpty()) {
                return SecurityRuleSupport.error(definition, "Invalid or conflicting Actuator configuration.");
            }
            if (definition.category() == SecurityCategory.ACTUATOR
                    && !context.required(context.actuator().complete())) {
                return skipped("Actuator configuration selection exceeded supported observation limits.");
            }
            SecurityRuleResultDto result = evaluateRule(context);
            if (definition.category() == SecurityCategory.ACTUATOR) {
                context.required(context.evidence().operationsKnown());
            }
            boolean headersKnown = definition.category() != SecurityCategory.HEADERS
                    || context.required(context.chains().stream()
                            .allMatch(chain -> chain.details().headersKnown()));
            if (SecurityRuleSupport.PASS.equals(result.status()) && !headersKnown) {
                return skipped("Custom, conditional or multiple header writers leave delivered policy unknown.");
            }
            // Property, method, provider and header-writer observations are not invalidated by an
            // unrelated custom filter. Chain-dependent absence still needs a supported chain inventory.
            boolean chainsSupported = !context.evidence().evaluation().hasApplicableTargets()
                    || Set.of("SEC-SESSION-002", "SEC-SESSION-003", "SEC-SESSION-004")
                            .contains(definition.id())
                    || switch (definition.category()) {
                        case AUTHORIZATION, CSRF, SESSION ->
                            context.required(context.chains().stream()
                                    .allMatch(chain -> chain.details().chainSupported()));
                        default -> true;
                    };
            if (SecurityRuleSupport.PASS.equals(result.status()) && !chainsSupported) {
                return skipped("Some ordered chains are unsupported; absence cannot be established.");
            }
            return result;
        } catch (SecurityRuleSupport.IncompleteObservationException
                | SecurityActuatorObservation.ObservationLimitException ex) {
            return skipped("Supported observation limits or provenance prevent a complete conclusion.");
        } catch (RuntimeException | LinkageError ex) {
            return SecurityRuleSupport.error(definition, "Rule could not be evaluated: framework metadata failure.");
        }
    }

    SecurityRuleResultDto pass() {
        return SecurityRuleSupport.pass(definition);
    }

    SecurityRuleResultDto skipped(String reason) {
        return SecurityRuleSupport.skipped(definition, reason);
    }

    SecurityRuleResultDto violation(SecurityContext context, List<String> details) {
        return details.isEmpty()
                ? pass()
                : SecurityRuleSupport.violation(definition, null, details, context.violationCollector());
    }

    SecurityRuleResultDto violation(SecurityContext context, String severityOverride, List<String> details) {
        return details.isEmpty()
                ? pass()
                : SecurityRuleSupport.violation(definition, severityOverride, details, context.violationCollector());
    }

    SecurityRuleResultDto encoderViolation(SecurityContext context, List<String> details) {
        boolean known = context.required(
                !(context.hasFormOrBasicChain() && context.passwordEncoders().isEmpty())
                        && context.passwordEncoderTypes().stream().noneMatch(type -> type.startsWith("Unknown")));
        if (details.isEmpty() && !known) {
            return skipped("Active provider encoder metadata is unavailable; unrelated beans are not evidence.");
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// Authentication & passwords
// ---------------------------------------------------------------------------

final class NoOpPasswordEncoderRule extends AbstractSecurityRule {

    NoOpPasswordEncoderRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-001",
                "Password encoder must not store credentials in plain text",
                SecurityCategory.AUTHENTICATION,
                "CRITICAL",
                "Detects a supported active DAO provider selecting NoOpPasswordEncoder for new password encoding.",
                "Use a delegating encoder (PasswordEncoderFactories.createDelegatingPasswordEncoder()) backed by bcrypt, Argon2, or PBKDF2.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (String type : context.targets(context.passwordEncoderTypes())) {
            if (type.contains("NoOpPasswordEncoder")) {
                details.add("An active DAO provider selects " + type + " for encoding without hashing.");
            }
        }
        return encoderViolation(context, details);
    }
}

final class WeakPasswordEncoderRule extends AbstractSecurityRule {

    private static final List<String> WEAK = List.of(
            "StandardPasswordEncoder",
            "MessageDigestPasswordEncoder",
            "Md4PasswordEncoder",
            "Md5",
            "ShaPasswordEncoder",
            "LdapShaPasswordEncoder");

    WeakPasswordEncoderRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-002",
                "Password encoder should not use a weak or legacy algorithm",
                SecurityCategory.AUTHENTICATION,
                "HIGH",
                "Detects a supported active provider selecting a legacy encoder for new hashes. A delegating encoder's legacy matching map is not penalized.",
                "Migrate to bcrypt, Argon2, or PBKDF2 via a DelegatingPasswordEncoder so hashes upgrade over time.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (String type : context.targets(context.passwordEncoderTypes())) {
            if (type.contains("NoOpPasswordEncoder")) {
                continue;
            }
            for (String weak : WEAK) {
                if (type.contains(weak)) {
                    details.add("An active DAO provider selects " + type + " for weak/legacy hashing.");
                    break;
                }
            }
        }
        return encoderViolation(context, details);
    }
}

final class DefaultInMemoryUserRule extends AbstractSecurityRule {

    DefaultInMemoryUserRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-004",
                "Review the Boot property-backed default account",
                SecurityCategory.AUTHENTICATION,
                "MEDIUM",
                "Detects an active Boot-created account with an explicitly configured password.",
                "Replace the single property-based user with a real UserDetailsService or identity provider for anything beyond local demos.",
                "https://docs.spring.io/spring-boot/reference/web/spring-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        String password = context.firstProperty("spring.security.user.password");
        if (!context.applies(context.generatedUserDetailsManagerPresent()) || password == null) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "spring.security.user.* defines a static in-memory account; not suitable for shared or production use."));
    }
}

final class WeakBcryptStrengthRule extends AbstractSecurityRule {

    private static final int RECOMMENDED_MINIMUM_STRENGTH = 10;

    WeakBcryptStrengthRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-006",
                "BCrypt password encoder should use an adequate work factor",
                SecurityCategory.AUTHENTICATION,
                "LOW",
                "Detects a supported active provider selecting bcrypt with a readable strength below the framework default of 10. Unknown encoder or cost metadata remains incomplete.",
                "Use a BCrypt strength of at least 10 (the default) so password hashing stays computationally expensive; raise it as hardware improves, or migrate to Argon2/PBKDF2.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (PasswordEncoderModel encoder : context.passwordEncoders()) {
            Integer strength = encoder.bcryptStrength();
            if (context.applies(strength != null) && strength >= 0 && strength < RECOMMENDED_MINIMUM_STRENGTH) {
                details.add("PasswordEncoder bean " + encoder.type() + " uses BCrypt strength " + strength
                        + ", below the recommended minimum of " + RECOMMENDED_MINIMUM_STRENGTH + ".");
            }
        }
        return encoderViolation(context, details);
    }
}

final class BasicAuthWithoutTlsRule extends AbstractSecurityRule {

    BasicAuthWithoutTlsRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-007",
                "HTTP Basic authentication should run only over HTTPS",
                SecurityCategory.AUTHENTICATION,
                "HIGH",
                "Reviews Basic authentication in production without observed direct TLS or a supported unconditional redirect on that chain. Forwarded headers do not establish TLS enforcement.",
                "Require HTTPS at the server or trusted edge for Basic authentication. Verify edge TLS separately; forwarding configuration alone is not transport protection.",
                "https://docs.spring.io/spring-security/reference/servlet/authentication/passwords/basic.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.hasFilter("BasicAuthenticationFilter")) && !context.isTlsConfiguredFor(chain)) {
                details.add(
                        chain.describe()
                                + " uses Basic without observed direct TLS/chain-local redirect; verify upstream transport enforcement.");
            }
        }
        return violation(context, details);
    }
}

final class FormLoginWithoutTlsRule extends AbstractSecurityRule {

    FormLoginWithoutTlsRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-AUTH-010",
                        "Form login should run only over HTTPS",
                        SecurityCategory.AUTHENTICATION,
                        "HIGH",
                        "Reviews production form login without observed direct TLS or a supported unconditional redirect on that chain. Upstream TLS is outside the observation.",
                        "Enforce HTTPS at the server or trusted edge; verify proxy TLS independently from forwarded-header handling.",
                        "https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#transmit-passwords-only-over-tls-or-other-strong-transport"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.hasFilter("UsernamePasswordAuthenticationFilter"))
                    && !context.isTlsConfiguredFor(chain)) {
                details.add(
                        chain.describe()
                                + " accepts form credentials without observed direct TLS/chain-local redirect; verify upstream enforcement.");
            }
        }
        return violation(context, details);
    }
}

final class UsernameEnumerationRiskRule extends AbstractSecurityRule {

    UsernameEnumerationRiskRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-AUTH-008",
                        "hideUserNotFoundExceptions should stay enabled",
                        SecurityCategory.AUTHENTICATION,
                        "MEDIUM",
                        "Detects an active supported DAO provider retaining distinct internal unknown-user exceptions. Response handlers and externally visible errors are not observed.",
                        "Prefer the default hideUserNotFoundExceptions=true and verify that failure handlers do not disclose account existence.",
                        "https://docs.spring.io/spring-security/reference/servlet/authentication/passwords/dao-authentication-provider.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        context.applies(context.hasFormOrBasicChain());
        if (context.hideUserNotFoundExceptionsDisabled()) {
            return violation(
                    context,
                    List.of(
                            "An active provider sets hideUserNotFoundExceptions=false; review externally visible failure handling."));
        }
        return pass();
    }
}

final class GeneratedUserInProductionRule extends AbstractSecurityRule {

    GeneratedUserInProductionRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTH-009",
                "Do not run production on Spring Boot's auto-generated default user",
                SecurityCategory.AUTHENTICATION,
                "HIGH",
                "Detects Spring Boot's auto-configured InMemoryUserDetailsManager (created only when no"
                        + " replacement authentication service is configured) attached to a supported active provider"
                        + " with no explicit user password in production. A username-only override still leaves"
                        + " the generated password. This is separate from the explicitly configured password review.",
                "Register a real UserDetailsService, AuthenticationProvider, or external identity provider before"
                        + " running in production; do not rely on the console-logged generated password.",
                "https://docs.spring.io/spring-boot/reference/web/spring-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(context.generatedUserDetailsManagerPresent() && context.isProductionProfileActive())) {
            return pass();
        }
        if (context.firstProperty("spring.security.user.password") != null) {
            // spring.security.user.* is set, so SEC-AUTH-004 already covers this (explicit, non-generated
            // credentials); avoid double-reporting the same static-account risk under two rule ids.
            return pass();
        }
        return violation(
                context,
                List.of(
                        "Spring Boot's auto-generated default user/password (InMemoryUserDetailsManager) is active while a"
                                + " production profile is running, with no explicit spring.security.user.password."));
    }
}

// ---------------------------------------------------------------------------
// Authorization
// ---------------------------------------------------------------------------

final class MissingAuthorizationFilterRule extends AbstractSecurityRule {

    MissingAuthorizationFilterRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTHZ-001",
                "Every filter chain should enforce authorization",
                SecurityCategory.AUTHORIZATION,
                "HIGH",
                "Detects a known nonempty chain without the standard HTTP authorization filter. Proven supported filterless chains are reviewed by SEC-AUTHZ-006 instead. MEDIUM requires known inspected bean method-family metadata, at least one observed used family and matching activation for all used families; it is a coverage review, not proof of endpoint protection.",
                "Add authorizeHttpRequests(...) with at least anyRequest().authenticated() (or an explicit denyAll). If relying on method security, review annotation, proxy and invocation coverage; HTTP authorization is still absent.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean unknown = false;
        for (FilterChainModel chain : context.chains()) {
            if (chain.isKnownFilterless()) {
                continue;
            }
            if (chain.hasAuthorizationFilter()) {
                context.applies(true);
            } else if (context.applies(chain.details().filtersKnown())) {
                details.add(chain.describe() + " installs no authorization filter.");
            } else {
                context.applies(true);
                unknown = true;
            }
        }
        context.required(!unknown);
        if (details.isEmpty() && unknown) {
            return skipped("Some ordered chains are unsupported; absence cannot be established.");
        }
        return violation(
                context, context.allUsedMethodSecurityFamiliesEnabled() ? SecurityRuleSupport.MEDIUM : null, details);
    }
}

final class PermitAllCatchAllRule extends AbstractSecurityRule {

    PermitAllCatchAllRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTHZ-002",
                "Avoid blanket permitAll authorization",
                SecurityCategory.AUTHORIZATION,
                "HIGH",
                "Detects a structurally supported unconditional grant in a chain that also configures authentication. MEDIUM requires known inspected bean method-family metadata, at least one observed used family and matching activation for all used families; it is a coverage review, not proof of endpoint protection.",
                "Restrict sensitive paths and finish with anyRequest().authenticated(); keep permitAll only for genuinely public endpoints. If relying on method security, review annotation, proxy and invocation coverage; HTTP authorization still grants broadly.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            boolean authenticated = context.applies(chain.hasRealAuthenticationFilter());
            if (authenticated) {
                context.required(!chain.hasAuthorizationFilter() || chain.permitsAllAnonymous() != null);
            }
            if (Boolean.TRUE.equals(chain.permitsAllAnonymous()) && authenticated) {
                details.add(chain.describe()
                        + " grants all requests in its scope even though it configures authentication.");
            }
        }
        return violation(
                context, context.allUsedMethodSecurityFamiliesEnabled() ? SecurityRuleSupport.MEDIUM : null, details);
    }
}

final class EffectivelyDisabledSecurityRule extends AbstractSecurityRule {

    EffectivelyDisabledSecurityRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTHZ-003",
                "Application security should not be effectively disabled",
                SecurityCategory.AUTHORIZATION,
                "HIGH",
                "Detects a fully known chain inventory granting requests unconditionally with a catch-all scope and no authentication mechanism.",
                "Define authorization rules that require authentication for non-public endpoints instead of leaving the app fully open.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<FilterChainModel> chains = context.targets(context.chains());
        if (chains.isEmpty()) {
            return pass();
        }
        boolean allChainsSupported =
                chains.stream().allMatch(chain -> chain.details().chainSupported());
        boolean anyRestricted = chains.stream().anyMatch(chain -> Boolean.FALSE.equals(chain.permitsAllAnonymous()));
        boolean anyAuthentication = chains.stream().anyMatch(FilterChainModel::hasRealAuthenticationFilter);
        if (allChainsSupported && (anyRestricted || anyAuthentication)) {
            return pass();
        }
        if (chains.stream()
                .anyMatch(chain ->
                        chain.permitsAllAnonymous() == null || !chain.details().filtersKnown())) {
            context.required(false);
            return skipped("Complete structural authorization coverage is unavailable.");
        }
        boolean allOpen = chains.stream().allMatch(chain -> Boolean.TRUE.equals(chain.permitsAllAnonymous()));
        if (allOpen && !anyAuthentication && chains.stream().anyMatch(FilterChainModel::matchesAnyRequest)) {
            return violation(
                    context,
                    List.of(
                            "All " + chains.size()
                                    + " security filter chains permit every request anonymously with no authentication mechanism."));
        }
        return pass();
    }
}

final class CatchAllChainOrderingRule extends AbstractSecurityRule {

    CatchAllChainOrderingRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-AUTHZ-004",
                        "Catch-all filter chains should be ordered last",
                        SecurityCategory.AUTHORIZATION,
                        "INFO",
                        "Detects a chain that matches any request placed before more specific chains, which then never run.",
                        "Give earlier chains an explicit securityMatcher and keep the catch-all (any request) chain last by @Order.",
                        "https://docs.spring.io/spring-security/reference/servlet/configuration/java.html#_multiple_httpsecurity_instances"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<FilterChainModel> chains = context.chains();
        if (!context.applies(chains.size() >= 2)) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        for (int i = 0; i < chains.size() - 1; i++) {
            FilterChainModel chain = chains.get(i);
            context.required(chain.details().unconditional()
                    || (chain.details().matcher() != null
                            && chain.details().matcher().complete()));
            if (chain.matchesAnyRequest()) {
                details.add(chain.describe()
                        + " matches any request but is not the last chain; later chains are unreachable.");
            }
        }
        return violation(context, details);
    }
}

final class AuthorizationRuleShadowedRule extends AbstractSecurityRule {

    AuthorizationRuleShadowedRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTHZ-005",
                "Broader authorizeHttpRequests matchers should not shadow narrower ones",
                SecurityCategory.AUTHORIZATION,
                "INFO",
                "Reviews an unconditional, method-agnostic matcher preceding later authorization mappings. This is INFO unless a supported constant grant shadows a later constant denial; custom effects remain unknown.",
                "Register narrower matchers (e.g. requestMatchers(\"/admin/**\").hasRole(\"ADMIN\")) before the broader catch-all, or replace the catch-all with anyRequest() so later requestMatchers additions are rejected at startup instead of silently ignored.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean permissiveShadow = false;
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.hasAuthorizationFilter())) {
                context.required(chain.authorizationRuleShadowed() != null);
            }
            if (Boolean.TRUE.equals(chain.authorizationRuleShadowed())) {
                String decision = "an unknown decision";
                var mappings = chain.details().mappings();
                for (int index = 0; index < mappings.size() - 1; index++) {
                    var mapping = mappings.get(index);
                    if (!mapping.matcher().unconditional()) continue;
                    decision = switch (mapping.state()) {
                        case PERMIT_ALL -> "an unconditional grant";
                        case DENY_ALL -> "an unconditional denial";
                        case RESTRICTED_NON_ANONYMOUS -> "an authenticated or authority restriction";
                        case UNKNOWN -> decision;
                    };
                    permissiveShadow |= mapping.state() == SecurityModel.GrantState.PERMIT_ALL
                            && mappings.subList(index + 1, mappings.size()).stream()
                                    .anyMatch(later -> Boolean.FALSE.equals(later.grant()));
                    break;
                }
                details.add(chain.describe() + " has an earlier catch-all with " + decision
                        + "; later authorization mappings are unreachable.");
            }
        }
        if (details.isEmpty()
                && context.chains().stream().anyMatch(FilterChainModel::hasAuthorizationFilter)
                && context.chains().stream().noneMatch(chain -> chain.authorizationRuleShadowed() != null)) {
            return skipped("Authorization matcher order could not be inspected for any filter chain.");
        }
        return violation(context, permissiveShadow ? SecurityRuleSupport.HIGH : SecurityRuleSupport.INFO, details);
    }
}

final class IgnoredSecurityPatternsRule extends AbstractSecurityRule {

    IgnoredSecurityPatternsRule() {
        super(new SecurityRuleDefinition(
                "SEC-AUTHZ-006",
                "Prefer permitAll within a security chain to ignoring requests",
                SecurityCategory.AUTHORIZATION,
                "LOW",
                "Reports one inventory-level finding for supported filterless chains, including web.ignoring patterns. A structurally proven unconditional ignored matcher raises severity to HIGH; unknown scope remains incomplete.",
                "Prefer requestMatchers(...).permitAll() inside a real security chain so public requests retain its security headers and other applicable protections. Do not ignore every request.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> ignored = new ArrayList<>();
        List<String> unconditionalScopes = new ArrayList<>();
        boolean unknown = false;
        boolean unconditional = false;
        for (FilterChainModel chain : context.targets(context.chains())) {
            if (chain.details().chainSupported() && !chain.filterNames().isEmpty()) {
                continue;
            }
            if (!context.required(chain.isKnownFilterless())) {
                unknown = true;
                continue;
            }
            var matcher = chain.details().matcher();
            context.required(matcher != null && matcher.complete());
            if (matcher != null && matcher.unconditional()) {
                unconditional = true;
                unconditionalScopes.add(chain.describe());
            } else {
                ignored.add(chain.describe());
            }
        }
        ignored.addAll(0, unconditionalScopes);
        if (ignored.isEmpty()) {
            return unknown
                    ? skipped("Some filter inventories are unsupported; ignored requests cannot be excluded.")
                    : pass();
        }
        return violation(
                context,
                unconditional ? SecurityRuleSupport.HIGH : null,
                List.of("Requests bypass the security filter chain: " + String.join("; ", ignored) + "."));
    }
}

// ---------------------------------------------------------------------------
// CSRF
// ---------------------------------------------------------------------------

final class CsrfDisabledStatefulRule extends AbstractSecurityRule {

    CsrfDisabledStatefulRule() {
        super(new SecurityRuleDefinition(
                "SEC-CSRF-001",
                "CSRF protection should stay on for browser-automatic credentials",
                SecurityCategory.CSRF,
                "HIGH",
                "Detects interactive login or remember-me credentials without a CsrfFilter, independently of session persistence.",
                "Keep CSRF enabled for automatically submitted browser credentials; header-bearer-only APIs have different applicability.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.browserCredentials())) {
                context.required(chain.details().csrfKnown());
                if (!chain.hasFilter("CsrfFilter")) {
                    details.add(
                            chain.describe() + " configures browser credentials but does not install a CsrfFilter.");
                }
            }
        }
        return violation(context, details);
    }
}

final class CsrfGloballyDisabledRule extends AbstractSecurityRule {

    CsrfGloballyDisabledRule() {
        super(new SecurityRuleDefinition(
                "SEC-CSRF-002",
                "CSRF protection should stay on for HTTP Basic authentication",
                SecurityCategory.CSRF,
                "MEDIUM",
                "Detects an HTTP Basic chain with no CsrfFilter. Basic authentication is stateless, but browsers automatically resend its credentials, so state-changing requests remain vulnerable to CSRF.",
                "Keep CSRF protection enabled for browser-reachable HTTP Basic endpoints, or use bearer credentials that browsers do not attach automatically.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(!chain.browserCredentials() && chain.hasFilter("BasicAuthenticationFilter"))) {
                context.required(chain.details().csrfKnown());
                if (!chain.hasFilter("CsrfFilter")) {
                    details.add(chain.describe()
                            + " disables CSRF for HTTP Basic; browsers automatically resend Basic credentials.");
                }
            }
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// Session management
// ---------------------------------------------------------------------------

final class SessionFixationRule extends AbstractSecurityRule {

    SessionFixationRule() {
        super(new SecurityRuleDefinition(
                "SEC-SESSION-001",
                "Session fixation protection should be enabled",
                SecurityCategory.SESSION,
                "HIGH",
                "Detects recognized login-filter or session-management strategies skipping fixation protection, including Spring Security 7.1 passkey login, whose webAuthn() configurer applies no session-authentication strategy.",
                "Use the default changeSessionId (or migrateSession) strategy instead of none(). For webAuthn(), register an ObjectPostProcessor<WebAuthnAuthenticationFilter> that sets a composite SessionAuthenticationStrategy (ChangeSessionIdAuthenticationStrategy plus CsrfAuthenticationStrategy, and any configured concurrency control).",
                "https://docs.spring.io/spring-security/reference/servlet/authentication/session-management.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean determinable = false;
        boolean applicable = false;
        for (FilterChainModel chain : context.chains()) {
            boolean target = context.applies(chain.browserCredentials() || chain.hasFilter("SessionManagementFilter"));
            applicable |= target;
            if (target) context.required(chain.sessionFixationDisabled() != null);
            if (chain.sessionFixationDisabled() != null) {
                determinable = true;
                if (Boolean.TRUE.equals(chain.sessionFixationDisabled())) {
                    details.add(
                            chain.details().passkeySessionStrategyMissing()
                                    ? chain.describe()
                                            + " uses session-backed passkey (webAuthn()) login, whose Spring Security 7.1 configurer applies no session-authentication strategy; the session id and CSRF token are not rotated at login."
                                    : chain.describe()
                                            + " disables session-fixation protection (sessionFixation().none()).");
                }
            }
        }
        if (!details.isEmpty()) {
            return violation(context, details);
        }
        return determinable || !applicable ? pass() : skipped("Session-fixation strategy could not be introspected.");
    }
}

final class SessionCookieSecureRule extends AbstractSecurityRule {

    SessionCookieSecureRule() {
        super(new SecurityRuleDefinition(
                "SEC-SESSION-002",
                "Session cookie should set the Secure flag",
                SecurityCategory.SESSION,
                "MEDIUM",
                "Reviews production session-using chains without direct TLS or chain redirects whose session cookie is not forced Secure, and flags explicit server.servlet.session.cookie.secure=false at LOW outside production. Containers mark cookies issued over HTTPS requests Secure regardless of this property.",
                "Set server.servlet.session.cookie.secure=true when TLS terminates before the application, and avoid setting secure=false.",
                "https://docs.spring.io/spring-boot/reference/web/servlet.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.hasStatefulChain()) {
            return pass();
        }
        boolean production = context.isProductionProfileActive();
        boolean explicitlyFalse = context.isPropertyFalse("server.servlet.session.cookie.secure");
        if (!context.applies(production || explicitlyFalse) || context.isTlsConfigured()) {
            return pass();
        }
        if (!production) {
            return violation(
                    context,
                    SecurityRuleSupport.LOW,
                    List.of(
                            "server.servlet.session.cookie.secure is explicitly false; remove it or set it to true before deploying over HTTPS."));
        }
        String value = context.firstProperty("server.servlet.session.cookie.secure");
        if ("true".equalsIgnoreCase(String.valueOf(value).trim())) {
            return pass();
        }
        return violation(
                context,
                SecurityRuleSupport.MEDIUM,
                List.of(
                        value == null
                                ? "No direct TLS is configured and the session cookie is not forced Secure; behind a TLS-terminating proxy the container sees plain HTTP requests."
                                : "No direct TLS is configured and server.servlet.session.cookie.secure is explicitly false."));
    }
}

final class SessionCookieHttpOnlyRule extends AbstractSecurityRule {

    SessionCookieHttpOnlyRule() {
        super(new SecurityRuleDefinition(
                "SEC-SESSION-003",
                "Session cookie should set the HttpOnly flag",
                SecurityCategory.SESSION,
                "MEDIUM",
                "Detects server.servlet.session.cookie.http-only=false, exposing the session cookie to JavaScript.",
                "Keep server.servlet.session.cookie.http-only=true to mitigate cookie theft via XSS.",
                "https://docs.spring.io/spring-boot/reference/web/servlet.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        context.applies(context.hasStatefulChain());
        if (context.isPropertyFalse("server.servlet.session.cookie.http-only")) {
            return violation(context, List.of("server.servlet.session.cookie.http-only is explicitly false."));
        }
        return pass();
    }
}

final class SessionCookieSameSiteRule extends AbstractSecurityRule {

    SessionCookieSameSiteRule() {
        super(new SecurityRuleDefinition(
                "SEC-SESSION-004",
                "Review SameSite=None on the session cookie",
                SecurityCategory.SESSION,
                "LOW",
                "Reviews explicit server.servlet.session.cookie.same-site=none, which lets browsers attach the session cookie to cross-site requests, escalating to MEDIUM when paired with server.servlet.session.cookie.secure=false. Unset, omitted, Lax and Strict are not findings.",
                "Keep None only for intentional cross-site delivery (for example embedded or SAML POST flows) with Secure and CSRF protection; otherwise use Lax or Strict.",
                "https://docs.spring.io/spring-boot/reference/web/servlet.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(context.hasStatefulChain())) {
            return pass();
        }
        String value = context.firstProperty("server.servlet.session.cookie.same-site");
        if (value == null || !"none".equalsIgnoreCase(value.trim())) {
            return pass();
        }
        if (context.isPropertyFalse("server.servlet.session.cookie.secure")) {
            return violation(
                    context,
                    SecurityRuleSupport.MEDIUM,
                    List.of(
                            "server.servlet.session.cookie.same-site=none is paired with server.servlet.session.cookie.secure=false; browsers reject SameSite=None cookies without Secure."));
        }
        return violation(
                context,
                SecurityRuleSupport.LOW,
                List.of(
                        "server.servlet.session.cookie.same-site=none sends the session cookie on cross-site requests; confirm cross-site delivery is intended."));
    }
}

final class BearerTokenStatefulRule extends AbstractSecurityRule {

    BearerTokenStatefulRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-SESSION-006",
                        "Review bearer authentication saved in sessions",
                        SecurityCategory.SESSION,
                        "LOW",
                        "Detects the bearer authentication filter saving its security context to an HTTP session. The holder's read repository is not evidence of bearer persistence.",
                        "Confirm persistence is intentional. For header-bearer-only APIs use a request-only save repository; mixed interactive login can intentionally retain sessions.",
                        "https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html#oauth2resourceserver-jwt-stateless"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.hasFilter("BearerTokenAuthenticationFilter"))
                    && Boolean.TRUE.equals(chain.details().bearerSavesSession())) {
                details.add(chain.describe() + " explicitly saves bearer authentication in an HTTP session.");
            }
        }
        boolean known = context.required(context.chains().stream()
                .noneMatch(chain -> chain.hasFilter("BearerTokenAuthenticationFilter")
                        && chain.details().bearerSavesSession() == null));
        if (details.isEmpty() && !known) {
            return skipped("Bearer filter save repository is unsupported.");
        }
        return violation(context, details);
    }
}

final class WeakRememberMeKeyRule extends AbstractSecurityRule {

    private static final int MIN_KEY_LENGTH = 16;

    WeakRememberMeKeyRule() {
        super(new SecurityRuleDefinition(
                "SEC-SESSION-008",
                "Remember-me signing key should be sufficiently long",
                SecurityCategory.SESSION,
                "MEDIUM",
                "Reviews a short key in the recognized token-based remember-me digest signature. Length is not an entropy measurement; persistent-token services are not covered.",
                "Configure a long, random remember-me key (16+ characters, generated from a secure source) via rememberMe().key(...), ideally sourced from an externalized secret rather than a literal in configuration.",
                "https://docs.spring.io/spring-security/reference/servlet/authentication/rememberme.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            Integer keyLength = chain.rememberMeKeyLength();
            if (context.applies(chain.hasFilter("RememberMeAuthenticationFilter"))) {
                context.required(keyLength != null);
            }
            if (keyLength != null && keyLength < MIN_KEY_LENGTH) {
                details.add(chain.describe() + " configures a remember-me signing key shorter than " + MIN_KEY_LENGTH
                        + " characters.");
            }
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// Transport & security headers
// ---------------------------------------------------------------------------

final class HstsHeaderRule extends AbstractSecurityRule {

    HstsHeaderRule() {
        super(new SecurityRuleDefinition(
                "SEC-HEAD-001",
                "HTTP Strict Transport Security should be emitted",
                SecurityCategory.HEADERS,
                "MEDIUM",
                "Reviews supported chain header configuration without a recognized HSTS writer. Writer configuration is not proof of actual HTTPS/header delivery.",
                "Keep the default HstsHeaderWriter (served over HTTPS) so browsers pin TLS for the domain.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-hsts"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.headerWriterFilterPresent())
                    && chain.details().headersKnown()
                    && !chain.hasHeaderWriterContaining("Hsts")) {
                details.add(
                        chain.describe()
                                + " has no standard HSTS writer; actual HTTPS responses and external headers are not observed.");
            }
        }
        return violation(context, details);
    }
}

final class FrameOptionsRule extends AbstractSecurityRule {

    FrameOptionsRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-HEAD-002",
                        "X-Frame-Options (clickjacking protection) should stay enabled",
                        SecurityCategory.HEADERS,
                        "LOW",
                        "Reviews browser-credential chains without an effective recognized framing restriction. Enforcing frame-ancestors overrides X-Frame-Options, even when permissive; unknown CSP cannot establish safe fallback.",
                        "Use a restrictive enforcing frame-ancestors policy, or keep XFrameOptionsHeaderWriter when that directive is absent. Review actual delivered policy separately.",
                        "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-frame-options"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean unknown = false;
        for (FilterChainModel chain : context.chains()) {
            if (!context.applies(chain.browserCredentials() && chain.headerWriterFilterPresent())) continue;
            Boolean protectedFromFraming = chain.framingProtected();
            context.required(protectedFromFraming != null);
            if (protectedFromFraming == null) unknown = true;
            else if (!protectedFromFraming)
                details.add(
                        chain.describe()
                                + " has no effective recognized framing restriction; enforcing frame-ancestors takes precedence over X-Frame-Options.");
        }
        if (!details.isEmpty()) return violation(context, details);
        return unknown
                ? skipped("Enforcing CSP or writer scope is unknown; X-Frame-Options cannot establish safe fallback.")
                : pass();
    }
}

final class ContentSecurityPolicyRule extends AbstractSecurityRule {

    ContentSecurityPolicyRule() {
        super(new SecurityRuleDefinition(
                "SEC-HEAD-003",
                "A Content-Security-Policy should be defined",
                SecurityCategory.HEADERS,
                "LOW",
                "Reviews browser-credential chains without a recognized enforcing CSP writer. Report-only is not enforcement, and API chains are not assumed to serve documents.",
                "Add a ContentSecurityPolicyHeaderWriter with a tailored policy to mitigate XSS and data injection.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-csp"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.browserCredentials() && chain.headerWriterFilterPresent())
                    && chain.details().headersKnown()) {
                boolean cspPresent = chain.hasHeaderWriterContaining("ContentSecurityPolicy");
                if (cspPresent) {
                    context.required(chain.cspPolicyDirectives() != null && chain.cspReportOnly() != null);
                }
                if (!cspPresent || Boolean.TRUE.equals(chain.cspReportOnly())) {
                    details.add(chain.describe()
                            + " has no recognized enforcing Content-Security-Policy; review document responses.");
                }
            }
        }
        return violation(context, details);
    }
}

final class ContentTypeOptionsRule extends AbstractSecurityRule {

    ContentTypeOptionsRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-HEAD-004",
                        "X-Content-Type-Options should stay enabled",
                        SecurityCategory.HEADERS,
                        "LOW",
                        "Reviews supported chain writer configuration without X-Content-Type-Options: nosniff; externally delivered headers are not observed.",
                        "Keep the default XContentTypeOptionsHeaderWriter so browsers do not MIME-sniff responses.",
                        "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-content-type-options"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.headerWriterFilterPresent())
                    && chain.details().headersKnown()
                    && !chain.hasHeaderWriterContaining("XContentTypeOptions")) {
                details.add(chain.describe() + " has no standard nosniff writer; actual responses are not observed.");
            }
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// Transport & security headers (continued)
// ---------------------------------------------------------------------------

final class HeaderWritersDisabledRule extends AbstractSecurityRule {

    HeaderWritersDisabledRule() {
        super(new SecurityRuleDefinition(
                "SEC-HEAD-007",
                "Security response headers should not be globally disabled",
                SecurityCategory.HEADERS,
                "MEDIUM",
                "Detects a browser-credential chain without Spring's HeaderWriterFilter. Custom filters and external infrastructure may supply headers.",
                "Remove headers().disable(); keep the default HeaderWriterFilter so security headers are emitted, and only tune individual writers you do not need.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            boolean browserFacing = context.applies(chain.browserCredentials());
            if (browserFacing && !chain.headerWriterFilterPresent()) {
                details.add(chain.describe()
                        + " installs no standard HeaderWriterFilter; delivered security headers are unknown.");
            }
        }
        return violation(context, details);
    }
}

final class WeakHstsPolicyRule extends AbstractSecurityRule {

    WeakHstsPolicyRule() {
        super(new SecurityRuleDefinition(
                "SEC-HEAD-008",
                "Review HSTS max-age below the framework default",
                SecurityCategory.HEADERS,
                "LOW",
                "Reviews max-age below Spring's one-year default. Zero removes an HSTS policy; shorter rollout durations can be deliberate.",
                "Choose max-age for the deployment and rollout. Enable includeSubDomains only when all subdomains support HTTPS.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-hsts"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            if (context.applies(chain.hasHeaderWriterContaining("Hsts"))) {
                context.required(chain.hstsMaxAgeSeconds() != null);
            }
            if (chain.hasWeakHsts()) {
                details.add(chain.describe() + " configures HSTS max-age " + chain.hstsMaxAgeSeconds()
                        + (Long.valueOf(0).equals(chain.hstsMaxAgeSeconds())
                                ? " (policy removal)."
                                : " (below Spring's default; review rollout intent)."));
            }
        }
        return violation(context, details);
    }
}

final class WeakContentSecurityPolicyRule extends AbstractSecurityRule {

    WeakContentSecurityPolicyRule() {
        super(new SecurityRuleDefinition(
                "SEC-HEAD-009",
                "Review permissive CSP script execution",
                SecurityCategory.HEADERS,
                "LOW",
                "Inspects a supported single enforcing policy's effective script directives, including nonce/hash and strict-dynamic semantics. Framing is assessed separately.",
                "Restrict script execution with application-specific nonce/hash or trusted sources and remove unnecessary eval permissions.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-csp"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (FilterChainModel chain : context.chains()) {
            Boolean weak = chain.weakCspObservation();
            if (context.applies(chain.hasHeaderWriterContaining("ContentSecurityPolicy"))) {
                context.required(weak != null);
            }
            if (Boolean.TRUE.equals(weak)) {
                details.add(chain.describe() + " configures an enforcing CSP with permissive script execution.");
            }
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// CORS
// ---------------------------------------------------------------------------

final class CorsWildcardOriginRule extends AbstractSecurityRule {

    CorsWildcardOriginRule() {
        super(new SecurityRuleDefinition(
                "SEC-CORS-001",
                "CORS should not allow all origins",
                SecurityCategory.CORS,
                "LOW",
                "Reviews a supported attached policy allowing wildcard origins without credentials. This can be intentional for public data; credentialed cases belong to SEC-CORS-002.",
                "Enumerate the exact trusted origins instead of \"*\"; use allowedOriginPatterns only for tightly-scoped patterns.",
                "https://docs.spring.io/spring-security/reference/servlet/integrations/cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (CorsConfigModel cors : context.targets(context.corsConfigs())) {
            if (cors.allowsWildcardOrigin() && !cors.allowsCredentials()) {
                details.add(cors.describe());
            }
        }
        boolean complete = context.required(!context.customCorsSourcePresent());
        if (details.isEmpty() && !complete) {
            return skipped(
                    "A custom CorsConfigurationSource is present and cannot be introspected for wildcard origins.");
        }
        return violation(context, details);
    }
}

final class CorsWildcardWithCredentialsRule extends AbstractSecurityRule {

    CorsWildcardWithCredentialsRule() {
        super(new SecurityRuleDefinition(
                "SEC-CORS-002",
                "CORS must not combine wildcard origins with credentials",
                SecurityCategory.CORS,
                "HIGH",
                "Distinguishes Spring's rejected literal wildcard/credentials combination from accepted wildcard origin-pattern reflection.",
                "Never pair allowCredentials(true) with a wildcard origin; list explicit origins so cookies and auth headers are not leaked cross-site.",
                "https://docs.spring.io/spring-security/reference/servlet/integrations/cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        for (CorsConfigModel cors : context.targets(context.corsConfigs())) {
            if (cors.allowsWildcardOrigin() && cors.allowsCredentials()) {
                details.add(
                        cors.allowedOrigins().contains("*")
                                ? "An attached CORS configuration combines literal allowedOrigins=* and credentials; Spring rejects this combination."
                                : "An attached origin-pattern wildcard reflects arbitrary origins with credentials.");
            }
        }
        boolean complete = context.required(!context.customCorsSourcePresent());
        if (details.isEmpty() && !complete) {
            return skipped(
                    "A custom CorsConfigurationSource is present and cannot be introspected for wildcard origins with credentials.");
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// CORS (continued)
// ---------------------------------------------------------------------------

final class BroadCorsOriginPatternRule extends AbstractSecurityRule {

    BroadCorsOriginPatternRule() {
        super(new SecurityRuleDefinition(
                "SEC-CORS-006",
                "CORS should not allow broad origin patterns",
                SecurityCategory.CORS,
                "LOW",
                "Reviews supported attached origin patterns with broad host scope, beyond wildcard cases covered by SEC-CORS-001/002. A scheme wildcard alone is not host broadening; public-suffix ownership is not inferred.",
                "Replace broad patterns with the exact origins (or tightly-scoped subdomain wildcards such as https://*.example.com) the application trusts; broad patterns combined with credentials let untrusted sites make authenticated cross-site calls.",
                "https://docs.spring.io/spring-framework/reference/web/webmvc-cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean credentialed = false;
        for (CorsConfigModel cors : context.targets(context.corsConfigs())) {
            if (cors.allowsWildcardOrigin()) continue;
            List<String> broad = cors.broadOriginPatterns();
            if (broad.isEmpty()) {
                continue;
            }
            String suffix = cors.allowsCredentials() ? " with allowCredentials=true" : "";
            credentialed = credentialed || cors.allowsCredentials();
            details.add(cors.describe() + " uses " + broad.size() + " broad host pattern(s)" + suffix + ".");
        }
        boolean complete = context.required(!context.customCorsSourcePresent());
        if (details.isEmpty() && !complete) {
            return skipped(
                    "A custom CorsConfigurationSource is present and cannot be introspected for broad origin patterns.");
        }
        return violation(context, credentialed ? SecurityRuleSupport.HIGH : SecurityRuleSupport.LOW, details);
    }
}

// ---------------------------------------------------------------------------
// Method security
// ---------------------------------------------------------------------------

final class MethodSecurityAnnotationsIgnoredRule extends AbstractSecurityRule {

    MethodSecurityAnnotationsIgnoredRule() {
        super(new SecurityRuleDefinition(
                "SEC-METHOD-001",
                "Method security annotations require method security to be enabled",
                SecurityCategory.METHOD_SECURITY,
                "HIGH",
                "Detects method-security annotation families without matching recognized infrastructure activation.",
                "Enable the matching @EnableMethodSecurity family: prePostEnabled, securedEnabled, or jsr250Enabled. Verify proxy and invocation behavior separately.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.required(context.evidence().methodFamiliesKnown()))
            return skipped("Method-security family metadata is incomplete.");
        context.applies(!context.evidence().usedMethodFamilies().isEmpty());
        List<String> disabled = context.evidence().usedMethodFamilies().stream()
                .filter(family -> !context.evidence().enabledMethodFamilies().contains(family))
                .map(family ->
                        "Method annotations in the " + family + " family are present without recognized activation.")
                .toList();
        if (!disabled.isEmpty()) return violation(context, disabled);
        return pass();
    }
}

final class LegacyGlobalMethodSecurityRule extends AbstractSecurityRule {

    LegacyGlobalMethodSecurityRule() {
        super(new SecurityRuleDefinition(
                "SEC-METHOD-002",
                "Replace @EnableGlobalMethodSecurity with @EnableMethodSecurity",
                SecurityCategory.METHOD_SECURITY,
                "LOW",
                "Detects @EnableGlobalMethodSecurity, deprecated since Spring Security 6 and still present in Spring Security 7.",
                "Migrate to @EnableMethodSecurity, which enables @PreAuthorize/@PostAuthorize by default and uses the modern AuthorizationManager API.",
                "https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        context.applies(context.methodSecurityEnabled() || context.globalMethodSecurityLegacyPresent());
        if (context.globalMethodSecurityLegacyPresent()) {
            return violation(
                    context, List.of("@EnableGlobalMethodSecurity is in use; migrate to @EnableMethodSecurity."));
        }
        if (!context.required(context.evidence().legacyMethodConfigurationKnown())) {
            return skipped("Method-security configuration metadata is incomplete.");
        }
        return pass();
    }
}

// ---------------------------------------------------------------------------
// Actuator exposure
// ---------------------------------------------------------------------------

final class ActuatorWildcardExposureRule extends AbstractSecurityRule {

    ActuatorWildcardExposureRule() {
        super(new SecurityRuleDefinition(
                "SEC-ACT-001",
                "Actuator endpoints should not all be web-exposed",
                SecurityCategory.ACTUATOR,
                "HIGH",
                "Reviews wildcard host web selection of observed sensitive Actuator operations after exclusion and access limits. Selection does not establish anonymous access.",
                "Expose only the endpoints you need (e.g. health, info) and secure the rest behind authentication.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.actuator().wildcardIncluded()
                || context.actuator().sensitiveEndpoints().isEmpty()) {
            return pass();
        }
        if (!context.applies(context.evidence().operations().stream()
                .anyMatch(operation -> context.actuator().sensitiveEndpoints().contains(operation.endpoint())))) {
            return context.evidence().operationsKnown()
                    ? pass()
                    : skipped("Actual management operation inventory is incomplete or in another context.");
        }
        return violation(
                context,
                List.of(
                        "Wildcard host web selection includes observed sensitive Actuator operations; authorization is assessed separately."));
    }
}

final class ActuatorSensitiveExposureRule extends AbstractSecurityRule {

    ActuatorSensitiveExposureRule() {
        super(new SecurityRuleDefinition(
                "SEC-ACT-002",
                "Sensitive actuator endpoints should not be exposed",
                SecurityCategory.ACTUATOR,
                "HIGH",
                "Reviews explicitly selected, observed sensitive Actuator operations after exclusion and access limits. Wildcard selection is handled by SEC-ACT-001, avoiding a duplicate penalty.",
                "Remove sensitive endpoints from management.endpoints.web.exposure.include (or add them to management.endpoints.web.exposure.exclude) so they are not reachable, or protect them with authentication.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (context.actuator().wildcardIncluded()) return pass();
        Set<String> exposed = context.effectiveSensitiveActuatorExposure();
        if (exposed.isEmpty()) {
            return pass();
        }
        List<String> details = exposed.stream()
                .filter(id -> context.applies(context.evidence().operations().stream()
                        .anyMatch(operation -> operation.endpoint().equals(id))))
                .sorted()
                .map(value -> "Observed Actuator endpoint '" + value
                        + "' is selected for web exposure; authorization is separate.")
                .toList();
        if (details.isEmpty() && !context.evidence().operationsKnown())
            return skipped("Actual management operation inventory is unavailable.");
        return violation(context, details);
    }
}

final class ActuatorUnprotectedRule extends AbstractSecurityRule {

    ActuatorUnprotectedRule() {
        super(new SecurityRuleDefinition(
                "SEC-ACT-003",
                "Exposed actuator endpoints should be protected by a security chain",
                SecurityCategory.ACTUATOR,
                "MEDIUM",
                "Reviews an exact observed, selected Actuator operation with a supported unconditional grant in its first matching chain. Earlier unknown chains or authorization mappings block conclusions; no request or callback is executed.",
                "Require authentication/authorization for the actuator base path -- either inside the chain that matches it (e.g. requestMatchers(EndpointRequest.toAnyEndpoint()).hasRole(\"ADMIN\")) or through a dedicated SecurityFilterChain with a securityMatcher for that path.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.exposesBeyondHealthAndInfo()) {
            return pass();
        }
        if (context.actuator().separateManagementPort())
            return skipped("Separate management context authorization is not observed.");
        Set<String> details = new java.util.LinkedHashSet<>();
        boolean unknown = !context.evidence().operationsKnown();
        for (SecurityContext.Operation operation : context.evidence().operations()) {
            if (operation.endpoint().equals("health")
                    || operation.endpoint().equals("info")
                    || !context.selectedOperation(operation)) continue;
            context.applies(true);
            boolean matched = false;
            for (FilterChainModel chain : context.chains()) {
                if (chain.details().matcher() == null) {
                    unknown = true;
                    matched = true;
                    break;
                }
                Boolean matches = chain.details().matcher().matches(operation.method(), operation.path());
                if (matches == null) {
                    unknown = true;
                    matched = true;
                    break;
                }
                if (!matches) continue;
                matched = true;
                Boolean grant =
                        SecurityScanner.grantFor(chain.details().mappings(), operation.method(), operation.path());
                if (Boolean.TRUE.equals(grant)) {
                    details.add("Observed " + operation.method() + " operation for Actuator '" + operation.endpoint()
                            + "' has a structurally unconditional grant in " + chain.describe() + ".");
                } else if (grant == null) unknown = true;
                break;
            }
            if (!matched) unknown = true;
        }
        context.required(!unknown);
        if (!details.isEmpty()) return violation(context, List.copyOf(details));
        return unknown
                ? skipped("Exact operation or ordered authorization metadata is incomplete; no callback was executed.")
                : pass();
    }
}

final class ShutdownEndpointEnabledRule extends AbstractSecurityRule {

    ShutdownEndpointEnabledRule() {
        super(new SecurityRuleDefinition(
                "SEC-ACT-005",
                "The actuator shutdown endpoint should not be enabled",
                SecurityCategory.ACTUATOR,
                "HIGH",
                "Reviews an observed shutdown write operation selected by effective web exposure and unrestricted access. Shutdown defaults to NONE, and read-only access removes writes; authorization is separate.",
                "Keep the shutdown endpoint disabled (the default); if you truly need it, restrict it to a secured management port behind strict authentication.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.enabling"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (context.actuator().exposed("shutdown")) {
            if (context.applies(context.evidence().operations().stream()
                    .anyMatch(operation -> operation.endpoint().equals("shutdown")
                            && !operation.method().equals("GET")))) {
                return violation(
                        context,
                        List.of(
                                "Host configuration selects an observed shutdown write operation; verify authorization and network access."));
            }
            if (!context.evidence().operationsKnown())
                return skipped("Actual shutdown operation metadata is unavailable.");
        }
        return pass();
    }
}

final class ManagementPortIsolationRule extends AbstractSecurityRule {

    ManagementPortIsolationRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-ACT-006",
                        "Sensitive actuator endpoints should use an isolated management port",
                        SecurityCategory.ACTUATOR,
                        "INFO",
                        "Reviews selected observed management operations beyond health/info sharing the application listener. An equal configured port is shared, -1 disables management HTTP, and an explicit random port is separate.",
                        "Consider a separate listener with explicit network restrictions and authorization; a different port alone is not an isolation guarantee.",
                        "https://docs.spring.io/spring-boot/reference/actuator/monitoring.html#actuator.monitoring.customizing-management-server-port"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.exposesBeyondHealthAndInfo()) {
            return pass();
        }
        if (!context.applies(context.evidence().operations().stream()
                .anyMatch(operation -> context.selectedOperation(operation)
                        && !operation.endpoint().equals("health")
                        && !operation.endpoint().equals("info")))) {
            return context.evidence().operationsKnown()
                    ? pass()
                    : skipped("Actual management operation inventory is unavailable.");
        }
        if (context.actuator().separateManagementPort()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "Selected management endpoints share the application listener; a separate port still requires network and authorization controls."));
    }
}

// ---------------------------------------------------------------------------
// Actuator exposure (continued)
// ---------------------------------------------------------------------------

final class ActuatorShowValuesRule extends AbstractSecurityRule {

    ActuatorShowValuesRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-ACT-007",
                        "Actuator env/configprops values must stay sanitized",
                        SecurityCategory.ACTUATOR,
                        "HIGH",
                        "Reviews show-values=always on selected observed env/configprops operations. The setting may disclose values to authorized callers; it does not bypass endpoint authorization or custom sanitizers.",
                        "The default is 'never'. Use 'when-authorized' only with appropriate authorized roles, and review endpoint access independently.",
                        "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.sanitization"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean unknown = false;
        context.applies(context.observedEndpoint("env") || context.observedEndpoint("configprops"));
        if (context.actuator().exposed("env")
                && "always".equalsIgnoreCase(context.firstHostProperty("management.endpoint.env.show-values"))) {
            if (!context.observedEndpoint("env")) unknown = !context.evidence().operationsKnown();
            else
                details.add(
                        "Selected env endpoint has show-values=always; this disclosure setting does not bypass authorization.");
        }
        if (context.actuator().exposed("configprops")
                && "always"
                        .equalsIgnoreCase(context.firstHostProperty("management.endpoint.configprops.show-values"))) {
            if (!context.observedEndpoint("configprops"))
                unknown |= !context.evidence().operationsKnown();
            else
                details.add(
                        "Selected configprops endpoint has show-values=always; this disclosure setting does not bypass authorization.");
        }
        context.required(!unknown);
        if (details.isEmpty() && unknown) return skipped("Actual value-disclosure operation metadata is unavailable.");
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// OAuth2 / JWT resource server
// ---------------------------------------------------------------------------

final class JwtAudienceValidationRule extends AbstractSecurityRule {

    JwtAudienceValidationRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-OAUTH-002",
                        "Validate the JWT audience claim",
                        SecurityCategory.OAUTH2,
                        "INFO",
                        "Reviews explicit audience configuration for an observed Boot-managed JWT decoder. Custom decoders and unrelated validator beans do not establish audience behavior.",
                        "For Boot-managed JWT validation configure spring.security.oauth2.resourceserver.jwt.audiences. For a custom decoder attach the appropriate audience validator directly.",
                        "https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html#oauth2resourceserver-jwt-validation"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(
                context.chains().stream().anyMatch(chain -> chain.hasFilter("BearerTokenAuthenticationFilter"))))
            return pass();
        if (!context.evidence().bootManagedJwt())
            return skipped("Active Boot-managed decoder provenance is unavailable; custom validation remains unknown.");
        if (!SecurityActuatorObservation.tokens(
                        context.environment(), "spring.security.oauth2.resourceserver.jwt.audiences")
                .isEmpty()) return pass();
        return violation(
                context,
                List.of(
                        "Observed Boot-managed JWT decoder has no explicit audiences setting; review token recipient validation for this API."));
    }
}

final class InsecureJwtMetadataUrlRule extends AbstractSecurityRule {

    InsecureJwtMetadataUrlRule() {
        super(new SecurityRuleDefinition(
                "SEC-OAUTH-004",
                "JWT issuer and JWK endpoints should use HTTPS",
                SecurityCategory.OAUTH2,
                "HIGH",
                "Detects a production profile with an issuer-uri or jwk-set-uri that uses plain HTTP. Discovery metadata or signing keys fetched without transport authentication can be modified by an active network attacker.",
                "Use HTTPS issuer and JWK endpoints with certificate validation enabled; reserve HTTP endpoints for isolated test environments.",
                "https://www.rfc-editor.org/rfc/rfc8414.html#section-3.3"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        addIfInsecureUrl(context, details, "spring.security.oauth2.resourceserver.jwt.issuer-uri");
        addIfInsecureUrl(context, details, "spring.security.oauth2.resourceserver.jwt.jwk-set-uri");
        return violation(context, details);
    }

    static void addIfInsecureUrl(SecurityContext context, List<String> details, String key) {
        String value = context.firstProperty(key);
        context.applies(value != null);
        if (value != null && value.trim().toLowerCase(Locale.ROOT).startsWith("http://")) {
            details.add(key + " uses plain HTTP.");
        }
    }
}

final class InsecureIntrospectionUrlRule extends AbstractSecurityRule {

    InsecureIntrospectionUrlRule() {
        super(new SecurityRuleDefinition(
                "SEC-OAUTH-005",
                "Opaque-token introspection must use HTTPS",
                SecurityCategory.OAUTH2,
                "HIGH",
                "Detects a production profile with spring.security.oauth2.resourceserver.opaquetoken.introspection-uri using plain HTTP. Bearer tokens and the resource server's client credentials cross this channel. Only the property name is reported; no introspection occurs.",
                "Use an HTTPS introspection endpoint and validate the authorization server certificate.",
                "https://www.rfc-editor.org/rfc/rfc7662.html#section-4"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        InsecureJwtMetadataUrlRule.addIfInsecureUrl(
                context, details, "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri");
        return violation(context, details);
    }
}

final class InsecureOAuth2ClientEndpointRule extends AbstractSecurityRule {

    InsecureOAuth2ClientEndpointRule() {
        super(new SecurityRuleDefinition(
                "SEC-OAUTH-006",
                "OAuth2 client provider endpoints must use HTTPS",
                SecurityCategory.OAUTH2,
                "HIGH",
                "Detects a production profile with a registration-linked spring.security.oauth2.client.provider.<id> issuer-uri, authorization-uri, token-uri, jwk-set-uri or user-info-uri using plain HTTP. The token endpoint receives the client secret and authorization code; discovery, JWK and user-info responses establish identity. Only property names are reported.",
                "Use HTTPS for every OAuth2 client provider endpoint and keep certificate validation enabled; reserve HTTP providers for isolated local development.",
                "https://www.rfc-editor.org/rfc/rfc6749.html#section-3.2"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        OAuth2ClientEndpoints.Result endpoints = OAuth2ClientEndpoints.observe(context.environment());
        context.applies(endpoints.linkedEndpointPresent());
        if (endpoints.plainHttpKeys().isEmpty() && !context.required(endpoints.complete())) {
            return skipped("OAuth2 client provider inventory exceeded supported observation limits.");
        }
        return violation(
                context,
                endpoints.plainHttpKeys().stream()
                        .map(key -> key + " uses plain HTTP.")
                        .toList());
    }
}

final class JwtStaticKeyRule extends AbstractSecurityRule {

    JwtStaticKeyRule() {
        super(new SecurityRuleDefinition(
                "SEC-OAUTH-003",
                "Review static verification-key rotation",
                SecurityCategory.OAUTH2,
                "INFO",
                "Detects a resource server pinned to a static public key (public-key-location) with no issuer or JWK set URI.",
                "Document replacement and rollover for the configured trust anchor. Static keys can rotate out of band; remote JWKS is optional.",
                "https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        String publicKey = context.firstProperty("spring.security.oauth2.resourceserver.jwt.public-key-location");
        if (!context.applies(publicKey != null)) {
            return pass();
        }
        boolean rotatable = context.firstProperty(
                        "spring.security.oauth2.resourceserver.jwt.issuer-uri",
                        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri")
                != null;
        if (rotatable) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "A static public-key location is configured without issuer/JWK metadata; confirm out-of-band rotation. Custom decoder behavior is not inferred."));
    }
}

// ---------------------------------------------------------------------------
// Configuration hygiene
// ---------------------------------------------------------------------------

final class SecurityDebugRule extends AbstractSecurityRule {

    SecurityDebugRule() {
        super(new SecurityRuleDefinition(
                "SEC-CONFIG-001",
                "Spring Security debug mode should be off",
                SecurityCategory.CONFIGURATION,
                "MEDIUM",
                "Detects Spring Security's DebugFilter, installed by @EnableWebSecurity(debug = true), which logs filter chains and request details.",
                "Disable security debug mode outside local development; it leaks configuration and request information.",
                "https://docs.spring.io/spring-security/reference/servlet/configuration/java.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        context.applies(!context.chains().isEmpty());
        boolean debugFilterPresent = context.securityDebugFilterPresent()
                || context.chains().stream().anyMatch(chain -> chain.hasFilter("DebugFilter"));
        if (debugFilterPresent) {
            String suffix = context.isProductionProfileActive() ? " while a production profile is active" : "";
            return violation(context, List.of("Spring Security debug mode is enabled" + suffix + "."));
        }
        return pass();
    }
}

final class H2ConsoleFrameOptionsRule extends AbstractSecurityRule {

    H2ConsoleFrameOptionsRule() {
        super(new SecurityRuleDefinition(
                "SEC-CONFIG-002",
                "H2 console should not be enabled in production",
                SecurityCategory.CONFIGURATION,
                "HIGH",
                "Reviews spring.h2.console.enabled=true in production as host configuration intent, not proof of an instantiated or anonymously reachable console.",
                "Disable the H2 console in production (keep it to dev profiles) so frame-options are not loosened and the database UI is not reachable.",
                "https://docs.spring.io/spring-boot/reference/data/sql.html#data.sql.h2-web-console"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (context.applies(
                context.isPropertyTrue("spring.h2.console.enabled") && context.isProductionProfileActive())) {
            return violation(context, List.of("spring.h2.console.enabled=true while a production profile is active."));
        }
        return pass();
    }
}

final class HttpsEnforcementRule extends AbstractSecurityRule {

    HttpsEnforcementRule() {
        super(
                new SecurityRuleDefinition(
                        "SEC-CONFIG-006",
                        "Application should enforce HTTPS in production",
                        SecurityCategory.CONFIGURATION,
                        "LOW",
                        "Reviews production deployments without complete direct TLS or supported chain-local redirect evidence; another chain's redirect and forwarding settings are not global protection.",
                        "Enforce HTTPS at the server or trusted edge. Verify edge policy separately and configure trusted forwarding only after establishing that policy.",
                        "https://docs.spring.io/spring-boot/reference/web/servlet.html#web.servlet.embedded-container.configure-ssl"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())
                || context.isTlsConfigured()
                || context.chains().stream()
                        .anyMatch(chain -> chain.isFormOrBasic() && !context.isTlsConfiguredFor(chain))) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "No complete direct TLS/chain-local redirect evidence is observed in production. Forwarded headers do not establish upstream TLS enforcement."));
    }
}

final class HardcodedSecretPropertyRule extends AbstractSecurityRule {

    HardcodedSecretPropertyRule() {
        super(new SecurityRuleDefinition(
                "SEC-CONFIG-007",
                "Configuration should not hold literal secret values",
                SecurityCategory.CONFIGURATION,
                "HIGH",
                "Reviews literal strings under credential-shaped terminal keys in bounded known packaged classpath sources. Higher-priority sources shadow lower values; unknown provenance prevents hardcoding conclusions. External and dynamic sources are not enumerated for secrets. Only key names are reported.",
                "Move the literal value out of the configuration file into an environment variable, a secrets manager, or a mounted config-tree secret, and reference it with ${ENV_VAR_NAME} instead of a hardcoded literal.",
                "https://docs.spring.io/spring-boot/reference/features/external-config.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        Set<String> keys = context.suspectedHardcodedSecretKeys();
        boolean complete = context.required(context.secretObservationComplete());
        context.applies(complete && !context.chains().isEmpty());
        if (keys.isEmpty()) {
            return complete
                    ? pass()
                    : skipped("External or custom property sources were not read to classify hardcoded credentials.");
        }
        List<String> details = keys.stream()
                .sorted()
                .map(key -> "Property '" + key
                        + "' appears to hold a hardcoded secret value in the application configuration.")
                .toList();
        return violation(context, details);
    }
}

final class StrictHttpFirewallWeakenedRule extends AbstractSecurityRule {

    StrictHttpFirewallWeakenedRule() {
        super(new SecurityRuleDefinition(
                "SEC-CONFIG-008",
                "StrictHttpFirewall should not relax its default URL protections",
                SecurityCategory.CONFIGURATION,
                "HIGH",
                "Reviews the actual FilterChainProxy's firewall when DefaultHttpFirewall is wired or StrictHttpFirewall relaxes default blocked URL tokens (HIGH), or when a DefaultHttpFirewall bean is registered (MEDIUM). Custom firewalls and unreadable blocklists remain unknown.",
                "Keep the StrictHttpFirewall defaults instead of DefaultHttpFirewall; only relax a specific token (e.g. setAllowUrlEncodedSlash(true)) after verifying every downstream matcher and handler safely tolerates it.",
                "https://docs.spring.io/spring-security/reference/servlet/exploits/firewall.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(!context.chains().isEmpty())) return pass();
        if (context.evidence().defaultHttpFirewallWired()) {
            return violation(
                    context,
                    SecurityRuleSupport.HIGH,
                    List.of(
                            "FilterChainProxy uses DefaultHttpFirewall instead of StrictHttpFirewall, relaxing default URL validation."));
        }
        Boolean weakened = context.strictHttpFirewallWeakened();
        boolean known = context.required(weakened != null);
        if (Boolean.TRUE.equals(weakened)) {
            return violation(
                    context,
                    SecurityRuleSupport.HIGH,
                    List.of(
                            "A StrictHttpFirewall bean re-allows one or more normally-blocked URL tokens (encoded slash, backslash, semicolon, or double slash)."));
        }
        if (context.evidence().defaultHttpFirewallBeanPresent()) {
            return violation(
                    context,
                    SecurityRuleSupport.MEDIUM,
                    List.of(
                            "A DefaultHttpFirewall bean is registered; prefer StrictHttpFirewall so default URL normalization and blocklist protections remain active."));
        }
        if (!known) {
            return skipped("The active firewall or its URL blocklist is unsupported or unreadable.");
        }
        return pass();
    }
}

final class ForwardedHeadersProxyTrustRule extends AbstractSecurityRule {

    ForwardedHeadersProxyTrustRule() {
        super(new SecurityRuleDefinition(
                "SEC-PROXY-001",
                "Restrict forwarded-header trust to verified reverse proxies",
                SecurityCategory.CONFIGURATION,
                "LOW",
                "Reviews server.request.header.forwarded.strategy (web-server, framework) and server.forward-headers-strategy (native, framework), escalating to MEDIUM when trusted/internal proxy patterns match arbitrary public IPs.",
                "Ensure untrusted clients cannot reach the application directly or spoof Forwarded / X-Forwarded-* headers, and restrict server.tomcat.remoteip.internal-proxies / trusted-proxies to actual ingress CIDR ranges.",
                "https://docs.spring.io/spring-boot/how-to/webserver.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        String strategy = context.forwardedHeadersStrategy();
        if (!context.applies(strategy != null)) {
            return pass();
        }
        if (context.trustedProxiesMatchAllIps()) {
            return violation(
                    context,
                    SecurityRuleSupport.MEDIUM,
                    List.of(
                            "Forwarded-header strategy '" + strategy
                                    + "' is paired with an internal/trusted proxy pattern matching all IPs; any direct caller can spoof scheme, host, and client IP."));
        }
        return violation(
                context,
                SecurityRuleSupport.LOW,
                List.of(
                        "Forwarded-header strategy '" + strategy
                                + "' trusts Forwarded / X-Forwarded-* headers; restrict direct network access and proxy trust to verified reverse proxies."));
    }
}

final class SecurityDebugLoggingProductionRule extends AbstractSecurityRule {

    SecurityDebugLoggingProductionRule() {
        super(new SecurityRuleDefinition(
                "SEC-CONFIG-009",
                "Spring Security framework logging should not run at DEBUG/TRACE in production",
                SecurityCategory.CONFIGURATION,
                "MEDIUM",
                "Reviews configured DEBUG/TRACE security logger levels in production, including more-specific child overrides and root fallback. Programmatic logging changes are outside this observation.",
                "Keep org.springframework.security logging at INFO or WARN in production; reserve DEBUG/TRACE for local troubleshooting.",
                "https://docs.spring.io/spring-boot/reference/features/logging.html#features.logging.log-levels"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(SecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())) return pass();
        List<String> details = new ArrayList<>();
        for (String logger : context.securityLoggerNames()) {
            String level = context.firstProperty("logging.level." + logger);
            if ("DEBUG".equalsIgnoreCase(level) || "TRACE".equalsIgnoreCase(level)) {
                details.add("Configured verbose override for " + logger + "; actual logged content is not inspected.");
            }
        }
        return violation(context, details);
    }
}
