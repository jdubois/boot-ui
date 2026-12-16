---
applyTo: ".github/workflows/**,.github/actions/**,.github/scripts/**,.github/dependabot.yml,Dockerfile*,docker-compose*.yml"
---

# CI, workflows, and container images

- Remote GitHub Actions are pinned to a full 40-character commit SHA with an inline release comment. Only the actions in
  the `is_trusted_action` allow-list of `.github/scripts/check-action-references.sh` may use a mutable major-version tag,
  and extending that list is a deliberate decision. Local actions keep relative paths. Check locally with
  `bash .github/scripts/check-action-references.sh`; `build.yml` runs it on every build.
- `.github/scripts/check-release-integrity.sh` pins literal strings and their ordering inside `release.yml` — the
  publication-only reactor, signed-tag verification, atomic push, the CLI uber-jar check, the per-major and
  release-line version policy, and the newest-major documentation gate among them. It also pins the release-line gate
  (`release-line-gate.sh`) in `pages.yml` and ahead of every publishing job in `docker-publish.yml`. Changing any of
  these files without the guard fails the build, so update the workflow and its guard in the same change, and run
  `python3 -B -m unittest discover -s .github/scripts -p 'test_release_*.py'`, which `build.yml` also runs.
- `pages.yml` runs `.github/scripts/check-docs-downloads.sh` against the built site. Every install-script URL referenced
  from `README.md` or `docs/` must exist in `docs/.vuepress/public/` and in the built output, and the installers must
  stay version-free: they resolve the version at run time, and a literal version would not be rewritten by a release.
  `install.sh` must also pass `shellcheck -s sh`.
- `build.yml` is the Java 17 baseline: it is the gate for formatting, the full reactor with coverage, the SBOM, and the
  Spring and Quarkus Playwright suites. To keep it fast, the per-extension Quarkus integration-test modules run in a
  parallel `quarkus-extension-its` job (the main build passes `-Dbootui.skipQuarkusExtensionIts`; the `base` module
  stays in the main build because it feeds the coverage aggregate), the integration tests that run the BootUI agent in
  forked JVMs (`bootui-agent`, the Spring sample, and the Quarkus deployment module) run in a parallel
  `agent-integration-tests` job (the main build passes `-Dbootui.skipAgentIts`, which defaults to `-DskipTests`; the
  Java 21+ `quarkus-4` job passes `-Dbootui.skipAgentModuleIts`, skipping only `bootui-agent`'s own and keeping the
  Quarkus 4 deployment module's, which runs nowhere else), and each Spring and Quarkus Playwright suite,
  including the agent-attached ones and the companion legs that attach the OpenTelemetry Java agent (both orders) or
  JaCoCo's agent beside BootUI's, is its own matrix leg. Companion agent jars come from Maven Central through the
  sample's build (`target/agent-companions`), never from a download in a workflow step. The `agent-overhead` job records the BootUI agent's
  overhead benchmark, warns above its 10 % budget, and fails only above 30 %. Each overhead measurement is one leg of
  the `agent-overhead-legs` matrix, or of `agent-overhead-extra-legs` for those that need the `extras` output (gated at
  job level, so a run without them starts no runner), on its own runner, with its arguments unchanged; both run the
  same anchored steps. The runtime journal's on-versus-off throughput A/B, BootUI on in both arms, for the 2.0
  sign-off, is one of those legs, report-only: it never fails the build, and its report keeps the `journal-overhead`
  artifact. `agent-overhead` (the job name `Agent overhead (Java 17)`) gathers the legs' reports, runs every check on
  them, and fails when any leg failed, so a new measurement is a new matrix leg and a new check a step there.
  Each e2e job (including `docs-browser.yml`) caches `~/.cache/ms-playwright` and `~/.cache/playwright-apt` per runner
  image (`ImageOS`) and Playwright version and installs through `.github/scripts/install-playwright-chromium.sh`, which
  installs cached `.deb` files offline via `dpkg -i` first and falls back to a GPG-verified Ubuntu `main universe`
  archive source when a cold runner image omits Ubuntu's `universe` APT index. `build.yml` and
  `jdk-compatibility.yml` set `MAVEN_OPTS` at workflow level to the resolver's retry and timeout properties
  (`aether.transport.http.*`, read as system properties, since `mvnw` ignores `MAVEN_ARGS`): only 429 and 5xx answers
  are retried, never a 404 or a timeout, and a stalled transfer fails after 120 s instead of hanging. Resolver retries
  each artifact or optional prefix-file request at most three times (at most 20 s per wait). A step that sets
  its own `MAVEN_OPTS` should append to it. Both workflows disable only prefix-file auto-discovery for the four
  transitive JBoss repository IDs: persistent 503s on that optional metadata can exhaust the job timeout. Keep configured
  prefix filters, Central's auto-discovery, and normal artifact/checksum resolution enabled.
  `.mvn/maven.config` stays git-ignored for per-worktree overrides. The
  agent-attached legs and `agent-integration-tests` run on pushes and pull requests into either `main` or `v2` only
  when an agent-related path in `.github/scripts/agent-changes.sh` changes. Overhead uses a narrower list: the agent
  and bridge, engine/adapter agent runtime, runtime journal, benchmark fixtures and build configuration. Its costlier
  `extras` run only on overhead-related pushes. Manual runs and the `agent` label force all agent legs; the nightly
  JDK workflow also runs its agent checks unconditionally. Push detection compares the whole before/after range, with
  both commits available; pull request detection includes both names of renamed files. Keep the path lists and
  `.github/scripts/test_agent_changes.py` in sync. The non-agent `ThreadFactoryExecutableJarIT` runs in the main
  build job after packaging, independently of the agent gate. `jdk-compatibility.yml` keeps general engine/adapter
  checks on all pushes and pull requests into `main` (agent-related pull requests only into `v2`) and covers
  Java 21 and 25 with a focused build (including the Quarkus 4 base contracts and both generations' sample
  augmentation), the BootUI agent's forked-JVM tests, the Spring sample's agent integration tests, and the whole
  Spring MVC browser suite with the agent attached (`agent-e2e`), plus a non-blocking Java 27 early-warning lane that
  stays `continue-on-error` until Spring Boot and Quarkus document support for it. Keep new checks on the baseline
  workflow unless they are genuinely JDK-specific.
- Quarkus/Hibernate build-time augmentation has an explicit JDK gate (currently 17 through 27 for Quarkus 3 and 21
  through 27 for Quarkus 4), separate from the platform's officially supported JDKs and older-LTS compatibility job.
  Preserve the JDK skip profile and matrix gating rather than widening a job without verifying augmentation on the
  new JDK.
- `build.yml`'s `quarkus-lts` job runs the extension, built on the pinned platform, through every Quarkus integration
  module on the older supported LTS release, then the extension's own tests compiled against it. Its matrix version,
  `requiresQuarkusCore` in `bootui-quarkus/pom.xml`, and the release `docs/setup/quarkus.md` names change together; a
  step checks them.
- `build.yml`'s `published-cli` job runs `.github/scripts/published-cli-smoke.sh`: the newest published `bootui-cli`
  `all` jar, pinned by SHA-256 and cached under `~/.cache/bootui-published-cli` (shared with `quarkus-4-native`),
  against the `bootui-spring-sample-app` artifact uploaded by `build`. After a release, bump its version and checksum
  together.
- `build.yml`'s `action-smoke` job invokes the checkout's root Action with `uses: ./` and the explicit trusted
  `cli-jar` source-build input. It consumes the same run's `bootui-action-cli` and `bootui-spring-sample-app` artifacts
  from `build`; preserve their names and paths together, and keep artifact names unique if the build matrix expands.
- Quarkus 4 native acceptance (`quarkus-4-native`) runs Linux x86-64 in `build.yml` on every change and Linux ARM64
  and macOS ARM64 daily in `cross-platform.yml`, whose scarce runners and long native compiles more than doubled the
  Build. macOS runs only the JDBC fixture: the Hibernate fixture's native-image analysis exhausts the 7 GB `macos-15`
  runner. The release integrity guard requires every one of these legs, blocking, on its real target; run
  Cross-platform manually on the release commit before releasing.
- `dependency-submission.yml` submits the Maven dependency tree, transitive dependencies included, to the dependency
  graph on pushes to `main` only, since Dependabot alerts read only the default branch. GitHub's automatic dependency
  submission is turned off because it ran on every branch and pull request; keep it off.
- The repository's Actions cache is capped at 10 GB, and least-recently-used eviction of main's Maven entries sends
  every job to Maven Central, which then answers 429. Maven jobs therefore use `.github/actions/maven-cache/restore`
  after checkout instead of setup-java's `cache: maven` (only `release.yml` keeps it, under the integrity guard). Its
  restore keys fall back to the newest entry of the same flavor (`jdk17`, `jdk21plus` for Quarkus 4 JDKs, or
  `quarkus-lts`), then of any flavor on the same OS. Only one writer per flavor and OS saves, on pushes to `main`,
  manual runs on `main`, or scheduled runs: `build.yml`'s `build` (including the parallel Quarkus extension and MySQL
  test dependencies), Java 25 `quarkus-4` (including JDK compatibility, Oracle, Docker and release candidate dependencies),
  `quarkus-lts`, plus `cross-platform.yml`'s Windows and macOS `build` legs and its macOS JDBC `quarkus-4-native` leg.
  Keep the JDK 25 writer's test-only and release plugin warm-up in `maven-cache/warm-jdk21plus.sh`, part of the
  cache key. Run the selected Modulith and Quarkus 3 Kafka tests: an empty test selection misses their dependencies.
  The native lanes seed their isolated repository from the restored one. Both `restore` and `save` normalize
  `_remote.repositories` entries (`.github/actions/maven-cache/normalize_tracking.py`)
  and set `-Daether.system.trackingRepositoryKeyFunction=simple` so Quarkus's embedded Maven Resolver 1.9 and Maven
  3.10's Resolver 2.0 both accept cached artifacts without re-verifying them against Maven Central. The writer calls
  `.github/actions/maven-cache/save` as its last step, so a failed job never saves a partial repository; it drops
  `com/julien-dubois` artifacts and saves at least monthly, starting from its newest entry. A
  separate `maven-cache-prune` job, the only one with `actions: write` and running no build code, then deletes every
  entry but the newest per OS and flavor (`.github/scripts/prune-maven-caches.sh`). Bump the `maven-v2` key prefix in
  both places to discard accumulated artifacts. Pushes to `main` and `v2` no longer cancel a running build, so writers
  are not cancelled before saving. Pull requests and other jobs only restore; do not add new writers without a flavor
  of their own. Docker builds use `.github/actions/maven-cache/docker-seed.sh` to pass only the wrapper distribution
  and third-party repository to BuildKit, never Maven settings. Import the last image's inline cache from Docker Hub;
  do not push separate cache tags before smoke tests or use the Actions cache for Docker layers.
  The Dockerfiles, `release.yml`, `cross-platform.yml`, and `dependency-submission.yml` share
  `build.yml`'s Maven Central retry policy.
- Cacheteria outputs are separate from Maven downloads. Keep managed setup opt-in and finish last even for readers
  and failures. Pin both actions together and keep the release checksums. Use only one writer on `main` per OS,
  architecture, Temurin major and workload (coverage, reactor or Quarkus LTS). Keep the 48 MiB blob budget,
  80 MB whole-store gate and matching prune prefixes together. Never reuse live database or release verification
  results. See [Maven output caching in CI](../../CONTRIBUTING.md#maven-output-caching-in-ci).
- Keep workflow permissions least-privilege and never echo secrets into command arguments or logs.
- The sample `Dockerfile*` variants (JVM, AOT, CRaC, native, WebFlux, Quarkus) and their `docker-compose*.yml` files
  are nightly demonstration surfaces (`docker-publish.yml`). `Dockerfile-spring-runner` is smoke-tested in `build.yml`
  (`spring-runner-docker`) and published per release to Docker Hub (`<user>/bootui-spring-runner`) by `release.yml`
  from the immutable release SHA after Maven Central verification; `docker_retention.py` prunes only the six sample
  repositories so release tags stay permanent. Keep all Dockerfiles building from the same reactor modules and do not
  let them become a second source of truth for versions.
