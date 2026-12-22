---
description: Compare slow and fast requests to the same Spring MVC endpoint. Separate JDBC time from an outbound HTTP call and verify a latency improvement.
---

# How to investigate a slow REST endpoint in Spring Boot

Most invoices load quickly. One takes an extra fraction of a second. A route average hides the difference,
and a slow query log won't tell you about time spent waiting for another service. Compare two successful
requests to the **same route**, then look for work only the slow one did.

## Make the difference repeatable

Start the [Spring MVC sample](README.md#run-the-examples). Run this loop in a POSIX shell. It warms up the
route with order 5 and interleaves a second slow example so you can discount first-use costs:

```bash
for id in 5 5 5 5 5 5 6 5 6; do
  curl -fsS -o /dev/null -w "order $id: %{time_total}s\n" \
    "http://localhost:8080/api/insights/orders/$id/invoice" || break
done
```

Order 6 requests a carrier quote from a simulated service that waits 150 ms. It also loads the order lines.
The delay is intentional; your end-to-end times will include other work. Request both IDs again without
`-o /dev/null` to see the extra fields in the response.

## Account for the extra time

In **Live Activity**, filter the journal for `invoice` and open a slow request. In **Compared with baseline
request**, choose a warm, fast invoice if necessary. If the comparison is missing, open the two profiles
individually and check that the journal retained both requests.

![Live Activity comparing a slow request with a warm request on the same route](../images/bootui-activity-baseline.webp)

Read the timeline from the outside in:

1. Compare server duration with `curl` time. A large gap is a reason to investigate the client or network.
2. Compare the extra SQL statement's duration with the time spent in the outbound REST call. An extra query
   isn't necessarily the most expensive difference.
3. Check whether the calls overlap. Don't add nested durations together or label unexplained time as CPU.
   If the profile used a time-window match, treat the attribution as approximate.

## Test the smallest useful change

If a screen only needs the order total, the sample already has a cheaper path:

```bash
curl -fsS -w '\n%{time_total}s\n' http://localhost:8080/api/insights/orders/6/receipt
```

Check that it returns the order data the screen needs and that the profile no longer contains a quote call.
This is **not** a drop-in replacement for an invoice that promises a quote. For that contract, improve the
quote lookup itself, then replay the original invoice mix and check response fields, failures and warm
latencies. A faster error response isn't a successful optimization.

For a larger sample, [Runtime Insights](../features/runtime-insights.md) can highlight slow outliers.
If a transaction remains open while you wait, also check [connection hold time](connection-pool-tuning.md).
