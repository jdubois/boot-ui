package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/** Positive pack-free Oracle contract shared by live MVC, WebFlux and Quarkus consumers. */
public final class OracleReportContract {

    private static final Set<String> SECTIONS =
            Set.of("vital-signs", "sessions", "statements", "waits", "tables", "indexes", "storage", "settings");

    private OracleReportContract() {}

    public static void assertRead(JsonNode report) {
        assertThat(report.path("localOnly").asBoolean()).isTrue();
        assertThat(report.path("status").asText()).isIn("READ", "PARTIAL");
        assertThat(report.path("disclaimer").asText()).isNotBlank();
        assertThat(report.path("readStartedAt").isIntegralNumber()).isTrue();
        assertThat(report.path("readAt").asLong())
                .isGreaterThanOrEqualTo(report.path("readStartedAt").asLong());
        assertThat(report.path("dataSourcesRead").asInt()).isPositive();
        assertThat(report.path("dataSources").isArray()).isTrue();
        assertThat(report.path("dataSources")).isNotEmpty();
        assertThat(report.path("diagnostics").isArray()).isTrue();
        assertThat(report.path("limitations").isArray()).isTrue();
        assertThat(report.path("truncated").isBoolean()).isTrue();
        for (JsonNode source : report.path("dataSources")) {
            if ("ERROR".equals(source.path("status").asText())) {
                continue;
            }
            assertThat(source.path("name").asText()).isNotBlank();
            Set<String> sections = StreamSupport.stream(source.path("sections").spliterator(), false)
                    .map(section -> section.path("id").asText())
                    .collect(Collectors.toSet());
            assertThat(sections).isEqualTo(SECTIONS);
            for (JsonNode section : source.path("sections")) {
                assertThat(section.path("status").asText()).isIn("AVAILABLE", "SKIPPED", "FAILED");
                assertThat(section.path("scope").asText())
                        .isIn("INSTANCE", "CONTAINER", "SELECTED_SCHEMA", "SCHEMA_QUOTA", "SESSION");
                assertThat(section.path("rowCount").asInt()).isNotNegative();
                assertThat(section.path("truncated").isBoolean()).isTrue();
                if (!"AVAILABLE".equals(section.path("status").asText())) {
                    assertThat(section.path("reason").asText()).isNotBlank();
                }
            }
            for (String field : List.of(
                    "capabilities",
                    "vitalSigns",
                    "timeModel",
                    "sessions",
                    "lockWaits",
                    "statements",
                    "waitEvents",
                    "tables",
                    "indexes",
                    "tablespaces",
                    "undoIntervals",
                    "settings",
                    "changes")) {
                assertThat(source.path(field).isArray()).as(field).isTrue();
            }
            for (String field : List.of("vitalSigns", "timeModel")) {
                for (JsonNode metric : source.path(field)) {
                    assertThat(metric.has("value")).isTrue();
                    assertThat(metric.path("value").isNull()
                                    || metric.path("value").isTextual())
                            .as("exact metric value: %s", metric.path("id"))
                            .isTrue();
                    assertThat(metric.path("unit").asText()).isNotBlank();
                    assertThat(metric.path("source").asText()).isNotBlank();
                }
            }
            for (JsonNode statement : source.path("statements")) {
                assertThat(statement.path("executions").isTextual()
                                || statement.path("executions").isNull())
                        .isTrue();
                assertThat(statement.path("sqlText").isTextual()
                                || statement.path("sqlText").isNull())
                        .isTrue();
            }
        }
        assertThat(report.toString()).doesNotContain("\"sqlFullText\"", "\"otherXml\"", "\"fileName\"", "\"hostName\"");
    }

    public static void assertReadSummary(JsonNode summary, JsonNode report) {
        assertThat(summary.path("reportTool").asText()).isEqualTo("get_oracle_report");
        for (String field : List.of("status", "message", "readAt", "dataSourcesRead", "truncated", "limitations")) {
            assertThat(summary.path(field)).as(field).isEqualTo(report.path(field));
        }
        assertThat(summary.path("diagnostics").asInt())
                .isEqualTo(report.path("diagnostics").size());
        assertThat(summary.path("dataSources")).hasSameSizeAs(report.path("dataSources"));
        for (int i = 0; i < report.path("dataSources").size(); i++) {
            JsonNode source = report.path("dataSources").get(i);
            JsonNode summarized = summary.path("dataSources").get(i);
            assertThat(summarized.path("name")).isEqualTo(source.path("name"));
            assertThat(summarized.path("status")).isEqualTo(source.path("status"));
            assertThat(summarized.path("sections")).hasSameSizeAs(source.path("sections"));
            for (int j = 0; j < source.path("sections").size(); j++) {
                JsonNode section = source.path("sections").get(j);
                JsonNode summarizedSection = summarized.path("sections").get(j);
                for (String field : List.of("id", "status", "reason", "rowCount", "truncated")) {
                    assertThat(summarizedSection.path(field)).as(field).isEqualTo(section.path(field));
                }
            }
            for (String rows : List.of("sessions", "statements", "tables", "vitalSigns", "waitEvents")) {
                assertThat(summarized.has(rows)).as(rows).isFalse();
            }
        }
    }

    public static void verify(BootUiHttpProbe probe, String origin, String apiPath) {
        JsonNode panels = probe.get(apiPath + "/panels").json().path("panels");
        assertThat(StreamSupport.stream(panels.spliterator(), false)
                        .anyMatch(panel -> "oracle".equals(panel.path("id").asText())
                                && panel.path("available").asBoolean()))
                .as("the positive contract must not skip an unavailable Oracle panel")
                .isTrue();
        var initial = probe.get(apiPath + "/oracle");
        assertThat(initial.status()).isEqualTo(200);
        assertThat(initial.json().path("status").asText()).isEqualTo("NOT_READ");
        assertThat(initial.json().path("dataSources")).isEmpty();

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Origin", origin);
        probe.cookie("XSRF-TOKEN").ifPresent(token -> headers.put("X-XSRF-TOKEN", token));
        var response = probe.post(apiPath + "/oracle/read", headers);
        assertThat(response.status()).isEqualTo(200);
        JsonNode report = response.json();
        assertRead(report);
        assertThat(probe.get(apiPath + "/oracle").json()).isEqualTo(report);
        var cli = probe.request("POST", apiPath + "/cli/tools/get_oracle_report", headers, "{}");
        assertThat(cli.status()).isEqualTo(200);
        assertThat(cli.json()).isEqualTo(report);
        assertThat(mcp(probe, apiPath, headers, "get_oracle_report")).isEqualTo(report);

        var cliRead = probe.request("POST", apiPath + "/cli/tools/oracle_read", headers, "{}");
        assertThat(cliRead.status()).isEqualTo(200);
        JsonNode cliCached = probe.get(apiPath + "/oracle").json();
        assertRead(cliCached);
        assertReadSummary(cliRead.json(), cliCached);
        JsonNode mcpSummary = mcp(probe, apiPath, headers, "oracle_read");
        JsonNode mcpRead = probe.get(apiPath + "/oracle").json();
        assertRead(mcpRead);
        assertReadSummary(mcpSummary, mcpRead);

        var rejected = probe.post(
                apiPath + "/oracle/read", Map.of("Origin", "https://foreign.invalid", "Sec-Fetch-Site", "cross-site"));
        assertThat(rejected.status()).isEqualTo(403);
        assertThat(rejected.json().path("error").asText()).isNotBlank();
        assertThat(probe.get(apiPath + "/oracle").json()).isEqualTo(mcpRead);
    }

    private static JsonNode mcp(BootUiHttpProbe probe, String apiPath, Map<String, String> headers, String tool) {
        var response = probe.request(
                "POST",
                apiPath + "/mcp",
                headers,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                        + "\",\"arguments\":{}}}");
        assertThat(response.status()).isEqualTo(200);
        JsonNode result = response.json().path("result");
        assertThat(result.path("isError").asBoolean()).isFalse();
        assertThat(result.path("content").isArray()).isTrue();
        try {
            return new ObjectMapper()
                    .readTree(result.path("content").get(0).path("text").asText());
        } catch (IOException ex) {
            throw new AssertionError("Oracle MCP report must be valid JSON", ex);
        }
    }
}
