package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Shared black-box HTTP conformance contract for the BootUI command-line endpoint at
 * {@code /bootui/api/cli}.
 *
 * <p>The whole point of this endpoint is that a {@code bootui} CLI built once works against any BootUI
 * instance, whichever stack it runs on. These tests are what makes that true: they pin the catalog shape,
 * the argument handling, and — most importantly — the HTTP status each refusal produces, since a shell
 * branches on a status code rather than on a message.
 *
 * <p>Every case here goes through the same {@code McpDispatcher} logic MCP uses, so a divergence in panel
 * policy between the two surfaces would show up as a failure here.
 */
public abstract class AbstractCliConformanceTest {

    private static final String CLI = "/bootui/api/cli";

    /**
     * A tool such as {@code architecture_scan} runs a whole scan inside its request, which a loaded runner can stretch
     * past the default 30 s. Implementations raise the server's {@code bootui.cli.execution-timeout} to 60 s, the
     * {@code bootui} CLI's own request budget; the probe waits a little longer, so a true overrun reads as the server's
     * 504 rather than a client timeout.
     */
    private static final Duration CLI_TIMEOUT = Duration.ofSeconds(70);

    protected abstract String baseUrl();

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl());
    }

    private Response invoke(String tool, String body) {
        return invoke(probe(), tool, body);
    }

    private static Response invoke(BootUiHttpProbe probe, String tool, String body) {
        return probe.request(
                "POST", CLI + "/tools/" + tool, Map.of("Content-Type", "application/json"), body, CLI_TIMEOUT);
    }

    private JsonNode catalogEntry(String tool) {
        for (JsonNode entry : probe().get(CLI).json().path("tools")) {
            if (tool.equals(entry.path("name").asText())) {
                return entry;
            }
        }
        throw new AssertionError("Tool " + tool + " is not advertised by this instance");
    }

    @Test
    void testProfileDiffReadContractHoldsWhenEnabled() {
        Response httpResponse = probe().get("/bootui/api/profile-diff");
        assertThat(httpResponse.status()).as(httpResponse.body()).isEqualTo(200);
        assertThat(httpResponse.isJson()).isTrue();
        JsonNode httpBody = httpResponse.json();
        BootUiApiContractCatalog.ReadContract contract =
                BootUiApiContractCatalog.readsByPanel().get("profile-diff");
        for (String field : contract.requiredFields().keySet()) {
            assertThat(httpBody.has(field)).as("profile-diff.%s", field).isTrue();
        }

        Response cliResponse = invoke("get_profile_diff", "{}");
        assertThat(cliResponse.status()).as(cliResponse.body()).isEqualTo(200);
        for (String field : contract.requiredFields().keySet()) {
            assertThat(cliResponse.json().has(field))
                    .as("CLI get_profile_diff.%s", field)
                    .isTrue();
        }
    }

    @Test
    void testLowFootprintControlsPreserveRealCaptureLifecycleWithoutMcp() {
        LowFootprintContract.verify((tool, arguments) -> {
            Response response = invoke(tool, arguments);
            assertThat(response.status()).as("%s: %s", tool, response.body()).isEqualTo(200);
            return response.json();
        });
        try {
            assertThat(invoke("enable_low_footprint", "{}").status()).isEqualTo(200);
            for (JsonNode entry : probe().get(CLI).json().path("tools")) {
                String name = entry.path("name").asText();
                if (name.startsWith("resume_")
                        || name.equals("start_method_probe")
                        || name.equals("start_resource_profile")) {
                    Response response =
                            invoke(name, name.equals("start_method_probe") ? "{\"id\":\"Example#method\"}" : "{}");
                    assertThat(response.status()).as(name).isEqualTo(409);
                    assertThat(response.body()).contains("disable_low_footprint");
                }
            }
        } finally {
            assertThat(invoke("disable_low_footprint", "{}").status()).isEqualTo(200);
        }
        for (String name : java.util.List.of("get_low_footprint", "enable_low_footprint", "disable_low_footprint")) {
            JsonNode entry = catalogEntry(name);
            assertThat(entry.path("schema").asText()).isEqualTo("NONE");
            assertThat(entry.path("panel").asText()).isEqualTo("live-memory");
        }
    }

    @Test
    void testCliResourceProfileLifecycleAndBaselineComparison() {
        JsonNode statusEntry = catalogEntry("get_resource_profile");
        assertThat(statusEntry.path("schema").asText()).isEqualTo("QUERY");
        assertThat(statusEntry.path("panel").asText()).isEqualTo("runtime-insights");
        assertThat(statusEntry.path("action").asBoolean()).isFalse();

        Response initial = invoke("get_resource_profile", "{}");
        assertThat(initial.status()).as(initial.body()).isEqualTo(200);
        if ("UNAVAILABLE".equals(initial.json().path("state").asText())) {
            return;
        }
        try {
            Response started = invoke("start_resource_profile", "{}");
            assertThat(started.status()).as(started.body()).isEqualTo(200);
            Response stoppedFirst = invoke("stop_resource_profile", "{}");
            assertThat(stoppedFirst.status()).as(stoppedFirst.body()).isEqualTo(200);
            assertThat(stoppedFirst.json().path("state").asText()).isEqualTo("COMPLETED");

            Response pinned = invoke("pin_resource_profile_baseline", "{}");
            assertThat(pinned.status()).as(pinned.body()).isEqualTo(200);
            assertThat(pinned.json().path("baselinePinned").asBoolean()).isTrue();

            assertThat(invoke("start_resource_profile", "{}").status()).isEqualTo(200);
            Response stoppedSecond = invoke("stop_resource_profile", "{}");
            assertThat(stoppedSecond.status()).as(stoppedSecond.body()).isEqualTo(200);
            assertThat(stoppedSecond
                            .json()
                            .path("comparison")
                            .path("baselineSource")
                            .asText())
                    .isEqualTo("PINNED");
        } finally {
            Response cleared = invoke("clear_resource_profile_baseline", "{}");
            assertThat(cleared.status()).as(cleared.body()).isEqualTo(200);
            assertThat(cleared.json().path("baselinePinned").asBoolean()).isFalse();
        }
    }

    @Test
    void testPentestingToolsApplyLiveDismissalsToScanAndCachedRead() {
        PentestingDismissalContract.verify(
                probe(),
                "/bootui/api",
                Path.of("target/cli-conformance/boot-ui.yml"),
                () -> PentestingDismissalContract.response(invoke("pentest_scan", "{}")),
                () -> PentestingDismissalContract.response(invoke("get_pentest_report", "{}")));
    }

    @Test
    void testCliRestApiReportReturnsTheCachedExposureInventory() {
        assertThat(invoke("rest_api_scan", "{}").status()).isEqualTo(200);
        Response cached = invoke("get_rest_api_report", "{}");
        assertThat(cached.status()).isEqualTo(200);
        JsonNode exposure = cached.json().path("exposure");
        assertThat(exposure.path("status").asText()).isIn("AVAILABLE", "PARTIAL");
        assertThat(exposure.path("endpoints").isArray()).isTrue();
        assertThat(probe().get("/bootui/api/rest-api").json().path("exposure")).isEqualTo(exposure);
    }

    @Test
    void testCliIgnoredSecurityRuleRegistrationMatchesTheNativePlatform() {
        String platform =
                probe().get("/bootui/api/panels").json().path("platform").asText();
        assertThat(platform).isIn("spring-boot", "spring-boot-reactive", "quarkus");
        Response scanned = invoke("security_scan", "{}");
        assertThat(scanned.status()).isEqualTo(200);
        String scanId = scanned.json().path("violationDetails").path("scanId").asText();
        assertThat(scanId).isNotBlank();
        Response detail =
                invoke("get_security_rule_violations", "{\"id\":\"SEC-AUTHZ-006\",\"scanId\":\"" + scanId + "\"}");
        assertThat(detail.status()).as("detail response: %s", detail.body()).isEqualTo(400);
        assertThat(detail.json().path("error").asText())
                .isEqualTo(
                        "spring-boot".equals(platform)
                                ? AdvisorScanState.NO_FINDINGS_MESSAGE
                                : AdvisorScanState.UNKNOWN_RULE_MESSAGE);
    }

    @Test
    void testCliCatalogDescribesTheToolsThisInstanceExposes() {
        assertCatalog(probe());
    }

    public static void assertCatalog(BootUiHttpProbe probe) {
        Response response = probe.get(CLI);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
        JsonNode body = response.json();
        assertThat(body.path("enabled").asBoolean()).isTrue();
        assertThat(body.path("serverName").asText()).isEqualTo("bootui");
        assertThat(body.path("endpoint").asText()).isEqualTo(CLI);
        assertThat(body.path("maxResults").asInt()).isPositive();
        assertThat(body.path("tools").isArray()).isTrue();
        assertThat(body.path("tools")).isNotEmpty();
        assertThat(body.path("toolCount").asInt()).isEqualTo(body.path("tools").size());

        JsonNode tool = body.path("tools").get(0);
        assertThat(tool.path("name").asText()).isNotBlank();
        assertThat(tool.path("description").asText()).isNotBlank();
        assertThat(tool.path("panel").asText()).isNotBlank();
        assertThat(tool.path("schema").asText()).isIn("NONE", "LIMIT", "QUERY_LIMIT", "QUERY", "ID", "RULE_VIOLATIONS");
        assertThat(tool.path("arguments").isArray()).isTrue();
        assertThat(tool.path("action").isBoolean()).isTrue();
        assertThat(tool.path("panelEnabled").isBoolean()).isTrue();
        assertThat(tool.path("panelReadOnly").isBoolean()).isTrue();
    }

    @Test
    void testCliBuildToolsFollowProjectAvailabilityAndShareTheCachedAdvisorSnapshot() {
        Map<String, Boolean> available = new java.util.HashMap<>();
        for (JsonNode panel : probe().get("/bootui/api/panels").json().path("panels")) {
            available.put(panel.path("id").asText(), panel.path("available").asBoolean());
        }
        Map<String, JsonNode> tools = new java.util.HashMap<>();
        for (JsonNode tool : probe().get(CLI).json().path("tools")) {
            tools.put(tool.path("name").asText(), tool);
        }
        assertThat(tools.containsKey("get_build_report")).isEqualTo(available.get("build"));
        for (String name : java.util.List.of(
                "get_build_advisor_report", "build_advisor_scan", "get_build_advisor_rule_violations")) {
            assertThat(tools.containsKey(name)).as(name).isEqualTo(available.get("build-advisor"));
        }
        if (tools.containsKey("get_build_report")) {
            Response history = invoke("get_build_report", "{}");
            assertThat(history.status()).as(history.body()).isEqualTo(200);
            assertThat(history.json().path("builds").isArray()).isTrue();
            assertThat(history.json().path("available").isBoolean()).isTrue();
            for (JsonNode build : history.json().path("builds")) {
                JsonNode parallelism = build.path("parallelism");
                if (parallelism.isNull() || parallelism.isMissingNode()) continue;
                int capacity = parallelism.path("workerCapacity").asInt();
                assertThat(capacity).isBetween(1, build.path("requestedWorkers").asInt());
                assertThat(parallelism.path("peakModules").asInt()).isBetween(0, capacity);
                assertThat(parallelism.path("averageModules").asDouble(-1)).isBetween(0.0, (double) capacity);
                assertThat(parallelism.path("utilizationPercent").asDouble(-1)).isBetween(0.0, 100.0);
                assertThat(parallelism.path("underfilledPeriods").isArray()).isTrue();
                assertThat(parallelism.path("underfilledPeriods").size()).isLessThanOrEqualTo(10);
            }
        } else {
            assertThat(invoke("get_build_report", "{}").status()).isEqualTo(404);
        }
        if (!tools.containsKey("build_advisor_scan")) {
            return;
        }
        Response scan = invoke("build_advisor_scan", "{}");
        assertThat(scan.status()).as(scan.body()).isEqualTo(200);
        JsonNode summary = scan.json();
        assertThat(summary.path("reportTool").asText()).isEqualTo("get_build_advisor_report");
        assertThat(summary.path("detailsTool").asText()).isEqualTo("get_build_advisor_rule_violations");
        assertThat(summary.has("rules")).isFalse();
        Response cached = invoke("get_build_advisor_report", "{}");
        assertThat(cached.status()).as(cached.body()).isEqualTo(200);
        JsonNode report = cached.json();
        assertThat(report.path("rules").isArray()).isTrue();
        assertThat(report.path("workspace").path("tool").asText())
                .isEqualTo(available.get("build") ? "MAVEN" : "GRADLE");
        assertThat(report.path("workspace"))
                .isEqualTo(probe().get("/bootui/api/build-advisor").json().path("workspace"));
        long tips = report.path("rules")
                .valueStream()
                .filter(rule -> "TIP".equals(rule.path("status").asText()))
                .count();
        assertThat(summary.path("tipCount").asLong(-1)).isEqualTo(tips);
        assertThat(report.path("violationDetails").path("scanId").asText("")).isNotBlank();
        assertThat(summary.path("violationDetails").path("scanId"))
                .isEqualTo(report.path("violationDetails").path("scanId"));
        assertThat(summary.path("severityCounts")).isEqualTo(report.path("severityCounts"));
        assertThat(summary.path("evidence")).isEqualTo(report.path("evidence"));
        if (!summary.path("topFindings").isEmpty()) {
            JsonNode rule = summary.path("topFindings").get(0);
            String scanId = report.path("violationDetails").path("scanId").asText();
            Response page = invoke(
                    "get_build_advisor_rule_violations",
                    "{\"id\":\"" + rule.path("id").asText() + "\",\"scanId\":\"" + scanId + "\",\"limit\":1}");
            assertThat(page.status()).as(page.body()).isEqualTo(200);
            assertThat(page.json().path("scanId").asText()).isEqualTo(scanId);
            assertThat(page.json().path("violationCount").asInt())
                    .isEqualTo(rule.path("count").asInt());
            assertThat(page.json().path("page").path("limit").asInt()).isEqualTo(1);
        }
    }

    @Test
    void testCliAdvisorViolationPagesUseTheScanSnapshotAndStrictArguments() {
        JsonNode entry = catalogEntry("get_architecture_rule_violations");
        assertThat(entry.path("schema").asText()).isEqualTo("RULE_VIOLATIONS");
        assertThat(entry.path("command").asText()).contains("architecture violations");
        Response scan = invoke("architecture_scan", "{}");
        assertThat(scan.status()).isEqualTo(200);
        String scanId = scan.json().path("violationDetails").path("scanId").asText();
        assertThat(scanId).isNotBlank();
        assertThat(scan.json().has("results")).isFalse();
        if (!scan.json().path("topFindings").isEmpty()) {
            JsonNode rule = scan.json().path("topFindings").get(0);
            Response page = invoke(
                    "get_architecture_rule_violations",
                    "{\"id\":\"" + rule.path("id").asText() + "\",\"scanId\":\"" + scanId
                            + "\",\"offset\":0,\"limit\":1}");
            assertThat(page.status()).isEqualTo(200);
            assertThat(page.json().path("scanId").asText()).isEqualTo(scanId);
            assertThat(page.json().path("violationCount").asInt())
                    .isEqualTo(rule.path("count").asInt());
            assertThat(page.json().path("page").path("limit").asInt()).isEqualTo(1);
        }
        assertThat(invoke("get_architecture_rule_violations", "{\"id\":\"ARCH-CODE-002\"}")
                        .status())
                .isEqualTo(400);
        assertThat(invoke(
                                "get_architecture_rule_violations",
                                "{\"id\":\"ARCH-CODE-002\",\"scanId\":\"" + scanId + "\",\"offset\":-1}")
                        .status())
                .isEqualTo(400);
        assertThat(invoke(
                                "get_architecture_rule_violations",
                                "{\"id\":\"ARCH-CODE-002\",\"scanId\":\"stale-snapshot\"}")
                        .status())
                .isEqualTo(409);
        assertThat(invoke("get_architecture_report", "{}")
                        .json()
                        .path("violationDetails")
                        .path("scanId")
                        .asText())
                .isEqualTo(scanId);
    }

    @Test
    void testCliCatalogIsServedWithoutEnablingTheMcpServer() {
        // The MCP server is off in every conformance profile. If the catalog still answers, the CLI does not
        // inherit the MCP toggle as a prerequisite — the reason this endpoint exists at all.
        Response mcp = probe().request(
                        "POST",
                        "/bootui/api/mcp",
                        Map.of("Content-Type", "application/json"),
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");
        assertThat(mcp.json().path("error").path("code").asInt()).isEqualTo(-32000);

        assertThat(probe().get(CLI).status()).isEqualTo(200);
        assertThat(invoke("get_overview", "{}").status()).isEqualTo(200);
    }

    @Test
    void testCliReadToolReturnsThePayloadWithoutAJsonRpcEnvelope() {
        assertReadPayload(probe());
    }

    public static void assertReadPayload(BootUiHttpProbe probe) {
        Response response = invoke(probe, "get_overview", "{}");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
        assertThat(response.json().isObject()).isTrue();
        assertThat(response.json().has("jsonrpc")).isFalse();
        assertThat(response.json().has("result")).isFalse();
    }

    @Test
    void testCliLogTailToolFollowsTheExposurePolicy() {
        LogTailExposureContract contract = new LogTailExposureContract().log();

        contract.assertMaskedIn(cliLogTail(), "bootui logs tail");
        LogTailExposureContract.withExposure(
                "METADATA_ONLY",
                null,
                () -> contract.assertOmittedIn(cliLogTail(), "bootui logs tail (METADATA_ONLY)"));
        LogTailExposureContract.withExposure(
                "FULL", null, () -> contract.assertVerbatimIn(cliLogTail(), "bootui logs tail (FULL)"));
    }

    private JsonNode cliLogTail() {
        Response response = invoke("get_log_tail", "{}");
        assertThat(response.status()).isEqualTo(200);
        return response.json().path("entries");
    }

    @Test
    void testCliReadToolAcceptsAnEmptyBody() {
        assertEmptyBodyAccepted(probe());
    }

    public static void assertEmptyBodyAccepted(BootUiHttpProbe probe) {
        Response response = probe.request("POST", CLI + "/tools/get_overview", Map.of(), null);

        assertThat(response.status()).isEqualTo(200);
    }

    @Test
    void testCliSearchToolAcceptsQueryAndLimit() {
        assertQueryAndLimitAccepted(probe());
    }

    public static void assertQueryAndLimitAccepted(BootUiHttpProbe probe) {
        Response response = invoke(probe, "get_config", "{\"query\":\"spring\",\"limit\":5}");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
    }

    @Test
    void testCliUnknownToolIsNotFound() {
        assertUnknownToolNotFound(probe());
    }

    public static void assertUnknownToolNotFound(BootUiHttpProbe probe) {
        Response response = invoke(probe, "no_such_tool", "{}");

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.json().path("error").asText()).contains("no_such_tool");
    }

    /**
     * The agent's commands without the BootUI agent ({@code docs/PLAN-v2.md} M5-10's acceptance pass): the catalog
     * lists {@code bootui agent status}, which answers that the agent is not attached and why, and none of the commands
     * that need one of its sensors, which answer 404 as a command this instance does not serve, never an empty success.
     */
    @Test
    void testCliAgentCommandsSayTheAgentIsNotAttachedAndTheOthersAreNotServed() {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                JavaAgentPresence.detached(), "this JVM runs with the BootUI agent attached");
        java.util.List<String> listed = new java.util.ArrayList<>();
        probe().get(CLI)
                .json()
                .path("tools")
                .forEach(tool -> listed.add(tool.path("name").asText()));
        assertThat(listed).contains("get_agent_status");
        assertThat(listed).doesNotContainAnyElementsOf(JavaAgentPresence.AGENT_SENSOR_TOOLS);

        Response status = invoke("get_agent_status", "{}");
        assertThat(status.status()).isEqualTo(200);
        assertThat(status.json().path("state").asText()).isEqualTo("NOT_ATTACHED");
        assertThat(status.json().path("reason").asText()).isNotBlank();

        for (String tool : JavaAgentPresence.AGENT_SENSOR_TOOLS) {
            Response response = invoke(tool, "{}");
            assertThat(response.status()).as("%s without the agent", tool).isEqualTo(404);
            assertThat(response.json().path("error").asText()).contains(tool);
        }
    }

    @Test
    void testCliArgumentTheToolDoesNotDeclareIsRejected() {
        assertUndeclaredArgumentRejected(probe());
    }

    public static void assertUndeclaredArgumentRejected(BootUiHttpProbe probe) {
        Response response = invoke(probe, "get_overview", "{\"id\":\"anything\"}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().path("error").asText()).isNotBlank();
    }

    @Test
    void testCliPropertyOutsideEveryToolSchemaIsRejectedRatherThanIgnored() {
        assertUnknownPropertyRejected(probe());
    }

    public static void assertUnknownPropertyRejected(BootUiHttpProbe probe) {
        // A misspelled filter must not come back as a successful, unfiltered report: the body reaches the
        // dispatcher verbatim, so binding cannot quietly drop what the tool never declared.
        Response response = invoke(probe, "get_config", "{\"q\":\"spring\"}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().path("error").asText()).contains("q");
    }

    @Test
    void testCliArgumentOfTheWrongTypeIsRejected() {
        assertWrongArgumentTypeRejected(probe());
    }

    public static void assertWrongArgumentTypeRejected(BootUiHttpProbe probe) {
        Response response = invoke(probe, "get_config", "{\"limit\":\"ten\"}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().path("error").asText()).isNotBlank();
    }

    @Test
    void testCliRequestProfileRefusesAnIdNeitherRetentionWindowHas() {
        String id = "conformance-unknown-request";
        assertThat(catalogEntry("get_request_profile").path("panel").asText()).isEqualTo("activity");

        Response cli = invoke("get_request_profile", "{\"id\":\"" + id + "\"}");
        assertThat(cli.status())
                .as("an unknown id is the caller's mistake, so the CLI exits with an error")
                .isEqualTo(400);
        assertThat(cli.json().path("error").asText()).contains(id, "journal", "buffer", "get_live_activity");
    }

    @Test
    void testCliRuntimeInsightsCommandsAnswerOnEveryStack() {
        assertThat(catalogEntry("get_runtime_insights").path("command").asText())
                .isEqualTo("insights list");
        Response list = invoke("get_runtime_insights", "{\"query\":\"\",\"limit\":2}");
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.json().has("coverage")).isTrue();
        assertThat(list.json().path("insufficient").isIntegralNumber()).isTrue();
        assertThat(list.json().path("partial").isIntegralNumber()).isTrue();
        assertThat(list.json().path("observations").size()).isLessThanOrEqualTo(2);
        assertThat(invoke("get_runtime_insights", "{}")
                        .json()
                        .path("observations")
                        .size())
                .as("bootui insights list without --limit gets the compact default")
                .isLessThanOrEqualTo(8);
        for (JsonNode observation : invoke("get_runtime_insights", "{}").json().path("observations")) {
            assertThat(observation.path("listed").asBoolean(false))
                    .as("bootui insights list shows only rows listed by default (M4-19)")
                    .isTrue();
        }
        assertThat(invoke("get_runtime_insights", "{\"query\":\"all\"}").status())
                .isEqualTo(200);
        Response comparison = invoke("get_runtime_run_comparison", "{\"id\":\"previous\"}");
        assertThat(comparison.status()).isEqualTo(200);
        assertThat(comparison.json().path("status").asText()).isNotBlank();
        assertThat(invoke("get_runtime_insight", "{}").status()).isEqualTo(400);
        assertThat(invoke("get_runtime_insight", "{}").json().path("error").asText())
                .as("a missing id names the command that lists the ids")
                .contains("get_runtime_insights");
        Response unknown = invoke("get_runtime_insight", "{\"id\":\"conformance-unknown-observation\"}");
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.json().path("error").asText())
                .contains("conformance-unknown-observation", "get_runtime_insights");
    }

    @Test
    void testCliRequestProfileRequiresAnId() {
        assertThat(invoke("get_request_profile", "{}").status()).isEqualTo(400);
    }

    @Test
    void testCliMissingRequiredIdIsRejected() {
        Response response = invoke("get_exception_detail", "{}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().path("error").asText()).isNotBlank();
    }

    @Test
    void testCliAgentSensorSwitchesRejectMissingAndUnsupportedIds() {
        for (String tool : java.util.List.of("enable_agent_sensor", "disable_agent_sensor")) {
            JsonNode entry = catalogEntry(tool);
            assertThat(entry.path("panel").asText()).isEqualTo("java-agent");
            assertThat(entry.path("action").asBoolean()).isTrue();
            assertThat(entry.path("command").asText())
                    .isEqualTo(tool.equals("enable_agent_sensor") ? "agent sensor enable" : "agent sensor disable");
            assertThat(invoke(tool, "{}").status()).isEqualTo(400);
            Response invalid = invoke(tool, "{\"id\":\"executors\"}");
            assertThat(invalid.status()).isEqualTo(400);
            assertThat(invalid.json().path("error").asText()).contains("cannot be switched", "executors");
            Response refused = invoke(tool, "{\"id\":\"files\"}");
            assertThat(refused.status()).isEqualTo(409);
            assertThat(refused.json().path("error").asText()).contains("not armed");
        }
    }

    @Test
    void testCliDisabledPanelRefusesItsTools() {
        // Every conformance profile disables the Memory panel. It is deliberately a panel every stack
        // reports as available on any machine: a panel that is *unavailable* drops its tools from the
        // registry entirely, so the refusal under test would be indistinguishable from an unknown tool.
        assertThat(catalogEntry("get_memory_report").path("panelEnabled").asBoolean())
                .as("the profile must disable a panel this instance actually advertises")
                .isFalse();

        Response response = invoke("get_memory_report", "{}");

        assertThat(response.status()).isEqualTo(403);
        assertThat(response.json().path("error").asText()).isNotBlank();
    }

    @Test
    void testCliReadOnlyPanelRefusesActionsButStillServesReads() {
        // Every conformance profile marks the Heap Dump panel read-only.
        assertThat(invoke("analyze_heap_dump", "{}").status()).isEqualTo(403);
        assertThat(invoke("get_heap_dump_report", "{}").status()).isEqualTo(200);
    }

    @Test
    void testCliGetRejectsToolInvocation() {
        assertGetRejected(probe());
    }

    public static void assertGetRejected(BootUiHttpProbe probe) {
        Response response = probe.get(CLI + "/tools/get_overview");

        assertThat(response.status()).isIn(404, 405);
    }
}
