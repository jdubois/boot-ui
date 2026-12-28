# BootUI properties

BootUI reads its `bootui.*` configuration from the host application's own configuration — Spring Boot property sources
on the Spring adapter, MicroProfile Config on the Quarkus adapter. It is local-only by default: it activates only in
development contexts, rejects non-loopback callers, masks secret-like values, and disables itself for production profiles
unless explicitly forced on.

Before upgrading, check the [compatibility and deprecation policy](AI-AGENTS.md#mcp-tool-and-configuration-compatibility)
for changes to keys, accepted values and defaults.

Panel settings are consistent across the UI and API:

- Every visible panel has `bootui.panels.<panel-id>.enabled` with default `true`.
- Panels with browser-triggered actions also have `bootui.panels.<panel-id>.read-only` with default `false`.
- `bootui.read-only=true` makes every action-capable panel read-only, even when the per-panel read-only flag is `false`.
- Disabled panels are moved to the Disabled / unavailable sidebar group and their registered panel API routes return
  `403`. Scorecard and Command Line have no panel API prefix: their panel switches hide the navigation entry, not
  `/overview` or the CLI transport; `bootui.cli.enabled` controls the latter.
- Read-only panels keep read endpoints visible but block mutating API requests. Safe methods (`GET`, `HEAD`, `OPTIONS`)
  remain allowed.

## Plain Java preview

**Unreleased:** the [standalone console](setup/standalone.md) is not in the latest release.
It reads system properties first, then environment variables (uppercase with dots and hyphens replaced by
underscores), once at startup. It does not load configuration files.

- `bootui.enabled=true` or `ON` enables an explicit start. Missing, `AUTO`, `OFF` and `false` leave it off.
- [`bootui run`](CLI.md#run-from-source) supplies the opt-in for its own JVM when `bootui.enabled` is absent.
  On plain Java, MCP still defaults off. `--no-mcp` also blocks the live toggle.
- The [agent launch](setup/standalone.md#start-without-changing-the-application) also requires a
  `standalone=<absolute-directory>` agent argument. `bootui.agent.enabled=false` prevents that launch.
- `bootui.standalone.port` defaults to `0` (an assigned port). A requested port must be free. The listener
  binds only to `127.0.0.1`. Extra hosts, remote access, trusted proxies and gateway trust are rejected.
- `bootui.path`, `bootui.api-path`, `bootui.show-banner`, `bootui.read-only` and the panel switches above
  use the shared defaults. Restart the console to change them.
- `bootui.standalone.base-package` selects the application package for Architecture. By default BootUI uses
  the package of the class calling `BootUi.start()`. Set it explicitly when calling from the unnamed package.
- `bootui.standalone.application-name` names the JVM in Overview and `bootui instances` (default `Java application`).
  Use a non-sensitive name of 1 to 128 characters.
- The [CLI endpoint](#command-line-endpoint) and local discovery default to on. Set
  `bootui.cli.instance-discovery.enabled=false` to skip the lease, or `bootui.cli.enabled=false` to turn off both.
  The [MCP server](#mcp-server) starts off unless `bootui.mcp.enabled=ON`. Its allowlist and limits are independent
  of the CLI. Use durations such as `30s` or `500ms` for execution timeouts.
- `bootui.expose-values` accepts `MASKED` (default) or `METADATA_ONLY`. Standalone rejects `FULL` and
  `bootui.mask-secrets=false`. Configuration reads the current values but cannot edit them.
- The `bootui.memory.include-histogram`, `bootui.heap-dump.*`, `bootui.threads.*` and
  `bootui.advisors.max-retained-violations` settings use the same defaults as below.
- The [Servlet filter](setup/standalone.md#capture-jakarta-servlet-requests) honors `bootui.panels.http-exchanges.enabled`,
  `bootui.http-exchanges.max-exchanges`, `bootui.http-exchanges.reserved-share-percent` and
  `bootui.activity.request-slow-threshold-ms`. It never adds a request ID header to the host response.

## Spring vs Quarkus (cross-adapter parity)

BootUI targets Spring Boot and Quarkus from one codebase, and its `bootui.*` keys are **largely the
same by name on both adapters** — but they are read by different configuration engines, and a few
keys are platform-specific.

**How keys are read.** On Spring, most static `bootui.*` settings are bound into a `@ConfigurationProperties`
object; early activation and agent claims read the prepared environment. Spring's relaxed binding applies (camelCase, kebab-case, and underscores are all
accepted). On Quarkus, keys are read through MicroProfile Config and must be
written in **exact kebab-case**. Safety policy is read **live, per request**; a missing or invalid value **fails closed** (for example, masking
stays on and non-loopback access stays denied). Most keys below are honored identically on both
adapters. Static bounds such as the PostgreSQL row limits require an application restart on every adapter.

The [MySQL properties](#mysql) follow the same JDBC-backed cross-adapter configuration contract and static-limit
restart requirements.

**Activation.** Spring decides activation at runtime from `bootui.enabled` and the
`enabled-profiles` / `disabled-profiles` lists (plus DevTools). Quarkus wires the console at
**build time from the launch mode**: it is included in `dev` and `test` and is absent from a
packaged JVM production build. Quarkus 3 native executables also exclude BootUI.
Quarkus 4 native executables can include it with `bootui.native-console.enabled=true` at build time;
they still require `bootui.enabled=ON` and the `local` profile as literal runtime system properties
or environment variables. `bootui.enabled-profiles` and `bootui.disabled-profiles` have no effect
on Quarkus.

**Host application namespace.** The host application itself is configured with its own framework's
properties — `spring.*` on Spring, **`quarkus.*` on Quarkus**. BootUI does **not** read `spring.*`
keys on Quarkus; its advisors bridge the two namespaces internally (for example, the Hibernate
advisor maps the Spring property names its rules expect onto their `quarkus.hibernate-orm.*`
equivalents).

### Keys that are not shared

| Key(s)                                                                       | Scope                      | Notes                                                                                                                                      |
| ---------------------------------------------------------------------------- | -------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.enabled`                                                            | Spring; Quarkus 4 native runtime | Spring runtime activation. Quarkus 4 native also requires literal `ON` from a runtime system property or environment variable; see [native console setup](setup/quarkus.md#quarkus-4-local-native-console). |
| `bootui.enabled-profiles`, `bootui.disabled-profiles`                       | Spring only                | Quarkus activation does not use these profile lists.                                                                                     |
| `bootui.native-console.enabled`                                             | Quarkus 4 native build only | Default `false`. Includes native-console wiring in the executable; it does not activate the console by itself. Requires runtime `bootui.enabled=ON` and the `local` profile. Packaged JVM builds ignore it. |
| `bootui.force-web`, `bootui.startup.enabled`, `bootui.startup.capacity`      | Spring only                | Driven by Spring `EnvironmentPostProcessor`s with no Quarkus analogue.                                                                   |
| `bootui.actuator.expose-defaults` | Spring only, default `true` | Contribute source-guarded raw Actuator exposure/health-detail defaults. `false` leaves these to the host without removing endpoint beans. |
| `bootui.developer-pages.*` | Spring only | [Local HTML error pages](#spring-boot-developer-pages). |
| `bootui.free-on-idle.enabled` / `.timeout`                                   | Spring only                | The idle-buffer-release optimization is Spring-only.                                                                                     |
| `bootui.dev-services.restart-enabled` / `.log-tail-bytes`                    | Spring only                | Quarkus Dev Services are build-time; the panel has no log-tail or restart controls.                                                      |
| `bootui.graalvm.*`                                                           | Spring only                | The GraalVM panel is not applicable on Quarkus.                                                                                          |
| `bootui.http-sessions.max-sessions`                                          | Spring only                | The HTTP Sessions panel is not applicable on Quarkus.                                                                                    |
| `bootui.transactions.*`, `bootui.jms.*` | Spring MVC and WebFlux only | Quarkus has no transaction or JMS capture integration. |
| `bootui.agent.allow-in-disabled-profiles` | Spring only | Quarkus production mode never claims the agent, with no override. |
| `bootui.rest-client-trace.capture-headers`, `bootui.rest-client-trace.max-header-value-length` | Spring only | Quarkus never captures arbitrary REST-client headers. |
| `bootui.activity.max-entries`, `bootui.activity.n-plus-one-threshold` | Spring only | Stream cap and N+1 detection threshold apply only to Spring's richer tiered-correlation profiler; Quarkus's reduced trace-id-only profiler has no equivalent config. `bootui.activity.request-slow-threshold-ms` and `bootui.activity.max-scheduled-task-runs` are shared by both adapters (see below). The optional durable-persistence backend (`bootui.activity.persistence.*`) is **shared** — see below. |
| `bootui.telemetry.max-request-bytes`                                         | Spring only                | Sizes the embedded OTLP receiver, which Quarkus does not run (it captures spans in-process).                                             |
| `bootui.cache.activity-capture-enabled`, `bootui.cache.activity-max-events`  | Spring only                | Feeds the Live Activity `CACHE` events and cache hit ratio KPI, captured by decorating Spring `CacheManager` beans; Quarkus has no comparable runtime interception seam for `quarkus-cache`'s build-time-woven annotations. |
| `bootui.internal.*`                                                          | **Quarkus only, internal** | Build-time facts (base packages, dependency inventory, capability-present flags) emitted by build steps. Not a user setting — never set by hand. |

### Keys with a shared name but platform-specific behavior

| Key                     | Spring                                                                                                              | Quarkus                                                                                                                            |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.overrides-file` | The Configuration panel persists runtime overrides here, and the key also locates the advisor dismissals file (`.bootui/boot-ui.yml`). | The Configuration panel is read-only on Quarkus, so the key only locates the advisor dismissals file (`.bootui/boot-ui.yml`). |
| `bootui.agent.*` | Read at startup, before the context exists, to decide whether and how the run claims an attached BootUI agent. | Build-time configuration read when the application is built (augmented); dev mode rebuilds when it changes. |
| `bootui.email.dev-trap` | Suppresses handing captured mail to the real transport when enabled. | Not a send gate; sent/not-sent comes from `quarkus.mailer.mock`, because capture occurs after sending. |
| `bootui.websockets.*` | Endpoint/session topology is supported; frame capture requires servlet STOMP. | Endpoint/session topology is supported with Quarkus WebSockets Next; no frame capture or STOMP subscriptions. |

The remaining shared settings use the same names and defaults wherever their backing capability exists; a property
does not add a missing integration. These include the safety keys (`bootui.allow-non-localhost`,
`bootui.allowed-hosts`, `bootui.trusted-proxies`, `bootui.trust-container-gateway`,
`bootui.authentication.token`),
`bootui.expose-values`, `bootui.mask-secrets`, `bootui.path` / `bootui.api-path`,
`bootui.monitoring.exclude-self`, `bootui.http-exchanges.max-exchanges` (default `200`),
`bootui.http-exchanges.reserved-share-percent` (default `25`),
`bootui.http-exchanges.expose-request-id-header` (default `true`), `bootui.activity.request-slow-threshold-ms` (default
`1000`),
`bootui.log-tail.max-bytes` (default `0`, meaning unbounded), and the
`bootui.vulnerabilities.*` (including `osv-base-uri`, default `https://api.osv.dev`),
`bootui.sql-trace.*`, `bootui.runtime-journal.*`, `bootui.postgresql.*`, `bootui.mysql.*`, `bootui.oracle.*`, `bootui.runtime-insights.*`,
`bootui.code-inventory.*`, `bootui.resources.*`, `bootui.telemetry.*` (except `max-request-bytes`), `bootui.heap-dump.*`,
`bootui.exceptions.*`, `bootui.security-logs.*`, `bootui.pentesting.*`, `bootui.cache.*` (except `.activity-capture-enabled` and
`.activity-max-events`, Spring only — see above), `bootui.mcp.*`, `bootui.cli.*`, and `bootui.ai.*`
families. It also includes the per-panel access keys —
`bootui.panels.<id>.enabled` / `.read-only` and the global `bootui.read-only` — which are enforced on
Quarkus by `QuarkusPanelAccessFilter` at full behavioral parity with Spring's `PanelAccessFilter` (same
config keys, same `BootUiPanels` path resolution, same canonical JSON 403 body); see "Panel access
settings" below.

## Global settings

Defaults below describe ordinary launches. [`bootui run`](setup/activation.md#one-launch-without-a-profile)
can activate Spring Boot without a profile and requests Java instrumentation and local MCP for framework launches.
It writes no property overrides. `--no-agent` and `--no-mcp` take precedence over configuration.

| Property                         | Default                                 | Description                                                                                                                     |
| -------------------------------- | --------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.enabled`                 | `AUTO`                                  | Activation mode. `AUTO` activates only for configured local profiles or DevTools; `ON` forces BootUI on; `OFF` forces it off. In YAML, `ON`/`OFF` are parsed as booleans, so `true`/`yes` and `false`/`no` are accepted as `ON`/`OFF`. |
| `bootui.enabled-profiles`        | `dev,local`                             | Profiles that activate BootUI when `bootui.enabled=AUTO`.                                                                       |
| `bootui.disabled-profiles`       | `prod,production`                       | Profiles that force BootUI off unless `bootui.enabled=ON`.                                                                      |
| `bootui.force-web`               | `true`                                  | While BootUI is active, request servlet mode for a non-web application. This does not add servlet classes or an embedded server: the application must supply a servlet web starter to serve the console. No effect on apps already servlet or explicitly reactive. Set `false` to leave the web-application type untouched. |
| `bootui.path`                    | `/bootui`                               | Application-relative UI base path used by the shell, assets, filters, and startup banner. Normalized and validated as described below. |
| `bootui.api-path`                | `<bootui.path>/api`                     | Optional application-relative API base path used by the UI, controllers, filters, MCP, OTLP, streams, and downloads.             |
| `bootui.allow-non-localhost`     | `false`                                 | Explicitly relax only the source-address check. Host/DNS-rebinding, cross-site-write, and bearer-authentication protections remain active. Keep this `false` unless remote access is required and the network is trusted. |
| `bootui.allowed-hosts`           | _(empty)_                               | Extra `Host` header values accepted by the loopback filter, in addition to the built-in loopback names (`localhost`, `127.0.0.1`, `::1`). Use this for custom local hostnames while keeping DNS-rebinding protection. Entries must be well-formed hostnames or IP literals: a request whose `Host` header cannot be parsed as an authority is rejected. |
| `bootui.authentication.token`    | _(generated)_                           | Access token for API callers whose raw peer is neither loopback, a configured trusted proxy, nor a trusted container gateway. `bootui.allow-non-localhost=true` alone does not bypass authentication. A blank property generates a 256-bit token for this application; when remote access is configured, it is logged once at startup. Supply a stable token through an environment-backed property when logs are shared; configured tokens are never printed. |
| `bootui.trusted-proxies`         | _(empty)_                               | Raw peer IP ranges in CIDR notation trusted as loopback-equivalent for source acceptance and authentication. No forwarded header establishes trust. Keep ranges narrow; Host/DNS-rebinding and cross-site-write checks remain active. Pair with `bootui.allowed-hosts` for the browser's hostname. |
| `bootui.trust-container-gateway` | `OFF`                                   | Trust detected container gateways as individual `/32` addresses, both for source acceptance and authentication. Detection reads `/proc/net/route` on Linux Docker Engine and resolves `gateway.docker.internal` on Docker Desktop. `OFF` trusts none; `AUTO` trusts detected gateways only inside a detected container; `ON` trusts them even when container heuristics are inconclusive. Host and cross-site-write checks remain active. Published-port traffic can be SNAT'd to the gateway, including LAN callers: bind with `-p 127.0.0.1:8080:8080` for strict loopback exposure. |
| `bootui.mask-secrets`            | `true`                                  | Enables secret-like value masking helpers.                                                                                      |
| `bootui.expose-values`           | `MASKED`                                | Configuration value exposure mode: `MASKED`, `METADATA_ONLY`, or `FULL`. It also governs exception, Log Tail, and Dev Services container log text, and the span values of the Traces detail, request profile, and AI Framework chat detail. It also governs the text the [runtime journal](#runtime-journal) shows. In Live Activity, `MASKED` replaces SQL literals with `?` and masks secret-like assignments in SQL and log text and `;name=value` path parameters, `METADATA_ONLY` omits log text and keeps only a statement's literal-free shape, and `FULL`, or `MASKED` with `bootui.mask-secrets=false`, shows the text as recorded. Runtime Insights always quotes a statement's literal-free shape; the log text and request paths in its sentences and evidence follow the same rule. For [method probes](#code-paths), a string's length and an enum constant's name in argument and return shapes need `FULL`, or `MASKED` with `bootui.mask-secrets=false`, and `METADATA_ONLY` hides shapes. `FULL` can disclose secrets. |
| `bootui.show-banner`             | `true`                                  | Print the BootUI URL on application startup.                                                                                    |
| `bootui.startup.enabled`         | `true`                                  | Install a `BufferingApplicationStartup` automatically while BootUI is active so the Startup Timeline panel has data.            |
| `bootui.startup.capacity`        | `4096`                                  | Maximum startup steps retained by BootUI's auto-installed startup buffer. Values less than or equal to zero disable the buffer. |
| `bootui.free-on-idle.enabled`    | `true`                                  | Release BootUI's live in-memory diagnostic buffers (captured SQL, ingested traces, and the request/security correlation windows) and pause recording into them after the console has been idle for `bootui.free-on-idle.timeout`, refilling them from live traffic once the console is used again. Dev-only (BootUI is inactive in production); the Exceptions and Log Tail buffers are always retained, and the [runtime journal](#runtime-journal) keeps recording while the buffers are released. Set to `false` to keep all buffers recording continuously. While [low-footprint mode](features/runtime.md#low-footprint-mode) is on, buffers are never resumed by console activity. |
| `bootui.free-on-idle.timeout`    | `5m`                                    | How long the console may go without any BootUI request (UI load, API poll, or stream open) before its live buffers are released. The timer resets on every BootUI request, so an open console never reclaims. Clamped to a minimum of one second. |
| `bootui.read-only`               | `false`                                 | Block panel actions through the browser, REST, MCP, and CLI while keeping reads visible. |
| `bootui.overrides-file`          | `.bootui/application-bootui.properties` | File used by the Configuration panel to persist local runtime overrides. BootUI resolves the advisor dismissals file (`boot-ui.yml`, holding `dismissedRules` and `dismissedFindings`) in the same directory. Set it from the environment, not from `application.properties`. |
| `bootui.monitoring.exclude-self` | `true`                                  | Hide BootUI's own beans, mappings, loggers, metrics, traces, and related runtime data from monitoring panels.                   |

### Spring Boot developer pages

Spring MVC and WebFlux show [developer pages](features/diagnostics.md#developer-pages)
in place of Spring Boot's default 404 and 500 HTML pages. Restart the application after changing these settings.

| Property | Default | Effect |
| --- | --- | --- |
| `bootui.developer-pages.enabled` | `true` | Set to `false` to leave all error pages to Spring Boot. |
| `bootui.developer-pages.not-found` | `true` | Show guidance on 404s, including at `/`. |
| `bootui.developer-pages.welcome` | `true` | Show home page setup tips instead of ordinary 404 guidance at `/`. |
| `bootui.developer-pages.server-error` | `true` | Show guidance on 500s. |
| `bootui.developer-pages.override-application-pages` | `false` | Set to `true` to prefer BootUI over your custom Spring Boot HTML error views, including static files and templates. |

### Remote API authentication

The configured static SPA remains available after non-loopback access is explicitly enabled, but
the configured API surface requires authentication for a caller whose raw TCP peer is neither loopback, nor within a configured
`bootui.trusted-proxies` range, nor a gateway trusted by `bootui.trust-container-gateway`.
`bootui.allow-non-localhost=true` bypasses only source rejection, never this authentication requirement.
Paste the startup token into the unlock screen; BootUI exchanges it for an HTTP-only,
`SameSite=Strict` session cookie scoped to the browser-visible API path (including the host application's context/root
path), which also authenticates SSE streams and
downloads. CLI, MCP, and OTLP clients should send the token using the standard HTTP bearer authorization scheme.

Localhost, configured trusted proxy, and trusted gateway requests remain frictionless and do not require a token.
Trusting a proxy or gateway therefore changes both source acceptance and authentication; Host and cross-site-write
protection still apply. Bind container ports to loopback and keep trust ranges narrow. Authentication is an additional
layer: activation, source trust, Host validation, cross-site-write protection, panel access, and
read-only checks still apply. Use HTTPS for direct remote access because bearer credentials sent over
plain HTTP can be intercepted.

### Custom UI and API paths

`bootui.path` is configurable on Spring MVC, Spring WebFlux, and Quarkus. `/bootui` remains the exact
backward-compatible default. When only the UI path is set, the API path is derived after normalization:

```properties
bootui.path=/dev-console/
# Effective API path: /dev-console/api
```

Use `bootui.api-path` only when the API must live elsewhere:

```properties
bootui.path=/dev-console
bootui.api-path=/internal/bootui-api
```

Both values are relative to the application root. `server.servlet.context-path`, `spring.webflux.base-path`, or
`quarkus.http.root-path` is prepended automatically and exactly once. Do not include that framework root in the
`bootui.*` values.

BootUI trims surrounding whitespace and trailing slashes. It rejects blank or root paths, `.` / `..` path segments,
duplicate interior slashes, query/fragment content, percent encoding, backslashes, routing metacharacters, and any
character outside RFC 3986's unreserved path-segment set. Invalid active configuration fails startup with the property
name in the error. The UI path also cannot be nested below `/bootui/**`, which is reserved for Quarkus' private internal
classpath mount; the exact `/bootui` default is valid, and the API default `/bootui/api` remains valid.

With a custom UI path, the old packaged `/bootui` mount is answered with 404 rather than retained as a compatibility
alias. The generated SPA shell receives the fully composed UI/API locations at runtime, so assets, API calls, SSE,
downloads, MCP configuration, and OTLP setup copy all follow the configured paths.

## Panel access settings

Enforced identically on Spring and Quarkus (`PanelAccessFilter` / `QuarkusPanelAccessFilter`).

| Group           | Panel                     | Panel id                    | Enable property                                   | Read-only property                        |
| --------------- | ------------------------- | --------------------------- | ------------------------------------------------- | ----------------------------------------- |
| Home            | Scorecard                 | `overview`                  | `bootui.panels.overview.enabled`                  | Not applicable; view-only.                |
| Home            | Live Activity             | `activity`                  | `bootui.panels.activity.enabled`                  | `bootui.panels.activity.read-only`         |
| Home            | Runtime Insights          | `runtime-insights`          | `bootui.panels.runtime-insights.enabled`          | `bootui.panels.runtime-insights.read-only` |
| Advisors        | Architecture              | `architecture`              | `bootui.panels.architecture.enabled`              | `bootui.panels.architecture.read-only`    |
| Advisors        | REST API                  | `rest-api`                  | `bootui.panels.rest-api.enabled`                  | `bootui.panels.rest-api.read-only`        |
| Advisors        | Spring                    | `spring`                    | `bootui.panels.spring.enabled`                    | `bootui.panels.spring.read-only`          |
| Advisors        | Database                  | `database-advisor`          | `bootui.panels.database-advisor.enabled`          | `bootui.panels.database-advisor.read-only` |
| Advisors        | Hibernate                 | `hibernate`                 | `bootui.panels.hibernate.enabled`                 | `bootui.panels.hibernate.read-only`       |
| Advisors        | Memory                    | `memory`                    | `bootui.panels.memory.enabled`                    | `bootui.panels.memory.read-only`          |
| Advisors        | Security                  | `security`                  | `bootui.panels.security.enabled`                  | `bootui.panels.security.read-only`        |
| Advisors        | Pentesting                | `pentesting`                | `bootui.panels.pentesting.enabled`                | `bootui.panels.pentesting.read-only`      |
| Advisors        | Dependencies              | `vulnerabilities`           | `bootui.panels.vulnerabilities.enabled`           | `bootui.panels.vulnerabilities.read-only` |
| Advisors        | Maven Build               | `build-advisor`             | `bootui.panels.build-advisor.enabled`            | `bootui.panels.build-advisor.read-only` |
| Runtime         | Health                    | `health`                    | `bootui.panels.health.enabled`                    | Not applicable; view-only.                |
| Runtime         | HTTP Sessions             | `http-sessions`             | `bootui.panels.http-sessions.enabled`             | `bootui.panels.http-sessions.read-only`   |
| Runtime         | Metrics                   | `metrics`                   | `bootui.panels.metrics.enabled`                   | Not applicable; view-only.                |
| Runtime         | Live Memory               | `live-memory`               | `bootui.panels.live-memory.enabled`               | `bootui.panels.live-memory.read-only`     |
| Runtime         | JVM Tuning                | `jvm-tuning`                | `bootui.panels.jvm-tuning.enabled`                | Not applicable; view-only.                |
| Runtime         | Heap Dump                 | `heap-dump`                 | `bootui.panels.heap-dump.enabled`                 | `bootui.panels.heap-dump.read-only`       |
| Runtime         | Threads                   | `threads`                   | `bootui.panels.threads.enabled`                   | `bootui.panels.threads.read-only`         |
| Runtime         | Startup Timeline          | `startup`                   | `bootui.panels.startup.enabled`                   | Not applicable; view-only.                |
| Runtime         | GraalVM                   | `graalvm`                   | `bootui.panels.graalvm.enabled`                   | `bootui.panels.graalvm.read-only`         |
| Runtime         | CRaC                      | `crac`                      | `bootui.panels.crac.enabled`                      | `bootui.panels.crac.read-only`            |
| Configuration   | Configuration             | `config`                    | `bootui.panels.config.enabled`                    | `bootui.panels.config.read-only`          |
| Configuration   | Profile Diff              | `profile-diff`              | `bootui.panels.profile-diff.enabled`              | Not applicable; view-only.                |
| Configuration   | Loggers                   | `loggers`                   | `bootui.panels.loggers.enabled`                   | `bootui.panels.loggers.read-only`         |
| Configuration   | Beans                     | `beans`                     | `bootui.panels.beans.enabled`                     | Not applicable; view-only.                |
| Configuration   | Conditions                | `conditions`                | `bootui.panels.conditions.enabled`                | Not applicable; view-only.                |
| Configuration   | Mappings                  | `mappings`                  | `bootui.panels.mappings.enabled`                  | Not applicable; view-only.                |
| Database        | Connection Pools          | `database-connection-pools` | `bootui.panels.database-connection-pools.enabled` | Not applicable; view-only.                |
| Database        | PostgreSQL                | `postgresql`                | `bootui.panels.postgresql.enabled`                | `bootui.panels.postgresql.read-only`      |
| Database        | MySQL                    | `mysql`                     | `bootui.panels.mysql.enabled`                     | `bootui.panels.mysql.read-only`           |
| Database        | Oracle                   | `oracle`                    | `bootui.panels.oracle.enabled`                    | `bootui.panels.oracle.read-only`          |
| Database        | Transactions              | `transactions`              | `bootui.panels.transactions.enabled`              | `bootui.panels.transactions.read-only`    |
| Database        | SQL Trace                 | `sql-trace`                 | `bootui.panels.sql-trace.enabled`                 | `bootui.panels.sql-trace.read-only`       |
| Database        | Hibernate Statistics      | `hibernate-statistics`      | `bootui.panels.hibernate-statistics.enabled`      | `bootui.panels.hibernate-statistics.read-only` |
| Database        | Spring Data               | `data`                      | `bootui.panels.data.enabled`                      | Not applicable; view-only.                |
| Database        | Flyway                    | `flyway`                    | `bootui.panels.flyway.enabled`                    | `bootui.panels.flyway.read-only`          |
| Database        | Liquibase                 | `liquibase`                 | `bootui.panels.liquibase.enabled`                 | `bootui.panels.liquibase.read-only`       |
| Security        | Spring Security           | `spring-security`           | `bootui.panels.spring-security.enabled`           | Not applicable; view-only.                |
| Security        | Security Logs             | `security-logs`             | `bootui.panels.security-logs.enabled`             | Not applicable; view-only.                |
| Services        | Scheduled Tasks           | `scheduled`                 | `bootui.panels.scheduled.enabled`                 | Not applicable; view-only.                |
| Services        | Fault Tolerance           | `fault-tolerance`           | `bootui.panels.fault-tolerance.enabled`           | Not applicable; view-only.                |
| Services        | REST Client               | `rest-client-trace`         | `bootui.panels.rest-client-trace.enabled`         | `bootui.panels.rest-client-trace.read-only` |
| Services        | WebSockets                | `websockets`                | `bootui.panels.websockets.enabled`                | `bootui.panels.websockets.read-only`      |
| Services        | AI Framework              | `ai`                        | `bootui.panels.ai.enabled`                        | Not applicable; view-only.                |
| Services        | Cache                     | `cache`                     | `bootui.panels.cache.enabled`                     | `bootui.panels.cache.read-only`           |
| Services        | Email                     | `email`                     | `bootui.panels.email.enabled`                     | `bootui.panels.email.read-only`           |
| Services        | Kafka                     | `kafka`                     | `bootui.panels.kafka.enabled`                     | `bootui.panels.kafka.read-only`           |
| Services        | RabbitMQ                  | `rabbitmq`                  | `bootui.panels.rabbitmq.enabled`                  | `bootui.panels.rabbitmq.read-only`    |
| Services        | JMS                       | `jms`                       | `bootui.panels.jms.enabled`                       | `bootui.panels.jms.read-only`              |
| Diagnostics     | Traces                    | `traces`                    | `bootui.panels.traces.enabled`                    | `bootui.panels.traces.read-only`          |
| Diagnostics     | Log Tail                  | `log-tail`                  | `bootui.panels.log-tail.enabled`                  | Not applicable; view-only.                |
| Diagnostics     | Exceptions                | `exceptions`                | `bootui.panels.exceptions.enabled`                | `bootui.panels.exceptions.read-only`      |
| Diagnostics     | HTTP Exchanges            | `http-exchanges`            | `bootui.panels.http-exchanges.enabled`            | Not applicable; view-only.                |
| Diagnostics     | HTTP Probe                | `http-probe`                | `bootui.panels.http-probe.enabled`                | `bootui.panels.http-probe.read-only`      |
| Instrumentation | Java Agent                | `java-agent`                | `bootui.panels.java-agent.enabled`                | `bootui.panels.java-agent.read-only`      |
| Instrumentation | Code Paths                | `code-paths`                | `bootui.panels.code-paths.enabled`                | `bootui.panels.code-paths.read-only`      |
| Instrumentation | Code Inventory            | `code-inventory`            | `bootui.panels.code-inventory.enabled`            | Not applicable; view-only.                |
| Instrumentation | Side Effects              | `side-effects`              | `bootui.panels.side-effects.enabled`              | Not applicable; view-only.                |
| Developer tools | MCP Server                | `mcp-server`                | `bootui.panels.mcp-server.enabled`                | `bootui.panels.mcp-server.read-only`      |
| Developer tools | Command Line              | `cli`                       | `bootui.panels.cli.enabled`                       | Not applicable; view-only.                |
| Developer tools | Maven Dashboard           | `build`                     | `bootui.panels.build.enabled`                     | Not applicable; view-only.                |
| Developer tools | Spring DevTools           | `devtools`                  | `bootui.panels.devtools.enabled`                  | `bootui.panels.devtools.read-only`        |
| Developer tools | Dev Services              | `dev-services`              | `bootui.panels.dev-services.enabled`              | `bootui.panels.dev-services.read-only`    |

## Per-panel action details

### Advisor violation retention

| Property | Default | Description |
| --- | --- | --- |
| `bootui.advisors.max-retained-violations` | `10000` | Positive maximum sanitized violation details retained across all rules in each advisor's latest scan. |
| `bootui.advisors.require-dismissal-note` | `false` | Require a non-blank note (at most 200 characters) when dismissing an individual finding or editing its note. Existing dismissals without a note remain valid and are counted in `withoutNote`. |

Shared by Architecture, Hibernate, Spring/Quarkus application, REST API, Memory, Security, Build and Database Advisor on
their supported stacks. The limit is captured when a scan starts, including across Hibernate persistence units;
zero, negative, and invalid values are not an unlimited mode. Only the latest snapshot is retained. Counts and
existing ten-/twenty-entry summary samples remain unchanged when retention is exhausted; report
`violationDetails.truncated` and each detail page's `truncated` explicitly disclose missing entries.

Raising this setting requires a new explicit scan to retain previously omitted details; it cannot fill an existing
snapshot. Detail pages default to 100 entries, at most 1000, and MCP/CLI also enforce their transport budgets.
Reads remain available with `bootui.read-only=true` or a panel's read-only setting; disabled/unavailable panels
remain gated. Retrieval completeness does not affect evidence coverage or scores. See
[reading every retained violation](features/advisors.md#reading-every-retained-violation).

### Startup Timeline

| Property                        | Default | Description                                                                   |
| ------------------------------- | ------- | ----------------------------------------------------------------------------- |
| `bootui.panels.startup.enabled` | `true`  | Show the Startup Timeline panel.                                              |
| `bootui.startup.enabled`        | `true`  | Install a `BufferingApplicationStartup` automatically while BootUI is active. |
| `bootui.startup.capacity`       | `4096`  | Maximum startup steps retained by the auto-installed startup buffer.          |

### HTTP Sessions

| Property                                | Default | Description                                                                  |
| --------------------------------------- | ------- | ---------------------------------------------------------------------------- |
| `bootui.panels.http-sessions.enabled`   | `true`  | Show local embedded Tomcat HTTP sessions when a live session manager exists. |
| `bootui.panels.http-sessions.read-only` | `false` | Disable HTTP session clear and destroy actions.                              |
| `bootui.http-sessions.max-sessions`     | `50`    | Maximum HTTP sessions returned in one panel response.                        |

### Configuration

| Property                         | Default                                 | Description                                                            |
| -------------------------------- | --------------------------------------- | ---------------------------------------------------------------------- |
| `bootui.panels.config.enabled`   | `true`                                  | Show the Configuration panel and allow its read APIs.                  |
| `bootui.panels.config.read-only` | `false`                                 | Disable creating, updating, and deleting runtime property overrides.   |
| `bootui.overrides-file`          | `.bootui/application-bootui.properties` | Local file where runtime overrides are persisted. Also locates `boot-ui.yml` (advisor dismissed rules and findings), which BootUI resolves in the same directory. |
| `bootui.expose-values`           | `MASKED`                                | Controls whether property values are masked, hidden, or fully exposed. |

### Loggers

| Property                          | Default | Description                                          |
| --------------------------------- | ------- | ---------------------------------------------------- |
| `bootui.panels.loggers.enabled`   | `true`  | Show logger data from the Actuator loggers endpoint. |
| `bootui.panels.loggers.read-only` | `false` | Disable runtime logger level updates and resets.     |

### REST API

| Property                           | Default | Description                                          |
| ---------------------------------- | ------- | ---------------------------------------------------- |
| `bootui.panels.rest-api.enabled`   | `true`  | Show read-only REST API design best-practice checks. |
| `bootui.panels.rest-api.read-only` | `false` | Disable the explicit REST API Advisor scan action.   |

| Property                                      | Default | Description                                                                                                                  |
| --------------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------------------- |
| `bootui.rest-api.naming.extra-action-words`   | empty   | Extra words that `RAPI-NAME-001` treats as actions (whole segment or leading word). Up to 200 words of `[a-z0-9][a-z0-9_.~-]`. |
| `bootui.rest-api.naming.ignored-words`        | empty   | Words that are always resource names for `RAPI-NAME-001`; they win over `extra-action-words`. Same limits.                      |

### Spring

| Property                         | Default | Description                                                     |
| -------------------------------- | ------- | --------------------------------------------------------------- |
| `bootui.panels.spring.enabled`   | `true`  | Show read-only Spring application-context best-practice checks. |
| `bootui.panels.spring.read-only` | `false` | Disable the explicit Spring Advisor scan action.                |

### Spring Security

| Property                                | Default | Description                                                                    |
| --------------------------------------- | ------- | ------------------------------------------------------------------------------ |
| `bootui.panels.spring-security.enabled` | `true`  | Show Spring Security filter chains and best-effort endpoint rule explanations. |

### Security Logs

| Property                              | Default | Description                                                                                                            |
| ------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.security-logs.enabled` | `true`  | Show Spring Boot audit/security events and auto-contribute an in-memory `AuditEventRepository` when the host has none. |
| `bootui.security-logs.max-logs`       | `500`   | Maximum recent audit events returned in one Security Logs response.                                                    |

### Security

| Property                           | Default | Description                                               |
| ---------------------------------- | ------- | --------------------------------------------------------- |
| `bootui.panels.security.enabled`   | `true`  | Show read-only Spring Security hardening checks.          |
| `bootui.panels.security.read-only` | `false` | Disable the explicit Spring Security Advisor scan action. |

### Pentesting

| Property                                  | Default                       | Description                                                                                                                                                              |
| ----------------------------------------- | ----------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `bootui.panels.pentesting.enabled`        | `true`                        | Show the local Glass-Box Pentesting panel and its cached surface, matrix, and proof reports.                                                                             |
| `bootui.panels.pentesting.read-only`      | `false`                       | Disable active loopback pentesting scans, target learning, BOLA matrix runs, probes, and retests while keeping cached reports readable.                                  |
| `bootui.pentesting.active`                | `ON`                          | Arm the active loopback Glass-Box Pentesting supervisor in local dev/test (`ON` or `OFF`); permanently `DISABLED` in production, native, or non-loopback modes. |
| `bootui.pentesting.safety-tier`           | `READ_ONLY`                   | Effective probe tier (`READ_ONLY` or `DISPOSABLE_ENV`; unknown values fall back to `READ_ONLY`, and `DISPOSABLE_ENV` also requires `disposable-attested=true`). |
| `bootui.pentesting.disposable-attested`   | `false`                       | Explicit attestation that the target local environment and database are disposable before `DISPOSABLE_ENV` probes can arm.                               |
| `bootui.pentesting.persona-minting`       | `ON`                          | Allow loopback dev/test simulated test-user token minting (`ON` or `OFF`) while active pentesting is armed; permanently disabled in production or native builds. |
| `bootui.pentesting.personas-file`         | `.bootui/personas.properties` | Path to optional local multi-user persona credentials used by Authorization Matrix checks (never exposed in responses).                                  |
| `bootui.pentesting.max-rps`               | `100`                         | Maximum requests per second across active loopback probes (`1`–`100`).                                                                                   |
| `bootui.pentesting.max-requests`          | `2500`                        | Maximum total loopback requests per active pentesting run (`1`–`5000`).                                                                                  |
| `bootui.pentesting.request-timeout`       | `2s`                          | Per-probe HTTP timeout (`1ms`–`15s`).                                                                                                                    |
| `bootui.pentesting.accessible-ports`      | _(empty)_                     | Local loopback ports permitted strictly for persona token acquisition and never targeted by probes.                                                      |

All `bootui.pentesting.*` supervisor settings are read live on Spring Boot and Quarkus; invalid rate, budget, timeout, or
toggle values fail closed.

### Cache

| Property                                 | Default | Description                                                                                                        |
| ----------------------------------------- | ------- | ------------------------------------------------------------------------------------------------------------------ |
| `bootui.panels.cache.enabled`            | `true`  | Show cache managers, caches, metrics, and cache annotations.                                                        |
| `bootui.panels.cache.read-only`          | `false` | Disable cache clear actions.                                                                                        |
| `bootui.cache.clear-enabled`             | `true`  | Additional action gate for cache clearing. Both this and the read-only state must allow clearing.                   |
| `bootui.cache.activity-capture-enabled` | `true`  | Spring only. Feed cache hits/misses/puts/evictions/clears into the Live Activity stream and its cache hit ratio KPI. |
| `bootui.cache.activity-max-events`      | `500`   | Spring only. Bounded ring-buffer size for captured cache-activity events.                                           |

### Hibernate

| Property                            | Default | Description                                                                       |
| ----------------------------------- | ------- | --------------------------------------------------------------------------------- |
| `bootui.panels.hibernate.enabled`   | `true`  | Show Hibernate/JPA mapping and configuration advisor findings.                    |
| `bootui.panels.hibernate.read-only` | `false` | Disable the explicit Hibernate Advisor scan action while keeping results visible. |
| `bootui.hypersistence-optimizer.enabled` | `false` | Show the findings of an application-managed Hypersistence Optimizer in the Hibernate and Database panels and Live Activity. BootUI never creates an Optimizer. Spring MVC, WebFlux, and Quarkus 3 dev/test ([details](features/advisors.md#hibernate)). |

### Hibernate Statistics

| Property                                       | Default | Description                                                                                         |
| ---------------------------------------------- | ------- | --------------------------------------------------------------------------------------------------- |
| `bootui.panels.hibernate-statistics.enabled`   | `true`  | Show live Hibernate `SessionFactory` statistics when Hibernate ORM is available.                    |
| `bootui.panels.hibernate-statistics.read-only` | `false` | Disable **Enable for this runtime** while keeping already-enabled statistics visible and readable. |

**Enable for this runtime** starts statistics collection for the current application process only. It does not rewrite
application configuration or reset existing counters, and it does not require confirmation. The action is blocked when
either `bootui.read-only=true` or `bootui.panels.hibernate-statistics.read-only=true`. To enable collection persistently
from startup, set `spring.jpa.properties.hibernate.generate_statistics=true` on Spring or
`quarkus.hibernate-orm.statistics=true` on Quarkus.

### Database

| Property                                  | Default | Description                                                                                   |
| ----------------------------------------- | ------- | --------------------------------------------------------------------------------------------- |
| `bootui.panels.database-advisor.enabled`   | `true`  | Show read-only JDBC schema checks and the latest Database Advisor report.                     |
| `bootui.panels.database-advisor.read-only` | `false` | Disable the explicit Database Advisor scan action while keeping the latest report visible.   |

**Run Database checks** performs bounded, read-only JDBC schema introspection. It does not require confirmation and is
blocked when either `bootui.read-only=true` or `bootui.panels.database-advisor.read-only=true`.

### PostgreSQL

These properties apply to Spring MVC, Spring WebFlux, and Quarkus. Each row limit applies independently to each
datasource and is shared by reads from the browser, REST API, MCP, and CLI.

| Property | Default | Description |
| --- | --- | --- |
| `bootui.panels.postgresql.enabled` | `true` | Show the PostgreSQL panel when a PostgreSQL datasource is configured. |
| `bootui.panels.postgresql.read-only` | `false` | Disable the explicit read action while keeping the last report visible. |
| `bootui.postgresql.max-sessions` | `100` | Maximum client-session rows from `pg_stat_activity` for the connected database. |
| `bootui.postgresql.max-statements` | `100` | Maximum normalized statement entries, ranked by total execution time. Requires `pg_stat_statements`. |
| `bootui.postgresql.max-indexes` | `500` | Maximum index entries, ordered by least usage first, then largest size. |
| `bootui.postgresql.max-tables` | `200` | Maximum relation entries, ordered by total size descending. |
| `bootui.postgresql.max-vacuum-tables` | `200` | Maximum autovacuum table entries, ordered by dead tuples descending. |
| `bootui.postgresql.max-replicas` | `10` | Maximum connected-replica entries; does not limit aggregate checkpoint or replication-slot counters. |
| `bootui.postgresql.max-settings` | `40` | Maximum entries from the curated settings allow-list. Raising it does not expose additional setting names. Lowering it may omit settings used for autovacuum estimates. |

Row limits are **static: restart the application after changing them**, including when saved through Spring's
Configuration panel. Values must be integers from `1` to `2147483646`, inclusive. Zero, negative values, invalid
integers, and `2147483647` are rejected rather than clamped or treated as unlimited. The upper endpoint leaves room
for the one extra row used to detect truncation; it is not a recommended operating limit.

For example, to retain a deeper statement ranking and inspect more relations:

```properties
bootui.postgresql.max-statements=250
bootui.postgresql.max-tables=500
bootui.postgresql.max-vacuum-tables=500
```

The existing safety bounds stay fixed: a 5-second statement timeout, a 2-second lock timeout, a 15-second overall
read budget, and a 400-character statement-text limit. Raising row limits can increase read cost and does not
guarantee a complete result before these deadlines. Row-limit omissions retain `PARTIAL` / `truncated=true` and name
the affected sections; timeouts and permission failures remain distinct explanations.
In the UI, a statement-ranking cap alone is an informational note inside that section, not a page-wide warning.
Other capped sections and actual read problems still produce visible warnings.
See [PostgreSQL](features/database.md#postgresql) for read behavior and availability.

### MySQL

These defaults apply to Spring MVC, Spring WebFlux with JDBC, and Quarkus with JDBC.
They do not add R2DBC or reactive-client-only support. Browser, REST, MCP, and CLI reads share the same limits.

| Property | Default | Description |
| --- | --- | --- |
| `bootui.panels.mysql.enabled` | `true` | Show the MySQL panel when a supported JDBC datasource is configured; disabling it blocks cached reads and collection. |
| `bootui.panels.mysql.read-only` | `false` | Block explicit collection while keeping cached evidence readable. Global `bootui.read-only=true` also blocks collection. |
| `bootui.mysql.max-sessions` | `100` | Maximum retained session rows per datasource; session association follows the selected default schema. |
| `bootui.mysql.max-statements` | `100` | Maximum retained normalized statement-digest rows per datasource, ranked by total execution time where timing is available. |
| `bootui.mysql.max-indexes` | `500` | Maximum retained logical index entries per datasource; a composite definition must not be silently cut by a raw-row cap. |
| `bootui.mysql.max-tables` | `200` | Maximum retained table entries in the datasource's selected schema. |
| `bootui.mysql.max-lock-waits` | `100` | Maximum retained lock-wait entries per datasource; related lock data is also bounded. |
| `bootui.mysql.max-replication-channels` | `10` | Maximum retained local replication-channel entries per datasource, not downstream topology or an unbounded worker list. |
| `bootui.mysql.max-settings` | `40` | Maximum retained entries from the fixed safe settings allow-list per datasource. Does not restrict mandatory safety/capability probes or expose new names when raised. |

The seven row limits are **static: restart the application after changing them**, including changes saved through
Spring's Configuration panel. Every value must be an integer from `1` to `2147483646`, inclusive. Invalid,
non-positive, and overflowing values fail startup with a property-specific error; zero is not unlimited.
The upper endpoint reserves one extra row for truncation detection, not a recommended operating size.

Current timing/text bounds are 15 seconds for the cooperative whole read, 5 seconds per server-bounded SELECT,
2 seconds for metadata-lock waiting, and 400 displayed statement characters.
The inspection connection's JDBC network guard is at most 7 seconds, retaining a tighter existing positive timeout;
it covers control/SHOW I/O and is restored after collection. The `SHOW GLOBAL STATUS` fallback uses 17 fixed safe
names, not the SELECT execution-time guarantee or `max-settings`. These are not extra configuration properties
or hard end-to-end deadlines. Pool acquisition can exceed the cooperative budget; application connection/socket
configuration remains separate. Increasing row caps changes neither these bounds nor the settings/InnoDB allow-lists.
Row omissions set `truncated`; timeouts, denied sources, and disabled instrumentation remain distinct limitations.
See [MySQL](features/database.md#mysql) for permissions, evidence scopes, and safety.

### Oracle

These startup row caps govern the [Oracle](features/database.md#oracle)
panel across Spring MVC, Spring WebFlux, and Quarkus. Every value must be an integer from `1` to `2147483646`,
inclusive; restart after changing any cap.

| Property | Default | Description |
| --- | --- | --- |
| `bootui.panels.oracle.enabled` | `true` | Show the Oracle panel when a supported JDBC datasource is configured; disabling it blocks cached reads and collection. |
| `bootui.panels.oracle.read-only` | `false` | Block explicit collection while keeping cached evidence readable. Global `bootui.read-only=true` also blocks collection. |
| `bootui.oracle.max-sessions` | `100` | Maximum retained `V$SESSION` rows per datasource (excluding bounded local blocker backfill). |
| `bootui.oracle.max-statements` | `100` | Maximum retained literal-redacted statement rows per datasource, ranked by total elapsed time. |
| `bootui.oracle.max-waits` | `50` | Maximum displayed foreground non-idle wait events per datasource. |
| `bootui.oracle.max-indexes` | `500` | Maximum retained schema index rows per datasource. |
| `bootui.oracle.max-tables` | `200` | Maximum retained schema table rows per datasource. |
| `bootui.oracle.max-tablespaces` | `50` | Maximum retained tablespace or schema-quota rows per datasource. |
| `bootui.oracle.max-locks` | `100` | Maximum retained contending `V$LOCK` rows per datasource. |
| `bootui.oracle.max-settings` | `40` | Maximum retained entries from the fixed `V$PARAMETER` allow-list and NLS session/database comparison. |

### Maven builds

**Unreleased change:** the latest release supports only Maven checks. Gradle Build uses the same `build-advisor`
settings as Maven Build. Before startup, set `BOOTUI_BUILD_TOOL`
to `maven` or `gradle` to resolve a mixed checkout. Alternatively, set `BOOTUI_GRADLE_ROOT` to an absolute
directory with a readable, non-linked `settings.gradle`, `settings.gradle.kts`, `build.gradle` or `build.gradle.kts`,
or select a Maven root as below. Set at most one root and match the tool if specified. Conflicting or invalid
settings disable detection. Without overrides, BootUI uses the `bootui run` launch project, then the working
directory's build files. If Spring cannot select a tool for the Dockerfile, GraalVM and CRaC readiness
checks remain available. Select a tool before downloading the Dockerfile or writing both files.

Both Maven panels default to enabled where available. `bootui.panels.build-advisor.read-only=true`
blocks scans but not cached reads. Panel switches do not control [local Maven commands](CLI.md#maven-builds).

Set the `BOOTUI_MAVEN_ROOT` environment variable before starting the app to select an absolute directory
containing a readable, non-linked `pom.xml`. It selects that exact root, even beside a Gradle build. A bad
override disables both Maven panels instead of silently inspecting a different project. This is not a live
setting. See [choosing a Maven project](CLI.md#choosing-a-maven-project).

### Memory

| Property                         | Default | Description                                                    |
| -------------------------------- | ------- | -------------------------------------------------------------- |
| `bootui.panels.memory.enabled`   | `true`  | Show read-only JVM memory configuration best-practice checks. |
| `bootui.panels.memory.read-only` | `false` | Disable the explicit Memory Advisor scan action.              |
| `bootui.memory.include-histogram` | `true` | Default for explicit Memory scans, including argument-free MCP/CLI scans. The histogram requests full GC and may pause the JVM. `false` omits it and leaves heap-content checks unassessed. Read at scanner creation; restart to change the default. |

`POST <api>/memory/scan?includeHistogram=false` overrides the default for one scan; `true` explicitly includes it.
Only one literal `true` or `false` with the exact parameter spelling is accepted; empty, bare, repeated, or differently
cased parameters return 400 without scanning.
Omitting the parameter uses configuration. The Memory panel offers
the same choice; Scorecard scans always omit the histogram. Reports and compact MCP/CLI answers carry
`scan.includeHistogram`, independently of `summary.histogramAvailable` (requested does not mean available).

### Flyway

| Property                         | Default | Description                                                                         |
| -------------------------------- | ------- | ----------------------------------------------------------------------------------- |
| `bootui.panels.flyway.enabled`   | `true`  | Show Flyway migration state and allow its read APIs.                                |
| `bootui.panels.flyway.read-only` | `false` | Disable Flyway `migrate` and `clean` actions while keeping migration state visible. |

### Liquibase

| Property                            | Default | Description                                                                  |
| ----------------------------------- | ------- | ---------------------------------------------------------------------------- |
| `bootui.panels.liquibase.enabled`   | `true`  | Show Liquibase change-set history and allow its read APIs.                   |
| `bootui.panels.liquibase.read-only` | `false` | Disable Liquibase `update` actions while keeping change-set history visible. |

### SQL Trace

| Property                                  | Default | Description                                                                                                                                  |
| ----------------------------------------- | ------- | -------------------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.sql-trace.enabled`         | `true`  | Show the SQL Trace panel and its captured executions.                                                                                        |
| `bootui.panels.sql-trace.read-only`       | `false` | Disable the Pause/Resume and Clear actions while keeping captured executions visible.                                                        |
| `bootui.sql-trace.enabled`                | `true`  | Wrap `DataSource` beans with BootUI's hand-written JDBC tracing proxy. When `false`, no data source is wrapped.                              |
| `bootui.sql-trace.recording`              | `true`  | Initial recording state. Recording can be paused and resumed at runtime from the panel without unwrapping data sources.                      |
| `bootui.sql-trace.capture-parameters`     | `false` | Capture bound statement parameters alongside the SQL text. Off by default because values may be sensitive; metadata-only exposure suppresses them even when enabled. Prepared batches preview at most five parameter sets and five values per set, with omitted counts shown explicitly. |
| `bootui.sql-trace.capture-call-site`      | `true`  | Capture the call site (class, method, line) in your own application code that triggered each statement, via a small, bounded stack walk. A call site carries no bound values, so — unlike parameter capture — it is not privacy-gated and defaults on; set `false` to skip the stack walk entirely, which also records the runtime journal's statements without application frames. |
| `bootui.sql-trace.max-entries`            | `200`   | Maximum number of executed statements retained in the in-memory ring buffer.                                                                 |
| `bootui.sql-trace.slow-query-threshold-millis` | `100` | Executions at or above this many milliseconds are flagged as slow and eligible for the reserved share. Set to `0` to disable slow-query flagging, so only failed executions are reserved. |
| `bootui.sql-trace.reserved-share-percent` | `25` | Percentage of `max-entries` reserved for the most recent failed and slow executions, so routine executions are evicted first. Taken out of the buffer, never added to it; `0` evicts strictly oldest first. See [Failure-preserving retention](features/diagnostics.md#failure-preserving-retention). |
| `bootui.sql-trace.max-sql-length`         | `2000`  | Maximum retained SQL text length; longer statements are truncated. Plain `Statement` batches preview at most five statements and 256 characters per statement before this report-level limit is applied. Runtime Insights treats captures containing a truncation marker as lexical write candidates only, including later batch previews recovered after a truncated literal. |
| `bootui.sql-trace.max-parameter-length`   | `200`   | Maximum retained length of a single captured parameter value.                                                                                |
| `bootui.sql-trace.n-plus-one-threshold`   | `5`     | Number of times an identical `SELECT` must repeat within the buffer before it is flagged as a likely N+1 access pattern (minimum `2`).       |

### Transactions

| Property                                                | Default | Description |
| ------------------------------------------------------- | ------- | ----------- |
| `bootui.panels.transactions.enabled`                    | `true`  | Show the Transactions panel and register transaction capture. |
| `bootui.panels.transactions.read-only`                  | `false` | Disable Pause/Resume and Clear while keeping captured transactions visible. |
| `bootui.transactions.enabled`                           | `true`  | Contribute BootUI's listener to configurable blocking and reactive Spring transaction managers. |
| `bootui.transactions.recording`                         | `true`  | Initial recording state; the panel can pause or resume it at runtime. |
| `bootui.transactions.max-entries`                       | `200`   | Maximum completed transaction boundaries retained in the bounded in-memory buffer. |
| `bootui.transactions.slow-transaction-threshold-millis` | `200`   | Transactions at or above this duration are flagged as slow; `0` disables the flag. |
| `bootui.transactions.connection-hold-threshold-millis`  | `500`   | Transactions at or above this duration are flagged as holding a connection; `0` disables the flag. |

### REST Client

| Property                                              | Default | Description |
| ----------------------------------------------------- | ------- | ----------- |
| `bootui.panels.rest-client-trace.enabled`             | `true`  | Show the REST Client panel and its captured outbound HTTP calls. |
| `bootui.panels.rest-client-trace.read-only`           | `false` | Disable the Pause/Resume and Clear actions while keeping captured calls visible. |
| `bootui.rest-client-trace.enabled`                    | `true`  | Capture outbound calls from Spring's `RestClient`/`RestTemplate`/`WebClient` or Quarkus REST Client Reactive. When `false`, the recorder remains unavailable and retains no calls. |
| `bootui.rest-client-trace.recording`                  | `true`  | Initial recording state. Recording can be paused and resumed at runtime from the panel without removing the client instrumentation. |
| `bootui.rest-client-trace.capture-headers`            | `false` | **Spring only:** capture bounded request headers and mask them at report time. Quarkus ignores this property and never reads or retains arbitrary headers, credentials, cookies, or tokens. |
| `bootui.rest-client-trace.capture-call-site`          | `true`  | Capture the first application stack frame that triggered each outbound call, when available; set `false` to skip the stack walk, which also records the runtime journal's calls without application frames. Attribution is best-effort on Quarkus because reactive callbacks may run after the issuing stack has unwound. |
| `bootui.rest-client-trace.max-entries`                | `200`   | Maximum number of outbound calls retained in the in-memory ring buffer. |
| `bootui.rest-client-trace.slow-call-threshold-millis` | `1000`  | Calls at or above this many milliseconds are flagged as slow and eligible for the reserved share. Set to `0` to disable slow-call flagging, so only failed and error-response calls are reserved. |
| `bootui.rest-client-trace.reserved-share-percent`     | `25`    | Percentage of `max-entries` reserved for the most recent failed, error-response (`4xx`/`5xx`), and slow calls, so routine calls are evicted first. Taken out of the buffer, never added to it; `0` evicts strictly oldest first. |
| `bootui.rest-client-trace.max-uri-length`             | `2000`  | Maximum retained length of the request URI and path; longer values are truncated. |
| `bootui.rest-client-trace.max-header-value-length`    | `200`   | **Spring only:** maximum retained length of a captured header value. Quarkus captures no headers. |
| `bootui.rest-client-trace.chatty-call-threshold`      | `5`     | Number of calls to the same method/host/path (with numeric and UUID path segments normalized) within the buffer before the group is flagged as a likely repeated-call access pattern (minimum `2`). |

### WebSockets

| Property                                    | Default | Description |
| ------------------------------------------- | ------- | ----------- |
| `bootui.panels.websockets.enabled`          | `true`  | Show the WebSockets panel with its endpoints, live sessions, subscriptions, and captured frame metadata. |
| `bootui.panels.websockets.read-only`        | `false` | Disable the Pause/Resume and Clear actions while keeping the endpoint topology and captured metadata visible. |
| `bootui.websockets.enabled`                 | `true`  | Install the frame-capture seam where the stack supports one (Spring MVC + STOMP). When `false`, the panel still reports endpoints, sessions, and subscriptions but captures no frame metadata. |
| `bootui.websockets.capturing`               | `true`  | Initial frame-capture state. Capture can be paused and resumed at runtime from the panel without removing the instrumentation. |
| `bootui.websockets.max-endpoints`           | `200`   | Maximum number of declared endpoints reported; the panel says when the list was truncated. |
| `bootui.websockets.max-sessions`            | `200`   | Maximum number of sessions reported; the panel says when the list was truncated. |
| `bootui.websockets.max-subscriptions`       | `500`   | Maximum number of STOMP subscriptions reported; the panel says when the list was truncated. |
| `bootui.websockets.max-activity-entries`    | `500`   | Maximum frame-metadata entries retained in the bounded in-memory ring buffer. |
| `bootui.websockets.max-tracked-sessions`    | `2000`  | Maximum number of sessions for which per-session frame and byte counters are retained. |

BootUI never reads, decodes, or stores a WebSocket message payload on any stack; only frame size, direction, type, and
destination are recorded, and provider session ids are replaced by a short one-way hash before they leave the process.

### AI Framework

| Property                                | Default | Description                                                        |
| --------------------------------------- | ------- | ------------------------------------------------------------------ |
| `bootui.panels.ai.enabled`              | `true`  | Show the AI Framework panel.                                       |
| `bootui.ai.token-series-minutes`        | `60`    | Number of minutes retained in the AI Framework token series.       |
| `bootui.ai.max-recent-chats`            | `100`   | Maximum recent chat completions surfaced by the AI Framework panel. |
| `bootui.ai.show-content-capture-banner` | `true`  | Show the AI content-capture explanation banner.                    |

### Live Activity

The Live Activity panel reuses the HTTP Exchanges, SQL Trace, REST Client, Exceptions, Security Logs, Cache,
Scheduled Tasks, and Email sources, so disabling any of those panels through their own `bootui.panels.*` toggles also
removes them from the stream. Kafka, RabbitMQ, and JMS capture additionally have their own `bootui.kafka.*`,
`bootui.rabbitmq.*`, and `bootui.jms.*` toggles—see below—and each stops feeding Live Activity when its dedicated panel is
disabled. Reading the feed changes nothing. Its **Clear recording** and **Free BootUI memory** actions are blocked by
`bootui.read-only` or `bootui.panels.activity.read-only`. A request whose correlated SQL trips `bootui.activity.n-plus-one-threshold` is flagged with a red **N+1**
badge both in the main stream row and in its profile drawer (the same threshold, so the two views never disagree); the
drawer additionally lists the flagged group's call site(s) whenever `bootui.sql-trace.capture-call-site` is enabled.

| Property                                      | Default | Description                                                                                                       |
| ---------------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.activity.enabled`              | `true`  | Show the Live Activity panel (merged stream and per-request profiler).                                           |
| `bootui.activity.max-entries`                 | `200`   | Maximum number of merged stream entries returned per page after merging and sorting all sources.                 |
| `bootui.activity.request-slow-threshold-ms`   | `1000`  | Duration in milliseconds at or above which a request is slow, on every stack: it sets `SLOW` for `REQUEST` and `SCHEDULED` entries and selects the HTTP Exchanges reserved share. Durable journal capture follows accepted journal events, not this panel-buffer reservation. Set to `0` to disable slow classification. |
| `bootui.activity.n-plus-one-threshold`        | `5`     | Number of identical correlated `SELECT` statements above which a request is flagged with a potential N+1 pattern, both as a list-level badge and in its profile drawer. |
| `bootui.activity.max-scheduled-task-runs`     | `200`   | Maximum number of captured `@Scheduled` method executions retained for `SCHEDULED` stream entries. Shared by both adapters: Spring feeds it from Micrometer's `ScheduledTaskObservationContext`, Quarkus from the CDI `SuccessfulExecution`/`FailedExecution` events (see [Live Activity](features/live-activity.md#feed-types)). |
| `bootui.activity.feed-source`                 | `journal` | Where the stream comes from, on every stack. `journal` renders the runtime journal with exact request/execution nesting. With the journal disabled (`bootui.runtime-journal.enabled=false`) the panel buffers serve the live feed, but durable history is unavailable. One request may still request `?source=buffers`. Configuring `buffers` as the property value is rejected at startup. Durable persistence subscribes directly to journal batches rather than polling panel buffers. |

#### Live Activity Kafka capture

When Kafka support is present, BootUI captures producer/consumer outcomes into the Live Activity stream as `MESSAGING`
entries. Spring does this by wrapping application-owned `KafkaTemplate` and `@KafkaListener` container factory beans;
Quarkus does it through SmallRye Reactive Messaging Kafka interceptors. Only metadata is captured — topic, partition,
offset, a hash of the key, timing, success/failure, consumer group id when exposed, and listener id — the message
value/payload is never captured, and failure text is generic so exception messages cannot leak payload or credentials.
On Spring, the consumer group is available and the listener-id field currently carries the listener container factory
bean name (not the resolved per-`@KafkaListener` id); on Quarkus the group is unavailable and the channel name is used
as the listener id. Quarkus outgoing capture requires `OutgoingKafkaRecordMetadata` to be attached before the interceptor;
payload-only emissions that rely solely on channel configuration are not recorded. See
[Live Activity specification](./SPECIFICATION.md).

| Property                             | Default | Description                                                                                                    |
| ------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------- |
| `bootui.kafka.enabled`               | `true`  | Capture Kafka producer/consumer activity when the framework's Kafka integration is present.                    |
| `bootui.kafka.capture-key`           | `true`  | Capture a SHA-256 hash of the record key alongside each entry (the raw key is never stored). Disable if even a hash of the key is unwanted. |
| `bootui.kafka.max-entries`           | `200`   | Maximum number of captured Kafka messages retained in the in-memory ring buffer.                               |
| `bootui.kafka.max-key-length`        | `16`    | Maximum retained hex characters from the key hash (minimum `8`, maximum `64`).                                 |

#### Live Activity JMS capture

On Spring MVC and WebFlux, `spring-jms` activates metadata-only capture for application-owned `JmsTemplate` and
`@JmsListener` container factories. JMS has its own bounded recorder and settings, independent from Kafka and RabbitMQ,
so one transport's traffic cannot evict another transport's history. Destination names are control-character-stripped,
length-bounded, and credential-like URI/user-info or `password`/`secret`/`token`/API-key assignments are masked before
storage. Unknown provider-specific `Destination` implementations are not rendered because their `toString()` output can
expose broker metadata. Raw message IDs, payloads, arbitrary headers/properties, and exception messages are never stored;
when a `MessageCreator` or `MessagePostProcessor` exposes the provider-assigned message ID, only its SHA-256 hash is
retained. Quarkus does not claim a JMS capture integration.

| Property                                   | Default | Description                                                                                                           |
| ------------------------------------------ | ------- | --------------------------------------------------------------------------------------------------------------------- |
| `bootui.jms.enabled`                       | `true`  | Capture Spring-managed JMS publish/consume activity for the JMS panel and Live Activity when `spring-jms` and the JMS API are present. |
| `bootui.jms.capture-message-id`            | `true`  | Retain a truncated SHA-256 hash of the provider-assigned message ID; the raw ID is never stored.                      |
| `bootui.jms.max-entries`                   | `200`   | Maximum captured JMS messages retained in the independent bounded in-memory buffer.                                  |
| `bootui.jms.max-message-id-length`         | `16`    | Maximum retained hex characters from the message-ID hash (minimum `8`, maximum `64`).                                |

#### Live Activity RabbitMQ capture

When RabbitMQ support is present, BootUI captures publish/consume activity as `MESSAGING` entries. Spring composes with
application-owned `RabbitTemplate` before-publish processors and listener-factory advice; Quarkus uses SmallRye Reactive
Messaging RabbitMQ interceptors. Message bodies and arbitrary headers are never captured. Routing metadata is bounded,
correlation IDs are omitted by default and stored only as a SHA-256 hash when explicitly enabled, and failure details are
generic so exception messages cannot leak payload or credential data. On Quarkus, producer exchange, consumer queue, and
producer duration are unavailable because SmallRye's callbacks do not expose them; outgoing capture also requires
`OutgoingRabbitMQMetadata` to be attached before the interceptor.

| Property                                         | Default | Description |
| ------------------------------------------------ | ------- | ----------- |
| `bootui.rabbitmq.enabled`                        | `true`  | Capture RabbitMQ publish/consume activity when the framework integration is present. |
| `bootui.rabbitmq.capture-correlation-id`         | `false` | Capture a SHA-256 hash of the AMQP correlation ID; the raw value is never retained. |
| `bootui.rabbitmq.max-entries`                    | `200`   | Maximum captured messages retained in the bounded in-memory buffer. |
| `bootui.rabbitmq.max-correlation-id-length`      | `16`    | Maximum retained hex characters from the correlation-ID hash (minimum `8`, maximum `64`). |

#### Live Activity durable persistence

Off by default. Enabling it writes the runtime journal to three SQL tables: `<table-name>_runs`,
`<table-name>_events`, and `<table-name>_details`. The legacy `bootui_activity` table is not read, migrated, or
pruned and can coexist with the new tables. Durable persistence requires `bootui.runtime-journal.enabled=true`.

```properties
bootui.activity.persistence.enabled=true
bootui.activity.persistence.data-source-mode=SHARED
bootui.activity.persistence.table-name=bootui_activity
bootui.activity.persistence.retention=7d
```

For several local instances to share one feed, point them at the same JDBC store, namespace, application, and table
prefix. Cross-namespace reads are opt-in; use the current namespace by default.

| Property | Default | Description |
| --- | --- | --- |
| `bootui.activity.persistence.enabled` | `false` | Enable durable runtime-journal capture and historical reads. |
| `bootui.activity.persistence.namespace-id` | machine/user derived | Opaque durable tenant scope. An explicit value wins; otherwise the legacy `instance-id` is used, or a stable `local-<sha256>` value is derived from the local user and host. |
| `bootui.activity.persistence.application-id` | framework application key | Application scope inside the namespace. |
| `bootui.activity.persistence.data-source-mode` | `SHARED` | `SHARED` reuses the host application's `DataSource`; `DEDICATED` opens the non-pooled JDBC connection configured below. |
| `bootui.activity.persistence.dedicated-jdbc-url` | _(none)_ | JDBC URL for `DEDICATED` mode. |
| `bootui.activity.persistence.dedicated-username` | _(none)_ | Username for `DEDICATED` mode. Prefer an environment-backed secret. |
| `bootui.activity.persistence.dedicated-password` | _(none)_ | Password for `DEDICATED` mode. Prefer an environment-backed secret. |
| `bootui.activity.persistence.dedicated-driver-class-name` | _(none)_ | Optional explicit JDBC driver; blank uses driver auto-registration. |
| `bootui.activity.persistence.table-name` | `bootui_activity` | Plain SQL identifier, at most 40 characters, used as the prefix of the three durable tables. |
| `bootui.activity.persistence.flush-interval` | `5s` | Maximum delay between background durable flushes; also controls heartbeat cadence. |
| `bootui.activity.persistence.max-pending-entries` | `500` | Maximum volatile entries waiting for durable acknowledgement. Excess entries are dropped and counted. |
| `bootui.activity.persistence.max-pending-bytes` | `32MB` | Estimated byte bound for the volatile durable queue. |
| `bootui.activity.persistence.hot-max-entries` | `500` | Newest acknowledged entries retained in memory after durable compaction. Open units of work are also retained. |
| `bootui.activity.persistence.buffer-max-entries` | `500` | Legacy/in-memory activity-store capacity retained for fallback and runtime-switch compatibility. |
| `bootui.activity.persistence.retention` | `7d` | Age after which persisted events/details and old empty run rows are eligible for pruning in this namespace/application. |
| `bootui.activity.persistence.reader-archive-cross-namespace` | `false` | Allow a server-side archive/profile/insights reader to select a namespace other than its own. |
| `bootui.activity.persistence.instance-id` | _(unset)_ | Legacy migration input. When `namespace-id` is blank, a configured value becomes the namespace; otherwise it does not partition the new run tables. |

### Runtime journal

The runtime journal records every accepted runtime event once, in a bounded in-memory structure, and keeps running
aggregates per route, statement, exception group, transactional method, and thread family.
Recording never blocks a request: events wait in a bounded queue for one BootUI
daemon thread, and an event the queue cannot take is dropped and counted. HTTP requests, SQL statements, exception
occurrences, security events, REST client calls, cache accesses, messages, scheduled runs, transactions (Spring),
logical database connections (how long each was waited for and held), application `WARN` and `ERROR` log events,
outgoing emails (their recipient and attachment counts only), fault-tolerance outcomes, AI operations (`ai`: operation, provider, model, tokens, and finish reason, never prompts or answers, from
Spring AI's model observation or Quarkus LangChain4j's chat listener, stamped with their request, and otherwise from
recognized GenAI spans linked to their request by trace id), garbage collections (`gc`), authorization decisions (`authorization`: what was checked, the rule when Spring Security
names it, whether the caller was anonymous or authenticated, whether access was granted, and a count of authorities,
from Spring Security's authorization observations or Quarkus's authorization events), and the run's start (`lifecycle`: the time to ready and the slowest
bean instantiations on Spring, and the facts that decide whether two runs can be compared: active profiles, each data
source's URL shape such as `jdbc:postgresql://localhost` without credentials, database, or parameters, the cache in
use, whether tracing is on, and the recorded sources; then markers for BootUI's own successful actions, naming the panel, method, and path
without query or body, availability changes once the application is ready, Spring Cloud configuration refreshes with the
changed key names, and shutdown), and application events (`app-event`: each event type published and each listener's run,
with its transaction phase and whether it ran, was deferred, failed, or was skipped for lack of a transaction, never the
event's fields; framework events are left out), and WebSocket messages (`websocket`: each inbound application message a
handler ran, as an execution of its own, with its endpoint, its destination as the mapping's template such as
`/app/chat/{room}`, its size when known, and whether its handler failed, never its content, headers, or session), and Hibernate sessions
(`orm`: per session, its statements and their time, connection acquisitions, full flushes and the auto-flushes that wrote
before a query, with Hibernate's own flush time, the most entities its persistence context held at a flush, and
second-level cache hits, misses, and puts, never an entity, a parameter, or a statement) are recorded. On Spring, BootUI
names its session listener in `spring.jpa.properties.hibernate.session.events.auto`; on Quarkus, in each persistence unit's
`unsupported-properties."hibernate.session.events.auto"`, such as
`quarkus.hibernate-orm.unsupported-properties."hibernate.session.events.auto"` for the default unit, in dev and test mode
only, which Quarkus reports at startup as an unsupported property. Either way, an application's own listener wins and the source
then records nothing. The `resources` source measures each request's CPU time, allocated bytes, and
the collections that completed while it ran, summed over the measured threads its work ran on.
The JVM does not measure virtual threads, so a request served on one reports its CPU time and allocated bytes
as unavailable or partial, never as zero. Payloads hold no bind values, keys, message bodies, exception or log messages, or principals: a log event keeps its unformatted
template only. A durable journal write requires the persistence option above and therefore an enabled runtime journal. Apart from
opt-in [durable activity persistence](#live-activity-durable-persistence), the journal writes
nothing to disk unless `bootui.runtime-journal.baseline-file` is set, and that file holds a run
summary only: route templates, statement fingerprints, call sites, exception-group ids, thread families, observed
edges, counts, histograms, derived JVM collector/heap/container sizing facts with allowlisted collector and heap-sizing
flags (`-D` system properties, `-javaagent` paths, and
unrecognized VM options are omitted), and, with the BootUI agent, the run's side-effect keys (hosts and ports, masked
file patterns, process file names, and variable names), never principals, literals, SQL text, property values, free-form
arguments, or file contents. The same keys and defaults apply on
Spring and Quarkus. The journal's recorded SQL, log text, and request paths in Live Activity, and the log text and
request paths Runtime Insights quotes, follow [`bootui.expose-values`](#global-settings) and `bootui.mask-secrets` at
each read; Runtime Insights always quotes a statement's literal-free shape.

| Property                               | Default                                  | Description |
| -------------------------------------- | ---------------------------------------- | ----------- |
| `bootui.runtime-journal.enabled`       | `true`                                   | Record runtime events in the journal. |
| `bootui.runtime-journal.max-events`    | `50000`                                  | Maximum number of events retained as evidence. A tenth of it is kept for failed and slow events. The aggregates count every event, retained or not. |
| `bootui.runtime-journal.max-bytes`     | The smaller of 32 MB and 5 % of the heap | Maximum memory the retained events may use, estimated per event, such as `16MB`. Whichever bound is reached first evicts the oldest routine events. |
| `bootui.runtime-journal.agent-evidence-max-bytes` | About 68 MB, the sum of the stores' fixed caps | Maximum memory the [BootUI agent](features/java-agent.md)'s evidence kept outside the journal may use, estimated: Code Paths' request and route trees and method probes, Code Inventory's first calls, and Side Effects rows and waiting records, reported beside the journal's bytes in its status. A smaller value, such as `16MB`, shrinks Code Paths' trees and Side Effects' rows and waiting records in proportion, never below 5 % of their caps, so the status reports the bound the stores actually hold to, which a very small value cannot go below; Code Inventory's first calls, bounded by the agent's method limit (about 9 MB with their loads and routes), are only counted. Side Effects contributes `sideEffectRows` and `sideEffectsWaiting`, about 5.3 MB at the default cap. The method names each store keeps beside its evidence are reported apart and kept through a clear. |
| `bootui.runtime-journal.queue-capacity` | `10000`                                 | Maximum number of events waiting to be recorded. The last 10 % admits only failed or slow events, so a burst drops routine events first. |
| `bootui.runtime-journal.sources`       | Every source                             | Comma-separated sources to record: `http`, `sql`, `transaction`, `connection`, `exception`, `security`, `authorization`, `rest-client`, `cache`, `messaging`, `scheduled`, `log`, `mail`, `fault-tolerance`, `ai`, `lifecycle`, `gc`, `resources`, `app-event`, `websocket`, `orm`, `agent.executors` (the tasks the BootUI agent propagated, recorded only when it is attached), and `agent.caught-exceptions` (the exceptions application code caught, recorded only by the agent's opt-in `caught-exceptions` sensor). An unset or blank property selects every source consistently on all stacks; use `bootui.runtime-journal.enabled=false` to disable capture. An unknown name fails startup. |
| `bootui.runtime-journal.sampling.enabled` | `true`                                | Enable rate-adaptive whole-request sampling above `threshold-per-second` on Spring MVC, Spring WebFlux, and Quarkus. At or below the threshold, 100 % of requests are recorded unchanged; above it, routine per-request capture, panel-buffer writes, call-tree recording, and BootUI-owned OpenTelemetry root spans are paced while whole-run route counts, latency percentiles, and failed or slow anomalies still cover all traffic. |
| `bootui.runtime-journal.sampling.threshold-per-second` | `100`                    | Rolling 1-second inbound request rate at or below which 100 % of requests are sampled. |
| `bootui.runtime-journal.sampling.target-per-second` | `50`                        | Target sampled routine requests per second once traffic exceeds `threshold-per-second`. Clamped to `1..threshold-per-second`. |
| `bootui.runtime-journal.sampling.per-route-floor-per-second` | `5`                | Minimum sampled routine requests per second reserved per normalized route slot under load so quiet endpoints are not starved by a single flooded route. Clamped to `0..target-per-second`. |
| `bootui.runtime-journal.baseline-file` | Unset                                    | File that keeps the last run's summary across a full JVM restart, such as `target/bootui-baseline.bin` or `build/bootui-baseline.bin`. Written atomically when a run ends, and read back at the next start as the previous run when the JVM keeps none; a file from another BootUI version, format, or application is ignored and the reason logged. Version-16 summaries also keep derived JVM collector, heap, processor, container-limit, and allowlisted collector/heap-sizing flags for run comparison, without `-D` properties, paths, or secret-bearing arguments. With the BootUI agent, it also holds the run's side-effect keys for the comparison: host and port, masked file pattern, process file name, or variable name, with its route, job, or startup, never a value, a free-form argument, or a file's contents. Relative to the working directory; its directory must exist, as it is never created. Unset writes and reads nothing. |
| `bootui.runtime-insights.ai-token-threshold` | `8000`                                | Tokens of one model call above which Runtime Insights' AI usage by route reports the route from that call alone, rather than from three AI operations. Must be positive. |

The journal is enabled by default. One Spring MVC sample-route benchmark measured 14.1 % lower median throughput
with it on than off, missing the 5 % target; this single workload is not a general application estimate. The
maintainer's decision is to keep the default on ([validation report](V2-VALIDATION-REPORT.md#release-sign-off)).

Recording a source is not enough to see it: each source belongs to the panel that publishes it, and disabling that panel
leaves its events out of Live Activity, request profiles, Runtime Insights, and the MCP tools and CLI commands over them,
with the panel named as the reason. `http` belongs to HTTP Exchanges, `sql` and `connection` to SQL Trace, `transaction`
to Transactions, `exception` to Exceptions, `security` and `authorization` to Security Logs, `rest-client` to REST Client
Trace, `cache` to Cache, `messaging` to its broker's panel (Kafka, RabbitMQ, or JMS, so disabling one broker leaves the
others), `scheduled` to Scheduled Tasks, `log` to Log Tail, `mail` to Email, `fault-tolerance` to Fault Tolerance, `ai`
to AI, `websocket` to WebSockets, `orm` to Hibernate, `agent.executors` to Java Agent, and `agent.caught-exceptions` to Exceptions. `lifecycle`, `gc`,
`resources`, and `app-event` belong to no panel: they are not panel-gated, but still require the journal and their
entry in `bootui.runtime-journal.sources` to be enabled.

### Resource correlation

While the runtime journal records the `resources` source, one BootUI daemon thread sweeps the JVM once per interval.
Its CPU ledger splits the process's CPU time three ways: the share credited to
requests, the rest of each thread family's share (BootUI's own threads as one family), and the JVM's own work (GC,
JIT, VM threads, and threads the sweep did not read), which together sum to the process's CPU time. Its resource track
keeps heap use, heap after collections, allocation, and thread counts. The 900 most recent points are kept in memory,
outside the journal's byte bound.

| Property                           | Default | Description |
| ---------------------------------- | ------- | ----------- |
| `bootui.resources.sample-interval` | `1s`    | How often the sampler sweeps the JVM. At least `100ms`. |
| `bootui.resources.max-threads`     | `500`   | Most platform threads one sweep reads. The CPU time of the others counts as the JVM's own work. |
| `bootui.resources.jfr.max-duration` | `30s` | How long a Runtime Insights **Profile resources** JFR session records once the developer starts it. Between `1s` and `10m`. No session ever starts on its own. |

### Traces

| Property                                     | Default   | Description                                                                                            |
| -------------------------------------------- | --------- | ----------------------------------------------------------------------------------------------------- |
| `bootui.panels.traces.read-only`             | `false`   | Disable clearing retained traces. OTLP ingestion remains controlled by `bootui.telemetry.enabled`.    |
| `bootui.telemetry.enabled`                   | `true`    | Enables local in-memory trace capture and accepts OTLP/HTTP trace payloads at BootUI's OTLP endpoint. |
| `bootui.telemetry.max-traces`                | `500`     | Maximum distinct traces retained in memory.                                                           |
| `bootui.telemetry.max-spans-per-trace`       | `500`     | Maximum spans retained per trace.                                                                     |
| `bootui.telemetry.max-attribute-value-bytes` | `4096`    | Maximum attribute string length before truncation.                                                    |
| `bootui.telemetry.exclude-self-spans`        | `true`    | Drop ingested spans whose route/path targets BootUI before they enter the local trace store.          |
| `bootui.telemetry.enrich`                    | `true`    | Stamp BootUI `bootui.*` span attributes (service identity, SQL query count / suspected N+1, exceptions) on the active span at BootUI's capture points. Effective only while `bootui.telemetry.enabled` is on. |
| `bootui.telemetry.max-request-bytes`         | `8388608` | Maximum accepted OTLP request body size.                                                              |

### HTTP Exchanges

| Property                                     | Default | Description                                                                                     |
| -------------------------------------------- | ------- | ----------------------------------------------------------------------------------------------- |
| `bootui.panels.http-exchanges.enabled`       | `true`  | Show recent inbound HTTP exchanges and create a bounded in-memory recorder when none exists.    |
| `bootui.http-exchanges.max-exchanges`        | `200`   | Maximum recent HTTP exchanges retained in memory. Requires restart because it sizes the buffer. |
| `bootui.http-exchanges.reserved-share-percent` | `25`  | Percentage of `max-exchanges` reserved for the most recent `5xx` and slow exchanges (at or above `bootui.activity.request-slow-threshold-ms`), so routine requests are evicted first. `0` evicts strictly oldest first. Applies only while BootUI owns the recorder. On Spring, slow exchanges are reserved only while `management.httpexchanges.recording.include` records `time-taken`, which it does by default. Requires restart. |
| `bootui.http-exchanges.expose-request-id-header` | `true` | Emit `X-BootUI-Request-Id: <requestId>` on application responses when `bootui.panels.http-exchanges.enabled=true`, the request does not target BootUI itself, the caller peer is a trusted loopback/local source (including `bootui.trusted-proxies` and `bootui.trust-container-gateway`, so callers routed through a trusted proxy or gateway also receive the random 16-hex id), and the response does not already carry `X-BootUI-Request-Id`. Set to `false` to disable. |
| `management.httpexchanges.recording.enabled` | `true`  | Spring Boot recorder switch. Set to `false` to disable capture while leaving the panel visible. |

### HTTP Probe

| Property                             | Default | Description                                    |
| ------------------------------------ | ------- | ---------------------------------------------- |
| `bootui.panels.http-probe.enabled`   | `true`  | Show the HTTP Probe panel.                     |
| `bootui.panels.http-probe.read-only` | `false` | Disable sending probe requests through BootUI. |

### Email

| Property                        | Default | Description                                                                                                          |
| -------------------------------- | ------- | --------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.email.enabled`     | `true`  | Show the Email Viewer panel when a supported mail sender is present (`JavaMailSender` on Spring or `quarkus-mailer` on Quarkus). |
| `bootui.panels.email.read-only`   | `false` | Disable the clear action while keeping captured messages visible.                                                     |
| `bootui.email.max-entries`        | `100`   | Maximum number of captured messages retained; the oldest is evicted once full.                                        |
| `bootui.email.max-body-length`    | `200000` | Maximum number of characters retained per captured text/HTML body; a longer body is truncated at capture time so one oversized message cannot spike memory before `max-entries` would evict it. |
| `bootui.email.dev-trap`           | `false` | On Spring, when `true`, captured messages are recorded but never actually handed to the real mail transport. On Quarkus, sent/not-sent instead reflects `quarkus.mailer.mock` because capture happens after send. |
| `bootui.email.mask-content`       | `false` | When `true`, mask recipients/subject/body (like Configuration's secret masking) unless `bootui.expose-values=FULL`. Email content is not a config secret, so BootUI reveals it by default; enable this for teams that route real customer PII through a shared dev environment. |

### Kafka

The Kafka panel is a dedicated, filterable view over the same producer/consumer capture that feeds Live Activity's
`MESSAGING` entries — see "Live Activity Kafka capture" above for the shared `bootui.kafka.*` capture properties
(`enabled`, `capture-key`, `max-entries`, `max-key-length`), which tune both surfaces identically.

| Property                       | Default | Description                                                                                                                                        |
| -------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.kafka.enabled`   | `true`  | Show the Kafka panel when a Kafka integration is present (`KafkaTemplate` on Spring, or `quarkus-messaging-kafka` in a non-production Quarkus launch). Configured channels determine whether activity is captured, not panel availability. |
| `bootui.panels.kafka.read-only` | `false` | Disable the clear action while keeping captured messages visible.                                                                                  |

### RabbitMQ

The RabbitMQ panel is a dedicated view over the same bounded capture that feeds Live Activity. On Spring it is available
when a `RabbitTemplate` bean exists; on Quarkus it is available when `quarkus-messaging-rabbitmq` is present in dev/test
mode. The `bootui.rabbitmq.*` properties above tune both surfaces.

| Property                          | Default | Description |
| --------------------------------- | ------- | ----------- |
| `bootui.panels.rabbitmq.enabled`  | `true`  | Show the RabbitMQ panel when the adapter detects RabbitMQ support. |
| `bootui.panels.rabbitmq.read-only`| `false` | Disable the clear action while keeping captured messages visible. |

### Fault Tolerance

The Fault Tolerance panel reads protective policies live from Resilience4j registries, Spring Retry `@Retryable`
metadata, and SmallRye Fault Tolerance annotations captured at build time on Quarkus. It is strictly capture-only: BootUI
never opens, closes, resets, or otherwise mutates a circuit breaker, retry, rate limiter, bulkhead or time limiter.
Captured events are metadata only — policy name, outcome, attempt number, duration, exception simple name, and circuit
breaker state — never method arguments, return values or exception messages.

| Property                                 | Default | Description                                                                                                                      |
| ---------------------------------------- | ------- | -------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.fault-tolerance.enabled`  | `true`  | Show the Fault Tolerance panel when a supported fault tolerance library is present.                                              |
| `bootui.fault-tolerance.enabled`         | `true`  | Capture bounded fault tolerance events (retries, rejections, timeouts, short circuits, and circuit breaker state transitions) for the panel and Live Activity. Setting it to `false` keeps the live policy inventory but stops recording events. |
| `bootui.fault-tolerance.max-events`      | `200`   | Maximum captured fault tolerance events retained in the bounded in-memory buffer (hard-capped at `2000`).                        |

### JMS

The JMS panel is a dedicated view over the same bounded Spring JMS capture that feeds Live Activity. The
`bootui.jms.*` properties above tune both surfaces. Quarkus reports this panel not yet available.

| Property                         | Default | Description |
| -------------------------------- | ------- | ----------- |
| `bootui.panels.jms.enabled`      | `true`  | Show the JMS panel when a `JmsTemplate` bean is available. |
| `bootui.panels.jms.read-only`    | `false` | Disable the clear action while keeping captured messages visible. |

### Exceptions

| Property                                    | Default | Description                                                                                                |
| ------------------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------- |
| `bootui.panels.exceptions.enabled`          | `true`  | Show the Exceptions panel and its captured exception groups.                                               |
| `bootui.panels.exceptions.read-only`        | `false` | Disable the clear action while keeping captured exceptions visible.                                        |
| `bootui.exceptions.max-groups`              | `100`   | Maximum number of distinct exception groups retained. The group with the oldest most-recent occurrence is evicted first. |
| `bootui.exceptions.max-occurrences-per-group` | `25`  | Maximum number of recent occurrences retained per exception group.                                         |
| `bootui.exceptions.max-stack-frames`        | `50`    | Maximum number of stack-trace frames retained per exception (and per cause).                               |

### Log Tail

| Property                         | Default | Description                                                                                                                      |
| -------------------------------- | ------- | -------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.log-tail.enabled` | `true`  | Show the Log Tail panel and its live log stream.                                                                                 |
| `bootui.log-tail.max-bytes`      | `0`     | Approximate retained-byte budget for the in-memory log-tail ring buffer, bounding it alongside its fixed 500-line cap (oldest evicted first). `0` (the default) means unbounded. |

### Dependencies

The Dependencies panel retains the `vulnerabilities` property prefix for compatibility.

| Property                                  | Default | Description                                             |
| ----------------------------------------- | ------- | ------------------------------------------------------- |
| `bootui.panels.vulnerabilities.enabled`   | `true`  | Show dependency inventory and local scan results.       |
| `bootui.panels.vulnerabilities.read-only` | `false` | Disable on-demand vulnerability scan requests and vulnerability triage changes. |
| `bootui.vulnerabilities.provider`            | `osv`   | Built-in vulnerability scanning provider (`osv`, `nexus-iq`, `dependency-track`, or `snyk`). Ignored when a custom `VulnerabilityProvider` bean is registered. |
| `bootui.vulnerabilities.enabled`             | `true`  | Provider-neutral action gate for on-demand vulnerability scans. |
| `bootui.vulnerabilities.osv-enabled`         | `true`  | Additional action gate for OSV.dev scans when `provider=osv`. |
| `bootui.vulnerabilities.request-timeout`     | `10s`   | Timeout for each vulnerability provider HTTP request.   |
| `bootui.vulnerabilities.scan-timeout`        | `60s`   | Whole-scan deadline budget across package queries, advisory-detail fetches, and EPSS enrichment; when exceeded, the scan degrades to `PARTIAL` while retaining advisories fetched so far. |
| `bootui.vulnerabilities.max-packages`        | `500`   | Maximum packages included in one scan; the excess is reported as `scan.packagesSkipped`. |
| `bootui.vulnerabilities.max-advisories`      | `200`   | Maximum advisory details or remediations fetched after a package query. |
| `bootui.vulnerabilities.osv-base-uri`        | `https://api.osv.dev` | Base URI of the OSV.dev API queried during an `osv` scan. Mainly useful for pointing scans at a local stub in tests. |
| `bootui.vulnerabilities.epss-enabled`        | `true` (`osv`), `false` (others) | Enrich CVE-aliased advisories with FIRST.org EPSS probability and percentile data during the user-initiated scan. Non-`osv` and custom providers default to `false` unless explicitly set to `true`, so private scans do not send matched CVE IDs to FIRST.org unprompted. |
| `bootui.vulnerabilities.epss-base-uri`       | `https://api.first.org` | Base URI of the FIRST.org EPSS API queried during a scan. Mainly useful for pointing scans at a local stub in tests. |
| `bootui.vulnerabilities.vex-file`            | `bootui-vex.cdx.json` | CycloneDX VEX file where vulnerability triage decisions are stored, relative to the working directory. Commit it to share decisions. |

#### Sonatype Nexus IQ (`bootui.vulnerabilities.provider=nexus-iq`)

Queries Sonatype Nexus IQ (Sonatype Lifecycle) using HTTP Basic authentication.

| Property                                             | Default | Description                                                                                                       |
| ---------------------------------------------------- | ------- | ----------------------------------------------------------------------------------------------------------------- |
| `bootui.vulnerabilities.nexus-iq.base-uri`           | —       | Base URI of the Nexus IQ Server (or `https://<host>/platform` on Sonatype Cloud). Required when `provider=nexus-iq`. |
| `bootui.vulnerabilities.nexus-iq.username`           | —       | Nexus IQ username or user-token user code. Required when `provider=nexus-iq`.                                     |
| `bootui.vulnerabilities.nexus-iq.token`              | —       | Nexus IQ user-token passcode or password (masked in Configuration). Required when `provider=nexus-iq`.            |
| `bootui.vulnerabilities.nexus-iq.application-id`     | —       | Optional public application ID used to look up policy-aware remediation versions; when omitted, scans stay stateless. |
| `bootui.vulnerabilities.nexus-iq.stage-id`           | —       | Optional stage ID (for example `build` or `release`) passed to component remediation lookups when `application-id` is set. |

#### OWASP Dependency-Track (`bootui.vulnerabilities.provider=dependency-track`)

Reads findings from an OWASP Dependency-Track project using an `X-Api-Key` header, with optional CycloneDX BOM upload.

| Property                                                        | Default | Description                                                                                                                |
| --------------------------------------------------------------- | ------- | -------------------------------------------------------------------------------------------------------------------------- |
| `bootui.vulnerabilities.dependency-track.base-uri`              | —       | Base URI of the Dependency-Track API server. Required when `provider=dependency-track`.                                    |
| `bootui.vulnerabilities.dependency-track.api-key`               | —       | Dependency-Track API key (masked in Configuration; requires `VIEW_PORTFOLIO` and `VIEW_VULNERABILITY`, plus `BOM_UPLOAD` when `upload-bom=true`). |
| `bootui.vulnerabilities.dependency-track.project-uuid`          | —       | Target project UUID (`36`-character UUID). Required unless both `project-name` and `project-version` are set.              |
| `bootui.vulnerabilities.dependency-track.project-name`          | —       | Project name used when `project-uuid` is omitted.                                                                          |
| `bootui.vulnerabilities.dependency-track.project-version`       | —       | Project version used with `project-name` when `project-uuid` is omitted.                                                   |
| `bootui.vulnerabilities.dependency-track.upload-bom`            | `false` | Upload a CycloneDX 1.5 BOM of discovered dependencies (`PUT /api/v1/bom`) and await processing before reading findings.    |
| `bootui.vulnerabilities.dependency-track.auto-create`           | `false` | Allow `upload-bom=true` to create the project when using `project-name` and `project-version` (requires project-creation permission). |
| `bootui.vulnerabilities.dependency-track.include-suppressed`    | `false` | Include findings marked suppressed in Dependency-Track instead of filtering them out.                                      |

#### Snyk (`bootui.vulnerabilities.provider=snyk`)

Queries Snyk's REST package issues API (`GET /rest/orgs/{org_id}/packages/{purl}/issues`). Note that Snyk restricts REST API access to Snyk Enterprise plans.

| Property                                      | Default                   | Description                                                                                                                |
| --------------------------------------------- | ------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| `bootui.vulnerabilities.snyk.base-uri`        | `https://api.snyk.io/rest` | Regional Snyk REST base URI (`api.snyk.io`, `api.us.snyk.io`, `api.eu.snyk.io`, or `api.au.snyk.io`).                      |
| `bootui.vulnerabilities.snyk.token`           | —                         | Snyk API token or service-account token (masked in Configuration). Required when `provider=snyk`.                          |
| `bootui.vulnerabilities.snyk.org-id`          | —                         | Snyk organization UUID (`36`-character UUID). Required when `provider=snyk`.                                               |
| `bootui.vulnerabilities.snyk.api-version`     | `2026-09-09`              | Snyk REST API version query parameter.                                                                                     |

### Heap Dump

| Property                              | Default              | Description                                                                                                                                                                                 |
| ------------------------------------- | -------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.heap-dump.enabled`     | `true`               | Show the Heap Dump panel when running on a HotSpot JVM.                                                                                                                                     |
| `bootui.panels.heap-dump.read-only`   | `false`              | Disable on-demand capture, analyze, and delete actions.                                                                                                                                     |
| `bootui.heap-dump.capture-enabled`    | `true`               | Additional action gate for capturing new heap dumps.                                                                                                                                        |
| `bootui.heap-dump.allow-raw-download` | `false`              | Allow downloading the raw `.hprof` file. Disabled by default because dumps contain plaintext secrets.                                                                                       |
| `bootui.heap-dump.output-dir`         | `.bootui/heap-dumps` | Directory where captured heap dumps are written.                                                                                                                                            |
| `bootui.heap-dump.max-dumps`          | `5`                  | Maximum number of heap dump files retained on disk. Oldest dumps are deleted first.                                                                                                         |
| `bootui.heap-dump.max-classes`        | `1000`               | Maximum number of classes retained in memory after a histogram analysis, ordered by retained bytes. Capping this prevents very large heaps from exhausting memory. Must be ≥ `top-classes`. |
| `bootui.heap-dump.top-classes`        | `25`                 | Number of top classes shown in the value-free class histogram.                                                                                                                              |

### Threads

| Property                          | Default | Description                                                     |
| --------------------------------- | ------- | --------------------------------------------------------------- |
| `bootui.panels.threads.enabled`   | `true`  | Show the Threads panel when a `ThreadMXBean` is available.      |
| `bootui.panels.threads.read-only` | `false` | Disable fresh text downloads, retained capture/export/clear, and observation start/cancel actions. Existing evidence remains readable. |
| `bootui.threads.max-threads` | `2048` | Maximum platform-thread IDs selected before stack acquisition; hard ceiling `10000`. |
| `bootui.threads.max-stack-depth` | `128` | Visible frames per captured thread; hard ceiling `256`. |
| `bootui.threads.max-owned-locks` | `256` | Retained owned-lock entries per thread; hard ceiling `1024`. |
| `bootui.threads.capture-deadline-millis` | `2000` | Soft acquisition deadline, at most `30000`; native JVM calls cannot be interrupted. |
| `bootui.threads.include-synchronizers` | `false` | Opt into one ownable-synchronizer inventory per acquisition, which can walk the heap. |
| `bootui.threads.max-captures` | `6` | Retained capture count including active reservations; hard ceiling `20`. |
| `bootui.threads.max-retained-bytes` | `16777216` | Aggregate estimated evidence budget including observation reservation overhead; hard ceiling `67108864`. |
| `bootui.threads.max-capture-bytes` | `4194304` | Estimated per-capture budget, from `4096` to `16777216`. This does not bound transient native allocations. |
| `bootui.threads.ttl-millis` | `300000` | Retained evidence lifetime, from `30000` to `600000`; active observations pin their samples. |
| `bootui.threads.observation-samples` | `3` | Default finite sample count, from `2` to `5`, subject to count and byte reservation capacity. |
| `bootui.threads.observation-interval-millis` | `5000` | Default cadence, at least `1000`; the sampling window plus the last capture's deadline must fit within `30000` milliseconds. |

These static limits use the same names and defaults on Spring MVC, Spring WebFlux, and Quarkus and require an
application restart. Invalid combinations fail instead of silently falling back: all observation samples plus
`524288` bytes of session overhead must fit in the retained budget. Default budgets permit at most three samples,
not five. Inventory `maxObservationSamples` also accounts for `max-captures` and the minimum cadence/final-capture
deadline. For example, an approved `max-retained-bytes=25165824` (24 MiB) change permits five samples with the other
default limits. Browser and REST requests may choose any finite observation within those bounds; MCP and CLI use
the configured defaults. See the
[Threads contract](SPECIFICATION.md#_5-20-threads-panel) for completeness, retention, and lifecycle semantics.

### Architecture

| Property                               | Default | Description                                                         |
| -------------------------------------- | ------- | ------------------------------------------------------------------- |
| `bootui.panels.architecture.enabled`   | `true`  | Show the ArchUnit architecture hygiene panel and its latest report. |
| `bootui.panels.architecture.read-only` | `false` | Disable the on-demand architecture scan action.                     |

### GraalVM

| Property                                  | Default | Description                                                                          |
| ----------------------------------------- | ------- | ------------------------------------------------------------------------------------ |
| `bootui.panels.graalvm.enabled`           | `true`  | Show the GraalVM native-image readiness panel and its latest report.                 |
| `bootui.panels.graalvm.read-only`         | `false` | Disable the on-demand readiness scan action (the metadata download stays available). |
| `bootui.graalvm.repository-lookup-enabled` | `true` | Allow the dependency survey to query Oracle's GraalVM reachability-metadata repository. This is the panel's only outbound network call and runs only during a user-initiated scan. |
| `bootui.graalvm.repository-lookup-timeout` | `2s`   | Timeout applied to each reachability-metadata repository request.                    |
| `bootui.graalvm.max-repository-lookups`   | `500`   | Maximum number of distinct dependency coordinates looked up against the reachability-metadata repository in a single scan. |

### CRaC

| Property                       | Default | Description                                                                                                    |
| ------------------------------ | ------- | -------------------------------------------------------------------------------------------------------------- |
| `bootui.panels.crac.enabled`   | `true`  | Show the CRaC (Coordinated Restore at Checkpoint) readiness panel and its latest report.                       |
| `bootui.panels.crac.read-only` | `false` | Disable the on-demand readiness scan and the Dockerfile/entrypoint install actions (downloads stay available). |

### Java agent

The Java Agent panel shows the agent's status and offers the bounded runtime sensor switches. On Spring,
`bootui.agent.*` is read at startup, before the application context exists, so a configuration change applies at the
next start or DevTools restart; the sensor switches are in-memory overrides until the JVM exits. On Quarkus these keys
are build-time properties, read when the application is built (augmented); dev mode rebuilds when they change, while
runtime sensor overrides last until the JVM exits.

The main application package on Spring and the application archive packages on Quarkus are always included.
`bootui.agent.packages` only adds extra prefixes.

How much of a method probe's argument and return shapes BootUI shows follows
[`bootui.expose-values`](#global-settings) and `bootui.mask-secrets`, and the memory the agent's evidence may use
outside the journal is bounded by [`bootui.runtime-journal.agent-evidence-max-bytes`](#runtime-journal).

| Property                  | Default | Description |
| ------------------------- | ------- | ----------- |
| `bootui.agent.enabled`    | `true`  | Claim the BootUI agent when it is attached. When false, BootUI releases the claim and the agent removes its transformers, unless another application's armed claim holds it. |
| `bootui.agent.allow-in-disabled-profiles` | `false` | Spring only. Claim the BootUI agent even when `bootui.enabled=ON` forces BootUI on despite an active `bootui.disabled-profiles` entry (`prod`, `production` by default). Off, such an application releases the agent instead, logs why at `INFO`, and the Java Agent panel reports `DISABLED` with that reason: the agent must never be attached to a production JVM. Quarkus never claims the agent in production launch mode, with no opt-in. |
| `bootui.agent.packages`   | empty   | Additional application package prefixes to include in the claim, alongside adapter-discovered packages. |
| `bootui.agent.mode`       | `auto`  | Claim mode: `auto`, `dev`, or `test`. `auto` chooses `test` under test frameworks / Quarkus test launch mode, otherwise `dev`. |
| `bootui.agent.sensors`    | `executors`, `inventory`, `code-paths`, `processes`, `network`, `files`, `blocking`, `resources` | The agent sensors this application asks for. `executors` propagates a request's correlation through the JDK's executors, so work handed to a raw thread pool or `CompletableFuture` is owned by its request. `inventory` records which application methods ran in this run and which jars and class directories loaded classes. `code-paths` times the application's bean methods per request, as call trees. `processes` records process starts for Side Effects: sanitized command name only, never arguments or environment. `network` records connects, datagram sends, and the names the JVM resolves for Side Effects: a host and port and the recognized client, never a byte sent or received. `blocking` records `Thread.sleep`, `Object.wait`, `LockSupport.park`, and the network and files sensors' blocking operations started on an event loop, for Side Effects. `files` records the files application code opens, deletes, moves, and copies for Side Effects, as path patterns, never contents. `threads`, opt-in, also propagates a request's correlation into threads started from application code and into virtual threads. `environment`, opt-in, records the names of the environment variables and system properties application code reads directly, never their values; it advises `System.getProperty`, about 23–28 ns per read instead of 5–6 ns. `thread-activity`, opt-in, records the threads application code starts and the executors it creates per route, and those a request left running when it ended, never what a thread holds; it is distinct from `threads`. `thread-locals`, opt-in, reports the thread locals a request or a job left set on its pooled platform thread, found by scanning the thread's thread-local maps when its scope closes, named by the static field that holds them, never their values. `resources`, on by default, records the sockets, file streams, and channels a request or a job left open past the request, or never closed before the collector reclaimed them, among those `network` and `files` record, never contents. `threads`, `files`, `environment`, `thread-activity`, `thread-locals`, and `security-sinks` can also be switched on and off at run time from the Java Agent and Side Effects panels (`POST {api}/java-agent/sensors/{id}`), MCP (`enable_agent_sensor` / `disable_agent_sensor`), or CLI (`bootui agent sensor enable|disable <id>`): an approved runtime override, never written to a file, kept across DevTools restarts and Quarkus live reloads, forgotten when the JVM ends, and dropped once this property agrees with it. An empty list asks for none. `security-sinks`, opt-in and switchable at run time, records deserialization without an `ObjectInputFilter`, weak `MessageDigest` and `Cipher` algorithms, and the application's trust managers, known library trust-all trust managers, and default hostname verifiers and SSL socket factories, and checks with `bootui.agent.security-sinks.request-values` whether request input reaches SQL text, a command, a file path, or an outbound URL unchanged; request-value matching still requires this property, read at startup. Any other id fails the application's start, on Spring and Quarkus alike, while the BootUI agent is attached, with a message naming the accepted ids. `caught-exceptions`, opt-in, reports the exceptions application code catches and which of them are thrown again, with their handler and owner, never their message, to the runtime journal's `agent.caught-exceptions` source. |
| `bootui.agent.executors.skip-tasks` | `io.github.jdubois.bootui.engine.correlation.ManagedTasks`, `io.micrometer.context.`, `org.springframework.core.task.support.ContextPropagatingTaskDecorator`, `jdk.internal.`, `sun.`, `java.lang.ProcessHandleImpl`, `com.zaxxer.hikari.`, `com.github.benmanes.caffeine.` | Task class-name prefixes the executors sensor never propagates, because they already carry their context or belong to the JDK (its process reaper included), the connection pool, or the cache. Setting it replaces the defaults. |
| `bootui.agent.executors.skip-threads` | `vert.x-`, `bootui-` | Worker thread-name prefixes the executors sensor never propagates to. On Spring, Reactor's `parallel-`, `boundedElastic-`, and `single-` are added when Reactor's automatic context propagation is on (`spring.reactor.context-propagation=auto`), since it carries BootUI's context itself. Setting it replaces the defaults. |
| `bootui.agent.security-sinks.request-values` | `false` | With the `security-sinks` sensor, holds query, path, and Spring MVC form parameter values transiently in memory: at most 128 requests, at most 32 values of 4 to 256 characters each per request (from 1 character on a request tagged with `X-BootUI-Assessment-Id`). A Security sinks row names the parameter and redacted sink, never the value. Values are never persisted, logged, or displayed; they are removed when the response completes, after a 60-second sweep for a missed end, on a new claim/release, or when the sensor is switched off. Form values are read only for a Spring MVC handler that binds them as parameters; `X-BootUI-Assessment-Id`'s own value is never read. Read at startup: the runtime switch cannot enable matching by itself. Opt-in. |
| `bootui.agent.ring-capacity` | `65536` | The records the agent's transport ring holds before it drops new ones (64 bytes each), clamped to 1,024–4,194,304 and rounded up to a power of two. The first claim in a JVM sizes the ring, which then lasts for the JVM's life. |
| `bootui.agent.executors.max-handoff` | `5m` | The handoff window of a propagated task, counted from its start: a task belongs to the request that handed it over when it starts no later than this after the request ended (a later one is only counted in the request profile), its work recorded more than this after it started is not attributed, and a task running longer is published `capped`. |

### Code Inventory

The Code Inventory panel is view-only and needs the BootUI agent's `inventory` sensor. Once per run, off the request
path, BootUI scans the application's own class files in the claimed packages and hashes their methods; these keys bound
that scan. On Spring they are read when the context starts, on Quarkus at runtime.

| Property                              | Default  | Description |
| ------------------------------------- | -------- | ----------- |
| `bootui.code-inventory.max-classes`   | `20000`  | The most application classes the scan hashes. Past it the scan is partial and says so, and classes it did not reach are neither counted nor compared with the previous run. Use a positive integer: Spring rejects non-positive values; Quarkus currently normalizes them to the default. |
| `bootui.code-inventory.scan-timeout`  | `30s`    | The scan's deadline. Past it the scan is partial and says so. Use a positive duration: Spring rejects zero/negative values; Quarkus currently normalizes them to the default. |

### Code Paths

The Code Paths panel needs the BootUI agent's `code-paths` sensor (`bootui.agent.sensors`) and has no property of its
own: its route trees are bounded in code, at 2,000 nodes a route, 100,000 nodes and 500 routes a run, and its method
probes at 20 invocations, 60 seconds, and five probes at once; a smaller agent-evidence byte bound shrinks tree limits.
Method probes and baseline pin/clear controls are its actions:
`bootui.panels.code-paths.read-only=true`, or the global `bootui.read-only=true`, refuses starting and stopping probes
and pinning or clearing baselines in the browser/API, and starting probes or pinning/clearing baselines
(`pin_code_paths_baseline` / `clear_code_paths_baseline`) through MCP/CLI. Stopping a method probe has no MCP tool or CLI
command.
Disabling it with `bootui.panels.code-paths.enabled=false` also stops
`route-time-breakdown` from splitting the handler by method.

### Side Effects

The Side Effects panel is view-only, needs the BootUI agent's side-effect bridge and its sensors (`processes`,
`network`, `files`, `blocking`, and `resources` by default, `environment`, `thread-activity`, `thread-locals`, and
`security-sinks` opt-in, in `bootui.agent.sensors`), and has no property of its own. `bootui.panels.side-effects.enabled=false`
hides the panel and rejects its reads. Runtime switches shown inside this panel are actions of the Java Agent panel,
so `bootui.panels.java-agent.enabled` and `.read-only`, plus global read-only policy, govern them.

In this version every sensor in the panel ships: `processes`, `network`, `files`, `blocking`, `resources`, and the
opt-in `environment`, `thread-activity`, `thread-locals`, and `security-sinks` record. `resources` tracks sockets
through `network` and file streams through `files`, both on by default; `security-sinks` also needs
`bootui.agent.security-sinks.request-values=true` to hold the request values it matches. `blocking` is `not-applicable` on
Spring MVC until a WebClient's event loop is registered. A network target is a host string and port, never
resolved, without user information, with characters other than letters, digits, and `. _ - : [ ] / ~` as `?`, at most
128 characters, and at most 1,024 distinct ones a run; a looked-up name is the host name alone. A file row shows a path
pattern (`./` for the working directory, `$TMPDIR`, `~`, ids and digits collapsed), never contents; an environment row
shows a name, never a value. The process target is the sanitized command name only: for a process that started,
the file name of its executable after the last path separator; for a failed start, the first command element up to
whitespace or `=`, then after the last path separator; an element that opens with a quote, as Windows starts
`"C:\Tools\app.exe" --token x`, keeps only its quoted text, and nothing past a quote inside an element is kept. Only
letters, digits, `.`, `_`, `+`, and `-` are kept; other characters become `?`, and the result is at most 128
characters. Arguments and environment variables are never recorded.
While HTTP Exchanges is disabled, route-attributed rows merge under `(route hidden: HTTP Exchanges is disabled)` and do
not expose request ids. While Code Paths is disabled, rows lose their **inside** bean method and merge without it. Clear
recording and Free BootUI memory clear Side Effects rows through the agent evidence contract, and journal status counts
`sideEffectRows` and `sideEffectsWaiting` under **Agent evidence**.

### Spring DevTools

| Property                           | Default | Description                                                         |
| ---------------------------------- | ------- | ------------------------------------------------------------------- |
| `bootui.panels.devtools.enabled`   | `true`  | Show Spring Boot DevTools status when DevTools is on the classpath. |
| `bootui.panels.devtools.read-only` | `false` | Disable application restart actions.                                |

### Dev Services

| Property                               | Default | Description                                                                                     |
| -------------------------------------- | ------- | ----------------------------------------------------------------------------------------------- |
| `bootui.panels.dev-services.enabled`   | `true`  | Show Docker Compose snapshots, Testcontainers beans, and service connection metadata.           |
| `bootui.panels.dev-services.read-only` | `false` | Disable service restart actions. Bounded log reads remain available.                            |
| `bootui.dev-services.restart-enabled`  | `false` | Additional action gate for restarting bean-backed Testcontainers services. Disabled by default. |
| `bootui.dev-services.log-tail-bytes`   | `65536` | Maximum bytes returned by a single Dev Services log request.                                    |

### MCP server

**Unreleased change:** In the latest release, ordinary launches start MCP disabled. With `bootui.mcp.enabled`
unset, an active BootUI now starts MCP in local development:

- Spring MVC and WebFlux: an active `bootui.enabled-profiles` entry (`dev` or `local` by default) or DevTools.
  `bootui.enabled=ON` alone does not qualify.
- Quarkus: local JVM dev mode, not remote dev, test mode or the native console.

The [plain Java preview](#plain-java-preview) has no development profile and always defaults to MCP off.

MCP stays off by default with a production or disabled profile, `bootui.allow-non-localhost=true`, any trusted
proxy range, or `bootui.trust-container-gateway=AUTO` or `ON`. Native images do not start MCP automatically.
On Spring Boot and Quarkus, [`bootui run`](CLI.md#run-from-source) still requests local MCP. `--no-mcp` prevents both startup
and runtime enablement for that launch.

`POST <bootui.api-path>/mcp` uses the web UI's API access rules, masking and panel permissions. Local clients can
run permitted actions without a browser confirmation. Use `bootui.read-only=true` to block actions across interfaces.

| Property                       | Default   | Description                                                                                                                       |
| ------------------------------ | --------- | --------------------------------------------------------------------------------------------------------------------------------- |
| `bootui.mcp.enabled`           | Unset     | `ON` starts MCP enabled. `OFF` and `AUTO` start it disabled. The MCP Server panel can override the startup mode until restart. |
| `bootui.mcp.allowlist`         | Unset     | Limit MCP discovery and calls to exact tool names in one comma-separated string. See [example and scope](AI-AGENTS.md#limit-mcp-tools). |
| `bootui.mcp.max-results`       | `200`     | Maximum number of items returned by paginated read tools (config, beans, mappings, security logs, traces, HTTP exchanges) per call. |
| `bootui.mcp.max-payload-bytes` | `1048576` | Maximum size (in bytes) of an incoming JSON-RPC request body; larger requests are rejected before parsing. |
| `bootui.mcp.max-concurrent-calls` | `20`   | Maximum number of `tools/call` invocations the server executes concurrently; excess calls are refused with a rate-limited error. A progress stream holds its slot until its tool and its writer are both done. |
| `bootui.mcp.execution-timeout` | `30s`     | Maximum wall-clock duration of one tool invocation; timed-out calls are interrupted and return JSON-RPC `-32002` (`-31002` for MCP 2026-07-28 clients). It stays the absolute bound when a call streams progress. A scan that reports progress (`architecture_scan`, `vulnerabilities_scan`) stops at its next step and keeps its previous report. |
| `bootui.mcp.max-response-bytes` | `4194304` | Maximum UTF-8 JSON payload bytes of a response or progress event, excluding SSE framing; oversized responses use bounded JSON-RPC `-32003` (`-31003` for MCP 2026-07-28 clients), or bodyless HTTP `413` if even that fallback cannot fit. Oversized progress is dropped and counted as `progressDropped`. |

Omit `bootui.mcp.allowlist` to leave the catalog unfiltered by tool name.
Set it in application configuration or `BOOTUI_MCP_ALLOWLIST`, not in runtime overrides. Restart to change it.
Names are case-sensitive. Surrounding whitespace and duplicates are ignored. A higher-priority value replaces the
whole string. Empty values or entries, unknown names and wildcards prevent startup when BootUI is active, even
if MCP starts off. A known tool with no backing capability stays unavailable.

In YAML use a quoted string, for example `allowlist: "hibernate_scan,get_hibernate_report"` under `bootui.mcp`.
Do not use lists, maps or nulls. BootUI rejects indexed and nested keys, but some YAML loaders discard empty nodes
such as `allowlist:` or `allowlist: []` before validation. These can leave MCP unrestricted. Verify the list in
the MCP Server panel before granting access.

Before dispatching a request that needs a response, BootUI measures the response-too-large fallback with the original
correlation id in the selected protocol era. If it cannot fit, the transport refuses with HTTP `413` and an empty
body, before invoking a tool, acquiring a concurrency slot, or opening a stream. It never truncates or coerces the id,
substitutes `null` for a valid id, or raises the configured limit. This is BootUI's resource admission policy, not a
protocol-mandated HTTP status. Validation and parse errors are also byte-bounded, without changing which error is
selected first; legitimate notifications still answer bodyless `202`. Every budget refusal increments
`responseLimitRefusals` once.

Spring JSON replies and all SSE payloads use compact JSON; Quarkus JSON replies use its application's Jackson
configuration. Admission covers both possible representations when a client accepts SSE, because a call can still
answer with JSON. The budget counts the rendered JSON only, not HTTP headers, the SSE `data:` prefix, blank lines,
or heartbeat comments.

### Command-line endpoint

The command-line endpoint projects the shared tool registry onto plain REST, so a terminal or a CI
job can ask a running application one diagnostic question without an MCP client. `GET <bootui.api-path>/cli` (default
`GET /bootui/api/cli`) describes the tools this instance advertises, and `POST <bootui.api-path>/cli/tools/{name}`
invokes one, returning its payload directly with the outcome in the HTTP status (`403` panel disabled or read-only,
`404` unknown tool, `400` bad argument, `409` action already running, `429` at capacity, `504` timeout).

It is **on by default**, because it is a different spelling of data the panel endpoints already serve rather than a new
capability: every tool remains gated by its panel's enable/read-only settings, and the endpoint sits under
`bootui.api-path`, so the loopback, Host allow-list, cross-site-write, and `bootui.authentication.token` protections
apply unchanged. It does **not** require `bootui.mcp.enabled`, and its calls are counted separately so the MCP Server
panel keeps reporting only what agents did.

| Property                          | Default | Description                                                                                                            |
| --------------------------------- | ------- | ---------------------------------------------------------------------------------------------------------------------- |
| `bootui.cli.enabled`              | `true`  | Whether the command-line endpoint answers. When `false`, the catalog still reports itself as disabled and tool invocation returns `503`. |
| `bootui.cli.max-results`          | `200`   | Maximum number of items returned by paginated read tools per call, tracked separately from `bootui.mcp.max-results`.     |
| `bootui.cli.max-concurrent-calls` | `20`    | Maximum number of concurrent tool invocations; excess calls are refused with `429`.                                      |
| `bootui.cli.execution-timeout`    | `30s`   | Maximum wall-clock duration of one tool invocation; timed-out calls are interrupted and return `504`. A scan that reports progress stops at its next step and keeps its previous report. |
| `bootui.cli.instance-discovery.enabled` | `true` in dev, `false` in tests | Write an atomic `0600` local discovery lease file (`<instanceId>.json`) after the web server port is bound, and delete it on shutdown. |
| `bootui.cli.instances-dir`        | `~/.bootui/instances` | Directory where local instance discovery lease files are written (also overridable via `BOOTUI_HOME`). |
| `bootui.cli.instance-discovery.instances-dir` | Same as `bootui.cli.instances-dir` | Accepted fallback alias for the instances directory; used only when `bootui.cli.instances-dir` is unset. |



Make the whole application read-only:

```properties
bootui.read-only=true
```

Hide one panel entirely:

```properties
bootui.panels.devtools.enabled=false
```

Keep one panel visible but disable its actions:

```properties
bootui.panels.config.read-only=true
```

Require both an action gate and panel read-only state to allow an action:

```properties
bootui.panels.dev-services.read-only=false
bootui.dev-services.restart-enabled=true
```
