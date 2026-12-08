package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.jdubois.bootui.autoconfigure.activity.LiveActivityController;
import io.github.jdubois.bootui.autoconfigure.activity.RequestCorrelationFilter;
import io.github.jdubois.bootui.autoconfigure.architecture.ArchitectureController;
import io.github.jdubois.bootui.autoconfigure.config.ConfigOverrideService;
import io.github.jdubois.bootui.autoconfigure.crac.CracController;
import io.github.jdubois.bootui.autoconfigure.graalvm.GraalVmController;
import io.github.jdubois.bootui.autoconfigure.javaagent.CodeInventoryController;
import io.github.jdubois.bootui.autoconfigure.javaagent.CodePathsController;
import io.github.jdubois.bootui.autoconfigure.javaagent.JavaAgentController;
import io.github.jdubois.bootui.autoconfigure.logging.SpringLoggerProvider;
import io.github.jdubois.bootui.autoconfigure.mail.EmailController;
import io.github.jdubois.bootui.autoconfigure.mcp.BootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.mcp.McpServerController;
import io.github.jdubois.bootui.autoconfigure.memory.MemoryController;
import io.github.jdubois.bootui.autoconfigure.pentesting.*;
import io.github.jdubois.bootui.autoconfigure.restapi.RestApiController;
import io.github.jdubois.bootui.autoconfigure.restclienttrace.RestClientTraceController;
import io.github.jdubois.bootui.autoconfigure.restclienttrace.RestClientTraceInterceptor;
import io.github.jdubois.bootui.autoconfigure.safety.LocalhostOnlyFilter;
import io.github.jdubois.bootui.autoconfigure.safety.PanelAccessFilter;
import io.github.jdubois.bootui.autoconfigure.safety.SecurityHeadersFilter;
import io.github.jdubois.bootui.autoconfigure.security.SecurityAdvisorOperations;
import io.github.jdubois.bootui.autoconfigure.security.SecurityController;
import io.github.jdubois.bootui.autoconfigure.security.StaticSecurityController;
import io.github.jdubois.bootui.autoconfigure.spring.SpringController;
import io.github.jdubois.bootui.autoconfigure.sqltrace.SqlTraceController;
import io.github.jdubois.bootui.autoconfigure.web.*;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.CaptureRetentionDto;
import io.github.jdubois.bootui.core.dto.HttpExchangesReport;
import io.github.jdubois.bootui.core.dto.JavaAgentReport;
import io.github.jdubois.bootui.core.dto.RuntimeJournalStatusDto;
import io.github.jdubois.bootui.core.dto.RuntimeRunSummaryDto;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.codepaths.CodePathsService;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.inventory.CodeInventoryService;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentService;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RunBaselineFile;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalService;
import io.github.jdubois.bootui.engine.loggers.LoggersService;
import io.github.jdubois.bootui.engine.restclienttrace.RestClientTraceRecorder;
import io.github.jdubois.bootui.engine.telemetry.BootUiSpanExporter;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.audit.AuditEventRepository;
import org.springframework.boot.actuate.audit.InMemoryAuditEventRepository;
import org.springframework.boot.actuate.audit.listener.AuditListener;
import org.springframework.boot.actuate.autoconfigure.audit.AuditAutoConfiguration;
import org.springframework.boot.actuate.security.AuthenticationAuditListener;
import org.springframework.boot.actuate.security.AuthorizationAuditListener;
import org.springframework.boot.actuate.web.exchanges.HttpExchange;
import org.springframework.boot.actuate.web.exchanges.HttpExchangeRepository;
import org.springframework.boot.actuate.web.exchanges.InMemoryHttpExchangeRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.restclient.RestTemplateCustomizer;
import org.springframework.boot.servlet.actuate.web.exchanges.HttpExchangesFilter;
import org.springframework.boot.servlet.filter.OrderedFilter;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webclient.WebClientCustomizer;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.SpringProperties;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.DefaultTyping;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

class BootUiAutoConfigurationTests {

    private final WebApplicationContextRunner runner =
            new WebApplicationContextRunner().withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class));

    @Test
    void doesNotActivateInAutoModeWithoutEnablingProfile() {
        runner.run(context -> assertThat(context)
                .doesNotHaveBean(BootUiAutoConfiguration.class)
                .doesNotHaveBean(LocalhostOnlyFilter.class));
    }

    @Test
    void activatesWhenEnabledOn() {
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(BootUiAutoConfiguration.class)
                        .hasSingleBean(LocalhostOnlyFilter.class)
                        .hasSingleBean(PanelAccessFilter.class)
                        .hasSingleBean(SecurityHeadersFilter.class)
                        .hasSingleBean(ConfigOverrideService.class)
                        .hasSingleBean(DevToolsBridge.class)
                        .hasSingleBean(DevToolsController.class)
                        .hasSingleBean(OverviewController.class)
                        .hasSingleBean(GitHubController.class)
                        .hasSingleBean(DevServicesController.class)
                        .hasSingleBean(VulnerabilitiesController.class)
                        .hasSingleBean(PentestingController.class)
                        .hasSingleBean(AuditEventRepository.class)
                        .hasSingleBean(HttpExchangeRepository.class)
                        .hasSingleBean(HttpExchangesController.class)
                        .hasSingleBean(HttpSessionsController.class)
                        .hasSingleBean(BootUiSpanExporter.class)
                        .hasSingleBean(BootUiActivation.class));
    }

    @Test
    void eachContextStartIsANewRunOfTheSameInstanceCreatedEagerly() {
        AtomicReference<RunIdentity> first = new AtomicReference<>();
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context.getBeanFactory()
                            .getBeanDefinition("bootUiRunIdentity")
                            .isLazyInit())
                    .as("the run starts with the context, not when BootUI is first opened")
                    .isFalse();
            first.set(context.getBean(RunIdentity.class));
        });
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            RunIdentity second = context.getBean(RunIdentity.class);
            assertThat(second.id()).isNotEqualTo(first.get().id());
            assertThat(second.ordinal()).isGreaterThan(first.get().ordinal());
            assertThat(second.toDto().instanceId())
                    .isEqualTo(first.get().toDto().instanceId());
        });
    }

    @Test
    void closingTheContextKeepsItsRunSummaryForTheNextRun() {
        AtomicReference<RunIdentity> first = new AtomicReference<>();
        runner.withPropertyValues("bootui.enabled=ON").run(context -> first.set(context.getBean(RunIdentity.class)));

        assertThat(RunHistory.shared().headers())
                .as("the context's close recorded its run")
                .anySatisfy(header -> {
                    assertThat(header.runId()).isEqualTo(first.get().id());
                    assertThat(header.ordinal()).isEqualTo(first.get().ordinal());
                    assertThat(header.endedAtEpochMillis())
                            .isGreaterThanOrEqualTo(first.get().startedAtEpochMillis());
                });
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            RuntimeJournalStatusDto status = new RuntimeJournalService(
                            context.getBean(RuntimeJournal.class), context.getBean(JournalAggregates.class))
                    .status();
            assertThat(status.previousRunsUnavailable()).isNull();
            assertThat(status.previousRuns())
                    .extracting(RuntimeRunSummaryDto::runId)
                    .contains(first.get().id())
                    .doesNotContain(context.getBean(RunIdentity.class).id());
        });
    }

    @Test
    void closingTheContextWritesItsRunSummaryToTheBaselineFileWhenOneIsSet(@TempDir Path target) {
        Path file = target.resolve("bootui-baseline.bin");
        AtomicReference<RunIdentity> run = new AtomicReference<>();
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "spring.application.name=shop",
                        "bootui.runtime-journal.baseline-file=" + file)
                .run(context -> {
                    run.set(context.getBean(RunIdentity.class));
                    assertThat(file)
                            .as("nothing is written before the run ends")
                            .doesNotExist();
                });

        RunBaselineFile.Read read = new RunBaselineFile(file, "shop").read();
        assertThat(read.ignoredReason()).isNull();
        assertThat(read.summary().header().runId()).isEqualTo(run.get().id());
        assertThat(new RunBaselineFile(file, "billing").read().ignoredReason())
                .contains("written for the application 'shop'");
    }

    @Test
    void theAutoConfiguredExecutorRunsEachTaskAsAnExecutionOfTheRequestThatSubmittedIt() {
        runner.withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    org.springframework.core.task.TaskExecutor executor = context.getBean(
                            "applicationTaskExecutor", org.springframework.core.task.TaskExecutor.class);
                    java.util.concurrent.CompletableFuture<io.github.jdubois.bootui.spi.CorrelationContext> seen =
                            new java.util.concurrent.CompletableFuture<>();
                    try (io.github.jdubois.bootui.engine.correlation.BootUiCorrelation.Scope ignored =
                            io.github.jdubois.bootui.engine.correlation.BootUiCorrelation.open(
                                    io.github.jdubois.bootui.spi.CorrelationContext.forRequest("r1"))) {
                        executor.execute(() ->
                                seen.complete(io.github.jdubois.bootui.engine.correlation.BootUiCorrelation.current()));
                    }
                    io.github.jdubois.bootui.spi.CorrelationContext task =
                            seen.get(5, java.util.concurrent.TimeUnit.SECONDS);
                    assertThat(task.requestId()).isEqualTo("r1");
                    assertThat(task.executionId()).startsWith("task-");
                });
        runner.withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .withBean(
                        "applicationDecorator",
                        org.springframework.core.task.TaskDecorator.class,
                        () -> runnable -> runnable)
                .run(context -> assertThat(context.getBeansOfType(org.springframework.core.task.TaskDecorator.class))
                        .as("the application's own decorator is never displaced")
                        .containsOnlyKeys("applicationDecorator"));
    }

    @Test
    void theRuntimeJournalRecordsTheRunFromTheStartWithItsAggregatesAndBoundProperties() {
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.runtime-journal.max-events=1000",
                        "bootui.runtime-journal.max-bytes=2MB",
                        "bootui.runtime-journal.sources=http,sql")
                .run(context -> {
                    assertThat(context.getBeanFactory()
                                    .getBeanDefinition("bootUiRuntimeJournal")
                                    .isLazyInit())
                            .isFalse();
                    RuntimeJournal journal = context.getBean(RuntimeJournal.class);
                    assertThat(journal.run()).isSameAs(context.getBean(RunIdentity.class));
                    assertThat(journal.settings().maxEvents()).isEqualTo(1000);
                    assertThat(journal.settings().maxBytes()).isEqualTo(2L * 1024 * 1024);
                    assertThat(journal.settings().sources())
                            .containsExactlyInAnyOrder(JournalSource.HTTP, JournalSource.SQL);
                    assertThat(context).hasSingleBean(JournalAggregates.class);
                });
    }

    @Test
    void anUnknownRuntimeJournalSourceFailsStartupAndTheJournalCanBeDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.runtime-journal.sources=sql,jdbc")
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("Unknown runtime journal source 'jdbc'"));
        runner.withPropertyValues("bootui.enabled=ON", "bootui.runtime-journal.enabled=false")
                .run(context -> assertThat(
                                context.getBean(RuntimeJournal.class).status().enabled())
                        .isFalse());
    }

    @Test
    void activatesOnEnabledProfile() {
        runner.withPropertyValues("spring.profiles.active=dev")
                .run(context -> assertThat(context).hasSingleBean(BootUiAutoConfiguration.class));
    }

    @Test
    void reportsEnabledInAotModeWhenRuntimeEnvironmentNoLongerMatches() {
        // In a native image the activation condition is frozen at AOT build time, so this bean only
        // exists because BootUI was enabled then. Simulate that with the AOT flag plus a bare
        // environment that resolve() would otherwise report as disabled (no enabling profile / devtools).
        SpringProperties.setProperty(AotDetector.AOT_ENABLED, "true");
        try {
            BootUiActivation activation = new BootUiAutoConfiguration().bootUiActivation(new MockEnvironment());
            assertThat(activation.enabled()).isTrue();
            assertThat(activation.reason()).contains("build time");
        } finally {
            SpringProperties.setProperty(AotDetector.AOT_ENABLED, null);
        }
    }

    @Test
    void reportsResolvedStateOutsideAotModeWhenEnvironmentDoesNotMatch() {
        BootUiActivation activation = new BootUiAutoConfiguration().bootUiActivation(new MockEnvironment());
        assertThat(activation.enabled()).isFalse();
    }

    @Test
    void disabledByProductionProfileEvenWithEnabledProfile() {
        runner.withPropertyValues("spring.profiles.active=prod,dev")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiAutoConfiguration.class));
    }

    @Test
    void enabledOnOverridesProductionProfile() {
        runner.withPropertyValues("spring.profiles.active=prod", "bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasSingleBean(BootUiAutoConfiguration.class);
                    BootUiActivation activation = context.getBean(BootUiActivation.class);
                    assertThat(activation.enabled()).isTrue();
                    assertThat(activation.warnings()).isNotEmpty();
                });
    }

    @Test
    void enabledOffForcesDisabledEvenWithDevProfile() {
        runner.withPropertyValues("spring.profiles.active=dev", "bootui.enabled=OFF")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiAutoConfiguration.class));
    }

    @Test
    void invalidEnabledValueFailsClosed() {
        runner.withPropertyValues("spring.profiles.active=dev", "bootui.enabled=maybe")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiAutoConfiguration.class));
    }

    @Test
    void bindsDefaultProperties() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            BootUiProperties properties = context.getBean(BootUiProperties.class);
            assertThat(properties.getEnabled()).isEqualTo(BootUiProperties.Mode.ON);
            assertThat(properties.getPath()).isEqualTo("/bootui");
            assertThat(properties.getApiPath()).isEqualTo("/bootui/api");
            assertThat(properties.isAllowNonLocalhost()).isFalse();
            assertThat(properties.isMaskSecrets()).isTrue();
            assertThat(properties.getExposeValues()).isEqualTo(ValueExposure.MASKED);
            assertThat(properties.isShowBanner()).isTrue();
            assertThat(properties.getEnabledProfiles()).containsExactly("dev", "local");
            assertThat(properties.getDisabledProfiles()).containsExactly("prod", "production");
            assertThat(properties.getOverridesFile()).isEqualTo(".bootui/application-bootui.properties");
            assertThat(properties.getDevServices().isRestartEnabled()).isFalse();
            assertThat(properties.getDevServices().getLogTailBytes()).isEqualTo(64 * 1024);
            assertThat(properties.getCache().isClearEnabled()).isTrue();
            assertThat(properties.getHttpSessions().getMaxSessions()).isEqualTo(50);
            assertThat(properties.getCopilot().getMaxParsedSessions()).isEqualTo(100);
            assertThat(properties.getClaudeCode().getMaxParsedSessions()).isEqualTo(100);
        });
    }

    @Test
    void bindsCustomProperties() {
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.path=/admin",
                        "bootui.api-path=/admin/api",
                        "bootui.mask-secrets=false",
                        "bootui.expose-values=FULL",
                        "bootui.read-only=true",
                        "bootui.overrides-file=/tmp/bootui.properties",
                        "bootui.panels.config.enabled=false",
                        "bootui.panels.loggers.read-only=true",
                        "bootui.dev-services.restart-enabled=true",
                        "bootui.dev-services.log-tail-bytes=2048",
                        "bootui.cache.clear-enabled=false",
                        "bootui.http-exchanges.max-exchanges=2",
                        "bootui.http-sessions.max-sessions=12",
                        "bootui.vulnerabilities.osv-enabled=false",
                        "bootui.vulnerabilities.max-packages=42",
                        "bootui.vulnerabilities.max-advisories=24",
                        "bootui.copilot.max-parsed-sessions=12",
                        "bootui.claude-code.max-parsed-sessions=8")
                .run(context -> {
                    BootUiProperties properties = context.getBean(BootUiProperties.class);
                    assertThat(properties.getPath()).isEqualTo("/admin");
                    assertThat(properties.getApiPath()).isEqualTo("/admin/api");
                    assertThat(properties.isMaskSecrets()).isFalse();
                    assertThat(properties.getExposeValues()).isEqualTo(ValueExposure.FULL);
                    assertThat(properties.isReadOnly()).isTrue();
                    assertThat(properties.getOverridesFile()).isEqualTo("/tmp/bootui.properties");
                    assertThat(properties.isPanelEnabled("config")).isFalse();
                    assertThat(properties.isPanelReadOnly("loggers")).isTrue();
                    assertThat(properties.getDevServices().isRestartEnabled()).isTrue();
                    assertThat(properties.getDevServices().getLogTailBytes()).isEqualTo(2048);
                    assertThat(properties.getCache().isClearEnabled()).isFalse();
                    assertThat(properties.getHttpExchanges().getMaxExchanges()).isEqualTo(2);
                    assertThat(properties.getHttpSessions().getMaxSessions()).isEqualTo(12);
                    assertThat(properties.getVulnerabilities().isOsvEnabled()).isFalse();
                    assertThat(properties.getVulnerabilities().getMaxPackages()).isEqualTo(42);
                    assertThat(properties.getVulnerabilities().getMaxAdvisories())
                            .isEqualTo(24);
                    assertThat(properties.getGithub().isApiEnabled()).isTrue();
                    assertThat(properties.getGithub().getMaxApiCalls()).isEqualTo(17);
                    assertThat(properties.getCopilot().getMaxParsedSessions()).isEqualTo(12);
                    assertThat(properties.getClaudeCode().getMaxParsedSessions())
                            .isEqualTo(8);
                });
    }

    @Test
    void theRemovedBuffersFeedSourceFailsTheStartNamingItsReplacement() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.activity.feed-source=buffers")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .hasMessage(io.github.jdubois.bootui.engine.journal.ActivityFeedSource.BUFFERS_REMOVED));
        runner.withPropertyValues("bootui.enabled=ON", "bootui.activity.feed-source=journal")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void theJavaAgentPanelSaysWhyTheAgentIsNotClaimedWhenBootUiIsForcedOnInAProductionProfile() {
        runner.withPropertyValues("bootui.enabled=ON", "spring.profiles.active=prod")
                .run(context -> {
                    JavaAgentReport report =
                            context.getBean(JavaAgentController.class).report();
                    assertThat(report.state()).isEqualTo(JavaAgentReport.DISABLED);
                    assertThat(report.reason())
                            .contains("disabled profile 'prod'", "bootui.agent.allow-in-disabled-profiles=true");
                });
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "spring.profiles.active=prod",
                        "bootui.agent.allow-in-disabled-profiles=true")
                .run(context -> assertThat(context.getBean(JavaAgentController.class)
                                .report()
                                .state())
                        .isNotEqualTo(JavaAgentReport.DISABLED));
    }

    @Test
    void theJavaAgentPanelIsServedWithItsSetupSnippetsWhetherOrNotTheAgentIsAttached() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context).hasSingleBean(JavaAgentService.class);
            JavaAgentReport report = context.getBean(JavaAgentController.class).report();
            // The context runner runs no EnvironmentPostProcessor, so even under an attached agent nothing claims it.
            assertThat(report.state())
                    .isIn(JavaAgentReport.NOT_ATTACHED, JavaAgentReport.DORMANT, JavaAgentReport.HELD);
            assertThat(report.setup().snippets()).isNotEmpty();
        });
    }

    @Test
    void codeInventoryIsServedUnavailableWithTheAgentsReasonWithoutAClaim() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.code-inventory.max-classes=500")
                .run(context -> {
                    assertThat(context).hasSingleBean(CodeInventoryService.class);
                    assertThat(context.getBean(BootUiProperties.class)
                                    .getCodeInventory()
                                    .toSettings()
                                    .maxClasses())
                            .isEqualTo(500);
                    CodeInventoryController controller = context.getBean(CodeInventoryController.class);
                    // The context runner runs no EnvironmentPostProcessor: nothing claims the agent, so nothing
                    // records.
                    assertThat(controller.report().available()).isFalse();
                    assertThat(controller.report().unavailableReason())
                            .startsWith(JavaAgentService.INVENTORY_REQUIREMENT);
                    assertThat(controller.changes(null, null).available()).isFalse();
                    assertThat(controller.methods(null, null, null, null, null).available())
                            .isFalse();
                    assertThat(controller.dependencies(null, null, null).available())
                            .isFalse();
                    assertThat(controller.agentReport(null, null).summary().available())
                            .isFalse();
                });
    }

    @Test
    void codePathsIsServedUnavailableWithTheAgentsReasonWithoutAClaim() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context).hasSingleBean(CodePathsService.class);
            assertThat(context.getBean(CodePathsService.class).isAssemblyOnly("0000000000000001"))
                    .as("on Spring MVC only a request that started async processing is assembly only")
                    .isFalse();
            CodePathsController controller = context.getBean(CodePathsController.class);
            // The context runner runs no EnvironmentPostProcessor: nothing claims the agent, so nothing records.
            assertThat(controller.report().available()).isFalse();
            assertThat(controller.report().unavailableReason()).startsWith(JavaAgentService.CODE_PATHS_REQUIREMENT);
            assertThat(controller.route("GET /", null, null, null).available()).isFalse();
            assertThat(controller.request("0000000000000001").available()).isFalse();
            assertThat(controller.agentReport(null, null).available()).isFalse();
        });
    }

    @Test
    void requestDrivenBootUiBeansAreLazyWhileInfrastructureStaysEager() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();

            List.of(
                            AiController.class,
                            ArchitectureController.class,
                            RestApiController.class,
                            BeansController.class,
                            BootUiIndexController.class,
                            SpringCacheController.class,
                            ClaudeCodeController.class,
                            ConditionsController.class,
                            ConfigController.class,
                            CopilotController.class,
                            DataController.class,
                            FlywayController.class,
                            LiquibaseController.class,
                            VulnerabilitiesController.class,
                            DevToolsController.class,
                            GitHubController.class,
                            GraalVmController.class,
                            CracController.class,
                            LiveActivityController.class,
                            EmailController.class,
                            SqlTraceController.class,
                            RestClientTraceController.class,
                            HealthController.class,
                            DatabaseConnectionPoolsController.class,
                            HttpExchangesController.class,
                            HttpSessionsController.class,
                            HttpProbeController.class,
                            HeapDumpController.class,
                            LoggersController.class,
                            MappingsController.class,
                            LiveMemoryController.class,
                            JvmTuningController.class,
                            JavaAgentController.class,
                            CodeInventoryController.class,
                            CodePathsController.class,
                            MetricsController.class,
                            OtlpReceiverController.class,
                            OverviewController.class,
                            PanelsController.class,
                            PentestingController.class,
                            ProfileDiffController.class,
                            ScheduledController.class,
                            SecurityLogsController.class,
                            SecurityController.class,
                            SpringController.class,
                            SpringSecurityController.class,
                            StartupController.class,
                            TracesController.class,
                            ThreadDumpController.class,
                            MemoryController.class,
                            McpServerController.class,
                            DismissedRulesController.class,
                            DismissedFindingsController.class)
                    .forEach(beanType -> assertLazyBean(beanFactory, beanType));

            assertLazyBeanDefinition(beanFactory, "bootUiConfigOverrideService");
            assertLazyBeanDefinition(beanFactory, "bootUiDevToolsBridge");
            assertLazyBeanDefinition(beanFactory, "bootUiOtlpSpanDecoder");
            assertLazyBeanDefinition(beanFactory, "bootUiThreadDumpService");
            assertLazyBeanDefinition(beanFactory, "bootUiHeapDumpService");
            assertLazyBeanDefinition(beanFactory, "bootUiJavaAgentService");
            assertLazyBeanDefinition(beanFactory, "bootUiCodeInventoryService");
            assertLazyBeanDefinition(beanFactory, "bootUiCodePathsService");

            assertEagerBean(beanFactory, BootUiActivation.class);
            assertEagerBean(beanFactory, DevServicesController.class);
            assertEagerBean(beanFactory, LocalhostOnlyFilter.class);
            assertEagerBean(beanFactory, LogTailController.class);
            assertEagerBean(beanFactory, PanelAccessFilter.class);
            assertEagerBean(beanFactory, SecurityHeadersFilter.class);
        });
    }

    @Test
    void lazyControllersKeepTheirRequestMappingsRegistered() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        BootUiAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
                    String overviewBeanName = singleBeanName(beanFactory, OverviewController.class);

                    RequestMappingHandlerMapping handlerMapping = context.getBean(RequestMappingHandlerMapping.class);

                    assertThat(handlerMapping.getHandlerMethods().keySet())
                            .anySatisfy(mappingInfo ->
                                    assertThat(mappingInfo.getPatternValues()).contains("/bootui/api/overview"));
                    assertThat(beanFactory.containsSingleton(overviewBeanName)).isFalse();
                });
    }

    @Test
    void registersBootUiResourceHandlerByDefault() {
        webMvcRunner().withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context).hasSingleBean(BootUiStaticResourceConfigurer.class);
            assertThat(bootUiResourcePatterns(context)).contains("/bootui/**");
        });
    }

    @Test
    void servesBootUiAssetsEvenWhenDefaultResourceMappingsDisabled() {
        webMvcRunner()
                .withPropertyValues("bootui.enabled=ON", "spring.web.resources.add-mappings=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(BootUiStaticResourceConfigurer.class);
                    // Spring Boot drops its default "/**" handler, but BootUI still registers its own,
                    // so the SPA shell is actually served from the classpath rather than returning 404.
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup(
                                    (WebApplicationContext) context.getSourceApplicationContext())
                            .build();
                    mvc.perform(get("/bootui/index.html"))
                            .andExpect(status().isOk())
                            .andExpect(content().string(containsString("bootui-test-index")));
                });
    }

    @Test
    void isolatesBootUiJsonFromHostPolymorphicTyping() {
        webMvcRunnerWithJackson()
                .withUserConfiguration(PolymorphicMapperConfiguration.class)
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup(
                                    (WebApplicationContext) context.getSourceApplicationContext())
                            .build();

                    mvc.perform(get("/host/payload"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.values[0]").value("java.util.ImmutableCollections$List12"));
                    mvc.perform(get("/bootui/api/overview"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.activeProfiles").isArray())
                            .andExpect(jsonPath("$.activeProfiles").isEmpty())
                            .andExpect(jsonPath("$.defaultProfiles").isArray());
                    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                    "/bootui/api/spring/scan"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.severityCounts").isArray())
                            .andExpect(jsonPath("$.severityCounts[0].severity").value("CRITICAL"))
                            .andExpect(jsonPath("$.results").isArray())
                            .andExpect(jsonPath("$.scan.rulesEvaluated").isNumber());
                });
    }

    @Test
    void isolatesJsonAtCustomBootUiApiPath() {
        webMvcRunnerWithJackson()
                .withUserConfiguration(PolymorphicMapperConfiguration.class)
                .withPropertyValues("bootui.enabled=ON", "bootui.api-path=/internal/console")
                .run(context -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup(
                                    (WebApplicationContext) context.getSourceApplicationContext())
                            .build();

                    mvc.perform(get("/internal/console/overview"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.activeProfiles").isArray())
                            .andExpect(jsonPath("$.activeProfiles").isEmpty());
                });
    }

    @Test
    void doesNotRegisterStaticResourceConfigurerWhenInactive() {
        runner.run(context -> assertThat(context).doesNotHaveBean(BootUiStaticResourceConfigurer.class));
    }

    @Test
    void loggersPanelGatesClosedAndServesEmptyWhenLoggersEndpointClassAbsent() {
        // Simulates an Actuator-less application: the LoggersEndpoint type is removed from the classpath.
        // The always-active engine LoggersService must stay wired (B1) while the actuator-typed
        // SpringLoggerProvider is gated off, and the panels manifest must not fail to classload on the
        // (now neutralized) LoggersEndpoint reference in PanelsController (B2).
        webMvcRunner()
                .withClassLoader(new FilteredClassLoader("org.springframework.boot.actuate.logging.LoggersEndpoint"))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    assertThat(context).doesNotHaveBean(SpringLoggerProvider.class);
                    assertThat(context).hasSingleBean(LoggersService.class);

                    MockMvc mvc = MockMvcBuilders.webAppContextSetup(
                                    (WebApplicationContext) context.getSourceApplicationContext())
                            .build();
                    // B2: the panels manifest renders and gates the loggers panel closed.
                    mvc.perform(get("/bootui/api/panels"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath(
                                    "$.panels[?(@.id=='loggers')].available", org.hamcrest.Matchers.hasItem(false)));
                    // B1: the loggers endpoint itself serves a stable empty report rather than failing.
                    mvc.perform(get("/bootui/api/loggers"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.loggers").isEmpty())
                            .andExpect(jsonPath("$.availableLevels").isEmpty());
                });
    }

    private static WebApplicationContextRunner webMvcRunner() {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        BootUiAutoConfiguration.class));
    }

    private static WebApplicationContextRunner webMvcRunnerWithJackson() {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        JacksonAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        BootUiAutoConfiguration.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class PolymorphicMapperConfiguration implements WebMvcConfigurer {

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

        @Override
        public void configureMessageConverters(
                org.springframework.http.converter.HttpMessageConverters.ServerBuilder builder) {
            builder.withJsonConverter(
                    new org.springframework.http.converter.json.JacksonJsonHttpMessageConverter(jsonMapper()));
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

    private static java.util.Set<String> bootUiResourcePatterns(
            org.springframework.context.ApplicationContext context) {
        SimpleUrlHandlerMapping mapping = (SimpleUrlHandlerMapping) context.getBean("resourceHandlerMapping");
        return mapping.getUrlMap().keySet();
    }

    @Test
    void lazyControllersCanBeInstantiated() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            // Importing a controller with multiple constructors but no @Autowired marker leaves the
            // container unable to pick one, which only surfaces when the lazy bean is first used.
            assertThat(context.getBean(HeapDumpController.class)).isNotNull();
        });
    }

    @Test
    void copilotAndClaudeCodeSessionStoresAreLazy(@TempDir Path tempDir) {
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.copilot.enabled=ON",
                        "bootui.copilot.session-state-dir=" + tempDir.resolve("copilot"),
                        "bootui.claude-code.enabled=ON",
                        "bootui.claude-code.session-state-dir=" + tempDir.resolve("claude"))
                .run(context -> {
                    var beanFactory = context.getBeanFactory();
                    assertThat(beanFactory
                                    .getBeanDefinition("bootUiCopilotSessionStore")
                                    .isLazyInit())
                            .isTrue();
                    assertThat(beanFactory
                                    .getBeanDefinition("bootUiClaudeCodeSessionStore")
                                    .isLazyInit())
                            .isTrue();
                    assertThat(beanFactory.containsSingleton("bootUiCopilotSessionStore"))
                            .isFalse();
                    assertThat(beanFactory.containsSingleton("bootUiClaudeCodeSessionStore"))
                            .isFalse();

                    context.getBean(CopilotController.class).dashboard();
                    assertThat(beanFactory.containsSingleton("bootUiCopilotSessionStore"))
                            .isTrue();
                    assertThat(beanFactory.containsSingleton("bootUiClaudeCodeSessionStore"))
                            .isFalse();

                    context.getBean(ClaudeCodeController.class).dashboard();
                    assertThat(beanFactory.containsSingleton("bootUiClaudeCodeSessionStore"))
                            .isTrue();
                });
    }

    @Test
    void dismissedRulesStoreLivesNextToTheConfiguredOverridesFile(@TempDir Path tempDir) {
        // Documented in docs/setup/environments.md: relocating bootui.overrides-file onto a mounted
        // volume must move the advisor dismissals with it, or a container rebuild resets them.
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
    void auditAutoConfigurationCreatesListenersFromBootUiRepository() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class, AuditAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(AuditEventRepository.class)
                        .hasSingleBean(AuditListener.class)
                        .hasSingleBean(AuthenticationAuditListener.class)
                        .hasSingleBean(AuthorizationAuditListener.class));
    }

    @Test
    void auditEventRepositoryBacksOffWhenHostProvidesOne() {
        InMemoryAuditEventRepository hostRepository = new InMemoryAuditEventRepository();

        runner.withBean(AuditEventRepository.class, () -> hostRepository)
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasSingleBean(AuditEventRepository.class);
                    assertThat(context.getBean(AuditEventRepository.class)).isSameAs(hostRepository);
                    assertThat(context.getBeanNamesForType(AuditEventRepository.class))
                            .doesNotContain("bootUiAuditEventRepository");
                });
    }

    @Test
    void disabledSecurityLogsPanelDoesNotCreateAuditEventRepository() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.panels.security-logs.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(AuditEventRepository.class));
    }

    @Test
    void missingSpringSecurityCoreDoesNotCreateAuditEventRepository() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class, AuditAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader(
                        "org.springframework.security.authentication.event.AbstractAuthenticationEvent"))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context.getStartupFailure()).isNull();
                    assertThat(context).doesNotHaveBean(AuditEventRepository.class);
                });
    }

    @Test
    void disabledSpringBootAuditEventsDoesNotCreateAuditEventRepository() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class, AuditAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON", "management.auditevents.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(AuditEventRepository.class)
                        .doesNotHaveBean(AuditListener.class)
                        .doesNotHaveBean(AuthenticationAuditListener.class)
                        .doesNotHaveBean(AuthorizationAuditListener.class));
    }

    @Test
    void httpExchangeRepositoryUsesConfiguredCapacity() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.http-exchanges.max-exchanges=2")
                .run(context -> {
                    HttpExchangeRepository repository = context.getBean(HttpExchangeRepository.class);

                    repository.add(exchange("/one"));
                    repository.add(exchange("/two"));
                    repository.add(exchange("/three"));

                    assertThat(repository.findAll()).hasSize(2);
                    assertThat(repository.findAll())
                            .extracting(
                                    exchange -> exchange.getRequest().getUri().getPath())
                            .containsExactly("/three", "/two");
                });
    }

    @Test
    void bootUiOwnsTheFallbackHttpExchangeRepositoryAndKeepsItsOwnRequestsOutOfApplicationSlots() {
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.http-exchanges.max-exchanges=2",
                        "bootui.http-exchanges.reserved-share-percent=50",
                        "bootui.activity.request-slow-threshold-ms=250")
                .run(context -> {
                    HttpExchangeRepository repository = context.getBean(HttpExchangeRepository.class);
                    assertThat(repository).isInstanceOf(BootUiHttpExchangeRepository.class);
                    HttpExchangesFilter filter =
                            context.getBean("bootUiHttpExchangesFilter", HttpExchangesFilter.class);
                    assertThat(filter).isInstanceOf(BootUiHttpExchangesFilter.class);

                    for (String path : List.of("/one", "/bootui/api/http-exchanges", "/two", "/bootui/index.html")) {
                        filter.doFilter(
                                new MockHttpServletRequest("GET", path),
                                new MockHttpServletResponse(),
                                new MockFilterChain());
                    }

                    assertThat(repository.findAll())
                            .extracting(
                                    exchange -> exchange.getRequest().getUri().getPath())
                            .containsExactly("/two", "/one");
                    HttpExchangesReport report =
                            context.getBean(HttpExchangesController.class).exchanges(null, null, null, null, null);
                    assertThat(report.hiddenSelf()).isZero();
                    assertThat(report.retention()).isEqualTo(new CaptureRetentionDto(false, 2, 1, 2, 0, 0L, 250L));
                    assertThat(context.getBean(HttpExchangeTraceRegistry.class))
                            .extracting("buffer")
                            .extracting("capacity", "reservedCapacity")
                            .containsExactly(4, 2);
                });
    }

    @Test
    void applicationHttpExchangesFilterKeepsBackOffAndMarksRetentionApplicationManaged() {
        runner.withUserConfiguration(ApplicationHttpExchangesFilterConfiguration.class)
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasSingleBean(HttpExchangesFilter.class);
                    assertThat(context).doesNotHaveBean("bootUiHttpExchangesFilter");
                    BootUiHttpExchangeRepository repository =
                            (BootUiHttpExchangeRepository) context.getBean(HttpExchangeRepository.class);
                    assertThat(repository.ownsRetention()).isFalse();

                    repository.add(exchange("/bootui/api/panels"));
                    HttpExchangesReport report =
                            context.getBean(HttpExchangesController.class).exchanges(null, null, null, null, null);
                    assertThat(report.retention()).isEqualTo(CaptureRetentionDto.applicationManaged(1));
                    assertThat(report.recorded()).isEqualTo(1);
                    assertThat(report.hiddenSelf()).isEqualTo(1);
                });
    }

    @Test
    void slowClassificationIsOffWhenTimeTakenIsNotRecorded() {
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "management.httpexchanges.recording.include=request-headers,response-headers")
                .run(context -> {
                    BootUiHttpExchangeRepository repository =
                            (BootUiHttpExchangeRepository) context.getBean(HttpExchangeRepository.class);
                    assertThat(repository.retention(repository.snapshot()).slowThresholdMillis())
                            .isZero();
                    // The trace side-registry classifies with the same threshold, so a slow success is routine in
                    // both buffers.
                    RequestCorrelationFilter filter = (RequestCorrelationFilter)
                            context.getBean("bootUiRequestCorrelationFilterRegistration", FilterRegistrationBean.class)
                                    .getFilter();
                    assertThat(filter).extracting("requestSlowThresholdMs").isEqualTo(0L);
                });
    }

    @Test
    void disabledRecordingKeepsBootUiRetention() {
        runner.withPropertyValues("bootui.enabled=ON", "management.httpexchanges.recording.enabled=false")
                .run(context -> assertThat(
                                ((BootUiHttpExchangeRepository) context.getBean(HttpExchangeRepository.class))
                                        .ownsRetention())
                        .isTrue());
    }

    @Test
    void requestCorrelationFilterExposesRequestIdHeaderByDefaultAndCanBeDisabled() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            RequestCorrelationFilter filter = (RequestCorrelationFilter)
                    context.getBean("bootUiRequestCorrelationFilterRegistration", FilterRegistrationBean.class)
                            .getFilter();
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", "/api/orders"), response, (req, res) -> {});
            assertThat(response.getHeader("X-BootUI-Request-Id")).matches("[0-9a-f]{16}");
        });
        runner.withPropertyValues("bootui.enabled=ON", "bootui.http-exchanges.expose-request-id-header=false")
                .run(context -> {
                    RequestCorrelationFilter filter = (RequestCorrelationFilter)
                            context.getBean("bootUiRequestCorrelationFilterRegistration", FilterRegistrationBean.class)
                                    .getFilter();
                    MockHttpServletResponse response = new MockHttpServletResponse();
                    filter.doFilter(new MockHttpServletRequest("GET", "/api/orders"), response, (req, res) -> {});
                    assertThat(response.getHeader("X-BootUI-Request-Id")).isNull();
                });
    }

    @Test
    void traceRecordersReserveTheDefaultOrConfiguredShareOfTheirBuffers() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context.getBean(io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.class)
                            .getReservedCapacity())
                    .isEqualTo(50);
            assertThat(context.getBean(RestClientTraceRecorder.class).getReservedCapacity())
                    .isEqualTo(50);
        });
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "bootui.sql-trace.reserved-share-percent=10",
                        "bootui.rest-client-trace.reserved-share-percent=0")
                .run(context -> {
                    assertThat(context.getBean(io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.class)
                                    .getReservedCapacity())
                            .isEqualTo(20);
                    assertThat(context.getBean(RestClientTraceRecorder.class).getReservedCapacity())
                            .isZero();
                });
    }

    @Test
    void httpExchangesFilterRunsBeforeSpringSecurityFilterOrder() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            HttpExchangesFilter filter = context.getBean(HttpExchangesFilter.class);

            assertThat(filter.getOrder()).isEqualTo(OrderedFilter.REQUEST_WRAPPER_FILTER_MAX_ORDER - 101);
        });
    }

    @Test
    void disabledSpringBootHttpExchangeRecordingDoesNotCreateFilter() {
        runner.withPropertyValues("bootui.enabled=ON", "management.httpexchanges.recording.enabled=false")
                .run(context -> assertThat(context)
                        .hasSingleBean(HttpExchangeRepository.class)
                        .doesNotHaveBean(HttpExchangesFilter.class));
    }

    @Test
    void disabledHttpExchangesPanelDoesNotCreateRecordingRepository() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.panels.http-exchanges.enabled=false")
                .run(context -> assertThat(context)
                        .doesNotHaveBean(HttpExchangeRepository.class)
                        .doesNotHaveBean(HttpExchangesFilter.class));
    }

    @Test
    void backsOffWhenApplicationContributesItsOwnHttpExchangeRepositoryFromLaterAutoConfiguration() {
        runner.withConfiguration(AutoConfigurations.of(ApplicationHttpExchangeRepositoryAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(HttpExchangeRepository.class);
                    assertThat(context.getBeanNamesForType(HttpExchangeRepository.class))
                            .containsExactly("applicationHttpExchangeRepository");
                    assertThat(context).hasSingleBean(HttpExchangesFilter.class);
                    assertThat(context.getBean(HttpExchangesFilter.class))
                            .extracting("repository")
                            .isSameAs(context.getBean(HttpExchangeRepository.class));
                    assertThat(context.getBean(HttpExchangesController.class)
                                    .exchanges(null, null, null, null, null)
                                    .retention())
                            .isEqualTo(CaptureRetentionDto.applicationManaged(0));
                });
    }

    @Test
    void optionalClasspathPanelsAreRegisteredWhenDependenciesArePresent() {
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(SpringCacheController.class)
                        .hasSingleBean(DataController.class)
                        .hasSingleBean(DatabaseConnectionPoolsController.class)
                        .hasSingleBean(HttpSessionsController.class)
                        .hasSingleBean(LogTailController.class)
                        .hasSingleBean(ScheduledController.class)
                        .hasSingleBean(SecurityLogsController.class)
                        .hasSingleBean(SpringSecurityController.class));
    }

    @Test
    void skipsSpringDataPanelWhenSpringDataRepositoryMetadataIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.data.repository.core.support"))
                .run(context -> assertThat(context).doesNotHaveBean(DataController.class));
    }

    @Test
    void skipsHikariPanelWhenHikariCpIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("com.zaxxer.hikari.HikariDataSource"))
                .run(context -> assertThat(context).doesNotHaveBean(DatabaseConnectionPoolsController.class));
    }

    @Test
    void skipsHttpSessionsPanelWhenTomcatIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.boot.tomcat.TomcatWebServer"))
                .run(context -> assertThat(context).doesNotHaveBean(HttpSessionsController.class));
    }

    @Test
    void restClientCustomizersAreRegisteredWhenDependenciesArePresent() {
        runner.withPropertyValues("bootui.enabled=ON")
                .run(context -> assertThat(context)
                        .hasSingleBean(RestClientCustomizer.class)
                        .hasSingleBean(RestTemplateCustomizer.class)
                        .hasSingleBean(WebClientCustomizer.class));
    }

    @Test
    void skipsRestClientAndRestTemplateCustomizersWhenRestClientCustomizerIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.boot.restclient.RestClientCustomizer"))
                .run(context -> assertThat(context)
                        .doesNotHaveBean(RestClientCustomizer.class)
                        .doesNotHaveBean(RestTemplateCustomizer.class));
    }

    @Test
    void skipsWebClientCustomizerWhenWebClientCustomizerIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.boot.webclient.WebClientCustomizer"))
                .run(context -> assertThat(context).doesNotHaveBean(WebClientCustomizer.class));
    }

    @Test
    void restTemplateCustomizerAttachesInterceptorWhenRecorderIsEnabled() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            RestTemplateCustomizer customizer = context.getBean(RestTemplateCustomizer.class);
            RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);
            RestTemplate restTemplate = new RestTemplate();

            customizer.customize(restTemplate);

            assertThat(restTemplate.getInterceptors()).singleElement().isInstanceOf(RestClientTraceInterceptor.class);
            assertThat(recorder.clientTypes()).contains("RestTemplate");
        });
    }

    @Test
    void restTemplateCustomizerDoesNotAttachInterceptorWhenDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.rest-client-trace.enabled=false")
                .run(context -> {
                    RestTemplateCustomizer customizer = context.getBean(RestTemplateCustomizer.class);
                    RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);
                    RestTemplate restTemplate = new RestTemplate();

                    customizer.customize(restTemplate);

                    assertThat(restTemplate.getInterceptors()).isEmpty();
                    assertThat(recorder.clientTypes()).doesNotContain("RestTemplate");
                });
    }

    @Test
    void restClientCustomizerRegistersClientTypeWhenRecorderIsEnabled() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            RestClientCustomizer customizer = context.getBean(RestClientCustomizer.class);
            RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);

            customizer.customize(RestClient.builder());

            assertThat(recorder.clientTypes()).contains("RestClient");
        });
    }

    @Test
    void restClientCustomizerDoesNotRegisterClientTypeWhenDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.rest-client-trace.enabled=false")
                .run(context -> {
                    RestClientCustomizer customizer = context.getBean(RestClientCustomizer.class);
                    RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);

                    customizer.customize(RestClient.builder());

                    assertThat(recorder.clientTypes()).doesNotContain("RestClient");
                });
    }

    @Test
    void webClientCustomizerRegistersClientTypeWhenRecorderIsEnabled() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            WebClientCustomizer customizer = context.getBean(WebClientCustomizer.class);
            RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);

            customizer.customize(WebClient.builder());

            assertThat(recorder.clientTypes()).contains("WebClient");
        });
    }

    @Test
    void webClientCustomizerDoesNotRegisterClientTypeWhenDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.rest-client-trace.enabled=false")
                .run(context -> {
                    WebClientCustomizer customizer = context.getBean(WebClientCustomizer.class);
                    RestClientTraceRecorder recorder = context.getBean(RestClientTraceRecorder.class);

                    customizer.customize(WebClient.builder());

                    assertThat(recorder.clientTypes()).doesNotContain("WebClient");
                });
    }

    @Test
    void skipsBootUiSpanExporterWhenTelemetryIsDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.telemetry.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiSpanExporter.class));
    }

    @Test
    void skipsBootUiSpanExporterWhenTracesPanelIsDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.panels.traces.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(BootUiSpanExporter.class));
    }

    @Test
    void skipsBootUiSpanExporterWhenOpenTelemetrySdkIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("io.opentelemetry.sdk.trace.export"))
                .run(context -> assertThat(context).doesNotHaveBean("bootUiSpanExporter"));
    }

    @Test
    void registersSpanEnrichmentBeansWithTheExporter() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context).hasBean("bootUiIdentitySpanProcessor");
            assertThat(context).hasBean("bootUiSpanEnricher");
            assertThat(context).hasBean("bootUiSpanEnricherInstaller");
        });
    }

    @Test
    void skipsSpanEnrichmentBeansWhenTelemetryIsDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.telemetry.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("bootUiIdentitySpanProcessor");
                    assertThat(context).doesNotHaveBean("bootUiSpanEnricher");
                    assertThat(context).doesNotHaveBean("bootUiSpanEnricherInstaller");
                });
    }

    @Test
    void skipsSpanEnrichmentBeansWhenTracesPanelIsDisabled() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.panels.traces.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("bootUiIdentitySpanProcessor");
                    assertThat(context).doesNotHaveBean("bootUiSpanEnricher");
                });
    }

    @Test
    void skipsLogTailPanelWhenLogbackIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("ch.qos.logback.classic"))
                .run(context -> assertThat(context).doesNotHaveBean(LogTailController.class));
    }

    @Test
    void skipsScheduledPanelWhenSchedulingInfrastructureIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.scheduling.config.ScheduledTaskHolder"))
                .run(context -> assertThat(context).doesNotHaveBean(ScheduledController.class));
    }

    @Test
    void skipsSpringSecurityPanelWhenSpringSecurityWebIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.security.web.FilterChainProxy"))
                .run(context -> assertThat(context).doesNotHaveBean(SpringSecurityController.class));
    }

    @Test
    void exposesStaticSecurityAdvisorWhenSpringSecurityIsMissing() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withClassLoader(new FilteredClassLoader("org.springframework.security.web.FilterChainProxy"))
                .run(context -> {
                    assertThat(context)
                            .hasNotFailed()
                            .hasSingleBean(StaticSecurityController.class)
                            .hasSingleBean(SecurityAdvisorOperations.class)
                            .doesNotHaveBean(SecurityController.class);
                    assertThat(context.getBean(BootUiMcpTools.class).tools())
                            .extracting("name")
                            .contains("security_scan", "get_security_report", "get_security_rule_violations");
                });
    }

    private static void assertLazyBean(ConfigurableListableBeanFactory beanFactory, Class<?> beanType) {
        String beanName = singleBeanName(beanFactory, beanType);
        assertLazyBeanDefinition(beanFactory, beanName);
        assertThat(beanFactory.containsSingleton(beanName)).isFalse();
    }

    private static void assertEagerBean(ConfigurableListableBeanFactory beanFactory, Class<?> beanType) {
        String beanName = singleBeanName(beanFactory, beanType);
        assertThat(beanFactory.getBeanDefinition(beanName).isLazyInit()).isFalse();
        assertThat(beanFactory.containsSingleton(beanName)).isTrue();
    }

    private static void assertLazyBeanDefinition(ConfigurableListableBeanFactory beanFactory, String beanName) {
        assertThat(beanFactory.getBeanDefinition(beanName).isLazyInit()).isTrue();
        assertThat(beanFactory.containsSingleton(beanName)).isFalse();
    }

    private static String singleBeanName(ConfigurableListableBeanFactory beanFactory, Class<?> beanType) {
        String[] beanNames = beanFactory.getBeanNamesForType(beanType, false, false);
        assertThat(beanNames).hasSize(1);
        return beanNames[0];
    }

    private static HttpExchange exchange(String path) {
        return new HttpExchange(
                Instant.parse("2026-06-03T09:15:00Z"),
                new HttpExchange.Request(URI.create("http://localhost" + path), "127.0.0.1", "GET", Map.of()),
                new HttpExchange.Response(200, Map.of()),
                null,
                null,
                Duration.ofMillis(1));
    }

    @Configuration(proxyBeanMethods = false)
    static class ApplicationHttpExchangesFilterConfiguration {

        @Bean
        HttpExchangesFilter applicationHttpExchangesFilter(HttpExchangeRepository repository) {
            return new HttpExchangesFilter(repository, java.util.Set.of());
        }
    }

    @AutoConfiguration(after = BootUiAutoConfiguration.class)
    static class ApplicationHttpExchangeRepositoryAutoConfiguration {

        @Bean
        HttpExchangeRepository applicationHttpExchangeRepository() {
            return new InMemoryHttpExchangeRepository();
        }
    }
}
