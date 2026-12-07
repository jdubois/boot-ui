package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.autoconfigure.architecture.SpringBasePackageProvider;
import io.github.jdubois.bootui.autoconfigure.config.BootUiExposure;
import io.github.jdubois.bootui.autoconfigure.monitoring.BootUiSelfDataFilter;
import io.github.jdubois.bootui.core.dto.ArchitectureReport;
import io.github.jdubois.bootui.core.dto.HealthNodeDto;
import io.github.jdubois.bootui.core.dto.HeapDumpReport;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.core.dto.LoggerDto;
import io.github.jdubois.bootui.core.dto.LoggersReport;
import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.core.dto.MappingsReport;
import io.github.jdubois.bootui.engine.activity.ActivityPersistenceSettings;
import io.github.jdubois.bootui.engine.architecture.ArchitectureScanner;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.health.HealthService;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpService;
import io.github.jdubois.bootui.engine.hibernate.HibernateScanner;
import io.github.jdubois.bootui.engine.jms.JmsActivityRecorder;
import io.github.jdubois.bootui.engine.journal.DurableJournalSettings;
import io.github.jdubois.bootui.engine.loggers.LoggersService;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.restapi.RestApiScanner;
import io.github.jdubois.bootui.spi.BasePackageProvider;
import io.github.jdubois.bootui.spi.HealthProvider;
import io.github.jdubois.bootui.spi.LoggerProvider;
import io.github.jdubois.bootui.spi.MappingProvider;
import io.github.jdubois.bootui.spi.MemoryOffloadable;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.scope.ScopedObject;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.web.context.reactive.GenericReactiveWebApplicationContext;
import org.springframework.boot.webflux.autoconfigure.WebFluxProperties;
import org.springframework.boot.webmvc.autoconfigure.WebMvcProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.context.support.GenericWebApplicationContext;

/**
 * Pins the property-to-record mappings in {@link BootUiEngineConfiguration}.
 *
 * <p>Each engine-bean factory builds an immutable, framework-neutral input from {@link BootUiProperties}
 * by positional construction out of same-typed getters (several {@code boolean}s, several {@code int}s).
 * A silent field transposition there would compile, pass the engine's own tests (which construct the
 * record directly), and only surface as a wrong value in production. So every factory pins its mapping
 * here with distinct non-default values for adjacent same-typed fields. This test lives in the adapter
 * package so it can call the package-private factory methods directly.</p>
 */
class BootUiEngineConfigurationTests {

    @Test
    void memoryHistogramDefaultBindsIntoTheSharedScannerWithoutCollecting() {
        var properties = Binder.get(new MockEnvironment().withProperty("bootui.memory.include-histogram", "false"))
                .bind("bootui", BootUiProperties.class)
                .get();
        var threads = mock(io.github.jdubois.bootui.engine.threads.ThreadDumpService.class);
        var scanner = new BootUiEngineConfiguration().bootUiMemoryScanner(threads, properties);
        assertThat(scanner.initialReport().scan().includeHistogram()).isFalse();
        assertThat(new BootUiEngineConfiguration()
                        .bootUiMemoryScanner(threads, new BootUiProperties())
                        .initialReport()
                        .scan()
                        .includeHistogram())
                .isTrue();
        verifyNoInteractions(threads);
    }

    @Test
    void memoryFactoryUsesLiveHealthAccessAndTheApplicationClassLoader() {
        MockEnvironment environment = new MockEnvironment();
        environment.setConversionService(new org.springframework.boot.convert.ApplicationConversionService());
        BootUiEngineConfiguration configuration = new BootUiEngineConfiguration();
        BootUiExposure exposure = new BootUiExposure(new BootUiProperties());
        try (GenericApplicationContext application = new GenericApplicationContext()) {
            var provider = configuration.bootUiMemoryReportProvider(environment, exposure, application);
            var enabled = provider.buildReport(2048L, 1, 0, false, null);
            assertThat(enabled.calculation().valid()).isTrue();
            assertThat(enabled.kubernetes().healthProbesEnabled()).isTrue();
            assertThat(enabled.kubernetes().yaml()).contains("startupProbe:", "livenessProbe:", "readinessProbe:");

            environment.withProperty("management.endpoints.access.default", "none");
            var disabled = provider.buildReport(2048L, 1, 0, false, null).kubernetes();
            assertThat(disabled.healthProbesEnabled()).isFalse();
            assertThat(disabled.javaToolOptions()).isNotBlank();
            assertThat(disabled.yaml()).doesNotContain("startupProbe:", "livenessProbe:", "readinessProbe:");

            environment.withProperty("management.endpoints.access.default", "unrestricted");
            application.setClassLoader(
                    new FilteredClassLoader("org.springframework.boot.health.actuate.endpoint.HealthEndpoint"));
            var withoutHealth = configuration
                    .bootUiMemoryReportProvider(environment, exposure, application)
                    .buildReport(2048L, 1, 0, false, null)
                    .kubernetes();
            assertThat(withoutHealth.healthProbesEnabled()).isFalse();
            assertThat(withoutHealth.yaml()).doesNotContain("startupProbe:", "livenessProbe:", "readinessProbe:");
        }
    }

    @Test
    void existingLogTailBufferIsIncludedWithoutCreatingOrInstallingOne() {
        var beanFactory = new DefaultListableBeanFactory();
        var previous = io.github.jdubois.bootui.autoconfigure.web.BootUiLogAppender.find();
        var appender = io.github.jdubois.bootui.autoconfigure.web.BootUiLogAppender.install(
                new io.github.jdubois.bootui.engine.logtail.LogTailBuffer(10, 1024));
        try {
            assertThat(BootUiEngineConfiguration.createdLowFootprintCandidates(beanFactory))
                    .contains(appender.buffer());
            assertThat(BootUiEngineConfiguration.createdOffloadables(beanFactory))
                    .contains(appender.buffer());
            beanFactory.setBeanClassLoader(new FilteredClassLoader("ch.qos.logback"));
            assertThat(BootUiEngineConfiguration.createdLowFootprintCandidates(beanFactory))
                    .isEmpty();
            assertThat(BootUiEngineConfiguration.createdOffloadables(beanFactory))
                    .isEmpty();
        } finally {
            if (previous == null) {
                appender.uninstall();
            }
        }
        if (previous == null) {
            assertThat(BootUiEngineConfiguration.createdLowFootprintCandidates(new DefaultListableBeanFactory()))
                    .isEmpty();
            assertThat(io.github.jdubois.bootui.autoconfigure.web.BootUiLogAppender.find())
                    .isNull();
        }
    }

    /** M5-11: any agent evidence bean, BootUI's or the application's, is cleared with the journal, once. */
    @Test
    void theAgentEvidenceListensToTheJournalOnceWhoeverSuppliedIt() {
        io.github.jdubois.bootui.engine.journal.RuntimeJournal journal =
                new io.github.jdubois.bootui.engine.journal.RuntimeJournal(
                        io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings.defaults(),
                        io.github.jdubois.bootui.engine.correlation.RunIdentity.start());
        try {
            io.github.jdubois.bootui.engine.journal.AgentEvidence supplied =
                    io.github.jdubois.bootui.engine.journal.AgentEvidence.open();
            DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
            beanFactory.registerSingleton("evidence", supplied);
            beanFactory.registerSingleton("journal", journal);
            org.springframework.beans.factory.SmartInitializingSingleton listener = new BootUiEngineConfiguration()
                    .bootUiAgentEvidenceJournalListener(
                            beanFactory.getBeanProvider(io.github.jdubois.bootui.engine.journal.AgentEvidence.class),
                            beanFactory.getBeanProvider(io.github.jdubois.bootui.engine.journal.RuntimeJournal.class));

            listener.afterSingletonsInstantiated();
            listener.afterSingletonsInstantiated();
            journal.clear();

            assertThat(supplied.clears())
                    .as("cleared once, by one registration")
                    .isEqualTo(1);
        } finally {
            journal.close();
        }
    }

    @Test
    void memoryOffloadOnlyReachesSingletonsThatAlreadyExist() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.setBeanClassLoader(new FilteredClassLoader("ch.qos.logback"));
        JmsActivityRecorder created = new JmsActivityRecorder(true, false, 10, 64);
        beanFactory.registerSingleton("createdRecorder", created);
        beanFactory.registerSingleton("unrelated", "not offloadable");
        beanFactory.registerBeanDefinition(
                "lazyRecorder",
                org.springframework.beans.factory.support.BeanDefinitionBuilder.genericBeanDefinition(
                                JmsActivityRecorder.class, () -> new JmsActivityRecorder(true, false, 10, 64))
                        .setLazyInit(true)
                        .getBeanDefinition());

        assertThat(BootUiEngineConfiguration.createdOffloadables(beanFactory)).containsExactly(created);
        assertThat(beanFactory.containsSingleton("lazyRecorder")).isFalse();
    }

    @Test
    void memoryOffloadSkipsScopedProxiesSoItNeverCreatesTheirTarget() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.setBeanClassLoader(new FilteredClassLoader("ch.qos.logback"));
        Object scopedProxy = Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {MemoryOffloadable.class, ScopedObject.class},
                (proxy, method, args) -> {
                    throw new AssertionError("the scoped proxy must not be called: " + method.getName());
                });
        beanFactory.registerSingleton("scopedTarget", scopedProxy);

        assertThat(BootUiEngineConfiguration.createdOffloadables(beanFactory)).isEmpty();
    }

    @Test
    void lowFootprintCandidatesAreTheCreatedSuspendableSingletonsOnly() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.setBeanClassLoader(new FilteredClassLoader("ch.qos.logback"));
        io.github.jdubois.bootui.spi.LowFootprintSuspendable suspendable =
                new io.github.jdubois.bootui.spi.LowFootprintSuspendable() {
                    @Override
                    public String suspendId() {
                        return "x";
                    }

                    @Override
                    public String suspendLabel() {
                        return "X";
                    }

                    @Override
                    public void suspendForLowFootprint() {}

                    @Override
                    public void resumeFromLowFootprint() {}
                };
        beanFactory.registerSingleton("suspendable", suspendable);
        beanFactory.registerSingleton("plain", new Object());
        beanFactory.registerBeanDefinition(
                "lazySuspendable",
                org.springframework.beans.factory.support.BeanDefinitionBuilder.genericBeanDefinition(Object.class)
                        .setLazyInit(true)
                        .getBeanDefinition());

        assertThat(BootUiEngineConfiguration.createdLowFootprintCandidates(beanFactory))
                .containsExactly(suspendable);
        assertThat(beanFactory.containsSingleton("lazySuspendable")).isFalse();
    }

    @Test
    void postgresFactoryMapsEveryBoundWithoutReadingTheDatabase() {
        BootUiProperties properties = Binder.get(new MockEnvironment()
                        .withProperty("bootui.postgresql.max-sessions", "11")
                        .withProperty("bootui.postgresql.max-statements", "12")
                        .withProperty("bootui.postgresql.max-indexes", "13")
                        .withProperty("bootui.postgresql.max-tables", "14")
                        .withProperty("bootui.postgresql.max-vacuum-tables", "15")
                        .withProperty("bootui.postgresql.max-replicas", "16")
                        .withProperty("bootui.postgresql.max-settings", "17"))
                .bind("bootui", BootUiProperties.class)
                .get();
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        DataSource dataSource = mock(DataSource.class);
        beans.registerSingleton("dataSource", dataSource);
        beans.registerSingleton("beanFactory", beans);
        var service = new BootUiEngineConfiguration()
                .bootUiPostgresInsightService(
                        beans.getBeanProvider(ListableBeanFactory.class), mock(BootUiExposure.class), properties);

        assertThat(service)
                .extracting(
                        "limits.maxSessions",
                        "limits.maxStatements",
                        "limits.maxIndexes",
                        "limits.maxTables",
                        "limits.maxVacuumTables",
                        "limits.maxReplicas",
                        "limits.maxSettings")
                .containsExactly(11, 12, 13, 14, 15, 16, 17);
        assertThat(service.initialReport().status()).isEqualTo("NOT_READ");
        verifyNoInteractions(dataSource);
        properties.getPostgresql().setMaxTables(300);
        assertThat(service).extracting("limits.maxTables").isEqualTo(14);
    }

    @Test
    @SuppressWarnings("unchecked")
    void pentestingFactoryUsesReactiveRuntimeEvenWithMvcOnClasspath() {
        try (var context = new org.springframework.boot.web.context.reactive.GenericReactiveWebApplicationContext()) {
            context.registerBean(
                    "inactiveMvcMapping",
                    org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping.class,
                    () -> {
                        throw new AssertionError("Reactive factory must not resolve MVC mappings");
                    },
                    definition -> definition.setLazyInit(true));
            context.refresh();
            MockEnvironment environment = new MockEnvironment()
                    .withProperty("spring.webflux.base-path", "/reactive")
                    .withProperty("server.servlet.context-path", "/inactive");
            var scanner = new BootUiEngineConfiguration()
                    .bootUiPentestingScanner(context, environment, new BootUiProperties());
            var supplier =
                    (java.util.function.Supplier<io.github.jdubois.bootui.engine.pentesting.PentestingObservation>)
                            org.springframework.test.util.ReflectionTestUtils.getField(scanner, "observationSupplier");
            var observation = supplier.get();
            assertThat(observation.endpoints().available()).isFalse();
            assertThat(observation.contextPath()).isEqualTo("/reactive");
            assertThat(scanner.initialReport().scan().status()).isEqualTo("NOT_SCANNED");
        }
    }

    @Test
    void heapDumpServiceMapsHeapDumpPropertiesWithoutTransposition() {
        BootUiProperties properties = new BootUiProperties();
        BootUiProperties.HeapDump heapDump = properties.getHeapDump();
        heapDump.setOutputDir("custom-heap-dir");
        heapDump.setCaptureEnabled(false); // distinct from allowRawDownload to catch a boolean swap
        heapDump.setAllowRawDownload(true); // default is false
        heapDump.setMaxDumps(7); // default is 5

        HeapDumpService service = new BootUiEngineConfiguration().bootUiHeapDumpService(properties);
        HeapDumpReport report = service.report();

        assertThat(report.outputDirectory()).endsWith("custom-heap-dir");
        assertThat(report.captureEnabled()).isFalse();
        assertThat(report.rawDownloadEnabled()).isTrue();
        assertThat(service.rawDownloadAllowed()).isTrue();
        assertThat(report.maxDumps()).isEqualTo(7);
        // maxClasses / topClasses semantics are pinned by HeapDumpServiceTests in bootui-engine.
    }

    @Test
    void basePackageProviderFactoryProducesSpringProvider() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.refresh();

            BasePackageProvider provider = new BootUiEngineConfiguration().bootUiBasePackageProvider(context);

            assertThat(provider).isInstanceOf(SpringBasePackageProvider.class);
        }
    }

    @Test
    void architectureScannerFactoryWiresBasePackageProviderIntoTheScanner() {
        // Pins the base-package seam: the scanner must read its base packages from the injected provider
        // (the supplier is what bounds the on-demand ArchUnit import to the host application's own code).
        ArchitectureScanner scanner = new BootUiEngineConfiguration()
                .bootUiArchitectureScanner(() -> List.of("com.example.wiring"), new BootUiProperties());

        ArchitectureReport initial = scanner.initialReport();

        assertThat(initial.scan().status()).isEqualTo("NOT_SCANNED");
        assertThat(initial.basePackages()).containsExactly("com.example.wiring");
    }

    @Test
    void advisorFactoryRetentionPolicyIsLiveButPublishedSnapshotsKeepTheirLimit() {
        BootUiProperties properties = new BootUiProperties();
        properties.getAdvisors().setMaxRetainedViolations(12);
        ArchitectureScanner scanner = new BootUiEngineConfiguration().bootUiArchitectureScanner(List::of, properties);
        var first = scanner.scan();
        assertThat(first.violationDetails().retentionLimit()).isEqualTo(12);
        properties.getAdvisors().setMaxRetainedViolations(23);
        assertThat(scanner.lastReport().violationDetails().retentionLimit()).isEqualTo(12);
        assertThat(scanner.scan().violationDetails().retentionLimit()).isEqualTo(23);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void springApiVersioningPropertyDetectionUsesOnlyTheActiveStack(boolean reactive) {
        try (GenericApplicationContext context =
                reactive ? new GenericReactiveWebApplicationContext() : new GenericApplicationContext()) {
            String active = reactive ? "spring.webflux.apiversion." : "spring.mvc.apiversion.";
            String inactive = reactive ? "spring.mvc.apiversion." : "spring.webflux.apiversion.";
            assertThat(isSpringApiVersioningConfigured(new MockEnvironment(), context))
                    .isFalse();
            for (Map.Entry<String, String> property : Map.of(
                            "supported", "1,2",
                            "supported[0]", "1",
                            "default", "1",
                            "use.header", "X-Api-Version",
                            "use.path-segment", "0",
                            "use.query-parameter", "api-version",
                            "use.media-type-parameter[application/json]", "v")
                    .entrySet()) {
                MockEnvironment environment =
                        new MockEnvironment().withProperty(inactive + property.getKey(), property.getValue());
                assertThat(isSpringApiVersioningConfigured(environment, context))
                        .as("inactive %s", property.getKey())
                        .isFalse();
                environment.setProperty(active + property.getKey(), property.getValue());
                assertThat(isSpringApiVersioningConfigured(environment, context))
                        .as("active %s", property.getKey())
                        .isTrue();
                environment.setProperty(active + property.getKey(), " ");
                assertThat(isSpringApiVersioningConfigured(environment, context))
                        .as("blank %s", property.getKey())
                        .isFalse();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void obsoleteSpringApiVersioningKeysAreNotEvidence(boolean reactive) {
        try (GenericApplicationContext context =
                reactive ? new GenericReactiveWebApplicationContext() : new GenericApplicationContext()) {
            String prefix = reactive ? "spring.webflux.apiversion." : "spring.mvc.apiversion.";
            MockEnvironment environment = new MockEnvironment()
                    .withProperty(prefix + "use.path", "0")
                    .withProperty(prefix + "use.media-type", "application/json");
            assertThat(isSpringApiVersioningConfigured(environment, context)).isFalse();
        }
    }

    @Test
    void springApiVersioningKeysMatchTheActualBootPropertyBindingShape() {
        // Boot 4.1.1 WebMvcProperties and WebFluxProperties both declare pathSegment and a mediaTypeParameter map.
        for (String prefix : List.of("spring.mvc", "spring.webflux")) {
            MockEnvironment environment = new MockEnvironment()
                    .withProperty(prefix + ".apiversion.supported[0]", "1")
                    .withProperty(prefix + ".apiversion.default", "1")
                    .withProperty(prefix + ".apiversion.use.header", "X-Api-Version")
                    .withProperty(prefix + ".apiversion.use.path-segment", "0")
                    .withProperty(prefix + ".apiversion.use.query-parameter", "api-version")
                    .withProperty(prefix + ".apiversion.use.media-type-parameter[application/json]", "v");
            Object versioning = prefix.equals("spring.mvc")
                    ? Binder.get(environment)
                            .bind(prefix, WebMvcProperties.class)
                            .get()
                            .getApiversion()
                    : Binder.get(environment)
                            .bind(prefix, WebFluxProperties.class)
                            .get()
                            .getApiversion();
            assertThat(versioning)
                    .extracting(
                            "supported",
                            "defaultVersion",
                            "use.header",
                            "use.pathSegment",
                            "use.queryParameter",
                            "use.mediaTypeParameter")
                    .containsExactly(
                            List.of("1"),
                            "1",
                            "X-Api-Version",
                            0,
                            "api-version",
                            Map.of(MediaType.APPLICATION_JSON, "v"));
        }
    }

    @Test
    void restApiScannerFactoryRemainsLazyAndReadsBasePackagesLive() {
        try (GenericReactiveWebApplicationContext context = new GenericReactiveWebApplicationContext()) {
            BasePackageProvider provider = mock(BasePackageProvider.class);
            when(provider.basePackages()).thenReturn(List.of("com.example.first"), List.of("com.example.second"));
            RestApiScanner scanner = new BootUiEngineConfiguration()
                    .bootUiRestApiScanner(
                            provider,
                            new MockEnvironment(),
                            context,
                            context.getBeanFactory(),
                            context.getBeanFactory()
                                    .getBeanProvider(io.github.jdubois.bootui.spi.MappingProvider.class),
                            new BootUiProperties());
            verifyNoInteractions(provider);
            assertThat(scanner.initialReport().basePackages()).containsExactly("com.example.first");
            assertThat(scanner.initialReport().basePackages()).containsExactly("com.example.second");
            assertThat(scanner.initialReport().scan().status()).isEqualTo("NOT_SCANNED");
        }
    }

    @Test
    void restApiScannerReportsTheActiveSpringRequestStack() {
        try (GenericReactiveWebApplicationContext reactive = new GenericReactiveWebApplicationContext();
                GenericWebApplicationContext servlet = new GenericWebApplicationContext();
                GenericApplicationContext plain = new GenericApplicationContext()) {
            assertThat(BootUiEngineConfiguration.springWebStack(reactive))
                    .isEqualTo(RestApiScanner.SpringWebStack.REACTIVE);
            assertThat(BootUiEngineConfiguration.springWebStack(servlet))
                    .isEqualTo(RestApiScanner.SpringWebStack.SERVLET);
            assertThat(BootUiEngineConfiguration.springWebStack(plain))
                    .isEqualTo(RestApiScanner.SpringWebStack.UNKNOWN);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void hibernateScannerFactoryWiresUnitObservationAndActiveProfilesSeam() {
        // The native unit reports UPDATE; a conflicting global CREATE must not override it.
        MockEnvironment environment = new MockEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "create");
        environment.setActiveProfiles("prod");
        EntityManagerFactory factory = stubFactoryWithOneEntity();
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("factory", factory);

        var configuration = new BootUiEngineConfiguration.HibernateAdvisorConfiguration();
        HibernateScanner scanner = configuration.bootUiHibernateScanner(
                configuration.bootUiHibernateAdvisorObservationSource(beans, environment, null),
                new BootUiProperties());
        HibernateReport report = scanner.scan();

        HibernateRuleResultDto ddlAuto = report.results().stream()
                .filter(result -> result.id().equals("HIB-CONFIG-002"))
                .findFirst()
                .orElseThrow(
                        () -> new AssertionError("ddl-auto rule did not surface; property/profile seam not wired"));
        assertThat(ddlAuto.sampleViolations()).anyMatch(detail -> detail.contains("production-like profile"));
        assertThat(ddlAuto.severity()).isEqualTo("HIGH");
    }

    @Test
    @SuppressWarnings("unchecked")
    void loggersServiceFactoryWiresReadVisibilityAndWriteGuardSeparately() {
        // Pins the B3 read/write split: both seams are Predicate<String>, so a transposition would compile.
        // The read predicate must be shouldIncludeLogger (hides BootUI's own loggers from the panel); the
        // write predicate must be isBootUiLoggerName (blocks mutating BootUI's loggers regardless of the
        // read preference). Swapping them would expose BootUI's loggers and/or block writes to ordinary
        // application loggers.
        String bootUiLogger = "io.github.jdubois.bootui.autoconfigure.web.LoggersController";
        String appLogger = "com.example.OrderService";
        RecordingLoggerProvider provider = new RecordingLoggerProvider(
                List.of(new LoggerDto(bootUiLogger, "DEBUG", "DEBUG"), new LoggerDto(appLogger, "INFO", "INFO")));
        ObjectProvider<LoggerProvider> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(provider);

        LoggersService service =
                new BootUiEngineConfiguration().bootUiLoggersService(providers, BootUiSelfDataFilter.defaults());

        // Read predicate = shouldIncludeLogger: BootUI's own logger is hidden, the app logger is shown.
        assertThat(service.report(null, null, null).loggers())
                .extracting(LoggerDto::name)
                .containsExactly(appLogger);

        // Write predicate = isBootUiLoggerName: the app logger is writable, BootUI's own logger is rejected
        // before the provider is touched.
        service.setLevel(appLogger, "WARN");
        assertThat(provider.lastSetName).isEqualTo(appLogger);
        assertThatThrownBy(() -> service.setLevel(bootUiLogger, "WARN")).isInstanceOf(IllegalArgumentException.class);
        assertThat(provider.lastSetName).isEqualTo(appLogger);
    }

    @Test
    void healthServiceFactoryWiresTheSpringGuidanceAndResolvesTheProvider() {
        // With a provider that returns a tree of only default Spring contributors, the factory must wire
        // SpringHealthGuidance.INSTANCE so the engine recognizes the default-name set and emits Spring's
        // default-contributor guidance copy. Proves the platform-specific defaults/copy reach the engine.
        HealthNodeDto onlyDefaults = new HealthNodeDto(
                "application",
                "UP",
                null,
                List.of(
                        new HealthNodeDto("livenessState", "UP", null, List.of()),
                        new HealthNodeDto("readinessState", "UP", null, List.of())));
        @SuppressWarnings("unchecked")
        ObjectProvider<HealthProvider> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(() -> onlyDefaults);

        HealthService service = new BootUiEngineConfiguration().bootUiHealthService(providers);
        HealthNodeDto node = service.health();

        assertThat(node.status()).isEqualTo("UP");
        assertThat(node.available()).isTrue();
        assertThat(node.guidanceReason()).isEqualTo("Only Spring Boot default health indicators are available");
        assertThat(node.setup().get(0).title()).isEqualTo("Add application health contributors");
    }

    @Test
    void healthServiceFactoryRendersDisabledRootWhenNoProviderIsPresent() {
        // No SpringHealthProvider bean (the Actuator-absent class-gated case): the factory must still build
        // a service from SpringHealthGuidance.INSTANCE that renders the DISABLED root with Spring's reason.
        @SuppressWarnings("unchecked")
        ObjectProvider<HealthProvider> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(null);

        HealthNodeDto node =
                new BootUiEngineConfiguration().bootUiHealthService(providers).health();

        assertThat(node.status()).isEqualTo("DISABLED");
        assertThat(node.available()).isFalse();
        assertThat(node.unavailableReason()).isEqualTo("Spring Boot Actuator health endpoint is not available");
        assertThat(node.setup().get(0).title()).isEqualTo("Add Spring Boot Actuator");
    }

    @Test
    @SuppressWarnings("unchecked")
    void mappingsServiceFactoryResolvesTheProviderAndSortsThePagedReport() {
        // The factory wires the (optional) MappingProvider into the engine MappingsService via an
        // ObjectProvider. A provider returning unsorted mappings must come back sorted by pattern, proving
        // the resolved provider is actually fed to the service rather than dropped.
        MappingProvider provider = new MappingProvider() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public List<MappingDto> mappings() {
                return List.of(
                        new MappingDto("GET", "/zebra", "Z#z", null, null),
                        new MappingDto("GET", "/alpha", "A#a", null, null));
            }
        };
        ObjectProvider<MappingProvider> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(provider);

        MappingsReport report =
                new BootUiEngineConfiguration().bootUiMappingsService(providers).report(null, null, null);

        assertThat(report.total()).isEqualTo(2);
        assertThat(report.mappings()).extracting(MappingDto::pattern).containsExactly("/alpha", "/zebra");
    }

    @Test
    @SuppressWarnings("unchecked")
    void mappingsServiceFactoryServesEmptyReportWhenNoProviderIsPresent() {
        // The Actuator-absent class-gated case: no MappingProvider bean. The always-active factory must
        // still build a service that reports an empty (available=false) result rather than failing.
        ObjectProvider<MappingProvider> providers = mock(ObjectProvider.class);
        when(providers.getIfAvailable()).thenReturn(null);

        MappingsReport report =
                new BootUiEngineConfiguration().bootUiMappingsService(providers).report(null, null, null);

        assertThat(report.total()).isZero();
        assertThat(report.mappings()).isEmpty();
    }

    @Test
    void resolvesMappingsBasePathAccordingToServletOrReactiveContext() {
        try (var servletContext = new GenericWebApplicationContext()) {
            servletContext.refresh();
            MockEnvironment servletEnv = new MockEnvironment()
                    .withProperty("server.servlet.context-path", "/host")
                    .withProperty("spring.mvc.servlet.path", "/mvc")
                    .withProperty("spring.webflux.base-path", "/ignored-reactive");
            assertThat(BootUiEngineConfiguration.resolveMappingsBasePath(servletContext, servletEnv))
                    .isEqualTo("/host/mvc");
        }
        try (var reactiveContext = new GenericReactiveWebApplicationContext()) {
            reactiveContext.refresh();
            MockEnvironment reactiveEnv = new MockEnvironment()
                    .withProperty("spring.webflux.base-path", "/reactive")
                    .withProperty("server.servlet.context-path", "/ignored-servlet")
                    .withProperty("spring.mvc.servlet.path", "/ignored-mvc");
            assertThat(BootUiEngineConfiguration.resolveMappingsBasePath(reactiveContext, reactiveEnv))
                    .isEqualTo("/reactive");
        }
    }

    @Test
    void activityPersistenceSettingsFactoryMapsPropertiesWithoutTransposition() {
        // Several adjacent fields share a type (four Durations, several Strings), so a positional
        // transposition in the factory would compile and only surface as a wrong value at runtime. Every
        // field below is set to a value distinct from both the default and its same-typed neighbors.
        BootUiProperties properties = new BootUiProperties();
        BootUiProperties.ActivityPersistence persistence =
                properties.getActivity().getPersistence();
        persistence.setEnabled(true);
        persistence.setDataSourceMode(BootUiProperties.ActivityPersistence.DataSourceMode.DEDICATED);
        persistence.setDedicatedJdbcUrl("jdbc:h2:mem:pinned");
        persistence.setDedicatedUsername("pinned-user");
        persistence.setDedicatedPassword("pinned-pass");
        persistence.setDedicatedDriverClassName("org.h2.Driver");
        persistence.setTableName("pinned_table");
        persistence.setFlushInterval(Duration.ofSeconds(11));
        persistence.setBufferMaxEntries(321);
        persistence.setRetention(Duration.ofDays(3));
        persistence.setInstanceId("pinned-instance");
        // instanceId is already configured (non-blank), so the Environment is not consulted for it; the
        // HOSTNAME-env-var / generated-id fallback paths are pinned separately by ActivityInstanceIdsTests.
        MockEnvironment environment = new MockEnvironment();

        ActivityPersistenceSettings settings = new BootUiEngineConfiguration.ActivityPersistenceBackendConfiguration()
                .bootUiActivityPersistenceSettings(properties, environment);

        assertThat(settings.enabled()).isTrue();
        assertThat(settings.dataSourceMode()).isEqualTo(ActivityPersistenceSettings.DataSourceMode.DEDICATED);
        assertThat(settings.dedicatedJdbcUrl()).isEqualTo("jdbc:h2:mem:pinned");
        assertThat(settings.dedicatedUsername()).isEqualTo("pinned-user");
        assertThat(settings.dedicatedPassword()).isEqualTo("pinned-pass");
        assertThat(settings.dedicatedDriverClassName()).isEqualTo("org.h2.Driver");
        assertThat(settings.tableName()).isEqualTo("pinned_table");
        assertThat(settings.flushInterval()).isEqualTo(Duration.ofSeconds(11));
        assertThat(settings.bufferMaxEntries()).isEqualTo(321);
        assertThat(settings.retention()).isEqualTo(Duration.ofDays(3));
        assertThat(settings.instanceId()).isEqualTo("pinned-instance");
    }

    @Test
    void durableJournalSettingsUseLegacyNamespaceAndFrameworkApplicationKey() {
        BootUiProperties properties = new BootUiProperties();
        BootUiProperties.ActivityPersistence persistence =
                properties.getActivity().getPersistence();
        persistence.setEnabled(true);
        persistence.setInstanceId(" legacy-namespace ");
        persistence.setApplicationId(" ");
        persistence.setFlushInterval(Duration.ofSeconds(11));
        persistence.setMaxPendingEntries(321);
        persistence.setMaxPendingBytes(org.springframework.util.unit.DataSize.ofMegabytes(12));
        persistence.setHotMaxEntries(123);
        persistence.setTableName("bootui_durable");
        persistence.setRetention(Duration.ofDays(3));
        persistence.setReaderArchiveCrossNamespace(true);
        MockEnvironment environment = new MockEnvironment().withProperty("spring.application.name", "orders");
        GenericApplicationContext context = new GenericApplicationContext();

        RunIdentity run = RunIdentity.start();
        DurableJournalSettings settings = new BootUiEngineConfiguration.ActivityPersistenceBackendConfiguration()
                .bootUiDurableJournalSettings(properties, environment, context, run);

        assertThat(settings.namespaceId()).isEqualTo("legacy-namespace");
        assertThat(settings.applicationId()).endsWith(":orders");
        assertThat(settings.runId()).isEqualTo(run.id());
        assertThat(settings.processId())
                .isEqualTo(Long.toString(ProcessHandle.current().pid()));
        assertThat(settings.instanceId()).isNotBlank();
        assertThat(settings.enabled()).isTrue();
        assertThat(settings.flushInterval()).isEqualTo(Duration.ofSeconds(11));
        assertThat(settings.maxPendingEntries()).isEqualTo(321);
        assertThat(settings.maxPendingBytes()).isEqualTo(12L * 1024 * 1024);
        assertThat(settings.hotMaxEntries()).isEqualTo(123);
        assertThat(settings.tablePrefix()).isEqualTo("bootui_durable");
        assertThat(settings.retention()).isEqualTo(Duration.ofDays(3));
        assertThat(settings.readerArchiveCrossNamespace()).isTrue();
    }

    @Test
    void durableJournalApplicationOverrideWinsOverSpringApplicationKey() {
        BootUiProperties properties = new BootUiProperties();
        properties.getActivity().getPersistence().setNamespaceId("namespace-a");
        properties.getActivity().getPersistence().setApplicationId("override-a");

        DurableJournalSettings settings = new BootUiEngineConfiguration.ActivityPersistenceBackendConfiguration()
                .bootUiDurableJournalSettings(
                        properties,
                        new MockEnvironment().withProperty("spring.application.name", "orders"),
                        new GenericApplicationContext(),
                        RunIdentity.start());

        assertThat(settings.namespaceId()).isEqualTo("namespace-a");
        assertThat(settings.applicationId()).isEqualTo("override-a");
    }

    @Test
    void durableJournalSettingsDefaultsMatchSpringPropertyDefaults() {
        DurableJournalSettings settings = new BootUiEngineConfiguration.ActivityPersistenceBackendConfiguration()
                .bootUiDurableJournalSettings(
                        new BootUiProperties(),
                        new MockEnvironment().withProperty("spring.application.name", "orders"),
                        new GenericApplicationContext(),
                        RunIdentity.start());

        assertThat(settings.enabled()).isFalse();
        assertThat(settings.namespaceId()).matches("local-[0-9a-f]{64}");
        assertThat(settings.applicationId()).endsWith(":orders");
        assertThat(settings.flushInterval()).isEqualTo(Duration.ofSeconds(5));
        assertThat(settings.maxPendingEntries()).isEqualTo(500);
        assertThat(settings.maxPendingBytes()).isEqualTo(32L * 1024 * 1024);
        assertThat(settings.hotMaxEntries()).isEqualTo(500);
        assertThat(settings.tablePrefix()).isEqualTo("bootui_activity");
        assertThat(settings.retention()).isEqualTo(Duration.ofDays(7));
        assertThat(settings.readerArchiveCrossNamespace()).isFalse();
    }

    @Test
    void jmsRecorderFactoryMapsIndependentJmsSettingsWithoutTransposition() {
        BootUiProperties properties = new BootUiProperties();
        BootUiProperties.Jms jms = properties.getJms();
        jms.setCaptureMessageId(false);
        jms.setMaxEntries(37);
        jms.setMaxMessageIdLength(24);

        JmsActivityRecorder recorder =
                new BootUiEngineConfiguration.JmsBackendConfiguration().bootUiJmsActivityRecorder(properties);

        assertThat(recorder.isEnabled()).isTrue();
        assertThat(recorder.isCaptureMessageId()).isFalse();
        assertThat(recorder.getMaxEntries()).isEqualTo(37);
        assertThat(recorder.getMaxMessageIdLength()).isEqualTo(24);
    }

    @Test
    void jmsRecorderFactoryHonorsTheDedicatedPanelToggle() {
        BootUiProperties properties = new BootUiProperties();
        properties.panel(BootUiPanels.JMS).setEnabled(false);

        JmsActivityRecorder recorder =
                new BootUiEngineConfiguration.JmsBackendConfiguration().bootUiJmsActivityRecorder(properties);

        assertThat(recorder.isEnabled()).isFalse();
    }

    @Test
    void jmsRecorderFactoryIsIndependentFromTheLiveActivityPanelToggle() {
        BootUiProperties properties = new BootUiProperties();
        properties.panel(BootUiPanels.ACTIVITY).setEnabled(false);

        JmsActivityRecorder recorder =
                new BootUiEngineConfiguration.JmsBackendConfiguration().bootUiJmsActivityRecorder(properties);

        assertThat(recorder.isEnabled()).isTrue();
    }

    @Test
    void activityStoreFactoryResolvesAvailableDataSource() {
        // Mirrors resolveRegistryReturnsAvailableRegistry: pins that the ActivityStore factory's own
        // DataSource-resolution helper (not ActivityStoreFactory.create itself, already fully tested in
        // bootui-engine) simply returns the available bean in the common, unambiguous case.
        DataSource dataSource = mock(DataSource.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<DataSource> dataSourceProvider = mock(ObjectProvider.class);
        when(dataSourceProvider.getIfAvailable()).thenReturn(dataSource);

        assertThat(BootUiEngineConfiguration.resolveActivityDataSource(dataSourceProvider))
                .isSameAs(dataSource);
    }

    @Test
    @SuppressWarnings("unchecked")
    void activityStoreFactoryResolvesDataSourceEvenWhenAmbiguous() {
        // Mirrors resolveRegistryFallsBackToFirstWhenAmbiguous: a host application may have more than one
        // DataSource bean (e.g. a routing/primary + audit datasource); getIfAvailable() throws in that case,
        // so the factory must fall back to the first one from orderedStream() rather than propagating and
        // failing BootUI's own startup.
        DataSource first = mock(DataSource.class);
        DataSource second = mock(DataSource.class);
        ObjectProvider<DataSource> dataSourceProvider = mock(ObjectProvider.class);
        when(dataSourceProvider.getIfAvailable())
                .thenThrow(new NoUniqueBeanDefinitionException(DataSource.class, 2, "two datasources"));
        when(dataSourceProvider.orderedStream()).thenReturn(Stream.of(first, second));

        assertThat(BootUiEngineConfiguration.resolveActivityDataSource(dataSourceProvider))
                .isSameAs(first);
    }

    private static final class RecordingLoggerProvider implements LoggerProvider {

        private final List<LoggerDto> loggers;

        private String lastSetName;

        RecordingLoggerProvider(List<LoggerDto> loggers) {
            this.loggers = loggers;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public LoggersReport rawLoggers() {
            return new LoggersReport(List.of("OFF", "ERROR", "WARN", "INFO", "DEBUG", "TRACE"), loggers);
        }

        @Override
        public LoggerDto setLevel(String name, String level) {
            this.lastSetName = name;
            return new LoggerDto(name, level, level);
        }
    }

    /**
     * Minimal {@link EntityManagerFactory} backed by JDK proxies that exposes a single mapped entity, so
     * the scanner does not short-circuit on an empty metamodel and the config rules (which read the
     * per-unit settings + active-profiles seam) actually evaluate. Mockito is avoided for the metamodel
     * types because they are generic interfaces; hand-rolled proxies keep the fixture dependency-free.
     */
    private static EntityManagerFactory stubFactoryWithOneEntity() {
        var nativeFactory = mock(org.hibernate.engine.spi.SessionFactoryImplementor.class);
        when(nativeFactory.getProperties()).thenReturn(java.util.Map.of("hibernate.hbm2ddl.auto", "update"));
        EntityType<?> entityType = (EntityType<?>) Proxy.newProxyInstance(
                BootUiEngineConfigurationTests.class.getClassLoader(),
                new Class<?>[] {EntityType.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getJavaType" -> SampleEntity.class;
                    case "getName" -> "SampleEntity";
                    case "getAttributes" -> Set.of();
                    case "toString" -> "StubEntityType";
                    default -> defaultValue(method);
                });
        Metamodel metamodel = (Metamodel) Proxy.newProxyInstance(
                BootUiEngineConfigurationTests.class.getClassLoader(),
                new Class<?>[] {Metamodel.class},
                (proxy, method, args) ->
                        "getEntities".equals(method.getName()) ? Set.of(entityType) : defaultValue(method));
        return (EntityManagerFactory) Proxy.newProxyInstance(
                BootUiEngineConfigurationTests.class.getClassLoader(),
                new Class<?>[] {EntityManagerFactory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetamodel" -> metamodel;
                    case "unwrap" -> nativeFactory;
                    default -> defaultValue(method);
                });
    }

    private static Object defaultValue(Method method) {
        Class<?> returnType = method.getReturnType();
        return returnType == boolean.class ? Boolean.FALSE : null;
    }

    private static boolean isSpringApiVersioningConfigured(
            Environment environment, ApplicationContext applicationContext) {
        try {
            Method method = BootUiEngineConfiguration.class.getDeclaredMethod(
                    "isSpringApiVersioningConfigured", Environment.class, ApplicationContext.class);
            method.setAccessible(true);
            return (boolean) method.invoke(null, environment, applicationContext);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("Failed to invoke isSpringApiVersioningConfigured", ex);
        }
    }

    private static final class SampleEntity {}

    @Test
    @SuppressWarnings("unchecked")
    void resolveRegistryReturnsAvailableRegistry() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> registries = mock(ObjectProvider.class);
        when(registries.getIfAvailable()).thenReturn(registry);

        assertThat(BootUiEngineConfiguration.resolveRegistry(registries)).isSameAs(registry);
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRegistryFallsBackToFirstWhenAmbiguous() {
        SimpleMeterRegistry first = new SimpleMeterRegistry();
        SimpleMeterRegistry second = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> registries = mock(ObjectProvider.class);
        when(registries.getIfAvailable()).thenThrow(new NoUniqueBeanDefinitionException(MeterRegistry.class, 2, "two"));
        when(registries.orderedStream()).thenReturn(Stream.of(first, second));

        assertThat(BootUiEngineConfiguration.resolveRegistry(registries)).isSameAs(first);
    }
}
