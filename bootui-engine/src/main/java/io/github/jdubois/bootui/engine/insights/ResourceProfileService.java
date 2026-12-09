package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileComparisonDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileFrameDiffDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileFrameDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileRouteDiffDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileRouteDto;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.JournalSourcePanels;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.resources.JfrProfiler;
import io.github.jdubois.bootui.engine.resources.JfrProfiler.RequestSamples;
import io.github.jdubois.bootui.engine.resources.JfrProfiler.Snapshot;
import io.github.jdubois.bootui.engine.resources.JfrProfiler.State;
import io.github.jdubois.bootui.engine.sqltrace.RouteLabel;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Runtime Insights' <b>Profile resources</b> ({@code docs/PLAN-v2.md} §5.11, D17): starts and stops the JVM's {@link
 * JfrProfiler} session only when the developer asks, and reports its samples by route, naming each request's route from
 * the runtime journal. Reading its status starts nothing.
 *
 * <p>The per-route rows are HTTP Exchanges evidence ({@code docs/PLAN-v2.md} §8): while that panel is off, each read
 * keeps the session's sample totals and withholds the rows, saying why.</p>
 */
public final class ResourceProfileService {

    /** The route of requests the journal no longer retains. */
    static final String NOT_RETAINED = "Requests no longer retained";

    /** Why a session cannot run without the journal's request segments. */
    static final String RESOURCES_OFF = "Profile resources joins samples to the request segments the runtime journal's"
            + " resources source measures: add resources to bootui.runtime-journal.sources.";

    /** Why a completed session lists no route while the panel owning HTTP requests is off. */
    static final String ROUTES_HIDDEN = "The http-exchanges panel is disabled, so the samples are not listed by"
            + " route; the session's totals still count every sampled request.";

    /** Why {@code 0} virtual-thread pins on JDK 24+ does not mean {@code synchronized} blocks were absent. */
    static final String JEP_491_NOTE = "On JDK 24 and later (JEP 491), synchronized blocks no longer pin virtual"
            + " threads; jdk.VirtualThreadPinned records only native frames and class initializers.";

    private static final int MAX_APPLICATIONS = 8;
    private static final int MAX_COMPARED_ROUTES = 500;
    private static final int MAX_DIFF_FRAMES_PER_ROUTE = 64;
    private static final Map<JfrProfiler, Map<String, AppHistory>> APP_HISTORIES = new WeakHashMap<>();

    private final RuntimeJournal journal;
    private final Supplier<RouteTemplateResolver> routes;
    private final Duration maxDuration;
    private final JfrProfiler profiler;
    private final Predicate<String> panelEnabled;
    private final int featureVersion;
    private final String defaultKey;
    private volatile String applicationKey;
    /** Held strongly by this service while JfrProfiler holds only a WeakReference, avoiding class-loader retention. */
    private final Consumer<Snapshot> completionHook = this::onSessionCompleted;

    /**
     * @param panelEnabled whether a panel, by its id, may be shown; {@code null} enables every panel
     */
    public ResourceProfileService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Duration maxDuration,
            Predicate<String> panelEnabled) {
        this(
                journal,
                routes,
                maxDuration,
                panelEnabled,
                JfrProfiler.shared(),
                Runtime.version().feature());
    }

    ResourceProfileService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Duration maxDuration,
            Predicate<String> panelEnabled,
            JfrProfiler profiler) {
        this(
                journal,
                routes,
                maxDuration,
                panelEnabled,
                profiler,
                Runtime.version().feature());
    }

    ResourceProfileService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Duration maxDuration,
            Predicate<String> panelEnabled,
            JfrProfiler profiler,
            int featureVersion) {
        this.journal = journal;
        this.panelEnabled = panelEnabled == null ? panel -> true : panelEnabled;
        this.routes = routes == null ? RouteTemplateResolver::empty : routes;
        this.maxDuration = Objects.requireNonNull(maxDuration, "maxDuration");
        this.profiler = profiler;
        this.featureVersion = featureVersion;
        this.defaultKey =
                journal != null && journal.run() != null && journal.run().id() != null
                        ? "run:" + journal.run().id()
                        : "instance:" + UUID.randomUUID();
    }

    /**
     * Associates this service with a stable application identity so recordings and baselines survive DevTools restarts
     * and Quarkus live reloads without leaking across other applications sharing the JVM.
     */
    public void setApplicationKey(String applicationKey) {
        this.applicationKey = applicationKey == null || applicationKey.isBlank() ? null : applicationKey.strip();
    }

    private String effectiveKey() {
        String explicit = applicationKey;
        return explicit != null ? explicit : defaultKey;
    }

    /** The session's state and the last session's results; starts nothing. */
    public RuntimeResourceProfileDto status() {
        return report(profiler.snapshot(), null);
    }

    /**
     * The session's state and the last session's results, optionally filtered by {@code query} (route, hot frame, or
     * comparison status such as {@code grew}, {@code shrank}, {@code new}, or {@code gone}); starts nothing.
     */
    public RuntimeResourceProfileDto status(String query) {
        return report(profiler.snapshot(), query);
    }

    /** Starts a session of {@code bootui.resources.jfr.max-duration}, unless one runs or segments are not measured. */
    public RuntimeResourceProfileDto start() {
        String unavailable = unavailableReason();
        if (unavailable != null) {
            return unavailable(unavailable);
        }
        String appKey = effectiveKey();
        Snapshot previous = profiler.snapshot();
        if (previous.state() == State.COMPLETED && previous.sequence() > 0 && belongsToApp(previous, appKey)) {
            recordCompleted(appKey, previous);
        }
        profiler.prepareNextSession(appKey, completionHook);
        return report(profiler.start(maxDuration));
    }

    /** Ends the running session now and returns its results. */
    public RuntimeResourceProfileDto stop() {
        return report(profiler.stop());
    }

    /** Pins the latest completed JFR recording of this application as the baseline for differential comparison. */
    public RuntimeResourceProfileDto pinBaseline() {
        String unavailable = unavailableReason();
        if (unavailable != null) {
            throw new IllegalStateException(unavailable);
        }
        String appKey = effectiveKey();
        Snapshot current = profiler.snapshot();
        if (current.state() == State.COMPLETED && current.sequence() > 0 && belongsToApp(current, appKey)) {
            recordCompleted(appKey, current);
        }
        synchronized (APP_HISTORIES) {
            AppHistory history = historyOfLocked(appKey, false);
            if (history == null || history.latest == null) {
                throw new IllegalStateException(
                        "Complete a Profile resources session before pinning it as a baseline.");
            }
            history.baseline = history.latest;
            history.baselinePinned = true;
        }
        return report(current);
    }

    /** Clears any retained JFR baseline recording for this application. */
    public RuntimeResourceProfileDto clearBaseline() {
        String unavailable = unavailableReason();
        if (unavailable != null) {
            throw new IllegalStateException(unavailable);
        }
        String appKey = effectiveKey();
        synchronized (APP_HISTORIES) {
            AppHistory history = historyOfLocked(appKey, false);
            if (history != null) {
                history.baseline = null;
                history.baselinePinned = false;
            }
        }
        return report(profiler.snapshot());
    }

    private void onSessionCompleted(Snapshot completed) {
        if (completed == null || completed.state() != State.COMPLETED || completed.sequence() <= 0) {
            return;
        }
        String appKey = effectiveKey();
        if (belongsToApp(completed, appKey)) {
            recordCompleted(appKey, completed);
        }
    }

    private static boolean belongsToApp(Snapshot snapshot, String appKey) {
        return snapshot.owner() == null || snapshot.owner().equals(appKey);
    }

    private MappedSession recordCompleted(String appKey, Snapshot snapshot) {
        synchronized (APP_HISTORIES) {
            AppHistory existing = historyOfLocked(appKey, false);
            if (existing != null && existing.latest != null && existing.latest.sequence() == snapshot.sequence()) {
                return existing.latest;
            }
        }
        MappedSession mapped = map(snapshot, featureVersion);
        synchronized (APP_HISTORIES) {
            AppHistory history = historyOfLocked(appKey, true);
            if (history.latest != null && history.latest.sequence() == snapshot.sequence()) {
                return history.latest;
            }
            if (history.latest != null && !history.baselinePinned) {
                history.baseline = history.latest;
            }
            history.latest = mapped;
            return mapped;
        }
    }

    private AppHistory historyOfLocked(String appKey, boolean create) {
        Map<String, AppHistory> byApp = APP_HISTORIES.get(profiler);
        if (byApp == null) {
            if (!create) {
                return null;
            }
            byApp = new LinkedHashMap<>();
            APP_HISTORIES.put(profiler, byApp);
        }
        AppHistory history = byApp.get(appKey);
        if (history == null && create) {
            history = new AppHistory();
            byApp.put(appKey, history);
            while (byApp.size() > MAX_APPLICATIONS) {
                evictAppLocked(byApp, appKey);
            }
        }
        return history;
    }

    private static void evictAppLocked(Map<String, AppHistory> byApp, String keepKey) {
        Iterator<Map.Entry<String, AppHistory>> it = byApp.entrySet().iterator();
        String unpinnedVictim = null;
        String oldestVictim = null;
        while (it.hasNext()) {
            Map.Entry<String, AppHistory> entry = it.next();
            if (entry.getKey().equals(keepKey)) {
                continue;
            }
            if (oldestVictim == null) {
                oldestVictim = entry.getKey();
            }
            if (!entry.getValue().baselinePinned) {
                unpinnedVictim = entry.getKey();
                break;
            }
        }
        String victim = unpinnedVictim != null ? unpinnedVictim : oldestVictim;
        if (victim != null) {
            byApp.remove(victim);
        }
    }

    private String unavailableReason() {
        if (journal == null || !journal.settings().enabled()) {
            return RuntimeInsightsService.DISABLED;
        }
        return journal.records(JournalSource.RESOURCES) ? null : RESOURCES_OFF;
    }

    private RuntimeResourceProfileDto unavailable(String reason) {
        return new RuntimeResourceProfileDto(
                State.UNAVAILABLE.name(),
                reason,
                null,
                null,
                null,
                null,
                maxDuration.toSeconds(),
                0,
                0,
                0,
                false,
                0,
                0,
                0,
                List.of(),
                0,
                List.of(),
                false,
                null,
                null,
                null);
    }

    private RuntimeResourceProfileDto report(Snapshot snapshot) {
        return report(snapshot, null);
    }

    private synchronized RuntimeResourceProfileDto report(Snapshot snapshot, String query) {
        String unavailable = unavailableReason();
        if (unavailable != null && snapshot.state() != State.RUNNING) {
            return unavailable(unavailable);
        }
        String appKey = effectiveKey();
        if (snapshot.state() == State.COMPLETED && snapshot.sequence() > 0 && belongsToApp(snapshot, appKey)) {
            recordCompleted(appKey, snapshot);
        }
        MappedSession latestApp;
        MappedSession baseApp;
        boolean baselinePinned;
        synchronized (APP_HISTORIES) {
            AppHistory history = historyOfLocked(appKey, false);
            latestApp = history == null ? null : history.latest;
            baseApp = history == null ? null : history.baseline;
            baselinePinned = history != null && history.baselinePinned && baseApp != null;
        }
        Long baseStartedAt = baseApp == null ? null : baseApp.startedAt();
        Long baseFinishedAt = baseApp == null ? null : baseApp.finishedAt();

        // If JFR is currently RUNNING, UNAVAILABLE, or FAILED for this app, report the live state with retained
        // baseline metadata.
        if (snapshot.state() == State.RUNNING
                || snapshot.state() == State.UNAVAILABLE
                || (snapshot.state() == State.FAILED && belongsToApp(snapshot, appKey))) {
            JfrProfiler.Analysis analysis = snapshot.analysis();
            return new RuntimeResourceProfileDto(
                    snapshot.state().name(),
                    snapshot.reason(),
                    snapshot.sampler(),
                    millis(snapshot.startedAt()),
                    millis(snapshot.endsAt()),
                    millis(snapshot.finishedAt()),
                    maxDuration.toSeconds(),
                    analysis.cpuSamples(),
                    analysis.outsideSamples(),
                    analysis.requests().size(),
                    snapshot.virtualThreadPinningSupported(),
                    analysis.pinnedEvents(),
                    analysis.outsidePinnedEvents(),
                    analysis.pinnedDurationMicros(),
                    List.of(),
                    0,
                    List.of(),
                    baselinePinned,
                    baseStartedAt,
                    baseFinishedAt,
                    null);
        }

        // Otherwise show this application's own latest completed session (or IDLE if none ran for this application).
        if (latestApp == null) {
            return new RuntimeResourceProfileDto(
                    State.IDLE.name(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    maxDuration.toSeconds(),
                    0,
                    0,
                    0,
                    JfrProfiler.virtualThreadPinningSupported(),
                    0,
                    0,
                    0,
                    List.of(),
                    0,
                    List.of(),
                    baselinePinned,
                    baseStartedAt,
                    baseFinishedAt,
                    null);
        }

        boolean routesShown = routesVisible();
        String needle = query == null || query.isBlank() ? null : query.trim().toLowerCase(Locale.ROOT);
        List<String> limitations = new ArrayList<>(latestApp.baseLimitations());
        if (!routesShown) {
            limitations.add(ROUTES_HIDDEN);
        }
        RuntimeResourceProfileComparisonDto comparison = null;
        if (baseApp != null && baseApp.sequence() != latestApp.sequence()) {
            comparison = compareSessions(baseApp, latestApp, baselinePinned, routesShown, needle);
            if (routesShown && (baseApp.routesTruncated() || latestApp.routesTruncated())) {
                limitations.add("More than " + MAX_COMPARED_ROUTES
                        + " routes were sampled; routes beyond that bound are omitted from per-route comparison.");
            }
        }
        List<RuntimeResourceProfileRouteDto> listedRoutes;
        int listedOmitted;
        if (!routesShown) {
            listedRoutes = List.of();
            listedOmitted = 0;
        } else if (needle == null) {
            listedRoutes = latestApp.topRoutes();
            listedOmitted = latestApp.routesOmitted();
        } else {
            List<RuntimeResourceProfileRouteDto> matched = latestApp.allRoutes().stream()
                    .filter(route -> matchesRoute(route, needle))
                    .toList();
            listedOmitted = Math.max(0, matched.size() - RuntimeResourceProfileDto.MAX_ROUTES);
            listedRoutes = listedOmitted > 0 ? matched.subList(0, RuntimeResourceProfileDto.MAX_ROUTES) : matched;
        }
        return new RuntimeResourceProfileDto(
                State.COMPLETED.name(),
                null,
                latestApp.sampler(),
                latestApp.startedAt(),
                latestApp.endsAt(),
                latestApp.finishedAt(),
                maxDuration.toSeconds(),
                latestApp.cpuSamples(),
                latestApp.outsideSamples(),
                latestApp.requests(),
                latestApp.virtualThreadPinningSupported(),
                latestApp.pinnedEvents(),
                latestApp.outsidePinnedEvents(),
                latestApp.pinnedDurationMicros(),
                listedRoutes,
                listedOmitted,
                List.copyOf(limitations),
                baselinePinned,
                baseStartedAt,
                baseFinishedAt,
                comparison);
    }

    private boolean routesVisible() {
        for (String panel : JournalSourcePanels.panelsOf(JournalSource.HTTP)) {
            try {
                if (!panelEnabled.test(panel)) {
                    return false;
                }
            } catch (RuntimeException ex) {
                return false;
            }
        }
        return true;
    }

    /** Names each request's route from the journal once, when the session completes, before it may evict them. */
    private MappedSession map(Snapshot snapshot, int featureVersion) {
        JfrProfiler.Analysis analysis = snapshot.analysis();
        Map<String, RequestSamples> requests = analysis.requests();
        Map<String, String> routeOf = routesOf(requests);
        Map<String, Route> byRoute = new LinkedHashMap<>();
        requests.forEach((requestId, samples) -> byRoute.computeIfAbsent(
                        routeOf.getOrDefault(requestId, NOT_RETAINED), Route::new)
                .add(samples));
        Comparator<Route> byCpuThenPinning = Comparator.comparingLong((Route route) -> route.cpuSamples)
                .reversed()
                .thenComparing(Comparator.comparingLong((Route route) -> route.pinnedDurationMicros)
                        .reversed())
                .thenComparing(Comparator.comparingLong((Route route) -> route.pinnedEvents)
                        .reversed())
                .thenComparing(Comparator.comparingLong((Route route) -> route.allocatedBytes)
                        .reversed())
                .thenComparing(route -> route.name);
        List<Route> sorted = byRoute.values().stream().sorted(byCpuThenPinning).toList();
        List<Route> selected;
        if (sorted.size() <= RuntimeResourceProfileDto.MAX_ROUTES) {
            selected = sorted;
        } else {
            selected = new ArrayList<>(sorted.subList(0, RuntimeResourceProfileDto.MAX_ROUTES));
            List<Route> overflowPinned = sorted.subList(RuntimeResourceProfileDto.MAX_ROUTES, sorted.size()).stream()
                    .filter(route -> route.pinnedEvents > 0)
                    .sorted(Comparator.comparingLong((Route route) -> route.pinnedDurationMicros)
                            .reversed()
                            .thenComparing(Comparator.comparingLong((Route route) -> route.pinnedEvents)
                                    .reversed())
                            .thenComparing(byCpuThenPinning))
                    .toList();
            int replaceIdx = selected.size() - 1;
            for (Route pinnedRoute : overflowPinned) {
                while (replaceIdx >= 0 && selected.get(replaceIdx).pinnedEvents > 0) {
                    replaceIdx--;
                }
                if (replaceIdx < 0) {
                    break;
                }
                selected.set(replaceIdx--, pinnedRoute);
            }
            selected.sort(byCpuThenPinning);
        }
        List<RuntimeResourceProfileRouteDto> topRoutes =
                selected.stream().map(Route::dto).toList();
        int omitted = sorted.size() - topRoutes.size();
        List<RuntimeResourceProfileRouteDto> allRoutes =
                sorted.stream().limit(MAX_COMPARED_ROUTES + 1L).map(Route::dto).toList();
        Map<String, MappedRoute> routesByName = new LinkedHashMap<>();
        boolean routesTruncated = false;
        for (Route route : sorted) {
            if (NOT_RETAINED.equals(route.name)) {
                continue;
            }
            if (routesByName.size() >= MAX_COMPARED_ROUTES) {
                routesTruncated = true;
                break;
            }
            routesByName.put(route.name, route.mapped());
        }
        return new MappedSession(
                snapshot.sequence(),
                snapshot.sampler(),
                millis(snapshot.startedAt()),
                millis(snapshot.endsAt()),
                millis(snapshot.finishedAt()),
                analysis.cpuSamples(),
                analysis.outsideSamples(),
                requests.size(),
                snapshot.virtualThreadPinningSupported(),
                analysis.pinnedEvents(),
                analysis.outsidePinnedEvents(),
                analysis.pinnedDurationMicros(),
                topRoutes,
                omitted,
                allRoutes,
                List.copyOf(limitations(snapshot, featureVersion)),
                Map.copyOf(routesByName),
                routesTruncated);
    }

    private static RuntimeResourceProfileComparisonDto compareSessions(
            MappedSession base, MappedSession current, boolean pinned, boolean routesShown, String needle) {
        String source = pinned ? "PINNED" : "PREVIOUS_RECORDING";
        long baseStarted = base.startedAt() == null ? 0L : base.startedAt();
        long baseFinished = base.finishedAt() == null ? 0L : base.finishedAt();
        long deltaCpu = current.cpuSamples() - base.cpuSamples();
        long deltaRequests = current.requests() - base.requests();
        long deltaPinned = current.pinnedEvents() - base.pinnedEvents();
        long deltaPinnedMicros = current.pinnedDurationMicros() - base.pinnedDurationMicros();
        if (!routesShown) {
            return new RuntimeResourceProfileComparisonDto(
                    source,
                    base.sampler(),
                    baseStarted,
                    baseFinished,
                    base.cpuSamples(),
                    deltaCpu,
                    base.requests(),
                    deltaRequests,
                    base.pinnedEvents(),
                    deltaPinned,
                    base.pinnedDurationMicros(),
                    deltaPinnedMicros,
                    List.of(),
                    0);
        }
        long baseJoinedCpu = Math.max(0L, base.cpuSamples() - base.outsideSamples());
        long currJoinedCpu = Math.max(0L, current.cpuSamples() - current.outsideSamples());
        Set<String> allRoutes = new LinkedHashSet<>(current.routesByName().keySet());
        allRoutes.addAll(base.routesByName().keySet());
        List<RuntimeResourceProfileRouteDiffDto> diffs = new ArrayList<>(allRoutes.size());
        for (String name : allRoutes) {
            MappedRoute b = base.routesByName().get(name);
            MappedRoute c = current.routesByName().get(name);
            diffs.add(diffRoute(
                    name, b, c, baseJoinedCpu, currJoinedCpu, base.routesTruncated(), current.routesTruncated()));
        }
        diffs.sort(Comparator.comparingInt(
                        (RuntimeResourceProfileRouteDiffDto d) -> "UNCHANGED".equals(d.status()) ? 1 : 0)
                .thenComparing(Comparator.comparingDouble(
                                (RuntimeResourceProfileRouteDiffDto d) -> Math.abs(d.deltaCpuShare()))
                        .reversed())
                .thenComparing(Comparator.comparingLong(
                                (RuntimeResourceProfileRouteDiffDto d) -> Math.abs(d.deltaCpuSamples()))
                        .reversed())
                .thenComparing(Comparator.comparingLong(
                                (RuntimeResourceProfileRouteDiffDto d) -> Math.abs(d.deltaPinnedDurationMicros()))
                        .reversed())
                .thenComparing(Comparator.comparingLong(
                                (RuntimeResourceProfileRouteDiffDto d) -> Math.abs(d.deltaAllocatedBytes()))
                        .reversed())
                .thenComparing(Comparator.comparingLong(RuntimeResourceProfileRouteDiffDto::currentCpuSamples)
                        .reversed())
                .thenComparing(RuntimeResourceProfileRouteDiffDto::route));
        List<RuntimeResourceProfileRouteDiffDto> filtered = needle == null
                ? diffs
                : diffs.stream().filter(d -> matchesRouteDiff(d, needle)).toList();
        int omitted = Math.max(0, filtered.size() - RuntimeResourceProfileDto.MAX_ROUTES);
        List<RuntimeResourceProfileRouteDiffDto> listed =
                omitted > 0 ? filtered.subList(0, RuntimeResourceProfileDto.MAX_ROUTES) : filtered;
        return new RuntimeResourceProfileComparisonDto(
                source,
                base.sampler(),
                baseStarted,
                baseFinished,
                base.cpuSamples(),
                deltaCpu,
                base.requests(),
                deltaRequests,
                base.pinnedEvents(),
                deltaPinned,
                base.pinnedDurationMicros(),
                deltaPinnedMicros,
                listed,
                omitted);
    }

    private static boolean matchesRoute(RuntimeResourceProfileRouteDto route, String needle) {
        if (route.route().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        for (RuntimeResourceProfileFrameDto frame : route.hotFrames()) {
            if (frame.frame().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        for (RuntimeResourceProfileFrameDto frame : route.pinnedFrames()) {
            if (frame.frame().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesRouteDiff(RuntimeResourceProfileRouteDiffDto diff, String needle) {
        if (isProfileDiffStatus(needle)) {
            return diff.status() != null && diff.status().equalsIgnoreCase(needle);
        }
        if (diff.route().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        for (RuntimeResourceProfileFrameDiffDto frame : diff.frameChanges()) {
            if (frame.frame().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProfileDiffStatus(String needle) {
        return switch (needle) {
            case "grew", "shrank", "new", "gone", "unchanged" -> true;
            default -> false;
        };
    }

    private static RuntimeResourceProfileRouteDiffDto diffRoute(
            String name,
            MappedRoute base,
            MappedRoute current,
            long baseJoinedCpu,
            long currJoinedCpu,
            boolean baseTruncated,
            boolean currentTruncated) {
        long bReq = base == null ? 0L : base.requests();
        long cReq = current == null ? 0L : current.requests();
        long bCpu = base == null ? 0L : base.cpuSamples();
        long cCpu = current == null ? 0L : current.cpuSamples();
        long dCpu = cCpu - bCpu;
        double bShare = sharePercent(bCpu, baseJoinedCpu);
        double cShare = sharePercent(cCpu, currJoinedCpu);
        double dShare = round1(cShare - bShare);
        long bAlloc = base == null ? 0L : base.allocatedBytes();
        long cAlloc = current == null ? 0L : current.allocatedBytes();
        long dAlloc = cAlloc - bAlloc;
        long bPin = base == null ? 0L : base.pinnedEvents();
        long cPin = current == null ? 0L : current.pinnedEvents();
        long dPin = cPin - bPin;
        long bPinUs = base == null ? 0L : base.pinnedDurationMicros();
        long cPinUs = current == null ? 0L : current.pinnedDurationMicros();
        long dPinUs = cPinUs - bPinUs;

        String status;
        if (base == null) {
            status = baseTruncated ? "UNCHANGED" : "NEW";
        } else if (current == null) {
            status = currentTruncated ? "UNCHANGED" : "GONE";
        } else {
            boolean cpuGrew = dShare >= 5.0 || (dCpu >= 3 && (bCpu == 0 || (cCpu - bCpu) * 100.0 / bCpu >= 15.0));
            boolean cpuShrank = dShare <= -5.0 || (dCpu <= -3 && bCpu > 0 && (bCpu - cCpu) * 100.0 / bCpu >= 15.0);
            boolean allocGrew = dAlloc >= 65_536L && (bAlloc == 0 || (cAlloc - bAlloc) * 100.0 / bAlloc >= 20.0);
            boolean allocShrank = dAlloc <= -65_536L && bAlloc > 0 && (bAlloc - cAlloc) * 100.0 / bAlloc >= 20.0;
            boolean pinGrew = dPin > 0 || dPinUs >= 1_000L;
            boolean pinShrank = dPin < 0 || (bPinUs > 0 && dPinUs <= -1_000L);
            if (cpuGrew || pinGrew || (allocGrew && !cpuShrank)) {
                status = "GREW";
            } else if (cpuShrank || pinShrank || allocShrank) {
                status = "SHRANK";
            } else {
                status = "UNCHANGED";
            }
        }
        List<RuntimeResourceProfileFrameDiffDto> frameChanges = diffFrames(
                base == null ? Map.of() : base.frames(),
                current == null ? Map.of() : current.frames(),
                bCpu,
                cCpu,
                base != null && base.framesTruncated(),
                current != null && current.framesTruncated());
        return new RuntimeResourceProfileRouteDiffDto(
                name,
                status,
                bReq,
                cReq,
                cReq - bReq,
                bCpu,
                cCpu,
                dCpu,
                bShare,
                cShare,
                dShare,
                bAlloc,
                cAlloc,
                dAlloc,
                bPin,
                cPin,
                dPin,
                bPinUs,
                cPinUs,
                dPinUs,
                frameChanges);
    }

    private static List<RuntimeResourceProfileFrameDiffDto> diffFrames(
            Map<String, Long> baseFrames,
            Map<String, Long> currFrames,
            long bRouteCpu,
            long cRouteCpu,
            boolean baseFramesTruncated,
            boolean currFramesTruncated) {
        Set<String> names = new LinkedHashSet<>(currFrames.keySet());
        names.addAll(baseFrames.keySet());
        List<RuntimeResourceProfileFrameDiffDto> changes = new ArrayList<>();
        for (String frame : names) {
            long b = baseFrames.getOrDefault(frame, 0L);
            long c = currFrames.getOrDefault(frame, 0L);
            long d = c - b;
            double bShare = sharePercent(b, bRouteCpu);
            double cShare = sharePercent(c, cRouteCpu);
            double dShare = round1(cShare - bShare);
            long minSampleDelta = Math.max(bRouteCpu, cRouteCpu) >= 10 ? 2L : 1L;
            if (Math.abs(d) < minSampleDelta && Math.abs(dShare) < 5.0) {
                continue;
            }
            if (b == 0L && baseFramesTruncated) {
                continue;
            }
            if (c == 0L && currFramesTruncated) {
                continue;
            }
            String status;
            if (b == 0L && c > 0L) {
                status = "NEW";
            } else if (b > 0L && c == 0L) {
                status = "GONE";
            } else if (c > b || (c == b && dShare > 0)) {
                status = "GREW";
            } else {
                status = "SHRANK";
            }
            changes.add(new RuntimeResourceProfileFrameDiffDto(frame, status, b, c, d, bShare, cShare, dShare));
        }
        changes.sort(Comparator.comparingLong((RuntimeResourceProfileFrameDiffDto f) -> Math.abs(f.deltaSamples()))
                .reversed()
                .thenComparing(
                        Comparator.comparingDouble((RuntimeResourceProfileFrameDiffDto f) -> Math.abs(f.deltaShare()))
                                .reversed())
                .thenComparing(Comparator.comparingLong(RuntimeResourceProfileFrameDiffDto::currentSamples)
                        .reversed())
                .thenComparing(RuntimeResourceProfileFrameDiffDto::frame));
        return changes.size() <= RuntimeResourceProfileRouteDiffDto.MAX_FRAME_CHANGES
                ? List.copyOf(changes)
                : List.copyOf(changes.subList(0, RuntimeResourceProfileRouteDiffDto.MAX_FRAME_CHANGES));
    }

    private static double sharePercent(long part, long whole) {
        return whole <= 0L ? 0.0 : round1(100.0 * part / whole);
    }

    private static double round1(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        return rounded == 0.0 ? 0.0 : rounded;
    }

    private Map<String, String> routesOf(Map<String, RequestSamples> requests) {
        Map<String, String> routeOf = new HashMap<>();
        if (journal == null || requests.isEmpty()) {
            return routeOf;
        }
        RouteTemplateResolver resolver;
        try {
            resolver = routes.get();
        } catch (RuntimeException ex) {
            resolver = null;
        }
        if (resolver == null) {
            resolver = RouteTemplateResolver.empty();
        }
        for (JournalEntry entry : journal.entries()) {
            if (entry.event().source() == JournalSource.HTTP
                    && entry.event().requestId() != null
                    && requests.containsKey(entry.event().requestId())
                    && entry.event().payload() instanceof HttpPayload http) {
                routeOf.put(
                        entry.event().requestId(),
                        RouteLabel.of(http.method(), http.path(), http.routeTemplate(), http.operation(), resolver)
                                .id());
            }
        }
        return routeOf;
    }

    private static List<String> limitations(Snapshot snapshot, int featureVersion) {
        List<String> limitations = new ArrayList<>();
        limitations.add(
                JfrProfiler.CPU_TIME_SAMPLER.equals(snapshot.sampler())
                        ? "CPU is counted in samples, one per 10 ms of each thread's CPU time (jdk.CPUTimeSample), not"
                                + " as a measured time."
                        : "CPU is counted in samples of running threads every 10 ms (jdk.ExecutionSample), not as a"
                                + " measured time; JFR samples a bounded number of threads each time.");
        limitations.add("Allocated bytes are JFR's estimate from its allocation samples.");
        limitations.add("Work a request ran on a thread no BootUI scope covers, such as a raw executor, counts as"
                + " outside requests.");
        if (snapshot.virtualThreadPinningSupported() && featureVersion >= 24) {
            limitations.add(JEP_491_NOTE);
        }
        if (snapshot.otherRecording()) {
            limitations.add("Another JFR recording ran at the same time; JFR applies the most detailed settings of"
                    + " both, so either may have sampled more often.");
        }
        if (snapshot.analysis().requestsTruncated()) {
            limitations.add("Samples of requests beyond the first 10,000 were not joined.");
        }
        return limitations;
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static final class Route {

        private final String name;
        private long requests;
        private long cpuSamples;
        private long allocatedBytes;
        private boolean virtualThreads;
        private final Map<String, Long> frames = new HashMap<>();
        private long pinnedEvents;
        private long pinnedDurationMicros;
        private final Map<String, Long> pinnedFrames = new HashMap<>();

        Route(String name) {
            this.name = name;
        }

        void add(RequestSamples samples) {
            requests++;
            cpuSamples += samples.cpuSamples();
            allocatedBytes += samples.allocatedBytes();
            virtualThreads |= samples.virtualThread();
            samples.frames().forEach((frame, count) -> frames.merge(frame, count, Long::sum));
            pinnedEvents += samples.pinnedEvents();
            pinnedDurationMicros += samples.pinnedDurationMicros();
            samples.pinnedFrames().forEach((frame, count) -> pinnedFrames.merge(frame, count, Long::sum));
        }

        RuntimeResourceProfileRouteDto dto() {
            return new RuntimeResourceProfileRouteDto(
                    name,
                    requests,
                    cpuSamples,
                    allocatedBytes,
                    virtualThreads,
                    topFrames(frames),
                    pinnedEvents,
                    pinnedDurationMicros,
                    topFrames(pinnedFrames));
        }

        MappedRoute mapped() {
            return new MappedRoute(
                    requests,
                    cpuSamples,
                    allocatedBytes,
                    boundedFrames(frames, MAX_DIFF_FRAMES_PER_ROUTE),
                    frames.size() > MAX_DIFF_FRAMES_PER_ROUTE,
                    pinnedEvents,
                    pinnedDurationMicros);
        }

        private static List<RuntimeResourceProfileFrameDto> topFrames(Map<String, Long> counts) {
            return counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue()
                            .reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .limit(RuntimeResourceProfileRouteDto.MAX_FRAMES)
                    .map(entry -> new RuntimeResourceProfileFrameDto(entry.getKey(), entry.getValue()))
                    .toList();
        }

        private static Map<String, Long> boundedFrames(Map<String, Long> counts, int limit) {
            Map<String, Long> out = new LinkedHashMap<>();
            counts.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue()
                            .reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .limit(limit)
                    .forEach(entry -> out.put(entry.getKey(), entry.getValue()));
            return Map.copyOf(out);
        }
    }

    private static final class AppHistory {
        MappedSession latest;
        MappedSession baseline;
        boolean baselinePinned;
    }

    private record MappedSession(
            long sequence,
            String sampler,
            Long startedAt,
            Long endsAt,
            Long finishedAt,
            long cpuSamples,
            long outsideSamples,
            int requests,
            boolean virtualThreadPinningSupported,
            long pinnedEvents,
            long outsidePinnedEvents,
            long pinnedDurationMicros,
            List<RuntimeResourceProfileRouteDto> topRoutes,
            int routesOmitted,
            List<RuntimeResourceProfileRouteDto> allRoutes,
            List<String> baseLimitations,
            Map<String, MappedRoute> routesByName,
            boolean routesTruncated) {}

    private record MappedRoute(
            long requests,
            long cpuSamples,
            long allocatedBytes,
            Map<String, Long> frames,
            boolean framesTruncated,
            long pinnedEvents,
            long pinnedDurationMicros) {}
}
