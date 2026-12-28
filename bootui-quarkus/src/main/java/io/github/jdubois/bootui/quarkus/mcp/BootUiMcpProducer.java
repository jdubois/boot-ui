package io.github.jdubois.bootui.quarkus.mcp;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.mcp.McpDispatcher;
import io.github.jdubois.bootui.engine.mcp.McpGuidance;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import io.github.jdubois.bootui.quarkus.QuarkusActivation;
import io.github.jdubois.bootui.quarkus.QuarkusPanelAccessConfig;
import io.github.jdubois.bootui.quarkus.cli.QuarkusRun;
import io.github.jdubois.bootui.spi.McpPanelPolicy;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.time.Duration;
import org.eclipse.microprofile.config.Config;

/**
 * CDI producers for the BootUI MCP server on Quarkus.
 */
@ApplicationScoped
public class BootUiMcpProducer {

    private static final String FRAMEWORK = "Quarkus";
    private static final String INSTRUCTIONS = McpGuidance.instructions(FRAMEWORK);

    void validateAllowlist(@Observes StartupEvent event, Instance<McpToolAllowlist> allowlist) {
        if (!QuarkusActivation.isNativeInactive()) {
            allowlist.get();
        }
    }

    @Produces
    @Singleton
    public McpToolAllowlist mcpToolAllowlist(Config config) {
        String key = McpToolAllowlist.PROPERTY;
        for (String name : config.getPropertyNames()) {
            if (name.startsWith(key + "[") || name.startsWith(key + ".") || name.startsWith("BOOTUI_MCP_ALLOWLIST_")) {
                throw McpToolAllowlist.invalidShape();
            }
        }
        // Optional conversion would treat an explicitly cleared value as no policy at all.
        var value = config.getConfigValue(key);
        if (value.getRawValue() == null && value.getSourceName() == null) {
            return McpToolAllowlist.UNRESTRICTED;
        }
        if (value.getValue() == null
                && value.getRawValue() != null
                && !value.getRawValue().isBlank()) {
            throw new IllegalArgumentException(key + " could not be resolved. Check the configured placeholders.");
        }
        return McpToolAllowlist.parse(value.getValue() == null ? "" : value.getValue());
    }

    @Produces
    @Singleton
    public McpServerState mcpServerState(Config config) {
        return mcpServerState(config, QuarkusRun.current(), LaunchMode.current());
    }

    static McpServerState mcpServerState(Config config, LaunchSignal launch, LaunchMode launchMode) {
        boolean vetoed = launch != null && !launch.mcp();
        String mode =
                config.getOptionalValue("bootui.mcp.enabled", String.class).orElse("OFF");
        if (!vetoed
                && config.getConfigValue("bootui.mcp.enabled").getRawValue() == null
                && QuarkusRun.defaultMcpEnabled(launchMode, config)) {
            mode = "ON";
        }
        return new McpServerState(mode, vetoed);
    }

    @Produces
    @Singleton
    public McpDispatcher mcpDispatcher(
            QuarkusMcpTools tools,
            Config config,
            QuarkusMcpFailureReporter failureReporter,
            McpToolAllowlist allowlist) {
        int maxResults =
                config.getOptionalValue("bootui.mcp.max-results", Integer.class).orElse(200);
        int maxConcurrentCalls = maxConcurrentCalls(config);
        long executionTimeoutMillis = executionTimeoutMillis(config);
        McpPanelPolicy policy = new QuarkusMcpPanelPolicy(new QuarkusPanelAccessConfig(config));
        return new McpDispatcher(
                tools::tools,
                McpGuidance.prompts(FRAMEWORK),
                policy,
                serverVersion(),
                INSTRUCTIONS,
                maxResults,
                maxConcurrentCalls,
                executionTimeoutMillis,
                failureReporter,
                tools::panelUnavailableReason,
                allowlist);
    }

    public static int maxConcurrentCalls(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.mcp.max-concurrent-calls", Integer.class)
                        .orElse(McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS));
    }

    public static int maxPayloadBytes(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.mcp.max-payload-bytes", Integer.class)
                        .orElse(McpProtocol.DEFAULT_MAX_PAYLOAD_BYTES));
    }

    public static int maxResponseBytes(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.mcp.max-response-bytes", Integer.class)
                        .orElse(McpProtocol.DEFAULT_MAX_RESPONSE_BYTES));
    }

    public static long executionTimeoutMillis(Config config) {
        return Math.max(
                1,
                config.getOptionalValue("bootui.mcp.execution-timeout", Duration.class)
                        .orElse(Duration.ofMillis(McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS))
                        .toMillis());
    }

    private static String serverVersion() {
        return BootUiMcpProducer.class.getPackage().getImplementationVersion();
    }
}
