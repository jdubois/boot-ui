package io.github.jdubois.bootui.quarkus4.it;

import io.github.jdubois.bootui.conformance.TailscaleIdentityContract;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.net.URL;
import java.util.Map;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(BootUiTailscaleTest.On.class)
class BootUiTailscaleTest {
    @TestHTTPResource
    URL baseUrl;

    @Test
    void enforcesProxyIdentity() {
        TailscaleIdentityContract.verify(baseUrl.toExternalForm());
    }

    public static class On implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("bootui.tailscale.enabled", "ON", "bootui.tailscale.allowed-users", "developer@example.org");
        }
    }
}
