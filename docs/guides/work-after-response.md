---
description: Follow Java executor work back to a Spring MVC request and distinguish a successful HTTP response from completion of the background task.
---

# What keeps running after a REST endpoint returns?

A client receives a response in milliseconds, but a database query starts later. A controller can submit
a task to an executor and return before the worker even starts. The request duration alone can't tell you
whether the task completed.

## Compare a submitted task with a completed one

[Run the sample with the Java agent](README.md#run-with-the-java-agent). Confirm that the `executors`
sensor is recording. The ordinary Docker example doesn't attach the agent.

```bash
url=http://localhost:8080/api/insights/orders/after-response
curl -fsS "$url"
curl -fsS "$url/waits"
```

The first handler submits work, returns `accepted` and leaves the worker to count orders after a roughly
200 ms delay. The second waits for the count and returns it. It doesn't add the artificial delay, so this
is a comparison of completion semantics, not a speed test.

## Follow the handoff

Wait a second, then open **Runtime Insights → Work after the response**. Follow the first request into
**Live Activity**. Look for the propagated child task, its SQL and its completion relative to the response
start. A timestamp near the request isn't enough to attribute another thread's query to it.

![A propagated executor task that completed one SQL statement after the response started](../images/guide-work-after-response.webp)

If nothing appears, check the sensor's self-test, the retained time window and whether the executor is
supported. A missing link doesn't mean the task never ran.

## Choose what the caller can rely on

If the response promises the result, compose the response with completion of the task and handle failure
and timeout. If it promises acceptance, give the job a durable identity and expose its outcome. Don't
assume the caller's transaction follows the task onto a worker thread.

Test with a controllable worker that pauses before completing. Verify which response can be sent while
it is paused, then fail the worker and check where the caller learns about the failure.
