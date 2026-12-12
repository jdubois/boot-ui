# BootUI on Quarkus — design & strategy

::: tip Contributor document
This records how the Quarkus adapter was designed and built, for people working on BootUI itself. If you just want to
know what BootUI gives you on Quarkus, read [Framework support](./FRAMEWORK-SUPPORT.md) instead — and note that your
running console is always the authoritative answer for your own application.
:::

> **Status:** Implemented and shipping. What began as a design proposal is now the `bootui-quarkus` /
> `bootui-quarkus-deployment` extension described throughout this document — the large majority of the panel set is live
> on Quarkus today (see §5 for the authoritative per-panel status and [SPECIFICATION.md](SPECIFICATION.md) §1.1 for the
> honest maturity statement: the Spring Boot adapter is complete, the Quarkus adapter is still being built out). The rest
> of this document is kept as the design record the implementation follows; treat the phased plan in §9 as historical —
> Phases 0–2 have shipped and Phase 3's capture panels are also live (§5.3).


The shipped design record below describes the **Quarkus 3 JVM adapter**. The additive Quarkus 4 adapter preserves
its shared contract without depending on it; [§12](#quarkus-4) records the separate coordinates, migration,
JVM evidence, bounded local-native console, and Dev UI assessment. A passing JVM fixture does not establish native
support; only an executed native contract does.

## 1. Goal

Run the **same BootUI developer console — same Vue UI, same REST contract, same DTOs — on a Quarkus dev application**,
sharing as much code as possible with the Spring Boot implementation. Each framework contributes only a thin adapter
layer; the bulk of BootUI's logic lives in framework-neutral shared modules.

Concretely:

1. **One UI artifact.** `bootui-ui` (the Vue 3 SPA) is built once and served unchanged by both backends.
2. **One data contract.** The immutable `record` DTOs in `bootui-engine`'s core package are the contract; both backends
   emit identical JSON at the configured API path (`/bootui/api/**` by default).
3. **One engine.** Advisor rule engines, scanners, the OSV scanner, the OTLP/telemetry store, JVM/MXBean readers, the
   dependency catalog, secret masking, scoring, and the MCP server live in the shared, Spring-free engine module.
4. **Thin per-framework adapters.** Spring and Quarkus each provide: a web binding (Spring MVC controllers vs JAX-RS /
   Vert.x routes), implementations of a small portability SPI, a safety-filter binding, and an activation hook.

### Non-goals

- **Native-image BootUI on Quarkus 3.** Dev mode is JVM mode and Quarkus 3 native binaries exclude the console.
  The Quarkus 4 adapter adds only an opt-in local diagnostic native console with a
  bounded panel set (§12).
- **Integrating into Quarkus's built-in Dev UI** (`/q/dev`). BootUI keeps its own standalone console (`/bootui/` by
  default). Quarkus Dev UI uses build-time Lit web components; reusing our Vue UI is what keeps the UI shared.
- **100% panel parity.** A curated subset ships on Quarkus (§5). Spring-only panels are dropped or replaced.
- **Spring Boot 3.x compatibility or a dedicated Gradle plugin.** The extension remains consumable as an ordinary
  dependency from either Maven or Gradle.

## 2. Why this is feasible — evidence from the current codebase

The repository already separates "what the data means" (framework-neutral) from "where the data comes from"
(Spring-specific). Measured against the current tree:

| Observation                                       | Evidence                                                                                                                                                                                                |
| ------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| The DTO layer has **zero** Spring coupling        | The JDK-only core package (`io.github.jdubois.bootui.core`) lives inside `bootui-engine`; `CoreBoundaryArchitectureTests` forbids every external dependency, including Spring                                                                                |
| The UI is already framework-agnostic              | `bootui-ui` uses only relative `fetch('api/…')` calls; no framework knowledge                                                                                                                           |
| The UI already gates panels on backend capability | `App.vue` fetches `/bootui/api/panels`, builds a `panelLookup`, and renders unavailable panels into a separate group                                                                                    |
| The advisor **engines** are framework-neutral    | `bootui-engine` advisor packages contain no Spring imports; framework collection and base-package discovery live in the adapters                                                                        |
| Hibernate analysis uses neutral observations      | `JpaMetamodelReader` is the engine's sole optional Jakarta Persistence reader; `HibernateScanner` consumes the neutral model and adapter observations, not Hibernate ORM types                                                                                       |
| Safety decision logic is already Spring-free      | `CidrRange` and `ContainerGatewayDetector` carry no Spring dependency; only `LocalhostOnlyFilter` / `PanelAccessFilter` bind to `jakarta.servlet`                                                       |
| Several data sources are framework-neutral today  | OSV scanner, OTLP receiver + `TelemetryStore`, `DependencyCatalog` (reads the CycloneDX SBOM + `META-INF/maven/*/pom.properties` + `java.class.path`), JVM MXBean readers |

The coupling that remains is concentrated in: the web layer (`@RestController`), the Actuator/`ApplicationContext`/
`Environment` data readers, the servlet safety filters, and the `EnvironmentPostProcessor`-based config plumbing. That is
exactly the surface the SPI seam abstracts.

## 3. Current module topology

Current modules and their roles:

```
SHARED (framework-neutral, built once, reused by both backends)
  bootui-engine                  DTO records, SecretMasker, BootUiInfo (the JDK-only core package), and the
                                 framework-neutral services, advisors, and io.github.jdubois.bootui.spi ports
  bootui-conformance             Shared HTTP contract suite and golden panel manifests
  bootui-ui                      Vue 3 SPA, built once
  bootui-cli                     CLI and dependency-free client; runnable all classifier
  bootui-agent-bridge            JDK-only bootstrap contract, shaded into the agent and never published separately
  bootui-agent                   Optional development-time -javaagent jar
  bootui-coverage                Non-published coverage aggregate (coverage profile only)

SPRING ADAPTER
  bootui-spring-boot-starter         Shared Spring MVC/WebFlux auto-configuration, endpoints, SPI implementations,
                                     and safety; the one drop-in Spring starter for both stacks
  bootui-spring-sample-app           Spring MVC demo/integration app + Playwright e2e
  bootui-spring-webflux-sample-app   Spring WebFlux demo/conformance app

QUARKUS 3 ADAPTER
  bootui-quarkus-parent              Quarkus 3 platform BOM and plugin management
  bootui-quarkus                     Runtime JAX-RS/Vert.x resources, SPI implementations, and safety filters
  bootui-quarkus-deployment          Build-time wiring, capability gates, and production-dark activation
  bootui-quarkus-integration-tests   Docker-free @QuarkusTest conformance and smoke tests
  bootui-quarkus-sample-app          Demo/integration app

QUARKUS 4 ADAPTER
  bootui-quarkus-4-parent            Independent Quarkus 4 BOM/plugin management, Java 21 target
  bootui-quarkus-4                   Runtime bindings in io.github.jdubois.bootui.quarkus4
  bootui-quarkus-4-deployment        Matching build-time wiring and capability gates
  bootui-quarkus-4-integration-tests Capability-specific, non-published fixtures
  bootui-quarkus-4-sample-app        Non-published app; shares the existing Quarkus e2e workspace
```

Dependency direction is one-way: inside `bootui-engine`, the engine and SPI packages depend on the JDK-only
`io.github.jdubois.bootui.core` package, never the reverse; both adapters depend on the shared modules;
the shared runtime modules never depend on Spring, Quarkus, servlet, JAX-RS, Vert.x, or either framework's JSON library.
`bootui-conformance` is test support, not a runtime distribution: it uses Jackson 2 to inspect HTTP JSON, without a
host-framework dependency. The neutral SPI remains the `io.github.jdubois.bootui.spi` package inside `bootui-engine`.

```
bootui-engine: core package ◄── engine and SPI packages ◄── Spring and Quarkus adapters
                    ▲                                              │
                    └──────────────────────────────────────────────┘

bootui-ui           built once and packaged for each adapter
bootui-conformance  exercises the same HTTP contract against each adapter
```

### How the web layer stays mostly shared

Spring MVC/WebFlux and JAX-RS annotations are incompatible, so their adapter-specific bindings cannot be one class. The
fix is to keep bindings **thin** and push all logic into shared `bootui-engine` services:

```
Spring:   @RestController BeansController ─┐
                                           ├─► (shared) service in bootui-engine ─► DTO from its core package
Quarkus:  @Path JAX-RS resource ───────────┘         (calls an SPI provider for raw data)
```

BootUI controllers follow this direction (e.g. `ArchitectureController` → `ArchitectureScanner`,
`VulnerabilitiesController` → `DependencyProvider`/`OsvVulnerabilityScanner`). Collection and policy live in the engine;
the adapter binds framework requests and observations, including streaming and exception mapping where needed.

## 4. The portability SPI (the `io.github.jdubois.bootui.spi` package in `bootui-engine`)

These are current ports from `bootui-engine/src/main/java/io/github/jdubois/bootui/spi`, not proposed interface names.
They carry neutral observations rather than framework, transport, or JSON types.

| SPI interface                  | Purpose                                                              | Spring implementation                                       | Quarkus implementation                       |
| ------------------------------ | -------------------------------------------------------------------- | ----------------------------------------------------------- | -------------------------------------------- |
| `ConfigProvider`               | Maskable property entries, sources and profile metadata              | `SpringConfigProvider` over `ConfigurableEnvironment`       | `QuarkusConfigProvider` over SmallRye Config |
| `BeanProvider`                 | Bean inventory and dependency edges                                 | `SpringBeanProvider` over Actuator                         | `QuarkusBeanProvider` over Arc plus captured injection edges |
| `BasePackageProvider`          | Application base packages for advisors                               | `AutoConfigurationPackages`                                 | Jandex index / configured root               |
| `HealthProvider`               | Health components & status                                           | Actuator `HealthEndpoint`                                   | SmallRye Health                              |
| `LoggerProvider`               | List / get / set log levels                                          | Actuator `LoggersEndpoint`                                  | JBoss LogManager                             |
| `MappingProvider`              | HTTP route inventory                                                 | Actuator `MappingsEndpoint`                                 | `QuarkusMappingProvider` over captured Jandex declarations |
| `ScheduledTaskProvider`        | Scheduled jobs                                                       | `ScheduledTaskHolder`                                       | quarkus-scheduler `Scheduler`                |
| `HibernateStatisticsProvider`  | Neutral Hibernate statistics snapshots and explicit runtime enable   | `SpringHibernateStatisticsProvider`                       | `QuarkusHibernateStatisticsProvider` |
| `FlywayProvider`, `LiquibaseProvider` | Neutral migration snapshots and explicit actions               | `SpringFlywayProvider`, `SpringLiquibaseProvider`           | `QuarkusFlywayProvider`, `QuarkusLiquibaseProvider` |
| `ConnectionPoolProvider`       | Connection-pool configuration and stats                              | `SpringConnectionPoolProvider` (HikariCP)                  | `QuarkusAgroalConnectionPoolProvider` |
| `DatabaseAdvisorDataSourceProvider` | Named JDBC datasource discovery                                | `SpringDatabaseAdvisorDataSourceProvider`                 | `QuarkusDatabaseAdvisorDataSourceProvider` |
| `CacheProvider`                | Cache managers, tiers & native stats                                 | Spring `CacheManager`                                       | quarkus-cache (Caffeine, no stats API)       |
| `ErrorContractProvider`        | Declared exception-handler contract                                  | `SpringErrorContractProvider`                              | `QuarkusErrorContractProvider` over build-time capture |
| `FaultTolerancePolicyProvider` | Policy declarations and observable runtime state                    | Resilience4j and Spring Retry providers                    | `QuarkusFaultTolerancePolicyProvider` |
| `WebSocketMetadataProvider`, `WebSocketSessionProvider` | Endpoint topology and available session metadata | Servlet/reactive bindings, with reactive session tracking unavailable | Quarkus WebSockets Next providers |
| `ExposurePolicy`, `McpPanelPolicy` | Live value-exposure and tool/panel access policy                 | Spring bindings                                            | Quarkus bindings |

Other seams are explicit suppliers or shared engine buffers, not phantom SPI interfaces: Micrometer uses a
`Supplier<MeterRegistry>`, Hibernate entity discovery supplies neutral models, and HTTP, security, SQL, messaging and
log capture feed the engine's journal/recorders. `LocalhostGuard` consumes neutral request/config records from servlet,
reactive, or Vert.x filters; the framework adapters own those bindings.

The framework-neutral safety **decision** (loopback check, `Host`/allowed-hosts validation, `Origin`/`Sec-Fetch-Site`
CSRF defense) is extracted into a shared `LocalhostGuard` in `bootui-engine`, reusing the existing `CidrRange` /
`ContainerGatewayDetector` logic. Each framework only supplies request metadata and writes the deny response.

Per-panel **access** rules (`bootui.panels.<id>.enabled` / `.read-only`, plus the global `bootui.read-only`) are a
separate, sibling mechanism — implemented on Spring as `PanelAccessFilter` and, at full behavioral parity (same config
keys, same canonical JSON 403 body), on Quarkus as `QuarkusPanelAccessFilter`. Both bind to the same shared
`BootUiPanels` registry to resolve a request path to a panel id and its `actionCapable()` flag. Both run as a second
filter *after* the loopback/Host/CSRF guard: `QuarkusPanelAccessFilter` is registered at a lower Vert.x filter priority
than `BootUiQuarkusSafetyFilter`, so a request failing both checks is rejected by the safety guard, not the panel-access
filter.

## 5. The Quarkus panel set

The console keeps a single `routes.js`. For every route, the backend's `/bootui/api/panels` manifest returns a
`PanelDto`: `available` reports whether the adapter can currently serve the panel, and `unavailableReason` explains why
when it cannot. The separate `enabled`, `readOnly`, and `readOnlyReason` fields describe operator policy. `App.vue` uses
those fields so the same UI build renders the correct sidebar and status on each backend.

> **Implementation status (current).** The Quarkus adapter now lights up the large majority of the panel set — all of
> §5.1 and §5.2 below, plus the advisors (Architecture, the Quarkus application advisor replacing Spring, Hibernate,
> Pentesting, a Quarkus-native Security advisor, REST API, Memory) and the §5.3 capture panels (HTTP Exchanges, Live
> Activity, Log Tail, SQL Trace, REST Client, Exceptions, Security Logs, Email, Kafka, RabbitMQ).
> **Action-capable panels behave identically to Spring**, behind the shared `LocalhostGuard` write floor: Heap Dump
> (capture/analyze/delete/download), Live Memory (free BootUI memory; low-footprint mode through browser, MCP, CLI), Threads (download, bounded capture/analysis, finite observation/cancel, clear/export), the advisor scans, Loggers (set level), HTTP Probe, Cache
> (clear), Flyway (migrate/clean), Liquibase (update), Traces (clear), Email (clear), Kafka (clear), RabbitMQ (clear),
> REST Client Reactive (clear + recording toggle), and the MCP Server toggle. Nine panels — **GraalVM**, **CRaC**,
> **Conditions**, **Startup Timeline**, **HTTP Sessions**, **Spring Data**, **Spring Security**, **Spring DevTools**, and
> **Transactions** — are
> intentionally unavailable with a panel-specific not-applicable reason (§5.5). **JMS** is the sole panel that is not yet
> available on Quarkus (§5.6). The per-panel `**Implemented**` markers below and `docs/features/` carry the authoritative,
> current per-platform detail.
>
> Expensive advisor actions also share Spring's per-scanner single-flight contract: overlapping Architecture,
> Quarkus-application, Hibernate, Memory, Security, Pentesting, REST API, and Dependencies/OSV scans fail fast with
> the canonical JSON `409` response, while Heap Dump capture/analyze/delete share one mutation-domain admission. MCP
> returns the same busy message in-band, and passive reads continue serving the last completed report.

**MySQL is implemented** through the same shared engine/report as MVC and WebFlux, using default or named **JDBC**
datasources. Oracle MySQL 8.4 LTS and 9.7 LTS are the tested server lines; the Quarkus live fixture runs on 8.4.6 and
9.7.2 with Connector/J 9.7.0 and Agroal 3.2.1, including custom-mount REST/MCP/CLI contracts and physical connection eviction.
The manifest requires Agroal/JDBC capability, classloading-safe Connector/J presence, and an active JDBC MySQL
declaration (`db-kind=mysql` or a recognized JDBC URL, including supported wrapping/routing forms), without resolving
a datasource bean. Unknown, MariaDB Connector/J (`db-kind=mariadb`), and reactive-only declarations are unavailable;
`quarkus-reactive-mysql-client` alone is insufficient. A MariaDB server behind `db-kind=mysql` is read on a
best-effort basis through the shared engine and labelled unsupported, exactly as on MVC and WebFlux.

The thin resource returns the sanitized cache for `GET <api-path>/mysql` and performs the explicit
`POST <api-path>/mysql/read` as blocking work off the event loop. REST, MCP (`get_mysql_report` / `mysql_read`), and
CLI (`bootui db mysql report` / `read`) share collection, cache, bounds, and policy. Discovery and cached reads
perform no SQL. The seven static `bootui.mysql.*` caps are read from MicroProfile Config with the same positive-integer
validation and restart semantics as Spring.

Missing JDBC capability/datasource means **unavailable**, not a startup classloading error or a permanently
not-applicable panel. In `LaunchMode.NORMAL`, neither its data-bearing resource nor CDI service is wired.
Positive MySQL HTTP/conformance coverage runs in the existing datasource integration module's opt-in `mysql-live`
profile; default H2/Docker-free coverage remains independent.
The Docker-required selector is `BootUiQuarkusMySqlLiveTest`, isolated under `src/mysql-live/java`.
See [MySQL](features/database.md#mysql) for partial evidence, permissions, and execution bounds.

**Unreleased:** Added after the latest release, **Oracle is implemented** through the shared pack-free
`OracleInsightService` over default or named **JDBC** datasources (`db-kind=oracle` or a recognized Oracle JDBC URL
with `quarkus-jdbc-oracle` and Agroal on the JVM; reported not yet supported in the local Quarkus native console).
`GET <api-path>/oracle` returns the sanitized cache without SQL, `POST <api-path>/oracle/read` runs on the blocking
worker, and the eight static `bootui.oracle.*` caps follow the same positive-integer validation as Spring. Positive
HTTP/MCP/CLI coverage runs in `BootUiQuarkusOraclePanelLiveTest` under `-Poracle-live` (`src/oracle-live/java`). See
[Oracle](features/database.md#oracle).

### 5.1 Ported as-is — framework-agnostic or same library (24)

Logic lives entirely in `bootui-engine`; the Quarkus adapter adds at most a trivial supplier.

| Panel                                                 | Notes                                                                             |
| ----------------------------------------------------- | --------------------------------------------------------------------------------- |
| `Memory`, `Live Memory`, `JVM Tuning`, `Heap Dump`, `Threads` | Pure JVM MXBeans (31-rule Memory advisor; see [MEMORY-CHECKS.md](MEMORY-CHECKS.md)) |
| `Metrics`                                             | Micrometer — same API                                                             |
| `Hibernate` advisor                                   | Same 78-rule registry/report contract; unit-specific native observations and explicit incomplete scans; Spring Data query rules are inapplicable without verified JPA repository metadata |
| `Hibernate Statistics`                                | Standalone Database-section panel over `org.hibernate.stat.Statistics`, gated on the same Hibernate ORM capability as the advisor; its runtime-enable action has the same read-only and cross-site-write protection as Spring |
| `Hypersistence Optimizer`                             | Quarkus 3 dev/test wiring passively discovers already-created `@Singleton` and `@ApplicationScoped` instances (at startup, then on reads at most every two seconds) and projects safe retained findings (database server, Driver, and pool findings to the Database panel, the rest to Hibernate) and runtime callbacks; `bootui.hypersistence-optimizer.enabled=false` turns it off. Retained findings verified with Optimizer 2.15.1 on Quarkus 3.40.2 (JVM dev mode); the Optimizer raises no runtime events because released Quarkus builds its own `SessionFactory`, so Live Activity has no Optimizer rows. Quarkus 4/ORM 8 is unavailable |
| `Database` advisor                                    | Shared rule engine over application JDBC datasources discovered by `QuarkusDatabaseAdvisorDataSourceProvider`, with reflected Agroal names and positional fallback (see the appendix). See [DATABASE-ADVISOR-CHECKS.md](DATABASE-ADVISOR-CHECKS.md) |
| `PostgreSQL`                                          | Read-only runtime view of the application's own PostgreSQL database (live `pg_stat_activity` sessions plus the `pg_stat_*`/`pg_catalog` statistics tables) via the shared `PostgresInsightService`; the Quarkus adapter adds only the same `DataSource` discovery supplier the Database advisor uses. Available only when a PostgreSQL datasource is configured (an Agroal datasource plus a `postgresql` `db-kind` or a PostgreSQL JDBC URL, read from configuration without opening a connection); any other database reports SKIPPED/empty if reached. The read is user-triggered (`POST /bootui/api/postgresql/read`), single-flighted, row- and wall-clock-bounded, and never runs on page load |
| `MySQL`                                              | Shared JDBC operational engine and sanitized cache; default/named MySQL datasource required. Explicit blocking read only, no SQL during discovery or cached GET. See [MySQL](features/database.md#mysql). |
| `Oracle`                                             | (**Unreleased**) Shared pack-free JDBC operational engine and sanitized cache; default/named Oracle 19c+ datasource required (`quarkus-jdbc-oracle`). Explicit blocking read only, no SQL during discovery or cached GET. See [Oracle](features/database.md#oracle). |
| `Dependencies`                                        | Build-time dependency model and local JAR/POM licence evidence + explicit OSV lookup (retains `vulnerabilities` API/CLI identifiers) |
| `HTTP Probe`                                          | Local HTTP probing                                                                |
| `AI Framework`                                        | —                                                                                 |
| `Traces`                                              | OTLP — a standard; Quarkus/LangChain4j export it                                  |
| `Runtime Insights`                                    | The shared `RuntimeInsightsService` over the runtime journal; available while the journal is enabled. Quarkus records no transactions, so `split-transaction-writes`, `transaction-across-remote-call`, and `readonly-candidate-transaction` report themselves not applicable, `connection-reacquisition` keeps its count but omits its call sites, `unbatched-write-loop` counts only executed JDBC writes, per request, and never Hibernate's prepared ones, and lazy loads after the handler surface as `LazyInitializationException` in `exception-hotspots`. Hibernate SQL is recorded on preparation: `anonymous-data-reach` labels those targets as unverified rather than proving a write, `paged-without-order` leaves them out and counts them in its reason, and zero-duration DML does not produce observed model edges; timed JDBC writes remain judgeable. Without a JDBC (Agroal) data source, as with Hibernate Reactive or a reactive SQL client, the checks that read SQL report `UNAVAILABLE`, since BootUI records only JDBC statements. A request that reached no Quarkus REST resource method, such as a `/q/` endpoint, a Vert.x route, or a static resource, is not split into phases by `route-time-breakdown`. With the BootUI agent attached in dev or test mode, `work-after-response` applies as on Spring. Quarkus records which observers ran for an application event but not who published it, so the runtime model draws no `PUBLISHES` edge and a change impact that reaches code only through an event says so in its limitations. A panel this application cannot serve, such as Security Logs without `quarkus.security.events.enabled`, is reported as unavailable with that reason rather than as disabled |
| `Code Inventory`                                      | The shared `CodeInventoryService`: the BootUI agent's inventory sensor, the scan of the application's class files (Quarkus dev mode's `target/classes` through the application class loader), and the run history kept across live reloads. Detector-gated: available while the agent's inventory sensor records this start, in dev and test mode only; otherwise unavailable with the Java Agent panel's reason. Declared dependencies come from the build-time application model (`QuarkusDependencyProvider`) |
| `Code Paths`                                          | The shared `CodePathsService`: route trees from the BootUI agent's code-paths sensor, baseline comparison (**Unreleased** after the latest release), and method probes, refused by `bootui.panels.code-paths.read-only`. Detector-gated: available while the sensor records this start, in dev and test mode only; otherwise unavailable with the Java Agent panel's reason. A resource method on a worker that returns a plain value is timed as executed; one on the event loop, one returning `Uni`, `Multi`, `CompletionStage`, or a publisher, and one Quarkus cannot identify are marked assembly only and kept out of `route-time-breakdown`'s handler split. A blocking method's tree starts at its first bean call on the worker. The REST client stamps a call where its request filter runs, on the thread that issues it; Beans at runtime reads ArC's beans and their injection points |
| `Side Effects`                                        | The shared `SideEffectsService`, view-only and detector-gated while the agent is armed with Side Effects support in dev/test. All nine sensors ship: `processes`, `network`, `blocking`, `files`, and `resources` by default; `environment`, `thread-activity`, `thread-locals`, and `security-sinks` opt-in. Vert.x event loops are registered from their first request; response-body end drives thread/resource end checks. Thread-local scans cover blocking resource workers, managed executor tasks, and scheduled runs, never event loops. Security-sinks JDK checks record as on Spring; separate startup opt-in `bootui.agent.security-sinks.request-values=true` holds decoded query, matched path parameters, safe custom headers, and bound JAX-RS body fields until response end to check SQL text, commands, file paths, expressions, templates, JNDI, and REST client URLs. Form values are not held; **Unreleased:** the `X-BootUI-Assessment-Id` header is honored on Quarkus 3 and Quarkus 4 as on Spring. Runtime sensor controls use the Java Agent panel's policy, not a Side Effects read-only switch |
| `Pentesting`                                          | Shared 70-check engine (see below)                                                |
| `MCP Server`                                          | **Implemented** — full JSON-RPC bridge (see below)                                |
| `Command Line`                                        | Shared `CliService`; the Quarkus resource only routes                             |
| `Dev Services`                                        | **Implemented** — Quarkus-native concept (see below)                             |

Code Inventory retains a configuration
asymmetry: Quarkus passes its limits through shared `CodeInventorySettings`, which normalizes nonpositive
class/timeout limits to defaults, while Spring's property setters reject them. These differences do not change the
sanitized report contract.

Pentesting uses the shared 70-check engine and report contract. Its thin Quarkus collector supplies only the live port
and `quarkus.http.root-path`: Quarkus CORS, OIDC, management, and HTTP/TLS configuration is reviewed by the Security
panel's `QS-*` rules rather than duplicated as `PT-*` findings, while the synthetic preflight still exercises the global
Vert.x CORS filter. Local HTTP does not assess proxy-edge HTTPS. Spring endpoint/security metadata is explicitly
unavailable; A01 is therefore `NOT_APPLICABLE`, A07 is a `HANDOFF` to the Security panel, and no-finding mixed categories
use Quarkus-specific `INFO` wording rather than a false pass. The
explicit scan sends bounded GET and OPTIONS requests directly to `127.0.0.1` across the synthetic missing-resource
path and up to 7 mapped route prefixes, with no redirect, proxy, or external
host access. Quarkus also exposes the Glass-Box attack-surface map, Vert.x simulated local test users
(`QuarkusPentestPersonaFilter`), and active canary/differential sink probing by default in dev/test (disable with
`bootui.pentesting.active=OFF`), with `READ_ONLY` probes enabled by default and `DISPOSABLE_ENV` requiring an ephemeral
`jdbc:h2:mem:` / `jdbc:tc:` datasource or `bootui.pentesting.disposable-attested=true`. See
[PENTEST-CHECKS.md](PENTEST-CHECKS.md) for the exact evidence limits and mappings.

::: details MCP Server and Dev Services wiring

**MCP Server** is a full JSON-RPC bridge. The shared engine `McpDispatcher` owns method routing/gating/tool lookup, and
a thin Jackson-2 `QuarkusMcpEnvelope` codec + `QuarkusMcpTools` catalog + working enable toggle sit behind the
`LocalhostGuard` write floor. It is dual-era (MCP 2026-07-28 and 2025-06-18) like the Spring stacks: a modern progress
call answers on a request-scoped `text/event-stream` from the same `@POST`, written through a JAX-RS `StreamingOutput`,
and the Vert.x routing context's end handler cancels the call as soon as the client closes the stream. JVM-mode
integration is covered end to end; native-image availability follows each backing
panel and is not claimed beyond the native-image tests that exercise that capability.

**Command-line endpoint** (`/bootui/api/cli`) is served at full parity with Spring MVC and Spring WebFlux: a CDI
producer builds the shared engine `CliService` over the same `QuarkusMcpTools` registry and `QuarkusMcpPanelPolicy`, and
a thin JAX-RS resource maps the outcome onto HTTP status codes. It is enabled by default (`bootui.cli.enabled`), needs
no MCP toggle, and is pinned to the Spring stacks by the shared CLI conformance suite. Before runtime availability
filtering, the registries declare 129 tools on Spring MVC, 128 on WebFlux, and 114 on Quarkus. Quarkus includes
`enable_agent_sensor` and `disable_agent_sensor`
(`bootui agent sensor enable|disable <id>`). These bounded actions require user approval and use the Java Agent panel's
enabled/read-only policy and the same engine switch as REST. A running application advertises only those tools whose
backing panel is available, so the catalog a client reads at runtime is authoritative.

**Dev Services** is a Quarkus-native concept: a build-time `DevServicesResultBuildItem` snapshot captured by a static-init
recorder, with masked config and logs/restart unavailable. The panel is available only when that snapshot holds at least
one service. The snapshot is deliberately not a CDI bean: feeding Dev Services results into the bean container creates
a build-step cycle with CDI-backed log handlers such as OpenTelemetry logs, because Dev Services start after logging
setup. Service `type` is classified via the shared `DevServiceTypeInference` engine helper, matching Spring's
classification.

:::

### 5.2 Ported by swapping the data source (13)

Same DTO and UX; the Quarkus adapter implements the relevant SPI against a Quarkus API.

| Panel                 | Quarkus source                                                                                             |
| --------------------- | ---------------------------------------------------------------------------------------------------------- |
| `Health`              | → SmallRye Health                                                                                          |
| `Configuration`       | **Implemented** — → SmallRye Config; read path enumerates/masks/pages the effective config. Read-only on Quarkus because the runtime-override write path is Spring-bootstrap-specific |
| `Profile Diff`        | **Implemented** — → SmallRye Config; groups active `%profile.`-prefixed keys                              |
| `Loggers`             | → JBoss LogManager                                                                                         |
| `Mappings`            | **Implemented** — → the application's JAX-RS resources scanned from the build-time Jandex index by a `registerMappings` build step + `@Recorder` into a synthetic bean; same paged `MappingProvider` DTO as Spring's Actuator read, BootUI's own routes filtered out at build time |
| `Flyway`              | → `quarkus-flyway`                                                                                         |
| `Liquibase`           | **Implemented** — → `quarkus-liquibase`; discovered via `LiquibaseFactoryUtil.getActiveLiquibaseFactories()`, the shared `RanChangeSet` history read + `update` action behind the same DTO contract |
| `Scheduled Tasks`     | → `quarkus-scheduler`                                                                                      |
| `Fault Tolerance`     | **Implemented** — → SmallRye Fault Tolerance (Jandex-scanned declarations, MicroProfile config overrides, live named-breaker state). See details below |
| `Architecture` advisor | Shared ArchUnit registry; generic rules run unchanged, Spring-only annotation rules no-op, and Jakarta-based/platform-sensitive rules use Quarkus semantics |
| `Beans`               | **Implemented** — → Arc/CDI `BeanManager.getBeans(...)`, with resolved injection edges captured after Arc build-time validation and overlaid on the retained runtime inventory; defining resources and Spring Conditions evidence remain unavailable |
| `Scorecard`           | Panel available; the scoring dashboard aggregates the advisor endpoints client-side, and `GET /bootui/api/overview` reports the Quarkus version + shell chrome |
| `Java Agent`          | **Implemented** — shared status service; Quarkus claims from a `STATIC_INIT` recorder in dev/test with build-time `bootui.agent.sensors` and `bootui.agent.executors.*`, and the application's bean-defining and `@Path` classes for Code Paths. It refines propagation on startup and disarms on shutdown; production never claims it. Vert.x threads (`vert.x-`) are skipped because Quarkus carries their context itself. Runtime actions switch `threads`, `files`, `environment`, `thread-activity`, `thread-locals` and `security-sinks`, refused by Java Agent/global read-only policy. `files` is on by default; the other switchable sensors are opt-in. Switches survive live reload, but `bootui.agent.sensors` itself is build-time |

::: details Fault Tolerance fidelity

`@CircuitBreaker`, `@Retry`, `@Timeout`, `@Bulkhead`, `@RateLimit`, and `@Fallback` declarations are scanned from the
build-time Jandex index by a `registerFaultTolerancePolicies` build step + `@Recorder` into a synthetic bean, then
mapped onto the same `FaultTolerancePolicyProvider` SPI and DTO contract Spring's Resilience4j/Spring Retry providers
use.

MicroProfile Fault Tolerance configuration overrides (`<class>/<method>/<annotation>/<member>` and its two broader
forms) are resolved at runtime through SmallRye Config and reported with `CONFIGURED` provenance. This includes the
`.../<annotation>/enabled` switches and `MP_Fault_Tolerance_NonFallback_Enabled`: a policy the application turned off
through configuration is listed with a leading `enabled` = `false` setting instead of being silently shown as if it
still applied. Live circuit-breaker state and state-transition events come from `CircuitBreakerMaintenance`, which
SmallRye only exposes for breakers carrying `@CircuitBreakerName`; anonymous breakers honestly report `UNKNOWN`.

**Honest fidelity gaps:** SmallRye publishes no per-call event stream, so retries, rejections, and timeouts are not
individually captured on Quarkus (only breaker state transitions are). It also exposes no per-policy call counters
through a public API, so the metrics block is reported absent rather than invented. The whole integration is
capability-gated on `Capability.SMALLRYE_FAULT_TOLERANCE`, with `SmallRyeCircuitBreakerStates` — the only class
importing the fault-tolerance API — R2-excluded from Arc when the extension is absent.

:::

### 5.3 Kept, with a rebuilt capture layer or reduced fidelity (13)

The DTO and UI are reused; the Quarkus adapter rebuilds the capture/source on the reactive stack.

| Panel                 | Quarkus source / limitation                                                                                                                    |
| --------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------- |
| `REST API` advisor    | **Implemented** — conventions (status codes, versioning, pagination) shared; the engine models JAX-RS `@Path` resources and standards-defined custom `@HttpMethod` annotations alongside Spring MVC, and irreducibly-Spring rules (ProblemDetail, ResponseEntity codes, Spring path-variable/method-union/Page serialization rules) SKIP honestly on JAX-RS. The handler model unwraps SmallRye Mutiny `Uni`/`Multi` and RESTEasy Reactive's typed `RestResponse<T>` so body-shape rules (entity leakage, untyped bodies, pagination, etc.) see the real payload type on idiomatic reactive Quarkus code, the same as Spring's `Mono`/`Flux`. Quarkus REST's `@ResponseStatus(int)` and repeatable `@ResponseHeader` are read like Spring's `@ResponseStatus`, so a declared `201` is not mistaken for a default `200`, and a declared `Retry-After` header satisfies the matching review prompt; both are ignored, as Quarkus ignores them, on methods returning `Response`/`RestResponse`. Both the classic `@Provider ExceptionMapper<X>` and RESTEasy Reactive's `@ServerExceptionMapper` are modeled as full exception handlers (not just a boolean), so the exception-quality rules evaluate JAX-RS error handling instead of vacuously passing. The `RAPI-DOC-*` documentation rules are retired across all stacks because OpenAPI generators derive operations and grouping without explicit annotations. The separate API exposure inventory joins **build-time JAX-RS declarations**, already-materialized SmallRye OpenAPI documents, and supported permission/annotation metadata only during a scan; it is partial and does not claim a complete live route table. The panel's **declared error contract** is captured at **build time** from the Jandex index by the `registerErrorContract` build step, because Quarkus exposes no reliable runtime enumeration of resolved mappers and only the index carries the `ExceptionMapper<X>` generic signature. Only `@Provider`-annotated `ExceptionMapper` implementations are reported, because an unregistered implementation never participates in exception resolution; they are application-wide and ranked by `@Priority`, while resource-local `@ServerExceptionMapper` methods are resource-scoped (ranked by that annotation's own `priority` attribute, which is the only ordering signal Quarkus reads there) and so outrank global mappers exactly as Spring's controller-local `@ExceptionHandler` outranks a `@ControllerAdvice`. The mapped exception type is resolved through the superclass chain, so a mapper extending an abstract base still reports the exception it handles. `Response`/`RestResponse` returns are reported honestly as runtime-built statuses, and `Uni`/`CompletionStage` returns are unwrapped before the body is classified. The capture is skipped in `NORMAL` launch mode, so the provider reports the backend explicitly unavailable rather than empty |
| `Connection Pools`    | **Implemented** (**Unreleased change:** titled `Database Connection Pools` in the latest release) — reads **Agroal** metrics instead of HikariCP MXBeans via `QuarkusAgroalConnectionPoolProvider` (the sole importer of `io.agroal.*`, gated on the `AGROAL` capability). Agroal→Hikari mapping: active←activeCount, idle←availableCount, total←active+idle, pending←awaitingCount; acquisition/idle/max-lifetime timeouts map across; each pool reports `implementation: "Agroal"`, and `validationTimeoutMs`, `keepaliveTimeMs` and `readOnly` are `null` (rendered "—"), since Agroal has no such accessor. Requires `quarkus.datasource.jdbc.metrics.enabled=true` for live counts — configuration still renders without metrics, but the snapshot is null and the pool is marked unavailable with a specific reason. **Unreleased:** **Pool sizing** (`GET /bootui/api/database-connection-pools/sizing`) captures JDBC checkouts on the unnamed default Agroal datasource (`quarkus.datasource.jdbc.max-size`); named `@DataSource` pools resolve verified `quarkus.datasource.<name>.jdbc.max-size` keys while reporting `INSUFFICIENT_EVIDENCE` (`captureActive=false`) (not in the latest release). Read-only: no write gate |
| `SQL Trace`           | **Implemented** — two complementary feeders into the shared `SqlTraceRecorder`: an `@Alternative` Agroal `DataSource` wrap (manual JDBC, gated on Agroal) **and** a `@PersistenceUnitExtension` Hibernate `StatementInspector` (ORM SQL, which bypasses the wrapped DataSource; gated on Hibernate). Statement text/type/category/N+1 full-fidelity; per-statement duration/rows/params are best-effort for ORM SQL (the StatementInspector SPI has no execution-end hook). Call-site capture (`bootui.sql-trace.capture-call-site`, default `true`) runs once at the shared `SqlTraceRecorder.record(...)` choke point both feeders call into, so it is byte-identical to Spring on both feeders with no extra per-feeder code. `clear`/`recording` behind the `LocalhostGuard` write floor. Statement rankings and request-route attribution (`GET /bootui/api/sql-trace/insights`) run on the same framework-neutral `SqlTraceInsightsService` as both Spring stacks, with request evidence read from the engine's own `HttpExchangeBuffer`. **Two honest fidelity gaps:** correlation is `TRACE_ID` + `TIME_WINDOW` only — the Vert.x event loop gives no reliable thread-per-request anchor, exactly as for Live Activity above — and RESTEasy Reactive exposes no per-request route template to the adapter, so the route key is resolved *after the fact* against the application's own declared JAX-RS mappings (read from the Mappings panel's build-time `QuarkusMappingProvider`, so no new route enumeration is introduced): a captured path is labelled `ROUTE_TEMPLATE` only when exactly one declaration matches it segment for segment and is strictly the most literal match, and falls back to a **masked path** (identifier-looking segments replaced with `{value}`, query string discarded) otherwise. That fallback matters for privacy as much as for grouping — masking alone cannot tell a word-shaped path parameter such as `/api/users/alice` from a fixed segment, and the declared template can. Both are declared in the payload (`supportedCorrelations`, `routeSource`) so the UI states them instead of silently degrading |
| `REST Client`         | **Implemented** — when `Capability.REST_CLIENT_REACTIVE` is present, a generated `RestClientListener` service-provider entry attaches `QuarkusRestClientTraceFilter` to every REST Client Reactive proxy and feeds the shared `RestClientTraceRecorder`. The listener type is excluded and no provider entry is generated when the optional extension is absent, so an app without REST Client starts without linking the optional API. Listener lookup is lazy through the running Arc container because Quarkus constructs proxies after CDI startup. The filter runs after application request filters and before application response filters, captures metadata only (never payloads or arbitrary headers), strips URI user-info/fragments, masks sensitive path/query values before storage, and isolates all capture failures from application calls. Real `4xx`/`5xx` responses are successful transports; Quarkus's status `0` callback records a pre-response transport failure with a null HTTP status. The active trace id is snapshotted in the request filter because the response callback can run after OpenTelemetry detaches its context; application call-site attribution is likewise best-effort after that reactive handoff. `clear`/`recording` are behind the shared write and panel read-only gates; SSE and Live Activity update on each mutation/call. Manifest availability is capability-driven because proxies initialize lazily; the report remains honest until one has been instrumented. |
| `Live Activity`       | **Implemented** — by default (`bootui.activity.feed-source=journal`) renders the runtime journal's retained events, as on Spring. The panel-buffer merge is used only when the journal is disabled or by diagnostic `?source=buffers`; configuring `bootui.activity.feed-source=buffers` fails startup. It has exact request-id correlation with or without tracing, optional trace-id correlation, a red **N+1** badge from `SqlTraceGrouping`, SmallRye Kafka/RabbitMQ capture, captured `MAIL` events, optional three-table durable JDBC persistence, historical profiles, and the Live flow service map. Cache (`CACHE`) events are **not** captured on Quarkus. See the details blocks below the table. |
| `HTTP Exchanges`      | **Implemented** — buffer exchanges via a Vert.x filter instead of Actuator's repository, into the engine's failure-preserving `HttpExchangeBuffer`: BootUI's own requests are never recorded, so the hidden-self count stays `0`, and `bootui.http-exchanges.reserved-share-percent` of the buffer keeps recent `5xx` and slow exchanges (the shared `bootui.activity.request-slow-threshold-ms`, also used for `SLOW` Live Activity severity). Route rankings (`GET /bootui/api/http-exchanges/routes`) run on the shared `HttpRouteSummaryService`, and their window reports the buffer's capacity and evictions; with no runtime route template, routes resolve from the declared JAX-RS mappings (`DECLARED_MAPPING`), matched under `quarkus.http.root-path` and `quarkus.rest.path`, then a masked path, exactly as SQL Trace attributes them here. A prefix from `@ApplicationPath` alone is not known at runtime |
| `Exceptions`          | **Implemented** — captured into the shared `ExceptionStore` by **three** feeders, deduped across feeders across the whole cause chain; BootUI's own frames self-filtered. `QuarkusExceptionLogHandler` (a `java.util.logging` handler) catches logged throwables, and `QuarkusExceptionCaptureFilter` (a Vert.x failure handler) catches unhandled web failures; Quarkus logs an unhandled request failure synchronously (`QuarkusErrorHandler`) before the Vert.x failure handler's late `addBodyEndHandler` callback runs, so the log handler is normally the feeder the store's dedup keeps for that case; it resolves the owning request's method/path itself from the CDI-current `CurrentVertxRequest`, so both feeders carry full web context. Neither feeder, however, observes an exception that a custom `jakarta.ws.rs.ext.ExceptionMapper`/`@ServerExceptionMapper` resolves without logging it — RESTEasy Reactive never calls `RoutingContext.fail(...)` once a mapper has produced a response, so that class of failure (Quarkus's analogue of a Spring `@ExceptionHandler`) was invisible. `QuarkusPreMappingExceptionCaptureHandler` closes that gap: it is installed via the RESTEasy Reactive `PreExceptionMapperHandlerBuildItem` build item (the same first-party extension point Quarkus's own OpenTelemetry extension uses to attach exception info to the active span before mapping), which Quarkus guarantees runs for **every** exception about to be resolved by any mapper, mapped or not — so it is now normally the earliest, and hence dedup-winning, feeder for any exception dispatched through the JAX-RS chain, while the other two feeders remain the safety net for logged-but-unmapped failures and non-JAX-RS Vert.x routes. Being a build-time `ServerRestHandler` instance (not a CDI bean), it resolves `ExceptionStore`/`TraceIdProvider` lazily per invocation via `Arc.container()`, matching Quarkus's own `AttachExceptionHandler` precedent. This brings Quarkus to parity with Spring's `BootUiExceptionHandlerResolver` (a `HandlerExceptionResolver` at `HIGHEST_PRECEDENCE` that captures every `@ExceptionHandler`-resolved exception the same way). The `handler` field (the JAX-RS resource class + method serving the request, e.g. `MyResource#doSomething`, matching Spring's `HandlerMethod`-derived format) is resolved the same way by `QuarkusResourceHandlers`, reading RESTEasy Reactive's current-request state (`CurrentRequestManager`/`ResteasyReactiveResourceInfo`, the same mechanism `quarkus-rest-jackson` itself uses for per-method `@JsonView` resolution) — populated/cleared in lockstep with the `CurrentVertxRequest` above, so it survives the same event-loop→worker hop. The Open/Acknowledged/Resolved triage workflow and regression auto-reopen (a `Resolved` group that fires again flips back to `Open` and increments a `regressionCount`) live entirely in the shared `ExceptionStore`/`ExceptionsService`, so they are identical on Quarkus; `ExceptionsResource` exposes the same `POST /bootui/api/exceptions/{id}/status` with the same validation/status codes as Spring's `ExceptionsController`, behind the same `LocalhostGuard` write floor. The **Caught in application code** section (`GET /bootui/api/exceptions/caught`) is shared too, with the JBoss LogManager's coverage (`QuarkusLogCoverage`): a logger with `use-parent-handlers=false` and handlers of its own makes every caught exception unknown rather than not logged, and the limitations name it |
| `Security Logs`       | **Implemented** — captures Quarkus CDI security events into the shared `SecurityEventBuffer` via `QuarkusSecurityEventCapture` (a `@Observes SecurityEvent` observer), which replaces Spring's `AuditEventRepository`. Gated on `quarkus-security` (the observer is excluded by the deployment processor when no security extension is present, R2) and `quarkus.security.events.enabled=true` (panel reports unavailable with a clear message when events are disabled). Honest partial: Quarkus fires events only for authentication success/failure and authorization failure — no logout or session events (no Quarkus equivalent). SSE `/stream` ticks on each capture. Read-only (no write endpoints) |
| `Log Tail`            | **Implemented** — captured via a `java.util.logging` `Handler` (`QuarkusLogTailHandler`) attached to the root JBoss LogManager logger at `StartupEvent` (detached at `ShutdownEvent` so dev-mode restarts never leak handlers). The handler feeds the shared `LogTailBuffer`; both `/recent` (snapshot) and the SSE `/stream` (live fan-out with atomic snapshot-then-subscribe to avoid gaps) are full-fidelity, and both apply the value-exposure policy to messages when they are read. BootUI's own loggers are self-filtered. Identical wire to Spring's Logback appender path |
| `Email`               | **Implemented** — captured via a CDI `@Observes SentMail` observer (`QuarkusEmailCapture`) into the shared `EmailCaptureService`, replacing Spring's `CapturingJavaMailSender` decorator; one observer catches the blocking/reactive/Mutiny send styles (all funnel through the internal mailer that fires `io.quarkus.mailer.SentMail` after each successful send, mock or real). Gated on `quarkus-mailer` — the sole `io.quarkus.mailer`-importing class (`QuarkusEmailCapture`) is `provided`-scoped and excluded by the deployment `registerEmail` build step (class-presence check on `io.quarkus.mailer.reactive.ReactiveMailer`, non-prod only) when absent, R2; the mailer-free `EmailResource`/`EmailCaptureService` are always wired, so `GET /bootui/api/email` renders `available:false` with a `quarkus-mailer` hint rather than throwing. The `.eml` download delegates to the shared engine renderer so the bytes match Spring. Reduced fidelity: because the event fires *after* the send, there is no BootUI dev-trap — the sent/not-sent distinction instead reflects the framework's own mock-mail mode (`quarkus.mailer.mock`, default in dev/test), labelled **mock** in the UI; attachment size is unknown (the sent-attachment API exposes none). Content masking is identical (revealed by default, decoupled from `bootui.expose-values`; opt in with `bootui.email.mask-content=true`). `clear` (DELETE) behind the `LocalhostGuard` write floor |
| `Kafka`               | **Implemented** — the standalone panel uses the same `KafkaActivityRecorder` and SmallRye Kafka connector as `Live Activity`; `GET`/`DELETE /bootui/api/kafka` mirror Spring's contract (list newest-first, clear). Capture is metadata-only, with no consumer group id or producer duration and with the channel name as the listener id. Reports unavailable with a `quarkus-messaging-kafka` hint when the connector is absent. `clear` (DELETE) behind the `LocalhostGuard` write floor |
| `RabbitMQ`            | **Implemented** — the standalone panel over the shared `RabbitActivityRecorder` and class-presence gate described in the `Live Activity` row above; `GET`/`DELETE /bootui/api/rabbitmq` mirror Spring's list/clear contract. Capture is metadata-only, correlation IDs are omitted by default and hashed when explicitly enabled, and failures use generic text. Reports unavailable with a `quarkus-messaging-rabbitmq` hint when the connector is absent. `clear` (DELETE) behind the shared write and panel read-only gates |
| `WebSockets`          | **Implemented** — endpoint topology is captured at build time from the Jandex index (`@WebSocket` classes and their `@OnOpen`/`@OnTextMessage`/… callbacks) and replayed through a synthetic `QuarkusWebSockets` bean; live connections come from `OpenConnections` plus `@Observes @Open`/`@Closed WebSocketConnection` events. Reduced fidelity: WebSockets Next exposes no message-interception SPI, so the report states `frameCaptureSupported=false` with that reason and the panel shows endpoints and connections only — no frame log. Gated on `quarkus-websockets-next` class presence with the two websockets-importing beans excluded when absent |

Both Quarkus adapters capture ORM SQL preparations only for the **default persistence unit**. Named-unit ORM
queries bypass the wrapped CDI datasource and have no BootUI statement inspector; their SQL is not captured.

::: details Live Activity — signals, trace-id correlation, and the N+1 badge

The panel-buffer feed merges nine activity entry types: HTTP requests (via the Vert.x exchange buffer), SQL trace,
REST Client calls, exceptions, security events, scheduled-task runs, messaging (Kafka/RabbitMQ), captured email and
fault-tolerance events. SQL
contributes only when a datasource is configured (a clean warning otherwise), and the security/REST/messaging sources
honor their own availability and panel-enabled gates. Scheduled-task runs are captured by
`QuarkusScheduledTaskRunRecorder`, a CDI observer of the scheduler's own `SuccessfulExecution`/`FailedExecution` events
(gated on the `SCHEDULER` capability; `quarkus-scheduler` R2-excluded when absent), since the scheduler's single-instance
`JobInstrumenter` SPI is already claimed by `quarkus-opentelemetry`. `REQUEST` and `SCHEDULED` entries are `SLOW` at or
above `bootui.activity.request-slow-threshold-ms` (1,000 ms by default), the same threshold as both Spring stacks.

**Exact request-id correlation does not require tracing.** Spring's thread-per-request anchor is unportable on the
Vert.x event loop, so BootUI uses the request/execution ids its capture points stamp. Optional distributed-trace
correlation additionally stamps the active server span's trace id at each capture
point (HTTP filter, REST Client recorder, SQL recorder, exception store, and the CDI `SecurityEvent` observer) via a
capability-gated `QuarkusOtelTraceIdSource`. The engine `LiveActivityAssembler` then nests REST/SQL/exception/security/
email entries under the request sharing that trace id — OTel `Context` propagates across the event-loop→worker hop,
including into the CDI security-event observer. A security event whose trace id uniquely matches one request also stamps
that request's `securedPrincipal` (falling back only when the request's own captured principal is null), so the
"authenticated" badge lights up from either signal. An ambiguous trace id (shared by more than one in-flight request) is
never nested and never stamps a principal — the same guard already used for SQL/exceptions. With OpenTelemetry absent,
trace ids stay null. SQL, exceptions, security events, REST client calls, emails, and fault-tolerance events still nest, through
BootUI's own request id: `QuarkusHttpExchangeCaptureFilter` generates it per request and attaches it to the request's
Vert.x duplicated context, which reaches the worker thread blocking work runs on, and each recorder stamps it. The REST
client filter reads it when the call starts. A security event's request id also stamps the request's `securedPrincipal`.
The exception store stamps each occurrence the same way, and an exception group nests under the request its latest
occurrence carries.

**N+1.** Any request whose correlated SQL trips the N+1 threshold carries a list-level `sqlNPlusOneSuspected` flag,
rendered as a red **N+1** badge directly in the main stream row, not just the drawer. It is computed by the shared engine
`SqlTraceGrouping` helper — the identical code path Spring's `LiveActivityService` uses — so flagging and call-site
aggregation are byte-identical across adapters.

**Captured email (`MAIL`).** `LiveActivityResource` reads the same framework-neutral `EmailCaptureService` the standalone
Email panel uses directly, with no separate Quarkus capture instrumentation, and feeds its merged SSE stream identically
to Spring, nesting first by BootUI's request id and then by an unambiguous trace id.

**Cache (`CACHE`) is not captured on Quarkus.** The Spring servlet and WebFlux adapters feed a `CacheActivityRecorder` by
decorating `CacheManager` beans, but `quarkus-cache`'s built-in interceptors cast the resolved cache to an internal,
non-public `AbstractCache` type. A Spring-style decorator has no comparable runtime interception seam, so the
`cacheHitRatioPercent` KPI always renders `null` on this adapter.

:::

::: details Messaging capture on Quarkus (Kafka & RabbitMQ)

**Kafka capture requires the SmallRye connector from `quarkus-messaging-kafka`.** Quarkus apps use SmallRye Reactive
Messaging's `@Incoming`/`@Outgoing` channels rather than Spring's imperative `KafkaTemplate`/`@KafkaListener`. Capture is
done by two `@ApplicationScoped` interceptors — `QuarkusKafkaProducerCapture` (`OutgoingInterceptor`) and
`QuarkusKafkaConsumerCapture` (`IncomingInterceptor`) — that read Kafka record metadata into the shared, framework-neutral
`KafkaActivityRecorder`. This is the same buffer and the same `bootui.kafka.*` keys/defaults as Spring
(`enabled`/`capture-key` `true`, `max-entries` `200`, `max-key-length` `16`), with capture disabled whenever the
dedicated Kafka panel is disabled. The resource merges `MESSAGING` entries through the shared `KafkaActivityEntries`
mapping: producer messages can nest under their exact request/execution owner; consumed messages are top-level
executions anchoring their listener's recorded work. The low-level `quarkus-kafka-client` alone does not provide
the messaging hooks; BootUI leaves the interceptors unwired and reports the Kafka panel as unavailable.

**RabbitMQ follows the same SmallRye pattern.** `QuarkusRabbitProducerCapture`/`QuarkusRabbitConsumerCapture` feed the
shared `RabbitActivityRecorder`, are class-presence-gated on `quarkus-messaging-rabbitmq`, stop capture whenever the
dedicated RabbitMQ panel is disabled, and are excluded from Arc when the connector is absent. Both capture pairs are the
sole importers of their connector metadata APIs, production-dark, pass-through/fail-open, and use `Integer.MAX_VALUE`
priority so application channel interceptors win.

**Honest fidelity gaps.** Capture is metadata-only and never stores payloads, arbitrary headers, or raw broker exception
messages (failed entries retain only generic failure text). Kafka lacks consumer group id and producer duration, while
RabbitMQ lacks per-message producer exchange/consumer queue and producer duration, because SmallRye does not expose them
at those callbacks. Correlation IDs are omitted by default and only a truncated SHA-256 hash is retained when enabled.

**Current interceptor limitations.** Incoming Kafka/RabbitMQ deliveries carry connector metadata and are captured
normally. An outgoing message is captured only when it already carries the matching `OutgoingKafkaRecordMetadata` or
`OutgoingRabbitMQMetadata`; a payload-only emission relying entirely on channel configuration is not visible at the
interceptor callback. SmallRye also selects only one default `OutgoingInterceptor` and one default `IncomingInterceptor`
per channel. BootUI's Kafka and RabbitMQ pairs are both default-qualified at the same fallback priority, so an
application that installs both connectors currently gets capture for only the pair SmallRye selects; a channel-specific
application interceptor takes precedence over BootUI as designed.

:::

::: details Why the per-request profiler (`GET /bootui/api/activity/request/{id}`) is reduced on Quarkus

`/activity/request/{id}` is a join of retained SQL, exceptions, security events, REST client calls, distributed-trace
detail and request timing, not CPU/flame-graph sampling. Every adapter uses the shared `ExecutionProfileAssembler`.
Its strongest tier is BootUI's exact `REQUEST_ID`, with or without tracing. `PROPAGATED` follows work recorded in
executor tasks while the attached agent's executors sensor propagates for this application, under the configured
handoff window. An unambiguous `TRACE_ID` is another tier; a trace shared by requests never guesses an owner, while
each request keeps its own id-stamped signals.

Quarkus and WebFlux deliberately report `SERVING_THREAD` and `TIME_WINDOW` unavailable: shared event loops and worker
hops cannot identify one request that way. Spring MVC offers those fallback tiers when the required servlet evidence
exists. Quarkus also reports cache accesses unavailable because it has no capture seam. Source availability and
panel-enabled policy still apply to every section, and notes disclose uncorrelated or incomplete evidence.
`threadMatched` is false on Quarkus; `principalMatched` compares the retained principals without inventing thread
ownership.

A retained Quarkus exchange carrying a request id or trace id is profileable. With neither id, the endpoint returns
an explained unavailable result; an exchange no longer in the buffer is unavailable too. The separate
`/activity/request/{id}/journal` endpoint reads the journal's exact owner timeline, measured resources and GC overlap,
subject to the journal's retention and measurement coverage. `get_request_profile` selects journal evidence when it
is available and otherwise uses the retained-signal profile.

:::

**Run comparison timing.** Run summaries survive a live reload when the engine stays in Quarkus's base runtime
class loader. Routes and consumed-message executions compare through the shared engine. Restart cost is explicitly
unavailable: `StartupEvent` supplies neither a complete live-reload duration nor its start timestamp, and BootUI
does not infer the total from its own later initialization.

**Hibernate sessions in the runtime journal.** The `orm` source needs Hibernate to
create BootUI's `SessionEventListener` for every session. Quarkus offers no supported property for that, so in dev and
test mode the deployment processor defaults `quarkus.hibernate-orm.unsupported-properties."hibernate.session.events.auto"`
for the default persistence unit, and the same key under `quarkus.hibernate-orm."<unit>".` for each named unit the build
configuration declares with a `datasource` or `packages` property; Quarkus logs at startup that the unit sets that
unsupported property. ORM sessions also give Quarkus what its statement inspector cannot: measured statement time, which
`route-time-breakdown` uses as its SQL phase, and, for `safe-method-dml`, which counts a Hibernate write in a GET when it is prepared, the evidence to leave out a
request whose sessions executed no statement at all; fewer executions than preparations prove nothing, since a JDBC batch
over several tables counts once. If the journal records ORM but the Hibernate panel is disabled, `safe-method-dml`
leaves out unverified preparations and names the limitation; timed JDBC executions are still counted.

The SQL feeders carry explicit provenance: the inspector records preparation, while the JDBC proxy records execution,
even when its measured duration is zero. Preparation rows remain in SQL Trace and journal timelines with execution
explicitly unverified, but do not count toward execution statistics, rankings, N+1 badges, observed table access, or confirmed
`event-loop-blocking`. JDBC row counts are exact only for reported update/batch counts or result sets traversed forward to
exhaustion; partial or repositioned cursors and Hibernate preparations remain unknown. A mixed ORM and manual-JDBC
application retains both sources without a global ORM/Quarkus flag.

::: details The optional durable JDBC persistence backend

`bootui.activity.persistence.enabled` binds the same shared engine settings and JDBC store as Spring. It writes the
typed, masked runtime journal to `<prefix>_runs`, `<prefix>_events`, and `<prefix>_details`; a legacy
`bootui_activity` table remains untouched. The default `SHARED` mode resolves a host `DataSource`; `DEDICATED` uses the
same explicit-connection driver configuration. `QuarkusActivityCapture` starts/stops the durable subscriber around the
runtime journal lifecycle, including a bounded final flush. With the journal disabled, it warns and writes nothing.

The durable feed is namespace/application scoped, supports `run` and `instance` filters, and orders concurrent writers
with a store-wide `globalSequence`. `LiveActivityResource` exposes that origin to historical profiles. Local SSE still
signals only this JVM; a consumer that needs another process's newest durable rows polls the head and follows
`pageInfo.nextCursor` for older pages. Cross-namespace selection is opt-in.

The in-memory baseline keeps Quarkus's ordinary capability limits: for the panel-buffer fallback, type/severity/since
filtering is client-side. The journal/durable path applies those filters in the server store. The KPI strip remains a
current-run live summary rather than a KPI calculation over whichever historical page is selected.

:::

::: details Live flow service map, SSE subscriptions, and the datasource hot-switch

**Service map (`GET /bootui/api/activity/service-map`) is implemented identically to Spring.** `LiveServiceMapResource`
is a thin JAX-RS binding that gathers evidence from beans this adapter already owns — the Vert.x-fed `HttpExchangeBuffer`
(through the shared `HttpExchangesService`, so self-filtering and masking are inherited), the `RestClientTraceRecorder`,
the Agroal-backed `ConnectionPoolService`, the optional `Instance<SqlTraceRecorder>`, and the shared
`KafkaActivityRecorder`/`RabbitActivityRecorder`. It delegates every interpretation rule to the framework-neutral
`ServiceMapAssembler`, so the wire contract is byte-identical across all three runtimes. Each source is gated on both
`QuarkusPanelAvailability.isPanelAvailable` and `isPanelEnabled`, so a panel unavailable on this runtime or switched off
contributes nothing rather than appearing as a dependency with no traffic; an unsatisfied `SqlTraceRecorder` (no Agroal
datasource) simply yields no statement evidence. The resource is registered through
`BootUiQuarkusProcessor.addBeanClasses(...)` like every other runtime resource, is strictly read-only, and performs no
network call, probe, or scan. `sources()` always passes `cacheAvailable: false` with an empty event list — this runtime
has no `CacheActivityRecorder`-equivalent bean, for the identical reason its feed carries no `CACHE` entries — so the map
never draws a cache dependency it cannot honestly back with evidence.

**The opaque `ServiceMapInteractionDto.flowId` needed no Quarkus-specific work.** `ServiceMapAssembler` derives it one-way
from whatever distributed-trace id was already captured on the `HttpExchangeBuffer`/`RestClientTraceRecorder`/
`SqlTraceRecorder` entries this resource reads — the same capability-gated `QuarkusOtelTraceIdSource` stamping. So
wherever `quarkus-opentelemetry` is present, an inbound request, its SQL, and any outbound REST call sharing one trace
already correlate into one flow with no additional code. Only cache participates on Spring MVC/WebFlux alone, since
Quarkus captures no cache evidence to correlate.

**Two SSE source-subscription gaps are now closed.** `LiveActivityResource#stream` previously fanned in the HTTP exchange
buffer, scheduled-task runs, Kafka, RabbitMQ, captured email, and REST Client calls, but neither the SQL trace recorder
nor the exception store — both of which already fed `activity()`. A purely database-driven or purely failing workload
therefore left the panel silently stale until an unrelated signal arrived. Both now subscribe like every other source
(the SQL recorder through a resolvable-guarded change source, since it is an optional bean), which also keeps the Live
flow map — refreshing off the same tick — honest for JDBC and failure evidence. The shared Quarkus SSE helper coalesces
any number of notifications into one pending update while downstream has no demand, rather than using an unbounded
buffer; normal delivery and the existing per-resource maximum-open-stream limit remain unchanged.

**The runtime "Use the existing datasource" hot-switch is identical in outcome.** It refuses before schema/store
mutation when the journal is unavailable, disabled, or closed; starts a journal subscriber and its initial snapshot;
then atomically publishes the new durable reader. It is idempotent and read-only guarded. A failed start leaves the
in-memory endpoint active and may leave the three created tables in place; BootUI never deletes a host schema to roll
back. The `persistenceOption` response remains the UI's collapsed, on-demand disclosure rather than a page-load side
effect.

:::

### 5.4 Replaced with a Quarkus-native panel (3)

| Spring panel        | Quarkus replacement                                                                                    |
| ------------------- | ------------------------------------------------------------------------------------------------------ |
| `Spring` advisor    | **Implemented** — **`Quarkus` advisor**: 23 evidence-based rules over resolved CDI/REST metadata and bounded configuration observations, with explicit incomplete coverage. Retired dependency/absence-only verdicts do not infer blocking, topology or production configuration. Same panel id `spring` + `/bootui/api/spring` + `SpringReport`. See [QUARKUS-ADVISOR-CHECKS.md](QUARKUS-ADVISOR-CHECKS.md) |
| `Cache`             | **Implemented** — served over `quarkus-cache` (Caffeine) under the shared id `cache`; cache names + Micrometer metrics + clear, with an empty operations list (caching annotations are build-time woven). Tiering is reported (one local Caffeine tier per cache, with the maximum size and expiry configured under `quarkus.cache.caffeine."<name>".*`), but **native hit/miss statistics are honestly unavailable**: the public `io.quarkus.cache.CaffeineCache` interface exposes only `keySet`/`getIfPresent`/`put`/`setExpireAfter*`/`setMaximumSize` and no statistics accessor, and reaching into the internal `CaffeineCacheImpl` would violate R2. The panel states that reason and points at Micrometer cache metrics instead. |
| `Security` advisor  | **Implemented** — a 49-rule Quarkus-native ruleset (Elytron/OIDC, `quarkus.http.auth.permission.*`, TLS, CORS, Jakarta security annotations, `@PermissionsAllowed`, and `@AuthorizationPolicy`) under the same panel id `security`, plus shared static-analysis declarations and the `SEC-WS-001` INFO WebSocket origin review. WebSockets Next endpoint presence is observed, but declared origin policy is unavailable: present endpoints limit coverage, never an inferred pass or finding from HTTP CORS. See [QUARKUS-CHECKS.md](QUARKUS-CHECKS.md) |

### 5.5 Dropped on Quarkus (9)

No equivalent, low value, or superseded by Quarkus's own tooling:

- **Build-time model differences:** `Conditions` (Quarkus resolves conditions at build time — no runtime report),
  `Startup Timeline` (build-time augmentation eliminates startup steps — there is no runtime per-step buffer like
  Spring's `BufferingApplicationStartup`, only coarse boot totals — so it is reported *not applicable*, not
  *not yet*, alongside GraalVM/CRaC).
- **Different security/data stacks:** `Spring Security`, `Spring Data` (Quarkus uses Elytron/OIDC and Panache).
- **Hibernate advisor query rules:** mapping/configuration rules run against Quarkus' JPA metamodel, but HIB-QUERY rules
  remain unavailable because Panache exposes no reliable runtime equivalent of Spring Data repository query metadata.
- **Servlet-only / low value on a reactive stack:** `HTTP Sessions`.
- **Superseded or moot:**
  - `GraalVM` readiness — Quarkus is native-first with its own build.
  - `CRaC` — BootUI's advisor and generated assets depend on Spring `LifecycleProcessor`, Spring scheduling, Spring Boot
    Hikari integration, and `spring.context.checkpoint=onRefresh`, so partial reuse would be misleading.
  - `Spring DevTools` (**Implemented as `NOT_APPLICABLE`**) — Quarkus has built-in dev-mode live reload, so there is no
    Spring-style DevTools restart to expose; the panel reports *not applicable* rather than *not yet*.
- **No comparable capture hook:** `Transactions` — capture relies on Spring Framework's `TransactionExecutionListener`,
  registered against `ConfigurableTransactionManager` beans. Quarkus's transaction management goes through Narayana's
  JTA `TransactionManager`/`Synchronization` or the CDI `@Transactional` interceptor, neither of which exposes a
  comparable per-boundary listener without far more invasive instrumentation (wrapping every `@Transactional` bean with
  a custom interceptor ordered ahead of every other interceptor); the panel honestly reports *not applicable* rather
  than forcing a lower-fidelity capture path.

### 5.6 Not yet available on Quarkus (1)

- `JMS` uses Spring JMS (`JmsTemplate` and `@JmsListener`) today. Quarkus users can use the implemented Kafka and RabbitMQ
  panels while a Quarkus-native JMS capture layer remains unimplemented.

**Result:** 53 of the 63 panels ship on Quarkus: 28 are statically available and 25 are capability/detector-gated. The
remaining 10 panels do not ship: 9 are intentionally not applicable (GraalVM, CRaC, Conditions, Startup Timeline, HTTP
Sessions, Spring Data, Spring Security, Spring DevTools, Transactions), and 1 (`JMS`) is not yet available. By portability
strategy, the 53 supported entries comprise 24 ported as-is, 13 source-swapped, 13 capture-rebuilt, and 3 replaced with a
Quarkus-native panel. The Scorecard panel is available (its scoring dashboard renders client-side from the
advisor endpoints, and the shell-chrome `GET /bootui/api/overview` endpoint is served on both adapters).

## 6. Activation & safety on Quarkus

Source trust and token admission read the Vert.x connection peer, not the request peer rewritten by proxy forwarding.
Writes reject `Sec-Fetch-Site: same-site`; Origin-only requests must match scheme/host/effective port. Browser
`same-origin` metadata preserves Vite's upstream port rewrite. Heap capture requires JSON `{"confirm":true}` before
JVM work, at parity with both Spring stacks.

Quarkus native host forwarding replaces the original Host metadata before BootUI runs. BootUI therefore rejects
requests carrying effective forwarded-host metadata instead of trusting the rewritten authority. Use a proxy that
preserves Host and omits `Forwarded` host parameters and the configured forwarded-host header for BootUI requests.
Address/protocol forwarding without host metadata remains supported; other application routes are unchanged.

- **Dev-mode-only Quarkus 3 extension.** The `bootui-quarkus-deployment` module registers BootUI's routes and beans **only in dev
  and test mode** via `@BuildStep` (never in `LaunchMode.NORMAL`). This is the natural Quarkus analogue of BootUI's "active only in `dev`/`local`, fail closed"
  rule, and it means BootUI is simply absent from production/native builds.
- **The static shell is dark in production too, not just the API.** The launch-mode-gated `@BuildStep`s above stop
  BootUI's CDI beans/JAX-RS resources from being wired in `LaunchMode.NORMAL`, but the compiled Vue bundle at
  `META-INF/resources/bootui/` used to remain reachable regardless. `BootUiProdShellGuardFilter` closes this, at parity
  with the Spring adapter's `BootUiShellGuardAutoConfiguration` (#856).

  ::: details How the production shell guard works

  Quarkus' built-in static-resource handler serves any classpath resource under `META-INF/resources/**`
  unconditionally, wired by `quarkus-vertx-http` independently of this extension's build steps, and Quarkus offers no
  build-time mechanism to exclude a single path from that scan. Left alone, a production deployment would still answer
  `GET /bootui/` with the empty SPA shell's `index.html`/JS/CSS — no working API behind it, but reachable.

  `BootUiProdShellGuardFilter` is a CDI Vert.x filter registered by its own **always-on** `@BuildStep` (deliberately
  *not* launch-mode-gated, the opposite polarity from every other build step in the extension). Its `handle()` method
  reads a CDI-injected `LaunchMode` and answers a plain `404` for the configured UI/API surface and the private
  `/bootui` classpath mount only when it is `LaunchMode.NORMAL` — an immediate no-op pass-through otherwise, so
  dev/`@QuarkusTest` behavior is unaffected. Net effect: the public and internal BootUI paths are plain 404s in
  production, at parity with the Spring adapter, whose `BootUiShellGuardAutoConfiguration` answers the same 404 for the
  same reserved `/bootui` mount whenever BootUI's activation condition resolves to disabled (Spring Boot's default
  static-resource handling exposed the packaged shell there for the same reason, #856).

  Proven by a genuine `LaunchMode.NORMAL` build+run via `QuarkusProdModeTest` (`BootUiQuarkusProdShellGuardBootTest`,
  in the dedicated `bootui-quarkus-prod-shell-guard-integration-tests` module — kept separate from every
  `@QuarkusTest`-based module because Quarkus's own test framework refuses to mix `QuarkusProdModeTest` and
  `@QuarkusTest` in the same Surefire fork), alongside a white-box unit suite (`BootUiProdShellGuardFilterTest`, in
  `bootui-quarkus`). See `BootUiQuarkusProcessor`'s class Javadoc for the full investigation.

  :::
- **JVM evidence is not native evidence.** Quarkus 3 excludes the console from native images. Its JVM bytecode
  scanners, classpath metadata, and MXBean capabilities cannot be assumed available in a Quarkus 4 native
  executable; each claimed native capability needs positive execution evidence (§12).
- **Loopback safety preserved.** The shared `LocalhostGuard` enforces the same loopback / allowed-hosts / CSRF rules; the
  Quarkus adapter binds it as a high-priority Vert.x handler after configured public requests have been rerouted to the
  private mount, failing closed for non-loopback callers — matching `LocalhostOnlyFilter`'s `Integer.MIN_VALUE` servlet
  ordering.
- **Per-panel access gating at parity.** `QuarkusPanelAccessFilter` enforces `bootui.panels.<id>.enabled` /
  `.read-only` and the global `bootui.read-only`, mirroring Spring's `PanelAccessFilter` exactly (same config keys,
  same `BootUiPanels` path resolution, same canonical `{"error":"BootUI panel access denied","panel":"<id>",
  "reason":"<reason>"}` JSON 403 body). It runs as a lower-priority Vert.x filter than `BootUiQuarkusSafetyFilter`, so
  the loopback/Host/CSRF guard always evaluates first. `QuarkusPanelAvailability` and `QuarkusMcpPanelPolicy` (the MCP
  tool gate) both read the same config, so a disabled or read-only panel is refused consistently across the REST API,
  the `/bootui/api/panels` manifest, and the MCP bridge. Backend/integration coverage lives alongside the runtime
  classes. **Browser-level** coverage is `bootui-quarkus-sample-app/e2e/tests/read-only.spec.js`, the Quarkus twin of
  the Spring sample's `read-only.spec.js`. It spawns fresh, throwaway `quarkus:dev` instances with `bootui.read-only` /
  `bootui.panels.<id>.read-only` passed as plain JVM system properties (MicroProfile Config picks these up live, the
  same mechanism `playwright.config.js` already relies on for `-Dquarkus.http.port`). It asserts both the API (403 +
  canonical reason) and the shared Vue UI (disabled controls, the `panel-read-only-alert` banner) reflect the setting.
  One divergence from the Spring spec: it cannot use the `config` panel as the "unaffected control panel" the way Spring
  does, because Configuration is *always* read-only on Quarkus for an unrelated reason (no runtime-override write path
  yet — see above); it uses `memory` instead.

### Configurable path routing

`bootui.path` and `bootui.api-path` use the same normalized contract as the Spring adapters. `/bootui` and
`/bootui/api` remain the defaults. The public paths compose with `quarkus.http.root-path`; the host root is prepended
exactly once to browser-visible links, the startup banner, session-cookie scope, and production suppression.

Quarkus' runtime and static resources remain registered at a private `/bootui` classpath/JAX-RS mount. An early Vert.x
filter recognizes only the configured public UI/API paths and reroutes them internally without redirecting the browser.
It preserves the query string, marks the routing context before rerouting to prevent recursion, and sends the bare and
trailing-slash shell paths through the index resource so both receive runtime `<base>` and API metadata. When
`bootui.path` is custom, direct requests to the private `/bootui` mount return 404; it is not exposed as a legacy alias.
The later safety, authentication, panel-access, and response-header filters therefore continue to enforce one internal
route shape without weakening the public boundary.

The UI path cannot be nested under `/bootui/**`, which avoids collisions with that private mount. Invalid active
configuration fails dev/test startup. Production remains dark even if dormant path settings are invalid: the
always-registered production guard uses fail-closed safe defaults and suppresses both configured/default and private
mounts without wiring data-bearing resources.

BootUI's own requests are excluded from the telemetry it reports on. HTTP-exchange capture, request-failure capture,
pre-mapping exception capture, and log-based exception capture all resolve "is this BootUI?" through one shared matcher
that strips `quarkus.http.root-path` and matches the configured `bootui.path` / `bootui.api-path` mounts as well as the
private `/bootui` mount. The console therefore never appears in HTTP Exchanges, Live Activity, or Exceptions under a
custom root path or a custom mount, while application paths that merely resemble the console — `/bootui-other`, for
instance — remain captured.

## 7. Code-sharing scorecard

| Layer                                                                                                                 | Shared?          | Notes                                                                            |
| --------------------------------------------------------------------------------------------------------------------- | ---------------- | -------------------------------------------------------------------------------- |
| DTOs (`bootui-engine` core package)                                                                                   | ✅ 100%          | Already Spring-free                                                              |
| Vue UI (`bootui-ui`)                                                                                                  | ✅ 100%          | Built once; panel set driven by `/api/panels` manifest                           |
| Advisor engines, OSV, OTLP/telemetry, dependency catalog, JVM readers, scoring, MCP, secret masking (`bootui-engine`) | ✅ framework-neutral | `EngineBoundaryArchitectureTests` forbids host-framework, transport and JSON dependencies; optional JPA/OTel access is concentrated and gated |
| Web binding                                                                                                           | ❌ per-framework | Controllers/resources bind requests, streams and errors to shared services        |
| Data-source SPI impls                                                                                                 | ❌ per-framework | Native collectors and capability gates over the neutral ports in §4               |
| Safety binding & activation                                                                                           | ❌ per-framework | Shared decision logic; per-framework request plumbing                            |

The Quarkus-specific code is concentrated in the SPI implementations, the thin web layer, and the extension plumbing —
deliberately small relative to the shared engine and UI.

## 8. Quarkus sample app & end-to-end testing

Quarkus support needs its own reference application, mirroring `bootui-spring-sample-app`: a new `bootui-quarkus-sample-app`
reactor module that is a deliberately feature-rich Quarkus **dev** application exercising every supported panel, plus a
parallel Playwright suite. Like the Spring sample app it is **demo/integration only** and must set
`<maven.deploy.skip>true</maven.deploy.skip>` so it is never published to Maven Central, while still building as part of
the reactor.

Its job is the same as the Spring sample app's: give every panel realistic, non-sensitive data and seed intentional
anti-patterns so the advisors and the Scorecard score produce demonstrable findings (and so screenshots show populated
panels, per the contributor guidance).

### 8.1 Ingredient mapping

The Spring sample app already wires up one feature per panel. The Quarkus sample app mirrors each with its Quarkus
counterpart; ingredients for dropped/replaced panels are swapped or omitted.

| Spring sample app provides                                                         | Drives panel(s)                        | Quarkus sample app equivalent                                            |
| ---------------------------------------------------------------------------------- | -------------------------------------- | ------------------------------------------------------------------------ |
| `bootui-spring-boot-starter` (dev profile)                                         | activation                             | `bootui-quarkus` extension (dev mode)                                    |
| `spring-boot-starter-data-jpa` + JPA entities/repos with intentional anti-patterns | Hibernate advisor, DB pools, SQL Trace | `quarkus-hibernate-orm-panache` with the same intentional anti-patterns  |
| `@RestController`s (Hello/Admin/Sample + `ArchitectureIssuesController`)           | REST API, Mappings, Architecture       | `quarkus-rest` (JAX-RS) resources with equivalent issues                 |
| `spring-ai-starter-model-ollama` + `ChatController`                                | AI Framework, Traces                   | `quarkus-langchain4j-ollama` + `quarkus-opentelemetry`                   |
| `@Scheduled` `EchoScheduler`                                                       | Scheduled Tasks                        | `quarkus-scheduler` `@Scheduled`                                         |
| Flyway **and** Liquibase (both, same changelogs)                                   | Flyway, Liquibase                      | `quarkus-flyway` + `quarkus-liquibase` (reuse the migrations/changelogs) |
| `spring-boot-starter-cache` + Redis                                                | Spring Cache → **Quarkus Cache**       | `quarkus-cache`                                                          |
| `spring-boot-starter-security` + `SecurityConfiguration` + `AdminController`       | Security Logs, **Quarkus advisor**     | `quarkus-security` + basic/OIDC, protected resource                      |
| `compose.yaml` (Postgres, Redis) + `spring-boot-docker-compose`                    | Dev Services                           | Quarkus **Dev Services** (zero-config Postgres/Redis containers)         |
| `spring-boot-starter-actuator`                                                     | Health, Metrics, Loggers               | `quarkus-smallrye-health`, `quarkus-micrometer`                          |
| `crac`, `NativeHintsConfiguration`                                                 | CRaC, GraalVM                          | omitted (panels dropped on Quarkus)                                      |

Pure-JVM panels (Memory, Threads, Heap Dump, …) and host-level panels (Dependencies,
Pentesting, HTTP Probe, MCP Server) need no special ingredients — they work against any running Quarkus dev app.

### 8.2 Dev loop & CI

- **Run:** first `./mvnw -pl bootui-quarkus-sample-app -am install`, then
  `./mvnw -pl bootui-quarkus-sample-app quarkus:dev` starts Quarkus dev mode and serves the console at
  `http://localhost:8082/bootui` — the analogue of the Spring sample app's `spring-boot:run` smoke-test path. The sample
  app defaults to 8082, not 8080, so it can run alongside the Spring servlet sample app (8080) and the Spring WebFlux
  sample app (8081) for the cross-service trace demo (see `bootui-spring-sample-app/README.md`). Quarkus live reload
  replaces DevTools for the inner loop. Use the same isolated Maven repository for both commands; do not apply the
  application launch goal to upstream parent/library modules with `-am`.
- **e2e:** a `bootui-quarkus-sample-app/e2e/` Playwright project mirrors `bootui-spring-sample-app/e2e/`, with one spec per
  supported panel plus `quarkus-advisor.spec.js` / `cache.spec.js`; drop specs only for the panels genuinely not shipped
  on Quarkus (`conditions`, `startup`, `spring-security`, `data`, `http-sessions`, `graalvm`, `crac`, `devtools`) covered
  instead by `not-applicable.spec.js`. (An earlier revision of this plan also listed `beans`, `profile-diff`, and
  `security` as drop candidates; all three shipped and now have dedicated specs — see §5 for the authoritative
  per-panel availability.) Reuse the existing `fixtures.js` / `app-shell.spec.js` patterns. To honor the "as much common
  code as possible" goal, factor the panel-agnostic Playwright helpers into a shared library both suites import, rather
  than copying them.
- **CI:** `build.yml` already runs Quarkus Playwright as separate default and agent-attached matrix legs, alongside
  the Spring MVC, WebFlux and custom-path suites. It builds the extension/sample, restores locked npm dependencies,
  installs Chromium through the shared cached installer, and runs the corresponding npm script. Agent legs follow
  the agent-path/label gate for pull requests into `v2`; the default suite runs on every build.
- **Screenshots:** the docs screenshots in `docs/images/bootui-*.webp` are captured from the Spring sample app and stay
  the canonical set. The Quarkus sample app's e2e can reuse `scripts/capture-docs-screenshots.mjs` if/when the docs add
  Quarkus-specific imagery; otherwise it is test-only.

## 9. Phased delivery

1. **Phase 0 — Refactor in place (no behavior change).** Introduce `bootui-engine` and its
   `io.github.jdubois.bootui.spi` package; move
   framework-neutral services and advisor engines out of `bootui-spring-autoconfigure`; reimplement the Spring controllers as
   thin bindings over the shared services; extract `LocalhostGuard`. Spring BootUI must stay green (all existing JUnit,
   Vitest, and Playwright suites pass) — this phase ships value even without Quarkus.
2. **Phase 1 — Quarkus MVP.** Stand up `bootui-quarkus` + `-deployment`, serve the shared UI at `/bootui/`, wire the
   Vert.x safety handler and dev-mode activation, and light up §5.1 + §5.2 panels (the framework-agnostic and
   source-swapped sets). Stand up `bootui-quarkus-sample-app` and its parallel Playwright run (§8) to gate the work.
3. **Phase 2 — Advisors & replacements.** Port the `REST API` handler model to JAX-RS, add the `Quarkus` advisor ruleset,
   and add the `Quarkus Cache` panel. Grow the sample app and e2e specs to match.
4. **Phase 3 — Capture panels.** Implement the Vert.x/Agroal/LogManager-based capture for the §5.3 set.

## 10. Risks & open questions

- **Overlap with Quarkus Dev UI.** The source-swapped runtime panels (Config, Health, Mappings, Scheduled, …) duplicate
  Quarkus's built-in Dev UI. BootUI's net-new value on Quarkus is the **advisor + scoring + agent (MCP) loop** — which is
  also the most portable part. Lead with it; treat generic runtime panels as table stakes.
- **Build-time augmentation effort.** A Quarkus extension (runtime + deployment + `@BuildStep`s) is more involved than a
  Spring auto-configuration. Phase 0/1 should validate the route + dev-mode wiring early.
- **Reactive capture fidelity.** Vert.x-based request/exchange/SQL capture must be verified to match the servlet panels'
  detail (timing, headers, correlation). Live Activity nests id-stamped SQL/exceptions/security events with or without
  tracing; an optional OpenTelemetry trace supplies another tier. The request profile includes those exact ids and
  the agent's propagated tier when available, but not servlet-only fallbacks. Spring's
  time-window/thread-based tiers lean on servlet thread-per-request serving-thread identity that the Vert.x model has no
  equivalent for, so they remain deliberately unported (§5.3 has the detailed reasoning).
- **Module naming & coordinates.** New shared/adapter modules keep `com.julien-dubois.bootui:*` coordinates and
  `io.github.jdubois.bootui.*` packages; the Quarkus extension follows Quarkus's `runtime` / `deployment` convention.
- **Docs & checks.** The Quarkus application advisor is backed by `docs/QUARKUS-ADVISOR-CHECKS.md` and the Quarkus
  Security advisor by `docs/QUARKUS-CHECKS.md`, mirroring the existing
  `*-CHECKS.md` files. The feature guides already carry platform-specific availability, and `CONTRIBUTING.md` and
  the path-scoped instructions document the Quarkus sample and its e2e suite.

## 11. Appendix — full panel disposition

`Port` = ships from shared code · `Adapt` = swap data source via SPI · `Rebuild` = reimplement capture ·
`Replace` = Quarkus-native panel · `Drop` = intentionally not applicable · `Not yet` = not currently shipped.

| Panel               | Tier        | Quarkus | Shared component                 | Quarkus adapter / reason                    |
| ------------------- | ----------- | ------- | -------------------------------- | ------------------------------------------- |
| Memory              | as-is       | Port    | JVM memory reader                | —                                           |
| Live Memory         | as-is       | Port    | JVM memory reader                | —                                           |
| JVM Tuning          | as-is       | Port    | JVM flags reader                 | —                                           |
| Heap Dump           | as-is       | Port    | HotSpotDiagnostic reader         | —                                           |
| Threads             | as-is       | Port    | ThreadMXBean reader              | —                                           |
| Metrics             | as-is       | Port    | Micrometer reader                | Native `Supplier<MeterRegistry>` bean lookup |
| Hibernate           | as-is       | Port    | Hibernate advisor engine         | Optional `JpaMetamodelReader` plus native unit observations |
| Hibernate Statistics | as-is      | Port    | `HibernateStatisticsService`     | `HibernateStatisticsProvider` (same Hibernate ORM capability gate as the Hibernate advisor) |
| Database            | as-is       | Port    | Database advisor rule engine     | `QuarkusDatabaseAdvisorDataSourceProvider` (Agroal qualifier names read reflectively, positional fallback; SQL Trace wrapper de-duplicated to its physical pool; the JDK `javax.sql.DataSource` needs no capability gate) |
| PostgreSQL          | as-is       | Port    | `PostgresInsightService`         | Reuses Database Advisor datasource discovery; requires a PostgreSQL declaration (`db-kind=postgresql` or a PostgreSQL JDBC URL) alongside JDBC capability |
| MySQL               | as-is       | Port    | `MySqlInsightService`            | Reused JDBC datasource discovery; MySQL declaration plus JDBC capability, not a reactive client alone. Shared cached report and explicit blocking read. |
| Oracle              | as-is       | Port    | `OracleInsightService`           | (**Unreleased**) Reused JDBC datasource discovery; Oracle declaration (`db-kind=oracle` or recognized Oracle JDBC URL) plus JDBC capability. Shared pack-free cached report and explicit blocking read. |
| Dependencies        | as-is       | Port    | OSV scanner + dependency catalog | Retains `vulnerabilities` panel/API id |
| Pentesting          | as-is       | Port    | Pentesting engine                | Synthetic probes only; QS-* owns Quarkus config; Spring inventory unavailable |
| HTTP Probe          | as-is       | Port    | HTTP probe service               | —                                           |
| AI Framework        | as-is       | Port    | TelemetryStore (OTLP)            | —                                           |
| Traces              | as-is       | Port    | OTLP receiver + TelemetryStore   | —                                           |
| Runtime Insights    | as-is       | Port    | `RuntimeInsightsService`         | Same journal projection; available while `bootui.runtime-journal.enabled`; transaction observations not applicable; no application-event publications; a panel the application cannot serve is reported unavailable with its reason |
| Code Inventory      | as-is       | Port    | `CodeInventoryService`           | Available while the BootUI agent's inventory sensor records this start (dev/test) |
| Code Paths          | as-is       | Port    | `CodePathsService`               | Available while the BootUI agent's code-paths sensor records this start (dev/test); reactive and event-loop endpoints are assembly only |
| Side Effects        | as-is       | Port    | `SideEffectsService`             | Armed agent in dev/test; all nine sensors ship with the defaults and opt-ins described in §5.1; view-only, with runtime sensor buttons guarded by Java Agent policy |
| MCP Server          | as-is       | Port    | BootUI MCP server                | —                                           |
| Command Line        | as-is       | Port    | BootUI CLI endpoint              | —                                           |
| Dev Services        | as-is       | Port    | Dev Services model               | Quarkus Dev Services source                 |
| Scorecard           | equiv       | Adapt   | Client-side dashboard + `OverviewDto` | `QuarkusApplicationInfo` (chrome; scoring is client-side) |
| Health              | equiv       | Adapt   | Health mapper                    | `HealthProvider` → SmallRye Health          |
| Configuration       | equiv       | Adapt   | Config mapper + masking          | `ConfigProvider` → SmallRye Config          |
| Loggers             | equiv       | Adapt   | Logger mapper                    | `LoggerProvider` → JBoss LogManager         |
| Mappings            | equiv       | Adapt   | Mapping mapper                   | `MappingProvider` → captured Jandex JAX-RS declarations |
| Flyway              | equiv       | Adapt   | Flyway mapper                    | `FlywayProvider` → quarkus-flyway           |
| Liquibase           | equiv       | Adapt   | Liquibase mapper                 | `LiquibaseProvider` → quarkus-liquibase     |
| Scheduled Tasks     | equiv       | Adapt   | Scheduled mapper                 | `ScheduledTaskProvider` → quarkus-scheduler |
| Fault Tolerance     | equiv       | Adapt   | `FaultToleranceService` + DTO    | `FaultTolerancePolicyProvider` → SmallRye Fault Tolerance (Jandex-scanned declarations, MicroProfile config overrides, live named-breaker state) |
| Java Agent          | equiv       | Adapt   | Java agent status service        | Quarkus claims from a `STATIC_INIT` recorder in dev/test; production never claims |
| Architecture        | equiv       | Adapt   | ArchUnit engine                  | `BasePackageProvider` (rules run unmodified) |
| REST API            | **done**    | Rebuild | REST conventions engine          | JAX-RS handler-model builder                |
| Connection Pools    | **done**    | Rebuild | Pool model                       | `ConnectionPoolProvider` → Agroal           |
| SQL Trace           | **done**    | Rebuild | `SqlTraceRecorder`               | Agroal/JDBC wrapper plus Hibernate statement inspector |
| Live Activity       | **done**    | Rebuild | Journal + activity model         | Vert.x request capture; exact request-id and optional OTel trace-id correlation; journal-first feed, buffer fallback, optional JDBC persistence through `QuarkusActivityCapture`; shared messaging/mail recorders |
| HTTP Exchanges      | **done**    | Rebuild | `HttpExchangeBuffer`             | Vert.x HTTP capture filter                  |
| Exceptions          | **done**    | Rebuild | Exception model                   | log handler + Vert.x failure handler + `PreExceptionMapperHandlerBuildItem` |
| Security Logs       | **done**    | Rebuild | `SecurityEventBuffer`            | CDI security-event observer                 |
| Log Tail            | **done**    | Rebuild | `LogTailBuffer`                  | JBoss LogManager handler                    |
| Email               | **done**    | Rebuild | Email capture service            | CDI `@Observes SentMail` observer → quarkus-mailer |
| Kafka               | **done**    | Rebuild | `KafkaActivityRecorder`          | SmallRye `Outgoing`/`IncomingInterceptor` (requires the Kafka messaging connector); same recorder as Live Activity |
| RabbitMQ            | **done**    | Rebuild | `RabbitActivityRecorder`         | SmallRye `Outgoing`/`IncomingInterceptor` (`quarkus-messaging-rabbitmq` class-presence-gated); same recorder as Live Activity |
| JMS                 | spring-only | Not yet | `JmsActivityRecorder`            | Quarkus JMS capture not yet implemented; use Kafka/RabbitMQ panels |
| REST Client         | **done**    | Rebuild | `RestClientTraceRecorder`        | `Capability.REST_CLIENT_REACTIVE`-gated generated `RestClientListener` service provider → metadata-only `QuarkusRestClientTraceFilter`; URI sanitization, status-0 transport failures, trace correlation, SSE/actions, and absent-extension type exclusion |
| WebSockets          | **done**    | Rebuild | `WebSocketService`               | Build-time Jandex capture of `@WebSocket` endpoints into a synthetic `QuarkusWebSockets` bean plus live `OpenConnections`/`@Open`/`@Closed` session tracking (`quarkus-websockets-next` class-presence-gated, absent-extension type exclusion); metadata only — no message-interception SPI, so no frame capture |
| Spring              | **done**    | Replace | Scanning engine                  | new `Quarkus` advisor ruleset               |
| Cache               | **done**    | Replace | Cache model                      | `CacheProvider` → quarkus-cache             |
| Beans               | **done**    | Adapt   | Beans service                    | `BeanProvider` → live Arc inventory plus captured injection edges; no defining resources or Spring Conditions |
| Profile Diff        | **done**    | Adapt   | Config service                   | `ConfigProvider` → SmallRye profiles        |
| Security            | **done**    | Replace | Quarkus security ruleset         | Quarkus-native checks (OIDC/auth/TLS/CORS/annotations); see QUARKUS-CHECKS.md |
| GraalVM             | **done**    | Drop    | —                                | Quarkus native-first; `NOT_APPLICABLE`      |
| CRaC                | **done**    | Drop    | —                                | Spring lifecycle-specific; `NOT_APPLICABLE` |
| Spring DevTools     | **done**    | Drop    | —                                | Quarkus live reload built in; `NOT_APPLICABLE` |
| Conditions          | spring-only | Drop    | —                                | no runtime conditions report                |
| Startup Timeline    | spring-only | Drop    | —                                | not applicable: build-time augmentation, no runtime per-step buffer |
| Spring Security     | spring-only | Drop    | —                                | Elytron/OIDC, different model               |
| Spring Data         | spring-only | Drop    | —                                | Panache, different model                    |
| HTTP Sessions       | spring-only | Drop    | —                                | reactive/stateless stack                    |
| Transactions        | spring-only | Drop    | —                                | `TransactionExecutionListener` has no Narayana/CDI-interceptor equivalent |

<a id="quarkus-4"></a>

## 12. Additive Quarkus 4 support

### Generation and distribution choices

| | Quarkus 3 | Quarkus 4 |
| --- | --- | --- |
| Runtime / deployment | `bootui-quarkus` / `bootui-quarkus-deployment` | `bootui-quarkus-4` / `bootui-quarkus-4-deployment` |
| Java class-file minimum | 17 | 21 |
| Independent root property | `quarkus.platform.version` | `quarkus4.platform.version` |
| Build baseline | 3.40.2 LTS | 4.0.1, initially non-LTS |
| Declared core range | 3.33+ within 3.x | 4.0.0+ within 4.x |

The new runtime/deployment coordinates remain under `com.julien-dubois.bootui` and use the same BootUI release train.
Only those two new modules are distribution artifacts; neither generation's parent, fixtures, or sample is published.
Do not combine adapters or use the old extension's future-major warning as evidence of Quarkus 4 support.
An invalid graph can fail framework linkage before BootUI's build step can diagnose it.

The Java namespace is `io.github.jdubois.bootui.quarkus4`; shared behavior remains in the engine/SPI.
The Vue artifact, immutable DTOs, REST paths, MCP tool schemas, CLI commands, and `quarkus` platform discriminator are
unchanged. The §5 JVM availability limits still apply: no new Spring-only panels, native Java agent, Dev UI embedding,
GraalVM-readiness advisor, or CRaC support is implied.

### Migration and advisor semantics

The [version-specific release announcement][q4-release] and [pinned migration guide][q4-migration] describe Java 21,
Jackson 3, Vert.x 5, CDI 5, Jakarta REST 4, SmallRye Config 4, and the new persistence stack.
The stable Quarkus **4.0.1** [BOM][q4-bom] manages Hibernate **8.0.0.CR2** and Jakarta Persistence **4.0.0-M8**;
Quarkus core **4.0.0** [pins][q4-minimum-pom] ORM **8.0.0.CR1**. A stable platform does not make its managed
candidates/milestones final releases. The sample's optional Quarkiverse LangChain4j **2.0.0** is a separate
Quarkiverse extension, aligned with LangChain4j core **1.24.0**, outside the Quarkus platform BOM.

Two removed configuration keys must not retain Quarkus 3 fallback semantics:
`quarkus.hibernate-orm.database.generation` and `quarkus.hibernate-orm.log.bind-param`.
Quarkus 4 reads `schema-management.strategy` and `log.bind-parameters`, including named units.
Legacy declarations can be reported as removed/ignored but must not hide destructive schema actions or invent binding logs.

The Quarkus 4 security snapshot also ignores removed `quarkus.oidc[.<tenant>].tls.verification` and
`quarkus.oidc-client[.<client>].tls.verification` declarations. They cannot establish disabled verification or an
insecure endpoint. Current TLS-registry settings and plain-HTTP OIDC endpoints remain assessed. CORS reads
`quarkus.http.cors.enabled`; the removed `quarkus.http.cors` root neither enables CORS nor overrides the current key.
Quarkus 3's legacy behavior is unchanged; see [Quarkus security checks](QUARKUS-CHECKS.md). The shared `SEC-WS-001`
WebSocket origin review behaves as on Quarkus 3: present WebSockets Next endpoints limit coverage without a finding,
and absent endpoints are not applicable.

Hibernate applicability follows the actual ORM and unit metadata. On ORM 8, HIB-MAP-027's old
`@GenericGenerator` deprecation advice is not applicable, not a conclusive pass; its ID stays reserved.
Persistence 4 to-one defaults and direct/repeated Jakarta fetch overrides are resolved from verified unit metadata.
Missing defaults remain incomplete evidence, not guessed eager/lazy settings. See the maintained
[Hibernate check catalog](HIBERNATE-CHECKS.md) for rule-specific semantics.

ORM 8 reads a graph-free Jakarta `@Fetch(batchSize = …)` only for named-graph contributions, so it does not batch
default collection loading. HIB-FETCH-002 therefore still reports such a collection; `@BatchSize` or a default batch
fetch size satisfies it.

A semantic audit of all 149 active application, security, and Hibernate rules on both 4.0.1/ORM 8.0.0.CR2 and the
4.0.0/ORM 8.0.0.CR1 minimum classified 79 as unchanged, 34 as version-dependent, 11 as corrected, and 15 as
inapplicable. No defect remains confirmed. Ten rules first lacked direct evidence for their exact Quarkus 4
combination; each now has a real-boot fixture under `bootui-quarkus-4-integration-tests`, and no contradiction was
found:

| Rules | Verifying fixture | Remaining limits |
| --- | --- | --- |
| QS-DEV-002, QS-DEV-003 (Swagger/GraphQL and SmallRye Health UI always included) | `security-exposure` boots the real Swagger, GraphQL and Health UIs: unprofiled and `%prod` `always-include` declarations are reported, `%dev` and `%prod`-disabled ones are not. | Test mode serves every UI regardless of `always-include`, so the rules read declarations, not served pages. |
| QS-MSG-001 (messaging credentials without an encrypted protocol) | `security-exposure` declares a real `smallrye-kafka` channel with SASL credentials over `SASL_PLAINTEXT`, over the default protocol, and over `SASL_SSL`; the password never reaches the scan JSON. | No broker is contacted; managed Kafka connectors are not covered. |
| HIB-MAP-024 (`@Lob` on PostgreSQL), HIB-CONFIG-020 (Oracle JDBC fetch size) | `hibernate-live` scans one model on H2 (no finding), then in CI on PostgreSQL 18 and Oracle Database Free 23 containers, with the fetch size unset, above the driver default, and at the default of 10. | Other database versions are not exercised. |
| HIB-ENTITY-011 (Kotlin data-class entities) | `hibernate-kotlin` compiles its entities with the real Kotlin compiler and the JPA no-arg and all-open plugins. | JVM only, with the root POM's single `kotlin.version`. |
| HIB-CACHE-001 to HIB-CACHE-004 (second-level cache coverage and strategies) | `hibernate-cache` scans positive and control mappings, compares the setting with the real `SessionFactory`, runs entity, natural-id and concurrent mutation workloads, and proves the rules are skipped with the cache disabled. | One node with the local JCache provider on H2: no clustered or Infinispan cache and no `TRANSACTIONAL` strategy. |

The `security-exposure` fixture found one defect, which also affected Quarkus 3. Every Dev Services-capable extension
(JDBC, Kafka, Redis, Keycloak, and so on) registers Dev Services configuration sources, usually empty. The security
snapshot treated them as uninventoried custom sources and left eleven rules, including QS-DEV-002, QS-DEV-003 and
QS-AUTH-001, unknown. Both adapters now accept those sources in the inventory and never read the values they provision
for the dev/test runtime as application declarations. A rule that needs a provisioned value, such as QS-OIDC-006 when
the application declares only `quarkus.oidc-client.client-id` and Keycloak supplies a plain-HTTP server URL, stays
unknown with the reason "Dev Services provisioned value" instead of reporting a finding. An application expression
over a provisioned value, such as `quarkus.oidc-client.auth-server-url=${quarkus.oidc.auth-server-url}` or a tenant's
`${keycloak.url}/realms/partner`, still declares its key, but its expanded value is the dev stand-in: the rules that
read that value (QS-TLS-004 for an identity-provider location) stay unknown, and presence-based rules are still
evaluated. References are followed as SmallRye Config expands them, with its own parser, through nested and composed
names, and into a default only when its key is absent; an expression too large or too deep to follow, or a name
composed from a secret handler's output, which BootUI never decodes, counts as provisioned. SmallRye reads a declared
expression it cannot expand, such as `${keycloak.url}/${idp.realm}` without `idp.realm`, as absent; BootUI keeps that
key's rules unknown instead of treating it as undeclared. A tenant whose
`application-type` is derived this way, or is otherwise unreadable, is not taken as the
`service` default: QS-OIDC-001, QS-OIDC-002, QS-OIDC-003 and QS-OIDC-005, which depend on the tenant type, stay
unknown for it. A Dev Services identity
provider (any provisioned `quarkus.oidc.*` value; a provisioned `quarkus.oidc-client` only acquires outbound tokens and
does not count) still keeps QS-AUTH-001, QS-AUTHZ-001 and QS-AUTHZ-004 unknown, because the snapshot cannot tell
whether production declares one; it is not taken as a declared tenant. It does not hide declared public clients: a
declared web-app tenant with neither a client secret nor PKCE is reported under QS-OIDC-003, unless Dev Services
supplies that tenant's credentials, which leaves the rule unknown.

`BootUiQuarkusSecurityDevServicesOidcTest` boots the container-free OIDC Dev Service in the `security` fixture on
both stacks. It found a second defect, which also affected Quarkus 3: because a provisioned tenant is not taken as
declared, the rules scoped to active tenants passed without evidence, so a local `quarkus.oidc.token.issuer=any`
went unnoticed whenever Dev Services supplied the server URL. When Dev Services provisions a tenant (its
`auth-server-url`, `public-key`, `provider` or `certificate-chain` keys), QS-OIDC-001 to QS-OIDC-005 and QS-TLS-004
can no longer pass, and the scan records the reason "Dev Services identity provider provisioning"; on Quarkus 3 the
same applies to QS-DEV-001 and QS-TLS-005, which read the legacy tenant-scoped `tls.verification` setting. A
violation proven by a declared tenant or setting is still reported; without one, the rule is unknown. An insecure
setting the application explicitly declares for a provisioned tenant is evaluated too: `token.issuer=any` reports
QS-OIDC-004, and `token-state-manager.encryption-required=false` on a tenant declared as a web app reports QS-OIDC-005;
on Quarkus 3, `tls.verification=none` reports QS-DEV-001 and `tls.verification=certificate-validation` reports
QS-TLS-005. Rules that depend on a missing setting, such as an audience, a client secret or PKCE, stay unknown,
because Dev Services may supply other keys of that tenant. A marker declared only for another profile, such as
`%prod.quarkus.oidc.auth-server-url`, whose active value Dev Services supplies, identifies the provisioned tenant
rather than a declared one, and does not hide violations proven by other tenants. A provisioned `quarkus.oidc-client`
alone does not affect tenant rules. The fixture also proves that the provisioned plain-HTTP URL is not reported as an
insecure identity provider and never reaches the scan JSON, and that a `token.issuer=any` declared for the provisioned
tenant is reported under QS-OIDC-004 while the other tenant rules stay unknown.

### JVM evidence

This is an implementation snapshot, not a release certificate:

| Executed scope | Evidence |
| --- | --- |
| Full runtime tests | 981 passed |
| Full deployment tests | 124 passed, including actual agent reload |
| Base HTTP/contract fixture | 385 discovered, no failures; 10 availability skips |
| Sixteen optional fixture modules | 106 passed, zero skips; separate positive MySQL execution |
| Four rule-evidence fixture modules | 29 passed, zero skips; separate positive PostgreSQL and three Oracle executions |
| Latest focused Hibernate selection | 475 engine, 46 Quarkus 4 runtime, 2 deployment tests passed, zero skips; six real metadata/default/override cases |
| Real Hibernate browser class plus scoring regressions | 12/12 passed across repeated runs |
| Removed OIDC TLS / CORS source correction | Three regressions failed before the fix; 59 provider tests plus one unchanged declaration-control test passed on each of 4.0.1 and 4.0.0, zero skips |

The security correction was compiled on 4.0.1 and executed against 4.0.0 with the **same baseline-compiled class
bytes**, without recompilation. This is focused changed-source evidence, not a rebuilt full runtime/deployment
artifact or a completed distribution/native acceptance gate.

Actual REST/MCP execution exposed an overwritten connection-close handler in the original streaming binding.
The corrected suspended REST lifecycle uses asynchronous `ServerHttpResponse` writes instead of a competing blocking
output stream. Immediate cancellation and sibling HTTP/2 streaming isolation pass on the **same physical connection**;
these results are JVM transport evidence, not native evidence.

Quarkus 4 browser acceptance **with and without the BootUI agent** has passed, with documented skips.
The final full Quarkus 3 normal/agent and affected Spring MVC/WebFlux/custom-path browser matrix also passed:
1,283 passing cases, 40 documented capability, agent, and scheduled-live-test skips, and no failures or retries.
Baseline-built artifacts also passed actual minimum-version consumers, wrong-generation/dual-adapter controls,
signed distribution rehearsal, and cross-stack JVM API conformance on the applicable Java 17, 21, and 25 runtimes.
The Java 17 baseline and complete mixed-generation Java 25 coverage reactor also pass, retaining Java 17
bytecode for the existing modules and Java 21 bytecode for Quarkus 4.
These results do not imply publication or native certification.

### Local native console

Quarkus 4 native executables exclude BootUI by default, as Quarkus 3 ones do. The build-time
`bootui.native-console.enabled=true` compiles in a local diagnostic console. It activates only when the executable
receives `bootui.enabled=ON` and a `local` profile as runtime system properties or environment variables.
File-backed values, expressions, invalid modes, and any `prod` or `production` effective or parent profile keep it
dark; the decision is frozen at startup. Packaged JVM production stays dark, and BootUI never changes the host
listener binding. The [setup guide](setup/quarkus.md#quarkus-4-local-native-console) gives the recipe.

A native capability is declared available only after its positive contract executes; JVM availability and a shell
returning 200 are insufficient. Nineteen panels have that evidence: Overview, Health, Configuration, Profile Diff,
Loggers, Beans, Mappings, connection pools, Traces, Log Tail, Exceptions, HTTP Exchanges, HTTP Probe, SQL Trace,
MCP Server, CLI, Activity, AI, and Dependencies. Their ordinary capability and panel policies still apply. Six
JVM diagnostics (Threads, Heap Dump, Live Memory, JVM Tuning, Memory, and Runtime Insights) are unsupported, the
four Java agent panels are not applicable, and every other panel, including Hibernate, reports that it is not yet
supported natively.

Continuous integration compiles and runs this console in five jobs with GraalVM Community JDK 25: JDBC and
Hibernate ORM/Validation fixtures on Linux x86-64 and Linux ARM64, and the JDBC fixture on macOS ARM64, whose 7 GB
CI runner cannot fit the Hibernate fixture's native-image build. The Build workflow runs the Linux x86-64 jobs on
every change; the daily Cross-platform workflow runs the ARM64 jobs, and maintainers run it manually on the release
commit. Each job builds included, excluded, and packaged-JVM variants and requires every case to pass:

- activation denials for file-only, expression, missing `ON` or `local`, production, and parent profiles;
- spoofed opt-ins against the excluded and packaged-JVM variants;
- localhost, policy, read-only, and disabled-panel safety;
- positive panel, MCP, CLI, stream, HTTP probe, and HTTP/2 multiplexing contracts;
- the ORM and Validation contracts in the Hibernate fixture.

This is bounded fixture evidence, not certification of every capability in every application. An earlier macOS
ARM64 smoke also ran the core Quarkus 4.0.0 minimum with unchanged signed 4.0.1-baseline artifacts, the released
CLI, and Chromium checks of secret masking, unavailable Hibernate controls, and correlated JDBC activity without
page-triggered writes or external requests.

Native ORM session recording does not make the Hibernate panel available: ORM feed and request-profile evidence
remain hidden while their owning Hibernate panel is unavailable or disabled. The native fixture checks real
default-unit session recording separately from that visibility policy and preserves named-unit host listeners.

### Dev UI assessment

This assessment uses **tagged Quarkus 4.0.1 source**, not an assumption that every Dev UI feature is new or exercised:

| Capability | What the source establishes |
| --- | --- |
| Existing Dev UI | Extension cards/pages/actions, configuration/endpoints, continuous tests, and Dev Services predate Quarkus 4; `CardAction` exists in [3.40.1][q3-card-action]. |
| New Observability dashboard | The [local-development processor][q4-observability] contributes one cross-extension page only when telemetry signals exist. |
| Metric/trace cards and export | The [dashboard source][q4-dashboard] composes available signal/metric cards, distinguishes metric sources, and exports CSV. Grafana export is conditional on supported, unambiguous Prometheus naming; it does not configure an exporter. |
| JSON-RPC API migration | The old `io.quarkus.devui.spi.JsonRPCProvidersBuildItem` is [deprecated][q4-jsonrpc] in favor of `io.quarkus.devjsonrpc.spi.JsonRPCProvidersBuildItem`. Older guide examples are not the API authority. |
| Dev MCP | The [tagged guide][q4-dev-mcp] marks it experimental and recommends Quarkus Agent MCP for upstream agent integration. It is separate from BootUI MCP. |

Dashboard meter selection controls its own sampling, not the host's exporter configuration. SPI presence or a
forward-looking live-count field does not establish a supported BootUI integration. BootUI contributes no automatic
bridge, telemetry cards, exporter/processor replacement, or embedded Vue page.

**Clean JVM coexistence is verified on 4.0.1.** Four parentless applications passed real Chromium checks without
CSP bypass or server-policy weakening:

| BootUI | Telemetry | Observed result |
| --- | --- | --- |
| Present | Present | BootUI and Dev UI coexist; real trace/metric cards, CSV/Grafana export controls, and host Prometheus are available. |
| Absent | Present | Dev UI retains the same telemetry cards/export controls and Prometheus; BootUI routes return 404. |
| Present | Absent | BootUI and ordinary Dev UI remain available; no Observability dashboard or Prometheus endpoint. |
| Absent | Absent | Ordinary Dev UI remains available; no BootUI routes, Observability dashboard, or Prometheus endpoint. |

With both enabled, three identified host requests produced three distinct trace IDs and exactly one BootUI HTTP
capture per request. BootUI excluded its own requests from its trace/exchange buffers; the host's independent Dev UI
telemetry could still observe BootUI API requests. No exporter replacement or duplicate host-request capture was
observed in this fixture. Export **controls** rendered; this does not certify downloaded export contents or Grafana imports.

All four cells had no JavaScript errors or external application/telemetry requests, but upstream Dev UI fetched its
Inter font from `fonts.googleapis.com` and `fonts.gstatic.com`. This is **not zero external browser traffic**.
The earlier full-sample CSP-bypass diagnostic is not part of this passing evidence; restrictive host policies may still
block Dev UI and must not be weakened merely to make a check pass. Dev MCP bridging, native behavior, and every
application's telemetry configuration are outside this bounded matrix.

BootUI's separate value is its shared advisors, bounded correlated runtime evidence, and cross-stack MCP/CLI contract.
Dev UI embedding or exposing BootUI through Dev JSON-RPC/Dev MCP requires a separate design, not automatic migration work.

[q4-release]: https://quarkus.io/blog/quarkus-4-0-released/
[q4-migration]: https://github.com/quarkusio/quarkus/wiki/Migration-Guide-4.0/ad3207a2f1a93ba07ec04a862f888701455b624f
[q4-bom]: https://repo.maven.apache.org/maven2/io/quarkus/platform/quarkus-bom/4.0.1/quarkus-bom-4.0.1.pom
[q4-minimum-pom]: https://github.com/quarkusio/quarkus/blob/4.0.0/pom.xml
[q3-card-action]: https://github.com/quarkusio/quarkus/blob/3.40.1/extensions/devui/deployment-spi/src/main/java/io/quarkus/devui/spi/page/CardAction.java
[q4-observability]: https://github.com/quarkusio/quarkus/blob/4.0.1/extensions/devui/deployment/src/main/java/io/quarkus/devui/deployment/observability/ObservabilitySectionProcessor.java
[q4-dashboard]: https://github.com/quarkusio/quarkus/blob/4.0.1/extensions/devui/resources/src/main/resources/dev-ui/qwc/qwc-observability-dashboard.js
[q4-jsonrpc]: https://github.com/quarkusio/quarkus/blob/4.0.1/extensions/devui/deployment-spi/src/main/java/io/quarkus/devui/spi/JsonRPCProvidersBuildItem.java
[q4-dev-mcp]: https://github.com/quarkusio/quarkus/blob/4.0.1/docs/src/main/asciidoc/dev-mcp.adoc
