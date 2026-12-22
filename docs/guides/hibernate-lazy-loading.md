---
description: Identify SQL executed by Jackson getters after a Spring MVC handler returns. Understand Open Session in View and fix Hibernate lazy loading with a deliberate fetch plan.
---

# Hibernate lazy loading and Open Session in View

Your service finishes its transaction quickly, but the database keeps receiving queries. Spring MVC still
has to write the response. When Jackson calls a getter, that getter can trigger a lazy load.

With Open Session in View, a persistence context can stay open through rendering even after the service
transaction ends. Without an open session, accessing an uninitialized Hibernate association can instead
throw `LazyInitializationException`.

## See the response phase

Start the [Spring MVC sample](README.md#run-the-examples). Request the order report three times:

```bash
for i in 1 2 3; do
  curl -fsS http://localhost:8080/api/insights/orders/report || break
done
```

In **Runtime Insights**, open **SQL after the handler returned**. Follow the call site to
`InsightOrderReport.getLines()`. The handler retrieves IDs; Jackson's call to each getter executes a count
query while writing JSON.

![Order line counts executed by a getter during response serialization](../images/guide-lazy-sql-after-handler.webp)

This sample deliberately uses JDBC in a getter to make the timing reproducible. It has
`spring.jpa.open-in-view=false`. Late SQL is evidence of **when** the work happened, not proof that
Hibernate or Open Session in View caused it.

## Make the response independent of persistence

For this report, fetch all the counts in the service, including orders with no lines:

```sql
select o.id, count(l.order_id) as lines
from insight_orders o
left join insight_order_lines l on l.order_id = o.id
group by o.id
order by o.id
```

Map each row to a plain `record OrderReport(long id, long lines) {}`. In a JPA service, a DTO projection
or a [targeted fetch join](hibernate-n-plus-one.md) can similarly load what the response needs before
leaving the transaction. Don't make every relationship eager.

## Check the serialized response

Run an HTTP integration test without a surrounding test transaction. Verify the JSON, including zero
counts, and check the request profile for SQL during response writing. If you're moving away from Open
Session in View, test with it disabled across affected routes before changing the application default.
