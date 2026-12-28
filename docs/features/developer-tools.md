---
title: MCP server, CLI and Java development tools
description: Connect a coding agent to BootUI, query the app from a terminal, inspect Maven builds and check Spring Boot DevTools or Quarkus Dev Services.
---

# Developer tools

## MCP Server

![BootUI MCP Server panel](../images/bootui-mcp-server.webp)

BootUI can expose its advisors and read-only diagnostics to local AI coding agents, such as GitHub Copilot or Claude
Code, through an opt-in [Model Context Protocol](https://modelcontextprotocol.io) server. An agent can then consult the
advisors before proposing a fix, and pull runtime diagnostics while investigating an issue.

The server is a JSON-RPC 2.0 endpoint at `POST /bootui/api/mcp`. Status and the advertised tool list are available from
`GET /bootui/api/mcp-server`. It is disabled by default and, like the rest of the BootUI API, is reachable only over
loopback unless non-loopback access is explicitly enabled, which requires authentication.

[`bootui run`](../CLI.md#run-from-source) requests local MCP for one eligible launch
when no mode is configured. `--no-mcp` keeps it off even if you try to enable it from the panel.

Enable it with `bootui.mcp.enabled=ON`, or use the toggle at the top of the panel. The toggle overrides the configured
property for the lifetime of the running application, and the panel shows when the live state is an override.

### Connecting a client

Point your client at the loopback HTTP endpoint of the running application:

```json
{
  "servers": {
    "bootui": {
      "type": "http",
      "url": "http://127.0.0.1:8080/bootui/api/mcp"
    }
  }
}
```

The panel shows the transport, the protocol revisions served (MCP 2026-07-28 and 2025-06-18), the
`bootui.mcp.max-results` cap, call counters, and a ready-to-use configuration for this running application, with one tab
per client: **VS Code** (a `servers` block in `.vscode/mcp.json`), **Claude Code** (a `claude mcp add --transport http`
command), **Cursor** (an `mcpServers` entry keyed on `url` in `~/.cursor/mcp.json`), and **Other clients**. Claude Code
users can skip this with the [BootUI plugin](../AI-AGENTS.md#install-the-bootui-claude-code-plugin).

A loopback agent needs no credentials, and neither do sources trusted through `bootui.trusted-proxies` or
`bootui.trust-container-gateway`. When `bootui.allow-non-localhost=true` permits an otherwise untrusted source, every
MCP call answers `401` until it sends BootUI's token in the `Authorization` header. Tick **Agent connects from another
host or container** to add that header to every snippet. The panel never prints the token: it is the value of
`bootui.authentication.token`, and when that is blank BootUI generates one at each start and logs it once.

### Available tools

Tools reuse the existing services and captured evidence, with the same masking and panel policy as the REST API. Many
reads are intentionally compact; see [compact answers](../AI-AGENTS.md#compact-answers-from-scans-and-capture-controls).
Tools whose backing panel is absent are not advertised, so the live panel is the authoritative catalog for your stack.

The panel also filters the list by the
[MCP tool allowlist](../AI-AGENTS.md#limit-mcp-tools). Turning the server off and on keeps that restriction.

- **Advisor scans, cached reports, and per-rule violations** for each advisor, such as `architecture_scan`,
  `get_architecture_report`, and `get_architecture_rule_violations`. `vulnerabilities_scan` contacts the configured
  provider (OSV.dev by default).
- **Runtime Insights reads**: `get_runtime_insights`, `get_runtime_insight`, `get_runtime_impact`,
  `get_runtime_run_comparison`, and `get_resource_profile`. See
  [Runtime Insights](runtime-insights.md).
- **Diagnostics reads**: `get_live_activity`, `get_request_profile`, `get_exceptions`, `get_exception_detail`,
  `get_security_logs`, `get_sql_traces`, `get_traces`, `get_log_tail`, `get_http_exchanges`, `get_http_routes`, and
  `get_rest_client_traces`.
- **Runtime and integration reads** for most other panels, such as `get_overview`, `get_health`, `get_config`,
  `get_beans`, `get_metrics`, and `get_threads`.
- **Java agent reads**: `get_code_inventory`, `get_code_paths`, `compare_code_paths`,
  `get_side_effects`, `get_agent_status`, and `get_method_probe`.
- **Bounded controls**: clearing, pausing, and resuming captures, read-only database reads, heap dump analysis, and
  Code Paths baseline pin/clear and JFR `Profile resources` start/stop/baseline
  controls.

Destructive, database-mutating, arbitrary-command, heap-capture and download, HTTP-probe, and
dev-service-restart operations are not exposed.

Clients with prompt support can also select `diagnose_runtime_issue`, `verify_after_change`, `review_application`, or
`assess_application`. These are instructions for the external agent, not new scan tools. See
[assess an application and approve an action plan](../AI-AGENTS.md#assess-an-application-and-approve-an-action-plan).

::: details Full tool catalog

**Advisor scans** — `architecture_scan`, `spring_scan`, `hibernate_scan`, `database_advisor_scan`, `memory_scan`, `build_advisor_scan`,
`security_scan`, `pentest_scan`, `rest_api_scan`, `graalvm_scan`, `crac_scan`, and `vulnerabilities_scan`, each with
cached `get_<name>_report`, plus paged per-rule violations for the eight rule-based advisors
(`get_build_advisor_rule_violations`, `get_architecture_rule_violations`, `get_spring_rule_violations`, `get_hibernate_rule_violations`,
`get_database_advisor_rule_violations`, `get_memory_rule_violations`, `get_rest_api_rule_violations`, and
`get_security_rule_violations`). On Quarkus, the `spring` tools run the Quarkus
application advisor.

`get_build_report` reads recorded Maven builds. `get_build_advisor_report` reads the latest
local configuration checks.

**Diagnostics reads** — `get_transactions` is Spring MVC and WebFlux only. `get_live_activity` returns the correlated
feed described in [Live Activity](live-activity.md#feed-types), grouped by request or execution id.
`get_request_profile` takes a profileable request or execution id and returns `available`, `unavailableReason`,
`source`, `journal`, and `buffers`; when an HTTP exchange is also retained, `buffers` carries the richer
[per-request profile](live-activity.md#the-per-request-profiler). An unknown, cleared, or expired id returns an explicit
tool error. `get_exception_detail` returns a group's stack trace, causes, and occurrences.

**Thread investigations** — `get_thread_snapshots`, `get_thread_analysis`, `get_thread_detail`, and
`get_thread_observation` reuse retained platform-thread evidence on every stack, without the optional Java agent.
`capture_thread_snapshot` and `start_thread_observation` require approval for bounded JVM acquisition;
`cancel_thread_observation` stops remaining samples and `clear_thread_snapshots` discards evidence.
Follow the [blocked-thread workflow](../AI-AGENTS.md#investigate-a-blocked-thread) from waiter to owner to application
source, then verify an approved fix. Poll retained status during an observation; live reads and fresh captures share
acquisition and can fail a sample. Partial evidence or repeated stacks are not proof of no contention or a continuous
stall.

**Runtime and integration reads** are named `get_<panel>`, such as `get_overview`, `get_health`, `get_config`,
`get_beans`, `get_mappings`, `get_loggers`, `get_metrics`, `get_threads`, `get_flyway_migrations`, `get_emails`,
`get_kafka_activity`, and `get_websockets`. The other read tools are `get_ai_overview`,
`get_cache_stats`, `get_conditions`, `get_crac_report`,
`get_database_advisor_report`, `get_database_connection_pools`, `get_database_connection_pool_sizing`, `get_dev_services`, `get_devtools_status`,
`get_fault_tolerance`, `get_graalvm_report`, `get_heap_dump_report`, `get_hibernate_report`,
`get_hibernate_statistics`, `get_http_sessions`, `get_jms_activity`, `get_jvm_tuning`, `get_jvm_tuning_advisor`, `get_liquibase_changesets`,
`get_live_memory`, `get_low_footprint`, `get_memory_report`, `get_mysql_report`, `get_oracle_report`, `get_pentest_report`, `get_postgresql_report`,
`get_profile_diff`, `get_rabbitmq_activity`, `get_rest_api_report`, `get_scheduled_tasks`, `get_security_report`,
`get_spring_data_repositories`, `get_spring_report`, `get_spring_security`,
`get_startup_check`, `get_startup_timeline`, and `get_vulnerabilities_report`.

**Pentesting** — `get_pentest_surface` reads the passive attack-surface
map without sending traffic; `get_pentest_status`, `get_pentest_personas`, `get_pentest_targets`, and
`get_pentest_findings` read active probing state, test users, opt-in target-learning status, and cached verified proofs;
`start_pentest_targets`, `stop_pentest_targets`, and `clear_pentest_targets` control live `GET` URL learning; and
`pentest_bola_scan`, `pentest_probe`, `pentest_retest`, and `pentest_abort` run or stop bounded loopback checks when
`bootui.pentesting.active=ON`.

**Recording controls** — `clear_exceptions`, `clear_rest_client_traces`, `clear_sql_traces`, `clear_traces`,
`clear_transactions`, `pause_rest_client_recording`, `pause_sql_trace_recording`, `pause_transaction_recording`,
`resume_rest_client_recording`, `resume_sql_trace_recording`, and `resume_transaction_recording`.

**Java agent** — `get_code_inventory`, `get_code_paths`, `compare_code_paths`, `pin_code_paths_baseline`,
`clear_code_paths_baseline`, and `get_side_effects` (see
[Code Inventory](java-agent.md#code-inventory), [Code Paths](java-agent.md#code-paths), and
[Side Effects](java-agent.md#side-effects)).
`start_method_probe` records one application method's next 20 invocations for at most 60 seconds, metadata only; it
needs the user's separate approval and read-only policy refuses it, and `get_method_probe` reads the result (see
[Method probes](java-agent.md#method-probes)). `enable_agent_sensor` and `disable_agent_sensor` apply the panel's
bounded runtime switches, require an attached, armed agent, and follow the Java Agent panel's read-only policy. Read
`get_agent_status` first, ask for the user's approval, and read it again afterwards (see
[Runtime switches](java-agent.md#switching-sensors-at-run-time)).

**Bounded controls** — `clear_*`, `pause_*_recording`, and `resume_*_recording` for exceptions, SQL traces,
transactions, traces, and REST client traces, plus `enable_low_footprint`, `disable_low_footprint`, `postgresql_read`, `mysql_read`, `analyze_heap_dump`, and
`oracle_read`, `start_resource_profile`, `stop_resource_profile`,
`pin_resource_profile_baseline`, and `clear_resource_profile_baseline`.

:::

::: details Safety model

The server inherits BootUI's full safety model:

- It is live only while BootUI itself is active. On Quarkus it is absent from packaged JVM production builds, with no
  JVM activation override. Native verification boundaries are [separate](../QUARKUS-SUPPORT.md#quarkus-4).
  On Spring the `prod` and `production` profiles disable BootUI, and only an explicit `bootui.enabled=ON`
  overrides that.
- The endpoint sits behind `LocalhostOnlyFilter`, with its loopback source check, `Host` allow-list, and cross-site
  write protection. It is exempt from the SPA CSRF token, which only browsers can present, so non-browser clients
  connect from loopback or trusted sources without credentials while the cross-site defenses still block browser-driven
  writes. Other permitted non-loopback clients must send the BootUI bearer token.
- Read tools require their backing panel to be enabled. Action tools are also refused when the panel is read-only or
  `bootui.read-only=true`, with a clear tool error.
- Values pass through the same secret masking and `bootui.expose-values` mode as the REST API, and paginated reads are
  capped by `bootui.mcp.max-results`.
- Request bytes, concurrent calls, tool execution time, and rendered response bytes have configurable hard limits.
  Refusals use bounded JSON-RPC errors, or a bodyless HTTP `413` when even that cannot fit. The status endpoint exposes
  call count, aggregate latency, and each refusal count.
- Unexpected server failures return only JSON-RPC `-32603` with `Internal error`; exception messages, stack traces,
  paths, queries, and credentials are never included, and the original throwable is logged once on the server. A tool
  that refuses a request because of the request itself, such as an unknown id, reports `isError: true` with the same
  reason the REST API returns.

:::

::: details Differences on Quarkus and WebFlux

The protocol core lives in the shared engine, so requests and responses are byte-identical across backends.

**Quarkus** runs the same endpoint and runtime toggle, reading `bootui.mcp.*` from MicroProfile Config. Its catalog
declares 126 tools against Spring MVC's 141, before
runtime capability filtering, and withholds tools behind Spring-only
panels: the GraalVM and CRaC scans and reports, Conditions, Startup Timeline, HTTP Sessions, Spring Data, Spring
Security, JMS, DevTools, and every transaction tool. `spring_scan` runs the Quarkus-native idiom advisor.
The additive Quarkus 4 adapter retains that contract and `quarkus` discriminator. It does not bridge to Quarkus's
experimental Dev MCP or embed the Vue console in Dev UI; see the [Dev UI assessment](../QUARKUS-SUPPORT.md#dev-ui-assessment).

**Spring Boot WebFlux** uses a reactive tool catalog that binds the WebFlux Live Activity, Exceptions, Security Logs,
SQL Trace, and Log Tail controllers and reuses the shared controllers elsewhere.

:::

See the [`bootui.mcp.*` settings](../PROPERTIES.md) and [AI agents](../AI-AGENTS.md) for an end-to-end workflow.

## Command Line

![BootUI Command Line panel](../images/bootui-cli.webp)

The Command Line panel reports the `/bootui/api/cli` endpoint that backs the [`bootui` CLI](../CLI.md). The CLI
projects the shared tool registry onto terminal subcommands, so a developer or a CI job can ask
one diagnostic question without an MCP client or a hand-written `curl`.

Unlike the MCP server, the endpoint is enabled by default, and the panel is read-only. Turn the endpoint off with
`bootui.cli.enabled=false`; it then answers `503`.

The panel shows this instance's endpoint URL, three ready-to-paste installs (the one-command installer, JBang, and a
plain `curl` with `java -jar` versioned to match this application), and an example command pointed at it, including
`--api-path` when `bootui.api-path` is customised.

It then lists every command this instance advertises, split into action and read commands. Each row shows the command
to type, such as `bootui architecture scan`, its arguments, the MCP tool it maps to, its backing panel, and whether that
panel is disabled or read-only. That last column explains an exit code of `2`: BootUI declining to run a tool is a
statement about how the target is configured, not a failed request.

Local commands sit outside that diagnostic registry. `bootui docs` lists, reads, and searches bundled documentation;
`bootui update --check` checks release availability without changing files; `bootui init` configures a local MCP
client; and `bootui instances` discovers local BootUI applications.
`bootui update` replaces a recognized installer-owned jar on Unix only after checksum verification, so agents must ask
first. JBang installs receive a reinstall command, and Windows receives reviewed-installer guidance instead of an
automatic upgrade. See [the CLI guide](../CLI.md).

The CLI also has a separate `bootui ci` orchestration namespace, outside the generated tool manifest. `ci attach` and
`ci assess` work with one explicit local Spring Boot target or external Quarkus `quarkus:dev` process; `ci check`
revalidates a saved assessment bundle against its policy and expected assessment ID without contacting an application.
`ci prepare-contexts` and `ci check-contexts` support test-framework-owned application lifecycles through the
`CiCollection` API, accounting for an explicit expected set of completed test windows. The composite Action's default
`run` phase starts the conventional Spring Boot or Quarkus development process on loopback, runs every available local
CI advisor, publishes the summary and bounded reports, and stops its owned process. It detects the CLI version from
the application dependency; `test-command` is optional and defaults to no workload. It can also use an externally
started app, prepare a signature-verified CLI for later steps, or revalidate a saved bundle offline.
The policy can opt into a
bounded, sanitized, report-only Runtime Insights projection; it never gates on observations or proves workload
attribution. These commands do not add diagnostic tools or change the MCP contract.

::: details Where the command list comes from

The spellings come from the running application through `GET /bootui/api/cli`, not from the CLI's own build, so the
panel shows what _this_ instance answers to even when the CLI on your path was built against another BootUI version.
Call counters (calls, mean latency, capacity refusals, timeouts) are tracked separately from the MCP server's. There is
no response-limit counter, because the command-line facade applies no response byte budget.

:::

## Tailscale Access

**Unreleased**: the latest release has no Tailscale Access panel or access log.

![Tailscale Access showing the host check, allowed users and BootUI URL together](../images/bootui-tailscale-access.webp)

Access is off by default. Open BootUI directly on loopback to enable [Serve](../setup/tailscale.md)
access until restart. Only [listed users](../PROPERTIES.md#tailscale-identity) can connect. BootUI
always refuses detected Funnel traffic. The switch never starts or stops Tailscale.

The access controls show setup warnings and the last local Tailscale check with its timestamp.
Turning access on checks Tailscale and automatically allows the matching Serve address for listed users
until you turn access off or restart. If you start Serve later, select **Check Tailscale configuration**.
If Serve is not configured, **Copy command** copies the [setup command](../setup/tailscale.md#connect-and-disconnect) without running it.
If **Allowed users** is empty, confirm the account in Tailscale and select **Allow this user until restart**.
You can remove it here without restarting. Neither action changes the access switch.

Select **Refresh log** to see allowed and denied requests. **Allowed** means access was granted, even if
the operation failed. Expand **Denials by reason since startup** for totals across the current run.
BootUI keeps the latest 50 decisions in memory. The local log shows the display name or username
when available. Remote views hide names. Direct local browsing does not fill the log.
Expand **Setup and cleanup** for commands and token guidance. Hiding the panel does not change access.

## Maven Dashboard

![Maven module timings and build comparison](../images/bootui-build.webp)

In a trusted Maven checkout, run `bootui maven observe -- ./mvnw verify` to record a build.
Plain Maven and IDE builds do not record timings. If a run is missing, expand **Maven project** and
[compare the checkout and history IDs](../CLI.md#choosing-a-maven-project) with the terminal.
Open **Maven Dashboard** and expand a module in **Module timeline** to see its recorded goals in execution order.
Running bars extend to the last refresh so you can see parallel work. **Slowest goals** ranks executions across all modules.
**Build cache** shows reported results as they arrive. Maven may report hits and misses only when the build finishes.
A skipped goal is not a cache hit. If test totals are incomplete, you can still see the cache results Maven reported.

To compare worker counts, record `bootui maven observe -- ./mvnw -T1 verify` and repeat with `-T4`.
Keep cache settings and test counts the same. The timeline shows peak and average concurrent modules.
Worker utilization measures occupied module slots from the first module start to the last finish, not CPU use.
Maven can use fewer slots than requested when you select fewer projects. Expand **Unused worker capacity**
to see when slots were free. More workers can help only if independent modules were ready while all slots were busy.

Run the same command again to compare it with the previous successful build. **Compare with** lists successful
runs with the same recorded goals and modules. Choose **No comparison** to hide the changes.
Expand **Largest goal change** to see which goals got faster or slower. BootUI totals repeated executions per module
when counts match. **Recorded work differs** shows timings for added or missing goals, skipped work and cache changes.
`bootui run` includes application uptime, so use **Compare last two** to jump from a launch to a pair of builds.

In **Downloads**, **Observed** means Maven used a mirror for that attempt. **Not reported** does not rule out
a caching proxy. Older recordings show **Unknown**. Expand the failed attempt count for troubleshooting, including
[HTTP 429 rate limits](../BUILD-CHECKS.md#core-extension-downloads) when Maven reports them. Maven can try another
repository and still succeed. Transfer times can overlap. If recording never started, check Maven's startup output.

**Open Maven Build** links to [configuration checks](./advisors.md#maven-build). Neither page starts Maven.
See [recording and storage](../CLI.md#maven-builds) for details.

## Spring DevTools

![BootUI Spring DevTools panel](../images/bootui-devtools.webp)

The Spring DevTools panel inspects `spring-boot-devtools` on Spring Boot 4: whether `Restarter` is active with
initialized restart URLs, the automatic classpath file-watcher settings (`spring.devtools.restart.*` poll interval,
quiet period, trigger file, watched entries, and condition-evaluation delta logging), and the active `devtools`
development property defaults (`spring.devtools.add-properties`) with effective vs. overridden status and secret
masking.

Manual restart is enabled only when `Restarter` is active and requires explicit confirmation. It demands the documented
JSON acknowledgement; an unrecognized reply reports an unknown outcome and re-reads status without retrying.

This panel is not applicable on Quarkus, which has its own dev-mode live reload.

## Dev Services

![BootUI Dev Services panel](../images/bootui-dev-services.webp)

The Dev Services panel shows local development services discovered from Docker Compose snapshots, Testcontainers beans,
and service connection metadata, and can show bounded logs for supported services. Restart controls appear only for
supported Testcontainers services, and only when `bootui.dev-services.restart-enabled=true`.

Opening the panel is side-effect free: lazy, prototype, and otherwise uninitialized service beans are skipped and
reported as warnings. Connection details, such as credentials in a JDBC URL, are masked before they reach the browser.
Container logs, bounded by `bootui.dev-services.log-tail-bytes`, follow the
[Log Tail](diagnostics.md#log-message-exposure) exposure rule: masked under the default `bootui.expose-values=MASKED`,
not read under `METADATA_ONLY`, and verbatim only under `FULL` or `bootui.mask-secrets=false`.

::: warning Masking covers recognizable secrets, not every secret
Container logs are masked only where a secret has a recognizable shape: the first word of a secret-like `key=value`
assignment, and the credential after an authorization scheme. A bare token, a short credential after a scheme with no
key, or a credential inside a connection string still surfaces here.
:::

On Quarkus the panel reports the framework's native Dev Services, captured from the build-time
`DevServicesResultBuildItem` snapshot, with the service name, container id, and masked injected configuration. Quarkus
manages live logs and restarts itself, so those controls are unavailable there.
