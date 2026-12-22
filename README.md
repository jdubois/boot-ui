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

**Unreleased:** `bootui run` starts a trusted Spring Boot or Quarkus application without editing its build.
See [supported Maven and Gradle projects](docs/CLI.md#run-from-source).
It requests Java instrumentation (`--no-agent` to skip) and local MCP (`--no-mcp` to skip).
The latest release doesn’t include `run` yet. [Install manually or copy a prompt for your agent](https://www.julien-dubois.com/boot-ui/setup#run-from-source).

To try the sample with Docker or Podman:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app
```

Open <http://localhost:8080/bootui> on the same machine. Try [finding a Hibernate N+1 query](docs/guides/hibernate-n-plus-one.md)
or choose another [Java and Spring Boot guide](docs/guides/README.md). The sample image follows `main`, not a pinned release.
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
| Oracle operational view  | [Feature guide](docs/features/database.md#oracle) |
| Properties               | <https://www.julien-dubois.com/boot-ui/properties>     |
| AI agents                | <https://www.julien-dubois.com/boot-ui/ai-agents>      |
| Command line             | <https://www.julien-dubois.com/boot-ui/cli>            |
| CI/CD                    | [GitHub Actions](#github-actions) · [GitLab CI](#gitlab-ci) |
| Sample app               | <https://www.julien-dubois.com/boot-ui/try-sample-app> |
| Repository docs          | <https://www.julien-dubois.com/boot-ui/repository>     |
| Known limitations        | [Known limitations](docs/KNOWN-LIMITATIONS.md)         |

## Use with Hypersistence Optimizer

**Unreleased:** If your application already runs
[Hypersistence Optimizer](https://vladmihalcea.com/hypersistence-optimizer/), BootUI can show its findings next to its
own. Expose the Optimizer as a bean, as you already do, and turn the integration on:

```java
@Bean
HypersistenceOptimizer hypersistenceOptimizer(EntityManagerFactory entityManagerFactory) {
    return new HypersistenceOptimizer(new JpaConfig(entityManagerFactory));
}
```

```properties
bootui.hypersistence-optimizer.enabled=true
```

Hibernate findings appear in the **Hibernate** panel, database server, JDBC Driver, and connection pool findings in the
**Database** panel, and new runtime findings as `OPTIMIZER` rows in **Live Activity**. BootUI attaches to your instance
and never creates one. See the [advisor guide](docs/features/advisors.md#hibernate) for details and limits.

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

Both integrations start your Spring Boot or Quarkus app on the runner's loopback interface, run the available
local CI advisors, upload reports and stop the app. By default, HIGH or CRITICAL findings fail the job.

### GitHub Actions

With BootUI in the diagnostic build, add this step after checkout and Java setup on Linux.
The [GitHub Actions guide](docs/CI.md) covers startup and optional test workloads.

<!-- bootui-ci:source:snippets/action.yml.template:start -->
```yaml
- name: BootUI diagnostics
  uses: jdubois/boot-ui@v2.8.0
```
<!-- bootui-ci:source:snippets/action.yml.template:end -->

<!-- bootui-ci:release:start -->
> **Example release: BootUI 2.8.0.** Use a published copy of this same release for the application and CLI. The Action is pinned to this release's signed `v2.8.0` tag. The documentation and starter kit are synchronized during release preparation; a repository can contain them before publication. The documentation website publishes the kit only after the exact CI release is verified as available.
<!-- bootui-ci:release:end -->

### GitLab CI

For GitLab 17.9 or later, use the Maven Wrapper and a `bootui-ci` profile with `${bootui.version}` as the
BootUI dependency version. Add this to `.gitlab-ci.yml`:

<!-- bootui-ci:gitlab:start -->
**Unreleased**: the latest release has no GitLab include. This preview pins a specific commit and its SHA-256 digest.

```yaml
include:
  - remote: 'https://raw.githubusercontent.com/jdubois/boot-ui/3e967b0bd843112bc39b97c62bd22a5d21d4275f/gitlab-ci.yml'
    integrity: 'sha256-5/lDbk1M68DUMoiPGli1OWG3z+croCuqakhZSR3H7t8='
```
<!-- bootui-ci:gitlab:end -->

Spring Boot is the default. For Quarkus, add `inputs: { framework: quarkus }` alongside `remote`.
See [GitLab CI setup](docs/ci/reference.md#gitlab-ci) for merge request pipelines and the standalone job.

## Project resources

- [CHANGELOG.md](CHANGELOG.md)
- [CONTRIBUTING.md](CONTRIBUTING.md)
- [SECURITY.md](SECURITY.md)
- [Three-hour BootUI workshop](docs/workshop/README.md)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
