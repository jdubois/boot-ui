package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.engine.mcp.McpLowFootprint;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Encodes standalone diagnostic DTOs without adding a JSON library to the host application. */
final class StandaloneJson {
    private static final String HEX = "0123456789ABCDEF";

    private StandaloneJson() {}

    /** Parse the original token: JsonValue's numeric accessors truncate fractions and narrow overflows. */
    static <T extends Number> T integer(JsonValue value, Function<String, T> parse) {
        if (!value.isNumber() || value.toJson().length() > 20) return null;
        try {
            return parse.apply(value.toJson());
        } catch (NumberFormatException fractionalOrOverflow) {
            return null;
        }
    }

    static byte[] encode(Object value) {
        return stringify(value).getBytes(StandardCharsets.UTF_8);
    }

    static String stringify(Object value) {
        var out = new StringBuilder();
        append(out, value);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value instanceof JsonValue json) {
            out.append(json.toJson());
            return;
        }
        if (value instanceof McpLowFootprint.Result result) {
            append(out, withFootprint(result));
            return;
        }
        if (value == null || value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            out.append(value);
            return;
        }
        if (value instanceof Double number) {
            if (Double.isFinite(number)) out.append(number);
            else quote(out, number.toString());
            return;
        }
        if (value instanceof String text) {
            quote(out, text);
            return;
        }
        if (value instanceof Instant timestamp) {
            quote(out, timestamp.toString());
            return;
        }
        if (value instanceof Enum<?> item) {
            quote(out, item.name());
            return;
        }
        if (value instanceof List<?> items) {
            out.append('[');
            boolean first = true;
            for (var item : items) {
                if (!first) out.append(',');
                append(out, item);
                first = false;
            }
            out.append(']');
            return;
        }
        if (value instanceof Map<?, ?> entries) {
            out.append('{');
            boolean first = true;
            for (var entry : entries.entrySet()) {
                if (!first) out.append(',');
                quote(out, entry.getKey().toString());
                append(out.append(':'), entry.getValue());
                first = false;
            }
            out.append('}');
            return;
        }
        if (!(value instanceof Record record)) {
            throw new IllegalStateException(
                    "Unsupported standalone response type: " + value.getClass().getName());
        }
        out.append('{');
        boolean first = true;
        for (var component : record.getClass().getRecordComponents()) {
            if (!first) out.append(',');
            quote(out, component.getName());
            append(out.append(':'), read(record, component));
            first = false;
        }
        out.append('}');
    }

    private static Object read(Record record, RecordComponent component) {
        try {
            return component.getAccessor().invoke(record);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot serialize " + component.getName(), ex);
        }
    }

    private static Map<String, Object> withFootprint(McpLowFootprint.Result result) {
        var fields = new LinkedHashMap<String, Object>();
        if (result.payload() instanceof Record record) {
            for (var component : record.getClass().getRecordComponents()) {
                fields.put(component.getName(), read(record, component));
            }
        } else if (result.payload() instanceof Map<?, ?> map) {
            map.forEach((k, v) -> fields.put(k.toString(), v));
        } else {
            throw new IllegalStateException("A low-footprint tool payload must be a JSON object");
        }
        fields.put("lowFootprint", result.lowFootprint());
        if (result.capturePaused()) fields.replace("capturing", false);
        return fields;
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"', '\\' -> out.append('\\').append(c);
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    // Match the UTF-8 Jackson writer, including escaped UTF-16 surrogate pairs.
                    if (c < 0x20 || Character.isSurrogate(c)) {
                        out.append("\\u");
                        for (int shift = 12; shift >= 0; shift -= 4) out.append(HEX.charAt((c >> shift) & 15));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
