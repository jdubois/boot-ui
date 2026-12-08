package io.github.jdubois.bootui.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.DevToolsActionResult;
import io.github.jdubois.bootui.core.dto.DevToolsPropertyDefaultDto;
import io.github.jdubois.bootui.core.dto.DevToolsStatus;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Behavioural tests for the Spring Boot 4 DevTools bridge: Restarter availability (including disabled and
 * URL-less Restarter states), passive classpath-watcher and settings inspection without triggering
 * FactoryBean callbacks, exposure-governed development property defaults, and scheduled restarts.
 */
class DefaultDevToolsBridgeTests {

    private static final String RESTARTER_SOURCE = """
            package org.springframework.boot.devtools.restart;

            import java.net.MalformedURLException;
            import java.net.URL;

            public class Restarter {
                private static final Restarter INSTANCE = new Restarter();
                public static volatile boolean failOnGetInstance;
                public static volatile boolean failOnRestart;
                public static volatile int restartCount;
                public static volatile URL[] configuredUrls = defaultUrls();

                private boolean enabled = true;

                private static URL[] defaultUrls() {
                    try {
                        return new URL[] {new URL("file:/app/classes/"), new URL("file:/app/resources/")};
                    } catch (MalformedURLException ex) {
                        throw new IllegalStateException(ex);
                    }
                }

                public static Restarter getInstance() {
                    if (failOnGetInstance) {
                        throw new IllegalStateException("Restarter has not been initialized");
                    }
                    return INSTANCE;
                }

                public void setEnabled(boolean enabled) {
                    this.enabled = enabled;
                }

                public URL[] getInitialUrls() {
                    return configuredUrls;
                }

                public void restart() {
                    if (failOnRestart) {
                        throw new IllegalStateException("restart blew up");
                    }
                    restartCount++;
                }
            }
            """;

    private static final String FILE_WATCHER_SOURCE = """
            package org.springframework.boot.devtools.classpath;

            public class ClassPathFileSystemWatcher {
            }
            """;

    private static final String DEVTOOLS_PROPERTIES_SOURCE = """
            package org.springframework.boot.devtools.autoconfigure;

            import java.time.Duration;

            public class DevToolsProperties {
                private final Restart restart = new Restart();

                public Restart getRestart() {
                    return restart;
                }

                public static class Restart {
                    private Duration pollInterval = Duration.ofMillis(1200);
                    private Duration quietPeriod = Duration.ofMillis(350);
                    private String triggerFile = ".reloadtrigger";
                    private boolean logConditionEvaluationDelta = false;

                    public Duration getPollInterval() {
                        return pollInterval;
                    }

                    public Duration getQuietPeriod() {
                        return quietPeriod;
                    }

                    public String getTriggerFile() {
                        return triggerFile;
                    }

                    public boolean isLogConditionEvaluationDelta() {
                        return logConditionEvaluationDelta;
                    }
                }
            }
            """;

    @TempDir
    static Path compiledClasses;

    private static ClassLoader devToolsClassLoader;

    private final List<DefaultDevToolsBridge> bridges = new ArrayList<>();
    private final List<GenericApplicationContext> contexts = new ArrayList<>();

    @BeforeAll
    static void compileDevToolsStubs() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assertions.assertThat(compiler)
                .as("a JDK (not a JRE) is required to compile the DevTools stubs")
                .isNotNull();
        Path sources = Files.createDirectories(compiledClasses.resolve("sources"));
        Path classes = Files.createDirectories(compiledClasses.resolve("classes"));
        List<String> files = new ArrayList<>();
        files.add(write(sources, "org/springframework/boot/devtools/restart/Restarter.java", RESTARTER_SOURCE));
        files.add(write(
                sources,
                "org/springframework/boot/devtools/classpath/ClassPathFileSystemWatcher.java",
                FILE_WATCHER_SOURCE));
        files.add(write(
                sources,
                "org/springframework/boot/devtools/autoconfigure/DevToolsProperties.java",
                DEVTOOLS_PROPERTIES_SOURCE));
        List<String> arguments = new ArrayList<>(List.of("-d", classes.toString()));
        arguments.addAll(files);
        int result = compiler.run(null, null, null, arguments.toArray(String[]::new));
        Assertions.assertThat(result).as("DevTools stub compilation").isZero();
        devToolsClassLoader = new URLClassLoader(
                new URL[] {classes.toUri().toURL()}, DefaultDevToolsBridgeTests.class.getClassLoader());
    }

    private static String write(Path root, String relativePath, String source) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        return file.toString();
    }

    @AfterEach
    void resetFixtures() throws Exception {
        for (DefaultDevToolsBridge bridge : bridges) {
            bridge.stop();
        }
        bridges.clear();
        for (GenericApplicationContext context : contexts) {
            context.close();
        }
        contexts.clear();
        setStatic("org.springframework.boot.devtools.restart.Restarter", "failOnGetInstance", false);
        setStatic("org.springframework.boot.devtools.restart.Restarter", "failOnRestart", false);
        setStatic("org.springframework.boot.devtools.restart.Restarter", "restartCount", 0);
        setStatic("org.springframework.boot.devtools.restart.Restarter", "configuredUrls", new URL[] {
            new URL("file:/app/classes/"), new URL("file:/app/resources/")
        });
        setRestarterEnabled(true);
    }

    private static void setStatic(String className, String field, Object value) throws Exception {
        Class<?> type = Class.forName(className, true, devToolsClassLoader);
        type.getField(field).set(null, value);
    }

    private static Object staticValue(String className, String field) throws Exception {
        Class<?> type = Class.forName(className, true, devToolsClassLoader);
        return type.getField(field).get(null);
    }

    private static void setRestarterEnabled(boolean enabled) throws Exception {
        Class<?> type = Class.forName("org.springframework.boot.devtools.restart.Restarter", true, devToolsClassLoader);
        Object instance = type.getMethod("getInstance").invoke(null);
        type.getMethod("setEnabled", boolean.class).invoke(instance, enabled);
    }

    private static void awaitUpTo(long millis, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        Assertions.assertThat(condition.getAsBoolean())
                .as("condition was not met within %d ms", millis)
                .isTrue();
    }

    private GenericApplicationContext newContext(ClassLoader loader, MockEnvironment environment) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.setClassLoader(loader);
        if (environment != null) {
            context.setEnvironment(environment);
        }
        context.refresh();
        contexts.add(context);
        return context;
    }

    private DefaultDevToolsBridge register(DefaultDevToolsBridge bridge) {
        bridges.add(bridge);
        return bridge;
    }

    private static ExposurePolicy exposure(ValueExposure valueExposure, boolean maskSecrets) {
        return new ExposurePolicy() {
            @Override
            public ValueExposure valueExposure() {
                return valueExposure;
            }

            @Override
            public boolean maskSecrets() {
                return maskSecrets;
            }
        };
    }

    // --- unavailable (no DevTools on the classpath) ---------------------------------------------------

    @Test
    void statusExplainsThatDevToolsIsAbsentInsteadOfFailing() {
        GenericApplicationContext context = newContext(new URLClassLoader(new URL[0], null), new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        DevToolsStatus status = bridge.status();

        assertThat(status.devToolsPresent()).isFalse();
        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).isEqualTo("spring-boot-devtools is not on the classpath.");
        assertThat(status.restartPending()).isFalse();
        assertThat(status.automaticRestartEnabled()).isFalse();
        assertThat(status.automaticRestartReason()).isEqualTo("spring-boot-devtools is not on the classpath.");
        assertThat(status.watchedClasspathEntries()).isZero();
        assertThat(status.pollIntervalMillis()).isNull();
        assertThat(status.quietPeriodMillis()).isNull();
        assertThat(status.propertyDefaultsActive()).isFalse();
        assertThat(status.propertyDefaultsReason()).isEqualTo("spring-boot-devtools is not on the classpath.");
        assertThat(status.propertyDefaults()).isEmpty();

        DevToolsActionResult restart = bridge.scheduleRestart();
        assertThat(restart.action()).isEqualTo("restart");
        assertThat(restart.status()).isEqualTo("unavailable");
        assertThat(restart.message()).isEqualTo("spring-boot-devtools is not on the classpath.");
    }

    @Test
    void anUninitializedRestarterDegradesToAnUnavailableStatusInsteadOfFailingTheRead() throws Exception {
        setStatic("org.springframework.boot.devtools.restart.Restarter", "failOnGetInstance", true);
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        DevToolsStatus status = bridge.status();
        assertThat(status.devToolsPresent()).isTrue();
        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).isEqualTo("Restarter has not been initialized");

        DevToolsActionResult restart = bridge.scheduleRestart();
        assertThat(restart.status()).isEqualTo("unavailable");
        assertThat(restart.message()).isEqualTo("Restarter has not been initialized");
        assertThat(staticValue("org.springframework.boot.devtools.restart.Restarter", "restartCount"))
                .isEqualTo(0);
    }

    @Test
    void disabledRestarterInstanceReportsUnavailableInsteadOfFalselyClaimingReady() throws Exception {
        setRestarterEnabled(false);
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        DevToolsStatus status = bridge.status();

        assertThat(status.devToolsPresent()).isTrue();
        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).isEqualTo("Spring Boot DevTools restart is disabled.");
        assertThat(bridge.scheduleRestart().status()).isEqualTo("unavailable");
    }

    @Test
    void restarterWithoutChangeableUrlsReportsUnavailableInsteadOfFalselyClaimingReady() throws Exception {
        setStatic("org.springframework.boot.devtools.restart.Restarter", "configuredUrls", null);
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        DevToolsStatus status = bridge.status();

        assertThat(status.devToolsPresent()).isTrue();
        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).contains("no changeable classpath URLs");
        assertThat(status.watchedClasspathEntries()).isZero();
        assertThat(bridge.scheduleRestart().status()).isEqualTo("unavailable");
    }

    @Test
    void aRestarterWithoutAGetInstanceMethodIsReportedAsUnavailable() throws Exception {
        Path classes = Files.createDirectories(compiledClasses.resolve("broken-classes"));
        Path sources = Files.createDirectories(compiledClasses.resolve("broken-sources"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        String source = """
                package org.springframework.boot.devtools.restart;

                public class Restarter {
                }
                """;
        int result = compiler.run(
                null,
                null,
                null,
                "-d",
                classes.toString(),
                write(sources, "org/springframework/boot/devtools/restart/Restarter.java", source));
        Assertions.assertThat(result).as("broken Restarter stub compilation").isZero();
        ClassLoader brokenLoader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, null);
        GenericApplicationContext context = newContext(brokenLoader, new MockEnvironment());

        DevToolsStatus status = register(new DefaultDevToolsBridge(context)).status();

        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).isEqualTo("Spring Boot DevTools Restarter is not available.");
    }

    @Test
    void aRestarterWithoutAnEnabledFieldFailsClosedInsteadOfAssumingEnabled() throws Exception {
        Path classes = Files.createDirectories(compiledClasses.resolve("no-enabled-classes"));
        Path sources = Files.createDirectories(compiledClasses.resolve("no-enabled-sources"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        String source = """
                package org.springframework.boot.devtools.restart;

                import java.net.MalformedURLException;
                import java.net.URL;

                public class Restarter {
                    public static Restarter getInstance() {
                        return new Restarter();
                    }

                    public URL[] getInitialUrls() {
                        try {
                            return new URL[] {new URL("file:/app/classes/")};
                        } catch (MalformedURLException ex) {
                            throw new IllegalStateException(ex);
                        }
                    }
                }
                """;
        int result = compiler.run(
                null,
                null,
                null,
                "-d",
                classes.toString(),
                write(sources, "org/springframework/boot/devtools/restart/Restarter.java", source));
        Assertions.assertThat(result)
                .as("Restarter without enabled field compilation")
                .isZero();
        ClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, null);
        GenericApplicationContext context = newContext(loader, new MockEnvironment());

        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));
        DevToolsStatus status = bridge.status();

        assertThat(status.restartAvailable()).isFalse();
        assertThat(status.restartUnavailableReason()).isEqualTo("Spring Boot DevTools restart is disabled.");
        assertThat(bridge.scheduleRestart().status()).isEqualTo("unavailable");
    }

    @Test
    void readsHeldWatcherAndPropertiesWithoutInvokingFactoryBeanTypeCallbacks() throws Exception {
        AtomicInteger factoryTypeCalls = new AtomicInteger();
        GenericApplicationContext context = new GenericApplicationContext();
        context.setClassLoader(devToolsClassLoader);
        context.setEnvironment(new MockEnvironment());
        Object watcher = Class.forName(
                        "org.springframework.boot.devtools.classpath.ClassPathFileSystemWatcher",
                        true,
                        devToolsClassLoader)
                .getDeclaredConstructor()
                .newInstance();
        Object props = Class.forName(
                        "org.springframework.boot.devtools.autoconfigure.DevToolsProperties", true, devToolsClassLoader)
                .getDeclaredConstructor()
                .newInstance();
        context.getBeanFactory().registerSingleton("classPathFileSystemWatcher", watcher);
        context.getBeanFactory().registerSingleton("devToolsProperties", props);
        context.getBeanFactory().registerSingleton("probeFactoryBean", new FactoryBean<Object>() {
            @Override
            public Object getObject() {
                return "value";
            }

            @Override
            public Class<?> getObjectType() {
                factoryTypeCalls.incrementAndGet();
                return String.class;
            }
        });
        context.refresh();
        contexts.add(context);
        factoryTypeCalls.set(0);

        DevToolsStatus status = register(new DefaultDevToolsBridge(context)).status();

        assertThat(factoryTypeCalls.get()).isZero();
        assertThat(status.restartAvailable()).isTrue();
        assertThat(status.automaticRestartEnabled()).isTrue();
        assertThat(status.automaticRestartReason()).isNull();
        assertThat(status.watchedClasspathEntries()).isEqualTo(2);
        assertThat(status.pollIntervalMillis()).isEqualTo(1200L);
        assertThat(status.quietPeriodMillis()).isEqualTo(350L);
        assertThat(status.triggerFile()).isEqualTo(".reloadtrigger");
        assertThat(status.triggerFileOmitted()).isFalse();
        assertThat(status.logConditionEvaluationDelta()).isFalse();

        DevToolsStatus metadataOnly = register(
                        new DefaultDevToolsBridge(context, exposure(ValueExposure.METADATA_ONLY, true)))
                .status();
        assertThat(metadataOnly.triggerFile()).isNull();
        assertThat(metadataOnly.triggerFileOmitted()).isTrue();
    }

    @Test
    void reportsWhenAutomaticClasspathWatchingIsDisabledInConfiguration() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.devtools.restart.enabled", "false");
        GenericApplicationContext context = newContext(devToolsClassLoader, env);

        DevToolsStatus status = register(new DefaultDevToolsBridge(context)).status();

        assertThat(status.restartAvailable()).isTrue();
        assertThat(status.automaticRestartEnabled()).isFalse();
        assertThat(status.watchedClasspathEntries()).isZero();
        assertThat(status.automaticRestartReason()).contains("spring.devtools.restart.enabled=false");
    }

    @Test
    void inspectsDevToolsPropertyDefaultsWithAttachedConfigurationPropertiesAndExposureMasking() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("spring.web.resources.chain.cache", "true");
        env.getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of("SPRING_THYMELEAF_CACHE", "true")));
        env.getPropertySources()
                .addLast(new MapPropertySource(
                        "devtools",
                        Map.of(
                                "spring.web.resources.chain.cache", "false",
                                "spring.thymeleaf.cache", "false",
                                "spring.web.error.include-stacktrace", "always",
                                "custom.api.secret", new StringBuilder("s3cr3t"))));
        ConfigurationPropertySources.attach(env);
        GenericApplicationContext context = newContext(devToolsClassLoader, env);

        DevToolsStatus masked = register(new DefaultDevToolsBridge(context, exposure(ValueExposure.MASKED, true)))
                .status();
        assertThat(masked.propertyDefaultsActive()).isTrue();
        assertThat(masked.valuesOmitted()).isFalse();
        assertThat(masked.propertyDefaults())
                .containsExactly(
                        new DevToolsPropertyDefaultDto("custom.api.secret", SecretMasker.MASKED_VALUE, true, true),
                        new DevToolsPropertyDefaultDto("spring.thymeleaf.cache", "false", false, false),
                        new DevToolsPropertyDefaultDto("spring.web.error.include-stacktrace", "always", false, true),
                        new DevToolsPropertyDefaultDto("spring.web.resources.chain.cache", "false", false, false));

        DevToolsStatus metadataOnly = register(
                        new DefaultDevToolsBridge(context, exposure(ValueExposure.METADATA_ONLY, true)))
                .status();
        assertThat(metadataOnly.valuesOmitted()).isTrue();
        assertThat(metadataOnly.propertyDefaults()).allSatisfy(entry -> {
            assertThat(entry.value()).isNull();
            assertThat(entry.masked()).isFalse();
        });

        DevToolsStatus full = register(new DefaultDevToolsBridge(context, exposure(ValueExposure.FULL, true)))
                .status();
        assertThat(full.propertyDefaults())
                .filteredOn(entry -> entry.name().equals("custom.api.secret"))
                .singleElement()
                .isEqualTo(new DevToolsPropertyDefaultDto("custom.api.secret", "s3cr3t", false, true));
    }

    @Test
    void ignoresNonNativeDevToolsPropertySourcesAndHonorsAddPropertiesFalse() {
        java.util.Properties props = new java.util.Properties();
        props.setProperty("app.custom.setting", "secret-host-value");
        MockEnvironment nonNative = new MockEnvironment();
        nonNative.getPropertySources().addLast(new PropertiesPropertySource("devtools", props));
        GenericApplicationContext nonNativeContext = newContext(devToolsClassLoader, nonNative);

        DevToolsStatus nonNativeStatus =
                register(new DefaultDevToolsBridge(nonNativeContext)).status();
        assertThat(nonNativeStatus.propertyDefaultsActive()).isFalse();
        assertThat(nonNativeStatus.propertyDefaults()).isEmpty();

        MockEnvironment disabled = new MockEnvironment().withProperty("spring.devtools.add-properties", "false");
        disabled.getPropertySources()
                .addLast(new MapPropertySource("devtools", Map.of("spring.thymeleaf.cache", "false")));
        GenericApplicationContext disabledContext = newContext(devToolsClassLoader, disabled);

        DevToolsStatus disabledStatus =
                register(new DefaultDevToolsBridge(disabledContext)).status();
        assertThat(disabledStatus.propertyDefaultsActive()).isFalse();
        assertThat(disabledStatus.propertyDefaultsReason()).contains("spring.devtools.add-properties=false");
        assertThat(disabledStatus.propertyDefaults()).isEmpty();
    }

    @Test
    void reportsWhenPropertyDefaultsAreDisabledViaConfiguration() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.devtools.add-properties", "false");
        GenericApplicationContext context = newContext(devToolsClassLoader, env);

        DevToolsStatus status = register(new DefaultDevToolsBridge(context)).status();

        assertThat(status.propertyDefaultsActive()).isFalse();
        assertThat(status.propertyDefaultsReason()).contains("spring.devtools.add-properties=false");
    }

    // --- restart --------------------------------------------------------------------------------------

    @Test
    void restartIsScheduledOnceAndActuallyReachesTheRestarter() throws Exception {
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        DevToolsActionResult scheduled = bridge.scheduleRestart();

        assertThat(scheduled.status()).isEqualTo("scheduled");
        assertThat(scheduled.message()).startsWith("Restart scheduled.");
        assertThat(bridge.status().restartPending()).isTrue();

        DevToolsActionResult second = bridge.scheduleRestart();
        assertThat(second.status()).isEqualTo("already_pending");
        assertThat(second.message()).isEqualTo("A DevTools restart is already pending.");

        awaitUpTo(5_000, () -> {
            try {
                return staticValue("org.springframework.boot.devtools.restart.Restarter", "restartCount")
                        .equals(1);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    @Test
    void aFailedRestartClearsThePendingFlagSoTheUserCanRetry() throws Exception {
        setStatic("org.springframework.boot.devtools.restart.Restarter", "failOnRestart", true);
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));

        assertThat(bridge.scheduleRestart().status()).isEqualTo("scheduled");

        awaitUpTo(5_000, () -> !bridge.status().restartPending());
        assertThat(bridge.scheduleRestart().status()).isEqualTo("scheduled");
    }

    @Test
    void stoppingTheBridgeIsIdempotent() {
        GenericApplicationContext context = newContext(devToolsClassLoader, new MockEnvironment());
        DefaultDevToolsBridge bridge = register(new DefaultDevToolsBridge(context));
        AtomicBoolean failed = new AtomicBoolean();

        try {
            bridge.stop();
            bridge.stop();
        } catch (RuntimeException ex) {
            failed.set(true);
        }

        assertThat(failed).isFalse();
    }
}
