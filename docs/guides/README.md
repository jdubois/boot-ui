---
description: Diagnose Hibernate queries, Spring Boot configuration, transactions and slow requests. Tune Java memory and JDBC pools, review Spring Security and connect an AI agent.
---

# Java and Spring Boot guides

Start with a problem you recognize. Each guide explains what to measure, shows a working comparison and gives
you a way to check your fix. If you're new to BootUI, try [Hibernate N+1](hibernate-n-plus-one.md#compare-the-responses):
two endpoints return the same orders, but only one asks the database for each customer separately.

## Understand Spring Boot

- [How to understand an unfamiliar Spring Boot application](understand-spring-boot.md)
- [Why is Spring Boot ignoring my application properties?](spring-boot-properties.md)
- [Why didn't Spring Boot create my bean?](spring-boot-auto-configuration.md)
- [Why isn't `@Cacheable` working?](spring-cacheable.md)
- [How to speed up Spring Boot startup](spring-boot-startup.md)

## Trace requests and background work

- [How to investigate a slow REST endpoint](slow-rest-endpoints.md)
- [Why did a failed import return HTTP 200?](errors-behind-http-200.md)
- [Why didn't my transactional event listener run?](transactional-event-listener.md)
- [What keeps running after the HTTP response?](work-after-response.md)
- [How to detect blocking JDBC calls in Spring WebFlux](webflux-blocking-calls.md)

## Diagnose database access

- [How to detect and fix Hibernate N+1 queries](hibernate-n-plus-one.md)
- [Hibernate lazy loading and Open Session in View](hibernate-lazy-loading.md)
- [How to batch Hibernate inserts and updates](hibernate-batching.md)
- [Why isn't `@Transactional` working?](spring-transactional.md)
- [How to tune a database connection pool](connection-pool-tuning.md)

## Investigate the JVM

- [Why is my Spring Boot application using so much memory?](java-memory-usage.md)
- [JVM tuning: size the heap within a memory limit](jvm-tuning.md)
- [How to distinguish thread contention from a deadlock](java-thread-contention.md)
- [How to find unexpected side effects in Java](java-side-effects.md)

## Configure Spring Security

- [Spring Security best practices: design access rules](spring-security-best-practices.md)
- [Common Spring Security pitfalls and misconfigurations](spring-security-pitfalls.md)

## Verify changes and builds

- [How to give an AI coding agent evidence from a running Java app](java-ai-agents.md)
- [Did the code my AI agent changed actually run?](verify-ai-code-changes.md)
- [How to catch performance regressions in CI](performance-regressions-ci.md)
- [How to make Maven builds faster](faster-maven-builds.md)

## Run the examples

Most examples use the Spring MVC sample with synthetic data in H2. For a quick look, run it with Docker
or Podman. For code execution, background work or side effects, [start it with the Java agent](#run-with-the-java-agent) instead.

```bash
docker run --rm --name bootui -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO jdubois/bootui-sample-app
```

Open [BootUI](http://localhost:8080/bootui) on the same machine. Leave the container running and use a second
terminal for the `curl` examples. Stop it with Ctrl+C to discard changes. The [sample image](../TRY-SAMPLE-APP.md)
follows `main`; the screenshots illustrate what to look for, not fixed timings or IDs.

For a guided exercise from diagnosis to a tested code change, take the [workshop](../workshop/README.md).

### Run with the Java agent

[Install the BootUI CLI](../CLI.md#install) for both options. For your own app, run this in a trusted
[application module](../CLI.md#run-from-source):

```bash
bootui run
```

This requests the Java agent and local MCP server for one launch without editing your build.
Use `bootui run --no-mcp` if you only need instrumentation, or `--no-agent` to skip instrumentation.

For the **sample routes** in these guides, stop the Docker container first. From the root of a trusted
[BootUI checkout](https://github.com/jdubois/boot-ui) with JDK 17 or later and a POSIX shell,
install the sample's unpublished Maven dependencies once, then launch the app on loopback:

```bash
./mvnw -pl bootui-spring-sample-app -am install -DskipTests
cd bootui-spring-sample-app
SERVER_ADDRESS=127.0.0.1 bootui run
```

On subsequent launches, repeat just the last line from the sample module. Open the console URL printed
by the CLI and check for `Java agent: ARMED`. In **Java Agent**, confirm the guide's sensors are recording.
Press Ctrl+C in the terminal to stop the app.
