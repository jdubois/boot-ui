package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.StandaloneJson.integer;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.engine.mcp.McpEraDecision.Serve;
import io.github.jdubois.bootui.engine.mcp.McpExchange;
import io.github.jdubois.bootui.engine.mcp.McpExchange.IdShape;
import io.github.jdubois.bootui.engine.mcp.McpProgressToken;
import io.github.jdubois.bootui.engine.mcp.McpProtocol;
import io.github.jdubois.bootui.engine.mcp.McpRequest;
import io.github.jdubois.bootui.engine.mcp.McpRequestKey;
import io.github.jdubois.bootui.engine.mcp.McpRequestMeta;
import io.github.jdubois.bootui.engine.mcp.McpRequestMeta.Field;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Extracts types without coercion. The engine selects the era before we interpret any arguments. */
record StandaloneMcpRequest(JsonValue body) {
    JsonValue id() {
        return body.get("id");
    }

    McpExchange.Envelope envelope() {
        if (!body.isObject()) return McpExchange.Envelope.notAnObject(body.isArray());
        var params = body.get("params");
        return new McpExchange.Envelope(
                false,
                true,
                McpProtocol.JSONRPC_VERSION.equals(body.get("jsonrpc").asString(null)),
                shape(id()),
                params.isMissing() || params.isObject(),
                body.get("method").asString(null),
                params.get("name").asString(null),
                meta(params.get("_meta")));
    }

    private static IdShape shape(JsonValue value) {
        if (value.isMissing()) return IdShape.ABSENT;
        if (value.isNull()) return IdShape.NULL;
        if (value.isString()) return IdShape.STRING;
        if (!value.isNumber()) return IdShape.INVALID;
        String number = value.toJson();
        return number.indexOf('.') < 0 && number.indexOf('e') < 0 && number.indexOf('E') < 0
                ? IdShape.INTEGER
                : IdShape.FRACTIONAL;
    }

    private static McpRequestMeta meta(JsonValue meta) {
        if (!meta.isObject()) return McpRequestMeta.NONE;
        var version = meta.get(McpProtocol.META_PROTOCOL_VERSION);
        var capabilities = meta.get(McpProtocol.META_CLIENT_CAPABILITIES);
        var token = meta.get(McpProtocol.META_PROGRESS_TOKEN);
        Long number = integer(token, Long::valueOf);
        McpProgressToken progress = token.isString()
                ? McpProgressToken.of(token.asString(""))
                : number == null ? null : McpProgressToken.of(number);
        return new McpRequestMeta(
                field(version, version.isString()),
                version.asString(null),
                field(capabilities, capabilities.isObject()),
                field(token, progress != null),
                progress);
    }

    private static Field field(JsonValue value, boolean valid) {
        return value.isMissing() ? Field.ABSENT : valid ? Field.VALID : Field.INVALID;
    }

    McpRequest parse(Serve serve) {
        String method = body.get("method").asString("");
        var params = body.get("params");
        var arguments = params.get("arguments");
        boolean prompt = "prompts/get".equals(method);
        boolean cancellation = "notifications/cancelled".equals(method);
        Map<String, String> promptArguments = new LinkedHashMap<>();
        var tool = prompt ? JsonValue.MISSING : arguments;
        Integer limit = integer(tool.get("limit"), Integer::valueOf);
        Integer offset = integer(tool.get("offset"), Integer::valueOf);
        String error = prompt ? promptError(arguments, promptArguments) : toolError(tool, limit, offset);
        return new McpRequest(
                McpProtocol.JSONRPC_VERSION,
                method,
                id().isNull(),
                params.get("protocolVersion").asString(""),
                params.get("name").asString(""),
                tool.get("query").asString(null),
                limit,
                tool.get("id").asString(null),
                Set.copyOf(tool.names()),
                error,
                tool.get("scanId").asString(null),
                offset,
                serve.era(),
                serve.progressToken(),
                "tools/call".equals(method) ? requestKey(id()) : null,
                cancellation ? requestKey(params.get("requestId")) : null,
                cancellation ? params.get("reason").asString(null) : null,
                promptArguments);
    }

    private static String promptError(JsonValue arguments, Map<String, String> values) {
        if (arguments.isNull()) return null;
        if (!arguments.isObject()) return McpProtocol.PROMPT_ARGUMENTS_OBJECT_MESSAGE;
        for (String name : arguments.names()) {
            var value = arguments.get(name);
            if (!value.isString()) return McpProtocol.invalidArgumentTypeMessage(name, "a string");
            values.put(name, value.asString(""));
        }
        return null;
    }

    private static String toolError(JsonValue arguments, Integer limit, Integer offset) {
        if (arguments.isMissing()) return null;
        if (!arguments.isObject()) return McpProtocol.ARGUMENTS_OBJECT_MESSAGE;
        for (String name : new String[] {"query", "id"}) {
            if (!arguments.get(name).isMissing() && !arguments.get(name).isString())
                return McpProtocol.invalidArgumentTypeMessage(name, "a string");
        }
        if (!arguments.get("limit").isMissing() && limit == null)
            return McpProtocol.invalidArgumentTypeMessage("limit", "an integer");
        if (limit != null && limit < 1) return McpProtocol.invalidArgumentMinimumMessage("limit", 1);
        if (!arguments.get("scanId").isMissing() && !arguments.get("scanId").isString())
            return McpProtocol.invalidArgumentTypeMessage("scanId", "a string");
        if (!arguments.get("offset").isMissing() && offset == null)
            return McpProtocol.invalidArgumentTypeMessage("offset", "an integer");
        if (offset != null && offset < 0) return McpProtocol.invalidArgumentMinimumMessage("offset", 0);
        return null;
    }

    /** Match whole, non-zero floating ids only below 2^53, as in the other bindings. */
    private static String requestKey(JsonValue id) {
        if (id.isString()) return McpRequestKey.text(id.asString(""));
        if (!id.isNumber()) return null;
        if (shape(id) == IdShape.INTEGER) {
            // Avoid quadratic decimal conversion beyond the other codecs' 1000-digit number limit.
            String number = id.toJson();
            return number.length() > 1000 ? "integer:" + number : McpRequestKey.number(new BigDecimal(number));
        }
        double value = id.asDouble(0);
        if (value == 0 || value != Math.rint(value) || Math.abs(value) >= 0x1.0p53) return null;
        return McpRequestKey.number(BigDecimal.valueOf((long) value));
    }
}
