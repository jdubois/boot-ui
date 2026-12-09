package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.DevToolsActionResult;
import io.github.jdubois.bootui.core.dto.DevToolsPropertyDefaultDto;
import io.github.jdubois.bootui.core.dto.DevToolsStatus;
import io.github.jdubois.bootui.engine.support.BootUiThreads;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.util.ClassUtils;

public class DefaultDevToolsBridge implements DevToolsBridge {

    private static final Logger log = LoggerFactory.getLogger(DefaultDevToolsBridge.class);

    private static final String RESTARTER_CLASS = "org.springframework.boot.devtools.restart.Restarter";
    private static final String FILE_WATCHER_CLASS =
            "org.springframework.boot.devtools.classpath.ClassPathFileSystemWatcher";
    private static final String FILE_WATCHER_BEAN_NAME = "classPathFileSystemWatcher";
    private static final String DEVTOOLS_PROPERTIES_CLASS =
            "org.springframework.boot.devtools.autoconfigure.DevToolsProperties";
    private static final String[] DEVTOOLS_PROPERTIES_BEAN_NAMES = {
        "spring.devtools-org.springframework.boot.devtools.autoconfigure.DevToolsProperties", "devToolsProperties"
    };
    private static final String DEVTOOLS_PROPERTY_SOURCE_NAME = "devtools";

    private static final int MAX_SINGLETON_NAMES = 4096;
    private static final int MAX_PROPERTY_DEFAULTS = 100;
    private static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(1);
    private static final Duration DEFAULT_QUIET_PERIOD = Duration.ofMillis(400);

    private static final ExposurePolicy DEFAULT_EXPOSURE = new ExposurePolicy() {
        @Override
        public ValueExposure valueExposure() {
            return ValueExposure.MASKED;
        }

        @Override
        public boolean maskSecrets() {
            return true;
        }
    };

    private final ApplicationContext applicationContext;
    private final ClassLoader classLoader;
    private final ExposurePolicy exposurePolicy;
    private final SecretMasker secretMasker = new SecretMasker();

    private final AtomicBoolean restartPending = new AtomicBoolean(false);
    private final ScheduledExecutorService restartExecutor = Executors.newSingleThreadScheduledExecutor(
            BootUiThreads.daemonFactory("bootui-devtools-restart-", BootUiThreads.ENGINE_LOADER));

    public DefaultDevToolsBridge(ApplicationContext applicationContext) {
        this(applicationContext, DEFAULT_EXPOSURE);
    }

    public DefaultDevToolsBridge(ApplicationContext applicationContext, ExposurePolicy exposurePolicy) {
        this.applicationContext = applicationContext;
        this.classLoader = applicationContext.getClassLoader() == null
                ? ClassUtils.getDefaultClassLoader()
                : applicationContext.getClassLoader();
        this.exposurePolicy = exposurePolicy == null ? DEFAULT_EXPOSURE : exposurePolicy;
    }

    @Override
    public DevToolsStatus status() {
        if (!ClassUtils.isPresent(RESTARTER_CLASS, classLoader)) {
            String absent = "spring-boot-devtools is not on the classpath.";
            return new DevToolsStatus(
                    false,
                    false,
                    absent,
                    restartPending.get(),
                    false,
                    absent,
                    0,
                    null,
                    null,
                    null,
                    false,
                    null,
                    false,
                    absent,
                    false,
                    List.of());
        }

        ValueExposure valueExposure = exposurePolicy.valueExposure();
        boolean maskSecrets = exposurePolicy.maskSecrets();
        Environment environment = applicationContext.getEnvironment();

        RestartSnapshot restart = inspectRestart(environment);
        RestartSettings settings = inspectRestartSettings(environment, valueExposure, maskSecrets);
        PropertyDefaultsSnapshot defaults = inspectPropertyDefaults(environment, valueExposure, maskSecrets);

        return new DevToolsStatus(
                true,
                restart.available(),
                restart.unavailableReason(),
                restartPending.get(),
                restart.automaticRestartEnabled(),
                restart.automaticRestartReason(),
                restart.watchedClasspathEntries(),
                settings.pollIntervalMillis(),
                settings.quietPeriodMillis(),
                settings.triggerFile(),
                settings.triggerFileOmitted(),
                settings.logConditionEvaluationDelta(),
                defaults.active(),
                defaults.reason(),
                defaults.valuesOmitted(),
                defaults.entries());
    }

    @Override
    public DevToolsActionResult scheduleRestart() {
        if (!ClassUtils.isPresent(RESTARTER_CLASS, classLoader)) {
            return new DevToolsActionResult("restart", "unavailable", "spring-boot-devtools is not on the classpath.");
        }
        RestarterHandle handle = resolveRestarter();
        if (!handle.available()) {
            return new DevToolsActionResult("restart", "unavailable", handle.reason());
        }
        if (!restartPending.compareAndSet(false, true)) {
            return new DevToolsActionResult("restart", "already_pending", "A DevTools restart is already pending.");
        }

        Object restarter = handle.restarter();
        restartExecutor.schedule(() -> restartAfterResponse(restarter), 250, TimeUnit.MILLISECONDS);
        return new DevToolsActionResult(
                "restart",
                "scheduled",
                "Restart scheduled. BootUI will reconnect when the application is available again.");
    }

    @PreDestroy
    public void stop() {
        restartExecutor.shutdownNow();
    }

    private void restartAfterResponse(Object restarter) {
        try {
            Method restart = restarter.getClass().getMethod("restart");
            restart.invoke(restarter);
        } catch (ReflectiveOperationException ex) {
            restartPending.set(false);
            log.warn("Spring Boot DevTools restart failed", unwrap(ex));
        } catch (Exception ex) {
            restartPending.set(false);
            log.warn("Spring Boot DevTools restart failed", ex);
        }
    }

    private RestartSnapshot inspectRestart(Environment environment) {
        RestarterHandle handle = resolveRestarter();
        if (!handle.available()) {
            return new RestartSnapshot(false, handle.reason(), false, handle.reason(), 0);
        }
        SingletonLookup watcherLookup = heldSingletonOfType(FILE_WATCHER_CLASS, FILE_WATCHER_BEAN_NAME);
        if (watcherLookup.instance() != null) {
            return new RestartSnapshot(true, null, true, null, handle.watchedEntries());
        }
        String watcherReason;
        if (environment != null && !booleanProperty(environment, "spring.devtools.restart.enabled", true)) {
            watcherReason = "Automatic classpath watching is disabled via spring.devtools.restart.enabled=false.";
        } else if (watcherLookup.capExceeded()) {
            watcherReason = "Classpath file watcher status could not be inspected within the passive singleton bound.";
        } else {
            watcherReason = "Classpath file watcher is not active in this context.";
        }
        return new RestartSnapshot(true, null, false, watcherReason, 0);
    }

    private RestarterHandle resolveRestarter() {
        try {
            Class<?> restarterClass = ClassUtils.forName(RESTARTER_CLASS, classLoader);
            Method getInstance = restarterClass.getMethod("getInstance");
            Object restarter = getInstance.invoke(null);
            if (restarter == null) {
                return RestarterHandle.unavailable("Spring Boot DevTools Restarter is not initialized.");
            }
            if (!isRestarterEnabled(restarter)) {
                return RestarterHandle.unavailable("Spring Boot DevTools restart is disabled.");
            }
            Method getInitialUrls = restarterClass.getMethod("getInitialUrls");
            URL[] initialUrls = (URL[]) getInitialUrls.invoke(restarter);
            if (initialUrls == null || initialUrls.length == 0) {
                return RestarterHandle.unavailable(
                        "Spring Boot DevTools Restarter has no changeable classpath URLs (for example when running from"
                                + " a packaged archive or test).");
            }
            return new RestarterHandle(restarter, initialUrls.length, null);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getTargetException();
            String message = cause == null
                            || cause.getMessage() == null
                            || cause.getMessage().isBlank()
                    ? "Spring Boot DevTools Restarter is not initialized."
                    : cause.getMessage();
            return RestarterHandle.unavailable(message);
        } catch (ReflectiveOperationException | LinkageError ex) {
            return RestarterHandle.unavailable("Spring Boot DevTools Restarter is not available.");
        }
    }

    private boolean isRestarterEnabled(Object restarter) {
        try {
            Field enabled = restarter.getClass().getDeclaredField("enabled");
            enabled.setAccessible(true);
            return enabled.get(restarter) instanceof Boolean flag && flag;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }

    private RestartSettings inspectRestartSettings(
            Environment environment, ValueExposure valueExposure, boolean maskSecrets) {
        Object propsBean = heldSingletonOfType(DEVTOOLS_PROPERTIES_CLASS, DEVTOOLS_PROPERTIES_BEAN_NAMES)
                .instance();
        if (propsBean != null) {
            try {
                Object restart = propsBean.getClass().getMethod("getRestart").invoke(propsBean);
                if (restart != null) {
                    Duration poll = (Duration)
                            restart.getClass().getMethod("getPollInterval").invoke(restart);
                    Duration quiet = (Duration)
                            restart.getClass().getMethod("getQuietPeriod").invoke(restart);
                    String triggerFile = (String)
                            restart.getClass().getMethod("getTriggerFile").invoke(restart);
                    Boolean logDelta = (Boolean) restart.getClass()
                            .getMethod("isLogConditionEvaluationDelta")
                            .invoke(restart);
                    TriggerFileDisplay triggerDisplay = formatTriggerFile(triggerFile, valueExposure, maskSecrets);
                    return new RestartSettings(
                            poll == null ? null : poll.toMillis(),
                            quiet == null ? null : quiet.toMillis(),
                            triggerDisplay.value(),
                            triggerDisplay.omitted(),
                            logDelta);
                }
            } catch (ReflectiveOperationException | RuntimeException ex) {
                // Fall back to reading standard Spring Boot DevTools properties from Environment.
            }
        }
        if (environment == null) {
            return new RestartSettings(null, null, null, false, null);
        }
        Duration poll = durationProperty(environment, "spring.devtools.restart.poll-interval", DEFAULT_POLL_INTERVAL);
        Duration quiet = durationProperty(environment, "spring.devtools.restart.quiet-period", DEFAULT_QUIET_PERIOD);
        String triggerFile = environment.getProperty("spring.devtools.restart.trigger-file");
        Boolean logDelta = booleanProperty(environment, "spring.devtools.restart.log-condition-evaluation-delta", true);
        TriggerFileDisplay triggerDisplay = formatTriggerFile(triggerFile, valueExposure, maskSecrets);
        return new RestartSettings(
                poll.toMillis(), quiet.toMillis(), triggerDisplay.value(), triggerDisplay.omitted(), logDelta);
    }

    private TriggerFileDisplay formatTriggerFile(String triggerFile, ValueExposure valueExposure, boolean maskSecrets) {
        if (triggerFile == null || triggerFile.isBlank()) {
            return new TriggerFileDisplay(null, false);
        }
        if (valueExposure == ValueExposure.METADATA_ONLY) {
            return new TriggerFileDisplay(null, true);
        }
        if (valueExposure == ValueExposure.MASKED
                && maskSecrets
                && secretMasker.shouldMask("spring.devtools.restart.trigger-file", triggerFile)) {
            return new TriggerFileDisplay(SecretMasker.MASKED_VALUE, false);
        }
        return new TriggerFileDisplay(triggerFile, false);
    }

    private PropertyDefaultsSnapshot inspectPropertyDefaults(
            Environment environment, ValueExposure valueExposure, boolean maskSecrets) {
        if (environment != null && !booleanProperty(environment, "spring.devtools.add-properties", true)) {
            return new PropertyDefaultsSnapshot(
                    false,
                    "Development property defaults are disabled via spring.devtools.add-properties=false.",
                    false,
                    List.of());
        }
        if (environment instanceof ConfigurableEnvironment configurable) {
            PropertySource<?> source = configurable.getPropertySources().get(DEVTOOLS_PROPERTY_SOURCE_NAME);
            if (isNativeDevToolsDefaults(source) && source instanceof EnumerablePropertySource<?> enumerable) {
                String[] rawNames = enumerable.getPropertyNames();
                List<String> names = Arrays.stream(rawNames == null ? new String[0] : rawNames)
                        .filter(name -> name != null && !name.isBlank())
                        .sorted()
                        .limit(MAX_PROPERTY_DEFAULTS)
                        .toList();
                List<DevToolsPropertyDefaultDto> entries = new ArrayList<>(names.size());
                for (String name : names) {
                    Object raw = enumerable.getProperty(name);
                    String rawText = raw == null ? null : String.valueOf(raw);
                    boolean effective = isEffectiveFromSource(configurable, source, name);
                    String displayValue;
                    boolean masked = false;
                    if (valueExposure == ValueExposure.METADATA_ONLY) {
                        displayValue = null;
                    } else if (valueExposure == ValueExposure.MASKED
                            && maskSecrets
                            && secretMasker.shouldMask(name, rawText)) {
                        displayValue = SecretMasker.MASKED_VALUE;
                        masked = true;
                    } else {
                        displayValue = rawText;
                    }
                    entries.add(new DevToolsPropertyDefaultDto(name, displayValue, masked, effective));
                }
                boolean valuesOmitted = valueExposure == ValueExposure.METADATA_ONLY && !entries.isEmpty();
                return new PropertyDefaultsSnapshot(true, null, valuesOmitted, entries);
            }
        }
        return new PropertyDefaultsSnapshot(
                false,
                "Development property defaults require an active local Restarter or remote restart.",
                false,
                List.of());
    }

    private static boolean isNativeDevToolsDefaults(PropertySource<?> source) {
        return source != null
                && source.getClass() == MapPropertySource.class
                && DEVTOOLS_PROPERTY_SOURCE_NAME.equals(source.getName());
    }

    private boolean isEffectiveFromSource(
            ConfigurableEnvironment environment, PropertySource<?> target, String propertyName) {
        ConfigurationPropertyName configName = ConfigurationPropertyName.ofIfValid(propertyName);
        if (configName != null) {
            for (ConfigurationPropertySource candidate : ConfigurationPropertySources.get(environment)) {
                try {
                    if (candidate.getConfigurationProperty(configName) != null) {
                        return candidate.getUnderlyingSource() == target;
                    }
                } catch (RuntimeException ex) {
                    // Ignore a misbehaving custom PropertySource during passive inspection.
                }
            }
            return false;
        }
        for (PropertySource<?> candidate : environment.getPropertySources()) {
            if (ConfigurationPropertySources.isAttachedConfigurationPropertySource(candidate)) {
                continue;
            }
            try {
                if (candidate.containsProperty(propertyName)) {
                    return candidate == target;
                }
            } catch (RuntimeException ex) {
                // Ignore a misbehaving custom PropertySource during passive inspection.
            }
        }
        return false;
    }

    /**
     * Passively inspects already-instantiated singletons without calling {@code getBeanNamesForType}, which
     * can trigger {@code FactoryBean} type callbacks during a passive status read.
     */
    private SingletonLookup heldSingletonOfType(String className, String... knownBeanNames) {
        if (!ClassUtils.isPresent(className, classLoader)
                || !(applicationContext instanceof ConfigurableApplicationContext configurable)) {
            return new SingletonLookup(null, false);
        }
        ConfigurableListableBeanFactory factory = configurable.getBeanFactory();
        if (factory == null) {
            return new SingletonLookup(null, false);
        }
        try {
            Class<?> type = ClassUtils.forName(className, classLoader);
            for (String knownName : knownBeanNames) {
                Object candidate = factory.containsSingleton(knownName) ? factory.getSingleton(knownName) : null;
                if (type.isInstance(candidate)) {
                    return new SingletonLookup(candidate, false);
                }
            }
            if (factory.getSingletonCount() > MAX_SINGLETON_NAMES) {
                return new SingletonLookup(null, true);
            }
            String[] names = factory.getSingletonNames();
            if (names == null) {
                return new SingletonLookup(null, false);
            }
            if (names.length > MAX_SINGLETON_NAMES) {
                return new SingletonLookup(null, true);
            }
            for (String name : names) {
                Object singleton = factory.containsSingleton(name) ? factory.getSingleton(name) : null;
                if (type.isInstance(singleton)) {
                    return new SingletonLookup(singleton, false);
                }
            }
        } catch (ReflectiveOperationException | LinkageError ex) {
            return new SingletonLookup(null, false);
        }
        return new SingletonLookup(null, false);
    }

    private static boolean booleanProperty(Environment environment, String key, boolean fallback) {
        try {
            Boolean value = environment.getProperty(key, Boolean.class);
            return value == null ? fallback : value;
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static Duration durationProperty(Environment environment, String key, Duration fallback) {
        try {
            Duration value = environment.getProperty(key, Duration.class);
            return value == null ? fallback : value;
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private Throwable unwrap(ReflectiveOperationException ex) {
        return ex instanceof InvocationTargetException invocation && invocation.getTargetException() != null
                ? invocation.getTargetException()
                : ex;
    }

    private record RestarterHandle(Object restarter, int watchedEntries, String reason) {

        static RestarterHandle unavailable(String reason) {
            return new RestarterHandle(null, 0, reason);
        }

        boolean available() {
            return restarter != null;
        }
    }

    private record RestartSnapshot(
            boolean available,
            String unavailableReason,
            boolean automaticRestartEnabled,
            String automaticRestartReason,
            int watchedClasspathEntries) {}

    private record SingletonLookup(Object instance, boolean capExceeded) {}

    private record TriggerFileDisplay(String value, boolean omitted) {}

    private record RestartSettings(
            Long pollIntervalMillis,
            Long quietPeriodMillis,
            String triggerFile,
            boolean triggerFileOmitted,
            Boolean logConditionEvaluationDelta) {}

    private record PropertyDefaultsSnapshot(
            boolean active, String reason, boolean valuesOmitted, List<DevToolsPropertyDefaultDto> entries) {}
}
