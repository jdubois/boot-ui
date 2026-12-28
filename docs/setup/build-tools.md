---
title: Set up Maven and Gradle build checks
description: Point BootUI at a local checkout, run offline checks and record Maven build timings.
---

# Set up Maven and Gradle build checks

**Unreleased change:** the latest release checks Maven projects only. BootUI now also checks Gradle projects
and shows setup help under **Home → Improve its build** when no build panel is available.

| Tool | What you can check | Offline command |
| --- | --- | --- |
| [Maven Build](../features/advisors.md#maven-build) | POMs, plugins, test execution, wrapper settings and build caching | `bootui maven doctor` |
| [Gradle Build](../features/advisors.md#gradle-build) | Groovy or Kotlin scripts, wrapper settings, dependency verification, locking and caches | `bootui gradle doctor` |

[Install the CLI](../CLI.md#install) and run the matching command from your checkout. Both commands work on
plain Java projects without Spring Boot, Quarkus or a BootUI dependency. They read local files without starting
an application, running the build or changing the project.

## Connect the running application

1. Start the application from the directory containing `pom.xml` for Maven, or `build.gradle`, `build.gradle.kts`,
   `settings.gradle` or `settings.gradle.kts` for Gradle. In an IDE, set the run configuration's working directory.
2. If the app starts elsewhere, set **one** environment variable in its launch configuration:
   `BOOTUI_MAVEN_ROOT` or `BOOTUI_GRADLE_ROOT`. Use the absolute path to the directory, not the file. Restart the app.
3. Open **Home → Improve its build**. Select **Maven Build** or **Gradle Build**, expand the project details and
   compare the checkout ID with the one printed by `doctor`. Choose **Run build checks** to refresh the panel.
   A terminal check does not update the running app.

If both build tools are present, select one with `BOOTUI_BUILD_TOOL=maven` or `BOOTUI_BUILD_TOOL=gradle`.
An explicit root also selects the tool. Conflicting settings disable detection.

## If the panel is still missing

- A packaged JAR does not contain a checkout. In a container, mount the sources read-only and use the path
  **inside** the container. The build file must be readable and not a symbolic link.
- For Quarkus, use JVM dev mode. Native mode does not expose build panels.
- Check the [build panel settings](../PROPERTIES.md#maven-builds). A disabled panel has no shortcut.
  A read-only advisor shows cached results but cannot start a scan.

## Record Maven timings

[Maven Dashboard](../features/developer-tools.md#maven-dashboard) compares recorded builds and shows where
modules, goals and downloads spend time. In a **trusted** Maven checkout, run `bootui maven observe -- ./mvnw verify`
twice to compare runs. Unlike `doctor`, this executes the build. Use `mvn` if there is no wrapper. The CLI and app
must share the same checkout and BootUI home. Gradle has no recording dashboard.

See the [build checks catalog](../BUILD-CHECKS.md) for individual rules and what an offline check cannot determine.
