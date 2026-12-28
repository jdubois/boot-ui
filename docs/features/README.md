---
title: Spring Boot and Quarkus diagnostics by panel
description: Find the BootUI panel for a runtime question, from inspecting beans and configuration to tracing SQL, reviewing logs and profiling HTTP requests.
---

# Features

These groups match the console's own menu. Pick one to read its panels in detail, or use the search box to jump
straight to a panel by name.
For a worked example that connects several panels, start with the [debugging and tuning guides](../guides/README.md).

Quarkus generations share these panel and client contracts but have different extension coordinates and Java minimums.
See [Framework support](../FRAMEWORK-SUPPORT.md) for availability and the [Quarkus execution boundaries](../QUARKUS-SUPPORT.md#quarkus-4);
JVM availability does not imply native availability.

Use **Help improve BootUI** at the bottom of the sidebar to open the user survey or contribute on GitHub.
The popover stays closed until opened, works in the collapsed sidebar and mobile navigation, and opens both
destinations in a new tab. BootUI does not send application diagnostics with either link.

| Group | Panels | What it answers |
| ----- | ------ | --------------- |
| [Home](./README.md) | Home · Scorecard · Live Activity · Runtime Insights | Find a panel through the Home guides, compare [Scorecard](./scorecard.md) assessments, follow [Live Activity](./live-activity.md), or inspect [Runtime Insights](./runtime-insights.md). |
| [Advisors](./advisors.md) | Architecture · REST API · Spring · Quarkus · Database · Hibernate · Memory · Security · Dependencies · Maven Build | What is wrong with my app, and how do I fix it? |
| [Runtime](./runtime.md) | JVM Tuning · Health · HTTP Sessions · Metrics · Live Memory · Heap Dump · Threads · Startup Timeline · GraalVM · CRaC | How is the JVM behaving right now? |
| [Configuration](./configuration.md) | Configuration · Profile Diff · Loggers · Beans · Conditions · Mappings | What configuration and wiring is actually effective? |
| [Database](./database.md) | Connection Pools · PostgreSQL · MySQL · Oracle · SQL Trace · Transactions · Hibernate Statistics · Spring Data · Flyway · Liquibase | What is my app doing to the database? |
| [Security](./security.md) | Pentesting · Spring Security · Security Logs | How is access actually enforced and verified? |
| [Services](./services.md) | Scheduled Tasks · REST Client · Fault Tolerance · WebSockets · AI Framework · Cache · Email · Kafka · RabbitMQ · JMS | What is my app talking to? |
| [Diagnostics](./diagnostics.md) | Traces · Log Tail · Exceptions · HTTP Exchanges · HTTP Probe | Why did that request fail? |
| [Instrumentation](./java-agent.md) | Java Agent · Code Paths · Code Inventory · Side Effects | Did my change run? Where does the handler's time go? What did my route start? |
| [Developer tools](./developer-tools.md) | MCP Server · Command Line · Tailscale Access · Maven Dashboard · Spring DevTools · Dev Services | What is my toolchain doing locally? |

## Home

![BootUI Home with Maven build guidance and help from a coding agent](../images/bootui-home.webp)

Home (`#/home`) starts with **Understand this application**, **Follow its behavior**, **Tune its performance**,
**Test its security**, **Review its code**, **Improve its build**, and **Let your agent help**. Choose a guide, then a topic or panel.
Only one level appears at a time; sliding transitions follow your direction, and breadcrumbs take you back. Reduced-motion preferences are respected.
The Home icon and title return to the initial choices.

**Unreleased change:** Select **Application homepage** at the top right of Home to return to your running application.
In the latest release, this link is on Scorecard.

Panel destinations have a plain title and a right-hand arrow. Unavailable destinations show their status instead;
agent skill and playbook choices first open a local explanation. Its documentation link has a link icon and a
new-tab indicator. Each installation command block has a top-right copy button;
if clipboard access is blocked, select its text to copy manually. Opening the explanation or copying commands
never executes them.

Every panel has a place in the guides; useful destinations can appear more than once. Under
**Follow its behavior**, find Threads and Heap Dump in **Memory, CPU or concurrency**, and Startup Timeline in
**Startup or executed code**. Short explanations distinguish live memory usage from the Memory advisor.

**Tune its performance** groups start-up, memory and garbage
collection, slow requests, database throughput, and before-and-after comparisons. **Test its security** groups
penetration testing (Pentesting and HTTP Probe), security configuration, and dependency risks.
Home shows optional integrations only when they are available in the running application. It hides panels that
do not apply to the platform (such as Spring-only panels on Quarkus) and omits empty topics.

**Unreleased change:** unlike the latest release, **Improve its build** stays visible even without a checkout.
It links directly to the available [Maven Build](./advisors.md#maven-build), [Gradle Build](./advisors.md#gradle-build)
or [Maven Dashboard](./developer-tools.md#maven-dashboard) panels. With no available links, it explains
[how to set up Maven or Gradle](../setup/build-tools.md).

**Let your agent help** explains the [BootUI skill and investigation playbooks](../AI-AGENTS.md) locally and routes to
the MCP Server and Command Line panels. Give an agent a goal and agree on what it may run or change; opening this
guide does not enable tools or start an agent.

Choosing a branch only reveals navigation. It does not open panels, collect diagnostics, run health checks or
assessments, or contact external services. Unavailable and disabled destinations explain why (optional integration
panels are shown only when available and platform-inapplicable panels are omitted, while applicable core and Java-agent
diagnostics remain visible with setup guidance); read-only destinations remain navigable. Framework labels and
availability follow the running application's panel manifest.

Home has no refresh widget or polling. Your chosen level survives navigating to a panel and returning.
The [Scorecard](./scorecard.md) stays separate at `#/scorecard`; existing `#/overview` links still redirect there.

## Rules that apply to every panel

**An old tab can recover after a UI rebuild.** When a panel's JavaScript or stylesheet is no longer available, BootUI
keeps the current panel and offers **Reload BootUI**, which fetches the current UI and opens the intended panel,
including its route query and hash. Custom console mounts are preserved.

Reloading discards unsaved input, so BootUI never does it for you. If loading still fails, the alert stays available.
There is no automatic retry, reload loop, or background connection probe, and ordinary panel and API errors keep their
existing handling.

**Unavailable panels are visible, not hidden.** When a panel's backing infrastructure is missing, the sidebar moves it
into a collapsed *Disabled / unavailable* group, and opening it shows the reason at the top of the page. The panels that
need the BootUI agent are the exception: without the agent they stay in the *Instrumentation* group, dimmed, with the reason
as their tooltip, so they can be found before the agent is attached. A panel turned off by configuration always moves to
*Disabled / unavailable*.

The vendor-specific database panels are the exception. PostgreSQL and MySQL appear only when that vendor's JDBC driver
is on the runtime classpath. With the driver present but no matching datasource configured they are listed as
unavailable, as above; with no driver at all they are absent from the sidebar and from `/bootui/api/panels`, and their
API path returns 404.

**Every panel can be turned off.** Use `bootui.panels.<panel-id>.enabled=false`. Panels with browser-triggered actions
also support `bootui.panels.<panel-id>.read-only=true`, and `bootui.read-only=true` makes all of BootUI read-only. See
the [property reference](../PROPERTIES.md) for the complete list.

**Changing server state always asks first.** Restarting a dev service, capturing or deleting a heap dump, writing a
GraalVM or CRaC artifact, running a migration, clearing a cache or trace buffer, and destroying an HTTP session each
open a confirmation dialog naming the affected resource. Read-only scans and reversible toggles never prompt.

::: details How the confirmation dialog behaves
The dialog flags irreversible operations, defaults focus to Cancel, dismisses on Escape or a backdrop click, and honors
`prefers-reduced-motion`.
:::

**BootUI hides itself by default.** Beans, Conditions, Mappings, Loggers, Metrics, Startup Timeline, Scheduled Tasks,
Cache, Spring Security, HTTP Exchanges, and Traces exclude BootUI's own runtime data, so they stay focused on your
application. Set `bootui.monitoring.exclude-self=false` to include BootUI internals while debugging the console.

## Availability per stack

Spring MVC is the reference stack. For per-panel availability on the other two, see
[Framework support](../FRAMEWORK-SUPPORT.md). The running console is always the better answer: every panel that cannot
run says so in the sidebar and explains why when you open it.
