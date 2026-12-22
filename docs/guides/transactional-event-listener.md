---
description: Compare Spring events published inside and outside a transaction, then choose between an ordinary listener, an after-commit listener and durable delivery.
---

# Why isn't my Spring `@TransactionalEventListener` firing?

`publishEvent` returned normally. The notification listener never ran. By default,
`@TransactionalEventListener` waits for a successful commit. With no active transaction when the event
is published, there's no commit to wait for and Spring skips the listener.

## Compare two publishers

Start the [Spring MVC sample](README.md#run-the-examples). The second POST performs a synthetic update.
Neither route sends real email.

```bash
order=http://localhost:8080/api/insights/orders/5
curl -fsS -X POST "$order/notify"
curl -fsS -X POST "$order/notify-in-transaction"
```

Both responses say `notified`. In **Runtime Insights**, search for `notify` and open **Transactional
listeners skipped**. The first publisher has no transaction. The second publishes the same event inside
a transactional method; check **Live Activity** for the commit and listener execution.

![An OrderNotified event with no active transaction and a skipped AFTER_COMMIT listener](../images/guide-transactional-listener-skipped.webp)

## Pick the guarantee you need

- **Only after a successful change:** publish inside the service transaction and keep `AFTER_COMMIT`.
  If the publisher is annotated already, check [how the method was invoked](spring-transactional.md).
- **Even when no transaction exists:** use `@EventListener` if transaction timing never matters.
  `fallbackExecution = true` allows a transactional listener to run without a transaction, but then
  it cannot promise a commit happened.
- **Delivery must survive a process crash:** store an outbox record with the business change and process
  it with retries and an idempotent consumer. An in-memory callback isn't durable.

If the listener runs but its own database change is missing, remember that the original commit has
already happened. For work that must commit independently, call a separate Spring bean through its proxy
with `@Transactional(propagation = Propagation.REQUIRES_NEW)`. That transaction can fail independently too.

## Verify commit and rollback

Publish once in a transaction that commits and once in one that rolls back. Assert one notification for
the first and none for the second. A test transaction that always rolls back won't exercise the default
[after-commit phase](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html).
