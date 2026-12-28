package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.mcp.McpToolCatalog.Stack.STANDALONE;
import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.AbstractCliConformanceTest;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog;
import io.github.jdubois.bootui.engine.mcp.McpToolSchema;
import io.github.jdubois.bootui.engine.safety.BootUiSecurityHeaders;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class StandaloneToolsTests {
    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");
    private static final String CLI = "/cli/tools/";
    private static final String LIST = """
            {"jsonrpc":"2.0","id":1,"method":"tools/list"}""";

    @Test
    void servesTheSharedCliCatalogAndReadProtocol() throws Exception {
        try (var app = BootUi.start(settings(Map.of()))) {
            var http = new BootUiHttpProbe(app.url().orElseThrow().resolve("/").toString());
            AbstractCliConformanceTest.assertCatalog(http);
            AbstractCliConformanceTest.assertReadPayload(http);
            AbstractCliConformanceTest.assertEmptyBodyAccepted(http);
            AbstractCliConformanceTest.assertQueryAndLimitAccepted(http);
        }
    }

    @Test
    void reportsSharedCliProtocolErrors() throws Exception {
        try (var app = BootUi.start(settings(Map.of()))) {
            var http = new BootUiHttpProbe(app.url().orElseThrow().resolve("/").toString());
            AbstractCliConformanceTest.assertUnknownToolNotFound(http);
            AbstractCliConformanceTest.assertUndeclaredArgumentRejected(http);
            AbstractCliConformanceTest.assertUnknownPropertyRejected(http);
            AbstractCliConformanceTest.assertWrongArgumentTypeRejected(http);
            AbstractCliConformanceTest.assertGetRejected(http);
        }
    }

    @Test
    void bothCatalogsProjectExactlyTheSupportedHandlersAtTheConfiguredMount() throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.path",
                "/console",
                "bootui.api-path",
                "/diag",
                "bootui.standalone.base-package",
                "example.library",
                "bootui.panels.cli.enabled",
                "false")))) {
            var http =
                    new BootUiHttpProbe(app.url().orElseThrow().resolve("/diag").toString());
            var cli = http.get("/cli").json();
            assertThat(cli.path("endpoint").asText()).isEqualTo("/diag/cli");
            assertThat(names(cli))
                    .containsExactlyInAnyOrderElementsOf(McpToolCatalog.namesFor(STANDALONE).stream()
                            .filter(name -> !name.equals("get_http_exchanges") && !name.equals("get_http_routes"))
                            .toList());
            var status = http.get("/mcp-server").json();
            assertThat(status.path("endpoint").asText()).isEqualTo("/diag/mcp");
            assertThat(status.path("configuredMode").asText()).isEqualTo("OFF");
            assertThat(names(status)).isEqualTo(names(cli));
            assertThat(post(http, "/mcp", LIST).json().at("/error/code").asInt())
                    .isEqualTo(-32000);
            var overview = http.request("POST", CLI + "get_overview", Map.of(), null);
            assertThat(overview.json()).isEqualTo(http.get("/overview").json());
            var enabled = post(http, "/mcp-server/toggle", "{\"enabled\":true}").json();
            assertThat(enabled.path("overridden").asBoolean()).isTrue();
            var catalog = post(http, "/mcp", LIST);
            assertThat(catalog.header("Cache-Control")).isEqualTo(BootUiSecurityHeaders.NO_STORE);
            assertThat(names(catalog.json().get("result"))).isEqualTo(names(cli));
            for (var tool : cli.get("tools")) {
                String name = tool.get("name").asText();
                var entry = McpToolCatalog.require(name, STANDALONE);
                assertThat(tool.get("schema").asText()).isEqualTo(entry.schema().name());
                if (!entry.action() && entry.schema().argumentNames().stream().noneMatch("id"::equals)) {
                    var response = post(http, CLI + name, "{}");
                    assertThat(response.status()).as(name).isEqualTo(200);
                    assertThat(response.json().isObject()).as(name).isTrue();
                }
            }
            assertThat(http.get("/mcp-server").json().get("callCount").asLong()).isZero();
            assertThat(http.get("/cli").json().get("callCount").asLong()).isPositive();
            assertThat(http.get("/memory").json().at("/scan/status").asText()).isEqualTo("NOT_SCANNED");
            assertThat(http.get("/threads/captures").json().get("captures").size())
                    .isZero();
        }
    }

    @Test
    void allowlistAndResultLimitsAreIndependentAndCapturesAreShared() throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.mcp.enabled",
                "ON",
                "bootui.mcp.allowlist",
                "get_threads,get_thread_snapshots,architecture_scan",
                "bootui.cli.max-results",
                "2",
                "bootui.mcp.max-results",
                "1")))) {
            var http = probe(app);
            var catalog = post(http, "/mcp", LIST).json().get("result");
            assertThat(names(catalog)).containsExactlyInAnyOrder("get_threads", "get_thread_snapshots");
            assertThat(names(http.get("/mcp-server").json())).isEqualTo(names(catalog));
            assertThat(names(http.get("/cli").json())).doesNotContain("architecture_scan", "vulnerabilities_scan");
            assertThat(call(http, "get_overview").at("/content/0/text").asText())
                    .contains("bootui.mcp.allowlist");
            assertThat(call(http, "get_threads")
                            .at("/structuredContent/threads")
                            .size())
                    .isOne();
            assertThat(post(http, CLI + "get_threads", "{\"limit\":9}")
                            .json()
                            .get("threads")
                            .size())
                    .isEqualTo(2);
            var capture = post(http, CLI + "capture_thread_snapshot", "{}").json();
            assertThat(capture.get("id").asText()).isNotBlank();
            assertThat(call(http, "get_thread_snapshots").at("/structuredContent/captures/0"))
                    .isEqualTo(capture);
            assertThat(http.get("/threads/captures").json().at("/captures/0")).isEqualTo(capture);
            assertThat(post(http, CLI + "architecture_scan", "{}").status()).isEqualTo(404);
            assertThat(post(http, CLI + "vulnerabilities_scan", "{}").status()).isEqualTo(404);
            assertThat(post(http, CLI + "get_beans", "{}").status()).isEqualTo(404);
        }
    }

    @Test
    void readOnlyAndDisabledPanelsRefuseTheSameToolsAcrossTransports() throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.mcp.enabled", "ON", "bootui.read-only", "true", "bootui.panels.config.enabled", "false")))) {
            var http = probe(app);
            for (String name :
                    List.of("get_config", "memory_scan", "capture_thread_snapshot", "enable_low_footprint")) {
                var cli = post(http, CLI + name, "{}");
                assertThat(cli.status()).as(name).isEqualTo(403);
                assertThat(call(http, name).at("/content/0/text"))
                        .isEqualTo(cli.json().get("error"));
            }
            assertThat(post(http, CLI + "get_memory_report", "{}").status()).isEqualTo(200);
            assertThat(post(http, "/mcp-server/toggle", "{\"enabled\":false}").status())
                    .isEqualTo(403);
            assertThat(call(http, "get_memory_report")
                            .at("/structuredContent/scan/status")
                            .asText())
                    .isEqualTo("NOT_SCANNED");
        }
        try (var app = BootUi.start(settings(Map.of("bootui.cli.enabled", "false", "bootui.mcp.enabled", "true")))) {
            var http = probe(app);
            assertThat(names(http.get("/cli").json())).isEmpty();
            assertThat(post(http, CLI + "get_overview", "{}").status()).isEqualTo(503);
            assertThat(call(http, "get_overview")
                            .at("/structuredContent/frameworkName")
                            .asText())
                    .isEqualTo("Plain Java");
        }
    }

    @Test
    void rejectsInvalidArgumentsAndCrossSiteCallsWithoutChangingState() throws Exception {
        try (var app = BootUi.start(settings(Map.of("bootui.mcp.enabled", "AUTO")))) {
            var http = probe(app);
            for (String body : List.of("", "{}", "{\"enabled\":\"true\"}")) {
                assertThat(post(http, "/mcp-server/toggle", body).status()).isEqualTo(400);
            }
            for (String body : List.of(
                    "null",
                    "[]",
                    "{",
                    "{\"q\":\"oops\"}",
                    "{\"limit\":null}",
                    "{\"limit\":1e0}",
                    "{\"limit\":4294967297}",
                    "{\"limit\":1,\"limit\":2}")) {
                assertThat(post(http, CLI + "get_config", body).status())
                        .as(body)
                        .isEqualTo(400);
            }
            var foreign = Map.of("Origin", "https://example.org", "Content-Type", "application/json");
            for (String path : List.of("/mcp", "/mcp-server/toggle", CLI + "memory_scan")) {
                assertThat(http.request("POST", path, foreign, "{\"enabled\":true}")
                                .status())
                        .as(path)
                        .isEqualTo(403);
            }
            assertThat(http.get("/mcp-server").json().path("enabled").asBoolean(true))
                    .isFalse();
        }
    }

    @Test
    void cliEnforcesItsOwnCapacityAndDeadline() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var slow = new McpTool("get_threads", "Wait for timeout", McpToolSchema.QUERY_LIMIT, "threads", false, args -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(10, TimeUnit.SECONDS);
            } catch (InterruptedException cancelled) {
                stopped.countDown();
                Thread.currentThread().interrupt();
            }
            return Map.of();
        });
        var config = settings(Map.of("bootui.cli.max-concurrent-calls", "1", "bootui.cli.execution-timeout", "1s"));
        try (var tools = new StandaloneTools(config, List.of(slow), "Plain Java")) {
            var call = CompletableFuture.supplyAsync(() -> tools.invoke("get_threads", "{}"));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(tools.invoke("get_threads", "{}").status().code()).isEqualTo(429);
            assertThat(call.get(5, TimeUnit.SECONDS).status().code()).isEqualTo(504);
            assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(tools.cli().status().timeouts()).isOne();
            assertThat(tools.status().timeouts()).isZero();
        }
    }

    @Test
    void toolScansAndFootprintControlsUseTheSameStateAsTheBrowser() throws Exception {
        try (var app = BootUi.start(
                settings(Map.of("bootui.mcp.enabled", "ON", "bootui.memory.include-histogram", "false")))) {
            var http = probe(app);
            var scan = post(http, CLI + "memory_scan", "{}").json();
            String scanId = scan.at("/violationDetails/scanId").asText();
            assertThat(scanId).isNotBlank();
            assertThat(http.get("/memory").json().at("/violationDetails/scanId").asText())
                    .isEqualTo(scanId);
            assertThat(call(http, "get_memory_report")
                            .at("/structuredContent/violationDetails/scanId")
                            .asText())
                    .isEqualTo(scanId);
            assertThat(post(http, CLI + "enable_low_footprint", "{}").status()).isEqualTo(200);
            assertThat(call(http, "get_overview")
                            .at("/structuredContent/lowFootprint/active")
                            .asBoolean())
                    .isTrue();
            assertThat(call(http, "disable_low_footprint").get("isError").asBoolean())
                    .isFalse();
            assertThat(http.get("/live-memory/footprint").json().get("active").asBoolean())
                    .isFalse();
        }
    }

    @Test
    void invalidStartupPolicyFailsEvenWithMcpOff() {
        for (var config : List.of(
                Map.of("bootui.mcp.allowlist", "get_threads,"),
                Map.of("bootui.mcp.allowlist", "not_a_tool"),
                Map.of("bootui.mcp.execution-timeout", "-1s"),
                Map.of("bootui.cli.max-concurrent-calls", "0"),
                Map.of("bootui.standalone.application-name", "  "))) {
            assertThatThrownBy(() -> BootUi.start(settings(config)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(config.keySet().iterator().next());
        }
        assertThatThrownBy(() -> StandaloneSettings.read(
                        Map.of("bootui.enabled", "true")::get, Map.of("BOOTUI_MCP_ALLOWLIST_0", "get_threads")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bootui.mcp.allowlist");
    }

    private static List<String> names(JsonNode status) {
        return status.get("tools")
                .valueStream()
                .map(tool -> tool.get("name").asText())
                .toList();
    }

    private static BootUiHttpProbe probe(BootUi app) {
        return new BootUiHttpProbe(
                app.url().orElseThrow().resolve("/bootui/api").toString());
    }

    private static JsonNode call(BootUiHttpProbe http, String name) {
        return post(http, "/mcp", """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s"}}""".formatted(name)).json().get("result");
    }

    private static Response post(BootUiHttpProbe http, String path, String body) {
        return http.request("POST", path, JSON, body);
    }
}
