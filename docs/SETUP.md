---
title: Set up the Spring Boot starter or Quarkus extension
description: Add BootUI to a Spring Boot MVC or WebFlux app with Maven or Gradle, activate a local profile and open the console. Find the matching Quarkus extension.
---

# Setup

For Spring Boot, add the [starter](#add-the-starter-dependency) to your MVC or [WebFlux](setup/webflux.md)
application. For Quarkus, use the [extension](setup/quarkus.md) that matches your Quarkus version.

**Unreleased:** the latest release has no [plain Java adapter](setup/standalone.md). Use the preview for
a development process without either framework.

To try BootUI without changing your build, [run an existing Spring Boot JAR in Docker](setup/environments.md#run-an-existing-spring-boot-jar-without-changing-its-build)
or [run from source with the CLI](#run-from-source).

## Prerequisites

- Java 17 or later
- Spring Boot 4.x application on `spring-boot-starter-web`, `spring-boot-starter-webmvc` or `spring-boot-starter-webflux`
- Maven or Gradle (or their local wrappers)

BootUI checks the host platform at startup and rejects proven incompatible framework generations. See
[Startup compatibility](FRAMEWORK-SUPPORT.md#startup-compatibility) for blocking errors, warnings, and the distinction
between a missing optional integration and an incompatible one.

## Add the starter dependency

For ordinary launches, BootUI ships dormant: it activates in the `dev` and `local` profiles, or when
`spring-boot-devtools` is on the classpath, and stays off in `prod` and `production`.

The starter brings no web stack of its own. Your application's `spring-boot-starter-web` keeps it a servlet
application on Tomcat, and BootUI binds to Spring MVC; a WebFlux application keeps `spring-boot-starter-webflux` and
the same starter binds to WebFlux. An application with neither starts no web server, and BootUI stays off.

::: tabs#build

@tab Maven

```xml
<dependency>
  <groupId>com.julien-dubois.bootui</groupId>
  <artifactId>bootui-spring-boot-starter</artifactId>
  <version>2.9.0</version>
</dependency>
```

@tab Gradle

```groovy
// Groovy DSL (build.gradle)
runtimeOnly 'com.julien-dubois.bootui:bootui-spring-boot-starter:2.9.0'
```

```kotlin
// Kotlin DSL (build.gradle.kts)
runtimeOnly("com.julien-dubois.bootui:bootui-spring-boot-starter:2.9.0")
```

:::

To keep the starter jar out of your production artifact, declare it in a dev-only build profile instead. See
[Activation and safety](setup/activation.md#scope-bootui-to-a-dev-only-profile).

## Run your app in development mode

Start the application with the `dev` profile active so BootUI turns on:

::: tabs#build

@tab Maven

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

@tab Gradle

```bash
./gradlew bootRun --args='--spring.profiles.active=dev'
```

:::

BootUI also activates when `spring-boot-devtools` is on the classpath. To decide explicitly instead of relying on the
`AUTO` default, set `bootui.enabled`:

```properties
bootui.enabled=ON
```

The `prod` and `production` profiles disable BootUI unless `bootui.enabled=ON` is set. An unrecognized value fails
closed and leaves BootUI disabled.

::: tip YAML parses `ON` as a boolean
In `application.yml`, `ON`, `OFF`, `yes`, `no`, `true`, and `false` are booleans, so `bootui.enabled: ON` arrives as
`true`. BootUI treats `ON`, `true`, and `yes` as enabled and `OFF`, `false`, and `no` as disabled, so
`bootui.enabled: ON` works unquoted.
:::

## Open the console

BootUI is now available at <http://localhost:8080/bootui>.

The [Home guides](features/README.md#home) help you choose a panel: understand the app, follow its behavior, tune its
performance, test its security, or review its code. To start an assessment, follow **Review its code**, open an available advisor and choose its run action
(for example **Run architecture checks**).
Regular advisor rows start collapsed; search or
filter by severity, open a row for its cached samples, and preview **Copy for AI** to share qualified evidence.
Source locations appear only when that advisor can establish them. See [Advisors](features/advisors.md).

If the console returns 404, check the startup diagnostic and the [symptom-first troubleshooting guide](setup/troubleshooting.md).
An ordinary inactive Spring AUTO installation explains how to activate it; deliberate OFF and disabled profiles remain
quiet at INFO. Do not enable BootUI in production just to remove the 404.

### Use a custom path

To move the console, set `bootui.path`:

```properties
bootui.path=/dev-console
```

The UI is then served at `/dev-console`, and the API, streams, downloads, writes, and MCP endpoint move to
`/dev-console/api/**`. The old `/bootui` mount returns 404; it is not kept as an alias.

To serve the API from a separate mount, set `bootui.api-path` as well:

```properties
bootui.path=/dev-console
bootui.api-path=/internal/bootui-api
```

Both paths are application-relative. A servlet context path, a WebFlux base path, or a Quarkus HTTP root path is
composed automatically, so `server.servlet.context-path=/host` with `bootui.path=/dev-console` produces
`/host/dev-console`. The UI receives the browser-visible paths at runtime, so no frontend rebuild is needed.

::: details Path validation rules
A path must be absolute and may contain only letters, digits, `-`, `_`, `.`, `~`, and `/`. Trailing slashes are
stripped first, so `/dev-console/` is accepted. BootUI then fails startup for `/`, blank values, `.` and `..` segments,
query and fragment components, encoded separators, consecutive interior slashes, and routing patterns. A custom
`bootui.path` may not live under the reserved `/bootui/**` namespace. See the [property reference](PROPERTIES.md#custom-ui-and-api-paths).
:::

## Use the CLI (optional)

If your application is already running with BootUI, [install the CLI](CLI.md#install) and try a read-only
diagnostic from another terminal. The CLI needs Java 17 or later, but it doesn't need MCP.

```bash
bootui --url http://localhost:8080 beans
```

See the [command line reference](CLI.md) for custom URLs, output formats and other diagnostics.

### Run from source

[`bootui run`](CLI.md#run-from-source) starts your app with BootUI for one launch without
editing `pom.xml` or your Gradle build. It reuses a compatible starter or extension if you already have one.

**Unreleased:** the latest release does not launch [plain Java projects](setup/standalone.md#run-a-project-without-editing-it).
The preview supports Maven's configured `exec:java` main class and Gradle's `application` plugin.

<RunQuickstart />

For a multi-module Spring Boot project, run `bootui run` from the application module, not the reactor root.
If it depends on sibling modules, [install them first](CLI.md#run-from-source).

### Record a Maven build

For Spring Boot and Quarkus, `bootui run` records the Maven launch, not a full build. To see all modules in
[Maven Dashboard](features/developer-tools.md#maven-dashboard), run this from the reactor root:

```bash
bootui maven observe -- ./mvnw verify
```

Let the build finish, then start the app in the same checkout and select `verify` in **Build history**.
To [check Maven configuration](CLI.md#maven-builds) without running a build, use `bootui maven doctor`.

## Use it from a coding agent (optional)

The dependency gives your application BootUI; it does not tell your coding agent that BootUI is there. To let Claude
Code or GitHub Copilot CLI investigate your running application, install the BootUI plugin:

```text
/plugin marketplace add jdubois/boot-ui
/plugin install bootui@bootui
```

In GitHub Copilot CLI, run `copilot plugin install jdubois/boot-ui:plugins/bootui`. The plugin adds the `bootui`
skill, its investigation playbooks, the MCP connection, and BootUI agents, without edit tools, that the client can delegate to
when you ask to make the application faster, leaner, or safer. Enabling the MCP server or installing the CLI is
recommended; see [Requirements and recommended setup](AI-AGENTS.md#requirements-and-recommended-setup).

## What to read next

Everything below is optional.

| If you want to                                                     | Read                                                             |
| ------------------------------------------------------------------ | ---------------------------------------------------------------- |
| Understand when BootUI turns on, or keep it out of your prod build | [Activation and safety](setup/activation.md)                     |
| Run BootUI on WebFlux or Quarkus                                   | [Spring WebFlux](setup/webflux.md) · [Quarkus](setup/quarkus.md) |
| Query your running application from a terminal                    | [Command line](CLI.md)                                          |
| Run inside Docker, or in a command-line app                        | [Non-standard runtimes](setup/environments.md)                   |
| Try BootUI on a built Spring Boot JAR in Docker   | [Run an existing JAR](setup/environments.md#run-an-existing-spring-boot-jar-without-changing-its-build) |
| See which methods ran, and whether your change did                 | [Java agent](setup/java-agent.md)                                |
| Fix something that is not working                                  | [Troubleshooting](setup/troubleshooting.md)                      |
| Look up a property                                                 | [Property reference](PROPERTIES.md)                              |
| See what each panel does                                           | [Features](features/README.md)                                   |
| Know what BootUI does not do yet, per stack                        | [Known limitations](KNOWN-LIMITATIONS.md)                        |

::: tip Using the MySQL panel
The [MySQL panel](features/database.md#mysql) reuses a configured application JDBC datasource and MySQL Connector/J. It
creates no monitoring pool, requires no Hibernate, and starts no database or workload. Keep credentials in the
application's existing secure configuration. Oracle MySQL 8.4 LTS and 9.7 LTS are the tested server lines. MariaDB
reached through MySQL Connector/J is read but unsupported, and R2DBC-only access is not covered.
:::
