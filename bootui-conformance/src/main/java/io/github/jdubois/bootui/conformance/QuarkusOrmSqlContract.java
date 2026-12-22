package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The same ORM-only application runs on both Quarkus lines. */
public final class QuarkusOrmSqlContract {
    private QuarkusOrmSqlContract() {}

    public static void verify(BootUiHttpProbe probe) throws InterruptedException {
        assertProductCount(probe);
        assertThat(probe.post("/demo/seed", Map.of()).status()).isEqualTo(204);
        long selects = probe.get("/bootui/api/sql-trace")
                .json()
                .path("stats")
                .path("selectCount")
                .asLong();
        Map<String, Integer> executions = Map.of("lazy", 7, "joined", 1, "loop", 6, "all", 1, "page", 1);
        for (int i = 0; i < 3; i++) {
            for (String route : List.of("lazy", "joined", "loop", "all", "page")) {
                var response = probe.get("/demo/" + route);
                assertThat(response.status()).as(route).isEqualTo(200);
                selects += executions.get(route);
                assertThat(probe.get("/bootui/api/sql-trace")
                                .json()
                                .path("stats")
                                .path("selectCount")
                                .asLong())
                        .as("SELECT count after %s", route)
                        .isEqualTo(selects);
                assertThat(response.body().trim())
                        .as(route)
                        .isEqualTo(
                                switch (route) {
                                    case "all" -> "600";
                                    case "page" -> "25";
                                    default -> "6";
                                });
            }
        }
        JsonNode trace = tool(probe, "get_sql_traces", "query", "product");
        assertThat(trace.path("stats").path("selectCount").asLong()).isEqualTo(selects);
        assertThat(trace.path("warnings")).isEmpty();
        assertThat(trace.path("captureParameters").asBoolean(true)).isFalse();

        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        JsonNode repeats;
        do {
            repeats = tool(probe, "get_runtime_insights", "query", "repeated-selects");
            if (repeats.path("requests").asInt() >= 17) break;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        assertThat(repeats.path("observations"))
                .extracting(row -> row.path("subject").asText())
                .containsExactlyInAnyOrder("GET /demo/lazy", "GET /demo/loop");
        for (JsonNode finding : repeats.path("observations")) {
            assertThat(finding.path("tier").asText()).isEqualTo("REQUEST_ID");
            assertThat(finding.path("affected").asInt()).isEqualTo(3);
            boolean lazy = finding.path("subject").asText().endsWith("/lazy");
            JsonNode profile = tool(
                    probe,
                    "get_request_profile",
                    "id",
                    finding.path("exemplarRequestId").asText());
            JsonNode group = profile.path("buffers").path("sqlGroups").path(0);
            assertThat(group.path("executions").asInt()).isEqualTo(6);
            assertThat(group.path("potentialNPlusOne").booleanValue()).isEqualTo(lazy);
        }
        JsonNode large = tool(probe, "get_runtime_insights", "query", "large-result-set");
        assertThat(large.path("checksNotRun")).noneMatch(check -> check.asText().startsWith("large-result-set:"));
        assertThat(probe.get("/bootui/api/runtime-insights").json().path("checks"))
                .filteredOn(check -> check.path("kind").asText().equals("large-result-set"))
                .singleElement()
                .satisfies(check -> {
                    assertThat(check.path("status").asText()).isEqualTo("EVALUATED");
                    assertThat(check.path("eligibleRequests").asInt()).isGreaterThanOrEqualTo(15);
                });
        assertThat(large.path("observations")).singleElement().satisfies(row -> {
            assertThat(row.path("subject").asText()).isEqualTo("GET /demo/all");
            assertThat(row.path("sentence").asText()).contains("600 JDBC rows", "without a row limit");
        });
    }

    private static JsonNode tool(BootUiHttpProbe probe, String name, String argument, String value) {
        var response =
                probe.request("POST", "/bootui/api/mcp", Map.of("Content-Type", "application/json"), """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":{"%s":"%s"}}}
                """.formatted(
                                name, argument, value));
        assertThat(response.status()).as(name).isEqualTo(200);
        JsonNode result = response.json().path("result");
        assertThat(result.path("isError").asBoolean(true)).as(name).isFalse();
        return result.path("structuredContent");
    }

    private static void assertProductCount(BootUiHttpProbe probe) {
        String trace = "/bootui/api/sql-trace";
        JsonNode before = probe.get(trace).json();
        long queries = before.path("stats").path("totalQueries").asLong();
        var demo = probe.get("/demo/products");
        assertThat(demo.status()).isEqualTo(200);
        assertThat(demo.body().trim()).isEqualTo("0");

        JsonNode report = probe.get(trace).json();
        assertThat(report.path("available").asBoolean()).isTrue();
        assertThat(report.path("dataSources").toString()).contains("<default>");
        assertThat(report.path("stats").path("totalQueries").asLong()).isEqualTo(queries + 1);
        assertThat(report.path("warnings").toString()).doesNotContain("preparation");
        assertThat(report.path("entries"))
                .filteredOn(row -> row.path("category").asText().equals("SELECT")
                        && row.path("sql").asText().toLowerCase(Locale.ROOT).contains("product"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.path("callSite").asText()).contains("DemoQueryResource");
                    assertThat(row.path("requestId").asText(null)).isNotBlank();
                    assertThat(row.path("parameters")).isEmpty();
                });
    }
}
