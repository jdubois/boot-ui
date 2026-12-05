package io.github.jdubois.bootui.autoconfigure.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.spring.SpringModel.BeanRef;
import io.github.jdubois.bootui.core.dto.SpringReport;
import io.github.jdubois.bootui.core.dto.SpringRuleResultDto;
import io.github.jdubois.bootui.core.dto.SpringSeverityCountDto;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.tomcat.reactive.TomcatReactiveWebServerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

class SpringScannerTests {

    private static final int RULE_COUNT = 46;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-06T10:00:00Z"), ZoneOffset.UTC);
    private final ApplicationContextRunner taskRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class));

    @Test
    void initialReportIsNotScanned() {
        SpringContext context = cleanContext(new MockEnvironment());
        SpringScanner scanner = new SpringScanner(context, CLOCK);

        SpringReport report = scanner.initialReport();

        assertThat(report.scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(report.violationsFound()).isZero();
        assertThat(report.results()).isEmpty();
        assertThat(report.scan().scannedAt()).isNull();
    }

    @Test
    void scanReportsFindingsAcrossCategories() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.main.allow-bean-definition-overriding", "true")
                .withProperty("spring.main.allow-circular-references", "true")
                .withProperty("debug", "true")
                .withProperty("server.shutdown", "immediate");
        // No active profile, DevTools on the classpath, virtual threads unsupported.
        SpringContext context = SpringContext.builder(environment)
                .virtualThreadsSupported(false)
                .beanDefinitionCount(120)
                .objectMappers(List.of(new BeanRef("objectMapper", false)))
                .dataSources(List.of(new BeanRef("dataSource", false)))
                .devToolsPresent(true)
                .observations(SpringRulesTests.facts(java.util.Map.of(
                        SpringObservations.Fact.OVERRIDING,
                        true,
                        SpringObservations.Fact.CIRCULAR,
                        true,
                        SpringObservations.Fact.BOOT_WEB_SERVER,
                        true)))
                .build();
        SpringScanner scanner = new SpringScanner(context, CLOCK);

        SpringReport report = scanner.scan();

        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.componentsAnalyzed()).isEqualTo(120);
        assertThat(report.evidence().usable()).isTrue();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.evidence().limitations()).isNotEmpty();
        assertThat(report.rulesEvaluated()).isEqualTo(RULE_COUNT);
        assertThat(report.violationsFound())
                .isPositive()
                .isEqualTo(report.results().size());
        assertThat(report.results())
                .extracting(SpringRuleResultDto::id)
                .contains(
                        "SPRING-WIRING-001",
                        "SPRING-WIRING-002",
                        "SPRING-CONFIG-002",
                        "SPRING-WEB-001",
                        "SPRING-WEB-002")
                .doesNotContainAnyElementsOf(SpringScanner.RETIRED_RULE_IDS);
        // Every reported result is a violation, and severity counts include every concrete finding.
        assertThat(report.results())
                .allSatisfy(result -> assertThat(result.status()).isEqualTo("VIOLATION"));
        assertThat(report.severityCounts().stream()
                        .mapToInt(SpringSeverityCountDto::count)
                        .sum())
                .isEqualTo(report.results().stream()
                        .mapToInt(SpringRuleResultDto::violationCount)
                        .sum());
        // The severity histogram leads with CRITICAL so promoted rules sort and count correctly.
        assertThat(report.severityCounts())
                .extracting(SpringSeverityCountDto::severity)
                .containsExactly("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO");
        assertThat(report.inspected()).isNotEmpty();
    }

    @Test
    void scanReportsNoFindingsForAWellConfiguredContext() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        environment.withProperty("server.compression.enabled", "true");
        environment.withProperty("server.shutdown", "graceful");
        environment.withProperty("server.http2.enabled", "true");
        environment.withProperty("spring.application.name", "sample");
        environment.withProperty("server.request.header.forwarded.strategy", "framework");
        SpringContext context = cleanContext(environment);
        SpringScanner scanner = new SpringScanner(context, CLOCK);

        SpringReport report = scanner.scan();

        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.rulesEvaluated()).isEqualTo(RULE_COUNT);
        assertThat(report.violationsFound()).isZero();
        assertThat(report.results()).isEmpty();
        assertThat(report.severityCounts())
                .allSatisfy(count -> assertThat(count.count()).isZero());
    }

    @Test
    void tomcatFactoryTypeAloneDoesNotProveExecutorCustomization() {
        assertTomcatFactoryTriggersThreadCapRule(TomcatServletWebServerFactory.class, false);
        assertTomcatFactoryTriggersThreadCapRule(TomcatReactiveWebServerFactory.class, true);
    }

    @Test
    void scannerRecognizesBootAndExceptionOnlyAsyncConfigurers() {
        taskRunner.withUserConfiguration(AsyncEnabledConfiguration.class).run(context -> {
            assertThat(context.getBeanFactory()
                            .containsBeanDefinition(
                                    "org.springframework.scheduling.config.internalAsyncAnnotationProcessor"))
                    .isTrue();
            assertThat(context).hasBean("applicationTaskExecutor");
            SpringReport report =
                    new SpringScanner(context.getBeanFactory(), context.getEnvironment(), false, CLOCK).scan();

            assertThat(report.results()).extracting(SpringRuleResultDto::id).doesNotContain("SPRING-PERF-003");
        });
        taskRunner
                .withUserConfiguration(ExceptionOnlyAsyncConfigurerConfiguration.class)
                .run(context -> {
                    SpringReport report =
                            new SpringScanner(context.getBeanFactory(), context.getEnvironment(), false, CLOCK).scan();

                    assertThat(report.results())
                            .extracting(SpringRuleResultDto::id)
                            .doesNotContain("SPRING-PERF-003", "SPRING-PERF-006");
                });
    }

    @Test
    void scannerRecognizesSchedulingAnnotationProcessor() {
        new ApplicationContextRunner()
                .withUserConfiguration(SchedulingEnabledConfiguration.class)
                .run(context -> {
                    assertThat(
                                    context.getBeanFactory()
                                            .containsBeanDefinition(
                                                    "org.springframework.scheduling.config.internalScheduledAnnotationProcessor"))
                            .isTrue();
                    SpringReport report =
                            new SpringScanner(context.getBeanFactory(), context.getEnvironment(), false, CLOCK).scan();

                    assertThat(report.results())
                            .extracting(SpringRuleResultDto::id)
                            .doesNotContain("SPRING-PERF-005");
                });
    }

    @Test
    void applyDismissalsReturnsTheSameReportWhenNothingIsDismissed() {
        SpringScanner scanner = new SpringScanner(findingContext(), CLOCK);
        SpringReport report = scanner.scan();

        assertThat(scanner.applyDismissals(report, Set.of())).isSameAs(report);
        assertThat(scanner.applyDismissals(report, null)).isSameAs(report);
        assertThat(scanner.applyDismissals(null, Set.of("SPRING-WEB-001"))).isNull();
    }

    @Test
    void schedulingReviewDismissalDoesNotSilenceHighInfrastructureFindings() {
        var context = SpringContext.builder(new MockEnvironment())
                .beanDefinitionCount(2)
                .dormantInfrastructureBeans(List.of("service: @Async infrastructure is absent"))
                .dormantSchedulingBeans(List.of("tasks: scheduling infrastructure is absent"))
                .observations(SpringRulesTests.facts(java.util.Map.of()))
                .build();
        var scanner = new SpringScanner(context, CLOCK);
        var report = scanner.scan();
        assertThat(report.results())
                .filteredOn(result -> result.id().equals("SPRING-WIRING-011"))
                .singleElement()
                .satisfies(result -> assertThat(result.severity()).isEqualTo("HIGH"));
        assertThat(report.results())
                .filteredOn(result -> result.id().equals("SPRING-WIRING-012"))
                .singleElement()
                .satisfies(result -> assertThat(result.severity()).isEqualTo("MEDIUM"));
        var dismissed = scanner.applyDismissals(report, Set.of("SPRING-WIRING-012"));
        assertThat(dismissed.results())
                .filteredOn(SpringRuleResultDto::dismissed)
                .extracting(SpringRuleResultDto::id)
                .containsExactly("SPRING-WIRING-012");
        assertThat(dismissed.severityCounts())
                .filteredOn(count -> count.severity().equals("HIGH"))
                .singleElement()
                .satisfies(count -> assertThat(count.count()).isOne());
        var oldDismissal = scanner.applyDismissals(report, Set.of("SPRING-WIRING-011"));
        assertThat(oldDismissal.results())
                .filteredOn(SpringRuleResultDto::dismissed)
                .extracting(SpringRuleResultDto::id)
                .containsExactly("SPRING-WIRING-011");
        assertThat(oldDismissal.results())
                .filteredOn(result -> result.id().equals("SPRING-WIRING-012"))
                .singleElement()
                .satisfies(result -> assertThat(result.dismissed()).isFalse());
        assertThat(dismissed.evidence()).isEqualTo(report.evidence());
    }

    @Test
    void schedulingFindingLimitDoesNotConsumeTheHighInfrastructureFindingBudget() {
        var factory = new DefaultListableBeanFactory();
        for (int i = 0; i < 26; i++) {
            var scheduled =
                    new RootBeanDefinition(app.advisoraudit.ApplicationFixtures.SchedulingReviewTasks.class, () -> {
                        throw new AssertionError("must not instantiate lazy scheduled tasks");
                    });
            scheduled.setLazyInit(true);
            factory.registerBeanDefinition("scheduledTasks" + i, scheduled);
        }
        var async = new RootBeanDefinition(app.advisoraudit.ApplicationFixtures.AnnotatedAsyncInterface.class, () -> {
            throw new AssertionError("must not instantiate lazy async declaration");
        });
        async.setLazyInit(true);
        factory.registerBeanDefinition("asyncBean", async);

        var report = new SpringScanner(factory, new MockEnvironment(), false, CLOCK).scan();

        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.results())
                .filteredOn(result -> result.id().equals("SPRING-WIRING-012"))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.severity()).isEqualTo("MEDIUM");
                    assertThat(result.violationCount()).isEqualTo(50);
                    assertThat(result.sampleViolations())
                            .hasSize(10)
                            .allSatisfy(detail -> assertThat(detail)
                                    .contains(
                                            "scheduledTasks",
                                            "@Scheduled/@Schedules",
                                            "review whether intentionally disabled")
                                    .doesNotContain("@Async"));
                });
        assertThat(report.results())
                .filteredOn(result -> result.id().equals("SPRING-WIRING-011"))
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.severity()).isEqualTo("HIGH");
                    assertThat(result.violationCount()).isOne();
                    assertThat(result.sampleViolations())
                            .singleElement()
                            .asString()
                            .contains("asyncBean", "runAsync", "@Async")
                            .doesNotContain("@Scheduled");
                });
        assertThat(report.evidence().usable()).isTrue();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.evidence().limitations()).isNotEmpty();
        assertThat(factory.containsSingleton("asyncBean")).isFalse();
        for (int i = 0; i < 26; i++) {
            assertThat(factory.containsSingleton("scheduledTasks" + i)).isFalse();
        }
    }

    @Test
    void applyDismissalsFlagsDismissedRulesAndExcludesThemFromCounts() {
        SpringScanner scanner = new SpringScanner(findingContext(), CLOCK);
        SpringReport report = scanner.scan();
        String dismissedId = "SPRING-WEB-001";
        assertThat(report.results()).extracting(SpringRuleResultDto::id).contains(dismissedId);

        SpringReport dismissed = scanner.applyDismissals(report, Set.of(dismissedId));

        // The dismissed rule is still present but flagged, so the UI can list it under "Dismissed".
        assertThat(dismissed.results()).hasSameSizeAs(report.results());
        assertThat(dismissed.results())
                .filteredOn(SpringRuleResultDto::dismissed)
                .extracting(SpringRuleResultDto::id)
                .containsExactly(dismissedId);

        // Counts and score inputs are recomputed from the active (non-dismissed) violations only.
        assertThat(dismissed.violationsFound()).isEqualTo(report.violationsFound() - 1);
        assertThat(dismissed.scan().violationsFound()).isEqualTo(dismissed.violationsFound());
        assertThat(dismissed.evidence()).isEqualTo(report.evidence());
        assertThat(dismissed.results())
                .filteredOn(result -> !result.dismissed())
                .hasSize(dismissed.violationsFound());
        assertThat(dismissed.severityCounts().stream()
                        .mapToInt(SpringSeverityCountDto::count)
                        .sum())
                .isEqualTo(dismissed.results().stream()
                        .filter(result -> !result.dismissed())
                        .mapToInt(SpringRuleResultDto::violationCount)
                        .sum());
    }

    private static SpringContext findingContext() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.main.allow-bean-definition-overriding", "true")
                .withProperty("spring.main.allow-circular-references", "true")
                .withProperty("debug", "true")
                .withProperty("server.shutdown", "immediate");
        return SpringContext.builder(environment)
                .virtualThreadsSupported(false)
                .beanDefinitionCount(120)
                .objectMappers(List.of(new BeanRef("objectMapper", false)))
                .dataSources(List.of(new BeanRef("dataSource", false)))
                .devToolsPresent(true)
                .observations(SpringRulesTests.facts(java.util.Map.of(
                        SpringObservations.Fact.OVERRIDING,
                        true,
                        SpringObservations.Fact.CIRCULAR,
                        true,
                        SpringObservations.Fact.BOOT_WEB_SERVER,
                        true)))
                .build();
    }

    private static SpringContext cleanContext(MockEnvironment environment) {
        return SpringContext.builder(environment)
                .virtualThreadsSupported(false)
                .beanDefinitionCount(100)
                .objectMappers(List.of(new BeanRef("objectMapper", false)))
                .dataSources(List.of(new BeanRef("dataSource", false)))
                .build();
    }

    private static void assertTomcatFactoryTriggersThreadCapRule(Class<?> factoryType, boolean reactive) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerBeanDefinition("webServerFactory", new RootBeanDefinition(factoryType));
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.threads.virtual.enabled", "true")
                .withProperty("server.tomcat.threads.max", "200");

        SpringReport report = new SpringScanner(beanFactory, environment, reactive, CLOCK).scan();

        assertThat(report.results()).extracting(SpringRuleResultDto::id).doesNotContain("SPRING-WEB-007");
    }

    @Test
    void analysisErrorsKeepsOnlyErrorResultsSortedById() {
        SpringRuleResultDto pass = result("SPRING-T-001", SpringRuleSupport.PASS);
        SpringRuleResultDto violation = result("SPRING-T-002", SpringRuleSupport.VIOLATION);
        SpringRuleResultDto errorB = result("SPRING-T-004", SpringRuleSupport.ERROR);
        SpringRuleResultDto errorA = result("SPRING-T-003", SpringRuleSupport.ERROR);
        SpringRuleResultDto skipped = result("SPRING-T-005", SpringRuleSupport.SKIPPED);

        List<SpringRuleResultDto> errors =
                SpringScanner.analysisErrors(List.of(pass, violation, errorB, errorA, skipped));

        assertThat(errors).extracting(SpringRuleResultDto::id).containsExactly("SPRING-T-003", "SPRING-T-004");
        assertThat(errors).extracting(SpringRuleResultDto::status).containsOnly(SpringRuleSupport.ERROR);
    }

    @Test
    void unknownFailedAndVacuousRulesDoNotCountAsCompleted() {
        SpringContext context = SpringContext.builder(new MockEnvironment()).build();
        assertThat(SpringScanner.evidence(context).usable()).isFalse();
        new BeanDefinitionOverridingRule().evaluate(context);
        new DuplicateObjectMapperRule().evaluate(context);
        new AbstractSpringRule("TEST-001", "Failure", SpringCategory.CONFIGURATION, "INFO", "", "", "") {
            @Override
            SpringRuleResultDto evaluateRule(SpringContext c) {
                c.applies(true);
                throw new IllegalStateException("secret-password-in-exception");
            }
        }.evaluate(context);
        var evidence = SpringScanner.evidence(context);
        assertThat(evidence.usable()).isFalse();
        assertThat(evidence.coverageComplete()).isFalse();
        assertThat(evidence.limitations()).anyMatch(reason -> reason.contains("Spring rule evaluation failed"));
        assertThat(evidence.limitations()).anyMatch(reason -> reason.contains("metadata is unavailable"));
        assertThat(evidence.limitations()).noneMatch(reason -> reason.contains("secret-password-in-exception"));
        new DebugOrTraceLoggingRule().evaluate(context);
        var partial = SpringScanner.evidence(context);
        assertThat(partial.usable()).isTrue();
        assertThat(partial.coverageComplete()).isFalse();
    }

    @Test
    void evaluatorOwnedApplicabilityDistinguishesEmptyAndObservedCandidates() {
        SpringContext empty = SpringContext.builder(new MockEnvironment()).build();
        assertThat(new DuplicateObjectMapperRule().evaluate(empty).status()).isEqualTo("PASS");
        assertThat(SpringScanner.evidence(empty).usable()).isFalse();

        SpringContext observed = SpringContext.builder(new MockEnvironment())
                .objectMappers(List.of(new BeanRef("objectMapper", false)))
                .build();
        assertThat(new DuplicateObjectMapperRule().evaluate(observed).status()).isEqualTo("PASS");
        assertThat(SpringScanner.evidence(observed).usable()).isTrue();
    }

    @Test
    void scanEvidenceIsResetAndInfoFindingsRemainObservedAfterDismissal() {
        SpringScanner scanner =
                new SpringScanner(SpringContext.builder(new MockEnvironment()).build(), CLOCK);
        SpringReport first = scanner.scan();
        SpringReport second = scanner.scan();
        assertThat(second.evidence()).isEqualTo(first.evidence());
        assertThat(first.evidence().usable()).isTrue();
        assertThat(first.results()).anySatisfy(result -> {
            assertThat(result.id()).isEqualTo("SPRING-CONFIG-004");
            assertThat(result.severity()).isEqualTo("INFO");
        });
        assertThat(scanner.applyDismissals(first, Set.of("SPRING-CONFIG-004")).evidence())
                .isEqualTo(first.evidence());
    }

    @Test
    void dynamicLoggingSeverityAlignsReportHistogramAndRetainedViolationDetails() {
        MockEnvironment devEnv = new MockEnvironment()
                .withProperty("spring.application.name", "sample")
                .withProperty("debug", "true")
                .withProperty("logging.level.root", "DEBUG");
        devEnv.setActiveProfiles("dev");
        SpringScanner devScanner = new SpringScanner(cleanContext(devEnv), CLOCK);
        SpringReport devReport = devScanner.scan();
        assertThat(devReport.results())
                .filteredOn(r -> r.id().equals("SPRING-CONFIG-002"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.severity()).isEqualTo("INFO");
                    assertThat(r.violationCount()).isEqualTo(2);
                });
        assertThat(devReport.severityCounts())
                .filteredOn(c -> c.severity().equals("INFO"))
                .singleElement()
                .satisfies(c -> assertThat(c.count()).isEqualTo(2));
        assertThat(devScanner
                        .ruleViolations(
                                "SPRING-CONFIG-002",
                                devReport.violationDetails().scanId(),
                                0,
                                10)
                        .violations())
                .hasSize(2);

        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.application.name", "sample")
                .withProperty("debug", "true")
                .withProperty("logging.level.root", "DEBUG");
        prodEnv.setActiveProfiles("prod");
        SpringScanner prodScanner = new SpringScanner(cleanContext(prodEnv), CLOCK);
        SpringReport prodReport = prodScanner.scan();
        assertThat(prodReport.results())
                .filteredOn(r -> r.id().equals("SPRING-CONFIG-002"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.severity()).isEqualTo("MEDIUM");
                    assertThat(r.violationCount()).isEqualTo(2);
                });
        assertThat(prodReport.severityCounts())
                .filteredOn(c -> c.severity().equals("MEDIUM"))
                .singleElement()
                .satisfies(c -> assertThat(c.count()).isEqualTo(2));
    }

    @Test
    void singleFlightRejectsOverlappingScanAndReleasesAdmission() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory() {
            @Override
            public String[] getBeanDefinitionNames() {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException();
                }
                return super.getBeanDefinitionNames();
            }
        };
        SpringScanner scanner = new SpringScanner(factory, new MockEnvironment(), false, CLOCK);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(scanner::scan);
            assertThat(entered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(scanner::scan)
                    .isInstanceOf(io.github.jdubois.bootui.engine.action.ActionBusyException.class);
            assertThat(calls).hasValue(1);
            release.countDown();
            assertThat(first.get(10, java.util.concurrent.TimeUnit.SECONDS)
                            .scan()
                            .status())
                    .isEqualTo("SCANNED");
            assertThat(scanner.scan().scan().status()).isEqualTo("SCANNED");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void retiredDismissalsDoNotSuppressNewCodecRuleAndRestoreIsStable() {
        var context = SpringContext.builder(new MockEnvironment())
                .reactive(true)
                .observations(SpringRulesTests.facts(java.util.Map.of(
                        SpringObservations.Fact.BOOT_CODEC_CONFIGURATION,
                        true,
                        SpringObservations.Fact.CODEC_LIMIT,
                        -1L)))
                .build();
        SpringScanner scanner = new SpringScanner(context, CLOCK);
        var report = scanner.scan();
        var retired = scanner.applyDismissals(report, SpringScanner.RETIRED_RULE_IDS);
        assertThat(retired.results())
                .filteredOn(result -> result.id().equals("SPRING-REACTIVE-003"))
                .allSatisfy(result -> assertThat(result.dismissed()).isFalse());
        var dismissed = scanner.applyDismissals(report, Set.of("SPRING-REACTIVE-003"));
        assertThat(dismissed.results())
                .filteredOn(result -> result.id().equals("SPRING-REACTIVE-003"))
                .allSatisfy(result -> assertThat(result.dismissed()).isTrue());
        assertThat(scanner.applyDismissals(report, Set.of())).isSameAs(report);
    }

    private static SpringRuleResultDto result(String id, String status) {
        return new SpringRuleResultDto(
                id,
                "name",
                "Category",
                "HIGH",
                "description",
                status,
                0,
                List.of("detail"),
                "recommendation",
                "https://example.com");
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class AsyncEnabledConfiguration {}

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class ExceptionOnlyAsyncConfigurerConfiguration {

        @Bean
        AsyncConfigurer exceptionOnlyAsyncConfigurer() {
            return new AsyncConfigurer() {};
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingEnabledConfiguration {}
}
