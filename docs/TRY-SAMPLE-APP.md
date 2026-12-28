---
title: Run the Spring Boot sample app with Docker or Podman
description: Try BootUI without installing a JDK. Run the Spring MVC sample, compare Hibernate queries or switch to the WebFlux or Quarkus image.
---

# Try the sample app

The fastest way to see BootUI is to run a published sample-app image. No clone, no build, and no JDK are required —
only a Docker-compatible engine such as Docker Desktop, Docker Engine, or Podman.

The images are rebuilt nightly from `main`, so they include the runtime journal and Runtime Insights.

```bash
docker run --rm --name bootui -p 127.0.0.1:8080:8080 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app
```

While it's running, the container appears as `bootui` in tools such as Portainer.
Open <http://localhost:8080/bootui> from a browser on the same machine.
Compare [two requests that return the same orders with different SQL](guides/hibernate-n-plus-one.md)
or pick another [hands-on guide](guides/README.md).

`BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO` lets the browser on your host reach BootUI through Docker's bridge gateway while
the Host allow-list and cross-site-write defenses stay in force. See
[running inside a Docker container](setup/environments.md#running-inside-a-docker-container), or build
`Dockerfile-spring-runner` to [try your own Spring Boot 4 JAR](setup/environments.md#run-an-existing-spring-boot-jar-without-changing-its-build)
without changing its build.

## Try the Maven panels from source

From a BootUI checkout, use a [CLI with launch support](SETUP.md#run-from-source) and the
[worktree Maven settings](https://github.com/jdubois/boot-ui/blob/main/AGENTS.md#parallel-worktrees).
Build the sample and its dependencies from the root, then launch from the application module:

```bash
bootui maven observe -- ./mvnw -pl bootui-spring-sample-app -am install
cd bootui-spring-sample-app
bootui run
```

In [Maven Dashboard](features/developer-tools.md#maven-dashboard), select `install` rather than the launch.
Repeat the same build from the root to compare timings. [Maven Build](features/advisors.md#maven-build)
checks the checkout without starting another build.

## Available images

Each flavor listens on one fixed port, identical whether you run it from Docker or from source with Maven.

| Image                                                       | Port | What it demonstrates                                                |
| ----------------------------------------------------------- | ---- | ------------------------------------------------------------------- |
| `jdubois/bootui-sample-app`                                 | 8080 | Spring Boot servlet on a plain JVM                                  |
| [`jdubois/bootui-sample-app-aot`](#jvm-aot-image)           | 8080 | The same app with Spring AOT and the JDK 25 AOT class loading cache |
| [`jdubois/bootui-sample-app-native`](#graalvm-native-image) | 8080 | The same app as a GraalVM native image                              |
| [`jdubois/bootui-sample-app-crac`](#crac-image)             | 8080 | The same app restored from a CRaC checkpoint, on Linux only         |
| [`jdubois/bootui-sample-app-webflux`](#webflux-image)       | 8081 | The reactive adapter on Netty                                       |
| [`jdubois/bootui-sample-app-quarkus`](#quarkus-image)       | 8082 | The Quarkus extension, in dev mode                                  |

## What the default profile gives you

Every image is Docker-free and runs on an in-memory H2 database, so no PostgreSQL, Redis, or Ollama is needed.

On the four Spring servlet images, the sample app's `dev` profile also uses an in-memory cache and excludes the Spring
AI auto-configuration. Most panels work normally, including Configuration, Database, Spring Data, Flyway, and
Liquibase. The sample's own Chat page reports that no model is reachable, and Dev Services lists no containers. The AI
Framework panel itself stays available, because it is gated on Spring AI being on the classpath rather than on a
configured model; it simply shows no captured conversations.

The Quarkus sample differs: it builds on LangChain4j rather than Spring AI, and the Spring-specific panels are marked
not applicable there.

Database migrations are disabled for a faster boot. To populate the Flyway and Liquibase panels, turn them back on:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -e SPRING_FLYWAY_ENABLED=true -e SPRING_LIQUIBASE_ENABLED=true \
  jdubois/bootui-sample-app
```

The WebFlux image takes the same two variables on port 8081, and the Quarkus image uses
`QUARKUS_FLYWAY_MIGRATE_AT_START=true` and `QUARKUS_LIQUIBASE_MIGRATE_AT_START=true` on port 8082.

Three images cannot be changed this way:

- The **AOT** and **native** images run Spring AOT with the migrations disabled, which freezes that decision into the
  generated context. Setting the variables at runtime leaves the Flyway and Liquibase panels reporting
  `No Flyway beans are available`. Rebuild with the flags removed from the `process-aot` configuration instead.
- The **CRaC** image takes its checkpoint with migrations off, so the variables must be set on the run that _creates_
  the checkpoint. An existing checkpoint has to be regenerated.

## JVM + AOT image

`jdubois/bootui-sample-app-aot` combines two Ahead-of-Time optimizations on the plain JVM image. It needs no GraalVM
toolchain and no CRIU privileges:

- **Spring AOT** pre-generates the application context wiring at build time, replacing dynamic CGLIB proxies and
  reflection with static factory code.
- **The JDK 25 AOT class loading cache (JEP 483)** records class loading and linking during a training run in the
  Docker build and replays it on every start.

```bash
docker run --rm -p 127.0.0.1:8080:8080 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app-aot
```

Historical sample measurements showed roughly 40–45 % off the Spring-reported startup time (about 9.7 s down to
5–6 s) for a 70–100 MB larger image. These have not been rerun for the current v2 code and are not startup guarantees.

`-e SPRING_PROFILES_ACTIVE=...` still changes which property files are loaded, but it cannot change which beans exist.
Spring AOT evaluated the profile and property conditions when the image was built, so bean selection is fixed whatever
you pass at runtime.

::: details The JVM crashes during an advisor scan

JDK 25 through 25.0.4 can crash with `SIGILL` in `~AdapterBlob` when an AOT cache built on one CPU runs on another CPU
with different instruction support. The application starts normally and crashes only when a scan reaches the affected
code. This is [OpenJDK JDK-8388703](https://bugs.openjdk.org/browse/JDK-8388703), whose fix is scheduled for JDK
25.0.5.

`Dockerfile-aot` already disables CPU-specific method adapter caching during training and at runtime, while keeping
Spring AOT and the class loading cache enabled. For an image that still crashes, apply the same workaround without
replacing its existing JVM options:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -e 'JDK_JAVA_OPTIONS=-XX:+UnlockDiagnosticVMOptions -XX:-AOTAdapterCaching' \
  jdubois/bootui-sample-app-aot
```

:::

## GraalVM native image

`jdubois/bootui-sample-app-native` is a [GraalVM](https://www.graalvm.org/) native image. Historical sample measurements
reported about 0.3 s of application startup; the current v2 code has not been remeasured:

```bash
docker run --rm -p 127.0.0.1:8080:8080 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app-native
```

A native image freezes auto-configuration during AOT, so both the `dev` profile and the disabled migrations are baked
in at build time. Rebuild the image to change them.

[`docker-compose-native.yml`](https://github.com/jdubois/boot-ui/blob/main/docker-compose-native.yml) runs it against
PostgreSQL. It also starts Redis and points the application at it, but the native image is built with the `dev`
profile, which excludes the Redis auto-configuration, so those beans are not restored by runtime configuration alone.

::: tip Rebuild older native images for the Security advisor
The advisor needs BootUI's private-field reflection hints compiled into the executable, not only in a replacement JAR.
The sample keeps usable results from its three chains but still reports partial coverage for unsupported observations,
rather than claiming a complete security assessment. See
[Security checks](SECURITY-CHECKS.md#availability-and-bounds).
:::

## CRaC image

`jdubois/bootui-sample-app-crac` uses
[CRaC](https://docs.spring.io/spring-framework/reference/integration/checkpoint-restore.html) to restore a
pre-initialized application context. Historical sample measurements reported about 0.11 s of application restore;
the current v2 code has not been remeasured. The checkpoint is taken at `onRefresh`, after non-lazy singleton
initialization but before lifecycle start, so it is not a fully warmed-up application.

It runs on a **Linux** host only, needs elevated privileges for [CRIU](https://criu.org/), and keeps its checkpoint in
a volume so it survives container restarts:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  --cap-add=CHECKPOINT_RESTORE --cap-add=SYS_PTRACE --cap-add=SYS_ADMIN --cap-add=NET_ADMIN \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  -v bootui-sample-app-crac:/opt/crac/checkpoint \
  jdubois/bootui-sample-app-crac
```

The first start boots once to write the checkpoint; later starts restore it. Run
`docker volume rm bootui-sample-app-crac` to force a fresh checkpoint. For details, see
["Run it with CRaC"](https://github.com/jdubois/boot-ui/blob/main/bootui-spring-sample-app/README.md) in the sample app
README.

## WebFlux image

`jdubois/bootui-sample-app-webflux` serves the same console at `/bootui`, backed by the reactive build of the BootUI
engine on Netty:

```bash
docker run --rm -p 127.0.0.1:8081:8081 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app-webflux
```

Then open <http://localhost:8081/bootui>.

The reactive adapter supports every panel except HTTP Sessions, including every advisor scan and every action. A few
are reactive equivalents rather than the servlet behaviour: the Security advisor runs its WebFlux-native 32-rule
catalogue, and the raw Spring Security panel shows the reactive `SecurityWebFilterChain` pipeline with explanations
marked best effort. See [Framework support](FRAMEWORK-SUPPORT.md#spring-webflux).

What a _panel_ shows still depends on the application's own dependencies, and this sample is a minimal one. It has no
JPA and no Spring AI, so the Hibernate and AI panels report themselves unavailable here even though the adapter
supports them.

There is one WebFlux flavor, with no AOT, native, or CRaC variant: the reactive sample exists to exercise the reactive
adapter, not to demonstrate every JVM startup technique twice.

## Quarkus image

`jdubois/bootui-sample-app-quarkus` serves the same console at `/bootui`, backed by the Quarkus build of the engine:

```bash
docker run --rm -p 127.0.0.1:8082:8082 -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app-quarkus
```

Then open <http://localhost:8082/bootui>.

BootUI activates only outside Quarkus' production launch mode, so the image starts the application in dev mode. That
requires a full JDK base image, which makes it larger than the Spring images.

Most panels are live. A handful target Spring-specific concepts and are marked _not applicable_ — see
[what is not on Quarkus](FRAMEWORK-SUPPORT.md#what-is-not-on-quarkus). There is no AOT, native, or CRaC variant:
Quarkus builds native images itself, and BootUI's GraalVM and CRaC advisors are Spring-oriented.

## Want the full experience?

To exercise every panel with PostgreSQL, Redis, and Ollama, run the sample app with the `docker` profile from a
checkout of the repository. See the
[sample app README](https://github.com/jdubois/boot-ui/blob/main/bootui-spring-sample-app/README.md#run-it-with-docker).
