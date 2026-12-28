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
        var denied = probe.request("POST", ROOT + "/toggle", writeHeaders(probe), "{\"enabled\":true}");
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.json().path("panel").asText()).isEqualTo("tailscale-access");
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
        assertThat(direct.json().at("/refusals/byReason/FUNNEL_REQUEST").asLong())
                .isPositive();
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
        var marker = Map.of("X-Forwarded-For", "192.0.2.1");
        assertThat(probe.get(ROOT, marker).status()).isEqualTo(403);
        try {
            var off = probe.request("POST", ROOT + "/toggle", headers, "{\"enabled\":false}");
            assertThat(off.status()).isEqualTo(200);
            assertThat(off.json().path("overridden").asBoolean()).isTrue();
            assertThat(probe.get(ROOT, marker).status()).isEqualTo(200);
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
