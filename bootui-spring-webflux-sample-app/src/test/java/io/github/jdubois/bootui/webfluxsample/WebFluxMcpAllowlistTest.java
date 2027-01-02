package io.github.jdubois.bootui.webfluxsample;

import io.github.jdubois.bootui.conformance.McpAllowlistContract;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        classes = BootUiWebfluxSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "bootui.overrides-file=target/mcp-allowlist/application-bootui.properties",
            "bootui.mcp.enabled=OFF",
            "bootui.mcp.allowlist=" + McpAllowlistContract.TOOLS
        })
class WebFluxMcpAllowlistTest {
    @Test
    void restrictsOnlyMcp(@LocalServerPort int port) throws Exception {
        McpAllowlistContract.verify("http://localhost:" + port, false);
    }
}

@SpringBootTest(
        classes = BootUiWebfluxSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "bootui.overrides-file=target/mcp-allowlist/application-bootui.properties",
            "bootui.read-only=true",
            "bootui.mcp.allowlist=" + McpAllowlistContract.TOOLS
        })
class WebFluxMcpAllowlistReadOnlyTest {
    @Test
    void preservesGlobalReadOnly(@LocalServerPort int port) {
        McpAllowlistContract.verifyReadOnly("http://localhost:" + port);
        io.github.jdubois.bootui.conformance.TailscaleAccessContract.verifyReadOnly("http://localhost:" + port);
    }
}
