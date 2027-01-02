package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.engine.cli.CliService;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandaloneDiscoveryTests {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String FILE_NAME = RunIdentity.instanceId() + ".json";

    @TempDir
    Path home;

    private StandaloneSettings config(Map<String, String> properties) {
        return StandaloneSettings.read(
                properties::get, Map.of("BOOTUI_ENABLED", "true", "BOOTUI_HOME", home.toString()));
    }

    @Test
    void defaultsToDiscoveryWithoutMcpAndAdvertisesTheLiveOverview() throws Exception {
        Path directory = home.resolve("instances");
        try (var app = BootUi.start(config(Map.of(
                "bootui.mcp.enabled", "false",
                "bootui.standalone.application-name", "  order-service  ",
                "bootui.path", "/local/tools/",
                "bootui.api-path", "/internal/status/")))) {
            var url = app.url().orElseThrow();
            assertThat(url.getPort()).isPositive();
            var lease = JSON.readTree(directory.resolve(FILE_NAME).toFile());
            assertThat(lease.get("baseUrl").asText()).isEqualTo("http://127.0.0.1:" + url.getPort());
            assertThat(lease.get("apiPath").asText()).isEqualTo("/internal/status");
            var overview = new BootUiHttpProbe(lease.get("baseUrl").asText())
                    .get(lease.get("apiPath").asText() + "/overview")
                    .json();
            assertThat(lease.get("appName").asText()).isEqualTo("order-service");
            assertThat(lease.get("appName")).isEqualTo(overview.get("applicationName"));
            assertThat(lease.get("framework").asText()).isEqualTo("Plain Java");
            assertThat(lease.get("instanceId")).isEqualTo(overview.at("/run/instanceId"));
            assertThat(lease.get("runId")).isEqualTo(overview.at("/run/runId"));
            assertThat(lease.get("startedAt")).isEqualTo(overview.at("/run/startedAt"));
        }
        assertThat(directory).isEmptyDirectory();
    }

    @Test
    void directoryOverridesAliasAndOldHandleCannotDeleteTheNextRun() throws Exception {
        var directory = home.resolve("primary");
        var alias = home.resolve("fallback");
        var config = config(Map.of(
                "bootui.cli.instances-dir", directory.toString(),
                "bootui.cli.instance-discovery.instances-dir", alias.toString()));
        Path file = directory.resolve(FILE_NAME);
        String firstRun;
        var first = BootUi.start(config);
        try (first) {
            firstRun = JSON.readTree(file.toFile()).get("runId").asText();
            assertThat(alias).doesNotExist();
            assertThat(home.resolve("instances")).doesNotExist();
        }
        assertThat(file).doesNotExist();
        try (var second = BootUi.start(config)) {
            first.close();
            var lease = JSON.readTree(file.toFile());
            assertThat(lease.get("runId").asText()).isNotEqualTo(firstRun);
            assertThat(lease.get("baseUrl").asText())
                    .isEqualTo("http://127.0.0.1:" + second.url().orElseThrow().getPort());
        }
        assertThat(file).doesNotExist();
    }

    @Test
    void supportsDirectoryAliasAndExplicitOptInOverTestDefaults() throws Exception {
        var alias = home.resolve("fallback");
        try (var app = BootUi.start(settings(Map.of(
                "bootui.cli.instance-discovery.enabled",
                "true",
                "bootui.cli.instance-discovery.instances-dir",
                alias.toString())))) {
            var lease = JSON.readTree(alias.resolve(FILE_NAME).toFile());
            assertThat(lease.get("appName").asText()).isEqualTo("Java application");
            assertThat(lease.get("apiPath").asText()).isEqualTo("/bootui/api");
        }
        assertThat(alias).isEmptyDirectory();
    }

    @Test
    void fallsBackToTheConfiguredUserHomeWithoutBootUiHome() throws Exception {
        var properties = Map.of("user.home", home.toString(), "bootui.enabled", "true");
        var directory = home.resolve(".bootui/instances");
        try (var app = BootUi.start(StandaloneSettings.read(properties::get, Map.of()))) {
            assertThat(directory.resolve(FILE_NAME)).isRegularFile();
        }
        assertThat(directory).isEmptyDirectory();
    }

    @Test
    void disabledConsoleCliOrDiscoveryNeverPublish() throws Exception {
        try (var app = BootUi.start(config(Map.of("bootui.enabled", "false")))) {
            assertThat(app.url()).isEmpty();
            assertThat(home).isEmptyDirectory();
        }
        for (var overrides : List.of(
                Map.of("bootui.cli.enabled", "false", "bootui.cli.instance-discovery.enabled", "true"),
                Map.of("bootui.cli.instance-discovery.enabled", "off"))) {
            try (var app = BootUi.start(config(overrides))) {
                assertThat(app.url()).isPresent();
                assertThat(home).isEmptyDirectory();
            }
        }
    }

    @Test
    void failedStartsNeverPublish() throws Exception {
        try (var occupied = new ServerSocket()) {
            occupied.bind(new InetSocketAddress("127.0.0.1", 0));
            var fixed = config(Map.of("bootui.standalone.port", Integer.toString(occupied.getLocalPort())));
            assertThatThrownBy(() -> BootUi.start(fixed)).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> BootUi.start(config(Map.of("bootui.cli.instance-discovery.enabled", "invalid"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bootui.cli.instance-discovery.enabled");
        assertThat(home).isEmptyDirectory();
    }

    @Test
    void leavesAnExistingOrReplacementFrameworkLeaseAlone() throws Exception {
        Path file = frameworkLease();
        String original = Files.readString(file);
        try (var app = BootUi.start(config(Map.of()))) {
            assertThat(Files.readString(file)).isEqualTo(original);
        }
        assertThat(Files.readString(file)).isEqualTo(original);
        Files.delete(file);
        String replacement;
        try (var app = BootUi.start(config(Map.of()))) {
            assertThat(file).exists();
            replacement = Files.readString(frameworkLease());
        }
        assertThat(Files.readString(file)).isEqualTo(replacement);
    }

    private Path frameworkLease() {
        return CliService.writeInstanceLease(
                RunIdentity.start(),
                "framework",
                "Spring Boot",
                "http://localhost:8080",
                "/bootui/api",
                home.resolve("instances").toString());
    }

    @Test
    void returningFromMainDeletesTheLeaseWithoutKeepingTheHostAlive() throws Exception {
        var output = home.resolve("main.log");
        Path directory = home.resolve("instances");
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Dbootui.enabled=true",
                        "-Dbootui.cli.enabled=true",
                        "-Dbootui.cli.instance-discovery.enabled=true",
                        "-Dbootui.cli.instances-dir=" + directory,
                        "-cp",
                        System.getProperty("java.class.path"),
                        UnclosedMain.class.getName(),
                        directory.toString())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        try {
            assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).as(Files.readString(output)).isZero();
            assertThat(directory).isEmptyDirectory();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static class UnclosedMain {
        public static void main(String[] args) throws IOException {
            BootUi.start();
            if (!Files.isRegularFile(Path.of(args[0], FILE_NAME))) throw new IOException("Missing live lease");
        }
    }
}
