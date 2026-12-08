# Known limitations

This page lists what the delivered code does not do, or does only in part, so you can tell a gap from a healthy result.
Unavailable panels, checks, and measurements report their reason; an empty result is not proof of complete coverage or
safety.

Items marked **deferred** are not implemented in the current code. They are not promises for a later release.

## Durable runtime journal

- **Persistence is optional SQL storage and requires the runtime journal.** It is off by default. The journal must
  remain enabled and open, and an available JDBC datasource/driver and write privileges are required. The three
  `<prefix>_runs`, `<prefix>_events`, and `<prefix>_details` tables are owned independently of the legacy
  `bootui_activity` table; there is no migration or import.
- **The pending and in-flight tails are volatile.** A process crash can lose accepted events before their durable
  watermark advances. Queue overflows drop and count events. A checkpoint proves acknowledged event bytes, not a
  completed final flush or complete auxiliary detail set. The live journal status and stored run metadata distinguish
  durable-capture drops from the runtime journal's own admission drops; readers mark both as incomplete evidence.
- **History is bounded and can be partial.** Runtime retention, event/byte read bounds, panel gating, dropped source
  events, compaction, clear operations, missing safe details, and an interrupted run can all qualify a historical
  profile or Runtime Insights report. Historical projection cannot consult the current BootUI agent.
- **`Clear recording` is scoped to the current run.** It clears hot evidence immediately and schedules durable deletion
  through the clear boundary. A database failure can leave acknowledged durable rows visible; the volatile rows are
  not restored and previous runs are not cleared.
- **One SQL store supplies one global ordering.** Instances sharing a namespace/application use a transactional
  `globalSequence`. Their Live Activity feed does not broadcast SSE across processes, so readers that need other
  writers' newest rows poll the head and use cursors/origins to page and deduplicate.
- **Cross-namespace reads are disabled by default.** The server refuses them unless
  `bootui.activity.persistence.reader-archive-cross-namespace=true`. Archive reads go through the running
  application; the CLI has no offline archive commands. Reads still never create or modify schema and never reveal raw
  values withheld at write time.
- **Only SQL is supported today.** ClickHouse is the preferred fully open-source future columnar/non-RDBMS candidate.
  Kafka, OpenSearch, and graph databases are not alternatives in the delivered feature: Kafka is a transport, the
  current contract does not need an index cluster, and correlations are a bounded sequence/owner model rather than an
  arbitrary graph.

## Runtime Insights

- **Agent defaults omit several kinds; the browser shows every retained observation.** The compact MCP/CLI default
  leaves out `route-time-breakdown`, `exception-hotspots`, `connections-per-request`, `ai-usage-by-route`,
  `repeated-selects`, `lazy-sql-after-handler`, `split-transaction-writes`, `unbatched-write-loop`,
  `readonly-candidate-transaction`, `framework-warnings-by-route`, `anonymous-data-reach`, `connection-reacquisition`,
  `paged-without-order`, `slow-flush`, and `pool-demand` (**Unreleased change:** `pool-demand` is added after the latest
  release). Use an agent query naming a kind or route, or `all`, to include them.
  Browser search and Topic only narrow the complete list. Every row is a fact to verify against the code before acting
  on it, not a confirmed defect.
- **`pool-demand` (**Unreleased** — not in the latest release) observes logical checkouts of this JVM's traced
  `DataSource` proxies only.** Direct driver connections, untraced pool borrowers, other application replicas, and
  external connection poolers such as PgBouncer are outside visibility. Its FIFO replay approximates HikariCP's
  `ConcurrentBag` and Agroal's handoff, and when the database runs on loopback or a local container, shared host CPUs
  contribute to any fitted USL coherency stretch.
- **`slow-flush` measures the time in Hibernate's flush callbacks against a fixed 100 ms.** It excludes the statements the journal recorded a flush executing but includes a wait for a pooled connection or a statement preparation inside it, and a persistence context that is slow to flush only on a cold or loaded host, such as a garbage-collection pause inside the flush, counts too. A Hibernate session that executed no statement and flushed nothing is not recorded, so auto-flush checks alone in such a session are not counted. It needs three such requests of a route, so a route with fewer is silent. A flush time that is mostly auto-flushes may also be reported by `orm-auto-flush`, which counts only auto-flushes that wrote, and the flush timeline keeps only a session's first 16 flushes while the totals include all.
- **`connection-reacquisition` counts Hibernate's acquisition callbacks**, not the pool's borrow count or how long a
  connection was held. JTA and `DELAYED_ACQUISITION_AND_RELEASE_AFTER_STATEMENT` connection handling legitimately
  re-acquire per statement, and work Hibernate runs on a connection of its own, such as a table-based identifier
  generator, counts too. Spring's JPA vendor adapter and stock Quarkus make a session hold its connection until it
  closes, so those sessions show one acquisition of the main connection unless `hibernate.connection.handling_mode` says otherwise. Its call sites
  need recorded transactions, so Quarkus keeps the count without them.
- **`unbatched-write-loop` counts executions, not what the database did with them.** It reports a write shape run ten
  times or more with a JDBC batch size of one, within one transaction when transactions are recorded. An execution
  whose batch size the journal does not know, or that Hibernate on Quarkus only prepared, is never counted as
  unbatched, and a driver that rewrites a batch is not visible. Writes outside every recorded
  transaction each autocommit and are counted together per request, with or without other transactions in it.
- **Side Effects rows stay in their own panel**, not a dedicated Runtime Insights observation kind. Their keys also
  feed run comparison. Runtime Insights does use other agent evidence, such as `changed-code-not-executed`,
  `work-after-response`, and synchronous handler timing.
- **Kafka Streams processing is not recorded** on any stack. Producer sends and listener executions are. Runtime
  Insights names this first among its limitations whenever Kafka Streams is on the classpath, as it does R2DBC.
- **Non-JDBC data stores are not recorded** on any stack: Redis, MongoDB, and similar commands do not enter the journal,
  so `repeated-selects` and the runtime model do not cover them.
- **Many narrower observations are deferred**, such as retry amplification and cache effectiveness (**Unreleased
  change:** datasource-level `pool-demand` is delivered after the latest release; per-route pool pressure remains
  summarized inside `pool-demand`'s detail rows rather than a separate observation kind). Virtual-thread pinning has no
  Runtime Insights observation kind; the opt-in
  [JFR profile](features/runtime-insights.md#jfr-profile) reports pinning counts, durations, and frames per route.

## Spring WebFlux

See [WebFlux design notes](WEBFLUX-SUPPORT.md) for the panel-by-panel detail.

- **R2DBC statements are not recorded.** Only JDBC statements are, so on an R2DBC application SQL Trace stays empty, the
  Runtime Insights checks that read SQL, such as `repeated-selects`, `connections-per-request`, and `safe-method-dml`,
  report `UNAVAILABLE`, and no SQL time appears in `route-time-breakdown`. R2DBC capture is deferred.
- **`readonly-candidate-transaction` judges a transaction by its thread's work, within the retained window.** Hibernate
  work belongs to a transaction by what its begin thread did until it completed, since a session starts before the
  transaction and ends after it. A JTA or reactive transaction is not judged. A write that SQL Trace does not record,
  inside a function a query calls, or to something that is not a database is not seen, and a method that writes only for
  some inputs is held back only while an execution that wrote is retained: a method it names is a fact to verify
  against the code, not a proof.
- **`paged-without-order` reads SQL text, not what the database returns.** It does not report the first page of a
  pageable query filtered only by equalities (unless it has an offset, a bound one included), a literal limit of one, or a statement it cannot read: SQL Trace's
  shortened text, a statement longer than the scan limit, a string or quoted name that holds a backslash, Oracle `q'...'`
  strings, a `#` that may be a PostgreSQL operator or a name's suffix rather than a MySQL comment, a `/*! ... */` or
  `/*M! ... */` comment, several statements, or a `LIMIT`, `TOP`, or `FETCH` count that is not a plain number or bind.
  Oracle `ROWNUM` wrappers are not read. A bound limit cannot be known to be one row, so a `findFirstBy...` or jOOQ
  `limit(1)` over a filter with `IS NULL`, `IN`, or a function is reported. A row is a fact to verify, since the rows
  may be arbitrary on purpose.
- **`route-time-breakdown` has no handler or response phase.** It times authentication and the recorded calls; the
  rest of a request's time is reported as unattributed, never as application code.
- **A reactive transaction has no thread-bound context.** A `ReactiveTransactionManager`'s transactions are recorded
  without a parent transaction or isolation level, and `transaction-across-remote-call` and `split-transaction-writes`
  place one in a request only when its pipeline carried the request's context to the thread it began on.
- **`lazy-sql-after-handler` does not apply**, and WebSocket frames and the HTTP Sessions panel are unavailable.

## Quarkus

See [Quarkus design notes](QUARKUS-SUPPORT.md) for the panel-by-panel detail.

- **Quarkus generation and native support are separate decisions.** The published Quarkus 3 path remains unchanged,
  and its native executables exclude BootUI. Quarkus 4 uses a separate Java 21 adapter; see its
  [publication status and evidence](QUARKUS-SUPPORT.md#quarkus-4). Its native executables stay dark unless built with
  `bootui.native-console.enabled=true` and started with a runtime `ON`/`local` opt-in. That
  [local native console](QUARKUS-SUPPORT.md#local-native-console) serves only the panels whose native contracts
  executed; the rest report unavailable, and JVM results are not native evidence.
- **Dev UI coexistence is bounded JVM evidence.** On Quarkus 4, all four clean 4.0.1 telemetry/BootUI Chromium cells passed without
  CSP bypass or server-policy changes. Upstream Dev UI still fetched its Inter font from Google Fonts; the result does
  not establish zero external browser traffic, Dev MCP bridging, native behavior, or compatibility with every host CSP.
- **52 of the 62 panels ship.** GraalVM, CRaC, Conditions, Startup Timeline, HTTP Sessions, Spring Data, Spring Security,
  Spring DevTools, and Transactions do not apply to Quarkus; JMS is not available yet.
- **No transaction capture.** SQL statements carry no transaction id, and `transaction-across-remote-call`,
  `split-transaction-writes`, and `readonly-candidate-transaction` are unavailable. `connection-reacquisition` keeps its count without call sites.
- **Hibernate ORM statement inspection observes preparation, not execution.** Rows stay visible and qualified, but
  do not establish execution counts or batching (`unbatched-write-loop` counts only executed JDBC writes), touched tables, N+1 queries, or event-loop blocking. ORM session metrics can
  supply aggregate SQL time to `route-time-breakdown`, not prove which inspected statement executed; plain JDBC
  executions are timed and counted even at zero duration.
- **No cache events and no WebSocket frames.** `quarkus-cache` exposes no access listener.
- **`route-time-breakdown` has no authentication phase**, run-start facts are a live-reload total without steps, and
  application events are recorded on the observer side only.
- **The Java agent runs in dev and test modes only**, never in native mode or in production (`LaunchMode.NORMAL`).

## Spring MVC and Spring WebFlux

- **No application events beside the application's own event multicaster.** BootUI records application events as the
  context's `applicationEventMulticaster`, and backs off when the application defines its own, as Spring Modulith's
  event publication registry does. Then no application event is recorded, `transactional-listener-skipped` and
  `after-commit-writes` report `UNAVAILABLE`, and change impact and run comparison say so.

## Spring MVC

- **Executors that are not beans keep no request link** without the BootUI agent: an executor an `AsyncConfigurer`
  creates without `@Bean`, a `FactoryBean`'s product, a `SimpleAsyncTaskScheduler`'s tasks, and a
  `VirtualThreadTaskExecutor`. The application's executor and scheduler beans, and a pool another executor bean wraps,
  are followed (also on WebFlux), including a task one of a request's tasks hands on to them. A periodic or cron task
  belongs to the request that scheduled it on its first run only.
- **CPU on virtual threads** is not read by the per-request scope readings; use the opt-in JFR attribution (**Profile
  resources**) for it.

## MCP

- **A legacy cancellation can reach another client's call.** MCP 2025-06-18 over HTTP has no sessions, and clients
  number their request ids from 0 per connection. A late `notifications/cancelled` from one client, sent after its own
  call finished, cancels another local client's in-flight `tools/call` that uses the same id; that call's progress
  stream then ends with no response. Two calls in flight with the same id are never cancelled. BootUI does not add an
  `Mcp-Session-Id`, which would change MCP 2025-06-18's bytes. See [AI agents](AI-AGENTS.md#protocol-eras).
- **Only `architecture_scan` and `vulnerabilities_scan` report progress**. Other tools return one JSON response;
  scans, database collection, and first-time session parsing can still take seconds or reach the execution timeout.

## The BootUI Java agent

The agent is optional: without it, every feature that does not name it works. With it, BootUI records what the
application's own code did. See [Java Agent](features/java-agent.md).

**Delivered** (since BootUI 2.0):

- the published `bootui-agent` jar, its claim lifecycle across DevTools restarts and Quarkus live reloads, and the
  **Java Agent** panel;
- executor propagation and work still running after the response (`work-after-response`);
- **Code Inventory**: executed and changed methods since the previous run, dependency use, and
  `changed-code-not-executed`;
- **Code Paths**: route trees, component-boundary timing, and the handler split of `route-time-breakdown`;
- change impact by method, and a run comparison led by code changes;
- metadata-only method probes: invocations, durations, outcomes, and request ids, never arguments or return values,
  with optional argument and return shapes, shown in the panel only: types and sizes, plus an enum constant's name and
  a string's length under `FULL`;
- runtime reach in the Dependencies advisor;
- the **Side Effects** panel with the default `network` (outbound hosts), `processes`, `files`, `blocking`, and
  `resources` (streams and sockets a request left open, `resource-not-closed`) sensors, and the opt-in `environment`, `thread-activity` (threads per request), and `thread-locals` (`thread-local-left-set`)
  sensors; `files`, `environment`, `thread-activity`, and `thread-locals` are switched on and off at run time from the
  Java Agent and Side Effects panels;
- side effects in the run comparison: hosts, file patterns, processes, and variable names new or gone since the
  previous run;
- the Exceptions panel's **Caught in application code** section, with the agent's opt-in `caught-exceptions` sensor;
- `request-input-in-sink` as opt-in Security sinks rows: request input reaching SQL text, a command, a file path, or
  an outbound URL unchanged, with query and path parameters; matching additionally requires the separate
  `bootui.agent.security-sinks.request-values=true` startup setting;
- the opt-in Security sinks JDK checks: deserialization without a filter, weak algorithms, and trust managers and
  hostname verifiers; the panels switch the `security-sinks` sensor on and off at run time too, and its request-value
  matching turns on with its own transformer, so when that transformer fails to install or its self-test fails, matching
  is off too;
- agent guidance in the MCP instructions and prompts, and the scripted "did my change run?" agent investigation.

**Deferred, not implemented:**

- caught exceptions as evidence of `errors-behind-2xx`;
- the rest of security sinks: form values in `request-input-in-sink`, and outbound URLs opened through `HttpClient` or
  `URL.openConnection`;
- side effects in change impact, and methods no longer executed on routes exercised in both runs;
- dynamic access recording.

**Limits of the agent itself:**

- JVM mode only, normally attached with `-javaagent`; the jar also has an `agentmain` entry point for an external
  attach client, but BootUI offers no self-attach property or panel control. It is unavailable in a GraalVM native image.
- Executor and thread snapshot registries each retain at most 32,768 application entries across all generations plus
  64 reserved self-test markers. Overflow leaves new submissions unowned. If a refused task object is later submitted
  under another owner after capacity becomes available, an earlier run can use that later snapshot; status warns once
  executor overflow occurred. `overflow` and `neverApplied` remain cumulative after sensor disable, until JVM exit.
- A method `NOT_TRACKED` is unknown, never evidence that it was not executed. A metadata probe is conclusive only
  after it became `active` and covered the whole reproduction window; starting one requires separate approval.
- It appends itself to the bootstrap class path, so class data sharing, AppCDS, and AOT caches stop applying outside
  the boot loader and HotSpot prints a warning. A development tool: never attach it to a production or AOT-cached JVM.

## Overhead budget

These are the targets 2.0 is measured against. The measured values are recorded in the
[release sign-off](V2-VALIDATION-REPORT.md#release-sign-off).

| Path | Budget |
| --- | --- |
| Application thread: capture into the journal | < 2 µs p99 on a reference machine; never blocks |
| Sample-app throughput, journal on versus off | Within 10 % |
| Retained journal rows | At most the smaller of 32 MB and 5 % of the maximum heap; evictions are counted |
| Java agent, default sensors claimed | Sample-app throughput within 10 % of the same scenario without the agent |
| Java agent claim | Retransformation of already-loaded classes within 1 second on Spring PetClinic |

BootUI itself, with or without the journal, is not free: on a worst-case route that answers in about 0.7 ms, the
Spring MVC sample sustains about 83 to 87 % of the throughput it reaches with BootUI off. Slower, realistic requests
dilute this cost. The 2026-10-09 journal-on/off CI benchmark measured 14.1 % lower median throughput with the journal
on for one Spring MVC sample route, against the then-current 5 % target; its 96 % distribution-free interval for overhead was
9–16 %. This is one workload, not a general application estimate. The maintainer explicitly decided to keep the
journal enabled by default despite this measured miss; see the [validation report](V2-VALIDATION-REPORT.md#release-sign-off).

On 2026-10-12 the maintainer increased the journal throughput target to 10 %, without changing the workload or
historical results. Source `58e4936` (CI run `38167277335`) measured 10.1 % overhead, with a 96.5 % interval of
8.0–12.7 %. The later source `60749f232` (CI run `38229746745`) measured **12.1 %**, with a 96.5 % interval of
8.8–16.0 %, median p99 25.81 ms on versus 23.30 ms off, and zero reported drops. It still misses the 10 % target.
The maintainer accepted this measured 12.1 % exception on 2026-10-12; that is not a throughput improvement,
a universal overhead bound, or overall release approval. The capture-p99, memory and agent budgets remain unchanged.

The synced source `b113a7216` (CI run `38251418783`) subsequently measured **16.8 % journal overhead**,
with a 96.5 % interval of 10.6–20.6 %, median p99 24.05 ms on versus 21.15 ms off, and zero reported drops.
Its runtime bytes are unchanged from `60749f232`; this difference establishes neither a code regression nor
infrastructure noise. The 10 % target remains **Not met**, and the new result must be included in overall
release sign-off rather than extending the earlier 12.1 % acceptance implicitly.
