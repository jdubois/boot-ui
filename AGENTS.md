# BootUI repository instructions

BootUI is a local-only developer console delivered from one codebase through three request stacks: Spring Boot MVC,
Spring Boot WebFlux, and Quarkus. All three serve the same Vue UI and stable JSON contract through a
framework-neutral engine. The same diagnostics are reachable without a browser through MCP tools and the published
`bootui-cli` command-line interface, which builds on its own dependency-free client package.

## Authoritative context

- In product descriptions, taglines, and directory listings, say "Spring Boot and Quarkus" without version numbers.
  Keep explicit versions in compatibility requirements, dependency baselines, migration guidance, and historical notes.

- Read `docs/SPECIFICATION.md`, `docs/PLAN.md`, `docs/features/`, `docs/WEBFLUX-SUPPORT.md`, and
  `docs/QUARKUS-SUPPORT.md` before changing public behavior, panel availability, or visible UI.
- Read `PRODUCT.md` and `DESIGN.md` before changing user-facing design or interaction.
- Read `docs/REPOSITORY.md` for the module map, `docs/AI-AGENTS.md` for the MCP and agent surface, and
  `CONTRIBUTING.md` for build, test, formatting, and publishing workflows.
- Spring MVC is the complete reference stack. WebFlux and Quarkus support are capability-specific; verify current
  availability rather than assuming parity or absence.

## Architecture invariants

- Preserve the package direction `io.github.jdubois.bootui.core` <- engine and SPI <- adapters. The core package,
  inside `bootui-engine`, reaches only the JDK; shared runtime modules never depend on Spring, Quarkus, or a JSON
  library. `bootui-conformance` is non-published test support and uses Jackson 2 to inspect the HTTP contract.
- Put reusable behavior and policy in the engine. Keep Spring and Quarkus adapters thin and native to their frameworks.
- Keep core DTO records immutable, annotation-free, and byte-compatible across Jackson 3 and Jackson 2 serialization.
- Treat Spring MVC, Spring WebFlux, and Quarkus as the default scope for shared behavior. When a capability is
  stack-specific, expose that honestly through availability rather than forking the shared UI contract.
- Keep optional integrations classloading-safe when their dependency is absent.

## Safety and behavior

- BootUI remains local-only and fail-closed. Preserve shared localhost, Host/DNS-rebinding, cross-site-write, masking,
  and per-panel enable/read-only policy.
- Never expose secrets or raw property values without `SecretMasker` and the exposure policy.
- Never perform network calls, scans, or mutations on page load. User-triggered external work must be bounded by
  configuration and return clear failure state while preserving local data.
- Do not hide or swallow invalid input and failures. Use existing canonical errors and adapter mappings.

## Delivery workflow

- Make focused changes and update directly coupled tests and documentation.
- Keep documentation clear, short, and to the point — never let it grow into bloated or AI-generated prose:
  - Write plain, direct sentences for application developers: state what a feature does, how to use it, and any real
    limitation. Avoid throat-clearing intros, filler words ("seamless", "powerful", "robust", "comprehensive",
    "leverage"), repetitive restatements of headings, and decorative bolding on ordinary prose bullets.
  - Keep internal Java class names, DTO field inventories, and implementation rationales out of `README.md`,
    `docs/features/`, and `docs/setup/`; put wire contracts in `docs/SPECIFICATION.md`, configuration keys in
    `docs/PROPERTIES.md`, and rule details in `docs/*-CHECKS.md`.
  - State each fact in one canonical place and link to it instead of repeating caveats across pages. Prefer tightening
    or replacing existing sentences over appending new paragraphs or callout boxes.
  - **Preserve parser- and test-enforced Markdown:** never restyle, un-bold, rename, or deduplicate constructs parsed
    by repository scripts or tests — including `docs/*-CHECKS.md` rule headings, `- **Severity**:` /
    `- **Severity / confidence**:` / `- **Learn more**:` bullets, and `**Retired.**` markers; `CHANGELOG.md` bold
    leads; skill YAML frontmatter; `<!-- bootui-ci:* -->`, `<!-- bootui-quarkus-4:* -->`, and
    `<!-- bootui-workshop:history:* -->` regions; workshop `this edition pins **X.Y.Z**`, `**Next:**`,
    `Illustrative reference`, and agenda rows; pinned section headings/anchors; and test-required repeats such as skill
    install commands across `AgentSkillDiscoverabilityTests`'s `DOCUMENTED_SURFACES` and the three MCP tool tables.
- Add a `CHANGELOG.md` entry under `[Unreleased]` for every user-visible change, in the existing Keep a Changelog style
  with the issue or pull request link when applicable: one bold lead phrase plus one short sentence of user-visible
  effect, at most two wrapped lines, leaving implementation details to the docs and pull request.
- Because the documentation site deploys from `main`, mark unreleased post-release **behavior** in `README.md`, `docs/`
  (excluding release-pinned `docs/workshop/`, which tracks the published workshop edition), `skills/`, and `plugins/`
  with `**Unreleased**` or `**Unreleased change**` comparing with "the latest release" (never a specific BootUI
  version), and verify with `python3 .github/scripts/docs-release-markers.py check`.
- For dependency upgrades, follow [Maintaining compatibility during upgrades](docs/FRAMEWORK-SUPPORT.md#maintaining-compatibility-during-upgrades).
  The build baseline is not the supported-version range: do not introduce exact-patch allowlists, silently raise
  minimums, or weaken compatibility checks to make an upgrade pass.
- Before accepting any npm package version, direct or transitive, verify that it has been published on npm for at
  least seven full days. This supply-chain waiting period also applies to lockfile-only and Dependabot updates;
  Dependabot's configured cooldown is not sufficient evidence for transitive packages.
- Use the Maven Wrapper and existing npm scripts. Run the smallest targeted validation that proves the change, then the
  required conformance suites, browser suites, and `./mvnw -B -ntp -Pcoverage clean install` gate when the change
  touches cross-adapter contracts, browser-facing UI/API, or coverage-gated code.
- Before committing or publishing a PR, format touched areas and pass the corresponding checks:

  ```bash
  ./mvnw -B -ntp spotless:apply
  ./mvnw -B -ntp spotless:check
  (cd bootui-ui/src/main/frontend && npm run format && npm run format:check)
  (cd bootui-spring-sample-app/e2e && npm run format && npm run format:check)
  (cd bootui-quarkus-sample-app/e2e && npm run format && npm run format:check)
  ```

- `spotless:check` runs over the whole reactor. On Java 17 that includes the JDK-gated Quarkus sample app, so format
  Quarkus files even when a newer local JDK skips augmentation.
- Keep pull requests small. Do not publish sample or test modules. Do not add Spring Boot 3 compatibility shims.

## Parallel worktrees

Use an isolated Maven repository such as `-Dmaven.repo.local=.m2` to avoid overwriting another worktree's artifacts.
Use the same isolated repository for both installation and subsequent app runs.
For Copilot app sessions, prefer the `MAVEN_OPTS` pattern in `.github/github-app.yml`, which applies to every Maven
invocation in that script. Do not put `${maven.multiModuleProjectDirectory}/.m2` in global `~/.m2/settings.xml`; IntelliJ
may pass it through literally as a non-absolute path. Do not commit a project-wide repository override solely for
worktree isolation.
A relative repository path resolves against each Maven process's working directory, so anything that starts Maven from
another directory needs an absolute path. The Spring browser suites start Maven from `bootui-spring-sample-app/e2e`,
including `read-only.spec.js`; for them, use `-Dmaven.repo.local="$PWD/.m2"` from the repository root in `MAVEN_OPTS`
and set `BOOTUI_MAVEN_REPO_LOCAL` to the same path.

Detailed rules are path-scoped under `.github/instructions/` and apply automatically by file path. Repository skills
under `.github/skills/` provide reusable workflows that any session or custom agent can load on demand; custom agents
under `.github/agents/` define end-to-end session owners (`bootui-vertical-pr` for vertical feature delivery,
`bootui-sync` for synchronizing documentation, specifications, skills/agents, CLI/MCP projections, and screenshots with
the codebase, `bootui-release` for conducting and recovering releases, and `bootui-dependabot` for auditing, merging,
or closing Dependabot pull requests) that compose with these instructions and skills rather than replacing them.

For substantive Java development or Maven failure diagnosis, load the `bootui-java-development` repository skill at
`.github/skills/bootui-java-development/SKILL.md`. It covers investigation, reliable LSP use, focused validation, and
on-demand change recipes. If the host cannot invoke skills, read that file directly. This develops BootUI itself;
`skills/bootui/SKILL.md` is the separate consumer skill for installing and using BootUI in another application.

To rubber duck a proposed design or implementation (in a session or a PR) with three different powerful models, load
the `bootui-rubber-duck` repository skill at `.github/skills/bootui-rubber-duck/SKILL.md`.
