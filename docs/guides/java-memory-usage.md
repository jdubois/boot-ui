---
description: Separate allocation spikes, retained Java objects and native memory growth in a Spring Boot process before changing the heap limit.
---

# Why is my Spring Boot application using so much memory?

The heap rises by 100 MiB during a test. Is that a leak? The most useful number isn't the peak. It's how
much remains **after comparable garbage collections** when the same work has finished.

## Create temporary pressure

Start the [Spring MVC sample](README.md#run-the-examples). In **Live Memory**, note used and committed heap,
non-heap memory and the main pools. Then request three small allocations, one at a time:

```bash
for i in 1 2 3; do
  curl -fsS 'http://localhost:8080/api/sample/allocate?mb=8' || break
done
```

The handler briefly uses a buffer. It returns a measurement, not the buffer itself. A refresh can miss the
peak, and garbage collection needn't happen before the next request. Don't expect the chart to rise by
exactly 24 MiB or fall immediately.

![Live Memory separating used heap, non-heap and individual memory pools](../images/bootui-live-memory.webp)

## Decide what is growing

Repeat a representative workload after warmup. Check **JVM Tuning → Observe** for natural collections.

| Pattern | Next question |
| --- | --- |
| High peaks, stable post-GC floor | Can you reduce short-lived allocations or stream a large result? |
| Rising floor after repeated reclaiming collections | Which cache, queue or collection keeps growing? |
| Stable heap, growing process memory | Are thread stacks, direct buffers, class metadata or other native allocations growing? |

Committed heap can remain high after objects die. The process's resident memory and the container's memory
charge are different measurements again. Increasing `-Xmx` won't diagnose either.

## Account for the measurement itself

BootUI retains diagnostics on the application heap. Save the evidence you need before enabling
[Low-footprint mode](../features/runtime.md#low-footprint-mode): it empties capture buffers, pauses
recording and requests garbage collection. Use **Live Memory** while recording is paused. Turn the mode
off before collecting new **Observe** data, and compare runs made in the same mode.

If growth persists, a class histogram can narrow the search. Shallow bytes don't tell you which object owns
the retained graph. A confirmed [heap dump](../features/runtime.md#heap-dump) forces a full GC and writes
a potentially sensitive file. Use a disposable local process with enough disk space, keep the file private
and delete it when finished. Verify the fix by repeating the workload and comparing post-GC floors.
