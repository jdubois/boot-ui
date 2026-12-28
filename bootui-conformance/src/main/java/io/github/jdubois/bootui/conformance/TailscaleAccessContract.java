package io.github.jdubois.bootui.conformance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

public final class TailscaleAccessContract {
    private static final String ROOT = "/bootui/api/tailscale-access";

    private TailscaleAccessContract() {}

    public static void verifyDisabled(String url) {
        var probe = new BootUiHttpProbe(url);
        assertThat(probe.get(ROOT).status()).isEqualTo(403);
        assertThat(probe.get("/bootui/api/panels").status()).isEqualTo(200);
        var marked = probe.get("/bootui/api/panels", Map.of("X-Forwarded-For", "192.0.2.1"));
        assertThat(marked.status()).isEqualTo(403);
        assertThat(marked.json().path("error").asText()).isEqualTo("BootUI requires a Tailscale user identity.");
    }

    public static void verifyReadOnly(String url) {
        var probe = new BootUiHttpProbe(url);
        var status = probe.get(ROOT);
        assertThat(status.status()).isEqualTo(200);
        assertThat(status.json().path("canToggle").asBoolean(true)).isFalse();
        assertThat(status.json().path("enabled").asBoolean(true)).isFalse();
        assertThat(probe.get(ROOT, Map.of("Tailscale-User-Login", "developer@example.org"))
                        .status())
                .isEqualTo(403);
        var denied = probe.request("POST", ROOT + "/toggle", writeHeaders(probe), "{\"enabled\":true}");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.json().path("panel").asText()).isEqualTo("tailscale-access");
        assertThat(probe.get(ROOT)
                        .json()
                        .at("/accessLog/byReason/TOGGLE_REFUSED")
                        .asLong())
                .isEqualTo(
                        status.json().at("/accessLog/byReason/TOGGLE_REFUSED").asLong() + 1);
    }

    static Map<String, String> writeHeaders(BootUiHttpProbe probe) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Origin", probe.origin());
        probe.cookie("XSRF-TOKEN").ifPresent(token -> headers.put("X-XSRF-TOKEN", token));
        return headers;
    }

    static void verify(BootUiHttpProbe probe, Map<String, String> admitted) {
        var direct = probe.get(ROOT);
        assertThat(direct.status()).isEqualTo(200);
        assertThat(direct.json().path("canToggle").asBoolean()).isTrue();
        assertThat(direct.json().at("/request/origin").asText()).isEqualTo("DIRECT");
        var log = direct.json().path("accessLog");
        assertThat(log.at("/byReason/FUNNEL_REQUEST").asLong()).isOne();
        assertThat(log.path("allowed").asLong()).isEqualTo(2);
        assertThat(log.path("denied").asLong()).isEqualTo(7);
        assertThat(log.path("recent").toString()).doesNotContain("@example.org");
        var proxied = probe.get(ROOT, admitted);
        assertThat(proxied.status()).isEqualTo(200);
        assertThat(proxied.json().path("allowedUserCount").asInt()).isEqualTo(1);
        assertThat(proxied.json().path("allowedUsers").size()).isZero();
        assertThat(proxied.body()).doesNotContain("@example.org");

        var headers = writeHeaders(probe);
        var proxy = new LinkedHashMap<>(headers);
        proxy.putAll(admitted);
        var denied = probe.request("POST", ROOT + "/toggle", proxy, "{\"enabled\":false}");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.json().path("error").asText())
                .isEqualTo("Change this from the machine that runs the application.");
        var afterToggle = probe.get(ROOT).json().path("accessLog");
        assertThat(afterToggle.path("allowed").asLong()).isEqualTo(3);
        assertThat(afterToggle.at("/recent/0/reason").asText()).isEqualTo("TOGGLE_REFUSED");
        assertThat(afterToggle.at("/recent/1/allowed").asBoolean()).isTrue();
        var marker = Map.of("X-Forwarded-For", "192.0.2.1");
        assertThat(probe.get(ROOT, marker).status()).isEqualTo(403);
        try {
            var off = probe.request("POST", ROOT + "/toggle", headers, "{\"enabled\":false}");
            assertThat(off.status()).isEqualTo(200);
            assertThat(off.json().path("overridden").asBoolean()).isTrue();
            assertThat(probe.get(ROOT, marker).status()).isEqualTo(200);
            var refused = probe.get(ROOT, admitted);
            assertThat(refused.status()).isEqualTo(403);
            assertThat(refused.json().path("error").asText()).isEqualTo("BootUI Tailscale access is off.");
            assertThat(probe.get(ROOT, Map.of("Tailscale-Funnel-Request", "?1")).status())
                    .isEqualTo(403);
            var whileOff = probe.get(ROOT).json().path("accessLog");
            assertThat(whileOff.at("/recent/0/reason").asText()).isEqualTo("FUNNEL_REQUEST");
            assertThat(whileOff.at("/recent/1/reason").asText()).isEqualTo("TAILSCALE_DISABLED");
            assertThat(probe.request("POST", ROOT + "/toggle", proxy, "{\"enabled\":true}")
                            .status())
                    .isEqualTo(403);
            assertThat(probe.get(ROOT).json().path("enabled").asBoolean()).isFalse();
        } finally {
            assertThat(probe.request("POST", ROOT + "/toggle", headers, "{\"enabled\":true}")
                            .status())
                    .isEqualTo(200);
        }
        assertThat(probe.get(ROOT, marker).status()).isEqualTo(403);
    }
}
