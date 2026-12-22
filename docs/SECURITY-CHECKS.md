# Security checks

The Security panel runs a fixed, on-demand ruleset against the host application's Spring Security configuration:
**52 servlet rules** and **39 reactive rules**, plus the shared `SEC-STATIC-001`
static-analysis declaration check, `SEC-STATIC-002` SpotBugs Java compatibility check,
`SEC-WS-001` WebSocket origin review and `SEC-TLS-001` JSSE defaults check. It inspects recognized,
already-created filter chains and supported metadata. It does not execute application authorization managers, custom
matchers, decoders, credential providers or CORS/header callbacks to infer security decisions, initialize lazy
application beans, intercept live traffic, or modify security configuration. Credentials, keys and session identifiers
never belong in findings.

The checks are heuristic review prompts. They highlight common Spring Security hardening gaps, but the right remediation
still depends on the application's threat model and deployment topology.

::: tip Reading more than the preview
Servlet and reactive reports keep ten-entry `sampleViolations` previews and full `violationCount` values.
**View violations** and `GET <api>/security/rules/{id}/violations?scanId=...&offset=0&limit=100` retrieve
sanitized retained details without invoking security callbacks or rescanning. Retention truncation is separate from
security evidence coverage; see [snapshot, retention, and MCP/CLI retrieval](features/advisors.md#reading-every-retained-violation).
:::

Actuator exposure checks ignore BootUI's own low-priority local actuator defaults. Those defaults are merged into
Spring Boot's shared `defaultProperties` source (only for keys the host has not set) so local panels can read Actuator
data, and host `management.*` settings always win. If the host application explicitly configures actuator exposure
or sanitization (`show-values`) properties, the checks continue to evaluate those values; health detail/component
settings are evaluated by the Spring Advisor's `SPRING-MGMT-003`.

## Availability and bounds

Servlet, reactive, and [Quarkus](QUARKUS-CHECKS.md) reports share the
[score eligibility policy](features/advisors.md#score-eligibility). Unsupported or unreadable observations limit
coverage without discarding independent known findings. A score of 100 is not a security endorsement.

`SCANNED` versus `PARTIAL` follows applicable coverage, not the number
of skipped rules. Absent OAuth2, attached CORS, remember-me, or authorization-ordering targets do not earn completion
credit or introduce missing-evidence limitations. Genuine applicable unknowns and evaluation failures still do.
An unrelated custom filter does not invalidate independently inspected configuration, provider, method-security,
or header-writer facts. Custom CSRF matching is recorded separately from the known filter inventory and limits
applicable CSRF checks, not unrelated header checks; no matcher is executed.

The Security Advisor remains available on Spring MVC and WebFlux without Spring Security or application filter chains.
On an explicit scan, `SEC-STATIC-001` checks bounded local build, repository configuration, and workflow files for
FindSecBugs/SpotBugs, Semgrep, SonarQube, or CodeQL declarations. A declared configuration counts; BootUI does not
run an analyzer or verify that it ran. When a build file is absent, the check is silent. When a build file exists but
no analyzer is declared, the INFO finding recommends adding one.

`SEC-STATIC-002` (Maven) is the companion MEDIUM check: when an active `spotbugs-maven-plugin`
declaration resolves a concrete 4-segment plugin version without custom ASM overrides or profile overrides, BootUI
compares its bundled ASM BOM against the project's Java release (`maven-compiler-plugin` `<release>`/`<target>`,
`maven.compiler.release`, `maven.compiler.target`, or `java.version`, resolving bounded `${property}` values across
verified local parent POMs). A plugin build whose ASM predates that release fails on its bytecode with `Unsupported
class file major version` and silently produces no findings (Java 24 requires ≥ 4.8.6.5; Java 25 requires 4.8.6.7+,
4.9.3.1+, or 4.9.4.0+; Java 26 requires 4.8.6.8 or 4.9.7.0+). Unresolved versions, custom `org.ow2.asm` overrides,
profile-overridden settings, and non-Maven builds are never flagged. These local configuration checks do not assess
runtime security or contribute runtime evidence or a score by itself. It does not resolve remote Maven parents,
Gradle applied scripts or convention plugins, or organization-managed CI configuration, so its finding describes only
declarations observed in the bounded local project and repository files.

### SEC-TLS-001 - No recognized hybrid ML-KEM group in the default JSSE named groups

- **Severity**: INFO

**Unreleased change:** unlike the latest release, an explicit Security scan checks the default Java TLS
context for hybrid ML-KEM key exchange groups. This includes scans from MCP, the CLI and live CI. First use
can initialize and cache the default context, run provider code and load key and trust stores. Initialization
failures can persist until the JVM restarts. The check makes no connection. Cached reads never repeat it.

BootUI reports one finding if the list contains no recognized hybrid group. Review JDK or provider updates.
If `jdk.tls.namedGroups` is set, review it too. Its presence does not prove it changed the defaults.
INFO costs no score points but counts toward an INFO threshold.

No finding does not prove support. BootUI skips this check when the API is missing (normally before Java 20),
the provider returns no list or an ambiguous name, or the application runs as a native image. A failed read
adds a note to the scan message. Neither case changes assessment coverage.

The list describes `javax.net.ssl` defaults for TLS 1.3, not enabled protocols or what a connection negotiates.
Per-connection settings, native TLS engines and TLS termination at a proxy or load balancer can differ.
See [JEP 527](https://openjdk.org/jeps/527) and the [IANA named groups](https://www.iana.org/assignments/tls-parameters/tls-parameters.xhtml#tls-parameters-8).

### SEC-WS-001 - Review declared WebSocket wildcard origins

- **Severity**: INFO

On explicit scans, this shared rule flags **any literal wildcard** in an exposed handshake origin declaration,
including `*`, constrained subdomains such as `https://*.example.com`, and wildcard port patterns. Each distinct
endpoint contributes one occurrence, regardless of the number of wildcard entries, interceptors, or STOMP destinations.
A constrained wildcard is not described as accepting every origin. The shared rule keeps a ten-occurrence preview;
the existing retained-detail endpoint, MCP/CLI tools and rule dismissal apply without a new schema.
Report and scan `violationsFound` count active rule rows; the rule's `violationCount`, retained-detail total and severity
buckets count endpoint occurrences.

Cookie-authenticated sockets can be exposed to cross-site WebSocket hijacking; public or appropriately
token-authenticated sockets may deliberately use broad origins. This is a review prompt, **not a confirmed
vulnerability**. Custom interceptors, authentication and actual handshake acceptance are not assessed. BootUI never
opens a handshake or treats HTTP CORS configuration as WebSocket protection.

- **Spring MVC:** the narrow reader inspects already-held native handler/STOMP and SockJS registration fields,
  including service-owned handshake interceptors and declared origin patterns, in WebSocket, simple URL, and
  bean-name URL mappings. Ordinary HTTP handlers are ignored; unresolved handler names limit coverage without being
  initialized. It never asks a `FactoryBean` for a product/type, calls application getters/handlers/interceptors,
  or invokes the WebSockets topology report.
- **Spring WebFlux and Quarkus:** registered endpoints are observable, but their declared handshake origin policy is
  currently unavailable. Empty topology `allowedOrigins` lists are **not** restrictive-policy evidence.
- Missing/unexposed policies, disabled WebSockets visibility, unsupported implementations, lazy registrations and
  bounded/incomplete inventories produce coverage limitations, not findings or inferred passes. Confirmed endpoint
  absence is not applicable and contributes no score. Genuine collection failures appear as sanitized analysis errors
  when the rule has no finding; otherwise they remain coverage limitations, preserving one outcome per rule;
  readable declarations and unrelated security findings survive.

The observation is bounded to 1,000 endpoints, 100 origin entries per endpoint and 512 characters per string;
Spring registry traversal is separately bounded. Reaching a bound limits coverage. Findings omit origin URLs and
unsafe endpoint text, credentials and query strings. INFO retains its zero score penalty. The rule runs independently
of filter chains and local build files, including the no-Spring-Security fallback; cached report/detail/dismissal reads
never recollect declarations.
Unobservable policies (including present WebFlux/Quarkus endpoints or disabled WebSockets visibility) can make an
otherwise complete Security scan partial and ineligible for complete-evidence CI assessment.

### SEC-AI-001 - Publicly accessible AI or MCP endpoint

- **Severity**: HIGH

Flags mapped application AI chat (`/ai/**`, `/chat/**`, `/assistant/**`) or Model Context Protocol (`/mcp`, `/mcp/**`)
endpoints whose effective route authorization permits unauthenticated access (`permitAll` / `@PermitAll` / unannotated
without global authentication). BootUI's own console routes are excluded. Confirmed absence of AI frameworks and AI/MCP
routes is not applicable and leaves rule counts and scores unchanged.

### SEC-AI-002 - AI tool method reaches side-effecting operations without authorization

- **Severity**: HIGH

Flags held singleton methods annotated with Spring AI `@Tool` or LangChain4j `@Tool` whose declaring bean references
database persistence, outbound HTTP clients, or email delivery while neither the method nor its declaring class carries
`@PreAuthorize`, `@Secured`, or `@RolesAllowed`. Review prompts help curb excessive agency under prompt injection.

### SEC-AI-003 - AI model configuration has no explicit token or iteration limit

- **Severity**: MEDIUM

Flags configured Spring AI (`spring.ai.*.chat.*`) or Quarkus LangChain4j (`quarkus.langchain4j.*.chat-model.*`) chat
providers that omit an explicit `max-tokens` or `max-completion-tokens` bound, helping prevent unbounded consumption.

### SEC-AI-004 - Anonymous request invoked AI tools or hit token truncation at runtime

- **Severity**: MEDIUM

Cross-references retained Runtime Insights `ai-usage-by-route` observations to highlight routes where anonymous requests
invoked AI tools or hit output-token truncation during the current run.

Spring Security rules inspect recognized, already-created filter chains and supported configuration metadata.
Unsupported or unreadable observations remain unknown: dependent rules do not manufacture a passing result or a
missing-control finding. Incomplete collection is summarized as a partial scan; genuine collection/evaluation
failures use sanitized analysis errors. Known findings remain visible when unrelated evidence is incomplete.
Inventories and recursive inspection are bounded; reaching a bound also makes the scan incomplete.

Native configuration-map wrappers are inspected before any backing-map method is called. This bounded,
read-only lookup tries ordinary reflection and then optional reflective `sun.misc.Unsafe` access to a
validated JDK map field; it never writes memory or changes JVM options. If the JDK denies or does not
provide this access, affected configuration remains unknown rather than being treated as absent.
JDKs may emit deprecation warnings or diagnostic events for the optional internal access.
Native bootstrap and callback-safety regressions cover Java 17, 21 and 25.

For Spring MVC and WebFlux management-port checks, the exact declaration
`management.server.port=${server.port}` can use an already captured literal `server.port` when host provenance and
the captured effective value agree. This is one nonrecursive port reference, not general placeholder resolution:
missing or uncertain dependencies, defaults, other keys, nested expressions and interpolation remain unknown.
No live property provider is invoked.

Here, "native" framework objects means the framework's own implementations, not necessarily a GraalVM executable.
GraalVM additionally requires reflection metadata for the passive readers' private fields. BootUI supplies
classpath-conditional field hints for supported Spring Security chains, filters, headers, matchers, provider
metadata, Spring environment sources, Actuator descriptors, the embedded Tomcat context, native factory-product
caches, static JDK target fields, advisor inventories and supported proxy-creator bindings.
Class-based target recovery on GraalVM remains incomplete: generated callback fields are not inspected without
their generated-class reachability metadata. The hints cover the servlet and reactive collectors without making
servlet or optional security dependencies mandatory. They do not
register arbitrary application callbacks or execute them. Without these hints, even a live `FilterChainProxy`
can lose its readable `filterChains` inventory, yielding zero observed chains and an unusable partial report.
Public-method hints alone cannot preserve that inventory.
Spring AOT also moves factory-method provenance into its generated `BeanInstanceSupplier`. BootUI reads that
framework metadata without invoking its generator, so BootUI's own console chain stays excluded from the application
assessment in AOT mode. A coincidental bean name or an application-supplied metadata callback is not trusted.

The container publication smoke test explicitly scans the real servlet sample on JVM, AOT, CRaC and GraalVM native
images and checks that all three chains produce usable evidence while retaining genuine incomplete coverage.
Runtime-hints tests independently pin private-field access and optional-dependency absence. Custom implementations,
unregistered application reflection, compiler-generated suppliers, and unsupported observations still remain
unknown; the hints do not guarantee full security coverage or JVM/native score equality. Quarkus uses its own
build-time/provider observations and is not affected by this Spring metadata fix; Quarkus native BootUI remains out
of scope.

For the standard embedded Tomcat servlet context, the passive reader inspects the exact native facade/context
init-parameter map rather than blocking all lower configuration sources. Custom contexts, subclasses, unsupported
maps, and callbacks remain opaque. Key-scoped property-source barriers (such as Tomcat's `org.apache.jasper.*`
container aliases) do not obscure unrelated credential keys. Standard non-anonymous `AuthenticatedAuthorizationManager`,
`AuthorityAuthorizationManager`, and `AllAuthoritiesAuthorizationManager` instances (excluding `ROLE_ANONYMOUS`) are
recognized as non-anonymous restrictions without conflating them with `denyAll()`, and standard `@Selector`
parameterized Actuator sub-operations are evaluated against prefix matchers. The real Spring sample regression uses
embedded Tomcat and the application's actual three filter chains. It retains completed evidence while remaining
honestly partial because the sample's custom CSRF-cookie filter and ignored CSRF request matchers are not universal
framework defaults, and its method-family inventory includes unsupported lazy factory products, many owned by BootUI
itself. Supporting the standard `HttpSecurity` declaration alone does not establish a complete method inventory or
MEDIUM qualification in this shipped sample. Missing OAuth2 or remember-me features are not reasons for that partial
assessment. The unused demo
`NoOpPasswordEncoder` bean is not an active-provider finding.

The catalogs were audited against Spring Boot **4.1.1**, which manages Spring Security **7.1.1**.
Configuration declarations cannot prove ingress TLS, delivered response headers, custom authorization semantics or
arbitrary decoder-local validation. Public APIs, browser applications and externally managed security need different
interpretation; a review prompt is not a confirmed vulnerability.

## Severity scale

| Severity | Meaning |
| -------- | ------- |
| **CRITICAL** | Directly exposes credentials, secrets, or critical security controls, and needs immediate attention. |
| **HIGH** | Commonly leaves the application exposed, and usually needs attention before production. |
| **MEDIUM** | A hardening gap that warrants review. |
| **LOW** | Lower-impact hygiene findings. |
| **INFO** | An informational prompt where the right fix depends heavily on project context. |

The results panel lists only checks that found something, ordered by severity, finding count, and rule id. Each rule
includes a few sample details plus a remediation link.

The advisor score applies the shared severity penalty to every concrete finding, not just once per violated rule.
Dismissed rules remove all of their findings from the score.

---

## Authentication & passwords

### SEC-AUTH-001 - Password encoder must not store credentials in plain text

- **Severity**: CRITICAL
- **Detects**: A supported active DAO provider selects `NoOpPasswordEncoder` for new password encoding. Unused encoder beans are not evidence of effective storage; custom providers and unreadable suppliers remain unknown and are never invoked.
- **Recommendation**: Use a delegating encoder (PasswordEncoderFactories.createDelegatingPasswordEncoder()) backed by bcrypt, Argon2, or PBKDF2.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

### SEC-AUTH-002 - Password encoder should not use a weak or legacy algorithm

- **Severity**: HIGH
- **Detects**: A supported active provider selects a legacy encoder for new hashes. The selected encoder inside a `DelegatingPasswordEncoder` is inspected; its normal legacy matching map does not cause a finding.
- **Recommendation**: Migrate to bcrypt, Argon2, or PBKDF2 via a DelegatingPasswordEncoder so hashes upgrade over time.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

> **Retired: SEC-AUTH-003.** `DaoAuthenticationProvider` has a delegating password encoder by default.
> Inline provider configuration and external identity systems also do not require an exported `PasswordEncoder` bean.
> Absence of that bean was not evidence of weak password storage. The ID will not be reused.

### SEC-AUTH-006 - BCrypt password encoder should use an adequate work factor

- **Severity**: LOW
- **Detects**: A supported active provider selects bcrypt with a readable strength below the framework default of 10. The selected delegated encoder is included; unknown algorithms or unreadable costs remain incomplete rather than passing.
- **Recommendation**: Use a BCrypt strength of at least 10 (the default) so password hashing stays computationally expensive; raise it as hardware improves, or migrate to Argon2/PBKDF2.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

### SEC-AUTH-004 - Review the Boot property-backed default account

- **Severity**: MEDIUM
- **Detects**: An active Boot-created account has an explicitly configured password. Native factory provenance and attachment to an active provider are required; user properties or a coincidental bean name are insufficient after auto-configuration backs off. A username-only configuration can still use a generated password and belongs to SEC-AUTH-009.
- **Recommendation**: Replace the single property-based user with a real UserDetailsService or identity provider for anything beyond local demos.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/spring-security.html>

> **Retired: SEC-AUTH-005.** Customizing Spring's supported generated login page is a product/design choice,
> not evidence of stronger authentication. Its appearance no longer adds an advisor finding; the ID remains reserved.

### SEC-AUTH-007 - HTTP Basic authentication should run only over HTTPS

- **Severity**: HIGH
- **Detects**: Reviews HTTP Basic in production without observed direct TLS or a supported unconditional redirect on that chain. Explicit `server.ssl.enabled=false` defeats inference from key-store/bundle properties. Forwarded-header configuration, another chain's redirect, and custom redirect behavior do not establish transport protection.
- **Recommendation**: Require HTTPS at the server or trusted edge for Basic authentication. Verify edge TLS separately; forwarding configuration alone is not transport protection.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authentication/passwords/basic.html>

### SEC-AUTH-008 - hideUserNotFoundExceptions should stay enabled

- **Severity**: MEDIUM
- **Detects**: An active supported DAO provider has `hideUserNotFoundExceptions=false`, retaining distinct internal unknown-user exceptions. Failure handlers and externally visible responses are not observed; this does not prove an externally visible username-enumeration oracle.
- **Recommendation**: Prefer the default `hideUserNotFoundExceptions=true` and separately verify that response handlers do not disclose account existence.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authentication/passwords/dao-authentication-provider.html>

### SEC-AUTH-009 - Do not run production on Spring Boot's auto-generated default user

- **Severity**: HIGH
- **Detects**: A production profile uses the active Boot-created development account without an explicit password. A configured username does not prevent password generation. Native factory provenance and active provider attachment are required; unrelated or application-owned in-memory users are not treated as Boot's default account. Explicit passwords are handled by SEC-AUTH-004 without a duplicate finding.
- **Recommendation**: Register a real UserDetailsService, AuthenticationProvider, or external identity provider before running in production; do not rely on the console-logged generated password.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/spring-security.html>

### SEC-AUTH-010 - Form login should run only over HTTPS

- **Severity**: HIGH
- **Detects**: Reviews production form login without observed direct TLS or a supported unconditional redirect on that chain. Upstream TLS and custom redirects remain outside the observation; forwarding configuration alone is not TLS evidence.
- **Recommendation**: Enforce HTTPS at the server or trusted edge; verify proxy TLS independently from forwarded-header handling.
- **Learn more**: <https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#transmit-passwords-only-over-tls-or-other-strong-transport>

## Authorization

### SEC-AUTHZ-001 - Every filter chain should enforce authorization

- **Severity**: HIGH (MEDIUM for the servlet method-authorization coverage review described below)
- **Detects**: A known chain with installed filters has no standard HTTP `AuthorizationFilter`. Proven supported filterless chains are excluded and reviewed by SEC-AUTHZ-006 instead; an unsupported chain's empty placeholder list is not proof. Custom filters and external controls are not observed, so absence does not prove all matched requests are unguarded. The finding remains when method-security families qualify for MEDIUM.
- **Recommendation**: Add authorizeHttpRequests(...) with at least anyRequest().authenticated() (or an explicit denyAll) to the chain. If relying on method security, review annotation, proxy and invocation coverage; HTTP authorization is still absent.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html>

### SEC-AUTHZ-002 - Avoid blanket permitAll authorization

- **Severity**: HIGH (MEDIUM for the servlet method-authorization coverage review described below)
- **Detects**: A supported structural unconditional grant appears in a chain that also configures authentication. Typed matcher and constant-authorization facts are inspected in order; no finite request samples, application matchers, or authorization callbacks are executed. Unsupported mappings remain unknown.
- **Recommendation**: Restrict sensitive paths and finish with anyRequest().authenticated(); keep permitAll only for genuinely public endpoints. If relying on method security, review annotation, proxy and invocation coverage; HTTP authorization still grants broadly.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html>

For these two **servlet-only** checks, method-family metadata marked known for inspected beans qualifies findings for
**MEDIUM** only when at least one annotation family is observed used and **every observed used family** has matching
recognized activation (`pre-post`, `secured`, or `jsr250`). Extra enabled but unused families do not prevent
qualification. No observed annotations, absent or wrong-family activation, a partly disabled set of used families,
or unknown method-family metadata keeps **HIGH**. The qualification is global, not an endpoint-to-chain coverage
claim. Findings, occurrence counts and detail identities remain; unknown chains still limit coverage, and
`SEC-METHOD-001` still reports unactivated families at HIGH.

"Known" describes bounded, inspectable bean metadata. An unresolved potentially applicable bean-definition type
clears this flag, retains already observed annotation families, and leaves dependent method checks incomplete.
Resolved Spring framework types and abstract bean-definition templates without an existing singleton do not create
this missing-type gap. An already-created ordinary singleton still supplies passive type metadata for an abstract
definition with no declared type.
Application definitions use their bean factory's class loader without initializing the class. Already-created
ordinary singleton types take precedence over declared owners. A raw `FactoryBean` is not its product: the collector
can inspect an already-created product in Spring's native singleton-product cache, but never calls the factory's
`getObject`, `getObjectType` or `isSingleton` methods to obtain one. Uncached products remain unknown.
Annotations on the factory itself are retained independently of its product's annotations.
Already-cached native method-security advisor products contribute activation only when supported native creator
metadata proves their eligibility. The creator must be installed in the observed factory's post-processor inventory
and bound to that same factory. An exact native infrastructure creator accepts infrastructure-role definitions;
an exact native default advisor creator accepts application-role advisors too, subject to its optional name prefix.
Candidates must also occur in that creator's already-held advisor-name snapshot; late or uncached definitions
do not establish activation. Unknown creator/binding evidence stays incomplete even before any advisor is instantiated.
Eligible prototype or lazy advisors without a held instance remain unknown; scans do not create them to complete the inventory.
Unsupported creators, ambiguous bindings and unobserved ancestor inventories stay unknown; no eligibility callback
is invoked. Proxy-local method advice does not establish global family activation or its absence.
Exact native `DefaultPointcutAdvisor` and `DefaultBeanFactoryPointcutAdvisor` wrappers are inspected only through
already-held advice, retaining the outer advisor's identity and eligibility. Only unconditional outer scopes and
supported canonical interceptor annotation scopes qualify; narrower or custom pointcuts stay unknown without being
executed. Custom wrapper subclasses and unresolved lazy advice stay unknown; their advice getters are not invoked.
An installed mutable pointcut wrapper also leaves completeness unknown: its current advice cannot prove what an
already-cached invocation chain retained. Current declaration facts remain visible without certifying that cached state.
For supported Spring JDK proxies, and class-based proxies on JVM, backed by an exact `SingletonTargetSource`,
the collector reads already-held target fields and retains both implementation annotations and every inspected
proxy layer's interface annotations.
Each target chain is cycle-checked and limited to eight objects. Custom invocation handlers, dynamic or subclassed target
sources and unresolved/deeper targets remain unknown; their observable interface families are still retained.
JVM class-based recovery also requires consistent held unadvised/dispatcher targets and excludes additional frozen
callback chains; callback zero alone does not prove which target a generated method invokes.
Only the supported native class-based callback shape is read on JVM; GraalVM class-based targets remain unassessed.
No target-source method, invocation handler or application getter is invoked to resolve them.
For uncreated factory products, support is limited to already-held Java-reflection `StandardMethodMetadata` bound
to the actual direct, non-enhanced declaring owner and an unambiguous method across its bounded class/interface
hierarchy. ASM factory metadata and enhanced configuration owners (`proxyBeanMethods=true`) remain unknown.
Primitive, array, interface, `Object`, nonfinal and `FactoryBean` returns also remain unknown, as do uncreated
parent-definition paths and contradictory or arbitrary instance suppliers, including native suppliers with
unverified generators. Only fully registered singleton references are read; metadata lookup does not create an early
reference. An application class-loader failure leaves that type unknown without discarding independent chain findings.
No factory, supplier, type-discovery callback or application method is run.
This observes declarations, not proxying or endpoint enforcement, and does not prove a complete product inventory.

An opaque product can also hide method-security activation. Retained annotation-family facts alone therefore do not
prove that a family is unactivated: `SEC-METHOD-001` remains incomplete while aggregate metadata is unknown.
This does not invalidate independently observed legacy-configuration facts for `SEC-METHOD-002`: that rule uses its
own bounded configuration-definition inventory, not the completeness of arbitrary method annotation products.

Assessment eligibility can change. Positively bound native products, such as the standard prototype `HttpSecurity`,
can remove a false missing-type gap. Conversely, unsupported factory products and suppliers now remain incomplete
rather than borrowing a factory/configuration class as product evidence. A previously assessed optional Security
report can become skipped, and a required one can be refused; removing the last genuine gap can make existing findings
eligible for the configured severity gates. The strict CI mechanism is unchanged and never assesses a partial finding
subset. Other independently valid findings remain usable in the report while coverage is incomplete.

MEDIUM means **annotation-coverage review, not proof of safety**: authorization then depends on annotation placement,
proxying and invocation paths, while HTTP protection remains absent or broad. BootUI never calls authorization
managers or application methods to establish this qualification. WebFlux's separate `SEC-RXF-*` policy and Quarkus's
checks are unchanged.

### SEC-AUTHZ-003 - Application security should not be effectively disabled

- **Severity**: HIGH
- **Detects**: The complete supported chain inventory grants requests unconditionally, includes an unconditional catch-all, and installs no real authentication mechanism. Failed or unsupported chains retain their position and prevent a global conclusion. This scope does not duplicate SEC-AUTHZ-002's authenticated-chain review.
- **Recommendation**: Define authorization rules that require authentication for non-public endpoints instead of leaving the app fully open.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html>

### SEC-AUTHZ-004 - Catch-all filter chains should be ordered last

- **Severity**: INFO
- **Detects**: A structurally unconditional, method-agnostic chain precedes later chains. Spring Security 7 already rejects a non-last `anyRequest()` chain at startup (`UnreachableFilterChainException`), so in practice this reaches equivalent matchers such as a method-agnostic `/**`. A GET-only `/**` matcher is not a global catch-all. Typed composites retain unknown branches; rendered descriptions are never used to prove coverage.
- **Recommendation**: Give earlier chains an explicit securityMatcher and keep the catch-all (any request) chain last by @Order.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/configuration/java.html#_multiple_httpsecurity_instances>

### SEC-AUTHZ-005 - Broader authorizeHttpRequests matchers should not shadow narrower ones

- **Severity**: INFO (HIGH for a supported unconditional grant shadowing a later constant denial or non-anonymous restriction)
- **Detects**: An unconditional, method-agnostic matcher precedes later authorization mappings in the same chain. The default is an ordering advisory; unconditional grant (`permitAll`), unconditional denial (`denyAll`), non-anonymous restriction (`authenticated`, `fullyAuthenticated`, `rememberMe`, `hasRole`/`hasAuthority`/`hasAllRoles`/`hasAllAuthorities` excluding `ROLE_ANONYMOUS`), and unknown authorization effects are distinguished. A known unconditional grant hiding a later denial or non-anonymous restriction raises severity to HIGH. Unsupported matcher/manager structure remains unknown.
- **Recommendation**: Register narrower matchers (e.g. requestMatchers("/admin/**").hasRole("ADMIN")) before the broader catch-all, or replace the catch-all with anyRequest() so later requestMatchers additions are rejected at startup instead of silently ignored.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html>

### SEC-AUTHZ-006 - Prefer permitAll within a security chain to ignoring requests

- **Severity**: LOW (HIGH if at least one ignored matcher is structurally proven unconditional)
- **Detects**: Supported native chains with a known empty filter inventory, including Spring's `web.ignoring()` representation. The rule emits **one inventory-scoped finding** listing the observed ignored scopes, not one counted occurrence per matcher or chain. The finding and its retained detail count are both one, even when several patterns are listed; normal detail-text bounds can abbreviate the list. Proven unconditional scopes appear first, retaining their HIGH justification before bounded scopes; original order is preserved within each group. Its single severity is HIGH if any ignored scope is proven unconditional, otherwise LOW.
- **Recommendation**: Prefer `requestMatchers(...).permitAll()` inside a real security chain so public requests retain its security headers and other applicable protections; do not ignore every request. This does not claim that every public endpoint needs CSRF or authentication.
- **Bounds**: Only supported, trustworthy filter inventory proves bypass. A positively nonempty supported native chain is not filterless, even when custom filter types are unknown; this discharges only SEC-AUTHZ-006, not discovery or other-rule uncertainty. Unsupported or unreadable chains and unproven empty placeholders remain unknown, and unknown matcher semantics keep coverage incomplete even when a known filterless chain produces a LOW review. Passive typed matcher facts, never text such as `/**`, prove unconditional scope: HTTP method, base path, composite constraints, and unknown branches matter. No matcher or application callback runs. A normal `permitAll` mapping in a nonempty chain is not this finding.
- **Migration and availability**: Servlet MVC only; WebFlux retains its `SEC-RXF-*` catalogue and Quarkus its native `QS-*` rules. Previously, ignored chains each produced HIGH SEC-AUTHZ-001 advice; they now produce one SEC-AUTHZ-006 review with the severity above. SEC-AUTHZ-001 dismissals still apply to actual filtered-chain findings and are **not copied** to the new ID. Retired SEC-CONFIG-004 remains reserved. Other authentication, header, CSRF, and authorization checks retain their independent evidence and scoring; this is not a generic grouping policy or a change to strict CI eligibility. Partial sample observations remain partial.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/authorize-http-requests.html>

## CSRF

### SEC-CSRF-001 - CSRF protection should stay on for browser-automatic credentials

- **Severity**: HIGH
- **Detects**: Interactive browser login (form, OAuth2/OIDC, one-time-token, passkey/WebAuthn or SAML 2.0) or remember-me credentials are configured without a `CsrfFilter`. Browser-credential relevance is independent of session persistence; `STATELESS` and simultaneous bearer authentication do not erase browser login or remember-me credentials. Custom CSRF matching remains unknown.
- **Recommendation**: Keep CSRF protection for automatically submitted browser credentials; header-bearer-only APIs have different applicability.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html>

### SEC-CSRF-002 - CSRF protection should stay on for HTTP Basic authentication

- **Severity**: MEDIUM
- **Detects**: HTTP Basic is configured without a `CsrfFilter`, independently of session state. Browsers can automatically resend Basic credentials. Mixed browser-login cases already covered by SEC-CSRF-001 do not receive this second penalty.
- **Recommendation**: Keep CSRF protection enabled for browser-reachable HTTP Basic endpoints, or use bearer credentials that browsers do not attach automatically.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html>

## Session management

### SEC-SESSION-001 - Session fixation protection should be enabled

- **Severity**: HIGH
- **Detects**: Recognized login-filter or session-management strategies skip session-fixation protection. Modern form, one-time-token and SAML 2.0 login use per-filter strategies without installing `SessionManagementFilter`. Spring Security 7.1's `webAuthn()` configurer applies no session-authentication strategy to `WebAuthnAuthenticationFilter`, so a session-backed passkey login keeps `NullAuthenticatedSessionStrategy`: the session id and CSRF token are not rotated at login. That case is reported with its own message rather than as an application `none()` opt-out; a passkey filter whose security context is not stored in the HTTP session is not a target. Custom or unreadable strategies remain unknown.
- **Recommendation**: Use the default changeSessionId (or migrateSession) strategy instead of none(). For `webAuthn()`, register an `ObjectPostProcessor<WebAuthnAuthenticationFilter>` that sets a composite strategy (`ChangeSessionIdAuthenticationStrategy` plus `CsrfAuthenticationStrategy`, and any configured concurrency control).
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authentication/session-management.html>

### SEC-SESSION-002 - Session cookie should set the Secure flag

- **Severity**: MEDIUM (LOW outside production when explicitly false)
- **Detects**: A production profile with observed session usage, no direct TLS or chain-local HTTPS redirect, and a session cookie that is not forced Secure (`server.servlet.session.cookie.secure` unset or `false`), or an explicit `server.servlet.session.cookie.secure=false` outside production (at LOW). Tomcat and Jetty mark cookies issued over HTTPS requests Secure regardless of this property, so direct TLS satisfies the check; behind a TLS-terminating proxy the container may see plain HTTP requests. Custom cookie implementations are not observed.
- **Recommendation**: Set server.servlet.session.cookie.secure=true when TLS terminates before the application, and avoid setting secure=false.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/servlet.html>

### SEC-SESSION-003 - Session cookie should set the HttpOnly flag

- **Severity**: MEDIUM
- **Detects**: Explicit `server.servlet.session.cookie.http-only=false` removes the configured HttpOnly safeguard for the supported servlet cookie setting. Actual cookies from custom session/cookie implementations are not observed.
- **Recommendation**: Keep server.servlet.session.cookie.http-only=true to mitigate cookie theft via XSS.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/servlet.html>

### SEC-SESSION-004 - Review SameSite=None on the session cookie

- **Severity**: LOW (MEDIUM when paired with secure=false)
- **Detects**: Explicit `server.servlet.session.cookie.same-site=none` on a session-using application, which lets browsers attach the session cookie to cross-site requests, escalating to MEDIUM when paired with `server.servlet.session.cookie.secure=false` (which modern browsers reject). Unset, `omitted`, `lax` and `strict` are not findings; unset relies on browser defaults (Tomcat 11 writes no attribute) and is not proof of protection.
- **Recommendation**: Keep None only for intentional cross-site delivery (for example embedded or SAML POST flows) with Secure and CSRF protection; otherwise use Lax or Strict.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/servlet.html>

> **Retired: SEC-SESSION-005.** Leaving the timeout property unset still applies Boot's documented 30-minute
> default. Restating an effective default is not a security improvement. The ID remains reserved.

### SEC-SESSION-006 - Review bearer authentication saved in sessions

- **Severity**: LOW
- **Detects**: The actual bearer authentication filter saves its security context to a recognized HTTP-session repository. The holder filter's read repository and `SessionManagementFilter` presence do not establish bearer persistence. Custom save repositories remain unknown.
- **Recommendation**: Confirm persistence is intentional. For header-bearer-only APIs use a request-only save repository; mixed interactive login can intentionally retain sessions.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html#oauth2resourceserver-jwt-stateless>

### SEC-SESSION-007 - Consider configuring concurrent session control

**Retired.** Fires on every stateful `formLogin()` chain that omits `ConcurrentSessionFilter` (`maximumSessions`). Limiting concurrent sessions per user is a domain-specific product choice that breaks normal multi-device logins rather than a baseline Spring Security hardening requirement. The ID remains reserved in `SecurityRuleRegistry.RETIRED_RULE_IDS` so existing `.bootui/boot-ui.yml` dismissals stay valid.

### SEC-SESSION-008 - Remember-me signing key should be sufficiently long

- **Severity**: MEDIUM
- **Detects**: A recognized token-based remember-me service uses a key shorter than 16 characters. The native mechanism is a digest signature, not the previously claimed HMAC. Length is not entropy; persistent-token services are outside this rule. Only length is retained, never the key value in findings.
- **Recommendation**: Configure a long, random remember-me key (16+ characters, generated from a secure source) via rememberMe().key(...), ideally sourced from an externalized secret rather than a literal in configuration.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authentication/rememberme.html>

> **Retired: SEC-SESSION-009.** Penalizing only customized names missed default cookies and did not establish
> whether a prefix's Secure/Domain/Path requirements were satisfied. Cookie prefixes remain useful contextual
> hardening, but a name alone is not proof of correct cookie protection. The ID remains reserved.

## Transport & security headers

### SEC-HEAD-001 - HTTP Strict Transport Security should be emitted

- **Severity**: MEDIUM
- **Detects**: Supported chain header configuration lacks a recognized HSTS writer. Default HSTS emission is conditional on a secure request; writer inventory does not prove delivery. Custom conditions, writers, and external HTTPS/header behavior remain unknown.
- **Recommendation**: Keep the default HstsHeaderWriter (served over HTTPS) so browsers pin TLS for the domain.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-hsts>

### SEC-HEAD-002 - X-Frame-Options (clickjacking protection) should stay enabled

- **Severity**: LOW
- **Detects**: A browser-credential chain lacks an effective recognized framing restriction. An enforcing `frame-ancestors` directive overrides X-Frame-Options even when permissive (`*`); XFO is an alternative only when that enforcing directive is known to be absent. An empty ancestor source list blocks all framing, like `'none'`. Report-only CSP does not override XFO or provide enforcement. Unknown policies cannot establish safe XFO fallback. Arbitrary API chains are not assumed to serve documents; unsupported or multiple enforcing writers remain unknown. LOW matches the reactive SEC-RXF-HEAD-002 and Quarkus clickjacking guidance.
- **Recommendation**: Use a restrictive enforcing `frame-ancestors` policy, or keep `XFrameOptionsHeaderWriter` (DENY/SAMEORIGIN) when that directive is absent. Verify the actual delivered policy separately.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-frame-options>

### SEC-HEAD-003 - A Content-Security-Policy should be defined

- **Severity**: LOW
- **Detects**: A browser-credential chain lacks a recognized enforcing CSP writer. Report-only is not enforcement. This reviews configured browser-document controls, not delivered headers or arbitrary API responses; custom and ambiguous writer composition remain unknown.
- **Recommendation**: Add a ContentSecurityPolicyHeaderWriter with a tailored policy to mitigate XSS and data injection.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-csp>

### SEC-HEAD-004 - X-Content-Type-Options should stay enabled

- **Severity**: LOW
- **Detects**: Supported chain header configuration omits a recognized `X-Content-Type-Options: nosniff` writer. Custom filters and external infrastructure may supply headers; actual delivery is not observed.
- **Recommendation**: Keep the default XContentTypeOptionsHeaderWriter so browsers do not MIME-sniff responses.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-content-type-options>

> **Retired: SEC-HEAD-005.** Modern browsers default to `strict-origin-when-cross-origin`; a missing explicit
> header does not establish the former cross-origin full-URL leakage claim. An application may still choose a
> stricter explicit policy. The ID remains reserved.

> **Retired: SEC-HEAD-006.** A missing Permissions-Policy header does not establish a universally unsafe
> browser-feature policy. Restrictions depend on document features, feature defaults, and embedding requirements.
> Applications can still configure a tailored policy; the ID remains reserved.

### SEC-HEAD-007 - Security response headers should not be globally disabled

- **Severity**: MEDIUM
- **Detects**: A browser-credential chain installs no Spring `HeaderWriterFilter`. This does not prove all delivered security headers are absent: custom filters and external infrastructure can provide them. Individual missing-writer checks avoid repeating this same absence penalty, so this carries MEDIUM (like the reactive SEC-RXF-HEAD-005) rather than scoring lower than disabling a single header.
- **Recommendation**: Remove headers().disable(); keep the default HeaderWriterFilter so security headers are emitted, and only tune individual writers you do not need.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html>

### SEC-HEAD-008 - Review HSTS max-age below the framework default

- **Severity**: LOW
- **Detects**: A supported HSTS writer has a max-age below Spring's one-year default. Zero removes a stored HSTS policy; shorter rollout periods can be deliberate. Omitting `includeSubDomains` is not an independent failure.
- **Recommendation**: Choose max-age for the deployment and rollout. Enable `includeSubDomains` only when all subdomains support HTTPS.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-hsts>

### SEC-HEAD-009 - Review permissive CSP script execution

- **Severity**: LOW
- **Detects**: A supported single enforcing CSP permits unsafe effective script execution or omits every script-element restriction (`script-src-elem`, `script-src`, and `default-src`), unless a script-blocking `sandbox` applies. The bounded parser observes `script-src-elem`/`script-src-attr` fallback, first duplicate directives, nonce/hash/`strict-dynamic` exceptions, and `unsafe-eval` under `script-src`/`default-src`. Spring Security 7.2's exact `{nonce}` template counts as a nonce only when its nonce-generating filter is present in the same chain; scoped request matchers remain unknown. Arbitrary schemes/hosts differ from scoped wildcards. Missing unrelated hardening directives do not add penalties; framing is assessed separately by SEC-HEAD-002. Null, oversized, unsupported, comma-separated, or multiple enforcing policies remain unknown. Report-only policies do not change enforcing-policy conclusions.
- **Calibration**: LOW matches missing CSP (SEC-HEAD-003); an imperfect script restriction is not worse than no restriction in the same browser/authentication scope. Configured-policy inspection does not prove an exploitable injection.
- **Recommendation**: Restrict script execution with application-specific nonce/hash or trusted sources and remove unnecessary eval permissions.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/headers.html#servlet-headers-csp>

### SEC-HEAD-010 - Cross-origin isolation headers should be considered

**Retired.** Fires on nearly every browser-credential Spring MVC chain because Spring Security intentionally omits `Cross-Origin-Opener-Policy` (`COOP`) and `Cross-Origin-Embedder-Policy` (`COEP`) by default. Enabling `COOP`/`COEP` breaks OAuth2/OIDC popups, third-party CDNs, and cross-origin embeds unless the application specifically requires cross-origin isolation (for example for `SharedArrayBuffer`). Matches the retirement of `SEC-HEAD-005` (`Referrer-Policy`) and `SEC-HEAD-006` (`Permissions-Policy`). The ID remains reserved in `SecurityRuleRegistry.RETIRED_RULE_IDS` so existing `.bootui/boot-ui.yml` dismissals stay valid.

## CORS

CORS evidence comes from supported sources attached to the observed security filters, not unused configuration
beans. Dynamic/custom sources and MVC-managed handling remain unknown and are never called. Dependent checks are
**SKIPPED** when no independently observed finding can be established; unknown is not a verified-safe configuration.
Raw origins and origin patterns are not copied into findings.

### SEC-CORS-001 - CORS should not allow all origins

- **Severity**: LOW
- **Detects**: A supported attached CORS policy permits wildcard origins without credentials. This can be intentional for public data and does not itself establish credential disclosure. Credentialed wildcard cases belong to SEC-CORS-002 without a duplicate penalty.
- **Recommendation**: Enumerate the exact trusted origins instead of "*"; use allowedOriginPatterns only for tightly-scoped patterns.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/integrations/cors.html>

### SEC-CORS-002 - CORS must not combine wildcard origins with credentials

- **Severity**: HIGH
- **Detects**: A supported attached policy combines credentials with wildcard trust. Literal `allowedOrigins="*"` plus credentials is rejected by Spring, not a functioning credential-exposure configuration; accepted `allowedOriginPatterns="*"` reflects matching origins and broadly permits credentialed cross-origin access. The finding distinguishes these cases.
- **Scope**: The advisor preserves source mapping order and the owning security chain. Provably shadowed mappings and mappings outside that chain are excluded; unsupported pattern overlap or custom resolution remains incomplete without invoking a matcher or CORS source.
- **Recommendation**: Correct rejected literal-wildcard configuration and restrict credentialed origin patterns to explicitly trusted origins. Whether a browser sends credentials also depends on its cookie/authentication rules.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/integrations/cors.html>

> **Retired: SEC-CORS-003.** Its implementation could only pass or skip: attached CORS handling it could not
> resolve was never a finding, and the skips only degraded scans to partial. The other CORS rules already keep
> unknown attached sources incomplete. The ID remains reserved.

> **Retired: SEC-CORS-004.** Spring supports reflecting requested methods/headers for an allowed origin.
> This does not independently bypass the origin trust boundary. A narrow allowlist can be useful design guidance,
> but it is not a separate credential exposure finding. The ID remains reserved.

### SEC-CORS-006 - CORS should not allow broad origin patterns

- **Severity**: LOW (HIGH when any broad pattern has allowCredentials=true)
- **Detects**: Supported attached origin patterns have broad host scope beyond wildcard cases covered by SEC-CORS-001/002. A scheme wildcard alone does not broaden the trusted host set. The check does not guess public-suffix ownership or penalize every scoped subdomain wildcard. Credentialed broad-host cases raise severity to HIGH; unsupported policies remain unknown.
- **Recommendation**: Replace broad patterns with the exact origins (or tightly-scoped subdomain wildcards such as https://*.example.com) the application trusts; broad patterns combined with credentials let untrusted sites make authenticated cross-site calls.
- **Learn more**: <https://docs.spring.io/spring-framework/reference/web/webmvc-cors.html>

## Method security

### SEC-METHOD-001 - Method security annotations require method security to be enabled

- **Severity**: HIGH
- **Detects**: Bounded class, interface, superclass, and meta-annotation metadata uses a method-security family without matching recognized activation. Pre/post, `@Secured`, and JSR-250 families are tracked separately; default `@EnableMethodSecurity` does not activate all three. Custom infrastructure and unreadable metadata remain unknown.
- **Recommendation**: Enable the matching `@EnableMethodSecurity` family using `prePostEnabled`, `securedEnabled`, or `jsr250Enabled`. Verify proxy boundaries and invocation behavior separately.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html>

### SEC-METHOD-002 - Replace @EnableGlobalMethodSecurity with @EnableMethodSecurity

- **Severity**: LOW
- **Detects**: Observed or natively declared legacy @EnableGlobalMethodSecurity configuration, deprecated since Spring Security 6 and still present in Spring Security 7. Uses bounded, non-initializing configuration-class metadata independently of the method-annotation inventory; ordinary `@Bean` products are not configuration-class candidates. A proven legacy declaration remains a finding even when other definitions are unreadable. Unknown configuration metadata still prevents an absence conclusion; no lazy configuration is instantiated.
- **Recommendation**: Migrate to @EnableMethodSecurity, which enables @PreAuthorize/@PostAuthorize by default and uses the modern AuthorizationManager API.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html>

## Actuator & endpoint exposure

These checks combine **host** selection/access intent with already-instantiated native MVC operation metadata.
BootUI-contributed Actuator defaults are excluded. Scalar and indexed/list settings respect source precedence;
the default web include is `health`, and exclusions (including `*`) win. Both `heapdump` and `shutdown` default to
access `NONE`; endpoint/default access and `max-permitted` caps determine which reads and writes are available.
Invalid settings or native access/enabled conflicts produce analysis errors; unsupported or bounded observations
remain incomplete. Selection does not establish endpoint existence, network reachability, or anonymous access.
Exact native operation methods and paths (including `@Selector` parameterized sub-operations matched against prefix
matchers) are used where supported; custom mappings, overlapping exact/sub-path matchers on template segments, and
separate management-context authorization remain unknown. No endpoint discoverer, operation, matcher, or handler is called.

### SEC-ACT-001 - Actuator endpoints should not all be web-exposed

- **Severity**: HIGH
- **Detects**: Wildcard host web selection includes observed sensitive Actuator operations after exclusions and access limits. An excluded, unavailable, or absent operation does not establish exposure. Authentication and network restrictions are separate from selection.
- **Recommendation**: Expose only the endpoints you need (e.g. health, info) and secure the rest behind authentication.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing>

### SEC-ACT-002 - Sensitive actuator endpoints should not be exposed

- **Severity**: HIGH
- **Detects**: Explicit host selection includes observed sensitive operations after exclusions and access limits. Wildcard selection belongs to SEC-ACT-001, avoiding a second penalty for the same selection. Uninstantiated or unsupported operation inventories remain unknown rather than inferred from endpoint IDs.
- **Recommendation**: Remove sensitive endpoints from management.endpoints.web.exposure.include (or add them to management.endpoints.web.exposure.exclude) so they are not reachable, or protect them with authentication.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing>

### SEC-ACT-003 - Exposed actuator endpoints should be protected by a security chain

- **Severity**: MEDIUM
- **Detects**: An exact observed, selected operation beyond health/info has a supported unconditional grant in its first matching chain. A protected `/env` or base-path sample cannot stand in for other operations such as `/prometheus`; operation HTTP methods matter. Earlier unsupported chains or mappings block conclusions. No matching chain, custom authorization, and separate management contexts remain unknown rather than proving anonymous access.
- **Recommendation**: Require authentication/authorization for the actuator base path -- either inside the chain that matches it (e.g. requestMatchers(EndpointRequest.toAnyEndpoint()).hasRole("ADMIN")) or through a dedicated SecurityFilterChain with a securityMatcher for that path.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security>

### SEC-ACT-004 - Actuator health details/components should not be exposed unconditionally

**Retired.** Duplicate of the Spring Advisor's `SPRING-MGMT-003` (`MEDIUM`), which remains always active across Spring MVC and WebFlux (with or without Spring Security) and covers `management.endpoint.health.show-details=always` and `show-components=always` alongside `show-values=always`. `SEC-ACT-004` also fired even when `/actuator/health` required authentication in `SecurityFilterChain`. The ID remains reserved in `SecurityRuleRegistry.RETIRED_RULE_IDS` so existing `.bootui/boot-ui.yml` dismissals stay valid.

### SEC-ACT-005 - The actuator shutdown endpoint should not be enabled

- **Severity**: HIGH
- **Detects**: An observed shutdown write operation is selected by effective host web exposure and unrestricted access. The default is `NONE`, and a read-only cap removes writes. A property alone does not establish an available or anonymously reachable shutdown operation.
- **Recommendation**: Keep the shutdown endpoint disabled (the default); if you truly need it, restrict it to a secured management port behind strict authentication.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.enabling>

### SEC-ACT-006 - Sensitive actuator endpoints should use an isolated management port

- **Severity**: INFO
- **Detects**: Selected observed management operations beyond health/info share the application listener. An unset or equal management port is shared; `-1` disables management HTTP; an explicit random port (`0`) is separate. Separate port configuration alone does not establish a private interface, network policy, or authorization.
- **Recommendation**: Consider a separate listener together with explicit network restrictions and authorization; a different port alone is not an isolation guarantee.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/monitoring.html#actuator.monitoring.customizing-management-server-port>

### SEC-ACT-007 - Actuator env/configprops values must stay sanitized

- **Severity**: HIGH
- **Detects**: A selected observed `env` or `configprops` operation has host `show-values=always`. This may disclose values to callers allowed to reach it; it does not bypass authorization or establish what custom sanitizers return. Disabled, unavailable, and unobserved operations do not produce a disclosure claim.
- **Recommendation**: The default is `never`. Use `when-authorized` only with appropriate authorized roles, and review endpoint access independently.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.sanitization>

## OAuth2 / JWT resource server

> **Retired: SEC-OAUTH-001.** It could only pass or skip. Spring Security 7.1's
> `OAuth2ResourceServerConfigurer` fails startup unless `jwt()`, `opaqueToken()` or an
> `AuthenticationManagerResolver` is configured, and `jwt()` requires a decoder; custom resolvers, managers and
> hand-built bearer filters stay opaque to passive inspection either way. The ID remains reserved.

### SEC-OAUTH-002 - Validate the JWT audience claim

- **Severity**: INFO
- **Detects**: An observed Boot-managed JWT decoder lacks explicit audience configuration. Boot 4 supports `spring.security.oauth2.resourceserver.jwt.audiences`, including indexed/list binding. Active native factory provenance is required. Custom decoders and unrelated validator beans neither prove nor disprove audience validation; unsupported provenance remains unknown.
- **Recommendation**: For Boot-managed validation configure `spring.security.oauth2.resourceserver.jwt.audiences`. For a custom decoder attach the audience validator directly and verify its behavior separately.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html#oauth2resourceserver-jwt-validation>

### SEC-OAUTH-003 - Review static verification-key rotation

- **Severity**: INFO
- **Detects**: A public-key location is configured without issuer/JWK metadata. This is an operational rotation reminder, not proof of weak validation or unrotatable keys; custom decoder behavior is not inferred.
- **Recommendation**: Document replacement and rollover for the configured trust anchor. Static keys can rotate out of band; remote JWKS is optional.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html>

### SEC-OAUTH-004 - JWT issuer and JWK endpoints should use HTTPS

- **Severity**: HIGH
- **Detects**: A production profile with `spring.security.oauth2.resourceserver.jwt.issuer-uri` or `jwk-set-uri` using plain HTTP (surrounding whitespace ignored). Discovery metadata or signing keys fetched without transport authentication can be modified by an active network attacker. Like SEC-RXF-OAUTH2-003, development profiles are not flagged, so a local `http://localhost` identity provider is not a finding.
- **Recommendation**: Use HTTPS issuer and JWK endpoints with certificate validation enabled; reserve HTTP endpoints for isolated test environments.
- **Learn more**: <https://www.rfc-editor.org/rfc/rfc8414.html#section-3.3>

### SEC-OAUTH-005 - Opaque-token introspection must use HTTPS

- **Severity**: HIGH
- **Detects**: A production profile with `spring.security.oauth2.resourceserver.opaquetoken.introspection-uri` using plain HTTP. Bearer tokens and the resource server's client credentials cross this channel. Servlet parity with SEC-RXF-OAUTH2-004; only the property name is reported and no introspection occurs. A custom introspector that ignores the property is not observed.
- **Recommendation**: Use an HTTPS introspection endpoint and validate the authorization server certificate.
- **Learn more**: <https://www.rfc-editor.org/rfc/rfc7662.html#section-4>

### SEC-OAUTH-006 - OAuth2 client provider endpoints must use HTTPS

- **Severity**: HIGH
- **Detects**: A production profile with a `spring.security.oauth2.client.provider.<id>` `issuer-uri`, `authorization-uri`, `token-uri`, `jwk-set-uri` or `user-info-uri` using plain HTTP, where the provider is referenced by a client registration (`registration.<id>.provider`, or a registration with the same id). The token endpoint receives the client secret and authorization code; discovery, JWK-set and user-info responses establish the user's identity. Provider and registration ids are discovered only from bounded native map-backed configuration sources, so environment-variable-only providers are not enumerated. Only property names are reported.
- **Recommendation**: Use HTTPS for every OAuth2 client provider endpoint and keep certificate validation enabled; reserve HTTP providers for isolated local development.
- **Learn more**: <https://www.rfc-editor.org/rfc/rfc6749.html#section-3.2>

## Configuration hygiene

### SEC-CONFIG-001 - Spring Security debug mode should be off

- **Severity**: MEDIUM
- **Detects**: Detects Spring Security's top-level `DebugFilter`, which is installed by `@EnableWebSecurity(debug = true)` and logs filter chains and request details. `spring.security.debug` is not a Spring Boot property and is not treated as a signal.
- **Recommendation**: Disable security debug mode outside local development; it leaks configuration and request information.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/configuration/java.html>

### SEC-CONFIG-002 - H2 console should not be enabled in production

- **Severity**: HIGH
- **Detects**: Reviews explicit `spring.h2.console.enabled=true` in production. This is host configuration intent, not proof that an H2 console endpoint exists or is anonymously reachable; runtime console registration is not inspected.
- **Recommendation**: Disable the H2 console in production (keep it to dev profiles) so frame-options are not loosened and the database UI is not reachable.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/data/sql.html#data.sql.h2-web-console>

### SEC-CONFIG-005 - Error responses should not leak stack traces or internal messages

**Retired.** Duplicate of the Spring Advisor's `SPRING-WEB-004` (`MEDIUM`), which remains always active across Spring MVC and WebFlux (with or without Spring Security) and also covers `spring.web.error.include-exception=true` while ignoring DevTools' development-only defaults. The ID remains reserved in `SecurityRuleRegistry.RETIRED_RULE_IDS` so existing `.bootui/boot-ui.yml` dismissals stay valid.

### SEC-CONFIG-006 - Application should enforce HTTPS in production

- **Severity**: LOW
- **Detects**: Reviews production deployments without complete direct TLS or supported chain-local redirect evidence. Another chain's redirect and forwarding settings do not prove global protection. Basic/form transport findings suppress this duplicate generic review; external TLS remains unverified.
- **Recommendation**: Enforce HTTPS at the server or trusted edge. Verify edge policy separately and configure trusted forwarding only after establishing that policy.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/servlet.html#web.servlet.embedded-container.configure-ssl>

### SEC-CONFIG-007 - Configuration should not hold literal secret values

- **Severity**: HIGH
- **Detects**: A bounded, known local application configuration source contains a literal string under a credential-shaped terminal key such as password, secret, token, api-key, client-secret, or private-key. Lifetime/shape suffixes, boolean literals (`true`/`false`), numeric literals, and URLs (`://`) are excluded. Higher-priority known sources shadow lower literals using canonical `[._-]` key normalization, and key-scoped property-source barriers that do not touch secret keys are ignored; unknown provenance cannot establish hardcoding. Arbitrary external, Vault/config-server, remote, dynamic, and config-tree sources are not enumerated to retrieve values. Unresolved references are not findings. Only the key name is reported, never its value; incomplete source coverage remains unknown rather than a complete pass.
- **Recommendation**: Move the literal value out of the configuration file into an environment variable, a secrets manager, or a mounted config-tree secret, and reference it with ${ENV_VAR_NAME} instead of a hardcoded literal.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/features/external-config.html>

### SEC-CONFIG-008 - StrictHttpFirewall should not relax its default URL protections

- **Severity**: HIGH (MEDIUM when an unwired DefaultHttpFirewall bean is registered)
- **Detects**: The actual `FilterChainProxy` uses `DefaultHttpFirewall` or an exact native `StrictHttpFirewall` whose blocklist has been relaxed for recognized default URL tokens (HIGH), or an unwired `DefaultHttpFirewall` bean is registered in the application context (MEDIUM). Custom firewalls, subclasses, unreadable blocklists, and custom blocklist collections remain unknown: the check is skipped with incomplete coverage, not passed, without invoking their callbacks. Independent known findings remain available. The finding requests compatibility review rather than proving a downstream matcher bypass.
- **Recommendation**: Keep the StrictHttpFirewall defaults instead of DefaultHttpFirewall; only relax a specific token (e.g. setAllowUrlEncodedSlash(true)) after verifying every downstream matcher and handler safely tolerates it.
- **Learn more**: <https://docs.spring.io/spring-security/reference/servlet/exploits/firewall.html>

### SEC-CONFIG-009 - Spring Security framework logging should not run at DEBUG/TRACE in production

- **Severity**: MEDIUM
- **Detects**: Configured security logger levels are DEBUG/TRACE in production, including more-specific child overrides and root fallback. An INFO parent does not hide a DEBUG child, and a specific quiet override is respected. Logger names are discovered only from bounded known configuration maps; programmatic logging changes are not observed. Dedicated `DebugFilter` behavior remains SEC-CONFIG-001.
- **Recommendation**: Keep org.springframework.security logging at INFO or WARN in production; reserve DEBUG/TRACE for local troubleshooting.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/features/logging.html#features.logging.log-levels>

### SEC-PROXY-001 - Restrict forwarded-header trust to verified reverse proxies

- **Severity**: LOW (MEDIUM when trusted/internal proxy patterns match all IPs)
- **Detects**: Host configuration enables forwarded-header processing via `server.request.header.forwarded.strategy` (`web-server`, `framework`) or `server.forward-headers-strategy` (`native`, `framework`), escalating to MEDIUM when `server.tomcat.remoteip.internal-proxies` or `server.tomcat.remoteip.trusted-proxies` matches arbitrary public IP addresses.
- **Recommendation**: Ensure untrusted clients cannot reach the application directly or spoof `Forwarded` / `X-Forwarded-*` headers, and restrict proxy trust patterns to actual ingress CIDR ranges.
- **Learn more**: <https://docs.spring.io/spring-boot/how-to/webserver.html>

---

## WebFlux (reactive) rules

The Security advisor also supports Spring WebFlux (reactive) applications. On the reactive stack the Spring adapter
reads already-instantiated application `SecurityWebFilterChain` singletons, excluding BootUI's own permit-all chain,
and inspects supported native filter, header-writer, attached CORS, and configuration metadata. It does not create
lazy, prototype, or factory beans, enumerate unused decoder/client beans as proof of effective authentication, or
subscribe to a custom chain's filter publisher. It maps those observations into framework-neutral records before
the shared engine evaluates the rules. Availability is gated on at least one application
`SecurityWebFilterChain` bean.

The reactive checks share the same severity scale as the servlet checks. Rule IDs start with
`SEC-RXF-` to distinguish them from the servlet rules. They are passive review prompts, not authorization verdicts:
Spring Security exposes installed `WebFilter`s but not the decisions inside an `AuthorizationWebFilter`, decoder-local
JWT validators, custom management-path policy, reverse-proxy TLS policy, handler-level CORS, or custom filter behavior.
Known framework types are recognized by their actual classes, not coincidental simple names. Inventories and policy
text are bounded; unsupported custom implementations and reached limits remain incomplete. No custom matcher,
authorization manager, converter, decoder, repository, header writer, CORS source, or external property-source callback
is invoked to infer behavior. Dependent rules skip instead of treating unknown evidence as absence, while independently
known findings survive. Incomplete checks make the report `PARTIAL`; only genuine failures enter `analysisErrors`,
not skipped checks.
FactoryBean product types are read only from declarative metadata; even an already-created factory's `getObjectType()`
is not called.

Configuration is captured afresh for each scan using the shared passive Spring snapshot. Native Boot application-info,
command-line, origin-aware system-environment, config-data, and BootUI override sources retain precedence without
invoking application source or value callbacks. Native read-only map wrappers are accepted only after their backing
map is verified; opaque backing maps remain barriers. Random-value sources block only the `random.` namespace and
are never sampled. Unsupported individual values block their own keys rather than unrelated configuration; unknown
source inventories still make affected checks incomplete.

The current 39-rule catalog removes two duplicate authorization-filter absence checks, adds structurally supported
chain-ordering and `authorizeExchange` shadowing advisories (`SEC-RXF-AUTHZ-004`, `SEC-RXF-AUTHZ-006`), adds OAuth2
client provider endpoint transport (`SEC-RXF-OAUTH2-005`, including `issuer-uri`), adds forwarded-header proxy-trust
review (`SEC-RXF-PROXY-001`), and provides WebFlux parity for password encoders, Boot default accounts, reactive method
security, JWT audiences, and reactive session cookies (`SEC-RXF-AUTH-001..005`, `SEC-RXF-HEAD-007`,
`SEC-RXF-METHOD-001`, `SEC-RXF-OAUTH2-006`, `SEC-RXF-SESSION-002..004`). Previously retired `SEC-RXF-OAUTH2-001`
(unrelated validator-bean inference) and `SEC-RXF-CONFIG-001` (unsupported `spring.security.debug` property) remain
reserved; neither is revived.
The advisor distinguishes actual reactive form, one-time-token and OAuth2/OIDC login from OAuth client grant machinery, Basic credentials
from header-only bearer credentials, and observed framework defaults from custom/unknown behavior.

### SEC-RXF-AUTH-001 - Reactive password encoder must not store credentials in plain text

- **Severity**: CRITICAL
- **Detects**: A supported active `UserDetailsRepositoryReactiveAuthenticationManager` selects `NoOpPasswordEncoder` for password encoding (directly or via `DelegatingPasswordEncoder`). Unused `PasswordEncoder` beans are not evidence of effective storage; custom reactive authentication managers and unreadable encoders remain unknown and are never invoked.
- **Recommendation**: Use a delegating encoder (`PasswordEncoderFactories.createDelegatingPasswordEncoder()`) backed by bcrypt, Argon2, or PBKDF2.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

### SEC-RXF-AUTH-002 - Reactive password encoder should not use a weak or legacy algorithm

- **Severity**: HIGH
- **Detects**: A supported active `UserDetailsRepositoryReactiveAuthenticationManager` selects a weak or legacy encoder (`StandardPasswordEncoder`, `MessageDigestPasswordEncoder`, `Md4PasswordEncoder`, `LdapShaPasswordEncoder`) for new hashes. A `DelegatingPasswordEncoder`'s legacy matching map is not penalized.
- **Recommendation**: Migrate to bcrypt, Argon2, or PBKDF2 via a `DelegatingPasswordEncoder` so hashes upgrade over time.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

### SEC-RXF-AUTH-003 - Reactive BCrypt password encoder should use an adequate work factor

- **Severity**: LOW
- **Detects**: A supported active `UserDetailsRepositoryReactiveAuthenticationManager` selects `BCryptPasswordEncoder` with a readable strength below the framework default of 10. Unknown encoders or unreadable cost metadata remain incomplete rather than passing.
- **Recommendation**: Use a BCrypt strength of at least 10 (the default) so password hashing stays computationally expensive; raise it as hardware improves, or migrate to Argon2/PBKDF2.
- **Learn more**: <https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html>

### SEC-RXF-AUTH-004 - Review the Boot property-backed reactive default account

- **Severity**: MEDIUM
- **Detects**: Spring Boot's auto-configured `MapReactiveUserDetailsService` (`ReactiveUserDetailsServiceAutoConfiguration`) is attached to an active `UserDetailsRepositoryReactiveAuthenticationManager` with an explicitly configured `spring.security.user.password`. The password value itself is never retained.
- **Recommendation**: Replace the single property-based user with a real `ReactiveUserDetailsService` or external identity provider for anything beyond local demos.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/spring-security.html>

### SEC-RXF-AUTH-005 - Do not run production on Spring Boot's auto-generated reactive default user

- **Severity**: HIGH
- **Detects**: A production profile runs with Spring Boot's auto-configured `MapReactiveUserDetailsService` attached to an active reactive authentication manager and no explicit `spring.security.user.password`. A username-only override still leaves the generated password. Explicit passwords belong to `SEC-RXF-AUTH-004`.
- **Recommendation**: Register a real `ReactiveUserDetailsService`, `ReactiveAuthenticationManager`, or external identity provider before running in production; do not rely on the console-logged generated password.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/spring-security.html>

### SEC-RXF-AUTHZ-001 - Every reactive filter chain should enforce authorization

- **Severity**: HIGH
- **Detects**: A chain whose filters were successfully observed installs no `AuthorizationWebFilter`.
- **Recommendation**: Configure `authorizeExchange(...)` on every chain that handles application traffic; verify custom filters separately.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html>

> **Retired: SEC-RXF-AUTHZ-002.** Its missing `AuthorizationWebFilter` evidence is already covered by
> `SEC-RXF-AUTHZ-001`. A catch-all qualifier did not establish an independent issue; the ID remains reserved.

`anyExchange().permitAll()` still installs an `AuthorizationWebFilter`; runtime filter inspection therefore does not
claim to distinguish `permitAll`, `authenticated`, role-based, or custom authorization decisions.

> **Retired: SEC-RXF-AUTHZ-003.** A second application-wide penalty duplicated the missing-authorization
> findings already emitted per chain. Anonymous authentication filters also do not establish real login.
> The ID remains reserved.

### SEC-RXF-AUTHZ-004 - Place unconditional reactive chains after scoped chains

- **Severity**: INFO
- **Detects**: A structurally known unconditional chain precedes another application chain in known first-match order.
- **Recommendation**: Put scoped chains before the unconditional fallback and review their declared order. An unconditional matcher does not imply permissive authorization.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html>

The supported proof is Spring's `anyExchange()` matcher or a method-unconstrained `/**` path matcher. A method-qualified
`GET /**`, rendered matcher text, custom matcher, or composite/negated matcher does not establish unconditional scope.
Custom dynamic ordering remains inconclusive; no matcher or `Ordered.getOrder()` callback is executed.

### SEC-RXF-AUTHZ-006 - Broader authorizeExchange matchers should not shadow narrower ones

- **Severity**: INFO (HIGH when permitAll shadows a narrower denial or restriction)
- **Detects**: An unconditional, method-agnostic `ServerWebExchangeMatcher` (`anyExchange()` or `PathPatternParserServerWebExchangeMatcher` for `/**`) precedes later `authorizeExchange` entries inside `DelegatingReactiveAuthorizationManager`, making later rules unreachable. Escalates to HIGH when a broad `permitAll()` shadows a later `denyAll()` or authenticated/authority restriction. Custom or opaque matchers remain incomplete rather than guessed; no matcher or reactive publisher is subscribed.
- **Recommendation**: Register narrower `pathMatchers(...)` rules before the broader catch-all, or use `anyExchange()` last so later matcher registrations are rejected at startup instead of silently ignored.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/authorization/authorize-http-requests.html>

### SEC-RXF-CSRF-001 - Reactive OAuth2/OIDC or formLogin() chains should enable CSRF protection

- **Severity**: HIGH
- **Detects**: A fully observed chain with an actual OAuth2 login filter (including Spring's OIDC session-registry variant), or Spring's form-login or one-time-token authentication converter, has no `CsrfWebFilter`. OAuth2 authorization-code client grants alone are not login.
- **Recommendation**: Keep CSRF enabled for browser login chains; configure the appropriate reactive token repository.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/csrf.html>

### SEC-RXF-CSRF-002 - Review CSRF protection for reactive HTTP Basic chains

- **Severity**: MEDIUM
- **Detects**: A fully observed HTTP Basic chain has no `CsrfWebFilter`, excluding browser-login chains already covered by `SEC-RXF-CSRF-001`. A different chain's CSRF filter does not protect this chain.
- **Recommendation**: Keep CSRF protection for browser-accessible Basic authentication, or establish that clients cannot automatically attach credentials. Statelessness alone is not a defense; bearer-only APIs are not flagged.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/csrf.html>

For both reactive CSRF checks, an installed filter establishes the supported matcher scope only when its held
`requireCsrfProtectionMatcher` is Spring's `CsrfWebFilter.DEFAULT_CSRF_MATCHER`. Custom, composed, or unreadable
matchers leave the applicable check skipped and coverage incomplete, not assessed-safe and not an automatic finding.
No matcher is executed. Unknown matcher metadata on bearer-only or no-credential chains does not limit these checks;
a known missing-filter finding on another relevant chain survives. Rule IDs, severities, and dismissal identities
are unchanged. This is reactive matcher evidence, not servlet firewall or Quarkus CSRF coverage.

### SEC-RXF-CORS-001 - CORS should not allow wildcard origins in reactive applications

- **Severity**: LOW
- **Detects**: An inspected source attached to an installed `CorsWebFilter` uses exact `*` origins or origin patterns. Legal credentialed wildcard reflection is reported only by `SEC-RXF-CORS-002`; a rejected literal wildcard-plus-credentials configuration receives a configuration review here instead.
- **Recommendation**: Public, noncredentialed resources may intentionally permit all origins. Otherwise enumerate trusted origins; do not interpret Spring's rejection of literal wildcard credentials as working credentialed sharing.
- **Learn more**: <https://docs.spring.io/spring-framework/reference/web/webflux-cors.html>

### SEC-RXF-CORS-002 - Credentialed reactive CORS must not trust every origin pattern

- **Severity**: HIGH
- **Detects**: An inspected installed CORS source uses legal `allowedOriginPatterns="*"` plus `allowCredentials=true`, without a literal wildcard origin that Spring would reject first. This reflects arbitrary origins while allowing credentials.
- **Recommendation**: Specify explicit trusted origins when using `allowCredentials(true)`.
- **Learn more**: <https://docs.spring.io/spring-framework/reference/web/webflux-cors.html>

Spring separately rejects `allowedOrigins="*"` with credentials; that invalid combination remains covered by
`SEC-RXF-CORS-001`, not misreported as a live credentialed wildcard policy.

### SEC-RXF-CORS-003 - Reactive CORS should not allow broad origin patterns

- **Severity**: LOW (HIGH when any broad pattern has allowCredentials=true)
- **Detects**: An installed source has broad host patterns such as `https://*`, `*://*`, or a single-label wildcard suffix. Configurations with exact wildcard origins/patterns are left to `SEC-RXF-CORS-001`/`SEC-RXF-CORS-002` to avoid duplicate findings.
- **Recommendation**: Review intentional public sharing without credentials; restrict credentialed sharing to trusted origins. A wildcard scheme with an exact host (`*://app.example.com`) is not arbitrary-host trust. Scoped subdomains are not classified using a guessed public-suffix or ownership list.
- **Learn more**: <https://docs.spring.io/spring-framework/reference/web/webflux-cors.html>

### SEC-RXF-HEAD-001 - HSTS header should be configured for reactive applications over TLS

- **Severity**: MEDIUM
- **Detects**: Direct server TLS or an unconditional HTTPS redirect in this chain is configured, and its fully inspected header mechanism has no HSTS writer. Forwarded-header handling and a redirect in another chain do not establish this chain's TLS posture.
- **Recommendation**: Keep Spring Security's `StrictTransportSecurityServerHttpHeadersWriter` defaults. Static configuration is not proof of headers delivered by a proxy or of browser receipt.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-hsts>

### SEC-RXF-HEAD-002 - X-Frame-Options header should be set in reactive chains

- **Severity**: LOW
- **Detects**: A chain with an observed interactive browser login (form, one-time-token or OAuth2/OIDC) has a fully inspected header configuration without effective framing protection. Bearer-only and Basic API chains are not assumed to serve documents, matching servlet SEC-HEAD-002. A known enforcing `frame-ancestors` directive overrides X-Frame-Options, so `frame-ancestors *` is flagged even alongside `X-Frame-Options: DENY`. X-Frame-Options remains an alternative only when the enforcing directive is known absent; report-only framing does not override it.
- **Recommendation**: For browser documents, keep `XFrameOptionsServerHttpHeadersWriter` or enforce a restrictive framing policy. Supported single-header static equivalents are recognized; custom/conditional writers or ambiguous same-header composition remain inconclusive.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-frame-options>

### SEC-RXF-HEAD-003 - X-Content-Type-Options should be set in reactive chains

- **Severity**: LOW
- **Detects**: A chain has a fully inspected Spring Security header mechanism without a content-type-options writer or supported static `X-Content-Type-Options: nosniff` equivalent.
- **Recommendation**: Keep `ContentTypeOptionsServerHttpHeadersWriter`. Unknown/custom writer effects do not prove that delivered responses lack `nosniff`.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-content-type-options>

### SEC-RXF-HEAD-004 - Review Content-Security-Policy enforcement for reactive browser chains

- **Severity**: LOW
- **Detects**: A chain with an observed interactive browser login (form, one-time-token or OAuth2/OIDC) has a fully inspected Spring Security header configuration with no CSP or only a report-only policy. Bearer-only and Basic API chains are no longer flagged, matching servlet SEC-HEAD-003. Spring's unconfigured native CSP writer emits no header and does not establish a policy. An enforcing policy alongside report-only monitoring is valid in either writer order.
- **Recommendation**: For browser-facing responses, define a tailored enforcing CSP; keep report-only mode bounded to rollout/monitoring.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-csp>

Spring Security intentionally supplies no CSP default because a reasonable policy depends on application context, so
this is low-severity browser hardening advice rather than a framework-misconfiguration verdict.
The shared parser analyzes one bounded policy only. Callers independently establish enforcement and scope; multiple
same-header writers, comma-separated policies, oversized policies, unreadable fields, and custom writers remain
incomplete rather than becoming a scalar last-writer policy or a guessed union.

### SEC-RXF-HEAD-005 - Security headers should not be disabled in reactive chains

- **Severity**: MEDIUM
- **Detects**: A fully observed chain contains recognized credential-authentication or authorization filters but no `HttpHeaderWriterWebFilter`. Anonymous identity alone does not count as credential authentication.
- **Recommendation**: Keep Spring Security's default header mechanism or verify equivalent custom/proxy protections. This is a framework-configuration observation, not proof that delivered responses have no security headers.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html>

### SEC-RXF-HEAD-006 - Review HSTS max-age values below Spring Security's one-year default

- **Severity**: LOW
- **Detects**: A recognized HSTS writer has an observed max-age below Spring Security's one-year default (31,536,000 seconds). An unreadable max-age is inconclusive, not a passing default.
- **Recommendation**: Distinguish `max-age=0`, which removes the browser's policy, from a shorter intentional rollout. RFC 6797 mandates no universal one-year minimum; `includeSubDomains` is a separate deployment decision.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-hsts>

### SEC-RXF-HEAD-007 - Review permissive CSP script execution in reactive chains

- **Severity**: LOW
- **Detects**: A supported single enforcing `Content-Security-Policy` on a reactive chain permits `'unsafe-inline'`, `'unsafe-eval'`, an unrestricted script source (`*` or scheme-only source), or has no effective script-element directive after accounting for `script-src`/`default-src` fallback, `script-src-elem`/`script-src-attr`, first-duplicate-directive precedence, nonce/hash overrides, `'strict-dynamic'`, and `sandbox` without `allow-scripts` via `CspPolicy.analyze`. Spring Security 7.2's exact `{nonce}` template counts as a nonce only when its nonce-generating web filter is present in the same chain; exchange-scoped CSP writers remain unknown. Report-only policies do not establish enforcement; framing is reviewed separately by `SEC-RXF-HEAD-002`. Unsupported or multiple enforcing policies stay unknown, not clean.
- **Calibration**: LOW matches missing CSP (SEC-RXF-HEAD-004); an imperfect script restriction must not cost more than no restriction in the same browser/authentication scope.
- **Recommendation**: Restrict script execution with application-specific nonces/hashes or explicit trusted origins and remove unnecessary `'unsafe-eval'` permissions.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/headers.html#webflux-headers-csp>

### SEC-RXF-METHOD-001 - Method security annotations require reactive method security to be enabled

- **Severity**: HIGH
- **Detects**: Application beans declare method-security annotations (`@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, `@PostFilter`, `@Secured`, `@RolesAllowed`, `@DenyAll`, `@PermitAll`) across bounded class, interface, superclass, and meta-annotation hierarchies without matching recognized reactive method-security activation (`@EnableReactiveMethodSecurity` / `ReactiveAuthorizationManagerMethodSecurityConfiguration` / `ReactiveMethodSecurityConfiguration` or reactive pre/post authorization advisors). Imperative `@EnableMethodSecurity` does not activate reactive publisher authorization, and `@EnableReactiveMethodSecurity` supports only the pre/post annotation family.
- **Recommendation**: Enable `@EnableReactiveMethodSecurity` and use `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, and `@PostFilter` on reactive publisher methods. Verify proxy boundaries and invocation behavior separately.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/authorization/method.html>

### SEC-RXF-ACT-001 - Actuator endpoints should not be exposed with a wildcard

- **Severity**: HIGH
- **Detects**: Wildcard web selection leaves at least one sensitive endpoint configuration permitted after host exclusions, endpoint access, default access, and maximum-permitted caps.
- **Recommendation**: Select only needed endpoints and verify their actual availability, operations, and authorization. Configuration selection is not proof of callable or anonymous endpoints.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.exposing>

All five reactive Actuator rules consume the focused shared Spring security observation. It binds bounded scalar/list
and indexed selection, defaults to health, gives `exclude=*` precedence, and accounts for disabled management HTTP and
access caps. Both heapdump and shutdown default to access `NONE`; shutdown requires write access, so a read-only cap
does not expose its operation. BootUI's contributed defaults are not host choices. Invalid/conflicting configuration
is reported as a failure; unsupported evidence remains incomplete.

### SEC-RXF-ACT-002 - Sensitive Actuator endpoints should be explicitly reviewed

- **Severity**: HIGH
- **Detects**: Effective selection permits sensitive endpoint configuration after exclusions and access rules, excluding wildcard selection already reported by `SEC-RXF-ACT-001`.
- **Recommendation**: Verify actual endpoint availability and protect management access through authorization and network restrictions.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security>

### SEC-RXF-ACT-003 - Review authorization for broad reactive Actuator exposure

- **Severity**: MEDIUM
- **Detects**: Effective Actuator selection goes beyond health/info while every fully observed application chain omits `AuthorizationWebFilter`, without a separate management listener.
- **Recommendation**: Verify the actual management path/port has explicit authorization or a restricted network path.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.security>

This rule does not establish exact management-path authorization. A separate management context is explicitly
inconclusive rather than assumed to inherit application-chain policy.

### SEC-RXF-ACT-004 - Consider isolating Actuator endpoints on a separate management port

- **Severity**: INFO
- **Detects**: Effective selection goes beyond health/info without a separate enabled management listener. An explicitly equal fixed application/management port is still shared; `-1` disables management HTTP rather than isolating it.
- **Recommendation**: Consider a separate listener with explicit network binding and access restrictions. A different or dynamically allocated port alone is not a firewall.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/monitoring.html#actuator.monitoring.customizing-management-server-port>

### SEC-RXF-ACT-005 - Reactive Actuator env/configprops values must stay sanitized

- **Severity**: HIGH
- **Detects**: Effective configuration permits `env` or `configprops` web selection and the host explicitly sets the corresponding `management.endpoint.<id>.show-values=always`. This permits unsanitized values for endpoint callers; it does not establish anonymous reachability.
- **Recommendation**: Use `never` unless callers should see values. For authorized disclosure use `when-authorized` with appropriate roles, and verify endpoint authorization separately.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/actuator/endpoints.html#actuator.endpoints.sanitization>

### SEC-RXF-OAUTH2-002 - Review rotation for reactive JWT static public keys

- **Severity**: INFO
- **Detects**: A supported `spring.security.oauth2.resourceserver.jwt.public-key-location` declaration without an issuer or JWKS declaration taking precedence. Configuration does not prove a custom decoder's effective settings.
- **Recommendation**: Document out-of-band rotation for this valid static trust anchor. Remote JWKS is optional, not a requirement for secure verification.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html>

### SEC-RXF-OAUTH2-003 - JWT issuer URI and JWKS URI should use HTTPS in reactive applications

- **Severity**: HIGH
- **Detects**: A production profile declares a plain-HTTP JWT issuer or JWKS URI. Leading/trailing whitespace is ignored; only property names are reported, never URLs, and custom decoder behavior is not inferred.
- **Recommendation**: Use HTTPS to prevent token metadata from being intercepted or tampered.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html>

### SEC-RXF-OAUTH2-004 - Opaque-token introspection must use HTTPS in reactive production applications

- **Severity**: HIGH
- **Detects**: A production profile declares a plain-HTTP opaque-token introspection URI. No introspection occurs; evidence contains the property name, not its value, and does not establish custom introspector settings.
- **Recommendation**: Use HTTPS and validate the authorization server certificate.
- **Learn more**: <https://www.rfc-editor.org/rfc/rfc7662.html#section-4>

### SEC-RXF-OAUTH2-005 - OAuth2 client provider endpoints must use HTTPS in reactive production applications

- **Severity**: HIGH
- **Detects**: A production profile with a registration-linked `spring.security.oauth2.client.provider.<id>` `issuer-uri`, `authorization-uri`, `token-uri`, `jwk-set-uri` or `user-info-uri` using plain HTTP, discovered from bounded native configuration maps like SEC-OAUTH-006. Only property names are reported.
- **Recommendation**: Use HTTPS for every OAuth2 client provider endpoint and keep certificate validation enabled; reserve HTTP providers for isolated local development.
- **Learn more**: <https://www.rfc-editor.org/rfc/rfc6749.html#section-3.2>

### SEC-RXF-OAUTH2-006 - Validate the JWT audience claim in reactive resource servers

- **Severity**: INFO
- **Detects**: An active `NimbusReactiveJwtDecoder` or `SupplierReactiveJwtDecoder` on a reactive resource-server chain has no explicit `spring.security.oauth2.resourceserver.jwt.audiences` setting. Custom `ReactiveJwtDecoder` implementations remain unknown rather than passing, and unrelated `OAuth2TokenValidator` beans do not establish audience validation.
- **Recommendation**: Configure `spring.security.oauth2.resourceserver.jwt.audiences` for Boot-managed reactive JWT validation, or attach an audience `OAuth2TokenValidator` directly to a custom `ReactiveJwtDecoder`.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/oauth2/resource-server/jwt.html#webflux-oauth2resourceserver-jwt-validation>

### SEC-RXF-CONFIG-002 - Review HTTPS enforcement for reactive production applications

- **Severity**: LOW
- **Detects**: Observed production chains with known absence of direct server TLS and no supported unconditional chain-local HTTPS redirect. Explicit `server.ssl.enabled=false` wins over remaining key material; unresolved TLS placeholders remain incomplete rather than becoming `false`.
- **Recommendation**: Confirm external ingress enforcement or configure direct TLS/appropriate chain redirects. Forwarded-header processing is not TLS enforcement, and another chain's redirect does not protect this chain.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/exploits/http.html>

### SEC-RXF-CONFIG-003 - Credentials or secrets should not be hardcoded in application properties

- **Severity**: HIGH
- **Detects**: Bounded credential-shaped keys with literal string values in supported local application-configuration sources. Metadata URLs, booleans/timeouts, placeholders, environment/system values, and opaque external providers are not evidence of hardcoding. Higher-precedence supported sources shadow local declarations; unknown provenance stays incomplete.
- **Recommendation**: Move secrets to environment variables, a secrets manager, Spring Cloud Vault, or another externalization mechanism.
- **Learn more**: <https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html>

### SEC-RXF-CONFIG-004 - Spring Security DEBUG or TRACE logging should not run in production

- **Severity**: MEDIUM
- **Detects**: A configured Spring Security logger or its inherited level is `DEBUG`/`TRACE` in a production profile. Explicit child overrides are evaluated: parent `INFO` does not hide child `TRACE`, and child `INFO` does not silence other descendants of a `TRACE` parent.
- **Recommendation**: Keep `org.springframework.security` logging at INFO or WARN in production.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/index.html>

### SEC-RXF-PROXY-001 - Restrict forwarded-header trust to verified reverse proxies in reactive applications

- **Severity**: LOW (MEDIUM when trusted/internal proxy patterns match all IPs)
- **Detects**: Host configuration enables forwarded-header processing via `server.request.header.forwarded.strategy` (`web-server`, `framework`) or `server.forward-headers-strategy` (`native`, `framework`), escalating to MEDIUM when trusted/internal proxy patterns match arbitrary public IP addresses.
- **Recommendation**: Ensure untrusted clients cannot reach the application directly or spoof `Forwarded` / `X-Forwarded-*` headers, and restrict proxy trust patterns to actual ingress CIDR ranges.
- **Learn more**: <https://docs.spring.io/spring-boot/how-to/webserver.html>

### SEC-RXF-SESSION-001 - Review reactive chains that mix bearer-token and browser login filters

- **Severity**: LOW
- **Detects**: One chain combines Spring Security's actual bearer-token converter with an observed OAuth2 login or form-login filter. OAuth2 client-grant machinery alone is not browser login; unknown converters remain incomplete.
- **Recommendation**: Prefer separate ordered chains. For a pure bearer chain, use
  `securityContextRepository(NoOpServerSecurityContextRepository.getInstance())`; WebFlux has no
  `SessionCreationPolicy` API.
- **Learn more**: <https://docs.spring.io/spring-security/reference/reactive/authentication/index.html>

This is a topology review, not proof that authentication is persisted in a `WebSession`.

### SEC-RXF-SESSION-002 - Reactive session cookie should set the Secure flag

- **Severity**: MEDIUM (LOW outside production when explicitly false)
- **Detects**: A production profile on a reactive application with interactive browser login, no direct TLS or chain-local HTTPS redirect, and `server.reactive.session.cookie.secure` unset or `false` (MEDIUM), or explicit `server.reactive.session.cookie.secure=false` outside production (LOW).
- **Recommendation**: Set `server.reactive.session.cookie.secure=true` when TLS terminates before the application, and avoid setting `secure=false`.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/reactive.html>

### SEC-RXF-SESSION-003 - Reactive session cookie should set the HttpOnly flag

- **Severity**: MEDIUM
- **Detects**: Explicit `server.reactive.session.cookie.http-only=false` on a reactive application with interactive browser login, exposing the WebSession cookie to JavaScript.
- **Recommendation**: Keep `server.reactive.session.cookie.http-only=true` to mitigate cookie theft via XSS.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/reactive.html>

### SEC-RXF-SESSION-004 - Review SameSite=None on the reactive session cookie

- **Severity**: LOW (MEDIUM when paired with secure=false)
- **Detects**: Explicit `server.reactive.session.cookie.same-site=none` when interactive browser login is active, escalating to MEDIUM when paired with `server.reactive.session.cookie.secure=false`.
- **Recommendation**: Keep `None` only for intentional cross-site delivery with `Secure` and CSRF protection; otherwise use `Lax` or `Strict`.
- **Learn more**: <https://docs.spring.io/spring-boot/reference/web/reactive.html>

## Audit sources and limits

The accuracy review uses the project's exact framework baseline, not generic assumptions about a major version:

- [Spring Boot 4.1.1 dependency definition](https://github.com/spring-projects/spring-boot/blob/v4.1.1/platform/spring-boot-dependencies/build.gradle)
  selects Spring Security 7.1.1.
- [Boot JWT decoder configuration](https://github.com/spring-projects/spring-boot/blob/v4.1.1/module/spring-boot-security-oauth2-resource-server/src/main/java/org/springframework/boot/security/oauth2/server/resource/autoconfigure/JwtDecoderConfiguration.java)
  composes the supported audiences property with validators and backs off for custom decoders.
- [DAO provider defaults](https://github.com/spring-projects/spring-security/blob/7.1.1/core/src/main/java/org/springframework/security/authentication/dao/DaoAuthenticationProvider.java)
  and [session management](https://github.com/spring-projects/spring-security/blob/7.1.1/docs/modules/ROOT/pages/servlet/authentication/session-management.adoc)
  define effective password/session defaults independently of incidental bean/filter presence.
- [WebAuthn configurer](https://github.com/spring-projects/spring-security/blob/7.1.1/config/src/main/java/org/springframework/security/config/annotation/web/configurers/WebAuthnConfigurer.java)
  builds `WebAuthnAuthenticationFilter` without the shared session-authentication strategy, unlike the
  [one-time-token](https://github.com/spring-projects/spring-security/blob/7.1.1/config/src/main/java/org/springframework/security/config/annotation/web/configurers/ott/OneTimeTokenLoginConfigurer.java)
  and SAML 2.0 login configurers; [OAuth2 resource-server validation](https://github.com/spring-projects/spring-security/blob/7.1.1/config/src/main/java/org/springframework/security/config/annotation/web/configurers/oauth2/server/resource/OAuth2ResourceServerConfigurer.java)
  rejects a bearer filter without JWT or opaque-token configuration at startup.
- [Reactive HTTP security](https://github.com/spring-projects/spring-security/blob/7.1.1/config/src/main/java/org/springframework/security/config/web/server/ServerHttpSecurity.java)
  defines Basic, form/OIDC login, context repositories and filter installation.
- [Actuator access resolution](https://github.com/spring-projects/spring-boot/blob/v4.1.1/module/spring-boot-actuator-autoconfigure/src/main/java/org/springframework/boot/actuate/autoconfigure/endpoint/PropertiesEndpointAccessResolver.java)
  and [include/exclude defaults](https://github.com/spring-projects/spring-boot/blob/v4.1.1/module/spring-boot-actuator-autoconfigure/src/main/java/org/springframework/boot/actuate/autoconfigure/endpoint/expose/IncludeExcludeEndpointFilter.java)
  distinguish endpoint availability, allowed operations and HTTP exposure.
- [Fetch CORS protocol](https://fetch.spec.whatwg.org/#http-cors-protocol) distinguishes literal wildcard response
  headers from credentialed exact-origin reflection. [CSP Level 3](https://www.w3.org/TR/CSP3/) defines first
  duplicate directive, fallback, nonce/hash, strict-dynamic and multiple-policy semantics.
- [OWASP CSRF](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html),
  [HTTP headers](https://cheatsheetseries.owasp.org/cheatsheets/HTTP_Headers_Cheat_Sheet.html) and
  [secrets management](https://cheatsheetseries.owasp.org/cheatsheets/Secrets_Management_Cheat_Sheet.html)
  supply context-specific guidance rather than requirements to restate framework/browser defaults.
- [RFC 6797](https://www.rfc-editor.org/rfc/rfc6797), [RFC 8725](https://www.rfc-editor.org/rfc/rfc8725),
  [RFC 9700](https://www.rfc-editor.org/rfc/rfc9700) and [RFC 7662](https://www.rfc-editor.org/rfc/rfc7662)
  cover HSTS, JWT audience restrictions, OAuth security and introspection transport.

These are metadata advisors, not policy interpreters or browser probes. Unsupported custom behavior, dynamic
configuration and ambiguous writer composition stay inconclusive. Retired IDs are permanently reserved.
