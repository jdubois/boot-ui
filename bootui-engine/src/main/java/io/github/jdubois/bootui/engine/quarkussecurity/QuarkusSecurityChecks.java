package io.github.jdubois.bootui.engine.quarkussecurity;

import io.github.jdubois.bootui.core.dto.AdvisorEvidenceDto;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector;
import io.github.jdubois.bootui.engine.security.CspPolicy;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;
import io.github.jdubois.bootui.engine.support.DetailText;
import io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint;
import io.github.jdubois.bootui.spi.QuarkusSecurityEvidence;
import io.github.jdubois.bootui.spi.QuarkusSecurityPermission;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The fixed Quarkus-native security ruleset (see {@code docs/QUARKUS-CHECKS.md}). Each rule inspects the
 * neutral {@link QuarkusSecuritySnapshot} and, when triggered, emits one {@link SecurityRuleResultDto}
 * with status {@code VIOLATION}. The full set evaluated is {@link #ruleCount()}; only violations are returned.
 */
final class QuarkusSecurityChecks {

    /**
     * Rule IDs that were removed from the catalogue. They stay reserved so existing dismissals never silently apply
     * to a different check; see docs/QUARKUS-CHECKS.md.
     */
    static final Set<String> RETIRED_RULES = Set.of(
            "QS-AUTH-005",
            "QS-AUTH-006",
            "QS-AUTH-011",
            "QS-AUTHZ-003",
            "QS-TLS-002",
            "QS-CORS-003",
            "QS-CORS-004",
            "QS-CORS-005",
            "QS-HDR-007",
            "QS-HDR-008",
            "QS-MGMT-002");

    static final Set<String> RETIRED_RULE_IDS = RETIRED_RULES;

    private static final String VIOLATION = "VIOLATION";
    /** Every rule these checks evaluate, in catalogue order; docs/QUARKUS-CHECKS.md documents each. */
    private static final List<String> RULE_IDS = List.of(
            "QS-AUTH-001",
            "QS-AUTH-002",
            "QS-AUTH-003",
            "QS-AUTH-004",
            "QS-AUTH-007",
            "QS-AUTH-008",
            "QS-AUTH-009",
            "QS-AUTH-010",
            "QS-AUTH-012",
            "QS-AUTH-013",
            "QS-AUTHZ-001",
            "QS-AUTHZ-002",
            "QS-AUTHZ-004",
            "QS-AUTHZ-005",
            "QS-CFG-001",
            "QS-CORS-001",
            "QS-CORS-002",
            "QS-DEV-001",
            "QS-DEV-002",
            "QS-DEV-003",
            "QS-GRAPHQL-001",
            "QS-GRPC-001",
            "QS-HDR-001",
            "QS-HDR-002",
            "QS-HDR-003",
            "QS-HDR-004",
            "QS-HDR-005",
            "QS-HDR-006",
            "QS-MGMT-001",
            "QS-MGMT-003",
            "QS-MGMT-004",
            "QS-MSG-001",
            "QS-OIDC-001",
            "QS-OIDC-002",
            "QS-OIDC-003",
            "QS-OIDC-004",
            "QS-OIDC-005",
            "QS-OIDC-006",
            "QS-OIDC-007",
            "QS-PROXY-001",
            "QS-SESSION-001",
            "QS-SESSION-002",
            "QS-SESSION-003",
            "QS-SESSION-004",
            "QS-TLS-001",
            "QS-TLS-003",
            "QS-TLS-004",
            "QS-TLS-005",
            "QS-TLS-006");

    private static final int RULE_COUNT = RULE_IDS.size();
    private static final String GUIDES = "https://quarkus.io/version/3.33/guides/";
    private static final Pattern MAX_AGE = Pattern.compile("max-age\\s*=\\s*(\\d+|\"\\d+\")");
    private static final long HSTS_MIN_MAX_AGE = 31536000L;

    private final AdvisorViolationCollector collector;
    private final Set<String> unknownRules;
    private final Set<String> violationOnlyRules;

    private QuarkusSecurityChecks(AdvisorViolationCollector collector, QuarkusSecurityEvidence evidence) {
        this.collector = collector;
        this.unknownRules = new HashSet<>(evidence.unknownRules());
        this.unknownRules.removeAll(RETIRED_RULES);
        this.violationOnlyRules = new HashSet<>(evidence.violationOnlyRules());
        this.violationOnlyRules.removeAll(RETIRED_RULES);
    }

    static int ruleCount() {
        return RULE_COUNT;
    }

    static List<String> ruleIds() {
        return RULE_IDS;
    }

    static List<SecurityRuleResultDto> evaluate(QuarkusSecuritySnapshot s) {
        return evaluateObserved(s).findings();
    }

    record Evaluation(List<SecurityRuleResultDto> findings, AdvisorEvidenceDto evidence) {}

    private static final class Observations {
        private final Set<String> completed = new HashSet<>();
        private final Set<String> unknown;
        private final List<String> limitations = new ArrayList<>();

        Observations(QuarkusSecuritySnapshot snapshot) {
            unknown = new HashSet<>(snapshot.evidence().unknownRules());
            unknown.removeAll(RETIRED_RULES);
            if (!snapshot.evidence().incomplete().isEmpty()
                    || !snapshot.evidence().failures().isEmpty()) {
                limitations.add("Some Quarkus security observations are incomplete or failed.");
            }
        }

        boolean check(String id, boolean applicable) {
            return check(id, applicable, true);
        }

        boolean check(String id, boolean applicable, boolean known) {
            if (!known) unknown.add(id);
            if (applicable && known && !unknown.contains(id)) completed.add(id);
            return applicable;
        }

        void unknown(String id) {
            unknown.add(id);
        }

        boolean endpoints(String id, boolean enabled, QuarkusSecuritySnapshot snapshot) {
            boolean targets = snapshot.endpointCount() > 0
                    || !snapshot.evidence().endpoints().isEmpty();
            boolean known = !targets
                    || (snapshot.evidence().endpointMetadata()
                            && !snapshot.evidence().incomplete().contains("REST endpoint metadata")
                            && snapshot.evidence().endpoints().stream()
                                    .allMatch(endpoint -> endpoint.access() != QuarkusSecurityEndpoint.Access.UNKNOWN));
            check(id, enabled && targets, known);
            return enabled;
        }

        AdvisorEvidenceDto evidence(boolean hasFindings) {
            completed.removeAll(unknown);
            unknown.stream()
                    .sorted()
                    .forEach(id -> limitations.add(id + ": Required security observations are unavailable."));
            return new AdvisorEvidenceDto(hasFindings || !completed.isEmpty(), limitations.isEmpty(), limitations);
        }
    }

    static Evaluation evaluateObserved(QuarkusSecuritySnapshot s) {
        return evaluateObserved(s, null);
    }

    static Evaluation evaluateObserved(QuarkusSecuritySnapshot s, AdvisorViolationCollector collector) {
        return new QuarkusSecurityChecks(collector, s.evidence()).evaluateRules(s);
    }

    private Evaluation evaluateRules(QuarkusSecuritySnapshot s) {
        List<SecurityRuleResultDto> v = new ArrayList<>();
        Observations observations = new Observations(s);

        boolean auth001Reported = false;
        if (observations.check(
                        "QS-AUTH-001",
                        s.endpointCount() > 0,
                        s.endpointCount() == 0 || s.evidence().endpointMetadata())
                && !s.anyAuthMechanism()
                && !hasProtectivePolicy(s.permissions(), observations, "QS-AUTH-001")
                && s.protectiveAnnotationCount() == 0
                && !s.defaultRolesAllowed()
                && !s.denyUnannotatedEndpoints()) {
            auth001Reported = !unknownRules.contains("QS-AUTH-001");
            v.add(rule(
                    "QS-AUTH-001",
                    "No authentication mechanism configured",
                    "Authentication",
                    "HIGH",
                    "No OIDC, JWT, basic, form, or mTLS authentication is configured and no protective"
                            + " permission policy, default role, or authorization annotation was found.",
                    1,
                    List.of("authentication mechanisms and protective authorization controls absent"),
                    "Add an authentication mechanism and protect endpoints with a permission policy or"
                            + " @RolesAllowed/@PermissionsAllowed."));
        }
        if (observations.check("QS-AUTH-002", s.basicAuth()) && "enabled".equals(s.insecureRequests())) {
            v.add(rule(
                    "QS-AUTH-002",
                    "Basic authentication without TLS",
                    "Authentication",
                    "HIGH",
                    "Basic auth is enabled while the listener accepts plain HTTP. Credentials submitted on that"
                            + " listener would not be transport encrypted; ingress policy is not observed.",
                    1,
                    List.of("quarkus.http.auth.basic=true, quarkus.http.insecure-requests=enabled"),
                    "Set quarkus.http.insecure-requests=redirect and configure TLS."));
        }
        if (observations.check("QS-AUTH-003", s.formAuth()) && !s.csrfPresent()) {
            boolean relaxedSameSite = s.formCookieSameSiteNone() || s.formCookieSameSiteLax();
            String sameSite = s.formCookieSameSiteNone() ? "none" : "lax";
            v.add(rule(
                    "QS-AUTH-003",
                    "Review form authentication CSRF defenses",
                    "Authentication",
                    relaxedSameSite ? "MEDIUM" : "LOW",
                    relaxedSameSite
                            ? "Cookie-based form authentication weakens cookie-same-site to "
                                    + sameSite
                                    + " while the standard CSRF extension is absent or verification is disabled."
                                    + " Custom defenses and request coverage are not observed."
                            : "Cookie-based form authentication is enabled, but the standard CSRF extension is absent"
                                    + " or verification is disabled. Custom defenses and request coverage are not"
                                    + " observed.",
                    1,
                    List.of(
                            relaxedSameSite
                                    ? "quarkus.http.auth.form.enabled=true, cookie-same-site="
                                            + sameSite
                                            + ", quarkus-rest-csrf absent"
                                    : "quarkus.http.auth.form.enabled=true, quarkus-rest-csrf absent"),
                    "Add the io.quarkus:quarkus-rest-csrf extension and embed the CSRF token in forms."));
        }
        if (observations.check("QS-AUTH-012", s.formAuth()) && "enabled".equals(s.insecureRequests())) {
            v.add(rule(
                    "QS-AUTH-012",
                    "Form authentication without TLS",
                    "Authentication",
                    "HIGH",
                    "Form authentication is enabled while insecure HTTP requests are accepted, exposing submitted"
                            + " credentials to passive network observers and active interception.",
                    1,
                    List.of("quarkus.http.auth.form.enabled=true, quarkus.http.insecure-requests=enabled"),
                    "Set quarkus.http.insecure-requests=redirect (or disabled) and configure TLS."));
        }
        if (observations.check("QS-AUTH-004", s.jwtConfigured()) && !s.jwtIssuerConfigured()) {
            v.add(rule(
                    "QS-AUTH-004",
                    "JWT verification without an expected issuer",
                    "Authentication",
                    "MEDIUM",
                    "SmallRye JWT verification is configured without mp.jwt.verify.issuer, so tokens from any"
                            + " issuer signed with a trusted key are accepted.",
                    1,
                    List.of("mp.jwt.verify.publickey* set, mp.jwt.verify.issuer absent"),
                    "Set mp.jwt.verify.issuer to the expected token issuer."));
        }
        if (observations.check("QS-AUTH-007", s.embeddedUsersEnabled())) {
            v.add(rule(
                    "QS-AUTH-007",
                    "Embedded identity store enabled for production",
                    "Authentication",
                    "MEDIUM",
                    "Supported local prod declarations enable the embedded identity store; %dev/%test-only"
                            + " declarations do not. This reviews configuration, not a running production deployment.",
                    1,
                    List.of("quarkus.security.users.embedded.enabled=true (prod or base declaration)"),
                    "Use quarkus-elytron-security-jdbc/oidc for real deployments; keep embedded users to %dev/%test."));
        }
        if (observations.check("QS-AUTH-013", s.embeddedUsersEnabled()) && s.embeddedUsersPlainText()) {
            v.add(rule(
                    "QS-AUTH-013",
                    "Embedded users stored with plain-text passwords",
                    "Authentication",
                    "HIGH",
                    "Supported local prod declarations make the embedded identity store accept plain-text"
                            + " passwords. Quarkus defaults this setting to false and otherwise expects digest hashes"
                            + " derived from the username, realm, and password.",
                    1,
                    List.of("quarkus.security.users.embedded.plain-text=true (prod or base declaration)"),
                    "Use an identity provider or a supported adaptive password-hashing store for production;"
                            + " the embedded store's legacy digest default is not modern password-storage advice."));
        }
        if (observations.check("QS-AUTH-008", s.jwtConfigured()) && !s.jwtAudiencesConfigured()) {
            v.add(rule(
                    "QS-AUTH-008",
                    "JWT verification without audience validation",
                    "Authentication",
                    "MEDIUM",
                    "SmallRye JWT verification is configured without mp.jwt.verify.audiences, so a token minted"
                            + " for a different client/service by the same trusted issuer is still accepted.",
                    1,
                    List.of("mp.jwt.verify.publickey* set, mp.jwt.verify.audiences absent"),
                    "Set mp.jwt.verify.audiences to this service's expected audience(s)."));
        }
        if (observations.check("QS-AUTH-009", s.jwtConfigured()) && s.jwtInlinePublicKey()) {
            v.add(rule(
                    "QS-AUTH-009",
                    "Review static JWT trust-anchor rotation",
                    "Authentication",
                    "INFO",
                    "The configured verification trust anchor is static. This is supported and may rotate out"
                            + " of band; review its operational replacement process.",
                    1,
                    List.of("mp.jwt.verify.publickey set"),
                    "Document and test trust-anchor rotation; remote JWKS is optional, not inherently safer."));
        }
        if (observations.check("QS-AUTH-010", s.jdbcClearPasswordMapperEnabled())) {
            v.add(rule(
                    "QS-AUTH-010",
                    "JDBC identity store using clear-text password mapper",
                    "Authentication",
                    "HIGH",
                    "A quarkus-elytron-security-jdbc principal-query uses the clear-password mapper, meaning"
                            + " passwords are compared/stored in plain text rather than hashed.",
                    1,
                    List.of("principal-query *.clear-password-mapper.enabled=true"),
                    "Switch to bcrypt-password-mapper (or another hashing mapper) and re-hash stored passwords."));
        }
        boolean authz001Reported = false;
        if (observations.check(
                        "QS-AUTHZ-001",
                        s.endpointCount() > 0 && s.anyAuthMechanism(),
                        s.endpointCount() == 0 || s.evidence().endpointMetadata())
                && !hasProtectivePolicy(s.permissions(), observations, "QS-AUTHZ-001")
                && s.protectiveAnnotationCount() == 0
                && !s.defaultRolesAllowed()
                && !s.denyUnannotatedEndpoints()) {
            authz001Reported = !unknownRules.contains("QS-AUTHZ-001");
            v.add(rule(
                    "QS-AUTHZ-001",
                    "No path or role authorization",
                    "Authorization",
                    "HIGH",
                    "An auth mechanism exists but no permission policies or authorization annotations restrict any endpoint.",
                    1,
                    List.of("no protective permission policy, default role, or authorization annotation"),
                    "Add @RolesAllowed/@PermissionsAllowed/@Authenticated or a permission policy with"
                            + " policy=authenticated."));
        }
        List<String> permitAll = new ArrayList<>();
        for (QuarkusSecurityPermission p : s.permissions()) {
            observations.check("QS-AUTHZ-002", true, p.knownPolicy());
            if ("permit".equals(p.policy())
                    && isBroadPath(p.paths())
                    && appliesToAllMethods(p.methods())
                    && p.knownPolicy()
                    && "all".equals(p.appliesTo())
                    && !p.shared()) {
                permitAll.add(p.name() + " (" + (p.paths() == null ? "/*" : p.paths()) + ")");
            }
        }
        if (!permitAll.isEmpty()) {
            v.add(rule(
                    "QS-AUTHZ-002",
                    "Permission policy permits all paths",
                    "Authorization",
                    "INFO",
                    "A permission mapping declares a public default at /*. More specific or shared mappings,"
                            + " endpoint annotations and REST defaults can still restrict requests.",
                    permitAll.size(),
                    permitAll,
                    "Scope the path, or use policy=authenticated/roles instead of permit."));
        }
        boolean partialAuthorization = hasNonPermitPolicy(s.permissions()) || s.protectiveAnnotationCount() > 0;
        if (observations.endpoints(
                        "QS-AUTHZ-004", (s.anyAuthMechanism() || partialAuthorization) && !auth001Reported, s)
                && !s.denyUnannotatedEndpoints()
                && !s.defaultRolesAllowed()) {
            UncoveredEndpoints uncovered = uncoveredEndpoints(s, observations);
            if (uncovered.count() > 0) {
                if (!uncovered.details().isEmpty() && canRetainProvenUncoveredEndpoints(s)) {
                    unknownRules.remove("QS-AUTHZ-004");
                }
                v.add(rule(
                        "QS-AUTHZ-004",
                        "No deny-by-default for unannotated endpoints",
                        "Authorization",
                        "MEDIUM",
                        "Declared REST endpoints lack a restrictive annotation or supported matching path policy."
                                + " Review their public intent; this is not an executed authorization decision.",
                        uncovered.count(),
                        List.of(uncovered.count() + " declared endpoint(s) without a supported restriction"),
                        "Set quarkus.security.jaxrs.deny-unannotated-endpoints=true and mark public endpoints @PermitAll.",
                        uncovered.details()));
            }
        }
        if (observations.check("QS-AUTHZ-005", !s.invalidProdPermissionPaths().isEmpty())) {
            v.add(rule(
                    "QS-AUTHZ-005",
                    "Production HTTP permission path uses unsupported /** wildcard",
                    "Authorization",
                    "MEDIUM",
                    "A supported production quarkus.http.auth.permission.<name>.paths declaration ends in /**."
                            + " Quarkus ImmutablePathMatcher supports only a single trailing /* or /*/ wildcard and"
                            + " fails at production startup with ConfigurationException when /** is used.",
                    s.invalidProdPermissionPaths().size(),
                    s.invalidProdPermissionPaths(),
                    "Replace trailing /** with /* in quarkus.http.auth.permission.<name>.paths."));
        }
        if (observations.check("QS-TLS-001", true, s.insecureRequests() != null)
                && "enabled".equals(s.insecureRequests())) {
            v.add(rule(
                    "QS-TLS-001",
                    "Insecure requests enabled",
                    "Transport",
                    "LOW",
                    "quarkus.http.insecure-requests=enabled serves plain HTTP. Acceptable in local dev or behind a"
                            + " TLS-terminating proxy; risky if exposed directly.",
                    1,
                    List.of("quarkus.http.insecure-requests=enabled"),
                    "Prefer redirect once TLS is available, or document the terminating proxy."));
        }
        List<String> trustAllDeclarations = !s.tlsTrustAllDeclarations().isEmpty()
                ? s.tlsTrustAllDeclarations()
                : s.tlsTrustAll() ? List.of("quarkus.tls.trust-all=true (default or a named bucket)") : List.of();
        if (observations.check("QS-TLS-003", !trustAllDeclarations.isEmpty())) {
            boolean onlyUnreferencedNamedBuckets =
                    trustAllDeclarations.stream().allMatch(QuarkusSecuritySnapshot::isUnreferencedTlsBucketSample);
            v.add(rule(
                    "QS-TLS-003",
                    "TLS certificate validation disabled",
                    "Transport",
                    onlyUnreferencedNamedBuckets ? "MEDIUM" : "HIGH",
                    onlyUnreferencedNamedBuckets
                            ? "trust-all=true is set on a named TLS registry bucket (quarkus.tls.<name>.trust-all)"
                                    + " that is not referenced by static HTTP, OIDC, or REST-client configuration"
                                    + " (may still be selected programmatically via TlsConfigurationRegistry)."
                            : "trust-all=true is set on the default TLS registry bucket or a named bucket"
                                    + " (quarkus.tls.<name>.trust-all), disabling peer certificate validation wherever"
                                    + " that bucket is used and enabling man-in-the-middle attacks.",
                    trustAllDeclarations.size(),
                    trustAllDeclarations,
                    "Remove trust-all; import the peer's CA into a trust-store instead."));
        }
        if (observations.check("QS-TLS-004", s.oidcConfigured() || s.jwtConfigured() || s.insecureIdentityProviderUrl())
                && s.insecureIdentityProviderUrl()) {
            v.add(rule(
                    "QS-TLS-004",
                    "Identity-provider and JWK endpoints should use HTTPS",
                    "Transport",
                    "HIGH",
                    "An OIDC auth-server URL or remote JWT key location uses plain HTTP, allowing discovery"
                            + " metadata or signing keys to be modified by an active network attacker.",
                    1,
                    List.of("quarkus.oidc.auth-server-url or mp.jwt.verify.publickey.location uses http://"),
                    "Use HTTPS identity-provider and JWK endpoints with certificate validation enabled."));
        }
        if (observations.check(
                "QS-TLS-005", !s.tlsHostnameVerificationDisabled().isEmpty())) {
            boolean onlyUnreferencedNamedBuckets = s.tlsHostnameVerificationDisabled().stream()
                    .allMatch(QuarkusSecuritySnapshot::isUnreferencedTlsBucketSample);
            v.add(
                    rule(
                            "QS-TLS-005",
                            "TLS hostname verification disabled",
                            "Transport",
                            onlyUnreferencedNamedBuckets ? "MEDIUM" : "HIGH",
                            onlyUnreferencedNamedBuckets
                                    ? "A named TLS registry bucket sets hostname-verification-algorithm=NONE without being"
                                            + " referenced by static HTTP, OIDC, or REST-client configuration (may still be"
                                            + " selected programmatically via TlsConfigurationRegistry)."
                                    : "A TLS registry bucket or OIDC tenant validates certificate chains without verifying that"
                                            + " the certificate belongs to the requested host, allowing a valid certificate for"
                                            + " another host to be accepted.",
                            s.tlsHostnameVerificationDisabled().size(),
                            s.tlsHostnameVerificationDisabled(),
                            "Enable hostname verification for each applicable consumer; registry defaults depend on the consumer."));
        }
        if (observations.check("QS-TLS-006", !s.legacyTlsProtocols().isEmpty())) {
            v.add(rule(
                    "QS-TLS-006",
                    "Legacy TLS protocol versions configured",
                    "Transport",
                    "LOW",
                    "An HTTP SSL or TLS registry declaration enables TLSv1, TLSv1.1, or SSLv3, which RFC 8996"
                            + " deprecates. The JDK disables them by default, and the scan does not establish that a"
                            + " listener or client negotiates them.",
                    s.legacyTlsProtocols().size(),
                    s.legacyTlsProtocols(),
                    "Remove TLSv1/TLSv1.1/SSLv3; keep the TLSv1.3,TLSv1.2 HTTP default or the TLSv1.3 registry"
                            + " default, and isolate a legacy peer in a dedicated named TLS configuration."));
        }
        if (observations.check("QS-PROXY-001", s.forwardedHeadersTrustAnyProxy())) {
            v.add(rule(
                    "QS-PROXY-001",
                    "Forwarded headers trusted from any address",
                    "Proxy",
                    "LOW",
                    "Supported prod declarations process Forwarded/X-Forwarded-* headers without restricting"
                            + " quarkus.http.proxy.trusted-proxies, so any peer that reaches the listener can spoof the"
                            + " client address and scheme. Network isolation and proxy header stripping are not observed.",
                    1,
                    List.of("quarkus.http.proxy.proxy-address-forwarding=true without trusted-proxies"),
                    "Set quarkus.http.proxy.trusted-proxies to the proxy addresses or CIDR ranges, and make the proxy"
                            + " strip client-supplied forwarded headers."));
        }
        boolean explicitWildcardCors = s.corsEnabled() && isExplicitWildcardOrigin(s.corsOrigins());
        observations.check("QS-CORS-001", s.corsEnabled());
        observations.check("QS-CORS-002", s.corsEnabled());
        if (explicitWildcardCors && s.corsCredentials()) {
            v.add(rule(
                    "QS-CORS-002",
                    "CORS wildcard origin with credentials",
                    "CORS",
                    "HIGH",
                    "Credentialed cross-origin requests are allowed from any origin.",
                    1,
                    List.of("a universal configured origin is allowed with credentials"),
                    "Pin explicit origins; never combine wildcard with credentials."));
        } else if (explicitWildcardCors) {
            v.add(rule(
                    "QS-CORS-001",
                    "CORS allows any origin",
                    "CORS",
                    "LOW",
                    "The configured CORS policy permits public noncredentialed response sharing with arbitrary"
                            + " origins. This can be intentional for public APIs; CORS is not authorization.",
                    1,
                    List.of("a universal noncredentialed origin is configured"),
                    "Set quarkus.http.cors.origins to explicit origins."));
        }
        if (observations.check(
                        "QS-HDR-001",
                        s.hstsHeader(),
                        !s.hstsHeader()
                                || s.hstsHeaderValue() != null
                                        && !s.hstsHeaderValue().isBlank())
                && isWeakHsts(s.hstsHeaderValue())) {
            v.add(rule(
                    "QS-HDR-001",
                    "Weak Strict-Transport-Security policy",
                    "Headers",
                    "LOW",
                    "The configured HSTS policy is invalid, disables HSTS with max-age=0, or uses a rollout"
                            + " lifetime shorter than one year. One year is a review baseline, not a protocol minimum.",
                    1,
                    List.of("configured Strict-Transport-Security lifetime requires review"),
                    "Use max-age=31536000 (1 year); add includeSubDomains only when every subdomain is HTTPS-ready."));
        }
        var cspAnalysis = CspPolicy.analyze(s.cspHeaderValue());
        if (observations.check("QS-HDR-002", s.cspHeader(), !s.cspHeader() || cspAnalysis.complete())
                && isWeakCsp(cspAnalysis)) {
            v.add(rule(
                    "QS-HDR-002",
                    "Weak Content-Security-Policy",
                    "Headers",
                    "LOW",
                    "The CSP allows 'unsafe-inline'/'unsafe-eval' or a wildcard script source, undermining its"
                            + " XSS protection, or does not restrict script sources.",
                    1,
                    List.of("configured enforcing CSP permits unsafe or unrestricted script execution"),
                    "Remove unsafe-inline/unsafe-eval and wildcard sources; use nonces/hashes for scripts."));
        }
        if (observations.check("QS-HDR-003", s.sslConfigured()) && !s.hstsHeader()) {
            v.add(rule(
                    "QS-HDR-003",
                    "Missing Strict-Transport-Security header",
                    "Headers",
                    "MEDIUM",
                    "No global HSTS declaration was observed for the configured HTTPS listener. Custom filters,"
                            + " proxies and delivered headers are not inspected.",
                    1,
                    List.of("quarkus.http.header.\"Strict-Transport-Security\".value absent"),
                    "Add quarkus.http.header.\"Strict-Transport-Security\".value=max-age=31536000;"
                            + " includeSubDomains only when every subdomain is HTTPS-ready."));
        }
        if (observations.check("QS-HDR-004", true) && !s.cspHeader()) {
            v.add(rule(
                    "QS-HDR-004",
                    "Missing Content-Security-Policy header",
                    "Headers",
                    "LOW",
                    "No global enforcing CSP declaration was observed for declared document endpoints."
                            + " Custom filters and proxy-delivered policies are outside this configuration review.",
                    1,
                    List.of("quarkus.http.header.\"Content-Security-Policy\".value absent"),
                    "Add a Content-Security-Policy tailored to the app's script/style/asset origins."));
        }
        boolean cspFramingKnown = !s.cspHeader() || cspAnalysis.complete();
        boolean framingRestricted = s.cspHeader() && cspAnalysis.frameAncestorsPresent()
                ? cspAnalysis.restrictiveFrameAncestors()
                : s.xFrameOptionsHeader();
        if (observations.check("QS-HDR-005", true, cspFramingKnown) && cspFramingKnown && !framingRestricted) {
            v.add(rule(
                    "QS-HDR-005",
                    "Missing clickjacking protection",
                    "Headers",
                    "LOW",
                    "The supported configured framing declarations do not restrict framing of document endpoints."
                            + " An enforcing CSP frame-ancestors directive overrides X-Frame-Options even when"
                            + " permissive. Delivered headers are not inspected.",
                    1,
                    List.of("configured framing declarations do not establish a supported restriction"),
                    "Use restrictive enforcing frame-ancestors, for example 'none'. X-Frame-Options=DENY is an"
                            + " alternative only when no enforcing ancestor directive overrides it."));
        }
        if (observations.check("QS-HDR-006", true) && !s.xContentTypeOptionsHeader()) {
            v.add(rule(
                    "QS-HDR-006",
                    "Missing X-Content-Type-Options header",
                    "Headers",
                    "LOW",
                    "No valid global X-Content-Type-Options=nosniff declaration was observed."
                            + " Custom filters and proxy-delivered headers are outside this configuration review.",
                    1,
                    List.of("quarkus.http.header.\"X-Content-Type-Options\".value absent"),
                    "Add quarkus.http.header.\"X-Content-Type-Options\".value=nosniff."));
        }
        if (observations.check("QS-DEV-001", s.oidcConfigured() || s.oidcTlsVerificationNone())
                && s.oidcTlsVerificationNone()) {
            v.add(rule(
                    "QS-DEV-001",
                    "OIDC TLS verification disabled",
                    "Dev exposure",
                    "HIGH",
                    "quarkus.oidc.tls.verification=none disables provider certificate and hostname validation."
                            + " This legacy setting is deprecated in favor of the TLS registry and must never"
                            + " reach production.",
                    1,
                    List.of("quarkus.oidc.tls.verification=none"),
                    "Remove the override outside local dev; never ship with verification disabled."));
        }
        if (observations.check("QS-DEV-002", s.swaggerUiAlwaysInclude() || s.graphqlUiAlwaysInclude())) {
            List<String> alwaysIncluded = new ArrayList<>();
            if (s.swaggerUiAlwaysInclude()) {
                alwaysIncluded.add("swagger-ui.always-include=true");
            }
            if (s.graphqlUiAlwaysInclude()) {
                alwaysIncluded.add("smallrye-graphql.ui.always-include=true");
            }
            v.add(rule(
                    "QS-DEV-002",
                    "Swagger/GraphQL UI always included",
                    "Dev exposure",
                    "MEDIUM",
                    "Supported local configuration declares UI inclusion for the prod profile. Inclusion alone"
                            + " does not establish a running route, anonymous access or production exposure.",
                    alwaysIncluded.size(),
                    alwaysIncluded,
                    "Restrict to dev, or remove always-include."));
        }
        if (observations.check("QS-DEV-003", s.healthUiAlwaysInclude())) {
            v.add(rule(
                    "QS-DEV-003",
                    "SmallRye Health UI always included",
                    "Dev exposure",
                    "LOW",
                    "Supported local configuration declares Health UI inclusion for prod. Route availability"
                            + " and access policy are separate; a production deployment was not observed.",
                    1,
                    List.of("quarkus.smallrye-health.ui.always-include=true"),
                    "Remove the override so the Health UI is only available outside production, or protect it"
                            + " via the management interface / a permission policy."));
        }
        if (observations.check("QS-OIDC-001", s.oidcConfigured() && s.oidcServiceTokenConsumer())
                && !s.oidcAudienceConfigured()) {
            v.add(rule(
                    "QS-OIDC-001",
                    "OIDC without token audience validation",
                    "OIDC",
                    "MEDIUM",
                    "OIDC is configured without quarkus.oidc.token.audience, so a token minted for a different"
                            + " service/audience by the same provider can be accepted by this resource server.",
                    1,
                    List.of("quarkus.oidc.auth-server-url set, quarkus.oidc.token.audience absent"),
                    "Set quarkus.oidc.token.audience to this service's expected audience."));
        }
        if (observations.check("QS-OIDC-004", s.oidcConfigured()) && s.oidcIssuerAny()) {
            v.add(rule(
                    "QS-OIDC-004",
                    "OIDC token issuer validation is bypassed",
                    "OIDC",
                    "HIGH",
                    "quarkus.oidc.token.issuer=any disables issuer matching, so a correctly signed token from an"
                            + " unintended issuer can be accepted.",
                    1,
                    List.of("quarkus.oidc.token.issuer=any"),
                    "Remove token.issuer=any and configure the exact trusted issuer; use explicit tenant"
                            + " resolution when multiple issuers are intentional."));
        }
        boolean oidcWebApp = "web-app".equals(s.oidcApplicationType()) || "hybrid".equals(s.oidcApplicationType());
        if (observations.check("QS-OIDC-002", s.oidcConfigured() && oidcWebApp)
                && !s.oidcCookieForceSecure()
                && "enabled".equals(s.insecureRequests())) {
            v.add(rule(
                    "QS-OIDC-002",
                    "OIDC web-app session cookie not forced secure",
                    "OIDC",
                    "MEDIUM",
                    "An OIDC web-app accepts HTTP and does not force cookie Secure. Secure is otherwise set per"
                            + " request; configuring HTTPS alongside accepted HTTP does not secure HTTP cookies.",
                    1,
                    List.of("quarkus.oidc.application-type=" + s.oidcApplicationType()
                            + ", cookie-force-secure=false, HTTP accepted"),
                    "Disable or redirect HTTP and review cookie-force-secure, including trusted proxy handling."));
        }
        if (observations.check("QS-OIDC-003", s.oidcConfigured() && oidcWebApp)
                && !s.oidcHasClientSecret()
                && !s.oidcPkceRequired()) {
            v.add(rule(
                    "QS-OIDC-003",
                    "Public OIDC client without PKCE",
                    "OIDC",
                    "MEDIUM",
                    "A supported public-client declaration disables PKCE for an OIDC web-app/hybrid flow."
                            + " Credential-provider, JWT client authentication and provider presets are considered;"
                            + " absent literal credentials alone do not prove a public client.",
                    1,
                    List.of("quarkus.oidc.application-type=" + s.oidcApplicationType()
                            + ", no client secret, pkce-required=false"),
                    "Set quarkus.oidc.authentication.pkce-required=true for public clients."));
        }
        if (observations.check("QS-OIDC-005", s.oidcConfigured() && oidcWebApp) && s.oidcTokenEncryptionDisabled()) {
            v.add(rule(
                    "QS-OIDC-005",
                    "OIDC session token encryption disabled",
                    "OIDC",
                    "MEDIUM",
                    "An OIDC web-app/hybrid tenant sets token-state-manager.encryption-required=false, so Quarkus"
                            + " stores the retained ID, access and refresh tokens unencrypted: in the session cookie"
                            + " by default, or as handed to a custom token state manager. Independent encryption by a"
                            + " custom manager is not observed.",
                    1,
                    List.of("quarkus.oidc.token-state-manager.encryption-required=false"),
                    "Remove the override so token-state-manager.encryption-required keeps its true default."));
        }
        if (observations.check("QS-OIDC-006", !s.insecureOidcClientEndpoints().isEmpty())) {
            v.add(rule(
                    "QS-OIDC-006",
                    "OIDC client endpoints must use HTTPS and verify TLS",
                    "OIDC",
                    "HIGH",
                    "An active quarkus.oidc-client configuration uses plain HTTP for auth-server-url, token-path, or"
                            + " revoke-path, or disables certificate validation with tls.verification=none, exposing"
                            + " client credentials and access tokens on the wire.",
                    s.insecureOidcClientEndpoints().size(),
                    s.insecureOidcClientEndpoints(),
                    "Use HTTPS for all quarkus.oidc-client endpoints and keep TLS certificate verification enabled."));
        }
        if (observations.check("QS-OIDC-007", s.oidcConfigured() && oidcWebApp)
                && !s.oidcTokenEncryptionDisabled()
                && !s.oidcMissingTokenEncryptionSecrets().isEmpty()) {
            v.add(rule(
                    "QS-OIDC-007",
                    "OIDC web-app session token encryption lacks an explicit secret",
                    "OIDC",
                    "MEDIUM",
                    "An OIDC web-app/hybrid tenant encrypts session-cookie tokens without a shared client secret or"
                            + " explicit token-state-manager.encryption-secret, causing Quarkus to generate an"
                            + " ephemeral per-instance key or rely on non-shared client credentials that break"
                            + " sessions across restarts and multi-instance deployments.",
                    s.oidcMissingTokenEncryptionSecrets().size(),
                    s.oidcMissingTokenEncryptionSecrets(),
                    "Configure quarkus.oidc.token-state-manager.encryption-secret (at least 32 characters from an"
                            + " external secret store) for every multi-instance or restart-resilient web-app tenant."));
        }
        if (observations.check("QS-MGMT-001", s.managementEnabled()) && s.managementHostNonLoopback()) {
            v.add(rule(
                    "QS-MGMT-001",
                    "Management interface on a non-loopback host",
                    "Management",
                    "LOW",
                    "The separate management interface (health/metrics) binds a non-loopback host, exposing it"
                            + " beyond the local machine. Confirm it is firewalled or authenticated.",
                    1,
                    List.of("quarkus.management.enabled=true on a non-loopback host"),
                    "Bind quarkus.management.host to 127.0.0.1, or protect the management endpoints."));
        }
        if (observations.check("QS-MGMT-003", s.managementEnabled() || s.managementHostUnpinnedForProd())
                && s.managementHostUnpinnedForProd()) {
            v.add(rule(
                    "QS-MGMT-003",
                    "Management interface has no explicit prod-scoped host binding",
                    "Management",
                    "INFO",
                    "Supported local prod declarations enable management without a host override. The prod"
                            + " default is all interfaces, unlike the dev/test loopback default. This is a"
                            + " deployment review, not proof of a running production listener or remote access.",
                    1,
                    List.of("quarkus.management.enabled=true, quarkus.management.host /"
                            + " %prod.quarkus.management.host absent"),
                    "Explicitly pin %prod.quarkus.management.host to 127.0.0.1, or to the intended bind address."));
        }
        if (observations.check("QS-MGMT-004", !s.ignoredManagementAuthPolicies().isEmpty())) {
            v.add(rule(
                    "QS-MGMT-004",
                    "Management permission policies declared while management auth is disabled",
                    "Management",
                    "HIGH",
                    "quarkus.management.auth.permission.* or quarkus.management.auth.policy.* rules are declared"
                            + " while build-time quarkus.management.auth.enabled is false (its default), so Quarkus"
                            + " silently ignores all management interface permission policies.",
                    s.ignoredManagementAuthPolicies().size(),
                    s.ignoredManagementAuthPolicies(),
                    "Set build-time quarkus.management.auth.enabled=true so the declared management permission"
                            + " policies are enforced."));
        }
        if (observations.check("QS-CFG-001", true) && !s.suspectedSecretKeys().isEmpty()) {
            v.add(rule(
                    "QS-CFG-001",
                    "Possible secret in configuration",
                    "Config hygiene",
                    "HIGH",
                    "Supported local application configuration contains literal credential-shaped values."
                            + " This is a source-hygiene review, not proof those values are exposed or deployed.",
                    s.suspectedSecretKeys().size(),
                    s.suspectedSecretKeys(),
                    "Move secrets to a vault or environment variables; never commit literals."));
        }
        if (observations.check("QS-SESSION-001", s.formAuth()) && !s.formCookieHttpOnly()) {
            v.add(rule(
                    "QS-SESSION-001",
                    "Form-auth session cookie not HttpOnly",
                    "Session",
                    "MEDIUM",
                    "quarkus.http.auth.form.http-only-cookie defaults to false, so the form-auth session cookie"
                            + " is readable from JavaScript; any XSS flaw can then steal the session.",
                    1,
                    List.of("quarkus.http.auth.form.http-only-cookie=false (the Quarkus default)"),
                    "Set quarkus.http.auth.form.http-only-cookie=true."));
        }
        if (observations.check("QS-SESSION-002", s.formAuth()) && s.formCookieSameSiteNone()) {
            v.add(
                    rule(
                            "QS-SESSION-002",
                            "Form-auth session cookie SameSite=None",
                            "Session",
                            "LOW",
                            "SameSite=None permits cross-site cookie use, which can be a deliberate compatibility choice."
                                    + " Review Secure and independent CSRF defenses for state-changing operations.",
                            1,
                            List.of("quarkus.http.auth.form.cookie-same-site=none"),
                            "Use Secure with SameSite=None and verify independent CSRF defenses; choose Strict/Lax if compatible."));
        }
        if (observations.check("QS-SESSION-003", s.formAuth()) && s.formSessionTimeoutExcessive()) {
            v.add(rule(
                    "QS-SESSION-003",
                    "Long form-auth idle timeout",
                    "Session",
                    "LOW",
                    "The configured form-auth idle timeout is at least eight hours, a heuristic review threshold."
                            + " This is not an absolute session lifespan; active sessions can renew.",
                    1,
                    List.of("quarkus.http.auth.form.timeout >= 8h"),
                    "Lower the timeout (the Quarkus default is 30 minutes) and pair it with new-cookie-interval."));
        }
        if (observations.check("QS-SESSION-004", s.formAuth()) && s.formSessionEncryptionKeyShort()) {
            v.add(rule(
                    "QS-SESSION-004",
                    "Short form-auth session encryption key",
                    "Session",
                    "MEDIUM",
                    "quarkus.http.auth.session.encryption-key is shorter than 16 characters while form"
                            + " authentication is enabled. Quarkus requires at least 16 characters for persistent"
                            + " login cookie encryption.",
                    1,
                    List.of("quarkus.http.auth.session.encryption-key length < 16"),
                    "Configure a random quarkus.http.auth.session.encryption-key of at least 16 characters (ideally"
                            + " 32+ bytes from an external secret store)."));
        }
        if (observations.check("QS-GRPC-001", s.grpcReflectionEnabledInProd())) {
            v.add(rule(
                    "QS-GRPC-001",
                    "gRPC server reflection enabled in the prod profile",
                    "gRPC",
                    "MEDIUM",
                    "quarkus.grpc.server.enable-reflection-service is enabled for the prod profile. Quarkus"
                            + " disables reflection in prod by default specifically so the full service/method/"
                            + " message schema isn't discoverable; an explicit override re-exposes it. No Spring"
                            + " equivalent — Spring has no first-party gRPC server support.",
                    1,
                    List.of("%prod quarkus.grpc.server.enable-reflection-service=true"),
                    "Remove the %prod override; keep reflection enabled only in %dev/%test."));
        }
        if (observations.check("QS-GRAPHQL-001", s.graphqlPresent()) && s.graphqlIntrospectionEnabled()) {
            v.add(rule(
                    "QS-GRAPHQL-001",
                    "GraphQL schema introspection enabled",
                    "GraphQL",
                    "LOW",
                    "Supported local prod declarations leave GraphQL schema introspection enabled."
                            + " This is often intentional; client access and production deployment are not observed.",
                    1,
                    List.of("quarkus.smallrye-graphql.field-visibility does not include no-introspection (the"
                            + " Quarkus default)"),
                    "Add no-introspection to quarkus.smallrye-graphql.field-visibility in %prod unless the"
                            + " schema is meant to be publicly discoverable."));
        }
        if (observations.check("QS-MSG-001", !s.insecureMessagingChannels().isEmpty())) {
            v.add(rule(
                    "QS-MSG-001",
                    "Messaging credentials configured without an encrypted protocol",
                    "Messaging",
                    "HIGH",
                    "An active Kafka channel has configured SASL credentials with an unencrypted protocol after"
                            + " channel/connector/global inheritance. SASL_PLAINTEXT lacks transport encryption;"
                            + " PLAINTEXT does not send SASL credentials and instead indicates an inconsistent setup.",
                    s.insecureMessagingChannels().size(),
                    s.insecureMessagingChannels(),
                    "Set security.protocol=SASL_SSL (or SSL) for each affected channel (or globally via"
                            + " kafka.security.protocol)."));
        }
        for (String id : violationOnlyRules) {
            if (v.stream().noneMatch(result -> result.id().equals(id))) {
                unknownRules.add(id);
                observations.unknown(id);
            }
        }
        if (collector != null) {
            for (String id : RULE_IDS) {
                if (!unknownRules.contains(id)) {
                    collector.markConcluded(id, AdvisorViolationCollector.ALL_SCOPES);
                }
            }
        }
        List<SecurityRuleResultDto> findings =
                v.stream().filter(result -> !unknownRules.contains(result.id())).toList();
        return new Evaluation(findings, observations.evidence(!findings.isEmpty()));
    }

    private static boolean isBroadPath(String paths) {
        if (paths == null || paths.isBlank()) {
            return false;
        }
        for (String p : paths.split(",")) {
            String t = p.trim();
            if (t.equals("/*")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBroadProtectivePolicy(List<QuarkusSecurityPermission> perms) {
        for (QuarkusSecurityPermission p : perms) {
            if (p.knownPolicy()
                    && !"permit".equals(p.policy())
                    && isBroadPath(p.paths())
                    && ("all".equals(p.appliesTo()) || "jaxrs".equals(p.appliesTo()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonPermitPolicy(List<QuarkusSecurityPermission> perms) {
        for (QuarkusSecurityPermission permission : perms) {
            if (!"permit".equals(permission.policy())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasProtectivePolicy(
            List<QuarkusSecurityPermission> perms, Observations observations, String id) {
        boolean protective = false;
        for (QuarkusSecurityPermission permission : perms) {
            observations.check(id, false, permission.knownPolicy());
            protective |= permission.knownPolicy() && !"permit".equals(permission.policy());
        }
        return protective;
    }

    /** A permission with no {@code methods} restriction applies to every HTTP method (Quarkus semantics). */
    private static boolean appliesToAllMethods(String methods) {
        return methods == null || methods.isBlank();
    }

    /** Literal wildcard is singleton-only; a universally matching regex also works inside a list. */
    private static boolean isExplicitWildcardOrigin(String corsOrigins) {
        if (corsOrigins == null || corsOrigins.isBlank()) {
            return false;
        }
        String[] parts = corsOrigins.split(",");
        for (String part : parts) {
            if ("/.*/".equals(part.trim()) || "/^.*$/".equals(part.trim())) {
                return true;
            }
        }
        return parts.length == 1 && "*".equals(parts[0].trim());
    }

    private static boolean isWeakHsts(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        if (value.length() > 8192 || value.contains(",")) {
            return false;
        }
        String v = value.toLowerCase(java.util.Locale.ROOT);
        long maxAge = 0;
        int ages = 0;
        for (String directive : v.split(";")) {
            String trimmed = directive.trim();
            if (trimmed.startsWith("max-age")) {
                Matcher matcher = MAX_AGE.matcher(trimmed);
                if (++ages > 1 || !matcher.matches()) {
                    return true;
                }
                try {
                    maxAge = Long.parseLong(matcher.group(1).replace("\"", ""));
                } catch (NumberFormatException ignored) {
                    return true;
                }
            }
        }
        return ages != 1 || maxAge < HSTS_MIN_MAX_AGE;
    }

    private static boolean isWeakCsp(CspPolicy.Analysis policy) {
        return policy.complete()
                && (policy.unsafeInlineScript() || policy.unsafeEvalScript() || policy.unrestrictedScript());
    }

    private record UncoveredEndpoints(int count, List<String> details) {}

    private static final Set<String> ENDPOINT_ONLY_INCOMPLETE_CATEGORIES =
            Set.of("REST endpoint metadata", "unknown endpoint authorization", "unsupported REST endpoint declaration");

    private static boolean canRetainProvenUncoveredEndpoints(QuarkusSecuritySnapshot s) {
        return s.evidence().endpointMetadata()
                && s.evidence().failures().isEmpty()
                && ENDPOINT_ONLY_INCOMPLETE_CATEGORIES.containsAll(s.evidence().incomplete());
    }

    private static UncoveredEndpoints uncoveredEndpoints(QuarkusSecuritySnapshot snapshot, Observations observations) {
        for (QuarkusSecurityPermission permission : snapshot.permissions()) {
            observations.check("QS-AUTHZ-004", false, permission.knownPolicy());
        }
        if (!snapshot.evidence().endpointMetadata()) {
            int count = hasBroadProtectivePolicy(snapshot.permissions())
                    ? 0
                    : Math.max(0, snapshot.endpointCount() - snapshot.securedEndpointCount());
            return new UncoveredEndpoints(count, List.of());
        }
        boolean allKnown = true;
        List<String> details = new ArrayList<>();
        for (QuarkusSecurityEndpoint endpoint : snapshot.evidence().endpoints()) {
            if (endpoint.access() == QuarkusSecurityEndpoint.Access.UNKNOWN) {
                allKnown = false;
                continue;
            }
            if (endpoint.access() != QuarkusSecurityEndpoint.Access.UNANNOTATED) {
                continue;
            }
            QuarkusPermissionEvidence.Decision decision =
                    QuarkusPermissionEvidence.decision(snapshot.permissions(), endpoint);
            if (decision == QuarkusPermissionEvidence.Decision.UNKNOWN) {
                allKnown = false;
            } else if (decision == QuarkusPermissionEvidence.Decision.PUBLIC) {
                details.add(endpoint.method() + " " + endpoint.path()
                        + " — declared endpoint without a supported restriction");
            }
        }
        observations.check("QS-AUTHZ-004", false, allKnown);
        return new UncoveredEndpoints(details.size(), List.copyOf(details));
    }

    private SecurityRuleResultDto rule(
            String id,
            String name,
            String category,
            String severity,
            String description,
            int count,
            List<String> samples,
            String recommendation) {
        return rule(id, name, category, severity, description, count, samples, recommendation, samples);
    }

    private SecurityRuleResultDto rule(
            String id,
            String name,
            String category,
            String severity,
            String description,
            int count,
            List<String> samples,
            String recommendation,
            List<String> details) {
        if (!RULE_IDS.contains(id)) {
            throw new IllegalStateException("Quarkus security rule " + id + " is missing from RULE_IDS.");
        }
        // Unknown-evidence results are removed from the report and must not consume the detail budget.
        if (collector != null && !unknownRules.contains(id) && count > 0) {
            String identity =
                    io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity.of("v1", "scope=app", "rule=" + id);
            List<io.github.jdubois.bootui.engine.advisor.AdvisorViolation> violations = details.stream()
                    .map(text -> io.github.jdubois.bootui.engine.advisor.AdvisorViolation.of(text, identity))
                    .toList();
            collector.record(
                    id, count, violations, value -> DetailText.sanitize(CredentialRedaction.redact(value)), 20);
        }
        return new SecurityRuleResultDto(
                id,
                name,
                category,
                severity,
                description,
                VIOLATION,
                count,
                samples.stream().limit(20).toList(),
                recommendation,
                learnMore(id));
    }

    /** Rule-specific sections of the pinned Quarkus 3.33 LTS guides; the security overview is only the fallback. */
    static String learnMore(String id) {
        String category = id.substring(0, id.lastIndexOf('-'));
        String guide =
                switch (id) {
                    case "QS-AUTH-002" -> "security-basic-authentication";
                    case "QS-AUTH-003" -> "security-csrf-prevention";
                    case "QS-AUTH-004", "QS-AUTH-008", "QS-AUTH-009", "QS-AUTH-014" -> "security-jwt";
                    case "QS-AUTH-007", "QS-AUTH-013" -> "security-properties#embedded-users";
                    case "QS-AUTH-010" -> "security-jdbc";
                    case "QS-AUTH-012" -> "security-authentication-mechanisms#form-auth";
                    case "QS-TLS-001" -> "http-reference#ssl";
                    case "QS-TLS-003", "QS-TLS-005", "QS-DEV-001" ->
                        "tls-registry-reference#trusting-all-certificates-and-hostname-verification";
                    case "QS-TLS-004", "QS-OIDC-001", "QS-OIDC-004" ->
                        "security-oidc-bearer-token-authentication#bearer-token-jwt-claim-verification";
                    case "QS-TLS-006" -> "tls-registry-reference#tls-protocol-versions";
                    case "QS-DEV-002" -> "openapi-swaggerui#swagger-ui";
                    case "QS-DEV-003" -> "smallrye-health#ui";
                    case "QS-OIDC-002" -> "security-oidc-code-flow-authentication#oidc-cookies";
                    case "QS-OIDC-003" -> "security-oidc-code-flow-authentication#proof-key-for-code-exchange-pkce";
                    case "QS-OIDC-005", "QS-OIDC-007" -> "security-oidc-code-flow-authentication#token-state-manager";
                    case "QS-OIDC-006" -> "security-openid-connect-client-reference";
                    case "QS-MGMT-004" -> "management-interface-reference#basic-auth";
                    case "QS-CFG-001" -> "credentials-provider";
                    case "QS-GRPC-001" -> "grpc-service-implementation#reflection-service";
                    case "QS-GRAPHQL-001" -> "smallrye-graphql";
                    case "QS-MSG-001" -> "kafka#tls-configuration";
                    case "QS-PROXY-001" -> "http-reference#reverse-proxy";
                    default ->
                        switch (category) {
                            case "QS-AUTHZ" -> "security-authorize-web-endpoints-reference";
                            case "QS-CORS" -> "security-cors";
                            case "QS-HDR" -> "http-reference#additional-http-headers";
                            case "QS-MGMT" -> "management-interface-reference#configure-the-host-port-and-scheme";
                            case "QS-SESSION" -> "security-authentication-mechanisms#form-auth";
                            default -> "security-overview";
                        };
                };
        return GUIDES + guide;
    }
}
