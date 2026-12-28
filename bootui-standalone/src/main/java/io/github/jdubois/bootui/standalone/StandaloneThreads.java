package io.github.jdubois.bootui.standalone;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.core.dto.PanelDto;
import io.github.jdubois.bootui.core.dto.ThreadObservationReport;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.threads.ThreadAnalysisException;
import io.github.jdubois.bootui.engine.threads.ThreadAnalysisService;
import io.github.jdubois.bootui.engine.threads.ThreadCaptureSettings;
import io.github.jdubois.bootui.engine.threads.ThreadDumpService;
import io.github.jdubois.bootui.spi.McpPanelPolicy;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One acquisition gate and one retained investigation store per standalone listener. */
final class StandaloneThreads implements AutoCloseable {
    private final ThreadDumpService dumps;
    private final ThreadAnalysisService analysis;

    StandaloneThreads(StandaloneSettings config, RunIdentity run, BooleanSupplier lowFootprint) {
        var source = config.source();
        var defaults = ThreadCaptureSettings.defaults();
        var settings = new ThreadCaptureSettings(
                source.integer("bootui.threads.max-threads", defaults.maxThreads()),
                source.integer("bootui.threads.max-stack-depth", defaults.maxStackDepth()),
                source.integer("bootui.threads.max-owned-locks", defaults.maxOwnedLocks()),
                source.longValue("bootui.threads.capture-deadline-millis", defaults.captureDeadlineMillis()),
                source.flag("bootui.threads.include-synchronizers", defaults.includeSynchronizers()),
                source.integer("bootui.threads.max-captures", defaults.maxCaptures()),
                source.longValue("bootui.threads.max-retained-bytes", defaults.maxRetainedBytes()),
                source.longValue("bootui.threads.max-capture-bytes", defaults.maxCaptureBytes()),
                source.longValue("bootui.threads.ttl-millis", defaults.ttlMillis()),
                source.integer("bootui.threads.observation-samples", defaults.observationSamples()),
                source.longValue("bootui.threads.observation-interval-millis", defaults.observationIntervalMillis()));
        dumps = new ThreadDumpService(config, settings);
        var panel = config.manifest().panels().stream()
                .filter(p -> p.id().equals("threads"))
                .findFirst()
                .orElseThrow();
        analysis = new ThreadAnalysisService(dumps, settings, run, config, new ThreadPolicy(panel), lowFootprint);
    }

    ThreadDumpService dumps() {
        return dumps;
    }

    ThreadAnalysisService analysis() {
        return analysis;
    }

    Object handle(StandaloneRequest request) {
        String path = request.path();
        boolean get = request.method().equals("GET");
        if (!get && !request.method().equals("POST")) return null;
        if (get && path.equals("/threads")) {
            return dumps.report(
                    request.param("q"),
                    request.param("state"),
                    request.integer("offset"),
                    request.integer("limit"),
                    request.flag("includeBootUi", true));
        }
        if (!get && path.equals("/threads/download")) {
            String text = dumps.rawDump();
            return text == null
                    ? null
                    : new StandaloneRequest.Download(
                            "thread-dump.txt", "text/plain; charset=utf-8", text.getBytes(UTF_8));
        }
        if (path.equals("/threads/captures")) {
            return get ? analysis.list(request.integer("limit")) : analysis.capture();
        }
        if (!get && path.equals("/threads/captures/clear")) {
            return Map.of("clearedCaptures", analysis.clear());
        }
        if (!get && path.equals("/threads/observations")) {
            return observe(request);
        }
        if (!path.startsWith("/threads/")) return null;
        // Keep empty and extra segments distinct from the shorter, valid routes.
        String[] parts = path.split("/", 7);
        if (parts.length < 4 || parts[3].isEmpty()) return null;
        String id = parts[3];
        if (parts[2].equals("observations")) {
            if (get && parts.length == 4) {
                return analysis.observation(
                        id, request.integer("offset"), request.integer("limit"), request.flag("includeBootUi", true));
            }
            if (!get && parts.length == 5 && parts[4].equals("cancel")) {
                return analysis.cancel(id, request.flag("includeBootUi", true));
            }
            return null;
        }
        if (!parts[2].equals("captures")) return null;
        if (!get && parts.length == 5 && parts[4].equals("export")) {
            var artifact = analysis.export(id);
            return new StandaloneRequest.Download(
                    "bootui-thread-capture-" + artifact.capture().id() + ".json",
                    "application/json",
                    StandaloneJson.encode(artifact));
        }
        return get ? readCapture(request, id, parts) : null;
    }

    private Object readCapture(StandaloneRequest request, String id, String[] parts) {
        if (parts.length == 4 || (parts.length == 5 && parts[4].equals("contention"))) {
            return analysis.analysis(id, request.integer("offset"), request.integer("limit"));
        }
        if (parts.length == 5 && parts[4].equals("threads")) {
            return analysis.threads(
                    id,
                    request.param("q"),
                    request.param("state"),
                    request.param("sort"),
                    request.param("direction"),
                    request.integer("offset"),
                    request.integer("limit"),
                    request.flag("includeBootUi", true));
        }
        if (parts.length != 6 || parts[5].isEmpty()) return null;
        String observationId = parts[5];
        if (parts[4].equals("locks")) {
            return analysis.lock(id, observationId, request.integer("offset"), request.integer("limit"));
        }
        if (!parts[4].equals("threads")) return null;
        if (!observationId.startsWith(id + ":")) {
            throw new ThreadAnalysisException(400, "Thread observation does not belong to this capture.");
        }
        return analysis.thread(observationId);
    }

    private ThreadObservationReport observe(StandaloneRequest request) {
        boolean includeBootUi = request.flag("includeBootUi", true);
        String body = request.body();
        if (body == null || body.isEmpty()) return analysis.observe(null, null, includeBootUi);
        JsonValue input = JsonValue.parseStrict(body);
        if (!input.isObject() || !Set.of("samples", "intervalMillis").containsAll(input.names())) {
            throw new IllegalArgumentException(
                    "Expected an observation object with optional samples and intervalMillis.");
        }
        return analysis.observe(
                integer(input, "samples", Integer::valueOf),
                integer(input, "intervalMillis", Long::valueOf),
                includeBootUi);
    }

    private static <T extends Number> T integer(JsonValue input, String key, Function<String, T> parse) {
        JsonValue value = input.get(key);
        if (value.isMissing() || value.isNull()) return null;
        if (!value.isNumber()) throw new IllegalArgumentException(key + " must be an integer.");
        // JsonValue's numeric accessors narrow and truncate. Parse the original token instead.
        try {
            return parse.apply(value.asDisplayText());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " must be an integer.", ex);
        }
    }

    @Override
    public void close() {
        analysis.close();
    }

    // Observation workers recheck policy outside HTTP dispatch, using the listener's startup settings.
    private record ThreadPolicy(PanelDto panel) implements McpPanelPolicy {
        @Override
        public boolean isEnabled(String panelId) {
            return panel.enabled();
        }

        @Override
        public String disabledReason(String panelId) {
            return "Panel is disabled via bootui.panels.threads.enabled=false";
        }

        @Override
        public boolean isReadOnly(String panelId) {
            return panel.readOnly();
        }

        @Override
        public String readOnlyReason(String panelId) {
            return panel.readOnlyReason();
        }
    }
}
