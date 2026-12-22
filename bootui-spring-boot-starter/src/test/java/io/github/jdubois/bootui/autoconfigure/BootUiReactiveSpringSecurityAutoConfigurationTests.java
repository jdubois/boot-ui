package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveSecurityController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveSpringSecurityController;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityAdvisorService;
import io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator;
import io.github.jdubois.bootui.engine.security.TlsGroupObservation;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.webflux.autoconfigure.HttpHandlerAutoConfiguration;
import org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.userdetails.MapReactiveUserDetailsService;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

class BootUiReactiveSpringSecurityAutoConfigurationTests {

    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    HttpHandlerAutoConfiguration.class,
                    WebFluxAutoConfiguration.class,
                    BootUiReactiveAutoConfiguration.class,
                    BootUiReactiveSpringSecurityAutoConfiguration.class))
            .withUserConfiguration(TestSecurityConfiguration.class, TestController.class)
            .withPropertyValues(
                    "bootui.enabled=ON", "bootui.allow-non-localhost=true", "bootui.authentication.token=test-token");

    @Test
    void registersThePermitAllChainFromSecurityInfrastructureWithoutClaimingAnApplicationChain() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HttpHandlerAutoConfiguration.class,
                        WebFluxAutoConfiguration.class,
                        BootUiReactiveAutoConfiguration.class,
                        BootUiReactiveSpringSecurityAutoConfiguration.class))
                .withUserConfiguration(SecurityInfrastructureOnlyConfiguration.class)
                .withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.allow-non-localhost=true",
                        "bootui.authentication.token=test-token")
                .run(context -> {
                    assertThat(context)
                            .hasNotFailed()
                            .hasBean("bootUiReactiveSecurityWebFilterChain")
                            .hasSingleBean(ReactiveSecurityAdvisorService.class)
                            .hasSingleBean(ReactiveSecurityController.class)
                            .hasSingleBean(ReactiveSpringSecurityController.class);
                    client(context.getSourceApplicationContext())
                            .get()
                            .uri("/bootui/api/spring-security")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.springSecurityPresent")
                            .isEqualTo(false)
                            .jsonPath("$.chains")
                            .isEmpty();
                });
    }

    @Test
    void exposesStaticSecurityAdvisorWhenSpringSecurityIsMissing() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HttpHandlerAutoConfiguration.class,
                        WebFluxAutoConfiguration.class,
                        BootUiReactiveAutoConfiguration.class,
                        BootUiReactiveSpringSecurityAutoConfiguration.class,
                        BootUiReactiveStaticSecurityAutoConfiguration.class))
                .withUserConfiguration(TestController.class)
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .withClassLoader(new FilteredClassLoader("org.springframework.security"))
                .run(context -> {
                    assertThat(context)
                            .hasNotFailed()
                            .hasSingleBean(ReactiveSecurityController.class)
                            .hasSingleBean(ReactiveSecurityAdvisorService.class);
                    assertThat(context.getBean(ReactiveBootUiMcpTools.class).tools())
                            .extracting("name")
                            .contains("security_scan", "get_security_report", "get_security_rule_violations");
                    client(context.getSourceApplicationContext())
                            .get()
                            .uri("/bootui/api/security")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.scan.status")
                            .isEqualTo("NOT_SCANNED")
                            .jsonPath("$.scan.analyzer")
                            .isEqualTo("BootUI Static Security Advisor")
                            .jsonPath("$.evidence.usable")
                            .isEqualTo(false);
                    client(context.getSourceApplicationContext())
                            .post()
                            .uri("/bootui/api/security/scan")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.scan.status")
                            .isEqualTo("PARTIAL")
                            .jsonPath("$.scan.analyzer")
                            .isEqualTo("BootUI Static Security Advisor")
                            .jsonPath("$.evidence.usable")
                            .isEqualTo(false);
                    var report = context.getBean(ReactiveSecurityAdvisorService.class)
                            .lastReport();
                    assertThat(report.results().stream()
                                    .anyMatch(rule -> rule.id().equals("SEC-TLS-001")))
                            .isEqualTo(TlsGroupObservation.inspect().missingHybrid());
                });
    }

    @Test
    void permitsOnlyTheBootUiRootAndDescendantsAheadOfApplicationSecurity() {
        runner.run(context -> {
            assertThat(context)
                    .hasNotFailed()
                    .hasSingleBean(ReactiveSpringSecurityController.class)
                    .hasSingleBean(ReactiveSecurityController.class);
            assertThat(context.getBean(ReactiveBootUiMcpTools.class).tools())
                    .extracting("name")
                    .contains("security_scan");
            WebTestClient client = client(context.getSourceApplicationContext());

            client.get()
                    .uri("/bootui/api/spring-security")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.springSecurityPresent")
                    .isEqualTo(true)
                    .jsonPath("$.chains.length()")
                    .isEqualTo(1)
                    .jsonPath("$.chains[0].order")
                    .isEqualTo(1);
            client.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/bootui/api/spring-security/explain")
                            .queryParam("method", "GET")
                            .queryParam("path", "/protected")
                            .build())
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.matched")
                    .isEqualTo(true)
                    .jsonPath("$.bestEffort")
                    .isEqualTo(true)
                    .jsonPath("$.chainIndex")
                    .isEqualTo(1);
            client.get()
                    .uri("/bootui/api/spring-security/endpoints")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.handlerMappingAvailable")
                    .isEqualTo(true)
                    .jsonPath("$.endpoints[?(@.pattern=='/protected')].rule")
                    .isEqualTo("authenticated")
                    .jsonPath("$.endpoints[?(@.pattern=='/public')].rule")
                    .isEqualTo("permitAll")
                    .jsonPath("$.endpoints[?(@.pattern =~ /.*bootui.*/)]")
                    .isEmpty();
            client.get().uri("/bootui").exchange().expectStatus().isOk();

            client.get().uri("/protected").exchange().expectStatus().isUnauthorized();
            client.get().uri("/bootui-not").exchange().expectStatus().isUnauthorized();
        });
    }

    @Test
    void scansTheApplicationChainWithTheReactiveRuleCatalogue() {
        runner.run(context -> {
            WebTestClient client = client(context.getSourceApplicationContext());
            EntityExchangeResult<byte[]> result = client.get()
                    .uri("/bootui/api/security")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.scan.status")
                    .isEqualTo("NOT_SCANNED")
                    .returnResult();
            ResponseCookie csrfCookie = result.getResponseCookies().getFirst("XSRF-TOKEN");
            assertThat(csrfCookie).isNotNull();

            client.post()
                    .uri("/bootui/api/security/scan")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .header("X-XSRF-TOKEN", csrfCookie.getValue())
                    .cookie(csrfCookie.getName(), csrfCookie.getValue())
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.scan.status")
                    .isEqualTo("SCANNED")
                    .jsonPath("$.filterChainsAnalyzed")
                    .isEqualTo(1)
                    .jsonPath("$.rulesEvaluated")
                    .isEqualTo(41 + (TlsGroupObservation.inspect().assessed() ? 1 : 0))
                    .jsonPath("$.analysisErrors")
                    .isEmpty();
        });
    }

    @Test
    void anyExchangePermitAllStillInstallsAuthorizationWebFilter() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HttpHandlerAutoConfiguration.class,
                        WebFluxAutoConfiguration.class,
                        BootUiReactiveAutoConfiguration.class,
                        BootUiReactiveSpringSecurityAutoConfiguration.class))
                .withUserConfiguration(PermitAllSecurityConfiguration.class)
                .withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.allow-non-localhost=true",
                        "bootui.authentication.token=test-token")
                .run(context -> {
                    var report = context.getBean(ReactiveSecurityAdvisorService.class)
                            .scan();

                    assertThat(report.filterChainsAnalyzed()).isEqualTo(1);
                    assertThat(report.results())
                            .extracting(SecurityRuleResultDto::id)
                            .doesNotContain("SEC-RXF-AUTHZ-001", "SEC-RXF-AUTHZ-002", "SEC-RXF-AUTHZ-003");
                });
    }

    @Test
    void issuesAndAcceptsTheSpaCsrfCookieHeaderPair() {
        runner.run(context -> {
            WebTestClient client = client(context.getSourceApplicationContext());

            EntityExchangeResult<byte[]> result = client.get()
                    .uri("/bootui/api/spring-security")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .returnResult();
            ResponseCookie csrfCookie = result.getResponseCookies().getFirst("XSRF-TOKEN");
            assertThat(csrfCookie).isNotNull();
            assertThat(csrfCookie.isHttpOnly()).isFalse();

            client.post()
                    .uri("/bootui/api/not-a-real-endpoint")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{}")
                    .exchange()
                    .expectStatus()
                    .isForbidden();

            // The bootui CLI cannot hold a SPA CSRF token, so the MCP server toggle it drives is exempt.
            client.post()
                    .uri("/bootui/api/mcp-server/toggle")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"enabled\":true}")
                    .exchange()
                    .expectStatus()
                    .isOk();

            client.post()
                    .uri("/bootui/api/mcp-server/toggle")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .header("X-XSRF-TOKEN", csrfCookie.getValue())
                    .cookie(csrfCookie.getName(), csrfCookie.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"enabled\":true}")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.enabled")
                    .isEqualTo(true);
        });
    }

    @Test
    void leavesProgrammaticMcpCliAndSessionPostsOutsideCsrfProtection() {
        runner.run(context -> {
            WebTestClient client = client(context.getSourceApplicationContext());

            client.post()
                    .uri("/bootui/api/cli/tools/get_overview")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{}")
                    .exchange()
                    .expectStatus()
                    .isOk();

            client.post()
                    .uri("/bootui/api/mcp")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}")
                    .exchange()
                    .expectStatus()
                    .isOk();

            client.post()
                    .uri("/bootui/api/auth/session")
                    .header(HttpHeaders.ORIGIN, "http://localhost")
                    .exchange()
                    .expectStatus()
                    .isNoContent();
        });
    }

    private static WebTestClient client(org.springframework.context.ApplicationContext context) {
        String token = context.getBean(ApiTokenAuthenticator.class).token();
        return WebTestClient.bindToApplicationContext(context)
                .configureClient()
                .responseTimeout(java.time.Duration.ofSeconds(30))
                .baseUrl("http://localhost")
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .defaultHeader(HttpHeaders.HOST, "localhost")
                .build();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebFluxSecurity
    static class TestSecurityConfiguration {

        @Bean
        ReactiveAuthenticationManager authenticationManager() {
            UserDetails user = User.withUsername("developer")
                    .password("{noop}password")
                    .roles("USER")
                    .build();
            return new UserDetailsRepositoryReactiveAuthenticationManager(new MapReactiveUserDetailsService(user));
        }

        @Bean
        @Order(100)
        SecurityWebFilterChain applicationSecurityWebFilterChain(
                ServerHttpSecurity http, ReactiveAuthenticationManager authenticationManager) {
            return http.authenticationManager(authenticationManager)
                    .authorizeExchange(exchange -> exchange.pathMatchers("/public")
                            .permitAll()
                            .anyExchange()
                            .authenticated())
                    .httpBasic(Customizer.withDefaults())
                    .build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebFluxSecurity
    static class SecurityInfrastructureOnlyConfiguration {}

    @Configuration(proxyBeanMethods = false)
    @EnableWebFluxSecurity
    static class PermitAllSecurityConfiguration {

        @Bean
        ReactiveAuthenticationManager permitAllAuthenticationManager() {
            UserDetails user = User.withUsername("developer")
                    .password("{noop}password")
                    .roles("USER")
                    .build();
            return new UserDetailsRepositoryReactiveAuthenticationManager(new MapReactiveUserDetailsService(user));
        }

        @Bean
        @Order(100)
        SecurityWebFilterChain permitAllSecurityWebFilterChain(
                ServerHttpSecurity http, ReactiveAuthenticationManager permitAllAuthenticationManager) {
            return http.authenticationManager(permitAllAuthenticationManager)
                    .authorizeExchange(exchange -> exchange.anyExchange().permitAll())
                    .httpBasic(Customizer.withDefaults())
                    .build();
        }
    }

    @RestController
    static class TestController {

        @GetMapping("/protected")
        Mono<String> protectedRoute() {
            return Mono.just("protected");
        }

        @GetMapping("/public")
        Mono<String> publicRoute() {
            return Mono.just("public");
        }
    }
}
