package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

/** Synthetic adapter fixtures check policy and binding, not the provenance of a live Serve request. */
public final class TailscaleIdentityContract {
    private static final String LOGIN = "Tailscale-User-Login";
    private static final String USER = "developer@example.org";
    private static final String PANELS = "/bootui/api/panels";

    private TailscaleIdentityContract() {}

    public static void verify(String baseUrl) {
        var probe = new BootUiHttpProbe(baseUrl);
        assertThat(probe.get(PANELS).status()).isEqualTo(200);
        assertThat(probe.get(PANELS, Map.of(LOGIN, USER, "X-Forwarded-For", "192.0.2.10"))
                        .status())
                .isEqualTo(200);
        assertThat(probe.get(PANELS, Map.of(LOGIN, "=?UTF-8?Q?DEVELOPER=40example.org?="))
                        .status())
                .isEqualTo(200);
        for (var header : List.of("X-Forwarded-For", "X-Forwarded-Host", "Tailscale-User-Name")) {
            denied(probe.get(PANELS, Map.of(header, "192.0.2.10")), "BootUI requires a Tailscale user identity.");
        }
        denied(
                probe.get("/bootui/", Map.of(LOGIN, "other@example.org")),
                "BootUI rejected a Tailscale user not on the allow-list.");
        denied(
                probe.get(PANELS, Map.of(LOGIN, USER, "Tailscale-Funnel-Request", "?1")),
                "BootUI does not allow Tailscale Funnel requests.");
        denied(
                probe.requestWithHeaderLines(
                        "GET", PANELS, List.of(Map.entry(LOGIN, USER), Map.entry(LOGIN, USER)), ""),
                "BootUI requires a Tailscale user identity.");
        denied(
                probe.post("/bootui/api/mcp", Map.of(LOGIN, "=?utf-8?q?=FF?=")),
                "BootUI requires a Tailscale user identity.");
        TailscaleAccessContract.verify(probe, Map.of(LOGIN, USER));
    }

    private static void denied(BootUiHttpProbe.Response response, String message) {
        assertThat(response.status()).as(message).isEqualTo(403);
        assertThat(response.json().path("error").asText()).isEqualTo(message);
        assertThat(response.body()).doesNotContain("@example.org");
    }
}
