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
        assertThatThrownBy(() -> new TailscaleAccessState("ON", users, "OFF", hosts))
                .isInstanceOf(IllegalStateException.class);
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
                new TailscaleAccessState.Request(TailnetIdentity.UNKNOWN, "127.0.0.1"),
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
        assertThat(status.refusals().byReason()).containsEntry("TOGGLE_REFUSED", 3L);
        assertThat(state.status(local, settings, policy(ValueExposure.MASKED)).allowedUsers())
                .containsExactly("******");
        assertThat(state.status(local, settings, policy(ValueExposure.METADATA_ONLY))
                        .allowedUsers())
                .isEmpty();
    }

    @Test
    void retainsOnlyTheLastFiftyRefusalsWithoutQueryData() {
        state.toggle(local, true);
        var denial = state.rejection(TailnetIdentity.UNKNOWN);
        for (int i = 0; i < 60; i++) state.refused(denial, "GET", "/dev/api/" + i + "?private=value");
        var refusals =
                state.status(local, settings, policy(ValueExposure.MASKED)).refusals();
        assertThat(refusals.byReason()).containsEntry("NO_TAILNET_IDENTITY", 60L);
        assertThat(refusals.recent()).hasSize(50);
        assertThat(refusals.recent().get(0).path()).isEqualTo("/dev/api/59");
        assertThat(refusals.recent().get(49).path()).isEqualTo("/dev/api/10");
        assertThat(refusals.toString()).doesNotContain("private");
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
