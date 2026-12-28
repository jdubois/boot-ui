package io.github.jdubois.bootui.webfluxsample;

import io.github.jdubois.bootui.conformance.TailscaleAccessContract;
import io.github.jdubois.bootui.conformance.TailscaleIdentityContract;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
        classes = BootUiWebfluxSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "server.address=127.0.0.1",
            "server.forward-headers-strategy=FRAMEWORK",
            "bootui.tailscale.enabled=ON",
            "bootui.tailscale.protect-application=true",
            "bootui.tailscale.application-only-users=guest@example.org",
            "bootui.tailscale.allowed-users=developer@example.org",
            "bootui.overrides-file=target/tailscale/application-bootui.properties"
        })
class ReactiveTailscaleIntegrationTests {
    @LocalServerPort
    int port;

    @Test
    void enforcesProxyIdentity() {
        TailscaleIdentityContract.verify("http://127.0.0.1:" + port);
        TailscaleAccessContract.verifyApplication("http://127.0.0.1:" + port, "/api/greetings/world");
    }
}

@SpringBootTest(
        classes = BootUiWebfluxSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "server.address=127.0.0.1",
            "bootui.tailscale.enabled=ON",
            "bootui.panels.tailscale-access.enabled=false"
        })
class ReactiveTailscaleDisabledPanelTests {
    @Test
    void hiddenPanelKeepsTheGuard(@LocalServerPort int port) {
        TailscaleAccessContract.verifyDisabled("http://127.0.0.1:" + port);
        TailscaleAccessContract.verifyConsoleOnly("http://127.0.0.1:" + port, "/api/greetings/world");
    }
}
