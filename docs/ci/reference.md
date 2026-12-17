# CI reference

Start with [GitHub Actions](../CI.md) or [GitLab CI](#gitlab-ci). When the test framework owns the application,
use the [framework-managed test recipe](framework-tests.md).

## Policy

The default policy runs every CI-capable local advisor—Architecture, Hibernate, Spring, REST API, Security, and
Database—and fails on HIGH or CRITICAL findings. Architecture is required; the other advisors run when available and
can be skipped explicitly when the target cannot produce complete evidence. To change advisors or thresholds,
pass a JSON file to the `policy` input in GitHub Actions or GitLab CI:

```json
{
  "schemaVersion": 1,
  "advisors": {
    "architecture": { "required": true, "failOn": "high" },
    "hibernate": { "required": false, "failOn": "high" },
    "spring": { "required": false, "failOn": "high" },
    "rest-api": { "required": false, "failOn": "high" },
    "security": { "required": false, "failOn": "high" },
    "database-advisor": { "required": false, "failOn": "high" }
  }
}
```

`failOn` accepts `critical`, `high`, `medium`, `low`, or `info`. Findings at that severity or higher fail the gate.
A passing assessment can still contain findings below the threshold. At least one advisor must be required.

Every required advisor must produce complete, usable evidence. An optional advisor that is unavailable, unsupported on
the target framework, or cannot produce a complete assessment is retained as an explicit `SKIPPED` entry with a stable
reason. When an optional advisor completes, its findings are gated normally. Required-advisor discovery failures,
incomplete observations, unknown severities, truncation, suppressed findings, and inconsistent scan/report data remain
assessment errors.

The Markdown **Reason** column and JUnit skipped-test message carry the same stable reason code as the JSON report,
such as `UNAVAILABLE`, `EVIDENCE_UNEVALUABLE`, or `REQUEST_FAILED`. A skipped advisor has not been assessed;
its zero finding count is not evidence that it passed.

Overall **PASS** means the configured policy passed, not that every advisor passed. `UNAVAILABLE` means required
diagnostic tools were absent from the catalog. `EVIDENCE_UNEVALUABLE` means tools returned a report, but usable,
complete evidence was not established. These implementation paths can differ for unconfigured integrations.

::: details Advisor failure explanations

The human summary explains these paths and reports bounded coverage diagnostics: evidence flags, reported check/subject
counts, and the number of coverage limitations. Counts are explicitly unvalidated observations, not assessed findings.
When a report includes diagnostics, the notes include entry counts and ERROR, WARNING, and INFO counts. Hibernate
notes also list up to ten distinct, sorted identifiers matching the fixed `HIB-<category>-NNN` vocabulary, with an
omitted-identifier count. These identifiers are reported metadata, not validated findings or proof that a rule ran.
Other diagnostic entries are counted without copying their source text.
Diagnostic messages and persistence-unit names are never copied; inspect the cached report locally for that detail.
Raw limitation text, application configuration, and finding prose are excluded. The JSON schema and stable reason codes
are unchanged, so offline checks retain their existing contract. Partial coverage is still not a passed assessment.

When collection fails for a required advisor, the Markdown table identifies it as `NOT_ASSESSED`, with unknown
finding counts shown as `-`, and JUnit identifies that advisor in an error rather than an optional skip. The human
reports retain its stable reason and safe coverage diagnostics when available. Earlier findings remain visible;
unvisited advisors have not been assessed. The bundle's existing partial-result rows and error codes are unchanged,
and the assessment still exits with `1`. Inspect the cached advisor report locally for detailed limitations.

:::

::: details Advisor selection and framework differences

CI skips Memory because it may trigger a full garbage collection. It also skips vulnerability queries because they
call an external advisory service. CI applies each advisor's severity threshold rather than the browser's Overall score.
Database Advisor uses the policy key `database-advisor`.

Hibernate and Security can report partial coverage on real applications. Database Advisor needs applicable integration
and usable metadata. An advertised scan is not a promise that every application can produce complete CI evidence.

On Quarkus, application-advisor key `spring` is rejected for an external dev-mode target: that evidence cannot
establish effective production configuration. REST API and Security observations can also be incomplete.
Choose advisors from the actual application's capabilities, not from assumed cross-framework parity.

:::

## GitLab CI

Use the [remote include](../CI.md#add-bootui-to-gitlab-ci) with an isolated Linux container runner and a Maven
Wrapper at the project root. Put the [Spring Boot starter](../SETUP.md) or [Quarkus extension](../setup/quarkus.md)
in a `bootui-ci` profile with version `${bootui.version}`. The job sets that property to the verified CLI release.
No helper files or GitLab token are needed in your project.

The `bootui` job runs in the `test` stage on the default branch and in merge request pipelines. To enable
[merge request pipelines](https://docs.gitlab.com/ci/pipelines/merge_request_pipelines/), your root `.gitlab-ci.yml`
must already have a job or workflow rule matching `$CI_PIPELINE_SOURCE == "merge_request_event"`.
GitLab does not count rules from an include.

The include defaults to `spring-boot` (MVC or WebFlux), a 120-second startup timeout and the [default policy](#policy).
The job uses these inputs, not `BOOTUI_FRAMEWORK` or `BOOTUI_POLICY` variables from the project or group.
To override any of these, add `inputs` alongside `remote` (timeout range: 1–600 seconds; policy paths are relative
to the repository root):

```yaml
    inputs:
      framework: quarkus
      startup-timeout: 180
      policy: ci/my-policy.json
```

GitLab checks the [integrity digest](https://docs.gitlab.com/ci/yaml/#includeintegrity) before loading the job.
Update the URL and digest together. The job verifies the downloaded helpers with SHA-256 and the CLI with its
checksum and OpenPGP signature. It starts the app on `127.0.0.1:18080`, waits for `/bootui/api/cli`, runs
`ci attach` then `ci assess`, and stops its process group. Keep your normal test job: the include does not run tests.

[GitLab's JUnit report](https://docs.gitlab.com/ci/testing/unit_test_reports/) shows advisor results in the merge
request. The CLI exit code gates the job: `0` passes, `3` means a policy violation and `1` means an error or
incomplete assessment. A missing policy fails before Maven starts. For `ATTACH_FAILED`, check the job log or
`summary.md` for the [failure code](../CI.md#troubleshooting). GitLab keeps the four sanitized reports even on
failure, but not the application log or identity witness. An early setup failure can leave no report.

::: details Standalone job for older GitLab versions or runners without GitHub access

From the [starter kit](../CI.md#try-a-complete-sample), copy `install.sh`, `run-app.py`, `ci_support.py` and
`bootui-policy.json` into `ci/` and commit them. Paste `snippets/gitlab-job.yml` below into `.gitlab-ci.yml`.
For Quarkus, change the script's `BOOTUI_FRAMEWORK` assignment to `quarkus`. The job still needs package repositories, Maven Central
or a mirror, and the BootUI site for the signing key.

<!-- bootui-ci:source:snippets/gitlab-job.yml.template:start -->
```yaml
bootui:
  image: maven:3.10.2-eclipse-temurin-21
  stage: test
  timeout: 20 minutes
  rules:
    - if: '$CI_PIPELINE_SOURCE == "merge_request_event"'
    - if: '$CI_COMMIT_BRANCH == $CI_DEFAULT_BRANCH'
  script:
    - apt-get update -qq
    - apt-get install -y -qq --no-install-recommends python3 >/dev/null
    - |
      set -eu
      command -v gpg
      work=$(mktemp -d)
      export BOOTUI_VERSION='2.8.0'
      export BOOTUI_STARTUP_TIMEOUT='120'
      export BOOTUI_FRAMEWORK='spring-boot'
      policy=''
      helpers=ci
      sh "$helpers/install.sh" --version "$BOOTUI_VERSION" --dir "$work" --bin-dir "$work/bin"
      export BOOTUI_CLI_JAR="$work/bootui-cli-$BOOTUI_VERSION-all.jar"
      export BOOTUI_CI_ROOT="$work/run"
      export BOOTUI_ASSESSMENT_ID="gitlab-$CI_JOB_ID"
      export BOOTUI_POLICY="${policy:-$helpers/bootui-policy.json}"
      case "$BOOTUI_FRAMEWORK" in
        spring-boot) set -- spring-boot:run ;;
        quarkus) set -- quarkus:dev -Ddebug=false ;;
        *) echo "Expected spring-boot or quarkus" >&2; exit 1 ;;
      esac
      status=0
      python3 "$helpers/run-app.py" ./mvnw -B -ntp -Pbootui-ci \
        -Dbootui.version="$BOOTUI_VERSION" "$@" || status=$?
      mv -T "$BOOTUI_CI_ROOT/artifacts" "bootui-$CI_JOB_ID"
      exit "$status"
  artifacts:
    when: always
    expire_in: 7 days
    reports:
      junit: "bootui-$CI_JOB_ID/*/junit.xml"
    paths:
      - "bootui-$CI_JOB_ID/*/junit.xml"
      - "bootui-$CI_JOB_ID/*/summary.md"
      - "bootui-$CI_JOB_ID/*/bundle.json"
      - "bootui-$CI_JOB_ID/*/sarif.json"
```
<!-- bootui-ci:source:snippets/gitlab-job.yml.template:end -->

:::

## Action phases and outputs

The Action entry point is the repository-root `action.yml`; use `jdubois/boot-ui@vX.Y.Z`, replacing `X.Y.Z` with
a published CI-capable release. When upgrading a former `.github/actions/bootui` reference, remove that subpath.
Existing old-subpath SHA pins continue to use their original source; the entry point is absent from new releases.

| Phase | Purpose |
| --- | --- |
| `run` (default) | Start or reuse an app, wait for readiness, attach, execute `test-command`, assess, stop the owned app, publish, and upload |
| `prepare-cli` | Prepare the CLI (signature-verified release by default); export `BOOTUI_CLI_JAR` for later steps |
| `attach` | Record the target's instance/run identity before the workload; no advisor scans |
| `assess` | Check identity, collect diagnostics, apply the policy, write reports and append the GitHub summary |
| `offline` | Validate an existing bundle without contacting an application |

The Action tag selects the released Action code. The CLI version is resolved from the application's BootUI dependency
by default, or can be set explicitly with `bootui-version`; no `latest` resolution occurs inside a job. After adopting an
example, maintain your own workflow pins through reviewed updates. BootUI's release automation updates its documentation,
not other repositories.

For workflows that require SHA pins, use `jdubois/boot-ui@<full-commit-sha>` with the commit peeled from the signed
release tag. GitHub Actions does not verify the tag's signature when executing an Action.

| Input | Used by |
| --- | --- |
| `phase` | Every phase; defaults to `run` |
| `mode` | `run`; defaults to `jar` (runner JVM without Docker). Set `docker` to run a built Spring Boot 4 `.jar`/`.war` in `jdubois/bootui-spring-runner`, or `auto` for [automatic selection](#docker-jar-mode). |
| `bootui-version` | Every phase; defaults to `auto`, resolving the BootUI dependency version in `jar` mode or the Action's own release version in `docker` mode; advanced phases may pin it explicitly |
| `cli-jar` | Every phase; repeat on each Action invocation when using a trusted local CLI jar for source-build testing. Relative to the workspace or absolute; skips release download and signature verification and cannot be combined with an explicit `bootui-version`. Available since BootUI 2.5.0 |
| `test-command` | `run`; defaults to `none`; set it to a finite workload, or to `auto` for Maven `verify`/Gradle `check`; an explicit workload must exercise the running application |
| `app-command` | `run` (`mode: jar`); defaults to `auto`, selecting the conventional Spring Boot or Quarkus development command; `none` uses an externally managed app |
| `app-jar` | `run` (`mode: docker` or `auto`); optional Spring Boot 4 `.jar`/`.war` path, glob, or `auto` (defaults to `auto` in `docker` mode) |
| `app-env` | `run` (`mode: docker` or `auto`); comma- or whitespace-separated env variable names forwarded into the container alongside standard `SPRING_*`/database prefixes (runner `PATH`, `JAVA_HOME`, `GITHUB_*`, and `METADATA_ONLY` exposure cannot be overridden) |
| `runner-image` | `run` (`mode: docker` or `auto`); optional container image override for `jdubois/bootui-spring-runner` |
| `startup-timeout` | `run`; defaults to 120 seconds and is bounded to 1–600 |
| `url`, `policy`, `assessment-id` | Optional in `run`; defaults to loopback port 8080, the built-in policy, and a fresh ID |
| `upload-artifact` | `run`; defaults to `true`, set to `false` to manage uploads yourself |
| `assessment-id`, `policy` | Required by attach, assess, and offline |
| `url`, `witness` | Required by attach and assess |
| `attach-exit-code`, `output-dir` | Assess |
| `input-bundle` | Offline |
| `api-path`, `timeout` | Live phases; defaults `/bootui/api` and 60 seconds |

`report-dir` points to the fresh report directory, including a fallback directory on failure when one can be produced.
An early setup failure can leave it unset.
`exit-code` reports the assessment result: `0` PASS, `3` VIOLATION, or `1` NOT_ASSESSED/error. It is unset for
`prepare-cli`.
The composite Action returns a failing shell result for both `1` and `3`; do not confuse its shell exit with the
`exit-code` output. In `run`, a failed test command or report upload also fails the Action even when the validated
assessment's `exit-code` is `0`; an invalid report makes the assessment result `1`.

### Assess a built Spring Boot JAR in Docker <span id="docker-jar-mode"></span>

On a Linux runner with Docker, set `mode: docker` to evaluate a repackaged Spring Boot 4 `.jar` or `.war` your workflow
already built — with no BootUI dependency or CI profile in `pom.xml` or `build.gradle`:

```yaml
- name: Build production JAR
  run: ./mvnw -B -ntp -DskipTests package

- name: BootUI diagnostics
  uses: jdubois/boot-ui@v<version>
  env:
    SPRING_DATASOURCE_URL: jdbc:postgresql://127.0.0.1:5432/appdb
    SPRING_DATASOURCE_USERNAME: appuser
    SPRING_DATASOURCE_PASSWORD: ${{ secrets.DB_PASSWORD }}
    STRIPE_API_KEY: ${{ secrets.STRIPE_API_KEY }}
  with:
    mode: docker
    app-env: STRIPE_API_KEY
```

Replace `v<version>` with the signed release tag once published. When `app-jar` is omitted in `mode: docker`, the Action
finds the single repackaged archive under `target/` or `build/libs/` automatically (set `app-jar: service/target/my-app-*.jar`
in multi-module builds), verifies the matching signed `bootui-cli` release, and enforces `METADATA_ONLY` exposure via
highest-precedence command-line arguments.

With `mode: auto`, an explicit `app-command` other than `auto` takes precedence and selects `jar`. Otherwise,
any of `app-jar`, `app-env`, or `runner-image` selects `docker`. With none of those inputs, it selects `jar` for a workspace
that declares BootUI or Quarkus, or `docker` for a built Spring Boot archive with a running Linux Docker daemon.
Otherwise it fails. Use `mode: jar` for Quarkus,
`@SpringBootTest` / `@QuarkusTest`, or runners without Linux containers.

## Reports and failures

An assessment writes `bundle.json`, `summary.md`, `junit.xml`, and `sarif.json`. The Action adds the Markdown summary
to the GitHub job summary. The default `run` phase uploads only those bounded reports; the advanced phases leave artifact
upload to the caller. Uploading JUnit XML alone does not create a native GitHub test-results dashboard.

`bootui ci assess --baseline <file>` (and `--write-baseline <file>`) compares findings across runs using
SHA-256 fingerprints (`new`, `present`, `fixed`, `inconclusive`). An absent runtime finding is marked `fixed` only when
its owner route or method was exercised in a complete window, and an absent static advisor finding is marked `fixed`
only when that advisor assessed the whole application; unexercised owners, skipped advisors, and incomplete windows are
marked `inconclusive` and stay in an updated baseline. `bootui ci check --baseline <file>` revalidates baselined bundles
offline against the exact baseline digest.

`sarif.json` is a SARIF 2.1.0 projection of the sanitized bundle, so it holds the same facts as the Markdown summary: one
result per retained rule summary, with the rule ID, a level from the severity (`error` for CRITICAL and HIGH, `warning`
for MEDIUM, `note` for LOW and INFO), the advisor, the count, and whether the severity meets the advisor's `failOn`.
Security-advisor rules also carry a GitHub `security-severity`. A skipped optional advisor and each assessment error are
tool execution notifications, and a NOT_ASSESSED report is an unsuccessful run, so an empty result list never reads as a
pass. **This is a downloadable SARIF report, not a GitHub code-scanning integration.** The Action does not call
`upload-sarif`. The bundle retains no source files, routes, or finding text, so results have no physical location and
must not be advertised as GitHub file annotations. No source path or line is invented. A runtime-gate violation of
`request-input-in-sink` names up to five call sites (`Class#method`) as SARIF logical locations, and every runtime-gate
rule carries its CWE and OWASP Top 10 category (`cwe`, `owasp`, and `external/cwe/...` tags). Advisor findings carry no
CWE or OWASP mapping, because advisor reports do not provide one. Runtime observations have no assigned
`security-severity`: their SARIF `error` level reflects the selected CI policy, not measured exploitability or a CVSS
score. Their CWE/OWASP labels identify related categories, not confirmed vulnerabilities. Run properties explicitly
state `sourceLocations: UNAVAILABLE` and `workloadAttribution: UNVERIFIED`. When Runtime Insights
context is collected (`CAPTURED` or `PARTIAL`), `runs[0].properties` also carries `routesNotExercised`, `checksNotRun`,
and `eventsDropped`, and emits a `note`-level `BOOTUI-RUNTIME-COVERAGE` notification whenever any of those counts is
non-zero without creating a SARIF result or changing the gate.

If attachment failed, pass its original result to assess. Assessment then avoids scans and stale witnesses and writes
a minimal `ATTACH_FAILED` report. CLI setup/report failures use a separate fresh `<output-dir>.action-error` directory,
never overwrite existing evidence, and remain failures. Use the Action's returned `report-dir` when uploading.

An application-start failure produces `APP_START_FAILED`; CLI setup and start failures do not imply that the target
was clean. The default `run` phase executes the test command even if CLI setup, application start, or attachment fails,
but never scans after a failed attachment. A failed workload stays a failed job even if the later assessment passes.
The Action starts the process from `app-command` in a fresh process group and stops only that group. For
`app-command: none`, the caller remains responsible for starting and stopping the application. Assessment and upload
use `!cancelled()`; bounded cleanup of the owned process uses `always()`.
Cancellation or a hard runner timeout can still prevent collection and upload.

## Maven and Gradle profiles

`app-command: auto` activates Maven profile `bootui-ci` when the POM declares BootUI. It also activates one
unambiguous root-POM profile containing the Spring starter or Quarkus extension, such as a `dev` profile. A profile
is not selected merely because of its name. Namespace-aware inspection includes selected-profile properties and
dependency management, but dependency management alone, test/plugin dependencies, and comments do not establish
runtime availability. A direct optional dependency still counts.

Existing Maven profile options and activation rules retain the original launch command with a notice; custom parent,
settings, or multi-module models should use an explicit `app-command`. Multiple unconfigured candidate profiles fail
with explicit-command guidance. Inferred development profiles apply only to startup: `test-command: auto` retains
plain `verify`, or `-Pbootui-ci verify` for the established CI convention. Use an explicit workload for other flags.
Gradle behavior is unchanged: for a Gradle build using the documented `dev` project property, use
`app-command: ./gradlew --no-daemon bootRun -Pdev` (or `quarkusDev`).

When automatic selection is not possible, pass the command explicitly, for example
`app-command: ./mvnw -B -Pdev spring-boot:run` (`quarkus:dev` for Quarkus).

For example, a multi-module project can set a custom startup and workload explicitly:

```yaml
with:
  app-command: ./mvnw -pl service spring-boot:run
  test-command: ./mvnw -pl integration-tests verify
```

A dedicated Maven `bootui-ci` profile containing the dependency is the predictable CI alternative; it does not replace
your local development profile. Maven `-Pdev` selects build dependencies, not Spring's runtime profile.
The Action enables BootUI and its CLI endpoint through environment settings, but cannot load an absent dependency.

Composite substeps have readable operation names such as **Start application** and **Assess application**.
Expanded raw logs still show the underlying scripts. Readiness failures show process/HTTP status without publishing
response bodies or application logs.

If startup times out, run the exact command locally and check `http://127.0.0.1:8080/bootui/api/cli` (adjust the port/path).
Check dependency inclusion and the API path before increasing the timeout. A live process or a 404 alone does not
establish that BootUI is configured. Raw application logs are intentionally not uploaded.

::: details Profiles with the BootUI 2.4.0 Action

Automatic profile selection, `cli-jar`, and the named Action steps arrived in BootUI 2.5.0. The `v2.4.0` Action
activates only Maven profile `bootui-ci`, and its version discovery cannot resolve a version property declared inside
another profile. If you still use it and your BootUI dependency is inside `dev`, pass both explicitly:

```yaml
- name: BootUI diagnostics
  uses: jdubois/boot-ui@v2.4.0
  with:
    bootui-version: '2.4.0'
    app-command: ./mvnw -B -Pdev spring-boot:run
```

Keep the application's BootUI dependency and CLI version aligned. Upgrading to BootUI 2.5.0 or later removes the need
for this workaround.

:::

::: details GPG owner-trust warning

`Good signature` followed by an owner-trust warning is not a failed verification. The Action checks the signature
against the pinned BootUI release signing fingerprint. GPG separately warns that its temporary keyring has no personal
trust certification for the key's owner. Do not disable signature verification or mark arbitrary keys as trusted.

:::

::: details Collection limits and sanitized content

Live assessment has a three-minute total budget, a configurable per-request timeout, a 2 MiB response limit,
20,000 retained details, and 1,000 detail pages. The application also enforces its own
`bootui.cli.execution-timeout` (30 seconds by default); configure it if selected scans need longer.

The Markdown summary retains at most 50 rule summaries, with threshold-meeting findings first and an omission count
for additional retained rules. Reports contain rule IDs, severity and counts, not free-form application finding prose.
Every retained violation detail must be a JSON string. A malformed value on any page makes the assessment
`NOT_ASSESSED` with `DETAIL_PAGE_INCONSISTENT` when the advisor is required, or skips an optional advisor with that reason.
GitHub log masking is not a substitute for report sanitization. Protect artifact access and retention independently.

:::

## Runtime Insights

Add `"runtimeContext": { "includeInsights": true }` to request a bounded, report-only Runtime Insights snapshot.
Omitting it, or setting it to false, makes no extra request. Runtime observations never change the advisor verdict
unless the policy names them in `failOnObservations` ([runtime gate](#runtime-gate)).

The optional read has a ten-second bound and preserves time for the final target identity check. `PARTIAL`,
`UNAVAILABLE`, `ERROR`, and `NOT_COLLECTED` do not imply zero activity or a passing workload. The report retains aggregate
coverage and at most 20 default-listed observation summaries, not routes, request IDs, application prose, or suggestions.
Workload attribution remains `UNVERIFIED`: the observed process identity and counts do not prove that your tests exercised it.
Without a runtime gate, JUnit output remains advisor-only.

### Runtime gate

To fail the assessment on a runtime security observation, name it in `failOnObservations`:

```json
"runtimeContext": {
  "includeInsights": true,
  "failOnObservations": [
    "anonymous-success-on-restricted-route",
    "anonymous-data-reach",
    "request-input-in-sink"
  ]
}
```

| Kind | Source | Needs |
| --- | --- | --- |
| `anonymous-success-on-restricted-route`, `anonymous-data-reach` | [Runtime Insights](../features/runtime-insights.md) | `includeInsights: true`; a workload that sends anonymous requests to restricted routes |
| `request-input-in-sink` | the [BootUI agent](../features/java-agent.md#the-security-sinks-sensor)'s `security-sinks` sensor | the target started with the `-javaagent`, `bootui.agent.sensors` including `security-sinks`, `bootui.agent.security-sinks.request-values=true`, and a workload such as your tests or a DAST scan |

The assessment reads each named kind separately (`anonymous-data-reach` is not in the default listing, and sink rows
come from Side Effects). **Attach before sending the workload to a fresh application instance.** For gated policies,
attachment takes bounded, read-only start snapshots and records only sanitized gate readiness in the witness.
Pre-existing request evidence cannot satisfy a later gate: it produces `PREEXISTING_EVIDENCE`, not a pass.
Use a new JVM for each gated assessment; request-value holder counters survive clearing rows and application reloads.
An unavailable or incomplete source at attachment remains not assessed; fix its configuration and attach again.
Policies without `failOnObservations` make no start-snapshot requests and retain their existing witness format.

The assessment judges each named kind:

| Result | When |
| --- | --- |
| `VIOLATION` | The run recorded at least one observation of the kind, or one confirmed request-input sink row (SQL text, command, file path, outbound URL, expression, template, or JNDI lookup; the sensor's JDK checks do not count); the assessment fails with exit code `3`. |
| `PASS` | The start snapshot established an empty evidence floor, then the named check positively ran with complete evidence and recorded nothing. |
| `NOT_ASSESSED` | Evidence predates attachment, the source was unavailable or incomplete, capture dropped records, the check did not positively run, matching checked no sink, or the target is too old to establish completeness. The assessment reports `RUNTIME_GATE_INCOMPLETE` and exits `1`. |

The anonymous-access checks rely only on requests an authorization decision proved anonymous, so a workload without
anonymous requests to restricted routes leaves them insufficient: not assessed, not passed. The bundle's
`runtimeContext.gate` keeps each kind's result, reason, affected count, and, for a sink violation, up to five
application call sites (`Class#method`), never routes, tables, parameter names, values, or sentences; the summary, a `runtime:<kind>` JUnit test case, and a SARIF result per violation report the same
facts, and offline checks re-validate them against the policy.

::: details Diagnosing an incomplete gate

| Reason | What to change |
| --- | --- |
| `PREEXISTING_EVIDENCE` | Start a fresh application and attach before its workload; clearing rows does not reset JVM counters. |
| `UNAVAILABLE`, `SENSOR_NOT_RECORDING`, `REQUEST_VALUES_OFF` | Enable the required panel, journal, sensor and matching before attachment; wait for agent installation. |
| `NO_REQUESTS`, `NO_REQUEST_VALUES`, `NO_SINK_CHECKS`, `CHECK_NOT_RUN`, `CHECK_NOT_EVALUATED` | Exercise relevant anonymous requests or requests with supported query/path values reaching a recorded sink. Tests running in another JVM do not exercise this target. |
| `PARTIAL_CAPTURE`, `PARTIAL`, `INSUFFICIENT`, `UNCONFIRMED`, `OMITTED` | Reduce capture pressure or run a sufficient bounded workload. Lost, truncated, excluded or unconfirmed evidence cannot establish a clean result. |
| `UNSUPPORTED`, `ERROR` | Use a compatible target exposing positive check metadata and complete counters; inspect its local configuration. |

`get_runtime_insights.completeWindow` must confirm that no journal event was evicted, dropped or cleared, and recording
was never paused, even if it has since resumed.
`get_runtime_insights.evaluatedChecks` positively names fully evaluated checks. Missing an observation and missing
a `checksNotRun` entry alone are not evidence of success. `get_side_effects.requestValueChecks` counts actual sink-text
checks; holding values is not sufficient. `requestValueChecksSkipped` includes capture bounds, truncated/overflowed
matching, dropped publication and ownership gaps, with `-1` for unavailable counters. Recording clears, claim
replacement and sink-sensor discontinuities also leave this count positive; removing rows cannot restore a clean gate.
Values shorter than the sensor's documented four-character matching minimum are out of scope, not capture loss.
Matches still awaiting route attribution remain unconfirmed rather than appearing absent.

:::

These are **observation-policy gates**, not vulnerability verdicts or proof of coverage. Unchanged input can
legitimately reach a sink; investigate its use and context before diagnosing injection. A pass covers only the retained,
supported evidence, not all routes, request inputs or exploit classes. BootUI does not generate payloads, attest that
the caller's tests produced the traffic, or suppress existing findings through a baseline. Start with a dedicated,
non-release-blocking CI job before adopting these gates as required checks.

## Offline rechecking

Keep the original assessment ID and exact policy independently of the bundle. Then run:

```bash
java -jar "$BOOTUI_CLI_JAR" ci check \
  --input reports/bundle.json \
  --assessment-id "$BOOTUI_ASSESSMENT_ID" \
  --policy ci/bootui-policy.json
```

A changed policy, wrong identity, malformed bundle, or incomplete evidence fails validation. The policy must match
byte-for-byte, including whitespace. The same exit codes apply. This is evidence consistency checking, not workload
attestation or a baseline comparison.

## Safety and supported environments

Both CLI and app must run on the same runner, using an explicit literal loopback URL. Bind the application itself to
loopback too: the CLI cannot verify the listener's interface. Do not expose BootUI on a deployed application or cross a
Docker service-container network boundary.

Use an opt-in diagnostic dependency/profile, metadata-only exposure, a fresh empty dismissal store, and only the
panels needed by your policy. Keep the dependency out of the production artifact.
Quarkus BootUI endpoints exist only in DEV/TEST, not NORMAL production mode.

Framework collection requires a filesystem provider supporting `SecureDirectoryStream`, including the Linux runner
used in the recipes; common Windows providers fail closed. Keep its evidence root outside cleanable build output and
Quarkus watched paths. Run the final gate only after all producers exit; retain the plan digest outside their writable
root. A missing, filtered, crashed, duplicate, or unfinished expected window must fail.

Secure path handling is not a defense against a hostile shared filesystem. Protect the evidence directory, runner,
job permissions, and artifacts. No plan, witness, or report hash proves workload attribution.

The reports do not provide source-line annotations or register test-framework hooks automatically.
