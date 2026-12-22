---
description: Turn a Hibernate N+1 fix into a repeatable Spring Boot integration test. Enforce a query budget in CI without relying on noisy wall-clock thresholds.
---

# How to catch database performance regressions in CI

A test that fails when a request takes 100 ms might be testing the shared runner. If the regression you
fear is one extra query per customer, measure **statement count** and verify the response at the same time.

## Reproduce the regression

The [Hibernate N+1 example](hibernate-n-plus-one.md) has two endpoints with identical output. One normally
prepares 17 SELECTs, the other one. Open the request profile in **Live Activity** to see which SQL repeats.

![One order request preparing 17 statements, the regression the test should catch](../images/workshop-03-journal-request-profile.webp)

In a fresh, disposable [BootUI checkout](https://github.com/jdubois/boot-ui), use JDK 17 or later and a
POSIX shell. The repository includes a complete test fixture outside the normal test tree:

```bash
cp -i workshop/fixtures/WorkshopEagerOrdersTest.java \
  bootui-spring-sample-app/src/test/java/io/github/jdubois/bootui/sample/
./mvnw -B -ntp -pl bootui-spring-sample-app -am test \
  -Dtest=WorkshopEagerOrdersTest -Dsurefire.failIfNoSpecifiedTests=false
```

The last option lets upstream modules without this test participate. Check that the sample actually ran
`WorkshopEagerOrdersTest`. On the unchanged fixture, expect a failure on the original route's statement
budget, not an application startup error.

## Make the test pass for the right reason

Apply the [service change](verify-ai-code-changes.md#make-one-reviewable-change) and rerun the Maven
command. The test expects 16 complete, ordered summaries, equality with the control and one or two
prepared statements per route. The lower bound catches a measurement that silently returned zero.

The fixture clears Hibernate's session-factory statistics before each request. Keep statistics enabled
and isolate the test from concurrent database traffic. This count includes prepared statements, not
just slow ones, and won't capture work done through unrelated JDBC clients.

## Keep the guard in CI

In your own project, put the equivalent test in the regular test suite and run it in your normal `verify`
job. Don't carry the permissive test selector into a required standalone check. Keep data volume and cache
state predictable. Use a separate controlled load test for response-time targets.

[BootUI's CI assessment](../CI.md) can complement the test with advisor results and optional
[runtime evidence](../ci/reference.md#runtime-insights). It doesn't automatically exercise this endpoint
or enforce your query budget.
