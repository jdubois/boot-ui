package io.github.jdubois.bootui.autoconfigure.javaagent;

import io.github.jdubois.bootui.autoconfigure.BootUiActivation;
import io.github.jdubois.bootui.autoconfigure.BootUiActivationCondition;
import io.github.jdubois.bootui.autoconfigure.BootUiRun;
import io.github.jdubois.bootui.autoconfigure.config.BootUiActuatorDefaultsEnvironmentPostProcessor;
import io.github.jdubois.bootui.engine.javaagent.AgentBridgeAccess;
import io.github.jdubois.bootui.engine.javaagent.AgentClaim;
import io.github.jdubois.bootui.engine.javaagent.AgentPackages;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

public class BootUiAgentClaimEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    private static final Log LOGGER = LogFactory.getLog(BootUiAgentClaimEnvironmentPostProcessor.class);

    static final List<String> TEST_FRAMEWORKS =
            List.of("org.junit.", "org.springframework.boot.test.", "org.testng.", "io.cucumber.");

    private static final String SPRING_APPLICATION = SpringApplication.class.getName();

    private static final String RUN_DESCRIPTOR =
            "([Ljava/lang/String;)Lorg/springframework/context/ConfigurableApplicationContext;";

    private static final String SPRING_CLOUD_BOOTSTRAP = "bootstrap";

    static final String REQUEST_VALUES = "bootui.agent.security-sinks.request-values";

    private final Supplier<AgentBridgeAccess> bridge;

    public BootUiAgentClaimEnvironmentPostProcessor() {
        this(AgentBridgeAccess::locate);
    }

    BootUiAgentClaimEnvironmentPostProcessor(Supplier<AgentBridgeAccess> bridge) {
        this.bridge = bridge;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        try {
            AgentBridgeAccess access = bridge.get();
            if (!access.present()) {
                return;
            }
            if (nestedRun()) {
                LOGGER.debug("Not claiming or releasing the BootUI agent from a SpringApplication run inside another");
                return;
            }
            if (springCloudBootstrap(environment)) {
                LOGGER.debug("Not claiming or releasing the BootUI agent from an environment with a property source"
                        + " named '" + SPRING_CLOUD_BOOTSTRAP + "' (Spring Cloud's bootstrap context)");
                return;
            }
            String name = applicationName(environment, application);
            String mode = mode(environment);
            BootUiActivation activation = BootUiActivationCondition.resolve(environment, application.getClassLoader());
            String refused = activation.enabled() ? AgentProfileGuard.refusal(activation, environment) : null;
            if (refused != null) {
                LOGGER.info(refused);
            }
            if (!activation.enabled() || !agentEnabled(environment) || refused != null) {
                AgentRequestValues.configure(false);
                AgentClaim.release(access, name, mode);
                return;
            }
            AgentRequestValues.configure(Binder.get(environment)
                    .bind(REQUEST_VALUES, Bindable.of(Boolean.class))
                    .orElse(false));
            AgentSensorSettings sensors;
            try {
                sensors = sensors(environment);
            } catch (IllegalArgumentException ex) {
                throw new InvalidAgentSensors(ex);
            }
            String notAvailable = sensors.notAvailableWarning();
            if (notAvailable != null) {
                LOGGER.warn(notAvailable);
            }
            AgentClaim claim = AgentClaim.claim(
                    access, name, owner(name), mode, packages(environment, application, mode), sensors);
            AgentClaimOwner owner = new AgentClaimOwner(claim);
            application.addInitializers(owner);
            application.addListeners(owner);
        } catch (InvalidAgentSensors ex) {
            throw ex;
        } catch (RuntimeException | LinkageError ex) {
            LOGGER.debug("Could not claim the BootUI agent", ex);
        }
    }

    static boolean nestedRun() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                        .walk(frames -> frames.filter(frame -> SPRING_APPLICATION.equals(frame.getClassName())
                                        && "run".equals(frame.getMethodName())
                                        && RUN_DESCRIPTOR.equals(frame.getDescriptor()))
                                .limit(2)
                                .count())
                > 1;
    }

    static boolean springCloudBootstrap(ConfigurableEnvironment environment) {
        return environment.getPropertySources().contains(SPRING_CLOUD_BOOTSTRAP);
    }

    static void recheckLaunch(AgentClaim claim, ConfigurableEnvironment environment, ClassLoader loader) {
        var activation = BootUiActivationCondition.resolve(environment, loader);
        if (!activation.enabled()
                || !agentEnabled(environment)
                || AgentProfileGuard.refusal(activation, environment) != null) {
            claim.disarm();
            AgentRequestValues.configure(false);
        }
    }

    private static boolean agentEnabled(ConfigurableEnvironment environment) {
        if (BootUiRun.launched(environment)) {
            return Binder.get(environment)
                    .bind("bootui.agent.enabled", Boolean.class)
                    .orElse(true);
        }
        return !"false"
                .equalsIgnoreCase(
                        environment.getProperty("bootui.agent.enabled", "true").trim());
    }

    static String applicationName(ConfigurableEnvironment environment, SpringApplication application) {
        String configured = environment.getProperty("spring.application.name");
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        for (Object source : application.getAllSources()) {
            if (source instanceof Class<?> type) {
                return type.getName();
            }
        }
        Class<?> main = application.getMainApplicationClass();
        if (main != null) {
            return main.getName();
        }
        Iterator<Object> sources = application.getAllSources().iterator();
        return sources.hasNext() ? String.valueOf(sources.next()) : "application";
    }

    public static String mode(ConfigurableEnvironment environment) {
        String configured =
                environment.getProperty("bootui.agent.mode", "auto").trim().toLowerCase(Locale.ROOT);
        if (AgentClaim.DEV.equals(configured) || AgentClaim.TEST.equals(configured)) {
            return configured;
        }
        return startedByTestFramework() ? AgentClaim.TEST : AgentClaim.DEV;
    }

    public static boolean startedByTestFramework() {
        return StackWalker.getInstance()
                .walk(frames -> frames.anyMatch(frame -> {
                    String type = frame.getClassName();
                    for (String prefix : TEST_FRAMEWORKS) {
                        if (type.startsWith(prefix)) {
                            return true;
                        }
                    }
                    return false;
                }));
    }

    static List<String> packages(ConfigurableEnvironment environment, SpringApplication application, String mode) {
        List<String> packages = new ArrayList<>();
        Class<?> main = application.getMainApplicationClass();
        boolean mainIsSource = false;
        for (Object source : application.getAllSources()) {
            if (source instanceof Class<?> type) {
                add(packages, AgentPackages.packageOf(type.getName()));
                mainIsSource |= type == main;
            }
        }
        if (main != null && (mainIsSource || AgentClaim.DEV.equals(mode))) {
            add(packages, AgentPackages.packageOf(main.getName()));
        }
        Binder.get(environment)
                .bind("bootui.agent.packages", Bindable.listOf(String.class))
                .ifBound(extra -> extra.forEach(name -> add(packages, name)));
        return packages;
    }

    static AgentSensorSettings sensors(ConfigurableEnvironment environment) {
        Binder binder = Binder.get(environment);
        AgentSensorSettings defaults = AgentSensorSettings.defaults();
        AgentSensorSettings settings = new AgentSensorSettings(
                binder.bind("bootui.agent.sensors", Bindable.listOf(String.class))
                        .orElse(defaults.sensors()),
                binder.bind("bootui.agent.executors.skip-tasks", Bindable.listOf(String.class))
                        .orElse(defaults.skipTasks()),
                binder.bind("bootui.agent.executors.skip-threads", Bindable.listOf(String.class))
                        .orElse(defaults.skipThreads()),
                binder.bind("bootui.agent.executors.max-handoff", Bindable.of(Duration.class))
                        .orElse(defaults.maxHandoff()),
                binder.bind("bootui.agent.ring-capacity", Bindable.of(Integer.class))
                        .orElse(defaults.ringCapacity()));
        return reactorPropagatesContext(environment)
                ? settings.withSkipThreads(AgentSensorSettings.REACTOR_SKIP_THREADS)
                : settings;
    }

    static boolean reactorPropagatesContext(ConfigurableEnvironment environment) {
        if ("auto"
                .equalsIgnoreCase(environment
                        .getProperty(
                                BootUiActuatorDefaultsEnvironmentPostProcessor.REACTOR_CONTEXT_PROPAGATION_PROPERTY, "")
                        .trim())) {
            return true;
        }
        try {
            Class<?> hooks = Class.forName(
                    "reactor.core.publisher.Hooks",
                    false,
                    BootUiAgentClaimEnvironmentPostProcessor.class.getClassLoader());
            Object enabled =
                    hooks.getMethod("isAutomaticContextPropagationEnabled").invoke(null);
            return Boolean.TRUE.equals(enabled);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            return false;
        }
    }

    private static void add(List<String> packages, String name) {
        if (name != null && !name.isBlank() && !packages.contains(name.trim())) {
            packages.add(name.trim());
        }
    }

    private static String owner(String application) {
        return application + "@" + UUID.randomUUID().toString().substring(0, 8);
    }

    static final class InvalidAgentSensors extends IllegalStateException {

        InvalidAgentSensors(IllegalArgumentException cause) {
            super(cause.getMessage(), cause);
        }
    }
}
