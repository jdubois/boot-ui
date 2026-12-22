---
description: Compare two Spring Data JPA queries that return the same orders. Spot repeated Hibernate SELECTs per request and verify a JPQL fetch join.
---

# How to detect and fix Hibernate N+1 queries in Spring Boot

An order list returns 16 rows. Why does Hibernate prepare 17 SELECTs? The first retrieves the orders. Each order
belongs to a different customer, so Hibernate fetches 16 customers separately. The JSON looks fine either way.

`FetchType.EAGER` tells Hibernate **when** the association must be available. It doesn't require a SQL join.
Switching to `LAZY` alone won't help if your response mapper still calls `order.getCustomer().getName()` for every row.

## Compare the responses

Start the [Spring MVC sample](README.md#run-the-examples). Run these commands in a scratch directory:

```bash
url=http://localhost:8080/api/insights/eager-orders
curl -fsS "$url" -o orders.json &&
curl -fsS "$url/joined" -o joined.json &&
diff -u orders.json joined.json
```

Expect no difference. Now open **Live Activity**, select the journal and filter for `eager-orders`.
Open the original request, not the `/joined` request. Count its SQL statements, excluding startup and other traffic.

![Request profile showing 17 Hibernate statements for one order list](../images/workshop-03-journal-request-profile.webp)

Look at the **shape** of the SQL. One order query followed by the same customer lookup with different IDs is
the clue. If several orders share a customer, the persistence context can reuse it, so the count need not equal
the number of orders plus one. Batching can also change the count.

## Fetch the association this response needs

The sample's Spring Data repository starts with this JPQL:

```java
@Query("select o from EagerDemoOrder o order by o.id")
List<EagerDemoOrder> findWithSecondarySelects();
```

The second endpoint uses a fetch join. It loads the required to-one association with the orders:

```java
@Query("select o from EagerDemoOrder o join fetch o.customer order by o.id")
List<EagerDemoOrder> findWithCustomerJoin();
```

The inner join works here because every order has a customer. For an optional customer, use `left join fetch`
if orders without a customer must remain in the result. Don't copy this approach blindly to a paged collection
fetch: joining a to-many association can multiply rows and change how Hibernate paginates.

## Verify the fix

Open the `/joined` profile. In this fixture you should normally see one SELECT instead of 17. Check the actual
statements and capture coverage, not just the absence of a warning. A prepared statement count isn't a timing
measurement.

![The workshop's original order route after applying the same fetch join, with one SELECT](../images/workshop-07b-request-profile-after-fix.webp)

The screenshot shows the workshop fix applied to the original route. In the unmodified sample, `/joined`
demonstrates that fix without editing code.

In your application, test both the response contents and a query budget. For example, compare two orders
with 16 orders and assert the SELECT count stays bounded as you add distinct customers. Use a fresh
persistence context for each run so cached entities can't hide a regression. To see whether the pattern repeats
across requests, set `BOOTUI_URL=http://localhost:8080` in your shell and
[collect a warm sample in Runtime Insights](../workshop/04-runtime-insights.md#collect-comparable-samples).
