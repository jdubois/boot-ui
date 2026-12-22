package io.github.jdubois.bootui.quarkus4.cli;

import io.github.jdubois.bootui.engine.cli.CliService;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.javaagent.JavaAgentService;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.quarkus4.QuarkusApplicationInfo;
import io.github.jdubois.bootui.quarkus4.QuarkusBootUiPaths;
import io.github.jdubois.bootui.quarkus4.QuarkusPanelAccessConfig;
import io.github.jdubois.bootui.quarkus4.QuarkusServerPortSupplier;
import io.github.jdubois.bootui.quarkus4.mcp.McpServerState;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpFailureReporter;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpPanelPolicy;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpTools;
import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.github.jdubois.bootui.spi.McpPanelPolicy;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.vertx.http.HttpServerStart;
import io.quarkus.vertx.http.HttpsServerStart;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.event.ObservesAsync;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.nio.file.Path;
import java.time.Duration;
import org.eclipse.microprofile.config.Config;

@ApplicationScoped
public class BootUiCliProducer {

    private final Config config;
    private final QuarkusServerPortSupplier portSupplier;
    private final QuarkusApplicationInfo applicationInfo;
    private volatile Path leaseFile;

    public BootUiCliProducer() {
        this(null, null, null);
    }

    @Inject
    public BootUiCliProducer(
            Config config, QuarkusServerPortSupplier portSupplier, QuarkusApplicationInfo applicationInfo) {
        this.config = config;
        this.portSupplier = portSupplier;
        this.applicationInfo = applicationInfo;
    }

    @Produces
    @Singleton
    public CliService cliService(QuarkusMcpTools tools, Config config, QuarkusMcpFailureReporter failureReporter) {
        McpPanelPolicy policy = new QuarkusMcpPanelPolicy(new QuarkusPanelAccessConfig(config));
        return new CliService(
                enabled(config),
                tools::tools,
                policy,
                serverVersion(),
                QuarkusBootUiPaths.applicationPath(config, QuarkusBootUiPaths.apiPath(config)) + "/cli",
                maxResults(config),
                maxConcurrentCalls(config),
                executionTimeoutMillis(config),
                failureReporter,
                tools::panelUnavailableReason);
    }

    private boolean waitingForPort;

    synchronized void onStart(
            @Observes StartupEvent event, Instance<McpServerState> mcp, Instance<JavaAgentService> agent) {
        LaunchSignal launch = QuarkusRun.current();
        if (launch != null && !QuarkusRun.listenerRetained()) {
            waitingForPort = true;
            return;
        }
        report(mcp, agent);
    }

    void onHttp(@ObservesAsync HttpServerStart event, Instance<McpServerState> mcp, Instance<JavaAgentService> agent) {
        bound(false, mcp, agent);
    }

    void onHttps(
            @ObservesAsync HttpsServerStart event, Instance<McpServerState> mcp, Instance<JavaAgentService> agent) {
        bound(true, mcp, agent);
    }

    private synchronized void bound(boolean https, Instance<McpServerState> mcp, Instance<JavaAgentService> agent) {
        if (QuarkusRun.current() == null) {
            return;
        }
        if (QuarkusRun.bound(https, config, portSupplier.localServerPort()) && waitingForPort) {
            waitingForPort = false;
            report(mcp, agent);
        }
    }

    private void report(Instance<McpServerState> mcp, Instance<JavaAgentService> agent) {
        registerLeaseIfEligible(LaunchMode.current());
        LaunchSignal launch = QuarkusRun.current();
        if (launch != null) {
            QuarkusRun.ready(
                    launch,
                    config,
                    enabled(config),
                    portSupplier.localServerPort(),
                    mcp.get().isEnabled(),
                    agent.get().report().state());
        }
    }

    synchronized Path registerLeaseIfEligible(LaunchMode mode) {
        if (BootUiNativeActivation.isNativeInactive()) {
            return null;
        }
        if (config == null || portSupplier == null || applicationInfo == null) {
            return null;
        }
        if (!enabled(config)
                || !config.getOptionalValue("bootui.cli.instance-discovery.enabled", Boolean.class)
                        .orElse(mode == LaunchMode.DEVELOPMENT
                                || io.quarkus.runtime.ImageMode.current() == io.quarkus.runtime.ImageMode.NATIVE_RUN)) {
            return null;
        }
        String baseUrl = QuarkusRun.baseUrl(QuarkusRun.current(), config, portSupplier.localServerPort());
        if (baseUrl == null) {
            return null;
        }
        String apiPath = QuarkusBootUiPaths.applicationApiPath(config);
        String appName = config.getOptionalValue("quarkus.application.name", String.class)
                .filter(name -> !name.isBlank())
                .orElse("application");
        String configuredDir = config.getOptionalValue("bootui.cli.instances-dir", String.class)
                .filter(dir -> !dir.isBlank())
                .or(() -> config.getOptionalValue("bootui.cli.instance-discovery.instances-dir", String.class)
                        .filter(dir -> !dir.isBlank()))
                .orElse(null);
        CliService.deleteInstanceLease(this.leaseFile);
        this.leaseFile = CliService.writeInstanceLease(
                applicationInfo.run(), appName, "Quarkus", baseUrl, apiPath, configuredDir);
        return this.leaseFile;
    }

    void onStop(@Observes ShutdownEvent event) {
        closeLease();
    }

    @PreDestroy
    synchronized void closeLease() {
        waitingForPort = false;
        Path current = this.leaseFile;
        this.leaseFile = null;
        CliService.deleteInstanceLease(current);
    }

    private static boolean enabled(Config config) {
        return config.getOptionalValue("bootui.cli.enabled", Boolean.class).orElse(true);
    }

    private static int maxResults(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.cli.max-results", Integer.class).orElse(200));
    }

    private static int maxConcurrentCalls(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.cli.max-concurrent-calls", Integer.class)
                        .orElse(McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS));
    }

    private static long executionTimeoutMillis(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.cli.execution-timeout", Duration.class)
                        .orElse(Duration.ofMillis(McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS))
                        .toMillis());
    }

    private static String serverVersion() {
        return BootUiCliProducer.class.getPackage().getImplementationVersion();
    }
}
