package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.core.SecretMasker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandaloneDiagnosticsTests {
    @Test
    void configMasksBeforeSearchAndNeverWritesOverrides() throws Exception {
        String key = "standalone.fixture.password";
        String previous = System.setProperty(key, "value-not-for-display");
        try {
            try (var app = BootUi.start(settings(Map.of()))) {
                var http = probe(app);
                var row = http.get("/api/config?q=" + key).json().at("/properties/0");
                assertThat(row.get("name").asText()).isEqualTo(key);
                assertThat(row.get("value").asText()).isEqualTo(SecretMasker.MASKED_VALUE);
                assertThat(http.get("/api/config?q=value-not-for-display")
                                .json()
                                .at("/page/matched")
                                .asInt(-1))
                        .isZero();
                assertThat(http.post("/api/config/overrides", Map.of()).status())
                        .isEqualTo(403);
                assertThat(http.post("/api/vulnerabilities/scan", Map.of()).status())
                        .isEqualTo(403);
                assertThat(http.post("/api/java-agent/sensors/environment", Map.of())
                                .status())
                        .isEqualTo(403);
                assertThat(http.get("/api/java-agent")
                                .json()
                                .at("/setup/snippets")
                                .isEmpty())
                        .isTrue();
            }
            try (var app = BootUi.start(settings(Map.of("bootui.expose-values", "METADATA_ONLY")))) {
                assertThat(probe(app)
                                .get("/api/config?q=java.vendor")
                                .json()
                                .at("/properties/0/value")
                                .isNull())
                        .isTrue();
            }
        } finally {
            if (previous == null) System.clearProperty(key);
            else System.setProperty(key, previous);
        }
        assertThatThrownBy(() -> settings(Map.of("bootui.expose-values", "FULL")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> settings(Map.of("bootui.mask-secrets", "false")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsDoNotScanAndInvalidRequestsPreserveTheLastScan(@TempDir Path root) throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.memory.include-histogram", "false",
                "bootui.standalone.base-package", "example.fixture",
                "bootui.overrides-file", root.resolve("overrides.properties").toString())))) {
            var http = probe(app);
            assertThat(http.get("/api/architecture").json().at("/scan/status").asText())
                    .isEqualTo("NOT_SCANNED");
            assertThat(http.get("/api/architecture")
                            .json()
                            .at("/basePackages/0")
                            .asText())
                    .isEqualTo("example.fixture");
            assertThat(http.get("/api/memory").json().at("/scan/status").asText())
                    .isEqualTo("NOT_SCANNED");
            var scan = http.post("/api/memory/scan", Map.of()).json();
            assertThat(scan.at("/scan/includeHistogram").asBoolean(true)).isFalse();
            assertThat(scan.at("/summary/liveThreads").asInt()).isPositive();
            String id = scan.at("/violationDetails/scanId").asText();
            assertThat(id).isNotBlank();
            var invalid = http.post("/api/memory/scan?includeHistogram=true&includeHistogram=false", Map.of());
            assertThat(invalid.status()).isEqualTo(400);
            assertThat(invalid.json().get("message").asText()).isEqualTo("includeHistogram must be true or false.");
            assertThat(http.get("/api/memory")
                            .json()
                            .at("/violationDetails/scanId")
                            .asText())
                    .isEqualTo(id);
            assertThat(http.get("/api/memory/rules/MEM-TEST-001/violations?scanId=" + id + "&limit=invalid")
                            .status())
                    .isEqualTo(400);
            assertThat(http.get("/api/architecture/rules/ARCH-PKG-001/violations")
                            .status())
                    .isEqualTo(400);
            assertThat(http.post("/api/dismissed-rules/MEM-UNKNOWN-001", Map.of())
                            .status())
                    .isEqualTo(404);
            assertThat(root).isEmptyDirectory();
        }
    }

    @Test
    void tuningUsesJvmFactsWithoutInventingWebEndpoints() throws Exception {
        try (var app = BootUi.start(settings(Map.of()))) {
            var http = probe(app);
            var live = http.get("/api/live-memory").json();
            assertThat(live.at("/kubernetes/healthProbesEnabled").booleanValue())
                    .isFalse();
            assertThat(live.at("/kubernetes/yaml").asText()).doesNotContain("/actuator", "/q/health", "readinessProbe");
            assertThat(http.get("/api/jvm-tuning?totalMemoryMb=4096")
                            .json()
                            .at("/calculation/totalMemoryBytes")
                            .asLong())
                    .isEqualTo(4096L * 1024 * 1024);
            var advice = http.get("/api/jvm-tuning/advisor?targetJavaVersion=25&objective=latency")
                    .json();
            assertThat(advice.get("targetJavaVersion").asInt()).isEqualTo(25);
            assertThat(advice.get("objective").asText()).isEqualTo("LATENCY");
            assertThat(http.get("/api/jvm-tuning/advisor?cpuCores=no").status()).isEqualTo(400);
            assertThat(http.get("/api/jvm-tuning/startup-check")
                            .json()
                            .get("applicable")
                            .asBoolean())
                    .isTrue();
            assertThat(http.get("/api/architecture").status()).isEqualTo(404);
            assertThat(http.post("/api/architecture/scan", Map.of()).status()).isEqualTo(404);
        }
    }

    @Test
    void heapCaptureRequiresConfirmationAndDownloadsAreOptIn(@TempDir Path root) throws Exception {
        var file = Files.writeString(root.resolve("fixture.hprof"), "test bytes");
        String path = "/api/heap-dump/download?name=fixture.hprof";
        try (var app = BootUi.start(settings(
                Map.of("bootui.heap-dump.output-dir", root.toString(), "bootui.heap-dump.capture-enabled", "false")))) {
            var http = probe(app);
            assertThat(http.get(path).status()).isEqualTo(404);
            var headers = Map.of("Content-Type", "application/json");
            for (String body : new String[] {
                "{}", "{\"confirm\":\"true\"}", "{\"confirm\":false}", "{\"confirm\":true,\"confirm\":false}"
            }) {
                assertThat(http.request("POST", "/api/heap-dump/capture", headers, body)
                                .status())
                        .as(body)
                        .isEqualTo(400);
            }
            var disabled = http.request("POST", "/api/heap-dump/capture", headers, "{\"confirm\":true}");
            assertThat(disabled.json().at("/capture/status").asText()).isEqualTo("ERROR");
            assertThat(http.request(
                                    "POST",
                                    "/api/heap-dump/delete",
                                    Map.of("Origin", "https://foreign.invalid"),
                                    "name=fixture.hprof")
                            .status())
                    .isEqualTo(403);
            assertThat(file).exists();
        }
        try (var app = BootUi.start(settings(Map.of(
                "bootui.heap-dump.output-dir", root.toString(), "bootui.heap-dump.allow-raw-download", "true")))) {
            var http = probe(app);
            var response = http.get(path);
            assertThat(response.body()).isEqualTo("test bytes");
            assertThat(response.header("Content-Disposition")).contains("fixture.hprof");
            assertThat(http.get("/api/heap-dump/download?name=../fixture.hprof").status())
                    .isEqualTo(404);
            assertThat(http.request(
                                    "POST",
                                    "/api/heap-dump/delete",
                                    Map.of("Content-Type", "application/x-www-form-urlencoded"),
                                    "name=fixture.hprof")
                            .status())
                    .isEqualTo(200);
            assertThat(file).doesNotExist();
        }
    }

    private static BootUiHttpProbe probe(BootUi app) {
        return new BootUiHttpProbe(app.url().orElseThrow().toString());
    }
}
