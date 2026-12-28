package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import io.github.jdubois.bootui.conformance.AbstractBootUiApiConformanceTest;
import io.github.jdubois.bootui.conformance.BootUiApiContractCatalog;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiRawHttpProbe;
import io.github.jdubois.bootui.core.dto.OverviewDto;
import io.github.jdubois.bootui.engine.safety.BootUiSecurityHeaders;
import io.github.jdubois.bootui.engine.safety.LocalhostGuard;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision;
import java.util.ArrayList;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class StandaloneApiTests {
    private static final ObjectMapper JACKSON = new ObjectMapper();

    @Test
    void servesTheCompleteManifestAndOnlyThePromisedReads() throws Exception {
        var expected = JACKSON.readTree(
                getClass().getResource("/io/github/jdubois/bootui/conformance/expected-panels-standalone.json"));
        var config = settings(Map.of("bootui.standalone.base-package", "example.library"));
        try (var app = BootUi.start(config)) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            var response = probe.get("/api/panels");
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.header("Cache-Control")).isEqualTo(BootUiSecurityHeaders.NO_STORE);
            assertThat(response.body().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo(JACKSON.writeValueAsBytes(config.manifest()));
            var manifest = response.json();
            assertThat(manifest.get("platform")).isEqualTo(expected.get("platform"));
            assertThat(manifest.get("panels").size())
                    .isEqualTo(expected.get("panels").size());
            var failures = new ArrayList<String>();
            int index = 0;
            for (var panel : manifest.get("panels")) {
                var golden = expected.get("panels").get(index++);
                String id = panel.get("id").asText();
                assertThat(panel.get("id")).isEqualTo(golden.get("id"));
                assertThat(panel.get("title")).isEqualTo(golden.get("title"));
                assertThat(panel.get("available")).as(id).isEqualTo(golden.get("available"));
                assertThat(panel.get("enabled").booleanValue()).as(id).isTrue();
                var contract = BootUiApiContractCatalog.readsByPanel().get(id);
                if (!panel.get("available").asBoolean()) {
                    assertThat(panel.get("unavailableReason").textValue())
                            .as(id)
                            .isNotBlank();
                    if (contract != null)
                        assertThat(probe.get("/api" + contract.relativePath()).status())
                                .as(id)
                                .isEqualTo(404);
                    continue;
                }
                assertThat(panel.get("unavailableReason").isNull()).isTrue();
                assertThat(contract).as(id).isNotNull();
                var read = probe.get("/api" + contract.relativePath());
                assertThat(read.status()).as(id).isEqualTo(200);
                AbstractBootUiApiConformanceTest.assertJsonContract(id, contract, read.json(), failures);
            }
            assertThat(failures).isEmpty();
            var overview = probe.get("/api/overview");
            var dto = JACKSON.readValue(overview.body(), OverviewDto.class);
            assertThat(dto.frameworkName()).isEqualTo("Plain Java");
            assertThat(dto.activation().localhostOnly()).isTrue();
            assertThat(dto.run().instanceId()).isNotBlank();
            assertThat(overview.body().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo(JACKSON.writeValueAsBytes(dto));
            assertThat(probe.get("/api/cli").json().get("enabled").asBoolean()).isTrue();
            assertThat(probe.get("/api/mcp-server").json().get("enabled").asBoolean())
                    .isFalse();
            assertThat(probe.get("/api/mcp").status()).isEqualTo(405);
        }
    }

    @Test
    void bothShellUrlsUseTheConfiguredBaseAndNoFallbackCanSwallowAnApiOrAssetError() throws Exception {
        try (var app = BootUi.start(
                settings(Map.of("bootui.path", "/local/tools/", "bootui.api-path", "/internal/status/")))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().resolve("/").toString());
            var bare = probe.get("/local/tools");
            assertThat(bare.status()).isEqualTo(200);
            assertThat(bare.body())
                    .contains("<base href=\"/local/tools/\"", "content=\"/internal/status\" name=\"bootui-api-path\"");
            assertThat(bare.header("Content-Security-Policy")).isEqualTo(BootUiSecurityHeaders.CSP_VALUE);
            assertThat(bare.header("Cache-Control")).isEqualTo(BootUiSecurityHeaders.NO_CACHE);
            assertThat(probe.get("/local/tools/").body()).isEqualTo(bare.body());
            assertThat(probe.get("/local/tools/scorecard").body()).isEqualTo(bare.body());
            var asset = Pattern.compile("src=\"\\./(assets/[^\" ]+\\.js)\"").matcher(bare.body());
            assertThat(asset.find()).isTrue();
            var script = probe.get("/local/tools/" + asset.group(1));
            assertThat(script.status()).isEqualTo(200);
            assertThat(script.header("Cache-Control")).isEqualTo(BootUiSecurityHeaders.IMMUTABLE);
            assertThat(probe.get("/internal/status/overview").status()).isEqualTo(200);
            for (String path : new String[] {
                "/bootui",
                "/bootui/api/panels",
                "/local/tools/api/panels",
                "/internal/status/unknown",
                "/local/tools/assets/missing.js",
                "/local/tools/%2e%2e/index.html",
                "/local/tools/other.css"
            }) {
                assertThat(probe.get(path).status()).as(path).isEqualTo(404);
            }
        }
    }

    @Test
    void guardPrecedesRoutingAndRejectsCrossSiteWritesAndForeignHosts() throws Exception {
        try (var app = BootUi.start(settings(Map.of()))) {
            var url = app.url().orElseThrow();
            assertThat(url.getHost()).isEqualTo("127.0.0.1");
            var probe = new BootUiHttpProbe(url.resolve("/").toString());
            var raw = new BootUiRawHttpProbe(probe.origin());
            for (String path : new String[] {"/bootui", "/bootui/api/overview", "/unknown"}) {
                var denied = raw.request(
                        "GET", path, Map.of("Host", "foreign.invalid", "X-Forwarded-Host", "localhost"), null, null);
                assertThat(denied.status()).isEqualTo(403);
                assertThat(denied.json().get("error").asText()).isEqualTo(LocalhostGuard.MESSAGE_DISALLOWED_HOST);
                assertThat(denied.header("X-Frame-Options")).isEqualTo("DENY");
                var cross = probe.post(path, Map.of("Sec-Fetch-Site", "cross-site"));
                assertThat(cross.status()).isEqualTo(403);
                assertThat(cross.json().get("error").asText()).isEqualTo(LocalhostGuard.MESSAGE_CROSS_SITE_WRITE);
            }
            String endpoint = "/bootui/api/overview";
            assertThat(probe.post(endpoint, Map.of("Origin", "https://foreign.invalid"))
                            .status())
                    .isEqualTo(403);
            assertThat(probe.post(endpoint, Map.of("Origin", probe.origin())).status())
                    .isEqualTo(405);
            var headers = new Headers();
            headers.set("Host", "localhost");
            headers.set("Forwarded", "for=127.0.0.1;host=localhost");
            assertThat(StandaloneHandler.decide("GET", "192.0.2.1", headers))
                    .isEqualTo(new LocalhostGuardDecision.Reject(
                            LocalhostGuardDecision.Reason.NON_LOOPBACK_SOURCE,
                            LocalhostGuard.MESSAGE_NON_LOOPBACK_SOURCE));
        }
    }

    @Test
    void manifestAndApiSharePolicyButTheShellStillHasItsOverview() throws Exception {
        var config = settings(Map.of(
                "bootui.panels.threads.enabled",
                "false",
                "bootui.panels.overview.enabled",
                "false",
                "bootui.panels.memory.read-only",
                "true"));
        try (var app = BootUi.start(config)) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            assertThat(probe.get("/api/overview").status()).isEqualTo(200);
            var panels = probe.get("/api/panels").json().get("panels");
            for (var panel : panels) {
                String id = panel.get("id").asText();
                assertThat(panel.get("enabled").asBoolean())
                        .as(id)
                        .isEqualTo(!id.equals("threads") && !id.equals("overview"));
                assertThat(panel.get("readOnly").asBoolean())
                        .as(id)
                        .isEqualTo(java.util.Set.of("memory", "config", "java-agent", "vulnerabilities")
                                .contains(id));
            }
            var threads = probe.get("/api/threads");
            assertThat(threads.status()).isEqualTo(403);
            assertThat(threads.json().get("panel").asText()).isEqualTo("threads");
            var scan = probe.post("/api/memory/scan", Map.of("Origin", probe.origin()));
            assertThat(scan.status()).isEqualTo(403);
            assertThat(scan.json().get("reason").asText()).contains("bootui.panels.memory.read-only=true");
        }
        try (var app =
                BootUi.start(settings(Map.of("bootui.read-only", "true", "bootui.panels.memory.read-only", "false")))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            assertThat(probe.post("/api/memory/scan", Map.of())
                            .json()
                            .get("reason")
                            .asText())
                    .contains("bootui.read-only=true");
        }
    }

    @Test
    void jsonMatchesJacksonForEscapedAndNonAsciiText() throws Exception {
        var message = new StandaloneHandler.Failure("\"\\\n\b\t\f\r\u0000\u001f\u00e9\ud83d\ude00");
        assertThat(StandaloneJson.encode(message)).isEqualTo(JACKSON.writeValueAsBytes(message));
    }
}
