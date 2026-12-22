---
description: Read Java thread snapshots, trace blocked workers to a monitor owner and distinguish slow progress from a deadlock using a recoverable local example.
---

# How to diagnose Java thread contention and deadlocks

Three blocked threads may be waiting on one slow worker. Two threads can stop each other forever.
Count the dependencies between threads, not just the threads in `BLOCKED`.

## Follow a wait to its owner

Start the [Spring MVC sample](README.md#run-the-examples). Open the [sample action lab](http://localhost:8080/)
in one tab and **BootUI → Threads** in another. In the lab's **Threads** tab, choose
**Create monitor contention**. While it's active, select **Capture snapshot** in BootUI.

![Threads panel showing platform thread states and investigation controls](../images/bootui-threads.webp)

In **Contention**, find the three workers waiting for the same monitor. Follow the owner to its stack.
The first application frame on that thread is often more useful than the identical stacks on the waiters.
Choose **Stop thread scenario** in the lab, then switch **Thread source** back to **Live**. A retained
snapshot doesn't update when the lock is released.

## Compare a cycle and a normal wait

Run each scenario separately, capture a fresh snapshot and stop the scenario before continuing:

| Lab action | Evidence |
| --- | --- |
| Create timed waiting threads | Workers share a wait location, but no exclusive lock owner blocks them. |
| Create a recoverable deadlock | Each worker owns a lock needed by the other. Follow the cycle and check the JVM deadlock alert. |

The sample can interrupt its lock waits. An arbitrary Java monitor deadlock doesn't have a safe “unlock”
button. For intermittent stalls, **Observe threads** can show whether the same stacks persist or progress.
These are bounded platform-thread snapshots, not a census of virtual threads.

## Break the dependency

For contention, move slow I/O outside the critical section if you can preserve the protected invariant.
For a cycle, acquire the locks in one consistent order across all callers. Exercise both call directions
concurrently in a time-bounded test. Verify that both operations complete and the shared state is correct;
one clean snapshot alone doesn't prove the race is gone.
