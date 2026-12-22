---
description: Design a Spring MVC access policy, choose the right SecurityFilterChain, keep CSRF protection and test role-based authorization with MockMvc.
---

# Spring Security best practices for Spring Boot applications

“Requires login” isn't a complete access policy. If only administrators can read a report, an ordinary
signed-in user shouldn't receive it. Write down who can perform each operation before choosing a matcher.

## Start with a small policy

Suppose a Spring MVC application has a public greeting and an administrator page. In a browser app using
form login, a useful starting point is:

| Operation | Anonymous visitor | Signed-in member | Administrator |
| --- | --- | --- | --- |
| `GET /hello` | Allow | Allow | Allow |
| `GET /admin/report` | Require login | Deny | Allow |
| A new, unclassified page | Redirect to login | Deny | Deny |

The following example assumes Spring Security, an existing user store and the default role prefix. It shows
one application chain, not a replacement for the sample's configuration.

```java
@Bean
SecurityFilterChain application(HttpSecurity http) throws Exception {
    return http
        .authorizeHttpRequests(auth -> auth
            .requestMatchers(HttpMethod.GET, "/hello").permitAll()
            .requestMatchers(HttpMethod.GET, "/admin/report").hasRole("ADMIN")
            .anyRequest().denyAll())
        .formLogin(form -> form.permitAll())
        .build();
}
```

Spring applies the first matching authorization rule. Specify the method as well as the path: access to
read a report needn't grant permission to publish one. The form-login configuration allows access to the
login flow. Explicitly account for any resources or error dispatches the application also needs.

Keep CSRF protection for browser requests that change state. Use Spring's form integration to submit the
token, and keep writes out of GET handlers. When a decision depends on who owns a record, enforce that rule
in the service or data access layer using the authenticated identity. A URL rule alone can't establish ownership.

## See which chain owns a request

Start the [Spring MVC sample](README.md#run-the-examples). It uses a separate administrator chain with
HTTP Basic rather than the form login above. In **Spring Security**, enter `GET` and `/api/secure`, then
choose **Explain**. Compare the matching chain and filter pipeline with those for `GET /api/hello`.

![Spring Security matching GET /api/secure to the chain with BasicAuthenticationFilter](../images/guide-spring-security.webp)

Look at **Endpoints → Rule** separately. A `custom` label, as in this example, means BootUI couldn't
reduce the authorization manager to a simple rule. Check the chain's `hasRole("ADMIN")` in the
[sample configuration](https://github.com/jdubois/boot-ui/blob/main/bootui-spring-sample-app/src/main/java/io/github/jdubois/bootui/sample/config/SecurityConfiguration.java).

With multiple chains, Spring picks the first matching `securityMatcher` **before** evaluating the rules
inside it. A final chain without a `securityMatcher` can provide a deliberate fallback. The panel describes
the wiring it can resolve; it doesn't execute your business rules or prove access for a particular user.

## Make the policy executable

For the form-login example, add `spring-boot-starter-webmvc-test` and `spring-boot-starter-security-test`
in test scope, using Spring Boot 4's dependency management. Put this test under your application's package
and keep the security filters enabled:

```java
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ReportAccessTest {
    @Autowired MockMvc mvc;

    @Test
    @WithMockUser(roles = "USER")
    void membersCannotReadTheReport() throws Exception {
        mvc.perform(get("/admin/report")).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void administratorsCanReadTheReport() throws Exception {
        mvc.perform(get("/admin/report")).andExpect(status().isOk());
    }
}
```

Also check the anonymous login redirect and the public greeting. For the fallback, map a test-only
`GET /unclassified` handler. An anonymous browser request should redirect to login, but after login even
an administrator should receive `403`: `denyAll` grants no role access. Using a real handler
keeps the test distinct from a missing route. Mock users test authorization, not the
mapping from your identity provider. Keep a separate test for that mapping. For unexpected denials, see
[common Spring Security pitfalls](spring-security-pitfalls.md).
