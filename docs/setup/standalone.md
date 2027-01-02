---
title: Plain Java setup
description: Start a loopback console in a plain Java development process and inspect it from the browser or CLI.
---

# Plain Java setup

**Unreleased:** the latest release does not include `bootui-standalone`. To try it, build from a BootUI
checkout with `./mvnw -B -ntp -pl bootui-standalone -am install`. Use the checkout's version and the
same local Maven repository in your application (`mavenLocal()` for Gradle).

Use this adapter for a local Java program without Spring Boot or Quarkus. If you only want to
[check a Maven or Gradle build](build-tools.md), use the CLI without changing your application.

## Run a project without editing it

**Unreleased:** the latest release of `bootui run` does not launch plain Java. With a matching source-built
CLI and the standalone and agent artifacts in your build's repositories, run `bootui run` from a trusted
application directory. See [supported Maven and Gradle builds](../CLI.md#run-from-source). You do not need
the entry point below. The isolated launch does not provide Architecture or Servlet capture.

## Add the dependency

Use a full JDK 17 or later with `jdk.httpserver`. Put the dependency and the entry point below in a
development-only module or source set. The adapter needs its runtime dependencies, including the UI,
engine and thin CLI client. It does not require a web framework or Java agent.

::: tabs#build

@tab Maven

Set `bootui.version` to a BootUI version that includes the standalone adapter.

```xml
<dependency>
  <groupId>com.julien-dubois.bootui</groupId>
  <artifactId>bootui-standalone</artifactId>
  <version>${bootui.version}</version>
</dependency>
```

@tab Gradle (Kotlin)

Set `bootuiVersion` in `gradle.properties` to a BootUI version that includes the standalone adapter.

```kotlin
val bootuiVersion: String by project
dependencies {
    implementation("com.julien-dubois.bootui:bootui-standalone:$bootuiVersion")
}
```

:::

## Start and stop the console

Pass `-Dbootui.enabled=true` to the application JVM or set `BOOTUI_ENABLED=true`. The flag alone
does nothing. Call `BootUi.start()` from the development entry point and keep the handle open while
your application runs:

```java
package example;

import io.github.jdubois.bootui.standalone.BootUi;

public class DevMain {
    public static void main(String[] args) throws Exception {
        try (var console = BootUi.start()) {
            console.url().ifPresent(System.out::println);
            System.in.read(); // Replace with your application's work.
        }
    }
}
```

Open the printed `http://127.0.0.1:<port>/bootui/` URL. Press Enter to stop the example. Without the
flag, `url()` is empty and no listener or discovery file is created. Closing the handle releases the
port and removes the console's discovery file. The console does not keep a finished process alive.

Only one console can run per class loader. A second start or a busy fixed port fails rather than
reusing another listener. Never expose the port through a proxy. Plain Java has no production-profile
check: keep this entry point out of production, native images and AOT-cached launches.

## Start without changing the application

**Unreleased:** the latest release cannot start a console from the Java agent. For a trusted local
development launch, build `bootui-agent` from the same checkout. Prepare a separate directory with
the companion JARs, then pass its absolute path to `-javaagent`:

```bash
# From the BootUI checkout, after setting VERSION to the checkout's version
./mvnw -B -ntp -pl bootui-agent,bootui-standalone -am install
./mvnw -B -ntp -pl bootui-standalone dependency:copy-dependencies \
  -DincludeScope=runtime -DoutputDirectory="$PWD/bootui-standalone/target/companions"
cp "bootui-standalone/target/bootui-standalone-$VERSION.jar" bootui-standalone/target/companions/
java -Dbootui.enabled=true \
  "-javaagent:$PWD/bootui-agent/target/bootui-agent-$VERSION.jar=standalone=$PWD/bootui-standalone/target/companions" \
  -jar /path/to/application.jar
```

Use a fresh, trusted directory. The agent checks BootUI versions and loads the companions separately
from your application. It downloads nothing. A missing or mismatched companion leaves the application
running without a console. Architecture is unavailable because the isolated loader cannot resolve all
application classes. The agent stays dormant: this does not turn on sensors. Do not combine this
launch with `BootUi.start()` or a framework adapter. Attaching to an already running JVM does not start a console.
For a modular launch, add `--add-modules jdk.httpserver`. Set any `sun.net.httpserver.*` JVM options before
launch: the agent starts the JDK HTTP server before `main`.

## Capture Jakarta Servlet requests

**Unreleased:** the latest release has no Servlet filter for plain Java. For a local Jakarta Servlet 5+
application, add the standalone dependency to your development deployment. Register the filter below in
`web.xml` **instead of** calling `BootUi.start()` or using the agent launch. The container supplies the Servlet API.

```xml
<filter>
  <filter-name>bootui</filter-name>
  <filter-class>io.github.jdubois.bootui.standalone.BootUiServletFilter</filter-class>
  <async-supported>true</async-supported>
</filter>
<filter-mapping>
  <filter-name>bootui</filter-name>
  <url-pattern>/*</url-pattern>
  <dispatcher>REQUEST</dispatcher>
</filter-mapping>
```

Enable the console with `-Dbootui.enabled=true` on the development JVM. The container starts and closes
the separate loopback listener with the filter. Use the printed port, not the application port. Reserve
`/bootui` on the host: the filter blocks the packaged UI there, including welcome files and extension
mappings, even when off. An application servlet explicitly mapped under `/bootui` still owns its mapping.

[HTTP Exchanges](../features/diagnostics.md#http-exchanges) shows method, declared servlet mapping, status and
duration, including async completions. A front controller mapped to `/` groups all its requests together.
The filter skips missing mappings and patterns longer than 512 characters. Rankings use a leading slash
for extension patterns such as `*.jsp`.
This does not discover JAX-RS methods, expose sessions or provide request profiles. Remove both the filter
and dependency from production deployments.

## Inspect the running JVM

Run `bootui instances`, then `bootui --app <instanceId> threads --limit 10`. CLI access and discovery
are on by default. MCP is off; to connect an agent, enable it in **MCP Server** and copy the displayed URL.
Use `-Dbootui.read-only=true` to refuse actions on all three interfaces.

See [available panels and limits](../FRAMEWORK-SUPPORT.md#plain-java-preview),
[standalone settings](../PROPERTIES.md#plain-java-preview) and the [command table](../CLI.md#every-command).
`bootui ci` does not assess plain Java.
