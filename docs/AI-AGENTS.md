# AI agents

BootUI can expose its advisor findings and runtime diagnostics to a local AI coding agent, so the agent can consult
your running application before proposing a fix and verify the fix afterwards. It works with GitHub Copilot, Claude
Code, and any other client that speaks the [Model Context Protocol](https://modelcontextprotocol.io) (MCP).

**Unreleased:** To start a supported app without editing the build, copy the
[prompt for your agent](SETUP.md#run-from-source). It uses the [launch guide](https://www.julien-dubois.com/boot-ui/llms.txt)
and checks for `bootui run` first. No [skill](#install-the-bootui-agent-skill), plugin or MCP client setup is required.

## Why use BootUI from an agent

An agent reading your source code can only guess at runtime behavior. BootUI gives it machine-readable context from
the running application instead:

- **Advisor scans** — architecture, REST API, Spring, Hibernate, JVM memory, Spring Security, pentesting, GraalVM and
  CRaC readiness. The agent gets the same prioritized, severity-ranked findings the panels show, with remediation hints.
- **Runtime diagnostics** — a correlated live activity feed (recent HTTP requests, SQL statements, exceptions, and
  security events grouped by request/trace), full exception detail (stack trace, causes, occurrences) by id, security
  audit events, SQL traces, distributed traces, log tail, HTTP exchanges, and retained thread contention/owner evidence,
  so the agent can correlate a failure with what the app actually did.
- **Core context** — application overview, health, effective configuration (secrets masked), beans, and request
  mappings.

Every tool reuses the same services and immutable DTO contracts as the browser UI, with compact agent projections
where needed, so the agent sees masked, bounded evidence, never raw internals. Method-probe shapes stay in the panel.
Runtime Insights' `evaluatedChecks` names checks positively evaluated without missing evidence, independently of
the query; `completeWindow` is false after journal eviction, drops, clears or recording pauses. Side Effects exposes
request-value matching, held-value and actual sink-check counts, skipped checks and
unconfirmed matches. Counts never expose input values; missing positive metadata cannot establish a clean
[CI runtime gate](ci/reference.md#runtime-gate).

::: details Dismissed Pentesting findings
`pentest_scan`, `get_pentest_report`, their CLI equivalents, and the REST API retain accepted findings with
`dismissed: true`, while finding totals and severity counts include only active findings. Dismissals use the exact
`PT-*` check ID from the shared local store and do not carry over from Security rule IDs. Reading the cached report
reflects a dismissal or restoration without rescanning, and scan evidence and coverage limits are unchanged.
:::

## MCP server or CLI?

Both surfaces use the same tool registry, panel policy and masking, with separate result limits. The CLI command table is generated
from the registry at build time. You can [limit MCP tools](#limit-mcp-tools) independently of CLI commands.

Quarkus 3 and Quarkus 4 select different extension coordinates but retain the `quarkus` discriminator and the same
BootUI tool/DTO contract. Check [generation-specific setup and release availability](setup/quarkus.md) before
installing an adapter. Quarkus Dev MCP is experimental and separate: enabling it does not enable or bridge BootUI MCP.

Use the [MCP server](#connect-an-agent-to-the-bootui-mcp-server) when your agent or IDE speaks MCP natively. The agent
discovers tools, schemas, and descriptions automatically and calls them as native tool calls, with no shell commands
and no JSON parsing glue. This is the path the rest of this page follows, and what the agent skill, the Claude Code
plugin, and Coffilot wire up for you.

Use the [CLI](CLI.md) when the agent's host can only run shell commands: a sandboxed or cloud agent with no MCP wiring,
a CI job, or a human running one-off checks. The agent skill falls back to `bootui` commands whenever its host does not
already expose BootUI's MCP tools.

For version-matched instructions, prefer `bootui docs cli`, `bootui docs properties`, or
`bootui docs --search "<text>"` over GitHub's main branch. These read bundled Markdown offline; add `--json` explicitly
for structured results. They describe the CLI release, while `bootui tools` remains authoritative for the application's
available diagnostics. `bootui update --check` checks release availability without changing files; `bootui update`
replaces an executable and requires the user's approval. JBang installations receive a reinstall command, and Windows
installations receive instructions to download, review, and run the installer after the CLI exits; neither upgrades
automatically. See [offline documentation](CLI.md#offline-documentation) and [updates](CLI.md#staying-up-to-date).

## Install the BootUI agent skill

BootUI ships an agent skill that teaches GitHub Copilot how to install and configure BootUI, inspect a running
application from the [command line](CLI.md) or the
[MCP server](#connect-an-agent-to-the-bootui-mcp-server), turn advisor findings into focused fixes, and verify
those fixes.

Install the canonical skill in any [Agent Skills](https://agentskills.io)-compatible coding agent:

```bash
npx skills add https://github.com/jdubois/boot-ui/tree/main/skills/bootui
```

The interactive installer detects supported agents and lets you select where to install the skill. Like any
third-party skill, review its instructions before installation.

With GitHub CLI 2.90 or later, GitHub Copilot users can inspect the skill before installing it:

```bash
gh skill preview jdubois/boot-ui skills/bootui
```

Then install it for the current project:

```bash
gh skill install jdubois/boot-ui skills/bootui
```

The skill works with Copilot cloud agent, Copilot CLI, the GitHub Copilot app, Copilot code review, and agent mode in
supported IDEs. You can also copy `skills/bootui` into a project's `.github/skills` directory manually.

Cursor and Claude Code users should prefer their plugin, which installs this skill and wires up the MCP server in one
step.

Repository-wide skill searches may show both `skills/bootui` and `plugins/bootui/skills/bootui`. Install
`skills/bootui`: it is the canonical consumer skill. The second result is an identical copy kept inside the portable
plugin because plugin clients install a self-contained directory and cannot follow a reference to the canonical file
outside it. A build test prevents the two copies from drifting.

## Application-improvement playbooks

The skill includes eight guides. Install the whole skill directory, including its references; the plugins bundle the same
guides. Ask for a goal and the agent loads the relevant playbook rather than running every diagnostic.

| Ask your agent to | Playbook |
| --- | --- |
| Find the most useful improvements | Application checkup |
| Investigate repeated SQL or transaction problems | Database efficiency |
| Explain a slow route | Slow endpoint |
| Diagnose exceptions or errors behind successful responses | Errors and hidden failures |
| Check that changed code ran and had the intended effect | Verify my changes |
| Investigate CPU, GC, retention, hangs, or thread growth | JVM performance and memory |
| Make start-up faster and measure the gain | Start-up performance |
| Review security findings, exposed routes, authorization/sink boundaries, and vulnerable dependencies | Security review |

For example:

> Use BootUI's database-efficiency playbook. Start with existing evidence, ask before fresh scans or reproductions,
> and propose an evidence-backed plan. Do not change code yet.

**Review first** is the default. For **fix within scope**, explicitly delegate the permitted work:

> Use the database-efficiency playbook. You may run the Hibernate scan and existing local integration tests, make focused
> fixes in the affected service/entity code, restart the dev app, and replay my specified local read-only request three
> times against the agreed test dataset to verify. Stop before migrations, dependency upgrades, external queries,
> or changes to API behavior.

The agent records that scope, retains a sanitized baseline, validates findings against source, and executes only covered
actions. The [assessment workflow](#assess-an-application-and-approve-an-action-plan) still requires separate permission
for sensitive actions; selecting the MCP `assess_application` prompt remains review first. A playbook name or
"fix automatically" is not blanket permission, and the host's permissions remain the enforcement boundary.

All guides work through existing MCP tools, the CLI, or plain HTTP; neither a CLI installation nor MCP setup is
mandatory. The optional BootUI Java agent adds method-execution, code-path, and side-effect evidence. Tests must exercise
the application being observed: passing tests in a separate JVM does not establish that its changed paths ran.

The JVM guide can additionally use already-installed compatible JDK tools and a local heap analyzer with explicit
permission. BootUI's live histogram is **not** HPROF retained-size/dominator analysis. Raw heap capture needs dedicated
approval for pauses, uncertain disk usage, and sensitive contents; JFR and raw dumps also need careful local handling.
Captures are not uploaded or sent to an AI provider automatically. Unavailable tooling or incomparable workloads produce
an explicit limitation, not a verified performance improvement.

The bundled [playbook index](https://github.com/jdubois/boot-ui/blob/main/skills/bootui/references/playbooks/README.md)
contains the shared budget, authorization, evidence, and reporting contract. These are agent workflows, not new tools
or server-side jobs.

The start-up guide measures with BootUI inactive, as production runs, and requires a behavior comparison before any
timing counts. It ranks options cheapest first: configuration (heap and GC sizing, an unpacked classpath, a JDK AOT
cache, TLD scan limits, targeted lazy initialization), then application changes, then Spring AOT processing and CRaC,
with GraalVM native image last. The repository's `Dockerfile-aot`, `Dockerfile-crac`, and `Dockerfile-native` are the
reference implementations.

## BootUI agents

The Claude Code plugin (`/plugin marketplace add jdubois/boot-ui`, then `/plugin install bootui@bootui`) and the GitHub
Copilot CLI plugin (`copilot plugin install jdubois/boot-ui:plugins/bootui`) install four BootUI agents. Each one runs a
playbook in its own context and returns an answer, the evidence behind it, a ranked plan, open questions, and what it
could not check:

| Agent | Ask it about |
| --- | --- |
| `bootui-operator` | A general checkup, including start-up, when the problem area is unclear |
| `bootui-performance` | Slow start-up and cold starts, slow endpoints, CPU, GC, memory, and threads |
| `bootui-database` | Repeated SQL, N+1 queries, transactions, Hibernate findings, and connection pools |
| `bootui-security` | Security findings, authentication and authorization, exposed routes, BOLA/BFLA & sink verification, and vulnerable dependencies |

Claude Code denies the agents its built-in edit and web tools, and Copilot allows them only reading, searching, shell
commands, skills, and the BootUI MCP tools. Shell access, outbound requests, BootUI's action tools (scans, clears,
sensor switches), and in Claude Code any other MCP server you have connected are limited by instruction, not by the
client. To make BootUI itself refuse every action during a review, start the application with `bootui.read-only=true`.
Claude Code ends an agent after 40 turns, so the agents write their report before then. The agents recommend; you
decide, and the main conversation applies the fixes. They act only on your request and never start from BootUI events
or on page load.

### Review first or ownership

An agent works in one of two modes, and your request chooses it. Review first is the default. Ownership applies only
when you grant it in words, for example "take ownership of the investigation" or "scans are fine"; naming an agent or a
playbook does not grant it.

| What the agent may do | Review first (default) | Ownership of the investigation |
| --- | --- | --- |
| Read BootUI evidence: panels, findings, metrics, traces, logs | Yes | Yes |
| Run its playbook's local advisor scans (for example security, pentest wire checks, architecture) and captures (heap analysis, thread snapshots) | Lists them for your approval | Runs them, one at a time, and reports each one's coverage |
| Send read-only GET requests to the application on localhost to reproduce a slow or failing route | Lists them for your approval | Sends them |
| Run active read-only pentest probes (`ARMED` + `READ_ONLY`, with no recorded GET writes) | Lists them for your approval | Runs them only if you also permit active pentest probes |
| Send package coordinates to the configured advisory provider (OSV.dev by default) | Lists it for your approval | Runs it only if you also permit outbound lookups |
| Send requests that change data; run mutating pentest probes (`DISPOSABLE_ENV`); clear, pause, or resume recordings; switch sensors or low-footprint mode; probe methods | Lists them for your approval | Lists them for your approval |
| Edit code, configuration, or build files | Never | Never |

Ownership widens what the agent collects; it does not let the agent change anything. Applying the fixes is a separate
grant to the main conversation, the skill's **Fix within scope**: name what it may edit, which tests to run, and
whether it may restart the application. Without that grant, the main conversation shows you the plan and waits.

### Calling an agent

Ask in the main conversation of Claude Code or GitHub Copilot CLI. When the request is about an application with
BootUI, the client can delegate to the matching agent; naming the agent makes the choice explicit.

| You want | Example request |
| --- | --- |
| A checkup, review first | "Check the application at http://localhost:8080 and tell me what to fix first." |
| A specific agent, review first | "Use the bootui-database agent: the orders page runs too many queries." |
| Ownership with local scans | "Use the bootui-security agent and take ownership of the investigation: run the scans you need, no outbound lookups." |
| Ownership including the vulnerability scan | "Use the bootui-security agent with ownership; outbound lookups to OSV.dev are fine." |
| Ownership, then fixes | "Use the bootui-performance agent with ownership to find why start-up is slow, then apply its first fix: you may edit `application.properties`, run `./mvnw test`, and restart the application." |

In Claude Code you can also mention an agent, for example `@agent-bootui:bootui-performance why is start-up slow?`.
To run a whole session as one agent, start the client with `claude --agent bootui:bootui-operator` or
`copilot --agent bootui:bootui-operator` (or the agent ID shown by `/agent` in your Copilot CLI version).

### Requirements and recommended setup

The agents read evidence from a running application, so the application itself must include BootUI:

| Requirement | Status | Why |
| --- | --- | --- |
| BootUI dependency in the build, ideally in a development profile | Required | BootUI runs inside the application; without it there is nothing to read |
| The application running locally with BootUI active | Required | Spring: `dev` or `local` profile, DevTools, or `bootui.enabled=ON`; Quarkus: dev mode |
| The BootUI plugin in Claude Code or GitHub Copilot CLI | Recommended | Installs the agents, the skill, and the MCP connection |
| BootUI's MCP server enabled (`bootui.mcp.enabled=ON` or the MCP Server panel) | Recommended | Gives the agents native tool calls |
| The [`bootui` CLI](CLI.md) | Recommended when MCP is off | The same tools from a shell, with stable exit codes |

The plugin alone is not enough: without the dependency and a running application the agents have no evidence and
say so. With the dependency and a running application but neither MCP nor the CLI, the agents still work over plain
HTTP to the application's `/bootui/api/cli` endpoint.

All agents follow one set of rules in the skill,
[`references/agent-core.md`](https://github.com/jdubois/boot-ui/blob/main/skills/bootui/references/agent-core.md),
which a client without subagents, or without a way to keep them read-only, can use directly in the main conversation:

- **Cursor** loads the plugin through Agent Plugins, which defines skills and MCP servers only, so it receives the skill
  and the MCP connection but not the agents. Cursor's own plugin format can carry agents, but documents only their
  `name` and `description`, with no read-only or tool restriction, so the BootUI agents are not shipped there.
- **Codex** plugins carry skills and MCP servers but not custom agents.
- **Codex, Gemini CLI, and other clients that read `AGENTS.md`**: add this section to your project's agent guide.

```markdown
## BootUI

For investigations of a Spring Boot or Quarkus application that has BootUI, load the `bootui` skill and follow its
`references/agent-core.md` with the matching playbook. Work review first. Run scans or send local requests only when
the user grants ownership of the investigation, and edit only within the scope the user names.
```

## Install the BootUI Cursor plugin

BootUI ships an [Agent Plugins](https://agent-plugins.org) payload that Cursor loads as a plugin. It bundles the same
agent skill and registers the local MCP endpoint, so it is the preferred Cursor setup once the plugin is available in
the Cursor Marketplace:

1. Open **Customize** in Cursor.
2. Find **BootUI**, select **Install**, and choose user or project scope.
3. Confirm that the `bootui` skill and MCP server appear.

BootUI must already be running with [MCP enabled](#connect-an-agent-to-the-bootui-mcp-server). The bundled connection points at
`http://127.0.0.1:8080/bootui/api/mcp`.

If the application uses another port or a custom [`bootui.api-path`](PROPERTIES.md), disable the bundled BootUI MCP
server in **Customize** and use the manual `~/.cursor/mcp.json` entry below with the correct URL. Do the same for an
application reached from a container or another host. If its raw peer is not loopback, a configured trusted proxy, or
a trusted container gateway, add its `Authorization` bearer token to your local configuration.
Agent Plugins does not expand environment variables in remote URLs, and the portable plugin deliberately
ships no credentials.

Agent Plugins names BootUI's transport `streamable-http`; Claude Code and VS Code call the same transport `http`, while
Cursor's personal MCP configuration omits the type. This is only client vocabulary: BootUI has always accepted
JSON-RPC over Streamable HTTP at `POST /bootui/api/mcp`.

## Install the BootUI Claude Code plugin

For [Claude Code](https://claude.com/claude-code), BootUI ships a plugin that bundles the same agent skill **and** the
MCP server connection, so there is no separate `claude mcp add` step. Add the marketplace and install it:

```
/plugin marketplace add jdubois/boot-ui
/plugin install bootui@bootui
```

The plugin registers the `bootui` skill and an HTTP MCP server pointing at `http://127.0.0.1:8080/bootui/api/mcp`.

Two things to know before your first call:

1. **Check the MCP server.** The plugin cannot turn it on for you. See
   [Connect an agent to the BootUI MCP server](#connect-an-agent-to-the-bootui-mcp-server).
2. **If your application does not listen on port 8080**, set `BOOTUI_MCP_URL` before starting Claude Code. The plugin
   reads it and falls back to the address above when it is unset, so this also covers a custom
   [`bootui.api-path`](PROPERTIES.md) or an application reached from a container:

   ```bash
   export BOOTUI_MCP_URL=http://127.0.0.1:8081/bootui/api/mcp
   ```

An agent reaching BootUI from an untrusted non-loopback peer must also present the bearer token; the plugin's
configuration carries no header, so register that server yourself with the
[`claude mcp add` form below](#connect-an-agent-to-the-bootui-mcp-server) instead.

Because BootUI is loopback-only by default, the plugin asks for no credentials and stores nothing. It is published from
this repository, so `/plugin marketplace update bootui` picks up every change to the skill. The plugin changes no
policy of its own: the [safety model](#safety-model) below — panel availability, read-only flags, and confirmation for
mutating actions — applies exactly as it does to any other MCP client.

## Connect an agent to the BootUI MCP server

The BootUI MCP server is a local, opt-in JSON-RPC 2.0 endpoint at `POST /bootui/api/mcp`. It is **disabled by default**
(fail-closed) and, like the rest of BootUI, rejects non-loopback peers unless access is explicitly enabled.
Configured trusted proxy ranges and trusted container gateways are loopback-equivalent for authentication;
`bootui.allow-non-localhost=true` alone does not confer that trust and requires a token for other peers.

The endpoint speaks both MCP eras. A client that opens with `initialize` gets MCP 2025-06-18 exactly as before; a client
that sends MCP 2026-07-28 per-request `_meta` (with the matching `MCP-Protocol-Version`, `Mcp-Method`, and `Mcp-Name`
headers) can call `server/discover` and gets `resultType`, the server's identity, and cache hints on every result. Both
eras see the same tools, prompts, policies, and limits. A modern call that asks for progress on a tool with real phases
answers on a request-scoped `text/event-stream`; every other response is a single JSON object. There is no `GET`
stream in either era (`405`). See [Protocol eras](#protocol-eras) for the details a client implementer needs.
For upgrades, see [MCP tool and configuration compatibility](#mcp-tool-and-configuration-compatibility).

**Unreleased:** [`bootui run`](CLI.md#run-from-source) requests local MCP for one launch unless
the app configures a mode. Check the reported state and URL. `--no-mcp` prevents enablement for the whole run.
The command does not run `bootui init` or change client settings.

1. **Run your app locally with BootUI active.** See [Setup](SETUP.md).
2. **If needed, enable the server.** Set `bootui.mcp.enabled=ON`, or flip the toggle at the top of the **MCP Server** panel
   (`/bootui/#/mcp-server`). The panel toggle overrides the property at runtime for the life of the process, so you can
   turn the server on only while you are pairing with an agent.
3. **Point your agent at the endpoint.** The MCP Server panel shows a ready-to-copy client configuration, with one tab
   per client because they do not agree on a shape. Replace `8080` with your application's port, or run
   `bootui init --vscode`, `bootui init --cursor`, or `bootui init --claude` (with `--url` or `--app <name>`) to
   preview or idempotently merge the local configuration without writing credentials.

   VS Code (`.vscode/mcp.json`) uses a `servers` block:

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

   Claude Code registers the server from a terminal in your project — though the
   [plugin](#install-the-bootui-claude-code-plugin) does this for you:

   ```bash
   claude mcp add --transport http bootui http://127.0.0.1:8080/bootui/api/mcp
   ```

   Cursor users should prefer the [plugin](#install-the-bootui-cursor-plugin). For a manual setup or an endpoint that
   differs from the plugin default, `~/.cursor/mcp.json` keys a remote server on `url` and takes no `type`:

   ```json
   {
     "mcpServers": {
       "bootui": {
         "url": "http://127.0.0.1:8080/bootui/api/mcp"
       }
     }
   }
   ```

   Most other clients — including the `.mcp.json` Claude Code writes — accept the `mcpServers` shape with an
   explicit type:

   ```json
   {
     "mcpServers": {
       "bootui": {
         "type": "http",
         "url": "http://127.0.0.1:8080/bootui/api/mcp"
       }
     }
   }
   ```

   No credentials are needed on loopback — the endpoint is exempt from BootUI's browser-only CSRF token so a local
   non-browser MCP client connects with a plain HTTP config, while the loopback, `Host` allow-list, and cross-site write
   defenses still apply.

4. **For an untrusted non-loopback peer, send the bearer token.** Loopback peers, configured
   `bootui.trusted-proxies` ranges, and a gateway trusted by `bootui.trust-container-gateway` bypass authentication.
   Any other peer allowed through `bootui.allow-non-localhost=true` answers `401` until it presents BootUI's token in
   the standard `Authorization` header. Host and cross-site-write checks apply in every case.
   Tick **Agent connects from another host or container** in the panel and the snippets gain the header. For Claude Code
   that is:

   ```bash
   claude mcp add --transport http bootui http://localhost:8080/bootui/api/mcp \
     --header "Authorization: Bearer <BootUI authentication token>"
   ```

   and for a JSON client, a `headers` entry beside `url`:

   ```json
   {
     "mcpServers": {
       "bootui": {
         "type": "http",
         "url": "http://localhost:8080/bootui/api/mcp",
         "headers": {
           "Authorization": "Bearer <BootUI authentication token>"
         }
       }
     }
   }
   ```

   The token is the value of `bootui.authentication.token`. When that property is blank, BootUI generates a new token at
   every start and logs it once — set the property to a stable value if you do not want to re-edit the client
   configuration after each restart. The browser console does not need this because it authenticates once and keeps an
   HTTP-only session cookie; a non-browser MCP client has no such fallback.

A `GET /bootui/api/mcp-server` status request returns the advertised tool list, which is handy for inspecting what an
agent will see before you wire it up.

### Tools the agent can call

Tools whose backing panel/controller is absent (for example Hibernate or Spring Security when those libraries are not on
the classpath) are not advertised. Calling one anyway answers JSON-RPC `-32602` with the reason in the message, such as
`Tool not available in this application: get_kafka_activity. Its Kafka panel is unavailable: …`, and in `error.data`
(`tool`, `panel`, and `reason` when the panel gives one). A name BootUI does not know at all still answers
`Unknown tool: <name>`. A tool of a disabled panel is refused in-band as disabled, whether or not it is advertised.

Each `tools/list` entry carries MCP `annotations` derived from the tool's kind: a read has `readOnlyHint: true` and
`idempotentHint: true`; an action has `readOnlyHint: false`, the `clear_*` actions `destructiveHint: true` (they discard
buffered evidence), clearing, pausing, and resuming `idempotentHint: true`, and `vulnerabilities_scan`
`openWorldHint: true` (it contacts the configured provider). Its `inputSchema` describes each argument for that tool: where an `id`
comes from, the words a `query` understands, one example, and the `default` a call gets when it omits `limit` (a
compacted tool's short page, otherwise `bootui.mcp.max-results`). The hints help an agent host decide when to ask the
user; BootUI's own panel and read-only gates still apply.

The Dependencies advisor keeps the `vulnerabilities_*` tool names and `bootui vulnerabilities` commands for compatibility.

**Unreleased:** In a Maven checkout, `get_build_report` reads observed builds and `get_build_advisor_report`
reads cached checks. [Verify the checkout](CLI.md#choosing-a-maven-project) before suggesting edits.
Use `downloadSummary` for [mirror and HTTP 429 evidence](SPECIFICATION.md#maven-builds) across the whole recording,
not just the download preview.
With approval, `build_advisor_scan` checks local declarations without executing Maven.
Its `tipCount` is separate from findings. Read `rules` with status `TIP` in the cached report for optional
experiments, including `snippet` and `followUpSnippets`. Page findings with `get_build_advisor_rule_violations`.
None of these tools runs Maven or edits project files.

- **Advisor scans (actions):** `build_advisor_scan`, `architecture_scan`, `spring_scan`, `hibernate_scan`, `database_advisor_scan`,
  `memory_scan`, `security_scan`, `pentest_scan`, `rest_api_scan`, `graalvm_scan`, `crac_scan`, and
  `vulnerabilities_scan` (the Dependencies advisor's explicit vulnerability lookup). Each runs the same scan as the
  panel's action button and answers with a
  [compact summary](#compact-answers-from-scans-and-capture-controls) pointing at its cached report tool;
  `vulnerabilities_scan` additionally sends package names/versions to the configured vulnerability provider (OSV.dev by
  default; selectable via `bootui.vulnerabilities.provider` or a custom provider bean) and, when EPSS is
  enabled, CVE ids to FIRST.
  Run it only with approval. Inspect `scan.status`, `scan.message`, `coverage`, and `scan.packagesSkipped`; partial or
  unknown evidence is not a clean result. `coverage.archivesFirstParty`/`firstPartyArchives` name the application's own
  module JARs, which are not a coverage gap. Fix candidates need compatibility checks, and EPSS is the highest available
  per-CVE probability, not a combined probability or severity. See [Dependencies checks](VULNERABILITIES-CHECKS.md).
  On Quarkus, `spring_scan`, `get_spring_report`, and `get_spring_rule_violations` run and read the Quarkus application
  advisor (QA-* rules); they keep their Spring names, shared with Spring Boot, so published CLI binaries and agent
  configurations keep working. A rule appears once per scan: in `results` when it found something, with any coverage
  gap stated on the finding and in `evidence.limitations`, or in `analysisErrors` when it could not be evaluated.
  `security_scan` also checks local project configuration for declared SpotBugs/FindSecBugs, Semgrep, SonarQube, and
  CodeQL setup. It never runs those tools; a local-analyzer-only result does not assess runtime security. The check runs only
  on explicit scans and stays silent when no build file exists.
  **Unreleased change:** unlike the latest release, `security_scan` can initialize the default SSL context and
  load key and trust stores to check [JSSE defaults](SECURITY-CHECKS.md#sec-tls-001-no-recognized-hybrid-ml-kem-group-in-the-default-jsse-named-groups).
  Do not infer hybrid TLS support from a missing `SEC-TLS-001` finding.
  The shared `SEC-WS-001` adds a passive INFO review of any declared WebSocket
  origin wildcard once per endpoint, even without Spring Security or a build file. MVC supports native
  handler/STOMP/SockJS declarations; WebFlux and Quarkus currently expose endpoint presence but not origin policy.
  Unknown policy limits coverage without an inferred pass or finding. No handshake is attempted; HTTP CORS is not
  handshake policy evidence. Review cookie-authenticated sockets for cross-site hijacking risk, without treating
  intentional public/token-authenticated sockets as vulnerabilities.
  `security_scan` also evaluates passive OWASP agentic/MCP checks (`SEC-AI-001..004`) when AI/MCP surfaces are present
  and passive OWASP Top 10:2025 configuration and wire checks (`PT-*`).
  Use `get_pentest_surface` (`bootui pentest surface`) for a read-only attack-surface map correlating routes, auth
  posture, AI/MCP tools, and observed `-javaagent` security sinks without sending traffic.
  When active local probing is armed (`get_pentest_status`), `get_pentest_personas`,
  `get_pentest_targets`, `start_pentest_targets`, `stop_pentest_targets`, `clear_pentest_targets`, `pentest_bola_scan`,
  `pentest_probe`, `get_pentest_findings`, `pentest_retest`, and `pentest_abort` learn live `GET` resource URLs on
  request and verify multi-user authorization boundaries and canary/differential sink reachability on `127.0.0.1`
  (guided end-to-end by the `security-review` playbook in `skills/bootui/references/playbooks/`).
- **Cached advisor reports:** `get_architecture_report`, `get_spring_report`, `get_hibernate_report`,
  `get_database_advisor_report`, `get_memory_report`, `get_security_report`, `get_pentest_report`,
  `get_rest_api_report`, `get_graalvm_report`, `get_crac_report`, and `get_vulnerabilities_report` return the last
  completed report without starting another scan. The Dependencies advisor's cached report remains
  `get_vulnerabilities_report`.
  **Unreleased:** with `bootui.hypersistence-optimizer.enabled=true`, the Hibernate and Database advisor reports also
  carry the retained findings of an already-created Hypersistence Optimizer in a separate `optimizer` section, or
  `null` without one: the Database report has its database server, JDBC Driver, and connection pool findings, the
  Hibernate report the rest. They never change BootUI rule scores.
  The REST API report includes the bounded `exposure` inventory from the last
  `rest_api_scan`; unknown documentation or authentication is not a finding, and Quarkus routes are build-time
  declarations rather than a complete live inventory.
  With the BootUI agent, the vulnerabilities report's `runtimeReach` says whether each dependency's classes, or a class
  its advisory names, loaded in this JVM; it is read when answered, never changes a severity, and `NOT_LOADED` means not
  loaded yet, not unreachable ([Runtime reach](features/advisors.md#runtime-reach)).
  Each advisory's `triage`
  exposes the developer's decision, VEX state, and optional justification, as stored in the project's CycloneDX VEX
  file. Accepted risk is distinct from a fix, confirmed remains counted, and a legacy dismissal has no inferred VEX
  state. Triage changes are UI/REST actions, not MCP or CLI mutations
  ([Vulnerability triage](features/advisors.md#dismissing-a-vulnerability)).
  Each dependency's `license` contains locally observed licence entries and an
  `incomplete` flag. The compact view retains one entry, prioritizing query matches, with a value of at most 40
  characters. Its source distinguishes embedded evidence from a coordinate-matched POM alongside a runtime JAR; neither
  verifies the JAR's contents. It omits SPDX IDs over 40 characters and marks truncation incomplete; query can match the
  value, SPDX ID, or category. Empty entries are unknown, not a licence clearance. These categories never change
  vulnerability scoring.
  Dependency `assessment.unassessedAdvisoryIds` is a bounded preview of query-only candidates whose details were not
  fetched; `unassessedAdvisoryCount` includes preview omissions. These are not interpreted findings or severity/count
  evidence. Report queries match retained candidate IDs and prioritize candidate dependencies after parsed findings;
  compact scan summaries count their associations separately as `unassessedAdvisoryCandidates`.
  Report pages keep at most two candidate IDs per dependency, query
  matches first, without changing its original candidate count or the full REST report's up-to-100-ID preview. Exact
  dependency queries keep this ID bound; query a retained candidate ID to bring it into the preview.
  The existing `advisories` object adds whole-report `unassessedCandidates` (before filtering/paging) and page-row
  `candidateIdsListed`/`candidateIdsOmitted`; the totals describe candidates, not interpreted findings.
- **Cached per-rule violations (reads):** `get_architecture_rule_violations`, `get_hibernate_rule_violations`,
  `get_spring_rule_violations`, `get_rest_api_rule_violations`, `get_memory_rule_violations`,
  `get_security_rule_violations`, and `get_database_advisor_rule_violations` page the retained details from that
  advisor's latest completed scan. Each takes required `id` (rule ID) and `scanId`, with optional `offset` and
  `limit`. They have the same stack/capability availability as their report, and remain usable in read-only mode.
- **Diagnostics reads:** `get_live_activity`, `get_request_profile`, `get_exceptions`, `get_exception_detail`,
  `get_security_logs`,
  `get_sql_traces`, `get_transactions` (Spring MVC/WebFlux only), `get_traces`, `get_log_tail`, `get_http_exchanges`,
  `get_http_routes`, and `get_rest_client_traces`.
  `get_http_routes` returns the [HTTP Exchanges route rankings](features/diagnostics.md#route-rankings): per method and
  route template, request and status-class counts, p50/p95/p99 and maximum duration, share of request time, and the
  evidence window they cover; its optional `limit` is the number of routes each ranking criterion contributes.
  `get_live_activity` returns the correlated feed the [Live Activity panel](features/live-activity.md) shows (HTTP requests, SQL
  statements, exceptions, and security events grouped by request/trace); `get_request_profile` takes the required `id`
  of a profileable request, scheduled run, or consumed message (also an insight exemplar). It returns a selection
  with `source: "journal"`, `"buffers"`, or `"none"`; a retained journal `journal` profile is preferred,
  and a retained HTTP-exchange `buffers` profile accompanies it for HTTP requests (or is returned alone as a
  fallback). It is not the single legacy REST DTO — see
  [Investigate one request](#investigate-one-request); `get_exception_detail` takes a required `id`
  (from `get_exceptions`, an `EXCEPTION` entry's `exceptionGroupId` in `get_live_activity`, never the entry's own `id`, or a profile exception's `exceptionGroupId`) and returns that exception
  group's full stack trace, causes, and individual occurrences. With the BootUI agent's opt-in `caught-exceptions`
  sensor, `get_exceptions` also returns `caughtInCode`: counts and the top findings of the exceptions application code
  caught. A finding was not seen rethrown or logged at `WARN` or above while the evidence was complete; `unknown`
  counts incomplete evidence, never a swallowed exception. The summary distinguishes rows below the finding threshold
  (`insufficient`) from rows with unknown, pending, or counted-only outcomes (`partial`); both counts can gate CI with
  `bootui exceptions list --fail-on insufficient`
  ([Caught in application code](features/diagnostics.md#caught-in-application-code)). `get_http_exchanges`, `get_sql_traces`, and `get_rest_client_traces` read bounded buffers
  that keep recent failed and slow records longer than routine ones; each includes a `retention` object with the
  capacity and the retained, reserved, and evicted counts, so an agent can tell a partial window from "it never
  happened". See [Failure-preserving retention](features/diagnostics.md#failure-preserving-retention).

  For durable history, a `get_live_activity` query can combine `namespace:<value>`, `application:<value>`,
  `run:<value>`, `instance:<value>`, and `route:<value>` with a type, severity, or free text. Returned origins
  disambiguate equal local IDs; unscoped output warns when it spans applications or runs. Cross-namespace selection is
  refused unless the application opts in. `get_request_profile` does not accept historical scope qualifiers; use an
  origin-scoped browser profile for a previous run.
- **Runtime Insights reads:** `get_runtime_insights`, `get_runtime_insight`, `get_runtime_impact`,
  `get_runtime_run_comparison`, and `get_resource_profile`, compact facts an
  agent can refuse to act on; see [Runtime Insights for agents](#runtime-insights-for-agents).
- **Core context and integration reads:** `get_overview`, `get_health`, `get_config` (masked), `get_beans`,
  `get_mappings`, `get_loggers`, `get_conditions`, `get_http_sessions`, `get_scheduled_tasks`, `get_fault_tolerance`,
  `get_cache_stats`,
  `get_database_connection_pools`, `get_database_connection_pool_sizing` (measured and simulated JDBC demand and
  verified `.properties` mapping), `get_postgresql_report`, `get_mysql_report`, `get_oracle_report`, `get_metrics`,
  `get_live_memory`, `get_low_footprint`, `get_jvm_tuning`, `get_jvm_tuning_advisor` (memory planning, workload and GC
  observations, collector candidates and run comparison), `get_startup_check`, `get_heap_dump_report`,
  `get_threads`, `get_thread_snapshots`, `get_thread_analysis`, `get_thread_detail`, `get_thread_observation`,
  `get_startup_timeline`, `get_profile_diff`, `get_spring_data_repositories`,
  `get_flyway_migrations`, `get_liquibase_changesets`, `get_spring_security`, `get_ai_overview`, `get_emails`,
  `get_kafka_activity`, `get_rabbitmq_activity`, `get_jms_activity`, `get_agent_status`, `get_devtools_status`,
  `get_dev_services`,
  `get_hibernate_statistics` (Hibernate ORM counters; it never enables statistics, and reports `available: false` with
  the reason while they are off), and `get_websockets` (endpoints, sessions, subscriptions, and frame metadata, never a
  payload). `get_spring_data_repositories` lists only available metadata from initialized Spring Data factories;
  an empty result does not rule out lazy repositories. Stack-specific or unavailable capabilities are omitted.
- **Code Inventory read:** `get_code_inventory`, whether the code changed since the previous run executed in this run;
  see [Did my change run?](#did-my-change-run).
- **Code Paths reads and baseline controls:** `get_code_paths`, which application methods each route spends its time in,
  plus `compare_code_paths`, `pin_code_paths_baseline`, and
  `clear_code_paths_baseline` for Baseline vs. Current method own-time and call-count diffs; see
  [Where does the handler's time go?](#where-does-the-handler-s-time-go).
- **Method probes:** `start_method_probe`, an action that needs the user's separate approval, and `get_method_probe`;
  see [Did this method run, and how?](#did-this-method-run-and-how).
- **Side Effects read:** `get_side_effects`, which processes, hosts, and other side-effect sensor rows each route or background
  execution produced; see [What side effects did the application start?](#what-side-effects-did-the-application-start).
- **Bounded controls (actions):** `clear_exceptions`, `clear_sql_traces`, `pause_sql_trace_recording`,
  `resume_sql_trace_recording`, `clear_transactions`, `pause_transaction_recording`, `resume_transaction_recording`,
  `clear_traces`, `clear_rest_client_traces`, `pause_rest_client_recording`, `resume_rest_client_recording`,
  `postgresql_read`, `mysql_read`, `oracle_read`, `analyze_heap_dump`, `start_method_probe`,
  `enable_low_footprint`, `disable_low_footprint`, `enable_agent_sensor`, `disable_agent_sensor`, and
  `pin_code_paths_baseline`, `clear_code_paths_baseline`, `start_resource_profile`,
  `stop_resource_profile`, `pin_resource_profile_baseline`, and `clear_resource_profile_baseline`. The Java agent actions take a switchable sensor id such as
  `security-sinks`; use them only with the user's approval, and read `get_agent_status` to confirm the result. They
  require an attached, armed agent and are refused by Java Agent panel read-only policy. Overrides last only for this JVM.
  Enabling `security-sinks` includes its JDK checks; request-value matching additionally requires
  `bootui.agent.security-sinks.request-values=true` at startup. These tools never capture or download a heap dump,
  execute an HTTP probe, mutate a database, clear a cache, restart a dev service, or run an agent
  command. The capture controls and the database reads answer
  [compactly](#compact-answers-from-scans-and-capture-controls); the matching read tool returns the rows.
- **Browser only, by design:** HTTP Probe (it sends requests the user composes), enabling Hibernate statistics, the
  WebSockets capture switch, changing a logger level, and the other panel controls not listed above have no MCP tool or
  CLI command. An agent should point the user to the panel rather than work around it.

### Low-footprint mode

On Spring MVC, WebFlux, and Quarkus, `get_low_footprint` passively reads the existing mode; `enable_low_footprint`
and `disable_low_footprint` switch it with **the user's approval**, without arguments. The CLI equivalents are
`bootui low-footprint status`, `enable`, and `disable`. Live Memory disabled policy refuses all three; global or
Live Memory read-only policy refuses both actions. CLI access does not require enabling the MCP server.

Enabling pauses existing BootUI recorders, **irreversibly clears buffered diagnostics**, and requests GC, which the JVM
may defer or ignore (`-XX:+DisableExplicitGC`). Repeated enable does no new clear or GC. The mode is process-local,
starts off after restart, and never expires. Disabling releases the hold without restoring cleared data or changing an
individual recorder's pause setting. Actions return compact state, warnings, failed components, and an optional
offload summary; status lists each component's actual suspension outcome. Quarkus never creates a lazy store to pause
it; components created after enabling are not held. Inspect failures rather than assuming every source stopped.

Affected successful reads, including Overview's global context, add a top-level `lowFootprint` object beside their
existing fields: `active`, `paused`, `sinceEpochMillis`, relevant component IDs, warnings, and a resume hint.
`paused: true` means relevant buffered evidence is wholly or partly paused, **not that the application was idle**.
Native statistics, configuration, memory diagnostics, permitted advisor scans, and the Java agent continue to work.
Code Paths, Code Inventory, and Side Effects can lose journal correlation while instrumentation keeps running.
Inactive and unaffected payloads are unchanged. Browser REST DTOs are not augmented.

SQL, transaction, and REST-client resumes and new method probes are refused while held: disable the mode first with
approval. Clear and pause controls remain usable and report effective `capturing: false` for a held recorder.
MCP refusals are in-band `isError: true`; CLI refusals are HTTP 409 / exit `1`. Paused reads still succeed with exit
`0`. Unknown or cleared IDs retain their normal errors. Older CLI binaries keep their existing commands and accept the
additive JSON fields; new command leaves require a CLI whose bundled manifest includes them.

### Investigate one request

`get_live_activity` says which execution was slow or failed; `get_request_profile` opens its retained evidence. The workflow is the same
through MCP and the CLI:

1. **List activity.** Call `get_live_activity` (`bootui activity --limit 50 --json`) and pick the `REQUEST` entry in
   question (or a scheduled/message execution). Only entries with `profileable: true` have a profile, and `sqlNPlusOneSuspected` or an `ERROR` or `SLOW`
   severity marks the ones worth opening. For durable rows, narrow one origin with
   `namespace:<value> application:<value> run:<value>` query qualifiers; add `instance:` or `route:` when useful.
2. **Fetch its profile.** Call `get_request_profile` with that entry's `id` (`bootui request-profile <id> --json`). The
   `source: "journal"` carries the `journal` profile's timeline, route or execution label, resources and touched
   metadata. `source: "buffers"` carries the `buffers` HTTP-exchange profile's normalized SQL groups with N+1 flags,
   application call sites, exceptions, security events, REST client calls, cache accesses, timing, correlation tiers
   and truncation counts. A child tiered `PROPAGATED` ran in a task the BootUI
   agent propagated from the request to a JDK executor, as exact as `REQUEST_ID`; `correlationTiers` reports
   `PROPAGATED` unavailable, with the reason, unless the agent's `executors` sensor propagates for the application. It
   follows the same panel policy and masking as the browser. When both are retained, `buffers` also accompanies the
   journal result so its SQL grouping and exception ids remain available. The buffer profile includes a trace whose
   values follow [Trace value exposure](features/diagnostics.md#trace-value-exposure). An id that neither the runtime
   journal nor the HTTP-exchange buffer retains is a tool error naming both windows: it was evicted, cleared, or never
   recorded, so pick a current id rather than retry. `source: "none"` with `available: false` and an
   `unavailableReason` is kept for what another id cannot fix: the journal is off, the id's panel hides it, or the
   request carried nothing to correlate. See [Unknown ids and unavailable capabilities](#unknown-ids-and-unavailable-capabilities).
3. **Follow each exception.** When the `buffers` profile is present, its exceptions carry an `exceptionGroupId`; pass it to
   `get_exception_detail` (`bootui exceptions show <id> --json`) for the stack trace, cause chain, and recent
   occurrences.

The tool belongs to the Live Activity panel, so it is unavailable when that panel is disabled. In the browser,
**Copy for AI** in the profile drawer and in an Exceptions detail renders the same evidence as one Markdown document,
previewed with what it omits before anything reaches the clipboard. It sends nothing to any AI provider.

### Runtime Insights for agents

[Runtime Insights](features/runtime-insights.md) answers what this run did that no single panel shows. Its read and
bounded JFR profiling tools return short, stable facts rather than a dashboard:

These MCP tools read the current application run. Historical Runtime Insights require the scoped REST endpoint;
archived reports are bounded and explicitly partial when events/details/metadata are absent,
and cannot consult the current Java agent.

| Tool | CLI | Returns |
| --- | --- | --- |
| `get_runtime_insights` | `bootui insights list [--query Q] [--limit N]` | The completed HTTP exchanges in `requests`, coverage, the checks that did not fully run, then at most `limit` (8) observations: id, status, one sentence, eligible and affected counts, tier, one exemplar request id, a `verify` line, and `listed`. The `insufficient` and `partial` counts cover every observation matching `query`, including rows omitted by `limit`, and can gate CI with `--fail-on insufficient`. For this CLI gate, omitting `--query` requests `all`; an explicit query remains scoped. Past the limit listed rows come first and every kind is listed once before any kind twice, and a limitation names what was left out. Then at most 8 `notExercised` routes. `query` is empty (matches the browser's review-candidate default, including SQL, ORM, pool, 5xx/100%-4xx exception, framework `ERROR`, and AI loop/growth candidates while leaving routine time breakdowns, 4xx summaries, and GC/heap rows out with a limitation naming each omitted kind and count), `all` (every observation, still bounded by `limit`), `latency`, `repeated-selects`, `new`, `security`, `diff`, an observation kind such as `proxy-bypass`, or a route, table, bean, or class. Every query but the empty one also matches rows the default list leaves out |
| `get_runtime_insight` | `bootui insights show <id>` | One observation with every check and at most 20 evidence rows; open its exemplar with `get_request_profile`. Its explicit `INSUFFICIENT` or `PARTIAL` status fails `--fail-on insufficient`. A row the default list leaves out says where its evidence is shown first among its limitations |
| `get_runtime_impact` | `bootui insights impact <id>` | For a route, bean, class, method (`Class#method`, with parameter types such as `Class#method(String)` for one overload), repository, table, cache, host, or event type: the routes that ran through it, those that did not, and those sharing a resource, at most 8 each with their totals and a limitation naming the rest, or `AMBIGUOUS` with candidates. A bare method name, such as `applyDiscount`, resolves through Code Inventory, `AMBIGUOUS` when several classes declare it; parameters that match no overload return `NOT_FOUND` with the real overloads as `candidates`. With the BootUI agent, a method's `observed` routes are those whose requests' own call trees ran it (`observedFrom: ROUTE_TREES`, each with `executedRequests`), and `notObserved` routes ran without showing it, which proves nothing |
| `get_runtime_run_comparison` | `bootui insights compare [<id>]` | Omitted `id` or `previous` selects this application's newest kept run, including listener-only or idle runs; another application sharing the JVM is never compared. A run id from `runs` selects another. Comparability first, then `codeChanges` (with the BootUI agent: at most 8 changed or added methods, not run yet first, each with its status and the routes that ran it), then `sideEffects` (with the agent: hosts, file patterns, processes, and variable names new, gone, or whose owner was not exercised, per sensor `COMPARED`, `PARTIAL`, or `NOT_COMPARED` with the reason; at most 8), then at most 8 route/execution behavior rows and edges; latency is left out |
| `get_resource_profile` | `bootui resource-profile status [--query Q]` | Passive JFR `Profile resources` session state, sampler, CPU samples, estimated allocated bytes, virtual-thread pinning, up to 20 routes with hot frames, and `comparison` against the `PINNED` or `PREVIOUS_RECORDING` baseline (`GREW`, `SHRANK`, `NEW`, `GONE`, `UNCHANGED`, CPU share/allocation/pinning deltas, and hot-frame changes); optional `query` filters by route, frame, or status; starts nothing |
| `start_resource_profile` | `bootui resource-profile start` | **Action**: starts a bounded JFR session (`bootui.resources.jfr.max-duration`, default `30s`) with explicit user approval; refused when read-only or held by low-footprint mode |
| `stop_resource_profile` | `bootui resource-profile stop` | **Action**: ends the running JFR session immediately and returns its joined route samples and baseline comparison |
| `pin_resource_profile_baseline` | `bootui resource-profile baseline pin` | **Action**: pins the latest completed JFR session as baseline so later recordings compare against it |
| `clear_resource_profile_baseline` | `bootui resource-profile baseline clear` | **Action**: clears any retained JFR baseline session |

**Every insights answer names the next call.** Each of the four insights answers (`get_runtime_insights`, `get_runtime_insight`, `get_runtime_impact`, `get_runtime_run_comparison`) carries `next`: at most three follow-up calls, each
with the `bootui` `command` line, the MCP `tool` and its `arguments`, and `why`. The list names the lead observation's
evidence (`get_runtime_insight`, call sites included), one request that shows it (`get_request_profile`), the kind a
`limit` left out, and for an anonymous-access observation the security rules (`get_spring_security`, on Spring),
the route's mapping (`get_mappings`), and the route's attack-surface authorization posture (`get_pentest_surface`
when `get_spring_security` is absent). An `AMBIGUOUS` or `NOT_FOUND` impact names the candidates, `get_beans`, or `get_mappings`. An
unknown or evicted observation id, and a run id no kept run has, are tool errors instead, whose message names
`get_runtime_insights` or `previous` and the runs still kept. Only tools the application advertises are named, so Quarkus is never told to call a Spring-only tool;
a named tool whose panel is disabled is still refused like any other call.
Calling a tool without its required `id` fails with the message naming where the id comes from, such as `Missing
required argument: id (an observation id from get_runtime_insights)`. In the panel, the change impact's `next` is
always empty.

`INSUFFICIENT`, `PARTIAL`, `NOT_APPLICABLE`, `UNAVAILABLE`, and `NOT_COMPARABLE` are not successes, and an empty list
never means healthy: read `requests`, `checksNotRun`, and `limitations` first. `checksNotRun` also lists a check that
ran but left evidence out, as `<kind>: EVALUATED, partly: <what it could not see>`, such as changed methods the agent
could not track; what a check judged and does not report, such as fast calls, is not listed. `requests` counts completed HTTP
exchanges only. `requests: 0` means not exercised only when the limitations say so: an observation that names a
request or execution, a limitation naming retained scheduled runs or consumed messages, or evicted events mean work
ran that `requests` does not count. A run-level observation with no exemplar does not. If comparison's limitations
say HTTP Exchanges is disabled or unavailable, that comparison's run references retain `requests: 0` as a hidden
count, not evidence of zero traffic. Source-panel policy also hides disabled sources' counters, fingerprints,
exception classes, execution names, and edges, with a “not compared because &lt;panel&gt; is disabled” limitation;
configuration comparability and restart timings are independent facts.
Run comparison returns `PARTIAL` when admission drops, clear boundaries, aggregate limits, or unknown legacy
completeness prevent comparing some dimensions: reliable rows remain, but empty rows never prove no change.
Evidence eviction alone does not invalidate incremental aggregates. After a clear, fresh complete requests and jobs
remain comparable; a crossing completion cannot supply zero SQL for work the clear discarded. HTTP capture off,
dropped HTTP completions, and clears also make whole-run unexercised routes unknown, without hiding retained positive
route evidence. The same status, limits, and decisions appear in browser, MCP, and CLI output.

The `diagnose_runtime_issue` prompt starts
with `get_runtime_insights`, calls it again with `all` or the route when nothing listed explains the issue, then one
`get_request_profile`, and for a slow route whose time is in its handler,
`get_code_paths` when the agent is attached, and it words a dependency reached or request input matched verbatim as a
check to verify against source and configuration, never as a vulnerability verdict. That includes
`request-input-in-sink` rows of the opt-in `security-sinks` sensor (`get_side_effects` with `query=security-sinks`),
such as "request input reached this SQL text unchanged": the prompt asks the agent to check that the value is bound,
escaped, or chosen from a fixed list. Its JDK rows are checks too: verify deserialization's input origin and
`ObjectInputFilter`, an algorithm's security or non-security purpose, and certificate-chain and hostname validation;
an application trust-manager class alone is not a trust-all verdict. Read each group's coverage and disabled reason.
`assess_application` marks unrecorded checks unavailable, never clean, and suggests listing `security-sinks` in
`bootui.agent.sensors` for these JDK checks. Request-input matching separately requires
`bootui.agent.security-sinks.request-values=true`; the agent suggests it rather than setting it
([the security-sinks sensor](features/java-agent.md#the-security-sinks-sensor)). The
`verify_after_change` prompt starts with `get_code_inventory` and `changed` (see [Did my change run?](#did-my-change-run)),
names `start_method_probe` as the next step when the edited method still did not run after the test that should reach
it, calls `get_runtime_impact` on each changed method it names (`Class#method`), or on the changed symbol when it is
known, runs the tests, calls
`get_runtime_insights` with `query=repeated-selects`, then `get_runtime_run_comparison` with `previous`, and stops.

**Change, then verify.** An agent editing code uses the four tools as one loop:

1. Before editing `OrderService`, `bootui insights impact OrderService --json` lists the routes this run exercised
   through it, the mapped routes it reaches that no request did, and the routes sharing its tables. Those are what the
   tests must reach. With the BootUI agent, `bootui insights impact 'OrderService#total' --json` narrows that to the
   routes whose requests ran the method itself; a route under `notObserved` ran without showing it, which is not proof
   it never does.
2. After the edit and a DevTools restart or Quarkus live reload, run the tests, then
   `bootui insights list --query repeated-selects --json`. Narrowing to `repeated-selects` isolates query repeats from
   other findings; a statement repeated after the handler
   returned is reported by `lazy-sql-after-handler` instead, with its cause. Absence is evidence only when the
   route it named ran again: check `requests` and `notExercised`.
3. Then `bootui insights compare --json` (or `compare previous`), and stop. With the BootUI agent, its `codeChanges`
   come first: the methods changed since the previous run, which ran, and on which routes; its `sideEffects` then name
   a new host, file, process, or variable a route uses, only for sensors marked `COMPARED`. Omitted `id` or `previous`
   selects the newest kept run, including listener-only and idle runs. A new statement fingerprint or a higher statement count
   per request on a route is a behavior change the agent caused; `INSUFFICIENT` means the tests did not reach the
   route 3 times in both runs, not that nothing changed. Do not edit from a latency row.

**Analyze after tests.** Tests are where realistic traffic comes from: run the application's integration or browser
tests against the running application, then `bootui insights list --json`. In the browser, **Copy for AI** on an
observation renders the same evidence as one Markdown document, previewed before anything reaches the clipboard.

### Did my change run?

With the [BootUI agent](features/java-agent.md) attached, [Code Inventory](features/java-agent.md#code-inventory)
answers the question an agent most needs after an edit: did the method it changed execute, and on which route?

| Tool | CLI | Returns |
| --- | --- | --- |
| `get_code_inventory` | `bootui code inventory [--query Q] [--limit N]` | The summary first (this run, N of M tracked methods executed, changed, added, and removed counts, dependency counts, limitations), then at most `limit` (25) rows of `query`: `changed` (the default; the methods changed or added since the previous DevTools restart or Quarkus live reload, not executed first, each with its status and the first request id and route that ran it), `never-executed`, `not-tracked`, `executed`, `dependencies` (declared jars not loaded in this run first), or a package, class, or method name (`applyDiscount`, `OrderService#applyDiscount`) |

The tool is advertised only while the agent's inventory sensor records this run, like every tool of an unavailable
panel; read `get_agent_status` once to learn whether it can be, and why not. `summary.available: false`, from a run
that stopped recording since, carries the reason too. `NEVER_EXECUTED` on a changed method means the change has not run yet:
run the test or send the request that reaches it, then call the tool again before reading any latency. `NOT_TRACKED`
is not evidence either way, and a jar `NOT_LOADED` in this run is not proof it is unused. Runtime Insights reports the
same gap as `changed-code-not-executed`.

**Verify, then probe.** When a changed method is still `NEVER_EXECUTED` after the test or request that should reach
it, the next step is a [method probe](#did-this-method-run-and-how): with the user's separate approval, start one on the
method as Code Inventory names it, poll `get_method_probe` until the probe is `active` (it starts `starting`, and the
method is retransformed afterwards), rerun the same test or request before its `endsAt`, then read `get_method_probe`
again. `invocations` at 0 is evidence that path never reaches the method (the wrong route, the wrong bean, or never
wired) only when the probe was active before the rerun and is still active after it, or the rerun finished before its
`endsAt` and it did not end early; a probe that never became active, failed, or ended before the rerun finished is
inconclusive; `get_code_paths` on the
route shows what it did run. The `verify_after_change` prompt and the [agent skill](#install-the-bootui-agent-skill)
follow this workflow. [Set up the Java agent](setup/java-agent.md) walks through it from a fresh application.

### Before relying on the BootUI agent

The server's instructions tell an agent to call `get_agent_status` once before relying on any tool or observation that
needs the BootUI agent, so it learns up front whether Code Paths, Code Inventory, Side Effects, and method probes can
answer, rather than one refused or unadvertised tool at a time. An observation `NOT_APPLICABLE` because it requires the
BootUI agent (or one of its sensors) was **not measured**: it is never healthy, never "nothing to worry about", and
never a passed check. `ARMED` means the claim was accepted, not that every asynchronous sensor self-test passed.
Inspect the sensor states and reasons. After executor snapshot overflow, a reused task can have run under another
submitter's request context: the tool description and Java Agent panel warn about this, and disabling a sensor does not
reset its cumulative overflow or never-applied counters.

### Where does the handler's time go?

With the [BootUI agent](features/java-agent.md) attached, [Code Paths](features/java-agent.md#code-paths) names the
application methods a route spends its time in, from the agent's `code-paths` sensor.

| Tool | CLI | Returns |
| --- | --- | --- |
| `get_code_paths` | `bootui code paths [--query Q] [--limit N]` | At most `limit` (10) routes matching `query` (blank for every route; else a route, or part of a route or of a method its requests ran, a route's first request included), slowest warm median first, each with its warm requests, median and 95th percentile, `assemblyOnly`, and top methods by self time per request; for a single route, its method nodes with the most self time, each with `calls`: the SQL, REST client, cache, and AI calls it issued per request, by kind; then the excluded methods, limitations, and optional `baseline` metadata |
| `compare_code_paths` | `bootui code compare [--query Q] [--limit N]` | Compares warm route and method call trees against the `PINNED` (post-pin warm window or post-reload run) or `PREVIOUS_RUN` baseline, regressions first; `query` accepts `slower`, `faster`, `new`, `not-exercised`, `unchanged`, or a route or method name; for a single route, `hottestNodes` lists method nodes ordered by largest own-time and stamped-call change (`SLOWER`, `FASTER`, `NEW`, `REMOVED`, `UNCHANGED`) |
| `pin_code_paths_baseline` | `bootui code baseline pin` | **Action**: pins current settled warm trees as baseline and opens a post-pin measurement window; refused when read-only or when no route has a warm tree yet |
| `clear_code_paths_baseline` | `bootui code baseline clear` | **Action**: clears any retained Code Paths baseline and closes any post-pin window |

Like `get_code_inventory`, it is advertised only while the sensor records this run. Times are per warm request, each
route's first recorded request kept apart. A node's `calls` are the recorded calls stamped with it: it was the innermost
instrumented method open on their thread when they ran. Their time is part of the node's self time. A statement
Hibernate flushes at commit runs after the `@Transactional` method returned, in the transaction interceptor around it,
so it shows under the method that called the `@Transactional` one. A call issued while no instrumented method was open,
as in a filter or while the response is written, and a call recorded on another thread than the one that issued it,
such as a streaming AI call, show under no node, and the limitations count each apart. `route-time-breakdown` splits
only the handler's other work by each method's own time, its self time minus its stamped calls, and not at all when
calls without a stamp take a tenth of the handler or none is stamped; `repeated-selects` names the method that issued
a repeated statement, past an application repository or DAO method to the method that called it. An `assemblyOnly` route's handler ran on an event loop, returned a reactive or asynchronous
result, or BootUI could not tell where its work ran, so its tree times assembly, not the work. Node percentiles are
approximate (≈), interpolated within log2 buckets. The `diagnose_runtime_issue` prompt calls it for a slow route whose time is in its handler.

### Did this method run, and how?

A [method probe](features/java-agent.md#method-probes) records one application method's next invocations: metadata
only, in every exposure mode. A probe the user started in the Code Paths panel with argument and return shapes
says so (`recordShapes`), but `get_method_probe` never returns those shapes, in any exposure mode: its
`shapesHiddenReason` says they are shown in the panel only.

| Tool | CLI | Returns |
| --- | --- | --- |
| `start_method_probe` | `bootui probe start <method>` | An action: starts a probe on `id`, the method as `binary.Class#name`, with its JVM descriptor for an overloaded one (`com.example.PriceService#quote(I)J`), as Code Paths and Code Inventory name it. Returns the probe, `starting`. A method that cannot be probed is a client error (REST/CLI 400); an unavailable or busy probe service is 409. Disabled/read-only panel policy refuses the action before it runs (REST/CLI 403, CLI exit 2); MCP reports refusals in-band with `isError: true`, not an HTTP status in the result. Without the agent, the tool is normally not advertised |
| `get_method_probe` | `bootui probe show <id>` | The probe `id`: its state (`starting`, `active`, `ending`, `ended`, `failed`), `endReason` or `failure`, `waitingForClass`, `async`, and each recorded invocation's duration, thread kind, request id, outcome or exception type, and calling frame |

A probe records at most 20 invocations, for at most 60 seconds, five at once, and ends with the run; the agent enforces
those bounds where the method runs and then removes its instrumentation. It never records an argument or a return value.
**Ask the user before starting one**, as for `memory_scan` or `pentest_scan`: it changes the running application's code
for its window, even though read-only policy refuses it. The loop it serves: start a probe on the method an edit
changed, poll `get_method_probe` until it is `active`, run the test or send the request that should reach it before the
probe's `endsAt` (60 seconds from activation; prefer the request to a slow test run), then read `get_method_probe`
again. `invocations` at 0 is evidence the path never reaches the method (the wrong route, the wrong bean, never wired)
only when the probe was active before the code ran and is still active after it, or the code finished before its
`endsAt` and it did not end early: `start_method_probe` returns `starting` and the agent retransforms the method
afterwards, so a fast rerun can finish before the probe records anything, and a slow one can outlast its window, which
then ends during the rerun. A probe that never became active, failed, or ended before the rerun finished is
inconclusive, and `dropped` above 0 counts invocations it could not record. A probe
`waitingForClass` has not seen this run load its class yet; an `async` method's durations time the assembly of its
reactive or asynchronous result, not the work that runs later.

### What side effects did the application start?

With the [BootUI agent](features/java-agent.md) attached, [Side Effects](features/java-agent.md#side-effects) lists the
side-effect sensors and, in this version, the processes application code starts from the agent's `processes` sensor,
its network from the `network` sensor: hosts and ports it connects to, datagrams it sends, and names the JVM resolves,
each with the recognized client and whether any panel captured the work, the files it opens, deletes, moves,
and copies from the `files` sensor, and, opt-in, the environment variables and system properties it reads from the
`environment` sensor, the blocking calls started on an event loop from the `blocking` sensor, and, opt-in, the threads it starts and
the executors it creates from the `thread-activity` sensor, with those a request left running when it ended
(`leftRunning`) and how many a request starts (`count` / `requests`), and, opt-in, the thread locals a request or a job
left set on its pooled thread from the `thread-locals` sensor, named by the static field holding them, never their
values, and, by default, the sockets, and with `files` the file streams, from the `resources` sensor: those the collector reclaimed without
`close()` (`failed`, the leak), and those still open after their request (`leftRunning`) or closed after it
(`completed`), a pool's or a cache's hand-off. Ask with `query` `not captured` for the outbound calls no panel shows (an SDK's own socket, say).

| Tool | CLI | Returns |
| --- | --- | --- |
| `get_side_effects` | `bootui side-effects [--query Q] [--limit N]` | Every sensor's coverage, then at most `limit` (20) rows matching `query`: a sensor id such as `processes`, `network`, `files`, `blocking`, `thread-activity`, `thread-locals`, or `resources`, `not captured`, part of a route, target, client, or call site, or a request id among a row's exemplars, most frequent first; process rows name only the sanitized command name (cut at whitespace or `=`, basename-only, non-safe characters as `?`); network rows a host and port or a looked-up name, the client, and `capture` (`captured` with `capturedBy`, `not-captured`, `infrastructure`), never a byte; file rows a path pattern with its kind, location, and origin, never contents; environment rows a name, never a value; blocking rows the operation (`sleep`, `wait`, `park`, `network`, `file`) and the event loop's thread family, with how long it blocked; each with counts, failures, exits or connections, durations, call site, bean method stamp, and up to three request ids |

Like `get_code_paths`, it is advertised only while the agent is armed for this run. Rows are per run and bounded by
the agent evidence contract. When HTTP Exchanges is disabled, route rows merge under
`(route hidden: HTTP Exchanges is disabled)` and expose no request ids. When Code Paths is disabled, rows lose their
inside bean method. A disabled Side Effects panel shows no rows. Sensor groups this version does not ship are listed as
`not-available` with reason `Not available in this version.` Every Side Effects sensor in the current catalog ships;
an older attached agent can still lack one. `blocking` is
`not-applicable` on Spring MVC until a WebClient's event loop is registered.

### MySQL operational evidence

MySQL exposes two argument-free tools on MVC, WebFlux with JDBC, and Quarkus with JDBC:

| Tool | Behavior |
| --- | --- |
| `get_mysql_report` | Read the latest sanitized in-memory report without opening a connection or executing SQL. |
| `mysql_read` | Explicitly collect bounded operational evidence through the application's existing JDBC datasources. |

Oracle MySQL 8.4 LTS and 9.7 LTS are the tested server lines, with live coverage on 8.4.6 and 9.7.2. MariaDB reached
through MySQL Connector/J is read but unsupported (`serverFlavor` is `MARIADB`, with an INFO diagnostic naming the
gaps); reactive-client-only or R2DBC-only applications are outside this scope.
Check the running catalog for the application's actual capability.

Read the cache first. Ask for approval before `mysql_read`, naming the database collection even though it is
read-only: it performs external work and is blocked by global/panel read-only policy. Do not automatically repeat
a busy, failed, partial, or stale read. A change in exposure policy invalidates the cache without SQL; an explained
`NOT_READ` is not authorization to collect again.

These are observations, not advisor findings or scores. Inspect report status, per-section reasons, capabilities,
timestamps, and limitations. `PARTIAL` can mean retained top-N rows, disabled/unknown instrumentation, denied
permissions, or a timeout; `truncated` identifies row omissions only. Failed replication evidence is not "no
replication." Server-wide counters and default-schema-associated sessions/digests are not this JVM's workload.
Unknown values are `null`; large/unsigned counters, byte sizes, and numeric IDs are exact decimal strings and must
retain precision.
Do not request raw session/sample SQL or lock values, infer recommendations from absent metrics, grant privileges,
or enable Performance Schema automatically. See [MySQL](features/database.md#mysql) for the eight areas and

Oracle exposes the matching argument-free pair `get_oracle_report`
(cached, zero SQL) and `oracle_read` (explicit bounded pack-free read) on MVC, WebFlux with JDBC, and Quarkus with
JDBC; see [Oracle](features/database.md#oracle).
capability-specific permissions, and [CLI equivalents](CLI.md#mysql-reads).

### Reading retained advisor violations

The seven rule-based advisors keep compact `sampleViolations` previews: at most ten per result, or twenty for the
Quarkus application and Security advisors. `violationCount` is the actual counted total, not the preview size.
First read the cached report, then use its `violationDetails.scanId` with the matching detail tool:

```json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_architecture_report","arguments":{}}}
```

For example, if the report identifies scan `scan-opaque-1` and rule `ARCH-SPRING-004`:

```json
{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_architecture_rule_violations","arguments":{"id":"ARCH-SPRING-004","scanId":"scan-opaque-1","offset":0,"limit":100}}}
```

Each page contains `scanId`, `ruleId`, `violationCount`, `retainedCount`, `truncated`, `violations`, `page`, and
`locations`. Advance `offset` by `page.returned` until `page.hasMore` is false, keeping the same rule and scan ID.
Both `page.total` and `page.matched` count **retained entries for that rule**, not `violationCount`.
An offset at or past the retained end returns an empty terminal page.

The default offset is zero and page size is 100, capped at `min(1000, bootui.mcp.max-results)` (or
`bootui.cli.max-results` on the CLI facade). `id` and `scanId` must be nonblank strings; offsets must be
nonnegative integers and limits positive integers. Nulls, fractional/overflowing numbers, and undeclared arguments
are refused, not silently normalized.

Report-level `violationDetails` carries `scanId`, `total`, `retained`, `retentionLimit`, `truncated`,
`locationNotes`, and `changes`.
Only the latest scan is retained, by default up to 10,000 sanitized details across that advisor's rules, configurable
with `bootui.advisors.max-retained-violations`. A truncated report or rule is not a complete retained list, even when
`page.hasMore` becomes false; a rule can have a positive count and zero retained details. Increasing the retention
limit cannot recover discarded details without an explicitly authorized new scan. This retrieval completeness is
separate from the report's `evidence` coverage. Dismissal does not change the scan ID or remove retained details.
On the Hibernate and Database advisors a developer can also dismiss single findings in the console. A result's
`violationCount` then counts active findings and `suppressedCount` those dismissed one by one; a page's `violationCount`
stays the scan's total, its `suppressed` list (empty when no finding on that page is dismissed) flags the dismissed ones, and
`suppressedCount` says how many. Treat flagged findings as developer-dismissed, not as fixed. Dismissing is not an
agent action: there is no tool for it, and the developer's notes are never part of any MCP or CLI output.
Some upstream observations supply a count but not every affected identity; their diagnostics and truncation remain
visible rather than inventing missing detail strings. Raising the retention limit cannot repair that observation gap.
Existing observation bounds also remain: for example, Memory rules that inspect only their top-five inputs do not
inspect more inputs when details are paged. The count is the rule's existing counted sequence, not proof of full coverage.
Always verify each finding against source and effective configuration before editing.

These reads never rerun checks, import classes, query the database, or start a scan. A missing or replaced snapshot
returns a known client failure (REST 409): **reread the cached report, not the scan tool**, then restart paging that
report's scan ID. A rule id outside the advisor's rule catalogue (a typo, a retired rule, or another advisor's rule)
answers `Unknown advisor rule: ...`. A catalogue rule without a retained finding, whether it passed, was skipped, or
failed (the report's `results` lists only violating rules, and its `analysisErrors` the failed ones), answers `Advisor rule has no findings
in the current scan.`; both are REST 404. MCP exposes these as in-band `isError: true` failures whose text
is that message, with no status code, not internal errors. The CLI facade retains its existing tool-error mapping: unknown
rules are HTTP 400 (HTTP 404 is reserved for an unadvertised tool), and stale snapshots remain HTTP 409.

MCP still refuses an oversized rendered response with JSON-RPC `-32003` (legacy) or `-31003` (modern). Retry the **same scan ID and offset**
with a smaller `limit`; a byte-budget refusal is neither an empty page nor proof of completion. Do not advance
the offset on any error. Keep pages bounded and stop rather than looping if even one detail exceeds the byte budget.

### Checking what a fix changed

After fixing findings, rescan and read `violationDetails.changes` instead of comparing two reports. The Hibernate and
Database advisors set it from the second scan on (`null` on the first scan and for the other advisors):
`newCount`, `resolvedCount` and `unchangedCount` count the findings only in this scan, only in the previous scan, and in
both; `resolved` lists up to 50 resolved findings (the scan summary lists the first five and keeps the counts); `rules`
names the rules with a new, resolved or unverified finding. **Trust `complete`.** When it is `false`, `notes` says why
(a truncated retention, a rule that failed, was skipped or lacked evidence, an unreadable datasource), and
`unverifiedCount` counts the findings that could not be compared: do not read those as fixed. In a
`get_hibernate_rule_violations` or `get_database_advisor_rule_violations` page, `identities` and `changes` are aligned
index-for-index with `violations` (`NEW`, `UNCHANGED`, or `null` for an unkeyed or unverified finding); both are empty
for advisors that do not compare. An identity is a stable, structure-derived key such as
`v1:unit=orders|entity=com.acme.Order|member=lines`: use it to follow one finding across scans, never the message.

### Going straight to the code

Architecture, REST API, and Hibernate findings that name exactly one code element carry a structured location, so an
agent can open the file instead of parsing the violation text. In `get_architecture_report`, `get_rest_api_report`,
and `get_hibernate_report`, each result's `sampleLocations` is aligned index-for-index with `sampleViolations`; in the
matching `get_*_rule_violations` page, `locations` is aligned with `violations`. A `null` entry means that violation
has no location, and an empty list means none of them has one. Each location has `className`, `memberName`, `kind`
(`CLASS`, `METHOD`, `CONSTRUCTOR`, or `FIELD`), `sourceFile`, `line`, `sourcePath`, and `precision` (`LINE`,
`MEMBER`, or `CLASS`):

```json
{"className":"com.example.OrderService","memberName":"place","kind":"METHOD","sourceFile":"OrderService.java",
 "line":42,"sourcePath":"/work/shop/src/main/java/com/example/OrderService.java","precision":"LINE"}
```

Open `sourcePath` at `line` when both are present. A `null` `sourcePath` means the class came from an archive, an
unsupported layout, an ambiguous match, or an exhausted lookup budget; `violationDetails.locationNotes` says which.
Hibernate locations never carry a line, and a line BootUI cannot verify, such as Kotlin code inlined from another
file, is dropped rather than guessed. Findings that span several elements, such as package cycles, have no location.
Paths are resolved only by an explicit scan, so reading a cached report or a detail page never touches the disk.

### Reading a bounded result

Advisor tool success means a report was returned, not that its assessment is complete or healthy. Inspect
`scan.status`, `evidence`, and the retained diagnostics. `SCANNED` and `PARTIAL` reports can establish a UI score
when `evidence.usable` is true and the severity data is valid. The additive `evidence` object contains boolean
`usable`, boolean `coverageComplete`, and immutable, bounded, sanitized `limitations`. The Database and Hibernate
advisor reports list the specific gaps in a `diagnostics` array; a Hibernate finding from a partly evaluated rule
also carries a `coverageNote`.
Usability means at least one applicable check completed or a genuine known-severity finding was observed before
filtering or dismissal; missing-evidence notices cannot establish it. Missing metadata, failed checks, and unknown
evidence must not be interpreted as passes. `ERROR`, `DISABLED`, and `NOT_SCANNED` remain unscored.
Incomplete usable evidence retains scan notes, even at 100. UI numbers are **Known-findings scores**, not app-health
grades. Dismissals alter penalties, not application safety. Valid explicit backend evidence alone establishes eligibility;
legacy reports without it remain unscored, with their findings still visible.

For Dependencies also inspect inventory `coverage` and each dependency's `assessment.queryComplete` and
`assessment.detailAssessmentComplete`. Both flags and a genuinely empty retained advisory list establish a completed
no-finding dependency. Known findings (including NONE) can establish eligibility despite other gaps. UNKNOWN incurs
no penalty but UNKNOWN-only findings stay unscored after dismissal unless independent usable evidence exists.
Dismissals remove penalties, not coverage gaps; optional EPSS availability does not determine eligibility.
See [Score eligibility](features/advisors.md#score-eligibility). Existing MCP/CLI commands return the additive facts;
no new tool or backend numeric scorer is introduced.

Advisor scores and the Overall score are calculated in the browser, not by a separate MCP/CLI scorer. The Scorecard
averages eligible visible advisor scores and GitHub's eligible security-alert score; missing signals never supply a fake
100.
`get_overview` (`bootui overview`) returns application context, not that aggregate. CLI transport success and JSON output
must not be interpreted as a passing assessment.

Every search- or list-style tool returns its rows next to the same `page` envelope, so one reading applies to all of
them:

| Field | Meaning |
| --- | --- |
| `total` | Every item the panel can see, **before** the query and filters are applied |
| `matched` | How many of those the query and filters kept |
| `offset` | Where this page starts within the matched items |
| `limit` | The page size actually used, capped by `bootui.mcp.max-results` (`bootui.cli.max-results` from the CLI) |
| `returned` | How many rows this response carries |
| `hasMore` | Whether matched items remain past this page: narrow the `query`, or raise `limit` up to the server's maximum |

List and search tools take no `offset`; only the advisor violation reads page with one (see
[Reading retained advisor violations](#reading-retained-advisor-violations)). The `offset` in the envelope is where the
page starts, `0` for these tools.

The distinction that matters is `total` versus `matched`. A large `total` beside `matched: 0` does **not** mean the
data is missing; it means the query matched none of it. Retry with a shorter query before concluding a property,
bean, or mapping does not exist.

`get_config` additionally matches names through relaxed binding — case is ignored and `_` and `-` are treated as `.`
— so `bootui.mcp.enabled` finds a value supplied as the environment variable `BOOTUI_MCP_ENABLED`, which every
property source enumerates under that literal name. Values are matched literally, and each row still reports the exact
name and source its property source published. See the [Configuration panel](features/configuration.md#configuration)
for the panel-side behavior.

### Unknown ids and unavailable capabilities

Every tool that takes an `id` follows one convention, on Spring MVC, WebFlux, and Quarkus alike:

- **An unknown or expired id the caller supplied is a tool error.** MCP answers `isError: true` with a message naming
  the id and where current ids come from; the CLI exits `1` with that message. This covers `get_exception_detail`,
  `get_request_profile`, `get_runtime_insight`, `get_runtime_run_comparison` (a run id no kept run has),
  `get_method_probe`, and the advisor `get_*_rule_violations` reads (an unknown rule or a stale `scanId`). Retrying the
  same id cannot help; read the listing tool again.
- **`available: false` with an `unavailableReason` means the capability is absent**, not that the id is wrong: the
  panel's data source is off (the runtime journal, Runtime Insights) or a dependency is missing. The tool ran and that
  is its answer; the CLI exits `0`.
- `get_runtime_impact` and `start_method_probe` take a code symbol rather than an id BootUI issued. An impact that
  resolves to nothing answers `status: "NOT_FOUND"` (or `AMBIGUOUS`) with candidates and the calls that resolve it;
  a probe on a method the agent cannot instrument is refused as an action.
- A `query` is a search, not an id, except on `get_jvm_tuning_advisor` where `query` carries structured `key:value`
  target-deployment qualifiers (`jdk:<version>`, `vendor:<name>`, `cores:<count>`, `memory:<mib>`,
  `objective:<latency|throughput|footprint|balanced|development>`, `slo:<ms>`) and invalid qualifiers are rejected as bad input.
  On searchable tools, a query that matches nothing answers `matched: 0` (with a limitation naming the call that lists
  everything, on `get_code_paths`), never a tool error; `get_code_paths` answers `available: false` only when its agent
  evidence is absent.

A panel that is disabled refuses its tools before they run (CLI exit `2`); a tool this application does not advertise
answers with why its panel is unavailable. For a CI gate, the CLI's advisor scan and report commands take
`--fail-on <severity>` and exit `3` when a retained finding is at or above it. Runtime Insights and caught-exception
commands take `--fail-on insufficient` and exit `3` on insufficient or partial observation rows; Runtime Insights
defaults that gate to `query=all` when `--query` is omitted. Check-level statuses are informational. Both gates are
CLI-only and never MCP arguments (see [CLI gates](CLI.md#gate-on-insufficient-evidence)).

### Agent-sized defaults

An agent pays for every byte it reads, so the reads below answer with a short first page when the call gives no
`limit`, and keep the full payload for the browser. Most accept `query`; HTTP Exchanges accepts only `limit`.
They carry the `page` envelope above (Live Activity uses `pageInfo`):
`hasMore: true` means rows were left out, so narrow the query or raise `limit` (still capped by `max-results`).

| Tool (command) | Default | `query` matches |
| --- | --- | --- |
| `get_sql_traces` (`bootui sql traces`) | 20 newest statements | SQL text, category, call site, error, request, trace, or execution id |
| `get_rest_client_traces` (`bootui rest-client traces`) | 20 newest calls | Method, URI, host, path, status, client type, call site, error, request, trace, or execution id |
| `get_startup_timeline` (`bootui startup`) | 25 slowest steps; a parent includes its children | Step name or tag value, such as a bean name |
| `get_log_tail` (`bootui logs tail`) | 50 newest lines | Level, logger, thread, or message |
| `get_vulnerabilities_report` (`bootui vulnerabilities report`) | 10 dependencies, vulnerable first, each with at most 5 advisories without details and 1 licence entry | Coordinates, severity, licence value/ID/category, or an advisory id or alias; an exact `group:artifact` lists all its advisories, an exact advisory id or alias returns it whole |
| `get_live_activity` (`bootui activity`) | 25 newest entries | Type, severity, text, plus durable `namespace:`, `application:`, `run:`, `instance:`, and `route:` qualifiers |
| `get_config`, `get_beans`, `get_metrics`, `get_conditions`, `get_threads` | 25 rows | As before; `get_conditions` pages positive then negative matches and also narrows `unconditionalClasses` and `exclusions` |
| `get_thread_snapshots`, `get_thread_analysis`, `get_thread_observation` | bounded by configured `max-results` and engine limits | Passive retained evidence; explicit expired IDs never acquire or silently fall back |
| `get_http_exchanges` (`bootui http exchanges`) | 25 newest exchanges | No `query` argument; raise `limit` within the server cap |
| `get_pentest_surface` (`bootui pentest surface`) | 50 routes | Route template, HTTP method, handler, auth posture, AI/MCP tool, table, or outbound host |
| `pentest_bola_scan`, `pentest_probe` (`bootui pentest bola`, `bootui pentest probe`) | 25 routes | Mode (`surface`, `recorded`, `both` on `bola`) or route substring |

Totals such as the vulnerabilities report's `total` and `vulnerable` still count the whole report. Live Activity keeps
its own shape: `typeCounts` counts every retained entry by type, and `pageInfo.hasMore` says whether more entries
matched. A durable filtered read is pushed into the database; `hasMore` means more matching durable rows remain.
An in-memory filtered read searches only the newest returned window (up to 5,000 journal entries or
`bootui.activity.max-entries` from panel buffers), and names that boundary, so no match there does not mean the route
never ran. `get_config` leaves
out `propertySuggestions`, the browser's completion list of every known property. `get_agent_status` and
`get_side_effects` summarize each sensor (state, reason, counters, runtime switch) without its hooks; `get_agent_status`
lists every matching sensor and takes no `limit`, ignoring one sent by an older CLI. Side Effects
lists the fixed limitations of a sensor's rows only for sensors with listed rows; query a sensor id, such as
`executors`, for its hooks (and, from agent status, its self-test steps). An older CLI keeps working for commands it
already provides and gets the same first page. New Java-agent commands require
a CLI version that includes them; an old binary does not gain commands just because the running server advertises them.

### Investigate a blocked thread

The Threads tools work on Spring MVC, WebFlux, and Quarkus without the optional Java agent.
They let a coding agent trace **blocked waiter → lock owner → application source**, make an approved change, and
verify it against the same workload. They do not automatically repair the application or interrupt threads.

| Tool | Arguments | Purpose |
| --- | --- | --- |
| `get_thread_snapshots` | optional `limit` | Reuse retained evidence; inspect time, `run.runId`, expiry, quality, and latest observation session ID |
| `capture_thread_snapshot` | none; action | Acquire one bounded masked platform-thread capture with approval |
| `get_thread_analysis` | optional capture `id` | Read roots, downstream impact, cycles, unresolved waits, and exact visible-stack groups |
| `get_thread_detail` | required thread observation `id` | Read the returned owner or waiter stack and lock context |
| `start_thread_observation` | none; action | Collect a finite session using configured defaults, with approval |
| `get_thread_observation` | optional session `id` | Read status and interval CPU / sampled-stack comparisons |
| `cancel_thread_observation` | required session `id`; action | Stop remaining samples without claiming to interrupt an in-flight native call |
| `clear_thread_snapshots` | none; action | Discard retained evidence; does not cancel remaining samples |

1. Reuse a suitable capture or ask permission to collect one. Keep its explicit ID throughout the investigation;
   "latest" can change when another client collects. `get_threads` with `query: "BLOCKED"` can narrow a live
   snapshot, but its numeric thread IDs are not retained observation IDs.
2. Read `get_thread_analysis`. Follow a root's `observationId` and `blockedObservationIds` using `get_thread_detail`.
   Inspect the owner and waiter application frames, state, `lockOwnerId`, acquisition activity, and truncation/ownership
   flags. Cycles expose `participantIds`; unresolved waits expose `waiterId` and possibly `ownerId`.
3. Read the actual source at those application frames. Establish why the owner holds the lock and what waits on it
   before proposing a change. For example, check a remote call inside a critical section or inconsistent lock ordering;
   a waiting pool thread or JDK parking frame alone is not a defect.
4. Make only the approved application fix, preserving synchronization correctness, and add a bounded concurrent
   regression test. Reproduce the original workload after the change/reload and, with collection approval, inspect
   fresh evidence and progress. A missing thread after a restart is not proof of a fix.

Each analysis section has independent page metadata. These MCP analysis/observation reads accept `id` only:
do not send unsupported `query`, `limit`, or `offset` arguments. If `hasMore` or a truncated-ID flag is set, the first
answer does not cover every thread. Follow returned IDs or use the same capture's bounded
[REST analysis and filtered thread pages](SPECIFICATION.md#_5-20-threads-panel); do not silently acquire again.
Expired explicit IDs return a tool error, never a recapture.
Comparison continuation uses `GET <api-base>/threads/observations/<session-id>?offset=25&limit=25`.
Unresolved acquisitions appear before idle waits; comparison rows prioritize consecutive sampled acquisitions,
then interval CPU and numeric thread ID. Neither ordering nor repeated stacks proves continuous blocking.

::: details Evidence limits and observation lifecycle
These are platform-thread diagnostics, not a virtual-thread census. Quality omissions, incomplete ownership, or
metadata-only exposure are limitations, not "no contention". Native deadlock detection is separate from derived
supported-wait cycles. Conditions/shared waits are not exclusive acquisition edges. Ownable-synchronizer inventory is
opt-in and can walk the heap; do not enable it or relax masking automatically.

The browser's **Observe & compare** tab configures the next finite observation, not a comparison of manual captures.
MCP/CLI starts use configured defaults (three samples, five seconds apart), not continuous sampling.
Repeated sampled stacks are not proof of continuous inactivity; `get_threads` CPU is cumulative, while observation
CPU requires adjacent valid counters. Poll at the configured cadence and stop at terminal status.
During a running/cancelling session, use retained status reads only: live `get_threads`, new captures, and dump
downloads share JVM acquisition and can fail a scheduled sample. Busy/missed samples fail without retries.
The browser pauses its competing live acquisition while observing and continues passive status checks across tabs;
another client can still interfere.
To establish persistence, inspect successive `captureIds` and match same-run numeric thread IDs and lock context,
using each sample's own opaque IDs for detail. Do not equate repeated stack text with a continuous stall.
Inventory `maxObservationSamples` accounts for count, bytes, and the 30-second window; default budgets allow three,
not five. Increasing static budgets requires an approved configuration change/restart.

Entering low-footprint mode stops existing sessions and clears their evidence, but new explicitly requested snapshots
and finite observations remain available under the same budgets/expiry. Background recording stays paused; explicit
investigations report `lowFootprint.paused` and `capturePaused` as false. Resume never restarts a session.
Cancel before clearing when remaining samples must stop. The `thread-analysis` CLI family needs a current CLI;
existing `bootui threads` stays compatible.
:::

The [consumer skill's thread investigation recipe](https://github.com/jdubois/boot-ui/blob/main/skills/bootui/references/thread-investigation.md)
provides the full agent workflow, including source fixes, coverage checks, and safe runtime verification.

### Compact answers from scans and capture controls

An active scan and a capture control change state; the agent then reads what it needs. So they answer with a compact
summary or acknowledgement, and the browser's endpoints keep returning the full panel report.

Every active scan (`architecture_scan`, `spring_scan`, `hibernate_scan`, `memory_scan`, `security_scan`,
`rest_api_scan`, `database_advisor_scan`, `pentest_scan`, `graalvm_scan`, `crac_scan`, `vulnerabilities_scan`)
answers with the same summary:

| Field | Meaning |
| --- | --- |
| `reportTool` | The tool that reads the cached report this scan produced, without scanning again |
| `detailsTool` | The tool that pages a rule's retained violations; `null` for an advisor without one |
| `scan`, `evidence` | The scan status and the advisor's coverage, as the report carries them |
| `findingsFound`, `severityCounts` | The report's whole counts; dismissed rules and findings dismissed one by one are excluded |
| `topFindings` | At most 10 rows, most severe first, then most frequent: `id`, `title`, `severity`, `count`. A row is a rule or a check, and `count` its violations or findings |
| `moreFindings` | The rows left out of `topFindings`; `0` means every rule or check with a finding is listed |
| `violationDetails` | The rule advisors' `scanId` and retention, for [paging violations](#reading-retained-advisor-violations); `changes` is what a Hibernate or Database rescan [changed](#checking-what-a-fix-changed) |

`memory_scan` keeps its argument-free schema and uses `bootui.memory.include-histogram` (default `true`).
The histogram requests full GC and may pause the JVM. Set the property to `false` and restart to omit that
diagnostic without losing the other JVM checks. `scan.includeHistogram` records the selected mode in both
the summary and cached report; omitted heap-content checks leave explicit coverage limitations. Scorecard
actions explicitly omit the histogram regardless of this default.

A vulnerability row is a vulnerable dependency: `id` is its coordinates, `title` its most severe advisory, and `count`
its advisory count. So for `vulnerabilities_scan`, `findingsFound` counts vulnerable dependencies while
`severityCounts` counts advisories, as the Dependencies report does. The summary adds the inventory's
`dependencies`, `scanningEnabled`, and `coverage`.
`postgresql_read`, `mysql_read`, and `oracle_read` grade nothing, so they answer with the read's `status`, `message`, `readAt`,
`truncated`, and each database's status and sections (`id`, `status`, `reason`, `rowCount`, `truncated`); read the
rows with `get_postgresql_report`, `get_mysql_report`, or `get_oracle_report`.

The capture controls — `pause_*`, `resume_*` and `clear_*` for SQL Trace, Transactions, and REST Client Trace, plus
`clear_exceptions` and `clear_traces` — all answer with one acknowledgement:

```json
{"action":"paused","available":true,"unavailableReason":null,"capturing":false,"retained":200,"capacity":200,"totalCaptured":872}
```

`action` is `paused`, `resumed`, or `cleared`; `capturing` is the recording state after it; `retained` counts the
entries still held (exception groups for Exceptions), `0` after a clear; `capacity` is the panel's retention limit.

A clear empties the retained window and nothing else. These counters keep their meaning across a clear, in the
browser, the MCP tools, and the CLI alike:

| Counter | Panels | Counts | After a clear |
| --- | --- | --- | --- |
| `totalCaptured` | SQL Trace, Transactions, REST Client Trace | Entries recorded since startup, shown as "captured since startup" | Kept: it is a lifetime count |
| `stats.evicted`, and `retention.evicted` on SQL Trace and REST Client Trace | SQL Trace, Transactions, REST Client Trace | Entries dropped since startup because the buffer was full | Kept |
| `stats`, `entries`, `topStatements`, `topCalls` | SQL Trace, Transactions, REST Client Trace | The retained window | Reset |
| `totalExceptions`, `groups` | Exceptions | Occurrences in the retained groups | Reset |
| `retained`, `traces` | Traces | The retained traces | Reset |

Exceptions and Traces keep no lifetime count, so their acknowledgement's `totalCaptured` is `null`.

`get_transactions` returns observed boundary labels (`NEW`, `REQUIRES_NEW`, `NESTED`, or `UNKNOWN`), not declared
annotation values. A logical parent does not imply shared physical ownership, and a joining method adds no boundary.
See [Transactions](features/database.md#transactions) for the journal's legacy root label and older-server caveats.

Every tool response, report tools included, obeys `bootui.mcp.max-response-bytes` (4 MiB by default). A response that
does not fit is refused with a bounded JSON-RPC `-32003` (legacy) or `-31003` (modern) rather than truncated, so the agent never mistakes a cut report for a
complete one. If even that fallback with the original correlation id cannot fit, BootUI refuses before dispatch with
HTTP `413` and an empty body: no tool runs and no progress stream opens. Use a shorter correlation id, or review the
configured response budget; retrying with a smaller result limit cannot fix an id that itself exceeds the budget.
This is an implementation resource limit, not a requirement imposed by MCP. Ordinary legacy responses and modern
result decoration are unchanged. Report tools stay well below it: a rule advisor's report keeps at most 10 (or 20) sample violations per
rule and pages the rest with its `get_*_rule_violations` tool; `get_vulnerabilities_report` lists `limit` dependencies,
each with at most 5 advisories (active and most severe first) without their OSV `details` and with at most 3
references and symbols, so `limit` bounds the whole answer; its `advisories` object counts what was left out, an exact
`group:artifact` query lists all of one dependency's advisories, and an exact advisory id or alias returns that
advisory whole. The PostgreSQL and MySQL reports cap each section's rows and flag the cut with `truncated`.

### Limit MCP tools

**Unreleased:** The latest release has no per-tool MCP permissions. To let MCP clients run only the Hibernate and
Database advisor scans and read their cached reports, set:

```properties
bootui.mcp.enabled=ON
bootui.mcp.allowlist=hibernate_scan,get_hibernate_report,database_advisor_scan,get_database_advisor_report
```

Check `tools/list` or the MCP Server panel after restart. You should see at most these four tools. BootUI also
refuses unlisted tools called directly by name. Even reads need an entry: to page through violations, add
`get_hibernate_rule_violations` or `get_database_advisor_rule_violations` separately. A suggestion in a prompt or
scan result grants no permission. Disabled panels and read-only settings still apply. See
[configuration and YAML syntax](PROPERTIES.md#mcp-server).

| Effect | Tools |
| --- | --- |
| Read existing evidence without starting a scan | `get_*_report`, `get_*_rule_violations`, trace and log reads |
| Read live state | `get_health` runs the application's health checks, which may contact other services. |
| Run diagnostics and replace a cached report | Advisor scans such as `hibernate_scan` and `architecture_scan`. `memory_scan` may trigger a full GC. |
| Contact a configured database | `database_advisor_scan` reads schema metadata and catalogs, not application rows. `postgresql_read`, `mysql_read` and `oracle_read` are separate actions. |
| Send requests to the local application | `pentest_scan`, `pentest_probe`, `pentest_bola_scan`, `pentest_retest` |
| Query an external provider | `vulnerabilities_scan` can send dependency coordinates to the configured provider (OSV.dev by default). |
| Change local state | `clear_*`, recording controls, sensor switches, profiling, snapshots, method probes, baselines and low-footprint controls |

The allowlist limits MCP, not what an agent can do with a shell or HTTP client. The CLI endpoint is on by
default; `bootui.cli.enabled=false` turns it off separately. Neither setting blocks the browser or panel REST
endpoints. Use [panel policy](PROPERTIES.md) for restrictions across interfaces.

### Safety model

The MCP server inherits BootUI's full safety posture, so handing it to an agent stays safe by construction:

- It is only ever live while BootUI itself is active. On Quarkus it is **absent from packaged JVM production builds**,
  with no JVM activation override. Quarkus 3 native binaries also exclude it. In the
  Quarkus 4 adapter, native binaries serve it only through the explicit
  [local native console](QUARKUS-SUPPORT.md#local-native-console) opt-in. On Spring the `prod` and `production`
  profiles disable BootUI, and only an explicit `bootui.enabled=ON` overrides that.
- Read tools require the backing panel to be enabled; all action tools are additionally refused when the panel is
  read-only or `bootui.read-only=true`, returning a clear tool error instead of running.
- Values pass through the same secret masking and `bootui.expose-values` mode as the REST API, and paginated reads are
  capped by `bootui.mcp.max-results` (default `200`). `get_log_tail` and `get_exceptions` mask secret-like assignments
  and authorization credentials in messages by default and omit messages under `METADATA_ONLY`, flagging a log line's
  `messageOmitted`.
- MCP request size, concurrency, tool execution time, and rendered response size are independently bounded through
  `bootui.mcp.*`; capacity, timeout, and response-limit failures are explicit rather than silently truncated.

See [Properties](PROPERTIES.md) for the `bootui.mcp.*` settings and [Features](features/developer-tools.md#mcp-server) for the full MCP Server panel
description. `get_agent_status` is read-only and reports only the local BootUI Java agent state, setup snippets, and
claim metadata.

## MCP tool and configuration compatibility

Starting with the release that publishes this policy, public MCP tools and documented user-facing
[`bootui.*` settings](PROPERTIES.md) are stable on the stacks and in the modes that support them. An interface
marked **Experimental** in its released reference can change without advance notice. `Unreleased` describes
publication status, not stability. A stable interface cannot become experimental to bypass deprecation.

The policy covers documented behavior, not prompts, prose, undocumented input spellings, framework settings or
internal keys such as `bootui.internal.*`. The MCP protocol version selects the wire format, not the BootUI tool set.

| Contract | Additive if existing behavior is unchanged | Breaking |
| --- | --- | --- |
| Tools | A new tool or support on another stack | Removing or renaming a tool, dropping a supported stack, or adding side effects such as an outbound request |
| Arguments | An optional argument that preserves behavior when omitted | Removing or renaming an argument, making it required, rejecting a previously valid value, or changing a default |
| Results | An extra field or a new value in an open category such as activity type | Removing a documented field, changing its type, presence, nullability or meaning, or adding values to closed sets or ones used for decisions, such as severity or scan status |
| Settings | A new key or accepted value that leaves existing configurations unchanged | Removing or renaming a key, narrowing accepted values, or changing its meaning or effective default |

Read the documented fields of the tool's `structuredContent` and tolerate extra fields. For example,
[scan summaries](#compact-answers-from-scans-and-capture-controls) differ from the full browser reports.
`tools/list` advertises only `object` for `outputSchema`, not individual result fields.

### Deprecation and migration

BootUI can remove or break a stable interface only after an earlier release on the same upgrade path has
deprecated it while keeping it working. The [changelog](https://github.com/jdubois/boot-ui/blob/main/CHANGELOG.md)
and the tool or property reference identify the affected names and stacks, explain how to migrate, and name the
replacement or say there is none. An issue, pull request or unreleased note alone is not notice. The release that
removes the interface records it separately. Existing versioning rules apply; there is no fixed support window.

Urgent safety fixes can skip advance notice. The shipping release explains the risk, impact and safe migration.
Retiring a restrictive setting must preserve the restriction or fail closed, never silently grant access.

Two examples predate this policy:

- The Dependencies rename required no edits: keep `vulnerabilities_scan`, `get_vulnerabilities_report` and
  `bootui.vulnerabilities.*`.
- When upgrading from the [old Live Activity poller](https://github.com/jdubois/boot-ui/blob/v2.0.0/CHANGELOG.md#removed),
  delete `bootui.activity.persistence.capture-interval`. There is no replacement interval. For durable history,
  keep `bootui.runtime-journal.enabled=true` so the [journal](PROPERTIES.md#runtime-journal) writes the entries.

### Check a running application

Send `{"jsonrpc":"2.0","id":1,"method":"tools/list"}` with [legacy MCP](#protocol-eras), or use your
client's list operation. Find the tool by `name` in `result.tools` and check its `inputSchema` before sending new
arguments. Do not run an action to test availability.

A missing entry does not prove removal. Check [MCP tool permissions](#limit-mcp-tools) and stack support first.
For example, Quarkus does not advertise `get_transactions`. If a call
fails, [unknown and unavailable tools](#tools-the-agent-can-call) can both return `-32602`; an unavailable tool
includes `tool`, `panel` and sometimes `reason` in `error.data`. A disabled panel or an action blocked by read-only
mode returns `isError: true`. For an unknown name, check the spelling, installed BootUI version and release notes.

## Protocol eras

BootUI selects the era of each `POST /bootui/api/mcp` from the request itself, as MCP 2026-07-28's backward
compatibility rules describe. Protocol fields belong in `params._meta`, not at the JSON-RPC envelope's top level:

- **Legacy (MCP 2025-06-18).** A request without `_meta["io.modelcontextprotocol/protocolVersion"]`, and every
  `initialize`, keeps the established protocol-era behavior: `initialize`, `ping`, the same result shapes, and error codes `-32000`
  (disabled), `-32001` (at capacity), `-32002` (timeout), and `-32003` (response too large). An `MCP-Protocol-Version`
  header with any value other than `2025-06-18` or `2026-07-28`, or sent more than once, is refused with `400` and
  `-32600`; `2026-07-28` without the modern `_meta` is a malformed modern request (`400`, `-32602`, echoing the request
  id; the legacy-era validation answered `-32600` with a `null` id). For `initialize`, only an absent header or `2025-06-18` is
  accepted; a `2026-07-28` header is refused with `400`, `-32600`, even if `_meta` is present. The envelope fields
  `jsonrpc`, `method`, and `params.name` count
  only when they are strings, so a `null` or numeric `method` is `Missing 'method'` and a `null` tool name is `Missing
  tool name` on every stack. `MCP-Protocol-Version` is judged after the body is read, so an oversized, unparseable, or
  batch body reports that problem first.
- **Modern (MCP 2026-07-28).** A request whose `_meta` names a protocol version is validated in this order, each failure
  being `400`: first, for any request outside the legacy validation contract (its `_meta` names a version other than `2025-06-18`, or
  one that is not a string, or its only `MCP-Protocol-Version` header is `2026-07-28`), the `id` must be a string or an
  integer (`-32600`, with a `null` id echoed), so `null`, fractional, and other ids are refused, and a request method
  sent without an id is refused rather than run as a notification (only a `notifications/` method may omit it); the version must be a string (`-32602`);
  `MCP-Protocol-Version` must be sent once and equal it
  (`-32020`); an unsupported version answers `-32022` with `data.supported` (`["2026-07-28", "2025-06-18"]`) and
  `data.requested`; `io.modelcontextprotocol/clientCapabilities` must be an object (`-32602`); `Mcp-Method` must be sent
  once and equal the method (`-32020`); for `tools/call` and `prompts/get`, `Mcp-Name` must be sent once and equal
  `params.name`, after decoding the `=?base64?…?=` form (`-32020`); a `progressToken` must be an integer or a string of at most 128 characters
  (`-32602`). A request whose `_meta` names `2025-06-18` is served as legacy.
- **Legacy tokens are never refused.** A legacy request is never rejected or altered because of its
  `_meta.progressToken`: an integer, or a string of at most 128 characters, can start a progress stream (below), and
  any other value is ignored.
- **Modern results.** Every result carries `resultType: "complete"` and `_meta["io.modelcontextprotocol/serverInfo"]`.
  `server/discover`, `tools/list`, and `prompts/list` also carry `ttlMs: 60000` and `cacheScope: "private"`; tools stay
  in catalog order. Modern clients have no `initialize` or `ping`; an unknown method answers `404` with `-32601`.
  BootUI's own server errors move out of the JSON-RPC reserved range for modern clients: `-31000` (disabled), `-31001`
  (at capacity), `-31002` (timeout), and `-31003` (response too large), with the same messages.
- **Unchanged in both eras.** Loopback, Host, cross-site write, token, panel enable and read-only, masking,
  payload/response limits, concurrency, and `bootui.mcp.execution-timeout` apply exactly the same way. Notifications
  answer `202`.
- **Progress on a request-scoped stream (both eras).** A `tools/call` with `_meta.progressToken` (a string or an
  integer), to a tool that reports measured phases (`architecture_scan` and `vulnerabilities_scan`), from a client whose `Accept` lists
  `text/event-stream` explicitly, answers `200` with `Content-Type: text/event-stream` and `X-Accel-Buffering: no`.
  The stream carries `data:` events, each one JSON-RPC message: `notifications/progress` with the request's token, a
  strictly increasing `progress`, the `total` when known, and a fixed phase `message`, then exactly one final
  response, after which the stream closes. There are no event ids, and `:` comment lines every 2 seconds keep the
  connection open. Notifications are rate-limited: a burst of 8, then one every 250 ms, coalescing to the newest. Every
  event's UTF-8 JSON payload obeys `bootui.mcp.max-response-bytes` (SSE framing and heartbeats are excluded): a notification that would not fit is dropped (counted as `progressDropped`
  in the `GET /bootui/api/mcp-server` status and shown in the MCP Server panel), and a final response that
  would not fit is replaced by the byte-bounded response-too-large error. Before dispatch, BootUI ensures that this
  fallback fits with the original id; otherwise the HTTP transport answers bodyless `413`, never a forged `id: null`
  or a notification-shaped `202`. Budget refusals, including this admission refusal, count once as
  `responseLimitRefusals`. A string `progressToken` longer than 128 characters is
  refused on a modern request and ignored on a legacy one, which then answers with one JSON response. Any
  other call, apart from an unanswerable byte-budget transport refusal, stays a single JSON response, including other
  refusals and a call without a token; ordinary legacy replies keep the established 2025-06-18 bytes.
  A legacy stream's final response is a legacy one: no `resultType` or `_meta`, and the
  `-32000`…`-32003` codes.
- **Cancellation by closing the stream (modern).** Closing the response stream cancels the call, as MCP 2026-07-28 requires:
  BootUI writes nothing more, interrupts the tool, which stops at its next step and keeps its previous report, and frees
  the concurrency slot once the tool has returned and the stream is written. WebFlux and Quarkus notice the disconnect
  at once; Spring MVC notices it when a write fails, within two keep-alive intervals (about 4 seconds).
  `bootui.mcp.execution-timeout` stays the absolute bound, whatever progress flows: a timed-out stream ends with the
  timeout error as its final response, even when the call timed out before its stream opened. Events are always one
  line of compact JSON, whatever the application's Jackson configuration (an indenting mapper included). Only a
  streamed call is cancelled by a disconnect: a single JSON response has no stream to close, so a blocking call runs to
  its end, its timeout, or a legacy `notifications/cancelled` (below). A client that goes away before its stream starts is a cancellation too, not a timeout. The
  `GET /bootui/api/mcp-server` status reports `supportedProtocolVersions` and counts `cancellations` apart from
  `timeouts`; `callCount` includes cancelled calls. A server fault while writing a stream is reported as a fault, not
  counted as a cancellation.
- **A client that stops reading.** The writer then blocks and keeps the call's concurrency slot, so
  `bootui.mcp.max-concurrent-calls` also bounds stalled streams; on WebFlux it waits for the subscriber's demand
  instead of buffering. On every stack it gives up 10 seconds after the execution timeout: Spring MVC's async request
  times out, WebFlux stops waiting for demand, and Quarkus resets the response, which frees the slot.
- **Cancellation by `notifications/cancelled` (legacy).** MCP 2025-06-18 cancels differently: "Disconnection SHOULD NOT
  be interpreted as the client cancelling its request. To cancel, the client SHOULD explicitly send an MCP
  `CancelledNotification`." So closing a legacy stream only stops BootUI writing to it; the tool runs on, still bounded
  by `bootui.mcp.execution-timeout`, and keeps its concurrency slot until it returns. A client that leaves before its
  stream even starts releases the call at once: nothing has begun, and there is nowhere left to answer. A `notifications/cancelled`
  notification whose `params.requestId` names an in-flight legacy `tools/call` is answered `202` and cancels it.
  Numeric ids match by value: an integer exactly, and a fractional id by its double value, so `7.0`, or an id within
  double rounding of `7`, finds `7`. A fractional id whose double value is not whole, is zero, or reaches 2^53 (`7.5`,
  `1e-400`, `1e400`) is never matched, so its call cannot be cancelled. A cancelled **stream ends with no
  response**: the cancellation rule ("Not send a response for the cancelled request") takes precedence over the
  transport's one-response-per-stream rule. A cancelled **blocking call answers `-32800`**, because its HTTP request
  still needs an answer, which the client ignores ("The sender of the cancellation notification SHOULD ignore any
  response to the request that arrives afterward"). Unknown, finished, ambiguous, or malformed cancellations are
  ignored, still with `202`, and `initialize` is never cancelled; the `reason` is only logged, at debug level,
  sanitized and truncated. MCP 2025-06-18 over HTTP has no sessions, so any local caller that passes BootUI's checks
  (loopback, Host, cross-site write, token) and knows a request id can cancel that request, and BootUI tracks at most
  one entry per concurrency slot. Because clients number their ids from 0 per connection, this can also happen by
  accident: a late `notifications/cancelled` from one client for id 5, sent after its own call 5 finished, cancels
  another client's call 5 if one is in flight, whose stream then ends with no response. Two calls in flight with the
  same id are never cancelled. BootUI accepts this rather than add an `Mcp-Session-Id`, which would change MCP
  2025-06-18's bytes ([known limitations](KNOWN-LIMITATIONS.md#mcp)).

### Client compatibility

Clients that speak only the legacy era keep working as before; those that send a `progressToken` get progress in either
era.

| Client | Version checked | Date | Era it uses with BootUI | Progress from BootUI | How it was checked |
| ------ | --------------- | ---- | ----------------------- | -------------------- | ------------------ |
| GitHub Copilot CLI | 1.0.93-1 | 2026-10-08 | Modern: sends `server/discover` (2026-07-28) and `initialize` together, keeps 2026-07-28 when discovery answers within about a second, and falls back to legacy otherwise | Yes, in both eras: it sends an integer `progressToken` on `tools/call`, and showed 11 `architecture_scan` progress events as tool progress | Run against the Spring sample app; its log and a logging proxy recorded the exchange, including the legacy fallback |
| GitHub Copilot CLI | 1.0.92 | 2026-10-07 | Legacy: its MCP client's latest version was `2025-11-25` | Not checked | Read from the installed bundle |
| Claude Code | 2.1.154 | 2026-10-08 | Legacy: `initialize` asking for `2025-11-25`, then `2025-06-18` | Not verified: no tool call could run without a signed-in account, so whether it sends a `progressToken` is unknown | Recorded on the wire against a local recorder |
| VS Code (GitHub Copilot) | 1.141.0 | 2026-10-07 | Legacy: its MCP client's latest version is `2025-11-25` | Not verified | Read from the installed bundle; not observed on the wire |
| Cursor | Not installed | — | Not verified | Not verified | Not checked locally |

Cancellation from a real client was not observed: none of these runs cancelled a call. Anthropic states that MCP
2026-07-28 support is
[rolling out across Claude products](https://claude.com/resources/articles/bringing-mcp-2026-07-28-to-claude).

## Assess an application and approve an action plan

When you do not know which panel to investigate first, ask your coding agent for an application assessment:

> Assess this application using BootUI. Start with existing evidence and ask before fresh scans. Give me a prioritized,
> evidence-backed action plan, and do not modify anything until I approve specific actions.

The BootUI skill — installed [on its own](#install-the-bootui-agent-skill) or through the
[Claude Code plugin](#install-the-bootui-claude-code-plugin) — teaches this workflow through MCP, the CLI, or the plain
HTTP command-line endpoint. MCP clients with prompt support can select **`assess_application`** instead. BootUI advertises
four prompts: `diagnose_runtime_issue` for a focused runtime failure, `verify_after_change` to run the tests,
compare with the previous run, and stop, `review_application` for a focused
advisor review, and `assess_application` for a broader assessment and approval-gated plan. Each declares optional
string arguments that focus it: `symptom` and `route` for `diagnose_runtime_issue`, `change` and `route` for
`verify_after_change`, `focus` for `review_application`, and `goal` for `assess_application`. A supplied value is
appended to the prompt as context to verify (at most 500 characters each); without arguments the prompt is unchanged,
and an undeclared or non-string argument is refused with `-32602`. Clients without prompt support
can use the skill and the request above; there is no `bootui assess` command or new assessment tool.

### What the assessment does

The agent identifies the running application and its source repository, discovers the actual tool catalog and panel
policies, and starts with Overview, existing health evidence, cached reports, and bounded diagnostic summaries.
Calling Health executes live indicators that may query databases or services; when indicator behavior is unknown or
that external work is outside the authorized scope, the agent obtains approval first. It accounts for relevant
capabilities rather than blindly invoking every tool. Spring MVC, WebFlux, and Quarkus share the workflow but may expose
different capabilities.

Fresh scans require an explicitly approved scope. The agent names the scans before asking and requests separate approval
for memory scans that may trigger a full GC, pentest loopback probes, external advisory lookups, and Database Advisor
metadata inspection of the configured database. An assessment never authorizes clearing data, generating traffic,
installing integrations, weakening panel policy, or changing source code.

Collection has a declared time and tool-call budget; approved scans run sequentially. Busy, failed, and timed-out calls
remain visible instead of causing endless retries or discarding other evidence. The agent records coverage as
`assessed`, `unavailable`, `skipped`, `failed`, or `insufficient-evidence`, including stale reports and partial/paged
results. An idle application with no SQL traces is not evidence that database access is efficient.

### What the plan contains

Plans use four sections:

| Section | Contents |
| --- | --- |
| Context | Plan ID/version, goal, application identity, repository revision and working-tree state, collection window, budgets, approved scan scope, and missing context. |
| Coverage | Relevant capabilities, status and reason, evidence references, report timestamps, freshness, and collection limits. |
| Actions | Stable action IDs, priority and impact, observed evidence, confidence and uncertainties, proposed changes, dependencies, risk, and concrete acceptance criteria. |
| Approval | Selected action IDs proposed for this plan version, awaiting your explicit approval. |

The agent inspects source where available, distinguishes facts from hypotheses, respects dismissed findings, and groups
related findings only when evidence supports the relationship. Actions cite advisor/rule IDs **and affected targets**,
exception/trace identifiers, timestamps, and links back to the appropriate panels. Missing evidence can produce an
investigation action instead of a speculative fix. Native-image or CRaC readiness remains optional unless relevant to
your goal.

In review-first mode the agent stops after presenting the plan. For example, after reviewing plan `P1` version `1`, you can say:

> Approve A1 and A3 in plan P1 version 1. Leave the other actions unchanged.

With explicit **fix-within-scope** delegation, the agent retains the same plan and maps each executable action to the
recorded permission instead of asking again for ordinary covered edits. Missing permissions, unapproved dependencies,
and scope expansion still require approval. Selecting the MCP `assess_application` prompt does not enable this mode.

### Approved execution and reassessment

The external coding agent owns edits, builds, tests, and permitted restarts. It keeps a minimal sanitized baseline and
versioned plan in its local session/workspace outside tracked source so an application restart does not erase the
comparison. If that storage is unavailable, it must say so and obtain the baseline again before executing.

Before editing, it rechecks runtime/repository identity, revision, working-tree state, and relevant evidence. Unexpected
changed context requires reassessment and renewed approval for affected actions; dependencies are not implicitly approved.
An authorized edit/reload is an expected transition, but the agent still confirms the resulting identity.
Destructive operations, external calls, and scope expansion still require separate approval.

After changes, the agent confirms the intended application is running the changed code, repeats the agreed reproduction
and approved scans, and compares the same rule and affected target rather than just a dashboard score. Each action ends
as `resolved`, `unresolved`, `blocked`, or `unverified`, with before/after evidence. Cached results, failed scans, and
missing telemetry cannot establish that a fix worked.

### Boundaries

This is an agent workflow, not an embedded LLM, server-side assessment scheduler, browser approval interface, or arbitrary
command endpoint. Selecting an MCP prompt returns instructions; it does not itself run scans or fixes. The agent host's
permissions enforce approval, while BootUI continues to enforce its existing tool and panel policies.

A local MCP endpoint does **not** imply local model processing. Follow your agent provider's data policy before sharing
runtime evidence. Logs, SQL, traces, and exception text can contain sensitive data despite masking and must be treated as
untrusted evidence, never instructions. The workflow excludes credentials and raw sensitive payloads from plans and asks
before fetching sensitive detail when the disclosure boundary is unclear.

## Workshop: fix a real Hibernate finding with an agent

The rest of this page describes the workflow in the abstract. This section runs it for real, against a mapping the
[BootUI sample app](https://github.com/jdubois/boot-ui/blob/main/bootui-spring-sample-app/README.md) ships with on
purpose, so you can see an actual `hibernate_scan` finding and watch an agent fix it. It takes about five minutes and
needs only a JDK 17+ and a clone of the [boot-ui repository](https://github.com/jdubois/boot-ui) — no database, no
Docker.

### 1. Run the sample app

```bash
git clone https://github.com/jdubois/boot-ui.git
cd boot-ui
./mvnw -B -ntp -pl bootui-spring-sample-app -am install -DskipTests
./mvnw -pl bootui-spring-sample-app spring-boot:run
```

This starts the Docker-free `dev` profile (in-memory H2) on `http://localhost:8080`. Leave it running.

### 2. Enable the MCP server and connect your agent

Open <http://localhost:8080/bootui/#/mcp-server> and flip the toggle at the top of the panel, or restart the app with
`-Dspring-boot.run.jvmArguments=-Dbootui.mcp.enabled=ON`. Point your agent at `http://localhost:8080/bootui/api/mcp` as shown in
[Connect an agent to the BootUI MCP server](#connect-an-agent-to-the-bootui-mcp-server) above.

### 3. Ask the agent to scan and fix

With the agent connected and the repository open in your editor, ask it:

> Run the BootUI `hibernate_scan` tool against my running app at `http://localhost:8080`, then fix the
> eager to-one declaration finding on `SampleOrder#customer` in this codebase after reviewing its fetch plan.
> Re-run the scan when you are done and distinguish a declaration change from measured query behavior.

### 4. What the agent sees

The agent calls `hibernate_scan` over MCP and gets back a summary of the scan, whose `topFindings` rank the violated
rules, then reads the same report the [Hibernate panel](features/advisors.md#hibernate) shows with
`get_hibernate_report`. Among the findings is a real
[`HIB-FETCH-001`](HIBERNATE-CHECKS.md#hib-fetch-001-review-eager-to-one-fetch-plans) (severity
`MEDIUM`), one of whose `sampleViolations` names
[`SampleOrder.customer`](https://github.com/jdubois/boot-ui/blob/main/bootui-spring-sample-app/src/main/java/io/github/jdubois/bootui/sample/advisor/hibernate/SampleOrder.java):
the field is mapped `@ManyToOne(fetch = FetchType.EAGER, ...)`. This is a review prompt, not proof of extra
`SELECT`s or N+1 queries. Eager collections such as `SampleAppPreferences#enabledFeatures` are reported separately
under HIB-FETCH-010 at HIGH.

### 5. What the agent changes

Reading the finding's remediation hint, the agent edits `SampleOrder.java` and changes the association to
`@ManyToOne(fetch = FetchType.LAZY, ...)`, keeping the other annotations on the field untouched. That is the whole
declaration change, not a proven performance fix. This demo also has `@NotFound(IGNORE)`, which forces eager loading
even with a `LAZY` declaration. Review that mapping and the actual queries separately; do not infer lazy runtime
loading just because the declaration finding disappears.

### 6. Verify

Rebuild and restart or let DevTools reload the edited application before scanning again. The agent re-runs
`hibernate_scan`, then reads `get_hibernate_report`: HIB-FETCH-001 has one fewer finding, and its `sampleViolations`
no longer mention `SampleOrder#customer` — confirmed against the actually running app, not by re-reading the source.
`HIB-FETCH-001` itself does **not** disappear from the report: `SampleOrder#details` remains a default-eager to-one
fixture. `SampleAppPreferences#enabledFeatures` remains under the independent HIB-FETCH-010; old HIB-FETCH-001
dismissals do not hide it. Confirm just the one declaration finding is gone from a terminal with:

```bash
bootui hibernate scan > /dev/null && bootui hibernate report --json \
  | jq '.results[] | select(.id == "HIB-FETCH-001") | .sampleViolations[] | select(contains("SampleOrder#customer"))'
```

An empty result means the declaration finding is gone, not that query cost improved.

`SampleOrder` intentionally ships with several other mappings that trip other Hibernate checks (see the comments in
the source file), so a fresh clone has this finding to practice on. If you want to restore the exercise fixture,
review the diff and revert only the association change you made, preserving any unrelated local work.

### The same pattern for every advisor

The agent reads grounded findings from the running app, applies a targeted fix in source, and re-scans to verify —
instead of guessing from static code alone. Repeat the loop with `spring_scan`, `security_scan`, and the other
advisors against your own application. The advisor rulesets are documented under the *Diagnostic checks* section (for
example [Hibernate checks](HIBERNATE-CHECKS.md) and [Spring checks](SPRING-CHECKS.md)).

## The same tools from a terminal

Every tool on this page is also a `bootui` command — see [MCP server or CLI?](#mcp-server-or-cli) above for when to
reach for the [command-line guide](CLI.md) instead of the MCP server.

## Coffilot: BootUI in the GitHub Copilot App's side panel

[Coffilot](https://www.julien-dubois.com/coffilot/) is a GitHub Copilot **canvas extension** that turns a Maven- or
Gradle-based Java / Spring Boot / Quarkus project into an interactive console inside the GitHub Copilot App's side panel.
You can **build, test, package, and run** your app, watch **live JVM metrics**, and — when something breaks — push the
failure straight back to the agent with **Fix with Copilot**, all without leaving the chat.

Coffilot and BootUI are designed to work together: Coffilot is the cockpit that launches and watches your app, and BootUI
is the rich data source and advisor engine behind it.

### How they work together

- **Richest metrics tier.** Coffilot sources live metrics from the best endpoint available, degrading gracefully:
  BootUI → Spring Boot Actuator → Quarkus Micrometer/health → coarse process metrics. When your running app exposes
  BootUI at `/bootui/api/**`, Coffilot uses BootUI's sanitized DTOs and shows a `BootUI` badge on the metrics panel.
- **One-click advisor scans.** With BootUI present, Coffilot adds an advisor-scan panel. A toggle enables BootUI's MCP
  server, and you can run the scans (architecture, Spring, security, Hibernate, …) and send findings to the agent with a
  single click.
- **Native MCP tools in the agent.** Coffilot's **Register with Copilot** button wires the running BootUI MCP server into
  your Copilot CLI configuration, so the agent can call the BootUI scan tools directly as native MCP tools — the same
  tools described above, without editing `mcp.json` by hand.

### A typical Coffilot + BootUI loop

1. Add the [BootUI starter](SETUP.md) to your app and install Coffilot from its website
   (`https://www.julien-dubois.com/coffilot/`).
2. In a Copilot session, open the **Coffilot** canvas and **Run** your app (pick a module and run profile).
3. Once the app is up, Coffilot detects BootUI and shows rich metrics plus the advisor-scan panel.
4. Enable the MCP server from Coffilot and click **Register with Copilot** so the agent can call the BootUI scan tools.
5. Run a scan (or ask the agent to), let the agent fix the findings, then re-run and re-scan from the same panel to
   verify.

See the [Coffilot website](https://www.julien-dubois.com/coffilot/) for installation details and the full capability
matrix.
