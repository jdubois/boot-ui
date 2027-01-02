package io.github.jdubois.bootui.engine.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Allow;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reason;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TailscaleIdentityTests {
    private static final String LOGIN = "Tailscale-User-Login";
    private static final String USER = "dev@example.org";
    private static final LocalhostGuardConfig LOCAL =
            new LocalhostGuardConfig(false, List.of(), List.of(), GatewayTrust.OFF, false, Set.of());
    private final LocalhostGuard guard = new LocalhostGuard();
    private final TailscaleAccessState state = new TailscaleAccessState("ON", List.of(USER, "fréd@example.org"));

    private static TailnetIdentity identity(Map<String, List<String>> headers) {
        return TailnetIdentity.from(headers.keySet(), headers::get);
    }

    private static TailnetIdentity login(String... values) {
        return identity(Map.of(LOGIN, List.of(values)));
    }

    @Test
    void acceptsOnlySingleWellFormedLogins() {
        assertThat(state.rejection(login("DEV@example.org"))).isNull();
        assertThat(state.rejection(login("=?UTF-8?Q?fr=C3=A9d=40example.org?=")))
                .isNull();
        assertThat(state.rejection(login("=?utf-8?q?fr=C3=A9d?= =?utf-8?q?=40example.org?=")))
                .isNull();
        assertThat(state.rejection(login(USER, USER)).reason()).isEqualTo(Reason.NO_TAILNET_IDENTITY);
        for (String value : List.of(
                "",
                " ",
                USER + ",other",
                "foo\nbar",
                "a\u007fb",
                "fréd",
                "=?utf-8?q?=EF?=",
                "=?utf-8?q?=00?=",
                "=?utf-8?q?=ZZ?=",
                "=?utf-8?q?bad=?",
                "=?utf-8?q??=",
                "=?utf-8?b?YWJj?=",
                "=?iso-8859-1?q?test?=",
                "=?utf-8?q?x?=junk",
                "a".repeat(4097))) {
            assertThat(state.rejection(login(value)).reason())
                    .as("invalid login")
                    .isEqualTo(Reason.NO_TAILNET_IDENTITY);
        }
        assertThat(state.rejection(login("other@example.org")).reason()).isEqualTo(Reason.TAILNET_USER_NOT_ALLOWED);
        assertThat(new TailscaleAccessState("ON", List.of())
                        .rejection(login(USER))
                        .reason())
                .isEqualTo(Reason.TAILNET_USER_NOT_ALLOWED);
        assertThatThrownBy(() -> new TailscaleAccessState("typo", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void disabledAccessAlwaysRefusesTailscaleAndFunnelButPreservesOrdinaryProxyAccess() {
        for (String header : List.of("forwarded", "X-FORWARDED-FOR", "X-Forwarded-Host", "tailscale-Unknown")) {
            var marked = identity(Map.of(header, List.of("")));
            assertThat(state.rejection(marked).reason()).isEqualTo(Reason.NO_TAILNET_IDENTITY);
        }
        var funnel = identity(Map.of("tailscale-funnel-request", List.of(""), LOGIN, List.of(USER)));
        assertThat(state.rejection(funnel).reason()).isEqualTo(Reason.FUNNEL_REQUEST);
        assertThat(state.rejection(identity(Map.of("X-Forwarded-Proto", List.of("https")))))
                .isNull();
        for (String mode : List.of("OFF", "AUTO")) {
            var off = new TailscaleAccessState(mode, List.of(USER));
            assertThat(off.rejection(funnel).reason()).isEqualTo(Reason.FUNNEL_REQUEST);
            assertThat(off.rejection(login(USER)).reason()).isEqualTo(Reason.TAILSCALE_DISABLED);
            assertThat(off.rejection(identity(Map.of("TAILSCALE-User-Name", List.of(""))))
                            .reason())
                    .isEqualTo(Reason.TAILSCALE_DISABLED);
            assertThat(off.rejection(identity(Map.of("X-Forwarded-For", List.of(""), "X-Forwarded-Host", List.of(""))))
                            .reason())
                    .isEqualTo(Reason.AMBIGUOUS_PROXY);
            assertThat(off.rejection(identity(Map.of("X-Forwarded-For", List.of("192.0.2.1")))))
                    .isNull();
            assertThat(off.rejection(TailnetIdentity.UNMARKED)).isNull();
        }
    }

    @Test
    void neverPromotesSourceOrRelaxesHostAndWriteChecks() {
        var remote = new LocalhostGuardRequest("GET", "192.0.2.1", "localhost", null, null);
        var bypass = new LocalhostGuardConfig(true, List.of(), List.of(), GatewayTrust.OFF, false, Set.of());
        assertThat(((Reject) guard.decide(remote, LOCAL, state, login(USER))).reason())
                .isEqualTo(Reason.NON_LOOPBACK_SOURCE);
        assertThat(((Allow) guard.decide(remote, bypass, state, login(USER))).trustedSource())
                .isFalse();
        assertThat(((Reject) guard.decide(remote, bypass, state, login("unknown"))).reason())
                .isEqualTo(Reason.TAILNET_USER_NOT_ALLOWED);
        var wrongHost = new LocalhostGuardRequest("GET", "127.0.0.1", "invalid.example", null, null);
        assertThat(((Reject) guard.decide(wrongHost, LOCAL, state, login(USER))).reason())
                .isEqualTo(Reason.DISALLOWED_HOST);
        var crossSite = new LocalhostGuardRequest("POST", "127.0.0.1", "localhost", null, "cross-site");
        assertThat(((Reject) guard.decide(crossSite, LOCAL, state, login(USER))).reason())
                .isEqualTo(Reason.CROSS_SITE_WRITE);
    }
}
