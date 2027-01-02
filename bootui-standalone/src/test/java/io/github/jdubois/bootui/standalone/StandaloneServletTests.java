package io.github.jdubois.bootui.standalone;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.McpUntrustedResultContract;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.catalina.servlets.DefaultServlet;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class StandaloneServletTests {
    @TempDir
    Path root;

    @Test
    void protectsTheInternalMountWhenTheContainerUsesOnlyPathInfo() {
        assertThat(BootUiServletFilter.reserved("", "/bootui/index.html")).isTrue();
        assertThat(BootUiServletFilter.reserved("/orders", "/bootui/index.html"))
                .isFalse();
    }

    @Test
    void explicitFilterCapturesOnlyTheDeclaredMappingAndSharesItsBoundedWindow() throws Exception {
        exercise(true, true);
    }

    @Test
    void registeringTheFilterWithoutOptInLeavesTheHostAlone() throws Exception {
        exercise(false, true);
    }

    @Test
    void disabledExchangePanelCannotCaptureOrExposeRequests() throws Exception {
        exercise(true, false);
    }

    private void exercise(boolean enabled, boolean capture) throws Exception {
        var previous = new HashMap<String, String>();
        Map.of(
                        "bootui.enabled",
                        Boolean.toString(enabled),
                        "bootui.panels.http-exchanges.enabled",
                        Boolean.toString(capture),
                        "bootui.cli.instances-dir",
                        root.resolve("instances").toString(),
                        "bootui.cli.instance-discovery.enabled",
                        "true",
                        "bootui.http-exchanges.max-exchanges",
                        "2",
                        "bootui.http-exchanges.reserved-share-percent",
                        "50",
                        "bootui.activity.request-slow-threshold-ms",
                        "0",
                        "bootui.mcp.enabled",
                        "ON")
                .forEach((key, value) -> previous.put(key, System.setProperty(key, value)));
        Path lease = root.resolve("instances").resolve(RunIdentity.instanceId() + ".json");
        Tomcat host = new Tomcat();
        try {
            host.setBaseDir(root.toString());
            host.setPort(0);
            host.getConnector().setProperty("address", "127.0.0.1");
            var web = Files.createDirectories(root.resolve("web"));
            Files.createDirectories(web.resolve("bootui/assets"));
            Files.writeString(web.resolve("bootui/index.html"), "reserved");
            Files.writeString(web.resolve("bootui/assets/app.js"), "reserved");
            Files.writeString(web.resolve("public.js"), "public");
            var context = host.addContext("", web.toString());
            context.addWelcomeFile("index.html");
            Tomcat.addServlet(context, "default", new DefaultServlet());
            context.addServletMappingDecoded("/", "default");
            context.addServletMappingDecoded("*.js", "default");
            var registration = new FilterDef();
            registration.setFilterName("bootui");
            registration.setFilter(new BootUiServletFilter());
            registration.setAsyncSupported("true");
            context.addFilterDef(registration);
            var mapping = new FilterMap();
            mapping.setFilterName("bootui");
            mapping.addURLPattern("/*");
            context.addFilterMap(mapping);
            Tomcat.addServlet(context, "orders", new HttpServlet() {
                        @Override
                        protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                            if (request.getParameter("throw") != null) {
                                if (request.getParameter("async") != null) request.startAsync();
                                throw new IllegalStateException("fixture");
                            } else if (request.getParameter("failure") != null) {
                                response.setStatus(503);
                            } else if (request.getParameter("async") != null) {
                                var async = request.startAsync();
                                async.start(() -> {
                                    response.setStatus(202);
                                    async.complete();
                                });
                            } else {
                                response.setHeader("X-Response", "private-response");
                                response.setStatus(204);
                            }
                        }
                    })
                    .setAsyncSupported(true);
            context.addServletMappingDecoded("/orders/*", "orders");
            host.start();
            var app = new BootUiHttpProbe(
                    "http://127.0.0.1:" + host.getConnector().getLocalPort());
            assertThat(app.get("/bootui/index.html").status()).isEqualTo(404);
            assertThat(app.get("/bootui/").status()).isEqualTo(404);
            assertThat(app.get("/bootui/assets/app.js").status()).isEqualTo(404);
            assertThat(app.get("/orders/first").status()).isEqualTo(204);
            if (!enabled) {
                assertThat(lease).doesNotExist();
                return;
            }
            var instance = new ObjectMapper().readTree(lease.toFile());
            var api = new BootUiHttpProbe(
                    instance.get("baseUrl").asText() + instance.get("apiPath").asText());
            if (!capture) {
                assertThat(api.get("/http-exchanges").status()).isEqualTo(403);
                assertThat(api.request(
                                        "POST",
                                        "/cli/tools/get_http_routes",
                                        Map.of("Content-Type", "application/json"),
                                        "{}")
                                .status())
                        .isEqualTo(403);
                assertThat(api.post("/live-memory/offload", Map.of())
                                .json()
                                .get("entriesCleared")
                                .asInt(-1))
                        .isZero();
                return;
            }
            assertThat(app.get("/orders/private-segment?token=private-query", Map.of("X-Test", "private-header"))
                            .status())
                    .isEqualTo(204);
            assertThat(app.get("/orders/1234?async=true").status()).isEqualTo(202);
            var report = api.get("/http-exchanges").json();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (report.at("/exchanges/0/status").asInt() != 202 && System.nanoTime() < deadline) {
                Thread.sleep(25);
                report = api.get("/http-exchanges").json();
            }
            assertThat(report.get("recorded").asInt()).isEqualTo(2);
            assertThat(report.at("/exchanges/0/status").asInt()).isEqualTo(202);
            assertThat(report.at("/exchanges/1/status").asInt()).isEqualTo(204);
            assertThat(report.at("/exchanges/0/route").asText()).isEqualTo("/orders/*");
            assertThat(Instant.parse(report.at("/exchanges/0/timestamp").asText()))
                    .isNotNull();
            assertThat(report.toString()).doesNotContain("private-", "1234?", "X-Test", "X-Response");
            var routes = api.get("/http-exchanges/routes").json();
            assertThat(routes.at("/routes/0/requests").asInt()).isEqualTo(2);
            assertThat(api.get("/http-exchanges?route=GET%20%2Forders%2F%2A&limit=1")
                            .json()
                            .path("exchanges")
                            .size())
                    .isOne();
            var json = Map.of("Content-Type", "application/json");
            assertThat(api.request("POST", "/cli/tools/get_http_exchanges", json, "{}")
                            .json()
                            .get("exchanges"))
                    .isEqualTo(report.get("exchanges"));
            var mcp = api.request("POST", "/mcp", json, """
                    {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"get_http_routes"}}""");
            assertThat(McpUntrustedResultContract.payload(mcp.json().path("result"), false)
                            .get("routes"))
                    .isEqualTo(routes.get("routes"));
            var exchanges = api.request("POST", "/mcp", json, """
                    {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_http_exchanges"}}""");
            assertThat(McpUntrustedResultContract.payload(exchanges.json().path("result"), true)
                            .get("exchanges"))
                    .isEqualTo(report.get("exchanges"));
            assertThat(app.get("/orders/error?failure=true").status()).isEqualTo(503);
            for (int i = 0; i < 3; i++) {
                assertThat(app.get("/orders/routine").status()).isEqualTo(204);
            }
            var retained = api.get("/http-exchanges").json();
            assertThat(retained.at("/retention/reserved").asInt()).isOne();
            assertThat(retained.at("/retention/evicted").asInt()).isEqualTo(5);
            assertThat(retained.at("/exchanges/1/status").asInt()).isEqualTo(503);
            assertThat(app.get("/public.js").status()).isEqualTo(200);
            assertThat(api.get("/http-exchanges").json().at("/exchanges/0/path").asText())
                    .isEqualTo("*.js");
            for (String query : new String[] {"throw=1", "throw=1&async=1"}) {
                assertThat(app.get("/orders/error?" + query).status()).isEqualTo(500);
            }
            var failures = api.get("/http-exchanges").json();
            assertThat(failures.at("/exchanges/0/status").asInt()).isEqualTo(500);
            assertThat(failures.at("/exchanges/1/status").asInt()).isEqualTo(500);
            assertThat(failures.at("/retention/evicted").asInt()).isEqualTo(8);
            assertThat(api.request("POST", "/live-memory/footprint", json, "{\"enabled\":true}")
                            .status())
                    .isEqualTo(200);
            assertThat(app.get("/orders/next").status()).isEqualTo(204);
            assertThat(api.get("/http-exchanges").json().get("recorded").asInt())
                    .isZero();
        } finally {
            try {
                host.stop();
                host.destroy();
            } finally {
                previous.forEach((key, value) -> {
                    if (value == null) System.clearProperty(key);
                    else System.setProperty(key, value);
                });
            }
        }
        assertThat(lease).doesNotExist();
    }
}
