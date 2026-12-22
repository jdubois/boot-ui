---
description: Measure a slow multi-module Maven build, identify expensive plugin goals and compare serial and parallel runs without skipping verification.
---

# How to make Maven builds faster without skipping tests

A six-minute build spends four minutes in one module. Adding workers may help if independent modules
are waiting, but it won't split a single slow plugin execution. Find the part of the build that determines
when the rest can finish.

## Establish a repeatable baseline

If your application depends on unpublished sibling modules, install them once from the trusted project
root before timing anything: `./mvnw -pl :your-app -am install`. Replace `your-app` with the application's
Maven artifact ID. `verify` alone doesn't install dependencies for a standalone `bootui run`.

Keep the checkout, JDK, Maven wrapper, profiles, test selection and local repository fixed.
Run `time ./mvnw -B verify` twice in a POSIX shell. Separate a first run that
downloads dependencies from a warm build. Don't compare `clean verify` on one side with `verify` on the other.

With the [BootUI CLI](../CLI.md#install), record two successful runs from the project root:

```bash
bootui maven observe -- ./mvnw -B verify
bootui maven observe -- ./mvnw -B verify
```

The recorder runs the build and its plugins with your permissions. A plain IDE build won't appear in
the dashboard.

## Find the bottleneck

Start the app with [`bootui run`](../CLI.md#run-from-source) from the application module. In **Maven Dashboard**,
select the recorded `verify` build, not the launch goal. Check the [selected Maven project](../CLI.md#choosing-a-maven-project)
if a run is missing. Expand the longest module in **Module timeline**. Use **Slowest goals** to
distinguish compilation, code generation, tests and packaging. Overlapping bars represent concurrent work;
their durations don't add up to wall-clock time.

![Maven Dashboard comparing runs and showing unused worker capacity](../images/bootui-build.webp)

**Unreleased:** Check [worker utilization](../features/developer-tools.md#maven-dashboard) before changing `-T`.
If the modules form one dependency chain, focus on its slowest goals. If independent work was ready while
all slots were busy, check plugin thread safety and shared test resources before trying more workers.

## Test one change

For a parallel-safe reactor, compare `./mvnw -B -T 2 verify` with the serial command. With the recorder,
prefix both commands with `bootui maven observe -- `. In **Compare with**, select a successful run with
the same modules and goals. Check which goals overlapped and which got slower under contention.

Repeat both settings several times. Keep two workers only if elapsed time improves and the same tests
and checks still run reliably. A skipped goal isn't evidence of a cache hit. If the bottleneck is still
one module, return to the [goal timings](../features/developer-tools.md#maven-dashboard) before adding
more workers.
