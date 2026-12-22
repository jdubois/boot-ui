package io.github.jdubois.bootui.conformance;

import static io.github.jdubois.bootui.conformance.AbstractMcpConformanceTest.modernRequest;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Restricted fixtures are separate from the default catalog's report/detail parity tests. */
public final class McpAllowlistContract {
    public static final String TOOLS =
            "hibernate_scan,get_hibernate_report,database_advisor_scan,get_database_advisor_report";
    private static final String SERVER = "/bootui/api/mcp-server";
    private static final String MCP = "/bootui/api/mcp";
    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private McpAllowlistContract() {}

    public static void verify(String baseUrl, boolean hibernate) throws Exception {
        var probe = new BootUiHttpProbe(baseUrl);
        List<String> expected =
                hibernate ? List.of(TOOLS.split(",")) : List.of("database_advisor_scan", "get_database_advisor_report");
        assertStatus(probe.get(SERVER), expected, false);
        assertThat(probe.get("/bootui/api/overview").status()).isEqualTo(200);
        var headers = new LinkedHashMap<>(JSON);
        headers.put("Origin", probe.origin());
        probe.cookie("XSRF-TOKEN").ifPresent(token -> headers.put("X-XSRF-TOKEN", token));
        assertStatus(probe.request("POST", SERVER + "/toggle", headers, "{\"enabled\":true}"), expected, true);
        try {
            JsonNode legacy = probe.request(
                            "POST", MCP, JSON, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
                    .json()
                    .path("result");
            assertThat(names(legacy)).isEqualTo(expected);
            assertThat(modernRequest(probe, "tools/list", "1", null, null)
                            .json()
                            .path("result")
                            .path("tools"))
                    .isEqualTo(legacy.path("tools"));
            assertThat(modernRequest(probe, "server/discover", "2", null, null)
                            .json()
                            .path("result")
                            .path("instructions")
                            .asText())
                    .contains("tools/list");
            for (String name : List.of("get_overview", "clear_exceptions", "get_database_advisor_rule_violations")) {
                assertDenied(call(probe, name), name);
                assertDenied(modernRequest(probe, "tools/call", "3", name, null), name);
            }
            assertDenied(
                    probe.request(
                            "POST",
                            MCP,
                            Map.of("Content-Type", "application/json", "Accept", "application/json, text/event-stream"),
                            """
                    {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"architecture_scan","_meta":{"progressToken":1}}}
                    """),
                    "architecture_scan");
            assertThat(names(probe.get("/bootui/api/cli").json())).contains("get_overview");
            assertThat(probe.request("POST", "/bootui/api/cli/tools/get_overview", JSON, "{}")
                            .status())
                    .isEqualTo(200);
            scanAndRead(probe, "database_advisor");
            if (hibernate) {
                scanAndRead(probe, "hibernate");
            } else {
                assertThat(call(probe, "hibernate_scan")
                                .json()
                                .path("error")
                                .path("code")
                                .asInt())
                        .isEqualTo(-32602);
            }
        } finally {
            assertStatus(probe.request("POST", SERVER + "/toggle", headers, "{\"enabled\":false}"), expected, false);
        }
    }

    public static void verifyReadOnly(String baseUrl) {
        var probe = new BootUiHttpProbe(baseUrl);
        JsonNode refusal = call(probe, "database_advisor_scan").json().path("result");
        assertThat(refusal.path("isError").asBoolean()).isTrue();
        assertThat(refusal.at("/content/0/text").asText()).contains("bootui.read-only=true");
        assertThat(call(probe, "get_database_advisor_report")
                        .json()
                        .at("/result/isError")
                        .asBoolean(true))
                .isFalse();
    }

    private static void assertStatus(Response response, List<String> expected, boolean enabled) {
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode status = response.json();
        assertThat(status.path("enabled").asBoolean(!enabled)).isEqualTo(enabled);
        assertThat(status.path("toolCount").asInt()).isEqualTo(expected.size());
        assertThat(names(status)).isEqualTo(expected);
    }

    private static List<String> names(JsonNode catalog) {
        List<String> names = new ArrayList<>();
        catalog.path("tools").forEach(tool -> names.add(tool.path("name").asText()));
        return names;
    }

    private static Response call(BootUiHttpProbe probe, String name) {
        return probe.request("POST", MCP, JSON, McpCompactAnswerContract.call(name, "{}"));
    }

    private static void assertDenied(Response response, String name) {
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
        JsonNode result = response.json().path("result");
        assertThat(result.path("isError").asBoolean()).isTrue();
        assertThat(result.at("/content/0/text").asText())
                .isEqualTo("Tool " + name + " is not permitted by bootui.mcp.allowlist.");
    }

    private static void scanAndRead(BootUiHttpProbe probe, String advisor) throws Exception {
        JsonNode scan = call(probe, advisor + "_scan").json().path("result");
        assertThat(scan.path("isError").asBoolean(true)).as(scan.toString()).isFalse();
        String id = MAPPER.readTree(scan.at("/content/0/text").asText())
                .at("/violationDetails/scanId")
                .asText();
        assertThat(id).isNotBlank();
        JsonNode report = modernRequest(probe, "tools/call", "5", "get_" + advisor + "_report", null)
                .json()
                .path("result");
        assertThat(report.path("isError").asBoolean(true)).as(report.toString()).isFalse();
        assertThat(MAPPER.readTree(report.at("/content/0/text").asText())
                        .at("/violationDetails/scanId")
                        .asText())
                .isEqualTo(id);
    }
}
