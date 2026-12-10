package io.github.jdubois.bootui.engine.vulnerabilities;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A strict, dependency-free JSON tree codec for the CycloneDX VEX file, keeping the engine free of a JSON library.
 *
 * <p>Objects keep their key order and numbers keep their source text, so fields BootUI does not manage survive a
 * rewrite unchanged apart from whitespace. Duplicate keys, trailing content, and excessive nesting are rejected.
 */
final class VexJson {

    private static final int MAX_DEPTH = 64;

    /** A JSON number kept as its validated source text. */
    record JsonNumber(String text) {}

    static final class SyntaxException extends Exception {
        SyntaxException(String message) {
            super(message);
        }
    }

    private final String text;
    private final boolean allowDuplicateKeys;
    private int position;

    private VexJson(String text, boolean allowDuplicateKeys) {
        this.text = text;
        this.allowDuplicateKeys = allowDuplicateKeys;
    }

    static Object parse(String text) throws SyntaxException {
        return parse(text, false);
    }

    static Object parseLenient(String text) throws SyntaxException {
        return parse(text, true);
    }

    private static Object parse(String text, boolean allowDuplicateKeys) throws SyntaxException {
        if (text == null) {
            throw new SyntaxException("unexpected end of document at offset 0");
        }
        VexJson parser = new VexJson(text, allowDuplicateKeys);
        parser.skipWhitespace();
        Object value = parser.value(0);
        parser.skipWhitespace();
        if (parser.position != text.length()) {
            throw parser.error("unexpected content after the document");
        }
        return value;
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0);
        return out.append('\n').toString();
    }

    static String writeCompact(Object value) {
        StringBuilder out = new StringBuilder();
        writeCompact(out, value);
        return out.toString();
    }

    private Object value(int depth) throws SyntaxException {
        if (depth > MAX_DEPTH) {
            throw error("nesting is too deep");
        }
        if (position >= text.length()) {
            throw error("unexpected end of document");
        }
        char current = text.charAt(position);
        return switch (current) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> string();
            case 't' -> literal("true", Boolean.TRUE);
            case 'f' -> literal("false", Boolean.FALSE);
            case 'n' -> literal("null", null);
            default -> {
                if (current == '-' || (current >= '0' && current <= '9')) {
                    yield number();
                }
                throw error("unexpected character");
            }
        };
    }

    private Map<String, Object> object(int depth) throws SyntaxException {
        position++;
        Map<String, Object> object = new LinkedHashMap<>();
        skipWhitespace();
        if (consume('}')) {
            return object;
        }
        while (true) {
            skipWhitespace();
            if (position >= text.length() || text.charAt(position) != '"') {
                throw error("expected an object key");
            }
            String key = string();
            skipWhitespace();
            expect(':');
            skipWhitespace();
            if (!allowDuplicateKeys && object.containsKey(key)) {
                throw error("duplicate object key");
            }
            object.put(key, value(depth + 1));
            skipWhitespace();
            if (consume('}')) {
                return object;
            }
            expect(',');
        }
    }

    private List<Object> array(int depth) throws SyntaxException {
        position++;
        List<Object> array = new ArrayList<>();
        skipWhitespace();
        if (consume(']')) {
            return array;
        }
        while (true) {
            skipWhitespace();
            array.add(value(depth + 1));
            skipWhitespace();
            if (consume(']')) {
                return array;
            }
            expect(',');
        }
    }

    private String string() throws SyntaxException {
        position++;
        StringBuilder out = new StringBuilder();
        while (position < text.length()) {
            char current = text.charAt(position++);
            if (current == '"') {
                return out.toString();
            }
            if (current < 0x20) {
                throw error("unescaped control character in a string");
            }
            if (current != '\\') {
                out.append(current);
                continue;
            }
            if (position >= text.length()) {
                break;
            }
            char escape = text.charAt(position++);
            switch (escape) {
                case '"', '\\', '/' -> out.append(escape);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (position + 4 > text.length()) {
                        throw error("incomplete unicode escape");
                    }
                    try {
                        out.append((char) Integer.parseInt(text.substring(position, position + 4), 16));
                    } catch (NumberFormatException e) {
                        throw error("invalid unicode escape");
                    }
                    position += 4;
                }
                default -> throw error("invalid escape");
            }
        }
        throw error("unterminated string");
    }

    private JsonNumber number() throws SyntaxException {
        int start = position;
        consume('-');
        if (consume('0')) {
            // A leading zero is followed by a fraction, an exponent, or nothing.
        } else if (!digits()) {
            throw error("invalid number");
        }
        if (consume('.') && !digits()) {
            throw error("invalid number");
        }
        if (consume('e') || consume('E')) {
            if (!consume('+')) {
                consume('-');
            }
            if (!digits()) {
                throw error("invalid number");
            }
        }
        return new JsonNumber(text.substring(start, position));
    }

    private boolean digits() {
        int start = position;
        while (position < text.length() && text.charAt(position) >= '0' && text.charAt(position) <= '9') {
            position++;
        }
        return position > start;
    }

    private Object literal(String literal, Object value) throws SyntaxException {
        if (!text.startsWith(literal, position)) {
            throw error("unexpected character");
        }
        position += literal.length();
        return value;
    }

    private boolean consume(char expected) {
        if (position < text.length() && text.charAt(position) == expected) {
            position++;
            return true;
        }
        return false;
    }

    private void expect(char expected) throws SyntaxException {
        if (!consume(expected)) {
            throw error("expected '" + expected + "'");
        }
    }

    private void skipWhitespace() {
        while (position < text.length()) {
            char current = text.charAt(position);
            if (current != ' ' && current != '\t' && current != '\n' && current != '\r') {
                return;
            }
            position++;
        }
    }

    private SyntaxException error(String message) {
        return new SyntaxException(message + " at offset " + position);
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder out, Object value, int indent) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String string) {
            writeString(out, string);
        } else if (value instanceof JsonNumber number) {
            out.append(number.text());
        } else if (value instanceof Boolean bool) {
            out.append(bool);
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                out.append(first ? "\n" : ",\n");
                first = false;
                indent(out, indent + 1);
                writeString(out, entry.getKey());
                out.append(": ");
                write(out, entry.getValue(), indent + 1);
            }
            out.append('\n');
            indent(out, indent);
            out.append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                out.append("[]");
                return;
            }
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                out.append(first ? "\n" : ",\n");
                first = false;
                indent(out, indent + 1);
                write(out, item, indent + 1);
            }
            out.append('\n');
            indent(out, indent);
            out.append(']');
        } else {
            throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass());
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeCompact(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String string) {
            writeString(out, string);
        } else if (value instanceof JsonNumber number) {
            out.append(number.text());
        } else if (value instanceof Boolean bool) {
            out.append(bool);
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(out, entry.getKey());
                out.append(':');
                writeCompact(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeCompact(out, item);
            }
            out.append(']');
        } else {
            throw new IllegalArgumentException("Unsupported JSON value: " + value.getClass());
        }
    }

    private static void indent(StringBuilder out, int indent) {
        out.append("  ".repeat(indent));
    }

    private static void writeString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            switch (current) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    boolean pairedSurrogate = Character.isHighSurrogate(current)
                                    && i + 1 < value.length()
                                    && Character.isLowSurrogate(value.charAt(i + 1))
                            || Character.isLowSurrogate(current)
                                    && i > 0
                                    && Character.isHighSurrogate(value.charAt(i - 1));
                    if (current < 0x20 || (Character.isSurrogate(current) && !pairedSurrogate)) {
                        out.append(String.format("\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        out.append('"');
    }
}
