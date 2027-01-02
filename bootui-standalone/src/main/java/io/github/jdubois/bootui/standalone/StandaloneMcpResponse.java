package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.engine.mcp.McpDispatchOutcome;
import io.github.jdubois.bootui.engine.mcp.McpEra;
import io.github.jdubois.bootui.engine.mcp.McpExchange;
import io.github.jdubois.bootui.engine.mcp.McpProgressToken;
import io.github.jdubois.bootui.engine.mcp.McpPrompt;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mcp.McpToolDescriptor;
import io.github.jdubois.bootui.engine.mcp.McpUntrustedFraming;
import io.github.jdubois.bootui.engine.progress.ProgressEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compact JSON shared by ordinary replies and the final event of a request-scoped stream. */
record StandaloneMcpResponse(JsonValue id, McpEra era) {
    private record Result(String jsonrpc, Object id, Object result) {}

    private record Failure(String jsonrpc, Object id, Object error) {}

    private record ServerInfo(String name, String version) {}

    private record Capabilities(Object tools, Object prompts) {}

    private record Text(String type, String text) {}

    private record Message(String role, Text content) {}

    private record Prompt(String name, String description, List<Argument> arguments) {}

    private record Argument(String name, String description, boolean required) {}

    private record Progress(String jsonrpc, String method, Object params) {}

    private static final Capabilities CAPABILITIES =
            new Capabilities(Map.of("listChanged", false), Map.of("listChanged", false));

    private Object wireId() {
        return id.isString() ? id.asString("") : id;
    }

    byte[] fallback() {
        var refusal = McpExchange.responseTooLarge(era);
        return error(refusal.code(), refusal.message(), null);
    }

    byte[] error(int code, String message, Map<String, ?> data) {
        var error = new LinkedHashMap<String, Object>();
        error.put("code", code);
        error.put("message", message == null ? "Error" : message);
        if (data != null && !data.isEmpty()) error.put("data", data);
        return StandaloneJson.encode(new Failure(McpProtocol.JSONRPC_VERSION, wireId(), error));
    }

    byte[] render(McpDispatchOutcome outcome, String serverVersion) {
        try {
            if (outcome instanceof McpDispatchOutcome.ProtocolError e)
                return error(McpProtocol.wireErrorCode(era, e.code()), e.message(), e.data());
            if (outcome instanceof McpDispatchOutcome.Cancelled)
                return error(McpProtocol.REQUEST_CANCELLED, McpProtocol.REQUEST_CANCELLED_MESSAGE, null);

            var result = new LinkedHashMap<String, Object>();
            if (era == McpEra.MODERN) result.put("resultType", McpProtocol.RESULT_TYPE_COMPLETE);
            payload(result, outcome);
            if (era == McpEra.MODERN) {
                var server = new ServerInfo(McpProtocol.SERVER_NAME, serverVersion);
                result.put("_meta", Map.of(McpProtocol.META_SERVER_INFO, server));
                if (outcome instanceof McpDispatchOutcome.DiscoverResult
                        || outcome instanceof McpDispatchOutcome.ToolsListResult
                        || outcome instanceof McpDispatchOutcome.PromptsListResult) {
                    result.put("ttlMs", McpProtocol.CACHE_TTL_MILLIS);
                    result.put("cacheScope", McpProtocol.CACHE_SCOPE);
                }
            }
            return StandaloneJson.encode(new Result(McpProtocol.JSONRPC_VERSION, wireId(), result));
        } catch (RuntimeException | Error failure) {
            return internalError("rendering a response", failure);
        }
    }

    byte[] internalError(String operation, Throwable failure) {
        System.getLogger(StandaloneMcpResponse.class.getName())
                .log(System.Logger.Level.ERROR, "BootUI MCP failure while " + operation, failure);
        return error(McpProtocol.INTERNAL_ERROR, McpProtocol.INTERNAL_ERROR_MESSAGE, null);
    }

    private static void payload(Map<String, Object> result, McpDispatchOutcome outcome) {
        if (outcome instanceof McpDispatchOutcome.InitializeResult init) {
            result.put("protocolVersion", init.protocolVersion());
            result.put("capabilities", CAPABILITIES);
            result.put("serverInfo", new ServerInfo(init.serverName(), init.serverVersion()));
            result.put("instructions", init.instructions());
        } else if (outcome instanceof McpDispatchOutcome.DiscoverResult discover) {
            result.put("supportedVersions", discover.supportedVersions());
            result.put("capabilities", CAPABILITIES);
            result.put("instructions", discover.instructions());
        } else if (outcome instanceof McpDispatchOutcome.ToolsListResult list) {
            result.put(
                    "tools",
                    list.tools().stream().map(StandaloneMcpResponse::tool).toList());
        } else if (outcome instanceof McpDispatchOutcome.PromptsListResult list) {
            result.put(
                    "prompts",
                    list.prompts().stream().map(StandaloneMcpResponse::prompt).toList());
        } else if (outcome instanceof McpDispatchOutcome.PromptGetResult prompt) {
            result.put("description", prompt.prompt().description());
            result.put("messages", List.of(new Message("user", new Text("text", prompt.text()))));
        } else if (outcome instanceof McpDispatchOutcome.ToolCallResult call) {
            var payload = new Text("text", StandaloneJson.stringify(call.payload()));
            if (call.applicationText()) {
                String nonce = McpUntrustedFraming.newNonce();
                result.put(
                        "content",
                        List.of(
                                new Text("text", McpUntrustedFraming.begin(nonce)),
                                payload,
                                new Text("text", McpUntrustedFraming.end(nonce))));
            } else {
                result.put("content", List.of(payload));
            }
            result.put("structuredContent", call.payload());
            result.put("isError", false);
        } else if (outcome instanceof McpDispatchOutcome.ToolCallError failure) {
            String message = failure.message() == null ? McpProtocol.TOOL_CALL_FAILED_MESSAGE : failure.message();
            result.put("content", List.of(new Text("text", message)));
            result.put("isError", true);
        } else if (!(outcome instanceof McpDispatchOutcome.PingResult)) {
            throw new IllegalStateException("Unexpected MCP outcome");
        }
    }

    private static Prompt prompt(McpPrompt prompt) {
        return new Prompt(
                prompt.name(),
                prompt.description(),
                prompt.arguments().stream()
                        .map(arg -> new Argument(arg.name(), arg.description(), false))
                        .toList());
    }

    private static Map<String, Object> tool(McpToolDescriptor tool) {
        var properties = new LinkedHashMap<String, Object>();
        for (var property : tool.inputSchema().properties()) {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("type", property.type());
            if (property.minimum() != null) fields.put("minimum", property.minimum());
            if (property.minLength() != null) fields.put("minLength", property.minLength());
            if (property.defaultValue() != null) fields.put("default", property.defaultValue());
            fields.put("description", property.description());
            if (!property.examples().isEmpty()) fields.put("examples", property.examples());
            properties.put(property.name(), fields);
        }
        var schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        var required = tool.inputSchema().required();
        if (!required.isEmpty()) schema.put("required", required);
        schema.put("additionalProperties", false);
        var descriptor = new LinkedHashMap<String, Object>();
        descriptor.put("name", tool.name());
        descriptor.put("description", tool.description());
        descriptor.put("inputSchema", schema);
        descriptor.put("annotations", tool.annotations());
        descriptor.put("outputSchema", Map.of("type", tool.outputSchemaType()));
        return descriptor;
    }

    static byte[] progress(McpProgressToken token, ProgressEvent event) {
        var params = new LinkedHashMap<String, Object>();
        params.put("progressToken", token.isText() ? token.text() : token.number());
        params.put("progress", number(event.progress()));
        if (event.total() != null) params.put("total", number(event.total()));
        params.put("message", event.message());
        var notification = new Progress(McpProtocol.JSONRPC_VERSION, McpProtocol.PROGRESS_NOTIFICATION, params);
        return StandaloneJson.encode(notification);
    }

    private static Number number(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) return (long) value;
        return value;
    }
}
