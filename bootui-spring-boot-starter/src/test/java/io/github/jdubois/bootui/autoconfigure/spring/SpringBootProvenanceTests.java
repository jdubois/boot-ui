package io.github.jdubois.bootui.autoconfigure.spring;

import static io.github.jdubois.bootui.autoconfigure.spring.SpringObservations.Fact.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.actuate.autoconfigure.context.ShutdownEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.env.EnvironmentEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.management.HeapDumpWebEndpointAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.AbstractApplicationContextRunner;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration;
import org.springframework.web.client.RestClient;

class SpringBootProvenanceTests {
    private final WebApplicationContextRunner actuator = new WebApplicationContextRunner()
            .withInitializer(context -> context.getEnvironment()
                    .setConversionService(new org.springframework.boot.convert.ApplicationConversionService()))
            .withConfiguration(AutoConfigurations.of(
                    EndpointAutoConfiguration.class,
                    WebEndpointAutoConfiguration.class,
                    ShutdownEndpointAutoConfiguration.class,
                    HeapDumpWebEndpointAutoConfiguration.class,
                    EnvironmentEndpointAutoConfiguration.class));
    private final WebApplicationContextRunner mvc = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TomcatServletWebServerAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    ErrorMvcAutoConfiguration.class));

    @Test
    void realActuatorEndpointDefaultsAndExplicitReadWriteGrants() {
        actuator.withPropertyValues("management.endpoints.web.exposure.include=heapdump,shutdown")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().known(ENDPOINTS)).isTrue();
                    assertThat(new DangerousActuatorEndpointsAccessibleRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                });
        actuator.withPropertyValues(
                        "management.endpoints.web.exposure.include=heapdump,shutdown",
                        "management.endpoint.heapdump.access=read-only",
                        "management.endpoint.shutdown.access=unrestricted")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(ENDPOINTS, Set.class))
                            .contains("heapdump", "shutdown");
                    assertThat(new DangerousActuatorEndpointsAccessibleRule()
                                    .evaluate(snapshot)
                                    .violationCount())
                            .isEqualTo(2);
                });
    }

    @Test
    void realActuatorDoesNotRequireReadingAnEndpointSupplier() {
        actuator.withPropertyValues("management.endpoints.web.exposure.include=env")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new SensitiveActuatorEndpointsExposedRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
    }

    @Test
    void actuatorAccessAndLegacyAliasesMatchBootTypedConversion() {
        for (String property : new String[] {
            "management.endpoint.heapdump.access=readonly",
            "management.endpoint.heapdump.enabled=on",
            "management.endpoints.access.default=readonly",
            "management.endpoints.enabled-by-default=on"
        }) {
            actuator.withPropertyValues("management.endpoints.web.exposure.include=heapdump", property)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var access = context.getBean(
                                        org.springframework.boot.actuate.endpoint.EndpointAccessResolver.class)
                                .accessFor(
                                        org.springframework.boot.actuate.endpoint.EndpointId.of("heapdump"),
                                        org.springframework.boot.actuate.endpoint.Access.NONE);
                        assertThat(access)
                                .isEqualTo(
                                        property.endsWith("readonly")
                                                ? org.springframework.boot.actuate.endpoint.Access.READ_ONLY
                                                : org.springframework.boot.actuate.endpoint.Access.UNRESTRICTED);
                        var result = new DangerousActuatorEndpointsAccessibleRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false));
                        assertThat(result.status()).as(property).isEqualTo("VIOLATION");
                        assertThat(result.violationCount()).isEqualTo(1);
                    });
        }
        actuator.withPropertyValues(
                        "management.endpoints.web.exposure.include=heapdump,shutdown",
                        "management.endpoint.heapdump.enabled=on",
                        "management.endpoint.shutdown.enabled=on",
                        "management.endpoints.access.max-permitted=readonly")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var result = new DangerousActuatorEndpointsAccessibleRule()
                            .evaluate(SpringInventory.discover(
                                    context.getBeanFactory(), context.getEnvironment(), false));
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.violationCount()).isEqualTo(1); // heapdump reads, no shutdown writes
                });
    }

    @Test
    void emptyActuatorSettingsFollowBootTypedInheritanceWithoutFalseConflicts() {
        for (String[] properties : new String[][] {
            {"management.endpoints.access.default=unrestricted", "management.endpoint.heapdump.access="},
            {"management.endpoints.enabled-by-default=on", "management.endpoint.heapdump.enabled="},
            {"management.endpoint.heapdump.access=", "management.endpoint.heapdump.enabled=on"},
            {"management.endpoint.heapdump.access=readonly", "management.endpoint.heapdump.enabled="},
            {"management.endpoints.access.default=", "management.endpoints.enabled-by-default=on"},
            {"management.endpoints.access.default=unrestricted", "management.endpoints.enabled-by-default="}
        }) {
            actuator.withPropertyValues("management.endpoints.web.exposure.include=heapdump")
                    .withPropertyValues(properties)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var access = context.getBean(
                                        org.springframework.boot.actuate.endpoint.EndpointAccessResolver.class)
                                .accessFor(
                                        org.springframework.boot.actuate.endpoint.EndpointId.of("heapdump"),
                                        org.springframework.boot.actuate.endpoint.Access.NONE);
                        assertThat(access).isNotEqualTo(org.springframework.boot.actuate.endpoint.Access.NONE);
                        var result = new DangerousActuatorEndpointsAccessibleRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false));
                        assertThat(result.status())
                                .as(String.join(", ", properties))
                                .isEqualTo("VIOLATION");
                        assertThat(result.violationCount()).isEqualTo(1);
                    });
        }
        actuator.withPropertyValues(
                        "management.endpoints.web.exposure.include=heapdump",
                        "management.endpoints.access.default=none",
                        "management.endpoint.heapdump.access=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var result = new DangerousActuatorEndpointsAccessibleRule()
                            .evaluate(SpringInventory.discover(
                                    context.getBeanFactory(), context.getEnvironment(), false));
                    assertThat(result.status()).isEqualTo("PASS");
                });
    }

    @Test
    void customEndpointAccessResolverIsUnknownAndIsNeverCalledByScanner() {
        var calls = new AtomicInteger();
        actuator.withPropertyValues("management.endpoints.web.exposure.include=env")
                .withBean(
                        "customAccess",
                        org.springframework.boot.actuate.endpoint.EndpointAccessResolver.class,
                        () -> (id, defaults) -> {
                            calls.incrementAndGet();
                            return org.springframework.boot.actuate.endpoint.Access.NONE;
                        })
                .run(context -> {
                    int before = calls.get();
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new SensitiveActuatorEndpointsExposedRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(calls).hasValue(before);
                });
        actuator.withPropertyValues("management.endpoints.web.exposure.include=env")
                .withBean(
                        "customAccess",
                        org.springframework.boot.actuate.endpoint.EndpointAccessResolver.class,
                        () ->
                                new org.springframework.boot.actuate.autoconfigure.endpoint
                                        .PropertiesEndpointAccessResolver(
                                        new org.springframework.mock.env.MockEnvironment()
                                                .withProperty("management.endpoints.access.default", "NONE")))
                .run(context -> assertThat(new SensitiveActuatorEndpointsExposedRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("SKIPPED"));
    }

    @Test
    void originAndFallbackErrorAdviceHasRealBootMvcProvenance() {
        mvc.withPropertyValues("spring.web.error.include-message=on-param").run(context -> {
            assertThat(context).hasNotFailed();
            SpringContext snapshot =
                    SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().yes(BOOT_WEB_SERVER)).isTrue();
            assertThat(new ResponseCompressionDisabledRule().evaluate(snapshot).status())
                    .isEqualTo("VIOLATION");
            assertThat(new ErrorDetailsExposedRule().evaluate(snapshot).status())
                    .isEqualTo("VIOLATION");
        });
    }

    @Test
    void multipartLimitsAreReadFromBootsDispatcherServletRegistration() {
        var multipart = mvc.withConfiguration(
                AutoConfigurations.of(org.springframework.boot.servlet.autoconfigure.MultipartAutoConfiguration.class));
        multipart.run(context -> {
            assertThat(context).hasNotFailed();
            var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().get(MULTIPART_MAX_REQUEST_SIZE, Long.class))
                    .isEqualTo(10L * 1024 * 1024);
            assertThat(new UnlimitedMultipartRequestRule().evaluate(snapshot).status())
                    .isEqualTo("PASS");
        });
        multipart
                .withPropertyValues(
                        "spring.servlet.multipart.max-request-size=-1", "spring.servlet.multipart.max-file-size=-1")
                .run(context -> {
                    var result = new UnlimitedMultipartRequestRule()
                            .evaluate(SpringInventory.discover(
                                    context.getBeanFactory(), context.getEnvironment(), false));
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.violationCount()).isEqualTo(1);
                });
        multipart
                .withPropertyValues("spring.servlet.multipart.max-file-size=-1")
                .run(context -> assertThat(new UnlimitedMultipartRequestRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("PASS"));
        multipart.withPropertyValues("spring.servlet.multipart.enabled=false").run(context -> {
            var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().yes(MULTIPART_DISABLED)).isTrue();
            assertThat(new UnlimitedMultipartRequestRule().evaluate(snapshot).status())
                    .isEqualTo("PASS");
        });
        new WebApplicationContextRunner()
                .run(context -> assertThat(new UnlimitedMultipartRequestRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .as("no Boot DispatcherServlet registration is unknown, not a pass")
                        .isEqualTo("SKIPPED"));
    }

    @Test
    void migrationModulesAreObservedWithoutInitializingThem() {
        new ApplicationContextRunner().run(context -> {
            var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().get(JACKSON2_AUTOCONFIGURATION, Boolean.class))
                    .isFalse();
            assertThat(snapshot.observations().get(PROPERTIES_MIGRATOR, Boolean.class))
                    .isFalse();
            assertThat(snapshot.observations().get(JAVA_FEATURE_VERSION, Integer.class))
                    .isEqualTo(Runtime.version().feature());
            assertThat(new Jackson2AutoConfigurationActiveRule()
                            .evaluate(snapshot)
                            .status())
                    .isEqualTo("PASS");
        });
        new ApplicationContextRunner()
                .withBean(SpringInventory.JACKSON2_AUTOCONFIGURATION_CLASS, Object.class, Object::new)
                .run(context -> assertThat(new Jackson2AutoConfigurationActiveRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("VIOLATION"));
    }

    @Test
    void customServerConfigurationDoesNotInventDisabledRuntime() {
        AtomicInteger customizations = new AtomicInteger();
        mvc.withBean(
                        "customServer",
                        WebServerFactoryCustomizer.class,
                        () -> factory -> customizations.incrementAndGet())
                .run(context -> {
                    int before = customizations.get();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new ResponseCompressionDisabledRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(customizations).hasValue(before);
                });
    }

    @Test
    void tomcatVirtualThreadCapRequiresObservedRegisteredBootCustomization() {
        // A mock servlet context is deliberately treated as a WAR by Boot and skips the embedded
        // Tomcat customization. Reactive wiring exercises the real shared customization without
        // opening a listening socket.
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.tomcat.autoconfigure.reactive.TomcatReactiveWebServerAutoConfiguration
                                .class))
                .withPropertyValues(
                        "spring.threads.virtual.enabled=" + (Runtime.version().feature() >= 21),
                        "server.tomcat.threads.max=200")
                .run(context -> {
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    var server = context.getBean(
                            org.springframework.boot.tomcat.reactive.TomcatReactiveWebServerFactory.class);
                    assertThat(snapshot.observations().known(BOOT_WEB_SERVER)).isTrue();
                    if (Runtime.version().feature() >= 21)
                        assertThat(snapshot.observations().known(TOMCAT_VIRTUAL_EXECUTOR))
                                .as(
                                        "registered protocol customizers: %s; connector customizers: %s; context customizers: %s",
                                        server.getProtocolHandlerCustomizers().stream()
                                                .map(c -> c.getClass().getName())
                                                .toList(),
                                        server.getConnectorCustomizers().stream()
                                                .map(c -> c.getClass().getName())
                                                .toList(),
                                        server.getContextCustomizers().stream()
                                                .map(c -> c.getClass().getName())
                                                .toList())
                                .isTrue();
                    assertThat(new RedundantTomcatThreadsRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo(Runtime.version().feature() >= 21 ? "VIOLATION" : "SKIPPED");
                });
    }

    @Test
    void reactiveBootOriginsAndFallbackErrorsUseTheSameQualifiedBoundaries() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.tomcat.autoconfigure.reactive.TomcatReactiveWebServerAutoConfiguration
                                .class,
                        org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration.class,
                        org.springframework.boot.webflux.autoconfigure.error.ErrorWebFluxAutoConfiguration.class))
                .withPropertyValues("spring.web.error.include-message=on-param")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(new ResponseCompressionDisabledRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                    assertThat(new ErrorDetailsExposedRule().evaluate(snapshot).status())
                            .isEqualTo("VIOLATION");
                });
    }

    @Test
    void jackson3AndBootBuilderConfigurationAreDistinguishedFromCustomBeans() {
        new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(JacksonAutoConfiguration.class, RestClientAutoConfiguration.class))
                .withPropertyValues("spring.jackson.use-jackson2-defaults=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new Jackson2DefaultsCompatibilityRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                    assertThat(new HttpClientTimeoutsUnsetRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        new ApplicationContextRunner()
                .withBean("custom", RestClient.class, RestClient::create)
                .run(context -> assertThat(new HttpClientTimeoutsUnsetRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("SKIPPED"));
    }

    @Test
    void confirmedManagedClientAbsenceIsNeutral() {
        for (boolean integrationsAbsent : new boolean[] {false, true}) {
            var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            if (integrationsAbsent) {
                factory.setBeanClassLoader(new FilteredClassLoader(
                        "org.springframework.web.client",
                        "org.springframework.web.reactive.function.client",
                        "org.springframework.boot.restclient",
                        "org.springframework.boot.http.client.autoconfigure.service"));
            }
            var snapshot = SpringInventory.discover(factory, new org.springframework.mock.env.MockEnvironment(), false);
            assertThat(new HttpClientTimeoutsUnsetRule().evaluate(snapshot).status())
                    .isEqualTo("SKIPPED");
            var evidence = SpringScanner.evidence(snapshot);
            assertThat(evidence.coverageComplete()).isTrue();
            assertThat(evidence.limitations()).isEmpty();
            assertThat(evidence.usable()).isFalse();
        }
    }

    @Test
    void inheritedAndOpaqueClientsDoNotBecomeConfirmedAbsence() {
        var parent = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        parent.registerSingleton("client", RestClient.create());
        var child = new org.springframework.beans.factory.support.DefaultListableBeanFactory(parent);
        assertUnknownClientScope(child);

        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var creations = new AtomicInteger();
        var definition = new org.springframework.beans.factory.support.RootBeanDefinition(Object.class);
        definition.setLazyInit(true);
        definition.setInstanceSupplier(() -> {
            creations.incrementAndGet();
            return RestClient.create();
        });
        factory.registerBeanDefinition("opaqueClient", definition);
        assertUnknownClientScope(factory);
        assertThat(creations).hasValue(0);
    }

    @Test
    void lazyCustomBuilderAndCustomServicePropertiesRemainUnknown() {
        var creations = new AtomicInteger();
        for (boolean filtered : new boolean[] {false, true}) {
            var runner = new ApplicationContextRunner();
            if (filtered) runner = runner.withClassLoader(new FilteredClassLoader(RestClient.Builder.class));
            runner.withBean(
                            "builder",
                            RestClient.Builder.class,
                            () -> {
                                creations.incrementAndGet();
                                return RestClient.builder();
                            },
                            definition -> definition.setLazyInit(true))
                    .run(context -> assertUnknownClientScope(context.getBeanFactory()));
        }
        assertThat(creations).hasValue(0);
        // A metadata-only lazy subtype avoids changing Mockito's JVM-wide mock-maker registry.
        Class<?> properties = new net.bytebuddy.ByteBuddy()
                .subclass(
                        org.springframework.boot.http.client.autoconfigure.service.HttpServiceClientProperties.class,
                        net.bytebuddy.dynamic.scaffold.subclass.ConstructorStrategy.Default.NO_CONSTRUCTORS)
                .name("app.advisoraudit.CustomServiceProperties")
                .make()
                .load(getClass().getClassLoader())
                .getLoaded();
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var definition = new org.springframework.beans.factory.support.RootBeanDefinition(properties);
        definition.setLazyInit(true);
        factory.registerBeanDefinition("customProperties", definition);
        assertUnknownClientScope(factory);
        assertThat(factory.containsSingleton("customProperties")).isFalse();
    }

    @Test
    @SuppressWarnings("removal") // These are the supertypes under which legacy RestTemplate beans can be declared.
    void lazyBroaderHttpClientDeclarationsRemainUnknown() {
        var creations = new AtomicInteger();
        for (Class<?> declaration : java.util.List.of(
                org.springframework.web.client.RestOperations.class,
                org.springframework.http.client.support.HttpAccessor.class,
                org.springframework.http.client.support.InterceptingHttpAccessor.class)) {
            var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
            var definition = new org.springframework.beans.factory.support.RootBeanDefinition(declaration);
            definition.setLazyInit(true);
            definition.setInstanceSupplier(() -> {
                creations.incrementAndGet();
                return new org.springframework.web.client.RestTemplate();
            });
            factory.registerBeanDefinition("client", definition);
            assertUnknownClientScope(factory);
        }
        assertThat(creations).hasValue(0);
    }

    @Test
    void positiveBootClientEvidenceDoesNotProbeForAbsence() {
        var lookups = new AtomicInteger();
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RestClientAutoConfiguration.class))
                .withPropertyValues("spring.http.clients.connect-timeout=1s", "spring.http.clients.read-timeout=2s")
                .run(context -> {
                    var factory = context.getBeanFactory();
                    ClassLoader original = factory.getBeanClassLoader();
                    factory.setBeanClassLoader(new ClassLoader(original) {
                        @Override
                        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                            if (name.equals("org.springframework.web.client.RestClient")) {
                                lookups.incrementAndGet();
                                throw new IllegalStateException("Unnecessary absence probe");
                            }
                            return super.loadClass(name, resolve);
                        }
                    });
                    try {
                        var snapshot = SpringInventory.discover(factory, context.getEnvironment(), false);
                        assertThat(snapshot.observations().yes(HTTP_CLIENT_DEFAULTS))
                                .isTrue();
                        assertThat(new HttpClientTimeoutsUnsetRule()
                                        .evaluate(snapshot)
                                        .status())
                                .isEqualTo("PASS");
                        assertThat(lookups).hasValue(0);
                    } finally {
                        factory.setBeanClassLoader(original);
                    }
                });
    }

    @Test
    void uncheckedLoaderFailureIsReportedWithoutDisablingOtherRules() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        factory.setBeanClassLoader(new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("org.springframework.web.client.RestClient")) {
                    throw new IllegalStateException("private-loader-failure");
                }
                return super.loadClass(name, resolve);
            }
        });
        var report = new SpringScanner(
                        factory, new org.springframework.mock.env.MockEnvironment(), false, Clock.systemUTC())
                .scan();
        assertThat(report.scan().status()).isEqualTo("SCANNED");
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.evidence().limitations()).anyMatch(reason -> reason.startsWith("SPRING-WEB-005:"));
        assertThat(report.toString()).doesNotContain("private-loader-failure");
    }

    @Test
    void clientContractInAnIsolatedBeanClassLoaderIsNotConfirmedAbsent() throws Exception {
        Class<?> contract = new net.bytebuddy.ByteBuddy()
                .makeInterface()
                .name("org.springframework.web.client.RestClient$Builder")
                .make()
                .load(new java.net.URLClassLoader(new java.net.URL[0], null))
                .getLoaded();
        Object client = java.lang.reflect.Proxy.newProxyInstance(
                contract.getClassLoader(), new Class<?>[] {contract}, (proxy, method, args) -> {
                    throw new AssertionError("Discovery must not invoke isolated client callbacks");
                });
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        factory.registerSingleton("isolatedBuilder", client);
        assertUnknownClientScope(factory);
    }

    @Test
    void uninstantiatedFactoryAndBrokenOptionalContractRemainUnknown() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var definition =
                new org.springframework.beans.factory.support.RootBeanDefinition(SpringInventoryTests.Factory.class);
        definition.setLazyInit(true);
        factory.registerBeanDefinition("factory", definition);
        assertUnknownClientScope(factory);
        assertThat(factory.containsSingleton("factory")).isFalse();

        var broken = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        broken.setBeanClassLoader(new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("org.springframework.web.client.RestClient")) {
                    throw new NoClassDefFoundError("private-contract-linkage-failure");
                }
                return super.loadClass(name, resolve);
            }
        });
        assertUnknownClientScope(broken);
    }

    private static void assertUnknownClientScope(
            org.springframework.beans.factory.config.ConfigurableListableBeanFactory factory) {
        var snapshot = SpringInventory.discover(factory, new org.springframework.mock.env.MockEnvironment(), false);
        assertThat(new HttpClientTimeoutsUnsetRule().evaluate(snapshot).status())
                .isEqualTo("SKIPPED");
        var evidence = SpringScanner.evidence(snapshot);
        assertThat(evidence.coverageComplete()).isFalse();
        assertThat(evidence.usable()).isFalse();
        assertThat(evidence.limitations()).anyMatch(reason -> reason.startsWith("SPRING-WEB-005:"));
        assertThat(evidence.toString()).doesNotContain("private-contract-linkage-failure");
    }

    @Test
    void optionalIntegrationAbsenceKeepsScanningAvailable() {
        new ApplicationContextRunner()
                .withClassLoader(new FilteredClassLoader(
                        "jakarta.persistence",
                        "org.springframework.orm",
                        "reactor",
                        "io.r2dbc",
                        "com.zaxxer.hikari",
                        "org.springframework.boot.actuate",
                        "org.springframework.boot.tomcat"))
                .run(context -> {
                    var report = new SpringScanner(
                                    context.getBeanFactory(), context.getEnvironment(), false, Clock.systemUTC())
                            .scan();
                    assertThat(report.scan().status()).isEqualTo("SCANNED");
                    assertThat(report.rulesEvaluated()).isEqualTo(46);
                });
    }

    @Test
    void actuatorExposureRulesDeferForApplicationSecurityChainsAndIgnoreBootUiOwnChains() {
        String[] exposedProps = {
            "management.endpoints.web.exposure.include=*,heapdump,shutdown",
            "management.endpoint.heapdump.access=read-only",
            "management.endpoint.shutdown.access=unrestricted",
            "management.endpoint.env.show-values=always"
        };
        org.springframework.web.server.WebFilter noopWebFilter = (exchange, chain) -> chain.filter(exchange);
        var customNameBootUiDef = new org.springframework.beans.factory.support.RootBeanDefinition(
                org.springframework.security.web.SecurityFilterChain.class,
                () -> new org.springframework.security.web.DefaultSecurityFilterChain(
                        org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE));
        customNameBootUiDef.setFactoryBeanName(
                "io.github.jdubois.bootui.autoconfigure.BootUiSpringSecurityAutoConfiguration");
        actuator.withPropertyValues(exposedProps)
                .withBean(
                        "bootUiSecurityFilterChain",
                        org.springframework.security.web.SecurityFilterChain.class,
                        () -> new org.springframework.security.web.DefaultSecurityFilterChain(
                                org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE))
                .withBean(
                        "bootUiReactiveSecurityWebFilterChain",
                        org.springframework.security.web.server.SecurityWebFilterChain.class,
                        () -> new org.springframework.security.web.server.MatcherSecurityWebFilterChain(
                                org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers
                                        .anyExchange(),
                                java.util.List.of(noopWebFilter)))
                .withBean(
                        "aliasedBootUiChain",
                        org.springframework.security.web.server.SecurityWebFilterChain.class,
                        () -> new org.springframework.security.web.server.MatcherSecurityWebFilterChain(
                                org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers
                                        .anyExchange(),
                                java.util.List.of(noopWebFilter)))
                .withInitializer(context -> {
                    context.getBeanFactory().registerAlias("aliasedBootUiChain", "bootUiSecurityWebFilterChain");
                    ((org.springframework.beans.factory.support.BeanDefinitionRegistry) context.getBeanFactory())
                            .registerBeanDefinition("factoryAttributedBootUiChain", customNameBootUiDef);
                })
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.applicationSecurityChainPresent()).isFalse();
                    assertThat(new ActuatorExposeAllRule().evaluate(snapshot).status())
                            .isEqualTo("VIOLATION");
                    assertThat(new DangerousActuatorEndpointsAccessibleRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                    assertThat(new ActuatorShowValuesAlwaysRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        actuator.withPropertyValues(exposedProps)
                .withBean(
                        "bootUiSecurityFilterChain",
                        org.springframework.security.web.SecurityFilterChain.class,
                        () -> new org.springframework.security.web.DefaultSecurityFilterChain(
                                org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE))
                .withBean(
                        "applicationSecurityFilterChain",
                        org.springframework.security.web.SecurityFilterChain.class,
                        () -> new org.springframework.security.web.DefaultSecurityFilterChain(
                                org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE))
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.applicationSecurityChainPresent()).isTrue();
                    assertThat(new ActuatorExposeAllRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(new SensitiveActuatorEndpointsExposedRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(new DangerousActuatorEndpointsAccessibleRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(new ActuatorShowValuesAlwaysRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(SpringScanner.evidence(snapshot).coverageComplete())
                            .isTrue();
                });
        actuator.withPropertyValues(exposedProps)
                .withBean(
                        "bootUiReactiveSecurityWebFilterChain",
                        org.springframework.security.web.server.SecurityWebFilterChain.class,
                        () -> new org.springframework.security.web.server.MatcherSecurityWebFilterChain(
                                org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers
                                        .anyExchange(),
                                java.util.List.of(noopWebFilter)))
                .withBean(
                        "applicationSecurityWebFilterChain",
                        org.springframework.security.web.server.SecurityWebFilterChain.class,
                        () -> new org.springframework.security.web.server.MatcherSecurityWebFilterChain(
                                org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers
                                        .anyExchange(),
                                java.util.List.of(noopWebFilter)))
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(snapshot.applicationSecurityChainPresent()).isTrue();
                    assertThat(new ActuatorExposeAllRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(new SensitiveActuatorEndpointsExposedRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(new DangerousActuatorEndpointsAccessibleRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(new ActuatorShowValuesAlwaysRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(SpringScanner.evidence(snapshot).coverageComplete())
                            .isTrue();
                });
    }

    @Test
    void bootServiceGroupBindingDoesNotLetOneCompleteGroupHideAnother() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.http.client.autoconfigure.service
                                .HttpServiceClientPropertiesAutoConfiguration.class))
                .withPropertyValues(
                        "spring.http.serviceclient.complete.connect-timeout=2s",
                        "spring.http.serviceclient.complete.read-timeout=3s",
                        "spring.http.serviceclient.partial.connect-timeout=2s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().yes(HTTP_SERVICE_GROUPS)).isTrue();
                    var result = new HttpClientTimeoutsUnsetRule().evaluate(snapshot);
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.violationCount()).isEqualTo(1);
                });
    }

    @Test
    void dormantResilienceAndInfrastructureRulesVerifyRealBeanFactoryProcessors() {
        new ApplicationContextRunner()
                .withBean(
                        "resilientBean",
                        app.advisoraudit.ApplicationFixtures.SampleResilientAndInfraBean.class,
                        app.advisoraudit.ApplicationFixtures.SampleResilientAndInfraBean::new)
                .run(context -> {
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    var resilienceResult = new DormantResilienceAnnotationsRule().evaluate(snapshot);
                    assertThat(resilienceResult.status()).isEqualTo("VIOLATION");
                    assertThat(resilienceResult.violationCount()).isEqualTo(3);
                    assertThat(resilienceResult.sampleViolations())
                            .anySatisfy(d -> assertThat(d).contains("coreRetry", "RetryAnnotationBeanPostProcessor"))
                            .anySatisfy(d ->
                                    assertThat(d).contains("concurrencyLimited", "ConcurrencyLimitBeanPostProcessor"))
                            .anySatisfy(d -> assertThat(d).contains("springRetry", "RetryConfiguration"));

                    var infraResult = new DormantInfrastructureAnnotationsRule().evaluate(snapshot);
                    assertThat(infraResult.status()).isEqualTo("VIOLATION");
                    assertThat(infraResult.severity()).isEqualTo("HIGH");
                    assertThat(infraResult.violationCount()).isEqualTo(3);
                    assertThat(infraResult.sampleViolations())
                            .anySatisfy(d -> assertThat(d).contains("asyncWork", "@EnableAsync"))
                            .anySatisfy(d -> assertThat(d).contains("cachedLookup", "@EnableCaching"))
                            .anySatisfy(d -> assertThat(d).contains("transactionalUpdate", "TransactionManager"))
                            .noneSatisfy(d -> assertThat(d).contains("scheduledTick"));
                    var schedulingResult = new DormantSchedulingAnnotationsRule().evaluate(snapshot);
                    assertThat(schedulingResult.status()).isEqualTo("VIOLATION");
                    assertThat(schedulingResult.severity()).isEqualTo("MEDIUM");
                    assertThat(schedulingResult.violationCount()).isOne();
                    assertThat(schedulingResult.sampleViolations())
                            .singleElement()
                            .asString()
                            .contains("scheduledTick", "intentionally disabled");
                });

        new ApplicationContextRunner()
                .withUserConfiguration(EnabledResilienceAndInfraConfig.class)
                .withInitializer(context -> ((org.springframework.beans.factory.support.BeanDefinitionRegistry)
                                context.getBeanFactory())
                        .registerBeanDefinition(
                                "org.springframework.retry.annotation.RetryConfiguration",
                                new org.springframework.beans.factory.support.RootBeanDefinition(
                                        org.springframework.retry.annotation.RetryConfiguration.class)))
                .withBean(
                        "resilientBean",
                        app.advisoraudit.ApplicationFixtures.SampleResilientAndInfraBean.class,
                        app.advisoraudit.ApplicationFixtures.SampleResilientAndInfraBean::new)
                .run(context -> {
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new DormantResilienceAnnotationsRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(new DormantInfrastructureAnnotationsRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(new DormantSchedulingAnnotationsRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                });

        var interfaceFactory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var interfaceDef = new org.springframework.beans.factory.support.RootBeanDefinition(
                app.advisoraudit.ApplicationFixtures.AnnotatedAsyncInterface.class, () -> {
                    throw new AssertionError("must not instantiate lazy supplier");
                });
        interfaceDef.setLazyInit(true);
        interfaceFactory.registerBeanDefinition("interfaceAsyncBean", interfaceDef);
        var interfaceSnapshot =
                SpringInventory.discover(interfaceFactory, new org.springframework.mock.env.MockEnvironment(), false);
        var interfaceResult = new DormantInfrastructureAnnotationsRule().evaluate(interfaceSnapshot);
        assertThat(interfaceResult.status()).isEqualTo("VIOLATION");
        assertThat(interfaceResult.sampleViolations())
                .anySatisfy(d -> assertThat(d).contains("interfaceAsyncBean", "runAsync", "@EnableAsync"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void schedulingAbsenceIsAMediumReviewOnBothSpringStacks(boolean reactive) {
        for (String mode : List.of("absent", "property-disabled", "profile-disabled")) {
            var runner = schedulingReviewRunner(reactive)
                    .withBean(
                            "scheduledTasks",
                            app.advisoraudit.ApplicationFixtures.SchedulingReviewTasks.class,
                            app.advisoraudit.ApplicationFixtures.SchedulingReviewTasks::new);
            if ("property-disabled".equals(mode)) {
                runner = runner.withUserConfiguration(PropertySchedulingConfig.class)
                        .withPropertyValues("audit.scheduling.enabled=false");
            } else if ("profile-disabled".equals(mode)) {
                runner = runner.withUserConfiguration(ProfileSchedulingConfig.class)
                        .withPropertyValues("spring.profiles.active=dev");
            }
            runner.run(context -> {
                assertThat(context).hasNotFailed();
                var application = context.getSourceApplicationContext();
                assertThat(application
                                .getBeanFactory()
                                .containsBean(
                                        "org.springframework.scheduling.config.internalScheduledAnnotationProcessor"))
                        .as(mode)
                        .isFalse();
                var snapshot =
                        SpringInventory.discover(application.getBeanFactory(), application.getEnvironment(), reactive);
                var review = new DormantSchedulingAnnotationsRule().evaluate(snapshot);
                assertThat(review.id()).isEqualTo("SPRING-WIRING-012");
                assertThat(review.status()).isEqualTo("VIOLATION");
                assertThat(review.severity()).isEqualTo("MEDIUM");
                assertThat(review.violationCount()).isEqualTo(2);
                assertThat(review.sampleViolations())
                        .anySatisfy(d -> assertThat(d).contains("privateTick"))
                        .anySatisfy(d -> assertThat(d).contains("repeatedTick"))
                        .allSatisfy(d -> assertThat(d)
                                .contains("intentionally disabled", "ScheduledTaskHolder")
                                .doesNotContain("add @EnableScheduling"));
                assertThat(SpringScanner.evidence(snapshot).coverageComplete()).isTrue();
                assertThat(new DormantInfrastructureAnnotationsRule()
                                .evaluate(snapshot)
                                .status())
                        .isEqualTo("PASS");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void enabledSchedulingWithDisabledCronExpressionsDoesNotNeedInfrastructureReview(boolean reactive) {
        schedulingReviewRunner(reactive)
                .withBean(
                        "disabledCronTasks",
                        app.advisoraudit.ApplicationFixtures.DisabledCronTasks.class,
                        app.advisoraudit.ApplicationFixtures.DisabledCronTasks::new)
                .withUserConfiguration(PropertySchedulingConfig.class)
                .withPropertyValues("audit.scheduling.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var application = context.getSourceApplicationContext();
                    assertThat(
                                    application
                                            .getBeanFactory()
                                            .containsBean(
                                                    "org.springframework.scheduling.config.internalScheduledAnnotationProcessor"))
                            .isTrue();
                    var processor = application
                            .getBeanFactory()
                            .getBean(
                                    "org.springframework.scheduling.config.internalScheduledAnnotationProcessor",
                                    org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor
                                            .class);
                    assertThat(processor.getScheduledTasks()).isEmpty();
                    var snapshot = SpringInventory.discover(
                            application.getBeanFactory(), application.getEnvironment(), reactive);
                    assertThat(new DormantSchedulingAnnotationsRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(snapshot.dormantSchedulingBeans()).isEmpty();
                });
    }

    @Test
    void scheduledTaskHolderMetadataStillPreventsAnAbsenceFindingWithoutInstantiation() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var holder = new org.springframework.beans.factory.support.RootBeanDefinition(
                org.springframework.scheduling.config.ScheduledTaskHolder.class, () -> {
                    throw new AssertionError("must not instantiate lazy task holder");
                });
        holder.setLazyInit(true);
        factory.registerBeanDefinition("customTaskHolder", holder);
        factory.registerBeanDefinition(
                "scheduledTasks",
                new org.springframework.beans.factory.support.RootBeanDefinition(
                        app.advisoraudit.ApplicationFixtures.SchedulingReviewTasks.class));
        var snapshot = SpringInventory.discover(factory, new org.springframework.mock.env.MockEnvironment(), false);
        assertThat(new DormantSchedulingAnnotationsRule().evaluate(snapshot).status())
                .isEqualTo("PASS");
        assertThat(factory.containsSingleton("customTaskHolder")).isFalse();
        assertThat(factory.containsSingleton("scheduledTasks")).isFalse();
    }

    private AbstractApplicationContextRunner<?, ?, ?> schedulingReviewRunner(boolean reactive) {
        return reactive ? new ReactiveWebApplicationContextRunner() : new WebApplicationContextRunner();
    }

    @Test
    void virtualThreadTaskExecutionBackoffPoolAndShutdownRulesVerifyRealBootAutoConfiguration() {
        boolean virtualThreadsSupported = Runtime.version().feature() >= 21;
        ApplicationContextRunner taskRunner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration.class,
                        org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration.class));

        taskRunner
                .withPropertyValues("spring.threads.virtual.enabled=true")
                .withBean("customExecutor", java.util.concurrent.Executor.class, () -> Runnable::run)
                .run(context -> {
                    assertThat(context).doesNotHaveBean("applicationTaskExecutor");
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    var backoff = new VirtualThreadsExecutorBackoffRule().evaluate(snapshot);
                    assertThat(backoff.status()).isEqualTo(virtualThreadsSupported ? "VIOLATION" : "SKIPPED");
                    if (virtualThreadsSupported) {
                        assertThat(backoff.sampleViolations().get(0))
                                .contains("customExecutor", "spring.task.execution.mode=force");
                    }
                });

        taskRunner
                .withPropertyValues(
                        "spring.threads.virtual.enabled=true",
                        "spring.task.execution.mode=force",
                        "spring.task.execution.pool.max-size=50",
                        "spring.task.scheduling.pool.size=4",
                        "spring.task.execution.shutdown.await-termination=true")
                .withUserConfiguration(SchedulingOnlyConfig.class)
                .withBean("customExecutor", java.util.concurrent.Executor.class, () -> Runnable::run)
                .run(context -> {
                    assertThat(context).hasBean("applicationTaskExecutor");
                    assertThat(context).hasBean("taskScheduler");
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new VirtualThreadsExecutorBackoffRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo(virtualThreadsSupported ? "PASS" : "SKIPPED");
                    var ignoredPool = new IgnoredVirtualThreadPoolPropertiesRule().evaluate(snapshot);
                    assertThat(ignoredPool.status()).isEqualTo(virtualThreadsSupported ? "VIOLATION" : "SKIPPED");
                    if (virtualThreadsSupported) {
                        assertThat(ignoredPool.violationCount()).isEqualTo(2);
                    }
                    var incompleteShutdown = new IncompleteTaskShutdownTerminationRule().evaluate(snapshot);
                    assertThat(incompleteShutdown.status()).isEqualTo("VIOLATION");
                    assertThat(incompleteShutdown.violationCount()).isEqualTo(1);
                });
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.resilience.annotation.EnableResilientMethods
    @org.springframework.scheduling.annotation.EnableAsync
    @org.springframework.scheduling.annotation.EnableScheduling
    @org.springframework.cache.annotation.EnableCaching
    @org.springframework.transaction.annotation.EnableTransactionManagement
    static class EnabledResilienceAndInfraConfig {
        @org.springframework.context.annotation.Bean
        org.springframework.cache.CacheManager cacheManager() {
            return new org.springframework.cache.support.NoOpCacheManager();
        }

        @org.springframework.context.annotation.Bean
        org.springframework.transaction.PlatformTransactionManager transactionManager() {
            return new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(
                        Object transaction, org.springframework.transaction.TransactionDefinition definition) {}

                @Override
                protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {}

                @Override
                protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {}
            };
        }
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.scheduling.annotation.EnableScheduling
    static class SchedulingOnlyConfig {}

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.scheduling.annotation.EnableScheduling
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            name = "audit.scheduling.enabled",
            havingValue = "true")
    static class PropertySchedulingConfig {}

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.scheduling.annotation.EnableScheduling
    @org.springframework.context.annotation.Profile("scheduled")
    static class ProfileSchedulingConfig {}
}
