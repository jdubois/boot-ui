package io.github.jdubois.bootui.quarkus.mcp;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.mcp.McpDispatcher;
import io.github.jdubois.bootui.engine.mcp.McpGuidance;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.quarkus.QuarkusPanelAccessConfig;
import io.github.jdubois.bootui.quarkus.cli.QuarkusRun;
import io.github.jdubois.bootui.spi.McpPanelPolicy;
import jakarta.enterprise.context.ApplicationScoped;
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

    @Produces
    @Singleton
    public McpServerState mcpServerState(Config config) {
        return mcpServerState(config, QuarkusRun.current());
    }

    static McpServerState mcpServerState(Config config, LaunchSignal launch) {
        String mode =
                config.getOptionalValue("bootui.mcp.enabled", String.class).orElse("OFF");
        if (launch != null
                && launch.mcp()
                && config.getConfigValue("bootui.mcp.enabled").getRawValue() == null) {
            mode = "ON";
        }
        return new McpServerState(mode, launch != null && !launch.mcp());
    }

    @Produces
    @Singleton
    public McpDispatcher mcpDispatcher(
            QuarkusMcpTools tools, Config config, QuarkusMcpFailureReporter failureReporter) {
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
                tools::panelUnavailableReason);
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
