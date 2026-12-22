---
description: Trace one Spring MVC request from its mapping through Spring beans to Hibernate SQL. Verify which code and configuration a running application actually uses.
---

# How to understand an unfamiliar Spring Boot application

You need to change the customer name on an order list. Searching for “order” finds dozens of classes.
Start with the HTTP request instead. Work backwards from one response field until you can predict what would
change it.

## Find the exact handler

Start the [Spring MVC sample](README.md#run-the-examples) and request the list:

```bash
curl -fsS http://localhost:8080/api/insights/eager-orders
```

Pick the `customer` field. In **Mappings**, search for `eager-orders`. There are two similar GET handlers.
Match the path exactly: the one without `/joined` calls `listWithSecondarySelects` on `EagerDemoOrderController`.
On a real service, also check the HTTP method, required parameters and media types before setting a breakpoint.

![Mappings filtered to the two order endpoints and their handler methods](../images/workshop-02-mappings-eager-orders.webp)

## Trace one field through the beans

In **Beans**, focus on `EagerDemoOrderService`. Follow its relationship to the repository. Compare what Spring
wired with the [sample source](https://github.com/jdubois/boot-ui/tree/main/bootui-spring-sample-app/src/main/java/io/github/jdubois/bootui/sample/insights).
You only need three stops:

| Question | Where to look | What you learn |
| --- | --- | --- |
| Who builds the list? | `EagerDemoOrderService.listWithSecondarySelects` | The service maps entities to summaries. |
| Who supplies the name? | `OrderSummary.from` | It reads `order.getCustomer().getName()`. |
| Where does the data come from? | `EagerDemoOrderRepository.findWithSecondarySelects` | The query selects orders without an explicit customer fetch join. |

The graph shows dependencies, not a record of method calls. If the bean you expected isn't present, check
the active profiles in **Configuration** and any applicable auto-configuration evidence in **Conditions**.
In this sample, `dev` uses an in-memory H2 database. Don't assume a production datasource based on the driver
dependencies in the build.

## Check your mental model

Open the request in **Live Activity**. Look for the order read and the separate customer reads. Now predict
what `/joined` will change, then run it:

```bash
curl -fsS http://localhost:8080/api/insights/eager-orders/joined
```

The same mapping code produces the same names, but the repository loads customers with the orders. If the
requirement is to **format** names differently, start with the mapper and a response test. If the requirement
is to **reduce database calls**, start with [the fetch plan](hibernate-n-plus-one.md). You now know which
change to make without reading every class in the service.
