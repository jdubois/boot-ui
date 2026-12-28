package io.github.jdubois.bootui.engine.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Allow;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reason;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TailscaleAccessStateTests {
    private final TailscaleAccessState state = new TailscaleAccessState("AUTO", List.of("local@example.org"));
    private final TailscaleAccessState.Settings settings =
            new TailscaleAccessState.Settings(8080, "/dev/api", List.of(), true, false, true, true, false);
    private final TailscaleAccessState.Request local =
            new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, "::1");

    @Test
    void applicationProtectionIsAnOptInGateAndNeverGrantsConsoleAccess() {
        var guest = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        assertThat(state.applicationRejection(guest, "192.0.2.1")).isNull();
        var access = new TailscaleAccessState(
                "OFF",
                List.of(),
                null,
                List.of(),
                () -> ValueExposure.MASKED,
                true,
                List.of("LOCAL@example.org", "local@example.org"));
        assertThat(access.applicationRejection(TailnetIdentity.UNMARKED, "::1")).isNull();
        assertThat(access.applicationRejection(TailnetIdentity.UNMARKED, "127.0.0.2"))
                .isNull();
        assertThat(access.applicationRejection(TailnetIdentity.UNMARKED, "127.0.0.999"))
                .isNotNull();
        assertThat(access.canManage(new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, "127.0.0.2")))
                .isFalse();
        assertThat(access.applicationRejection(guest, "::1").reason()).isEqualTo(Reason.TAILSCALE_DISABLED);
        assertThat(access.applicationRejection(TailnetIdentity.PROXY, "::1")).isNotNull();
        access.toggle(local, true);
        assertThat(access.applicationRejection(guest, "::1")).isNull();
        assertThat(access.applicationRejection(guest, "192.0.2.1")).isNotNull();
        assertThat(access.applicationRejection(TailnetIdentity.UNMARKED, null)).isNotNull();
        assertThat(access.rejection(guest).reason()).isEqualTo(Reason.TAILNET_USER_NOT_ALLOWED);
        assertThat(access.checked(route(443), List.of(), ValueExposure.MASKED).checkId())
                .isNull();
        var hidden = access.status(local, settings, policy(ValueExposure.METADATA_ONLY));
        assertThat(hidden.applicationOnlyUserCount()).isOne();
        assertThat(hidden.applicationOnlyUserNames()).isEmpty();
        assertThatThrownBy(() -> new TailscaleAccessState(
                        "OFF",
                        List.of(),
                        null,
                        List.of(),
                        () -> ValueExposure.MASKED,
                        false,
                        List.of("guest@example.org")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TailscaleAccessState(
                        "OFF",
                        List.of("GUEST@example.org"),
                        null,
                        List.of(),
                        () -> ValueExposure.MASKED,
                        true,
                        List.of("guest@example.org")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static TailscaleDiscovery.Observation route(int port) {
        return new TailscaleDiscovery.Observation(
                "CLI",
                "CONNECTED",
                "local@example.org",
                "Alex Example",
                "app.example.ts.net",
                true,
                true,
                false,
                port,
                null);
    }

    @Test
    void localActivationAllowsOnlyTheVerifiedLoopbackRouteAndAnApprovedUser() {
        var access = new TailscaleAccessState("OFF", List.of());
        var guard = new LocalhostGuard();
        var config = new LocalhostGuardConfig(false, List.of(), List.of(), GatewayTrust.OFF, false, Set.of());
        var allowed = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        var request = new LocalhostGuardRequest("GET", "127.0.0.1", "app.example.ts.net:8443", null, null);
        var masked = policy(ValueExposure.MASKED);
        access.toggle(local, true);
        var check = access.check(local, List.of(), masked, () -> route(8443))
                .toCompletableFuture()
                .join();
        assertThat(check.temporaryHost()).isTrue();
        assertThat(check.hostAllowed()).isTrue();
        assertThat(access.status(local, settings, masked).readiness())
                .noneMatch(item -> item.id().equals("host"));
        assertThat(guard.decide(request, config, access, allowed))
                .isInstanceOfSatisfying(
                        Reject.class, reject -> assertThat(reject.reason()).isEqualTo(Reason.TAILNET_USER_NOT_ALLOWED));
        assertThat(access.changeLocalUser(local, "allow", check.checkId(), () -> "local@example.org")
                        .toCompletableFuture()
                        .join())
                .isTrue();
        assertThat(guard.decide(request, config, access, allowed)).isInstanceOf(Allow.class);
        access.responded(allowed, "GET", "/bootui/api/panels", 200);
        var denied = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("other@example.org"));
        access.refused(denied, access.rejection(denied), "GET", "/bootui");
        assertThat(access.status(local, settings, masked).accessLog().recent())
                .extracting(event -> event.displayName())
                .containsExactly("other", "Alex Example");
        assertThat(guard.decide(request, config, access, TailnetIdentity.UNMARKED))
                .isInstanceOf(Reject.class);
        for (String other : List.of("app.example.ts.net", "app.example.ts.net:8080", "other.example.ts.net:8443")) {
            var wrongRoute = new LocalhostGuardRequest("GET", "::1", other, null, null);
            assertThat(guard.decide(wrongRoute, config, access, allowed))
                    .isInstanceOfSatisfying(
                            Reject.class, reject -> assertThat(reject.reason()).isEqualTo(Reason.DISALLOWED_HOST));
        }
        var remote = new LocalhostGuardRequest("GET", "192.0.2.1", request.hostAuthority(), null, null);
        var remoteConfig = new LocalhostGuardConfig(true, List.of(), List.of(), GatewayTrust.OFF, false, Set.of());
        assertThat(guard.decide(remote, remoteConfig, access, allowed)).isInstanceOf(Reject.class);
        var crossSite = new LocalhostGuardRequest(
                "POST", "::1", request.hostAuthority(), "https://other.example.org", "cross-site");
        assertThat(guard.decide(crossSite, config, access, allowed))
                .isInstanceOfSatisfying(
                        Reject.class, reject -> assertThat(reject.reason()).isEqualTo(Reason.CROSS_SITE_WRITE));
        access.changeLocalUser(local, "remove", null, () -> null)
                .toCompletableFuture()
                .join();
        assertThat(guard.decide(request, config, access, allowed)).isInstanceOf(Reject.class);
    }

    @Test
    void onlyChecksInTheCurrentLocalActivationCanAuthorizeAHost() {
        var masked = policy(ValueExposure.MASKED);
        var login = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        var request = new LocalhostGuardRequest("GET", "::1", "app.example.ts.net", null, null);
        var startup = new TailscaleAccessState("ON", List.of("local@example.org"));
        assertThat(startup.check(local, List.of(), masked, () -> route(443))
                        .toCompletableFuture()
                        .join()
                        .hostAllowed())
                .isFalse();
        state.check(local, List.of(), masked, () -> route(443))
                .toCompletableFuture()
                .join();
        state.toggle(local, true);
        assertThat(state.allowsServeAuthority(request, login)).isFalse();
        state.check(local, List.of(), masked, () -> route(443))
                .toCompletableFuture()
                .join();
        assertThat(state.allowsServeAuthority(request, login)).isTrue();
        state.toggle(local, false);
        state.toggle(local, true);
        assertThat(state.allowsServeAuthority(request, login)).isFalse();
        var obsolete = state.check(local, List.of(), masked, () -> {
                    state.toggle(local, false);
                    state.toggle(local, true);
                    return route(443);
                })
                .toCompletableFuture()
                .join();
        assertThat(obsolete.temporaryHost()).isFalse();
        state.check(local, List.of(), masked, () -> route(443))
                .toCompletableFuture()
                .join();
        state.check(local, List.of(), masked, () -> TailscaleDiscovery.discover(List.of()))
                .toCompletableFuture()
                .join();
        assertThat(state.allowsServeAuthority(request, login)).isFalse();
    }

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
    void localStatusUsesTheLastCheckWithoutRevealingItToRemoteOrMetadataOnlyViews() {
        var observed = route(8443);
        var localSettings = new TailscaleAccessState.Settings(
                8080, "/dev/api", List.of("app.example.ts.net"), false, false, false, false, false);
        var masked = policy(ValueExposure.MASKED);
        var initial = state.status(local, localSettings, masked);
        assertThat(initial.configuredHostname()).isEqualTo("app.example.ts.net");
        assertThat(initial.allowedUserNames()).containsExactly("local");
        assertThat(initial.lastCheck()).isNull();
        var result = state.checked(observed, List.of(), ValueExposure.MASKED);
        var refreshed = state.status(local, localSettings, masked);
        assertThat(refreshed.allowedUserNames()).containsExactly("Alex Example");
        assertThat(refreshed.allowedUsers()).containsExactly("******");
        assertThat(refreshed.lastCheck().hostAllowed()).isTrue();
        assertThat(refreshed.lastCheck().checkedAt()).isEqualTo(result.checkedAt());
        assertThat(state.status(local, localSettings, policy(ValueExposure.FULL))
                        .lastCheck()
                        .login())
                .isEqualTo("******");
        var proxy = new TailscaleAccessState.Request(TailnetIdentity.PROXY, "127.0.0.1");
        for (var hidden : List.of(
                state.status(proxy, localSettings, policy(ValueExposure.FULL)),
                state.status(local, localSettings, policy(ValueExposure.METADATA_ONLY)))) {
            assertThat(hidden.allowedUserNames()).isEmpty();
            assertThat(hidden.lastCheck()).isNull();
            assertThat(hidden.configuredHostname()).isNull();
        }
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
    void logNamesAreLocalOnlyAndNeverRecoveredFromMetadataOnlyCapture() {
        var exposure = new java.util.concurrent.atomic.AtomicReference<>(ValueExposure.METADATA_ONLY);
        var access = new TailscaleAccessState("ON", List.of("local@example.org"), null, List.of(), exposure::get);
        var user = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"));
        access.responded(user, "GET", "/bootui", 200);
        exposure.set(ValueExposure.MASKED);
        access.responded(user, "GET", "/bootui", 403);
        var unknown = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("opaque-value"));
        access.refused(unknown, access.rejection(unknown), "GET", "/bootui");
        var recent = access.status(local, settings, policy(ValueExposure.MASKED))
                .accessLog()
                .recent();
        assertThat(recent).extracting(event -> event.displayName()).containsExactly(null, "local", null);
        assertThat(recent.toString()).doesNotContain("opaque-value", "@example.org");
        var remote = new TailscaleAccessState.Request(user, "127.0.0.1");
        for (var hidden : List.of(
                access.status(remote, settings, policy(ValueExposure.FULL)),
                access.status(local, settings, policy(ValueExposure.METADATA_ONLY)))) {
            assertThat(hidden.accessLog().recent()).allMatch(event -> event.displayName() == null);
        }
        assertThat(access.status(local, settings, policy(ValueExposure.FULL))
                        .accessLog()
                        .recent()
                        .get(2)
                        .login())
                .isNull();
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
