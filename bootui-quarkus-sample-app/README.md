# BootUI Quarkus Sample App

A reference [Quarkus](https://quarkus.io/) application that demonstrates the BootUI developer console,
the Quarkus analogue of [`bootui-spring-sample-app`](../bootui-spring-sample-app). It exists so every BootUI panel that
ships on Quarkus has realistic, non-sensitive data to show, and as the integration target for the Quarkus
e2e suite.

## What it wires up

Each ingredient maps to a BootUI panel, mirroring the Spring sample's demo intent:

| Ingredient (Quarkus extension)                 | Panels it feeds                            |
| ---------------------------------------------- | ------------------------------------------ |
| `quarkus-rest` (+ Jackson)                     | REST API advisor, Mappings, demo endpoints |
| `quarkus-hibernate-orm-panache`                | Hibernate advisor, Database, SQL Trace     |
| `quarkus-jdbc-postgresql` + Dev Services       | Connection Pools, Dev Services             |
| `quarkus-flyway` / `quarkus-liquibase`         | Flyway, Liquibase                          |
| `quarkus-cache`                                | Cache                                      |
| `quarkus-scheduler`                            | Scheduled Tasks                            |
| `quarkus-security` (+ elytron properties file) | Security Logs, Quarkus advisor             |
| `quarkus-smallrye-health`                      | Health                                     |
| `quarkus-micrometer-registry-prometheus`       | Metrics                                    |
| `quarkus-opentelemetry`                        | Traces                                     |
| `quarkus-langchain4j-ollama`                   | AI Framework                               |

## Demo endpoints

The welcome page uses BootUI's default theme and a compact action lab. **Requests** is the first and default tab;
**Runtime**, **Threads**, **Data**, **Security**, and **Integrations & AI** follow in the console's menu order.
Arrow keys, Home, and End navigate the tabs; URL fragments preserve the selected group. Tab changes run no requests.
Raw responses stay under **Response details**, which opens automatically on failure.

The **Threads** tab runs the existing slow endpoint for five seconds so its waiting worker can be inspected with
**Thread source → Live**, **Capture snapshot → Contention**, or **Observe threads → Observe & compare**. No Java agent is
required, and explicit investigations work in low-footprint mode. This is a timed-wait demo, not a deadlock.
The LangChain4j form stays in **Integrations & AI** and retains its prompt and response when tabs change.

`SampleResource` (`/api/sample/*`) mirrors the Spring sample's `SampleController`: `hello`, `products`,
`product-search`, `metrics-burst`, `allocate`, `slow`, `pool-stress`, `chained`, and `boom`. The
`advisor/hibernate` package contains intentional JPA mapping anti-patterns (the Hibernate advisor scans the
metamodel on an explicit scan, so they are flagged without needing rows), and `ArchitectureIssuesResource` supplies
advisor findings. Secured endpoints (`/admin`, `/api/secure`) require the `admin`/`admin` account.

`GET /api/secure/products` (`SecureResource`, admin/admin, backed by a live SQL query) is also the endpoint
the Spring sample app's "Call the Quarkus sample app" button calls over HTTP — see
[Cross-service trace demo](../bootui-spring-sample-app/README.md#cross-service-trace-demo-with-the-quarkus-sample-app)
in the Spring sample's README.

`InsightSeedResource` (`/api/insights/*`) seeds the Runtime Insights observations Quarkus records, each beside the
counterexample it must not report: orders loaded line by line and joined, a GET that writes an audit row, JDBC in a
`@NonBlocking` route on the event loop, an anonymous debug reset, and a payroll report reachable anonymously as
`/api/insights/reports/PAYROLL` because its permission path matches case-sensitively. With the app running, send the
traffic with `cd e2e && node scripts/insights-demo.mjs http://localhost:8082`, then open Runtime Insights. Never copy
these routes into an application.

## Running from source

Quarkus Dev Services starts a throwaway PostgreSQL container, so **Docker (or Podman) must be running**.
Install the extension (and its dependencies) once, then launch the sample in dev mode:

```bash
./mvnw -pl bootui-quarkus-sample-app -am -DskipTests install
./mvnw -f bootui-quarkus-sample-app/pom.xml quarkus:dev
```

`./bootui-quarkus-sample-app/run-local.sh` does both, with the isolated `.m2` head and shared `~/.m2/bootui-tail` tail
repository, and forwards additional Maven arguments to `quarkus:dev`.

Then open the console at <http://localhost:8082/bootui/> and the landing page at <http://localhost:8082/>.
Ollama is optional: the chat endpoint returns a clear "AI unavailable" response when it is not reachable.

BootUI activates automatically under `quarkus:dev` (development launch mode). In a packaged production run
(`java -jar`, NORMAL launch mode) the console stays dark by design — there is no runtime flag to force it on.

> Run from source on **JDK 17 to 27**: Hibernate ORM's ByteBuddy enhancement cannot augment class files
> newer than the platform's ByteBuddy recognizes (Java 27), so augmentation is skipped on JDK 28+. The platform
> version comes from `quarkus.platform.version` in the root POM; use its supported JDKs for normal development.
> JDK 26 and 27 also have compatibility coverage in this repository. The Docker image below
> sidesteps this by building inside JDK 21.

When run from source this way, this app's spans are also exported over OTLP/HTTP to the Spring sample app's
BootUI (`quarkus.otel.exporter.otlp.endpoint` in `application.properties`, defaulting to
`http://localhost:8080/bootui/api/otlp`), demonstrating the Traces panel's aggregator topology — see
[Cross-service trace demo](../bootui-spring-sample-app/README.md#cross-service-trace-demo-with-the-quarkus-sample-app).
This is harmless if the Spring app is not running (the export just fails quietly in the background); it is
disabled in the Docker image below, which has no Spring app nearby.

### Run it with the BootUI Java agent

```bash
./bootui-quarkus-sample-app/run-local-agent.sh
```

It builds the agent with the sample and passes it to the dev-mode JVM through `-Djvm.args=-javaagent:…`, with the
agent's default sensors; live reload claims the agent again. Set `BOOTUI_AGENT_JAR` to use another agent jar, and
`BOOTUI_AGENT_SENSORS` to choose the sensors. `./bootui-quarkus-sample-app/run-local-all.sh` turns on every sensor the
agent ships, the opt-in ones included. A `-Djvm.args` argument passed to either script replaces the agent.

## Optional MySQL diagnostics

The `mysql-diagnostics` Maven profile adds Connector/J through `quarkus-jdbc-mysql`; the matching runtime profile adds a
**named** `mysql` datasource. The default PostgreSQL datasource, Hibernate model, and migration demos are unchanged.
Neither profile is active by default, and MySQL Dev Services is explicitly disabled.

Use Oracle MySQL 8.4 LTS or 9.7 LTS (the live fixtures pin `mysql:8.4.6` and `mysql:9.7.2`);
MariaDB is read but unsupported. Set connection
details for an existing
local synthetic database and its restricted account outside source control:

```bash
export BOOTUI_SAMPLE_MYSQL_URL='jdbc:mysql://localhost:3306/bootui_mysql?connectTimeout=3000&socketTimeout=5000'
export BOOTUI_SAMPLE_MYSQL_USERNAME='bootui_reader'
# Set BOOTUI_SAMPLE_MYSQL_PASSWORD in your shell or secret manager; do not commit it.
./mvnw -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-sample-app -am -Pmysql-diagnostics -DskipTests install
./mvnw -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -f bootui-quarkus-sample-app/pom.xml -Pmysql-diagnostics quarkus:dev \
  -Dquarkus.profile=dev,mysql-diagnostics
```

Create a small disposable schema/table and run a few SELECTs deliberately using your database client to provide
statement and table observations. BootUI never seeds data, changes instrumentation, or runs a database query when
you open the panel: choose **Run MySQL read** to collect. Read-only BootUI policy blocks that external action while
still allowing the last cached report. Missing monitoring grants produce partial evidence, not a clean bill of
health; see [MySQL permissions, scopes, and limitations](../docs/features/database.md#mysql) before adding grants.
Do not point the sample at production or use root as its datasource account. Stop the sample and remove only your
disposable schema/container when finished.

The extension's real-MySQL HTTP integration test is separate from the ordinary Docker-free H2 suite:

```bash
./mvnw -Dmaven.repo.local="$PWD/.m2" -Dmaven.repo.local.tail="$HOME/.m2/bootui-tail" \
  -pl bootui-quarkus-integration-tests/datasource \
  -Pmysql-live test -Dtest=BootUiQuarkusMySqlLiveTest
```

Use JDK 17 to 27 and a running Docker daemon. This explicit lane fails rather than silently skipping if Docker
or the pinned server is unavailable. Install current reactor dependencies first when working from source.

## Importing into an IDE (IntelliJ IDEA)

This module is part of the **always-on** Maven reactor, so IntelliJ imports it as a Java/Maven module on
**any** JDK — including JDK 28+. Only the Quarkus build-time augmentation is skipped on a JDK newer than the
platform's ByteBuddy recognizes (the `skip-quarkus-build-on-unsupported-jdk` profile in this module's `pom.xml`); the
sources still compile and resolve, so code intelligence works in the IDE regardless of the importer JDK.

If you are on an older checkout (where the whole module sat behind a JDK-`[17,26)` profile) and IntelliJ shows
it as _"not a Java/Maven project"_, point the Maven importer at a JDK the platform supports and reload:

- **Settings → Build, Execution, Deployment → Build Tools → Maven → Importing → "JDK for importer"** → pick a
  JDK 17 to 27.
- **File → Project Structure → Project → SDK** → set the project SDK to the same JDK.
- In the **Maven tool window**, **Reload All Maven Projects**. The current checkout needs no
  `quarkus-sample-app` profile: the module is always in the reactor.

To actually run or augment the app from the IDE (`quarkus:dev`) you still need a JDK 17 to 27, for the same
Hibernate ByteBuddy reason as above; on JDK 28+ the module imports and compiles but does not augment.

## Docker image

[`Dockerfile-quarkus`](../Dockerfile-quarkus) at the repository root builds a self-contained JVM image that
runs this app with the BootUI console, **Docker-free** (in-memory H2 — no PostgreSQL Dev Service needed):

```bash
docker build -f Dockerfile-quarkus -t bootui-sample-app-quarkus .
docker run --rm -p 127.0.0.1:8082:8082 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO bootui-sample-app-quarkus
# then open http://localhost:8082/bootui
```

This is the **only** image flavor for Quarkus — deliberately no AOT, GraalVM native, or CRaC variants
(Quarkus builds native images itself, and BootUI's GraalVM/CRaC advisors are Spring-oriented and report _not
applicable_ on Quarkus). Because BootUI activates only outside production launch mode, the image launches the
app in **source-based dev mode** (`quarkus:dev`), which is why it needs a full JDK base and is larger
than the Spring sample's distroless image. `BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO` lets
the host browser reach BootUI through Docker's bridge gateway while the Host allow-list and CSRF defenses stay
in force. The image keeps this app's own dev port, 8082 (matching `quarkus.http.port` in
`application.properties`), so the port is identical whether you run it from source or via Docker.

The sample Flyway/Liquibase migrations are off by default for a faster boot (Hibernate still creates the demo
tables). Re-enable them to populate the Flyway/Liquibase panels:

```bash
docker run --rm -p 127.0.0.1:8082:8082 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -e QUARKUS_FLYWAY_MIGRATE_AT_START=true -e QUARKUS_LIQUIBASE_MIGRATE_AT_START=true \
  bootui-sample-app-quarkus
```

## Not published to Maven Central

Like `bootui-spring-sample-app`, this module sets `<maven.deploy.skip>true</maven.deploy.skip>` and is never released
to Maven Central. Like the Spring sample images, the Docker image above is built from this repository and
published to Docker Hub as `jdubois/bootui-sample-app-quarkus`; see [Try the sample app](../docs/TRY-SAMPLE-APP.md#quarkus-image).
