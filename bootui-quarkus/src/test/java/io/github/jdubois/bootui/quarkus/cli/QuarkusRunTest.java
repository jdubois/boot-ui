package io.github.jdubois.bootui.quarkus.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.quarkus.runtime.LaunchMode;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuarkusRunTest {
    @TempDir
    Path work;

    @Test
    void listenerSurvivesDevReloadWithoutAnyCliVerificationResponse() throws IOException {
        LaunchSignal launch = new LaunchSignal(work.resolve("launch"), true, true);
        assertThat(QuarkusRun.Listener.retained(launch)).isNull();
        for (boolean https : List.of(false, true)) {
            var listener = new QuarkusRun.Listener(https, 17385);
            listener.save(launch);
            assertThat(QuarkusRun.Listener.retained(launch)).isEqualTo(listener);
        }
        Files.writeString(work.resolve("quarkus-listener"), "0:false:17385");
        assertThatIllegalStateException().isThrownBy(() -> QuarkusRun.Listener.retained(launch));
    }

    @Test
    void requiresMatchingSignalsAndAllowsReloadInTheSameJvm() throws Exception {
        Path directory = Files.createDirectory(work.resolve("launch")).toRealPath();
        Path marker = directory.resolve(LaunchSignal.MARKER);
        Files.createDirectory(marker.getParent());
        long parent = ProcessHandle.current().parent().orElseThrow().pid();
        Files.writeString(marker, "launcherPid=" + parent + "\nagent=true\nmcp=false\n");
        String path = directory.toString();
        assertThat(QuarkusRun.read(null, null)).isNull();
        assertThatIllegalStateException().isThrownBy(() -> QuarkusRun.read(path, null));
        assertThatIllegalStateException().isThrownBy(() -> QuarkusRun.read(null, path));
        assertThatIllegalStateException().isThrownBy(() -> QuarkusRun.read(path, work.toString()));
        LaunchSignal launch = QuarkusRun.read(path, path);
        assertThat(launch.mcp()).isFalse();
        assertThat(QuarkusRun.read(path, path)).isEqualTo(launch);
    }

    @Test
    void rejectsProductionParentsProfileExclusionsAndRemoteTrustOnlyForLaunches() {
        QuarkusRun.requireCompatible(config(Map.of()));
        for (var settings : List.of(
                Map.of("smallrye.config.profile.parent", "PRODUCTION", "bootui.enabled", "ON"),
                Map.of("%dev.smallrye.config.profile.parent", "prod"),
                Map.of("bootui.disabled-profiles", "dev"),
                Map.of("bootui.enabled-profiles", "local"),
                Map.of("bootui.enabled-profiles", ""),
                Map.of("bootui.enabled", "OFF"),
                Map.of("bootui.enabled", ""),
                Map.of("bootui.enabled", "unknown"),
                Map.of("bootui.allow-non-localhost", "true"),
                Map.of("bootui.trusted-proxies[0]", "10.0.0.0/8"),
                Map.of("bootui.trust-container-gateway", "AUTO"))) {
            Config config = config(settings);
            assertThatIllegalStateException()
                    .as(settings.toString())
                    .isThrownBy(() -> QuarkusRun.requireCompatible(config));
            assertThat(QuarkusRun.agentAllowed(LaunchMode.TEST, config)).isTrue();
            assertThat(QuarkusRun.agentAllowed(LaunchMode.NORMAL, config)).isTrue();
        }
    }

    @Test
    void tlsOnlyLaunchNeverAnnouncesTheHttpPort() {
        LaunchSignal launch = new LaunchSignal(work.resolve("launch"), true, true);
        Config tls = config(Map.of("quarkus.http.insecure-requests", "disabled", "quarkus.http.ssl-port", "9443"));
        assertThat(QuarkusRun.baseUrl(launch, tls, 8080)).isEqualTo("https://localhost:9443");
        assertThat(QuarkusRun.baseUrl(launch, config(Map.of("quarkus.http.insecure-requests", "redirect")), 8080))
                .isNull();
    }

    @Test
    void reportsObservedStateButNoLocationWhenDiscoveryIsDisabled() throws Exception {
        LaunchSignal launch = new LaunchSignal(work.resolve("launch"), true, true);
        Config config = config(Map.of("bootui.cli.instance-discovery.enabled", "false"));
        QuarkusRun.ready(launch, config, true, 9000, false, "DORMANT");
        Properties status = new Properties();
        try (var input = Files.newInputStream(work.resolve("bootui-ready.properties"))) {
            status.load(input);
        }
        assertThat(status)
                .containsEntry("reason", "DISCOVERY_DISABLED")
                .containsEntry("agent", "DORMANT")
                .containsEntry("mcp", "false")
                .doesNotContainKeys("baseUrl", "uiPath", "apiPath", "instanceId");
    }

    private static Config config(Map<String, String> values) {
        return new SmallRyeConfigBuilder()
                .addDefaultInterceptors()
                .withSources(new PropertiesConfigSource(values, "test", 1000))
                .withDefaultValue("smallrye.config.profile", "dev")
                .build();
    }
}
