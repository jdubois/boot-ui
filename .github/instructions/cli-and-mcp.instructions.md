---
applyTo: "bootui-cli/**,bootui-engine/**/mcp/**,bootui-engine/**/cli/**,docs/AI-AGENTS.md,docs/CLI.md,skills/**,plugins/bootui/**"
---

# CLI, client, and MCP tools

- `McpToolCatalog` is the single registry of BootUI diagnostics. The CLI is a mechanical projection of that catalog, not
  a hand-maintained copy: it must never offer a command the MCP server does not expose, nor lack one it does.
- The parity rule covers diagnostics. `docs` (offline bundled documentation), `update` (explicit installation
  management), `ci` (client-side orchestration), `init` (local MCP configuration setup), `instances` (local
  instance discovery), `maven` (offline checks and explicit build recording), and `run` (one local launch) are deliberate local exceptions outside the tool manifest.
  Keep local output/exit contracts documented and never start the passive update check for them or help/version.
- `run` launches one trusted Spring Boot, Quarkus or plain Java app without project or client edits.
  Support Maven `spring-boot:run` and standalone `quarkus:dev`, and single-project Gradle `bootRun` and `quarkusDev`.
  Plain Java uses the Maven `exec:java` main class in a separate JVM or single-project Gradle `application`.
  Keep its console isolated, its agent dormant and MCP off by default; never attach to the build tool JVM.
  For Quarkus on Maven keep the POM and output temporary, link only `src`, and check for dependency drift. Prefer wrappers
  (`mvnw`/`mvnw.cmd`, `gradlew`/`gradlew.bat`); use system tools only if absent. Keep the Gradle init script
  temporary, never installed in Gradle user home.
  Keep only help, `--no-agent` and `--no-mcp`. Announce both defaults; enforce opt-outs over application settings
  and application restrictions over defaults. Reuse only a launch-compatible starter or fail with upgrade guidance.
  Verify the launched instance, not a guessed port. Use standard CLI usage errors (`1`), return `1` on launcher
  errors and relay the launched build's status. Keep [Setup](../../docs/SETUP.md), the homepage and
  [agent launch guide](../../docs/.vuepress/public/llms.txt) aligned with [CLI](../../docs/CLI.md).
- Every new tool needs a `CliCommandPaths` entry and a regenerated `bootui-cli/src/main/resources/bootui-tools.json`.
  Regenerate with `-Dbootui.manifest.write=true` instead of editing the manifest by hand; `ToolManifestGeneratorTests`
  fails when the catalog, the command paths, and the checked-in manifest disagree.
- Command paths must be unique, and no path may be a prefix of another. `bootui traces` cannot be both a command and the
  parent of `bootui traces clear`, because the command tree would make one of the two tools uninvokable.
- Both the client (`io.github.jdubois.bootui.client`) and the command line (`io.github.jdubois.bootui.cli`) stay
  dependency-free on the JDK, reaching neither `io.github.jdubois.bootui.core` DTOs nor external libraries; keep JSON
  and CLI parsing self-contained. `ClientDependencyTests` enforces this, and the runnable CLI is the `all` classifier,
  never the thin jar.
- Adding an MCP tool is a lockstep change: `McpToolCatalog` and `McpToolDescriptions` (plus their tests), the Spring MVC
  `BootUiMcpTools`, the WebFlux `ReactiveBootUiMcpTools`, the Quarkus `QuarkusMcpTools` where the capability exists,
  their adapter bean/producer methods, the CLI command path and manifest, and `docs/AI-AGENTS.md`, `docs/CLI.md`, and
  `docs/SPECIFICATION.md`.
- When a tool is unavailable on a stack, report that honestly through availability rather than removing it from the
  shared catalog.
- Keep `skills/bootui/SKILL.md` aligned when tools, panels, published coordinates, or install instructions change, and
  copy the updated `skills/bootui` tree to `plugins/bootui/skills/bootui` (`ClaudeCodePluginPayloadTests` enforces exact
  parity). It is a user-facing surface that duplicates that information and drifts silently otherwise.
- The CLI and client are published artifacts. Treat their command names, exit codes, and JSON output as public contract.
