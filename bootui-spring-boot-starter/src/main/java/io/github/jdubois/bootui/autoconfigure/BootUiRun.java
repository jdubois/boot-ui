package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.mcp.McpServerState;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator;
import io.github.jdubois.bootui.engine.safety.LocalDevelopmentPolicy;
import java.util.Arrays;
import java.util.Properties;
import org.springframework.aot.AotDetector;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.util.ClassUtils;

/** A typed, environment-scoped launch decision. No Spring property can provide or override it. */
public final class BootUiRun extends PropertySource<LaunchSignal> {

    private static final String NAME = "bootui-run";

    BootUiRun(LaunchSignal signal) {
        super(NAME, signal);
    }

    @Override
    public Object getProperty(String name) {
        return null;
    }

    static BootUiRun from(Environment environment) {
        return environment instanceof ConfigurableEnvironment configurable
                        && configurable.getPropertySources().get(NAME) instanceof BootUiRun run
                ? run
                : null;
    }

    public static String agentRefusal(Environment environment, BootUiActivation activation) {
        BootUiRun run = from(environment);
        if (run == null) {
            return null;
        }
        if (!run.source.agent()) {
            return "The Java agent is disabled for this launch by bootui run --no-agent.";
        }
        return activation != null && activation.forcedDespiteProfile() != null
                ? "bootui run never claims the Java agent in a disabled profile."
                : null;
    }

    public static boolean launched(Environment environment) {
        return from(environment) != null;
    }

    static void requireLocal(boolean allowRemote, boolean proxies, BootUiProperties.Mode gateway) {
        if (ApiTokenAuthenticator.remoteAccessConfigured(allowRemote, proxies, gateway != BootUiProperties.Mode.OFF)) {
            throw new IllegalStateException("bootui run requires local-only access. Disable bootui.allow-non-localhost,"
                    + " bootui.trusted-proxies and bootui.trust-container-gateway.");
        }
    }

    boolean mcpVetoed() {
        return !source.mcp();
    }

    static McpServerState mcpState(BootUiProperties properties, Environment environment, BootUiActivation activation) {
        BootUiRun run = from(environment);
        BootUiProperties.Mode mode = properties.getMcp().getEnabled();
        boolean vetoed = run != null && run.mcpVetoed();
        if (!vetoed
                && !properties.getMcp().hasConfiguredMode()
                && !environment.containsProperty("bootui.mcp.enabled")
                && activation.enabled()
                && activation.forcedDespiteProfile() == null
                && defaultMcpEnabled(properties, environment, run != null, BootUiRun.class.getClassLoader())) {
            mode = BootUiProperties.Mode.ON;
        }
        return new McpServerState(mode, vetoed);
    }

    static boolean defaultMcpEnabled(
            BootUiProperties properties, Environment environment, boolean launched, ClassLoader classLoader) {
        var active = Arrays.asList(environment.getActiveProfiles());
        // A default profile can veto startup, but only an active one is evidence of development.
        var effective = active.isEmpty() ? Arrays.asList(environment.getDefaultProfiles()) : active;
        boolean development = launched
                || Arrays.stream(properties.getEnabledProfiles()).anyMatch(active::contains)
                || ClassUtils.isPresent(BootUiActivationCondition.DEVTOOLS_CLASS, classLoader);
        return LocalDevelopmentPolicy.defaultMcpEnabled(
                development && !AotDetector.useGeneratedArtifacts(),
                properties.remoteAccessConfigured(),
                effective,
                Arrays.asList(properties.getDisabledProfiles()));
    }

    void ready(boolean active, Properties status) {
        source.ready(active, status);
    }
}
