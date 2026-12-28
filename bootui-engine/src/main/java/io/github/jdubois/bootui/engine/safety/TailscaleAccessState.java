package io.github.jdubois.bootui.engine.safety;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.SecretValueDetector;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.AccessEvent;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.AccessLog;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.Readiness;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reason;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision.Reject;
import io.github.jdubois.bootui.engine.sqltrace.RoutePathMasker;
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
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Application-scoped policy. Disabling or hiding the panel never changes enforcement. */
public final class TailscaleAccessState {
    public static final String LOCAL_ONLY = "Change this from the machine that runs the application.";
    public static final String LAUNCH_LOCK = "Tailscale access is fixed for this launch.";
    public static final String REQUEST = "bootui.tailscale.request";
    private static final SecretMasker MASKER = new SecretMasker();
    private static final int HISTORY_SIZE = 50;
    private final String configuredMode;
    private final Map<String, String> users;
    private final Supplier<ValueExposure> captureExposure;
    private final AtomicBoolean warnedProxy = new AtomicBoolean();
    private final boolean locked;
    private final boolean vetoed;
    private final Map<String, Long> counts = new LinkedHashMap<>();
    private final ArrayDeque<AccessEvent> recent = new ArrayDeque<>();
    private long allowed;
    private long denied;
    private volatile boolean enabled;

    public TailscaleAccessState(String mode, Collection<String> allowedUsers) {
        this(mode, allowedUsers, null, List.of());
    }

    public TailscaleAccessState(String mode, Collection<String> allowedUsers, String launch, Collection<String> hosts) {
        this(mode, allowedUsers, launch, hosts, () -> ValueExposure.MASKED);
    }

    public TailscaleAccessState(
            String mode,
            Collection<String> allowedUsers,
            String launch,
            Collection<String> hosts,
            Supplier<ValueExposure> captureExposure) {
        this.captureExposure = captureExposure;
        configuredMode = mode.trim().toUpperCase(Locale.ROOT);
        vetoed = "OFF".equals(launch);
        enabled = switch (configuredMode) {
            case "ON" -> !vetoed;
            case "OFF", "AUTO" -> false;
            default -> throw new IllegalArgumentException("bootui.tailscale.enabled must be ON, OFF or AUTO");
        };
        var names = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : allowedUsers) {
            if (entry != null && !entry.isBlank()) names.putIfAbsent(entry.strip(), entry.strip());
        }
        users = Collections.unmodifiableMap(names);
        locked = launch != null && !vetoed;
        if (locked
                && (!enabled
                        || users.isEmpty()
                        || hosts.stream().noneMatch(host -> launch.equalsIgnoreCase(host.trim())))) {
            throw new IllegalStateException(
                    "bootui run --tailscale requires bootui.tailscale.enabled=ON, a nonempty bootui.tailscale.allowed-users and the MagicDNS name in bootui.allowed-hosts.");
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

    private static boolean isToggle(String method, String path) {
        return "POST".equals(method) && path.endsWith("/tailscale-access/toggle");
    }

    public static boolean observesResponse(TailnetIdentity identity, String method, String path) {
        return identity.possibleServe() || isToggle(method, path);
    }

    public void refused(TailnetIdentity identity, Reject rejection, String method, String path) {
        if (rejection.reason() == Reason.AMBIGUOUS_PROXY && warnedProxy.compareAndSet(false, true)) {
            System.getLogger(TailscaleAccessState.class.getName())
                    .log(System.Logger.Level.WARNING, rejection.message());
        }
        if (observesResponse(identity, method, path) || rejection.reason() == Reason.NO_TAILNET_IDENTITY) {
            record(identity, method, path, rejection.reason().name());
        }
    }

    /** Run after authentication and panel policy, not just after the identity check. */
    public void responded(TailnetIdentity identity, String method, String path, int status) {
        if (!observesResponse(identity, method, path)) return;
        if (status == 401 || status == 403) {
            String reason = status == 401 ? "AUTHENTICATION_REQUIRED" : "ACCESS_DENIED";
            if (isToggle(method, path)) reason = "TOGGLE_REFUSED";
            record(identity, method, path, reason);
        } else if (identity.possibleServe()) {
            // Access was allowed even if the downstream operation failed (e.g. 404 or 500).
            record(identity, method, path, null);
        }
    }

    private String capturedLogin(TailnetIdentity identity, String reason) {
        String login = identity.login();
        if (login == null) return null;
        if (reason == null) return users.getOrDefault(login, SecretMasker.MASKED_VALUE);
        // Unlisted identities are untrusted. Keep only bounded, decoded logins under explicit FULL
        // exposure. A later change of exposure must never unmask older, redacted denials.
        if (Reason.TAILNET_USER_NOT_ALLOWED.name().equals(reason)
                && login.length() <= 254
                && captureExposure.get() == ValueExposure.FULL
                && !SecretValueDetector.looksLikeSecret(login)
                && login.matches("[\\p{L}\\p{N}._+@-]+")) return login;
        return SecretMasker.MASKED_VALUE;
    }

    private void record(TailnetIdentity identity, String method, String path, String reason) {
        var event = new AccessEvent(
                System.currentTimeMillis(),
                capturedLogin(identity, reason),
                method != null && method.matches("[A-Z]{1,16}") ? method : "OTHER",
                RoutePathMasker.maskObserved(path, Set.of()),
                reason == null,
                reason);
        synchronized (this) {
            if (reason == null) {
                allowed++;
            } else {
                denied++;
                counts.merge(reason, 1L, Long::sum);
            }
            if (recent.size() == HISTORY_SIZE) recent.removeLast();
            recent.addFirst(event);
        }
    }

    public synchronized boolean toggle(Request request, Boolean target) {
        if (!request.direct() || locked || vetoed) {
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
                ? users.values().stream().map(name -> display(name, display)).toList()
                : List.of();
        var readiness = readiness(settings);
        ValueExposure logExposure = !direct && display == ValueExposure.FULL ? ValueExposure.MASKED : display;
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
                    new AccessLog(
                            allowed,
                            denied,
                            counts,
                            recent.stream()
                                    .map(event -> new AccessEvent(
                                            event.time(),
                                            display(event.login(), logExposure),
                                            event.method(),
                                            event.path(),
                                            event.allowed(),
                                            event.reason()))
                                    .toList()),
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
                    "Set bootui.tailscale.allowed-users before enabling Tailscale access."));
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
        if (!identity.marked()) return null;
        if (identity.funnel()) {
            return new Reject(Reason.FUNNEL_REQUEST, "BootUI does not allow Tailscale Funnel requests.");
        }
        if (identity == TailnetIdentity.FORWARDED_PAIR) {
            return new Reject(
                    Reason.AMBIGUOUS_PROXY,
                    "BootUI cannot distinguish this proxy from Serve: both X-Forwarded-For and X-Forwarded-Host are present without a Tailscale identity. Use direct loopback or check the proxy configuration.");
        }
        if (!enabled) {
            return identity.possibleServe()
                    ? new Reject(Reason.TAILSCALE_DISABLED, "BootUI Tailscale access is off.")
                    : null;
        }
        if (identity.login() == null) {
            return new Reject(Reason.NO_TAILNET_IDENTITY, "BootUI requires a Tailscale user identity.");
        }
        if (!users.containsKey(identity.login())) {
            return new Reject(
                    Reason.TAILNET_USER_NOT_ALLOWED, "BootUI rejected a Tailscale user not on the allow-list.");
        }
        return null;
    }
}
