package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.conformance.AbstractMcpConformanceTest;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.conformance.McpStreamDisconnectContract;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class StandaloneMcpTransportTests {
    private static final String PATH = "/bootui/api/mcp";
    private static final String MODERN = "2026-07-28";
    private static final String META = """
            "io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{}""";
    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");
    private static final String PING = """
            {"jsonrpc":"2.0","id":1,"method":"ping"}""";
    private static final String CANCEL = """
            {"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":7.0,"reason":"finished"}}""";

    @Test
    void acceptsOnlyJsonPostsAndChecksBoundedStrictBodiesBeforeProtocolHeaders() throws Exception {
        try (var app = start(Map.of("bootui.mcp.max-payload-bytes", "128"))) {
            var http = probe(app);
            var get = http.get(PATH);
            assertThat(get.status()).isEqualTo(405);
            assertThat(get.header("Allow")).isEqualTo("POST");
            assertThat(http.request("POST", PATH, Map.of("Content-Type", "text/plain"), PING)
                            .status())
                    .isEqualTo(415);
            var headers = Map.of("Content-Type", "application/json; charset=utf-8", "MCP-Protocol-Version", "bad");
            var oversized = http.request("POST", PATH, headers, "\"" + "é".repeat(64) + "\"");
            assertError(oversized, 413, -32700);
            assertThat(oversized.json().at("/error/message").asText()).isEqualTo("Request payload exceeds limit");
            for (String invalid : List.of(PING + "{}", "{\"id\":1,\"id\":2}", "{\"private\":")) {
                var reply = http.request("POST", PATH, headers, invalid);
                assertError(reply, 400, -32700);
                assertThat(reply.body()).doesNotContain("private", "offset");
            }
            assertError(http.request("POST", PATH, headers, "[]"), 400, -32600);
            var repeated = http.requestWithHeaderLines(
                    "POST",
                    PATH,
                    List.of(
                            Map.entry("Content-Type", "application/json"),
                            Map.entry("MCP-Protocol-Version", "2025-06-18"),
                            Map.entry("MCP-Protocol-Version", "2025-06-18")),
                    PING);
            assertError(repeated, 400, -32600);
            assertThat(repeated.json().get("id").isNull()).isTrue();
        }
    }

    @Test
    void negotiatesTheSharedLegacyProtocol() throws Exception {
        try (var app = start(Map.of())) {
            var http = probe(app);
            AbstractMcpConformanceTest.assertInitialize(http, "Do not disclose sensitive values.");
            AbstractMcpConformanceTest.assertVersionNegotiation(http);
        }
    }

    @Test
    void servesSharedModernDiscoveryAndToolCalls() throws Exception {
        try (var app = start(Map.of())) {
            AbstractMcpConformanceTest.assertModernDiscovery(probe(app));
            AbstractMcpConformanceTest.assertModernListAndCall(() -> probe(app));
        }
    }

    @Test
    void preservesLegacyHandshakePingAndBodylessNotifications() throws Exception {
        try (var app = start(Map.of())) {
            var http = probe(app);
            var init = post(http, """
                    {"jsonrpc":"2.0","id":"a","method":"initialize","params":{"protocolVersion":"2025-06-18"}}""");
            assertThat(init.json().at("/result/protocolVersion").asText()).isEqualTo("2025-06-18");
            assertThat(init.json().at("/result/serverInfo/name").asText()).isEqualTo("bootui");
            assertThat(init.json().at("/result/capabilities/tools/listChanged").asBoolean(true))
                    .isFalse();
            assertThat(post(http, PING).body()).isEqualTo("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
            var cancelled = post(http, CANCEL);
            assertThat(cancelled.status()).isEqualTo(202);
            assertThat(cancelled.body()).isEmpty();
            assertError(post(http, CANCEL.replace("\"method\"", "\"id\":1,\"method\"")), 200, -32601);
        }
    }

    @Test
    void validatesModernMetadataEvenWhenDisabledAndKeepsVersionErrorData() throws Exception {
        try (var app = start(Map.of("bootui.mcp.enabled", "OFF"))) {
            var http = probe(app);
            assertError(post(http, PING), 200, -32000);
            assertThat(post(http, CANCEL).status()).isEqualTo(202);
            var headers = modernHeaders("server/discover");
            String body = modernBody("server/discover");
            assertError(http.request("POST", PATH, headers, body), 200, -31000);
            var fractional = http.request("POST", PATH, headers, body.replace("\"id\":7", "\"id\":7.0"));
            assertError(fractional, 400, -32600);
            assertThat(fractional.json().get("id").isNull()).isTrue();
            assertError(http.request("POST", PATH, headers, PING), 400, -32602);
            headers.put("MCP-Protocol-Version", "2099-01-01");
            var future = http.request("POST", PATH, headers, body.replace(MODERN, "2099-01-01"));
            assertError(future, 400, -32022);
            assertThat(future.json().at("/error/data/supported").toString())
                    .isEqualTo("[\"2026-07-28\",\"2025-06-18\"]");
            assertThat(future.json().at("/error/data/requested").asText()).isEqualTo("2099-01-01");
        }
    }

    @Test
    void modernDiscoveryAndCatalogAreCacheableButToolPayloadMirrorsAreNot() throws Exception {
        try (var app = start(Map.of())) {
            var http = probe(app);
            var discovery = modern(http, "server/discover").json().get("result");
            assertThat(discovery.path("resultType").asText()).isEqualTo("complete");
            assertThat(discovery
                            .at("/_meta/io.modelcontextprotocol~1serverInfo/name")
                            .asText())
                    .isEqualTo("bootui");
            assertThat(discovery.path("ttlMs").asInt()).isEqualTo(60000);
            assertThat(discovery.path("cacheScope").asText()).isEqualTo("private");
            assertError(modern(http, "ping"), 404, -32601);
            var catalog = modern(http, "tools/list").json().get("result");
            var legacy = post(http, PING.replace("ping", "tools/list")).json();
            assertThat(catalog.path("tools")).isEqualTo(legacy.at("/result/tools"));
            assertThat(catalog.path("ttlMs").asInt()).isEqualTo(60000);
            var threads = catalog.path("tools")
                    .valueStream()
                    .filter(tool -> tool.path("name").asText().equals("get_threads"))
                    .findFirst()
                    .orElseThrow();
            assertThat(threads.at("/inputSchema/properties/limit/minimum").asInt())
                    .isEqualTo(1);
            assertThat(threads.at("/inputSchema/additionalProperties").asBoolean(true))
                    .isFalse();
            assertThat(threads.at("/annotations/readOnlyHint").asBoolean()).isTrue();
            assertThat(threads.at("/outputSchema/type").asText()).isEqualTo("object");

            var headers = modernHeaders("tools/call");
            headers.put("Accept", "application/json, text/event-stream");
            headers.put("Mcp-Name", "get_threads");
            String body = modernCall("get_overview", "1");
            assertError(http.request("POST", PATH, headers, body), 400, -32020);
            headers.put("Mcp-Name", "=?base64?Z2V0X292ZXJ2aWV3?=");
            var reply = http.request("POST", PATH, headers, body);
            assertThat(reply.isJson()).isTrue();
            var result = reply.json().path("result");
            assertThat(result.path("resultType").asText()).isEqualTo("complete");
            assertThat(result.has("ttlMs")).isFalse();
            assertThat(result.path("isError").asBoolean(true)).isFalse();
            assertThat(result.at("/structuredContent/frameworkName").asText()).isEqualTo("Plain Java");
            assertThat(JsonValue.parseStrict(result.at("/content/0/text").asText())
                            .toJson())
                    .isEqualTo(result.path("structuredContent").toString());
            var overflow = modernCall("get_overview", "9223372036854775808");
            assertError(http.request("POST", PATH, headers, overflow), 400, -32602);
        }
    }

    @Test
    void validatesToolAndPromptArgumentsWithoutNumericOrStringCoercion() throws Exception {
        try (var app = start(Map.of())) {
            var http = probe(app);
            String call = """
                    {"jsonrpc":"2.0","id":"t","method":"tools/call","params":{"name":"get_threads","arguments":%s}}""";
            for (String invalid : List.of(
                    "null",
                    "[]",
                    "{\"limit\":1.0}",
                    "{\"limit\":1e0}",
                    "{\"limit\":4294967297}",
                    "{\"limit\":0}",
                    "{\"query\":false}",
                    "{\"unknown\":true}")) {
                assertError(post(http, call.formatted(invalid)), 200, -32602);
            }
            var valid = post(http, call.formatted("{\"limit\":1}")).json();
            assertThat(valid.at("/result/structuredContent/threads").size()).isEqualTo(1);
            var prompts = post(http, PING.replace("ping", "prompts/list")).json();
            assertThat(prompts.at("/result/prompts/0/arguments/0/required").asBoolean(true))
                    .isFalse();
            String prompt = """
                    {"jsonrpc":"2.0","id":2,"method":"prompts/get","params":{
                      "name":"diagnose_runtime_issue","arguments":{"route":"batch-job"}}}""";
            assertThat(post(http, prompt)
                            .json()
                            .at("/result/messages/0/content/text")
                            .asText())
                    .contains("batch-job");
            assertError(post(http, prompt.replace("\"batch-job\"", "123")), 200, -32602);
        }
    }

    @Test
    void policyRefusalsStayInBandEvenWhenAProgressStreamWasRequested() throws Exception {
        try (var app = start(Map.of("bootui.standalone.base-package", "example.library", "bootui.read-only", "true"))) {
            var headers = modernHeaders("tools/call");
            headers.put("Mcp-Name", "architecture_scan");
            headers.put("Accept", "application/json, text/event-stream");
            var reply = probe(app).request("POST", PATH, headers, modernCall("architecture_scan", "1"));
            assertThat(reply.status()).isEqualTo(200);
            assertThat(reply.isJson()).isTrue();
            var result = reply.json().path("result");
            assertThat(result.path("isError").asBoolean()).isTrue();
            assertThat(result.at("/content/0/text").asText()).contains("read-only");
            assertThat(result.has("structuredContent")).isFalse();
        }
    }

    @Test
    void refusesUnanswerableIdsBeforeInvokingAndCountsEachBudgetFailureOnce() throws Exception {
        try (var app = start(Map.of("bootui.mcp.max-response-bytes", "256"))) {
            var http = probe(app);
            assertError(post(http, PING.replace("ping", "tools/list")), 200, -32003);
            assertError(modern(http, "tools/list"), 200, -31003);
            String oversizedId = "€".repeat(90);
            var refusal = post(http, """
                    {"jsonrpc":"2.0","id":"%s","method":"tools/call","params":{"name":"get_overview"}}""".formatted(oversizedId));
            assertThat(refusal.status()).isEqualTo(413);
            assertThat(refusal.body()).isEmpty();
            assertThat(post(http, CANCEL).status()).isEqualTo(202);
            var stats = http.get("/bootui/api/mcp-server").json();
            assertThat(stats.path("callCount").asLong(-1)).isZero();
            assertThat(stats.path("responseLimitRefusals").asLong()).isEqualTo(3);
        }
    }

    @Test
    void dropsOversizedProgressButStillSendsTheBoundedFinalError() throws Exception {
        var limits =
                Map.of("bootui.standalone.base-package", "example.library", "bootui.mcp.max-response-bytes", "160");
        try (var app = start(limits)) {
            var http = probe(app);
            var headers = modernHeaders("tools/call");
            headers.put("Mcp-Name", "architecture_scan");
            headers.put("Accept", "application/json, text/event-stream");
            String body = modernCall(
                    "architecture_scan", JsonValue.of("x".repeat(128)).toJson());
            var stream = http.request("POST", PATH, headers, body);
            assertThat(stream.contentType()).startsWith("text/event-stream");
            assertThat(stream.body().replace(":\n\n", ""))
                    .isEqualTo("data:{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-31003,"
                            + "\"message\":\"MCP response exceeds configured byte limit\"}}\n\n");
            var stats = http.get("/bootui/api/mcp-server").json();
            assertThat(stats.path("progressDropped").asLong()).isPositive();
            assertThat(stats.path("responseLimitRefusals").asLong()).isOne();
        }
    }

    @Test
    void streamsOnlyAdmittedProgressCallsAndEndsWithOneEraSpecificResponse() throws Exception {
        try (var app = start(Map.of("bootui.standalone.base-package", "example.library"))) {
            var http = probe(app);
            for (boolean modern : List.of(false, true)) {
                var headers = modern ? modernHeaders("tools/call") : new LinkedHashMap<>(JSON);
                if (modern) headers.put("Mcp-Name", "architecture_scan");
                headers.put("Accept", "application/json, text/event-stream");
                String body = modern ? modernCall("architecture_scan", "17") : """
                        {"jsonrpc":"2.0","id":7,"method":"tools/call","params":{
                          "name":"architecture_scan","_meta":{"progressToken":"scan"}}}""";
                var stream = http.request("POST", PATH, headers, body);
                assertThat(stream.status()).isEqualTo(200);
                assertThat(stream.contentType()).startsWith("text/event-stream");
                assertThat(stream.header("X-Accel-Buffering")).isEqualTo("no");
                assertThat(stream.body()).endsWith("\n\n");
                var messages = new ArrayList<JsonValue>();
                for (String frame : stream.body().split("\n\n")) {
                    if (frame.startsWith(":")) continue;
                    assertThat(frame).startsWith("data:").doesNotContain("\n");
                    messages.add(JsonValue.parseStrict(frame.substring(5)));
                }
                var last = messages.remove(messages.size() - 1);
                assertThat(messages).isNotEmpty().allSatisfy(event -> {
                    assertThat(event.get("method").asString("")).isEqualTo("notifications/progress");
                    assertThat(event.get("params").get("progressToken").toJson())
                            .isEqualTo(modern ? "17" : "\"scan\"");
                });
                assertThat(last.get("id").asInt(-1)).isEqualTo(7);
                assertThat(last.get("result").get("isError").asBoolean(true)).isFalse();
                assertThat(last.get("result").get("resultType").isMissing()).isEqualTo(!modern);
            }
        }
    }

    @Test
    void disconnectsAndNotificationsReleaseTheCallPermitInBothProtocolEras() throws Exception {
        var contract = new McpStreamDisconnectContract();
        var config = settings(Map.of("bootui.mcp.enabled", "ON", "bootui.mcp.max-concurrent-calls", "1"));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var workers = Executors.newFixedThreadPool(3);
        try (var tools = new StandaloneTools(config, List.of(contract.tool()), "Plain Java")) {
            server.setExecutor(workers);
            server.createContext(PATH, exchange -> {
                try (exchange) {
                    tools.rpc(exchange);
                }
            });
            server.createContext("/bootui/api/mcp-server", exchange -> {
                try (exchange) {
                    var status = StandaloneJson.encode(tools.status());
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, status.length);
                    exchange.getResponseBody().write(status);
                }
            });
            server.start();
            int port = server.getAddress().getPort();
            var stats = tools.dispatcher.runtimeStats();
            contract.closeAfterFirstEventCancels(port, PATH, tools.dispatcher, Duration.ofSeconds(7));
            contract.legacyCloseRunsOnUntilNotificationsCancelled(port, PATH, stats::snapshot);
            contract.legacyBlockingCallIsCancelledByNotification(port, PATH, stats::snapshot);
        } finally {
            server.stop(0);
            workers.shutdownNow();
        }
    }

    private static BootUi start(Map<String, String> overrides) throws Exception {
        var config = new LinkedHashMap<>(
                Map.of("bootui.mcp.enabled", "ON", "bootui.cli.instance-discovery.enabled", "false"));
        config.putAll(overrides);
        return BootUi.start(settings(config));
    }

    private static BootUiHttpProbe probe(BootUi app) {
        return new BootUiHttpProbe(app.url().orElseThrow().resolve("/").toString());
    }

    private static Response post(BootUiHttpProbe http, String body) {
        return http.request("POST", PATH, JSON, body);
    }

    private static Response modern(BootUiHttpProbe http, String method) {
        return http.request("POST", PATH, modernHeaders(method), modernBody(method));
    }

    private static Map<String, String> modernHeaders(String method) {
        var headers = new LinkedHashMap<>(JSON);
        headers.put("MCP-Protocol-Version", MODERN);
        headers.put("Mcp-Method", method);
        return headers;
    }

    private static String modernBody(String method) {
        return """
                {"jsonrpc":"2.0","id":7,"method":"%s","params":{"_meta":{%s}}}""".formatted(method, META);
    }

    private static String modernCall(String name, String token) {
        return """
                {"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"%s","_meta":{%s,"progressToken":%s}}}""".formatted(name, META, token);
    }

    private static void assertError(Response reply, int status, int code) {
        assertThat(reply.status()).as(reply.body()).isEqualTo(status);
        assertThat(reply.json().at("/error/code").asInt()).as(reply.body()).isEqualTo(code);
    }
}
