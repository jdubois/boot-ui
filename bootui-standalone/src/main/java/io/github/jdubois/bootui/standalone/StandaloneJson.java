package io.github.jdubois.bootui.standalone;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.StringJoiner;

/** Only the immutable record, list and scalar shapes returned by the standalone shell. */
final class StandaloneJson {
    private static final String HEX = "0123456789ABCDEF";

    private StandaloneJson() {}

    static byte[] encode(Record record) {
        return json(record).getBytes(StandardCharsets.UTF_8);
    }

    private static String json(Object value) {
        if (value == null || value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return String.valueOf(value);
        }
        if (value instanceof String text) return quote(text);
        if (value instanceof List<?> items) {
            var array = new StringJoiner(",", "[", "]");
            items.forEach(item -> array.add(json(item)));
            return array.toString();
        }
        if (!(value instanceof Record record)) {
            throw new IllegalArgumentException(
                    "Unsupported standalone response type: " + value.getClass().getName());
        }
        var object = new StringJoiner(",", "{", "}");
        for (var component : record.getClass().getRecordComponents()) {
            try {
                object.add(quote(component.getName()) + ":"
                        + json(component.getAccessor().invoke(record)));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("Cannot serialize " + component.getName(), ex);
            }
        }
        return object.toString();
    }

    private static String quote(String text) {
        var out = new StringBuilder(text.length() + 2).append('"');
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
        return out.append('"').toString();
    }
}
