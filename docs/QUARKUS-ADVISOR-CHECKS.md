# Quarkus checks

The Quarkus application advisor is the Quarkus flavor of the shared **Spring** panel:
the panel ID remains `spring`, the endpoint remains `/bootui/api/spring`, and the shared
`SpringReport` JSON and dismissal contract are unchanged. It is separate from the
[Quarkus Security advisor](QUARKUS-CHECKS.md).

The advisor has **23 active rules**. It inspects application-owned build metadata and
selected configuration only when the user requests a scan. It never invokes application
beans, constructs REST clients, executes scheduled work, reads JDBC data, intercepts
traffic, or changes configuration. Findings are review prompts, not proof of a race,
measured performance failure, or the configuration of an unseen deployment.

> **Release status:** This page follows the current source. Items marked **Unreleased** are not in the latest release.

::: tip Reading more than the preview
The application advisor keeps its twenty-entry `sampleViolations` preview and full `violationCount`.
**View violations** and `GET <api>/spring/rules/{id}/violations?scanId=...&offset=0&limit=100` read bounded,
sanitized details retained by the same scan without invoking application beans. Retention truncation is separate
from evidence coverage; see [snapshot, retention, and MCP/CLI retrieval](features/advisors.md#reading-every-retained-violation).
:::

## Evidence and availability

Inspecting application metadata alone does not establish a passing check. Usable known-findings scores retain
unrelated evidence gaps under the shared [score eligibility policy](features/advisors.md#score-eligibility).

CDI evidence comes from Arc's resolved application class beans, including effective scope
and injection points, rather than counts of directly declared scope annotations.
Application metadata is captured in non-production launch modes; the existing `NORMAL`
production exclusion remains unchanged. Missing or unreadable metadata is **unknown**,
not an empty, clean application.

Configuration analysis distinguishes active effective settings, framework defaults, and
visible production declarations. Development mode builds with the development profile and never drains HTTP
requests, so the compression and request-draining rules prefer a visible literal `%prod.` declaration over the active
value and, like the other production rules, report incomplete coverage unless `prod` is the sole active profile. The native configuration machinery resolves active
values and registered REST-client aliases. An inactive production profile is inspected
only through already-loaded production declarations: BootUI does not load another
profile's files, invent external environment values, resolve a production expression
through development values, or switch the application's profiles. Multiple active
profiles are not treated as proof of a future production deployment.

Production declarations can produce useful findings while coverage remains incomplete.
`PARTIAL` reports retain those findings. Each rule has exactly one outcome per scan: a rule with findings is listed in
`results`, and its incomplete coverage is stated in its description ("Coverage is incomplete: ...") and in
`evidence.limitations`; a production rule whose loaded declarations have no findings in development or test mode is
omitted from `analysisErrors`, recorded as a `SKIPPED` diagnostic in `inspected`, and listed in `evidence.limitations`;
a rule that could not be evaluated because of a genuine inspection or configuration failure and found nothing is listed
in `analysisErrors`. `ERROR` means no applicable evidence could be inspected.
Skipped/unknown checks are not counted as successfully evaluated. Dismissing a finding
does not remove coverage errors or turn an incomplete scan into a complete one.
Retired rule IDs are never reused, and existing dismissals of surviving IDs still apply.

### Bounds

- Configuration name discovery considers at most 4,096 source names, plus an overflow
  sentinel, across at most 128 existing sources. Original profile prefixes are preserved.
- Production declaration projection reuses those sources and retains at
  most 4,096 declarations; it discovers no new sources.
- Build metadata considers at most 10,000 application classes/beans and 100,000 members.
- At most 256 registered REST clients are inspected.
- Each rule shows at most 20 deterministic samples; occurrence totals are independent
  of the display limit.

A reached bound or failed conversion is reported explicitly. Unrelated collected
findings remain available. These are cardinality bounds, not a guarantee that arbitrary
third-party configuration-source code can be interrupted. Raw URLs, credentials,
unrecognized configuration values, and exception messages are not exposed.

## CDI

### QA-CDI-004 - Public field on a normal-scoped bean

- **Severity**: MEDIUM

A resolved application class bean whose effective scope is a **normal scope** — `@ApplicationScoped`,
`@RequestScoped`, `@SessionScoped` or a custom normal scope, including scopes assigned by stereotypes and Quarkus
REST's automatic `@RequestScoped` for resources with REST parameter fields — declares or inherits a non-static public
field that is not an injection point or a REST parameter/`@Context` field.

CDI 4.1 §3.1 makes such a field a definition error; ArC's default mode does not enforce it. Every injection point of
a normal-scoped bean receives one shared client proxy, a generated subclass with its own copy of every field, and the
proxy delegates **methods only**. Reading or writing the field through an injected reference therefore works on the
proxy, not on the current contextual instance; for request or session scope, a value written that way can be seen by
other requests. The Quarkus CDI guide states this directly: never read or write a field of a normal-scoped bean.
The finding is conditional: field accesses are not observed, and `this.field` inside the bean reaches the contextual
instance.

Make the field private and access the state through methods. Package-private visibility still permits direct proxy
field access from the same package. Final atomics and concurrent collections are **not** exempt here, because the proxy
holds a second object. Synthetic fields, Kotlin `lateinit var` accessor-backed properties, `final` enum constants, and
REST parameter fields (`@RestQuery`, `@QueryParam`, etc., including on `@BeanParam` classes) are excluded. To limit
noise, final primitives and immutable value types (`String`, boxed numbers, `java.time`, `BigDecimal`, `UUID`) remain
excluded, although a constructor-assigned value can still differ on the proxy.

### QA-CDI-002 - Public state on a singleton REST resource

- **Severity**: MEDIUM

An actual application REST resource resolved as `@Singleton` — the Quarkus REST default — exposes a
public, potentially mutable instance field that is not injected. Singletons have no client proxy, so the field is
shared by concurrent requests. Final immutable values, atomics and concurrent collections are excluded; REST parameter
and `@Context` fields are excluded. Normal-scoped resources are reported once under QA-CDI-004 instead, and the
resource-specific rule does not also charge the same field under QA-CDI-003.

Keep request-specific data in method-local variables or parameters, and expose shared state only as an immutable
value or an encapsulated operation. This is not a claim that concurrent mutation was observed.

### QA-CDI-003 - Public state on a singleton bean

- **Severity**: LOW

A resolved `@Singleton` application class bean, including a scope assigned by the framework, exposes a
public, potentially mutable instance field that is not an injection point. CDI allows public fields on this
pseudo-scope. Public final immutable values, atomics and concurrent collections are excluded. Scope annotations on a
producer class do not establish the scope of the object returned by a producer.

Review whether the field should expose an immutable value or an encapsulated operation. `final` does not make an
object deeply immutable. Do not move the field to a normal scope such as request scope: that turns it into a
QA-CDI-004 client-proxy defect.

### QA-CDI-005 - Normal-scoped bean cannot be client-proxied

- **Severity**: HIGH

A resolved normal-scoped application bean (`@ApplicationScoped`, `@RequestScoped`, `@SessionScoped`, or custom normal
scope — either a class bean or a `@Produces` method/field) has a native ArC unproxyability error or an unproxyable
bean class or producer return type:

- A native ArC validation result declaring the bean unproxyable, including final-method errors in strict compatibility
  mode even when its constructor shape otherwise permits a proxy
- `sealed` class or interface
- `final` class when `quarkus.arc.transform-unproxyable-classes=false`
- Missing a non-private no-arg constructor when ArC cannot synthesize one because its superclass is not `Object` and
  lacks an accessible no-arg constructor (or when `quarkus.arc.transform-unproxyable-classes=false`)
- A `java.*` producer type that is final or sealed, or a JDK class without a **public or protected no-arg constructor**.
  ArC cannot transform JDK classes or place its generated subclass in a `java.*` package, so a package-private
  constructor is insufficient.

The package name alone is not a defect. The **abstract** classes `java.time.Clock` and `java.net.http.HttpClient`
have protected no-arg constructors and support normal-scoped client proxies with default ArC settings. Non-sealed
interfaces also have proxyable shapes. A positive native ArC error takes precedence over that shape and is retained
even without static return-type metadata. Metadata comes from the index or non-initializing JDK class inspection;
BootUI never calls a producer to decide this. Without a positive native error, missing type metadata is incomplete
rule coverage, not a clean result.

**Failure stages depend on the shape and settings.** Real boot fixtures prove that default ArC rejects a sealed
producer during augmentation even when it is reached through `Instance<T>`. That does not establish augmentation-time
rejection for every impossible JDK shape: default ArC can schedule transformations for final types or missing no-arg
constructors that cannot actually be applied to JDK classes, with failure possible when a proxy is loaded or used.
The rule does not infer a precise stage or exception type from the shape alone.

For a default-mode normal-scoped `Optional<String>` producer retained through `Instance<T>`, the native fixture passes
augmentation but fails while loading its generated client proxy during ArC container startup, **before**
`Instance.get()`. The root cause is `IncompatibleClassChangeError` because a subclass cannot inherit from final
`java.util.Optional`, wrapped in `ExceptionInInitializerError` by the failed application startup. This is not a deferred
lookup-time `UnproxyableResolutionException`.

With `quarkus.arc.strict-compatibility=true`, a surviving unproxyable bean that is not directly injected can instead
retain a provider that throws
`jakarta.enterprise.inject.UnproxyableResolutionException` on lookup. This is ArC's conditional validation policy,
not the default and not a guarantee that every invalid shape can reach runtime. See
[ArC validation policy](https://github.com/quarkusio/quarkus/blob/3.40.1.1/independent-projects/arc/processor/src/main/java/io/quarkus/arc/processor/BeanInfo.java).

**Validation limit:** the Optional fixture establishes that final-type startup failure, not every JDK shape's failure
stage; no-arg-only JDK producer failure stages remain unverified. Strict-mode, transformation-disabled lookup controls
could not bootstrap because existing BootUI and Quarkus REST dependencies themselves need transformation. That runtime
combination also remains unverified; this correction does not establish full BootUI support for it.

In default mode, final methods can be skipped by a generated proxy and then operate on the proxy rather than the
contextual instance, silently producing the wrong value. That separate proxy-use hazard is not covered by this rule.
In strict mode, a positive native ArC deferred error remains a **HIGH** finding, including when final methods caused
it; it is not discarded merely because the class has an accessible constructor.

Supply a no-arg constructor accessible to the generated subclass, remove `final` or `sealed` where appropriate,
expose the value through a proxyable interface, or consider `@Singleton` for producer values that do not need a client
proxy. Review lifecycle differences before changing scope.

### QA-CDI-006 - Application bean declared in the default package

- **Severity**: LOW

A resolved application class bean is declared in the unnamed default package (the Quarkus counterpart to
`SPRING-WIRING-008`). Classes in the default package cannot be imported by classes in named packages and are excluded
from bounded base-package root discovery. Move application beans into a named package.

### QA-CDI-007 - ArC build-time safety validation is disabled

- **Severity**: MEDIUM

Active or visible `%prod.` configuration explicitly sets `quarkus.arc.fail-on-intercepted-private-method=false` or
`quarkus.arc.detect-wrong-annotations=false`:

- When `quarkus.arc.fail-on-intercepted-private-method=false` is configured, interceptor bindings (`@Transactional`,
  `@CacheResult`, `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Lock`, `@RolesAllowed`) on `private` methods no longer fail
  the build and are silently skipped at runtime.
- When `quarkus.arc.detect-wrong-annotations=false` is configured, ArC disables build-time detection of misplaced CDI
  and Quarkus annotations (such as `@Singleton` on a non-producer field or `@Observes` on a non-bean class).

Keep both properties enabled (`true`, the Quarkus defaults) and widen intercepted methods from `private` to
package-private, `protected`, or `public`.

CDI sources: [Jakarta CDI 4.1 managed beans](https://jakarta.ee/specifications/cdi/4.1/jakarta-cdi-spec-4.1.html#managed_beans),
[Quarkus client proxies](https://quarkus.io/guides/cdi#client_proxies),
[ArC client proxy generation](https://github.com/quarkusio/quarkus/blob/3.33.3.1/independent-projects/arc/processor/src/main/java/io/quarkus/arc/processor/ClientProxyGenerator.java),
[ArC maintainer on proxy field access](https://github.com/quarkusio/quarkus/issues/1632),
[Arc effective scope resolution](https://github.com/quarkusio/quarkus/blob/3.33.3.1/independent-projects/arc/processor/src/main/java/io/quarkus/arc/processor/Beans.java#L1382-L1393),
[implicit qualifier-field injection](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/arc/deployment/src/main/java/io/quarkus/arc/deployment/AutoInjectFieldProcessor.java#L70-L82),
and [Quarkus REST scope handling](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/resteasy-reactive/rest/deployment/src/main/java/io/quarkus/resteasy/reactive/server/deployment/ResteasyReactiveCDIProcessor.java#L69-L121).

## Configuration and production declarations

### QA-CFG-002 - SQL logging in observed production configuration

- **Severity**: MEDIUM

Observed production configuration (`%prod.` declarations or unqualified declarations in a base
`application.properties`/`application.yaml` file) enables Hibernate SQL logging on a
default or named persistence unit, or directly declares both `quarkus.log.category."org.hibernate.SQL".level`
and `.min-level` permitting `DEBUG`. The category produces one global observation, not one per persistence unit;
independent per-unit `log.sql` observations are retained. Review production log volume and the sensitivity of
SQL text. SQL logging does **not** automatically enable bind-parameter logging, which
has separate settings; SQL literals may nevertheless contain application data. When `prod` is the sole active profile,
the rule defers to the Hibernate advisor's HIB-CONFIG-012 so one setting is not charged twice.

### QA-CFG-003 - Verbose root logging in observed production configuration

- **Severity**: MEDIUM

The observed production root log level is `DEBUG`, `TRACE`, `FINE`, `FINER`, `FINEST`, or `ALL`.
Review whether that verbosity is intended for the deployment; `INFO` or `WARN` is often
a more appropriate baseline. BootUI does not infer a measured slowdown or an actual
secret disclosure from the level alone.

### QA-CFG-004 - Legacy schema-generation property

- **Severity**: LOW

A configured default/named/profile variant of the `quarkus.hibernate-orm.database.generation` group,
deprecated for removal since Quarkus 3.22, is declared: `database.generation`, `database.generation.create-schemas`
or `database.generation.halt-on-error`. One finding is reported per persistence unit and profile prefix, however many
legacy keys it declares. Migrate each key to its replacement — `schema-management.strategy`,
`schema-management.create-schemas` and `schema-management.halt-on-error` — preserving the intended value. A property
name merely supplied by framework defaults or an empty value is not enough to trigger this rule.

On Quarkus **3.33.3.1**, an explicitly configured legacy property takes precedence over
the new property. Remove or migrate the old declaration rather than assuming a new
`schema-management.strategy=none` has overridden it.

### QA-CFG-005 - Bind-parameter logging in observed production configuration

- **Severity**: HIGH

Hibernate ORM is present and the production view of `quarkus.hibernate-orm.log.bind-parameters` or its
deprecated alias `quarkus.hibernate-orm.log.bind-param` is true, or direct declarations of both
`quarkus.log.category."org.hibernate.orm.jdbc.bind".level` and `.min-level` permit `TRACE`.
These causes produce one global observation; false ORM flags do not suppress a positive category declaration.
Quarkus ORs both global flags and forces the `org.hibernate.orm.jdbc.bind` logger to TRACE, so every bound value —
personal data, credentials or tokens — can be
written to the logs. There is no per-persistence-unit key; a quoted unit variant is ignored.

The ORM flags and category minimum are fixed at **build time**; the category level is runtime-overridable.
The production view is built from declarations a production build packages:
a visible `%prod.` declaration, or an unqualified declaration in a base `application.properties`/`application.yaml`
file, resolved with Quarkus' own profile and source-ordinal precedence. Profile-aware files such as
`application-dev.properties`, system properties and environment variables of the development run are not production
evidence. When `prod` is the sole active profile, the rule defers to the Hibernate advisor's HIB-CONFIG-018, which reads
the effective logger, so one setting is not charged twice. Build-time overrides of a future packaging step are not
observed, so the rule always reports incomplete coverage in development mode.

For both logging rules, category declarations are classified only when the exact category has literal, known
levels for both `level` and `min-level`. A minimum above the relevant threshold suppresses that category observation.
Missing, inherited, unresolved, or unrecognized levels do not establish logging eligibility; BootUI does not resolve a
parent/root hierarchy or infer an undeclared minimum. This is visible production intent, not proof of future deployed
logging, handler delivery, or emitted data; inactive production coverage remains incomplete.

Remove the production declaration and enable bind logging only temporarily outside production.

### QA-CFG-006 - Deprecated Quarkus 3.x configuration property

- **Severity**: LOW

> **Unreleased change:** the HTTP/HTTPS, Agroal JDBC, ORM `globally-quoted-identifiers` (without `database.`) and
> `sql-load-script`, OIDC `pkce-secret`, and OIDC / OIDC Client TLS leaf keys were added; the latest
> release checks only the Vert.x worker pool, the other ORM keys, logging, SmallRye Health/OpenAPI/Swagger UI, OIDC
> proxy, and REST Client proxy keys.

A nonblank application configuration declaration uses a deprecated or legacy Quarkus 3.x property name (the Quarkus
counterpart to `SPRING-CONFIG-003`), including:

- `quarkus.vertx.worker-pool-size` (migrate to `quarkus.thread-pool.max-threads`)
- `quarkus.http.cors` (exact bare key; migrate to `quarkus.http.cors.enabled`), `quarkus.https.port` (migrate to `quarkus.http.ssl-port`), and `quarkus.http.ssl.certificate.key-store-key-alias` (migrate to `quarkus.http.ssl.certificate.key-store-alias`)
- `quarkus.datasource.[<ds>.]jdbc.enable-metrics` (migrate to `quarkus.datasource.[<ds>.]jdbc.metrics.enabled`) and `quarkus.datasource.[<ds>.]jdbc.tracing` (migrate to `quarkus.datasource.[<ds>.]jdbc.telemetry`)
- `quarkus.hibernate-orm.[<unit>.]{batch-fetch-size,max-fetch-depth,validation.enabled,globally-quoted-identifiers,database.globally-quoted-identifiers,log.bind-param}` (migrate to `fetch.batch-size`, `fetch.max-depth`, `validation.mode`, `quote-identifiers.strategy`, and `log.bind-parameters`)
- `quarkus.hibernate-orm.[<unit>.]sql-load-script` (supported in Quarkus 3.x and slated for Quarkus 4.0 migration to `schema-management.init-script` or `data-management.init-script`)
- `quarkus.log.{console,file,syslog,socket}.{enable,async,async.enable}` and `quarkus.log.handler.{console,file,syslog,socket}."<name>".{enable,async,async.enable}` (migrate to `.enabled` and `.async.enabled`)
- `quarkus.smallrye-health.ui.enable`, `quarkus.smallrye-openapi.enable`, and `quarkus.swagger-ui.enable` (migrate to `.enabled`)
- `quarkus.oidc.[<tenant>.]authentication.pkce-secret` (migrate to `quarkus.oidc.[<tenant>.]authentication.state-secret`)
- `quarkus.oidc.[<tenant>.]tls.<leaf>` and `quarkus.oidc-client.[<client>.]tls.<leaf>` for the legacy 3.16 inline TLS leaf keys (`verification`, `key-store-file`, `key-store-file-type`, `key-store-provider`, `key-store-password`, `key-store-key-alias`, `key-store-key-password`, `trust-store-file`, `trust-store-password`, `trust-store-cert-alias`, `trust-store-file-type`, `trust-store-provider`, `use-alpn`; migrate to `tls-configuration-name` with `quarkus.tls.<name>.*` — `tls-configuration-name` itself is never flagged)
- `quarkus.oidc.[<tenant>.]proxy.{host,port,username,password}` and `quarkus.rest-client.[<client>.]{proxy-address,proxy-user,proxy-password,proxy-connect-timeout,non-proxy-hosts}` (migrate to named `quarkus.proxy.*` configurations)

### QA-CFG-007 - Config mapping unknown-property validation disabled or config value logging enabled

- **Severity**: MEDIUM

Configuration sets `quarkus.config.mapping.validate-unknown=false` or `smallrye.config.mapping.validate-unknown=false`
(disabling SmallRye Config's startup validation of unknown properties under `@ConfigMapping` prefixes so misspelled or
obsolete keys are silently ignored), or enables `quarkus.config.log.values=true` in observed production configuration
(which logs every looked-up configuration key and its resolved value to `io.smallrye.config` at `DEBUG` level).

Keep `validate-unknown=true` and remove `quarkus.config.log.values=true` from production declarations.

### QA-PROD-002 - Automatic schema changes in observed production configuration

- **Severity**: HIGH for `create` or `update`; CRITICAL for `drop` or `drop-and-create`

The rule distinguishes the actual schema actions and includes named persistence units.

Quarkus sends this value through the **Jakarta** schema-action setting. Its `create`
means **create-only**, not Hibernate's legacy `hibernate.hbm2ddl.auto=create`, which
drops before recreating. `create` and `update` can still perform unreviewed production
DDL, but are not described as guaranteed deletion of existing data. `none` and `validate`
do not trigger this rule. Unknown spellings are not silently normalized into a
destructive action. When `prod` is the sole active profile, the rule defers to the Hibernate advisor's HIB-CONFIG-002
so the effective setting is not charged twice.

Prefer reviewed migrations or the deployment's existing schema-management process.
The advisor does not require that migration tooling run inside the application.

### QA-PROD-003 - In-memory storage in observed production configuration

- **Severity**: MEDIUM

A supported JDBC URL explicitly selects in-memory storage (including `jdbc:h2:mem`, `jdbc:h2:mem:...`,
`jdbc:hsqldb:mem:...`, `jdbc:derby:memory:...`, and `jdbc:sqlite::memory:`). H2, HSQLDB, Derby, or SQLite
**database kind alone is not evidence of volatile storage**: file-backed and
server-backed databases are valid. URL matching uses storage-mode forms, not an
incidental `mem` substring elsewhere in the URL.

Confirm that the data is intentionally transient, or select durable storage.
An in-memory database exposed by a database server can be shared across application
instances; its durability follows that database process, not necessarily the application
process. The raw JDBC URL is never included in the report.

### QA-DB-002 - Agroal connection pooling or background validation is disabled

> **Unreleased change:** retired; the latest release still reports QA-DB-002 (`MEDIUM`) for disabled
> Agroal pooling or background validation, and has no `DB-POOL-006`.

**Retired.** Replaced by the cross-stack Database advisor rule `DB-POOL-006` (`MEDIUM`), which checks disabled Agroal
connection pooling (`pooling-enabled=false`) and disabled connection validation (`background-validation-interval=0`
without borrow or foreground validation) alongside HikariCP so datasource pool checks live in one advisor (matching how
`QA-DB-001` moved to `DB-POOL-005`). The ID remains reserved in `RETIRED_RULES` so existing `.bootui/boot-ui.yml`
dismissals do not target an unrelated rule.

Sources: [profile and source precedence](https://quarkus.io/guides/config-reference#profiles),
[Quarkus schema-action wiring and legacy precedence](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/hibernate-orm/runtime/src/main/java/io/quarkus/hibernate/orm/runtime/FastBootHibernatePersistenceProvider.java#L497-L499),
[Hibernate create-only distinction](https://github.com/hibernate/hibernate-orm/blob/7.2.19/hibernate-core/src/main/java/org/hibernate/tool/schema/Action.java#L22-L25),
[separate bind logging](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/hibernate-orm/deployment/src/main/java/io/quarkus/hibernate/orm/deployment/HibernateOrmConfig.java#L145-L163),
[H2 storage modes](https://github.com/h2database/h2database/blob/version-2.4.240/h2/src/docsrc/html/features.html#L246-L260),
[deprecated database.generation group](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/hibernate-orm/runtime/src/main/java/io/quarkus/hibernate/orm/runtime/HibernateOrmRuntimeConfigPersistenceUnit.java#L246-L275),
and [build-time bind-parameter logging](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/hibernate-orm/deployment/src/main/java/io/quarkus/hibernate/orm/deployment/HibernateOrmConfig.java#L142-L165).

## HTTP and clients

### QA-WEB-001 - Application-server compression is disabled

- **Severity**: INFO

Compression is disabled by the framework default. An explicit
`quarkus.http.enable-compression=false` records a deliberate decision, for example edge compression, and suppresses
this prompt, as SPRING-WEB-001 does on Spring. The setting is fixed at build time, so in development mode a visible
`%prod.` declaration is preferred and labelled as such. Enabling compression may help suitable payloads, but is not
universally necessary. Upstream compression, client negotiation, response media types and workload are not inspected.

### QA-WEB-002 - HTTP request-draining timeout is zero

**Retired.** Folded into QA-WEB-004 (`INFO`). In Quarkus (`ShutdownConfig.isTimeoutEnabled()`), an explicit
`quarkus.shutdown.timeout=0` (or sub-millisecond duration where `timeout.toMillis() <= 0L`) has the exact same runtime
behavior as an absent `quarkus.shutdown.timeout` (request draining disabled), so penalizing an explicit zero at `LOW`
while reporting the identical default at `INFO` split one runtime state across two severities. The ID remains reserved
in `RETIRED_RULES` so existing `.bootui/boot-ui.yml` dismissals do not target an unrelated rule.

### QA-WEB-003 - Registered REST client timer is disabled

- **Severity**: MEDIUM

A registered client's effective connect or read timer is zero.
The native Quarkus configuration interceptors resolve quoted FQCN, `configKey`,
MicroProfile `/mp-rest/` aliases, profiles and configuration-source priority.
Client-specific values override the global fallback as the framework specifies;
properties for unrelated/unregistered clients do not trigger findings.

The standard defaults are **15s connect / 30s read**. A positive finite timeout,
including one above five minutes, is not automatically unsafe. Zero disables the
corresponding standard-transport timer, not necessarily every other deadline.
In particular, a read timer is not a universal total-operation deadline.
Review whether that disabled timer is intentional, or configure an appropriate positive
duration in milliseconds. Arbitrary programmatic/custom client settings are not inferred.
Quarkus REST Client registrations are supported; an installed Classic REST client
extension produces incomplete coverage, not a claim that no clients exist.

### QA-WEB-004 - HTTP request draining is not configured

- **Severity**: INFO

The shutdown timeout is known to be absent or non-positive (`timeout == null || timeout.toMillis() <= 0L`, matching
Quarkus `ShutdownConfig.isTimeoutEnabled()`). Quarkus request-draining grace is opt-in, so configure a positive
`quarkus.shutdown.timeout` (for example `10s`) if required; removing a zero override does not enable draining, and zero
does not mean waiting without limit. Development mode never drains, even with a positive timeout, so a visible
`%prod.quarkus.shutdown.timeout` declaration is preferred over the active value, and the rule reports incomplete
production coverage unless `prod` is the sole active profile. An unreadable or negative duration is an analysis error,
not an absent value.

### QA-WEB-005 - Unlimited HTTP request body or form buffering, or retained multipart uploads

- **Severity**: LOW

Configured Quarkus HTTP limits remove the request body size limit (`quarkus.http.limits.max-body-size=` explicitly
configured to an empty value, which binds `Optional.empty()` instead of the `10240K` default), set unlimited in-memory
form buffering or form field counts (`quarkus.http.limits.max-form-buffered-bytes=-1` or
`quarkus.http.limits.max-form-fields=-1`), or disable cleanup of temporary multipart upload files at request end
(`quarkus.http.body.delete-uploaded-files-on-end=false` while `quarkus.http.body.handle-file-uploads` is enabled).

Configure finite body and form limits and keep `quarkus.http.body.delete-uploaded-files-on-end=true` unless application
code deletes temporary upload files deterministically.

Sources: [compression default](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/vertx-http/runtime/src/main/java/io/quarkus/vertx/http/runtime/VertxHttpBuildTimeConfig.java#L72-L80),
[shutdown default](https://github.com/quarkusio/quarkus/blob/3.33.3.1/core/runtime/src/main/java/io/quarkus/runtime/shutdown/ShutdownConfig.java#L18-L23),
[client defaults](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/resteasy-classic/rest-client-config/runtime/src/main/java/io/quarkus/restclient/config/RestClientsConfig.java#L139-L153),
[native aliases and priority handling](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/resteasy-classic/rest-client-config/runtime/src/main/java/io/quarkus/restclient/config/AbstractRestClientConfigBuilder.java#L71-L232),
and [zero connect-timer semantics](https://github.com/netty/netty/blob/netty-4.1.136.Final/transport/src/main/java/io/netty/channel/ChannelConfig.java#L105-L121).

## Virtual threads and worker pools

### QA-PERF-002 - Synchronized virtual-thread entry method on JDK 21–23

- **Severity**: LOW

On the **running JDK 21-23**, an identified Quarkus virtual-thread entry
implementation (Quarkus REST root or sub-resource endpoint, `@Scheduled` method, Reactive Messaging
`@Incoming`/`@Outgoing` method, Vert.x `@ConsumeEvent` method, or WebSockets Next callback) is also declared
`synchronized`. The native-resolved implementation,
not a superclass/interface declaration supplying REST annotations, determines this flag.
Review blocking work performed while holding
the monitor; declaration metadata alone does not establish that blocking occurs. Consider targeted locking changes such
as `@io.quarkus.arc.Lock` only when justified.

The rule does not treat every helper in an annotated class as a virtual-thread entry
point and does not double-count a method annotated at both class and method level.
Method-body synchronized blocks are
outside its evidence. [JEP 491](https://openjdk.org/jeps/491) removes synchronized-related
pinning from JDK 24 onward, so this rule does not fire there. The build JDK is not used
as a substitute for the running JDK.

### QA-PERF-003 - @RunOnVirtualThread on a reactive method

- **Severity**: MEDIUM

A registered REST endpoint or virtual-thread entry method annotated with `@RunOnVirtualThread` returns a reactive or
asynchronous type (`Uni`, `Multi`, `CompletionStage`, `CompletableFuture`, or `Publisher`, including when wrapped in
`RestResponse`). At runtime, Quarkus spawns a virtual thread only to invoke the Java method and construct the reactive
pipeline, immediately terminates the virtual thread, and executes pipeline callbacks on the Vert.x event loop.

Return a synchronous type when using `@RunOnVirtualThread` so blocking operations run on the virtual thread, or remove
`@RunOnVirtualThread` from reactive pipelines.

### QA-PERF-004 - Review virtual threads on a JDK before 24

- **Severity**: INFO

Virtual-thread entry methods (`@RunOnVirtualThread`) are declared while the application runs on **JDK 21–23** (the
Quarkus counterpart to `SPRING-PERF-007`). Before [JEP 491](https://openjdk.org/jeps/491) (JDK 24), blocking inside a
`synchronized` block — including inside JDBC drivers or third-party libraries called from a virtual-thread endpoint —
pins the carrier thread. Prefer JDK 24+ (JDK 25 is LTS) or load-test with JFR `jdk.VirtualThreadPinned` events.

### QA-PERF-005 - Core worker thread pool misconfiguration

- **Severity**: MEDIUM

Configured worker thread pool settings under `quarkus.thread-pool.*` violate `EnhancedQueueExecutor` invariants:

- `quarkus.thread-pool.core-threads > quarkus.thread-pool.max-threads` (which `EnhancedQueueExecutor` silently clamps to
  `max-threads`) or `quarkus.thread-pool.max-threads <= 0`
- `quarkus.thread-pool.shutdown-interrupt >= quarkus.thread-pool.shutdown-timeout` (preventing worker threads from being
  interrupted before the shutdown timeout expires)

Ensure `max-threads` is positive and at least `core-threads`, and keep `shutdown-interrupt` strictly shorter than
`shutdown-timeout`.

### QA-PERF-006 - @Transactional reactive REST endpoint dispatched on the event loop

> **Unreleased:** added after the latest release.

- **Severity**: HIGH

Imperative Hibernate ORM or Agroal JDBC capability is present and a registered Quarkus REST endpoint returning a
reactive or asynchronous type (`Uni`, `Multi`, `CompletionStage`, `CompletableFuture`, or `Publisher`, including when
wrapped in `RestResponse`) carries `@jakarta.transaction.Transactional` — directly, via a CDI `@Stereotype`, via ArC
annotation transformation, or inherited from its resource class hierarchy — with an active JTA transaction type
(`REQUIRED`, `REQUIRES_NEW`, `MANDATORY`, or `SUPPORTS`) while Quarkus REST's resolved `ResourceMethod.isBlocking()` is
`false` (and `@RunOnVirtualThread` is not enabled).

Starting in Quarkus 3.35 (and in Quarkus 3.40 LTS), `@jakarta.transaction.Transactional` no longer implies `@Blocking`
on Quarkus REST endpoints. When a reactive endpoint is dispatched on the Vert.x I/O event loop under JTA
`@Transactional`, Narayana transaction boundaries and synchronous JDBC enlistment/commit operations either block the
event loop or detach from the thread-bound JTA transaction across asynchronous Mutiny stages. Checking Quarkus REST's
resolved `ResourceMethod.isBlocking()` preserves zero false positives on Quarkus 3.33 LTS (where unannotated
`@Transactional` endpoints still resolve `isBlocking() == true`) and on endpoints explicitly annotated `@Blocking`,
while also excluding pure Hibernate Reactive applications without imperative ORM/JDBC (which use `@WithTransaction` /
`Mutiny.SessionFactory#withTransaction` rather than `@jakarta.transaction.Transactional`).

Return a synchronous result or add `@io.smallrye.common.annotation.Blocking` (or `@RunOnVirtualThread` with a
synchronous return type) when using imperative JTA `@Transactional`, or migrate reactive persistence endpoints away from
thread-bound `@jakarta.transaction.Transactional`.

Sources: [Quarkus dispatch decisions](https://github.com/quarkusio/quarkus/blob/3.40.1.2/independent-projects/resteasy-reactive/common/processor/src/main/java/org/jboss/resteasy/reactive/common/processor/EndpointIndexer.java),
[framework-interpreted annotation contract](https://github.com/smallrye/smallrye-common/blob/2.16.0/annotation/src/main/java/io/smallrye/common/annotation/RunOnVirtualThread.java#L8-L22),
and [Quarkus virtual-thread guide](https://quarkus.io/guides/virtual-threads).

## Complete audit disposition

All 19 original IDs are accounted for. The table records the first audit; see the second audit below. Retired IDs remain reserved so stored dismissals
cannot later target an unrelated rule.

| Rule | Disposition | Reason |
| --- | --- | --- |
| QA-CDI-001 | Updated | Resolved application scope/injection; public-state-only LOW review, no private-field race claim. |
| QA-CDI-002 | Updated | Actual shared REST resources and injection/scope handling; no duplicate general-CDI charge. |
| QA-CDI-003 | Updated | Resolved singleton scope; same narrowed public-state policy. |
| QA-CFG-001 | Retired | ConfigMapping is recommended, not mandatory; no custom configuration and programmatic access are valid. |
| QA-CFG-002 | Updated | Production/named-unit evidence; SQL text and bind logging distinguished. |
| QA-CFG-003 | Updated | Production provenance and unavailable coverage made explicit. |
| QA-CFG-004 | Retained | Valid deprecation advice; actual declarations and legacy precedence handled correctly. |
| QA-RX-001 | Retired | JDBC capability plus reactive signatures does not prove an event-loop call; Mutiny offloading is legitimate. |
| QA-SCH-001 | Retired | Local/per-replica jobs are legitimate; no topology or once-per-cluster intent is observed. |
| QA-PROD-001 | Retired | `RUN` can use profile `prod` with Dev Services; the declaration need not be useless. |
| QA-PROD-002 | Updated | Quarkus create-only semantics, legacy precedence, named units and explicit coverage. |
| QA-PROD-003 | Updated | Require observed in-memory URL mode, not database vendor. |
| QA-PROF-001 | Retired | Missing `%prod` keys do not establish missing production configuration. |
| QA-DB-001 | Retired | The finite default maximum is 50; workload/database sizing cannot be inferred from omission. |
| QA-WEB-001 | Updated | Distinguish disabled/default/unknown; compression remains a conditional optimization. |
| QA-WEB-002 | Updated | Positive-duration remediation; removing zero does not enable draining. |
| QA-WEB-003 | Updated | Effective registered-client timers; zero only, no arbitrary finite ceiling. |
| QA-WEB-004 | Retained | Valid opt-in default information, only when absence is known. |
| QA-PERF-002 | Updated | Actual REST entry points and running JDK; conditional LOW risk, not observed HIGH pinning. |

Retirement sources: [supported configuration APIs](https://github.com/quarkusio/quarkus/blob/3.33.3.1/docs/src/main/asciidoc/config-reference.adoc#L266-L278),
[Mutiny offloading](https://github.com/smallrye/smallrye-mutiny/blob/3.1.1/documentation/docs/guides/imperative-to-reactive.md#L14-L33),
[local versus composite scheduling](https://github.com/quarkusio/quarkus/blob/3.33.3.1/docs/src/main/asciidoc/scheduler-reference.adoc#L282-L403),
[launch modes](https://github.com/quarkusio/quarkus/blob/3.33.3.1/core/runtime/src/main/java/io/quarkus/runtime/LaunchMode.java#L3-L17),
and [Agroal default maximum](https://github.com/quarkusio/quarkus/blob/3.33.3.1/extensions/agroal/runtime/src/main/java/io/quarkus/agroal/runtime/DataSourceJdbcRuntimeConfig.java#L39-L43).

## Second audit disposition

Subsequent audits re-checked every surviving rule against Quarkus 3.x sources and CDI 4.1. Thirty-two IDs (thirty-one
in the latest release) are now accounted for: 23 active and 9 retired (8 retired in the latest release). Each added rule and
severity change was reviewed independently by three models before implementation.

| Rule | Disposition | Reason |
| --- | --- | --- |
| QA-CDI-001 | Retired | Framed as a concurrency review prompt, but the real defect on a normal scope is client-proxy field access. Replaced by QA-CDI-004 under a new ID so earlier dismissals of the LOW prompt do not hide the MEDIUM definition error. |
| QA-CDI-002 | Updated | Now singleton resources only; application- or request-scoped resources move to QA-CDI-004. |
| QA-CDI-003 | Updated | Recommendation no longer suggests request scope, which would create a QA-CDI-004 defect. |
| QA-CDI-004 | Added | Public fields on every normal scope, including request and session scope; atomics and concurrent collections are not exempt behind a proxy. |
| QA-CDI-005 | Corrected | Native ArC unproxyability errors take precedence over type shape; otherwise valid JDK types such as abstract `Clock` are excluded. Sealed classes and interfaces are covered; failure stages are not inferred from shape alone. |
| QA-CDI-006 | Added | Application beans declared in the default package (parity with `SPRING-WIRING-008`). |
| QA-CDI-007 | Added | ArC build-time safety validation disabled (`fail-on-intercepted-private-method=false` or `detect-wrong-annotations=false`). |
| QA-CFG-004 | Updated | Also detects the deprecated `create-schemas` and `halt-on-error` keys, names each replacement and reports once per unit. |
| QA-CFG-005 | Added | Build-time bind-parameter logging in the production view; complements HIB-CONFIG-018, which reads only an active production profile. |
| QA-CFG-006 | Updated | **Unreleased change.** The latest release lacks the HTTP/HTTPS, Agroal JDBC, OIDC authentication and TLS keys. Deprecated/legacy Quarkus 3.x configuration properties across Vert.x, HTTP/HTTPS, Agroal JDBC, Hibernate ORM, core logging, SmallRye Health/OpenAPI/Swagger UI, OIDC / OIDC Client TLS, authentication or proxy, and REST Client proxy (parity with `SPRING-CONFIG-003`). |
| QA-CFG-007 | Added | `@ConfigMapping` unknown-property validation disabled (`validate-unknown=false`) or production config-value logging enabled (`quarkus.config.log.values=true`). |
| QA-DB-002 | Retired | **Unreleased change.** Still active in the latest release. Replaced by cross-stack Database advisor rule `DB-POOL-006` (`MEDIUM`) covering disabled Agroal pooling and connection validation alongside HikariCP, matching `QA-DB-001` -> `DB-POOL-005`. |
| QA-WEB-001 | Updated | Explicit `false` suppresses the prompt; a visible `%prod.` declaration is preferred in development mode. |
| QA-WEB-002 | Retired | Folded into QA-WEB-004 (`INFO`): `quarkus.shutdown.timeout=0` and sub-millisecond durations (`timeout.toMillis() <= 0L`) behave identically to the absent default (`ShutdownConfig.isTimeoutEnabled()`). |
| QA-WEB-004 | Updated | Covers both absent and non-positive (`timeout.toMillis() <= 0L`) shutdown timeouts; `%prod.quarkus.shutdown.timeout` preferred in development mode. |
| QA-WEB-005 | Added | Unlimited HTTP body or form buffering (`max-body-size=`, `max-form-buffered-bytes=-1`, `max-form-fields=-1`) or retained multipart uploads (`delete-uploaded-files-on-end=false`). |
| QA-PERF-003 | Added | `@RunOnVirtualThread` on reactive (`Uni`/`Multi`/`CompletionStage`/`CompletableFuture`/`Publisher`) methods. |
| QA-PERF-004 | Added | `@RunOnVirtualThread` on JDK 21–23 before JEP 491 (parity with `SPRING-PERF-007`). |
| QA-PERF-005 | Added | Core worker thread pool misconfiguration (`core-threads > max-threads` or `shutdown-interrupt >= shutdown-timeout`). |
| QA-PERF-006 | Added | **Unreleased.** `@jakarta.transaction.Transactional` reactive REST endpoints dispatched on the Vert.x event loop (`ResourceMethod.isBlocking() == false`) with imperative Hibernate ORM or Agroal JDBC persistence (`HIGH`, Quarkus 3.35+ / 3.40 LTS; zero false positives on Quarkus 3.33 LTS). |
| Others | Retained | QA-CFG-002, QA-CFG-003, QA-PROD-002, QA-PROD-003, QA-WEB-003 and QA-PERF-002 were re-verified. |

Not added: a REST client without a URL (Quarkus already fails with a precise message on first use), a log category
below `quarkus.log.min-level` and `@RunOnVirtualThread` on JDK 17 (Quarkus warns at startup), and scheduled-job overlap
(the default `PROCEED` policy is legitimate).

The source audit targets Quarkus **3.40.1.2** while preserving compatibility with Quarkus **3.33 LTS**. Pinned
supporting JDK, Hibernate, SmallRye
and database references explain specific semantics; they do not claim every application
uses the same dependency patch. Floating guides are reading aids, not stronger evidence
than the version-pinned implementation.
