package io.github.jdubois.bootui.quarkus4.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.quarkus.runtime.LaunchMode;
import io.smallrye.config.EnvConfigSource;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import jakarta.enterprise.inject.Instance;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpServerStateTest {

    @Test
    void defaultsOnlyInLocalJvmDevelopment() {
        var config = new SmallRyeConfigBuilder().build();
        for (var mode : LaunchMode.values()) {
            assertThat(BootUiMcpProducer.mcpServerState(config, null, mode).isEnabled())
                    .isEqualTo(mode == LaunchMode.DEVELOPMENT);
        }
        var trusted = new SmallRyeConfigBuilder()
                .withDefaultValue("bootui.trusted-proxies", "192.0.2.0/24")
                .build();
        assertThat(BootUiMcpProducer.mcpServerState(trusted, null, LaunchMode.DEVELOPMENT)
                        .isEnabled())
                .isFalse();
    }

    @Test
    void inactiveNativeConsoleDoesNotResolveTheAllowlist() {
        Instance<McpToolAllowlist> policy = mock();
        try (var activation = mockStatic(BootUiNativeActivation.class)) {
            activation.when(BootUiNativeActivation::isNativeInactive).thenReturn(true);
            new BootUiMcpProducer().validateAllowlist(null, policy);
            verifyNoInteractions(policy);
        }
    }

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
