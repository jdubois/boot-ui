package io.github.jdubois.bootui.autoconfigure.spring;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringBootVersion;

/** Individually verified Boot 4 migrations, gated by consumer Spring Boot (major, minor) version. */
final class SpringMigrationProperties {
    static final Map<String, String> ENTRIES = entriesFor(SpringBootVersion.getVersion());

    private SpringMigrationProperties() {}

    static Map<String, String> entriesFor(String bootVersion) {
        Map<String, String> result = new LinkedHashMap<>();
        renamed(
                result,
                "server.error.",
                "spring.web.error.",
                "include-binding-errors",
                "include-exception",
                "include-message",
                "include-path",
                "include-stacktrace",
                "path",
                "whitelabel.enabled");
        // encoding.mapping remains live under server.servlet.encoding.
        renamed(
                result,
                "server.servlet.encoding.",
                "spring.servlet.encoding.",
                "charset",
                "enabled",
                "force",
                "force-request",
                "force-response");
        renamed(
                result,
                "spring.http.client.",
                "spring.http.clients.",
                "connect-timeout",
                "read-timeout",
                "redirects",
                "ssl.bundle");
        renamed(
                result,
                "spring.http.reactiveclient.",
                "spring.http.clients.",
                "connect-timeout",
                "read-timeout",
                "redirects",
                "ssl.bundle");
        result.put("spring.http.client.factory", "renamed to spring.http.clients.imperative.factory");
        result.put("spring.http.reactiveclient.connector", "renamed to spring.http.clients.reactive.connector");
        renamed(result, "spring.codec.", "spring.http.codecs.", "max-in-memory-size", "log-request-details");
        // Spring Data auto-index, field-naming, gridfs and representation settings are NOT connection renames.
        renamed(
                result,
                "spring.data.mongodb.",
                "spring.mongodb.",
                "additional-hosts",
                "authentication-database",
                "database",
                "host",
                "password",
                "port",
                "protocol",
                "replica-set-name",
                "ssl.bundle",
                "ssl.enabled",
                "uri",
                "username");
        result.put("spring.data.mongodb.uuid-representation", "renamed to spring.mongodb.representation.uuid");
        result.put("management.tracing.enabled", "renamed to management.tracing.export.enabled");
        renamed(
                result,
                "spring.session.redis.",
                "spring.session.data.redis.",
                "cleanup-cron",
                "configure-action",
                "flush-mode",
                "namespace",
                "repository-type",
                "save-mode");
        for (String key : new String[] {"threads.io", "threads.worker", "accesslog.enabled", "buffer-size"})
            result.put("server.undertow." + key, "Boot 4 removed Undertow support");
        result.put(
                "spring.session.mongodb.collection-name",
                "Boot MongoDB session auto-configuration was removed; review org.mongodb:mongodb-spring-session");
        // Observability exporters: Boot 4.0 moved OTLP/OpenTelemetry/Brave/Zipkin keys. OTLP metrics keys are live.
        String[] otlp = {"compression", "connect-timeout", "endpoint", "headers", "timeout", "transport"};
        renamed(result, "management.otlp.logging.", "management.opentelemetry.logging.export.otlp.", otlp);
        result.put("management.otlp.logging.export.enabled", "renamed to management.logging.export.otlp.enabled");
        renamed(result, "management.otlp.tracing.", "management.opentelemetry.tracing.export.otlp.", otlp);
        result.put("management.otlp.tracing.export.enabled", "renamed to management.tracing.export.otlp.enabled");
        renamed(
                result,
                "management.tracing.opentelemetry.export.",
                "management.opentelemetry.tracing.export.",
                "include-unsampled",
                "max-batch-size",
                "max-queue-size",
                "schedule-delay",
                "timeout");
        result.put(
                "management.tracing.brave.span-joining-supported",
                "renamed to management.brave.tracing.span-joining-supported");
        result.put("management.zipkin.tracing.export.enabled", "renamed to management.tracing.export.zipkin.enabled");
        result.put("management.wavefront", "Boot 4 removed Wavefront support (end-of-life)");
        result.put("management.health.mongo.enabled", "renamed to management.health.mongodb.enabled");
        renamed(
                result,
                "management.metrics.mongo.",
                "management.metrics.mongodb.",
                "command.enabled",
                "connectionpool.enabled");
        result.put("server.use-forward-headers", "replaced by server.forward-headers-strategy");
        // Spring AMQP and Kafka retry moved from Spring Retry to Framework core retry.
        for (String scope : new String[] {"listener.simple", "listener.direct", "template"})
            result.put(
                    "spring.rabbitmq." + scope + ".retry.max-attempts",
                    "replaced by spring.rabbitmq." + scope
                            + ".retry.max-retries, which counts retries after the first attempt; review the value");
        result.put(
                "spring.kafka.retry.topic.backoff.random",
                "replaced by spring.kafka.retry.topic.backoff.jitter, a Duration rather than a boolean");
        result.put(
                "spring.jackson.generator",
                "removed with Jackson 3; JSON write features moved to spring.jackson.json.write, others need a JsonMapperBuilderCustomizer");
        result.put(
                "spring.jackson.parser",
                "removed with Jackson 3; JSON read features moved to spring.jackson.json.read, others need a JsonMapperBuilderCustomizer");
        result.put(
                "spring.jackson2",
                "deprecated Jackson 2 migration bridge (removal planned for Boot 4.3); migrate to spring.jackson");
        for (String template : new String[] {"thymeleaf", "freemarker", "mustache", "groovy.template"})
            result.put(
                    "spring." + template + ".enabled",
                    "removed; to opt out, exclude the auto-configuration or depend on the template engine directly");
        result.put(
                "spring.neo4j.pool.metrics-enabled",
                "removed; restrict metrics with management.metrics.enable instead");
        result.put(
                "spring.data.jpa.query.native.parser",
                "removed in Spring Data JPA 4.0; configure a QueryEnhancerSelector bean instead");

        if (isBootAtLeast(bootVersion, 4, 1)) {
            result.put(
                    "spring.data.redis.lettuce.cluster.refresh.adaptive",
                    "removed in Boot 4.1; all adaptive refresh triggers are enabled by default");
            result.put(
                    "spring.devtools.livereload.enabled",
                    "deprecated in Boot 4.1; DevTools LiveReload support is deprecated for removal");
            result.put(
                    "spring.devtools.livereload.port",
                    "deprecated in Boot 4.1; DevTools LiveReload support is deprecated for removal");
        }

        if (isBootAtLeast(bootVersion, 4, 2)) {
            result.put(
                    "server.use-forward-headers",
                    "replaced by server.request.header.forwarded.strategy (use web-server instead of native)");
            result.put(
                    "server.forward-headers-strategy",
                    "deprecated in Boot 4.2; replaced by server.request.header.forwarded.strategy (use web-server instead of native)");
            result.put(
                    "spring.mvc.pathmatch.matching-strategy",
                    "deprecated in Boot 4.2; path matching is no longer configurable");
            result.put(
                    "server.tomcat.use-relative-redirects", "renamed to server.tomcat.servlet.use-relative-redirects");
            result.put(
                    "spring.dao.exceptiontranslation.enabled",
                    "replaced by spring.persistence.exceptiontranslation.enabled");
        }
        // On Boot < 4.2, JDBC still reads spring.dao.exceptiontranslation.enabled; Jackson stream read/write maps
        // remain live.
        return Collections.unmodifiableMap(result);
    }

    static boolean isBootAtLeast(String bootVersion, int major, int minor) {
        if (bootVersion == null) {
            return false;
        }
        String trimmed = bootVersion.trim();
        int dot = trimmed.indexOf('.');
        if (dot <= 0 || dot + 1 >= trimmed.length()) {
            return false;
        }
        int minorEnd = dot + 1;
        while (minorEnd < trimmed.length() && Character.isDigit(trimmed.charAt(minorEnd))) {
            minorEnd++;
        }
        if (minorEnd == dot + 1) {
            return false;
        }
        try {
            int parsedMajor = Integer.parseInt(trimmed.substring(0, dot));
            int parsedMinor = Integer.parseInt(trimmed.substring(dot + 1, minorEnd));
            return parsedMajor >= 0
                    && parsedMinor >= 0
                    && (parsedMajor > major || (parsedMajor == major && parsedMinor >= minor));
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static void renamed(Map<String, String> result, String oldPrefix, String newPrefix, String... keys) {
        for (String key : keys) result.put(oldPrefix + key, "renamed to " + newPrefix + key);
    }
}
