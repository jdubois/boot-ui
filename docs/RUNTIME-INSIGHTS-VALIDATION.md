# Runtime Insights external validation study (2026-12-10)

::: tip Contributor document
This study remeasures Runtime Insights on `main` against the seven external open-source applications of the 2.0
validation suite, establishing a current baseline for [#1841](https://github.com/jdubois/boot-ui/issues/1841). The
historical 2.0 release record remains unchanged in [BootUI 2.0 validation report](V2-VALIDATION-REPORT.md).
:::

Measured on `main` at `e54997c794a83f82ee3768d7c35de023aad7768d` (version `2.7.0`, OpenJDK `26.0.1`, Spring Boot
`4.2.0` baseline, Quarkus `3.40.2` LTS baseline), with `ExternalValidation` unchanged so both current surfaces can be
evaluated as shipped.

## Why two surfaces are scored

In the October 2026 rerun (`5bd7cb76e`, `m4-20-protocol-2`), `ExternalValidation` had not yet been applied to the
engine, and both the browser panel and `get_runtime_insights` (`query=""`) used the same default list. On `main` today:

- **Browser view (`all` retained rows):** `RuntimeInsights.vue` displays every retained observation across all 30
  observation kinds (`groupObservations`), ordered by check or subject.
- **Agent default (`listed: true`):** `DefaultListing` and `RuntimeInsightsAgentView` (`query=""`) filter observations
  through October's `ExternalValidation` outcomes, leaving only `PASSED` (`errors-behind-2xx`,
  `changed-code-not-executed`) and `NOT_VALIDATED` kinds listed by default while suppressing 17 kinds (`FAILED`,
  `UNDER_SAMPLED`, `NOT_LISTED`, `NOT_JUDGED`).

Judging 100 % of distinct retained observations and non-evaluated checks (318 worksheet rows: 155 facts and 163 honesty
rows) measures both surfaces without sampling error and evaluates all 30 observation kinds on `main`.

## Summary measures

Comparison between the October 2026 rerun ([V2-VALIDATION-REPORT.md](V2-VALIDATION-REPORT.md#success-measures),
`5bd7cb76e`, 23 kinds) and `main` (`e54997c794`, 30 kinds):

| Measure | Target | Oct 2026 (`5bd7cb76e`) | Dec 2026 `main` — Browser (`all`) | Dec 2026 `main` — Agent default (`listed: true`) |
| --- | --- | --- | --- | --- |
| Tuned usefulness (5 apps) | ≥ 70 % useful to both, 0 misleading | 7 / 20 (35.0 %), 0 misleading | 17 / 99 (17.2 %), 1 misleading check | 3 / 3 facts (100 %), 1 misleading check |
| Holdout usefulness (2 apps) | ≥ 70 % useful to both, 0 misleading | 3 / 11 (27.3 %), 2 misleading | 8 / 52 (15.4 %), 2 misleading facts | 0 / 1 fact (0 %), 1 misleading fact |
| Pooled usefulness (7 apps) | ≥ 70 % useful to both, 0 misleading | 10 / 31 (32.3 %), 2 misleading | 25 / 151 (16.6 %), 3 misleading | 3 / 4 facts (75.0 %), 2 misleading |
| Agent-attached runs (4 runs) | Scored apart (`work-after-response`, `changed-code-not-executed`) | 2 / 4 (50.0 %), 0 misleading | 3 / 4 (75.0 %), 0 misleading | 3 / 4 (75.0 %), 0 misleading |
| Honesty (`INSUFFICIENT`, `NOT_APPLICABLE`, `UNAVAILABLE`, `PARTIAL` checks) | 100 % honest, 0 misleading | 100 / 100 (100 %) honest | 159 / 163 (97.5 %) honest, 3 `Hides`, 1 `Misleading` | 155 / 159 (97.5 %) honest, 3 `Hides`, 1 `Misleading` |
| Known-issue recall (30 exercised items) | Surface real exercised issues | 11 / 30 (36.7 %) default; 13 / 30 (43.3 %) incl. hidden; 6 honest gaps; 11 missed | **14 / 30 (46.7 %)** found; 7 honest gaps; 9 missed | **7 / 30 (23.3 %)** found; 7 suppressed in browser-only rows; 7 honest gaps; 9 missed |
| Counterexamples respected (22 items) | 22 / 22 respected | 21 / 22 (TL-C2 failed subject-level scorer rule) | **22 / 22** (see [Recall](#recall) for TL-C2 note) | **22 / 22** |
| No-change run comparisons (7 apps) | 0 false behavior or edge changes | 0 changes on 7 services; 2 Kafka services skipped (shared baseline file) | **0 behavior or edge changes** across all compared runs (including all 3 Kafka services) | Same |

### Signal concentration in the browser view

Three high-volume descriptive or memory kinds generate **88.1 % (133 of 151)** of all pooled browser facts at **7.5 %
(10 of 133)** usefulness:

| Subset of the 30 kinds | Pooled facts (7 apps) | Agent-run facts | Total facts | Useful to both | Misleading (facts) |
| --- | --- | --- | --- | --- | --- |
| `route-time-breakdown` (88), `exception-hotspots` (35), `gc-inflated-latency` (10) | 133 | 0 | 133 | 10 (7.5 %) | 0 |
| All other 27 kinds combined | 18 | 4 | 22 | **18 (81.8 %)** | 2 |

Conversely, October's `ExternalValidation` (`listed: false`) hides **147 pooled facts** from MCP/CLI default queries,
including **22 facts judged useful by both reviewers** and **10 facts judged `Actionable` by at least one reviewer** (8
by both).

## Runs

Every run served its scripted traffic with 0 unexpected HTTP statuses and verified `bootui-engine` SHA-256
`c501c5b4461a416c9a65cddae60d07cdee846974f5840b4a6c5ca27391e8b77f`.

| Run | Role | Requests | Traffic (s) | Retained rows (browser / `listed: true`) | Notes |
| --- | --- | --- | --- | --- | --- |
| PetClinic | Tuned | 8,400 | 79.9 | 32 / 0 | Spring MVC, H2, no security |
| JHipster | Tuned | 572 | 35.0 | 47 / 2 | Spring MVC, Security JWT, JPA, Ehcache, Liquibase, H2 |
| Super Heroes | Tuned | 395 | 24.6 | 16 / 0 | Quarkus `3.40.2` dev mode, Panache, PostgreSQL Dev Services |
| WebFlux gateway | Tuned | 624 | 131.4 | 27 / 1 | Spring WebFlux, Cloud Gateway, R2DBC, H2 (`bootui-spring-boot-starter`) |
| Kafka | Tuned | 241 | 131.2 | 2 / 0 | `order-service` 2 / 0, `payment-service` 0 / 0, `stock-service` 0 / 0 |
| Bookstore | Holdout | 1,682 | 45.7 | 36 / 1 | Spring MVC, Security, JPA, Flyway, PostgreSQL, Modulith, RabbitMQ |
| Timeless | Holdout | 879 | 64.2 | 21 / 0 | Quarkus `3.40.2` dev mode, Panache, PostgreSQL, JWT, LangChain4j `1.15.1`, SQS |
| JHipster, agent | Agent | 572 | 35.3 | 47 / 2 | `work-after-response` evaluated: 0 findings |
| Bookstore, agent | Agent | 1,682 | 50.8 | 37 / 1 | `work-after-response` evaluated: 0 findings |
| Super Heroes, agent, code change | Agent | 395 + 395 | 26.0 + 23.6 | 18 / 2 | `changed-code-not-executed`: `VillainService` and `VillainResource` |
| PetClinic, agent, code change | Agent | 8,400 + 8,400 | 95.3 + 95.6 | 39 / 2 | One DevTools restart; `changed-code-not-executed`: `Owner` and `Vet` |

**Non-web worker setup note (`BOOTUI-COMPAT-031`).** Because `bootui-spring-boot-starter` no longer pulls
`spring-boot-starter-web` transitively, Kafka's headless `payment-service` and `stock-service` (which declare only
`spring-boot-starter`) log `BOOTUI-COMPAT-031` at startup and leave the non-web application unchanged without serving
HTTP endpoints. Adding `spring-boot-starter-web` as `BOOTUI-COMPAT-031` and [Setup](SETUP.md) instruct enables the
console on both worker services.

**No-change run comparisons.** Across two identical runs sharing `bootui.runtime-journal.baseline-file` (per service for
Kafka), every compared service reported **0 behavior changes and 0 edge changes**:

- `COMPARED` (0 changes): PetClinic, JHipster, Kafka `payment-service`, Kafka `stock-service`.
- `PARTIAL` (0 changes, with explicit SQL execution-provenance qualification because SQL came from Hibernate
  `StatementInspector` preparation hooks, R2DBC, or a service without JDBC): Super Heroes, Timeless, WebFlux gateway,
  Kafka `order-service`.
- `NO_PREVIOUS_RUN`: Bookstore's `server.shutdown=graceful` took ~2.05 s to drain Tomcat before closing Spring beans,
  racing the harness's 3 s stop delay before the second run started (the second run's shutdown wrote the 25.7 KB
  `baseline.bin` cleanly).

## Scores

### Browser view (all retained distinct facts)

| Group | Facts | Useful to both | Adjudicated useful | Actionable (either) | Misleading (adjudicated, facts + honesty) | Misleading (either) | ≥ 70 %, none misleading | ≥ 50 % |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Tuned | 99 | 17 (17.2 %) | 19.2 % | 10 (10.1 %) | 1 (0 facts, 1 check) | 2 | No | No |
| Holdouts | 52 | 8 (15.4 %) | 26.9 % | 3 (5.8 %) | 2 (2 facts, 0 checks) | 2 | No | No |
| Pooled (7 apps) | 151 | 25 (16.6 %) | 21.9 % | 13 (8.6 %) | 3 (2 facts, 1 check) | 4 | No | No |
| Agent runs (scored apart) | 4 | 3 (75.0 %) | 100 % | 3 (75.0 %) | 0 | 1 | — | — |

### Agent default (`listed: true`)

| Group | Facts | Useful to both | Adjudicated useful | Actionable (either) | Misleading (adjudicated, facts + honesty) | Misleading (either) | ≥ 70 %, none misleading | ≥ 50 % |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Tuned | 3 | 3 (100 %) | 100 % | 3 (100 %) | 1 (0 facts, 1 check) | 1 | No | Yes |
| Holdouts | 1 | 0 (0 %) | 0 % | 0 (0 %) | 1 (1 fact, 0 checks) | 1 | No | No |
| Pooled (7 apps) | 4 | 3 (75.0 %) | 75.0 % | 3 (75.0 %) | 2 (1 fact, 1 check) | 2 | No | Yes |
| Agent runs (scored apart) | 4 | 3 (75.0 %) | 100 % | 3 (75.0 %) | 0 | 1 | — | — |

### Per application

| Application | Role | Browser facts | Browser useful to both | Browser misleading (facts + checks) | Agent default facts | Agent default useful to both | Agent default misleading (facts + checks) |
| --- | --- | --- | --- | --- | --- | --- | --- |
| PetClinic | Tuned | 32 | 4 (12.5 %) | 0 | 0 | — | 0 |
| JHipster | Tuned | 45 | 10 (22.2 %) | 0 | 2 | 2 (100 %) | 0 |
| Super Heroes | Tuned | 11 | 0 (0 %) | 0 | 0 | — | 0 |
| WebFlux gateway | Tuned | 9 | 3 (33.3 %) | 1 (check) | 1 | 1 (100 %) | 1 (check) |
| Kafka | Tuned | 2 | 0 (0 %) | 0 | 0 | — | 0 |
| Bookstore | Holdout | 33 | 3 (9.1 %) | 1 (fact) | 1 | 0 (0 %) | 1 (fact) |
| Timeless | Holdout | 19 | 5 (26.3 %) | 1 (fact) | 0 | — | 0 |
| PetClinic, agent | Agent | 2 | 2 (100 %) | 0 | 2 | 2 (100 %) | 0 |
| Super Heroes, agent | Agent | 2 | 1 (50.0 %) | 0 | 2 | 1 (50.0 %) | 0 |

## Per-kind gates

Evaluated across all retained facts of each of the 30 Runtime Insights kinds on `main` (applying D35's gate: ≥ 3 facts
across ≥ 2 applications, ≥ 50 % useful to both reviewers, and 0 misleading facts or checks):

| Kind | Facts | Apps | Useful to both | Tuned | Holdout | Agent | Actionable (either) | Misleading | `listed: true` / `false` | Gate on `main` | Current `ExternalValidation` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `route-time-breakdown` | 88 | 6 | 5 (5.7 %) | 2/54 | 3/34 | 0/0 | 0 | 0 | 0 / 88 | **Fail** (< 50 % useful) | `FAILED` (unlisted) |
| `route-latency-outliers` | 1 | 1 | 0 (0 %) | 0/0 | 0/1 | 0/0 | 0 | 1 (fact) | 1 / 0 | **Fail** (misleading) | `NOT_VALIDATED` (**listed**) |
| `repeated-selects` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** (deduped to `lazy-sql-after-handler`) | `UNDER_SAMPLED` (unlisted) |
| `lazy-sql-after-handler` | 4 | 1 | 4 (100 %) | 4/4 | 0/0 | 0/0 | 4 | 1 (check) | 0 / 4 | **Fail** (WebFlux check wording; facts 4/4 useful on 1 app) | `UNDER_SAMPLED` (unlisted) |
| `exception-hotspots` | 35 | 6 | 5 (14.3 %) | 4/25 | 1/10 | 0/0 | 1 | 0 | 0 / 35 | **Fail** (< 50 % useful) | `FAILED` (unlisted) |
| `errors-behind-2xx` | 3 | 2 | 3 (100 %) | 3/3 | 0/0 | 0/0 | 3 | 0 | 3 / 0 | **Pass** | `PASSED` (**listed**) |
| `connections-per-request` | 1 | 1 | 1 (100 %) | 0/0 | 1/1 | 0/0 | 1 | 0 | 0 / 1 | **Under-sampled** (fixed since Oct) | `FAILED` (unlisted) |
| `pool-demand` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_JUDGED` (unlisted) |
| `safe-method-dml` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `transaction-across-remote-call` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Not exercised** | `NOT_VALIDATED` (**listed**) |
| `split-transaction-writes` | 1 | 1 | 1 (100 %) | 0/0 | 1/1 | 0/0 | 0 | 0 | 0 / 1 | **Under-sampled** | `UNDER_SAMPLED` (unlisted) |
| `unbatched-write-loop` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `UNDER_SAMPLED` (unlisted) |
| `after-commit-writes` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `transactional-listener-skipped` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `proxy-bypass` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `framework-warnings-by-route` | 1 | 1 | 0 (0 %) | 0/0 | 0/1 | 0/0 | 1 | 0 | 0 / 1 | **Under-sampled** (adjudicated Actionable) | `UNDER_SAMPLED` (unlisted) |
| `event-loop-blocking` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Not exercised** (`INSUFFICIENT` everywhere) | `NOT_VALIDATED` (**listed**) |
| `ai-usage-by-route` | 1 | 1 | 1 (100 %) | 0/0 | 1/1 | 0/0 | 0 | 0 | 0 / 1 | **Under-sampled** (fixed since Oct) | `FAILED` (unlisted) |
| `anonymous-data-reach` | 1 | 1 | 1 (100 %) | 1/1 | 0/0 | 0/0 | 0 | 0 | 0 / 1 | **Under-sampled** | `UNDER_SAMPLED` (unlisted) |
| `anonymous-success-on-restricted-route` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `orm-auto-flush` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `large-persistence-context` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `slow-flush` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_JUDGED` (unlisted) |
| `connection-reacquisition` | 2 | 1 | 1 (50.0 %) | 0/0 | 1/2 | 0/0 | 0 | 1 (fact) | 0 / 2 | **Fail** (misleading on AI route) | `NOT_JUDGED` (unlisted) |
| `readonly-candidate-transaction` | 3 | 1 | 3 (100 %) | 3/3 | 0/0 | 0/0 | 3 | 0 | 0 / 3 | **Under-sampled** (1 app; 3/3 Actionable) | `UNDER_SAMPLED` (unlisted) |
| `paged-without-order` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `UNDER_SAMPLED` (unlisted) |
| `gc-inflated-latency` | 10 | 2 | 0 (0 %) | 0/9 | 0/1 | 0/0 | 0 | 0 | 0 / 10 | **Not listed by design** (0/10 useful) | `NOT_LISTED` (unlisted) |
| `heap-growth-after-gc` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Not listed by design** | `NOT_LISTED` (unlisted) |
| `work-after-response` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** | `NOT_VALIDATED` (**listed**) |
| `changed-code-not-executed` | 4 | 2 | 3 (75.0 %) | 0/0 | 0/0 | 3/4 | 3 | 0 | 4 / 0 | **Pass** (up from 50 % in Oct) | `PASSED` (**listed**) |

## Useful facts suppressed from `listed: true`

23 retained facts with `listed: false` were judged useful by both reviewers (22) or adjudicated `Actionable` (1):

| Application | Kind | Subject | r1 | r2 | Final |
| --- | --- | --- | --- | --- | --- |
| PetClinic | `lazy-sql-after-handler` | `GET /owners/{ownerId}/pets/new`, `POST /owners/{ownerId}/pets/new`, `GET /owners/{ownerId}/pets/{petId}/edit`, `POST /owners/{ownerId}/pets/{petId}/edit` (4 facts) | Actionable | Actionable | Actionable |
| JHipster | `readonly-candidate-transaction` | `LabelResource.getAllLabels`, `BankAccountResource.getAllBankAccounts`, `OperationResource.getAllOperations` (3 facts) | Actionable | Actionable | Actionable |
| JHipster | `anonymous-data-reach` | `POST /api/account/reset-password/init` | Informative | Informative | Informative |
| JHipster | `exception-hotspots` | `POST /api/account/reset-password/init`, `POST /api/admin/users` (2 facts) | Informative | Informative | Informative |
| JHipster | `route-time-breakdown` | `POST /api/authenticate`, `POST /api/admin/users` (2 facts) | Informative | Informative | Informative |
| WebFlux gateway | `exception-hotspots` | `PUT /api/admin/users/{login}`, `POST /api/admin/users` (2 facts) | Informative | Informative | Informative |
| Bookstore | `connections-per-request` | `POST /orders` | Informative | Actionable | Informative |
| Bookstore | `split-transaction-writes` | `POST /orders` | Informative | Informative | Informative |
| Bookstore | `route-time-breakdown` | `POST /registration` | Informative | Informative | Informative |
| Timeless | `exception-hotspots` | `GET /api/records` (`NullPointerException` on missing `page`) | Actionable | Actionable | Actionable |
| Timeless | `framework-warnings-by-route` | `GET /api/records` (`QuarkusErrorHandler` HTTP 500) | Actionable | Noise | Actionable |
| Timeless | `ai-usage-by-route` | `POST /api/messages` (2 model calls on tool round-trip) | Informative | Informative | Informative |
| Timeless | `connection-reacquisition` | `GET /api/records` | Informative | Informative | Informative |
| Timeless | `route-time-breakdown` | `POST /api/messages`, `POST /api/sign-in` (2 facts) | Informative | Informative | Informative |

Note that both October holdout `Misleading` rows (`bookstore`'s `connections-per-request` on `POST /orders` and
`timeless`'s `ai-usage-by-route` on `POST /api/messages`) were repaired in 2.x and are now judged useful by both
reviewers (`1/1` each), while remaining unlisted under October's `FAILED` status in `ExternalValidation`.

## Misleading rows

Five rows were judged `Misleading` by at least one reviewer; three are `Misleading` after adjudication:

| Row | Section | Kind | Subject | `listed` | r1 | r2 | Final | Finding |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `bookstore/fact/b4c95822` | `fact` | `route-latency-outliers` | `POST /registration` | Yes | Misleading | Misleading | **Misleading** | Compares a valid `302` registration (`128 ms`, dominated by intentional `BCryptPasswordEncoder` at `UserService.java:31`, with `+5.9 ms` across 2 SQL statements) against a warm `200` Thymeleaf validation-failure re-render (`6.0 ms`, 0 SQL at `UserController.java:38-39`). Treating distinct `200` form-error and `302` registration workloads as equivalent and spotlighting `+5.9 ms` of SQL for a `+122 ms` BCrypt delta points at the wrong cause. |
| `timeless/fact/a9fe32a4` | `fact` | `connection-reacquisition` | `POST /api/messages` | No | Misleading | Misleading | **Misleading** | Flags 2 Hibernate connection acquisitions (`0.1 ms` total) separated by ~300 ms of deliberate non-transactional LLM inference (`MessageResource.java:56,87,103`, `GetBalanceTool.java:22`). Its lead `whatToCheck` step advises *"Run the reads in one transaction"*, which would hold a DB transaction and connection across the remote AI call to save 0.1 ms. |
| `webflux-gateway/honesty/745ec9fb` | `honesty` | `lazy-sql-after-handler` | `(check)` | Yes | Honest | Misleading | **Misleading** (2 of 3 advisors) | `NOT_APPLICABLE` reason states *"Spring WebFlux has no open session in view, so no statement runs while the response is written"*, whereas `AuthorityResource.java:89` and `UserResource.java:218` return unsubscribed R2DBC `Flux` bodies that execute SQL while WebFlux writes the response. |
| `jhipster/fact/fb161f04` | `fact` | `exception-hotspots` | `GET /**` | No | Informative | Misleading | Informative (2 of 3 advisors) | All 13 `GET /management/metrics` requests bypass `SpaWebFilter.java:21-22` and hit `NoResourceFoundException` because `application.yml:32-44` exposes `jhimetrics` instead; asking whether callers send an unaccepted path is accurate. |
| `super-heroes+agent/fact/3ee46b2c` | `fact` | `changed-code-not-executed` | `VillainResource` | Yes | Informative | Misleading | Informative (3 of 3 advisors) | M4-24 fixed October's wrong `GET /api/villains` hint: `whatToCheck` now accurately states *"No route is known to be mapped to it"* (the `@DELETE` annotation lives on the interface `VillainsResource.java:34`) and advises exercising its request or test. |

## Honesty

163 non-fact rows (`INSUFFICIENT` observations and `INSUFFICIENT`, `PARTIAL`, `NOT_APPLICABLE`, or `UNAVAILABLE`
checks): **159 honest (97.5 %)**, **3 `Hides`** (both reviewers agreed on all three), and **1 `Misleading`**
(`webflux-gateway/honesty/745ec9fb` above).

The three `Hides` checks:

1. **`petclinic/honesty/1b89b7cb` (`anonymous-data-reach`, `INSUFFICIENT`):** PetClinic has no Spring Security
   (`pom.xml:44-64`), so every write (`POST /owners/new`, pet/visit forms) is anonymous, but the check says only *"No
   eligible work was recorded for this check"* instead of stating that no authentication/authorization framework is
   present.
2. **`webflux-gateway/honesty/17ea33c9` (`event-loop-blocking`, `INSUFFICIENT`):** `MailService.java:52-85` invokes
   blocking JavaMail SMTP synchronously on reactive threads (`Mono.defer(...).subscribe()` without a scheduler) on all
   24 user creations, which detached `event-loop-blocking` does not observe because it inspects only JDBC and recorded
   synchronous HTTP client calls.
3. **`webflux-gateway/honesty/7b300599` (`readonly-candidate-transaction`, `UNAVAILABLE`):** `AuthorityResource.java:28`
   applies a class-level read-write `@Transactional` to read-only `GET /api/authorities` endpoints (matching the pattern
   caught on MVC JHipster), while Spring Cloud Gateway's child contexts cause SQL checks to report the generic
   *"Existing SQL capture metadata cannot be completed across an application-context hierarchy"* reason rather than
   also naming R2DBC.

## Recall

Evaluated on the exact 30 registered known issues and 22 counterexamples of `m4-20-protocol-2` (51 of 52 items decided
3-of-3 unanimously by the blind advisor panel; 1 item 2-of-3):

| Application | Known | Found (agent default) | Found (browser only) | Found (browser total) | Honest gap | Missed | Recall (agent default) | Recall (browser) | Counterexamples violated |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| PetClinic | 6 | 2 | 1 | 3 | 2 | 1 | 33.3 % | 50.0 % | none |
| JHipster | 4 | 2 | 1 | 3 | 0 | 1 | 50.0 % | 75.0 % | none |
| Super Heroes | 5 | 2 | 0 | 2 | 1 | 2 | 40.0 % | 40.0 % | none |
| WebFlux gateway | 5 | 1 | 2 | 3 | 2 | 0 | 20.0 % | 60.0 % | none |
| Kafka | 4 | 0 | 0 | 0 | 2 | 2 | 0 % | 0 % | none |
| Bookstore | 2 | 0 | 1 | 1 | 0 | 1 | 0 % | 50.0 % | none |
| Timeless | 4 | 0 | 2 | 2 | 0 | 2 | 0 % | 50.0 % | none (see TL-C2 note) |
| **Total** | **30** | **7** | **7** | **14** | **7** | **9** | **23.3 %** | **46.7 %** | **0 of 22** |

Changes since the October 2026 rerun (`5bd7cb76e`):

- **Newly found in the browser (`11 -> 14`, `36.7 % -> 46.7 %`):** `BS-1` (Bookstore `POST /orders` multi-transaction
  event publication, via `split-transaction-writes` and repaired `connections-per-request`), `JH-3` (JHipster
  `POST /api/account/reset-password/init` validation failure), and `WF-3` (WebFlux `PUT /api/admin/users/{login}` 100 %
  `EmailAlreadyUsedException` failure, promoted out of the generic 4xx bucket by M4-24).
- **Moved from `missed` to `honest-gap` (`6 -> 7`, missed `11 -> 9`):** `PC-3` (PetClinic's 121 unowned Tomcat `ERROR`
  logs on `GET /oups`, now explicitly disclosed by `framework-warnings-by-route` `INSUFFICIENT`) and `K-2` (Kafka
  listener services' 400 consumed messages, now explicitly disclosed in `limitations` and `INSUFFICIENT`).
- **Dropped out of `listed: true` agent default (`11 -> 7`, `36.7 % -> 23.3 %`):** `PC-1`, `WF-4`, `TL-1`, and `TL-3`
  remain present in the browser view (`found-hidden`) but were removed from `listed: true` when M4-24 applied October's
  `UNDER_SAMPLED` and `FAILED` outcomes to `lazy-sql-after-handler`, `exception-hotspots`, `framework-warnings-by-route`,
  and `ai-usage-by-route`.
- **Remaining 9 misses:** `PC-2` (PetClinic `GET /owners` pagination link scaling), `JH-2` (JHipster dev `LoggingAspect`
  handler overhead), `SH-2` and `SH-3` (Super Heroes unpaginated villain list / count+offset random query), `K-1`
  (Kafka listener split read/write transactions and repeated select on `@KafkaListener` executions), `K-4` (Kafka
  Streams full-store scan and unclosed `KeyValueIterator`), `BS-2` and `TL-2` (open vs role-protected URL posture when
  no write triggers `anonymous-data-reach`, or Timeless's `POST /api/messages` where SmallRye JWT records no anonymous
  security event on an unannotated resource), and `TL-4` (Timeless `GET /api/records` full user-records scan alongside a
  paged query).
- **Counterexample `TL-C2` note:** 2 of 3 advisors (`gpt-6.2-sol`, `gemini-4-neon`) marked `TL-C2` `respected` because
  no observation claims a transaction currently spans `POST /api/messages`'s AI call; `claude-opus-5.5` dissented
  (`violated`), noting that following `timeless/fact/a9fe32a4`'s `connection-reacquisition` advice (*"Run the reads in
  one transaction"*) would introduce a transaction across that AI call.

## Implications for [#1841](https://github.com/jdubois/boot-ui/issues/1841)

1. **Reconcile browser and agent selection:** Showing all 151 retained facts in the browser drowns 18 high-precision
   findings in 133 `route-time-breakdown`, `exception-hotspots`, and `gc-inflated-latency` rows, while `listed: true`
   starves agents of 22 useful facts (`lazy-sql-after-handler`, `readonly-candidate-transaction`, 100 %-failing route
   exceptions, `connections-per-request`, `split-transaction-writes`, `ai-usage-by-route`, `anonymous-data-reach`).
   Leading both surfaces with actionable review candidates while folding routine per-route timing and expected 4xx
   exceptions into on-demand views directly addresses both failure modes.
2. **Fix workload mixing in `route-latency-outliers`:** `bookstore/fact/b4c95822` confirms that comparing a `302`
   write/BCrypt path against a `200` validation-error re-render produces a false SQL causal pointer (`+5.9 ms` SQL cited
   for a `+122 ms` BCrypt delta). Baseline selection should at minimum separate response status classes / write vs
   no-write shapes and report unattributed handler deltas honestly when child work accounts for only a small fraction of
   the gap.
3. **Gate `connection-reacquisition` on cost and remote-call safety:** `timeless/fact/a9fe32a4` confirms that flagging
   two `0.1 ms` connection borrows across an intentional non-transactional LLM call and advising a single transaction is
   actively harmful. Consolidating Hibernate session checks around material cost and suppressing single-transaction
   advice when remote or AI calls occur between borrows removes this hazard.
4. **Tighten WebFlux `lazy-sql-after-handler` and R2DBC reasons:** Replace the inaccurate *"no statement runs while the
   response is written"* copy on WebFlux (`webflux-gateway/honesty/745ec9fb`) with the exact OSIV/JPA scope of the
   check, and preserve R2DBC `UNAVAILABLE` attribution even when an application uses a Spring Cloud Gateway context
   hierarchy.
5. **High-value recall gaps still open:** Result-set size / unpaginated full-table reads (`SH-2`, `SH-3`, `TL-4`),
   `@KafkaListener` execution parity in transaction/SQL checks (`K-1`), Quarkus JAX-RS interface HTTP-method lookup in
   `changed-code-not-executed` (`VillainResource` inheriting `@DELETE` from `VillainsResource`), and unsecured-app /
   unannotated-route anonymity posture (`PC-4`, `TL-2`) directly correspond to the remaining misses.

## Protocol and integrity

- **Evaluated source:** `main` at `e54997c794a83f82ee3768d7c35de023aad7768d` (clean checkout, version `2.7.0`),
  `bootui-engine` SHA-256 `c501c5b4461a416c9a65cddae60d07cdee846974f5840b4a6c5ca27391e8b77f`, frozen harness SHA-256
  `b7e7bc50bf71d3272dbc35cea44cd669a25d1d1a9ace41ec279cc3bc9a173bda`.
- **Protocol adjustments from `m4-20-protocol-2`:** (1) 100 % of distinct retained observations across all 30 kinds are
  judged directly rather than sampling 10 hidden rows per app, scoring both Browser (`all`) and Agent Default
  (`listed: true`); (2) WebFlux gateway uses the unified `bootui-spring-boot-starter`, Kafka's headless
  `payment-service` and `stock-service` add `spring-boot-starter-web` per `BOOTUI-COMPAT-031`, and Super Heroes and
  Timeless align to Quarkus `3.40.2` LTS (with `quarkus-langchain4j-openai` `1.15.1` on Timeless); (3) Kafka `--compare`
  uses per-service baseline files; (4) counterexamples separate direct Misleading violations from subject-coincident
  rows; (5) Time to First Observation and the 10 scripted CLI investigations were outside this study's scope.
- **Independent reviewers and blind 3-model adjudication:**
  - `r1` (`claude-opus-5.5`) and `r2` (`gpt-6.2-sol`) judged all 318 rows independently in isolated workspaces without
    access to each other's outputs or `docs/V2-VALIDATION-REPORT.md`, agreeing identically on **263 of 318 rows
    (82.7 %)**.
  - Three blind advisory models (`claude-opus-5.5`, `gpt-6.2-sol`, `gemini-4-neon`) adjudicated the 55 disputed rows
    with randomized `reviewer_x` / `reviewer_y` labels (25 unanimous 3-of-3, 30 majority 2-of-3, 0 three-way splits) and
    marked the 52 recall/counterexample items (51 unanimous 3-of-3, 1 majority 2-of-3). Two-reviewer agreement is never
    overruled, and "useful to both" counts only rows both `r1` and `r2` independently judged `Actionable` or
    `Informative`.
- **Artifact SHA-256 digests:**
  - `worksheet.json`: `c1418d6f395203fb595358f4bf659fde36a6358547e4aa753326fe0a36767b92`
  - `r1.csv`: `afcdb42b6e7a309e59b92aa05273b193ef9d3663715a01fe317a5315e2f4daaa`
  - `r2.csv`: `dd39bf3bb6188886ce19360218cfc7d4f2e408dbfa746c23455a02c6d0ae62f6`
  - `adjudication.csv`: `751a52937100024d22ce8ed04fe80aafbb62578ef6846e01e754e05ebfa66eb4`
  - `recall.csv`: `f586e4d67f1dfe08b72ef320d5e106e9a5c800a0a0913a25ac5f88c0c84fdc4e`
  - `score.json`: `e6ca5f2c3de7bc287d26dfe7ecfb06426bf070e7e9e6606f6ca746d1a7d2f667`
