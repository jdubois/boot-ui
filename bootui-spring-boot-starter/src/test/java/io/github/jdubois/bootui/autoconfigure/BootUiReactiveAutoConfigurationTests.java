package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.github.jdubois.bootui.autoconfigure.architecture.ArchitectureController;
import io.github.jdubois.bootui.autoconfigure.crac.CracController;
import io.github.jdubois.bootui.autoconfigure.graalvm.GraalVmController;
import io.github.jdubois.bootui.autoconfigure.memory.MemoryController;
import io.github.jdubois.bootui.autoconfigure.pentesting.PentestingController;
import io.github.jdubois.bootui.autoconfigure.reactive.BootUiHttpExchangesWebFilter;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiExceptionHandler;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiHandlerAdapter;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiIndexController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiStaticResourceConfigurer;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveClaudeCodeController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveCopilotController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveExceptionsController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveLocalhostOnlyFilter;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveLogTailController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactivePanelAccessFilter;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveSecurityLogsController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveSqlTraceController;
import io.github.jdubois.bootui.autoconfigure.restapi.RestApiController;
import io.github.jdubois.bootui.autoconfigure.spring.SpringController;
import io.github.jdubois.bootui.autoconfigure.web.AiController;
import io.github.jdubois.bootui.autoconfigure.web.BeansController;
import io.github.jdubois.bootui.autoconfigure.web.BootUiHttpExchangeRepository;
import io.github.jdubois.bootui.autoconfigure.web.ClaudeCodeSessionStore;
import io.github.jdubois.bootui.autoconfigure.web.ConfigController;
import io.github.jdubois.bootui.autoconfigure.web.CopilotSessionStore;
import io.github.jdubois.bootui.autoconfigure.web.DevToolsController;
import io.github.jdubois.bootui.autoconfigure.web.DismissedFindingsController;
import io.github.jdubois.bootui.autoconfigure.web.DismissedRulesController;
import io.github.jdubois.bootui.autoconfigure.web.HealthController;
import io.github.jdubois.bootui.autoconfigure.web.HttpExchangesController;
import io.github.jdubois.bootui.autoconfigure.web.OtlpReceiverController;
import io.github.jdubois.bootui.autoconfigure.web.OverviewController;
import io.github.jdubois.bootui.autoconfigure.web.PanelsController;
import io.github.jdubois.bootui.autoconfigure.web.TracesController;
import io.github.jdubois.bootui.core.dto.CaptureRetentionDto;
import io.github.jdubois.bootui.core.dto.PanelsReport;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.exceptions.ExceptionStore;
import io.github.jdubois.bootui.engine.jms.JmsActivityRecorder;
import io.github.jdubois.bootui.engine.kafka.KafkaActivityRecorder;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolSchema;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.restclienttrace.RestClientTraceRecorder;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.web.exchanges.HttpExchangeRepository;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.http.codec.autoconfigure.CodecsAutoConfiguration;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.webclient.WebClientCustomizer;
import org.springframework.boot.webflux.actuate.web.exchanges.HttpExchangesWebFilter;
import org.springframework.boot.webflux.autoconfigure.HttpHandlerAutoConfiguration;
import org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.test.StepVerifier;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

/**
 * Tests for {@link BootUiReactiveAutoConfiguration}: proves the reactive (WebFlux) BootUI entry point
 * activates under the exact same {@link BootUiActivationCondition} rules as the servlet
 * {@link BootUiAutoConfiguration} (the activation condition itself is framework-neutral and already
 * exhaustively tested by {@code BootUiAutoConfigurationTests}, so this suite focuses on the
 * reactive-specific wiring: the {@code @ConditionalOnWebApplication(REACTIVE)} gate, the safety filter
 * beans, and the static shell/assets serving over WebFlux).
 */
class BootUiReactiveAutoConfigurationTests {

    private static final Map<String, List<String>> BOUNDED_ACTIONS_BY_PANEL = Map.of(
            BootUiPanels.SQL_TRACE,
            List.of("clear_sql_traces", "pause_sql_trace_recording", "resume_sql_trace_recording"),
            BootUiPanels.TRANSACTIONS,
            List.of("clear_transactions", "pause_transaction_recording", "resume_transaction_recording"),
            BootUiPanels.TRACES,
            List.of("clear_traces"),
            BootUiPanels.REST_CLIENT_TRACE,
            List.of("clear_rest_client_traces", "pause_rest_client_recording", "resume_rest_client_recording"),
            BootUiPanels.EXCEPTIONS,
            List.of("clear_exceptions"),
            BootUiPanels.HEAP_DUMP,
            List.of("analyze_heap_dump"),
            BootUiPanels.DEVTOOLS,
            List.of("trigger_devtools_livereload"));

    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class));

    @Test
    void doesNotActivateInAutoModeWithoutEnablingProfile() {
        runner.run(context -> assertThat(context)
                .doesNotHaveBean(BootUiReactiveAutoConfiguration.class)
                .doesNotHaveBean(ReactiveLocalhostOnlyFilter.class));
    }

    @Test
    void activatesWhenEnabledOn() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context)
                    .hasSingleBean(BootUiReactiveAutoConfiguration.class)
                    .hasSingleBean(ReactiveLocalhostOnlyFilter.class)
                    .hasSingleBean(ReactivePanelAccessFilter.class)
                    .hasSingleBean(ReactiveBootUiHandlerAdapter.class)
                    .hasSingleBean(KafkaActivityRecorder.class)
                    .hasSingleBean(JmsActivityRecorder.class)
                    .hasSingleBean(ReactiveBootUiIndexController.class)
                    .hasSingleBean(OverviewController.class)
                    .hasSingleBean(BootUiActivation.class);
            Set<String> availablePanels = context.getBean(PanelsController.class).panels().panels().stream()
                    .filter(panel -> panel.available())
                    .map(panel -> panel.id())
                    .collect(Collectors.toSet());
            Set<String> expectedPassivePanels = availablePanels.stream()
                    // Runtime Insights' agent tools arrive with docs/PLAN-v2.md M3-7.
                    .filter(panel -> !Set.of(
                                    BootUiPanels.HTTP_PROBE,
                                    BootUiPanels.MCP_SERVER,
                                    BootUiPanels.CLI,
                                    BootUiPanels.RUNTIME_INSIGHTS)
                            .contains(panel))
                    .collect(Collectors.toSet());
            List<McpTool> tools = context.getBean(ReactiveBootUiMcpTools.class).tools();
            Set<String> passivePanels = tools.stream()
                    .filter(tool -> !tool.action())
                    .map(McpTool::panelId)
                    .collect(Collectors.toSet());
            assertThat(passivePanels).containsAll(expectedPassivePanels);
            assertBoundedActions(tools, availablePanels);
            assertThat(tools)
                    .extracting(McpTool::name)
                    .doesNotContain(
                            "get_http_sessions",
                            "get_http_probe",
                            "get_mcp_server_status",
                            "pause_email_recording",
                            "resume_email_recording",
                            "pause_kafka_recording",
                            "resume_kafka_recording",
                            "pause_rabbitmq_recording",
                            "resume_rabbitmq_recording",
                            "pause_jms_recording",
                            "resume_jms_recording");
        });
    }

    private static void assertBoundedActions(List<McpTool> tools, Set<String> availablePanels) {
        Set<String> expected = BOUNDED_ACTIONS_BY_PANEL.entrySet().stream()
                .filter(entry -> availablePanels.contains(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .collect(Collectors.toSet());
        List<McpTool> actual = tools.stream()
                .filter(tool -> BOUNDED_ACTIONS_BY_PANEL
                        .getOrDefault(tool.panelId(), List.of())
                        .contains(tool.name()))
                .toList();

        assertThat(actual).extracting(McpTool::name).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(actual).allSatisfy(tool -> {
            assertThat(tool.action()).as(tool.name()).isTrue();
            assertThat(tool.schema()).as(tool.name()).isEqualTo(McpToolSchema.NONE);
        });
    }

    /**
     * Code Paths on WebFlux ({@code docs/PLAN-v2.md} §5.14, M5-4b): every handler only assembles its publisher, so the
     * configuration marks every request's tree assembly only once, rather than per request on the event loop.
     */
    @Test
    void everyWebFluxRequestsCodePathsTreeIsAssemblyOnly() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            io.github.jdubois.bootui.engine.codepaths.CodePathsService codePaths =
                    context.getBean(io.github.jdubois.bootui.engine.codepaths.CodePathsService.class);
            assertThat(codePaths.isAssemblyOnly("0000000000000001")).isTrue();
            assertThat(codePaths.isAssemblyOnly("00000000000000ff")).isTrue();
        });
    }

    @Test
    void registersSharedRestClientTraceBeansOnReactiveAdapter() {
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(RestClientTraceRecorder.class)
                        .hasSingleBean(RestClientCustomizer.class)
                        .hasSingleBean(WebClientCustomizer.class));
    }

    @Test
    void activatesOnEnabledProfile() {
        runner.withPropertyValues("spring.profiles.active=dev")
                .run(context -> assertThat(context).hasSingleBean(BootUiReactiveAutoConfiguration.class));
    }

    @Test
    void registersStartupBannerListener() {
        // Reactive twin of BootUiAutoConfiguration's own "BootUI is available at ..." banner: proves
        // BootUiReactiveAutoConfiguration no longer silently omits it (the bug this test guards against).
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context).hasBean("bootUiStartupBanner"));
    }

    @Test
    void startupBannerListenerRunsWithoutClassLoadingErrors() {
        // Regression test: registersStartupBannerListener above only proves the bean exists - it never
        // fires the listener, so it did not catch a real bug where the lambda threw
        // NoClassDefFoundError: jakarta/servlet/Filter at runtime. That happened because the lambda used
        // to call BootUiAutoConfiguration.buildStartupUrl(...) directly; merely referencing that servlet
        // class forced the JVM to load and verify it, which resolves the jakarta.servlet.Filter-typed
        // signatures of its other @Bean methods (e.g. FilterRegistrationBean<...>) - not present on a
        // pure WebFlux classpath. Actually publishing the event exercises the listener body for real.
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            ApplicationReadyEvent event =
                    new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO);
            assertThatCode(() -> context.publishEvent(event)).doesNotThrowAnyException();
        });
    }

    @Test
    void disabledByProductionProfileEvenWithEnabledProfile() {
        runner.withPropertyValues("spring.profiles.active=prod,dev")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiReactiveAutoConfiguration.class));
    }

    @Test
    void enabledOnOverridesProductionProfile() {
        runner.withPropertyValues("spring.profiles.active=prod", "bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasSingleBean(BootUiReactiveAutoConfiguration.class);
                    BootUiActivation activation = context.getBean(BootUiActivation.class);
                    assertThat(activation.enabled()).isTrue();
                    assertThat(activation.warnings()).isNotEmpty();
                });
    }

    @Test
    void enabledOffForcesDisabledEvenWithDevProfile() {
        runner.withPropertyValues("spring.profiles.active=dev", "bootui.enabled=OFF")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiReactiveAutoConfiguration.class));
    }

    @Test
    void invalidEnabledValueFailsClosed() {
        runner.withPropertyValues("spring.profiles.active=dev", "bootui.enabled=maybe")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiReactiveAutoConfiguration.class));
    }

    @Test
    void servletAutoConfigurationNeverActivatesAlongsideReactiveOne() {
        // Documents the mutual-exclusivity invariant from BootUiReactiveAutoConfiguration's Javadoc:
        // even with BOTH auto-configurations on the candidate list, a REACTIVE web application context
        // only ever satisfies the reactive one's @ConditionalOnWebApplication(REACTIVE) gate.
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(BootUiAutoConfiguration.class, BootUiReactiveAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(BootUiReactiveAutoConfiguration.class)
                        .doesNotHaveBean(BootUiAutoConfiguration.class));
    }

    @Test
    void startsWithoutSpringSecurityOnTheClasspath() {
        new ReactiveWebApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.security"))
                .withConfiguration(AutoConfigurations.of(
                        BootUiReactiveAutoConfiguration.class, BootUiReactiveSpringSecurityAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context)
                            .hasSingleBean(BootUiReactiveAutoConfiguration.class)
                            .doesNotHaveBean(BootUiReactiveSpringSecurityAutoConfiguration.class)
                            .doesNotHaveBean("reactiveSpringSecurityController");
                });
    }

    @Test
    void registersBootUiStaticResourceConfigurerByDefault() {
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context).hasSingleBean(ReactiveBootUiStaticResourceConfigurer.class));
    }

    @Test
    void doesNotRegisterStaticResourceConfigurerWhenInactive() {
        webFluxRunner()
                .run(context -> assertThat(context).doesNotHaveBean(ReactiveBootUiStaticResourceConfigurer.class));
    }

    @Test
    void servesBootUiAssetsFromClasspath() {
        // bootui.allow-non-localhost=true: WebTestClient.bindToApplicationContext(...) has no simulated
        // TCP peer (unlike servlet MockHttpServletRequest, which defaults remoteAddr to 127.0.0.1), so
        // ReactiveLocalhostOnlyFilter would otherwise fail-closed on a null remote address. That
        // adapter-level safety behavior has its own precise coverage in ReactiveLocalhostOnlyFilterTests;
        // this test is about resource-serving wiring, not the safety filter.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    // Fixture-backed test resource at META-INF/resources/bootui/index.html (see
                    // BootUiStaticResourceConfigurerTests for the servlet-side twin of this fixture).
                    client.get()
                            .uri("/bootui/index.html")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody(String.class)
                            .value(body -> assertThat(body).contains("bootui-test-index"));
                });
    }

    @Test
    void servesBootUiAssetsEvenWhenDefaultResourceMappingsDisabled() {
        webFluxRunner()
                .withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.allow-non-localhost=true",
                        "spring.web.resources.add-mappings=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(ReactiveBootUiStaticResourceConfigurer.class);
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .build();
                    client.get()
                            .uri("/bootui/index.html")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody(String.class)
                            .value(body -> assertThat(body).contains("bootui-test-index"));
                });
    }

    @Test
    void serveSpaShellAtBootUiRoot() {
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    // BootUiIndexController.INDEX_LOCATION resolves to the same
                    // META-INF/resources/bootui/index.html test fixture the static-asset tests use, so this is a
                    // genuine end-to-end proof that DispatcherHandler routed the request to the reactive
                    // @Controller bean (via WebFluxAutoConfiguration's annotation mapping) and that it served the
                    // real production ClassPathResource constructor path, not just the stubbed test constructor
                    // exercised by ReactiveBootUiIndexControllerTests.
                    client.get()
                            .uri("/bootui")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectHeader()
                            .contentTypeCompatibleWith(org.springframework.http.MediaType.TEXT_HTML)
                            .expectBody(String.class)
                            .value(body -> assertThat(body)
                                    .contains("bootui-test-index")
                                    .contains("<base href=\"/bootui/\" />"));
                });
    }

    @Test
    void registersThePhase2ReadOnlyPanelControllers() {
        // Bulk-imported controllers that were already framework-neutral (no HttpServletRequest/Response,
        // no org.springframework.web.servlet.* types, no SseEmitter) and needed zero adaptation beyond
        // being added to @Import. Representative sample across the panel groups, not exhaustive.
        // HibernateController is deliberately excluded here: like on the servlet adapter, it carries its
        // own @ConditionalOnClass(EntityManagerFactory, SessionFactory) gate, and this module's test
        // classpath has the JPA API but not a Hibernate implementation, so it is correctly absent from
        // both stacks in this slice - see HibernatePanelAvailabilityTests-style coverage for the gate
        // itself, not a reactive-specific concern.
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(BeansController.class)
                        .hasSingleBean(ConfigController.class)
                        .hasSingleBean(HealthController.class)
                        .hasSingleBean(ArchitectureController.class)
                        .hasSingleBean(RestApiController.class)
                        .hasSingleBean(PentestingController.class)
                        .hasSingleBean(SpringController.class)
                        .hasSingleBean(GraalVmController.class)
                        .hasSingleBean(CracController.class)
                        .hasSingleBean(MemoryController.class)
                        .hasSingleBean(HttpExchangesController.class)
                        .hasSingleBean(HttpExchangesWebFilter.class)
                        .hasSingleBean(HttpExchangeRepository.class)
                        .hasSingleBean(TracesController.class)
                        .hasSingleBean(AiController.class)
                        .hasSingleBean(OtlpReceiverController.class)
                        .hasSingleBean(DevToolsController.class)
                        .hasSingleBean(DismissedRulesController.class)
                        .hasSingleBean(DismissedFindingsController.class));
    }

    @Test
    void servesReadOnlyPanelsOverHttp() {
        // End-to-end proof that DispatcherHandler actually routes to these beans under WebFlux, not
        // just that they exist in the context. Covers the newly-added reactive HTTP Exchanges wiring
        // (ReactiveHttpExchangeRepositoryConfiguration) and the re-wired TelemetryStore/OTel path (Traces).
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    client.get()
                            .uri("/bootui/api/overview")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/health")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/beans")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/config")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/http-exchanges")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/traces")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/ai/overview")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/pentesting")
                            .exchange()
                            .expectStatus()
                            .isOk();
                });
    }

    @Test
    void reactiveRequestCorrelationFilterExposesRequestIdHeaderByDefaultAndCanBeDisabled() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            io.github.jdubois.bootui.autoconfigure.reactive.ReactiveRequestCorrelationFilter filter = context.getBean(
                    io.github.jdubois.bootui.autoconfigure.reactive.ReactiveRequestCorrelationFilter.class);
            org.springframework.mock.web.server.MockServerWebExchange exchange =
                    org.springframework.mock.web.server.MockServerWebExchange.from(
                            org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/api/orders")
                                    .remoteAddress(new java.net.InetSocketAddress(
                                            java.net.InetAddress.getByName("127.0.0.1"), 12345)));
            filter.filter(exchange, ex -> ex.getResponse().setComplete()).block(java.time.Duration.ofSeconds(5));
            assertThat(exchange.getResponse().getHeaders().getFirst("X-BootUI-Request-Id"))
                    .matches("[0-9a-f]{16}");
        });
        runner.withPropertyValues("bootui.enabled=ON", "bootui.http-exchanges.expose-request-id-header=false")
                .run(context -> {
                    io.github.jdubois.bootui.autoconfigure.reactive.ReactiveRequestCorrelationFilter filter =
                            context.getBean(
                                    io.github.jdubois.bootui.autoconfigure.reactive.ReactiveRequestCorrelationFilter
                                            .class);
                    org.springframework.mock.web.server.MockServerWebExchange exchange =
                            org.springframework.mock.web.server.MockServerWebExchange.from(
                                    org.springframework.mock.http.server.reactive.MockServerHttpRequest.get(
                                                    "/api/orders")
                                            .remoteAddress(new java.net.InetSocketAddress(
                                                    java.net.InetAddress.getByName("127.0.0.1"), 12345)));
                    filter.filter(exchange, ex -> ex.getResponse().setComplete())
                            .block(java.time.Duration.ofSeconds(5));
                    assertThat(exchange.getResponse().getHeaders().getFirst("X-BootUI-Request-Id"))
                            .isNull();
                });
    }

    @Test
    void isolatesBootUiJsonFromHostPolymorphicTyping() {
        webFluxRunnerWithJackson()
                .withUserConfiguration(PolymorphicReactiveMapperConfiguration.class)
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = authenticatedClient(context);

                    client.get()
                            .uri("/host/payload")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.values[0]")
                            .isEqualTo("java.util.ImmutableCollections$List12");
                    client.get()
                            .uri("/bootui/api/overview")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.activeProfiles")
                            .isArray()
                            .jsonPath("$.activeProfiles")
                            .isEmpty()
                            .jsonPath("$.defaultProfiles")
                            .isArray();
                });
    }

    @Test
    void isolatesJsonAtCustomBootUiApiPathOnWebFlux() {
        webFluxRunnerWithJackson()
                .withUserConfiguration(PolymorphicReactiveMapperConfiguration.class)
                .withPropertyValues(
                        "bootui.enabled=ON", "bootui.allow-non-localhost=true", "bootui.api-path=/internal/console")
                .run(context -> authenticatedClient(context)
                        .get()
                        .uri("/internal/console/overview")
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectBody()
                        .jsonPath("$.activeProfiles")
                        .isArray()
                        .jsonPath("$.activeProfiles")
                        .isEmpty());
    }

    @Test
    void dismissedRulesStoreLivesNextToTheConfiguredOverridesFile(@TempDir Path tempDir) {
        // Same guarantee as the MVC adapter, documented in docs/setup/environments.md: relocating
        // bootui.overrides-file onto a mounted volume must move the advisor dismissals with it.
        Path stateDir = tempDir.resolve("var").resolve("bootui");
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.overrides-file=" + stateDir.resolve("application-bootui.properties"))
                .run(context -> {
                    context.getBean(DismissedRulesStore.class).dismiss("RAPI-MAP-004");

                    assertThat(stateDir.resolve("boot-ui.yml")).exists();
                    assertThat(new DismissedRulesStore(stateDir.resolve("boot-ui.yml")).load())
                            .containsExactly("RAPI-MAP-004");
                });
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.overrides-file=" + stateDir.resolve("application-bootui.properties"),
                        "bootui.advisors.require-dismissal-note=true")
                .run(context -> assertThat(
                                context.getBean(DismissedRulesStore.class).isNoteRequired())
                        .isTrue());
    }

    @Test
    void servesTheLazyControllersThatNeededNewlyWiredBeans() {
        // Genuine HTTP proof (not just context-refresh hasSingleBean checks, which do not force
        // construction of these @Lazy-marked beans) that the beans added specifically to satisfy these
        // controllers' constructors actually work: DismissedRulesStore (Architecture, REST API, Spring,
        // Memory, Vulnerabilities, and DismissedRulesController itself), OtlpSpanDecoder
        // (OtlpReceiverController), and DevToolsBridge (DevToolsController).
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    // The first request to each panel builds its lazy controller and runs a cold scan, which can
                    // exceed the 5-second default on a slow runner.
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .responseTimeout(Duration.ofSeconds(30))
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .responseTimeout(Duration.ofSeconds(30))
                            .build();
                    client.get()
                            .uri("/bootui/api/architecture")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/rest-api")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/spring")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/memory")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/vulnerabilities")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/dismissed-rules")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/dismissed-findings")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/devtools")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    // Empty body takes OtlpReceiverController's early-return branch (no protobuf decode
                    // needed), so this proves the bean wiring without hand-rolling a valid OTLP payload.
                    client.post()
                            .uri("/bootui/api/otlp/v1/traces")
                            .contentType(MediaType.valueOf("application/x-protobuf"))
                            .bodyValue(new byte[0])
                            .exchange()
                            .expectStatus()
                            .isOk();
                });
    }

    @Test
    void reactiveHttpExchangeRepositoryCapturesRequests() {
        // Proves the reactive HttpExchangesWebFilter records into BootUI's own HttpExchangeRepository, which the
        // shared HttpExchangesController reads, exactly as the servlet HttpExchangesFilter does. Every request in
        // this test hits a /bootui/** path, so while bootui.monitoring.exclude-self is on the repository drops it on
        // add rather than hiding it at read time: BootUI's own polling never occupies an application slot.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    client.get()
                            .uri("/bootui/api/overview")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/http-exchanges")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody(String.class)
                            .value(body -> assertThat(body)
                                    .contains("\"recorded\":0")
                                    .contains("\"hiddenSelf\":0")
                                    .contains("\"applicationManaged\":false")
                                    .contains("\"slowThresholdMillis\":1000"));
                    assertThat(context.getBean(HttpExchangeRepository.class))
                            .isInstanceOf(BootUiHttpExchangeRepository.class);
                });
    }

    @Test
    void reactiveHttpExchangeRepositoryBindsRetentionProperties() {
        webFluxRunner()
                .withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.http-exchanges.max-exchanges=40",
                        "bootui.http-exchanges.reserved-share-percent=10",
                        "bootui.activity.request-slow-threshold-ms=250")
                .run(context -> {
                    BootUiHttpExchangeRepository repository =
                            (BootUiHttpExchangeRepository) context.getBean(HttpExchangeRepository.class);
                    assertThat(repository.ownsRetention()).isTrue();
                    assertThat(repository.retention(repository.snapshot()))
                            .isEqualTo(new CaptureRetentionDto(false, 40, 4, 0, 0, 0L, 250L));
                    assertThat(context.getBean("bootUiHttpExchangesWebFilter"))
                            .isInstanceOf(BootUiHttpExchangesWebFilter.class);
                });
    }

    @Test
    void applicationHttpExchangesWebFilterKeepsBackOffAndMarksRetentionApplicationManaged() {
        webFluxRunner()
                .withUserConfiguration(ApplicationHttpExchangesWebFilterConfiguration.class)
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasSingleBean(HttpExchangesWebFilter.class);
                    assertThat(context).doesNotHaveBean("bootUiHttpExchangesWebFilter");
                    BootUiHttpExchangeRepository repository =
                            (BootUiHttpExchangeRepository) context.getBean(HttpExchangeRepository.class);
                    assertThat(repository.ownsRetention()).isFalse();
                    assertThat(context.getBean(HttpExchangesController.class)
                                    .exchanges(null, null, null, null, null)
                                    .retention()
                                    .applicationManaged())
                            .isTrue();
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationHttpExchangesWebFilterConfiguration {

        @Bean
        HttpExchangesWebFilter applicationHttpExchangesWebFilter(HttpExchangeRepository repository) {
            return new HttpExchangesWebFilter(repository, java.util.Set.of());
        }
    }

    @Test
    void pentestingScanGracefullyHandlesAbsentRequestMappingInfoHandlerMapping() {
        // WebFluxAutoConfiguration never registers RequestMappingInfoHandlerMapping (an MVC-only bean),
        // so SpringPentestingObservationCollector's ObjectProvider<RequestMappingInfoHandlerMapping> is
        // empty under a genuine reactive context, even though the class itself is still resolvable on
        // this module's combined test classpath. Proves the collector's empty-inventory fallback (see
        // BootUiReactiveAutoConfiguration's Javadoc) works end-to-end rather than throwing.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    client.post()
                            .uri("/bootui/api/pentesting/scan")
                            .exchange()
                            .expectStatus()
                            .isOk();
                });
    }

    @Test
    void registersThePhase3SseAndExceptionCapturePanelControllers() {
        // The genuinely-new Phase 3 group: panels that needed a bespoke reactive streaming primitive
        // (ReactiveBootUiChangeStream or a custom Flux.create) instead of a mechanical @Import, plus
        // the reactive exception-capture path. Also asserts the supporting beans each one needed:
        // ExceptionStore/ReactiveBootUiExceptionHandler (Exceptions), SqlTraceRecorder (SQL Trace),
        // AuditEventRepository (Security Logs, via the duplicated fallback configuration), and the two
        // agent session stores (Copilot/Claude Code).
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(ReactiveExceptionsController.class)
                        .hasSingleBean(ReactiveBootUiExceptionHandler.class)
                        .hasSingleBean(ExceptionStore.class)
                        .hasSingleBean(ReactiveSqlTraceController.class)
                        .hasSingleBean(SqlTraceRecorder.class)
                        .hasSingleBean(ReactiveSecurityLogsController.class)
                        .hasSingleBean(AuditEventRepository.class)
                        .hasSingleBean(ReactiveLogTailController.class)
                        .hasSingleBean(ReactiveCopilotController.class)
                        .hasSingleBean(CopilotSessionStore.class)
                        .hasSingleBean(ReactiveClaudeCodeController.class)
                        .hasSingleBean(ClaudeCodeSessionStore.class));
    }

    @Test
    void servesThePhase3ReadEndpointsOverHttp() {
        // Genuine HTTP proof (not just hasSingleBean) that DispatcherHandler routes to every Phase 3
        // controller's read endpoint, including the ones behind a @Lazy-marked bean definition
        // (ReactiveExceptionsController, ReactiveSqlTraceController, ReactiveSecurityLogsController,
        // ReactiveCopilotController, ReactiveClaudeCodeController - see servesTheLazyControllersThat
        // NeededNewlyWiredBeans for why hasSingleBean alone cannot catch a missing constructor
        // dependency on a lazy bean).
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .responseTimeout(Duration.ofSeconds(30))
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();
                    client.get()
                            .uri("/bootui/api/sql-trace")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/exceptions")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/security-logs")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/log-tail/recent")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/copilot/sessions")
                            .exchange()
                            .expectStatus()
                            .isOk();
                    client.get()
                            .uri("/bootui/api/claude-code/sessions")
                            .exchange()
                            .expectStatus()
                            .isOk();
                });
    }

    @Test
    void sqlTraceStreamPushesAnUpdateEventWhenRecordingIsToggled() {
        // Proof that the real, Spring-constructed ReactiveSqlTraceController bean (built through the full
        // autoconfiguration, with its constructor's recorder.subscribe(changeStream::signal) wiring genuinely
        // executed) emits a coalesced "update" SSE event when the underlying recorder changes - not just that
        // ReactiveBootUiChangeStream behaves correctly in isolation (see ReactiveBootUiChangeStreamTests for that
        // unit-level coverage). The controller's stream() method is invoked directly rather than through
        // WebTestClient: bindToApplicationContext's mock connector materializes/buffers the exchange and does
        // not reliably support a never-completing SSE Flux that has not yet emitted at least one element, which
        // made the plain HTTP round trip hang; content-type negotiation for a Flux<ServerSentEvent<T>> return
        // type is generic Spring machinery already exercised by servesThePhase3ReadEndpointsOverHttp for this
        // same controller's non-streaming endpoint. SqlTraceRecorder#setRecording only notifies listeners when
        // the value actually changes, hence flipping the default (recording=true) to false.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    ReactiveSqlTraceController controller = context.getBean(ReactiveSqlTraceController.class);
                    SqlTraceRecorder recorder = context.getBean(SqlTraceRecorder.class);

                    StepVerifier.create(controller.stream())
                            .then(() -> recorder.setRecording(false))
                            .assertNext(event -> assertThat(event.event()).isEqualTo("update"))
                            .thenCancel()
                            .verify(Duration.ofSeconds(5));
                });
    }

    @Test
    void reactiveExceptionHandlerCapturesUnhandledControllerExceptionsIntoTheExceptionStore() {
        // Full-stack proof of the reactive exception-capture path: an exception thrown by a genuine
        // handler method, dispatched by the real DispatcherHandler, is observed by
        // ReactiveBootUiExceptionHandler (registered at Ordered.HIGHEST_PRECEDENCE), recorded into the
        // shared ExceptionStore, and then re-propagated so Spring Boot's own DefaultErrorWebExceptionHandler
        // still renders the error response - and the captured group is visible through the normal
        // ReactiveExceptionsController read endpoint afterwards.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .withBean(ThrowingTestController.class)
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();

                    client.get()
                            .uri("/bootui-test/boom")
                            .exchange()
                            .expectStatus()
                            .is5xxServerError();

                    client.get()
                            .uri("/bootui/api/exceptions")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody(String.class)
                            .value(body -> assertThat(body)
                                    .contains("IllegalStateException")
                                    .contains("synthetic failure for exception-capture test")
                                    .contains("Authorization: Bearer ******")
                                    .doesNotContain(ThrowingTestController.TOKEN));
                });
    }

    @RestController
    static class ThrowingTestController {

        static final String TOKEN = "eyJhbGciOiJIUzI1NiJ9.e30.c2ln";

        @GetMapping("/bootui-test/boom")
        public String boom() {
            throw new IllegalStateException(
                    "synthetic failure for exception-capture test with Authorization: Bearer " + TOKEN);
        }
    }

    @Test
    void panelsManifestReportsTheReactivePlatformOverHttp() {
        // Full-stack proof (real DispatcherHandler, real WebFluxAutoConfiguration) that the shared,
        // unmodified PanelsController correctly self-detects a genuine reactive ApplicationContext and
        // (a) reports the "spring-boot-reactive" platform discriminator and (b) marks the panels with no
        // faithful reactive equivalent (HTTP Sessions), or no detected backing chain (raw Spring Security),
        // as unavailable with a WebFlux-specific reason - complementing PanelsControllerTests' unit-level
        // coverage of the same behavior with an end-to-end HTTP round trip through the real reactive
        // autoconfiguration stack. MCP Server and Live Activity are wired into this autoconfiguration, so
        // both must report available here.
        webFluxRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.allow-non-localhost=true")
                .run(context -> {
                    WebTestClient client = WebTestClient.bindToApplicationContext(context.getSourceApplicationContext())
                            .configureClient()
                            .defaultHeader(
                                    "Authorization",
                                    "Bearer "
                                            + context.getBean(
                                                            io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator
                                                                    .class)
                                                    .token())
                            .build();

                    client.get()
                            .uri("/bootui/api/panels")
                            .exchange()
                            .expectStatus()
                            .isOk()
                            .expectBody()
                            .jsonPath("$.platform")
                            .isEqualTo(PanelsReport.PLATFORM_SPRING_BOOT_REACTIVE)
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.HTTP_SESSIONS + "')].available")
                            .isEqualTo(false)
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.HTTP_SESSIONS + "')].unavailableReason")
                            .<List<String>>value(singleReasonStartingWith("Not applicable on Spring WebFlux"))
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.SPRING_SECURITY + "')].available")
                            .isEqualTo(false)
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.SPRING_SECURITY + "')].unavailableReason")
                            .<List<String>>value(
                                    singleReasonStartingWith("No reactive Spring Security filter chains are available"))
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.MCP_SERVER + "')].available")
                            .isEqualTo(true)
                            .jsonPath("$.panels[?(@.id=='" + BootUiPanels.ACTIVITY + "')].available")
                            .isEqualTo(true);
                });
    }

    private static ReactiveWebApplicationContextRunner webFluxRunner() {
        return new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HttpHandlerAutoConfiguration.class,
                        WebFluxAutoConfiguration.class,
                        BootUiReactiveAutoConfiguration.class));
    }

    private static ReactiveWebApplicationContextRunner webFluxRunnerWithJackson() {
        return new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        CodecsAutoConfiguration.class,
                        HttpHandlerAutoConfiguration.class,
                        WebFluxAutoConfiguration.class,
                        BootUiReactiveAutoConfiguration.class));
    }

    private static WebTestClient authenticatedClient(ApplicationContext context) {
        return WebTestClient.bindToApplicationContext(context)
                .configureClient()
                .defaultHeader(
                        "Authorization",
                        "Bearer "
                                + context.getBean(io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator.class)
                                        .token())
                .build();
    }

    @Configuration(proxyBeanMethods = false)
    static class PolymorphicReactiveMapperConfiguration {

        @Bean
        @Primary
        JsonMapper jsonMapper() {
            var validator = BasicPolymorphicTypeValidator.builder()
                    .allowIfBaseType(Object.class)
                    .allowIfSubTypeIsArray()
                    .build();
            return JsonMapper.builder()
                    .activateDefaultTyping(validator, DefaultTyping.NON_CONCRETE_AND_ARRAYS)
                    .build();
        }

        @RestController
        static class HostListController {

            @GetMapping("/host/payload")
            HostPayload payload() {
                return new HostPayload(List.of("host-value"));
            }
        }

        record HostPayload(List<String> values) {}
    }

    @Test
    void installsTheReactiveTraceProviderOntoTheFaultToleranceRecorder() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            io.github.jdubois.bootui.engine.faulttolerance.FaultToleranceEventRecorder recorder =
                    context.getBean(io.github.jdubois.bootui.engine.faulttolerance.FaultToleranceEventRecorder.class);
            assertThat(recorder.isEnabled()).isTrue();

            // Reactor hops break thread-locals, so the recorder must read the active span rather than the
            // MDC it falls back to by default: with the reactive provider installed, an MDC value left over
            // from another thread is deliberately not adopted as this event's trace id.
            org.slf4j.MDC.put("traceId", "mdc-only-trace");
            try {
                recorder.record("orders", "RETRY", "resilience4j", null, "RETRY", 1, null, "IOException");
            } finally {
                org.slf4j.MDC.remove("traceId");
            }

            assertThat(recorder.recent()).hasSize(1);
            assertThat(recorder.recent().get(0).traceId()).isNull();
        });
    }

    /**
     * Replaces the deprecated-for-removal {@code JsonPathAssertions.value(Matcher)} overload: asserts the
     * JsonPath filter projection matched exactly one panel and its {@code unavailableReason} starts with
     * {@code prefix}.
     */
    private static Consumer<List<String>> singleReasonStartingWith(String prefix) {
        return values -> {
            assertThat(values).hasSize(1);
            assertThat(values.get(0)).startsWith(prefix);
        };
    }
}
