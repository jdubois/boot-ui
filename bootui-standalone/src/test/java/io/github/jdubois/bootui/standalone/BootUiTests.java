package io.github.jdubois.bootui.standalone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

class BootUiTests {
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void aCliLaunchHonorsExplicitActivationAndTheMcpVeto(@TempDir Path root) throws Exception {
        var signal = new LaunchSignal(root, false, false);
        var original = new java.util.HashMap<String, String>();
        Map.of("bootui.enabled", "OFF", "bootui.mcp.enabled", "ON", "bootui.cli.instance-discovery.enabled", "false")
                .forEach((key, value) -> original.put(key, System.setProperty(key, value)));
        try {
            for (String mode : new String[] {"OFF", "AUTO", "false"}) {
                System.setProperty("bootui.enabled", mode);
                assertThat(StandaloneSettings.launched(signal).enabled()).isFalse();
            }
            System.setProperty("bootui.enabled", "ON");
            try (var console = BootUi.start(StandaloneSettings.launched(signal))) {
                var probe = new BootUiHttpProbe(console.url().orElseThrow().toString());
                assertThat(probe.get("/api/mcp-server").json().get("enabled").asBoolean())
                        .isFalse();
                assertThat(probe.request(
                                        "POST",
                                        "/api/mcp-server/toggle",
                                        Map.of("Content-Type", "application/json"),
                                        "{\"enabled\":true}")
                                .status())
                        .isEqualTo(403);
            }
        } finally {
            original.forEach((key, value) -> {
                if (value == null) System.clearProperty(key);
                else System.setProperty(key, value);
            });
        }
    }

    @Test
    void requiresExplicitOptInAndSystemPropertiesOverrideEnvironment() throws Exception {
        var env = Map.of("BOOTUI_ENABLED", "true", "BOOTUI_PATH", "/dev/", "BOOTUI_API_PATH", "/internal");
        for (String mode : new String[] {"OFF", "false", "AUTO"}) {
            try (var app = BootUi.start(StandaloneSettings.read(Map.of("bootui.enabled", mode)::get, env))) {
                assertThat(app.url()).isEmpty();
            }
        }
        try (var app = BootUi.start(StandaloneSettings.read(key -> null, Map.of()))) {
            assertThat(app.url()).isEmpty();
        }
        try (var app = BootUi.start(StandaloneSettings.read(key -> null, env))) {
            assertThat(app.url().orElseThrow().getPath()).isEqualTo("/dev/");
            assertThat(new BootUiHttpProbe(app.url().orElseThrow().resolve("/").toString())
                            .get("/internal/panels")
                            .status())
                    .isEqualTo(200);
        }
    }

    @Test
    void invalidAndRemoteSettingsNeverOpenAListener() {
        Map.ofEntries(
                        Map.entry("bootui.enabled", "maybe"),
                        Map.entry("bootui.path", "/"),
                        Map.entry("bootui.api-path", "/bootui"),
                        Map.entry("bootui.allow-non-localhost", "true"),
                        Map.entry("bootui.trust-container-gateway", "ON"),
                        Map.entry("bootui.trusted-proxies", "127.0.0.1"),
                        Map.entry("bootui.allowed-hosts", "example.org"),
                        Map.entry("bootui.panels.threads.enabled", "invalid"),
                        Map.entry("bootui.read-only", "invalid"),
                        Map.entry("bootui.standalone.port", "65536"))
                .forEach((key, value) -> assertThatThrownBy(() ->
                                StandaloneSettings.read(Map.of(key, value)::get, Map.of("BOOTUI_ENABLED", "true")))
                        .as(key)
                        .isInstanceOf(IllegalArgumentException.class));
        assertThatThrownBy(() -> settings(Map.of("bootui.standalone.port", "-1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBindFailureDoesNotClaimTheSlotAndClosingAnOldHandleDoesNotStopTheNewOne() throws Exception {
        StandaloneSettings fixed;
        try (var occupied = new ServerSocket()) {
            occupied.bind(new InetSocketAddress("127.0.0.1", 0));
            fixed = settings(Map.of("bootui.standalone.port", Integer.toString(occupied.getLocalPort())));
            assertThatThrownBy(() -> BootUi.start(fixed)).isInstanceOf(IOException.class);
        }
        var first = BootUi.start(fixed);
        try (first) {
            assertThat(first.url().orElseThrow().getPort()).isEqualTo(fixed.port());
            assertThatThrownBy(() -> BootUi.start(fixed)).isInstanceOf(IllegalStateException.class);
        }
        try (var second = BootUi.start(fixed)) {
            first.close();
            assertThat(new BootUiHttpProbe(second.url().orElseThrow().toString())
                            .get("/api/overview")
                            .status())
                    .isEqualTo(200);
        }
    }

    @Test
    void aPlainMainCanReturnWithoutClosingTheHandle(@TempDir Path temp) throws Exception {
        var output = temp.resolve("main.log");
        var process = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-Dbootui.enabled=true",
                        "-Dbootui.cli.instance-discovery.enabled=false",
                        "-cp",
                        System.getProperty("java.class.path"),
                        PlainMain.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start();
        try {
            assertThat(process.waitFor(15, TimeUnit.SECONDS))
                    .as("listener must not keep the host alive")
                    .isTrue();
            assertThat(process.exitValue())
                    .as(java.nio.file.Files.readString(output))
                    .isZero();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    public static class PlainMain {
        public static void main(String[] args) throws IOException {
            var url = BootUi.start().url().orElseThrow();
            try (var in = url.toURL().openStream()) {
                if (in.read() < 0) throw new IOException("Empty BootUI shell");
            }
        }
    }

    static StandaloneSettings settings(Map<String, String> overrides) {
        return StandaloneSettings.read(
                overrides::get, Map.of("BOOTUI_ENABLED", "ON", "BOOTUI_CLI_INSTANCE_DISCOVERY_ENABLED", "false"));
    }
}
