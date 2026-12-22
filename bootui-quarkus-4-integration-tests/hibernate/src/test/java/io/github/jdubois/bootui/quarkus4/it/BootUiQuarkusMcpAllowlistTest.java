package io.github.jdubois.bootui.quarkus4.it;

import io.github.jdubois.bootui.conformance.McpAllowlistContract;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.net.URL;
import java.util.Map;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(BootUiQuarkusMcpAllowlistTest.Restricted.class)
class BootUiQuarkusMcpAllowlistTest {
    public static class Restricted implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("bootui.mcp.allowlist", McpAllowlistContract.TOOLS);
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Test
    void restrictsOnlyMcp() throws Exception {
        McpAllowlistContract.verify(baseUrl.toExternalForm(), true);
    }
}

@QuarkusTest
@TestProfile(BootUiQuarkusMcpAllowlistReadOnlyTest.ReadOnly.class)
class BootUiQuarkusMcpAllowlistReadOnlyTest {
    public static class ReadOnly implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "bootui.mcp.allowlist",
                    McpAllowlistContract.TOOLS,
                    "bootui.mcp.enabled",
                    "ON",
                    "bootui.read-only",
                    "true");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Test
    void preservesGlobalReadOnly() {
        McpAllowlistContract.verifyReadOnly(baseUrl.toExternalForm());
    }
}
