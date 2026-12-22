# Maven build checks

**Unreleased:** [Maven Build](features/advisors.md#maven-build) and `bootui maven doctor` check local
declarations, not the effective POM. They do not run Maven, resolve parents, activate profiles, inspect user settings
or read build logs. Review each snippet against the project's Java baseline and plugin versions before applying it.

The scanner follows local `modules` and `subprojects` under the checkout. It refuses symbolic links, external
entities and DTDs. Limits: 128 projects, 1 MiB per file, 8 MiB total, 60,000 XML elements and 64 levels.
Skipped checks are not passes. Missing modules or unresolved inheritance can leave a partial assessment.
Tips are experiments, not violations.

## Wrapper and startup options

| Rule | Severity | What to review |
| --- | --- | --- |
| BUILD-WRAPPER-001 | Medium | Wrapper without a distribution URL. Regenerate it using the project's approved Maven version. |
| BUILD-WRAPPER-002 | Medium | Remote Maven distribution without a lowercase SHA-256 pin. Verify the download independently first. |
| BUILD-WRAPPER-003 | Low | Missing JAR checksum for a wrapper that ships or downloads a bootstrap JAR. The `only-script` type needs no JAR. |
| BUILD-WRAPPER-004 | High | HTTP or embedded credentials in a bootstrap URL. Use HTTPS and keep credentials outside the project. |
| BUILD-CONFIG-001 | High | Multiple switches on one `.mvn/maven.config` line with a Maven 3.9+ wrapper. Use one argument per line; keep spaces in property values. |
| BUILD-CONFIG-002 | High | Comment lines in `.mvn/jvm.config` with a Maven 3 wrapper. Maven 4 supports these comments. |

See [Maven Wrapper verification](https://maven.apache.org/tools/wrapper/) and [project options](https://maven.apache.org/configure.html).

## Test execution

| Rule | Severity | What to review |
| --- | --- | --- |
| BUILD-TEST-001 | High | Persistent `--fail-never` or ignored test failures. Use `-fae` to finish independent modules but still fail CI. |
| BUILD-TEST-002 | Medium | A persistent skip property, test plugin skip, or disabled Surefire `default-test` with no replacement. |
| BUILD-TEST-003 | High | Failsafe runs `integration-test` without a `verify` binding. Split executions are valid. |
| BUILD-TEST-004 | High | `forkCount=0` with JVM arguments or a parallel reactor. Arguments cannot configure an in-process test JVM. |
| BUILD-TEST-005 | Tip | `reuseForks=false` starts a JVM per class. Keep it if tests require isolation. |
| BUILD-TEST-006 | Tip | Reactor threads and test forks both scale by core count. Try a fixed fork count first. |
| BUILD-TEST-007 | Medium | Includes select only Kotlin or Groovy source suffixes instead of compiled tests. |
| BUILD-TEST-008 | Medium | `defaultGoal` stops after integration testing without reaching Failsafe verification. Use `verify`. |
| BUILD-TEST-009 | Medium | Failsafe has configuration but no lifecycle binding. Check for a direct CI invocation before adding executions. |

Since [Failsafe 3.6.0](https://maven.apache.org/surefire/maven-failsafe-plugin/examples/skipping-tests.html),
`-DskipTests` alone skips Surefire, not Failsafe. A POM can explicitly bind both to the same property.
`-DskipITs` skips integration tests, while `-Dmaven.test.skip=true` also skips test compilation.

See [Failsafe verification](https://maven.apache.org/surefire/maven-failsafe-plugin/usage.html),
[Surefire fork options](https://maven.apache.org/surefire/maven-surefire-plugin/examples/fork-options-and-parallel-execution.html)
and [test selection](https://maven.apache.org/surefire/maven-surefire-plugin/examples/inclusion-exclusion.html).

## Model and reproducibility

| Rule | Severity | What to review |
| --- | --- | --- |
| BUILD-MODEL-001 | High | Duplicate group, artifact, type and classifier in one dependency list. |
| BUILD-MODEL-002 | Medium | `LATEST`, `RELEASE` or a version range. An exact `[version]` is not a range. |
| BUILD-MODEL-003 | Medium | Non-default plugin without a local or managed version. Maven 3.10 and 4 no longer supply the old Antrun, Assembly, Dependency and Release versions. |
| BUILD-MODEL-005 | Low | Wall-clock `project.build.outputTimestamp` prevents identical archive timestamps. |
| BUILD-MODEL-006 | Medium | System-scoped dependency that relies on a machine-specific file. |
| BUILD-MODEL-007 | Medium | Compiler plugin 3.x configured to recompile only changed files, potentially leaving stale callers. |
| BUILD-MODEL-008 | High | Duplicate plugin in one `plugins` list. Maven 3.10 and 4 reject this. Merge executions under one declaration. |
| BUILD-MODEL-009 | High | Duplicate execution IDs in one plugin. An omitted ID is `default`. |

`BUILD-MODEL-004` **Retired.** The scanner JVM is not evidence of the build toolchain.
Use [compiler release](https://maven.apache.org/guides/mini/guide-java-target.html) to constrain Java APIs.

See [plugin configuration](https://maven.apache.org/guides/mini/guide-configuring-plugins.html),
[Maven Enforcer rules](https://maven.apache.org/enforcer/enforcer-rules/),
[compiler options](https://maven.apache.org/plugins/maven-compiler-plugin/compile-mojo.html)
and [reproducible builds](https://maven.apache.org/guides/mini/guide-reproducible-builds.html).

## Reactor and performance

| Rule | Severity | What to review |
| --- | --- | --- |
| BUILD-REACTOR-001 | Tip | With multiple buildable modules, use `-pl :your-module -am verify` for a change and its dependencies. Add `-amd` to include consumers. |
| BUILD-REACTOR-002 | Info | No checkout-local writable repository or explicit split prefix. Split mode alone still shares the default `installed` prefix. |
| BUILD-REACTOR-003 | Medium | Relative writable or fallback repository. Submodules or forks may resolve it from different directories. |
| BUILD-REACTOR-004 | Medium | A worktree uses the usual global repository for installs or fallback reads. Check user settings when the fallback is implicit. |
| BUILD-REACTOR-005 | Medium | Writable and fallback paths are identical or nested. Use separate locations. |
| BUILD-REPOSITORY-001 | Tip | [Check CI downloads](#core-extension-downloads) when `.mvn/extensions.xml` declares a core extension and project options do not request offline mode. |
| BUILD-SPEED-001 | Info | Persistent `-U`, `-UA` or `-UM` forces update checks. Request updates only when needed. |
| BUILD-SPEED-003 | Tip | Compare warm Maven Daemon (`mvnd`) and wrapper runs with matching Maven and JDK versions and the same single-threaded builder. |
| BUILD-SPEED-004 | Tip | With multiple buildable modules, compare `-T1` and `-T2` without output caching. Check shared ports, plugin thread safety, memory and test counts. |

`BUILD-SPEED-002` **Retired.** Debug logging alone does not establish a performance problem.

For each worktree, set `maven.repo.local` to an absolute path inside that checkout. In a POSIX shell,
run `./mvnw -Dmaven.repo.local="$PWD/.m2" install` from the root and reuse that same path in later builds.
Keep `.m2/` out of Git. Share only third-party releases in a separate `maven.repo.local.tail`, never an
unfiltered `~/.m2/repository`. Adding `maven.repo.local.head` alone pushes the existing repository into the
fallback list. Separate repositories do not protect `target/` from concurrent builds in the same checkout.

BootUI checks declared paths, not filesystem contents, symbolic link targets, other worktrees or user settings.
A custom Resolver prefix must be unique per checkout. The offline check cannot prove uniqueness or detect a running daemon.

Use [Maven Dashboard](features/developer-tools.md#maven-dashboard) to compare like-for-like runs. See
[reactor selection](https://maven.apache.org/guides/mini/guide-multiple-modules.html),
[Resolver isolation](https://maven.apache.org/resolver/local-repository.html) and
[Maven Daemon](https://maven.apache.org/tools/mvnd.html).

### Core extension downloads

Maven loads [core extensions](https://maven.apache.org/guides/mini/guide-using-extensions.html) before reading the
project POM. If startup fails, check Maven's output and the settings file used by CI, not just the parent POM.
BootUI cannot tell whether a mirror is configured.

For [HTTP 429](https://central.sonatype.org/faq/429-error/), restore the dependency cache before Maven starts or
use an approved caching repository manager. A [Maven mirror](https://maven.apache.org/guides/mini/guide-mirror-settings.html)
redirects requests; Maven selects one matching mirror rather than trying each in turn.

## Apache Maven Build Cache

The [Apache Maven Build Cache Extension](https://maven.apache.org/extensions/maven-build-cache-extension/)
reuses module outputs, not just dependency downloads. BootUI looks for the extension in `.mvn/extensions.xml`
or `build/extensions` in a local POM.

| Rule | Severity | What to review |
| --- | --- | --- |
| BUILD-CACHE-001 | High | Missing or incomplete test safeguards. Force tests on restore and check the test counts, or reconcile skip and failure flags for each exact goal. |
| BUILD-CACHE-002 | Medium | `runAlways` omits installation. Check that downstream builds can resolve outputs from a fresh repository. |
| BUILD-CACHE-003 | High | Default remote cache writes. Restrict publishing to trusted CI. |
| BUILD-CACHE-004 | Medium | Excluding `argLine` from the cache key can hide test JVM or instrumentation changes. |
| BUILD-CACHE-005 | Tip | Try local output caching in a multi-module build with Maven 3.9+ or Maven 4. |
| BUILD-CACHE-006 | High | Tests are forced to run but compiled tests may not be restored on a clean hit. Attach `classes` and `test-classes` or rebuild the required outputs. |
| BUILD-CACHE-007 | Tip | With caching configured, compare a forced local rebuild (`skipCache=true`) with a warm build. |
| BUILD-CACHE-008 | High | A persistent `maven.test.skip=true` can cache a build without test classes. Prevent saving these builds or reconcile the compiler skip flag. |
| BUILD-CACHE-009 | High | A declared cache extension 1.3.x or later in the 1.x line can skip a direct `spring-boot:run` or `quarkus:dev` launch on a hit. |

If a launch prints `Skipping plugin execution (cached)` for the application goal, retry with
`-Dmaven.build.cache.cacheSingleGoal=false`. This disables [direct-goal caching](https://maven.apache.org/extensions/maven-build-cache-extension/usage.html#single-goal-invocations)
without disabling ordinary builds. `bootui run` passes it automatically. For a project-wide fix, use
`executionControl/runAlways/goalsLists` to force just the launch goals.

Under **Performance tips**, expand **Try the Apache Maven Build Cache Extension** for a local trial.
Use a disposable checkout. Copy the disabled configuration, append the option to `.mvn/jvm.config` to keep
direct checks and launches uncached, then merge the extension into `.mvn/extensions.xml`. The extension itself
loads on startup even with caching off. BootUI never installs it in your project.

Compare the uncached run, a forced cache refresh and a repeat in Maven Dashboard. Check for an actual hit and
matching test counts. Change one input and check that the affected modules rebuild. If other builds depend on
`install`, repeat with that goal and check the artifacts in a fresh worktree repository. Review generated files,
frontend sources and other nonstandard inputs before enabling caching by default. Remove the trial files to undo it.

See [cache configuration examples](https://maven.apache.org/extensions/maven-build-cache-extension/how-to.html)
and [cache parameters](https://maven.apache.org/extensions/maven-build-cache-extension/parameters.html).
