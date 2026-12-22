---
description: Trace a successful HTTP response back to a Spring transaction rollback, distinguish recovered errors from lost work and test the real outcome.
---

# Why did my Spring Boot API return HTTP 200 after a rollback?

An import returns `{"order":5,"status":"accepted"}`, yet the audit row never appears. Two independent
decisions produced that result: Spring rolled back the service transaction, then the controller caught
the exception and returned a normal object. Spring MVC serialized it with the default success status.

## Follow one import

Use the disposable [Spring MVC sample](README.md#run-the-examples). This POST attempts an insert into
the sample database and deliberately fails inside the transaction.

```bash
curl -i -X POST http://localhost:8080/api/insights/orders/5/import
```

In **Runtime Insights**, open **Errors behind 2xx responses** and select the import request. Follow its
request ID into **Live Activity**. Check the order of the insert, rollback and error log. An executed
INSERT proves that the application sent a statement, not that the transaction committed.

![The import route returned 200 even though the service transaction rolled back](../images/guide-errors-behind-2xx.webp)

## Decide what success promises

An exception alone doesn't prove a failed operation. A retry might have committed successfully. Look for the
final transaction outcome and read the expected result in a separate transaction. In this example the
controller reports acceptance without arranging another attempt.

For a synchronous import, let the failure reach an exception handler and return an appropriate error
response without exposing internal details. If the API really accepts background work, persist the job
before acknowledging it, return `202 Accepted` and give the caller a way to check its status.

## Test the contract

Exercise a successful import and a deliberately rejected one. Assert the status, response body and persisted
state for each. Read through a fresh transaction so the test doesn't accidentally see uncommitted changes.
For an asynchronous contract, also verify the final job outcome. [Work after the response](work-after-response.md)
explains how to follow that execution.
