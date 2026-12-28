package io.github.jdubois.bootui.quarkus.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import io.quarkus.runtime.LaunchMode;
import io.smallrye.config.EnvConfigSource;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpServerStateTest {

    @Test
    void allowlistDistinguishesAbsenceFromClearedAndIndexedValues() {
        var producer = new BootUiMcpProducer();
        assertThat(producer.mcpToolAllowlist(new SmallRyeConfigBuilder().build()))
                .isSameAs(McpToolAllowlist.UNRESTRICTED);
        var defaults = new PropertiesConfigSource(Map.of("bootui.mcp.allowlist", "get_overview"), "defaults", 100);
        var env = new EnvConfigSource(Map.of("BOOTUI_MCP_ALLOWLIST", "get_health"), 300);
        assertThat(producer.mcpToolAllowlist(
                        new SmallRyeConfigBuilder().withSources(env).build()))
                .isNotSameAs(McpToolAllowlist.UNRESTRICTED);
        for (var source : List.of(
                new EnvConfigSource(Map.of("BOOTUI_MCP_ALLOWLIST", ""), 300),
                new EnvConfigSource(Map.of("BOOTUI_MCP_ALLOWLIST_0", "get_health"), 300),
                new PropertiesConfigSource(Map.of("bootui.mcp.allowlist[0]", "get_health"), "indexed", 300),
                new PropertiesConfigSource(Map.of("bootui.mcp.allowlist.tools", "get_health"), "map", 300),
                new PropertiesConfigSource(Map.of("bootui.mcp.allowlist", "get_health,"), "csv", 300))) {
            var config =
                    new SmallRyeConfigBuilder().withSources(defaults, source).build();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> producer.mcpToolAllowlist(config))
                    .withMessageContaining("bootui.mcp.allowlist");
        }
    }

    @Test
    void unresolvedAllowlistDoesNotBlameAValidFirstEntry() {
        var config = new SmallRyeConfigBuilder()
                .addDefaultInterceptors()
                .withDefaultValue("bootui.mcp.allowlist", "hibernate_scan,${missing.tools}")
                .build();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new BootUiMcpProducer().mcpToolAllowlist(config))
                .withMessageContaining("bootui.mcp.allowlist could not be resolved");
    }

    @Test
    void launchDefaultsOnlyAnAbsentModeAndVetoSurvivesLiveToggle() {
        LaunchSignal launch = new LaunchSignal(Path.of("launch"), true, true);
        var defaults = new SmallRyeConfigBuilder().build();
        for (var mode : LaunchMode.values()) {
            var state = BootUiMcpProducer.mcpServerState(defaults, null, mode);
            assertThat(state.isEnabled()).isEqualTo(mode == LaunchMode.DEVELOPMENT);
            assertThat(state.overridden()).isFalse();
        }
        assertThat(BootUiMcpProducer.mcpServerState(defaults, launch, LaunchMode.DEVELOPMENT)
                        .isEnabled())
                .isTrue();
        for (String mode : List.of("OFF", "AUTO", "")) {
            var config = new SmallRyeConfigBuilder()
                    .withDefaultValue("bootui.mcp.enabled", mode)
                    .build();
            assertThat(BootUiMcpProducer.mcpServerState(config, launch, LaunchMode.DEVELOPMENT)
                            .isEnabled())
                    .isFalse();
        }

        var config = new SmallRyeConfigBuilder()
                .withDefaultValue("bootui.mcp.enabled", "ON")
                .build();
        McpServerState vetoed = BootUiMcpProducer.mcpServerState(
                config, new LaunchSignal(launch.directory(), true, false), LaunchMode.DEVELOPMENT);
        assertThat(vetoed.configuredEnabled()).isTrue();
        assertThat(vetoed.isEnabled()).isFalse();
        assertThat(vetoed.setEnabled(true)).isFalse();
        assertThat(vetoed.isEnabled()).isFalse();
    }

    @Test
    void developmentDoesNotDefaultOnWithRemoteTrustOrExcludedProfiles() {
        for (var settings : List.of(
                Map.of("bootui.allow-non-localhost", "true"),
                Map.of("bootui.trusted-proxies[0]", "192.0.2.0/24"),
                Map.of("bootui.trust-container-gateway", "AUTO"),
                Map.of("bootui.disabled-profiles", "dev"),
                Map.of("smallrye.config.profile.parent", "production"))) {
            var config = new SmallRyeConfigBuilder()
                    .addDefaultInterceptors()
                    .withDefaultValue("smallrye.config.profile", "dev")
                    .withDefaultValues(settings)
                    .build();
            assertThat(BootUiMcpProducer.mcpServerState(config, null, LaunchMode.DEVELOPMENT)
                            .isEnabled())
                    .as(settings.toString())
                    .isFalse();
        }
    }

    @Test
    void normalizesSupportedModesAndFailsClosed() {
        assertThat(new McpServerState(" on ").configuredMode()).isEqualTo("ON");
        assertThat(new McpServerState("AUTO").isEnabled()).isFalse();
        assertThat(new McpServerState(null).configuredMode()).isEqualTo("OFF");
    }

    @Test
    void rejectsUnknownMode() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new McpServerState("sometimes"))
                .withMessage("bootui.mcp.enabled must be ON, OFF, or AUTO");
    }
}
