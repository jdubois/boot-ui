---
description: See the difference between twelve individual JDBC inserts and a batch, then check Hibernate batch size, identifier generation and flush boundaries.
---

# How to batch Hibernate inserts and updates

`saveAll` can save twelve entities in one transaction and still send twelve separate inserts. Transactions
control commit and rollback. JDBC batching controls how compatible statements are submitted to the driver.

## Observe a real batch

In the disposable [Spring MVC sample](README.md#run-the-examples), each POST inserts twelve audit rows.
Run both routes twice. This adds 48 synthetic rows:

```bash
url=http://localhost:8080/api/insights/audit
for i in 1 2; do
  curl -fsS -X POST "$url/one-by-one" &&
  curl -fsS -X POST "$url/in-one-batch" || break
done
```

Open **Runtime Insights → Unbatched write loops** to find the first route. In **SQL Trace**, compare
its twelve individual inserts with the second route's `batch ×12` entry. Both return `rows: 12`.
The sample uses `JdbcTemplate.update` and
`batchUpdate` to isolate the JDBC behavior. Changing a Hibernate setting won't change these two routes.

![Twelve executions of the same insert per request on the one-by-one route](../images/guide-unbatched-write-loop.webp)

## Apply the lesson to Hibernate

For your Spring Data JPA application, try a small batch size in a local profile:

```properties
spring.jpa.properties.hibernate.jdbc.batch_size=25
```

Restart and persist more than 25 compatible rows in one transaction. If each row still travels separately,
check these boundaries:

- An `IDENTITY` insert needs the generated key immediately. Hibernate can't batch those inserts, though
  updates may still batch. Don't change an ID strategy without planning the schema migration.
- `saveAndFlush` in a loop or a query that triggers an automatic flush may drain batches early.
- Interleaved statement shapes split batches. Test `hibernate.order_inserts` or `hibernate.order_updates`
  separately if grouping similar work could help.

## Verify the result

Compare executed batch sizes, row counts and elapsed time for the same input. A log of prepared SQL alone
can't show how many parameter sets were submitted. Drivers can also split or rewrite batches. Check rollback
on a failed row, and for large imports consider flushing and clearing in bounded chunks so the persistence
context doesn't retain every entity. Clearing detaches entities; flush pending changes first.
