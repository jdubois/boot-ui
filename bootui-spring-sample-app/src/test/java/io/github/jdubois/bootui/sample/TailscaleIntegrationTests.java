package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.TailscaleAccessContract;
import io.github.jdubois.bootui.conformance.TailscaleIdentityContract;
import java.util.Map;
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
        TailscaleAccessContract.verifySwitchOnlyAffectsConsole("http://127.0.0.1:" + port, "/api/hello");
        var probe = new BootUiHttpProbe("http://127.0.0.1:" + port);
        assertThat(probe.get("/api/secure", Map.of("Tailscale-User-Login", "developer@example.org"))
                        .status())
                .isEqualTo(401);
        assertThat(probe.get("/api/secure", Map.of("Tailscale-User-Login", "other@example.org"))
                        .status())
                .isEqualTo(401);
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
        TailscaleAccessContract.verifyConsoleOnly("http://127.0.0.1:" + port, "/api/hello");
    }
}

@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=dev",
            "spring.docker.compose.enabled=false",
            "server.address=127.0.0.1",
            "spring.mvc.servlet.path=/mvc",
            "bootui.tailscale.enabled=ON",
            "bootui.tailscale.allowed-users=developer@example.org"
        })
class TailscaleServletMountTests {
    @Test
    void onlyThePrefixedConsoleChecksIdentity(@LocalServerPort int port) {
        var probe = new BootUiHttpProbe("http://127.0.0.1:" + port);
        var guest = Map.of("Tailscale-User-Login", "guest@example.org");
        assertThat(probe.get("/mvc/api/hello", guest).status()).isEqualTo(200);
        assertThat(probe.get("/mvc/bootui/api/tailscale-access")
                        .json()
                        .path("uiPath")
                        .asText())
                .isEqualTo("/mvc/bootui");
        assertThat(probe.get("/mvc/bootui/api/panels").status()).isEqualTo(200);
        assertThat(probe.get("/mvc/bootui/api/panels", guest).status()).isEqualTo(403);
        assertThat(probe.get("/mvc/bootui/", guest).status()).isEqualTo(403);
    }
}
