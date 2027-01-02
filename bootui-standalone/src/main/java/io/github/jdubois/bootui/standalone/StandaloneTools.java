package io.github.jdubois.bootui.standalone;

import com.sun.net.httpserver.HttpExchange;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.core.BootUiInfo;
import io.github.jdubois.bootui.core.dto.McpServerStatus;
import io.github.jdubois.bootui.core.dto.McpToolInfo;
import io.github.jdubois.bootui.engine.cli.CliService;
import io.github.jdubois.bootui.engine.cli.CliToolResponse;
import io.github.jdubois.bootui.engine.mcp.McpDispatcher;
import io.github.jdubois.bootui.engine.mcp.McpFailureReporter;
import io.github.jdubois.bootui.engine.mcp.McpGuidance;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One registry over the running adapter, with independent MCP and CLI dispatch budgets and counters. */
final class StandaloneTools implements AutoCloseable {
    private static final McpFailureReporter FAILURES = (operation, failure) ->
            System.getLogger(StandaloneTools.class.getName()).log(System.Logger.Level.ERROR, operation, failure);
    private final StandaloneSettings settings;
    private final String configuredMode;
    private final int maxResults;
    final McpDispatcher dispatcher;
    private final StandaloneMcpTransport transport;
    private final CliService cli;
    private volatile boolean enabled;

    StandaloneTools(StandaloneSettings settings, List<McpTool> tools, String framework) {
        this.settings = settings;
        var source = settings.source();
        var mode = source.get("bootui.mcp.enabled", "OFF").strip();
        configuredMode =
                mode.equalsIgnoreCase("AUTO") ? "AUTO" : source.flag("bootui.mcp.enabled", false) ? "ON" : "OFF";
        enabled = !source.mcpVetoed() && configuredMode.equals("ON");
        var allowlist = McpToolAllowlist.parse(source.get(McpToolAllowlist.PROPERTY, null));
        maxResults = source.positive("bootui.mcp.max-results", 200);
        long timeout =
                source.timeoutMillis("bootui.mcp.execution-timeout", McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS);
        dispatcher = new McpDispatcher(
                () -> tools,
                McpGuidance.prompts(framework),
                settings,
                BootUiInfo.VERSION,
                McpGuidance.instructions(framework),
                maxResults,
                source.positive("bootui.mcp.max-concurrent-calls", McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS),
                timeout,
                FAILURES,
                id -> settings.panel(id).unavailableReason(),
                allowlist);
        cli = new CliService(
                source.flag("bootui.cli.enabled", true),
                () -> tools,
                settings,
                BootUiInfo.VERSION,
                settings.apiPath() + "/cli",
                source.positive("bootui.cli.max-results", 200),
                source.positive("bootui.cli.max-concurrent-calls", McpProtocol.DEFAULT_MAX_CONCURRENT_CALLS),
                source.timeoutMillis("bootui.cli.execution-timeout", McpProtocol.DEFAULT_EXECUTION_TIMEOUT_MILLIS),
                FAILURES,
                id -> settings.panel(id).unavailableReason());
        transport = new StandaloneMcpTransport(
                dispatcher,
                source.positive("bootui.mcp.max-payload-bytes", McpProtocol.DEFAULT_MAX_PAYLOAD_BYTES),
                source.positive("bootui.mcp.max-response-bytes", McpProtocol.DEFAULT_MAX_RESPONSE_BYTES),
                timeout);
    }

    CliService cli() {
        return cli;
    }

    CliToolResponse invoke(String name, String body) {
        if (body.isEmpty()) return cli.invoke(name, Map.of());
        var object = JsonValue.parseStrict(body);
        if (!object.isObject()) throw new IllegalArgumentException("Expected a JSON object of tool arguments.");
        Map<String, Object> arguments = new LinkedHashMap<>();
        for (String key : object.names()) {
            JsonValue value = object.get(key);
            // Preserve unknown keys and invalid types for the shared schema validator. Never truncate a decimal.
            if (value.isString()) {
                arguments.put(key, value.asString(null));
            } else if (value.isNumber()) {
                Long number = StandaloneJson.integer(value, Long::valueOf);
                arguments.put(key, number == null ? value : number);
            } else {
                arguments.put(key, value);
            }
        }
        return cli.invoke(name, arguments);
    }

    void rpc(HttpExchange exchange) throws IOException {
        transport.handle(exchange, enabled);
    }

    McpServerStatus toggle(boolean target) {
        enabled = target;
        return status();
    }

    McpServerStatus status() {
        boolean current = enabled;
        var tools = dispatcher.tools().stream()
                .map(tool -> new McpToolInfo(
                        tool.name(),
                        tool.description(),
                        tool.panelId(),
                        tool.action(),
                        settings.isEnabled(tool.panelId()),
                        settings.isReadOnly(tool.panelId())))
                .toList();
        var stats = dispatcher.runtimeStats().snapshot();
        return new McpServerStatus(
                current,
                configuredMode,
                current != configuredMode.equals("ON"),
                McpProtocol.SERVER_NAME,
                dispatcher.serverVersion(),
                "http",
                settings.apiPath() + "/mcp",
                McpProtocol.DEFAULT_PROTOCOL_VERSION,
                McpProtocol.SUPPORTED_VERSIONS,
                maxResults,
                stats.callCount(),
                stats.totalLatencyMillis(),
                stats.capacityRefusals(),
                stats.timeouts(),
                stats.responseLimitRefusals(),
                stats.cancellations(),
                stats.progressDropped(),
                tools.size(),
                tools);
    }

    @Override
    public void close() {
        transport.close();
    }
}
