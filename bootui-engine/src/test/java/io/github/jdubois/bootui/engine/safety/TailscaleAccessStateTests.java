package io.github.jdubois.bootui.engine.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.util.List;
import org.junit.jupiter.api.Test;

class TailscaleAccessStateTests {
    private final TailscaleAccessState state = new TailscaleAccessState("AUTO", List.of("local@example.org"));
    private final TailscaleAccessState.Settings settings =
            new TailscaleAccessState.Settings(8080, "/dev/api", List.of(), true, false, true, true, false);
    private final TailscaleAccessState.Request local =
            new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, "::1");

    @Test
    void managedLaunchRequiresConfiguredProtectionAndLocksBothToggleDirections() {
        var hosts = List.of("app.example.ts.net");
        var users = List.of("developer@example.org");
        var locked = new TailscaleAccessState("ON", users, hosts.get(0), hosts);
        assertThat(locked.toggle(local, false)).isFalse();
        assertThat(locked.enabled()).isTrue();
        assertThat(locked.status(local, settings, policy(ValueExposure.MASKED)).locked())
                .isTrue();
        var vetoed = new TailscaleAccessState("AUTO", users, "OFF", hosts);
        assertThat(vetoed.toggle(local, true)).isFalse();
        assertThat(vetoed.enabled()).isFalse();
        var forcedOff = new TailscaleAccessState("ON", users, "OFF", hosts);
        assertThat(forcedOff.enabled()).isFalse();
        assertThat(forcedOff.toggle(local, true)).isFalse();
        assertThatThrownBy(() -> new TailscaleAccessState("AUTO", users, hosts.get(0), hosts))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TailscaleAccessState("ON", List.of(), hosts.get(0), hosts))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TailscaleAccessState("ON", users, "other.example.ts.net", hosts))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void localListAndChangesRequireLoopbackWithoutMarkers() {
        for (var request : List.of(
                new TailscaleAccessState.Request(TailnetIdentity.PROXY, "127.0.0.1"),
                new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, "192.0.2.1"),
                new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, null))) {
            assertThat(state.toggle(request, true)).isFalse();
            var status = state.status(request, settings, policy(ValueExposure.FULL));
            assertThat(status.enabled()).isFalse();
            assertThat(status.allowedUsers()).isEmpty();
            assertThat(status.canToggle()).isFalse();
        }
        assertThat(state.toggle(local, null)).isTrue();
        var status = state.status(local, settings, policy(ValueExposure.FULL));
        assertThat(status.overridden()).isTrue();
        assertThat(status.allowedUsers()).containsExactly("local@example.org");
        assertThat(state.status(local, settings, policy(ValueExposure.MASKED)).allowedUsers())
                .containsExactly("******");
        assertThat(state.status(local, settings, policy(ValueExposure.METADATA_ONLY))
                        .allowedUsers())
                .isEmpty();
    }

    @Test
    void unlistedIdentityRequiresFullExposureAtCaptureAndLocalDisplay() {
        var full = new TailscaleAccessState("ON", List.of(), null, List.of(), () -> ValueExposure.FULL);
        var identity = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("other@example.org"));
        full.refused(identity, full.rejection(identity), "GET", "/bootui");
        assertThat(full.status(local, settings, policy(ValueExposure.FULL))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isEqualTo("other@example.org");
        assertThat(full.status(local, settings, policy(ValueExposure.MASKED))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isEqualTo("******");
        var remote = new TailscaleAccessState.Request(identity, "127.0.0.1");
        assertThat(full.status(remote, settings, policy(ValueExposure.FULL))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isEqualTo("******");
        var tooLong = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("x".repeat(255)));
        full.refused(tooLong, full.rejection(tooLong), "GET", "/bootui");
        assertThat(full.status(local, settings, policy(ValueExposure.FULL))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isEqualTo("******");
    }

    @Test
    void accessCountsAreIndependentOfTheOperationResult() {
        state.toggle(local, true);
        var login = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        for (int code : List.of(204, 302, 400, 401, 403, 404, 409, 500)) {
            state.responded(login, "GET", "/bootui/api/overview", code);
        }
        var log = state.status(local, settings, policy(ValueExposure.MASKED)).accessLog();
        assertThat(log.allowed()).isEqualTo(6);
        assertThat(log.denied()).isEqualTo(2);
    }

    @Test
    void retainsTheLastFiftyDecisionsButCountsAllAndRedactsBeforeDisplay() {
        state.toggle(local, true);
        var user = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        var other = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("other@example.org"));
        for (int i = 0; i < 60; i++)
            state.refused(other, state.rejection(other), "GET", "/dev/api/other@example.org?private=value");
        state.responded(user, "POST", "/dev/api/tailscale-access/toggle", 403);
        state.responded(user, "GET", "/dev/api/panels", 401);
        state.responded(user, "GET", "/dev/api/overview", 200);
        state.responded(TailnetIdentity.UNMARKED, "GET", "/dev/api/tailscale-access", 200);
        var log = state.status(local, settings, policy(ValueExposure.FULL)).accessLog();
        assertThat(log.allowed()).isOne();
        assertThat(log.denied()).isEqualTo(62);
        assertThat(log.byReason())
                .containsEntry("TAILNET_USER_NOT_ALLOWED", 60L)
                .containsEntry("TOGGLE_REFUSED", 1L);
        assertThat(log.recent()).hasSize(50);
        assertThat(log.recent().get(0).login()).isEqualTo("local@example.org");
        assertThat(log.recent().get(1).reason()).isEqualTo("AUTHENTICATION_REQUIRED");
        assertThat(log.recent().get(49).path()).isEqualTo("/dev/api/{value}");
        assertThat(log.toString()).doesNotContain("private", "other@example.org");
        var remote = new TailscaleAccessState.Request(user, "127.0.0.1");
        assertThat(state.status(remote, settings, policy(ValueExposure.FULL))
                        .accessLog()
                        .toString())
                .doesNotContain("@");
        assertThat(state.status(local, settings, policy(ValueExposure.MASKED))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isEqualTo("******");
        assertThat(state.status(local, settings, policy(ValueExposure.METADATA_ONLY))
                        .accessLog()
                        .recent()
                        .get(0)
                        .login())
                .isNull();
    }

    private static ExposurePolicy policy(ValueExposure value) {
        return new ExposurePolicy() {
            public ValueExposure valueExposure() {
                return value;
            }

            public boolean maskSecrets() {
                return true;
            }
        };
    }
}
