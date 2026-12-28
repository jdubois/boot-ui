package io.github.jdubois.bootui.sample;

import io.github.jdubois.bootui.conformance.TailscaleAccessContract;
import io.github.jdubois.bootui.conformance.TailscaleIdentityContract;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "server.address=127.0.0.1",
            "server.forward-headers-strategy=FRAMEWORK",
            "bootui.tailscale.enabled=ON",
            "bootui.tailscale.allowed-users=developer@example.org",
            "bootui.overrides-file=target/tailscale/application-bootui.properties"
        })
class TailscaleIntegrationTests {
    @LocalServerPort
    int port;

    @Test
    void enforcesProxyIdentity() {
        TailscaleIdentityContract.verify("http://127.0.0.1:" + port);
    }
}

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "server.address=127.0.0.1",
            "bootui.tailscale.enabled=ON",
            "bootui.panels.tailscale-access.enabled=false"
        })
class TailscaleDisabledPanelTests {
    @Test
    void hiddenPanelKeepsTheGuard(@LocalServerPort int port) {
        TailscaleAccessContract.verifyDisabled("http://127.0.0.1:" + port);
    }
}
