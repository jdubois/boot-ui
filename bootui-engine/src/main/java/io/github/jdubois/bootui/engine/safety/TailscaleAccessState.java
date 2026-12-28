package io.github.jdubois.bootui.engine.safety;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.SecretValueDetector;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.AccessEvent;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.AccessLog;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus.Readiness;
import io.github.jdubois.bootui.core.dto.TailscaleCheck;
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
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Application-scoped policy. Disabling or hiding the panel never changes enforcement. */
public final class TailscaleAccessState {
    public static final String LOCAL_ONLY = "Change this from the machine that runs the application.";
    public static final String LAUNCH_LOCK = "Tailscale access is fixed for this launch.";
    public static final String CHECK_AGAIN = "No matching temporary account. Check Tailscale configuration again.";
    public static final String REQUEST = "bootui.tailscale.request";
    private static final SecretMasker MASKER = new SecretMasker();
    private static final int HISTORY_SIZE = 50;
    private static final java.util.regex.Pattern IPV4_LOOPBACK =
            java.util.regex.Pattern.compile("127(?:\\.(?:25[0-5]|2[0-4][0-9]|1?[0-9]{1,2})){3}");
    private final String configuredMode;
    private final Map<String, String> users;
    private final boolean protectApplication;
    private final Map<String, String> applicationOnlyUsers;
    private final Supplier<ValueExposure> captureExposure;
    private final AtomicBoolean warnedProxy = new AtomicBoolean();
    private final boolean locked;
    private final String launchHost;
    private final boolean vetoed;
    private final Map<String, Long> counts = new LinkedHashMap<>();
    private final ArrayDeque<AccessEvent> recent = new ArrayDeque<>();
    private long allowed;
    private long denied;
    private volatile boolean enabled;
    private volatile String temporaryLogin;
    private String temporaryName;
    private boolean checking;
    private long switchRevision;
    private long checkedRevision;
    private Candidate candidate;
    private TailscaleDiscovery.Observation lastCheck;
    private long checkedAt;
    private boolean checkedWithFullExposure;

    private record Candidate(String id, String login, long created) {
        boolean expired() {
            return System.nanoTime() - created >= TimeUnit.MINUTES.toNanos(2);
        }
    }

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
        this(mode, allowedUsers, launch, hosts, captureExposure, false, List.of());
    }

    public TailscaleAccessState(
            String mode,
            Collection<String> allowedUsers,
            String launch,
            Collection<String> hosts,
            Supplier<ValueExposure> captureExposure,
            boolean protectApplication,
            Collection<String> applicationOnlyUsers) {
        this.captureExposure = captureExposure;
        configuredMode = mode.trim().toUpperCase(Locale.ROOT);
        vetoed = "OFF".equals(launch);
        enabled = switch (configuredMode) {
            case "ON" -> !vetoed;
            case "OFF", "AUTO" -> false;
            default -> throw new IllegalArgumentException("bootui.tailscale.enabled must be ON, OFF or AUTO");
        };
        users = logins(allowedUsers);
        this.protectApplication = protectApplication;
        this.applicationOnlyUsers = logins(applicationOnlyUsers);
        if (!protectApplication && !this.applicationOnlyUsers.isEmpty()) {
            throw new IllegalArgumentException(
                    "bootui.tailscale.application-only-users requires bootui.tailscale.protect-application=true");
        }
        if (this.applicationOnlyUsers.keySet().stream().anyMatch(users::containsKey)) {
            throw new IllegalArgumentException("A Tailscale login cannot be both application-only and a BootUI user.");
        }
        locked = launch != null && !vetoed;
        launchHost = locked ? launch : null;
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
                            "bootui.tailscale.allowed-users is empty: no Tailscale user can access the console.");
        }
    }

    private static Map<String, String> logins(Collection<String> entries) {
        var names = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : entries) {
            if (entry != null && !entry.isBlank()) names.putIfAbsent(entry.strip(), entry.strip());
        }
        return Collections.unmodifiableMap(names);
    }

    public boolean protectsApplication() {
        return protectApplication;
    }

    /** A second gate, never an authentication mechanism for the host application. */
    public Reject applicationRejection(TailnetIdentity identity, String peer) {
        if (!protectApplication) return null;
        if (!localPeer(peer) && (peer == null || !IPV4_LOOPBACK.matcher(peer).matches())) {
            return new Reject(
                    Reason.NON_LOOPBACK_SOURCE,
                    "Tailscale application protection requires a loopback connection. Use Tailscale Serve.");
        }
        if (!identity.marked()) return null;
        return rejection(identity, true);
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
            return !identity.marked() && localPeer(peer);
        }
    }

    private static boolean localPeer(String peer) {
        return "127.0.0.1".equals(peer) || "::1".equals(peer) || "0:0:0:0:0:0:0:1".equals(peer);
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

    private String capturedLogin(String login, String reason, ValueExposure exposure) {
        if (login == null || exposure == ValueExposure.METADATA_ONLY) return null;
        if (reason == null) {
            String temporary = temporaryLogin;
            return login.equalsIgnoreCase(temporary) ? temporary : users.getOrDefault(login, SecretMasker.MASKED_VALUE);
        }
        // Unlisted identities are untrusted. Keep only bounded, decoded logins under explicit FULL
        // exposure. A later change of exposure must never unmask older, redacted denials.
        if (Reason.TAILNET_USER_NOT_ALLOWED.name().equals(reason)
                && login.length() <= 254
                && exposure == ValueExposure.FULL
                && !SecretValueDetector.looksLikeSecret(login)
                && login.matches("[\\p{L}\\p{N}._+@-]+")) return login;
        return SecretMasker.MASKED_VALUE;
    }

    private synchronized String eventName(String login, ValueExposure exposure) {
        if (login == null || exposure == ValueExposure.METADATA_ONLY || login.length() > 254) return null;
        // A denied request may supply arbitrary text. Never treat it as a trusted profile name.
        if (!listedUser(login) && !login.matches("[\\p{L}\\p{N}._+-]+@[\\p{L}\\p{N}.-]+")) return null;
        return accountLabel(login);
    }

    private void record(TailnetIdentity identity, String method, String path, String reason) {
        String login = identity.login();
        ValueExposure exposure = login == null ? ValueExposure.METADATA_ONLY : captureExposure.get();
        var event = new AccessEvent(
                System.currentTimeMillis(),
                capturedLogin(login, reason, exposure),
                eventName(login, exposure),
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

    public boolean canManage(Request request) {
        return request.direct() && !locked && !vetoed;
    }

    public synchronized boolean toggle(Request request, Boolean target) {
        if (!canManage(request)) {
            return false;
        }
        boolean next = target == null ? !enabled : target;
        if (enabled != next) switchRevision++;
        enabled = next;
        return true;
    }

    public CompletionStage<TailscaleCheck> check(
            Request request,
            Collection<String> hosts,
            int port,
            ExposurePolicy exposure,
            TailscaleDiscovery.Decoder decoder) {
        return check(request, hosts, exposure, () -> TailscaleDiscovery.discover(decoder, port));
    }

    synchronized CompletionStage<TailscaleCheck> check(
            Request request,
            Collection<String> hosts,
            ExposurePolicy exposure,
            Supplier<TailscaleDiscovery.Observation> discover) {
        if (!canManage(request)) throw new IllegalStateException(refusalMessage(request));
        if (checking) {
            return CompletableFuture.completedFuture(new TailscaleCheck(
                    System.currentTimeMillis(),
                    null,
                    "UNKNOWN",
                    null,
                    null,
                    null,
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    "A check is already running. Try again after it finishes."));
        }
        lastCheck = null;
        // A check started before a switch change cannot authorize a route for a later activation.
        checkedRevision = switchRevision;
        return runCheck(() -> checked(discover.get(), hosts, exposure.valueExposure()));
    }

    private <T> CompletionStage<T> runCheck(Supplier<T> operation) {
        candidate = null;
        checking = true;
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return operation.get();
                    } finally {
                        synchronized (this) {
                            checking = false;
                        }
                    }
                },
                task -> {
                    var worker = new Thread(task, "bootui-tailscale-check");
                    worker.setDaemon(true);
                    worker.start();
                });
    }

    synchronized TailscaleCheck checked(
            TailscaleDiscovery.Observation result, Collection<String> hosts, ValueExposure display) {
        checkedAt = System.currentTimeMillis();
        checkedWithFullExposure = display == ValueExposure.FULL;
        lastCheck = display == ValueExposure.METADATA_ONLY ? null : result;
        candidate = null;
        if (result.login() != null
                && users.isEmpty()
                && !applicationOnlyUsers.containsKey(result.login())
                && temporaryLogin == null
                && display != ValueExposure.METADATA_ONLY) {
            candidate = new Candidate(UUID.randomUUID().toString(), result.login(), System.nanoTime());
        }
        return checkView(result, hosts, display);
    }

    private TailscaleCheck checkView(
            TailscaleDiscovery.Observation result, Collection<String> hosts, ValueExposure display) {
        String host = result.hostname();
        boolean configured = host != null && hosts.stream().anyMatch(value -> host.equalsIgnoreCase(value.strip()));
        boolean temporary = !configured && hasTemporaryRoute();
        if (display == ValueExposure.FULL && !checkedWithFullExposure) display = ValueExposure.MASKED;
        return new TailscaleCheck(
                checkedAt,
                result.source(),
                result.connection(),
                display(result.login(), display),
                display == ValueExposure.METADATA_ONLY ? null : result.displayName(),
                display == ValueExposure.METADATA_ONLY ? null : (String) MASKER.mask("hostname", host),
                host == null ? null : configured || temporary,
                temporary,
                result.magicDns(),
                result.serve(),
                result.funnel(),
                display == ValueExposure.METADATA_ONLY ? null : result.httpsPort(),
                candidate == null || candidate.expired() ? null : candidate.id(),
                result.message());
    }

    private boolean hasTemporaryRoute() {
        return enabled
                && switchRevision != 0
                && checkedRevision == switchRevision
                && lastCheck != null
                && lastCheck.httpsPort() != null
                && lastCheck.hostname() != null
                && "CONNECTED".equals(lastCheck.connection())
                && Boolean.TRUE.equals(lastCheck.serve())
                && Boolean.FALSE.equals(lastCheck.funnel());
    }

    synchronized boolean allowsServeAuthority(LocalhostGuardRequest request, TailnetIdentity identity) {
        if (!hasTemporaryRoute()
                || !localPeer(request.remoteAddr())
                || identity.login() == null
                || !listedUser(identity.login())) return false;
        String authority = request.hostAuthority().strip();
        String host = lastCheck.hostname();
        int port = lastCheck.httpsPort();
        return (host + ":" + port).equalsIgnoreCase(authority) || (port == 443 && host.equalsIgnoreCase(authority));
    }

    /** The browser can confirm only the last observed local account, never supply a login. */
    public CompletionStage<Boolean> changeLocalUser(
            Request request, String action, String checkId, TailscaleDiscovery.Decoder decoder) {
        return changeLocalUser(request, action, checkId, () -> TailscaleDiscovery.currentLogin(decoder));
    }

    synchronized CompletionStage<Boolean> changeLocalUser(
            Request request, String action, String checkId, Supplier<String> currentLogin) {
        if (!canManage(request) || !users.isEmpty()) return CompletableFuture.completedFuture(false);
        if ("remove".equals(action) && temporaryLogin != null) {
            temporaryLogin = null;
            temporaryName = null;
            candidate = null;
            return CompletableFuture.completedFuture(true);
        }
        if (!"allow".equals(action)
                || checking
                || candidate == null
                || !candidate.id().equals(checkId)
                || candidate.expired()
                || captureExposure.get() == ValueExposure.METADATA_ONLY)
            return CompletableFuture.completedFuture(false);
        String expected = candidate.login();
        return runCheck(() -> {
            // The local profile may have changed while the user was confirming a masked login.
            if (!expected.equals(currentLogin.get()) || captureExposure.get() == ValueExposure.METADATA_ONLY)
                return false;
            synchronized (this) {
                temporaryLogin = expected;
                temporaryName = lastCheck.displayName();
            }
            return true;
        });
    }

    public synchronized TailscaleAccessStatus status(Request request, Settings settings, ExposurePolicy exposure) {
        ValueExposure display = exposure.valueExposure();
        boolean direct = request.direct();
        var observed = new TailscaleAccessStatus.Request(
                request.identity().origin(direct), display(request.identity().login(), display));
        Collection<String> effective = temporaryLogin == null ? users.values() : List.of(temporaryLogin);
        boolean localDetails = direct && display != ValueExposure.METADATA_ONLY;
        List<String> names = localDetails
                ? effective.stream().map(name -> display(name, display)).toList()
                : List.of();
        List<String> labels =
                localDetails ? effective.stream().map(this::accountLabel).toList() : List.of();
        var readiness = readiness(settings);
        ValueExposure logExposure = !direct && display == ValueExposure.FULL ? ValueExposure.MASKED : display;
        return new TailscaleAccessStatus(
                enabled,
                configuredMode,
                enabled != configuredMode.equals("ON"),
                vetoed,
                locked,
                canManage(request) && !settings.readOnly(),
                observed,
                protectApplication,
                applicationOnlyUsers.size(),
                localDetails
                        ? applicationOnlyUsers.values().stream()
                                .map(this::accountLabel)
                                .toList()
                        : List.of(),
                effective.size(),
                names,
                labels,
                direct && temporaryLogin != null,
                localDetails ? configuredHostname(settings.hosts()) : null,
                localDetails && lastCheck != null && !settings.readOnly()
                        ? checkView(lastCheck, settings.hosts(), display)
                        : null,
                readiness,
                new AccessLog(
                        allowed,
                        denied,
                        counts,
                        recent.stream()
                                .map(event -> new AccessEvent(
                                        event.time(),
                                        display(event.login(), logExposure),
                                        localDetails ? event.displayName() : null,
                                        event.method(),
                                        event.path(),
                                        event.allowed(),
                                        event.reason()))
                                .toList()),
                settings.port(),
                settings.apiPath());
    }

    private String accountLabel(String login) {
        String name = login.equalsIgnoreCase(temporaryLogin) ? temporaryName : null;
        if (name == null && lastCheck != null && login.equalsIgnoreCase(lastCheck.login()))
            name = lastCheck.displayName();
        if (name == null) name = TailscaleDiscovery.displayName(null, login);
        return name == null ? "Masked" : (String) MASKER.mask("displayName", name);
    }

    private String configuredHostname(Collection<String> hosts) {
        if (locked) return TailscaleDiscovery.hostname(launchHost);
        List<String> names = hosts.stream()
                .map(host -> host.strip().toLowerCase(Locale.ROOT))
                .map(TailscaleDiscovery::hostname)
                .filter(Objects::nonNull)
                .distinct()
                .limit(2)
                .toList();
        return names.size() == 1 ? (String) MASKER.mask("hostname", names.get(0)) : null;
    }

    private static String display(String login, ValueExposure display) {
        if (login == null || display == ValueExposure.METADATA_ONLY) return null;
        return display == ValueExposure.FULL ? login : (String) MASKER.mask("Tailscale-User-Login", login);
    }

    private List<Readiness> readiness(Settings settings) {
        var checks = new ArrayList<Readiness>();
        if (users.isEmpty() && temporaryLogin == null)
            checks.add(new Readiness(
                    "users",
                    "WARNING",
                    "No users are allowed to open BootUI through Serve.",
                    "Allow the local account or set bootui.tailscale.allowed-users."));
        if (!hasTemporaryRoute()
                && settings.hosts().stream()
                        .noneMatch(host -> host.strip().toLowerCase(Locale.ROOT).endsWith(".ts.net"))) {
            checks.add(
                    new Readiness(
                            "host",
                            "INFO",
                            "No permanent MagicDNS hostname is listed.",
                            "Turn access on locally and check the Serve route to allow its hostname until you switch off or restart."));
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
                "Tailscale Serve uses your Tailscale identity, not a BootUI token.",
                settings.tokenConfigured()
                        ? "For direct remote access, use the BootUI token you configured. It is never printed."
                        : settings.allowRemote()
                                ? "For direct remote access, find “BootUI bearer token for non-local API access” in the application startup log."
                                : "Direct remote access is separate. See Setup and cleanup for token instructions."));
        return checks;
    }

    public Reject rejection(TailnetIdentity identity) {
        return rejection(identity, false);
    }

    private Reject rejection(TailnetIdentity identity, boolean application) {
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
            return application || identity.possibleServe()
                    ? new Reject(Reason.TAILSCALE_DISABLED, "BootUI Tailscale access is off.")
                    : null;
        }
        if (identity.login() == null) {
            return new Reject(Reason.NO_TAILNET_IDENTITY, "BootUI requires a Tailscale user identity.");
        }
        if (!listedUser(identity.login()) && !(application && applicationOnlyUsers.containsKey(identity.login()))) {
            return new Reject(
                    Reason.TAILNET_USER_NOT_ALLOWED, "BootUI rejected a Tailscale user not on the allow-list.");
        }
        return null;
    }

    private boolean listedUser(String login) {
        return users.containsKey(login) || login.equalsIgnoreCase(temporaryLogin);
    }
}
