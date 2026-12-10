# Runtime Insights external validation study (2026-12-10)

::: tip Contributor document
This study remeasures Runtime Insights on `main` against the seven external open-source applications of the 2.0
validation suite for [#1841](https://github.com/jdubois/boot-ui/issues/1841), both before
(`e54997c794`, Study 2 baseline) and after (`b5c6e5f714`, Study 3 after [#1883](https://github.com/jdubois/boot-ui/pull/1883)
Slices 1–4) unifying review-candidate selection and hardening Runtime Insights checks. The historical 2.0 release record
remains unchanged in [BootUI 2.0 validation report](V2-VALIDATION-REPORT.md).
:::

Measured on `main` at `b5c6e5f7142e6170d3c550e7c2ea8f4729bc6808` (tree `edb365d07cdad170a38f86f0f6aefba1d25ea53b`,
version `2.7.0`, OpenJDK `26.0.1`, Spring Boot `4.2.0` baseline, Quarkus `3.40.2` LTS baseline) across all 31
observation kinds, using the same pinned external applications, scripted traffic, two-model blind review panel
(`claude-opus-5.5` and `gpt-6.2-sol`), and three-model blind adjudication panel (`claude-opus-5.5`, `gpt-6.2-sol`, and
`gemini-4-neon`) as Study 2 (`e54997c794`).

## Evolution across the three studies

1. **Study 1 — October 2026 (`5bd7cb76e`, [V2-VALIDATION-REPORT.md](V2-VALIDATION-REPORT.md#success-measures), 23 kinds):**
   Both the browser panel and MCP/CLI shared one unfiltered default list (`10 / 31 = 32.3 %` pooled usefulness, 2
   misleading holdout facts; `11 / 30 = 36.7 %` default recall), following the October 3 pre-tuning draft (`fb4cc07e5`,
   `16 / 116 = 13.8 %` useful, 19 misleading).
2. **Study 2 — December 2026 `main` baseline (`e54997c794`, 30 kinds, pre-[#1883](https://github.com/jdubois/boot-ui/pull/1883)):**
   `RuntimeInsights.vue` showed all retained rows (`25 / 151 = 16.6 %` useful, 2 misleading facts + 1 misleading check),
   while `get_runtime_insights` (`query=""`) filtered by October's `ExternalValidation` (`3 / 4 = 75.0 %` useful, hiding
   22 useful facts and cutting default recall to `7 / 30 = 23.3 %`).
3. **Study 3 — December 2026 `main` after [#1883](https://github.com/jdubois/boot-ui/pull/1883) (`b5c6e5f714`, 31 kinds):**
   Both `RuntimeInsights.vue` and `get_runtime_insights` (`query=""`) share one unified review-candidate default
   (`listed !== false`), while **Show all observations** (`query=all`) exposes all 157 retained facts on demand.

## Summary measures

Comparison across Study 1 (`5bd7cb76e`), Study 2 (`e54997c794`), and Study 3 (`b5c6e5f714`):

| Measure | Target | Study 1: Oct 2026 (`5bd7cb76e`, default) | Study 2: pre-#1883 Browser (`all`) | Study 2: pre-#1883 Agent (`listed: true`) | Study 3: post-#1883 Unified Default (Browser & Agent) | Study 3: post-#1883 Show all (`all`) |
| --- | --- | --- | --- | --- | --- | --- |
| Tuned usefulness (5 apps) | ≥ 70 % useful to both, 0 misleading | 7 / 20 (35.0 %), 0 misleading | 17 / 99 (17.2 %), 1 misleading check | 3 / 3 (100 %), 1 misleading check | **16 / 22 (72.7 %)**, 0 misleading facts (1 check) | 18 / 107 (16.8 %), 0 misleading facts (1 check) |
| Holdout usefulness (2 apps) | ≥ 70 % useful to both, 0 misleading | 3 / 11 (27.3 %), 2 misleading | 8 / 52 (15.4 %), 2 misleading facts | 0 / 1 (0 %), 1 misleading fact | **3 / 4 (75.0 %)**, 0 misleading facts (1 check) | 12 / 50 (24.0 %), 0 misleading facts (1 check) |
| Pooled usefulness (7 apps) | ≥ 70 % useful to both, 0 misleading | 10 / 31 (32.3 %), 2 misleading | 25 / 151 (16.6 %), 3 misleading | 3 / 4 (75.0 %), 2 misleading | **19 / 26 (73.1 %)** (92.3 % adjudicated), **0 misleading facts** (2 checks) | 30 / 157 (19.1 %), **0 misleading facts** (2 checks) |
| Agent-attached runs (4 runs) | Scored apart (`work-after-response`, `changed-code-not-executed`) | 2 / 4 (50.0 %), 0 misleading | 3 / 4 (75.0 %), 0 misleading | 3 / 4 (75.0 %), 0 misleading | **4 / 4 (100 %)**, 0 misleading | **4 / 4 (100 %)**, 0 misleading |
| Honesty (`INSUFFICIENT`, `NOT_APPLICABLE`, `UNAVAILABLE`, `PARTIAL` checks) | 100 % honest, 0 misleading | 100 / 100 (100 %) honest | 159 / 163 (97.5 %) honest, 3 `Hides`, 1 `Misleading` | 155 / 159 (97.5 %) honest, 3 `Hides`, 1 `Misleading` | **150 / 152 (98.7 %)** honest, **0 `Hides`**, 2 `Misleading` | **164 / 166 (98.8 %)** honest, **0 `Hides`**, 2 `Misleading` |
| Known-issue recall (30 exercised items) | Surface real exercised issues | 11 / 30 (36.7 %) default; 13 / 30 (43.3 %) incl. hidden; 6 honest gaps; 11 missed | 14 / 30 (46.7 %) found; 7 honest gaps; 9 missed | 7 / 30 (23.3 %) found; 7 suppressed; 7 honest gaps; 9 missed | **14 / 30 (46.7 %)** default (3-of-3 unanimous) | **18 / 30 (60.0 %)** panel (**16 / 30 = 53.3 %** strict Study 2 parity); 7 honest gaps; 5 missed |
| Counterexamples respected (22 items) | 22 / 22 respected | 21 / 22 (TL-C2 failed subject-level scorer rule) | 22 / 22 (2-of-3 on TL-C2) | 22 / 22 | **22 / 22** (3-of-3 unanimous on TL-C2) | **22 / 22** |
| No-change run comparisons (7 apps, 9 services) | 0 false behavior or edge changes | 0 changes on 7 services; 2 Kafka services skipped | 0 changes on 8 services; Bookstore raced stop delay | Same | **0 behavior or edge changes on all 9 services (all 7 apps)** | Same |

### Key deltas vs. Study 1 (`5bd7cb76e`) and Study 2 (`e54997c794`)

- **Default usefulness crossed the ≥ 70 % target across every split:** Unified default usefulness rose **+40.8
  percentage points** over Study 1 (`32.3 % -> 73.1 %`, `19 / 26` useful to both reviewers and `24 / 26 = 92.3 %`
  adjudicated useful), including **+37.7 points on tuned apps** (`35.0 % -> 72.7 %`) and **+47.7 points on holdouts**
  (`27.3 % -> 75.0 %`, tuned-minus-holdout gap `-2.3` points), and **+56.5 points** over Study 2's unfiltered browser
  view (`16.6 % -> 73.1 %`) while expanding listed coverage from 3 apps (`4` facts) to **6 of 7 apps (`26` pooled + `4`
  agent facts)**.
- **Misleading facts eliminated (`2 -> 0`):** Out of all 161 distinct facts (`30` default-listed and `131` unlisted),
  **0 facts were adjudicated `Misleading`** (`r1` judged 0 of 161 facts `Misleading`; `r2` flagged 3 facts that the
  blind 3-model panel adjudicated `Informative`). Both Study 2 misleading facts (`bookstore` `route-latency-outliers` on
  `POST /registration` and `timeless` `connection-reacquisition` on `POST /api/messages`) and Study 2's WebFlux
  `lazy-sql-after-handler` misleading check were resolved.
- **Agent-attached runs reached 100 % (`4 / 4`):** Quarkus JAX-RS interface mapping inspection (`VillainsResource`'s
  `@DELETE` inherited by `VillainResource`) lifted `changed-code-not-executed` from `50 %` (Study 1) and `75 %` (Study
  2) to **`100 %` (`4 / 4` useful to both reviewers)**.
- **Default recall rose +10.0 points over Study 1 (`36.7 % -> 46.7 %`) and doubled over Study 2's Agent Default
  (`23.3 % -> 46.7 %`):** Detached read-then-save `split-transaction-writes` detection on `@KafkaListener` executions
  surfaced `K-1` and `K-2` on both Kafka consumer services (`payment-service` and `stock-service`, `2 / 2` judged
  `Actionable` by both reviewers, lifting Kafka from `0 %` to `50 %`), alongside default-listed findings on PetClinic
  (`PC-1`), JHipster (`JH-1`, `JH-4`), Super Heroes (`SH-4`, `SH-5`), WebFlux (`WF-2`, `WF-3`, `WF-4`), Bookstore
  (`BS-1`), and Timeless (`TL-1`).
- **Honest `Hides` gaps dropped from `3` to `0`, while uncovering one Quarkus check-copy inaccuracy:** Passive Spring
  authorization detection (`PC-4` on unsecured PetClinic) and R2DBC parent-context SQL attribution (`webflux-gateway`)
  eliminated Study 2's `Hides` rows (`0 / 166` `Hides`). Study 3's blind panel newly identified that Quarkus's
  `lazy-sql-after-handler` `NOT_APPLICABLE` check reason (*"Quarkus scopes the persistence context to the transaction"*)
  is inaccurate on non-transactional read routes (`super-heroes` `TxType.SUPPORTS` and `timeless` `GET /api/records`),
  where Quarkus binds a request-scoped persistence context open through response serialization (`2` honesty rows).

## Runs (Study 3, `b5c6e5f714`)

Every run served its scripted traffic with 0 unexpected HTTP statuses and verified `bootui-engine` SHA-256
`19c6dc3914d7d59ecef82118f5fe658a938ea22d355ef956401e3928315faa2a`.

| Run | Role | Requests | Traffic (s) | Retained rows (`all` / unified default / MCP `limit=8`) | Notes |
| --- | --- | --- | --- | --- | --- |
| PetClinic | Tuned | 8,400 | 77.5 | 38 / 9 / 8 | Spring MVC, H2, no security (`anonymous-*` now honestly `UNAVAILABLE`) |
| JHipster | Tuned | 572 | 34.6 | 47 / 7 / 7 | Spring MVC, Security JWT, JPA, Ehcache, Liquibase, H2 |
| Super Heroes | Tuned | 395 | 24.4 | 16 / 0 / 0 | Quarkus `3.40.2` dev mode, Panache, PostgreSQL Dev Services |
| WebFlux gateway | Tuned | 624 | 129.8 | 27 / 4 / 4 | Spring WebFlux, Cloud Gateway, R2DBC, H2 (`R2DBC` named in SQL `UNAVAILABLE`) |
| Kafka | Tuned | 241 | 131.4 | 4 / 2 / 2 | `order-service` 2 / 0, `payment-service` 1 / 1 (`K-1`), `stock-service` 1 / 1 (`K-1`) |
| Bookstore | Holdout | 1,682 | 45.7 | 34 / 2 / 2 | Spring MVC, Security, JPA, Flyway, PostgreSQL, Modulith, RabbitMQ |
| Timeless | Holdout | 879 | 63.4 | 20 / 2 / 2 | Quarkus `3.40.2` dev mode, Panache, PostgreSQL, JWT, LangChain4j `1.15.1`, SQS |
| JHipster, agent | Agent | 572 | 34.1 | 47 / 7 / 7 | `work-after-response` evaluated: 0 findings |
| Bookstore, agent | Agent | 1,682 | 44.6 | 36 / 2 / 2 | `work-after-response` evaluated: 0 findings |
| Super Heroes, agent, code change | Agent | 395 + 395 | 24.4 + 23.3 | 18 / 2 / 2 | `changed-code-not-executed`: `VillainService` and `VillainResource` (`DELETE /api/villains`) |
| PetClinic, agent, code change | Agent | 8,400 + 8,400 | 87.7 + 88.4 | 43 / 11 / 8 | One DevTools restart; `changed-code-not-executed`: `Owner` and `Vet` |

**No-change run comparisons.** Across two identical runs sharing `bootui.runtime-journal.baseline-file` (per service for
Kafka), **all 9 services across all 7 applications** reported **0 behavior changes and 0 edge changes**:

- `COMPARED` (0 changes): Bookstore, JHipster, Kafka `payment-service`, Kafka `stock-service`.
- `PARTIAL` (0 changes, with explicit SQL execution-provenance or eviction qualification): PetClinic, Super Heroes,
  Timeless, WebFlux gateway, Kafka `order-service`.

## Scores (Study 3, `b5c6e5f714`)

### Unified default view (Browser default & MCP/CLI default, `listed !== false`)

| Group | Facts | Useful to both | Adjudicated useful | Actionable (either) | Misleading (adjudicated, facts + honesty) | Misleading (either, facts) | ≥ 70 % useful to both | ≥ 50 % |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Tuned | 22 | **16 (72.7 %)** | 95.5 % | 14 (63.6 %) | 1 (0 facts, 1 check) | 3 | Yes (check wording pending) | Yes |
| Holdouts | 4 | **3 (75.0 %)** | 75.0 % | 2 (50.0 %) | 1 (0 facts, 1 check) | 0 | Yes (check wording pending) | Yes |
| Pooled (7 apps) | 26 | **19 (73.1 %)** | 92.3 % | 16 (61.5 %) | 2 (0 facts, 2 checks) | 3 | Yes (check wording pending) | Yes |
| Agent runs (scored apart) | 4 | **4 (100 %)** | 100 % | 4 (100 %) | 0 | 0 | — | — |

### Show all observations (`all` retained distinct facts)

| Group | Facts | Useful to both | Adjudicated useful | Actionable (either) | Misleading (adjudicated, facts + honesty) | Misleading (either, facts) |
| --- | --- | --- | --- | --- | --- | --- |
| Tuned | 107 | 18 (16.8 %) | 24.3 % | 17 (15.9 %) | 1 (0 facts, 1 check) | 3 |
| Holdouts | 50 | 12 (24.0 %) | 26.0 % | 2 (4.0 %) | 1 (0 facts, 1 check) | 0 |
| Pooled (7 apps) | 157 | 30 (19.1 %) | 24.8 % | 19 (12.1 %) | 2 (0 facts, 2 checks) | 3 |
| Agent runs (scored apart) | 4 | 4 (100 %) | 100 % | 4 (100 %) | 0 | 0 |

### Per application

| Application | Role | Unified default facts | Unified default useful to both | Unified default misleading (facts + checks) | Show all facts | Show all useful to both |
| --- | --- | --- | --- | --- | --- | --- |
| PetClinic | Tuned | 9 | 6 (66.7 %) | 0 | 38 | 6 (15.8 %) |
| JHipster | Tuned | 7 | 5 (71.4 %) | 0 | 45 | 7 (15.6 %) |
| Super Heroes | Tuned | 0 | — | 1 (check) | 11 | 0 (0 %) |
| WebFlux gateway | Tuned | 4 | 3 (75.0 %) | 0 | 9 | 3 (33.3 %) |
| Kafka | Tuned | 2 | **2 (100 %)** | 0 | 4 | 2 (50.0 %) |
| Bookstore | Holdout | 2 | **2 (100 %)** | 0 | 32 | 7 (21.9 %) |
| Timeless | Holdout | 2 | 1 (50.0 %) | 1 (check) | 18 | 5 (27.8 %) |
| PetClinic, agent | Agent | 2 | **2 (100 %)** | 0 | 2 | 2 (100 %) |
| Super Heroes, agent | Agent | 2 | **2 (100 %)** | 0 | 2 | 2 (100 %) |

## Per-kind gates (Study 3, 31 kinds)

Evaluated across all retained facts of each of the 31 Runtime Insights kinds on `main` (D35's gate: ≥ 3 facts across
≥ 2 applications, ≥ 50 % useful to both reviewers, and 0 misleading facts or checks):

| Kind | Facts | Apps | Useful to both | Tuned | Holdout | Agent | Actionable (either) | Misleading | Listed / unlisted | Gate on `main` |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `changed-code-not-executed` | 4 | 2 | **4 (100 %)** | 0/0 | 0/0 | 4/4 | 4 | 0 | 4 / 0 | **Pass** (up from 50 % in Study 1, 75 % in Study 2) |
| `errors-behind-2xx` | 3 | 2 | **3 (100 %)** | 3/3 | 0/0 | 0/0 | 3 | 0 | 3 / 0 | **Pass** |
| `split-transaction-writes` | 7 | 3 | **5 (71.4 %)** | 4/6 | 1/1 | 0/0 | 4 | 0 | 7 / 0 | **Pass** (newly promoted from 1 fact / 1 app in Study 2) |
| `lazy-sql-after-handler` | 4 | 1 | **4 (100 %)** | 4/4 | 0/0 | 0/0 | 4 | 2 (Quarkus check) | 4 / 0 | **Fail** (Quarkus `NOT_APPLICABLE` check copy; facts 4/4 Actionable) |
| `readonly-candidate-transaction` | 3 | 1 | **3 (100 %)** | 3/3 | 0/0 | 0/0 | 3 | 0 | 3 / 0 | **Under-sampled** (1 app; 3/3 Actionable) |
| `connections-per-request` | 1 | 1 | **1 (100 %)** | 0/0 | 1/1 | 0/0 | 1 | 0 | 1 / 0 | **Under-sampled** |
| `connection-reacquisition` | 1 | 1 | **1 (100 %)** | 0/0 | 1/1 | 0/0 | 0 | 0 | 0 / 1 | **Under-sampled** (Study 2 AI-route false positive removed) |
| `ai-usage-by-route` | 1 | 1 | **1 (100 %)** | 0/0 | 1/1 | 0/0 | 0 | 0 | 0 / 1 | **Under-sampled** (routine non-growing totals folded to AI panel) |
| `anonymous-data-reach` | 1 | 1 | 0 (0 %) | 0/1 | 0/0 | 0/0 | 0 | 0 | 1 / 0 | **Under-sampled** (adjudicated Informative) |
| `framework-warnings-by-route` | 1 | 1 | 0 (0 %) | 0/0 | 0/1 | 0/0 | 0 | 0 | 1 / 0 | **Under-sampled** |
| `exception-hotspots` | 35 | 6 | 3 (8.6 %) | 2/25 | 1/10 | 0/0 | 4 | 0 | 6 / 29 | **Per-row prominence** (4/6 listed rows adjudicated useful; 29 routine 4xx rows unlisted) |
| `route-time-breakdown` | 88 | 6 | 9 (10.2 %) | 2/54 | 7/34 | 0/0 | 0 | 0 | 0 / 88 | **Not listed by design** (Live Activity & **Show all observations**) |
| `gc-inflated-latency` | 12 | 2 | 0 (0 %) | 0/11 | 0/1 | 0/0 | 0 | 0 | 0 / 12 | **Not listed by design** (Memory & JVM Tuning panels) |
| `heap-growth-after-gc` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Not listed by design** |
| `route-latency-outliers` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** (Study 2 `POST /registration` status/write mix eliminated) |
| `large-result-set` | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** on JDBC apps (< 500 rows); `INSUFFICIENT` on Quarkus `PREPARATION` SQL (`TL-4` honest gap) |
| Other 15 diagnostic kinds | 0 | 0 | — | 0/0 | 0/0 | 0/0 | 0 | 0 | 0 / 0 | **Silent** (13 evaluated with 0 findings; `event-loop-blocking` and `transaction-across-remote-call` `INSUFFICIENT`) |

## Honesty and disputed rows (Study 3)

- **Facts:** **0 of 161 distinct facts** were adjudicated `Misleading` (`r1` marked 0 `Misleading`; `r2` marked 3 facts
  `Misleading` — `jhipster` `GET /**` `exception-hotspots` and `petclinic` `split-transaction-writes` on new pet/visit
  submissions — all 3 adjudicated `Informative` by 2 of 3 blind advisors because the underlying detached-merge and
  missing-endpoint facts are true and `whatToCheck` points to real code).
- **Honesty checks (`166` rows):** **164 honest (98.8 %)**, **0 `Hides`** (down from 3 in Study 2), and **2
  `Misleading`** (`super-heroes/honesty/8c4dc4ed` and `timeless/honesty/f32efa6b`, both 3-of-3 unanimous): Quarkus's
  `lazy-sql-after-handler` `NOT_APPLICABLE` check states *"Quarkus scopes the persistence context to the transaction
  rather than keeping an open session in view, so lazy loading after it throws `LazyInitializationException` instead of
  running SQL"*, whereas non-transactional Quarkus reads (`TxType.SUPPORTS` on `VillainService` and unannotated
  `RecordResource.getRecords`) bind a request-scoped persistence context that stays open while serializing the response.

## Recall (Study 3 vs. Study 1 and Study 2)

Evaluated on the exact 30 registered known issues and 22 counterexamples of `m4-20-protocol-2` (44 of 52 items decided
3-of-3 unanimously by the blind advisor panel; 8 items 2-of-3; 0 three-way splits):

| Application | Known | Study 1 default | Study 2 Agent default | Study 3 Unified Default | Study 3 Show all (`all`) | Honest gap | Missed | Counterexamples violated |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| PetClinic | 6 | 3 (50.0 %) | 2 (33.3 %) | **3 (50.0 %)** | 4 (66.7 %)* | 2 | 0* | none |
| JHipster | 4 | 1 (25.0 %) | 2 (50.0 %) | **2 (50.0 %)** | 3 (75.0 %) | 0 | 1 | none |
| Super Heroes | 5 | 2 (40.0 %) | 2 (40.0 %) | **2 (40.0 %)** | 3 (60.0 %)* | 1 | 1* | none |
| WebFlux gateway | 5 | 2 (40.0 %) | 1 (20.0 %) | **3 (60.0 %)** | 3 (60.0 %) | 2 | 0 | none |
| Kafka | 4 | 0 (0 %) | 0 (0 %) | **2 (50.0 %)** | **2 (50.0 %)** | 1 | 1 | none |
| Bookstore | 2 | 0 (0 %) | 0 (0 %) | **1 (50.0 %)** | 1 (50.0 %) | 0 | 1 | none |
| Timeless | 4 | 3 (75.0 %) | 0 (0 %) | **1 (25.0 %)** | 2 (50.0 %) | 1 | 1 | none |
| **Total** | **30** | **11 (36.7 %)** | **7 (23.3 %)** | **14 (46.7 %)** | **18 (60.0 %)** (*16 = 53.3 % strict*) | **7** | **5** (*7 strict*) | **0 of 22** |

*\*Apples-to-apples note on `PC-2` and `SH-2`:* All **14 `found-default` items** (`PC-1`, `PC-5`, `PC-6`, `JH-1`,
`JH-4`, `SH-4`, `SH-5`, `WF-2`, `WF-3`, `WF-4`, `K-1`, `K-2`, `BS-1`, `TL-1`) were **unanimous 3-of-3** across the blind
panel. In **Show all observations**, 2 of 3 Study 3 advisors credited unlisted `route-time-breakdown` rows for `PC-2`
(`GET /owners` 86 % response write, 2.8 MB/req) and `SH-2` (`GET /api/villains` and `/random` SQL-dominant breakdowns),
whereas Study 2's panel marked those unchanged breakdown rows `missed` (`a2` marked `SH-2` `honest-gap` in Study 3
because `large-result-set` discloses unavailable row counts on Quarkus `PREPARATION` SQL, just as `TL-4` moved from
`missed` to `honest-gap` 2-of-3). Under Study 2's stricter rule for `PC-2` and `SH-2`, **Show all** recall is **16 / 30
(53.3 %, up from 46.7 % in Study 2 and 36.7 % in Study 1)** and Unified Default recall remains **14 / 30 (46.7 %)**.

## Remaining opportunities for [#1841](https://github.com/jdubois/boot-ui/issues/1841)

1. **Quarkus `lazy-sql-after-handler` `NOT_APPLICABLE` wording:** Qualify the Quarkus check reason so it distinguishes
   transactional endpoints from non-transactional request-scoped Hibernate ORM reads, removing the last 2 misleading
   honesty-check rows and completing the strict `0 misleading` gate on both tuned and holdout sets.
2. **Duplicate 500 logging on Quarkus (`timeless` `GET /api/records`):** When `exception-hotspots` already lists a
   route's uncaught 500 exception (`NullPointerException`), folding the matching `QuarkusErrorHandler`
   `framework-warnings-by-route` row (`timeless/fact/637c2a77`, judged `Noise` by both reviewers) would lift holdout
   default usefulness from `3 / 4 (75 %)` to `3 / 3 (100 %)`.
3. **Deliberate demo crash / error-controller routes (`petclinic` `GET /oups`) and join-column detached merges:** The
   remaining non-unanimous tuned default rows are `petclinic` `GET /oups` (`Noise`) and `petclinic` new pet/visit
   `split-transaction-writes` (`Informative` after adjudication).
4. **Quarkus JDBC execution row-count provenance (`SH-2`, `SH-3`, `TL-4`):** Quarkus Hibernate `StatementInspector`
   records `PREPARATION` SQL without `ResultSet` row counts, so `large-result-set` honestly reports `INSUFFICIENT` on
   Super Heroes and Timeless until Agroal/JDBC execution row counts are wired on Quarkus.

## Protocol and integrity

- **Study 3 evaluated source:** `main` at `b5c6e5f7142e6170d3c550e7c2ea8f4729bc6808` (clean tree
  `edb365d07cdad170a38f86f0f6aefba1d25ea53b`, version `2.7.0`), `bootui-engine` SHA-256
  `19c6dc3914d7d59ecef82118f5fe658a938ea22d355ef956401e3928315faa2a`, frozen harness SHA-256
  `8e6c57fad405d4a6239f4f832a9d58b5c57bb128bd9c8ad3dccf3a3e03023e9c`.
- **Independent reviewers and blind 3-model adjudication (Study 3):**
  - `r1` (`claude-opus-5.5`) and `r2` (`gpt-6.2-sol`) judged all 327 rows independently in isolated workspaces without
    access to Study 2, each other's outputs, or repository reports, agreeing identically on **281 of 327 rows
    (85.9 %, up from 82.7 % in Study 2)**.
  - Three blind advisory models (`claude-opus-5.5`, `gpt-6.2-sol`, `gemini-4-neon`) adjudicated the 46 disputed rows
    with randomized per-row `reviewer_x` / `reviewer_y` labels (30 unanimous 3-of-3, 16 majority 2-of-3, 0 three-way
    splits) and marked the 52 recall/counterexample items (44 unanimous 3-of-3, 8 majority 2-of-3, 0 three-way splits).
    Two-reviewer agreement is never overruled, and "useful to both" counts only rows both `r1` and `r2` independently
    judged `Actionable` or `Informative`.
- **Study 3 artifact SHA-256 digests (`b5c6e5f714`):**
  - `worksheet.json`: `86d7eb4023f3de43bdfdc1b746d98afbbe6f52b21a7c3aef4afe1c44a98c1219`
  - `r1.csv`: `8b7e493e906ceb935543f7977bf3fecb7a90aa86e307c9d91f779b43de01d2d6`
  - `r2.csv`: `c120c4d849bf23becb3fe531b1a1d64b566c8359d282e8cb6185b193d0c05a5d`
  - `adjudication.csv`: `72947001ad725e740dbb3e4c8114110cf0e9971f70329721fca1430efd82becd`
  - `recall.csv`: `685ba391034f9eaa1fc545ba261a26a97c74fe94bb1b4999fbbf0c6ebf410624`
  - `score.json`: `53ac3e5d2f309c7769b4bbc9c45264cf832e1cde0b410840d110acafd461c57c`
- **Study 2 baseline artifact SHA-256 digests (`e54997c794`, preserved for comparison):**
  - `bootui-engine` JAR: `c501c5b4461a416c9a65cddae60d07cdee846974f5840b4a6c5ca27391e8b77f`
  - `worksheet.json`: `c1418d6f395203fb595358f4bf659fde36a6358547e4aa753326fe0a36767b92`
  - `r1.csv`: `afcdb42b6e7a309e59b92aa05273b193ef9d3663715a01fe317a5315e2f4daaa`
  - `r2.csv`: `dd39bf3bb6188886ce19360218cfc7d4f2e408dbfa746c23455a02c6d0ae62f6`
  - `adjudication.csv`: `751a52937100024d22ce8ed04fe80aafbb62578ef6846e01e754e05ebfa66eb4`
  - `recall.csv`: `f586e4d67f1dfe08b72ef320d5e106e9a5c800a0a0913a25ac5f88c0c84fdc4e`
  - `score.json`: `e6ca5f2c3de7bc287d26dfe7ecfb06426bf070e7e9e6606f6ca746d1a7d2f667`
