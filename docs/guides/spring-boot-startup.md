---
description: Find slow Spring Boot startup steps, compare eager and lazy initialization, and check whether a faster start just moved work to your first request.
---

# How to speed up Spring Boot startup

The application says “Started” sooner, but the first request still takes three seconds. Did you save time,
or did you just defer the work? Measure **time to ready** and **time to the first useful response** separately.

## Record a cold start

Start the [Spring MVC sample](README.md#run-the-examples). When the server is ready, time the first call
to a database-backed endpoint and repeat it twice:

```bash
for i in 1 2 3; do
  curl -fsS -o /dev/null -w '%{time_total}s\n' \
    http://localhost:8080/api/insights/eager-orders/joined || break
done
```

Use the same route first on every run, before exploring the app. In **JVM Tuning → Startup**, note time to
ready, the JDK and active flags. Don't include pulling the image, compiling code or downloading dependencies
in a comparison of Spring initialization.

## Find the expensive step

Open **Startup Timeline**. Look inside the longest startup phase for expensive bean creation. A parent step
includes its children, so adding their durations double-counts time. Follow one expensive bean into **Beans**
to see which dependencies it initializes.

![Startup Timeline with nested Spring startup steps and their durations](../images/bootui-startup-timeline.webp)

If the timeline is unavailable, check [startup recording](../features/runtime.md#startup-timeline). If it
covers little of the elapsed time, investigate JVM startup or work outside the recorded Spring steps.

## Try lazy initialization as an experiment

Stop the sample and restart it with one extra argument:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  jdubois/bootui-sample-app --spring.main.lazy-initialization=true
```

Repeat the requests and compare several fresh JVM starts, alternating the two configurations. If readiness
improves but the first request slows by the same amount, you've moved the cost. Lazy initialization can also
delay a configuration failure until a bean is first used.

For a local edit loop that trade-off may be fine. For a service that must handle traffic immediately, prefer
removing unnecessary initialization, such as a development-only data import, or deferring just the rarely
used bean. Recheck the first request and a warm one before keeping the change.
