---
description: Debug Spring Cache misses by comparing two identical calls, the cache key, Caffeine hit counters and SQL executed by the underlying method.
---

# Why isn't `@Cacheable` working in Spring Boot?

Two calls return identical JSON. That tells you nothing about whether the method ran twice. To prove a cache
hit, compare the cache counters with the work the second request avoided.

## Establish a known hit

Start a fresh [Spring MVC sample](README.md#run-the-examples). Open **Cache**, find `sample-products` and
note the initial hits and misses. Run this command twice in quick succession:

```bash
curl -fsS http://localhost:8080/api/sample/products
```

Refresh the cache data. The default Caffeine configuration records statistics. On a cold key, expect a miss
followed by a hit. If the cache was already warm, both calls may hit. In **Live Activity**, compare the
requests for the product lookup SQL. Ignore unrelated statements.

![Cache managers, named caches and their hit and miss counters](../images/bootui-cache.webp)

## Read the key before changing the expiry

The sample method has no parameters and always asks for the same list:

```java
@Cacheable(cacheNames = "sample-products", key = "'active'", unless = "#result.isEmpty()")
```

The inner quotes make `active` a literal Spring Expression Language string. An empty result won't be cached.
Now compare `GET /api/sample/product-search?term=console`: that's a different, uncached method. Its SQL
doesn't mean the product list cache failed.

## Diagnose your own method

- **No recorded cache access:** check `@EnableCaching`, the selected cache manager and whether the call
  crosses a Spring proxy. A [same-object call](spring-transactional.md) can skip caching advice too.
- **Repeated misses:** compare the actual input values, expiry, eviction and `unless` condition. Missing
  provider metrics aren't zero hits.
- **Wrong result on a hit:** include every input that changes the result in the key. A constant key only
  fits one shared result, not a tenant-specific or personalized response.

After the fix, call the same key twice, change one meaningful input, then perform the update that should
invalidate the entry. Assert both the returned data and how often the underlying lookup ran.
