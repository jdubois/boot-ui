# BootUI

[![Build](https://github.com/jdubois/boot-ui/actions/workflows/build.yml/badge.svg)](https://github.com/jdubois/boot-ui/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.x-6db33f?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Quarkus](https://img.shields.io/badge/Quarkus-3.40_LTS-4695EB?logo=quarkus&logoColor=white)](https://quarkus.io/)

BootUI adds an embedded, local-only developer console to your application. It runs on **Spring Boot** (servlet or
WebFlux) and **Quarkus**, serving the same Vue UI and REST contract (`/bootui` and `/bootui/api/**` by default,
configurable with `bootui.path` / `bootui.api-path`) from a shared,
framework-neutral engine — add the Spring Boot starter (one for both stacks) or the Quarkus extension and BootUI
activates only in local development.

Read the documentation at <https://www.julien-dubois.com/boot-ui/>.


For Quarkus 3, keep `bootui-quarkus` and Java 17+. The additive Quarkus 4 adapter uses `bootui-quarkus-4` and
Java 21+; do not install both extensions. See the [side-by-side setup](docs/setup/quarkus.md) for coordinates,
compatibility, and verification boundaries. JVM tests do not establish native executable support.

> **BootUI is available on Maven Central**, with exact correlation, a durable SQL runtime journal, historical
> profiles, Runtime Insights, run comparison, and optional Java-agent instrumentation. Follow the
> [setup guide](docs/SETUP.md), read its
> [known limitations](docs/KNOWN-LIMITATIONS.md), and share feedback in
> [GitHub Discussions](https://github.com/jdubois/boot-ui/discussions).

## Try it locally

With Docker or Podman running:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app
```

Open <http://localhost:8080/bootui> on the same machine. The sample image follows `main`, not a pinned release.
The [sample guide](docs/TRY-SAMPLE-APP.md) includes WebFlux and Quarkus images.
To use your own application, follow [Spring Boot setup](docs/SETUP.md) or [Quarkus setup](docs/setup/quarkus.md).

![BootUI Home guides users to the right panel](docs/images/bootui-home.webp)

Choose a Home guide to understand the app, investigate its behavior, review the code, or delegate to your coding agent.
BootUI includes an [agent skill and investigation playbooks](docs/AI-AGENTS.md). To start an assessment yourself,
open an advisor, run its scan explicitly, and open a named rule. The regular advisors offer filters, source
locations where available, and previewed Markdown to copy into an editor or agent. Nothing is scanned on page load.

## Quick links

| Topic                    | Link                                                   |
| ------------------------ | ------------------------------------------------------ |
| Setup                    | <https://www.julien-dubois.com/boot-ui/setup>          |
| Features                 | <https://www.julien-dubois.com/boot-ui/features>       |
| MySQL operational view   | [Feature guide](docs/features/database.md#mysql)       |
| Oracle operational view  | [Feature guide](docs/features/database.md#oracle) (**Unreleased**) |
| Properties               | <https://www.julien-dubois.com/boot-ui/properties>     |
| AI agents                | <https://www.julien-dubois.com/boot-ui/ai-agents>      |
| Command line             | <https://www.julien-dubois.com/boot-ui/cli>            |
| CI/CD and GitHub Actions | [CI setup guide](docs/CI.md)                          |
| Sample app               | <https://www.julien-dubois.com/boot-ui/try-sample-app> |
| Repository docs          | <https://www.julien-dubois.com/boot-ui/repository>     |
| Known limitations        | [Known limitations](docs/KNOWN-LIMITATIONS.md)         |

## Use with Hypersistence Optimizer

If your application already runs [Hypersistence Optimizer](https://vladmihalcea.com/hypersistence-optimizer/), BootUI
shows its findings next to its own. There is nothing to add or configure: when the application creates an Optimizer as
a Spring bean or a Quarkus `@Singleton` or `@ApplicationScoped` bean, BootUI attaches to that instance with an extra
event handler.

```java
@Bean
HypersistenceOptimizer hypersistenceOptimizer(EntityManagerFactory entityManagerFactory) {
    return new HypersistenceOptimizer(new JpaConfig(entityManagerFactory));
}
```

- The **Hibernate** panel lists its mapping, configuration, session, and query findings, and the **Database** panel
  its database server, JDBC Driver, and connection pool findings (for example PostgreSQL's `statement_timeout`). Both
  sit in their own section, sorted by priority, outside BootUI's rule scores and dismissals.
- **Live Activity** shows each new runtime finding as an `OPTIMIZER` row, such as a query that fetches too many rows.
- The same findings reach the MCP server and the `bootui` CLI through `get_hibernate_report`,
  `get_database_advisor_report`, and `get_live_activity`.

BootUI never creates, closes, or clears the Optimizer, does not check its license, and keeps no Optimizer data on disk.
Descriptions have their SQL literals replaced with `?` and follow `bootui.expose-values`. It works on Spring Boot
(servlet and WebFlux) and on Quarkus 3 in dev and test mode; released Quarkus builds its own Hibernate
`SessionFactory`, which the Optimizer cannot decorate, so there are no runtime rows on Quarkus. Set
`bootui.hypersistence-optimizer.enabled=false` to turn it off. See the
[Hibernate](docs/features/advisors.md#hibernate) and
[Database](docs/features/advisors.md#database-optimizer-findings) advisor guides.

## Use with AI agents

BootUI exposes a local, opt-in [Model Context Protocol](https://modelcontextprotocol.io) server so AI coding agents
(GitHub Copilot, Claude Code, …) can run its advisors and read runtime diagnostics while fixing your code.

Install the BootUI skill in any [Agent Skills](https://agentskills.io)-compatible coding agent:

```bash
npx skills add https://github.com/jdubois/boot-ui/tree/main/skills/bootui
```

The interactive installer detects supported agents and installs the canonical consumer skill. Native integrations are
also available:

| Agent          | Native installation                                                             |
| -------------- | ------------------------------------------------------------------------------- |
| GitHub Copilot | `gh skill install jdubois/boot-ui skills/bootui`                                |
| Claude Code    | `/plugin marketplace add jdubois/boot-ui`, then `/plugin install bootui@bootui` |
| Cursor         | Find **BootUI** on [Cursor Directory](https://cursor.directory/plugins/bootui)  |

The Cursor and Claude Code plugins install the skill and configure the MCP server together. In Claude Code and Copilot
CLI the plugin also adds [BootUI agents](docs/AI-AGENTS.md#bootui-agents) that recommend without editing: ask the
`bootui-operator` agent to check your running application. BootUI also pairs with
[Coffilot](https://github.com/jdubois/coffilot), a GitHub Copilot canvas extension that builds, runs, and scans your
app from the GitHub Copilot App's side panel. See the [AI agents guide](https://www.julien-dubois.com/boot-ui/ai-agents)
for preview, configuration, and safety details.

## Use from a terminal

The `bootui` CLI asks a running application one question and prints the answer, with one command per BootUI
diagnostic — the same set the MCP server exposes, projected mechanically from the same registry.

```bash
curl -fsSL https://www.julien-dubois.com/boot-ui/install.sh | sh
```

```bash
bootui beans --query dataSource
bootui hibernate scan --json | jq '.topFindings[]'
```

It needs no MCP client and no agent, prints exact JSON when piped, and exits `2` when a panel's own policy
declines the call and `3` when `--fail-on <severity>` finds a finding at or above that severity, or
`--fail-on insufficient` finds insufficient or partial evidence, so CI can branch on it. Windows has a PowerShell
installer, and JBang works too — see the
[command-line guide](https://www.julien-dubois.com/boot-ui/cli).

## Use in CI

Add the BootUI Action to a job and it automatically starts the conventional Spring Boot or Quarkus development process,
runs every available local CI advisor, reports findings in the job summary, and fails on HIGH or CRITICAL findings.
An optional workload can exercise that same process before assessment. The application stays on the same runner,
bound to loopback; BootUI is not a remote or production scanner. Start with the
[GitHub Actions quick start](docs/CI.md).

<!-- bootui-ci:release:start -->
> **Example release: BootUI 2.7.0.** Use a published copy of this same release for the application and CLI. The Action is pinned to this release's signed `v2.7.0` tag. The documentation and starter kit are synchronized during release preparation; a repository can contain them before publication. The documentation website publishes the kit only after the exact CI release is verified as available.
<!-- bootui-ci:release:end -->

## Project resources

- [CHANGELOG.md](CHANGELOG.md)
- [CONTRIBUTING.md](CONTRIBUTING.md)
- [SECURITY.md](SECURITY.md)
- [Three-hour BootUI workshop](docs/workshop/README.md)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
