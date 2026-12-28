# Build checks

**Unreleased change:** The latest release checks Maven projects only. The Build advisor
now checks one build per checkout: [Maven](#maven-build-checks) or [Gradle](#gradle-build-checks).
See [Maven and Gradle setup](setup/build-tools.md) to check a plain Java project offline or select a build
in a mixed checkout. Maven Dashboard remains Maven-only.

## Maven build checks

[Maven Build](features/advisors.md#maven-build) and [`bootui maven doctor`](CLI.md#maven-builds) check local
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

## Gradle build checks

[Gradle Build](features/advisors.md#gradle-build) and [`bootui gradle doctor`](CLI.md#gradle-builds) inspect local
files without running Gradle, resolving dependencies or changing the checkout. The suggested commands
are for **after** you review the build, verify the wrapper and apply the relevant fix. They run project code,
can download dependencies and may write files. Use an approved `gradle` installation if there is no wrapper.

BootUI reads Groovy and Kotlin DSL declarations, wrapper and project properties, `gradle/libs.versions.toml`,
`gradle/verification-metadata.xml`, `gradle.lockfile` and GitHub Actions workflows. It follows literal project
includes and checks `buildSrc` and a literal `includeBuild("build-logic")`. Root discovery looks up at most
12 levels for settings that include the starting project, stopping at a Git boundary or symbolic link.
BootUI checks each project's Java version, test setup and dependency locking separately. A sibling's
toolchain or lockfile does not apply to the project being checked.
Limits: 128 projects, 1 MiB per text file, 8 MiB total and 64 levels of script nesting. Linked files and
text containing NUL bytes are refused. Evidence identifies a key and file location, not a property value.

Tier A checks data files and literal declarations. Tier B checks are **heuristic**: confirm the inferred
relationships in the build and CI before acting. BootUI does not evaluate computed expressions, dynamic includes,
`includeFlat` siblings, remapped project directories or build filenames, cross-project configuration,
external build logic, plugin defaults, user properties or init scripts in `~/.gradle`, environment variables or
CI overrides. A missing declaration may come from a plugin the scanner cannot inspect. Review the limitations
on a partial report. A skipped rule is not a pass. Tips do not count as violations.

### Shared rules

These checks use the same identifiers as their Maven counterparts above. `BUILD-TOOLCHAIN-001` is reserved
for the same concept on Maven but currently runs only on Gradle. The severity and tier below are for Gradle.

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-WRAPPER-001 | Medium | A | Missing `distributionUrl`, or `gradlew` without the wrapper JAR or properties. Restore the complete wrapper. |
| BUILD-WRAPPER-002 | Medium | A | Missing or invalid `distributionSha256Sum`. Use 64 lowercase hex digits from a trusted source. Gradle checks only the first download. Configure the `wrapper` task with the sum too or it can fail. |
| BUILD-WRAPPER-003 | Low | B | A workflow runs `gradlew` without JAR validation by `setup-gradle` v4+ or `wrapper-validation`. Disabled validation does not count. Skipped if validation is conditional or no workflow is visible. |
| BUILD-WRAPPER-004 | High | A | HTTP or embedded credentials in `distributionUrl`, or a wrapper password or token in project properties. Use HTTPS and private credentials. |
| BUILD-TEST-001 | High | A | `ignoreFailures = true` can leave a verification failure unnoticed. Use `--continue` to finish independent tasks without losing the failure. |
| BUILD-TEST-002 | Medium | A | A disabled `test` task, `onlyIf { false }` or `failOnNoDiscoveredTests = false` can hide missing tests. |
| BUILD-TEST-005 | Tip | A | `forkEvery` from 1 through 10 starts JVMs frequently. Compare with 0 unless tests need isolation. |
| BUILD-TEST-009 | Medium | B | A custom `Test` task or JVM test suite may not run under `check`. Check for a direct CI invocation first. |
| BUILD-MODEL-002 | Medium | A | Dynamic library or plugin versions (`+`, `latest.release`, `latest.integration`, open ranges) in scripts or the catalog. Suppressed with active locking and a lockfile. |
| BUILD-MODEL-005 | Low | A | Preserved timestamps, non-reproducible order or filesystem permissions can change archive bytes. Before Gradle 9, leaving these settings unspecified yields a tip instead. |
| BUILD-SPEED-001 | Info | A | A lifetime of 0 through 60 seconds for dynamic or changing modules can cause frequent repository queries. |
| BUILD-SPEED-004 | Tip | A | In a multi-project build without `org.gradle.parallel`, compare `--no-parallel` and `--parallel`. Check shared state and persist only after a stable comparison. |
| BUILD-CACHE-003 | High | A | Remote cache `push = true` by default. Restrict writes to trusted CI. |
| BUILD-CACHE-005 | Tip | A | `org.gradle.caching` unset. [Compare local builds](#trying-the-gradle-build-cache) before enabling it. |
| BUILD-REACTOR-001 | Tip | A | Try `./gradlew :module:build` with the affected project path. Gradle builds required upstream outputs, not all downstream consumers. |
| BUILD-TOOLCHAIN-001 | Low | B | Compatibility settings alone do not pick a JDK. Check convention plugins before adding a Java toolchain. |

See the [Gradle Wrapper](https://docs.gradle.org/9.9.0/userguide/gradle_wrapper.html),
[Java testing](https://docs.gradle.org/9.9.0/userguide/java_testing.html) and
[performance guide](https://docs.gradle.org/9.9.0/userguide/performance.html).

### Gradle wrapper, options and performance

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-WRAPPER-101 | Low | A | Prefer `-bin.zip` to `-all.zip` unless you need offline sources or documentation. Update the checksum too. |
| BUILD-CONFIG-101 | Low | A | Gradle 8.1 renamed the `org.gradle.unsafe.configuration-cache` properties. Check older builds before migrating. |
| BUILD-CONFIG-102 | Medium | A | Use `org.gradle.configuration-cache.problems=warn` only during migration or troubleshooting. |
| BUILD-CONFIG-103 | Medium | A | `org.gradle.debug=true` suspends the build until a debugger attaches. |
| BUILD-CONFIG-104 | High | A | Possible literal secret in `gradle.properties`. Rotate exposed credentials and move them outside the checkout. |
| BUILD-CONFIG-105 | Low | A | Subproject `gradle.properties` can mislead: `systemProp` entries outside the root are ignored. |
| BUILD-CONFIG-106 | Low | A | Append `-Dfile.encoding=UTF-8` to `org.gradle.jvmargs` if needed. Setting the property replaces `-Xmx512m -XX:MaxMetaspaceSize=384m`. JDK 18+ already defaults to UTF-8. |
| BUILD-CONFIG-107 | Low | A | Daemon `-Xmx` below the 512 MiB default. Check the machine's memory budget before increasing it. |
| BUILD-SPEED-101 | Low | A | Project-wide `org.gradle.daemon=false` prevents reuse. A short-lived CI agent may reasonably use `--no-daemon`. |
| BUILD-SPEED-102 | Tip | A | With `org.gradle.configuration-cache` unset, try the same build twice with `--configuration-cache`. [Quarkus disables reuse for some tasks](https://quarkus.io/guides/gradle-tooling#gradle-configuration-cache), including `quarkusDev` and `quarkusTest`. |

### Gradle tests and upgrades

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-TEST-101 | Medium | B | Jupiter or framework test dependencies without a visible test framework. Gradle defaults to JUnit 4, and the Quarkus plugin configures the JUnit Platform. Check convention plugins and actual test counts. |
| BUILD-TEST-102 | Medium | B | A custom `Test` task outside a suite declares neither `testClassesDirs` nor `classpath`. Gradle 9 can silently run no tests. |
| BUILD-MODEL-101 | High | A | A known wrapper version has already removed a configuration, API, option or layout the project uses. |
| BUILD-MODEL-102 | Low | A | Replace named dependency arguments with `group:name:version` before Gradle 10. `exclude(group = …)` is valid. |
| BUILD-MODEL-103 | Low | A | With a pre-9 wrapper, address Gradle 9 removals before upgrading. |

BootUI uses `distributionUrl`, not an installed Gradle version.
[Gradle 7 removed](https://docs.gradle.org/9.9.0/userguide/upgrading_version_6.html#sec:configuration_removal)
`compile`, `runtime` and their test equivalents.
[Gradle 9 changes](https://docs.gradle.org/9.9.0/userguide/upgrading_major_version_9.html)
include `jcenter()`, project `exec` and `javaexec`, library and bundle accessors in Kotlin `plugins` blocks,
string task calls, legacy cache cleanup settings, `kotlinDslPluginOptions.jvmTarget`, `-b` and `-c` in CI and
missing included project directories. BootUI does not recommend changing incremental compilation on Gradle.

### Gradle repositories and supply chain

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-REPOSITORY-101 | Medium | A | Use `mavenLocal()` only as a last resort for local Maven interoperability. Low with an `includeGroup` content filter. |
| BUILD-REPOSITORY-102 | High | A | Replace HTTP with HTTPS and remove `allowInsecureProtocol = true`. |
| BUILD-REPOSITORY-103 | High | A | Rotate literal repository credentials and read replacements from a private source. |
| BUILD-REPOSITORY-104 | Low | B | Project repositories without `dependencyResolutionManagement`. Consider centralizing in settings. |
| BUILD-REPOSITORY-105 | Low | B | Multiple repositories without `content` or `exclusiveContent` filters may receive unintended lookups. |
| BUILD-REPOSITORY-106 | Low | A | `flatDir` lacks Maven or Ivy metadata. |
| BUILD-SUPPLY-001 | Tip | A | No verification metadata. Preview generation and independently verify entries before adopting them. |
| BUILD-SUPPLY-002 | Medium | A | `verify-metadata` disabled. Unverified metadata can alter dependency resolution. |
| BUILD-SUPPLY-003 | Medium | A | An artifact relies on MD5 or SHA-1 without SHA-256, SHA-512 or a PGP signature. |
| BUILD-SUPPLY-004 | High | A | Catch-all artifact trust bypasses verification. Narrow unavoidable exceptions to specific artifacts. |
| BUILD-SUPPLY-005 | Medium | A | Project properties set verification to `off` or `lenient`. Restore strict mode and investigate failures. |
| BUILD-SUPPLY-006 | Medium | A | Locking enabled without a visible `gradle.lockfile`. Check custom locations before generating, reviewing and committing locks. |
| BUILD-SUPPLY-007 | Low | A | Locking with `-SNAPSHOT` dependencies or `LockMode.LENIENT` does not guarantee identical inputs. |
| BUILD-SUPPLY-008 | Tip | A | Review entries with `origin="Generated by Gradle"` and record their actual provenance. |
| BUILD-SUPPLY-009 | Medium | A | A trusted key lacks a group or matches all groups. Limit it to the intended publishers or artifacts. |

[Locking](https://docs.gradle.org/9.9.0/userguide/dependency_locking.html) records selected versions.
[Verification](https://docs.gradle.org/9.9.0/userguide/securing_dependencies.html#verifying-dependencies)
checks downloaded content. Generating metadata from a download does not establish that the download was trustworthy.

### Trying the Gradle build cache

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-CACHE-101 | High | A | `allowUntrustedServer = true` disables certificate checks for a remote cache or Develocity. Restore trusted TLS. |
| BUILD-CACHE-102 | High | A | Literal remote cache credentials. Rotate them and keep replacements outside the build scripts. |
| BUILD-CACHE-103 | Tip | B | A publish step may reuse cached outputs. Caches are not inherently unsafe, but use a fresh, uncached build for releases. |

In a disposable checkout with remote caching disabled, compare a baseline, a local cache fill and a repeat:

```sh
./gradlew clean build --no-build-cache
./gradlew clean build --build-cache
./gradlew clean build --build-cache
```

Look for `FROM-CACHE` on the last run. Compare artifacts and test counts, then change one input and check that
affected tasks rebuild. Keep the CI cache read-only or off until results match. Bypass caches in release jobs.
The [build cache](https://docs.gradle.org/9.9.0/userguide/build_cache.html) stores task outputs, not the
configuration cache's task graph.

### Gradle toolchains, frameworks and structure

| Rule | Severity | Tier | What to review |
| --- | --- | --- | --- |
| BUILD-TOOLCHAIN-002 | Tip | B | A declared toolchain needs a resolver plugin in settings for downloads, not for an already provisioned JDK. |
| BUILD-FRAMEWORK-001 | High | A | Wrapper below the Spring Boot plugin's minimum Gradle version. A literal `pluginManagement` default applies if the project omits the version. Preview Gradle distributions are skipped. |
| BUILD-FRAMEWORK-002 | High | A | Java toolchain or compiler release below the Spring Boot minimum. |
| BUILD-FRAMEWORK-003 | Medium | B | Keep Spring Boot DevTools in `developmentOnly` or `testAndDevelopmentOnly` to avoid packaging it. |
| BUILD-FRAMEWORK-004 | Low | B | `buildInfo()` includes the changing build time by default. Exclude `time` for repeatable builds. |
| BUILD-FRAMEWORK-005 | Low | B | Review `enforcedPlatform` for the Spring Boot BOM. Spring documents `platform` and its dependency management plugin. Quarkus requires `enforcedPlatform` and is excluded. |
| BUILD-STRUCTURE-001 | Low | B | Consider convention plugins instead of cross-project `allprojects` or `subprojects` blocks. |
| BUILD-STRUCTURE-002 | Low | B | Keep `afterEvaluate` as a last resort. Prefer lazy providers or plugin callbacks. |
| BUILD-STRUCTURE-003 | Low | B | Prefer the `plugins` block to a `buildscript` classpath or `apply plugin:`. Spring's `apply plugin: 'io.spring.dependency-management'` alone is exempt. |
| BUILD-STRUCTURE-004 | Low | A | Set `rootProject.name` in settings to avoid directory-dependent names. |
| BUILD-STRUCTURE-005 | Tip | A | Compare `buildSrc` with an included `build-logic` build. Settings plugins may need a separate build; many build-logic subprojects can favor `buildSrc`. |
| BUILD-STRUCTURE-006 | Low | B | Replace eager task creation, lookups and callbacks with `register`, `named` and `configureEach` where possible. |

The Spring Boot checks compare minimums, not full compatibility ranges. For Spring Boot 3.0–3.3 they check
Gradle 7.5; for 3.4–3.5, Gradle 7.6.4 on the 7.x line or 8.4 on 8.x; for 4.0–4.2, Gradle 8.14.
All these lines require at least Java 17. Check the [system requirements](https://docs.spring.io/spring-boot/system-requirements.html)
for your exact release. These minimums do not apply to [Quarkus](https://quarkus.io/guides/gradle-tooling).
