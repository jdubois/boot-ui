---
title: Spring Security configuration and security logs
description: Inspect the Spring Security filter chains in a running application and review security events to understand how requests are handled.
---

# Security

These three panels verify the application's attack surface and show its security wiring and audit events. The
rule-based scans live in the [Security and Dependencies advisors](advisors.md).

::: tip A score is not a certification
The security advisors score the evidence they could observe. When coverage is incomplete they show **Results
available** with secondary **Scan notes**, and a partial 100 does not prove that unchecked controls passed. Failed,
skipped, and UNKNOWN-only evidence cannot establish a score, even after dismissal. See
[score eligibility](advisors.md#score-eligibility).
:::

## Pentesting

![BootUI Pentesting panel](../images/bootui-pentesting.webp)

The Pentesting panel lives first under the **Security** group and brings four workspaces into one local-only Glass-Box
console (while passive `PT-*` HTTP header, cookie, CORS, and configuration rules run inside the unified
[Security advisor](advisors.md)):

- **Attack Surface** — passive route-to-sink transit map correlating declared routes, authentication posture,
  unprotected AI/MCP `@Tool` methods, runtime-journal database tables and outbound hosts, and untested routes, paired
  with inline single-route **Probe**, **Probe all routes**, and live per-route telemetry animations (`Probing…` →
  settled verified state).
- **Authorization Matrix** — multi-user BOLA (IDOR) and BFLA verification across configured
  (`.bootui/personas.properties`) or simulated local test users (`test-user`, `test-peer`, `test-admin`), floating
  confirmed cross-tenant or missing-role outliers to the top with plain-English tooltips, inline per-row **Proof**
  drawers, and passive route focus from Runtime Insights (`?tab=matrix&route=<route>`) with single-route replay that
  merges cleanly into retained matrix results. Two checkable input sources
  (**Attack Surface routes** using synthetic `/1` placeholders and **Recorded live URLs** using **Record live URLs** /
  **Pause recording** / **Resume recording** / **Clear URLs**, auto-refreshed with an inline masked `samplePath →
  routeTemplate` preview and cleared by **Clear recording**) let **Run authorization matrix** test Attack Surface only,
  Recorded URLs only, or both (`mode=surface|recorded|combined` / `--query surface|recorded|both`). Capturing up to 3
  live `2xx` `GET` paths per route (256 total) replays real UUIDs, slugs, and nested path variables intact, excludes
  `GET` routes with observed write effects in `READ_ONLY` tier, requires an accessible authenticated `2xx` control
  before reporting **Enforced**, and labels fallback or skipped routes with explicit reasons.
- **Verified Proofs** — canary sink probes and two-replay verification (`PVF-*`) covering open redirects, credentialed
  CORS reflection, stack-trace leaks, paired differential SQL/expression/path-traversal checks correlated with
  `SqlTraceRecorder` and `ExceptionStore`, ephemeral `127.0.0.1` loopback SSRF callbacks, filter-vs-router
  trailing-slash and rewrite-header desynchronization, and Bearer/JWT cryptographic signature verification, paired with
  5-step source-to-sink proof chains and fix retesting.
- **How Probes Work** — safety-tier overview (`READ_ONLY` default vs `DISPOSABLE_ENV` opt-in, including why tier
  changes are configuration-only rather than a runtime toggle button), plus a concise specification of all seven check
  families, what each probe sends on `127.0.0.1`, how inside-JVM two-replay verification eliminates false positives, and
  which deeper sinks attaching `-javaagent` unlocks.

A top-level **Run all checks** button runs all three verification stages sequentially across up to 200 mapped routes,
continuing in the background if you navigate to another BootUI panel (with a live sidebar indicator; a full browser
reload reconnects to whichever stage is currently executing on the server) and displaying a live route ticker, progress
counters, and **Stop run** bar while active. When the optional BootUI Java agent
(`-javaagent:bootui-agent.jar`) is not attached, the panel explains what works out of the box versus which deeper
bytecode sinks (`ProcessBuilder`, `Files`, JNDI, XML/XXE, deserialization) attaching the agent unlocks, with a direct
link to **Java Agent** setup.

Opening the panel reads cached local status and surface metadata without firing probes, outbound network calls, or
mutations; reading `get_pentest_surface` (`bootui pentest surface`) likewise sends no probe traffic.
Active Glass-Box probing and simulated local test users (`bootui.pentesting.active=ON`,
`bootui.pentesting.persona-minting=ON`) are **enabled by default** in local dev/test (set `bootui.pentesting.active=OFF`
to disarm) and permanently disabled in production profiles, normal launch mode, or GraalVM native images. Every probe
targets literal `127.0.0.1` only, excludes BootUI's `/bootui` paths, uses no proxy, follows no redirects, and retains
no raw response bodies, cookie values, or credentials. See [PENTEST-CHECKS.md](../PENTEST-CHECKS.md) for the `PT-*`
rule reference.

## Spring Security

![BootUI Spring Security panel](../images/bootui-spring-security.webp)

The Spring Security panel lists the application's filter chains and explains, on a best-effort basis, which rules apply
to an endpoint. It describes local wiring. It does not expose credentials and does not replace a security audit.

On WebFlux the panel reads ordered `SecurityWebFilterChain` beans and lists their `WebFilter` pipelines. Chain matching
stays fully non-blocking and uses each chain's own public reactive matcher.

::: details What the WebFlux view cannot tell you
The explain and annotation-endpoint authorization views run against a sanitized exchange that carries only a path and a
method. They never reuse the current request's headers, cookies, principal, session, body, or network metadata, and
they mark reduced results as best effort rather than guessing context-dependent rules.

Functional `RouterFunction` routes are not listed. The compatibility `sessionManagementPresent` signal is labelled
**Security context** and does not claim that `WebSession` persistence is configured.
:::

## Security Logs

![BootUI Security Logs panel](../images/bootui-security-logs.webp)

The Security Logs panel shows recent Spring Boot audit events, including authentication successes and failures and
authorization denials, whenever Spring Security's audit listeners are active. You can filter by principal, event type,
and time window. The panel summarizes retained event counts by type and masks sensitive data before rendering.

The list refreshes over Server-Sent Events. The browser subscribes to `/bootui/api/security-logs/stream` and re-fetches
when the server signals a new audit event, instead of polling on a timer.

When the panel is enabled and the application has not defined an `AuditEventRepository`, BootUI contributes an
in-memory one, which also lets Spring Boot create its standard audit listeners. Responses are bounded by
`bootui.security-logs.max-logs`, which defaults to `500`. Setting `management.auditevents.enabled=false` leaves the
panel unavailable.

WebFlux behaves identically, because `AuditEventRepository` is framework-neutral: Spring publishes audit events through
the ordinary `ApplicationEventPublisher` on both stacks.

::: details On Quarkus
Events come from CDI security events (`io.quarkus.security.spi.runtime.SecurityEvent`) captured into a capped buffer
rather than from an `AuditEventRepository`. This requires a security extension with
`quarkus.security.events.enabled=true`; otherwise the panel reports unavailable with a clear reason.

Coverage is partial. Only authentication success, authentication failure, and authorization failure events are emitted,
because Quarkus has no logout or session equivalent. Filtering, the type summary, masking, and the
`bootui.security-logs.max-logs` cap are identical to Spring.
:::
