package io.github.jdubois.bootui.quarkus.cli;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.safety.ApiTokenAuthenticator;
import io.github.jdubois.bootui.engine.safety.LocalDevelopmentPolicy;
import io.github.jdubois.bootui.quarkus.BootUiQuarkusSafetyFilter;
import io.github.jdubois.bootui.quarkus.QuarkusActivation;
import io.github.jdubois.bootui.quarkus.QuarkusBootUiPaths;
import io.quarkus.runtime.LaunchMode;
import io.smallrye.config.SmallRyeConfig;
import jakarta.enterprise.inject.spi.CDI;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Properties;
import org.eclipse.microprofile.config.Config;

/** Invocation-only CLI policy. Neither launch signal can come from the application's configuration. */
public final class QuarkusRun {

    private QuarkusRun() {}

    // Augmentation and the running application have separate class loaders. Recheck ownership on
    // every augmentation, but keep the runtime decision immutable and off the Vert.x request path.
    public static boolean agentAllowed(LaunchMode mode, Config config) {
        LaunchSignal launch = read(mode);
        if (launch == null) {
            return true;
        }
        try {
            requireCompatible(config);
        } catch (IllegalStateException rejected) {
            // Dev mode otherwise keeps a recovery server alive even though augmentation was refused.
            Properties status = new Properties();
            status.setProperty("reason", "QUARKUS_LAUNCH_REFUSED");
            launch.ready(false, status);
            throw rejected;
        }
        return launch.agent();
    }

    private static final class RuntimeSignal {
        static final LaunchSignal LAUNCH = read(LaunchMode.current());
        static volatile Listener listener = Listener.retained(LAUNCH);
    }

    public static LaunchSignal current() {
        return QuarkusActivation.isJvmDevelopment(LaunchMode.current()) ? RuntimeSignal.LAUNCH : null;
    }

    // A dev reload retains the listener but can replace both Config and the extension class loader.
    // No second HttpServerStart fires. Record the bind before reporting ready, independent of CLI verification.
    record Listener(boolean https, int port) {
        static Listener retained(LaunchSignal signal) {
            if (signal == null) {
                return null;
            }
            Path path = signal.directory().resolveSibling("quarkus-listener");
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            try {
                String[] parts = Files.readString(path).split(":");
                if (parts.length == 3
                        && parts[0].equals(Long.toString(ProcessHandle.current().pid()))
                        && parts[1].matches("true|false")
                        && parts[2].matches("[0-9]{1,5}")) {
                    int port = Integer.parseInt(parts[2]);
                    if (port > 0 && port <= 65535) {
                        return new Listener(Boolean.parseBoolean(parts[1]), port);
                    }
                }
                throw new IllegalStateException("Invalid retained listener for bootui run");
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot read the bootui run listener", failure);
            }
        }

        void save(LaunchSignal signal) {
            Path destination = signal.directory().resolveSibling("quarkus-listener");
            try {
                Path temp = Files.createTempFile(destination.getParent(), "listener-", ".tmp");
                Files.writeString(temp, ProcessHandle.current().pid() + ":" + https + ":" + port);
                Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot retain the bootui run listener", failure);
            }
        }
    }

    public static Integer httpPort(Integer port) {
        if (port == null || current() == null) {
            return port;
        }
        Listener bound = RuntimeSignal.listener;
        return port == 0 && bound != null && !bound.https ? bound.port : port;
    }

    static boolean listenerRetained() {
        return RuntimeSignal.listener != null;
    }

    static boolean bound(boolean https, Config config, int httpPort) {
        LaunchSignal launch = current();
        if (launch == null || https != usesTls(config)) {
            return false;
        }
        int port = https
                ? config.getOptionalValue("quarkus.http.ssl-port", Integer.class)
                        .orElse(-1)
                : httpPort;
        if (port > 0 && port <= 65535) {
            Listener bound = new Listener(https, port);
            bound.save(launch);
            RuntimeSignal.listener = bound;
        }
        return true;
    }

    private static LaunchSignal read(LaunchMode mode) {
        if (!QuarkusActivation.isJvmDevelopment(mode)) {
            return null;
        }
        return read(System.getProperty("bootui.launch.directory"), System.getenv("BOOTUI_RUN_DIRECTORY"));
    }

    static LaunchSignal read(String directory, String inherited) {
        if (directory == null && inherited == null) {
            return null;
        }
        if (directory == null || !directory.equals(inherited)) {
            throw new IllegalStateException("Missing or mismatched bootui run launch directory.");
        }
        try {
            return LaunchSignal.read(Path.of(directory));
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid bootui run launch signal. Restart with bootui run.", ex);
        }
    }

    public static void requireCompatible(Config config) {
        String mode = config.getOptionalValue("bootui.enabled", String.class)
                .orElseGet(() -> config.getConfigValue("bootui.enabled").getRawValue() == null ? "AUTO" : "")
                .trim();
        if (!mode.equalsIgnoreCase("AUTO") && !mode.equalsIgnoreCase("ON")) {
            throw new IllegalStateException("bootui run requires bootui.enabled=AUTO or ON.");
        }
        // SmallRye includes effective parent profiles, including profile-specific parents.
        List<String> profiles = config.unwrap(SmallRyeConfig.class).getProfiles();
        List<String> disabled = config.getOptionalValues("bootui.disabled-profiles", String.class)
                .orElse(List.of());
        var enabled = config.getOptionalValues("bootui.enabled-profiles", String.class);
        boolean restricted = enabled.isPresent()
                || config.getConfigValue("bootui.enabled-profiles").getRawValue() != null;
        if (!LocalDevelopmentPolicy.profilesAllowed(profiles, disabled)
                || restricted && profiles.stream().noneMatch(enabled.orElse(List.of())::contains)) {
            throw new IllegalStateException("bootui run refuses production or disabled Quarkus profiles.");
        }
        if (remoteAccessConfigured(config)) {
            throw new IllegalStateException("bootui run requires local-only access. Disable remote dev mode,"
                    + " bootui.allow-non-localhost, bootui.trusted-proxies and bootui.trust-container-gateway.");
        }
    }

    public static boolean defaultMcpEnabled(LaunchMode mode, Config config) {
        if (!QuarkusActivation.isJvmDevelopment(mode)) {
            return false;
        }
        return LocalDevelopmentPolicy.defaultMcpEnabled(
                true,
                remoteAccessConfigured(config),
                config.unwrap(SmallRyeConfig.class).getProfiles(),
                config.getOptionalValues("bootui.disabled-profiles", String.class)
                        .orElse(List.of()));
    }

    private static boolean remoteAccessConfigured(Config config) {
        return LaunchMode.DEVELOPMENT.isRemoteDev()
                || ApiTokenAuthenticator.remoteAccessConfigured(
                        config.getOptionalValue("bootui.allow-non-localhost", Boolean.class)
                                .orElse(false),
                        !config.getOptionalValues("bootui.trusted-proxies", String.class)
                                .orElse(List.of())
                                .isEmpty(),
                        !config.getOptionalValue("bootui.trust-container-gateway", String.class)
                                .orElse("OFF")
                                .trim()
                                .equalsIgnoreCase("OFF"));
    }

    private static boolean usesTls(Config config) {
        return !config.getOptionalValue("quarkus.http.insecure-requests", String.class)
                .orElse("enabled")
                .equalsIgnoreCase("enabled");
    }

    static String baseUrl(LaunchSignal launch, Config config, int httpPort) {
        boolean https = launch != null && usesTls(config);
        int port = https
                ? config.getOptionalValue("quarkus.http.ssl-port", Integer.class)
                        .orElse(-1)
                : httpPort;
        if (launch != null && port == 0 && listenerRetained() && RuntimeSignal.listener.https == https) {
            port = RuntimeSignal.listener.port;
        }
        return port > 0 && port <= 65535 ? (https ? "https" : "http") + "://localhost:" + port : null;
    }

    static void ready(LaunchSignal launch, Config config, boolean cliEnabled, int port, boolean mcp, String agent) {
        Properties status = new Properties();
        if (!cliEnabled) {
            status.setProperty("reason", "CLI_DISABLED");
        } else if (!config.getOptionalValue("bootui.cli.instance-discovery.enabled", Boolean.class)
                .orElse(true)) {
            status.setProperty("reason", "DISCOVERY_DISABLED");
        } else {
            String baseUrl = baseUrl(launch, config, port);
            if (baseUrl == null) {
                status.setProperty("reason", "NO_BOUND_PORT");
            } else {
                status.setProperty("baseUrl", baseUrl);
                status.setProperty("apiPath", QuarkusBootUiPaths.applicationApiPath(config));
                status.setProperty(
                        "uiPath", QuarkusBootUiPaths.applicationPath(config, QuarkusBootUiPaths.uiPath(config)));
                status.setProperty("instanceId", RunIdentity.instanceId());
            }
        }
        status.setProperty("mcp", Boolean.toString(mcp));
        if (launch.tailscale() != null) {
            var filter = CDI.current().select(BootUiQuarkusSafetyFilter.class).get();
            status.setProperty("tailscale", filter.tailscale().launchConstraint());
        }
        status.setProperty("agent", agent);
        launch.ready(true, status);
    }
}
