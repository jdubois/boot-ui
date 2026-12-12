# Validation and debugging

[AGENTS.md](../../../../AGENTS.md), [CONTRIBUTING.md](../../../../CONTRIBUTING.md), and the
[path-scoped instructions](../../../instructions/) own build, formatting, coverage, conformance, and browser delivery
gates. This guide helps choose the inner loop; it does not relax those requirements.

## Establish the environment

Run commands from the current worktree root using `./mvnw`. Check the JDK actually used by Maven with `./mvnw -version`
before attributing toolchain failures to source changes. Read framework versions and active profile gates from the
current POMs instead of pinning another copy in this skill.

Use one absolute per-worktree head repository and the shared third-party tail across Maven commands, as described in
[AGENTS.md](../../../../AGENTS.md#parallel-worktrees): run `python3 .github/scripts/spring-sample.py maven-config` once
to write git-ignored `.mvn/maven.config`, or pass `-Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail"`
explicitly on `./mvnw`. If the environment already configures an isolated repository, reuse it rather than overriding
it. Never pass relative `.m2` or rely on `MAVEN_OPTS` alone (submodule and forked `@QuarkusTest` JVMs run from submodule
directories, and Surefire promotes Maven user properties rather than `MAVEN_OPTS`). Do not edit global Maven settings
or commit a repository override for worktree isolation. Keep builds sequential within a worktree; different worktrees
must not overwrite one another's artifacts.

Do not bootstrap dependencies speculatively. Resolve missing dependencies when a selected command reports them, and
use the wrapper and repository's existing scripts rather than installing replacement tools.

## Choose the test layer

| Changed behavior | First useful scope | Additional evidence when affected |
| --- | --- | --- |
| Core helper or DTO | Relevant `io.github.jdubois.bootui.core` tests in `bootui-engine` | DTO collection invariants and serializer/HTTP contracts |
| Engine service, rule, or SPI | Relevant `bootui-engine` tests with fake inputs/providers | Adapter mappings/wiring; cross-stack conformance for extraction or contract changes |
| Spring observations or configuration | Relevant `bootui-spring-boot-starter` tests | MVC and WebFlux context/absence tests and affected sample conformance runners |
| Quarkus runtime/deployment integration | Relevant runtime/deployment unit tests | `base` and affected capability integration modules; production fixture for production gating |
| Browser-facing API, MCP, or CLI | Owning Java tests and relevant transport conformance | Required browser suites, generated CLI contract, and coupled documentation |

For an already installed current-worktree dependency graph, a concrete narrow example is:

```bash
./mvnw -B -ntp -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-engine test -Dtest=MemoryScannerTests,MemoryCollectorTests
```

Substitute existing test classes that cover the actual change. Combine related selectors using the same runner in
one invocation. Do not run these memory tests for unrelated work.

Prefer in-reactor `-pl <module> -am test` or `verify` when external or forked repository resolution is not needed
(leaf sample, coverage, and integration-test modules skip `install`). Use `-pl ... -am install` only when Quarkus
extension augmentation/tests, standalone sample launchers, Playwright browser servers, or consumer acceptance tests
resolve upstream reactor artifacts from `.m2`. Installing only an unchanged
consumer against stale dependencies does not validate an engine or DTO edit.

When intentionally combining a test selector with `-am`, Surefire may fail in upstream modules that contain none of
the selected classes. Only for that case, `-Dsurefire.failIfNoSpecifiedTests=false` can allow upstream modules through.
Confirm the selected classes actually ran in the target module; otherwise the result is not evidence. Never use this
flag to conceal a misspelled selector or substitute `-DskipTests` for validation.

## Confirm execution, not just exit status

Inspect the reactor summary and the relevant module's `target/surefire-reports` (or Failsafe reports if its POM uses
Failsafe). Confirm the reports belong to the current run, include the intended classes, and did not skip the behavior
being claimed.

Quarkus integration needs actual augmentation and application bootstrap, not only compilation of the extension.
Consult the current JDK gates in the POMs and Quarkus instructions; a green run on a JDK that skips augmentation does
not prove adapter behavior. Use a supported installed JDK, or report the missing evidence as a blocker rather than
changing the gate.

After the narrow regression passes, run the broader gates required by the affected contract and delivery workflow.
Do not launch every sample, browser suite, or the coverage reactor for each intermediate edit.

## Diagnose the first actionable failure

| Failure | Next action |
| --- | --- |
| Artifact resolution | Check selected reactor, isolated repository, upstream installation, and the reported network error before changing Java |
| `compile` or `testCompile` | Read the first compiler diagnostic and surrounding source; fix imports, signatures, syntax, or API-version mismatch in the owning layer |
| Spring context or Quarkus augmentation | Inspect the first causal exception; check registration, optional class linkage, capability gating, and dependency versions |
| Test assertion | Reproduce with the smallest selector; decide whether implementation or expectation violates the intended contract |
| Timeout or environment problem | Identify the specific process/resource or missing prerequisite; preserve diagnostics and report limits without weakening assertions |

Add or strengthen a regression test for a behavioral defect. After fixing a failure, rerun the failed selection and
then its affected integration boundary. An LSP outline, stale report, skipped suite, or successful parent POM is not
a substitute. Keep useful diagnostics in the session artifact directory; do not add scratch logs to the repository.
