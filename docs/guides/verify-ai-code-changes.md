---
description: Check that a Java method changed by an AI agent was reloaded and executed by the request you intended, then verify the result with a regression test.
---

# Did the code my AI agent changed actually run?

An agent edits a service, reruns a request and reports success. The response looks the same. That's exactly
what you want for a query optimization, but it's also what you'd see if the old bytecode were still running.
Separate **loaded**, **executed** and **correct**.

## Set a baseline

[Start the sample with the Java agent](README.md#run-with-the-java-agent) in a disposable checkout.
Check the `inventory` sensor and note the run ID. No AI integration is required to follow the example.

```bash
url=http://localhost:8080/api/insights/eager-orders
curl -fsS "$url"
```

In **Code Inventory**, find `EagerDemoOrderService.listWithSecondarySelects`. Confirm it ran. Save the
request's SQL count from **Live Activity**. The sample normally prepares 17 SELECTs.

## Make one reviewable change

In `EagerDemoOrderService`, have the original method call `orders.findWithCustomerJoin()` instead of
`orders.findWithSecondarySelects()`. Leave the response mapper and `/joined` handler alone. This is the
[fetch join example](hibernate-n-plus-one.md) applied to a concrete service method.

Leave `bootui run` running. In a second terminal at the repository root, compile the change:

```bash
./mvnw -pl bootui-spring-sample-app compile
```

Wait for the DevTools restart and confirm the run ID changed. Keep the same JVM: an unrelated cold start
isn't a DevTools comparison.

![Code Inventory showing which changed methods executed after a reload](../images/workshop-07a-code-inventory-changed-executed.webp)

## Try the wrong route first

Call `curl -fsS "$url/joined"`. In **Changed since the previous run**, the edited method should still be
unexecuted if no other traffic reached it. Now call `curl -fsS "$url"` and refresh. Follow the first
execution back to its request. If the method isn't listed, verify compilation, reload and sensor coverage
before editing it again.

Execution doesn't guarantee correctness. Compare the ordered response and SQL count, then keep a
[query-budget test](performance-regressions-ci.md). Ask the agent to report those results separately
from the method-execution evidence.
