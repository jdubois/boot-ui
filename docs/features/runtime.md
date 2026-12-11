# Runtime

> **Release status:** This page follows the current source. Items marked **Unreleased** or **Unreleased change** are not
> in the latest release.

## JVM Tuning

![BootUI JVM Tuning panel](../images/bootui-jvm-tuning.webp)

The JVM Tuning panel organizes JVM tuning into seven concise workflow tabs (**Observe**, **Startup**, **Budget**,
**GC & target**, **Bare metal**, **Kubernetes**, and **Compare**). **Observe** opens first with passive workload, GC,
and memory-accounting observations from the running JVM; **Startup** pairs the start-up check with active JVM flags;
**Budget** defines one shared process memory, platform-thread, and headroom model for **Bare metal** and **Kubernetes**
while explaining `spring.threads.virtual.enabled=true` alongside the platform-thread stack reserve; **GC & target**
evaluates garbage-collector candidates for the running or target runtime; **Bare metal** and **Kubernetes** emit
deployment-specific options; and **Compare** scores controlled before/after runs. **Unreleased change:** Compared with
the latest release, **JVM Tuning** is listed first in the **Runtime** menu, replaces the single-page calculator with
those seven workflow tabs, and lets an operator apply an eligible collector candidate from **GC & target** directly into
the **Bare metal** JVM options and **Kubernetes** `JAVA_TOOL_OPTIONS` snippet.

JVM input arguments go through the same secret masking and `bootui.expose-values` / `bootui.mask-secrets` policy as
configuration values, in the panel, the REST API, the `get_jvm_tuning` MCP tool, and the CLI. Keys stay visible and only
values are replaced. Under the default `MASKED` mode a secret-named or secret-looking value is shown as `******`,
including options of `-javaagent:`, `-agentlib:`, and `-agentpath:`, and the shell commands of `-XX:OnError` and
`-XX:OnOutOfMemoryError` are always masked. Only `FULL`, or `MASKED` with `bootui.mask-secrets=false`, shows the raw
arguments.

The bare-metal calculator partitions a target process memory budget into heap, metaspace, code cache, direct memory,
thread stacks, and headroom, then produces copyable JVM options with fixed `-Xms` and `-Xmx`. The Kubernetes calculator
uses `-XX:MaxRAMPercentage`, `-XX:MinRAMPercentage`, and `-XX:InitialRAMPercentage` in `JAVA_TOOL_OPTIONS` instead of
fixed heap sizes, and a health-probes toggle adds framework-default probe paths on the named container port `http`.
Verify those paths and that port name against your deployment.

**Unreleased:** Added after the latest release, the **Start-up check** card inside **Startup** reports
launch-level signals that make start-up slow: the JDK version,
whether classes load through the Spring Boot nested-JAR class loader, whether an AOT cache or CDS archive is requested
and actually mapped (`java.vm.info` reports `sharing`), whether the BootUI Java agent is attached, and the processors
the JVM sees. On Spring it adds global lazy initialization (from the property or set in code), JSP on embedded Tomcat
with its TLD skip patterns (`server.tomcat.servlet.additional-tld-skip-patterns`, or
`server.tomcat.additional-tld-skip-patterns` before Spring Boot 4.2), and the time to ready; Quarkus reports these as
unknown. Archive findings apply to HotSpot only, and not to a training run that writes an archive or to a JVM started
with sharing turned off. On JDK 21 and earlier, the default CDS archive can still report `sharing` after an application
archive is rejected, so the finding asks for `-Xlog:cds` to confirm. Each finding (`STARTUP-NESTED-JAR`, `STARTUP-AOT-REJECTED`,
`STARTUP-AOT-AVAILABLE`, `STARTUP-CDS-AVAILABLE`, `STARTUP-LAZY-GLOBAL`, `STARTUP-TLD-SCAN`, `STARTUP-SINGLE-CPU`,
`STARTUP-MEASURE-WITH-AGENT`) carries its evidence, a suggested change, and how BootUI confirms it. The check reads
MXBeans and system properties only and returns derived values, never JVM arguments or paths. It is served at
`/bootui/api/jvm-tuning/startup-check`, by the `get_startup_check` MCP tool, and by `bootui jvm startup`.

**Unreleased:** Added after the latest release, **Observe**, **GC & target**, and **Compare** add passive,
evidence-driven memory and garbage-collector guidance on top of the budget calculator without triggering garbage
collection, heap class histograms, safepoint thread dumps, or JFR sessions. **Observe** separates reserved,
committed, used, and container cgroup-charged memory (keeping unavailable counters `null` rather than `0`), flags
infeasible container budgets, distinguishes `-Xms == -Xmx` (which prevents ZGC heap uncommit) from
`-XX:InitialRAMPercentage == -XX:MaxRAMPercentage`, warns on snapshot-derived `MaxMetaspaceSize` caps under lazy class
loading, and separates Kubernetes `requests.memory` (scheduling and Pod QoS) from `limits.memory` (kernel OOM
enforcement). It summarizes warmup-qualified steady-state traffic, organic stop-the-world GC pauses (excluding
BootUI-initiated diagnostic collections and keeping concurrent GC cycles separate), post-reclaiming-GC live-set
estimates (including single-generation ZGC and Shenandoah major cycles with whole-millisecond JMX quantization
disclosures), Linux cgroup v2 CPU quota and throttling counters when readable, and any completed opt-in JFR resource
profile. In **GC & target**, optional target Java version, JVM distribution, CPU core, memory budget, optimization
objective (`LATENCY`, `THROUGHPUT`, `FOOTPRINT`, `BALANCED`, `DEVELOPMENT`), and latency SLO inputs are submitted explicitly via
**Evaluate target** (while unsubmitted edits show an **Unapplied edits** indicator, infeasible target budgets surface
their exact reason, and **Reset** restores observed defaults) to gate G1, ZGC (JEP 439/474/490 across Java 17, 21–22,
23, and 24+), Shenandoah (live `HotSpotDiagnosticMXBean` probe or vendor matrix across Java 17–23, 24 JEP 404, and 25+
JEP 521), Parallel, Serial, OpenJ9, and GraalVM Native Image candidates with a top-level collector verdict, a single
evaluation-basis and evidence-confidence summary, and without inventing unstated constraints or emitting unsupported
flags; clicking **Apply to Bare metal & Kubernetes** on
any supported candidate prepends its target-gated flags client-side to the **Bare metal** options and **Kubernetes**
`JAVA_TOOL_OPTIONS` tabs (while `GET /bootui/api/jvm-tuning` and `get_jvm_tuning` remain collector-free, and the UI
updates or clears applied flags if target inputs or the shared budget make them ineligible). **Compare** includes inline
optimization objective and latency SLO scoring controls and compares the current run against the previous run (kept in
memory across live reloads or persisted across full JVM restarts via `bootui.runtime-journal.baseline-file`, encoded in
summary version 16), gates on route-mix, failure-rate, profile, datasource, cache, and hardware/container equivalence,
and declares a `recommendedWinner` only when comparable runs with at least 30 HTTP requests and 20 warm latency samples
demonstrate a clear improvement without regressions. All three tabs are backed by `/bootui/api/jvm-tuning/advisor`, the
`get_jvm_tuning_advisor` MCP tool, and `bootui jvm advisor`.

The `DEVELOPMENT` objective targets a fast edit-restart loop on your own machine. **GC & target** lists local-only
suggestions (the fast JIT tier, class data sharing, and a heap cap sized from the observed live set), marks those already
in use, and never adds them to the **Bare metal** or **Kubernetes** output; the **Kubernetes** tab is hidden while this
objective applies. **Compare** scores time to ready and post-GC heap between two cold JVM starts, without the traffic
minimums, and refuses to score a DevTools restart or live reload against a cold start.

::: details Calculator details and masking under METADATA_ONLY

- `METADATA_ONLY` masks every `-D` system property value and every agent option string. It keeps `-X` and `-XX` flags
  visible for tuning, with plain values such as `75`, `512m`, or `summary`, but masks free-text values such as paths,
  commands, and `-Xlog` selections.
- Unless an operator explicitly applies a collector candidate in **GC & target** in the browser UI, the bare-metal
  calculator keeps the current collector and omits workload-specific GC, direct-memory-cap, pre-touch,
  compact-header, string-deduplication, and out-of-memory policy flags.
- Every generated heap option must fit observed heap used and the generic 2 MiB bound after rounding. Untouched host
  defaults target at least 128 MiB or observed heap used plus a 20% starting allowance, whichever is larger, after
  headroom. This snapshot requires no GC and is not a peak-demand guarantee. Explicit and detected budgets do not
  require that allowance; insufficient budgets, including the 2 GiB default clamp, produce no options or YAML.
- Metaspace reserves the larger of the class-count model and current Metaspace committed bytes plus 25%, rounded up
  to MiB. It reuses one passive pool observation without adding Compressed Class Space again; unavailable observations
  retain the class model with an explicit note. This is a starting allowance, not a peak-demand guarantee:
  exceeding `MaxMetaspaceSize` can cause `OutOfMemoryError: Metaspace`.
- The Kubernetes calculator sets equal memory request and limit by default but labels Pod QoS `Depends on CPU`, because
  Guaranteed QoS also needs matching non-zero CPU resources on every container. You can attempt a lower, snapshot-based
  Burstable request instead. It retains the 15%/64 MiB snapshot margin but covers at least the modeled heap plus
  observed non-heap committed. The model also bounds the downward-rounded initial-heap option against the selected
  limit. The raw non-heap aggregate can contain overlapping pool accounting; BootUI does not deduplicate it or add
  individual pools again. An infeasible floor produces no Kubernetes options or YAML rather than exceeding the limit
  or shrinking below that bound. Review modeled headroom/reservations or turn Burstable off; a larger total alone
  need not fix the floor. Default emitted resources stay equal-request, while the informational Burstable alternative
  is also floored when opt-in is off. These remain starting heuristics, not peak-demand or effective-heap guarantees.
- On Spring the startup probe reuses `/actuator/health/liveness`, while Quarkus has a dedicated `/q/health/started`.

The full model is recorded in
[`JVM-TUNING-CHECKS.md`](https://github.com/jdubois/boot-ui/blob/main/docs/JVM-TUNING-CHECKS.md).

:::

::: warning Not available in GraalVM native images
Heap, GC, and flag tuning does not apply to a native executable. When BootUI detects one, the panel moves to the
sidebar's *Disabled / unavailable* group and explains why.
:::

## Health

![BootUI Health panel](../images/bootui-health.webp)

The Health panel displays the Actuator health tree, including nested contributors and detail when the application
exposes it.

Unavailable health data is kept separate from unhealthy application state, so missing Actuator infrastructure is never
presented as a healthy status: the panel shows setup guidance instead. When Actuator health reports only Spring Boot's
default indicators, the panel keeps the live statuses visible and suggests adding application or dependency
contributors.

On Quarkus the panel reads SmallRye Health in-process and maps the liveness and readiness report onto the same status
tree. When `quarkus-smallrye-health` is absent, the panel shows setup guidance.

## HTTP Sessions

![BootUI HTTP Sessions panel](../images/bootui-http-sessions.webp)

The HTTP Sessions panel lists local embedded Tomcat sessions with their creation time, last access time, idle duration,
and attribute count, highlighting your current session. It returns at most 50 sessions; raise
`bootui.http-sessions.max-sessions` for a larger bounded view.

Session identifiers are bearer credentials, so the UI receives only an opaque action key and a masked display id, and
every attribute value is masked. `bootui.expose-values=METADATA_ONLY` keeps attribute names and types without values.
`FULL` reveals display ids and values for local troubleshooting, with an explicit exposure warning.

Clear and destroy are confirmation-gated and disabled by read-only mode. Clear removes every attribute while keeping the
session valid; destroy invalidates it. When the application is not on embedded Tomcat, the panel shows an unavailable
state.

This panel is not applicable on WebFlux, where `WebSession` is a different, non-container-managed model.

## Metrics

![BootUI Metrics panel](../images/bootui-metrics.webp)

The Metrics panel browses the Micrometer meters exposed by Actuator. You can search meter names and descriptions and
filter by meter type on the server, inspect descriptions, base units, tags, and measurements, and render a live chart
for a selected metric and tag combination. Meters are paged, and tag-value choices are bounded to the first 100 sorted
values per key with an explicit truncation badge.

Quarkus has no Actuator, so the panel reads the live composite `MeterRegistry` directly when the application adds a
`quarkus-micrometer` registry, such as `quarkus-micrometer-registry-prometheus`. Without one it renders as unavailable.
On both stacks, meters describing BootUI's own `/bootui/**` traffic are hidden.

::: details Provenance grouping and honest explanations

Meters are grouped by the integration family that registered them: JVM binders, process and system binders, HTTP server
and client instrumentation, datasource pools, caches, messaging clients, resilience libraries, gRPC, and framework
internals, with anything unrecognized under **Application / unclassified**. Selecting a group filters the list on the
server.

Explanations say where they come from: a meter's own registry description wins and is marked **Native description**,
a curated, versioned catalogue of well-known families is marked **BootUI catalogue**, and anything else is marked
**Not documented**. Classification matches meter names only, never tag values, so an application meter such as
`orders.processed` is never absorbed into a curated family.

:::

## Live Memory

![BootUI Live Memory panel](../images/bootui-live-memory.webp)

The Live Memory panel summarizes current heap and non-heap usage and memory pool utilization, so you can spot heap
pressure, non-heap growth, and pool-level saturation. Sizing controls live in the JVM Tuning panel instead.

### Free BootUI memory

BootUI keeps its diagnostics (the runtime journal, Live Activity, HTTP exchanges, traces, SQL statements, exceptions,
and more) in your application's heap, so they inflate the numbers every memory panel analyzes. Live Memory, JVM Tuning,
Heap Dump, and the Memory advisor therefore share a **Low-footprint mode** toggle in the panel header. Its info button
explains what is cleared and what is kept.

The one-shot `POST /bootui/api/live-memory/offload` empties every existing BootUI capture buffer, requests a garbage
collection, and shows heap used before and after, the reclaimed estimate, and the number of buffered entries cleared.
It does not hold recording; use low-footprint mode below for that. Settings, configuration overrides,
dismissed rules, cached scan reports, and persisted Live Activity history are kept. Events already queued for the
durable writer continue to flush asynchronously; events still waiting for the journal dispatcher are discarded.
Request profiles and Runtime Insights can still use the persisted evidence from the current run. Events recovered
from storage are not treated as lost just because they left memory. Recovery does not fill gaps from events that were
never dispatched or whose durable write is still pending.
The live archive treats deferred SQL lost in the same recording as incomplete evidence. A statement that started
before an explicit **Clear recording** does not affect the next recording. A trace-only AI call is not attributed
to another request if one sharing its trace was lost, even before sequencing or while durable metadata catches up.

::: warning Cleared data is gone
Evidence kept only in the discarded buffers cannot be recovered, and exception triage statuses are dropped with their
groups. The garbage collection request is only a hint: the JVM may defer it, and ignores it under
`-XX:+DisableExplicitGC`. The action is refused when `bootui.read-only=true` or
`bootui.panels.live-memory.read-only=true`, and hidden when the Live Memory panel is disabled.
:::

### Low-footprint mode

Low-footprint mode turns freeing memory into a switch: `POST /bootui/api/live-memory/footprint` with
`{"enabled": true}` pauses BootUI's recording, empties its buffers, and requests a garbage collection, and
`{"enabled": false}` resumes recording. `GET /bootui/api/live-memory/footprint` reports the state without changing
anything. The mode lives in memory only: it is off after a restart and never expires by itself. It follows the same
read-only and durable history rules as freeing memory.

Exceptions, Log Tail, Live Activity, Runtime Insights, the Scorecard, HTTP Exchanges, Traces, SQL Trace, REST Client,
Transactions, Kafka, RabbitMQ, JMS, WebSockets, Security Logs, Email, Fault Tolerance events, AI Framework, and JVM
Tuning's **Observe**, **GC & target**, and **Compare** tabs (**Unreleased**) show a "Paused by low-footprint mode"
banner for their captured data. Its **Turn off low-footprint mode** button calls the same
endpoint and follows the Live Memory panel's read-only policy: when that policy forbids the action, the button is
disabled and the banner shows the reason. A failure or a recorder that does not resume stays visible after the banner
goes away.

Agents use `get_low_footprint`, `enable_low_footprint`, and `disable_low_footprint`, or
`bootui low-footprint status|enable|disable`. Both switches require approval and follow Live Memory panel policy.
Enabling again does not clear buffers or request GC again; disabling again is also harmless. Individually paused
recorders stay paused after the global hold is released. Suspension, offload, and resume failures remain explicit.

Affected MCP/CLI results keep their existing fields and add `lowFootprint` with the active state, relevant component
IDs, pause state, timestamp, warnings, and resume hint. This labels buffered evidence, not unaffected native statistics
or agent instrumentation. Overview carries the global context. Inactive and unaffected results are unchanged; browser
REST DTOs are unchanged. SQL, transaction, and REST-client resumes and new method probes are refused while held.
Memory readings and scans remain usable. See [agent guidance](../AI-AGENTS.md#low-footprint-mode).

The BootUI Java agent is **not** paused. When it is attached, the response sets `agentAttached` and adds a warning,
because these panels give better results without the agent.

::: details What stops recording

While the mode is on, the runtime journal (with its GC event listener and resource sampler), Exceptions, Log Tail, Live
Activity, Kafka, RabbitMQ, JMS, cache, fault-tolerance, scheduled-task, email, and telemetry capture, and (on Spring)
the HTTP exchange, SQL, transaction, REST client, security, and WebSocket buffers record nothing. The response lists
every component with `suspended` and an optional `failure`, `since` as `sinceEpochMillis`, and the offload report.
Panels show what was captured before the pause, or nothing. Quarkus pauses the components it has already created and
never creates a lazy one. On Spring it coexists with [`bootui.free-on-idle`](../PROPERTIES.md): the idle tracker never
resumes buffers while the mode is on.

:::

## Heap Dump

![BootUI Heap Dump panel](../images/bootui-heap-dump.webp)

The Heap Dump panel captures local heap dumps on demand and analyzes them through a value-free class histogram, for
investigating suspected leaks or unexpected retention. A confirmed capture triggers a full GC and writes an `.hprof`
file under the configured output directory. The panel then shows live heap usage, the top retaining classes by instance
count and shallow size, and the captured dumps with retention-based eviction.
The capture API requires JSON `{"confirm":true}` as well as the existing read-only and request-safety gates; missing
or declined confirmation returns `400` before JVM work.

Capture, live analysis, and delete share one single-flight admission; a conflicting action receives the canonical `409`
busy response, while report reads remain available. Use [Free BootUI memory](#free-bootui-memory) first, so BootUI's own
buffers do not crowd the histogram.

::: warning Treat every dump as sensitive
Heap dumps can contain plaintext secrets, credentials, and personal data. The panel only ever summarizes class names
and sizes, never object values. Capture, analyze, and delete are mutating `POST` requests blocked in read-only mode,
and downloading the raw `.hprof` file is disabled unless explicitly enabled. Use this on a local JVM only.
:::

## Threads

![BootUI Threads panel](../images/bootui-threads.webp)

The Threads panel reads bounded **platform-thread** snapshots through `ThreadMXBean`, without exposing the Actuator
`threaddump` endpoint. It shows state counts, native deadlock evidence, cumulative CPU time, filters, and expandable
stacks. Live refresh replaces one page rather than mixing rows from different moments; this is not a virtual-thread census.

The header always exposes outlined **Observe threads**, primary **Capture snapshot**, and the shared
**Low-footprint mode** control. One **Thread source** selector chooses **Live** or a retained capture;
**Threads / Contention / Observe & compare** are the only tabs. Opening the panel defaults to live threads, even when
previous captures exist. Selecting Live returns to the current thread list without acquiring retained evidence.
**Capture snapshot** selects its new capture and opens **Contention** for root blockers and
downstream impact, supported wait cycles, unresolved waits, and exact visible-stack groups. Follow a thread to inspect
its stack and owner/lock context. Quality and omission metadata stay attached to the original capture.

**Observe & compare** contains the observation settings, with the interval shown in seconds. Use the header's
**Observe threads** action to start a finite comparison: three samples five seconds apart by default, after
confirmation. The tab compares the observation's samples, not manually captured snapshots; its empty state explains
that distinction. The unrelated Thread source and export controls are hidden here, and existing observation results
are restored on reopening. Settings beside existing results apply to the next observation.
Results distinguish repeated sampled stacks from consecutive streaks and report interval CPU only when adjacent
counters are valid. Repetition alone does not establish a hang or busy loop.

**Show BootUI threads** is off by default for live, retained, and comparison lists, with a hidden-count indicator.
Filtering happens before paging and uses the `bootui-` thread-name convention before masking. Summary counts,
captures, text/JSON exports, thread details, contention, and deadlock evidence remain complete; BootUI owners
and cycle participants remain visible in contention evidence. The switch is disabled in Contention because that
view always includes all threads.

Captures are masked before retention, expire after five minutes by default, and share count/estimated-byte budgets.
Metadata-only stores no hidden stack fingerprint or lock graph. Turning on low-footprint mode clears previous captures
and stops any observation already running. Explicit snapshots and finite observations remain available while the
mode stays on, within the same count, byte, duration, and expiry limits. Background recording stays paused;
turning the mode off never restarts a stopped observation.
Clear captures discards evidence, not the remaining scheduled samples:
cancel an observation first to stop it.

Collection, clearing, cancellation, and exports require confirmation and obey read-only policy. Text downloads use
BootUI's custom format; retained JSON uses `bootui-thread-capture` schema version 1. Neither is a native JVM dump.
See [Threads specification](../SPECIFICATION.md#_5-20-threads-panel) for limits and API routes.

## Startup Timeline

![BootUI Startup Timeline panel](../images/bootui-startup-timeline.webp)

The Startup Timeline panel visualizes Spring Boot startup steps from Actuator startup data, which is how you find
expensive startup phases and slow bean initialization.

When BootUI is active, the starter installs a `BufferingApplicationStartup` so the panel has data with no setup on your
side. Disable that with `bootui.startup.enabled=false`, or tune the retained step count with `bootui.startup.capacity`.
If startup data is still unavailable, the panel shows an empty state.

## GraalVM

![BootUI GraalVM panel](../images/bootui-graalvm.webp)

The GraalVM panel surveys the application for
[native-image](https://www.graalvm.org/latest/reference-manual/native-image/) readiness. On demand it imports the
application's own classes, bounded to the detected base packages, and runs 30 curated checks: 22 GraalVM checks and 8
Spring AOT checks. After a scan you can filter the concerns by severity, category, or free text without rerunning it.
The checks are heuristic review aids that complement the GraalVM tracing agent and an actual native build. See
[GraalVM readiness checks](../GRAALVM-READINESS-CHECKS.md) for the full catalogue.

This panel is unavailable when the application already runs as a native image, and not applicable on Quarkus, which
compiles native images itself.

### Dependency hint sources

With **Include dependencies** on (the default), the panel also reports which third-party libraries already ship
reachability metadata under `META-INF/native-image/` or a Spring AOT contributor-declaration resource at
`META-INF/spring/aot.factories`. These are distinct sources; Spring AOT factories are not counted as bundled JSON.
For libraries with neither bundled source, it consults Oracle's
[reachability metadata repository](https://github.com/oracle/graalvm-reachability-metadata) and reports the detected
version match or another available version, with links to the matching entry. Bundled sources skip that lookup and
consume no repository-lookup budget.

**None found is not itself a defect**, and finding a source does not prove working or complete native-image hints.
The inventory does not execute AOT contributors or validate native compatibility.

That lookup is the panel's only outbound network call. It is user-initiated and time-bounded, can be aborted from the
panel, and is disabled with `bootui.graalvm.repository-lookup-enabled=false`.

### Generated project assets

The same scan generates a downloadable `reachability-metadata.json` scaffold in the unified schema, with
`condition.typeReached` guards, plus a tailored multi-stage `Dockerfile-native`. Both can be downloaded, or written
straight into the project with **Write into project** when BootUI detects an exploded build rather than a packaged jar.
The top drawer, **All files**, generates and writes both in one step. Writes are fail-closed: confined under the
project tree, and never overwriting a file that BootUI did not generate.

::: details Where the scaffold is written, and how the Dockerfile-native is built

**Write into project** writes the metadata to
`src/main/resources/META-INF/native-image/<groupId>/<artifactId>-additional-hints/reachability-metadata.json`, resolving
coordinates from `build-info.properties` or the project `pom.xml`. The suffix keeps it from clashing with the
`<groupId>/<artifactId>/` directory where Spring AOT writes its hints.

BootUI detects Maven or Gradle, with or without a wrapper, and uses the matching native build command, such as
`./mvnw -Pnative -DskipTests clean native:compile` or `./gradlew nativeCompile`. The executable is packaged into a
distroless, non-root runtime image (`gcr.io/distroless/base-debian12:nonroot`). Some workloads still need `libstdc++`
or other native libraries, so test it in the exact runtime image.

:::

## CRaC

![BootUI CRaC panel](../images/bootui-crac.webp)

The CRaC panel reviews the application's
[Coordinated Restore at Checkpoint](https://docs.spring.io/spring-framework/reference/integration/checkpoint-restore.html)
readiness, combining live runtime status with a heuristic advisor. On demand the advisor imports the application's own
classes, bounded to the detected base packages, and runs 19 curated `CRaC-*` checks, which you can then filter in place
by severity, category, or free text. They complement an actual checkpoint and restore run on a CRaC-enabled JDK. See
[CRaC readiness checks](../CRAC-READINESS-CHECKS.md) for the catalogue.

The panel also generates a multi-stage `Dockerfile-crac` that builds with a plain JDK and runs on a CRaC-enabled
BellSoft Liberica JDK, plus the `checkpoint-and-run.sh` entrypoint, which takes a checkpoint on the first start through
`spring.context.checkpoint=onRefresh` and restores it afterwards. Each file can be downloaded, or written into the
project root from an exploded build, through the same fail-closed writer the GraalVM panel uses.

::: warning The generated run command is a local CRIU recipe
It includes CRIU's `CHECKPOINT_RESTORE`, `SYS_PTRACE`, `SYS_ADMIN`, and `NET_ADMIN` capabilities, which is a
privileged, local recipe rather than a universal requirement for every CRaC engine. The on-refresh checkpoint precedes
lifecycle startup, so it is not a fully warmed application. No generated fixture replaces a real checkpoint and restore
test on the exact deployment environment.
:::

::: details What the runtime-status card and the checks cover

The runtime-status card is read-only. It shows whether the `org.crac` API is on the classpath and an implementation is
detected, separately from whether the selected engine and host can create a real image, and the exact Spring
checkpoint-on-refresh setting with bounded, exposure-aware CRaC JVM arguments. `spring.context.exit=onRefresh` halts the
JVM before lifecycle start, so it is not a safe cleanup or restore test.

Independent runtime checks still run when application bytecode is unavailable; missing observations and failed
collection are explicit, never clean results, and lazy resources are not initialized for inspection.

:::

This panel is unavailable in GraalVM native images, since CRaC is a JVM-only feature, and not applicable on Quarkus.
