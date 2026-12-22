---
description: Reproduce Spring transaction self-invocation, compare two JDBC updates and verify the transaction boundary with a rollback test.
---

# Why isn't `@Transactional` working in Spring Boot?

A discount is saved even though the rest of the operation fails. The update method has `@Transactional`.
The important question is **how did the caller reach that method?**

In Spring's default proxy mode, a call from another bean goes through a proxy that can start or join a transaction.
A call on `this` stays inside the target object. The annotation on that inner method doesn't start a transaction.
If an outer transaction already exists, the update can still participate in it.

## Compare two successful writes

Use only the disposable [Spring MVC sample](README.md#run-the-examples). Each POST subtracts one cent from
the seeded order. Both return success; neither response tells you if Spring managed the write.

```bash
order=http://localhost:8080/api/insights/orders/5
curl -fsS -X POST "$order/recalculate"
curl -fsS -X POST "$order/recalculate-through-bean"
```

In **Live Activity**, open each POST and compare the SQL and transaction events. Check **Transactions** for a
recorded begin and commit around the second update. If recording is unavailable or paused, an empty list is
inconclusive. **Runtime Insights** can also flag *Proxy bypass* when JDBC call sites and transaction evidence
are available.

![Transactions showing recorded Spring transaction boundaries and outcomes](../images/bootui-transactions.webp)

## Move the boundary to the unit of work

The first path calls `applyDiscount(id)` directly from an unannotated method on the same object. JDBC can
commit that single update in auto-commit mode. The second delegates to an injected Spring bean whose public
`applyDiscount` method is transactional.

If recalculation and its audit record must succeed together, put the transaction around **both** operations
on the service method called by the controller:

```java
@Transactional
public void recalculate(long id) {
    applyDiscount(id);
    audit.record(id, "recalculated");
}
```

Here `audit.record` must use the same transactional datasource and join the caller's work. An independent
`REQUIRES_NEW` commit would have different semantics. If only the discount needs its own boundary, the
sample's separate-bean approach is enough.

## Prove rollback, not just a successful commit

In an integration test, invoke the injected service **without** a surrounding test transaction. Make the
audit step throw an unchecked exception after the update. Read the total again in a fresh transaction and
assert it's unchanged. Repeat with the audit succeeding and assert both writes persisted. A transactional
test method can accidentally supply the very boundary you're trying to verify.

If Spring recorded a commit despite an exception, check whether the method caught it or threw a checked
exception. By default, Spring rolls back on unchecked exceptions and errors; choose an explicit rollback rule
for checked exceptions that must abort this operation.
