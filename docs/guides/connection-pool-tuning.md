---
description: Tune a Spring Boot HikariCP pool by separating connection acquisition wait from checkout duration. Compare a transaction that holds a connection across HTTP with one that releases it first.
---

# How to tune a database connection pool in Spring Boot

A request waits for a JDBC connection, yet every SQL statement finishes quickly. Before increasing
`spring.datasource.hikari.maximum-pool-size`, measure two different intervals:

- **Wait time:** how long the caller waits to borrow a connection.
- **Hold time:** how long the caller keeps it before returning it to the pool, including time spent outside SQL.

At 100 checkouts per second, a mean hold of 20 ms implies about two concurrent checkouts on average.
At 200 ms it implies about 20. That's a steady-state estimate, not a recommended pool size. A burst or
a single request holding multiple connections can change the peak.

## Find the cost of waiting inside a transaction

Start the [Spring MVC sample](README.md#run-the-examples). Both routes read an order and call a simulated
pricing service. The first wraps both operations in a transaction; the second finishes the database read first.

```bash
order=http://localhost:8080/api/insights/orders/5
for i in 1 2 3; do
  curl -fsS "$order/price-check" &&
  curl -fsS "$order/price-check-after-commit" || break
done
```

In **Live Activity**, compare each request's SQL, transaction and outbound call timeline. The first path
holds a connection during the simulated 40 ms wait. The second uses a standalone JDBC read and returns the
connection before calling the service. Both callers still wait for the price. The difference is who else
can use that connection in the meantime.

Look for **Transactions open across remote calls** in **Runtime Insights**. In your own app, move the
remote call out of the transaction only if the business operation tolerates the data changing in between.
For a subsequent update, you may need a version check before committing.

## Decide whether to resize

Open **Connection Pools**, select the datasource and check **Configuration** for the actual maximum.
On **Pool sizing**, review retained checkout evidence. Sequential requests illustrate hold time;
they don't establish saturation. A ten-second chart sample can miss short waits.

![Connection Pools showing active, idle and pending connections for the selected datasource](../images/bootui-database-connection-pools.webp)

For a controlled comparison, open the [sample home page](http://localhost:8080/), select **Data** and find
**Connection pool sizing lab**. Each scenario resets the retained window, so save your observations before
starting the next. Run **Saturate pool with slow SQL**, then **Saturate pool across remote calls**.
Compare **Pool sizing** after each. Both create waiters, but the latter should point to shortening hold time
rather than growing the pool.

| What you observe under representative concurrency | What to try first |
| --- | --- |
| Long holds, little SQL time | Shorten the transaction or investigate slow work between statements. |
| Slow acquisition below the maximum | Check connection creation, validation and database reachability. |
| Sustained waits at the maximum, short holds | Check database capacity before testing a larger pool. |
| Insufficient checkout evidence | Repeat a realistic workload; don't infer a size from an idle pool. |

## Budget across replicas and retest

Suppose a database permits 100 connections, with 20 reserved for other clients and operations. With four
simultaneous instances and one pool each, 20 per instance is the **ceiling**, not the goal. With five
instances during a rolling deployment, the ceiling falls to 16.

If [Pool sizing](../features/database.md#connection-pools) proposes an experiment within that budget,
change only the verified pool maximum in a local test profile and restart. Replay the same concurrency
and request mix. Compare acquisition waits, timeouts, database CPU, throughput and end-to-end latency.
Revert if the queue simply moves to the database. A larger acquisition timeout changes how long callers
wait, not how much work the database can do.
