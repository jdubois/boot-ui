package io.github.jdubois.bootui.engine.safety;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.Readiness;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.Refusal;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reason;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Application-scoped policy. Disabling or hiding the panel never changes enforcement. */
public final class TailscaleAccessState {
    public static final String LOCAL_ONLY = "Change this from the machine that runs the application.";
    public static final String LAUNCH_LOCK = "The Tailscale guard is fixed for this launch.";
    public static final String REQUEST = "bootui.tailscale.request";
    private static final SecretMasker MASKER = new SecretMasker();
    private static final int HISTORY_SIZE = 50;
    private final String configuredMode;
    private final Set<String> users;
    private final boolean locked;
    private final boolean vetoed;
    private final Map<String, Long> counts = new LinkedHashMap<>();
    private final ArrayDeque<Refusal> recent = new ArrayDeque<>();
    private volatile boolean enabled;

    public TailscaleAccessState(String mode, Collection<String> allowedUsers) {
        this(mode, allowedUsers, null, List.of());
    }

    public TailscaleAccessState(String mode, Collection<String> allowedUsers, String launch, Collection<String> hosts) {
        configuredMode = mode.trim().toUpperCase(Locale.ROOT);
        enabled = switch (configuredMode) {
            case "ON" -> true;
            case "OFF", "AUTO" -> false;
            default -> throw new IllegalArgumentException("bootui.tailscale.enabled must be ON, OFF or AUTO");
        };
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : allowedUsers) {
            if (entry != null && !entry.isBlank()) names.add(entry.strip());
        }
        users = Collections.unmodifiableSet(names);
        vetoed = "OFF".equals(launch);
        locked = launch != null && !vetoed;
        if (locked
                && (!enabled
                        || users.isEmpty()
                        || hosts.stream().noneMatch(host -> launch.equalsIgnoreCase(host.trim())))) {
            throw new IllegalStateException(
                    "bootui run --tailscale requires bootui.tailscale.enabled=ON, a nonempty bootui.tailscale.allowed-users and the MagicDNS name in bootui.allowed-hosts.");
        }
        if (vetoed && enabled) {
            throw new IllegalStateException("--no-tailscale cannot turn off a configured Tailscale identity guard.");
        }
        for (String reason :
                List.of("FUNNEL_REQUEST", "NO_TAILNET_IDENTITY", "TAILNET_USER_NOT_ALLOWED", "TOGGLE_REFUSED")) {
            counts.put(reason, 0L);
        }
        if (enabled && users.isEmpty()) {
            System.getLogger(TailscaleAccessState.class.getName())
                    .log(
                            System.Logger.Level.WARNING,
                            "bootui.tailscale.allowed-users is empty: BootUI will refuse all marked proxy requests.");
        }
    }

    public boolean enabled() {
        return enabled;
    }

    public String launchConstraint() {
        return locked ? "LOCKED" : vetoed ? "VETOED" : "NONE";
    }

    public String refusalMessage(Request request) {
        return request.direct() ? LAUNCH_LOCK : LOCAL_ONLY;
    }

    public record Request(TailnetIdentity identity, String peer) {
        public boolean direct() {
            return !identity.marked()
                    && ("127.0.0.1".equals(peer) || "::1".equals(peer) || "0:0:0:0:0:0:0:1".equals(peer));
        }
    }

    public record Settings(
            int port,
            String apiPath,
            Collection<String> hosts,
            boolean allowRemote,
            boolean tokenConfigured,
            boolean nativeForwarding,
            boolean rewrittenHost,
            boolean readOnly) {}

    public void refused(Reject rejection, String method, String path) {
        switch (rejection.reason()) {
            case FUNNEL_REQUEST, NO_TAILNET_IDENTITY, TAILNET_USER_NOT_ALLOWED ->
                record(rejection.reason().name(), method, path);
            default -> {}
        }
    }

    private synchronized void record(String reason, String method, String path) {
        counts.merge(reason, 1L, Long::sum);
        if (recent.size() == HISTORY_SIZE) recent.removeLast();
        int query = path.indexOf('?');
        String safePath = path.substring(0, Math.min(256, query < 0 ? path.length() : query))
                .replaceAll("[^/a-zA-Z0-9._-]", "_");
        recent.addFirst(new Refusal(
                System.currentTimeMillis(),
                method != null && method.matches("[A-Z]{1,16}") ? method : "OTHER",
                safePath,
                reason));
    }

    public synchronized boolean toggle(Request request, Boolean target) {
        if (!request.direct() || locked || vetoed) {
            record("TOGGLE_REFUSED", "POST", "/tailscale-access/toggle");
            return false;
        }
        enabled = target == null ? !enabled : target;
        return true;
    }

    public TailscaleAccessStatus status(Request request, Settings settings, ExposurePolicy exposure) {
        ValueExposure display = exposure.valueExposure();
        boolean direct = request.direct();
        var observed = new TailscaleAccessStatus.Request(
                request.identity().origin(direct), display(request.identity().login(), display));
        List<String> names = direct && display != ValueExposure.METADATA_ONLY
                ? users.stream().map(name -> display(name, display)).toList()
                : List.of();
        var readiness = readiness(settings);
        synchronized (this) {
            return new TailscaleAccessStatus(
                    enabled,
                    configuredMode,
                    enabled != configuredMode.equals("ON"),
                    vetoed,
                    locked,
                    direct && !settings.readOnly() && !locked && !vetoed,
                    observed,
                    users.size(),
                    names,
                    readiness,
                    new TailscaleAccessStatus.Refusals(counts, List.copyOf(recent)),
                    settings.port(),
                    settings.apiPath());
        }
    }

    private static String display(String login, ValueExposure display) {
        if (login == null || display == ValueExposure.METADATA_ONLY) return null;
        return display == ValueExposure.FULL ? login : (String) MASKER.mask("Tailscale-User-Login", login);
    }

    private List<Readiness> readiness(Settings settings) {
        var checks = new ArrayList<Readiness>();
        if (users.isEmpty())
            checks.add(new Readiness(
                    "users",
                    "WARNING",
                    "No users are allowed through Serve.",
                    "Set bootui.tailscale.allowed-users before enabling the guard."));
        if (settings.hosts().stream()
                .noneMatch(host -> host.strip().toLowerCase(Locale.ROOT).endsWith(".ts.net"))) {
            checks.add(new Readiness(
                    "host",
                    "WARNING",
                    "No MagicDNS hostname is listed.",
                    "Add your full .ts.net name to bootui.allowed-hosts."));
        }
        if (settings.nativeForwarding())
            checks.add(new Readiness(
                    "native",
                    "WARNING",
                    "Spring native forwarding requires a supported raw peer binding.",
                    "Use framework forwarding if the peer is unavailable."));
        if (settings.rewrittenHost())
            checks.add(new Readiness(
                    "forwardedHost",
                    "WARNING",
                    "Quarkus may rewrite the original Host.",
                    "Disable forwarded-host rewriting for BootUI."));
        if (settings.allowRemote())
            checks.add(new Readiness(
                    "remote",
                    "WARNING",
                    "Non-local access is enabled.",
                    "Set bootui.allow-non-localhost=false for a loopback Serve backend."));
        checks.add(new Readiness(
                "token",
                "INFO",
                settings.tokenConfigured() ? "API token configured." : "No explicit API token configured.",
                "A token does not authenticate clients behind a loopback proxy."));
        return checks;
    }

    public Reject rejection(TailnetIdentity identity) {
        if (!enabled || !identity.marked()) return null;
        if (identity.funnel()) {
            return new Reject(Reason.FUNNEL_REQUEST, "BootUI does not allow Tailscale Funnel requests.");
        }
        if (identity.login() == null) {
            return new Reject(Reason.NO_TAILNET_IDENTITY, "BootUI requires a Tailscale user identity.");
        }
        if (!users.contains(identity.login())) {
            return new Reject(
                    Reason.TAILNET_USER_NOT_ALLOWED, "BootUI rejected a Tailscale user not on the allow-list.");
        }
        return null;
    }
}
