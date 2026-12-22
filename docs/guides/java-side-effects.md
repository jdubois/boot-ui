---
description: Trace a subprocess, file access or network connection back to a Java method. Compare two implementations of a runtime version lookup.
---

# How to find unexpected side effects in a Java application

A method named `version()` looks cheap. One implementation reads the running JVM's version; another
launches a second Java process. Both can print a convincing answer. Only one pays process startup costs.

## Compare the implementations

[Run the Spring MVC sample with the Java agent](README.md#run-with-the-java-agent). Check that the
`processes` sensor is recording. The first request below deliberately starts a short-lived local Java
subprocess; the second stays in the current JVM.

```bash
url=http://localhost:8080/api/side-effects
curl -fsS "$url/java-version"
curl -fsS "$url/runtime-version"
```

Open **Side Effects → Files and processes** and find **Processes the application starts**. Look for the
`java` command, its exit status and `JavaVersionReporter.version`. Match the route before drawing a
conclusion: a process started during application startup doesn't belong to either request.

![The Java version route and its originating method in the process table](../images/guide-processes.webp)

## Check what an HTTP client trace can miss

With the `network` sensor recording, call `curl -fsS "$url/sdk-call"` and then
`curl -fsS "$url/rest-call"` in the same shell. Both talk to the sample on localhost. The SDK opens
its own socket, while the second path uses a recorded Spring client. Compare **Network** with
**REST Client**. A connection isn't an HTTP request: one connection can serve many requests.

The **Files and processes** tab also groups operations by path pattern. Check whether a file belongs to
startup, a logging library or the request itself. These sensors record metadata, not file contents, process
arguments or network payloads. Read [sensor limits](../features/java-agent.md#side-effects) before treating
an empty table as proof.

## Remove the unnecessary work

If you need the current JVM's version, use `Runtime.version()` and test the version components your caller
needs. It won't tell you which executable a separately configured tool would launch. Repeat the request,
check the result and verify that the process count for the new execution no longer increases.
