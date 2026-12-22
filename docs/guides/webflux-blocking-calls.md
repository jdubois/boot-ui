---
description: Reproduce a blocking JDBC call on a Netty event loop, move it to a bounded scheduler and verify which thread executes the query in Spring WebFlux.
---

# How to detect blocking calls in Spring WebFlux

Returning a `Mono` doesn't make JDBC non-blocking. A synchronous query in a `map` callback runs on the
thread delivering the value. If that's a Netty event loop, the thread can't serve other work while it
waits for the database.

## Compare two ways to read notes

Use the [WebFlux sample](../TRY-SAMPLE-APP.md#webflux-image), not the MVC sample. Open
[BootUI on port 8081](http://localhost:8081/bootui), then run:

```bash
for i in 1 2 3 4; do
  curl -fsS http://localhost:8081/api/insights/notes/on-event-loop &&
  curl -fsS http://localhost:8081/api/notes || break
done
```

In **Runtime Insights**, search for `on-event-loop`. The first handler receives an asynchronous HTTP
response, then runs `notes.findAll()` in `map`. Check the JDBC execution, application call site and thread
on the observation. An HTTP callback on that thread is expected; the synchronous database read is the problem.

![WebFlux note queries recorded on Reactor Netty event-loop threads](../images/guide-event-loop-blocking.webp)

## Move the blocking boundary

For an existing blocking repository, defer the call and schedule **that call** on a worker:

```java
Mono<List<Note>> loadNotes() {
    return Mono.fromCallable(notes::findAll)
        .subscribeOn(Schedulers.boundedElastic());
}
```

Use `flatMap` to compose this publisher after the HTTP operation. `Mono.just(notes.findAll())` would
execute the query before scheduling. Moving the work protects the event loop but still occupies a worker
and a database connection. Keep concurrency within the capacity of both. For end-to-end non-blocking data
access, consider a reactive driver.

## Verify the thread, not just the elapsed time

Compare the `/api/notes` control with the first route. In **SQL Trace**, expand the notes SELECT for
each request and compare **Thread**. Look for a bounded elastic worker on the control, not the thread
that finished the HTTP response. Check the returned notes too. The control skips the greeting call, so their
durations aren't directly comparable. Repeat your own route under the same concurrency after the change.
