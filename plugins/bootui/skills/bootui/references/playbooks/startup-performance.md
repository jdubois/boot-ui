# Start-up performance

## Goal and entry

Use when an application starts too slowly or when a start-up gain must be measured: slow local restarts, cold starts
of scale-to-zero services, serverless or on-demand container jobs, autoscaling bursts, or a request to "make start-up
faster". Load the [shared contract](README.md). For CPU, memory, or GC after the application is serving, use
[JVM performance and memory](jvm-performance-and-memory.md) instead.

Start-up work is **measure, change one thing, measure again, and prove behavior unchanged**. A faster start that serves
different behavior is a broken build, not a gain. By default this guide produces a ranked plan; applying an option
needs the contract's **Fix within scope** delegation, and a BootUI agent never applies one.

## Prerequisites

Confirm repository/runtime identity, framework and version, JDK version and vendor, how the application is packaged
(executable jar, war, thin jar, container image), and how it is launched (`java -jar`, main class, container entrypoint,
platform buildpack). Ask, or record as unknown:

| Question | Why it changes the ranking |
| --- | --- |
| Deployment target: local development, VM, containers, Kubernetes, scale-to-zero or serverless | Cold-start-sensitive targets justify more build-time work |
| Constraints: JDK version, memory and CPU limits, build pipeline, who maintains the build | JDK AOT cache needs JDK 24 or later; CRaC needs a CRaC-enabled JDK and CRIU; native image needs GraalVM |
| Preference: lowest effort or largest gain | Decides how far down the option ladder to go |

When the answers cannot be obtained (for example when running as a subagent), state the assumptions, give a
provisional ranking, and return the questions with the plan.

## Investigation

### Start with BootUI evidence

| MCP tool | CLI equivalent | What it tells you |
| --- | --- | --- |
| `get_overview` | `bootui overview --json` | Framework, versions, active profiles, and stack |
| `get_startup_check` | `bootui jvm startup --json` | Launch-level start-up signals (nested-JAR loader, AOT/CDS archive requested and mapped, agent attached) and suggested optimizations; derived values only |
| `get_jvm_tuning` | `bootui jvm tuning --json` | Masked JVM input arguments (AOT cache, CDS, GC, heap flags) and sizing calculators |
| `get_startup_timeline` | `bootui startup --limit 25 --json` | Spring start-up steps and durations, slowest first; Spring MVC and WebFlux only |
| `get_beans` | `bootui beans --query <name> --json` | Bean inventory to confirm a slow step's bean and its type |
| `get_conditions` | `bootui conditions --json` | Auto-configurations that matched; candidates for exclusion when unused |
| `get_database_connection_pools` | `bootui db pools --json` | Pool sizing and whether a pool opens connections eagerly at start |
| `get_graalvm_report` | `bootui graalvm report --json` | Cached native-image readiness findings, if a scan already ran; Spring MVC and WebFlux only |
| `get_crac_report` | `bootui crac report --json` | Cached CRaC readiness findings, if a scan already ran; Spring MVC and WebFlux only |

When `bootui tools` lists the start-up check (`bootui jvm startup`), read it first: it reports launch-level signals
and findings from inside the JVM. With a BootUI version without it, read the launch form (`-jar`, class path) from the
launch configuration: `get_jvm_tuning` shows the JVM options only, and `-Xlog:aot` or `-Xlog:cds` shows whether an
archive is mapped. Either way the evidence describes the running JVM, which is usually a development
launch: read how production starts from the Dockerfile, buildpack, or deployment configuration, or record it as an
open question, before ranking launch-level options. `graalvm_scan` and `crac_scan` are actions: name them and obtain
approval before running them.

`get_startup_timeline` and `get_conditions` cover Spring only, and the unpacked-classpath, TLD, `@Lazy`, and Spring AOT
options below are Spring Boot options. A Quarkus fast-jar build (`target/quarkus-app`) already runs from JAR files on
disk, and Quarkus can generate its AppCDS or AOT file while packaging (`quarkus.package.jar.aot.*` in current
releases; confirm the names in the configuration reference of the Quarkus version in use). Rank Quarkus applications
from those packaging options, heap and GC sizing, deferred start-up work, and native image.

### What each signal points to

| Signal | Likely cause | Option to examine |
| --- | --- | --- |
| Launched as a fat `java -jar` or `.war` | Nested-jar class loading and entry scanning | Unpacked classpath |
| JDK 24 or later without `-XX:AOTCache`, or older JDK without AppCDS | Cold class loading and bytecode verification on every start | JDK AOT cache or CDS |
| `-XX:AOTCache` or `-XX:SharedArchiveFile` set, but `-Xlog:aot` / `-Xlog:cds` reports fallback | Classpath, JDK build, or GC mismatch between training and run | Fix the archive build |
| Long silent gap before the servlet container starts in a JSP application | Possibly Jasper scanning every jar for TLDs; the gap also holds other work, so confirm with a profile before ranking | TLD scan limits |
| One or a few beans dominate the timeline | Expensive bean initialization | Targeted `@Lazy`, or deferring that work |
| Migration steps in the timeline | Schema migration on start | Running migrations as a separate deployment step, when ordering is guaranteed |
| Many matched auto-configurations the application never uses | Unneeded start-up work | Excluding them |
| Timeline mostly waiting rather than computing | A remote dependency (database, DNS, identity provider) | Connection and retry timeouts, not JVM changes |

For CPU during start-up, BootUI's profiler and the JVM playbook target sustained load. Use the JDK's own recorder from
the first instant instead, with approval: `-XX:StartFlightRecording=duration=120s,maxsize=200m,filename=<approved-path>,settings=profile`. The recording
stays on the machine; it can contain class names, paths, and thread names.

## Measurement protocol

No number counts without these conditions. Record them with every result. A BootUI agent does not run this protocol,
because it restarts the application: it writes the steps into the plan for the caller and interprets results the
caller supplies.

1. **Fix the environment.** Same host, the same CPU and memory limits as the target (for example
   `docker run --cpus=2 --memory=2g`), the same dependencies running, the same image. Timings on an unconstrained
   laptop do not transfer, and local CPU-limited timings do not transfer to a cloud vCPU: report the before/after
   relationship and confirm absolute numbers on the target platform.
2. **Measure without BootUI.** Production runs without BootUI: on Spring, measure start-up with `bootui.enabled=OFF`
   (removing the `dev` or `local` profile alone does not turn BootUI off while DevTools is on the classpath); on
   Quarkus, measure a production-packaged build (`target/quarkus-app/quarkus-run.jar`), which excludes BootUI at build
   time; and in both cases run without the BootUI Java agent. BootUI provides the diagnosis; the timing comes from a
   run that matches production.
3. **At least three runs per configuration.** Report the median and the range. Discard a first run that pulls images
   or warms a database.
4. **Record four numbers per run:** the framework's own start-up line, time to healthy (wall clock from process or
   container start to the health URL answering 200), resident memory, and whether behavior matched.
5. **Behavior A/B before any time counts.** For the same representative routes, the optimized run must answer what
   the unmodified run answers: a public route, a secured route when security is configured (the same status and
   redirect target, not a default login page), a rendered page with real content when the application renders views,
   and the health endpoint. Any difference voids the timing.
6. **Prove the change is live.** Read the actual JVM command line inside the process or container; an override that
   never reached the JVM measures the unmodified build.
7. **One change per step,** named (`baseline`, `T1`, `T1+T2`), so the results show which change helped or broke.
8. **Measure first-request latency** of the key routes whenever an option can move work to the first request.

## Option ladder

Rank options cheapest first. Give every applicable rung its expected gain, cost, risk, prerequisites, and how BootUI
verifies it; when the report has to stay short, detail the leading options and name the rest. BootUI's own sample images are reference implementations:
[`Dockerfile-aot`](https://github.com/jdubois/boot-ui/blob/main/Dockerfile-aot),
[`Dockerfile-crac`](https://github.com/jdubois/boot-ui/blob/main/Dockerfile-crac), and
[`Dockerfile-native`](https://github.com/jdubois/boot-ui/blob/main/Dockerfile-native).

### 1. Configuration only

| Option | Expected gain | Cost and risk | Verify |
| --- | --- | --- | --- |
| Right-size heap and GC for the container | Avoids GC and swap during start; steadier time to healthy | Low; use the JVM Tuning calculators rather than guessing | `get_jvm_tuning` after restart shows the intended flags |
| Unpacked classpath (`java -Djarmode=tools -jar app.jar extract`, then `java -jar` on the extracted jar; Spring Boot 3.3 or later) | Often large for fat jars and wars | Packaging trap: a classes jar built without directory entries makes component scanning miss packages, so the application starts fast and wrong | Behavior A/B; bean count from `get_beans` matches the baseline |
| JDK AOT cache (JEP 483 and later; JDK 24 or later) or CDS on older JDKs | Large on top of an unpacked classpath; `Dockerfile-aot` reports 20-30 % less class loading and linking | Needs JAR files on disk: an extracted layout, started directly or through the extracted launcher as `Dockerfile-aot` does. The cache is tied to the same JDK build and the same class path, entry for entry and spelled the same way (an absolute and a relative path differ; the run may only append entries), and before JDK 26 the same GC; a mismatch silently falls back to a normal start. Rebuild it in every image build. A training run with `-Dspring.context.exit=onRefresh` needs no traffic and can run in the image build; where a dependency such as the database is unreachable there, training stops at the first bean that needs it and the cache is smaller, so measure that cache against one trained with the dependency before choosing | `-Xlog:aot` or `-Xlog:cds` shows the cache mapped |
| TLD scan limits (`server.tomcat.servlet.additional-tld-skip-patterns` from Spring Boot 4.2, `server.tomcat.additional-tld-skip-patterns` before) | Seconds in JSP applications with many jars; small once an AOT cache is in use | A skipped taglib jar fails at the first JSP render, not at start. Keep the jars the JSPs' `<%@ taglib %>` directives resolve to out of the skip list. Prefer the skip list to an allowlist of jars to scan, which can break every JSP while health stays green | Render every page family once, not only a redirect or the health URL |
| Targeted lazy initialization (`@Lazy` on a few measured heavy beans) | Varies | Moves the cost to the first request and defers wiring errors. Prefer it to the global `spring.main.lazy-initialization=true`; use the global switch only when the start-up time plus the first-request latency of the key routes improves | Timeline no longer shows the bean; first-request latency measured |

For scale-to-zero, serverless, or on-demand targets, measure a cold start (a fresh container from a freshly pulled
image with a cold page cache) with and without the AOT cache, and report the cache file size. A warm restart is not
the cold path.

### 2. Application changes

| Option | Expected gain | Cost and risk | Verify |
| --- | --- | --- | --- |
| Remove unneeded auto-configuration found through Conditions and Beans | Varies | Excluding a configuration the application needs fails at runtime; confirm against source | `get_conditions` no longer lists it; behavior A/B |
| Defer start-up work: migrations as a deployment step, warm-ups after readiness | Varies | Only when the deployment guarantees ordering | Timeline and readiness timing |
| Connection-pool sizing and timeouts | Removes stalls on unreachable dependencies | Too small a pool moves contention to requests | `get_database_connection_pools` |
| Caching: what to cache, where (in-process or shared), and how it is invalidated | Request latency more than start-up; avoid preloading large caches at start | Stale data; memory growth | `get_cache_stats`; hit ratio under the agreed workload |
| Thread pools and virtual threads | Throughput and request latency rather than start-up | Pinning and pool-size assumptions; see JVM Tuning's virtual-thread note | `get_jvm_tuning`, thread evidence |

### 3. Platform changes

| Option | Expected gain | Cost and risk | Verify |
| --- | --- | --- | --- |
| Spring AOT processing (`process-aot`, `-Dspring.aot.enabled=true`) | `Dockerfile-aot` reports 30-50 % less context-refresh time | Bean conditions and profiles are fixed at build time; runtime profile switches no longer change which beans exist | Behavior A/B per deployed profile |
| CRaC (checkpoint and restore) | Restore in a fraction of a cold start | Needs a CRaC-enabled JDK, CRIU, and elevated container capabilities; resources opened before the checkpoint must be closed and reopened; snapshots must be produced and stored per version | `crac_scan` readiness findings (action, with approval); restore tested on the target platform |

### 4. Last resort: GraalVM native image

Always present it, never push it. It gives the fastest start and smallest footprint, at the highest cost: long build
times, reflection and resource configuration, library compatibility limits, build-time-frozen configuration, and a
different debugging and profiling story. The BootUI Java agent and JVM Tuning do not apply to a native executable,
and JFR works only when enabled at build time (`--enable-monitoring=jfr`), with fewer events than on the JVM. Verify readiness with `graalvm_scan` (action, with approval) and the native build itself.

## Safety

- Never attach the BootUI Java agent, or any instrumentation, to a production JVM or to a JVM started from an AOT
  cache. Agent instrumentation changes the classes the cache was trained with.
- Do not change launch flags, packaging, or configuration to take a measurement without approval; propose the change
  and its measurement instead.
- Do not enable BootUI in a production profile to diagnose start-up. Diagnose in development; measure without BootUI.

## Fix and verify

The plan names, for each option: the change, its prerequisites, the measurement steps from the protocol, the behavior
A/B URLs, and the rollback. In review-first mode stop there. Under Fix within scope, apply one option per step, repeat
the protocol, and use [Verify my changes](verify-my-changes.md) for behavior. Report each step's median and range,
time to healthy, memory, first-request latency where relevant, and the environment they were measured in.

## Stop and report

Stop when the JDK, platform, or build cannot support the next option, when a behavior A/B fails, or when the budget is
spent. Report what was measured and under which conditions, which options were ruled out and why, and which numbers
still need confirmation on the target platform.
