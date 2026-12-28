package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.safety.BootUiInternalMount.isUnder;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import io.github.jdubois.bootui.client.JsonParseException;
import io.github.jdubois.bootui.core.BootUiInfo;
import io.github.jdubois.bootui.core.dto.ActivationStatus;
import io.github.jdubois.bootui.core.dto.OverviewDto;
import io.github.jdubois.bootui.engine.action.ActionBusyException;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.cli.CliToolResponse;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.BootUiSecurityHeaders;
import io.github.jdubois.bootui.engine.safety.GatewayTrust;
import io.github.jdubois.bootui.engine.safety.LocalhostGuard;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardConfig;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.engine.support.BootUiShell;
import io.github.jdubois.bootui.engine.threads.ThreadAnalysisException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class StandaloneHandler implements HttpHandler, AutoCloseable {
    private static final LocalhostGuard GUARD = new LocalhostGuard();
    private static final LocalhostGuardConfig LOOPBACK =
            new LocalhostGuardConfig(false, List.of(), List.of(), GatewayTrust.OFF, false, Set.of());
    private static final String JSON = "application/json";
    private static final String ROOT = "META-INF/resources/bootui/";
    private static final Pattern ASSET = Pattern.compile(
            "assets/[A-Za-z0-9_-]+\\.(js|css|woff2|svg|png)|bootui-theme\\.css|favicon\\.(ico|svg)|apple-touch-icon(-precomposed)?\\.png");
    private static final Pattern SPA_PATH = Pattern.compile("[A-Za-z0-9_/-]*");
    private static final Map<String, String> TYPES = Map.of(
            "js",
            "text/javascript",
            "css",
            "text/css",
            "woff2",
            "font/woff2",
            "svg",
            "image/svg+xml",
            "png",
            "image/png",
            "ico",
            "image/x-icon");
    private final StandaloneSettings settings;
    private final byte[] shell;
    private final RunIdentity run;
    private final Map<String, byte[]> reads;
    private final StandaloneDiagnostics diagnostics;
    private final StandaloneTools tools;

    StandaloneHandler(StandaloneSettings settings, StandaloneHttp http) throws IOException {
        this.settings = settings;
        String base = settings.path() + "/";
        try (var in = BootUi.class.getClassLoader().getResourceAsStream(BootUiShell.INDEX_LOCATION)) {
            if (in == null) throw new IOException("Missing packaged BootUI index.html");
            shell = BootUiShell.injectRuntimePaths(new String(in.readAllBytes(), UTF_8), base, settings.apiPath(), base)
                    .getBytes(UTF_8);
        }
        run = RunIdentity.start();
        var overview = new OverviewDto(
                BootUiInfo.VERSION,
                settings.applicationName(),
                "Plain Java",
                null,
                Runtime.version().toString(),
                System.getProperty("java.vendor"),
                List.of(),
                List.of(),
                "NONE",
                null,
                null,
                "",
                null,
                new ActivationStatus(true, true, "Explicit standalone opt-in", List.of()),
                null,
                run.toDto());
        reads = Map.of(
                "/panels", StandaloneJson.encode(settings.manifest()), "/overview", StandaloneJson.encode(overview));
        diagnostics = new StandaloneDiagnostics(settings, run, http);
        boolean initialized = false;
        try {
            tools = new StandaloneTools(settings, diagnostics.tools(settings, overview), overview.frameworkName());
            initialized = true;
        } finally {
            if (!initialized) diagnostics.close();
        }
    }

    RunIdentity run() {
        return run;
    }

    boolean cliEnabled() {
        return tools.cli().enabled();
    }

    boolean mcpEnabled() {
        return tools.status().enabled();
    }

    @Override
    public void close() {
        try {
            tools.close();
        } finally {
            diagnostics.close();
        }
    }

    static boolean isFile(String relative) {
        return relative.equals("index.html") || ASSET.matcher(relative).matches();
    }

    static LocalhostGuardDecision decide(String method, String peer, Headers headers) {
        var request = new LocalhostGuardRequest(
                method,
                peer,
                headers.getFirst("Host"),
                joined(headers, "Origin"),
                joined(headers, "Sec-Fetch-Site"),
                "http",
                headers.getOrDefault("Host", List.of()).size() <= 1);
        return GUARD.decide(request, LOOPBACK);
    }

    private static String joined(Headers headers, String key) {
        var values = headers.get(key);
        return values == null ? null : String.join(",", values);
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            var decision = decide(
                    method, exchange.getRemoteAddress().getAddress().getHostAddress(), exchange.getRequestHeaders());
            if (decision instanceof LocalhostGuardDecision.Reject denied) {
                error(exchange, 403, denied.message());
                return;
            }
            String path = exchange.getRequestURI().getRawPath();
            boolean read = method.equals("GET") || method.equals("HEAD");
            if (isUnder(path, settings.apiPath())) {
                serveApi(
                        exchange,
                        exchange.getRequestURI()
                                .getPath()
                                .substring(settings.apiPath().length()),
                        read);
            } else if (!isUnder(path, settings.path())) {
                error(exchange, 404, "Not found");
            } else if (!read) {
                methodNotAllowed(exchange);
            } else {
                String relative = path.equals(settings.path())
                        ? ""
                        : path.substring(settings.path().length() + 1);
                serveUi(exchange, relative);
            }
        }
    }

    private void serveApi(HttpExchange exchange, String route, boolean read) throws IOException {
        if (route.equals("/mcp")) {
            headers(exchange, 200, JSON);
            tools.rpc(exchange);
            return;
        }
        var panel =
                BootUiPanels.byApiPath(route).map(p -> settings.panel(p.id())).orElse(null);
        if (route.startsWith("/dismissed-rules/")) {
            panel = settings.panel(
                    route.startsWith("/dismissed-rules/MEM-") ? BootUiPanels.MEMORY : BootUiPanels.ARCHITECTURE);
        }
        boolean write = !read && !exchange.getRequestMethod().equals("OPTIONS");
        if (panel != null && (!panel.enabled() || (write && panel.readOnly()))) {
            String reason = panel.enabled() ? panel.readOnlyReason() : settings.disabledReason(panel.id());
            send(
                    exchange,
                    403,
                    JSON,
                    StandaloneJson.encode(new Denial("BootUI panel access denied", panel.id(), reason)));
            return;
        }
        if (panel != null && !panel.available()) {
            error(exchange, 404, "Not found");
            return;
        }
        byte[] body = reads.get(route);
        if (body != null) {
            if (read) send(exchange, 200, JSON, body);
            else methodNotAllowed(exchange);
            return;
        }
        Object answer;
        try {
            if (route.equals("/cli") || route.equals("/mcp-server")) {
                if (!read) {
                    methodNotAllowed(exchange);
                    return;
                }
                answer = route.equals("/cli") ? tools.cli().status() : tools.status();
            } else if (route.equals("/mcp-server/toggle") || route.startsWith("/cli/tools/")) {
                if (!exchange.getRequestMethod().equals("POST")) {
                    exchange.getResponseHeaders().set("Allow", "POST");
                    error(exchange, 405, "Method not allowed");
                    return;
                }
                var request = StandaloneRequest.read(exchange, route);
                var types = exchange.getRequestHeaders().get("Content-Type");
                boolean emptyCli =
                        route.startsWith("/cli/tools/") && request.body().isEmpty();
                if (types == null
                        ? !emptyCli
                        : types.size() != 1
                                || !JSON.equalsIgnoreCase(
                                        types.get(0).split(";", 2)[0].strip())) {
                    error(exchange, 415, "Expected application/json.");
                    return;
                }
                answer = route.equals("/mcp-server/toggle")
                        ? tools.toggle(request.booleanBody("enabled"))
                        : tools.invoke(route.substring("/cli/tools/".length()), request.body());
            } else {
                answer = diagnostics.handle(StandaloneRequest.read(exchange, route));
            }
        } catch (ActionBusyException busy) {
            send(exchange, 409, JSON, StandaloneJson.encode(busy.result()));
            return;
        } catch (AdvisorViolationException invalid) {
            error(exchange, invalid.status(), invalid.getMessage());
            return;
        } catch (ThreadAnalysisException invalid) {
            error(exchange, invalid.status(), invalid.getMessage());
            return;
        } catch (JsonParseException invalid) {
            error(exchange, 400, "Invalid JSON body.");
            return;
        } catch (IllegalArgumentException invalid) {
            if (route.equals("/memory/scan")) {
                send(exchange, 400, JSON, StandaloneJson.encode(Map.of("message", invalid.getMessage())));
            } else {
                error(exchange, 400, invalid.getMessage());
            }
            return;
        } catch (IllegalStateException failure) {
            System.getLogger(StandaloneHandler.class.getName())
                    .log(System.Logger.Level.ERROR, "BootUI diagnostic failed", failure);
            error(exchange, 500, "BootUI diagnostic failed. See the application log.");
            return;
        }
        if (answer instanceof CliToolResponse reply) {
            send(
                    exchange,
                    reply.status().code(),
                    JSON,
                    StandaloneJson.encode(reply.successful() ? reply.payload() : new Failure(reply.error())));
        } else if (answer instanceof StandaloneRequest.Download file) {
            attachment(exchange, file.filename());
            send(exchange, 200, file.contentType(), file.bytes());
        } else if (answer instanceof Path file) {
            streamHeapDump(exchange, file);
        } else if (answer == null) {
            error(exchange, 404, "Not found");
        } else {
            send(exchange, 200, JSON, StandaloneJson.encode(answer));
        }
    }

    private static void attachment(HttpExchange exchange, String filename) {
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + filename + "\"");
    }

    private void streamHeapDump(HttpExchange exchange, Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            error(exchange, 404, "Not found");
            return;
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            attachment(exchange, file.getFileName().toString());
            headers(exchange, 200, "application/octet-stream");
            if (exchange.getRequestMethod().equals("HEAD")) {
                exchange.sendResponseHeaders(200, -1);
            } else {
                exchange.sendResponseHeaders(200, 0);
                input.transferTo(exchange.getResponseBody());
            }
        }
    }

    private void serveUi(HttpExchange exchange, String relative) throws IOException {
        if (relative.equals("index.html")
                || (!isUnder(relative, "assets")
                        && !isUnder(relative, "api")
                        && SPA_PATH.matcher(relative).matches())) {
            send(exchange, 200, "text/html; charset=utf-8", shell);
            return;
        }
        if (ASSET.matcher(relative).matches()) {
            try (var in = BootUi.class.getClassLoader().getResourceAsStream(ROOT + relative)) {
                if (in != null) {
                    String type = TYPES.get(relative.substring(relative.lastIndexOf('.') + 1));
                    send(exchange, 200, type, in.readAllBytes());
                    return;
                }
            }
        }
        error(exchange, 404, "Not found");
    }

    private void methodNotAllowed(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Allow", "GET, HEAD");
        error(exchange, 405, "Method not allowed");
    }

    private void error(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, JSON, StandaloneJson.encode(new Failure(message)));
    }

    private void headers(HttpExchange exchange, int status, String type) {
        var headers = exchange.getResponseHeaders();
        BootUiSecurityHeaders.headersFor(exchange.getRequestURI().getRawPath(), settings.apiPath(), status)
                .forEach(headers::set);
        headers.set("Content-Type", type);
    }

    private void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        headers(exchange, status, type);
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().set("Content-Length", Integer.toString(body.length));
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    record Failure(String error) {}

    record Denial(String error, String panel, String reason) {}
}
