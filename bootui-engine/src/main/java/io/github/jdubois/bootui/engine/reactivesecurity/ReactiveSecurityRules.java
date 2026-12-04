package io.github.jdubois.bootui.engine.reactivesecurity;

import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// ---------------------------------------------------------------------------
// Authentication
// ---------------------------------------------------------------------------

final class ReactiveNoOpPasswordEncoderRule extends AbstractReactiveSecurityRule {

    ReactiveNoOpPasswordEncoderRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-AUTH-001",
                "Reactive password encoder must not store credentials in plain text",
                ReactiveSecurityCategory.AUTHENTICATION,
                "CRITICAL",
                "Detects a supported active UserDetailsRepositoryReactiveAuthenticationManager selecting NoOpPasswordEncoder for password encoding.",
                "Use a delegating encoder (PasswordEncoderFactories.createDelegatingPasswordEncoder()) backed by bcrypt, Argon2, or PBKDF2.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        context.applies(!context.passwordEncoders().isEmpty() || !context.passwordEncodersObserved());
        List<String> details = new ArrayList<>();
        for (ReactiveSecurityObservation.PasswordEncoderObservation encoder : context.passwordEncoders()) {
            if (encoder.type().contains("NoOpPasswordEncoder")) {
                details.add("An active reactive authentication manager selects " + encoder.type()
                        + " for encoding without hashing.");
            }
        }
        return encoderViolation(context, details);
    }
}

final class ReactiveWeakPasswordEncoderRule extends AbstractReactiveSecurityRule {

    private static final List<String> WEAK = List.of(
            "StandardPasswordEncoder",
            "MessageDigestPasswordEncoder",
            "Md4PasswordEncoder",
            "Md5",
            "ShaPasswordEncoder",
            "LdapShaPasswordEncoder");

    ReactiveWeakPasswordEncoderRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-AUTH-002",
                "Reactive password encoder should not use a weak or legacy algorithm",
                ReactiveSecurityCategory.AUTHENTICATION,
                "HIGH",
                "Detects a supported active UserDetailsRepositoryReactiveAuthenticationManager selecting a legacy encoder for new hashes. A delegating encoder's legacy matching map is not penalized.",
                "Migrate to bcrypt, Argon2, or PBKDF2 via a DelegatingPasswordEncoder so hashes upgrade over time.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        context.applies(!context.passwordEncoders().isEmpty() || !context.passwordEncodersObserved());
        List<String> details = new ArrayList<>();
        for (ReactiveSecurityObservation.PasswordEncoderObservation encoder : context.passwordEncoders()) {
            String type = encoder.type();
            if (type.contains("NoOpPasswordEncoder")) {
                continue;
            }
            for (String weak : WEAK) {
                if (type.contains(weak)) {
                    details.add(
                            "An active reactive authentication manager selects " + type + " for weak/legacy hashing.");
                    break;
                }
            }
        }
        return encoderViolation(context, details);
    }
}

final class ReactiveWeakBcryptStrengthRule extends AbstractReactiveSecurityRule {

    private static final int RECOMMENDED_MINIMUM_STRENGTH = 10;

    ReactiveWeakBcryptStrengthRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-AUTH-003",
                "Reactive BCrypt password encoder should use an adequate work factor",
                ReactiveSecurityCategory.AUTHENTICATION,
                "LOW",
                "Detects a supported active UserDetailsRepositoryReactiveAuthenticationManager selecting bcrypt with a readable strength below the framework default of 10. Unknown encoder or cost metadata remains incomplete.",
                "Use a BCrypt strength of at least 10 (the default) so password hashing stays computationally expensive; raise it as hardware improves, or migrate to Argon2/PBKDF2.",
                "https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean missingStrength = false;
        if (!context.passwordEncodersObserved()) {
            context.applies(true);
        }
        for (ReactiveSecurityObservation.PasswordEncoderObservation encoder : context.passwordEncoders()) {
            if (encoder.type().startsWith("Unknown")) {
                context.applies(true);
                continue;
            }
            Integer strength = encoder.bcryptStrength();
            if (encoder.type().contains("BCryptPasswordEncoder")) {
                context.applies(true);
                if (strength == null) {
                    missingStrength = true;
                } else if (strength >= 0 && strength < RECOMMENDED_MINIMUM_STRENGTH) {
                    details.add("PasswordEncoder bean " + encoder.type() + " uses BCrypt strength " + strength
                            + ", below the recommended minimum of " + RECOMMENDED_MINIMUM_STRENGTH + ".");
                }
            } else if (context.applies(strength != null) && strength >= 0 && strength < RECOMMENDED_MINIMUM_STRENGTH) {
                details.add("PasswordEncoder bean " + encoder.type() + " uses BCrypt strength " + strength
                        + ", below the recommended minimum of " + RECOMMENDED_MINIMUM_STRENGTH + ".");
            }
        }
        context.required(!missingStrength);
        if (details.isEmpty() && missingStrength) {
            return skipped(
                    "Active reactive password encoder metadata is unavailable; unrelated beans are not evidence.");
        }
        return encoderViolation(context, details);
    }
}

final class ReactiveDefaultInMemoryUserRule extends AbstractReactiveSecurityRule {

    ReactiveDefaultInMemoryUserRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-AUTH-004",
                "Review the Boot property-backed reactive default account",
                ReactiveSecurityCategory.AUTHENTICATION,
                "MEDIUM",
                "Detects an active Boot-created MapReactiveUserDetailsService account with an explicitly configured spring.security.user.password.",
                "Replace the single property-based user with a real ReactiveUserDetailsService or external identity provider for anything beyond local demos.",
                "https://docs.spring.io/spring-boot/reference/web/spring-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.generatedUserDetailsServicePresent())
                || !context.environment().securityUserPasswordConfigured()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "spring.security.user.* defines a static in-memory reactive account; not suitable for shared or production use."));
    }
}

final class ReactiveGeneratedUserInProductionRule extends AbstractReactiveSecurityRule {

    ReactiveGeneratedUserInProductionRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-AUTH-005",
                "Do not run production on Spring Boot's auto-generated reactive default user",
                ReactiveSecurityCategory.AUTHENTICATION,
                "HIGH",
                "Detects Spring Boot's auto-configured MapReactiveUserDetailsService attached to an active reactive authentication manager with no explicit user password in production. A username-only override still leaves the generated password.",
                "Register a real ReactiveUserDetailsService, ReactiveAuthenticationManager, or external identity provider before running in production; do not rely on the console-logged generated password.",
                "https://docs.spring.io/spring-boot/reference/web/spring-security.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.generatedUserDetailsServicePresent() && context.isProductionProfileActive())) {
            return pass();
        }
        if (context.environment().securityUserPasswordConfigured()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "Spring Boot's auto-generated default reactive user/password (MapReactiveUserDetailsService) is active while a production profile is running, with no explicit spring.security.user.password."));
    }
}

// ---------------------------------------------------------------------------
// Authorization
// ---------------------------------------------------------------------------

final class ReactiveAuthorizationFilterRule extends AbstractReactiveSecurityRule {

    ReactiveAuthorizationFilterRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-AUTHZ-001",
                        "Every reactive filter chain should enforce authorization",
                        ReactiveSecurityCategory.AUTHORIZATION,
                        "HIGH",
                        "Detects a SecurityWebFilterChain whose observed Spring Security filters contain no AuthorizationWebFilter. Custom authorization filters remain outside this bounded snapshot.",
                        "Add authorizeExchange(...) with at least anyExchange().authenticated() (or denyAll), or verify equivalent custom authorization explicitly.",
                        "https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            context.applies(chain.filtersObserved());
            if (Boolean.FALSE.equals(chain.authorizationFilterPresent())) {
                details.add(chain.describe() + " installs no observed AuthorizationWebFilter.");
            }
        }
        return filterViolation(context, details);
    }
}

final class ReactiveCatchAllOrderRule extends AbstractReactiveSecurityRule {

    ReactiveCatchAllOrderRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-AUTHZ-004",
                        "Place unconditional reactive chains after scoped chains",
                        ReactiveSecurityCategory.AUTHORIZATION,
                        "INFO",
                        "Reports a structurally known unconditional chain before later chains. Spring Security selects only the first matching chain; this does not imply a permissive authorization policy.",
                        "Place intentionally scoped chains before the unconditional fallback and review their declared order.",
                        "https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        context.applies(context.chains().size() > 1);
        for (int i = 0; i + 1 < context.chains().size(); i++) {
            WebFilterChainObservation chain = context.chains().get(i);
            if (chain.matchesAnyRequest()) {
                details.add(chain.describe() + " is unconditional and precedes later chains in first-match order.");
            }
        }
        boolean complete = context.required(context.chains().size() <= 1
                || context.chains().stream().allMatch(chain -> chain.unconditionalMatcher() != null));
        if (details.isEmpty() && !complete) {
            return skipped("Chain matcher structure or order is not fully known.");
        }
        return violation(context, details);
    }
}

final class ReactiveAuthorizationRuleShadowedRule extends AbstractReactiveSecurityRule {

    ReactiveAuthorizationRuleShadowedRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-AUTHZ-006",
                        "Broader authorizeExchange matchers should not shadow narrower ones",
                        ReactiveSecurityCategory.AUTHORIZATION,
                        "INFO",
                        "Reviews an unconditional, method-agnostic ServerWebExchangeMatcher preceding later authorizeExchange mappings. Escalates to HIGH when a broad permitAll shadows a narrower denial or restriction; custom matchers remain unknown.",
                        "Register narrower pathMatchers(...) rules before the broader catch-all, or use anyExchange() last so later matcher registrations are rejected at startup instead of silently ignored.",
                        "https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean permissiveShadow = false;
        boolean unknown = false;
        for (WebFilterChainObservation chain : context.chains()) {
            if (context.applies(chain.hasAuthorizationWebFilter())) {
                boolean known = context.required(chain.authorizationRuleShadowed() != null);
                unknown |= !known;
            }
            if (Boolean.TRUE.equals(chain.authorizationRuleShadowed())) {
                String decision = chain.authorizationShadowDecision() != null
                        ? chain.authorizationShadowDecision()
                        : "an unknown decision";
                permissiveShadow |= chain.permissiveAuthorizationShadow();
                details.add(chain.describe() + " has an earlier catch-all with " + decision
                        + "; later authorizeExchange mappings are unreachable.");
            }
        }
        if (details.isEmpty() && unknown) {
            return skipped(
                    "Reactive authorization matcher order could not be inspected without executing custom matchers.");
        }
        return violation(
                context, permissiveShadow ? ReactiveSecuritySupport.HIGH : ReactiveSecuritySupport.INFO, details);
    }
}

// ---------------------------------------------------------------------------
// CSRF
// ---------------------------------------------------------------------------

final class ReactiveCsrfDisabledLoginRule extends AbstractReactiveSecurityRule {

    ReactiveCsrfDisabledLoginRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CSRF-001",
                "Reactive OAuth2/OIDC or formLogin() chains should enable CSRF protection",
                ReactiveSecurityCategory.CSRF,
                "HIGH",
                "Detects a reactive chain with an observed OAuth2/OIDC login filter or a formLogin() authentication converter but no CsrfWebFilter. Custom or unreadable CSRF protection matchers remain incomplete, not assessed-safe.",
                "Keep CSRF enabled for browser login chains, using .csrf(Customizer.withDefaults()) or a CookieServerCsrfTokenRepository as appropriate.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/csrf.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean csrfComplete = true;
        for (WebFilterChainObservation chain : context.chains()) {
            if (chain.filtersObserved() && context.applies(chain.hasObservedInteractiveLoginFilter())) {
                if (!chain.hasCsrfWebFilter()) {
                    details.add(
                            chain.describe()
                                    + " has an OAuth2/OIDC, formLogin() or one-time-token login filter but no CsrfWebFilter is installed.");
                } else {
                    csrfComplete &= context.required(chain.csrfProtectionMatcherObserved());
                }
            }
        }
        boolean complete =
                context.required(context.chains().stream().allMatch(WebFilterChainObservation::authenticationObserved));
        if (details.isEmpty() && (!complete || !csrfComplete)) {
            return skipped("Authentication converter or CSRF protection matcher metadata is unsupported.");
        }
        return filterViolation(context, details);
    }
}

final class ReactiveBasicCsrfRule extends AbstractReactiveSecurityRule {

    ReactiveBasicCsrfRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CSRF-002",
                "Review CSRF protection for reactive HTTP Basic chains",
                ReactiveSecurityCategory.CSRF,
                "MEDIUM",
                "Detects observed HTTP Basic chains without CsrfWebFilter. Custom or unreadable CSRF protection matchers remain incomplete. Browsers can automatically send Basic credentials even without a server session. Browser login findings are reported separately.",
                "Keep CSRF protection for browser-accessible Basic authentication, or establish that clients cannot automatically attach credentials. Bearer-only APIs are not flagged.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/csrf.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean csrfComplete = true;
        for (WebFilterChainObservation chain : context.chains()) {
            if (chain.filtersObserved()
                    && context.applies(chain.basicAuthentication() && !chain.hasObservedInteractiveLoginFilter())) {
                if (!chain.hasCsrfWebFilter()) {
                    details.add(
                            chain.describe()
                                    + " configures HTTP Basic without CsrfWebFilter; browsers can attach Basic credentials automatically.");
                } else {
                    csrfComplete &= context.required(chain.csrfProtectionMatcherObserved());
                }
            }
        }
        boolean complete =
                context.required(context.chains().stream().allMatch(WebFilterChainObservation::authenticationObserved));
        if (details.isEmpty() && (!complete || !csrfComplete)) {
            return skipped("Authentication converter or CSRF protection matcher metadata is unsupported.");
        }
        return filterViolation(context, details);
    }
}

// ---------------------------------------------------------------------------
// CORS
// ---------------------------------------------------------------------------

final class ReactiveCorsWildcardOriginRule extends AbstractReactiveSecurityRule {

    ReactiveCorsWildcardOriginRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CORS-001",
                "CORS should not allow wildcard origins in reactive applications",
                ReactiveSecurityCategory.CORS,
                "LOW",
                "Detects an inspectable reactive CorsConfigurationSource that permits every origin through the exact \"*\" value in allowedOrigins or allowedOriginPatterns.",
                "Public noncredentialed resources may intentionally allow all origins. Otherwise enumerate trusted origins; literal wildcard origins with credentials are rejected by Spring.",
                "https://docs.spring.io/spring-framework/reference/web/webflux-cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (CorsConfigObservation config : context.corsConfigs()) {
            if ((config.hasWildcardOrigin() || config.hasWildcardOriginPattern())
                    && !(config.hasWildcardOriginPattern()
                            && !config.hasWildcardOrigin()
                            && Boolean.TRUE.equals(config.allowCredentials()))) {
                details.add("CORS config for pattern '" + config.pattern() + "' uses wildcard origins. "
                        + (Boolean.TRUE.equals(config.allowCredentials())
                                ? "Spring rejects literal allowedOrigins=* with credentials; this is not credentialed wildcard access."
                                : "Confirm these resources are intended for public noncredentialed sharing."));
            }
        }
        return corsViolation(context, details);
    }
}

final class ReactiveCorsWildcardWithCredentialsRule extends AbstractReactiveSecurityRule {

    ReactiveCorsWildcardWithCredentialsRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CORS-002",
                "Credentialed reactive CORS must not trust every origin pattern",
                ReactiveSecurityCategory.CORS,
                "HIGH",
                "Detects allowedOriginPatterns=\"*\" with allowCredentials=true, a legal Spring configuration that reflects arbitrary origins while allowing credentials. Spring rejects the separate allowedOrigins=\"*\" plus credentials combination.",
                "Replace the wildcard origin pattern with explicit trusted origins before enabling credentials.",
                "https://docs.spring.io/spring-framework/reference/web/webflux-cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (CorsConfigObservation config : context.corsConfigs()) {
            if (!config.hasWildcardOrigin()
                    && config.hasWildcardOriginPattern()
                    && Boolean.TRUE.equals(config.allowCredentials())) {
                details.add("CORS config for pattern '"
                        + config.pattern()
                        + "' combines allowedOriginPatterns=\"*\" with allowCredentials=true.");
            }
        }
        return corsViolation(context, details);
    }
}

final class ReactiveBroadCorsOriginPatternRule extends AbstractReactiveSecurityRule {

    ReactiveBroadCorsOriginPatternRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CORS-003",
                "Reactive CORS should not allow broad origin patterns",
                ReactiveSecurityCategory.CORS,
                "LOW",
                "Detects origin patterns with a broad host wildcard beyond the exact \"*\" covered by SEC-RXF-CORS-001/002. A wildcard scheme with an exact trusted host is not arbitrary-host trust.",
                "Replace broad patterns with the exact origins (or tightly-scoped subdomain wildcards such as https://*.example.com) the application trusts; broad patterns combined with credentials let untrusted sites make authenticated cross-site calls.",
                "https://docs.spring.io/spring-framework/reference/web/webflux-cors.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean credentialed = false;
        context.applies(!context.corsConfigs().isEmpty());
        context.required(context.corsObservationComplete());
        for (CorsConfigObservation config : context.corsConfigs()) {
            if (config.hasWildcardOrigin() || config.hasWildcardOriginPattern()) {
                continue;
            }
            List<String> broad = config.broadOriginPatterns();
            if (broad.isEmpty()) {
                continue;
            }
            boolean allowsCredentials = Boolean.TRUE.equals(config.allowCredentials());
            credentialed = credentialed || allowsCredentials;
            String suffix = allowsCredentials ? " with allowCredentials=true" : "";
            details.add("CORS config for pattern '" + config.pattern() + "' uses " + broad.size()
                    + " broad host origin pattern(s)" + suffix + ".");
        }
        if (details.isEmpty()) {
            return corsViolation(context, details);
        }
        return violation(context, credentialed ? "HIGH" : "LOW", details);
    }
}

// ---------------------------------------------------------------------------
// Transport & security headers
// ---------------------------------------------------------------------------

final class ReactiveHstsHeaderRule extends AbstractReactiveSecurityRule {

    ReactiveHstsHeaderRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-HEAD-001",
                        "HSTS header should be configured for reactive applications over TLS",
                        ReactiveSecurityCategory.HEADERS,
                        "MEDIUM",
                        "Detects chains that apply security headers (HttpHeaderWriterWebFilter) but do not include an HSTS writer while TLS is configured.",
                        "Keep Spring Security's StrictTransportSecurityServerHttpHeadersWriter defaults via .headers(h -> h.hsts(Customizer.withDefaults())).",
                        "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-hsts"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            context.required(context.environment().globalTlsObserved());
            if (context.applies(context.environment().globalTlsConfigured() || chain.hasHttpsRedirectFilter())
                    && chain.headerWritersObserved()
                    && chain.hasHeaderWriterWebFilter()
                    && !chain.hasHstsWriter()) {
                details.add(
                        chain.describe()
                                + " configures TLS or a chain-local HTTPS redirect without Spring's HSTS writer; delivered proxy headers are not observed.");
            }
        }
        return headerViolation(context, details);
    }
}

final class ReactiveFrameOptionsRule extends AbstractReactiveSecurityRule {

    ReactiveFrameOptionsRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-HEAD-002",
                        "X-Frame-Options header should be set in reactive chains",
                        ReactiveSecurityCategory.HEADERS,
                        "LOW",
                        "Detects chains without effective framing protection, accounting for enforcing CSP frame-ancestors overriding X-Frame-Options.",
                        "Keep frame-options protection via .headers(h -> h.frameOptions(Customizer.withDefaults())) or enforce an appropriate CSP frame-ancestors policy.",
                        "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-frame-options"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (!browserLoginChain(context, chain)) continue;
            if (chain.headerWritersObserved()
                    && chain.cspObserved()
                    && (!chain.hasFrameOptionsWriter() || chain.hasEnforcingFrameAncestorsDirective())
                    && !chain.hasEnforcingFrameAncestorsPolicy()) {
                details.add(
                        chain.describe()
                                + " has browser login and security headers without effective framing protection; enforcing CSP frame-ancestors overrides X-Frame-Options.");
            }
        }
        return headerViolation(context, details);
    }
}

final class ReactiveContentTypeOptionsRule extends AbstractReactiveSecurityRule {

    ReactiveContentTypeOptionsRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-HEAD-003",
                        "X-Content-Type-Options should be set in reactive chains",
                        ReactiveSecurityCategory.HEADERS,
                        "LOW",
                        "Detects chains with security header writers but no ContentTypeOptions writer.",
                        "Enable content-type sniffing prevention via .headers(h -> h.contentTypeOptions(Customizer.withDefaults())).",
                        "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-content-type-options"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (context.applies(chain.hasHeaderWriterWebFilter())
                    && chain.headerWritersObserved()
                    && !chain.hasContentTypeOptionsWriter()) {
                details.add(chain.describe() + " applies security headers without X-Content-Type-Options (nosniff).");
            }
        }
        return headerViolation(context, details);
    }
}

final class ReactiveContentSecurityPolicyRule extends AbstractReactiveSecurityRule {

    ReactiveContentSecurityPolicyRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-HEAD-004",
                "Review Content-Security-Policy enforcement for reactive browser chains",
                ReactiveSecurityCategory.HEADERS,
                "LOW",
                "Reports chains whose Spring Security header writers omit Content-Security-Policy or configure it as report-only. Spring intentionally provides no default because a safe policy depends on application context.",
                "For browser-facing responses, configure a tailored enforcing policy via .headers(h -> h.contentSecurityPolicy(...)); use report-only mode only during a bounded rollout.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-csp"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (!browserLoginChain(context, chain) || !chain.headerWritersObserved()) {
                continue;
            }
            if (!chain.hasCspWriter()) {
                details.add(
                        chain.describe()
                                + " has browser login and Spring Security headers without a Content-Security-Policy; review the documents it serves.");
            } else if (chain.onlyReportOnlyCsp()) {
                details.add(
                        chain.describe()
                                + " configures Content-Security-Policy-Report-Only, which monitors policy violations but does not enforce the policy.");
            }
        }
        return headerViolation(context, details);
    }
}

final class ReactiveHeadersDisabledRule extends AbstractReactiveSecurityRule {

    ReactiveHeadersDisabledRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-HEAD-005",
                "Security headers should not be disabled in reactive chains",
                ReactiveSecurityCategory.HEADERS,
                "MEDIUM",
                "Detects chains with authentication or authorization filters but no HttpHeaderWriterWebFilter, meaning Spring Security's own header protections are absent. A reverse proxy or custom filter may still add equivalent headers.",
                "Do not call .headers(h -> h.disable()) unless the application sets equivalent headers via another mechanism.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            boolean hasSecurityFilters =
                    context.applies(chain.hasAuthorizationWebFilter() || chain.hasAuthenticationFilter());
            if (chain.filtersObserved() && hasSecurityFilters && !chain.hasHeaderWriterWebFilter()) {
                details.add(
                        chain.describe()
                                + " installs authentication/authorization filters but no Spring HttpHeaderWriterWebFilter. Custom filters or proxies may add equivalent delivered headers.");
            }
        }
        return filterViolation(context, details);
    }
}

final class ReactiveWeakHstsPolicyRule extends AbstractReactiveSecurityRule {

    ReactiveWeakHstsPolicyRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-HEAD-006",
                        "Review HSTS max-age values below Spring Security's one-year default",
                        ReactiveSecurityCategory.HEADERS,
                        "LOW",
                        "Detects an HSTS writer configured below Spring Security's one-year default (31,536,000 seconds). RFC 6797 does not mandate a universal minimum.",
                        "Use a shorter rollout only intentionally; otherwise keep Spring Security's Duration.ofDays(365) default and evaluate includeSubDomains separately.",
                        "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-hsts"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (context.applies(chain.hasHstsWriter()) && chain.hasWeakHsts()) {
                details.add(
                        chain.describe()
                                + " configures HSTS with a max-age of "
                                + chain.hstsMaxAgeSeconds()
                                + (chain.hstsMaxAgeSeconds() == 0
                                        ? " seconds, which removes the browser's HSTS policy."
                                        : " seconds, below Spring's one-year default; confirm an intentional rollout (RFC 6797 mandates no universal minimum)."));
            }
        }
        boolean complete = context.required(context.chains().stream()
                .noneMatch(chain -> chain.hasHstsWriter() && chain.hstsMaxAgeSeconds() == null));
        if (details.isEmpty() && !complete) {
            return skipped("HSTS max-age could not be observed.");
        }
        return headerViolation(context, details);
    }
}

final class ReactiveWeakContentSecurityPolicyRule extends AbstractReactiveSecurityRule {

    ReactiveWeakContentSecurityPolicyRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-HEAD-007",
                "Review permissive CSP script execution in reactive chains",
                ReactiveSecurityCategory.HEADERS,
                "LOW",
                "Inspects a supported single enforcing policy's effective script directives, including nonce/hash and strict-dynamic semantics. Framing is assessed separately.",
                "Restrict script execution with application-specific nonce/hash or trusted sources and remove unnecessary eval permissions.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-csp"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        boolean complete = true;
        for (WebFilterChainObservation chain : context.chains()) {
            Boolean weak = chain.weakCspObservation();
            if (context.applies(chain.hasCspDeclaration())) {
                complete &= context.required(weak != null);
            }
            if (Boolean.TRUE.equals(weak)) {
                details.add(chain.describe() + " configures an enforcing CSP with permissive script execution.");
            }
        }
        if (details.isEmpty() && !complete) {
            return skipped("Header-writer details could not be fully observed.");
        }
        return headerViolation(context, details);
    }
}

// ---------------------------------------------------------------------------
// Method security
// ---------------------------------------------------------------------------

final class ReactiveMethodSecurityAnnotationsIgnoredRule extends AbstractReactiveSecurityRule {

    ReactiveMethodSecurityAnnotationsIgnoredRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-METHOD-001",
                "Method security annotations require reactive method security to be enabled",
                ReactiveSecurityCategory.METHOD_SECURITY,
                "HIGH",
                "Detects method-security annotation families (@PreAuthorize, @PostAuthorize, @PreFilter, @PostFilter, @Secured, @RolesAllowed) on reactive beans without matching recognized reactive method-security activation.",
                "Enable @EnableReactiveMethodSecurity and use @PreAuthorize/@PostAuthorize/@PreFilter/@PostFilter on reactive publisher methods. Verify proxy boundaries and invocation behavior separately.",
                "https://docs.spring.io/spring-security/reference/reactive/authorization/method.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.required(context.methodFamiliesKnown())) {
            return skipped("Method-security family metadata is incomplete.");
        }
        context.applies(!context.usedMethodFamilies().isEmpty());
        List<String> disabled = context.usedMethodFamilies().stream()
                .filter(family -> !context.enabledMethodFamilies().contains(family))
                .map(family ->
                        "Method annotations in the " + family + " family are present without recognized activation.")
                .toList();
        return violation(context, disabled);
    }
}

// ---------------------------------------------------------------------------
// Actuator exposure
// ---------------------------------------------------------------------------

final class ReactiveActuatorWildcardExposureRule extends AbstractReactiveSecurityRule {

    ReactiveActuatorWildcardExposureRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-ACT-001",
                "Actuator endpoints should not be exposed with a wildcard",
                ReactiveSecurityCategory.ACTUATOR,
                "HIGH",
                "Reviews wildcard web selection with sensitive endpoint configuration permitted by effective host excludes and access caps. Configuration does not prove endpoint availability or anonymous access.",
                "Explicitly list only the endpoints you need, add excludes, and review management.endpoint.<id>.access for sensitive endpoints.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        String include = context.environment().managementExposureInclude();
        context.applies(context.environment().actuatorObservationComplete());
        if ("*".equals(include) && !context.effectiveSensitiveActuatorExposure().isEmpty()) {
            return violation(
                    context,
                    List.of("Wildcard Actuator web selection permits sensitive endpoint configuration: "
                            + String.join(", ", context.effectiveSensitiveActuatorExposure())
                            + ". Actual endpoint availability and management authorization require separate review."));
        }
        return context.environment().actuatorObservationComplete()
                ? pass()
                : skipped("Effective Actuator configuration could not be fully observed.");
    }
}

final class ReactiveActuatorSensitiveExposureRule extends AbstractReactiveSecurityRule {

    ReactiveActuatorSensitiveExposureRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-ACT-002",
                "Sensitive Actuator endpoints should be explicitly reviewed",
                ReactiveSecurityCategory.ACTUATOR,
                "HIGH",
                "Detects one or more sensitive Actuator endpoints (env, beans, configprops, heapdump, threaddump, shutdown, loggers, mappings) explicitly included in management.endpoints.web.exposure.include.",
                "Restrict sensitive Actuator endpoints to a separate management port, or protect them with authentication/network policies.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        Set<String> exposed = context.effectiveSensitiveActuatorExposure();
        if ("*".equals(context.environment().managementExposureInclude()) && !exposed.isEmpty()) {
            return pass(); // The same endpoint selection is already reported by ACT-001.
        }
        if (exposed.isEmpty()) {
            return context.environment().actuatorObservationComplete()
                    ? pass()
                    : skipped("Effective Actuator configuration could not be fully observed.");
        }
        context.applies(true);
        return violation(
                context,
                List.of("Sensitive Actuator endpoint configuration selected for web exposure: "
                        + String.join(", ", exposed)
                        + ". Verify actual endpoint availability, authentication and restricted network access."));
    }
}

final class ReactiveActuatorAuthorizationReviewRule extends AbstractReactiveSecurityRule {

    ReactiveActuatorAuthorizationReviewRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-ACT-003",
                "Review authorization for broad reactive Actuator exposure",
                ReactiveSecurityCategory.ACTUATOR,
                "MEDIUM",
                "Detects broad Actuator web exposure while every observed application chain omits AuthorizationWebFilter. The advisor cannot prove which chain matches a custom management path or separate management context.",
                "Verify the actual management path/port has explicit authorization or a restricted network path; add an Actuator-specific SecurityWebFilterChain when needed.",
                "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.exposesBeyondHealthAndInfo())) {
            return context.environment().actuatorObservationComplete()
                    ? pass()
                    : skipped("Effective Actuator configuration could not be fully observed.");
        }
        if (context.environment().managementServerPortConfigured()) {
            return skipped("A separate management context's authorization is not observed by application chains.");
        }
        if (context.chains().stream().anyMatch(chain -> !chain.filtersObserved())) {
            return skipped("Web filters could not be observed for every reactive security chain.");
        }
        boolean allChainsObservedWithoutAuthorization = !context.chains().isEmpty()
                && context.chains().stream()
                        .allMatch(chain -> Boolean.FALSE.equals(chain.authorizationFilterPresent()));
        if (allChainsObservedWithoutAuthorization) {
            return violation(
                    context,
                    List.of(
                            "Actuator endpoints beyond health/info are configured for web exposure, and no observed application chain installs AuthorizationWebFilter. Verify management-path authorization separately."));
        }
        return pass();
    }
}

final class ReactiveManagementPortIsolationRule extends AbstractReactiveSecurityRule {

    ReactiveManagementPortIsolationRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-ACT-004",
                        "Consider isolating Actuator endpoints on a separate management port",
                        ReactiveSecurityCategory.ACTUATOR,
                        "INFO",
                        "Detects that sensitive Actuator endpoints are exposed on the same port as the application, without a separate management port configured.",
                        "Consider a separate management listener with explicit network binding/access restrictions. A different port alone is not a firewall.",
                        "https://docs.spring.io/spring-boot/reference/actuator/monitoring.html#actuator.monitoring.customizing-management-server-port"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.exposesBeyondHealthAndInfo())) {
            return context.environment().actuatorObservationComplete()
                    ? pass()
                    : skipped("Effective Actuator configuration could not be fully observed.");
        }
        if (context.environment().managementServerPortConfigured()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "Sensitive Actuator endpoints are exposed on the application's main port. "
                                + "Consider a separate listener and explicit network restrictions; a different port alone is not protection."));
    }
}

final class ReactiveActuatorShowValuesRule extends AbstractReactiveSecurityRule {

    ReactiveActuatorShowValuesRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-ACT-005",
                        "Reactive Actuator env/configprops values must stay sanitized",
                        ReactiveSecurityCategory.ACTUATOR,
                        "HIGH",
                        "Detects a web-exposed env or configprops endpoint whose host configuration sets show-values=always, revealing unsanitized property values to callers.",
                        "Use show-values=never unless callers should see values. Use when-authorized with appropriate roles for authorized disclosure, and verify endpoint authorization separately.",
                        "https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.sanitization"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        if (context.applies(context.environment().managementEnvWebExposed())
                && context.environment().managementEnvShowValuesAlways()) {
            details.add(
                    "Host management.endpoint.env.show-values=always permits unsanitized values for authorized endpoint callers; anonymous reachability is not established.");
        }
        if (context.applies(context.environment().managementConfigPropsWebExposed())
                && context.environment().managementConfigPropsShowValuesAlways()) {
            details.add(
                    "Host management.endpoint.configprops.show-values=always permits unsanitized values for endpoint callers; anonymous reachability is not established.");
        }
        if (details.isEmpty() && !context.environment().actuatorObservationComplete()) {
            return skipped("Effective Actuator configuration could not be fully observed.");
        }
        return violation(context, details);
    }
}

// ---------------------------------------------------------------------------
// OAuth2 / JWT
// ---------------------------------------------------------------------------

final class ReactiveJwtStaticKeyRule extends AbstractReactiveSecurityRule {

    ReactiveJwtStaticKeyRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-OAUTH2-002",
                "Review rotation for reactive JWT static public keys",
                ReactiveSecurityCategory.OAUTH2,
                "INFO",
                "Detects the supported spring.security.oauth2.resourceserver.jwt.public-key-location configuration. Static verification keys are valid but require an explicit rotation process.",
                "Document an out-of-band rotation process for this supported static trust anchor; remote JWKS is optional. Custom decoder behavior is not established by these properties.",
                "https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (context.applies(context.environment().oauth2JwtStaticPublicKeyConfigured())) {
            return violation(
                    context,
                    List.of(
                            "spring.security.oauth2.resourceserver.jwt.public-key-location declares a supported static verification key; review its out-of-band rotation process. Custom decoder settings are not inferred."));
        }
        return pass();
    }
}

final class ReactiveInsecureJwtMetadataUrlRule extends AbstractReactiveSecurityRule {

    ReactiveInsecureJwtMetadataUrlRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-OAUTH2-003",
                "JWT issuer URI and JWKS URI should use HTTPS in reactive applications",
                ReactiveSecurityCategory.OAUTH2,
                "HIGH",
                "Detects spring.security.oauth2.resourceserver.jwt.issuer-uri or jwk-set-uri configured with a plain HTTP URL in a production profile.",
                "Use https:// for all issuer-uri and jwk-set-uri values in non-development environments.",
                "https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        if (context.environment().oauth2JwtIssuerUsesPlainHttp()) {
            details.add("spring.security.oauth2.resourceserver.jwt.issuer-uri uses plain HTTP; switch to HTTPS.");
        }
        if (context.environment().oauth2JwtJwkSetUsesPlainHttp()) {
            details.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri uses plain HTTP; switch to HTTPS.");
        }
        return violation(context, details);
    }
}

final class ReactiveInsecureOpaqueTokenIntrospectionUrlRule extends AbstractReactiveSecurityRule {

    ReactiveInsecureOpaqueTokenIntrospectionUrlRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-OAUTH2-004",
                "Opaque-token introspection must use HTTPS in reactive production applications",
                ReactiveSecurityCategory.OAUTH2,
                "HIGH",
                "Detects spring.security.oauth2.resourceserver.opaquetoken.introspection-uri configured with plain HTTP in a production profile. RFC 7662 requires TLS for introspection because access tokens and authorization metadata cross this channel.",
                "Use an https:// introspection URI and validate the authorization server certificate.",
                "https://www.rfc-editor.org/rfc/rfc7662.html#section-4"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())
                || !context.environment().oauth2OpaqueTokenIntrospectionUsesPlainHttp()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri uses plain HTTP; RFC 7662 requires TLS."));
    }
}

final class ReactiveInsecureOAuth2ClientEndpointRule extends AbstractReactiveSecurityRule {

    ReactiveInsecureOAuth2ClientEndpointRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-OAUTH2-005",
                "OAuth2 client provider endpoints must use HTTPS in reactive production applications",
                ReactiveSecurityCategory.OAUTH2,
                "HIGH",
                "Detects a production profile with a registration-linked spring.security.oauth2.client.provider.<id> issuer-uri, authorization-uri, token-uri, jwk-set-uri or user-info-uri using plain HTTP. Only property names are reported.",
                "Use HTTPS for every OAuth2 client provider endpoint and keep certificate validation enabled; reserve HTTP providers for isolated local development.",
                "https://www.rfc-editor.org/rfc/rfc6749.html#section-3.2"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())) {
            return pass();
        }
        return violation(
                context,
                context.environment().oauth2ClientPlainHttpEndpoints().stream()
                        .sorted()
                        .map(key -> key + " uses plain HTTP.")
                        .toList());
    }
}

final class ReactiveJwtAudienceValidationRule extends AbstractReactiveSecurityRule {

    ReactiveJwtAudienceValidationRule() {
        super(
                new ReactiveSecurityRuleDefinition(
                        "SEC-RXF-OAUTH2-006",
                        "Validate the JWT audience claim in reactive resource servers",
                        ReactiveSecurityCategory.OAUTH2,
                        "INFO",
                        "Reviews explicit audience configuration (spring.security.oauth2.resourceserver.jwt.audiences) for an observed NimbusReactiveJwtDecoder or SupplierReactiveJwtDecoder. Custom decoders and unrelated validator beans do not establish audience behavior.",
                        "For Boot-managed reactive JWT validation configure spring.security.oauth2.resourceserver.jwt.audiences. For a custom ReactiveJwtDecoder attach the appropriate audience OAuth2TokenValidator directly.",
                        "https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html#webflux-oauth2resourceserver-jwt-validation"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(!context.reactiveJwtDecoderTypes().isEmpty())) {
            return pass();
        }
        boolean hasStandardDecoder = context.reactiveJwtDecoderTypes().stream()
                .anyMatch(ReactiveJwtAudienceValidationRule::isStandardDecoder);
        boolean allStandard = context.reactiveJwtDecoderTypes().stream()
                .allMatch(ReactiveJwtAudienceValidationRule::isStandardDecoder);
        if (!context.required(hasStandardDecoder && allStandard)) {
            if (!hasStandardDecoder) {
                return skipped(
                        "Active standard reactive JWT decoder metadata is unavailable; custom validation remains unknown.");
            }
        }
        if (context.environment().oauth2JwtAudiencesConfigured()) {
            return pass();
        }
        return violation(
                context,
                List.of(
                        "Observed reactive JWT decoder has no explicit audiences setting; review token recipient validation for this API."));
    }

    private static boolean isStandardDecoder(String type) {
        return "org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder".equals(type)
                || "NimbusReactiveJwtDecoder".equals(type)
                || "org.springframework.security.oauth2.jwt.SupplierReactiveJwtDecoder".equals(type)
                || "SupplierReactiveJwtDecoder".equals(type);
    }
}

// ---------------------------------------------------------------------------
// Configuration hygiene
// ---------------------------------------------------------------------------

final class ReactiveHttpsEnforcementRule extends AbstractReactiveSecurityRule {

    @Override
    boolean usesChainEvidence() {
        return true;
    }

    ReactiveHttpsEnforcementRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CONFIG-002",
                "Review HTTPS enforcement for reactive production applications",
                ReactiveSecurityCategory.CONFIGURATION,
                "LOW",
                "Reviews production chains without observed direct server TLS or a known unconditional chain-local HTTPS redirect. Forwarded-header handling does not prove TLS enforcement; external ingress remains unobserved.",
                "Confirm upstream TLS enforcement explicitly or configure direct server TLS / chain-local HTTPS redirects. Forwarded headers alone do not establish enforcement.",
                "https://docs.spring.io/spring-security/reference/reactive/exploits/http.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())) {
            return pass();
        }
        if (context.isTlsConfigured()) {
            return pass();
        }
        if (!context.environment().globalTlsObserved()) {
            return skipped("Direct server TLS configuration could not be established.");
        }
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (chain.filtersObserved() && !chain.hasHttpsRedirectFilter()) {
                details.add(
                        chain.describe()
                                + " has no observed direct TLS or unconditional HTTPS redirect. Verify external ingress enforcement separately; forwarding is not proof of TLS.");
            }
        }
        return filterViolation(context, details);
    }
}

final class ReactiveHardcodedSecretPropertyRule extends AbstractReactiveSecurityRule {

    ReactiveHardcodedSecretPropertyRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CONFIG-003",
                "Credentials or secrets should not be hardcoded in application properties",
                ReactiveSecurityCategory.CONFIGURATION,
                "HIGH",
                "Reviews credential-shaped keys with literal values in supported local application configuration sources. External providers, metadata settings and placeholders are not evidence of hardcoding. Only bounded property names are reported.",
                "Move secrets to environment variables, a secrets manager, Spring Cloud Vault, or another externalization mechanism.",
                "https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        Set<String> suspected = context.suspectedHardcodedSecretKeys();
        context.applies(true);
        if (suspected.isEmpty()) {
            return pass();
        }
        List<String> details = new ArrayList<>();
        for (String key : suspected) {
            details.add("Property key '" + key + "' appears to hold a literal credential (value not shown).");
        }
        return violation(context, details);
    }
}

final class ReactiveSecurityDebugLoggingProductionRule extends AbstractReactiveSecurityRule {

    ReactiveSecurityDebugLoggingProductionRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-CONFIG-004",
                "Spring Security DEBUG or TRACE logging should not run in production",
                ReactiveSecurityCategory.CONFIGURATION,
                "MEDIUM",
                "Detects DEBUG- or TRACE-level logging configured for Spring Security packages while a production profile is active.",
                "Set logging.level.org.springframework.security to INFO or WARN in the production profile.",
                "https://docs.spring.io/spring-security/reference/reactive/index.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        if (!context.applies(context.isProductionProfileActive())) {
            return pass();
        }
        String level = context.environment().securityLoggingLevel();
        if (level != null && ("DEBUG".equalsIgnoreCase(level.trim()) || "TRACE".equalsIgnoreCase(level.trim()))) {
            return violation(
                    context,
                    List.of("Spring Security logging is set to "
                            + level.trim().toUpperCase(java.util.Locale.ROOT)
                            + " while a production profile is active."));
        }
        return pass();
    }
}

final class ReactiveForwardedHeadersProxyTrustRule extends AbstractReactiveSecurityRule {

    ReactiveForwardedHeadersProxyTrustRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-PROXY-001",
                "Restrict forwarded-header trust to verified reverse proxies in reactive applications",
                ReactiveSecurityCategory.CONFIGURATION,
                "LOW",
                "Reviews server.request.header.forwarded.strategy (web-server, framework) and server.forward-headers-strategy (native, framework), escalating to MEDIUM when trusted/internal proxy patterns match arbitrary public IPs.",
                "Ensure untrusted clients cannot reach the application directly or spoof Forwarded / X-Forwarded-* headers, and restrict proxy trust patterns to actual ingress CIDR ranges.",
                "https://docs.spring.io/spring-boot/how-to/webserver.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        String strategy = context.environment().forwardedHeadersStrategy();
        if (!context.applies(strategy != null)) {
            return pass();
        }
        if (context.environment().trustedProxiesMatchAllIps()) {
            return violation(
                    context,
                    ReactiveSecuritySupport.MEDIUM,
                    List.of(
                            "Forwarded-header strategy '" + strategy
                                    + "' is paired with an internal/trusted proxy pattern matching all IPs; any direct caller can spoof scheme, host, and client IP."));
        }
        return violation(
                context,
                ReactiveSecuritySupport.LOW,
                List.of(
                        "Forwarded-header strategy '" + strategy
                                + "' trusts Forwarded / X-Forwarded-* headers; restrict direct network access and proxy trust to verified reverse proxies."));
    }
}

// ---------------------------------------------------------------------------
// Session management
// ---------------------------------------------------------------------------

final class ReactiveMixedBearerAndLoginRule extends AbstractReactiveSecurityRule {

    ReactiveMixedBearerAndLoginRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-SESSION-001",
                "Review reactive chains that mix bearer-token and browser login filters",
                ReactiveSecurityCategory.SESSION,
                "LOW",
                "Detects a chain with both Spring Security's bearer-token converter and an observed OAuth2 login or formLogin() filter. OAuth2 client grants alone are not login. This mixed topology may be intentional; filter presence does not prove SecurityContext persistence.",
                "Prefer separate ordered SecurityWebFilterChain beans for browser login and resource-server paths. For a pure bearer chain, use securityContextRepository(NoOpServerSecurityContextRepository.getInstance()); WebFlux has no SessionCreationPolicy API.",
                "https://docs.spring.io/spring-security/reference/reactive/authentication/index.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        List<String> details = new ArrayList<>();
        for (WebFilterChainObservation chain : context.chains()) {
            if (context.applies(chain.bearerTokenAuthentication()) && chain.hasObservedInteractiveLoginFilter()) {
                details.add(
                        chain.describe()
                                + " configures both bearer-token authentication and an OAuth2/OIDC or formLogin() browser filter; review whether separate chains would express the two security models more safely.");
            }
        }
        boolean complete =
                context.required(context.chains().stream().allMatch(WebFilterChainObservation::authenticationObserved));
        if (details.isEmpty() && !complete) {
            return skipped("Authentication converter metadata is unsupported.");
        }
        return filterViolation(context, details);
    }
}

final class ReactiveSessionCookieSecureRule extends AbstractReactiveSecurityRule {

    ReactiveSessionCookieSecureRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-SESSION-002",
                "Reactive session cookie should set the Secure flag",
                ReactiveSecurityCategory.SESSION,
                "MEDIUM",
                "Reviews production interactive-login reactive chains without direct TLS or chain-local HTTPS redirects whose WebSession cookie is not forced Secure, and flags explicit server.reactive.session.cookie.secure=false at LOW outside production.",
                "Set server.reactive.session.cookie.secure=true when TLS terminates before the application, and avoid setting secure=false.",
                "https://docs.spring.io/spring-boot/reference/web/reactive.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        boolean anyLogin =
                context.chains().stream().anyMatch(WebFilterChainObservation::hasObservedInteractiveLoginFilter);
        if (!anyLogin) {
            boolean complete = context.required(context.chains().stream()
                    .allMatch(chain -> chain.filtersObserved() && chain.authenticationObserved()));
            return complete ? pass() : skipped("Authentication converter or web filter metadata is unsupported.");
        }
        boolean allLoginRedirect = context.chains().stream()
                .filter(WebFilterChainObservation::hasObservedInteractiveLoginFilter)
                .allMatch(WebFilterChainObservation::hasHttpsRedirectFilter);
        boolean production = context.isProductionProfileActive();
        Boolean secure = context.environment().reactiveSessionCookieSecure();
        if (context.isTlsConfigured() || allLoginRedirect) {
            context.applies(production || Boolean.FALSE.equals(secure));
            return pass();
        }
        if (!context.required(context.environment().globalTlsObserved())) {
            context.applies(production || Boolean.FALSE.equals(secure));
            return skipped("Direct server TLS configuration could not be established.");
        }
        if (!context.applies(production || Boolean.FALSE.equals(secure))) {
            return pass();
        }
        if (!production) {
            return violation(
                    context,
                    ReactiveSecuritySupport.LOW,
                    List.of(
                            "server.reactive.session.cookie.secure is explicitly false; remove it or set it to true before deploying over HTTPS."));
        }
        if (Boolean.TRUE.equals(secure)) {
            return pass();
        }
        return violation(
                context,
                ReactiveSecuritySupport.MEDIUM,
                List.of(
                        Boolean.FALSE.equals(secure)
                                ? "No direct TLS is configured and server.reactive.session.cookie.secure is explicitly false."
                                : "No direct TLS is configured and server.reactive.session.cookie.secure is not forced true; behind a TLS-terminating proxy WebFlux sees plain HTTP requests."));
    }
}

final class ReactiveSessionCookieHttpOnlyRule extends AbstractReactiveSecurityRule {

    ReactiveSessionCookieHttpOnlyRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-SESSION-003",
                "Reactive session cookie should set the HttpOnly flag",
                ReactiveSecurityCategory.SESSION,
                "MEDIUM",
                "Detects server.reactive.session.cookie.http-only=false on reactive applications with interactive browser login, exposing the WebSession cookie to JavaScript.",
                "Keep server.reactive.session.cookie.http-only=true to mitigate cookie theft via XSS.",
                "https://docs.spring.io/spring-boot/reference/web/reactive.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        boolean anyLogin =
                context.chains().stream().anyMatch(WebFilterChainObservation::hasObservedInteractiveLoginFilter);
        if (!anyLogin) {
            boolean complete = context.required(context.chains().stream()
                    .allMatch(chain -> chain.filtersObserved() && chain.authenticationObserved()));
            return complete ? pass() : skipped("Authentication converter or web filter metadata is unsupported.");
        }
        context.applies(true);
        if (Boolean.FALSE.equals(context.environment().reactiveSessionCookieHttpOnly())) {
            return violation(context, List.of("server.reactive.session.cookie.http-only is explicitly false."));
        }
        return pass();
    }
}

final class ReactiveSessionCookieSameSiteRule extends AbstractReactiveSecurityRule {

    ReactiveSessionCookieSameSiteRule() {
        super(new ReactiveSecurityRuleDefinition(
                "SEC-RXF-SESSION-004",
                "Review SameSite=None on the reactive session cookie",
                ReactiveSecurityCategory.SESSION,
                "LOW",
                "Reviews explicit server.reactive.session.cookie.same-site=none when interactive browser login is active, escalating to MEDIUM when paired with server.reactive.session.cookie.secure=false.",
                "Keep None only for intentional cross-site delivery with Secure and CSRF protection; otherwise use Lax or Strict.",
                "https://docs.spring.io/spring-boot/reference/web/reactive.html"));
    }

    @Override
    SecurityRuleResultDto evaluateRule(ReactiveSecurityContext context) {
        boolean anyLogin =
                context.chains().stream().anyMatch(WebFilterChainObservation::hasObservedInteractiveLoginFilter);
        if (!anyLogin) {
            boolean complete = context.required(context.chains().stream()
                    .allMatch(chain -> chain.filtersObserved() && chain.authenticationObserved()));
            return complete ? pass() : skipped("Authentication converter or web filter metadata is unsupported.");
        }
        context.applies(true);
        String sameSite = context.environment().reactiveSessionCookieSameSite();
        if (sameSite == null || !"none".equalsIgnoreCase(sameSite.trim())) {
            return pass();
        }
        if (Boolean.FALSE.equals(context.environment().reactiveSessionCookieSecure())) {
            return violation(
                    context,
                    ReactiveSecuritySupport.MEDIUM,
                    List.of(
                            "server.reactive.session.cookie.same-site=none is paired with server.reactive.session.cookie.secure=false; browsers reject SameSite=None cookies without Secure."));
        }
        return violation(
                context,
                ReactiveSecuritySupport.LOW,
                List.of(
                        "server.reactive.session.cookie.same-site=none sends the reactive session cookie on cross-site requests; confirm cross-site delivery is intended."));
    }
}
