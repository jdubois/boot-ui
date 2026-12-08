package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import java.net.URL;
import org.junit.jupiter.api.Test;

/**
 * Real-boot checks for the MCP Server panel ({@code McpServerResource}) on Quarkus. This pins that
 * the MCP panel reports a live status (HTTP transport + a non-empty tool catalog) — the full JSON-RPC
 * bridge is exercised separately by {@code BootUiQuarkusMcpResourceTest}.
 */
@QuarkusTest
class BootUiQuarkusAgentPanelsTest {

    @TestHTTPResource
    URL baseUrl;

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe(baseUrl.toExternalForm());
    }

    @Test
    void mcpServerReportsLiveStatus() {
        Response response = probe().get("/bootui/api/mcp-server");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.isJson()).isTrue();
        JsonNode body = response.json();
        // Disabled by default (bootui.mcp.enabled defaults to OFF) but the bridge is fully wired.
        assertThat(body.path("enabled").asBoolean()).isFalse();
        assertThat(body.path("transport").asText()).isEqualTo("http");
        assertThat(body.path("endpoint").asText()).isEqualTo("/bootui/api/mcp");
        assertThat(body.path("toolCount").asInt()).isPositive();
        assertThat(body.path("tools").isArray()).isTrue();
        assertThat(body.path("tools")).isNotEmpty();
    }

    @Test
    void mcpServerPanelAdvertisedAvailable() {
        JsonNode panels = probe().get("/bootui/api/panels").json().path("panels");
        boolean mcpAvailable = false;
        for (JsonNode panel : panels) {
            if ("mcp-server".equals(panel.path("id").asText())) {
                mcpAvailable = panel.path("available").asBoolean();
            }
        }
        assertThat(mcpAvailable).isTrue();
    }
}
