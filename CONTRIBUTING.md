# Contributing to BootUI

Thanks for your interest in improving BootUI! This document explains how to
get a working development environment and submit changes.

## Code of conduct

This project adheres to the [Contributor Covenant](CODE_OF_CONDUCT.md). By
participating you are expected to uphold this code.

## Prerequisites

- **Java 17** for the existing modules. The additive Quarkus 4 subtree requires **Java 21+** and compiles to Java 21;
  use **Java 25** for complete mixed-target validation. Building on a newer JDK does not raise the existing Java 17 targets.
- **Maven Wrapper**. Use the committed `./mvnw` script; no system Maven
  installation is required.
- **Node.js 24+** and npm 11+ are downloaded automatically by the
  `frontend-maven-plugin` when you run the build. You do not need to install
  Node manually.
- **Framework targets**. The Spring MVC and WebFlux adapters target Spring Boot
  4.0+; the Quarkus 3 build baseline is declared by `quarkus.platform.version` in the root `pom.xml`, while
  `requiresQuarkusCore` and the `quarkus-lts` CI job pin compatibility with the older 3.33 LTS line. BootUI does not support
  Spring Boot 3.x. The separate `quarkus4.platform.version` property sets the baseline for Quarkus 4, with a declared minimum of core 4.0.0.
  Quarkus 4 is initially non-LTS; it does not change Quarkus 3's LTS policy.

## Project layout

```
bootui-engine/                       Shared DTOs, secret masking, and core helpers (JDK-only core package),
                                     and the framework-neutral services/advisors and SPI ports
bootui-spring-boot-starter/          Spring MVC + WebFlux adapter and starter (auto-config, endpoints, safety)
bootui-standalone/                   Plain Java loopback adapter
bootui-ui/                           Vue 3 SPA bundled into META-INF/resources/bootui
bootui-conformance/                  Shared HTTP contract suite + golden manifests for all adapters
bootui-coverage/                     Aggregated coverage report (coverage profile only)
bootui-cli/                          The `bootui` CLI, projected from the engine's MCP tool catalog, and its
                                     dependency-free client package
bootui-agent-bridge/                 JDK-only agent/engine contract, shaded into bootui-agent (never published)
bootui-agent/                        The optional `-javaagent` jar, dormant until BootUI claims it
bootui-spring-sample-app/            Reference Spring MVC app + Playwright e2e
bootui-spring-webflux-sample-app/    Reference Spring WebFlux app
bootui-quarkus-parent/               Quarkus 3 platform BOM and plugin management
bootui-quarkus/                      Quarkus 3 runtime adapter
bootui-quarkus-deployment/           Quarkus 3 deployment/build-time wiring
bootui-quarkus-integration-tests/    Quarkus 3 @QuarkusTest suites
bootui-quarkus-sample-app/           Reference Quarkus 3 app
bootui-quarkus-4-parent/             Independent Quarkus 4 BOM and Java 21 target
bootui-quarkus-4/                    Quarkus 4 runtime adapter
bootui-quarkus-4-deployment/         Quarkus 4 deployment/build-time wiring
bootui-quarkus-4-integration-tests/  Quarkus 4 capability and contract fixtures
bootui-quarkus-4-sample-app/         Reference Quarkus 4 app; reuses the Quarkus browser workspace
docs/                                Public documentation source (VuePress)
```

## Keeping framework-version references in sync

Use the root Maven properties as the source of truth for the published adapters and public compatibility documentation:

```bash
./mvnw -q -DforceStdout help:evaluate -Dexpression=spring-boot.version
./mvnw -q -DforceStdout help:evaluate -Dexpression=quarkus.platform.version
./mvnw -q -DforceStdout help:evaluate -Dexpression=quarkus4.platform.version
```

When updating compatibility text in docs (README, `docs/SETUP.md`, `docs/features/`,
`AGENTS.md`, and `.github/instructions/{spring-adapter,quarkus-adapter}.instructions.md`),
reference those properties and refresh any explicit version strings in the same PR.
The Quarkus 3 modules, including their non-published sample app, inherit the platform through
`bootui-quarkus-parent`; keep its LangChain4j BOM compatible with that platform and the supported older LTS line.
The Quarkus 4 modules instead inherit `bootui-quarkus-4-parent`, use the separate `...bootui.quarkus4` Java namespace,
and never depend on the Quarkus 3 adapter. Its sample uses Quarkiverse LangChain4j **2.0.0**, aligned with core
**1.24.0**.
See [Quarkus support](docs/QUARKUS-SUPPORT.md#quarkus-4) for the managed ORM/Persistence candidates and open acceptance gates.

## Build

```bash
./mvnw clean install
```

This downloads Node + npm, runs `npm install`, runs the Vue unit tests with Vitest,
builds the Vue UI with Vite, and packages every module. A full clean build takes
about a minute on a warm cache.

CI and Docker builds try Maven Central first for release dependencies, plugins and core extensions. If Central
still returns HTTP 429 after retries, Maven automatically tries Google's mirror for that artifact. To use the
same settings locally, run `./mvnw -s .github/actions/maven-cache/ci-settings.xml clean install`.

The `quarkus-4` reactor profile activates on JDK 21+. A Java 17 build deliberately omits that subtree and cannot
validate it. Sample/ORM augmentation remains JDK-gated; a skipped augmentation is not runnable-app evidence.

`-DskipTests` skips both unit tests and Failsafe integration tests. The Failsafe executions bind their
supported `skipITs` parameter to that property, preserving the same switch across the build. Two narrower properties
default to it, so each can skip one group on its own: `-Dbootui.skipAgentIts` skips the integration tests that run the
BootUI agent in forked JVMs (in `bootui-agent`, `bootui-spring-sample-app`, `bootui-quarkus-deployment`, and
`bootui-quarkus-4-deployment`), and `-Dbootui.skipFrontendTests` skips the Vitest run in `bootui-ui`.
`-Dbootui.skipAgentModuleIts` defaults to `bootui.skipAgentIts` and skips only `bootui-agent`'s own; the Quarkus 4 CI
job uses it because those tests run in the agent jobs.

For a faster local build, add `-T 1C` (one reactor thread per CPU core) to build modules in parallel:

```bash
./mvnw -T 1C clean install
```

This is safe: every module that triggers Quarkus build-time augmentation declares an explicit
`provided`-scope dependency on its matching Quarkus deployment module so the reactor always orders it first, and every
`@QuarkusTest`-bearing module pins its own Surefire `forkCount` so parallel forks never race Quarkus's shared
test-bootstrap cache (see the `maven-surefire-plugin` comments in the root `pom.xml` and in
`bootui-quarkus-integration-tests/base/pom.xml`). `-T` is a personal preference, not a project default, so it
is not baked into `.mvn/maven.config` — add it to your own shell alias or a personal, git-ignored
`.mvn/maven.config` if you want it every time (that file is also used for personal, per-worktree overrides such
as `-Dmaven.repo.local`; see "Parallel worktrees" in `AGENTS.md`). CI always
builds with `-T 1C`.

For an adapter-focused Java iteration, select the corresponding sample or
integration-test module and let Maven build its dependencies in the reactor:

```bash
# Spring MVC
./mvnw -B -ntp -pl bootui-spring-sample-app -am verify

# Spring WebFlux
./mvnw -B -ntp -pl bootui-spring-webflux-sample-app -am verify

# Quarkus 3 extension plus Docker-free integration suites
./mvnw -B -ntp -pl bootui-quarkus-deployment,bootui-conformance -am -DskipTests install
./mvnw -B -ntp -pl bootui-quarkus-integration-tests -amd verify

# Quarkus 4 equivalent (JDK 21+)
./mvnw -B -ntp -pl bootui-quarkus-4,bootui-quarkus-4-deployment,bootui-conformance -am -DskipTests install
./mvnw -B -ntp -f bootui-quarkus-4-integration-tests/pom.xml verify
```

In parallel worktrees, configure one absolute worktree-local head and shared third-party tail with
`python3 .github/scripts/spring-sample.py maven-config` (or explicit `-Dmaven.repo.local` and `-Dmaven.repo.local.tail`
user properties), as described in [AGENTS.md](AGENTS.md#parallel-worktrees). Leaf sample, coverage, and integration-test
modules skip `install`; the runtime and deployment modules are distribution artifacts, while neither generation's
parent, sample, nor integration-test modules is published.

The Copilot app's **Check Maven configuration** action packages just the CLI reactor slice, then runs
`maven doctor` from this checkout. To measure a change, run
`java -jar bootui-cli/target/bootui-cli-*-all.jar maven observe -- ./mvnw -B -ntp -pl bootui-engine -am verify`
before and after it. Compare the two runs in the sample's Maven Dashboard.

The Apache Maven Build Cache Extension reuses local build outputs by default, including on `./mvnw install`.
To see cache hits in Maven Dashboard, run the same command twice:

```bash
bootui maven observe -- ./mvnw -pl bootui-agent-bridge -am install
```

With the worktree setup above, outputs stay in `build-cache/` beside `.m2/`. Tests and `install` still run on
a cache hit. Builds that skip test compilation (`-Dmaven.test.skip=true`) do not populate the cache.
For a fresh build, run `./mvnw -Dmaven.build.cache.enabled=false clean install`. The `release` profile disables
caching for candidate staging, verification and publication. Direct goals like `spotless:check`, `spring-boot:run`
and `quarkus:dev` always run, even when Maven can restore their prerequisites.

In CI, the Build workflow shares compiled libraries separately from Maven downloads. Successful `main` jobs
save up to 48 MiB each for coverage, Spring and Quarkus builds, separated by JDK. Pull requests only read.
Look for `Skipping plugin execution (cached): compiler:compile` in Maven's log to confirm reuse. An Actions
cache hit alone does not mean the module inputs matched. Test results and release builds are never shared.

### Launcher consumers

After installing the CLI, Java agent, standalone adapter, starter and matching Quarkus runtime/deployment modules in the worktree
repository, exercise `bootui run` against disposable applications on a POSIX host. The Gradle cases need `gradle`
on PATH. Use `--case smoke` for a single default launch and ordinary restart, or omit it for the full matrix.

```bash
python3 .github/scripts/test-bootui-run.py
python3 .github/scripts/test-bootui-run.py --stack plain
python3 .github/scripts/test-bootui-run.py --stack plain --build gradle --dsl kotlin
python3 .github/scripts/test-bootui-run.py --stack quarkus
python3 .github/scripts/test-bootui-run.py --maven4 --case smoke
python3 .github/scripts/test-bootui-run.py --maven4 --stack mvc --case spring-profile --case late-agent-off
python3 .github/scripts/test-bootui-run.py --maven4 --stack quarkus --case maven4-root --case reload
python3 .github/scripts/test-bootui-run.py --maven4 --stack quarkus --case profile-default --case profile-selected --case profile-inactive
python3 .github/scripts/test-bootui-run.py --build gradle --dsl kotlin
python3 .github/scripts/test-bootui-run.py --build gradle --case filtered-classpath
python3 .github/scripts/test-bootui-run.py --build gradle --stack quarkus
```

Pass `--version` to select a different framework version, including Quarkus 4 on JDK 21+.
`--maven4` pins Maven 4 only in the disposable wrappers; `--case maven4-root` uses a 4.1.0 model with `root="true"`.

### Docker builds behind a corporate npm registry

Standard Docker builds remain the default and need no npm configuration:

```bash
docker build -t bootui-sample-app .
```

Only if your network requires a corporate npm registry and you already have a
working `~/.npmrc`, pass that file as an optional BuildKit secret:

```bash
docker build --secret id=npmrc,src="$HOME/.npmrc" -t bootui-sample-app .
```

The same optional secret works with `-f Dockerfile-aot`, `-f Dockerfile-crac`,
`-f Dockerfile-native`, `-f Dockerfile-webflux`, `-f Dockerfile-quarkus`, and
`-f Dockerfile-spring-runner`.
For example:

```bash
docker build --secret id=npmrc,src="$HOME/.npmrc" -f Dockerfile-native -t bootui-sample-app-native .
```

BuildKit mounts the file in the build user's home only for the Maven step:
`/root/.npmrc` for the Spring images and `/home/bootui/.npmrc` for Quarkus.
The secret file is not copied into image layers. `.dockerignore` intentionally
excludes all `.npmrc` files, including project-level files, from the build context;
use the secret rather than copying registry credentials into the project.
Without `--secret`, npm keeps its default registry configuration. There is no
new requirement for normal developers or CI, and no secret is needed at runtime.

### Docker-profile CI validation

Before running Playwright, **Publish Docker images** prepares the chat model configured
in `application-docker.properties`. It retries the model pull and local availability
check up to three times, with a 15-second delay and a three-minute limit per pull.
Preparation failures fail the job and print Compose logs; they never skip chat validation.
Ollama is stopped without removing its model files so Spring Boot still starts the
complete stack normally. Developer startup is unchanged.

Run the offline preparation checks with:

```bash
python3 -B -m unittest discover -s .github/scripts -p 'test_ollama_model.py'
```

### Docker Hub image retention

The **Publish Docker images** workflow retains seven days of sample images, measured
from their last push, not their last pull. `latest` and every manifest it references
are always preserved, even if builds have failed for more than a week. Each
smoke-tested platform image also receives a unique `build-<run>-<attempt>-<platform>`
tag. The combined image index receives a `build-<run>-<attempt>-index` tag before
release tags move. These internal retention tags make images and indexes from
failed or interrupted publishes discoverable, including repeated builds of the
same commit or day.

Cleanup runs after the build jobs regardless of their outcome. It inventories all
tags before deleting any, resolves image indexes recursively, and preserves every
manifest reachable from retained tags. It then deletes expired tags, unreferenced
indexes, and their unreferenced platform manifests, in that order. Layers are never
deleted directly: Docker Hub reclaims unreferenced layers asynchronously and keeps
layers shared with retained images. Registry permission failures and unconfirmed
deletions fail the job rather than silently skipping cleanup.
An HTTP 403 for an individual manifest is reported immediately without stopping
independent deletions in the other images and repositories. The job still fails
at the end with the confirmed/blocked counts; blocked digests stay in the saved
inventory. Other API failures still stop execution.

The `docker-retention-inventory-*` Actions artifact is a write-ahead journal, uploaded
**before** any tags are removed. The next run restores it, including from a failed
cleanup, so a partially deleted image remains discoverable. Do not manually remove
these artifacts. Each run attempt creates a new journal with 90-day retention
without overwriting the previous one. On first use, the workflow recovers legacy
digests from available Docker publish logs; expired or
missing logs limit that recovery and are reported explicitly. Content that predates
available history may still need manual inventory through Docker Hub Image Management.
History recovery includes the source wrapper indexes that older attested builds
used before flattening their platform and attestation manifests into release
indexes. Journals created before this recovery fix trigger a one-time history
refresh, merged with the existing retry records, so those wrappers are deleted
before their children rather than leaving the children blocked by references.

Use **Run workflow** with `cleanup_only=true` to run retention without rebuilding.
Set `prune_dry_run=true` to preview **both tag and manifest deletion** without deleting
anything. A dry run still preserves an inventory artifact. Run it from `main`: the
`docker-hub` environment accepts only `main`, so a preview from another branch is
refused. The workflow also publishes only through its release-line gate
([Releasing 2.0](docs/V2-RELEASE.md)). All publish runs are serialized across
branches to prevent concurrent registry changes. `DOCKERHUB_TOKEN` must have
**Read, Write, Delete** permissions; `DOCKERHUB_UNTAGGED_PRUNE` is no longer used.

The scripts use Python's standard library. Run their offline regression suite with:

```bash
python3 -B -m unittest discover -s .github/scripts -p 'test_docker_retention*.py'
```

The build also validates GitHub Actions expressions with pinned `actionlint`.
Plain YAML parsing does not catch contexts used outside their allowed scope:

```bash
go run github.com/rhysd/actionlint/cmd/actionlint@v1.7.12 \
  -shellcheck= -pyflakes= \
  .github/workflows/docker-publish.yml .github/workflows/build.yml
```

### Software Bill of Materials (SBOM)

Generate a CycloneDX SBOM covering every dependency across the whole reactor after an install:

```bash
./mvnw clean install
./mvnw -B -ntp org.cyclonedx:cyclonedx-maven-plugin:makeAggregateBom
```

This writes `target/bootui-sbom.json` (CycloneDX 1.6, JSON). The `cyclonedx-maven-plugin` version and default
configuration live in the root `pom.xml`'s `pluginManagement`, but the goal is deliberately not bound to any
lifecycle phase there: bound, it would attach the BOM as an extra artifact during `install`/`deploy` and get
swept into Maven Central publication by the `release` profile, counting against Central's per-file monthly
quota for every published module (see the `central-publishing-maven-plugin` checksums comment in `pom.xml`).
CI (`.github/workflows/build.yml`) runs the same standalone command after the main build and uploads the result
as the `bootui-sbom` workflow artifact on every push and pull request.

## Testing

Use the CI-equivalent build before opening or updating a pull request:

```bash
./mvnw -B -ntp clean install
```

Surefire and Failsafe write each test class's standard output and error to
`target/surefire-reports/<class>-output.txt` (`target/failsafe-reports/` for the integration tests of the agent, the
Spring sample app, and the Quarkus deployment module) instead of the console, so look there for application logs and
stack traces printed by tests. Failures and errors are still reported in the console. CI uploads these files as the
`test-output` artifacts.

CI splits that build across parallel jobs: the main job runs the reactor with
`-Dbootui.skipQuarkusExtensionIts`, which leaves out the per-extension Quarkus integration-test modules (every
`bootui-quarkus-integration-tests` child except `base`, plus the JDK-gated Hibernate module), and
`-Dbootui.skipAgentIts`, which leaves out the integration tests that run the BootUI agent in forked JVMs. Separate jobs
run those modules and those tests. Without the properties, a local build includes them.
The Quarkus 4 fixture aggregator has its own `-Dbootui.skipQuarkus4ExtensionIts` switch; it does not inherit the
Quarkus 3 switch. Do not set either when claiming complete capability coverage.

The `agent-integration-tests` job runs the agent's tests with this command, which also runs them locally:

```bash
./mvnw -B -ntp -pl bootui-agent,bootui-spring-sample-app,bootui-quarkus-deployment -am \
  -Dbootui.skipFrontendTests -Dbootui.agent.its.forkCount=2 \
  -Dit.test='*IT,!ThreadFactoryExecutableJarIT' -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false verify
```

`bootui-agent` runs integration tests in two Failsafe forks locally so dependent modules can start sooner.
Each fork uses its own `target/agent-it/fork-<n>` directory. On busy machines, use `-Dbootui.agent.its.forkCount=1`
for timing-sensitive tests. One fork is the default with `CI=true` or `-Prelease`; the job above opts into two.

On both `main` and `v2`, CI runs agent integration and agent-attached browser tests only when a push or pull request
changes an agent-related path. This includes the bridge and engine/adapter wiring, not just `bootui-agent/`.
Overhead measurements use a narrower path list covering the agent runtime, runtime journal, benchmark fixtures and
build configuration; changes only to agent panels or consumers of agent evidence do not start benchmark runners.
The costlier sensor A/B measurements run only on overhead-related pushes. Add the `agent` label to a pull request or
run the workflow manually to force all measurements. The nightly JDK workflow retains full agent coverage.
The path lists and their regression tests live in `.github/scripts/agent-changes.sh` and `test_agent_changes.py`.
General JDK compatibility checks and the non-agent packaged ThreadFactory regression remain independent of this gate.

For frontend-only unit test iteration:

```bash
cd bootui-ui/src/main/frontend
npm install
npm test
```

### CI consumer acceptance

The Java 17 baseline also builds standalone Spring MVC, Spring WebFlux, and Quarkus consumers, verifies that their
production packages exclude BootUI and their opt-in CI packages contain the current candidate, and exercises the CLI
and Action invocation scripts against each. It also starts each stack through the Action's managed launcher with
BootUI confined to a Maven `dev` profile, then attaches and assesses that process. To reproduce it with an isolated Maven repository:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-boot-starter,bootui-quarkus,bootui-quarkus-deployment,bootui-cli -am -DskipTests install
python3 -B -m unittest discover -s .github/scripts -p 'test_ci_consumer_acceptance.py'
python3 -B .github/scripts/ci-consumer-acceptance.py --maven-repository "$PWD/.m2"
```

The Quarkus fixture's `bootui-ci` profile supplies deterministic security observations and a synthetic credential; it is
for acceptance testing, not a production launch profile.

The harness does not exercise the Action's release-signature download or the GitHub-hosted runner.

The baseline workflow's **Checkout Action against Spring sample (Java 17)** job runs the whole composite Action with `uses: ./`,
so it runs the composite Action from the exact checkout, including pull request changes, rather than a release tag.
It reuses the CLI and Spring sample jars built by the same run and exercises managed startup,
assessment, the job Summary, report upload, and cleanup. The smoke policy requires a complete Architecture assessment
but gates only CRITICAL findings because the sample intentionally demonstrates HIGH findings; the Action's default
policy is unchanged. Its explicit `cli-jar` input selects the current build without a release download or signature
verification; normal Action consumers still get signature-verified releases. Use the existing **Run workflow** button
to run this job as part of the baseline build. The separate published CLI smoke job retains released-client coverage.

### Coverage

Run the same instrumented Maven/Vitest coverage build as CI with:

```bash
./mvnw -B -ntp -Pcoverage clean verify
```

The `coverage` profile leaves the normal and `release` profiles unchanged. It writes per-module JaCoCo HTML/XML/CSV
reports under `*/target/site/jacoco/`, the cross-module report under
`bootui-coverage/target/site/jacoco-aggregate/`, and Vitest HTML/Cobertura/LCOV/JSON reports under
`bootui-ui/src/main/frontend/coverage/`. For a frontend-only run:

```bash
(cd bootui-ui/src/main/frontend && npm run test:coverage)
```

Coverage gates deliberately protect critical contracts rather than a repository-wide percentage:

| Scope | Measured baseline | Initial gate |
| --- | ---: | ---: |
| `SecretMasker` | 75.0% lines | 70% lines |
| `BootUiPathNormalizer` | 100% lines / 100% branches | 100% / 100% |
| Engine safety package | 92.2% lines / 80.3% branches | 90% / 75% |
| Spring exposure/MCP policy | 100% lines / 75.0% branches | 80% / 60% |
| Quarkus exposure/MCP policy | 86.4% lines / 100% branches | 80% / 60% |
| Frontend path utility | 84.5% statements / 82.4% branches / 100% functions / 89.6% lines | 80% / 75% / 95% / 85% |
| Shared frontend state primitives | 97.2% statements / 88.2% branches / 100% functions / 100% lines | 95% / 85% / 95% / 95% |
| Shared accessible UI components | 94.5% statements / 93.2% branches / 92.9% functions / 96.8% lines | 90% / 85% / 85% / 90% |

The margins absorb harmless compiler/provider shifts while still rejecting meaningful regressions. DTO serialization is
reported in the aggregate and protected behaviorally by the shared Spring/Quarkus conformance suites; generated record
methods are not assigned a vanity percentage gate. CI publishes the human-readable reports, JaCoCo XML, Cobertura XML,
LCOV, and the aggregate job summary for comparison across runs.

The shared HTTP contract has one adapter-specific runner per platform. After
installing the reactor dependencies, run the affected conformance class:

```bash
# Spring MVC
./mvnw -B -ntp -pl bootui-spring-sample-app test -Dtest=SpringApiConformanceTest

# Spring WebFlux
./mvnw -B -ntp -pl bootui-spring-webflux-sample-app test -Dtest=WebFluxApiConformanceTest

# Quarkus 3
./mvnw -B -ntp -pl bootui-quarkus-integration-tests/base test -Dtest=BootUiQuarkusApiConformanceTest

# Quarkus 4 (JDK 21+)
./mvnw -B -ntp -pl bootui-quarkus-4-integration-tests/base test -Dtest=BootUiQuarkusApiConformanceTest
```

Real-peer security fixtures bind their test listeners to `0.0.0.0` and send source-bound requests through the same local
network interface, retaining the original Host header. Windows does not support a non-loopback source connecting to
`127.0.0.1`. These synthetic fixtures still assert the real-peer rejection and token policies; normal application
binding is unchanged.

The Quarkus base API profile supplies a test-only, plain H2 datasource: the shared activity-persistence
confirmation and keyed-finding dismissal/restore assertions execute against a real database and HTTP backend.
Other base profiles still have no datasource or optional extensions. SQL Trace and Flyway intentionally remain
unavailable there; their exact shared contract assertions run without assumptions in the existing capability fixtures:

```bash
./mvnw -B -ntp -pl bootui-quarkus-integration-tests/datasource,bootui-quarkus-integration-tests/flyway test \
  -Dtest=BootUiQuarkusSqlTraceCaptureTest,BootUiQuarkusFlywayCaptureTest
```

`sqlTraceInsightsAreBoundedAndDiscloseTheirCorrelationTiers` runs in the datasource fixture, including
nonempty attribution from a native HTTP SQL request with a sanitized route template and statement breakdown;
`unavailableActionTargetReturnsCanonicalNotFound` runs in the Flyway fixture. Together with the base runner these
cover the four capability-dependent assertions; the Spring DevTools restart assertion remains not applicable on Quarkus.
Use the same absolute isolated Maven repository for dependency installation and each command.

The correlation coverage scenario (`AbstractCorrelationCoverageTest`, [PLAN-v2.md](docs/PLAN-v2.md) §5.1) measures
how much request-thread work Live Activity nests under its request when identical requests are paced, sent
back-to-back, or sent simultaneously. It fails when a floor is missed, when a child is nested under a request that was
not running when it happened, when work on an executor the application did not wrap is nested under a request, or
when a request-thread profile reads as approximate. The Spring MVC and Quarkus runners also run with tracing off, and
the Spring MVC runners send Kafka messages to an in-JVM broker. Each runner writes its report and the raw feed to
`target/correlation-coverage/`:

```bash
./mvnw -B -ntp -pl bootui-spring-sample-app test -Dtest='SpringCorrelationCoverage*'
./mvnw -B -ntp -pl bootui-spring-webflux-sample-app test -Dtest=WebFluxCorrelationCoverageTest
./mvnw -B -ntp -pl bootui-quarkus-integration-tests/otel test -Dtest='BootUiQuarkusCorrelationCoverage*'
```

The engine, the Spring adapter, and the Quarkus adapter run every test under `CorrelationLeakGuard`, registered in
each module's `junit-platform.properties`. It fails a test that leaves a BootUI correlation scope open on its thread,
because that scope would leak into whichever test the thread runs next. Close every scope a test opens, for example
with try-with-resources.

The capture overhead benchmark (`CaptureOverheadBenchmarkTest`) compares the Spring MVC sample app's throughput and
latency with BootUI on and off; the runtime journal is on whenever BootUI is, so it does not isolate the journal's cost.
Timings depend on the machine, so it is opt-in and never a CI gate. It takes about three minutes and writes its report
to `target/capture-overhead/`:

```bash
./mvnw -B -ntp -pl bootui-spring-sample-app test -Dtest=CaptureOverheadBenchmarkTest -Dbootui.benchmark=true
```

The runtime journal overhead benchmark (`JournalOverheadBenchmarkIT`) measures the journal's own cost against
[PLAN-v2.md](docs/PLAN-v2.md) §2.2's 10 % target: the Spring sample's executable jar, BootUI on and no agent in both
configurations, with the journal on and with `bootui.runtime-journal.enabled=false`, on the same route and load as the
capture overhead benchmark. Like the agent overhead benchmark below, it runs the configurations in pairs whose order
alternates and reports each pair's throughput ratio, their median, and the median's 95 % interval, with p99 latency, to
`target/journal-overhead/spring-mvc-journal.md` and `.properties`. It only reports; `bootui.benchmark.passes` sets the
number of pairs (3 by default):

```bash
./mvnw -B -ntp -pl bootui-spring-sample-app verify -Dbootui.benchmark=true -Dit.test=JournalOverheadBenchmarkIT \
  -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
```

CI runs it with fifteen pairs as the runtime journal leg of `build.yml`'s `agent-overhead-extra-legs` matrix, on
overhead-related pushes, manual runs, and pull requests labelled `agent`; the `agent-overhead` job publishes the report
to its summary, and the leg never fails the build.

Executable-jar benchmarks enable Actuator health probes and wait for both the BootUI Java Agent API to answer with
HTTP 200 and `/actuator/health/readiness` to answer with HTTP 200 and a textual `status` of `UP`. The BootUI endpoint
alone can answer before `ApplicationRunner` seed work finishes. Readiness does not prove that arbitrary background
work or journal dispatch has finished: capture comparisons must also reconcile completed SQL/HTTP evidence with
the global admission counters before and after their request window. Readiness probes are application HTTP, not
BootUI self-traffic; keep their pre-window admissions visible rather than subtracting them or selecting only
successfully attributed SQL. Earlier measurements retain their original source and protocol qualifications; this
readiness correction does not rescore them or establish a throughput improvement.

The agent overhead benchmark (`AgentOverheadBenchmarkIT`) measures the BootUI agent's cumulative cost against
[PLAN-v2.md](docs/PLAN-v2.md) §8's budget: the Spring sample's executable jar, BootUI on in both configurations, without
the agent and with every default sensor claimed (`executors`, `inventory`, `code-paths`, `processes`, `network`,
`files`, `blocking`, `resources`), on the same route and load as
the capture overhead benchmark. It runs the configurations in pairs whose order alternates and reports each pair's
throughput ratio and their median to `target/agent-overhead/`. The budget is 10 %. `bootui.benchmark.passes` sets the
number of pairs (3 by default), `bootui.benchmark.agent.sensors` claims other sensors than the defaults (for example
`executors` alone, to measure one sensor's share or a new sensor's cost), and
`bootui.benchmark.agent.fail-above-percent` makes it fail when the median paired overhead exceeds that value; without it
the benchmark only reports. `bootui.benchmark.route=io` drives `/api/side-effects/benchmark-io` instead, the same search
plus one outbound connect to a stub server the benchmark runs and one file read per request, so the side-effect sensors
that hook connects and files are measured on a route that exercises them; `bootui.benchmark.route=threads` drives
`/api/thread-activity/benchmark`, the same search plus one thread started and joined and one executor created and shut
down per request, for the `thread-activity` sensor's A/B (the `resources` sensor's A/B uses the I/O route); `bootui.benchmark.agent.baseline-sensors`
runs the other arm with the agent and those sensors instead of without the agent, an A/B of the sensors it leaves out;
and `bootui.benchmark.report` names the report (`spring-mvc-agent` by default):

```bash
./mvnw -B -ntp -pl bootui-spring-sample-app verify -Dbootui.benchmark=true -Dit.test=AgentOverheadBenchmarkIT \
  -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
```

CI runs each measurement as its own leg of `build.yml`'s `agent-overhead-legs` matrix (or `agent-overhead-extra-legs`
for the measurements below that run only with the `agent` label), all at the same time on separate runners (each A/B
alternates its arms on one runner), then gathers their reports and runs the checks in the `agent-overhead` job. Each
archive carries its own leg directory so reports and Failsafe diagnostics keep their source even if only one leg
uploads. The summary still shows available reports, and a failed required leg still fails the job. CI
runs fifteen pairs on a four-processor runner, then on the I/O route with nine pairs: every default sensor against no
agent (`spring-mvc-agent-io`) on every overhead run, and, on overhead-related pushes, manual runs, and pull requests
labelled `agent` only, each default side-effect sensor's own share against the same agent without it: `network`
(`spring-mvc-network-ab`), `blocking` (`spring-mvc-blocking-ab`), `files` on the I/O route (`spring-mvc-files-ab`),
fifteen pairs each but `network`'s nine, and the opt-in `environment`'s against the default sensors, on a route adding
fifty `System.getProperty` reads per request (`spring-mvc-environment-ab`), fifteen pairs. The load generator
shares the processors with the sample and single pairs vary by more than ten points. That job records the report in its
summary; its median alarm warns above the 10 % budget and fails above 30 %: a clear regression, not noise. The first CI runs measured
a median of about 17 % (pairs from 9 to 22 %), above the budget, so a gate at the budget, or at twice it, would fail
on noise alone. Those initial measurements are historical; the budget enforcement added since then is described below.

The 30 % alarm is not the only gate. The extra legs also enforce budgets for sensors that ship on by default:
`AgentOverheadBenchmarkIT`'s `bootui.benchmark.agent.enforce-when-default` and `...gate=interval` enforce the
10 % cumulative budget and the 3 % increment for `files` when the lower bound of the median's 95 % interval exceeds
the budget. `resources` also enforces its 3 % increment budget on the median interval's lower bound, not on a noisy
median alone; its cumulative check remains report-only. Both the median and interval are printed.
Opt-in `environment`, `caught-exceptions`,
`thread-activity`, `thread-locals`, request-value matching and security-sinks JDK checks have dedicated A/B and cumulative
legs; their default-sensor enforcement activates only if the named sensor joins the defaults. A green alarm-only
opt-in leg is not proof that its 3 % or 10 % budget passed.

The journal capture budget benchmark (`JournalCaptureBudgetBenchmarkTest`) times the application thread's path into
the runtime journal, with one and eight producers, the stack walk that keeps a statement's application frames, and the
dispatcher's sustained rate, against [PLAN-v2.md](docs/PLAN-v2.md) §8's budgets. It is opt-in too, takes about a
minute, and writes its report to `target/capture-budgets/`:

```bash
./mvnw -B -ntp -pl bootui-engine test -Dtest=JournalCaptureBudgetBenchmarkTest -Dbootui.benchmark=true
```

The Spring sample's agent integration tests start the sample in a JVM of its own with the BootUI agent attached:
`SpringAgentScenarioIT` on the test class path, and `SpringAgentExecutableJarIT` on the repackaged executable jar, run
with `java -javaagent:... -jar`, whose classes and libraries load from `jar:nested:` URLs. The latter asserts the claim
arms with the default sensors, Code Inventory scans `BOOT-INF/classes` and maps `BOOT-INF/lib` to its artifacts, and
Code Paths times the seeded slow route. Both run at `verify` in the Java 17 build's `agent-integration-tests` job and
on the Java 21, 25, and 27 lanes of `jdk-compatibility.yml`:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-sample-app -am verify -Dit.test='SpringAgent*IT' \
  -Dfailsafe.failIfNoSpecifiedTests=false -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
```

The Architecture ThreadFactory exemption also has packaged-runtime regressions. The Spring check runs at
`verify`, after the executable jar is repackaged; it scans nested resources and Java 27 bytecode with an intentionally
older host ASM alongside ArchUnit's embedded reader, and verifies that the engine does not bundle another ASM copy.
The Quarkus check launches a standalone fast-jar scanner probe,
without enabling BootUI's production HTTP surface:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-sample-app -am verify \
  -Dit.test=ThreadFactoryExecutableJarIT
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-integration-tests/prod-shell-guard test \
  -Dtest=ThreadFactoryFastJarTest
```

Use absolute user-property paths (or `.mvn/maven.config` from `python3 .github/scripts/spring-sample.py maven-config`)
for forked Quarkus tests: their Surefire fork resolves Maven dependencies from the submodule's working directory, so a
relative `.m2` points at an empty repository.

ThreadFactory analysis deliberately uses `com.tngtech.archunit.thirdparty.org.objectweb.asm`, an internal package in
the existing ArchUnit dependency, rather than shipping another reader or depending on a host framework's ASM version.
When upgrading ArchUnit, verify this internal API with `NoDirectThreadInstantiationRuleTests`,
`ThreadFactoryLambdaAnalysisTests`, and `ThreadFactoryReviewTests`, then run both packaged-runtime checks above.
The Spring fixture's ASM 9.8 dependency must remain older than the reader so it continues to exercise isolation.

Architecture receiver refinement also uses an optional, structurally checked bridge to ArchUnit's actual importer
inputs. Its per-import frozen bytes preserve original source URIs; a later source read or ArchUnit's separately read
source MD5 is not equivalent provenance. When upgrading ArchUnit, run `ArchUnitBytecodeImportsTests`,
`ArchUnitClassImportsTests`, `ProxyReceiverEvidenceTests`, and `ArchitectureScannerTests`. An unavailable hook keeps the
public importer and legacy receiver heuristic; it must not invent precise results or new required-evidence gaps.

### Live MySQL validation

MySQL diagnostics require **real Oracle MySQL 8.4** evidence, not the existing MariaDB advisor tests or mocked JDBC
rows. The tested fixture image is `mysql:8.4.6`. Spring uses Connector/J 9.7.0 with HikariCP 7.0.2; Quarkus uses
Connector/J 9.7.0 with Agroal 3.2.1.
MariaDB reached through MySQL Connector/J has no automated live coverage by design: the panel labels it unsupported, and
it was checked manually on MariaDB 11.4 and 11.8. When a change touches collector SQL or session guards, recheck MariaDB
manually against a disposable `mariadb` container started with `--performance-schema=ON`.
Docker (or a Testcontainers-compatible runtime) must be available. Use Java 17 for the delivery baseline:
JDK 28+ silently skips Quarkus augmentation.

From the repository root, install the current reactor dependencies into one worktree-local repository before running
the Spring live suites and Quarkus `mysql-live` profile:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" -Pcoverage clean install
```

Then run the live collectors and opt-in Quarkus HTTP fixture:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-boot-starter test -Dtest='MySql*LiveTests'

./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-integration-tests/datasource \
  -Pmysql-live test -Dtest=BootUiQuarkusMySqlLiveTest
```

The Spring wildcard deliberately includes the full real-server suite set, not only execution/permissions smoke tests:

| Suites | Evidence |
| --- | --- |
| `MySqlExecutionLiveTests`, `MySqlPermissionsLiveTests` | Transaction/timeout/cleanup safety and restricted-account/active-role behavior. |
| `MySqlCollectorsLiveTests`, `MySqlPerformanceSchemaOffLiveTests` | All eight collectors and independently readable evidence with Performance Schema disabled. |
| `MySqlDigestOverflowLiveTests`, `MySqlReplicationLiveTests` | Real digest-capacity overflow, running/stopped/errored channels, and channel visibility with Performance Schema disabled. |
| `MySqlInstrumentationLiveTests`, `MySqlIdentifierCaseLiveTests` | Global/handler/object collection and timing, denied configuration, real metadata waits, and server-side identifier case normalization. |
| `MySqlHttpLiveTests` | Four MVC/WebFlux × default/custom-mount live HTTP cases. |

Do not infer minimum grants from the status-fallback fixture: MySQL 8.4.6 lets its restricted account read
`performance_schema.global_status` without an explicit table grant. The fallback test deliberately injects a
test-only join to denied `setup_actors` to produce a real permission error before the permitted, fixed-name SHOW.
It proves fallback handling and the network guard, not that ordinary status reads require that extra grant.

The `mysql-live` profile isolates optional MySQL dependencies and sources under `src/mysql-live/java`; the normal
datasource module stays H2-based and Docker-free. Docker is mandatory for this opt-in fixture.
`MySqlHttpLiveTests` supplies the Spring MVC/WebFlux live HTTP coverage. All three stacks need MySQL-available
REST/MCP/CLI contracts. Existing availability-driven H2/no-datasource conformance can pass while never
reading MySQL. Mocked browser responses prove interaction and rendering, not SQL, privileges, or adapter wiring.

Live HTTP fixtures must explicitly call `MySqlReportContract.verify(BootUiHttpProbe, origin, apiPath)` from
`bootui-conformance`, starting with a fresh service in `NOT_READ` and `bootui.mcp.enabled=ON`. The helper covers the
available manifest, REST collection/cache, CLI/MCP cached equality and action publication, and cross-site rejection;
`assertRead(JsonNode)` checks a collected report. Generic REST/MCP/CLI baseline runners do not invoke this positive
helper automatically.

Required live evidence includes all eight collectors with restricted accounts and active roles; Performance Schema,
digests, or timing disabled; denied tables and optional `PROCESS`; named/mixed datasources; no default schema;
blocking/metadata waits; basic running/stopped/errored replication; row-cap edges; timeout/cancellation;
manual-commit refusal; and pooled state restoration or safe discard. A driver/pool cleanup failure is not a reason
to weaken safety assertions.

Inspect Surefire XML totals: required suites must exist, execute tests, and contain no skipped required scenarios.
CI uses `.github/scripts/check-mysql-live-tests.py` for its expected-suite/no-skip gate. Keep its required suite list
aligned with every Spring suite above and `BootUiQuarkusMySqlLiveTest`; execution, permissions, and HTTP smoke tests
alone do not prove the collector, disabled-instrumentation, overflow, or replication requirements.
Record the actual pinned MySQL patch image, Connector/J and pool versions. A green build with all container tests
skipped is not MySQL validation. Complete all four browser suites and `npm install && npm run docs:build` as part of
the integrated change; capture the feature screenshot only after the final runtime/fixture contract agrees.
See the [MySQL feature contract](docs/features/database.md#mysql).

### Panache execution capture

`BootUiQuarkusSqlTraceOrmCaptureTest` runs on H2 by default. To repeat it on PostgreSQL, set
`QUARKUS_DATASOURCE_JDBC_URL`, `QUARKUS_DATASOURCE_USERNAME` and `QUARKUS_DATASOURCE_PASSWORD` for a
**disposable database** (the fixture drops and creates tables). After installing both extensions on Java 21 or newer:

```bash
./mvnw -B -ntp -pl bootui-quarkus-integration-tests/hibernate,bootui-quarkus-4-integration-tests/hibernate \
  -Ppanache-postgresql test -Dtest=BootUiQuarkusSqlTraceOrmCaptureTest -Dcacheteria.tests=false
```

### Live PostgreSQL and Oracle Hibernate advisor validation

HIB-MAP-024 (`@Lob` on PostgreSQL) and HIB-CONFIG-020 (Oracle JDBC fetch size) depend on the real `SessionFactory`
dialect, so H2 is not a substitute. The Quarkus 4 `hibernate-live` fixture runs Docker-free on H2 by default; its opt-in
profiles rerun the same model against disposable `postgres:18-alpine` and `gvenzl/oracle-free:23-slim-faststart`
containers. Docker is mandatory, and an unavailable daemon fails rather than skips. Use Java 21 or newer, install
`bootui-quarkus-4` into the same local repository first, then run:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-4-integration-tests/hibernate-live \
  -Ppostgresql-live test -Dtest=BootUiQuarkusPostgreSqlLiveTest

./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-4-integration-tests/hibernate-live -Poracle-live test \
  -Dtest='BootUiQuarkusOracleLiveTest,BootUiQuarkusOracleFetchSizeLiveTest,BootUiQuarkusOracleDriverDefaultFetchSizeLiveTest'
```

`-Dbootui.postgresql.image` and `-Dbootui.oracle.image` select another image. CI gates both runs with
`.github/scripts/check-mysql-live-tests.py`; keep its required suite lists aligned with these classes.

### Panel metadata workflow

Backend panel metadata (`id`, manifest title/order, action capability, and guarded
API prefixes) is centrally tracked in
`bootui-engine/src/main/java/io/github/jdubois/bootui/engine/panel/BootUiPanels.java`.
The Vue route list remains the independent source of truth for sidebar titles,
groups, and navigation order.

When adding or renaming a panel, update `BootUiPanels`, `routes.js`, the conformance
manifests, and the directly related docs. When moving a sidebar entry, update
`routes.js` and the docs without reordering the backend manifest. CI validates
that the backend catalog, UI routes, conformance manifests, and
`docs/features/` stay aligned.

Run the browser end-to-end suite for every affected adapter when you change the
UI, browser-facing API responses, or sample-app behavior:

```bash
# Spring MVC and WebFlux share one Playwright project
(cd bootui-spring-sample-app/e2e && npm ci && npx playwright install chromium)
(cd bootui-spring-sample-app/e2e && npm test)
(cd bootui-spring-sample-app/e2e && npm run test:webflux)
# Plain Java uses the same Playwright installation but runs a separate JVM without Spring.
./mvnw -B -ntp -pl bootui-standalone -am -DskipTests install
./mvnw -B -ntp -pl bootui-standalone dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
(cd bootui-spring-sample-app/e2e && npm run test:standalone)
# The whole MVC suite with the BootUI agent attached, after ./mvnw install -pl bootui-spring-sample-app -am
(cd bootui-spring-sample-app/e2e && npm run test:agent)
# The agent's evidence specs beside the OpenTelemetry Java agent (both orders) and JaCoCo's agent
(cd bootui-spring-sample-app/e2e && npm run test:agent:opentelemetry-first)
(cd bootui-spring-sample-app/e2e && npm run test:agent:opentelemetry-last)
(cd bootui-spring-sample-app/e2e && npm run test:agent:jacoco)
# The whole WebFlux suite with the BootUI agent attached
(cd bootui-spring-sample-app/e2e && npm run test:webflux:agent)

# Quarkus 3 (requires JDK 17 to 27 and Docker/Podman for Dev Services)
(cd bootui-quarkus-sample-app/e2e && npm ci && npx playwright install chromium)
(cd bootui-quarkus-sample-app/e2e && npm test)
# The whole Quarkus suite with the BootUI agent attached, after ./mvnw install -pl bootui-agent -am
(cd bootui-quarkus-sample-app/e2e && npm run test:agent)

# Quarkus 4 uses the same workspace and scenarios (JDK 21 to 27)
(cd bootui-quarkus-sample-app/e2e && BOOTUI_QUARKUS_GENERATION=4 npm test)
(cd bootui-quarkus-sample-app/e2e && BOOTUI_QUARKUS_GENERATION=4 npm run test:agent)
```

`BOOTUI_QUARKUS_GENERATION` accepts only `3` or `4`, defaults to `3`, and selects the matching sample module.
Install that sample and the agent before its agent suite. Neither JVM browser suite proves native support.
`npm run test:fixtures` in the same e2e workspace checks both generations' deterministic OSV startup/readiness
without starting Maven, a browser, or Dev Services.
The `quarkus-4-native` jobs compile and run the opt-in local native console with JDBC and Hibernate fixtures through
`.github/scripts/quarkus-4-native-acceptance.py`: on Linux x86-64 in the Build workflow, and on Linux ARM64 and macOS
ARM64 (JDBC only) in the daily Cross-platform workflow, which maintainers also run manually on the release commit. To
reproduce a job, install `bootui-quarkus-4-deployment,bootui-cli,bootui-conformance` with `-am -DskipTests` into an
isolated repository, set `JAVA_HOME` to the checksum-pinned GraalVM from `.github/scripts/setup-quarkus-4-graalvm.sh`,
and pass the host's `--target`, a `--fixture`, the same absolute `--maven-repo`, and an `--output` directory. The
clean 4.0.1 Dev UI telemetry/BootUI coexistence matrix passed in real Chromium without CSP bypass or server-policy
changes; it is not native evidence. See [Quarkus support](docs/QUARKUS-SUPPORT.md#local-native-console).

Playwright starts the relevant sample app automatically and reuses an existing
server on port `8080` (Spring MVC), `8081` (Spring WebFlux), or `8082`
(Quarkus).

After the frontend dependencies and Spring Playwright Chromium are installed, run the manual Vite proxy contract with
`(cd bootui-spring-sample-app/e2e && npm run test:proxy)`. It uses real Chromium and the repository's Vite configuration
against an ephemeral local backend; this manual gate is not part of the default browser suite.

The agent suites start their sample with `-javaagent:` and the jar `./mvnw install` built in `bootui-agent/target`, or
`BOOTUI_AGENT_JAR`, and set the `agentAttached` fixture option, so the Java Agent, Code Inventory, and Code Paths specs
assert the armed claim and the recorded run instead of the not-attached state. The Quarkus agent suite passes the jar to
`quarkus:dev` as `-Djvm.args`. To run one beside another sample, set `SERVER_PORT` with `BOOTUI_AGENT_SAMPLE_PORT`
(Spring MVC), `BOOTUI_WEBFLUX_AGENT_PORT` (WebFlux), or `BOOTUI_SAMPLE_PORT` with `BOOTUI_OSV_FIXTURE_PORT` (Quarkus).
The companion suites attach the OpenTelemetry Java agent or JaCoCo's agent beside BootUI's, from the jars the sample's
build copies from Maven Central to `bootui-spring-sample-app/target/agent-companions` (versions pinned in the root POM);
set `BOOTUI_JACOCO_PORT` to move JaCoCo's TCP server off port `6300`.
CI runs each as its own leg of `build.yml`'s `spring-e2e` and `quarkus-e2e` jobs, on Java 17, and the whole MVC agent
suite again on Java 21 and 25 in `jdk-compatibility.yml`'s `agent-e2e` job. These agent legs, the
`agent-overhead` job, and the Java 21, 25, and 27 lanes run on every push to `main` and `v2`, every pull request into
`main`, and nightly. A pull request into `v2` runs them only when it changes an agent-related path, listed in
`.github/scripts/agent-changes.sh`, or carries the `agent` label; add the label to run them on any other change.

## Formatting

Use Spotless for Java and repository whitespace checks:

```bash
./mvnw spotless:apply
./mvnw spotless:check
```

Use Prettier for the Vue app and Playwright tests:

```bash
(cd bootui-ui/src/main/frontend && npm run format)
(cd bootui-spring-sample-app/e2e && npm run format)
(cd bootui-quarkus-sample-app/e2e && npm run format)
```

Before pushing, run the matching checks:

```bash
./mvnw -B -ntp spotless:check
(cd bootui-ui/src/main/frontend && npm run format:check)
(cd bootui-spring-sample-app/e2e && npm run format:check)
(cd bootui-quarkus-sample-app/e2e && npm run format:check)
```

## GitHub Actions dependencies

Remote GitHub Actions default to a full 40-character commit SHA with an inline release comment:

```yaml
uses: dorny/test-reporter@a43b3a5f7366b97d083190328d2c652e1a8b6aa2 # v3.0.0
```

The following explicitly trusted actions may instead use a mutable major-version tag:

- GitHub: `actions/checkout`, `actions/configure-pages`, `actions/deploy-pages`, `actions/download-artifact`,
  `actions/setup-java`, `actions/setup-node`, `actions/upload-artifact`, `actions/upload-pages-artifact`, and
  `github/codeql-action`
- Docker: `docker/build-push-action`, `docker/login-action`, `docker/metadata-action`, and
  `docker/setup-buildx-action`

New remote actions remain SHA-pinned unless this allowlist is deliberately extended. Local actions continue to use
relative paths. Dependabot checks action references weekly: major tags receive compatible updates automatically,
Dependabot proposes new major tags, and SHA-pinned actions receive pull requests for newer release SHAs.

Trusted actions may also remain SHA-pinned, as in generated GitHub Agentic Workflow lock files. Every SHA pin requires
a release comment beginning with a version; explanatory text such as `# v9.0.0 (source v9)` is allowed. Generated
`.lock.yml` workflows are checked by the same policy and should be regenerated with `gh aw compile`, not edited manually.

Run the policy check and its regression suite locally with:

```bash
bash .github/scripts/check-action-references.sh
python3 -B -m unittest discover -s .github/scripts -p 'test_action_references.py'
```

PRs that touch the Windows CLI installer or its tests run a focused Windows job, separate from the scheduled
cross-platform build. To reproduce it on NTFS with Python 3 and JDK 17 on `PATH` and `JAVA_HOME` set, run:

```powershell
python -B -m unittest discover -s .github/scripts -p test_release_installers.py -k PowerShellInstallerTests -v
```

The fixture uses Windows PowerShell 5.1 and exercises rollback with sharing locks, then invokes the generated
launcher through `cmd.exe` with a JAR built locally for the test. It does not download a CLI release or run Maven.

## Run the sample app

Install the selected adapter's upstream modules first (`./mvnw -B -ntp -pl bootui-spring-boot-starter -am -DskipTests install`
or `./mvnw -B -ntp -pl bootui-quarkus-deployment -am -DskipTests install`), then
run its sample without `-am`:

| Adapter | Command | Console |
| ------- | ------- | ------- |
| Spring MVC | `./mvnw -pl bootui-spring-sample-app spring-boot:run` | <http://localhost:8080/bootui> |
| Spring WebFlux | `./mvnw -pl bootui-spring-webflux-sample-app spring-boot:run` | <http://localhost:8081/bootui> |
| Quarkus | `./mvnw -pl bootui-quarkus-sample-app quarkus:dev` | <http://localhost:8082/bootui> |

The Quarkus sample requires JDK 17 to 27 for augmentation and uses Dev
Services, so Docker or Podman must be available.

Each sample also has launchers that build its upstream dependencies into the worktree `.m2` against the shared
`~/.m2/bootui-tail` cache, then run it: `run-local.sh`, `run-local-agent.sh` (with the BootUI
Java agent and its default sensors) and `run-local-all.sh` (with every sensor),
for example `./bootui-spring-webflux-sample-app/run-local-agent.sh`. The Spring
MVC sample has more; see its README.

**Unreleased change:** compared with the latest release, the Spring MVC launchers skip unchanged preparation and all
worktree launchers share third-party Maven releases through `~/.m2/bootui-tail` instead of cloning `~/.m2/repository`
per worktree. In GitHub Copilot App, **Dev server (Spring + live UI)** starts Spring and Vite together; UI edits
hot-reload and Java edits compile on the next launch. See the [sample's launcher instructions](bootui-spring-sample-app/README.md#github-copilot-app)
for tail seeding, bundled mode, and force rebuild.

## Front-end development

The Vue source lives in `bootui-ui/src/main/frontend`. For a fast inner loop:

```bash
cd bootui-ui/src/main/frontend
npm install
npm run dev
```

This starts Vite with hot-module reload on a separate port and proxies
`/bootui/api/*` to a locally running sample app. Open the **Vite** URL
(<http://localhost:5173/bootui/>) to see your edits live — the Maven-served
console at <http://localhost:8080/bootui> serves the pre-built bundle baked into
the JAR and does **not** hot-reload source changes. If the sample app runs on a
non-default port, point the proxy at it with `BOOTUI_API_PROXY_TARGET`. Use
`npm run test:watch` for Vitest watch mode while iterating. When you are done,
run `./mvnw install -pl bootui-ui` once to re-bundle the assets into the JAR.

To develop against custom BootUI mounts, set `BOOTUI_DEV_PATH` for the Vite shell base and, when the API path is not
`<BOOTUI_DEV_PATH>/api`, set `BOOTUI_DEV_API_PATH` independently. When the host application has a non-root context,
also set `BOOTUI_DEV_APPLICATION_PATH` so the **Application homepage** link targets that application root:

```bash
BOOTUI_DEV_PATH=/host/dev-console \
  BOOTUI_DEV_API_PATH=/host/internal/bootui-api \
  BOOTUI_DEV_APPLICATION_PATH=/host \
  BOOTUI_API_PROXY_TARGET=http://localhost:8083 \
  npm run dev
```

Then open <http://localhost:5173/host/dev-console/>. These values affect only Vite development; the packaged build uses
relative asset URLs and receives the actual UI/API paths from the backend at runtime.

### Bootstrap Icons subsetting

To keep the packaged JAR small, the build does not ship the full Bootstrap Icons
pack. A Vite plugin (`scripts/generate-icon-subset.mjs`) scans the front-end
sources for the `bi-*` classes that are actually used and emits a subset font plus
a trimmed stylesheet into `src/generated/` (git-ignored), which `main.js` imports.
This runs automatically on build, dev-server start, and Vitest, so using a new
icon needs no extra steps — just reference its `bi-*` class. If you add an icon
while `npm run dev` is already running, restart the dev server so the subset is
regenerated.

## Documentation website

Build the VuePress site from the repository root with `npm ci && npm run docs:build`.
Run its desktop and mobile browser checks with:

```bash
cd bootui-spring-sample-app/e2e
npm ci
npx playwright install chromium
npm test -- --config=playwright.docs.config.js
```

Heading links navigate only when explicitly followed. Keep the theme's `activeHeaderLinks` plugin disabled:
its passive hash updates trigger VuePress scroll restoration and can cause heading-to-heading scrolling loops.
The sidebar marks the section in view without changing the URL. The browser checks run in CI and cover stable
reading positions, closely spaced headings, section highlighting, explicit links, and history navigation.

## Publishing

### CI documentation and examples

The runnable CI recipes live in `examples/ci/`. Documentation embeds these sources through
`<!-- bootui-ci:source:PATH:start -->` / `<!-- bootui-ci:source:PATH:end -->` regions; edit the source template rather
than its generated Markdown copy. After changes, run:

```bash
python3 -B .github/scripts/ci-examples.py render
python3 -B .github/scripts/ci-examples.py check
python3 -B -m unittest discover -s .github/scripts -p 'test_ci_examples*.py'
npm run docs:build
```

`docs/ci/release.json` records release-ready CI metadata. Before the first CI-capable release, it must mark support
unavailable. Its `available` flag or a release commit alone does not prove that artifacts are published.
Do not change metadata merely to make examples installable against an older CLI. Release preparation pins the committed
source's Action, synchronizes
the release record and generated examples, and then signs the release; tagged and recovery paths verify without
rewriting them. The docs build generates the ignored starter-kit ZIP only for release-ready metadata, and the
publication workflow separately checks exact release availability, including the CLI signature, before deploying it.
The GitHub Actions entry point is `action.yml`; implementation scripts stay in `.github/actions/bootui/`.
The same command builds the root `gitlab-ci.yml` from `examples/ci/gitlab-include.yml.template` (inputs) and
`examples/ci/snippets/gitlab-job.yml.template` (shared job). The include pins the SHA-256 of each helper it downloads:
`docs/.vuepress/public/install.sh` plus `ci_support.py`, `bootui-policy.json` and `run-app.py` from `examples/ci/`.
Until the first GitLab release, the preview pins a helper commit, then the generated include's commit and digest.
When refreshing it, verify both raw snapshots before changing `GITLAB_PREVIEW_*` in `ci-examples.py`.
Release preparation switches to the signed tag and records its include digest in `docs/ci/release.json`.
Generated workflows use `jdubois/boot-ui@vX.Y.Z` for the signed release and `@vUNRELEASED` before publication.
Updating BootUI's guide does not update workflows already copied by users.
The example templates pin third-party Actions to reviewed commit SHAs; their major versions are checked against the
baseline workflow. Update those pins deliberately when the baseline changes.

### Maven Central

Maven Central publication uses the `release` Maven profile, which attaches source JARs
and an empty placeholder Javadoc JAR (Maven Central requires the file but not its
content) and signs artifacts with GPG. The **Release** workflow installs the
publication reactor with that profile, assembles the Central bundle from the
installed, signed files with `.github/scripts/assemble_central_bundle.py`, and
uploads it through the Central Portal Publisher API with
`.github/scripts/publish_central_bundle.py`, which reads the Portal user token from
`MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD`:

```bash
./mvnw -B -ntp -Prelease clean install -pl <publication reactor> -am
python3 .github/scripts/assemble_central_bundle.py ~/.m2/repository VERSION target/central-bundle.zip
unzip -q target/central-bundle.zip -d target/central-bundle
python3 .github/scripts/check-central-bundle.py target/central-bundle VERSION
RELEASE_KEY_FINGERPRINT=7B7C0BD038603E5A9F1476D0498BA5AC9BABBAF9 \
  bash .github/scripts/verify-release-signatures.sh bundle target/central-bundle
python3 .github/scripts/publish_central_bundle.py target/central-bundle.zip bootui-VERSION true
```

The [distribution](docs/REPOSITORY.md#published-artifacts) now includes `bootui-standalone`. Keep historical
manifests tied to the artifacts that shipped. `bootui-agent-bridge`
(shaded into `bootui-agent`) and all three parent POMs, which the reactor installs, never
reach Central; `check-central-bundle.py` refuses any other coordinate or file and
any POM that is not flattened. Every signature must verify and be by the pinned
release key before the upload; the workflow also checks the build's signatures before
the tag.

The bundle check's temporary budget requires the published files to total **less than 20 MB (20,000,000 bytes)**,
including checksums and signatures, regardless of the upload ZIP's compressed size. Unsigned candidates reserve
4 KiB per missing signature before tagging; the signed bundle is checked against its actual size before upload.
This is a per-release budget, not a guarantee of monthly capacity:
[Central tracks organization-wide size, file and release counts](https://central.sonatype.org/publish/maven-central-publishing-limits/),
across namespaces, and its published percentile data is not an entitlement. Check the organization's current
thresholds and usage in the [Usage Center](https://central.sonatype.com/publishing/usage) before each release,
including other projects' usage and urgent fixes.
The CLI's command-line classes, tool manifest, and offline docs ship only in its runnable `all` JAR, not in
the thin client or sources JAR.

The agent shades its bootstrap bridge at the JAR root and stores its own implementation plus relocated ASM
(`org.ow2.asm:asm` and `asm-commons`) flat under `inst/**.classdata`. No temporary files or extra runtime dependencies
are introduced, and the existing packaged-agent integration tests cover sensors, coexistence, and reloads.
Repacking always precedes signing.

Normal version preparation stages the exact unsigned candidate bundle and runs the consumer smoke tests before the
release commit and tag. A tag-entry or `skip_build` run that did not pass that smoke stages and tests from the immutable
tagged checkout before uploading instead; successful pre-tag smoke is not rerun after tagging. After publication,
the consumers resolve the release's exact distribution coordinates from Maven Central. `resume_after_publish` skips staging/upload and
continues with availability, published-consumer smoke and eligible tag-pinned documentation deployment.

Complete candidate/release builds use **JDK 25**, preserving Java 17 class files for existing modules and Java 21
for Quarkus 4. Consumer execution is a separate gate: set `SMOKE_JAVA17_HOME` to an actual JDK 17 for legacy
Spring/Quarkus/CLI/agent and plain Java smoke, and `SMOKE_JAVA21_HOME` to JDK 21 for Quarkus 4 smoke when invoking
`.github/scripts/consumer-smoke-tests.sh <version> [staged-repository-directory]`. Compiling with `--release 17`
on JDK 25 alone does not prove Java 17 execution.

It does not run `deploy` through the Sonatype Central Publishing plugin: under
Maven 3.10 that plugin stages resolver bookkeeping (`maven-metadata-local.xml`) in
directories without a POM, and Central rejects the bundle. The sample app is not
published. Uploads are published automatically by default; pass `false` as the last
argument (the workflow's `auto_publish` input) to stop at validation for a manual
publish in the Central Portal.

To prepare and publish a release, run the **Release** GitHub Actions workflow
from `main`, or from an older major's maintenance branch such as `1.x` (no other
branch is accepted, and a tag is published only when its commit is on one of
them), and enter the target version
without the leading `v`. Versions advance within a major version, so an older major
can still receive patches after a newer major ships. The target must be exactly the
next patch or minor after the latest stable tag of its own major, or `MAJOR.0.0`
directly above the highest existing major, and its major must match the source
branch's project version (or be one above it when opening a new major). For example,
with only `v1.13.1` tagged, the workflow accepts `1.13.2`, `1.14.0`, or `2.0.0`. With
`v1.20.0` and `v2.0.0` tagged, a branch on 1.x accepts `1.20.1` or `1.21.0`, a branch
on 2.x accepts `2.0.1`, `2.1.0`, or `3.0.0`, and `1.19.5` or a second `2.0.0` is
rejected. `.github/scripts/release-version-policy.sh` holds this rule.

Every branch also declares its release line, the major its contents belong to, in
`.github/release-line`, and the workflow releases only versions of that line. `main`
declares `2` and releases only 2.x versions; the `1.x` maintenance branch declares `1`
and releases only 1.x patches. When the `v2` branch prepared 2.0.0, it declared `2`
while still carrying a 1.x project version; it was merged into `main`, which released
2.0.0 on 2026-10-12. A branch preparing the next major declares that major from its
first commit. The documentation site and the Docker Hub
sample images build from a branch rather than a tag, so they follow the same line:
`.github/scripts/release-line-gate.sh` lets `pages.yml` and `docker-publish.yml`
publish only when the branch's line has a release on Maven Central and no newer
major does. [Releasing 2.0](docs/V2-RELEASE.md) is the historical runbook for the `v2`
merge, its rehearsal, and the `1.x` maintenance branch.

The workflow updates all Maven module versions and refreshes the documentation
dependency examples in the working tree, including the workshop's matched sample tag, CLI installers,
Maven dependency, and Java agent paths in `docs/workshop/` and `workshop/`. It checks those pins again
from the immutable tagged checkout before publication. Keep the explicit workshop pin: independently
installing the latest CLI could otherwise mix releases during an event.
After a release, run `bootui-sync` (`.github/agents/bootui-sync.agent.md`) to regenerate workshop illustrations from
its tagged frontend, update the overview's immutable provenance commit, visually inspect the results, and bump
`.github/scripts/published-cli-smoke.sh` to the newly published CLI version; version synchronization does not rewrite
image pixels.
The workflow optionally verifies with the `release` Maven profile. Before any
Maven Central upload, it commits those exact contents, creates a GPG-signed
annotated version tag, and atomically pushes the source branch plus tag. If the
source branch advanced during preparation, the workflow aborts; it never rebases
released contents. The selected branch must allow
`github-actions[bot]` to push the release commit and tag.

For changes to [MCP tools or configuration](docs/AI-AGENTS.md#mcp-tool-and-configuration-compatibility), check
compatibility in the PR and again before cutting release notes. Compare with the latest published tag on the
affected release line, or the previous line's last release when opening a new major. Parity across today's
adapters does not check upgrades.

- Compare names, stacks, action flags and schemas in the tool catalog and `bootui-cli/src/main/resources/bootui-tools.json`.
  Check `tools/list` for approval hints and defaults. Exercise old calls with omitted and explicit arguments.
  Check older CLI and CI consumers: some require an exact schema identifier even when a new argument is optional.
- Compare representative `structuredContent` and refusals using safe fixtures. Check `docs/PROPERTIES.md` against
  Spring MVC, WebFlux and Quarkus bindings, including effective defaults and existing restrictive settings.
- Record deprecations in `CHANGELOG.md` under `[Unreleased]` / `Deprecated` and in the affected reference. Before
  a breaking change, verify the earlier published notice or document the urgent safety exception. Keep migration
  links when shortening release notes and give a later `Removed` entry a distinct bold lead.

Before cutting the release notes, run the `bootui-sync` custom agent (`.github/agents/bootui-sync.agent.md`) against the
release branch and merge any documentation, specification, property, advisor-catalog, bundled `bootui docs`,
skill/plugin, or feature-screenshot fixes first — bundled CLI docs, plugin files, and tag-deployed Pages docs cannot be
amended once the release tag is signed. Then cut `CHANGELOG.md`'s `[Unreleased]` heading to
`## [VERSION] - YYYY-MM-DD`, complete the notes, and land them on the source branch
as their own commit. Keep the notes short: a one- or two-sentence summary, then
one- or two-line bullets for the main changes, with related small items merged
and details left to the linked docs and pull requests. Use the intended release date and recheck it if publication
is delayed. In the same commit, remove the documentation's **Unreleased**, **Unreleased change**, and
**Release status** markers for the changes this release ships (list them with
`python3 .github/scripts/docs-release-markers.py report`), keeping only those for work that remains unreleased, and
rewrite each removed **Unreleased change** note as the current behavior. Markers compare with "the latest release"
rather than naming a version, so the ones that remain stay correct; CI's `docs-release-markers.py check` rejects a
marker that names a BootUI version. Do not edit `> **Next release:**` blocks: the
workflow rewrites them. The exact source SHA must be green on `build.yml`, and on a manual `cross-platform.yml` run,
which carries the ARM64 Quarkus 4 native acceptance; avoid merging other
changes during the release run. For preparation-only work, stop before dispatch:
leave Maven/npm versions and install coordinates for the workflow, and do not
create a tag or publish locally. The workflow checks release integrity, including
the non-distribution artifact exclusions, before importing signing credentials.

The workflow then resolves the remote tag to its peeled commit SHA, checks out that
SHA in detached state, rechecks the Maven/npm/tag identity, and publishes exactly
that checkout. After auto-publication it polls every published coordinate, runs the
Spring MVC, Spring WebFlux, and both Quarkus generations' consumer smoke tests and the Java agent smoke
test (a consumer resolves `bootui-agent` with no dependency, and a JVM started with it
as its `-javaagent` reports it dormant), and dispatches the
Pages workflow at the immutable tag rather than at a branch that may have advanced.
The documentation site follows the newest major only: the workflow redeploys it when
the release's major is at least the highest major among the stable tags on origin,
and skips the redeploy, with a notice, for a patch to an older major.

The same workflow (`.github/workflows/release.yml`) also runs on manually pushed
`v*` tags, or manually with an empty version when the selected ref is already
tagged with the Maven project version. Publication entry points require a signed
annotated tag whose version matches the Maven project. Configure these repository
or environment secrets before running it:

| Secret                   | Value                                            |
| ------------------------ | ------------------------------------------------ |
| `MAVEN_CENTRAL_USERNAME` | Sonatype Central Portal user token username      |
| `MAVEN_CENTRAL_PASSWORD` | Sonatype Central Portal user token password      |
| `GPG_PRIVATE_KEY`        | ASCII-armored private key used to sign artifacts |
| `MAVEN_GPG_PASSPHRASE`   | Passphrase for the GPG private key               |

Manual runs publish automatically by default; disable `auto_publish` when you
want to review and publish the deployment in the Central Portal. The release commit
and signed tag are already pushed before that upload. After publishing the staged
deployment in the Portal, rerun **Release** at the existing tag with an empty
version, `auto_publish` enabled, and `resume_after_publish` enabled. This skips a
duplicate Maven deploy and performs availability polling, consumer smoke tests, and
tag-pinned documentation deployment for a newest-major release.

Never move or recreate a release tag after a failure. If deployment failed before
Central accepted an upload, rerun the workflow at the existing tag. If Central
created a failed deployment, drop that deployment in the Portal before rerunning
the same tagged SHA; Central does not accept a duplicate GAV while the failed
deployment remains. If upload or publication succeeded but a later poll, smoke
test, or documentation step failed, rerun at the existing tag with
`resume_after_publish` enabled so the workflow does not upload the coordinates
again.

CI pins these ordering and immutability rules. Run the focused policy check locally
with:

```bash
bash .github/scripts/check-release-integrity.sh
python3 -B -m unittest discover -s .github/scripts -p 'test_release_*.py'
```

The second command tests the per-major version, release-line, and newest-major
documentation rules, the release-line gate against a local stand-in for Maven
Central, and the integrity guard itself, which also pins the gates in `pages.yml`
and `docker-publish.yml`.

## Submitting a change

1. Open or claim an issue describing the change before you write code.
2. Create a topic branch off `main`. Branch names should start with your
   GitHub username (e.g. `jdubois/improve-config-ui`).
3. Keep PRs small and focused. Update `docs/` whenever public behaviour
   changes.
4. Run `./mvnw -B -ntp clean install` before pushing.
5. Run the affected Spring MVC, Spring WebFlux, and/or Quarkus conformance and
   Playwright commands when you change the UI, browser-facing API responses, or
   sample-app behavior.
6. Use the pull request template — it links to the verifications we expect.

### Keeping a PR reviewable

"Small and focused" is about how much *judgement* a reviewer has to apply, not
about the raw diff size. A few habits keep that cost down:

- **One decision per PR.** A change that alters a scoring or availability policy,
  reshapes a JSON contract, and restyles the UI asks the reviewer to hold three
  unrelated arguments at once. Land the policy change first, then build the UI on
  top of the contract it settled.
- **Separate mechanical churn from behaviour.** `spotless:apply` reflows, import
  reordering, and large renames should be their own commit, ideally their own PR.
  Mixed into a behaviour change they hide the handful of lines that actually
  matter, and `git log -p` stops being useful later.
- **Land the wide, repetitive part on its own.** When a change forces the same
  edit across many rules, panels, or adapters, split it: one commit introduces the
  mechanism with tests, a second applies it everywhere. The second commit is then
  safe to skim.
- **Prefer a guard test over a convention.** If a change makes it possible to
  break something silently — a rule that forgets to record evidence, a panel that
  forgets to publish availability — add the test that fails instead of writing the
  rule down and hoping. See `HibernateRuleCatalogueTests` for the pattern.
- **Say what you rejected.** A short note in the PR description about the
  alternatives you discarded saves the reviewer from re-deriving them.

## Reporting bugs and security issues

- **Bugs**: open an issue using the _Bug report_ template.
- **Security vulnerabilities**: do **not** open a public issue. Use GitHub's
  private security advisory flow: see [SECURITY.md](SECURITY.md).

## License

By contributing you agree that your contributions are licensed under the
[Apache License 2.0](LICENSE).
