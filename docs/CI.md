# BootUI in CI/CD

**One Action step** for GitHub Actions or [one include for GitLab CI](#add-bootui-to-gitlab-ci).

<!-- bootui-ci:release:start -->
> **Example release: BootUI 2.8.0.** Use a published copy of this same release for the application and CLI. The Action is pinned to this release's signed `v2.8.0` tag. The documentation and starter kit are synchronized during release preparation; a repository can contain them before publication. The documentation website publishes the kit only after the exact CI release is verified as available.
<!-- bootui-ci:release:end -->

## Add BootUI to GitHub Actions <span id="quick-start-github-actions"></span>

On a Linux runner, include BootUI in the started build for [Spring Boot](SETUP.md) or [Quarkus](setup/quarkus.md) ([Maven profile setup](ci/reference.md#maven-and-gradle-profiles)),
then add this step after your usual checkout and Java setup:

<!-- bootui-ci:source:snippets/action.yml.template:start -->
```yaml
- name: BootUI diagnostics
  uses: jdubois/boot-ui@v2.8.0
```
<!-- bootui-ci:source:snippets/action.yml.template:end -->

The Action:

1. Detects and starts your Spring Boot or Quarkus app on loopback.
2. Runs every available local advisor and gates HIGH/CRITICAL findings.
3. Adds a readable Markdown report to the job Summary, uploads reports, and stops the app.

## Add BootUI to GitLab CI

On GitLab 17.9 or later, with the Maven Wrapper and BootUI in a `bootui-ci` profile, add this to `.gitlab-ci.yml`:

<!-- bootui-ci:gitlab:start -->
**Unreleased**: the latest release has no GitLab include. This preview pins a specific commit and its SHA-256 digest.

```yaml
include:
  - remote: 'https://raw.githubusercontent.com/jdubois/boot-ui/3e967b0bd843112bc39b97c62bd22a5d21d4275f/gitlab-ci.yml'
    integrity: 'sha256-5/lDbk1M68DUMoiPGli1OWG3z+croCuqakhZSR3H7t8='
```
<!-- bootui-ci:gitlab:end -->

The job runs on the default branch and in existing merge request pipelines. Spring Boot is the default.
For Quarkus, add `inputs: { framework: quarkus }` alongside `remote`. See [GitLab CI setup](ci/reference.md#gitlab-ci)
for custom policies and the standalone job.

## What appears in GitHub Actions <span id="results"></span>

Open the workflow run's **Summary**. An abbreviated failed assessment looks like this:

```markdown
# BootUI assessment: VIOLATION

| Advisor | Required | Status | Findings | Rules skipped | Reason |
|---|---:|---|---:|---:|---|
| architecture | true | ASSESSED | 1 | 0 | - |
| rest-api | false | ASSESSED | 0 | 0 | - |
| security | false | SKIPPED | 0 | 0 | UNAVAILABLE |

### Retained finding summaries

| Advisor | Rule | Severity | Count | Meets threshold |
|---|---|---|---:|---|
| architecture | ARCH-PKG-001 | HIGH | 1 | yes |
```

| Result | Meaning |
| --- | --- |
| **PASS** | The assessment completed and no finding met the failure threshold. |
| **VIOLATION** | A finding met the threshold; the job fails. |
| **NOT_ASSESSED** | BootUI could not complete a reliable assessment; the job fails. |

The Action also uploads these files for seven days:

- `summary.md` — the Summary shown above.
- `bundle.json` — bounded sanitized machine-readable evidence.
- `junit.xml` — standard JUnit XML for CI test reporters.
- `sarif.json` — location-independent SARIF 2.1.0 rule summaries ([details](ci/reference.md#reports-and-failures)).

::: details Display BootUI as a JUnit test/check

GitHub does not turn uploaded `junit.xml` into a Tests view. To publish one, feed
`${{ steps.bootui.outputs.report-dir }}/junit.xml` to a JUnit reporter with `checks: write` and add `id: bootui` to the BootUI step.
For fork pull requests, use a trusted follow-up workflow because their token is read-only.

For example, with `dorny/test-reporter`:

```yaml
- if: ${{ always() && steps.bootui.outputs.report-dir != '' && (github.event_name != 'pull_request' || github.event.pull_request.head.repo.full_name == github.repository) }}
  uses: dorny/test-reporter@d1b5dff021aa968b288b02285a8bf47471c5928a # v3.2.0
  with:
    name: BootUI diagnostics
    path: ${{ steps.bootui.outputs.report-dir }}/junit.xml
    reporter: java-junit
```
:::

The Action runs six CI-capable local advisors: Architecture, Hibernate, Spring, REST API, Security, and Database.
Architecture is required; stack-specific advisors can be `SKIPPED`. HIGH or CRITICAL findings fail the job.

The policy excludes external vulnerability queries. CI gates advisor findings directly, not the browser's aggregate score.

::: details How startup and `verify` are handled <a id="spring-boot-add-bootui-only-to-the-diagnostic-build"></a><a id="quarkus-development-mode-target"></a><a id="attach-run-assess-and-publish"></a>

The Action uses `./mvnw spring-boot:run` or `./mvnw quarkus:dev` with [Maven profile detection](ci/reference.md#maven-and-gradle-profiles).
For Gradle it uses `./gradlew --no-daemon bootRun` or `./gradlew --no-daemon quarkusDev`.
These commands keep the app running. `mvn verify` builds, tests and exits. The Action does not run it by default.
Add `test-command` when your tests exercise the running app and you want runtime evidence from that workload.

The Action forces literal-loopback networking, metadata-only exposure, an isolated dismissal file, and cleans up only
the process group it created.
:::

### Optional settings

| Input | When to set it |
| --- | --- |
| `mode` | `jar` (default, runs on the runner JVM without Docker), `docker` (runs a built Spring Boot 4 `.jar`/`.war` in `jdubois/bootui-spring-runner` with zero `pom.xml` changes), or `auto` ([Docker mode](ci/reference.md#docker-jar-mode)). |
| `bootui-version` | Pin a version explicitly when the project uses dependency indirection that auto-detection cannot resolve, or when several BootUI versions are present. |
| `app-command` | Set the foreground command for a custom or multi-module start, or use `none` for an application that another step already started and will stop. |
| `test-command` | Run a finite command before assessment, such as `./mvnw verify`; it must exercise the running application when runtime evidence is the goal. Use `auto` for Maven `verify` or Gradle `check`. |
| `startup-timeout` | BootUI needs more than the default 120 seconds to become ready. |
| `url` | Your app uses a different literal-loopback URL, such as `http://127.0.0.1:8081`. |
| `policy` | You want to [select other checks or thresholds](ci/reference.md#policy). |
| `upload-artifact` | Set to `'false'` if you do not want the Action to upload the reports. |
| `api-path` | You changed the BootUI API mount from `/bootui/api`. |

When omitted, `bootui-version` uses the Action release in `mode: docker`, or detects exactly one stable `bootui-version` from Maven or Gradle. Managed apps use literal-loopback HTTP (`app-command: none` for external TLS); Quarkus runs in DEV/TEST. See the [CI reference](ci/reference.md#action-phases-and-outputs).

## Optional complete sample <span id="try-a-complete-sample"></span>
The starter kit includes runnable Spring MVC, WebFlux, and Quarkus examples. It is not required for the Action.

<!-- bootui-ci:kit:start -->
[Download the complete starter kit](https://www.julien-dubois.com/boot-ui/ci/bootui-ci-examples.zip). It includes the projects, Maven Wrapper, policies, scripts, and selectable workflow files. Extract it into a new repository to try the example, or copy only the diagnostic configuration and workflow you need into an existing project.
<!-- bootui-ci:kit:end -->

## Troubleshooting

| Symptom | First thing to check |
| --- | --- |
| `POLICY_READ_FAILED` or `INVALID_POLICY` | Check the policy path, file permissions, JSON and [advisor keys](ci/reference.md#policy). |
| `NOT_ASSESSED` or `ATTACH_FAILED` | Check the failure code in the job log or summary, then confirm the app is ready on loopback with its BootUI CLI endpoint enabled. |
| Tests pass but BootUI fails | Open the summary for the failing rule or incomplete required check. |
| The CLI does not recognize `ci` | Use a published CI-capable release, not the older 2.3.0 CLI. |
| The app starts but BootUI never becomes ready | Check the started build's dependency/profile and API path; see [profile setup](ci/reference.md#maven-and-gradle-profiles). |
| `@SpringBootTest` / `@QuarkusTest` starts and stops its own app | <a id="framework-managed-test-lifecycles"></a>Use the [framework-managed test recipe](ci/framework-tests.md). |

An early workflow failure, cancellation, or hard runner timeout can prevent a summary or artifact from being created. Reports contain sanitized diagnostic summaries, not application logs or the attachment witness.
