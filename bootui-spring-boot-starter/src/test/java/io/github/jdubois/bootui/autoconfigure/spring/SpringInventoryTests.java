package io.github.jdubois.bootui.autoconfigure.spring;

import static io.github.jdubois.bootui.autoconfigure.spring.SpringObservations.Fact.*;
import static org.assertj.core.api.Assertions.assertThat;

import app.advisoraudit.ApplicationFixtures;
import com.zaxxer.hikari.HikariDataSource;
import io.github.jdubois.bootui.autoconfigure.spring.SpringModel.PooledExecutorRef;
import io.github.jdubois.bootui.autoconfigure.spring.SpringObservations.AsyncSelection;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.http.codec.CodecCustomizer;
import org.springframework.boot.http.codec.autoconfigure.CodecsAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

class SpringInventoryTests {
    private final ApplicationContextRunner tasks = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
            .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class);

    @Test
    void realContextScanNeverConstructsLazyFactoryBeansOrRequestsTheirProducts() {
        Factory.constructed.set(0);
        Factory.products.set(0);
        new ReactiveWebApplicationContextRunner()
                .withBean("factory", Factory.class, Factory::new, definition -> definition.setLazyInit(true))
                .withBean(ApplicationFixtures.Handler.class)
                .run(context -> {
                    assertThat(Factory.constructed).hasValue(0);
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(Factory.constructed).hasValue(0);
                    assertThat(Factory.products).hasValue(0);
                    assertThat(snapshot.reactiveHandlerMethodCount()).isEqualTo(1);
                    new SpringScanner(context.getBeanFactory(), context.getEnvironment(), true, Clock.systemUTC())
                            .scan();
                    assertThat(Factory.constructed).hasValue(0);
                    assertThat(Factory.products).hasValue(0);
                });
    }

    @Test
    void manualSingletonFlagsAreUnknownAndAliasesDoNotDuplicateCandidates() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("manual", new HikariDataSource());
        factory.registerAlias("manual", "alias");
        SpringContext snapshot = SpringInventory.discover(factory, new MockEnvironment(), false);
        assertThat(snapshot.dataSources()).hasSize(1);
        assertThat(snapshot.dataSources().get(0).metadataKnown()).isFalse();
        assertThat(snapshot.dataSources().get(0).aliases()).contains("alias");
        assertThat(new AmbiguousDataSourceRule().evaluate(snapshot).status()).isEqualTo("SKIPPED");
    }

    @Test
    void effectiveFactoryFlagsOverrideContradictoryEnvironment() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.setAllowBeanDefinitionOverriding(false);
        factory.setAllowCircularReferences(false);
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.main.allow-bean-definition-overriding", "true")
                .withProperty("spring.main.allow-circular-references", "true");
        SpringContext snapshot = SpringInventory.discover(factory, env, false);
        assertThat(new BeanDefinitionOverridingRule().evaluate(snapshot).status())
                .isEqualTo("PASS");
        assertThat(new CircularReferencesAllowedRule().evaluate(snapshot).status())
                .isEqualTo("PASS");
        factory.setAllowBeanDefinitionOverriding(true);
        factory.setAllowCircularReferences(true);
        snapshot = SpringInventory.discover(factory, env, false);
        assertThat(new BeanDefinitionOverridingRule().evaluate(snapshot).status())
                .isEqualTo("VIOLATION");
        assertThat(new CircularReferencesAllowedRule().evaluate(snapshot).status())
                .isEqualTo("VIOLATION");
    }

    @Test
    void beanProductTypesInheritedFieldsBindingAndScopesAreObservedNonEagerly() throws Exception {
        new ApplicationContextRunner()
                .withUserConfiguration(Class.forName("DefaultPackageAdvisorConfiguration"))
                .withBean(
                        "counter",
                        ApplicationFixtures.Counter.class,
                        ApplicationFixtures.Counter::new,
                        definition -> definition.setLazyInit(true))
                .withBean(
                        "bound",
                        ApplicationFixtures.BoundCounter.class,
                        ApplicationFixtures.BoundCounter::new,
                        definition -> definition.setLazyInit(true))
                .withBean(
                        "prototype",
                        ApplicationFixtures.Counter.class,
                        ApplicationFixtures.Counter::new,
                        definition -> definition.setScope("prototype"))
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(context.getBeanFactory().containsSingleton("counter"))
                            .isFalse();
                    assertThat(snapshot.defaultPackageBeans()).contains("advisorProduct");
                    assertThat(snapshot.mutableSingletonFields())
                            .hasSize(2)
                            .anyMatch(field -> field.endsWith("#count"))
                            .anyMatch(field -> field.endsWith("#inherited"))
                            .noneMatch(field -> field.contains("injected")
                                    || field.contains("configured")
                                    || field.contains("global"));
                });
    }

    @Test
    void bootUiControllersNeverCountAsApplicationReactiveHandlers() {
        new ReactiveWebApplicationContextRunner()
                .withBean(InternalHandler.class)
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(snapshot.reactiveHandlerMethodCount()).isZero();
                });
    }

    @Test
    void kotlinAccessorBackedFieldsAreExcludedButExposedFieldsRemainVisible() {
        // Model Kotlin's emitted shape in an isolated loader; do not put a partial Kotlin runtime
        // on the application's classpath (which would change Boot's own optional-Kotlin conditions).
        var marker = new net.bytebuddy.ByteBuddy()
                .makeAnnotation()
                .name("kotlin.Metadata")
                .annotateType(net.bytebuddy.description.annotation.AnnotationDescription.Builder.ofType(
                                java.lang.annotation.Retention.class)
                        .define("value", java.lang.annotation.RetentionPolicy.RUNTIME)
                        .build())
                .make()
                .load(getClass().getClassLoader())
                .getLoaded()
                .asSubclass(java.lang.annotation.Annotation.class);
        Class<?> type = new net.bytebuddy.ByteBuddy()
                .subclass(Object.class)
                .name("app.advisoraudit.KotlinFields")
                .annotateType(net.bytebuddy.description.annotation.AnnotationDescription.Builder.ofType(marker)
                        .build())
                .defineField("lateinit", String.class, java.lang.reflect.Modifier.PUBLIC)
                .defineField("exposed", String.class, java.lang.reflect.Modifier.PUBLIC)
                .defineMethod("getLateinit", String.class, java.lang.reflect.Modifier.PUBLIC)
                .intercept(net.bytebuddy.implementation.FieldAccessor.ofField("lateinit"))
                .defineMethod("setLateinit", void.class, java.lang.reflect.Modifier.PUBLIC)
                .withParameters(String.class)
                .intercept(net.bytebuddy.implementation.FieldAccessor.ofField("lateinit"))
                .make()
                .load(marker.getClassLoader())
                .getLoaded();
        var factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("kotlin", new RootBeanDefinition(type));
        var snapshot = SpringInventory.discover(factory, new MockEnvironment(), false);
        assertThat(snapshot.mutableSingletonFields()).singleElement().asString().endsWith("#exposed");
    }

    @Test
    void frameworkAsyncFallbackAndPlainExecutorAliasFollowDifferentPaths() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                            .isEqualTo(AsyncSelection.FRAMEWORK_FALLBACK);
                    assertThat(new AsyncWithoutCustomExecutorRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                .withBean("plain", Executor.class, () -> command -> {})
                .withInitializer(context -> context.getBeanFactory().registerAlias("plain", "taskExecutor"))
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                            .isEqualTo(AsyncSelection.SELECTED);
                    assertThat(new AsyncWithoutCustomExecutorRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                });
    }

    @Test
    void repeatedBeanTypesDoNotExhaustDiscoveryWithOrWithoutAsyncDeclarations() {
        for (Class<?> type : java.util.List.of(
                Object.class, ApplicationFixtures.QualifiedAsync.class, ApplicationFixtures.MixedAsync.class)) {
            tasks.withInitializer(context -> {
                        var factory = (DefaultListableBeanFactory) context.getBeanFactory();
                        for (int i = 0; i < 900; i++) {
                            RootBeanDefinition definition = new RootBeanDefinition(type);
                            definition.setLazyInit(true);
                            factory.registerBeanDefinition("repeated" + i, definition);
                        }
                    })
                    .run(context -> {
                        var snapshot =
                                SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                        assertThat(snapshot.observations().incomplete()).isEmpty();
                        assertThat(snapshot.observations().yes(ASYNC_QUALIFIED_ONLY))
                                .isEqualTo(type == ApplicationFixtures.QualifiedAsync.class);
                        if (type != ApplicationFixtures.QualifiedAsync.class) {
                            assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                                    .isEqualTo(AsyncSelection.SELECTED);
                        }
                        assertThat(context.getBeanFactory().containsSingleton("repeated0"))
                                .isFalse();
                    });
        }
    }

    @Test
    void repeatedFactoryProductsReuseBoundPropertyMetadata() {
        var factory = new DefaultListableBeanFactory();
        var owner = new RootBeanDefinition(SpringInventoryTests.class);
        owner.setLazyInit(true);
        factory.registerBeanDefinition("factoryOwner", owner);
        for (int i = 0; i < 900; i++) {
            var definition = new RootBeanDefinition();
            definition.setTargetType(ApplicationFixtures.Counter.class);
            definition.setFactoryBeanName("factoryOwner");
            definition.setFactoryMethodName("boundCounter");
            definition.setLazyInit(true);
            factory.registerBeanDefinition("bound" + i, definition);
        }
        var snapshot = SpringInventory.discover(factory, new MockEnvironment(), false);
        assertThat(snapshot.observations().incomplete()).isEmpty();
        assertThat(snapshot.mutableSingletonFields()).isEmpty();
        assertThat(factory.containsSingleton("factoryOwner")).isFalse();
        assertThat(factory.containsSingleton("bound0")).isFalse();
    }

    @org.springframework.boot.context.properties.ConfigurationProperties("audit.factory")
    public ApplicationFixtures.Counter boundCounter() {
        throw new AssertionError("Discovery must not invoke a factory method");
    }

    @Test
    void oversizedTypeDoesNotDiscardIndependentFindingsFromLaterBeans() {
        net.bytebuddy.dynamic.DynamicType.Builder<?> builder =
                new net.bytebuddy.ByteBuddy().subclass(Object.class).name("app.advisoraudit.OversizedInventoryType");
        for (int i = 0; i < 520; i++) {
            builder = builder.defineMethod("work" + i, void.class, java.lang.reflect.Modifier.PUBLIC)
                    .intercept(net.bytebuddy.implementation.StubMethod.INSTANCE);
        }
        var factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition(
                "oversized",
                new RootBeanDefinition(
                        builder.make().load(getClass().getClassLoader()).getLoaded()));
        factory.registerBeanDefinition("counter", new RootBeanDefinition(ApplicationFixtures.Counter.class));
        var snapshot = SpringInventory.discover(factory, new MockEnvironment(), false);
        assertThat(snapshot.observations().incomplete())
                .anyMatch(text -> text.contains("per-type member inspection limit"));
        assertThat(snapshot.mutableSingletonFields()).anyMatch(field -> field.endsWith("#count"));
        assertThat(factory.containsSingleton("counter")).isFalse();
    }

    @Test
    void genuinelyDistinctMetadataStillExhaustsTheMemberBudget() {
        var factory = new DefaultListableBeanFactory();
        for (int type = 0; type < 52; type++) {
            net.bytebuddy.dynamic.DynamicType.Builder<?> builder =
                    new net.bytebuddy.ByteBuddy().subclass(Object.class).name("app.advisoraudit.LargeInventory" + type);
            for (int method = 0; method < 400; method++) {
                builder = builder.defineMethod("work" + method, void.class, java.lang.reflect.Modifier.PUBLIC)
                        .intercept(net.bytebuddy.implementation.StubMethod.INSTANCE);
            }
            factory.registerBeanDefinition(
                    "distinct" + type,
                    new RootBeanDefinition(
                            builder.make().load(getClass().getClassLoader()).getLoaded()));
        }
        var report = new SpringScanner(factory, new MockEnvironment(), false, Clock.systemUTC()).scan();
        assertThat(report.evidence().coverageComplete()).isFalse();
        assertThat(report.inspected()).anyMatch(text -> text.contains("member inspection limit"));
        assertThat(report.evidence().limitations()).isNotEmpty();
    }

    @Test
    void lazyExecutorIsUnknownRatherThanAnUnreviewedPool() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                .withBean(
                        "lazy",
                        org.springframework.core.task.SimpleAsyncTaskExecutor.class,
                        org.springframework.core.task.SimpleAsyncTaskExecutor::new,
                        definition -> definition.setLazyInit(true))
                .run(context -> {
                    assertThat(context.getBeanFactory().containsSingleton("lazy"))
                            .isFalse();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new AsyncWithoutCustomExecutorRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(context.getBeanFactory().containsSingleton("lazy"))
                            .isFalse();
                });
    }

    @Test
    void protectedAsyncQualifierAndCustomProcessorDoNotInventFrameworkFallback() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                .withBean(ApplicationFixtures.ProtectedQualifiedAsync.class)
                .run(context -> assertThat(new AsyncWithoutCustomExecutorRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("SKIPPED"));
        AtomicInteger calls = new AtomicInteger();
        new ApplicationContextRunner()
                .withBean(
                        "org.springframework.context.annotation.internalAsyncAnnotationProcessor",
                        org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor.class,
                        () -> {
                            var processor =
                                    new org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor();
                            processor.setExecutor(command -> calls.incrementAndGet());
                            return processor;
                        })
                .run(context -> {
                    assertThat(new AsyncWithoutCustomExecutorRule()
                                    .evaluate(SpringInventory.discover(
                                            context.getBeanFactory(), context.getEnvironment(), false))
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(calls).hasValue(0);
                });
    }

    @Test
    void initializedDefaultQueueUsesEffectiveCapacityIncludingExplicitMaxInt() {
        for (int capacity : new int[] {17, Integer.MAX_VALUE}) {
            tasks.withPropertyValues("spring.task.execution.pool.queue-capacity=" + capacity)
                    .run(context -> {
                        // The application initializes its executor before the scan; scanning must not do so.
                        context.getBean("applicationTaskExecutor");
                        SpringContext snapshot =
                                SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                        assertThat(snapshot.observations().get(ASYNC_QUEUE_CAPACITY, Integer.class))
                                .isEqualTo(capacity);
                        assertThat(new UnboundedAsyncQueueRule()
                                        .evaluate(snapshot)
                                        .status())
                                .isEqualTo(capacity == Integer.MAX_VALUE ? "VIOLATION" : "PASS");
                    });
        }
    }

    @Test
    void lazyBootApplicationTaskExecutorReadsBuilderWithoutInstantiatingBean() {
        for (int capacity : new int[] {25, Integer.MAX_VALUE}) {
            tasks.withPropertyValues(
                            "spring.task.execution.pool.queue-capacity=" + capacity,
                            "spring.task.execution.pool.core-size=4",
                            "spring.task.execution.pool.max-size=16")
                    .run(context -> {
                        SpringContext snapshot =
                                SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                        assertThat(snapshot.observations().get(ASYNC_QUEUE_CAPACITY, Integer.class))
                                .isEqualTo(capacity);
                        var result = new UnboundedAsyncQueueRule().evaluate(snapshot);
                        assertThat(result.status()).isEqualTo(capacity == Integer.MAX_VALUE ? "VIOLATION" : "PASS");
                        if (capacity == Integer.MAX_VALUE) {
                            assertThat(result.sampleViolations())
                                    .singleElement()
                                    .asString()
                                    .contains("maxPoolSize (16) exceeds corePoolSize");
                        }
                    });
        }
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        for (String config : java.util.List.of(
                "org.springframework.scheduling.annotation.ProxyAsyncConfiguration",
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$AsyncConfigurerConfiguration",
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$ThreadPoolTaskExecutorBuilderConfiguration",
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$TaskExecutorConfiguration")) {
            RootBeanDefinition configDef =
                    new RootBeanDefinition(org.springframework.util.ClassUtils.resolveClassName(config, null));
            configDef.setLazyInit(true);
            factory.registerBeanDefinition(config, configDef);
        }
        RootBeanDefinition processorDef = new RootBeanDefinition();
        processorDef.setFactoryBeanName("org.springframework.scheduling.annotation.ProxyAsyncConfiguration");
        processorDef.setFactoryMethodName("asyncAdvisor");
        processorDef.setTargetType(org.springframework.scheduling.annotation.AsyncAnnotationBeanPostProcessor.class);
        processorDef.setLazyInit(true);
        factory.registerBeanDefinition(
                "org.springframework.scheduling.config.internalAsyncAnnotationProcessor", processorDef);
        RootBeanDefinition asyncConfigurerDef = new RootBeanDefinition();
        asyncConfigurerDef.setFactoryBeanName(
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$AsyncConfigurerConfiguration");
        asyncConfigurerDef.setFactoryMethodName("applicationTaskExecutorAsyncConfigurer");
        asyncConfigurerDef.setTargetType(AsyncConfigurer.class);
        asyncConfigurerDef.setLazyInit(true);
        factory.registerBeanDefinition("applicationTaskExecutorAsyncConfigurer", asyncConfigurerDef);
        RootBeanDefinition builderDef = new RootBeanDefinition();
        builderDef.setFactoryBeanName(
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$ThreadPoolTaskExecutorBuilderConfiguration");
        builderDef.setFactoryMethodName("threadPoolTaskExecutorBuilder");
        builderDef.setTargetType(org.springframework.boot.task.ThreadPoolTaskExecutorBuilder.class);
        factory.registerBeanDefinition("threadPoolTaskExecutorBuilder", builderDef);
        factory.registerSingleton(
                "threadPoolTaskExecutorBuilder",
                new org.springframework.boot.task.ThreadPoolTaskExecutorBuilder()
                        .queueCapacity(Integer.MAX_VALUE)
                        .corePoolSize(4)
                        .maxPoolSize(16));
        RootBeanDefinition executorDef = new RootBeanDefinition();
        executorDef.setFactoryBeanName(
                "org.springframework.boot.autoconfigure.task.TaskExecutorConfigurations$TaskExecutorConfiguration");
        executorDef.setFactoryMethodName("applicationTaskExecutor");
        executorDef.setTargetType(ThreadPoolTaskExecutor.class);
        executorDef.setLazyInit(true);
        factory.registerBeanDefinition("applicationTaskExecutor", executorDef);
        assertThat(factory.containsSingleton("applicationTaskExecutor")).isFalse();
        SpringContext snapshot = SpringInventory.discover(factory, new MockEnvironment(), false);
        assertThat(factory.containsSingleton("applicationTaskExecutor")).isFalse();
        assertThat(snapshot.observations().get(ASYNC_QUEUE_CAPACITY, Integer.class))
                .isEqualTo(Integer.MAX_VALUE);
        var result = new UnboundedAsyncQueueRule().evaluate(snapshot);
        assertThat(result.status()).isEqualTo("VIOLATION");
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("maxPoolSize (16) exceeds corePoolSize");
    }

    @Test
    void virtualThreadSimpleAsyncTaskExecutorAndMixedQualifiersPreserveCoverage() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                .withBean(
                        "applicationTaskExecutor",
                        org.springframework.core.task.SimpleAsyncTaskExecutor.class,
                        org.springframework.core.task.SimpleAsyncTaskExecutor::new)
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().yes(ASYNC_NON_POOL)).isTrue();
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(SpringScanner.evidence(snapshot).coverageComplete())
                            .isTrue();
                });
        tasks.withBean(ApplicationFixtures.MixedAsync.class).run(context -> {
            SpringContext snapshot =
                    SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                    .isEqualTo(AsyncSelection.SELECTED);
            assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                    .isEqualTo("VIOLATION");
        });
        tasks.withBean(ApplicationFixtures.QualifiedAsync.class).run(context -> {
            SpringContext snapshot =
                    SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().yes(ASYNC_QUALIFIED_ONLY)).isTrue();
            assertThat(new AmbiguousTaskExecutorRule().evaluate(snapshot).status())
                    .isEqualTo("SKIPPED");
            assertThat(new AsyncWithoutCustomExecutorRule().evaluate(snapshot).status())
                    .isEqualTo("SKIPPED");
            assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                    .isEqualTo("SKIPPED");
            assertThat(SpringScanner.evidence(snapshot).coverageComplete()).isTrue();
        });
        tasks.withBean(ApplicationFixtures.DefaultNamedQualifiedAsync.class).run(context -> {
            SpringContext snapshot =
                    SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.observations().yes(ASYNC_QUALIFIED_ONLY)).isFalse();
            assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                    .isEqualTo(AsyncSelection.SELECTED);
            assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                    .isEqualTo("VIOLATION");
        });
        tasks.withBean(
                        "jdkProxiedAsync",
                        ApplicationFixtures.AsyncService.class,
                        ApplicationFixtures.JdkProxiedQualifiedAsyncService::new)
                .run(context -> {
                    assertThat(java.lang.reflect.Proxy.isProxyClass(
                                    context.getBean("jdkProxiedAsync").getClass()))
                            .isTrue();
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().yes(ASYNC_QUALIFIED_ONLY))
                            .isTrue();
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(SpringScanner.evidence(snapshot).coverageComplete())
                            .isTrue();
                });
    }

    @Test
    void sharedJdkProxyClassDoesNotHideDifferentTargetQualifiers() {
        tasks.withBean(
                        "qualifiedAsync",
                        ApplicationFixtures.AsyncService.class,
                        ApplicationFixtures.JdkProxiedQualifiedAsyncService::new)
                .withBean(
                        "defaultAsync",
                        ApplicationFixtures.AsyncService.class,
                        ApplicationFixtures.JdkProxiedDefaultAsyncService::new)
                .run(context -> {
                    Class<?> proxyType = context.getBean("qualifiedAsync").getClass();
                    assertThat(java.lang.reflect.Proxy.isProxyClass(proxyType)).isTrue();
                    assertThat(context.getBean("defaultAsync").getClass()).isEqualTo(proxyType);
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().incomplete()).isEmpty();
                    assertThat(snapshot.observations().yes(ASYNC_QUALIFIED_ONLY))
                            .isFalse();
                    assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                            .isEqualTo(AsyncSelection.SELECTED);
                });
    }

    @Test
    void stompChannelExecutorsAreFrameworkOwnedAndApplicationPoolsAreNamed() {
        var web = new WebApplicationContextRunner()
                .withPropertyValues("spring.threads.virtual.enabled=true")
                .withUserConfiguration(ApplicationFixtures.StompConfiguration.class);
        web.run(context -> {
            SpringContext snapshot =
                    SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
            assertThat(snapshot.pooledTaskExecutors())
                    .extracting(PooledExecutorRef::name)
                    .contains("clientInboundChannelExecutor", "clientOutboundChannelExecutor", "brokerChannelExecutor");
            assertThat(snapshot.pooledTaskExecutors()).allSatisfy(pool -> {
                assertThat(pool.frameworkOwned()).isTrue();
                assertThat(pool.declaringClass())
                        .isEqualTo("org.springframework.messaging.simp.config.AbstractMessageBrokerConfiguration");
            });
            assertThat(new VirtualThreadsOverriddenByPoolRule()
                            .evaluate(snapshot)
                            .status())
                    .isEqualTo("PASS");
        });
        web.withUserConfiguration(ApplicationFixtures.ReportPoolConfiguration.class)
                .run(context -> {
                    var result = new VirtualThreadsOverriddenByPoolRule()
                            .evaluate(SpringInventory.discover(
                                    context.getBeanFactory(), context.getEnvironment(), false));
                    // Discovery only reports virtual-thread support on Java 21+, and CI also runs Java 17.
                    if (Runtime.version().feature() < 21) {
                        assertThat(result.status()).isEqualTo("PASS");
                        return;
                    }
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.sampleViolations())
                            .singleElement()
                            .asString()
                            .startsWith("ThreadPoolTaskExecutor bean 'reportPool' declared by "
                                    + ApplicationFixtures.ReportPoolConfiguration.class.getName());
                });
        new WebApplicationContextRunner()
                .withPropertyValues("spring.threads.virtual.enabled=true")
                .withUserConfiguration(ApplicationFixtures.OverridingBrokerConfiguration.class)
                .run(context -> {
                    var pools = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false)
                            .pooledTaskExecutors();
                    assertThat(pools)
                            .filteredOn(pool -> !pool.frameworkOwned())
                            .singleElement()
                            .satisfies(pool -> {
                                assertThat(pool.name()).isEqualTo("clientInboundChannelExecutor");
                                assertThat(pool.declaringClass())
                                        .isEqualTo(ApplicationFixtures.OverridingBrokerConfiguration.class.getName());
                            });
                    assertThat(pools)
                            .filteredOn(PooledExecutorRef::frameworkOwned)
                            .extracting(PooledExecutorRef::name)
                            .contains("clientOutboundChannelExecutor", "brokerChannelExecutor");
                });
    }

    @Test
    void sameNamedApplicationOverloadDoesNotClaimInheritedFrameworkFactoryMethod() {
        // Incompatible overload is ignored; a compatible one leaves the declaration unresolved and still reported.
        for (var owner : java.util.List.of(
                ApplicationFixtures.UnrelatedOverloadBrokerConfiguration.class,
                ApplicationFixtures.OverloadingBrokerConfiguration.class)) {
            DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
            factory.registerBeanDefinition("broker", new RootBeanDefinition(owner));
            RootBeanDefinition pool = new RootBeanDefinition();
            pool.setFactoryBeanName("broker");
            pool.setFactoryMethodName("clientOutboundChannelExecutor");
            pool.setTargetType(ThreadPoolTaskExecutor.class);
            pool.setLazyInit(true);
            factory.registerBeanDefinition("clientOutboundChannelExecutor", pool);
            var pools = SpringInventory.discover(
                            factory,
                            new MockEnvironment().withProperty("spring.threads.virtual.enabled", "true"),
                            false)
                    .pooledTaskExecutors();
            assertThat(factory.getSingletonNames()).isEmpty();
            boolean unrelated = owner == ApplicationFixtures.UnrelatedOverloadBrokerConfiguration.class;
            assertThat(pools).singleElement().satisfies(ref -> {
                assertThat(ref.declaringClass())
                        .isEqualTo(
                                unrelated
                                        ? "org.springframework.messaging.simp.config.AbstractMessageBrokerConfiguration"
                                        : null);
                assertThat(ref.frameworkOwned()).isEqualTo(unrelated);
            });
        }
    }

    @Test
    void beanMethodMetadataResolvesOverloadsAndCovariantOverridesWinOverFrameworkMethods() throws Exception {
        var metadata = new org.springframework.core.type.classreading.SimpleMetadataReaderFactory()
                        .getMetadataReader(
                                "org.springframework.messaging.simp.config.AbstractMessageBrokerConfiguration")
                        .getAnnotationMetadata()
                        .getAnnotatedMethods(org.springframework.context.annotation.Bean.class.getName())
                        .stream()
                        .filter(method -> method.getMethodName().equals("clientOutboundChannelExecutor"))
                        .findFirst()
                        .orElseThrow();
        for (var owner : java.util.List.of(
                ApplicationFixtures.OverloadingBrokerConfiguration.class,
                ApplicationFixtures.CovariantBrokerConfiguration.class)) {
            DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
            factory.registerBeanDefinition("broker", new RootBeanDefinition(owner));
            var pool = new ConfigurationBeanMethodDefinition(metadata);
            pool.setFactoryBeanName("broker");
            pool.setFactoryMethodName("clientOutboundChannelExecutor");
            pool.setTargetType(ThreadPoolTaskExecutor.class);
            pool.setLazyInit(true);
            factory.registerBeanDefinition("clientOutboundChannelExecutor", pool);
            var pools = SpringInventory.discover(factory, new MockEnvironment(), false)
                    .pooledTaskExecutors();
            assertThat(factory.getSingletonNames()).isEmpty();
            boolean covariant = owner == ApplicationFixtures.CovariantBrokerConfiguration.class;
            assertThat(pools).singleElement().satisfies(ref -> {
                assertThat(ref.declaringClass())
                        .isEqualTo(
                                covariant
                                        ? owner.getName()
                                        : "org.springframework.messaging.simp.config.AbstractMessageBrokerConfiguration");
                assertThat(ref.frameworkOwned()).isEqualTo(!covariant);
            });
        }
    }

    @Test
    void overrideOfComposedBeanMethodIsAttributedToTheOverridingClass() throws Exception {
        var metadata = new org.springframework.core.type.classreading.SimpleMetadataReaderFactory()
                        .getMetadataReader(ApplicationFixtures.ComposedBeanBase.class.getName())
                        .getAnnotationMetadata()
                        .getAnnotatedMethods(org.springframework.context.annotation.Bean.class.getName())
                        .stream()
                        .filter(method -> method.getMethodName().equals("pool"))
                        .findFirst()
                        .orElseThrow();
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("owner", new RootBeanDefinition(ApplicationFixtures.ComposedBeanOverride.class));
        var pool = new ConfigurationBeanMethodDefinition(metadata);
        pool.setFactoryBeanName("owner");
        pool.setFactoryMethodName("pool");
        pool.setTargetType(ThreadPoolTaskExecutor.class);
        pool.setLazyInit(true);
        factory.registerBeanDefinition("pool", pool);
        assertThat(SpringInventory.discover(factory, new MockEnvironment(), false)
                        .pooledTaskExecutors())
                .singleElement()
                .extracting(PooledExecutorRef::declaringClass)
                .isEqualTo(ApplicationFixtures.ComposedBeanOverride.class.getName());
        assertThat(factory.getSingletonNames()).isEmpty();
    }

    /** Mirrors Framework's package-private ConfigurationClassBeanDefinition before its method is resolved. */
    static final class ConfigurationBeanMethodDefinition extends RootBeanDefinition
            implements org.springframework.beans.factory.annotation.AnnotatedBeanDefinition {
        private final org.springframework.core.type.MethodMetadata method;

        ConfigurationBeanMethodDefinition(org.springframework.core.type.MethodMetadata method) {
            this.method = method;
        }

        private ConfigurationBeanMethodDefinition(ConfigurationBeanMethodDefinition original) {
            super(original);
            this.method = original.method;
        }

        @Override
        public org.springframework.core.type.AnnotationMetadata getMetadata() {
            return org.springframework.core.type.AnnotationMetadata.introspect(Object.class);
        }

        @Override
        public org.springframework.core.type.MethodMetadata getFactoryMethodMetadata() {
            return method;
        }

        @Override
        public ConfigurationBeanMethodDefinition cloneBeanDefinition() {
            return new ConfigurationBeanMethodDefinition(this);
        }
    }

    @Test
    void scannedConfigurationsStaticBeansAndComponentsAreAttributedWithoutDiscoveryCreatingBeans() {
        // Parse configuration without refreshing, so every pool is an unresolved, ASM-read definition.
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("scan", new RootBeanDefinition(ApplicationFixtures.ScanConfiguration.class));
        new org.springframework.context.annotation.ConfigurationClassPostProcessor()
                .postProcessBeanDefinitionRegistry(factory);
        for (String name : new String[] {"clientInboundChannelExecutor", "staticPool"})
            assertThat(((RootBeanDefinition) factory.getMergedBeanDefinition(name)).getResolvedFactoryMethod())
                    .isNull();
        var before = java.util.Set.of(factory.getSingletonNames());
        var pools =
                SpringInventory.discover(factory, new MockEnvironment(), false).pooledTaskExecutors();
        assertThat(factory.getSingletonNames()).containsExactlyInAnyOrderElementsOf(before);
        // Unresolved inherited STOMP executors are typed by their declared Executor return and are not pools here.
        assertThat(pools)
                .extracting(PooledExecutorRef::name)
                .containsExactlyInAnyOrder("clientInboundChannelExecutor", "staticPool", "scannedPool");
        var byName = pools.stream().collect(java.util.stream.Collectors.toMap(PooledExecutorRef::name, pool -> pool));
        String scanned = "app.advisoraudit.scanned.";
        assertThat(byName.get("clientInboundChannelExecutor").declaringClass())
                .isEqualTo(scanned + "ScannedBrokerConfiguration");
        assertThat(byName.get("clientInboundChannelExecutor").frameworkOwned()).isFalse();
        assertThat(byName.get("staticPool").declaringClass()).isEqualTo(scanned + "ScannedPoolConfiguration");
        assertThat(byName.get("staticPool").frameworkOwned()).isFalse();
        assertThat(byName.get("scannedPool")).satisfies(pool -> {
            assertThat(pool.declaringClass()).isNull();
            assertThat(pool.beanClass()).isEqualTo(scanned + "ScannedPool");
            assertThat(pool.frameworkOwned()).isFalse();
        });
    }

    @Test
    void customBoundedExecutorWithoutEnvironmentSettingsIsNotFlagged() {
        tasks.withBean("custom", ThreadPoolTaskExecutor.class, () -> {
                    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
                    executor.setQueueCapacity(5);
                    return executor;
                })
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("PASS");
                });
    }

    @Test
    void customAsyncConfigurerAndExplicitQualifierNeverGetInvokedToResolveSelection() {
        AtomicInteger calls = new AtomicInteger();
        tasks.withBean("customConfigurer", AsyncConfigurer.class, () -> new AsyncConfigurer() {
                    @Override
                    public Executor getAsyncExecutor() {
                        calls.incrementAndGet();
                        throw new IllegalStateException("credential");
                    }
                })
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(calls).hasValue(0);
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("SKIPPED");
                    assertThat(new AsyncWithoutCustomExecutorRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("SKIPPED");
                });
        tasks.withBean("exceptionOnly", AsyncConfigurer.class, () -> new AsyncConfigurer() {})
                .run(context -> assertThat(new AsyncWithoutCustomExecutorRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("SKIPPED"));
        tasks.withBean(ApplicationFixtures.QualifiedAsync.class)
                .run(context -> assertThat(
                                SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false)
                                        .observations()
                                        .known(ASYNC_SELECTION))
                        .isFalse());
    }

    @Test
    void bootForceModeUsesApplicationExecutorDespiteUnrelatedExecutor() {
        tasks.withPropertyValues("spring.task.execution.mode=force")
                .withBean("other", Executor.class, () -> command -> {})
                .run(context -> {
                    context.getBean("applicationTaskExecutor");
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(ASYNC_SELECTION, AsyncSelection.class))
                            .isEqualTo(AsyncSelection.SELECTED);
                    assertThat(new UnboundedAsyncQueueRule().evaluate(snapshot).status())
                            .isEqualTo("VIOLATION");
                });
    }

    @Test
    void frameworkByTypeSelectionPrecedesDefaultCandidateFiltering() {
        for (String selection : new String[] {"primary", "non-fallback", "default"}) {
            new ApplicationContextRunner()
                    .withUserConfiguration(ApplicationFixtures.AsyncConfiguration.class)
                    .withBean(
                            "bounded",
                            ThreadPoolTaskExecutor.class,
                            () -> {
                                var executor = new ThreadPoolTaskExecutor();
                                executor.setQueueCapacity(5);
                                return executor;
                            },
                            definition -> {
                                definition.setPrimary(selection.equals("primary"));
                                ((org.springframework.beans.factory.support.AbstractBeanDefinition) definition)
                                        .setDefaultCandidate(false);
                            })
                    .withBean(
                            "ordinary",
                            ThreadPoolTaskExecutor.class,
                            ThreadPoolTaskExecutor::new,
                            definition -> definition.setFallback(selection.equals("non-fallback")))
                    .run(context -> {
                        boolean bounded = !selection.equals("default");
                        // This is the actual Framework lookup used by default @Async, not an
                        // injection-point assertion or the advisor's model used as its own oracle.
                        assertThat(context.getBeanFactory().getBean(org.springframework.core.task.TaskExecutor.class))
                                .isSameAs(context.getBean(bounded ? "bounded" : "ordinary"));
                        var snapshot =
                                SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                        assertThat(snapshot.observations().get(ASYNC_QUEUE_CAPACITY, Integer.class))
                                .isEqualTo(bounded ? 5 : Integer.MAX_VALUE);
                        assertThat(new UnboundedAsyncQueueRule()
                                        .evaluate(snapshot)
                                        .status())
                                .isEqualTo(bounded ? "PASS" : "VIOLATION");
                    });
        }
    }

    @Test
    void schedulerByTypePrimaryWinsEvenWhenNotADefaultCandidate() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.SchedulingConfiguration.class)
                .withBean(
                        "primaryScheduler",
                        org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class,
                        () -> {
                            var scheduler = new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();
                            scheduler.setPoolSize(2);
                            return scheduler;
                        },
                        definition -> {
                            definition.setPrimary(true);
                            ((org.springframework.beans.factory.support.AbstractBeanDefinition) definition)
                                    .setDefaultCandidate(false);
                        })
                .run(context -> {
                    assertThat(context.getBeanFactory().getBean(org.springframework.scheduling.TaskScheduler.class))
                            .isSameAs(context.getBean("primaryScheduler"));
                    var snapshot = SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(SCHEDULED_TASK_COUNT, Integer.class))
                            .isEqualTo(2);
                    assertThat(snapshot.observations().get(SCHEDULER_POOL_SIZE, Integer.class))
                            .isEqualTo(2);
                    assertThat(new SchedulerPoolTooSmallRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                });
    }

    @Test
    void actualRegisteredTasksAndSchedulerSizeAreRequired() {
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.SchedulingConfiguration.class)
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().incomplete()).isEmpty();
                    assertThat(snapshot.observations().get(SCHEDULED_TASK_COUNT, Integer.class))
                            .isEqualTo(2);
                    assertThat(snapshot.observations().get(SCHEDULER_POOL_SIZE, Integer.class))
                            .isEqualTo(1);
                    assertThat(new SchedulerPoolTooSmallRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        new ApplicationContextRunner()
                .withUserConfiguration(ApplicationFixtures.SchedulingConfiguration.class)
                .withBean("custom", SchedulingConfigurer.class, () -> registrar -> {})
                .run(context -> assertThat(new SchedulerPoolTooSmallRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), false))
                                .status())
                        .isEqualTo("SKIPPED"));
    }

    @Test
    void bootCodecMetadataUsesCurrentNamespaceAndExistingBoundStateOnWebFlux() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        CodecsAutoConfiguration.class,
                        org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration.class))
                .withPropertyValues("spring.http.codecs.max-in-memory-size=-1")
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(snapshot.observations().yes(BOOT_CODEC_CONFIGURATION))
                            .isTrue();
                    assertThat(new UnlimitedCodecAggregationRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        CodecsAutoConfiguration.class,
                        org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration.class))
                .withPropertyValues("spring.codec.max-in-memory-size=-1")
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(new UnlimitedCodecAggregationRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("PASS");
                    assertThat(new RemovedOrRenamedPropertyRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CodecsAutoConfiguration.class))
                .withPropertyValues("spring.http.codecs.max-in-memory-size=-1")
                .withBean("custom", CodecCustomizer.class, () -> codecs -> {
                    throw new AssertionError("must not invoke");
                })
                .run(context -> assertThat(new UnlimitedCodecAggregationRule()
                                .evaluate(SpringInventory.discover(
                                        context.getBeanFactory(), context.getEnvironment(), true))
                                .status())
                        .isEqualTo("SKIPPED"));
        AtomicInteger customizations = new AtomicInteger();
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        CodecsAutoConfiguration.class,
                        org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration.class))
                .withPropertyValues("spring.http.codecs.max-in-memory-size=-1")
                .withBean("custom", CodecCustomizer.class, () -> codecs -> {
                    customizations.incrementAndGet();
                    codecs.defaultCodecs().maxInMemorySize(2048);
                })
                .run(context -> {
                    int before = customizations.get();
                    assertThat(new UnlimitedCodecAggregationRule()
                                    .evaluate(SpringInventory.discover(
                                            context.getBeanFactory(), context.getEnvironment(), true))
                                    .status())
                            .isEqualTo("SKIPPED");
                    assertThat(customizations).hasValue(before);
                });
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        CodecsAutoConfiguration.class,
                        org.springframework.boot.webflux.autoconfigure.WebFluxAutoConfiguration.class))
                .withPropertyValues("spring.http.codecs.max-in-memory-size=-1")
                .withBean(
                        io.github.jdubois.bootui.autoconfigure.reactive.BootUiJsonWebFluxConfigurer.class,
                        () -> new io.github.jdubois.bootui.autoconfigure.reactive.BootUiJsonWebFluxConfigurer(
                                new io.github.jdubois.bootui.autoconfigure.BootUiProperties()))
                .withBean(
                        io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiStaticResourceConfigurer.class,
                        () ->
                                new io.github.jdubois.bootui.autoconfigure.reactive
                                        .ReactiveBootUiStaticResourceConfigurer(
                                        new MockEnvironment(),
                                        new io.github.jdubois.bootui.autoconfigure.BootUiProperties()))
                .run(context -> {
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), true);
                    assertThat(snapshot.observations().yes(BOOT_CODEC_CONFIGURATION))
                            .isTrue();
                    assertThat(new UnlimitedCodecAggregationRule()
                                    .evaluate(snapshot)
                                    .status())
                            .isEqualTo("VIOLATION");
                });
    }

    @Test
    void safeExistingHikariMetadataWinsWithoutOpeningConnectionsOrLeakingUrl() {
        new ApplicationContextRunner()
                .withBean("dataSource", HikariDataSource.class, () -> {
                    HikariDataSource dataSource = new HikariDataSource();
                    dataSource.setJdbcUrl("jdbc:h2:mem:orders;PASSWORD=do-not-display");
                    return dataSource;
                })
                .withPropertyValues("spring.datasource.url=jdbc:postgresql://db/different")
                .run(context -> {
                    context.getEnvironment().setDefaultProfiles("prod");
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(JDBC_KIND, String.class))
                            .isEqualTo("H2 memory");
                    assertThat(snapshot.observations().yes(HIKARI_DATASOURCE)).isTrue();
                    assertThat(context.getBean(HikariDataSource.class).getHikariPoolMXBean())
                            .isNull();
                    var result = new InMemoryDatasourceInProductionRule().evaluate(snapshot);
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.toString()).doesNotContain("do-not-display", "jdbc:h2:mem:");
                });
    }

    @Test
    void sqlTracedAndMultiDataSourceInMemoryHikariAreUnwrappedAndEvaluatedPerBean() {
        var recorder = new io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder(
                false, false, false, false, 100, 100, 256, 128, 5);
        new ApplicationContextRunner()
                .withBean("primaryDataSource", javax.sql.DataSource.class, () -> {
                    HikariDataSource ds = new HikariDataSource();
                    ds.setJdbcUrl("jdbc:postgresql://db/orders");
                    return io.github.jdubois.bootui.engine.sqltrace.SqlTracingProxies.wrap(ds, recorder);
                })
                .withBean("ephemeralDataSource", javax.sql.DataSource.class, () -> {
                    HikariDataSource ds = new HikariDataSource();
                    ds.setJdbcUrl("jdbc:h2:mem;DB_CLOSE_DELAY=-1");
                    return new org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy(
                            io.github.jdubois.bootui.engine.sqltrace.SqlTracingProxies.wrap(ds, recorder));
                })
                .run(context -> {
                    context.getEnvironment().setDefaultProfiles("prod");
                    SpringContext snapshot =
                            SpringInventory.discover(context.getBeanFactory(), context.getEnvironment(), false);
                    assertThat(snapshot.observations().get(JDBC_KIND, String.class))
                            .isEqualTo("H2 memory");
                    var result = new InMemoryDatasourceInProductionRule().evaluate(snapshot);
                    assertThat(result.status()).isEqualTo("VIOLATION");
                    assertThat(result.violationCount()).isEqualTo(1);
                    assertThat(result.sampleViolations().get(0)).contains("ephemeralDataSource");
                    assertThat(SpringScanner.evidence(snapshot).coverageComplete())
                            .isTrue();
                });
        AtomicInteger lazyTargetCreated = new AtomicInteger();
        DefaultListableBeanFactory lazyFactory = new DefaultListableBeanFactory();
        RootBeanDefinition lazyTargetDef =
                new RootBeanDefinition(org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy.class, () -> {
                    lazyTargetCreated.incrementAndGet();
                    HikariDataSource ds = new HikariDataSource();
                    ds.setJdbcUrl("jdbc:h2:mem:lazy");
                    return new org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy(ds);
                });
        lazyTargetDef.setLazyInit(true);
        lazyFactory.registerBeanDefinition("lazyDelegatingTarget", lazyTargetDef);
        org.springframework.aop.target.LazyInitTargetSource targetSource =
                new org.springframework.aop.target.LazyInitTargetSource();
        targetSource.setTargetBeanName("lazyDelegatingTarget");
        targetSource.setTargetClass(org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy.class);
        targetSource.setBeanFactory(lazyFactory);
        org.springframework.aop.framework.ProxyFactory proxyFactory =
                new org.springframework.aop.framework.ProxyFactory();
        proxyFactory.setProxyTargetClass(true);
        proxyFactory.setTargetSource(targetSource);
        lazyFactory.registerSingleton("cglibLazyDelegatingDataSource", proxyFactory.getProxy());
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setDefaultProfiles("prod");
        assertThat(lazyTargetCreated).hasValue(0);
        assertThat(lazyFactory.containsSingleton("lazyDelegatingTarget")).isFalse();
        SpringContext snapshot = SpringInventory.discover(lazyFactory, prodEnv, false);
        assertThat(lazyTargetCreated).hasValue(0);
        assertThat(lazyFactory.containsSingleton("lazyDelegatingTarget")).isFalse();
        assertThat(new InMemoryDatasourceInProductionRule().evaluate(snapshot).status())
                .isEqualTo("SKIPPED");
    }

    @Test
    void inventoryAndPropertyEnumerationHaveActualWorkLimitsAndSanitizedReporting() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        for (int i = 0; i < SpringInventory.MAX_BEANS + 1; i++)
            factory.registerBeanDefinition("bean" + i, new RootBeanDefinition(Object.class));
        var report = new SpringScanner(factory, new MockEnvironment(), false, Clock.systemUTC()).scan();
        assertThat(report.inspected()).anyMatch(text -> text.contains("incomplete"));
        Map<String, Object> large = new java.util.LinkedHashMap<>();
        for (int i = 0; i <= SpringProperties.MAX_NAMES; i++) large.put("key" + i, "credential");
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("oversized", large));
        report = new SpringScanner(new DefaultListableBeanFactory(), environment, false, Clock.systemUTC()).scan();
        assertThat(report.analysisErrors()).isNotEmpty();
        assertThat(report.toString()).doesNotContain("credential");
    }

    @Test
    void propertySourceExceptionsNeverReachReports() {
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new org.springframework.core.env.PropertySource<>("failing") {
            @Override
            public Object getProperty(String key) {
                throw new IllegalStateException("jdbc:secret password=private");
            }
        });
        var report = new SpringScanner(new DefaultListableBeanFactory(), environment, false, Clock.systemUTC()).scan();
        assertThat(report.analysisErrors()).isNotEmpty();
        assertThat(report.toString()).doesNotContain("jdbc:secret", "password=private");
    }

    static class Factory implements FactoryBean<Object> {
        static final AtomicInteger constructed = new AtomicInteger();
        static final AtomicInteger products = new AtomicInteger();

        Factory() {
            constructed.incrementAndGet();
        }

        @Override
        public Object getObject() {
            products.incrementAndGet();
            throw new AssertionError("must not create");
        }

        @Override
        public Class<?> getObjectType() {
            return Object.class;
        }
    }

    @RestController
    static class InternalHandler {
        @GetMapping("/internal")
        public Mono<String> handle() {
            return Mono.just("internal");
        }
    }
}
