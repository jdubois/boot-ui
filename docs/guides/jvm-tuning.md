---
description: Size a Java heap under a container memory limit, allow for native memory and compare two Spring Boot runs without changing the garbage collector at the same time.
---

# JVM tuning: how much memory should you give the heap?

A container has a 1 GiB limit. Can you set `-Xmx1g`? The JVM may start, but a full heap would leave no
room for class metadata, compiled code, native buffers, platform thread stacks or the JVM itself. A container
can be killed for exceeding its limit even when Java never reports a heap error.

## Measure a warm application

Run the [Spring MVC sample](README.md#run-the-examples). In **JVM Tuning → Startup**, check the actual
heap options. The sample image already supplies JVM flags, so don't assume the JDK chose its defaults.
Exercise one predictable route in a POSIX shell:

```bash
for i in $(seq 1 60); do
  curl -fsS -o /dev/null -w '%{time_total}\n' \
    http://localhost:8080/api/insights/eager-orders/joined || break
done
```

In **Observe**, distinguish **used** heap (including objects awaiting collection), **committed** memory
and the heap **maximum**. Compare the heap left after several natural reclaiming collections with the peaks
between them. A short run may not produce a collection. Keep measuring under representative load instead
of forcing GC or treating a missing measurement as zero.

![JVM Tuning showing memory and garbage collection observations for a running JVM](../images/bootui-jvm-tuning.webp)

## Work backwards from the process limit

In **Budget**, try a target of 1,024 MiB. Suppose measurements under load lead you to reserve 320 MiB for
non-heap and native memory and another 192 MiB for variation. That leaves **512 MiB** for the heap.
These are illustrative inputs, not defaults. Don't subtract the same memory twice: container usage already
includes resident heap pages, and reserved address space isn't necessarily resident.

If the live set is already close to 512 MiB, that budget leaves little room for allocations. Investigate
retained objects or increase the process budget. If the live set is much smaller but allocation bursts cause
frequent pauses, test more heap only if the process has room. Check CPU throttling before blaming the collector.

## Change one variable

Editing **Budget** doesn't resize the running JVM. Stop the container. To compare two heap sizes without
replacing the image's other flags, run the same sample JAR twice instead. From a trusted
[BootUI checkout](https://github.com/jdubois/boot-ui) with JDK 17 or later and a POSIX shell:

```bash
./mvnw -B -ntp -pl bootui-spring-sample-app -am clean package -DskipTests
cd bootui-spring-sample-app/target
java -Xmx384m -jar bootui-spring-sample-app-*.jar \
  --server.address=127.0.0.1 --spring.profiles.active=dev \
  --bootui.runtime-journal.baseline-file=guide-baseline.bin
```

Run the loop above in a second terminal. Stop Java with Ctrl+C and wait for shutdown to write the baseline.
In the same `target` directory, start the candidate without rebuilding:

```bash
java -Xmx512m -jar bootui-spring-sample-app-*.jar \
  --server.address=127.0.0.1 --spring.profiles.active=dev \
  --bootui.runtime-journal.baseline-file=guide-baseline.bin
```

Keep the JDK, collector, CPU limit, data, concurrency and request mix fixed. Repeat the warmup and load.
Record throughput, errors, p95 response time, GC pauses and peak process or container memory for both runs.
The short loop above checks the workflow, not production capacity.

Open [JVM Tuning → Compare](../features/runtime.md#jvm-tuning) in the second run. If the runs aren't
comparable, don't declare a winner. Keep the new setting only if it improves your target
without putting the process near its limit. Evaluate another collector separately under **GC & target**.
