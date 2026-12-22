---
description: Troubleshoot a Spring MVC request that returns 403 despite a valid login. Check role names, filter chain selection, CSRF tokens and test setup.
---

# Common Spring Security pitfalls and misconfigurations

Your administrator can sign in, but the application returns `403 Forbidden`. Before changing permissions,
separate three questions: **Which chain handled the request? Which authorities did the user receive? Did
the request satisfy the other filters?**

## The right rule is in a different chain

In the [Spring MVC sample](README.md#run-the-examples), open **Spring Security**. Use **Explain** for
`GET /api/secure`. The application has a general chain, but the administrator chain matches first.
Changing a rule in the general chain won't change this request.

![The matched administrator chain, request matcher and filter pipeline for GET /api/secure](../images/guide-spring-security.webp)

`securityMatcher` selects a chain. `requestMatchers` inside `authorizeHttpRequests` selects a rule
**within** that chain. Compare the method and path with **Mappings** and check the order of your chain
beans. Keep specific chains ahead of the fallback. If a matcher depends on request context the panel
doesn't have, verify the behavior in a Spring integration test.

## The role and authority differ by a prefix

With Spring Security's default prefix, `hasRole("ADMIN")` checks for the exact authority `ROLE_ADMIN`.
A common test mistake is to supply `ADMIN` as a literal authority. You can reproduce the difference
without a real login. In a source checkout of the sample, add the two Spring Boot test starters and use the
[MockMvc test setup](spring-security-best-practices.md#make-the-policy-executable) with the sample's own
filters. Inside a test method, use these assertions with `SimpleGrantedAuthority` from
`org.springframework.security.core.authority` and a static import of `SecurityMockMvcRequestPostProcessors.user`:

```java
mvc.perform(get("/api/secure").with(user("reader").authorities(
        new SimpleGrantedAuthority("ADMIN"))))
    .andExpect(status().isForbidden());

mvc.perform(get("/api/secure").with(user("reader").roles("ADMIN")))
    .andExpect(status().isOk());
```

The second mock supplies `ROLE_ADMIN`. Decide what your application actually uses: map the identity
provider's administrator role to `ROLE_ADMIN`, or use `hasAuthority` for an intentional literal permission
such as `reports:read`. Test that mapping separately. Don't broaden the rule to all authenticated users.

## GET works, but submitting the form fails

For a session-based application, an authenticated POST can still fail CSRF validation. Check that the
rendered form includes the current token and that a JavaScript client sends it using the application's
configured header. A role change won't repair a missing token.

In your own MVC test for an existing form handler, use Spring Security's `csrf()` request post-processor
with the authorized mock user. For example, if saving a profile normally redirects:

```java
mvc.perform(post("/profile").with(user("member")).with(csrf())
        .param("displayName", "Sam"))
    .andExpect(status().is3xxRedirection());
```

Assert the saved value too: a redirect to login isn't a successful save. Keep a corresponding test that a
submission without a token is refused and leaves the value unchanged. Keep CSRF protection enabled.

## The test and the application disagree

Make sure the test loads the same security configuration and filters as the running app. A standalone
controller test with no security filters can't tell you which policy ran. Compare active profiles, then
rerun the intended allowed and denied cases from your [access policy](spring-security-best-practices.md).
These examples use servlet filters; WebFlux uses `SecurityWebFilterChain` and `WebTestClient` instead.
