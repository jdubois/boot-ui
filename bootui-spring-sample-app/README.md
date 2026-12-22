# BootUI sample application

This module is a small Spring Boot application that demonstrates the
[BootUI](../README.md) developer console end to end. It is the same app that
the Playwright suite under `e2e/` exercises.

## What it shows

- The `bootui-spring-boot-starter` dependency on a real Spring Boot app.
- BootUI auto-activating in local development (the `dev`/`docker` profiles, or via `spring-boot-devtools`).
- A relational Spring Data repository so the Spring Data panel has data to show
  (in-memory H2 by default, PostgreSQL with `docker` or `docker-postgresql`, MySQL with `docker-mysql`, Oracle with `docker-oracle`).
- Optional PostgreSQL, Redis, Kafka, and Ollama Docker Compose services (`compose.yaml`, enabled by the `docker`
  profile) so the Spring Data, Connection Pools, Cache, Kafka, AI Framework, and Dev Services panels have
  realistic infrastructure to show.
- Flyway migrations (the `catalog_*` tables) and Liquibase change sets (the separate
  `inventory_*` tables) with two pending updates each so the Flyway and Liquibase actions can be exercised manually.
- Spring Security, scheduled tasks, custom metrics, and a small static welcome
  page so the corresponding BootUI panels are populated.
- Local diagnostics for Architecture, Pentesting, Vulnerabilities, Traces,
  HTTP Exchanges, Security Logs, Threads, GraalVM, AI Framework, Heap Dump, and other release-supported panels.

## Use the sample action lab

The welcome page opens with **Requests** first, followed by BootUI's menu order: **Runtime Insights**, **Runtime**,
**Threads**, **Data**, **Security**, **Integrations & AI**, and **Java agent**.
It shares BootUI's default theme stylesheet, including its palette, typography, surfaces, and selected-tab styling.
The build copies that stylesheet into the sample's static resources, so the welcome page is styled even when
BootUI is disabled or mounted at a different path.
WebFlux and Quarkus reuse this sample's `sample-lab.css` and `sample-lab.js` for the same compact layout and passive,
keyboard-accessible tab navigation; their builds copy those assets without adding runtime dependencies.
Only the selected group is shown; switching tabs never
runs a scenario. Arrow keys, Home, and End navigate the tabs, and the URL remembers the selected group for reloads
and bookmarks. Request results appear above the group, with raw output under **Response details**.

Use **Filter findings** in Runtime Insights to find a scenario by name, route, or expected finding.
The Java agent tab adds paired examples for caught exceptions, process launches, outbound calls, and thread-local
cleanup using the existing sample routes. Their requests work without an agent; inspecting agent evidence requires
the BootUI Java agent and its corresponding sensor.

## Try thread investigations

The welcome page's **Threads** tab provides buttons for monitor contention, exclusive lock contention,
CPU-heavy work, timed waiting, and a recoverable two-lock deadlock. No Java agent is needed. Each scenario creates
named platform threads (`sample-threads-*`), runs for at most 30 seconds, and refuses overlapping scenarios.
**Stop thread scenario** releases the workload early; application shutdown also cleans up its workers.
**Check scenario status** reads the current state without starting or stopping anything.

Open **Threads** in another tab while a scenario runs. Use **Capture snapshot → Contention** for
owners, blocked threads, cycles, and stack groups, or **Observe threads → Compare** for measured interval CPU and
repetition. Waiting alone is not an exclusive dependency, and repeated sampled stacks are not proof of a hang.
Select **Live** in **Thread source** to return to the current thread list.
Explicit snapshots and finite observations are also available while low-footprint mode stays on.
Stopping a sample scenario does not remove previously retained BootUI evidence.

The CPU button uses one core. The deadlock deliberately uses interruptible `ReentrantLock` acquisition, rather than
uninterruptible monitor deadlock, so both Stop and automatic expiry can recover without restarting the JVM.
Scenario start/stop use CSRF-protected POSTs under `/api/sample/threads/`; merely opening the page starts no workload.

## Prerequisites

- Java 17 or later
- The repository's Maven Wrapper (`./mvnw`) — no global Maven install needed
- Optional: Docker (or any Docker-compatible engine) — only for the [full Docker experience](#run-it-with-docker); the
  default run is [Docker-free](#run-it)

## Run it

By default the sample app runs **Docker-free**: a bare run uses the `dev` profile, which swaps PostgreSQL, Redis, and
Ollama for an in-memory H2 database, a simple in-memory cache, and disabled Spring AI, so no Docker engine or model
download is needed:

```bash
./bootui-spring-sample-app/run-local.sh
```

`dev` is the default Spring profile ([`application-dev.properties`](src/main/resources/application-dev.properties)), so
it applies whenever no other profile is active (a bare run, the Playwright e2e suite, etc.); pass
`-Dspring-boot.run.profiles=dev` explicitly for the same result. Most panels work normally, including Configuration,
Database, Spring Data, Flyway, Liquibase, and Cache. The welcome page's Chat section reports that no model is available;
the AI Framework panel remains available because Spring AI is on the classpath, but has no conversations yet.
Dev Services lists no containers. The published [`jdubois/bootui-sample-app`](../docs/TRY-SAMPLE-APP.md) Docker image
runs this same Docker-free `dev` profile.

**Unreleased change:** unlike the latest release, `run-local.sh` and the Spring MVC agent and Docker launchers reuse unchanged builds and npm
dependencies. They require Python 3.9+ on macOS or Linux. Third-party Maven releases are indexed once per machine into a
shared `~/.m2/bootui-tail` tail repository (`BOOTUI_MAVEN_REPO_TAIL`, excluding `com.julien-dubois.bootui` and
`-SNAPSHOT`s, with APFS copy-on-write clones on macOS and newly downloaded releases promoted under lock), while each
worktree keeps only its own build outputs in `.m2`.
Java, resources, build configuration, and bundled UI changes trigger preparation again; failed builds are never cached.

To run Maven directly in a worktree, initialize `.mvn/maven.config` once with
`python3 .github/scripts/spring-sample.py maven-config` (or pass `-Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail"`),
install the upstream modules with `./mvnw -pl bootui-spring-sample-app -am -DskipTests install`, then launch with
`./mvnw -pl bootui-spring-sample-app spring-boot:run`.

### GitHub Copilot App

Accept the updated `.github/github-app.yml` configuration in the app. **Setup** configures the Maven repositories
when a session is created. Both dev server actions prepare the sample on demand and work without Setup.

Choose **Dev server (Spring + live UI)** to start Spring and Vite on a stable per-worktree port pair.
The Vite console opens after both servers are ready. Stop shuts down both servers.

UI edits hot-reload through Vite without a production bundle. Java edits take effect on the next launch;
there is no automatic Java compilation watcher. The backend's `/bootui` still serves the last bundled UI:
use the opened Vite URL for current UI sources, or choose **Dev server (bundled sample)** to rebuild and test the bundle.
The existing agent and Docker launchers also reuse unchanged preparation.

The launcher reinstalls frontend dependencies if TypeScript or Vue type-checker files are missing.
If `vue-tsc` still reports a missing module, stop the server, run this from the worktree root, then restart:

```bash
python3 .github/scripts/spring-sample.py prepare --force
```

Preparation state lives in `bootui-spring-sample-app/target/local-run/`. Missing outputs or a different JDK trigger
a rebuild. The first run still needs compilation and may download dependencies; Maven stays online.

### Run it tuned for local development

`run-local-dev.sh` runs the same `dev` profile with the JVM launch options that JVM Tuning's **Local development**
objective suggests for a fast edit-restart loop:

```bash
./bootui-spring-sample-app/run-local-dev.sh
```

It starts the JVM with `-XX:TieredStopAtLevel=1`, `-XX:+UseSerialGC`, and `-Xmx512m`. These options favor start-up
time and a small footprint over peak performance; never use them in production. It adds no class data sharing archive:
`spring-boot:run` puts `target/classes` on the class path, and the JVM only archives a class path of JAR files.
It also keeps the last run's summary in `.bootui/run-baseline.bin` (git-ignored), so after a full JVM restart
**JVM Tuning > Compare** with the **Local development** objective scores time to ready against the previous cold start.
To compare with the JVM defaults, run `BOOTUI_DEV_JVM_ARGUMENTS= ./bootui-spring-sample-app/run-local-dev.sh`, or set
`BOOTUI_DEV_JVM_ARGUMENTS` to other options. This launcher runs a full Maven preparation and is separate from the
Copilot App actions above.

## Run it with Docker

For the full experience — Postgres, Redis, Kafka, Ollama, and every panel populated — use the dedicated launcher,
which builds the sample and runs the `docker` profile:

```bash
./bootui-spring-sample-app/run-local-ai.sh
```

or activate the profile directly from the repository root:

```bash
./mvnw -pl bootui-spring-sample-app spring-boot:run -Dspring-boot.run.profiles=docker
```

Spring Boot will start Docker Compose, wait for Postgres, Redis, Kafka, and Ollama, pull the small `qwen2.5:0.5b` chat
model when missing, and then bind the sample app to `http://localhost:8080`. This is the complete AI demo: the sample's
AI framework is Spring AI with its Ollama starter, and PostgreSQL is the primary database. Send a prompt from the chat
form on <http://localhost:8080/> (backed by `POST /api/chat`), then open <http://localhost:8080/bootui/#/ai> to inspect
the AI Framework panel. The first startup can take a few minutes while the model downloads.

Kafka and Ollama bind the fixed host ports 9092 and 11434, so only one instance of this variant can run at a time.

### PostgreSQL statement statistics

The Compose PostgreSQL service preloads `pg_stat_statements` and creates the extension in `bootui_sample` through
[`docker/postgres/init.sql`](docker/postgres/init.sql). This enables the PostgreSQL panel's **Statement ranking** tab.
Open a database-backed sample endpoint, then click **Run PostgreSQL read** to collect the statistics. The sample's
`bootui` database user is a superuser; a restricted diagnostic role should instead have `pg_monitor` membership.

Initialization scripts run only for a new PostgreSQL data directory. If you already have a database volume, recreate
the service with the updated configuration and enable the extension once, without deleting the volume:

```bash
docker compose -f bootui-spring-sample-app/compose.yaml up -d postgres
docker compose -f bootui-spring-sample-app/compose.yaml exec -T postgres \
  psql -U bootui -d bootui_sample -v ON_ERROR_STOP=1 -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements;'
```

These commands run from the repository root. The extension setup is Docker-only; the default `dev` profile still uses H2.

## Run it with Docker and PostgreSQL

Use PostgreSQL **as the application's primary database**, with Redis for caching and no Kafka or Ollama.
The dedicated launcher builds the sample and runs the lightweight stack:

```bash
./bootui-spring-sample-app/run-local-postgresql.sh
```

Spring Boot starts [`compose-postgresql.yaml`](compose-postgresql.yaml), whose services extend the `postgres` and
`redis` services of `compose.yaml`. PostgreSQL therefore preloads `pg_stat_statements` and creates the extension
through [`docker/postgres/init.sql`](docker/postgres/init.sql), as described
[above](#postgresql-statement-statistics), so the PostgreSQL panel's **Statement ranking** tab works. Kafka and Ollama
auto-configuration are disabled, so this profile makes no broker connections or AI model downloads; Kafka and chat
operations report unavailable.

Open <http://localhost:8080/bootui/#/postgresql>, exercise <http://localhost:8080/api/sample/products>, then click
**Run PostgreSQL read**. Opening the panel alone performs no diagnostic query.

This variant has its own Compose project, so Kafka or Ollama containers left by the full `docker` profile are not
picked up, and it starts with a fresh database. Both database/cache host ports are dynamic. For parallel worktrees set
a unique `COMPOSE_PROJECT_NAME` and select a different application port:

```bash
COMPOSE_PROJECT_NAME=my-postgresql-sample ./bootui-spring-sample-app/run-local-postgresql.sh \
  -Dspring-boot.run.arguments=--server.port=8085
```

To stop this variant explicitly, from the repository root:

```bash
docker compose -f bootui-spring-sample-app/compose-postgresql.yaml down
```

## Run it with the BootUI Java agent

Run the same Docker-free `dev` profile as `run-local.sh`, with the optional BootUI Java agent attached in its default
configuration:

```bash
./bootui-spring-sample-app/run-local-agent.sh
```

The launcher builds the sample with `-am`, which also builds `bootui-agent`, then starts the `dev` profile with
`bootui-agent/target/bootui-agent-<version>.jar` as a `-javaagent`. Set `BOOTUI_AGENT_JAR` to attach another jar, such
as one downloaded from Maven Central, `BOOTUI_SAMPLE_PROFILES` to run other profiles, and `BOOTUI_AGENT_SENSORS` to
choose other sensors. The agent is passed through `spring-boot.run.agents`, so your
own `-Dspring-boot.run.jvmArguments=...` adds JVM options without detaching it.

Open <http://localhost:8080/bootui/#/java-agent>: the panel reports `ARMED` for the `io.github.jdubois.bootui.sample`
package with the default sensors installed: `executors`, `inventory`, `code-paths`, `processes`, `network`, `files`,
`blocking`, and `resources` (the others are opt-in; see the agent's [overhead note](../docs/features/java-agent.md#overhead)). Exercise
<http://localhost:8080/api/sample/products>, then open **Code Paths** for the route's bean-method tree and **Code
Inventory** for the executed methods.

DevTools restarts stay enabled: each restart claims the agent again in the same slot, so recompiling a class shows
the edited methods as changed in **Code Inventory**. For parallel worktrees, pick another port:

```bash
./bootui-spring-sample-app/run-local-agent.sh -Dspring-boot.run.arguments=--server.port=8085
```

To run the agent against the lightweight PostgreSQL and Redis stack of the previous section instead, select its
profile, with a unique Compose project for parallel worktrees:

```bash
BOOTUI_SAMPLE_PROFILES=docker-postgresql COMPOSE_PROJECT_NAME=my-agent-sample \
  ./bootui-spring-sample-app/run-local-agent.sh -Dspring-boot.run.arguments=--server.port=8085
```

Stop it with `Ctrl-C`; with the PostgreSQL profile, then run
`docker compose -f bootui-spring-sample-app/compose-postgresql.yaml down` (with the same `COMPOSE_PROJECT_NAME` if you
set one).

## Run it with everything: the Java agent, PostgreSQL, Spring AI, and run history

To try every feature at once, use the all-in-one launcher:

```bash
./bootui-spring-sample-app/run-local-all.sh
```

It attaches the BootUI Java agent as [above](#run-it-with-the-bootui-java-agent) (including
`BOOTUI_AGENT_JAR`) with every sensor it ships, every opt-in sensor included, through `BOOTUI_AGENT_SENSORS`, the
environment variable Spring binds to `bootui.agent.sensors` (set it to choose others). The `security-sinks` sensor
still matches no request input unless you also set `bootui.agent.security-sinks.request-values=true`. It runs the full
`docker` profile, so PostgreSQL with `pg_stat_statements`, Redis, Kafka, and
Ollama for Spring AI all start, as in [Run it with Docker](#run-it-with-docker). It also activates the `run-history`
profile ([`application-run-history.properties`](src/main/resources/application-run-history.properties)), which keeps
BootUI's history across full restarts:

- Live Activity's durable persistence writes the runtime journal's history to the sample's PostgreSQL database (the
  `bootui_activity_runs`, `bootui_activity_events`, and `bootui_activity_details` tables), so Live Activity and
  historical request profiles still show acknowledged previous-run evidence after a restart. A pre-existing legacy
  `bootui_activity` table is left untouched.
- `bootui.runtime-journal.baseline-file` keeps the last run's summary in `bootui-spring-sample-app/.bootui/run-baseline.bin`
  (git-ignored). Stop the application, start it again, and exercise it: **Compared with the previous run** in Runtime
  Insights (also `bootui insights compare`) then compares the new run's behavior and latency with the run before the
  restart. The code changes the agent saw are listed against the previous run in the same JVM, so recompile while it
  runs, as DevTools restarts keep the JVM, to see them first in the comparison.

Both forms hold typed, masked metadata rather than raw payload values. The durable pending queue is volatile until its
watermark is acknowledged, and retention is seven days by default. To start from a clean history, delete
`.bootui/run-baseline.bin` and
remove the database with `docker compose -f bootui-spring-sample-app/compose.yaml down`. As in the full `docker` profile,
Kafka and Ollama bind the fixed host ports 9092 and 11434, so only one instance of this variant can run at a time.

## Run it with Docker and MySQL

Use MySQL 8.4.6 **as the application's primary database**, with Redis for caching and no Kafka or Ollama.
The dedicated launcher builds the sample and runs the lightweight stack:

```bash
./bootui-spring-sample-app/run-local-mysql.sh
```

The original `run-local.sh` continues to run the Docker-free `dev` profile, `run-local-dev.sh` runs it with local
development JVM options, `run-local-agent.sh` runs it with the Java agent, `run-local-ai.sh` runs the full `docker` profile, and `run-local-all.sh` adds the Java agent and run history to
it. Every `run-local*.sh` script uses
the isolated `.m2` repository and forwards additional Maven arguments to the application launch.

No Maven profile or externally configured database is needed. Spring Boot starts
[`compose-mysql.yaml`](compose-mysql.yaml), discovers MySQL's dynamically mapped localhost port and credentials,
and uses it for JPA, Flyway, and Liquibase. Redis reuses the existing Docker service definition. Kafka and Ollama
auto-configuration are disabled, so this profile makes no broker connections or AI model downloads; Kafka and chat
operations report unavailable. The normal `dev`, full PostgreSQL `docker`, and lightweight `docker-postgresql`
profiles are unchanged.

The container enables statement instrumentation and grants the sample's non-root `bootui` account the diagnostic
reads needed by the MySQL panel. Its passwords are development-only fixtures, not production credentials.
MySQL-specific Flyway migrations preserve the demo's two applied and two pending migrations without changing
the PostgreSQL/H2 migration files; the shared Liquibase changelogs work on either database.

Open <http://localhost:8080/bootui/#/mysql>, exercise <http://localhost:8080/api/sample/products>, then click
**Run MySQL read**. The report should show `bootui_sample`, the sample tables, and normalized application statements.
Opening the panel alone still performs no diagnostic query.
Startup can already produce more than 100 distinct statement digests; **Limited results** then describes the
normal top-100 ranking, not a failed read. All sections should otherwise be readable.

The MySQL variant has its own Compose project, so old PostgreSQL containers cannot become an additional datasource
candidate. Both database/cache host ports are dynamic. For parallel worktrees set a unique `COMPOSE_PROJECT_NAME`
and select a different application port:

```bash
COMPOSE_PROJECT_NAME=my-mysql-sample ./bootui-spring-sample-app/run-local-mysql.sh \
  -Dspring-boot.run.arguments=--server.port=8085
```

To stop this variant explicitly, from the repository root:

```bash
docker compose -f bootui-spring-sample-app/compose-mysql.yaml down
```

The diagnostic grants in [`docker/mysql/init.sql`](docker/mysql/init.sql) run only when MySQL initializes a new
data directory. Existing databases need those grants applied by an administrator. The sample creates its JPA
schema on startup and is for disposable development data.

## Optional MySQL diagnostics

Keep the default H2 application and migrations while inspecting an existing local MySQL 8.4 or 9.7 database through a
separate named pool. Set `BOOTUI_SAMPLE_MYSQL_URL`, `BOOTUI_SAMPLE_MYSQL_USERNAME`, and
`BOOTUI_SAMPLE_MYSQL_PASSWORD` in your local environment, then enable the Spring profile:

```bash
./mvnw -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-sample-app spring-boot:run -Dspring-boot.run.profiles=dev,mysql-diagnostics
```

The URL should select a schema, for example `jdbc:mysql://localhost:3306/bootui_sample`. Use an account with only the
diagnostic grants you need; see [MySQL permissions and limits](../docs/features/database.md#mysql).
Opening MySQL serves the cached report. Click **Run MySQL read** to collect evidence. BootUI does not create the
database, seed tables, or enable monitoring. Generate any desired synthetic workload separately and deliberately.

The WebFlux sample supports the same optional Spring profile and environment variables; substitute
`bootui-spring-webflux-sample-app` and additionally pass `-Pmysql-diagnostics` to include its optional driver.
Neither sample requires MySQL in its normal `dev` profile. The `docker-mysql` primary-database variant above
belongs to this MVC sample.
Stop the sample to close its auxiliary pool; this profile creates no containers or volumes to clean up.

## Run it with Docker and Oracle

Use Oracle Database Free (`gvenzl/oracle-free:23-slim-faststart`, licensed under the Oracle Free Use Terms and
Conditions) **as the application's primary database**, with Redis for caching and no Kafka or Ollama.
The dedicated launcher builds the sample and runs the lightweight stack (passing `-Poracle-sample` so default published
sample images stay free of `ojdbc11`):

```bash
./bootui-spring-sample-app/run-local-oracle.sh
```

Spring Boot starts [`compose-oracle.yaml`](compose-oracle.yaml), discovers Oracle's dynamically mapped localhost port
and credentials, and uses it for JPA, Flyway (`classpath:db/migration-oracle`), and Liquibase.
[`docker/oracle/01-bootui-diagnostics.sql`](docker/oracle/01-bootui-diagnostics.sql) grants the sample's `bootui`
account least-privilege `READ` access on pack-free `V$` and `DBA_*` views inside `FREEPDB1` (never AWR/ASH or SQL
Monitor).

Open <http://localhost:8080/bootui/#/oracle>, exercise <http://localhost:8080/api/sample/products>, then click
**Run Oracle read**. The report shows `BOOTUI`, the sample tables, and literal-redacted application statements.
For parallel worktrees set a unique `COMPOSE_PROJECT_NAME` and select a different application port:

```bash
COMPOSE_PROJECT_NAME=my-oracle-sample ./bootui-spring-sample-app/run-local-oracle.sh \
  -Dspring-boot.run.arguments=--server.port=8085
```

To stop this variant explicitly, from the repository root:

```bash
docker compose -f bootui-spring-sample-app/compose-oracle.yaml down
```

## Optional Oracle diagnostics

Keep the default H2 application and migrations while inspecting an existing local Oracle 19c+ database through a
separate named pool. Set `BOOTUI_SAMPLE_ORACLE_URL`, `BOOTUI_SAMPLE_ORACLE_USERNAME`, and
`BOOTUI_SAMPLE_ORACLE_PASSWORD` in your local environment, then enable the Spring profile:

```bash
./mvnw -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-spring-sample-app -Poracle-sample \
  spring-boot:run -Dspring-boot.run.profiles=dev,oracle-diagnostics
```

## Visit BootUI

Open <http://localhost:8080/bootui> in a browser running on the same machine.

Useful URLs:

| URL                                         | What you see                                        |
| ------------------------------------------- | --------------------------------------------------- |
| <http://localhost:8080/>                    | Sample application welcome page                     |
| <http://localhost:8080/bootui>              | BootUI console                                      |
| <http://localhost:8080/bootui/api/overview> | Stable BootUI JSON DTO for the console header       |
| <http://localhost:8080/api/echo>            | Sample REST endpoint surfaced by the Mappings panel |

## Suggested walkthrough

This walkthrough follows the default Docker-free `dev` mode (a bare `spring-boot:run`). The Dev Services, Cache,
and AI Framework steps note where the `docker` profile adds Postgres/Redis/Ollama-backed behavior.

1. **Scorecard and GitHub** — confirm BootUI is active (the activation reason is `devtools` for a bare run, or
   `profile=dev` when you pass the profile explicitly), localhost-only is `true`, and the local GitHub origin is
   detected.
2. **Beans** — search for `EchoScheduler` and follow the dependency graph back
   into Spring framework beans.
3. **Conditions** — filter on `DataSourceAutoConfiguration` to see the matched
   and skipped auto-configurations behind the H2 datasource.
4. **Configuration** — locate `spring.datasource.password`, confirm the value is
   masked, then try toggling `bootui.expose-values` between `MASKED`,
   `METADATA_ONLY`, and `FULL` (only do `FULL` locally) and reload the panel.
5. **Configuration → Add override** — add `logging.level.io.github.jdubois=DEBUG`
   and confirm the override is persisted to
   `.bootui/application-bootui.properties` under the repo's working directory.
6. **Loggers** — set `io.github.jdubois.bootui.sample` to `TRACE`, exercise an
   endpoint, then clear the level and observe the inherited level reappear.
7. **Health, HTTP Sessions, Metrics, Memory, JVM Tuning, Heap Dump, Threads, Startup Timeline, GraalVM** —
   sanity-check the live runtime values, inspect session/thread activity, calculate JVM/container sizing, run native-image
   readiness checks, and use Heap Dump to analyze a value-free class histogram.
8. **Spring Data and Hibernate** — open `ProductRepository` to inspect its query methods and domain type,
   then run the Hibernate panel to review the sample JPA mappings.
9. **Connection Pools** — inspect datasource pool metadata and live
   active / idle / total connection chart without borrowing a connection.
10. **Flyway** — inspect the applied and pending `catalog_*` migrations (versions,
    descriptions, state) tracked in `flyway_schema_history`, then run the two pending
    migrations after browser confirmation.
11. **Liquibase** — inspect the two applied and two pending `inventory_*` change sets
    tracked in `DATABASECHANGELOG`, on a table set fully separate from Flyway's, then
    apply the pending change sets after browser confirmation.
12. **Cache** — verify the in-memory Caffeine `sample-products`
    and `sample-greetings` caches are listed (Redis-backed with the `docker`
    profile), inspect cache annotations, and clear a cache after confirming the action.
13. **Kafka** — unavailable in the default Docker-free mode (no `KafkaTemplate` bean); with the `docker` profile,
    click **Send Kafka message** on the welcome page and watch the produce/consume pair for the `orders.created`
    topic appear in the panel.
14. **Dev Services** — in the default Docker-free mode no containers are listed;
    with the `docker` profile the Postgres and Redis Docker Compose entries appear
    and their service-connection metadata matches the actual mapped ports.
15. **Spring Security and Security Logs** — inspect filter chains, endpoint rule explanations, and recent masked audit
    events.
16. **Traces, Log Tail, HTTP Exchanges, Architecture, Pentesting, Vulnerabilities** — inspect local telemetry, logs,
    inbound requests, and run explicit local scans as development hygiene prompts.
17. **HTTP Probe** — send a request to `/api/echo`, then try to send one to an
    external host and confirm it is rejected as non-loopback.
18. **AI Framework** — the welcome page's Chat section reports no model in the default mode, while the AI Framework
    panel shows no captured conversations; with the `docker` profile, exercise the sample AI endpoints and
    local AI helper paths, then inspect the retained in-memory spans and token summaries.
19. **DevTools, Dev Services, Copilot, Claude Code** — confirm the developer-tool panels show local status, bounded service
    metadata/logs, and sanitized local agent activity.

## Runtime Insights demo

`InsightSeedController` (`/api/insights/*`) seeds one case for each Runtime Insights observation, each beside the
corrected version it must not report: orders loaded line by line and joined (Repeated SELECTs), a GET that writes an
audit row (Writes in GET requests), a confirmation that writes its audit in a `REQUIRES_NEW` transaction and a shipment
that does not (Connections held together, Writes split across transactions), a price check inside and after a
transaction (Transactions open across remote calls), a self-invoked `@Transactional` method and the same call through
a bean (Proxy bypass), an import that rolls back yet answers 200 (Errors behind 2xx responses), a report that reads
during the response write (SQL after the handler returned), an unreadable body (Framework warnings), an anonymous debug
reset (Anonymous writes), and a payroll report whose exact security matcher misses `/api/insights/reports/PAYROLL`
(Anonymous success on a restricted route), tags saved before each count against counted first (Hibernate
auto-flushes), 600 tags loaded as entities against their labels only (Large persistence contexts), and three tag reads in separate
transactions of one open session against the same reads in one transaction (Connections re-acquired in a session), twelve
audit rows inserted one statement at a time against the same rows in one JDBC batch (Unbatched write loops), and the
second page of tags with no sort against the same page sorted by id (Paged without ORDER BY). The WebFlux sample adds
blocking JDBC on the event loop, a per-note loop, the same unbatched and batched note updates, and an unsorted page of
notes.

The separate Hibernate eager-loading demo uses 16 orders with distinct customers. The JPQL finder behind
`GET /api/insights/eager-orders` loads an eager customer for each order with a secondary SELECT; the
`GET /api/insights/eager-orders/joined` control returns identical data with `JOIN FETCH`. Use the
**Hibernate eager N+1** welcome-page button to make three requests to each route and inspect the N+1 badge in
Live Activity, **Repeated SELECTs** through the card's Runtime Insights link, and the SQL groups in
the request profile. An explicit Hibernate advisor scan surfaces the eager-mapping warning in the Scorecard; the
Runtime Insights observation itself does not change the Scorecard. The optional Java agent supplies Code Paths.
The six-order `JdbcTemplate` fixture above remains a separate demo. These routes are intentionally inefficient
sample code; do not copy them into an application.

To reproduce bounded concurrent traffic against the running **Spring MVC** sample, run
`node e2e/scripts/eager-n-plus-one-demo.mjs http://localhost:8080` from this module. It warms each route and sends
48 requests per route with eight concurrent clients, printing measured median and p95 client latency. Latency depends
on the host and H2 cache; compare SQL statement counts and captured request histories rather than assuming a fixed
latency difference. For SQL text in Log Tail, enable `org.hibernate.SQL` at DEBUG before running the script (do not log
bind values). The demo never changes its data, so repeated runs use the same 16 orders.

The easiest way to try it is the **Runtime Insights** section of the welcome page (`http://localhost:8080/`): one button
per finding sends that finding's requests, then reads the panel's report and links to what it found.
Every retained observation is available in a compact group in Runtime Insights, with specific review candidates first.
Open a group to see its first observation and evidence directly; larger groups have an Observation selector and
Previous/Next controls. Search and Topic narrow matches without loading evidence or changing the run's total.
The lab's result links open the exact observation and its group. Evidence limits appear beside the affected
observation, with details when it is opened.
**Generate all findings** runs every button this run can
use. Each card reads BootUI's own report to disable the findings this app cannot produce, with the reason: **Work after
the response** needs the BootUI agent, **AI usage by route** a chat model (the `docker` profile), **Blocking on event
loops** the WebFlux sample, and **Changed code not executed** the agent plus a previous run: edit a method, let
DevTools restart the app, then click it. Garbage-collection rows are also reachable from the Memory panel.

From a terminal, send the same traffic and open the panel, no tracing needed:

```bash
cd e2e && node scripts/insights-demo.mjs http://localhost:8080        # Spring MVC
cd e2e && node scripts/insights-demo.mjs http://localhost:8081 webflux # Spring WebFlux sample
```

Never copy these routes into an application. `RuntimeInsightsSeedsTest` and the `runtime-insights-demo` browser tests
check that each seed is reported and each counterexample is not; the `runtime-insights-lab` browser test clicks
**Generate all findings** and checks that the panel lists them.

## Stop it

`Ctrl-C` the Spring Boot process. With the `docker` profile, Spring Boot also stops Docker Compose.

## Cross-service trace demo with the Quarkus sample app

The "Sample action lab" also has a **"Call the Quarkus sample app"** button that demonstrates a real
cross-service call: a `SampleController` endpoint here (`GET /api/sample/quarkus-secure-products`) uses a
Spring `RestClient` to call the companion [`bootui-quarkus-sample-app`](../bootui-quarkus-sample-app)'s own
secured, SQL-backed endpoint (`GET /api/secure/products`, admin/admin) over plain HTTP — the same endpoint
this app's own "Secure SQL request as admin" button exercises locally.

Run both apps from source, in separate terminals:

```bash
./bootui-spring-sample-app/run-local.sh   # :8080
./bootui-quarkus-sample-app/run-local.sh  # :8082; use a supported JDK and a running Docker engine
```

Then open this app's console at <http://localhost:8080/bootui>, click **"Call the Quarkus sample app"**, and open
the **Traces** panel. W3C trace-context propagation is on by default on both adapters, so the single browser click
starts one trace that crosses both JVMs; it renders as **one merged waterfall** spanning the Spring request and
the Quarkus request it triggers — including the Quarkus-side SQL query and authentication event — with
`bootui-sample` and `bootui-quarkus-sample` badges on the same trace (the `bootui.service` span attribute).
This works because the Quarkus sample's `application.properties` exports its
OpenTelemetry spans over OTLP/HTTP to this app's `POST /bootui/api/otlp/v1/traces` receiver by default when run
from source — the [Traces panel's aggregator topology](../docs/features/diagnostics.md#traces). It has no effect on
the Quarkus app's own Traces panel, which keeps recording its own spans in-process independently, and it is
disabled in the published Quarkus Docker image, which has no Spring app nearby.

> **Durable Live Activity is separate from the trace aggregator.** The normal feed reads the current JVM and its
> local buffers. If several instances share one BootUI SQL journal, readers can see their persisted rows by namespace,
> application, instance, and run with a global cursor; cross-process rows are discovered by polling, not forwarded SSE.
> The samples use separate databases, so the supported one-JVM cross-service view here remains the Traces panel's OTLP
> aggregator topology above.

## Run it with JVM AOT (faster JVM startup)

The plain JVM image (Dockerfile) starts Docker-free but takes around 9–10 seconds to reach the first HTTP
request. Two orthogonal AOT optimizations can cut that in half without requiring GraalVM or CRIU:

1. **Spring AOT** — `spring-boot:process-aot` generates the application context wiring at build time.
   Instead of dynamic CGLIB proxies and reflection, the app uses pre-compiled factory classes at startup,
   saving 30–50 % of context-refresh time.

2. **JDK 25 AOT class loading cache (JEP 483)** — a training run inside the Docker build stage records
   every class loaded during a real startup. On every production start the JVM loads those classes from
   the pre-verified, pre-linked cache instead of parsing and linking bytecodes from scratch, saving a
   further 20–30 % off class-loading time.

The combined saving is **35–55 %** on Spring-reported startup for this sample app. It needs neither CRIU
privileges nor a GraalVM toolchain, but like GraalVM it resolves bean conditions at build time.

Ready-to-use Docker assets live at the repository root:

- [`Dockerfile-aot`](../Dockerfile-aot) — builds the reactor with the `aot` Maven profile (Spring AOT),
  trains the JDK 25 AOT cache during the build stage, and copies it into a distroless runtime image.
- [`docker-compose-aot.yml`](../docker-compose-aot.yml) — runs the AOT image with the in-memory `dev`
  profile, no external services required.

### With Docker Compose (recommended)

No special privileges are required. From the repository root:

```bash
docker compose -f docker-compose-aot.yml up --build
```

Then open <http://localhost:8080/bootui/> or hit <http://localhost:8080/actuator/health>. The Compose
file binds the app port to host loopback (`127.0.0.1`) so BootUI remains local-only.

> **Note:** the Docker build trains the JDK AOT cache with a real application startup. This extends the
> build time by the duration of one cold-start (typically 60–90 extra seconds on the first build;
> subsequent builds reuse Docker's layer cache up to the layer that changes).

### Without Docker Compose

```bash
docker build -f Dockerfile-aot -t bootui-sample-aot .
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_ALLOW_NON_LOCALHOST=true \
  bootui-sample-aot
```

### Benchmark results

Historical numbers collected on the BootUI sample app (Spring Boot 4, `dev`/H2 profile, Flyway/Liquibase disabled)
on a GitHub Actions `ubuntu-latest` runner. They have not been rerun for the current v2 code:

| Image variant                        | Spring-reported startup | Wall-clock to `/actuator/health` | Image size              |
| ------------------------------------ | ----------------------- | -------------------------------- | ----------------------- |
| JVM (`Dockerfile`)                   | `Started … in ~9.7 s`   | ~12 s                            | ~170 MB                 |
| JVM + AOT (`Dockerfile-aot`)         | `Started … in ~5–6 s`   | ~7–9 s                           | ~240–270 MB             |
| CRaC restore (`Dockerfile-crac`)     | `Restored … in ~0.11 s` | ~1–2 s (container start)         | ~170 MB + 270 MB volume |
| GraalVM native (`Dockerfile-native`) | `Started … in ~0.3 s`   | ~1–2 s (container start)         | ~45 MB                  |

Key takeaways:

- The AOT image starts **~40–45 %** faster than plain JVM (Spring-reported: 9.7 s → 5–6 s).
- The AOT cache file adds **~70–100 MB** to the image (the largest single cost).
- For workloads where container start time matters (scale-to-zero, frequent rolling restarts),
  AOT provides a meaningful improvement over plain JVM with no additional runtime infrastructure.
- CRaC and GraalVM native are still the best options when sub-second starts are required; AOT is the
  right choice when you need faster-than-JVM starts without the operational complexity of CRIU snapshots
  or the build-time freeze of GraalVM.

### How Spring AOT integrates with BootUI

BootUI is a development console that stays disabled outside dev profiles. The `aot` Maven profile
enables BootUI for the `process-aot` step (`-Dbootui.enabled=ON`) so the generated factories include
BootUI's bean wiring. At runtime, `-Dspring.aot.enabled=true` (already set in `JAVA_TOOL_OPTIONS`)
activates the pre-generated code. `SPRING_PROFILES_ACTIVE` still selects which property files are loaded
at runtime, but it cannot change which beans exist: like the `native` profile, `process-aot` resolves the
profile and property conditions at build time, so BootUI stays wired in as it was generated here. The same
freeze applies to the sample Flyway/Liquibase migrations — `process-aot` runs with them disabled, so
`SPRING_FLYWAY_ENABLED=true` and `SPRING_LIQUIBASE_ENABLED=true` cannot switch them on in the AOT image;
rebuild with those two flags removed from the `aot` profile's `process-aot` configuration instead.

## Run it as a GraalVM native image

The sample app can also be compiled ahead-of-time into a GraalVM native
executable. A `native` Maven profile is declared in this module's
[`pom.xml`](pom.xml), and ready-to-use Docker assets live at the repository
root:

- [`Dockerfile-native`](../Dockerfile-native) — builds the whole reactor with
  GraalVM 25 and produces a native executable (startup is well under a second).
- [`Dockerfile`](../Dockerfile) — a JVM image built with Eclipse Temurin 25, for
  comparison.
- [`docker-compose-native.yml`](../docker-compose-native.yml) — runs the native
  image together with the PostgreSQL and Redis services it needs.

### With Docker (recommended)

No local GraalVM install is required — the toolchain lives in the build image.
From the repository root:

```bash
# Build and run the native app with Postgres and Redis
docker compose -f docker-compose-native.yml up --build
```

Then open <http://localhost:8080/bootui/> or hit
<http://localhost:8080/actuator/health>. The Compose file binds the app port to
host loopback (`127.0.0.1`) so BootUI remains local-only while still allowing the
browser to reach the containerized app.

To build just the image:

```bash
docker build -f Dockerfile-native -t bootui-sample-native .
```

### With a local GraalVM

With a GraalVM 25+ toolchain on the `PATH`, build the native executable from the
repository root:

```bash
./mvnw -Pnative -DskipTests -pl bootui-spring-sample-app -am package
./bootui-spring-sample-app/target/bootui-spring-sample-app
```

The `-am` flag also builds the BootUI modules the sample app depends on.

### How BootUI is included in the native image

BootUI is a development console that stays disabled outside dev profiles, and it
normally activates because `spring-boot-devtools` is on the classpath — but
devtools is excluded from the native image. Because GraalVM AOT processing
freezes Spring's bean conditions at build time, the `native` profile enables
BootUI for the AOT step (`-Dbootui.enabled=ON` on the `process-aot` execution)
so the panels and BootUI's [`RuntimeHints`](../bootui-spring-boot-starter/src/main/java/io/github/jdubois/bootui/autoconfigure/BootUiRuntimeHints.java)
are baked into the executable. Those hints register the classpath resources and
reflective calls that BootUI performs at runtime (Maven `pom.properties`,
configuration metadata, the BootUI version file, the HotSpot diagnostic MXBean
used for heap dumps, and the Spring Security types it inspects) so the
Vulnerabilities, Configuration, Heap Dump, and Security panels keep working under native.

Applications that embed BootUI through the starter inherit these hints
automatically; they only need to ensure BootUI is active during their own AOT
processing for it to appear in their native image.

## Run it with CRaC (fast restore)

[CRaC](https://crac.org/) (Coordinated Restore at Checkpoint) snapshots a JVM process
to disk for faster subsequent startup, without the ahead-of-time compilation a
native image requires. This sample takes a startup checkpoint, not a fully
warmed-up application snapshot. The BootUI **CRaC** panel (Runtime group) provides
passive readiness guidance; this section actually runs the sample app from a checkpoint.

This **CRIU-based recipe** uses Linux, a **CRaC-enabled JDK 21** (here BellSoft
Liberica with CRaC), and the `CHECKPOINT_RESTORE`, `SYS_PTRACE`, `SYS_ADMIN`, and
`NET_ADMIN` capabilities for [CRIU](https://criu.org/). These are broad privileges,
not universal requirements for every CRaC engine. Use an isolated local development
machine, not production or a shared host, and verify the exact JDK, bundled CRIU,
kernel and CPU combination. Docker assets live at the repository root:

- [`Dockerfile-crac`](../Dockerfile-crac) — builds the reactor and produces a
  runtime image on a CRaC-enabled JDK.
- [`bootui-spring-sample-app/src/main/script/checkpoint-and-run.sh`](src/main/script/checkpoint-and-run.sh) —
  the container entrypoint: it attempts creation in an empty directory and attempts
  restore when an `inventory.img` candidate marker is present.
- [`docker-compose-crac.yml`](../docker-compose-crac.yml) — runs the CRaC image
  with the simple in-memory profile (no extra services).

### With Docker Compose (recommended)

No local CRaC JDK is required — the toolchain lives in the build image. The image
runs the app with its `dev` profile **active** (`SPRING_PROFILES_ACTIVE=dev`),
which uses an **in-memory H2 database** and an in-memory cache. This reduces
external-service dependencies; it does not establish that all resources are
checkpoint-safe. From the repository root, on a compatible Linux host:

```bash
docker compose -f docker-compose-crac.yml up --build
```

The **first** start attempts a checkpoint after non-lazy singleton initialization
but **before lifecycle start and the context-refreshed event**
(`spring.context.checkpoint=onRefresh`). Watch the `[crac]` logs for creation and
restore attempts. On successful restore, Spring can log a `Restored
BootUiSampleApplication in 0.1xx seconds` line; this is not a startup-time guarantee.
The checkpoint is stored in the `crac-checkpoint` named volume.

The entrypoint treats `inventory.img` only as a **candidate marker**, not proof of
image integrity, completion or compatibility. Restore failures remain failures,
without falling back to creation. A nonempty directory without that marker causes
a clear nonzero exit: partial images, dump logs, hidden files and user data are
left untouched. Inspect and preserve that data, then explicitly choose a new empty
directory or volume for another attempt; the script never cleans it up automatically.

Compose uses `restart: "no"` so a failed attempt stays stopped instead of retrying
the same preserved incomplete checkpoint. To recover, run
`docker compose -f docker-compose-crac.yml stop app`, inspect the service logs
(`docker compose -f docker-compose-crac.yml logs app`) and preserve the checkpoint
volume and its dump logs. Then explicitly select a fresh volume: for example, change
the `app` mount source from `crac-checkpoint` to a new name such as
`crac-checkpoint-retry-1` and declare that name under top-level `volumes` before
running `up --build` again. Keep the old volume; do not use `down -v` or volume pruning
as recovery. For a bind mount, select a new empty host directory instead.

`CRAC_CHECKPOINT_DIR` defaults to `/opt/crac/checkpoint` only when unset. If set,
it must be an absolute path using letters, digits, `.`, `_` or `-`, with no
dot-only components, repeated/trailing separators or symlink components. Empty,
relative, root and ambiguous paths are rejected before creating or using the directory.
Stop the container before changing its volume selection; do not share a checkpoint
directory between concurrent writers.

Then open <http://localhost:8080/bootui/> or hit
<http://localhost:8080/actuator/health>. The Compose file binds the app port to
host loopback (`127.0.0.1`) so BootUI stays local-only while the browser can
still reach the containerized app. The BootUI **CRaC** panel's runtime status
reports runtime observations, not proof that a checkpoint or restore will succeed.

Historical measurements of this sample app (Spring Boot 4, `dev`/H2 profile) showed a restore much faster than a
cold JVM start. They have not been rerun for the current v2 code:

| Start        | Spring-reported         | Wall-clock to `/actuator/health` 200 |
| ------------ | ----------------------- | ------------------------------------ |
| Normal JVM   | `Started … in ~9.7 s`   | ~12 s                                |
| CRaC restore | `Restored … in ~0.11 s` | ~1–2 s (mostly container start)      |

That is roughly an **80×** improvement on the Spring-reported figure (and a 7×+
wall-clock win even including container startup). The checkpoint itself is about
270 MB of CRIU images in the named volume. These sample measurements are illustrative;
your numbers depend on the application, runtime and hardware.

To build just the image:

```bash
docker build -f Dockerfile-crac -t bootui-sample-crac .
```

### Without Docker Compose

This recipe uses CRIU's broad capabilities and a volume for the checkpoint:

```bash
docker build -f Dockerfile-crac -t bootui-sample-crac .
docker run --rm --cap-add=CHECKPOINT_RESTORE --cap-add=SYS_PTRACE --cap-add=SYS_ADMIN --cap-add=NET_ADMIN \
  -p 127.0.0.1:8080:8080 \
  -e BOOTUI_ALLOW_NON_LOCALHOST=true \
  -v bootui-crac:/opt/crac/checkpoint bootui-sample-crac
```

The same container attempts creation in an empty volume and attempts restore from
a candidate on later starts, as long as the `bootui-crac` volume is reused.

Docker's default `/proc` restrictions prevent CRIU from restoring the checkpointed PID without `SYS_ADMIN`, even when
`CHECKPOINT_RESTORE` is available, and recreating the container's network interfaces requires `NET_ADMIN`. `SYS_ADMIN`
grants broad host access, so use this image only for local development on an isolated machine — never production or a
shared host.

> **Compatibility is deployment-specific.** If creation fails, inspect the preserved
> CRIU dump log and the exact runtime's release notes. CPU register handling, kernel
> support and bundled CRIU versions vary. Do not infer support from a vendor name
> or architecture, or assume that a checkpoint created elsewhere will restore here.

### How the checkpoint is taken

`spring.context.checkpoint=onRefresh` asks Spring to checkpoint after non-lazy
singleton initialization, before lifecycle start and the context-refreshed event.
It does not provide request warmup or guarantee cleanup of resources opened early.
This requires the
[`org.crac:crac`](https://crac.org/) adapter on the classpath (the sample app
declares it; the version is managed by the Spring Boot BOM) in addition to the
CRaC-enabled JDK. The default `dev` profile uses H2 and a simple in-memory cache
instead of external PostgreSQL and Redis. The CRaC image also enables
`spring.datasource.hikari.allow-pool-suspension=true`, allowing Spring Boot's
`HikariCheckpointRestoreLifecycle` to block new borrows while it drains a pool it manages.
This setting alone proves neither lifecycle ownership nor cleanup at the original
pre-start checkpoint. The sample app does not
implement any custom [`org.crac.Resource`](https://crac.org/) callbacks. Run the
BootUI **CRaC** panel's readiness scan first if you add code that holds OS
resources directly, then test the exact deployment separately.

> **BootUI must see an _active_ profile.** BootUI activates when one of its
> `bootui.enabled-profiles` (`dev,local,docker`) is in
> `Environment.getActiveProfiles()`. A profile set only through
> `spring.profiles.default` does **not** count, and `spring-boot-devtools` is
> stripped from the repackaged jar, so the CRaC image sets
> `SPRING_PROFILES_ACTIVE=dev` to turn BootUI on (and select H2). Because CRaC
> freezes configuration into the checkpoint, this must be set on the first start.

> **This recipe applies `JAVA_OPTS` only during creation.** It does not forward
> these flags on restore. Regenerate the checkpoint when changing its JVM flags or
> startup configuration. This is the entrypoint's contract, not a claim about all
> CRaC runtimes' restore-time options.
>
> A runtime may update some environment variables or system properties during restore,
> but already-cached application values and Spring bean configuration need not rebind.
> Set startup configuration (such as `BOOTUI_ALLOW_NON_LOCALHOST`) **before the first
> start** and use a fresh checkpoint to apply changes reliably.

### Using external services (PostgreSQL + Redis)

The default H2 profile keeps the demo self-contained. To checkpoint the sample
app against the real PostgreSQL and Redis services instead (the `docker` profile,
backed by [`compose.yaml`](./compose.yaml)), review resource ownership and startup timing:

- **Verify the managed lifecycle path.** Spring Boot provides
  `HikariCheckpointRestoreLifecycle` for supported Hikari pools; HikariCP itself
  does not implement CRaC callbacks. Configure
  `spring.datasource.hikari.allow-pool-suspension=true` before pool initialization.
  Spring Data Redis's managed `LettuceConnectionFactory` also has lifecycle support;
  arbitrary raw clients or shared external resources are not covered by that fact.
- **Review resources opened during initialization.** The original `onRefresh`
  checkpoint happens before lifecycle start, so it cannot inherit a blanket
  guarantee from on-demand stop/restart behavior. Open sockets can cause a
  `CheckpointOpenSocketException`; verify handling for the exact deployment.
- **Provide connectivity when the application needs it.** Initialization may
  already contact backing services, and restored work may need to reconnect.
  Reachability at every checkpoint is not a universal CRaC requirement.

Because of these constraints the external-services path is intentionally left as
an opt-in exercise rather than the default; start from the H2 setup above, then
wire in PostgreSQL/Redis and the matching `SPRING_DATASOURCE_*` /
`SPRING_DATA_REDIS_*` environment variables once you have verified the checkpoint
flow.

## Playwright suite

The Playwright end-to-end tests in [`e2e/`](e2e/README.md) drive the same
sample app and assert that every visible BootUI route loads. See the e2e
README for the run instructions.
