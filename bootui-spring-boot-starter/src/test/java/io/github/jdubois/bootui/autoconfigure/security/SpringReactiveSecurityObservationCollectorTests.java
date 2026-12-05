package io.github.jdubois.bootui.autoconfigure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.SecurityReport;
import io.github.jdubois.bootui.core.dto.SecurityRuleResultDto;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityObservation;
import io.github.jdubois.bootui.engine.reactivesecurity.ReactiveSecurityScanner;
import io.github.jdubois.bootui.engine.reactivesecurity.WebFilterChainObservation;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.OverridingClassLoader;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.client.oidc.server.session.ReactiveOidcSessionRegistry;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.server.OAuth2AuthorizationCodeGrantWebFilter;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.server.authentication.OAuth2LoginAuthenticationWebFilter;
import org.springframework.security.web.server.MatcherSecurityWebFilterChain;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.AuthenticationWebFilter;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.security.web.server.context.SecurityContextServerWebExchangeWebFilter;
import org.springframework.security.web.server.csrf.CsrfWebFilter;
import org.springframework.security.web.server.header.CompositeServerHttpHeadersWriter;
import org.springframework.security.web.server.header.ContentSecurityPolicyServerHttpHeadersWriter;
import org.springframework.security.web.server.header.HttpHeaderWriterWebFilter;
import org.springframework.security.web.server.header.ServerHttpHeadersWriter;
import org.springframework.security.web.server.header.StaticServerHttpHeadersWriter;
import org.springframework.security.web.server.header.StrictTransportSecurityServerHttpHeadersWriter;
import org.springframework.security.web.server.util.matcher.AndServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.NegatedServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.OrServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class SpringReactiveSecurityObservationCollectorTests {

    private static final ReactiveAuthenticationManager NO_AUTH = authentication -> {
        throw new AssertionError("Authentication manager must not execute");
    };

    @SuppressWarnings("unchecked")
    private static SpringReactiveSecurityObservationCollector collector(
            DefaultListableBeanFactory factory, MockEnvironment environment) {
        ObjectProvider<ListableBeanFactory> factories = mock(ObjectProvider.class);
        when(factories.getIfAvailable()).thenReturn(factory);
        ObjectProvider<SecurityWebFilterChain> chains = mock(ObjectProvider.class);
        when(chains.orderedStream()).thenThrow(new AssertionError("Eager provider must not execute"));
        return new SpringReactiveSecurityObservationCollector(chains, factories, environment);
    }

    private static ReactiveSecurityObservation collect(MockEnvironment environment, SecurityWebFilterChain... chains) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        for (int i = 0; i < chains.length; i++) {
            factory.registerSingleton("chain" + i, chains[i]);
        }
        return collector(factory, environment).collect();
    }

    private static MatcherSecurityWebFilterChain chain(WebFilter... filters) {
        return new MatcherSecurityWebFilterChain(
                ServerWebExchangeMatchers.anyExchange(), filters.length == 0 ? contextFilters() : List.of(filters));
    }

    private static List<WebFilter> contextFilters() {
        return List.of(new SecurityContextServerWebExchangeWebFilter());
    }

    private static SecurityReport scan(ReactiveSecurityObservation observation) {
        var scanner = ReactiveSecurityScanner.using(() -> observation, Clock.systemUTC());
        scanner.setWebSocketOriginsSupplier(
                io.github.jdubois.bootui.engine.security.WebSocketOriginObservation::absent);
        return scanner.scan();
    }

    private static ServerHttpSecurity http() {
        return ServerHttpSecurity.http().authenticationManager(NO_AUTH);
    }

    @Test
    void exposureReadsNativeReactiveRulesWithoutExecutingSecurityCallbacks() {
        SecurityWebFilterChain configured = http().authorizeExchange(
                        exchange -> exchange.pathMatchers(HttpMethod.POST, "/public")
                                .permitAll()
                                .pathMatchers(HttpMethod.POST, "/private")
                                .authenticated()
                                .anyExchange()
                                .denyAll())
                .build();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("applicationChain", configured);
        var routes = List.of(
                new io.github.jdubois.bootui.core.dto.MappingDto(
                        "POST", "/public", "example.Controller#post", null, null),
                new io.github.jdubois.bootui.core.dto.MappingDto(
                        "POST", "/private", "example.Controller#post", null, null),
                new io.github.jdubois.bootui.core.dto.MappingDto(
                        "DELETE", "/other", "example.Controller#delete", null, null));
        var access = collector(factory, new MockEnvironment()).exposureAuthentication(routes);

        assertThat(access)
                .containsEntry(
                        new io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation("POST", "/public"),
                        io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication.PUBLIC)
                .containsEntry(
                        new io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation("POST", "/private"),
                        io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication.RESTRICTED)
                .containsEntry(
                        new io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation("DELETE", "/other"),
                        io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication.RESTRICTED);
    }

    @Test
    void exposureDoesNotTreatEmbeddedPathTemplatesAsEntirelyPublic() {
        SecurityWebFilterChain configured = http().authorizeExchange(
                        exchange -> exchange.pathMatchers(HttpMethod.POST, "/items-admin/42")
                                .authenticated()
                                .anyExchange()
                                .permitAll())
                .build();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("applicationChain", configured);
        var route = new io.github.jdubois.bootui.core.dto.MappingDto(
                "POST", "/items-{name}/{id}", "example.Controller#post", null, null);

        assertThat(collector(factory, new MockEnvironment()).exposureAuthentication(List.of(route)))
                .doesNotContainKey(new io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation(
                        "POST", "/items-{name}/{id}"));
    }

    @Test
    void exposureRefusesCustomCallbacksAndEnabledMethodSecurity() {
        AtomicInteger callbacks = new AtomicInteger();
        SecurityWebFilterChain custom = http().authorizeExchange(
                        exchange -> exchange.anyExchange().access((authentication, context) -> {
                            callbacks.incrementAndGet();
                            throw new AssertionError("Application authorization must not execute");
                        }))
                .build();
        SecurityWebFilterChain permit = http().authorizeExchange(
                        exchange -> exchange.anyExchange().permitAll())
                .build();
        var route = new io.github.jdubois.bootui.core.dto.MappingDto(
                "POST", "/public", "example.Controller#post", null, null);
        var noMethodSecurity = new SpringReactiveSecurityObservationCollector.MethodSecurityState(
                java.util.Set.of(), java.util.Set.of(), true);
        var enabledMethodSecurity = new SpringReactiveSecurityObservationCollector.MethodSecurityState(
                java.util.Set.of("pre-post"), java.util.Set.of(), true);

        assertThat(SpringReactiveApiExposureObserver.observe(
                        List.of(new SpringReactiveSecurityObservationCollector.ChainBean(custom, 0, true)),
                        noMethodSecurity,
                        List.of(route)))
                .isEmpty();
        assertThat(SpringReactiveApiExposureObserver.observe(
                        List.of(new SpringReactiveSecurityObservationCollector.ChainBean(permit, 0, true)),
                        enabledMethodSecurity,
                        List.of(route)))
                .isEmpty();
        assertThat(callbacks).hasValue(0);
    }

    @Test
    void actualFrameworkBasicAndFormChainsHaveDistinctCredentialsAndDefaultCsrf() {
        SecurityWebFilterChain basic = http().httpBasic(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        SecurityWebFilterChain form = http().formLogin(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), basic, form);
        WebFilterChainObservation first = observation.chains().get(0);
        assertThat(first.basicAuthentication()).isTrue();
        assertThat(first.formLoginAuthentication()).isFalse();
        assertThat(first.authenticationObserved()).isTrue();
        assertThat(first.csrfProtectionMatcherObserved()).isTrue();
        assertThat(first.authorizationFilterPresent()).isTrue();
        assertThat(first.webFilterNames()).contains("CsrfWebFilter", "HttpHeaderWriterWebFilter");
        assertThat(first.headerWritersObserved()).isTrue();
        assertThat(first.cspPolicies()).isEmpty();
        assertThat(first.headerWriterNames()).doesNotContain("ContentSecurityPolicyServerHttpHeadersWriter");
        assertThat(first.hstsMaxAgeSeconds()).isEqualTo(31536000L);
        assertThat(observation.chains().get(1).formLoginAuthentication()).isTrue();
        assertThat(observation.chains().get(1).csrfProtectionMatcherObserved()).isTrue();
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-HEAD-004")
                .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002");
        assertThat(scan(observation).evidence().limitations()).noneMatch(limit -> limit.contains("SEC-RXF-CSRF-"));
    }

    @Test
    void nativeDefaultRejectsMissingPostTokenWhileGetOnlyMatcherSkipsProtection() {
        CsrfWebFilter standard = new CsrfWebFilter();
        CsrfWebFilter getOnly = new CsrfWebFilter();
        getOnly.setRequireCsrfProtectionMatcher(new PathPatternParserServerWebExchangeMatcher("/**", HttpMethod.GET));
        AtomicInteger downstream = new AtomicInteger();
        MockServerWebExchange defaultPost = MockServerWebExchange.from(
                MockServerHttpRequest.post("/transfer").build());
        MockServerWebExchange getOnlyPost = MockServerWebExchange.from(
                MockServerHttpRequest.post("/transfer").build());

        standard.filter(defaultPost, exchange -> {
                    downstream.incrementAndGet();
                    return Mono.empty();
                })
                .block(Duration.ofSeconds(2));
        assertThat(defaultPost.getResponse().getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(downstream).hasValue(0);

        getOnly.filter(getOnlyPost, exchange -> {
                    downstream.incrementAndGet();
                    return Mono.empty();
                })
                .block(Duration.ofSeconds(2));
        assertThat(getOnlyPost.getResponse().getStatusCode()).isNull();
        assertThat(downstream).hasValue(1);
    }

    @Test
    void nativeCsrfFilterWithCustomMatcherDoesNotEstablishProtectionOrExecuteCallbacks() {
        ServerWebExchangeMatcher callbackTrap = exchange -> {
            throw new AssertionError("CSRF matcher must not execute");
        };
        for (boolean basic : List.of(false, true)) {
            for (ServerWebExchangeMatcher matcher :
                    List.of(new PathPatternParserServerWebExchangeMatcher("/**", HttpMethod.GET), callbackTrap)) {
                ServerHttpSecurity security = basic
                        ? http().httpBasic(Customizer.withDefaults())
                        : http().formLogin(Customizer.withDefaults());
                SecurityWebFilterChain configured = security.csrf(csrf -> csrf.requireCsrfProtectionMatcher(matcher))
                        .build();
                ReactiveSecurityObservation observation = collect(new MockEnvironment(), configured);
                assertThat(observation.chains()).singleElement().satisfies(chain -> {
                    assertThat(chain.webFilterNames()).contains("CsrfWebFilter");
                    assertThat(chain.authenticationObserved()).isTrue();
                    assertThat(chain.csrfProtectionMatcherObserved()).isFalse();
                });
                String rule = basic ? "SEC-RXF-CSRF-002" : "SEC-RXF-CSRF-001";
                SecurityReport report = scan(observation);
                assertThat(report.results())
                        .extracting(SecurityRuleResultDto::id)
                        .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002");
                assertThat(report.evidence().coverageComplete()).isFalse();
                assertThat(report.evidence().limitations()).anyMatch(limit -> limit.startsWith(rule + ":"));
                assertThat(report.analysisErrors()).isEmpty();
            }
        }
    }

    @Test
    void sameNamedCsrfFilterFromAnotherClassLoaderDoesNotEstablishKnownProtection() throws Exception {
        ClassLoader isolated = new OverridingClassLoader(getClass().getClassLoader()) {
            @Override
            protected boolean isEligibleForOverriding(String className) {
                return className.equals(CsrfWebFilter.class.getName())
                        || className.startsWith(CsrfWebFilter.class.getName() + "$");
            }
        };
        WebFilter csrf = (WebFilter) Class.forName(CsrfWebFilter.class.getName(), true, isolated)
                .getDeclaredConstructor()
                .newInstance();
        assertThat(csrf.getClass()).isNotEqualTo(CsrfWebFilter.class);
        assertThat(csrf.getClass().getName()).isEqualTo(CsrfWebFilter.class.getName());
        AuthenticationWebFilter form = new AuthenticationWebFilter(NO_AUTH);
        form.setServerAuthenticationConverter(
                new org.springframework.security.web.server.authentication.ServerFormLoginAuthenticationConverter());
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), chain(form, csrf));

        assertThat(observation.chains()).singleElement().satisfies(chain -> {
            assertThat(chain.webFilterNames()).contains("CsrfWebFilter");
            assertThat(chain.authenticationObserved()).isTrue();
            assertThat(chain.csrfProtectionMatcherObserved()).isFalse();
        });
        SecurityReport report = scan(observation);
        assertThat(report.evidence().limitations()).anyMatch(limit -> limit.startsWith("SEC-RXF-CSRF-001:"));
        assertThat(report.analysisErrors()).isEmpty();
    }

    @Test
    void customCsrfMatcherDoesNotLimitBearerOnlyOrNoCredentialChains() {
        CsrfWebFilter csrf = new CsrfWebFilter();
        csrf.setRequireCsrfProtectionMatcher(exchange -> {
            throw new AssertionError("Irrelevant CSRF matcher must not execute");
        });
        AuthenticationWebFilter bearer = new AuthenticationWebFilter(NO_AUTH);
        bearer.setServerAuthenticationConverter(new org.springframework.security.oauth2.server.resource.web.server
                .authentication.ServerBearerTokenAuthenticationConverter());
        for (SecurityWebFilterChain configured : List.of(chain(csrf), chain(bearer, csrf))) {
            ReactiveSecurityObservation observation = collect(new MockEnvironment(), configured);
            assertThat(observation.chains().get(0).csrfProtectionMatcherObserved())
                    .isFalse();
            SecurityReport report = scan(observation);
            assertThat(report.evidence().limitations()).noneMatch(limit -> limit.contains("SEC-RXF-CSRF-"));
            assertThat(report.results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002");
        }
    }

    @Test
    void knownMissingCsrfFindingSurvivesAnotherChainsUnknownMatcher() {
        for (boolean basic : List.of(false, true)) {
            ServerHttpSecurity missing =
                    basic ? http().httpBasic(Customizer.withDefaults()) : http().formLogin(Customizer.withDefaults());
            ServerHttpSecurity unknown =
                    basic ? http().httpBasic(Customizer.withDefaults()) : http().formLogin(Customizer.withDefaults());
            SecurityWebFilterChain missingChain =
                    missing.csrf(ServerHttpSecurity.CsrfSpec::disable).build();
            SecurityWebFilterChain unknownChain = unknown.csrf(csrf -> csrf.requireCsrfProtectionMatcher(exchange -> {
                        throw new AssertionError("CSRF matcher must not execute");
                    }))
                    .build();
            for (List<SecurityWebFilterChain> chains :
                    List.of(List.of(missingChain, unknownChain), List.of(unknownChain, missingChain))) {
                ReactiveSecurityObservation observation =
                        collect(new MockEnvironment(), chains.toArray(SecurityWebFilterChain[]::new));
                String rule = basic ? "SEC-RXF-CSRF-002" : "SEC-RXF-CSRF-001";
                SecurityReport report = scan(observation);
                assertThat(report.results())
                        .filteredOn(result -> result.id().equals(rule))
                        .singleElement()
                        .satisfies(result -> {
                            assertThat(result.status()).isEqualTo("VIOLATION");
                            assertThat(result.violationCount()).isOne();
                            assertThat(result.severity()).isEqualTo(basic ? "MEDIUM" : "HIGH");
                        });
                assertThat(report.evidence().limitations()).anyMatch(limit -> limit.startsWith(rule + ":"));
                assertThat(report.analysisErrors()).isEmpty();
            }
        }
    }

    @Test
    void nativeCspNonceFilterIsCompleteAndScopedCspRemainsUnknown() {
        SecurityWebFilterChain nativeChain = http().headers(headers -> headers.contentSecurityPolicy(csp ->
                        csp.policyDirectives("script-src 'unsafe-inline' 'nonce-{nonce}'; frame-ancestors 'none'")))
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        ReactiveSecurityObservation nativeObservation = collect(new MockEnvironment(), nativeChain);
        assertThat(nativeObservation.chains().get(0).webFilterNames())
                .contains("ContentSecurityPolicyNonceGeneratingWebFilter", "HttpHeaderWriterWebFilter")
                .doesNotContain("custom:org.springframework.security.web.server.header."
                        + "ContentSecurityPolicyNonceGeneratingWebFilter");
        assertThat(nativeObservation.chains().get(0).headerWritersObserved()).isTrue();
        assertThat(scan(nativeObservation).scan().status()).isEqualTo("SCANNED");
        assertThat(scan(nativeObservation).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-HEAD-007");

        ContentSecurityPolicyServerHttpHeadersWriter scoped = csp("frame-ancestors 'none'", false);
        scoped.setExchangeMatcher(new PathPatternParserServerWebExchangeMatcher("/admin/**"));
        ReactiveSecurityObservation scopedObservation =
                collect(new MockEnvironment(), chain(new HttpHeaderWriterWebFilter(scoped)));
        WebFilterChainObservation observed = scopedObservation.chains().get(0);
        assertThat(observed.headerWritersObserved()).isFalse();
        assertThat(observed.cspPolicies()).isEmpty();
    }

    @Test
    void basicCsrfIsPerChainAndFormRuleDoesNotDuplicateIt() {
        SecurityWebFilterChain basic = http().httpBasic(Customizer.withDefaults())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .build();
        SecurityWebFilterChain protectedForm =
                http().formLogin(Customizer.withDefaults()).build();
        assertThat(scan(collect(new MockEnvironment(), basic, protectedForm)).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CSRF-002")
                .doesNotContain("SEC-RXF-CSRF-001");
        SecurityWebFilterChain mixed = http().httpBasic(Customizer.withDefaults())
                .formLogin(Customizer.withDefaults())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .build();
        assertThat(scan(collect(new MockEnvironment(), mixed)).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CSRF-001")
                .doesNotContain("SEC-RXF-CSRF-002");
    }

    @Test
    void sameNamedCustomConvertersAreNotFrameworkConvertersAndNeverExecute() {
        for (ServerAuthenticationConverter converter :
                List.of(new ServerBearerTokenAuthenticationConverter(), new ServerFormLoginAuthenticationConverter())) {
            AuthenticationWebFilter filter = new AuthenticationWebFilter(NO_AUTH);
            filter.setServerAuthenticationConverter(converter);
            ReactiveSecurityObservation observation = collect(new MockEnvironment(), chain(filter));
            assertThat(observation.chains().get(0).bearerTokenAuthentication()).isFalse();
            assertThat(observation.chains().get(0).formLoginAuthentication()).isFalse();
            assertThat(observation.chains().get(0).authenticationObserved()).isFalse();
            assertThat(scan(observation).scan().status()).isEqualTo("PARTIAL");
            assertThat(scan(observation).analysisErrors()).isEmpty();
        }
    }

    @Test
    void plainHttpOAuth2ClientProviderEndpointsAreCollectedByNameOnly() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.security.oauth2.client.registration.corp.client-id", "app")
                .withProperty("spring.security.oauth2.client.provider.corp.token-uri", "http://idp.example.com/token")
                .withProperty("spring.security.oauth2.client.provider.corp.issuer-uri", "http://idp.example.com");
        environment.setActiveProfiles("prod");
        ReactiveSecurityObservation observation = collect(environment, http().build());
        assertThat(observation.environment().oauth2ClientPlainHttpEndpoints())
                .containsExactlyInAnyOrder(
                        "spring.security.oauth2.client.provider.corp.issuer-uri",
                        "spring.security.oauth2.client.provider.corp.token-uri");
        assertThat(scan(observation).results())
                .filteredOn(result -> result.id().equals("SEC-RXF-OAUTH2-005"))
                .singleElement()
                .satisfies(result ->
                        assertThat(String.join(" ", result.sampleViolations())).doesNotContain("idp.example.com"));
    }

    @Test
    void collectorPassivelyObservesReactiveShadowingDefaultUsersSessionCookiesAndProxyTrust() {
        // 1. PermitAll catch-all shadowing narrower denyAll escalates SEC-RXF-AUTHZ-006 to HIGH.
        SecurityWebFilterChain permissiveShadow = ServerHttpSecurity.http()
                .authorizeExchange(exchange -> exchange.pathMatchers("/**")
                        .permitAll()
                        .pathMatchers("/admin/**")
                        .denyAll())
                .build();
        SecurityReport highShadowReport = scan(collect(new MockEnvironment(), permissiveShadow));
        assertThat(highShadowReport.results())
                .filteredOn(r -> r.id().equals("SEC-RXF-AUTHZ-006"))
                .singleElement()
                .satisfies(r -> assertThat(r.severity()).isEqualTo("HIGH"));

        // 2. Authenticated catch-all shadowing narrower role rule reports SEC-RXF-AUTHZ-006 at INFO.
        SecurityWebFilterChain infoShadow = ServerHttpSecurity.http()
                .authorizeExchange(exchange -> exchange.pathMatchers("/**")
                        .authenticated()
                        .pathMatchers("/admin/**")
                        .hasRole("ADMIN"))
                .build();
        SecurityReport infoShadowReport = scan(collect(new MockEnvironment(), infoShadow));
        assertThat(infoShadowReport.results())
                .filteredOn(r -> r.id().equals("SEC-RXF-AUTHZ-006"))
                .singleElement()
                .satisfies(r -> assertThat(r.severity()).isEqualTo("INFO"));

        // 3. Custom ServerWebExchangeMatcher in authorizeExchange is never invoked and marks SEC-RXF-AUTHZ-006
        // incomplete.
        AtomicInteger matcherCalls = new AtomicInteger();
        ServerWebExchangeMatcher opaqueMatcher = exchange -> {
            matcherCalls.incrementAndGet();
            throw new AssertionError("Custom ServerWebExchangeMatcher must never execute");
        };
        SecurityWebFilterChain customMatcherChain = ServerHttpSecurity.http()
                .authorizeExchange(exchange -> exchange.matchers(opaqueMatcher)
                        .permitAll()
                        .pathMatchers("/admin/**")
                        .denyAll())
                .build();
        ReactiveSecurityObservation opaqueObs = collect(new MockEnvironment(), customMatcherChain);
        assertThat(matcherCalls).hasValue(0);
        assertThat(opaqueObs.chains().get(0).authorizationRuleShadowed()).isNull();
        SecurityReport opaqueReport = scan(opaqueObs);
        assertThat(opaqueReport.scan().status()).isEqualTo("PARTIAL");
        assertThat(opaqueReport.results()).extracting(SecurityRuleResultDto::id).doesNotContain("SEC-RXF-AUTHZ-006");

        // 4. Reactive session cookies and Boot 4.2 forwarded-header proxy trust.
        MockEnvironment sessionAndProxyEnv = new MockEnvironment()
                .withProperty("server.reactive.session.cookie.secure", "false")
                .withProperty("server.reactive.session.cookie.http-only", "false")
                .withProperty("server.reactive.session.cookie.same-site", "none")
                .withProperty("server.request.header.forwarded.strategy", "web-server")
                .withProperty("server.tomcat.remoteip.internal-proxies", ".*");
        SecurityWebFilterChain formLoginChain = ServerHttpSecurity.http()
                .authenticationManager(NO_AUTH)
                .formLogin(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        SecurityReport sessionProxyReport = scan(collect(sessionAndProxyEnv, formLoginChain));
        assertThat(sessionProxyReport.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-PROXY-001", "SEC-RXF-SESSION-002", "SEC-RXF-SESSION-003", "SEC-RXF-SESSION-004");
        assertThat(sessionProxyReport.results())
                .filteredOn(r -> r.id().equals("SEC-RXF-PROXY-001"))
                .singleElement()
                .extracting(SecurityRuleResultDto::severity)
                .isEqualTo("MEDIUM");

        // 5. Boot ReactiveUserDetailsServiceAutoConfiguration provenance drives SEC-RXF-AUTH-004 / SEC-RXF-AUTH-005.
        var defaultUser = new org.springframework.security.core.userdetails.MapReactiveUserDetailsService(
                org.springframework.security.core.userdetails.User.withUsername("user")
                        .password("{noop}generated")
                        .roles("USER")
                        .build());
        var activeManager =
                new org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager(
                        defaultUser);
        SecurityWebFilterChain defaultUserChain = ServerHttpSecurity.http()
                .authenticationManager(activeManager)
                .httpBasic(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        DefaultListableBeanFactory bootUserFactory = new DefaultListableBeanFactory();
        RootBeanDefinition userDef = new RootBeanDefinition(
                org.springframework.security.core.userdetails.MapReactiveUserDetailsService.class);
        userDef.setFactoryBeanName(
                "org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration");
        userDef.setFactoryMethodName("reactiveUserDetailsService");
        bootUserFactory.registerBeanDefinition("reactiveUserDetailsService", userDef);
        bootUserFactory.registerSingleton("reactiveUserDetailsService", defaultUser);
        bootUserFactory.registerSingleton("defaultUserChain", defaultUserChain);

        MockEnvironment prodGeneratedEnv = new MockEnvironment();
        prodGeneratedEnv.setActiveProfiles("prod");
        SecurityReport prodGeneratedReport =
                scan(collector(bootUserFactory, prodGeneratedEnv).collect());
        assertThat(prodGeneratedReport.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-AUTH-005")
                .doesNotContain("SEC-RXF-AUTH-004");

        MockEnvironment explicitUserPasswordEnv =
                new MockEnvironment().withProperty("spring.security.user.password", "explicit-secret");
        SecurityReport explicitPasswordReport =
                scan(collector(bootUserFactory, explicitUserPasswordEnv).collect());
        assertThat(explicitPasswordReport.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-AUTH-004")
                .doesNotContain("SEC-RXF-AUTH-005");
        assertThat(explicitPasswordReport.toString()).doesNotContain("explicit-secret");
    }

    @Test
    void nativeOneTimeTokenConverterIsInteractiveBrowserLogin() {
        AuthenticationWebFilter oneTimeToken = new AuthenticationWebFilter(NO_AUTH);
        oneTimeToken.setServerAuthenticationConverter(
                new org.springframework.security.web.server.authentication.ott
                        .ServerOneTimeTokenAuthenticationConverter());
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), chain(oneTimeToken));
        assertThat(observation.chains().get(0).formLoginAuthentication()).isTrue();
        assertThat(observation.chains().get(0).authenticationObserved()).isTrue();
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CSRF-001");
    }

    @Test
    void nativeBearerConverterIsRecognizedWithoutDecoding() {
        AuthenticationWebFilter bearer = new AuthenticationWebFilter(NO_AUTH);
        bearer.setServerAuthenticationConverter(new org.springframework.security.oauth2.server.resource.web.server
                .authentication.ServerBearerTokenAuthenticationConverter());
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), chain(bearer));
        assertThat(observation.chains().get(0).bearerTokenAuthentication()).isTrue();
        assertThat(observation.chains().get(0).authenticationObserved()).isTrue();
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002", "SEC-RXF-SESSION-001");
    }

    @Test
    void actualResourceServerDslIsBearerOnlyWithoutInvokingIntrospection() {
        SecurityWebFilterChain resourceServer = http().oauth2ResourceServer(
                        resource -> resource.opaqueToken(opaque -> opaque.introspector(token -> {
                            throw new AssertionError("Token introspection must not execute");
                        })))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), resourceServer);
        assertThat(observation.chains()).singleElement().satisfies(chain -> {
            assertThat(chain.bearerTokenAuthentication()).isTrue();
            assertThat(chain.authenticationObserved()).isTrue();
        });
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002", "SEC-RXF-SESSION-001");
    }

    @Test
    void nativeOAuthClientGrantIsNotLogin() {
        ServerOAuth2AuthorizedClientRepository repository =
                mock(ServerOAuth2AuthorizedClientRepository.class, invocation -> {
                    throw new AssertionError("OAuth repository callback must not execute");
                });
        WebFilter login = new OAuth2LoginAuthenticationWebFilter(NO_AUTH, repository);
        ServerAuthenticationConverter converter = exchange -> {
            throw new AssertionError("OAuth converter must not execute");
        };
        WebFilter grant = new OAuth2AuthorizationCodeGrantWebFilter(NO_AUTH, converter, repository);
        assertThat(scan(collect(new MockEnvironment(), chain(login))).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CSRF-001");
        assertThat(scan(collect(new MockEnvironment(), chain(grant))).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-CSRF-001", "SEC-RXF-CSRF-002", "SEC-RXF-SESSION-001");
        AuthenticationWebFilter bearer = new AuthenticationWebFilter(NO_AUTH);
        bearer.setServerAuthenticationConverter(new org.springframework.security.oauth2.server.resource.web.server
                .authentication.ServerBearerTokenAuthenticationConverter());
        assertThat(scan(collect(new MockEnvironment(), chain(bearer, login))).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-SESSION-001");
        assertThat(scan(collect(new MockEnvironment(), chain(bearer, grant))).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-SESSION-001");
    }

    @Test
    void nativeOidcSessionRegistryLoginAndLogoutRemainRecognizedWithBearerAuthentication() {
        ReactiveClientRegistrationRepository registrations =
                mock(ReactiveClientRegistrationRepository.class, invocation -> {
                    throw new AssertionError("Client registration callback must not execute");
                });
        ServerOAuth2AuthorizedClientRepository clients =
                mock(ServerOAuth2AuthorizedClientRepository.class, invocation -> {
                    throw new AssertionError("Authorized client callback must not execute");
                });
        ReactiveOidcSessionRegistry sessions = mock(ReactiveOidcSessionRegistry.class, invocation -> {
            throw new AssertionError("OIDC session registry callback must not execute");
        });
        for (boolean csrfEnabled : List.of(false, true)) {
            ServerHttpSecurity security = http().oauth2Login(login -> login.clientRegistrationRepository(registrations)
                            .authorizedClientRepository(clients)
                            .authenticationManager(NO_AUTH)
                            .oidcSessionRegistry(sessions))
                    .oidcLogout(logout ->
                            logout.clientRegistrationRepository(registrations).oidcSessionRegistry(sessions))
                    .logout(Customizer.withDefaults())
                    .oauth2ResourceServer(resource -> resource.opaqueToken(opaque -> opaque.introspector(token -> {
                        throw new AssertionError("Token introspection must not execute");
                    })))
                    .authorizeExchange(exchange -> exchange.anyExchange().authenticated());
            if (!csrfEnabled) {
                security.csrf(ServerHttpSecurity.CsrfSpec::disable);
            }
            ReactiveSecurityObservation observation = collect(new MockEnvironment(), security.build());
            assertThat(observation.chains()).singleElement().satisfies(chain -> {
                assertThat(chain.webFilterNames())
                        .contains("OidcSessionRegistryAuthenticationWebFilter", "LogoutWebFilter");
                assertThat(chain.authenticationObserved()).isTrue();
                assertThat(chain.authorizationFilterPresent()).isTrue();
                assertThat(chain.bearerTokenAuthentication()).isTrue();
            });
            SecurityReport report = scan(observation);
            assertThat(report.results()).extracting(SecurityRuleResultDto::id).contains("SEC-RXF-SESSION-001");
            assertThat(report.results().stream().anyMatch(result -> result.id().equals("SEC-RXF-CSRF-001")))
                    .isEqualTo(!csrfEnabled);
        }
    }

    @Test
    void collectorStillStartsAndScansWhenOAuthClassesAreFilteredOut() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.security.oauth2"))
                .withUserConfiguration(CollectorWithoutOAuth.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(SpringReactiveSecurityObservationCollector.class);
                    assertThatExceptionOfType(ClassNotFoundException.class)
                            .isThrownBy(
                                    () -> context.getClassLoader()
                                            .loadClass(
                                                    "org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter"));
                    assertThatExceptionOfType(ClassNotFoundException.class)
                            .isThrownBy(
                                    () -> context.getClassLoader()
                                            .loadClass(
                                                    "org.springframework.security.oauth2.client.web.server.authentication.OAuth2LoginAuthenticationWebFilter"));
                    ReactiveSecurityObservation observation = context.getBean(
                                    SpringReactiveSecurityObservationCollector.class)
                            .collect();
                    assertThat(observation.chains()).singleElement().satisfies(chain -> {
                        assertThat(chain.basicAuthentication()).isTrue();
                        assertThat(chain.bearerTokenAuthentication()).isFalse();
                    });
                });
    }

    @Test
    void lazyPrototypeAndFactoryBeansAreNeverCreatedAndBootUiIsExcluded() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        AtomicInteger creations = new AtomicInteger();
        RootBeanDefinition lazy = new RootBeanDefinition(SecurityWebFilterChain.class, () -> {
            creations.incrementAndGet();
            return chain();
        });
        lazy.setLazyInit(true);
        factory.registerBeanDefinition("lazy", lazy);
        RootBeanDefinition prototype = new RootBeanDefinition(SecurityWebFilterChain.class, () -> {
            creations.incrementAndGet();
            return chain();
        });
        prototype.setScope("prototype");
        factory.registerBeanDefinition("prototype", prototype);
        factory.registerBeanDefinition("factory", new RootBeanDefinition(ChainFactory.class));
        factory.registerSingleton("active", chain());
        factory.registerSingleton("bootUiReactiveSecurityWebFilterChain", chain());
        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        assertThat(creations).hasValue(0);
        assertThat(factory.containsSingleton("factory")).isFalse();
        assertThat(factory.containsSingleton("lazy")).isFalse();
        assertThat(observation.chains()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(observation.chains().stream().filter(c -> c.authorizationFilterPresent() != null))
                .hasSize(1);
    }

    @Test
    void cachedReactiveFactoryBeanProductsSupplyMethodFamiliesWithoutExecutingCallbacks() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("securedService", new RootBeanDefinition(MethodSecurityFactory.class));
        factory.registerSingleton("chain0", chain());
        Object product = factory.getBean("securedService");
        MethodSecurityFactory producer = (MethodSecurityFactory) factory.getBean("&securedService");
        assertThat(product).isInstanceOf(PreAuthorizedReactiveService.class);
        producer.callbacks.set(0);

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isTrue();
        assertThat(observation.usedMethodFamilies()).contains("pre-post");
        assertThat(report.results()).anyMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
        assertThat(producer.callbacks).hasValue(0);
    }

    @Test
    void uncachedApplicationFactoryBeanProductsKeepMethodFamiliesIncomplete() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        MethodSecurityFactory producer = new MethodSecurityFactory();
        factory.registerSingleton("securedService", producer);
        factory.registerSingleton("chain0", chain());

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isFalse();
        assertThat(report.results()).noneMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
        assertThat(report.evidence().limitations())
                .contains("SEC-RXF-METHOD-001: Method-security family metadata is incomplete.");
        assertThat(producer.callbacks).hasValue(0);
    }

    @Test
    void cachedReactiveAdvisorFactoryBeanProductsParticipateInActivationEvidence() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("chain0", chain());
        factory.registerSingleton("securedService", new PreAuthorizedReactiveService());
        factory.registerBeanDefinition("advisorFactory", new RootBeanDefinition(ReactiveAdvisorFactory.class));
        factory.getBean("advisorFactory");
        ReactiveAdvisorFactory producer = (ReactiveAdvisorFactory) factory.getBean("&advisorFactory");
        producer.callbacks.set(0);

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isTrue();
        assertThat(observation.enabledMethodFamilies()).contains("pre-post");
        assertThat(report.results()).noneMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
        assertThat(producer.callbacks).hasValue(0);
    }

    @Test
    void uncachedReactiveAdvisorProductsCannotProveActivation() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("chain0", chain());
        factory.registerSingleton("securedService", new PreAuthorizedReactiveService());
        ReactiveAdvisorFactory producer = new ReactiveAdvisorFactory();
        factory.registerSingleton("advisorFactory", producer);

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isFalse();
        assertThat(observation.enabledMethodFamilies()).isEmpty();
        assertThat(report.results()).noneMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
        assertThat(producer.callbacks).hasValue(0);
    }

    @Test
    void reactiveAdvisorInventoryOverflowKeepsMethodMetadataIncomplete() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("chain0", chain());
        factory.registerSingleton("securedService", new PreAuthorizedReactiveService());
        for (int index = 0; index <= 256; index++) {
            factory.registerSingleton(
                    "advisor" + index,
                    org.springframework.security.authorization.method
                            .AuthorizationManagerBeforeReactiveMethodInterceptor.preAuthorize());
        }

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isFalse();
        assertThat(report.results()).noneMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
        assertThat(report.evidence().limitations())
                .contains("SEC-RXF-METHOD-001: Method-security family metadata is incomplete.");
    }

    @Test
    void unresolvedOrdinaryReactiveBeanDefinitionsKeepMethodMetadataIncomplete() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("chain0", chain());
        GenericBeanDefinition unresolved = new GenericBeanDefinition();
        unresolved.setParentName("missingParent");
        factory.registerBeanDefinition("unresolvedService", unresolved);

        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        SecurityReport report = scan(observation);

        assertThat(observation.methodFamiliesKnown()).isFalse();
        assertThat(report.results()).noneMatch(result -> result.id().equals("SEC-RXF-METHOD-001"));
    }

    @Test
    void inheritedReactiveBeanFactoryKeepsMethodMetadataIncomplete() {
        DefaultListableBeanFactory parent = new DefaultListableBeanFactory();
        parent.registerSingleton("chain0", chain());
        DefaultListableBeanFactory child = new DefaultListableBeanFactory(parent);

        ReactiveSecurityObservation observation =
                collector(child, new MockEnvironment()).collect();

        assertThat(observation.methodFamiliesKnown()).isFalse();
    }

    @Test
    void initializedFactoryBeanProductTypeCallbacksNeverExecuteForEitherInventory() {
        AtomicInteger callbacks = new AtomicInteger();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("initializedChainFactory", new FactoryBean<SecurityWebFilterChain>() {
            @Override
            public SecurityWebFilterChain getObject() {
                callbacks.incrementAndGet();
                return chain();
            }

            @Override
            public Class<?> getObjectType() {
                callbacks.incrementAndGet();
                return SecurityWebFilterChain.class;
            }
        });
        factory.registerSingleton("initializedWebFilterFactory", new FactoryBean<WebFilter>() {
            @Override
            public WebFilter getObject() {
                callbacks.incrementAndGet();
                return new CorsWebFilter(exchange -> null);
            }

            @Override
            public Class<?> getObjectType() {
                callbacks.incrementAndGet();
                return WebFilter.class;
            }
        });
        factory.registerSingleton("active", chain());
        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        assertThat(callbacks).hasValue(0);
        assertThat(observation.chains()).hasSize(2);
        assertThat(observation.corsObservationComplete()).isFalse();
        assertThat(scan(observation).scan().status()).isEqualTo("PARTIAL");
    }

    @Test
    void customChainsPublishersAndMatchersAreNeverInvokedOrDescribedUsingToString() {
        AtomicInteger calls = new AtomicInteger();
        SecurityWebFilterChain custom = new SecurityWebFilterChain() {
            @Override
            public Mono<Boolean> matches(ServerWebExchange exchange) {
                calls.incrementAndGet();
                return Mono.just(true);
            }

            @Override
            public Flux<WebFilter> getWebFilters() {
                calls.incrementAndGet();
                throw new IllegalStateException("secret failure");
            }
        };
        ServerWebExchangeMatcher matcher = new ServerWebExchangeMatcher() {
            @Override
            public Mono<MatchResult> matches(ServerWebExchange exchange) {
                calls.incrementAndGet();
                return MatchResult.match();
            }

            @Override
            public String toString() {
                throw new AssertionError("secret captured matcher");
            }
        };
        ReactiveSecurityObservation observation =
                collect(new MockEnvironment(), custom, new MatcherSecurityWebFilterChain(matcher, contextFilters()));
        assertThat(calls).hasValue(0);
        assertThat(observation.chains().get(0).authorizationFilterPresent()).isNull();
        assertThat(observation.chains().get(1).unconditionalMatcher()).isNull();
        assertThat(observation.toString()).doesNotContain("secret failure", "secret captured");
    }

    @Test
    void orderingUsesStructureNotMethodConstrainedOrCompositeDescriptions() {
        for (ServerWebExchangeMatcher matcher : List.of(
                new PathPatternParserServerWebExchangeMatcher("/**", HttpMethod.GET),
                new OrServerWebExchangeMatcher(ServerWebExchangeMatchers.anyExchange()),
                new AndServerWebExchangeMatcher(ServerWebExchangeMatchers.anyExchange()),
                new NegatedServerWebExchangeMatcher(ServerWebExchangeMatchers.anyExchange()))) {
            ReactiveSecurityObservation observation = collect(
                    new MockEnvironment(), new MatcherSecurityWebFilterChain(matcher, contextFilters()), chain());
            assertThat(scan(observation).results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-AUTHZ-004");
        }
        ReactiveSecurityObservation catchAll = collect(
                new MockEnvironment(),
                chain(),
                new MatcherSecurityWebFilterChain(
                        new PathPatternParserServerWebExchangeMatcher("/api/**"), contextFilters()));
        assertThat(scan(catchAll).results())
                .filteredOn(r -> r.id().equals("SEC-RXF-AUTHZ-004"))
                .singleElement()
                .extracting(SecurityRuleResultDto::severity)
                .isEqualTo("INFO");
        ReactiveSecurityObservation correct = collect(
                new MockEnvironment(),
                new MatcherSecurityWebFilterChain(
                        new PathPatternParserServerWebExchangeMatcher("/api/**"), contextFilters()),
                chain());
        assertThat(scan(correct).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-AUTHZ-004");
    }

    @Test
    void nativeBeanMethodOrderOverridesDefinitionRegistrationOrder() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(OrderedChains.class)) {
            ReactiveSecurityObservation observation = collector(
                            context.getDefaultListableBeanFactory(), new MockEnvironment())
                    .collect();
            assertThat(observation.chains()).hasSize(2);
            assertThat(observation.chains().get(0).matcher()).contains("/api/**");
            assertThat(observation.chains().get(1).unconditionalMatcher()).isTrue();
            assertThat(scan(observation).results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-AUTHZ-004");
        }
    }

    @Test
    void customAuthorizationSubclassIsUnknownRatherThanMissingAndManagerNeverRuns() {
        WebFilter custom = new org.springframework.security.web.server.authorization.AuthorizationWebFilter(
                (authentication, context) -> {
                    throw new AssertionError("Authorization manager must not execute");
                }) {};
        ReactiveSecurityObservation observation = collect(new MockEnvironment(), chain(custom));
        assertThat(observation.chains().get(0).authorizationFilterPresent()).isNull();
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-AUTHZ-001");
    }

    @Test
    void installedInlineCorsIsObservedButUnusedSourceBeansAreNot() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("*"));
        configuration.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource attached = new UrlBasedCorsConfigurationSource();
        attached.registerCorsConfiguration("/**", configuration);
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("active", chain(new CorsWebFilter(attached)));
        factory.registerSingleton("unused", new UrlBasedCorsConfigurationSource());
        ReactiveSecurityObservation observation =
                collector(factory, new MockEnvironment()).collect();
        assertThat(observation.corsConfigs()).singleElement().satisfies(cors -> {
            assertThat(cors.allowedOriginPatterns()).containsExactly("*");
            assertThat(cors.allowCredentials()).isTrue();
        });
        factory.destroySingleton("active");
        assertThat(collector(factory, new MockEnvironment()).collect().corsSourcePresent())
                .isFalse();
    }

    @Test
    void opaqueCorsCallbacksAreNeverInvokedAndKnownViolationSurvives() {
        CorsWebFilter opaque = new CorsWebFilter(exchange -> {
            throw new AssertionError("CORS source must never execute");
        });
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of("*"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        ReactiveSecurityObservation observation =
                collect(new MockEnvironment(), chain(opaque, new CorsWebFilter(source)));
        assertThat(observation.corsObservationComplete()).isFalse();
        assertThat(scan(observation).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CORS-001");
        assertThat(scan(observation).analysisErrors()).isEmpty();
    }

    @Test
    void enforcingAndReportOnlyPoliciesAreRetainedInEitherOrder() {
        ContentSecurityPolicyServerHttpHeadersWriter enforcing =
                csp("default-src 'self'; frame-ancestors 'none'", false);
        ContentSecurityPolicyServerHttpHeadersWriter reporting = csp("default-src 'none'", true);
        for (List<ServerHttpHeadersWriter> writers : List.of(
                List.<ServerHttpHeadersWriter>of(enforcing, reporting),
                List.<ServerHttpHeadersWriter>of(reporting, enforcing))) {
            ReactiveSecurityObservation observation = collect(
                    new MockEnvironment(),
                    chain(new HttpHeaderWriterWebFilter(new CompositeServerHttpHeadersWriter(writers))));
            WebFilterChainObservation observed = observation.chains().get(0);
            assertThat(observed.cspPolicies()).hasSize(2);
            assertThat(observed.cspReportOnly()).isNull();
            assertThat(observed.headerWritersObserved()).isTrue();
            assertThat(scan(observation).results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-HEAD-002", "SEC-RXF-HEAD-004");
        }
    }

    @Test
    void multipleEnforcingAndCustomWritersRemainUnknownWithoutExecution() {
        ServerHttpHeadersWriter custom = exchange -> {
            throw new AssertionError("Header callback must never execute");
        };
        for (List<ServerHttpHeadersWriter> writers : List.of(
                List.<ServerHttpHeadersWriter>of(csp("frame-ancestors 'none'", false), csp("frame-ancestors *", false)),
                List.<ServerHttpHeadersWriter>of(custom))) {
            ReactiveSecurityObservation observation = collect(
                    new MockEnvironment(),
                    chain(new HttpHeaderWriterWebFilter(new CompositeServerHttpHeadersWriter(writers))));
            assertThat(observation.chains().get(0).headerWritersObserved()).isFalse();
            assertThat(scan(observation).results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-HEAD-002", "SEC-RXF-HEAD-003", "SEC-RXF-HEAD-004");
            assertThat(scan(observation).scan().status()).isEqualTo("PARTIAL");
        }
    }

    @Test
    void literalStaticNonceTemplateIsWeakEvenWhenANonceFilterExists() {
        var nonceFilter =
                new org.springframework.security.web.server.header.ContentSecurityPolicyNonceGeneratingWebFilter();
        HttpHeaderWriterWebFilter staticHeaders = new HttpHeaderWriterWebFilter(StaticServerHttpHeadersWriter.builder()
                .header("Content-Security-Policy", "script-src 'unsafe-inline' 'nonce-{nonce}'")
                .build());
        SecurityReport report = scan(collect(new MockEnvironment(), chain(nonceFilter, staticHeaders)));

        assertThat(report.results()).extracting(SecurityRuleResultDto::id).contains("SEC-RXF-HEAD-007");
    }

    @Test
    void nativeLiteralNonceTemplateIsWeakWithoutANonceFilter() {
        ContentSecurityPolicyServerHttpHeadersWriter writer = csp("script-src 'unsafe-inline' 'nonce-{nonce}'", false);
        SecurityReport report = scan(collect(new MockEnvironment(), chain(new HttpHeaderWriterWebFilter(writer))));

        assertThat(report.results()).extracting(SecurityRuleResultDto::id).contains("SEC-RXF-HEAD-007");
    }

    @Test
    void staticSingleHeaderEquivalentsAreCaseInsensitiveButMultiHeaderScopeIsUnknown() {
        HttpHeaderWriterWebFilter headers = new HttpHeaderWriterWebFilter(new CompositeServerHttpHeadersWriter(List.of(
                StaticServerHttpHeadersWriter.builder()
                        .header("x-FrAmE-oPtIoNs", "DENY")
                        .build(),
                StaticServerHttpHeadersWriter.builder()
                        .header("x-content-type-options", "nosniff")
                        .build(),
                StaticServerHttpHeadersWriter.builder()
                        .header("content-security-policy", "default-src 'self'")
                        .build())));
        ReactiveSecurityObservation known = collect(new MockEnvironment(), chain(headers));
        assertThat(known.chains().get(0).headerWritersObserved()).isTrue();
        assertThat(scan(known).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-HEAD-002", "SEC-RXF-HEAD-003", "SEC-RXF-HEAD-004");
        HttpHeaderWriterWebFilter conditional = new HttpHeaderWriterWebFilter(StaticServerHttpHeadersWriter.builder()
                .header("x-frame-options", "DENY")
                .header("x-other", "value")
                .build());
        assertThat(collect(new MockEnvironment(), chain(conditional))
                        .chains()
                        .get(0)
                        .headerWritersObserved())
                .isFalse();
    }

    @Test
    void filterAndWriterInventoriesAreBoundedAndDoNotProveAbsence() {
        List<WebFilter> filters = IntStream.range(0, 300)
                .mapToObj(i -> (WebFilter) (exchange, chain) -> {
                    throw new AssertionError("Filter must not execute");
                })
                .toList();
        ReactiveSecurityObservation truncated = collect(
                new MockEnvironment(),
                new MatcherSecurityWebFilterChain(ServerWebExchangeMatchers.anyExchange(), filters));
        assertThat(truncated.chains().get(0).webFilterNames()).hasSize(256);
        assertThat(truncated.chains().get(0).authorizationFilterPresent()).isNull();
        List<ServerHttpHeadersWriter> writers = IntStream.range(0, 300)
                .mapToObj(i -> (ServerHttpHeadersWriter) csp("default-src 'self'", false))
                .toList();
        assertThat(collect(
                                new MockEnvironment(),
                                chain(new HttpHeaderWriterWebFilter(new CompositeServerHttpHeadersWriter(writers))))
                        .chains()
                        .get(0)
                        .headerWritersObserved())
                .isFalse();
    }

    @Test
    void realHstsZeroAndShortRolloutAreReadWithoutInvokingWriter() {
        for (long maxAge : List.of(0L, 60L, 31536000L)) {
            StrictTransportSecurityServerHttpHeadersWriter writer =
                    new StrictTransportSecurityServerHttpHeadersWriter();
            writer.setMaxAge(Duration.ofSeconds(maxAge));
            ReactiveSecurityObservation observation =
                    collect(new MockEnvironment(), chain(new HttpHeaderWriterWebFilter(writer)));
            assertThat(observation.chains().get(0).hstsMaxAgeSeconds()).isEqualTo(maxAge);
            assertThat(observation.chains().get(0).hstsIncludeSubdomains()).isTrue();
            assertThat(scan(observation).results().stream().anyMatch(r -> r.id().equals("SEC-RXF-HEAD-006")))
                    .isEqualTo(maxAge < 31536000L);
        }
    }

    @Test
    void tlsExplicitFalseWinsAndRedirectInAnotherChainDoesNotProveGlobalTls() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.ssl.enabled", "false")
                .withProperty("server.ssl.key-store", "classpath:unused.p12")
                .withProperty("server.forward-headers-strategy", "framework");
        environment.setActiveProfiles("prod");
        SecurityWebFilterChain redirected =
                http().redirectToHttps(Customizer.withDefaults()).build();
        ReactiveSecurityObservation observation = collect(environment, redirected, chain());
        assertThat(observation.environment().globalTlsConfigured()).isFalse();
        assertThat(scan(observation).results())
                .filteredOn(r -> r.id().equals("SEC-RXF-CONFIG-002"))
                .singleElement()
                .satisfies(r -> assertThat(r.sampleViolations()).hasSize(1));
        environment.setProperty("server.ssl.enabled", "true");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-CONFIG-002");
    }

    @Test
    void unknownTlsIsNotAbsenceButUnrelatedUnknownEvidenceDoesNotHideKnownTlsAbsence() {
        MockEnvironment unresolved = new MockEnvironment().withProperty("server.ssl.enabled", "${TLS_ENABLED:true}");
        unresolved.setActiveProfiles("prod");
        ReactiveSecurityObservation unknown = collect(unresolved, chain());
        assertThat(unknown.environment().globalTlsObserved()).isFalse();
        assertThat(scan(unknown).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-AUTHZ-001")
                .doesNotContain("SEC-RXF-CONFIG-002");
        assertThat(scan(unknown).scan().status()).isEqualTo("PARTIAL");
        unresolved.setProperty("server.ssl.enabled", "false");
        unresolved.getPropertySources().addLast(new PropertySource<>("opaqueCredentials") {
            @Override
            public Object getProperty(String name) {
                throw new AssertionError("Unrelated configuration provider must not execute");
            }
        });
        ReactiveSecurityObservation known = collect(unresolved, chain());
        assertThat(known.environment().globalTlsObserved()).isTrue();
        assertThat(scan(known).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CONFIG-002", "SEC-RXF-AUTHZ-001");
    }

    @Test
    void invalidTlsIsAnErrorNotSkippedAndDoesNotDiscardOtherEvidence() {
        ReactiveSecurityObservation observation =
                collect(new MockEnvironment().withProperty("server.ssl.enabled", "invalid"), chain());
        SecurityReport report = scan(observation);
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.analysisErrors())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CONFIG-002");
        assertThat(report.results()).extracting(SecurityRuleResultDto::id).contains("SEC-RXF-AUTHZ-001");
        assertThat(report.analysisErrors())
                .allSatisfy(result -> assertThat(result.status()).isEqualTo("ERROR"));
    }

    @Test
    void localCredentialProvenanceAndClassificationExcludeMetadataExternalSourcesAndShadows() {
        MockEnvironment environment = new MockEnvironment();
        environment
                .getPropertySources()
                .addLast(new OriginTrackedMapPropertySource(
                        "Config resource 'class path resource [application.yml]' via location 'optional:classpath:/'",
                        Map.of(
                                "service.password",
                                OriginTrackedValue.of("never-leak"),
                                "service.token-uri",
                                "https://issuer",
                                "service.token.enabled",
                                "true",
                                "service.client-secret",
                                "${EXTERNAL_SECRET}",
                                "service.token.timeout",
                                "60",
                                "shadow.password",
                                "old-secret")));
        environment
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "systemEnvironment",
                        Map.of("external.password", "external-secret", "shadow.password", "external-override")));
        ReactiveSecurityObservation observation = collect(environment, chain());
        assertThat(observation.environment().suspectedHardcodedSecretKeys()).containsExactly("service.password");
        assertThat(observation.toString()).doesNotContain("never-leak", "old-secret", "external-secret");
    }

    @Test
    void arbitrarySecretSourcesAreNotEnumeratedOrRead() {
        AtomicInteger calls = new AtomicInteger();
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new PropertySource<>("externalSecretProvider") {
            @Override
            public Object getProperty(String name) {
                calls.incrementAndGet();
                return null;
            }
        });
        // The collector's safe configuration reads must not execute this provider either.
        ReactiveSecurityObservation observation = collect(environment, chain());
        assertThat(observation.environment().suspectedHardcodedSecretKeys()).isEmpty();
        assertThat(observation.errors()).anyMatch(message -> message.contains("provenance"));
        assertThat(calls).hasValue(0);
    }

    @Test
    void explicitSecurityLoggerChildrenAreNotHiddenByParentInfo() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("logging.level.org.springframework.security", "INFO")
                .withProperty("logging.level.org.springframework.security.web", "TRACE");
        environment.setActiveProfiles("prod");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CONFIG-004");
        environment.setProperty("logging.level.org.springframework.security", "TRACE");
        environment.setProperty("logging.level.org.springframework.security.web", "INFO");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-CONFIG-004");
        environment.setActiveProfiles("local");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-CONFIG-004");
    }

    @Test
    void staticKeyAndPlainHttpDeclarationsAreValueFreeAndRespectRemotePrecedence() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty(
                        "spring.security.oauth2.resourceserver.jwt.public-key-location", "classpath:private-label.pub");
        environment.setActiveProfiles("prod");
        SecurityReport staticReport = scan(collect(environment, chain()));
        assertThat(staticReport.results())
                .filteredOn(r -> r.id().equals("SEC-RXF-OAUTH2-002"))
                .singleElement()
                .extracting(SecurityRuleResultDto::severity)
                .isEqualTo("INFO");
        environment.setProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri", "  http://private-issuer  ");
        environment.setProperty(
                "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri", "http://private-introspection");
        SecurityReport urls = scan(collect(environment, chain()));
        assertThat(urls.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-OAUTH2-003", "SEC-RXF-OAUTH2-004")
                .doesNotContain("SEC-RXF-OAUTH2-002");
        assertThat(urls.toString()).doesNotContain("private-label", "private-issuer", "private-introspection");
    }

    @Test
    void actuatorExcludesAccessDefaultsCapsAndPortModesAreEffective() {
        MockEnvironment environment =
                new MockEnvironment().withProperty("management.endpoints.web.exposure.include", "*");
        ReactiveSecurityObservation defaults = collect(environment, chain());
        assertThat(defaults.environment().effectiveActuatorEndpoints()).doesNotContain("heapdump", "shutdown");
        environment.setProperty("management.endpoint.heapdump.access", "unrestricted");
        environment.setProperty("management.endpoint.shutdown.access", "unrestricted");
        assertThat(collect(environment, chain()).environment().effectiveActuatorEndpoints())
                .contains("heapdump", "shutdown");
        environment.setProperty("management.endpoints.access.max-permitted", "read-only");
        assertThat(collect(environment, chain()).environment().effectiveActuatorEndpoints())
                .doesNotContain("shutdown");
        environment.setProperty("management.endpoints.web.exposure.exclude", "*");
        assertThat(collect(environment, chain()).environment().effectiveActuatorEndpoints())
                .isEmpty();
        environment.setProperty("management.endpoints.web.exposure.exclude", "");
        environment.setProperty("management.server.port", "-1");
        assertThat(collect(environment, chain()).environment().effectiveActuatorEndpoints())
                .isEmpty();
        environment.setProperty("management.server.port", "8080");
        assertThat(collect(environment, chain()).environment().managementServerPortConfigured())
                .isFalse();
        environment.setProperty("management.server.port", "9090");
        assertThat(collect(environment, chain()).environment().managementServerPortConfigured())
                .isTrue();
    }

    @Test
    void actuatorIndexedListsAndHostShowValuesRespectExposure() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("management.endpoints.web.exposure.include[0]", "env")
                .withProperty("management.endpoints.web.exposure.include[1]", "configprops")
                .withProperty("management.endpoint.env.show-values", "always");
        assertThat(collect(environment, chain()).environment().effectiveActuatorEndpoints())
                .contains("env", "configprops");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-ACT-005");
        environment.setProperty("management.endpoints.access.max-permitted", "none");
        assertThat(scan(collect(environment, chain())).results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain(
                        "SEC-RXF-ACT-001", "SEC-RXF-ACT-002", "SEC-RXF-ACT-003", "SEC-RXF-ACT-004", "SEC-RXF-ACT-005");
    }

    @Test
    void invalidActuatorIdentifierIsAnErrorRegardlessOfHelperMessageWording() {
        ReactiveSecurityObservation observation = collect(
                new MockEnvironment().withProperty("management.endpoints.web.exposure.include", "health,bad/endpoint"),
                chain());
        assertThat(scan(observation).analysisErrors())
                .extracting(SecurityRuleResultDto::id)
                .contains(
                        "SEC-RXF-ACT-001", "SEC-RXF-ACT-002", "SEC-RXF-ACT-003", "SEC-RXF-ACT-004", "SEC-RXF-ACT-005");
        assertThat(scan(observation).analysisErrors()).allSatisfy(error -> {
            assertThat(error.status()).isEqualTo("ERROR");
            assertThat(error.toString()).doesNotContain("bad/endpoint");
        });
    }

    @Test
    @SuppressWarnings("deprecation")
    void collectsReactivePasswordEncodersMethodSecurityAndJwtAudienceSignals() {
        var userDetails = new org.springframework.security.core.userdetails.MapReactiveUserDetailsService(
                org.springframework.security.core.userdetails.User.withUsername("user")
                        .password("{noop}secret")
                        .roles("USER")
                        .build());

        var noOpManager =
                new org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager(
                        userDetails);
        noOpManager.setPasswordEncoder(org.springframework.security.crypto.password.NoOpPasswordEncoder.getInstance());
        SecurityWebFilterChain noOpChain = ServerHttpSecurity.http()
                .authenticationManager(noOpManager)
                .httpBasic(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        assertThat(scan(collect(new MockEnvironment(), noOpChain)).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-AUTH-001")
                .doesNotContain("SEC-RXF-AUTH-002", "SEC-RXF-AUTH-003");

        var weakBcryptManager =
                new org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager(
                        userDetails);
        weakBcryptManager.setPasswordEncoder(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4));
        SecurityWebFilterChain weakBcryptChain = ServerHttpSecurity.http()
                .authenticationManager(weakBcryptManager)
                .httpBasic(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        assertThat(scan(collect(new MockEnvironment(), weakBcryptChain)).results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-AUTH-003")
                .doesNotContain("SEC-RXF-AUTH-001", "SEC-RXF-AUTH-002");

        SecurityWebFilterChain jwtChain = ServerHttpSecurity.http()
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.jwkSetUri("https://idp.example/jwks")))
                .headers(headers ->
                        headers.contentSecurityPolicy(csp -> csp.policyDirectives("script-src 'unsafe-inline'")))
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("jwtChain", jwtChain);
        factory.registerSingleton("securedService", new PreAuthorizedReactiveService());
        MockEnvironment envWithoutAudience = new MockEnvironment();
        SecurityReport flagged = scan(collector(factory, envWithoutAudience).collect());
        assertThat(flagged.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-HEAD-007", "SEC-RXF-METHOD-001", "SEC-RXF-OAUTH2-006");

        factory.registerBeanDefinition(
                "methodSecurity",
                new RootBeanDefinition(
                        "org.springframework.security.config.annotation.method.configuration.ReactiveMethodSecurityConfiguration"));
        MockEnvironment envWithAudience = new MockEnvironment()
                .withProperty("spring.security.oauth2.resourceserver.jwt.audiences", "api://orders");
        SecurityReport resolved = scan(collector(factory, envWithAudience).collect());
        assertThat(resolved.results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-HEAD-007")
                .doesNotContain("SEC-RXF-METHOD-001", "SEC-RXF-OAUTH2-006");

        // Unwired NoOp authentication manager and unrelated JWT decoder beans must not produce false findings.
        DefaultListableBeanFactory unwiredFactory = new DefaultListableBeanFactory();
        unwiredFactory.registerSingleton("chain0", chain());
        unwiredFactory.registerSingleton("unusedNoOpManager", noOpManager);
        SecurityReport unwiredReport =
                scan(collector(unwiredFactory, new MockEnvironment()).collect());
        assertThat(unwiredReport.results())
                .extracting(SecurityRuleResultDto::id)
                .doesNotContain("SEC-RXF-AUTH-001", "SEC-RXF-OAUTH2-006");

        // Custom ReactiveAuthenticationManager on Basic chain marks password encoder observation incomplete (PARTIAL).
        SecurityWebFilterChain customManagerBasicChain = http().httpBasic(Customizer.withDefaults())
                .authorizeExchange(exchange -> exchange.anyExchange().authenticated())
                .build();
        ReactiveSecurityObservation customManagerObs = collect(new MockEnvironment(), customManagerBasicChain);
        assertThat(customManagerObs.passwordEncodersObserved()).isFalse();
        assertThat(scan(customManagerObs).scan().status()).isEqualTo("PARTIAL");

        // Imperative @EnableMethodSecurity configuration does not satisfy reactive SEC-RXF-METHOD-001.
        DefaultListableBeanFactory imperativeMethodFactory = new DefaultListableBeanFactory();
        imperativeMethodFactory.registerSingleton("chain0", chain());
        imperativeMethodFactory.registerSingleton("securedService", new PreAuthorizedReactiveService());
        imperativeMethodFactory.registerBeanDefinition(
                "imperativeMethodSecurity",
                new RootBeanDefinition(
                        "org.springframework.security.config.annotation.method.configuration.PrePostMethodSecurityConfiguration"));
        assertThat(scan(collector(imperativeMethodFactory, new MockEnvironment())
                                .collect())
                        .results())
                .extracting(SecurityRuleResultDto::id)
                .contains("SEC-RXF-METHOD-001");

        // Real @EnableReactiveMethodSecurity context activates pre-post reactive method security.
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(EnabledReactiveMethodSecurityConfig.class)) {
            ReactiveSecurityObservation enabledMethodObs = collector(
                            context.getDefaultListableBeanFactory(), new MockEnvironment())
                    .collect();
            assertThat(enabledMethodObs.enabledMethodFamilies()).contains("pre-post");
            assertThat(enabledMethodObs.usedMethodFamilies()).contains("pre-post");
            assertThat(scan(enabledMethodObs).results())
                    .extracting(SecurityRuleResultDto::id)
                    .doesNotContain("SEC-RXF-METHOD-001");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity
    static class EnabledReactiveMethodSecurityConfig {
        @Bean
        SecurityWebFilterChain chainBean() {
            return chain();
        }

        @Bean
        PreAuthorizedReactiveService securedService() {
            return new PreAuthorizedReactiveService();
        }
    }

    static class PreAuthorizedReactiveService {
        @org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
        Mono<String> adminOnly() {
            return Mono.just("ok");
        }
    }

    @Test
    void actuatorInventoryLimitIsIncompleteRatherThanAnalysisError() {
        String includes = IntStream.range(0, 300)
                .mapToObj(index -> "endpoint" + index)
                .collect(java.util.stream.Collectors.joining(","));
        ReactiveSecurityObservation observation = collect(
                new MockEnvironment().withProperty("management.endpoints.web.exposure.include", includes), chain());
        SecurityReport report = scan(observation);
        assertThat(observation.environment().actuatorObservationComplete()).isFalse();
        assertThat(report.scan().status()).isEqualTo("PARTIAL");
        assertThat(report.analysisErrors()).isEmpty();
    }

    private static ContentSecurityPolicyServerHttpHeadersWriter csp(String policy, boolean reportOnly) {
        ContentSecurityPolicyServerHttpHeadersWriter writer = new ContentSecurityPolicyServerHttpHeadersWriter();
        writer.setPolicyDirectives(policy);
        writer.setReportOnly(reportOnly);
        return writer;
    }

    @Configuration(proxyBeanMethods = false)
    static class CollectorWithoutOAuth {
        @Bean
        SecurityWebFilterChain basicChain() {
            return http().httpBasic(Customizer.withDefaults()).build();
        }

        @Bean
        SpringReactiveSecurityObservationCollector observationCollector(
                ObjectProvider<SecurityWebFilterChain> chains,
                ObjectProvider<ListableBeanFactory> factories,
                Environment environment) {
            return new SpringReactiveSecurityObservationCollector(chains, factories, environment);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OrderedChains {
        @Bean
        @Order(2)
        SecurityWebFilterChain fallback() {
            return chain();
        }

        @Bean
        @Order(1)
        SecurityWebFilterChain scoped() {
            return new MatcherSecurityWebFilterChain(
                    new PathPatternParserServerWebExchangeMatcher("/api/**"), contextFilters());
        }
    }

    public static final class ChainFactory implements FactoryBean<SecurityWebFilterChain> {
        public ChainFactory() {
            throw new AssertionError("FactoryBean must not initialize");
        }

        @Override
        public SecurityWebFilterChain getObject() {
            throw new AssertionError("FactoryBean must not execute");
        }

        @Override
        public Class<?> getObjectType() {
            return SecurityWebFilterChain.class;
        }
    }

    public static final class MethodSecurityFactory implements FactoryBean<PreAuthorizedReactiveService> {
        final AtomicInteger callbacks = new AtomicInteger();

        @Override
        public PreAuthorizedReactiveService getObject() {
            callbacks.incrementAndGet();
            return new PreAuthorizedReactiveService();
        }

        @Override
        public Class<PreAuthorizedReactiveService> getObjectType() {
            callbacks.incrementAndGet();
            return PreAuthorizedReactiveService.class;
        }
    }

    public static final class ReactiveAdvisorFactory
            implements FactoryBean<
                    org.springframework.security.authorization.method
                            .AuthorizationManagerBeforeReactiveMethodInterceptor> {
        final AtomicInteger callbacks = new AtomicInteger();

        @Override
        public org.springframework.security.authorization.method.AuthorizationManagerBeforeReactiveMethodInterceptor
                getObject() {
            callbacks.incrementAndGet();
            return org.springframework.security.authorization.method.AuthorizationManagerBeforeReactiveMethodInterceptor
                    .preAuthorize();
        }

        @Override
        public Class<
                        org.springframework.security.authorization.method
                                .AuthorizationManagerBeforeReactiveMethodInterceptor>
                getObjectType() {
            callbacks.incrementAndGet();
            return org.springframework.security.authorization.method.AuthorizationManagerBeforeReactiveMethodInterceptor
                    .class;
        }
    }

    private static final class ServerBearerTokenAuthenticationConverter implements ServerAuthenticationConverter {
        @Override
        public Mono<org.springframework.security.core.Authentication> convert(ServerWebExchange exchange) {
            throw new AssertionError("Custom converter must not execute");
        }
    }

    private static final class ServerFormLoginAuthenticationConverter implements ServerAuthenticationConverter {
        @Override
        public Mono<org.springframework.security.core.Authentication> convert(ServerWebExchange exchange) {
            throw new AssertionError("Custom converter must not execute");
        }
    }
}
