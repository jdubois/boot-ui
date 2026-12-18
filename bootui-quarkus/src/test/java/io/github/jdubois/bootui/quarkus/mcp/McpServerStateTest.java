package io.github.jdubois.bootui.quarkus.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class McpServerStateTest {

    @Test
    void launchDefaultsOnlyAnAbsentModeAndVetoSurvivesLiveToggle() {
        LaunchSignal launch = new LaunchSignal(Path.of("launch"), true, true);
        var defaults = new SmallRyeConfigBuilder().build();
        assertThat(BootUiMcpProducer.mcpServerState(defaults, null).isEnabled()).isFalse();
        assertThat(BootUiMcpProducer.mcpServerState(defaults, launch).isEnabled())
                .isTrue();
        for (String mode : List.of("OFF", "AUTO", "")) {
            var config = new SmallRyeConfigBuilder()
                    .withDefaultValue("bootui.mcp.enabled", mode)
                    .build();
            assertThat(BootUiMcpProducer.mcpServerState(config, launch).isEnabled())
                    .isFalse();
        }

        var config = new SmallRyeConfigBuilder()
                .withDefaultValue("bootui.mcp.enabled", "ON")
                .build();
        McpServerState vetoed =
                BootUiMcpProducer.mcpServerState(config, new LaunchSignal(launch.directory(), true, false));
        assertThat(vetoed.configuredEnabled()).isTrue();
        assertThat(vetoed.isEnabled()).isFalse();
        assertThat(vetoed.setEnabled(true)).isFalse();
        assertThat(vetoed.isEnabled()).isFalse();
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
