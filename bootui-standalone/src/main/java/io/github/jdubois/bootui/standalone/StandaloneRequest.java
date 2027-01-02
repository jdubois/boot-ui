package io.github.jdubois.bootui.standalone;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

record StandaloneRequest(String method, String path, Map<String, List<String>> parameters, String body) {
    private static final int MAX_BODY = 16 * 1024;

    record Download(String filename, String contentType, byte[] bytes) {}

    static StandaloneRequest read(HttpExchange exchange, String route) throws IOException {
        String method = exchange.getRequestMethod();
        String body = "";
        if (method.equals("POST") || method.equals("DELETE")) {
            byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) throw new IllegalArgumentException("Request body exceeds 16 KiB.");
            try {
                body = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException ex) {
                throw new IllegalArgumentException("Expected a UTF-8 request body.", ex);
            }
        }
        return new StandaloneRequest(
                method.equals("HEAD") ? "GET" : method,
                route,
                parse(exchange.getRequestURI().getRawQuery()),
                body);
    }

    static Map<String, List<String>> parse(String encoded) {
        if (encoded == null || encoded.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String, List<String>>();
        for (String pair : encoded.split("&")) {
            int split = pair.indexOf('=');
            String key = split < 0 ? pair : pair.substring(0, split);
            String value = split < 0 ? "" : pair.substring(split + 1);
            try {
                result.computeIfAbsent(URLDecoder.decode(key, UTF_8), ignored -> new ArrayList<>())
                        .add(URLDecoder.decode(value, UTF_8));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid form or query encoding.", ex);
            }
        }
        return result;
    }

    String param(String key) {
        var values = parameters.get(key);
        if (values == null) return null;
        if (values.size() != 1) throw new IllegalArgumentException("Expected a single value for " + key + ".");
        return values.get(0);
    }

    Integer integer(String key) {
        String value = param(key);
        if (value == null) return null;
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + key + ".", ex);
        }
    }

    Long longValue(String key) {
        String value = param(key);
        if (value == null) return null;
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + key + ".", ex);
        }
    }

    boolean flag(String key, boolean fallback) {
        String value = param(key);
        if (value == null) return fallback;
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IllegalArgumentException(key + " must be true or false.");
    }

    boolean booleanBody(String key) {
        var value = JsonValue.parseStrict(body).get(key);
        if (!value.isBoolean()) throw new IllegalArgumentException(key + " must be a boolean.");
        return value.asBoolean(false);
    }
}
