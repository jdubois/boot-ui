---
description: Use Spring Boot's condition evaluation report to explain a missing bean. Compare Caffeine, Redis and a user-defined cache manager.
---

# Why didn't Spring Boot create my bean?

Adding a Redis library doesn't guarantee a Redis cache manager. A class on the classpath satisfies one
condition. A property, an existing bean or another missing dependency can still change the decision.

## Reproduce an unexpected choice

Start the [Spring MVC sample](README.md#run-the-examples). In **Configuration**, search for
`spring.cache.type`. The `dev` profile selects `caffeine`. In **Cache**, find `sample-products`
and check the **Implementation** column. The manager name `cacheManager` alone doesn't identify a provider.

Now open **Conditions** and search for `CacheConfiguration`. Compare the entries for
`CaffeineCacheConfiguration` and `RedisCacheConfiguration`.

![Conditions showing positive and negative Spring Boot auto-configuration matches](../images/bootui-conditions.webp)

In the sample, Redis classes are present, but the selected cache type doesn't match Redis. Read the
condition messages together: a positive class check and a negative provider check can both be correct.
For Caffeine, notice the missing-bean condition. It lets a cache manager you define take precedence.

## Change one condition

Stop the sample. Select Spring's simple in-memory cache instead, without changing dependencies:

```bash
docker run --rm -p 127.0.0.1:8080:8080 \
  -e BOOTUI_TRUST_CONTAINER_GATEWAY=AUTO \
  jdubois/bootui-sample-app --spring.cache.type=simple
```

Check the winning property, then look for `SimpleCacheConfiguration` in **Conditions**. The simple
`ConcurrentMapCacheManager` exposes `ConcurrentHashMap` in **Cache**, without Caffeine's hit counters.
If you're expecting a different provider in your service, correct the [property source](spring-boot-properties.md)
or decide whether your own bean should replace the default. Don't add another bean merely to silence an
injection error.

## When there is no running application

If startup fails, there's no console to open. Launch your local app with `--debug` and inspect Spring Boot's
condition evaluation report in the logs. An ordinary `@Component` missing from component scanning may not
appear there at all. Check its package relative to `@SpringBootApplication`, its `@Profile` and any explicit
imports. After fixing it, verify both the bean type and the service that consumes it.
