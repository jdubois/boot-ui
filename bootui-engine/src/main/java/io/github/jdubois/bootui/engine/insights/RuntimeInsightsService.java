package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightCheckDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightCoverageDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsWindowDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDetailDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationRowDto;
import io.github.jdubois.bootui.engine.codepaths.CodePathsService;
import io.github.jdubois.bootui.engine.exceptions.LogCoverage;
import io.github.jdubois.bootui.engine.inventory.CodeInventoryService;
import io.github.jdubois.bootui.engine.journal.AgentEvidence;
import io.github.jdubois.bootui.engine.journal.AiCallOwners;
import io.github.jdubois.bootui.engine.journal.ControlMarkers;
import io.github.jdubois.bootui.engine.journal.JournalActivityFeed;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalCompleteness;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalEvidenceSnapshot;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.JournalSourcePanels;
import io.github.jdubois.bootui.engine.journal.JournalStatus;
import io.github.jdubois.bootui.engine.journal.JournalTextExposure;
import io.github.jdubois.bootui.engine.journal.LifecyclePayload;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.ScheduledPayload;
import io.github.jdubois.bootui.engine.journal.SqlCaptureScopes;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Runtime Insights ({@code docs/PLAN-v2.md} §5.4, §5.5), shared by every adapter: projects the journal's retained events
 * on read, evaluates every observation, and caches the result until the journal records more.
 *
 * <p>An observation whose source the journal does not record, or whose panel is disabled, is reported not applicable
 * with the reason, never silently skipped. One that reads SQL where this application's SQL cannot be recorded, as over
 * R2DBC, is reported {@code UNAVAILABLE} with the reason. One whose source dropped events reports its findings as
 * {@code PARTIAL}.</p>
 */
public final class RuntimeInsightsService {

    /**
     * How long after the journal's loss horizon a request or an execution may still have lost an event: a messaging or
     * WebSocket anchor's start is derived from its end and duration in whole milliseconds, and a wall clock can be that
     * coarse, so an anchor can read a little later than its first child.
     */
    static final long LOSS_HORIZON_SLACK_MILLIS = 16;

    /**
     * The words of the limitation and check reasons naming work left out because it started before an event the journal
     * evicted or cleared. The agent view matches them rather than the counts.
     */
    public static final String LEFT_OUT_BEFORE_LOSS = "started before events the journal evicted or cleared";

    /** The evidence rows an observation's detail returns at most. */
    public static final int MAX_EVIDENCE_ROWS = 20;

    /** The exemplar request ids an observation names at most. */
    public static final int MAX_EXEMPLARS = 3;

    /** The markers a report's limitation names at most. */
    static final int MAX_NAMED_MARKERS = 3;

    /** The Code Inventory panel's id, whose evidence {@code changed-code-not-executed} reads. */
    static final String CODE_INVENTORY_PANEL = BootUiPanels.CODE_INVENTORY;

    static final String CODE_INVENTORY_DISABLED = "The Code Inventory panel, whose evidence this reads, is disabled.";

    /** Why Runtime Insights is unavailable without the journal, naming the property to set. */
    public static final String DISABLED = "Runtime Insights reads the runtime journal, which is disabled:"
            + " set bootui.runtime-journal.enabled=true.";

    /** Why no route is listed as not exercised when the application's declared routes could not be read. */
    public static final String ROUTE_INVENTORY_UNAVAILABLE = "The application's declared routes could not be read, so"
            + " the routes no request reached are not listed: that does not mean every route was exercised.";

    /** Why no route is listed as not exercised when the runtime journal does not record HTTP requests. */
    public static final String ROUTE_EXERCISE_UNRECORDED = "The runtime journal does not record the http source"
            + " (bootui.runtime-journal.sources), so the routes no request reached are not listed.";

    /**
     * Prefix of the limitation naming retained scheduled runs and consumed messages, which {@code requests} does not
     * count. The agent view matches this prefix rather than the counted totals.
     */
    public static final String NON_HTTP_PREFIX = "Retained non-HTTP executions, which requests does not count:";

    private static final long CHURN_WINDOW_NANOS = 1_000_000_000L;
    private static final long CHURN_MIN_EVENTS = 128;
    private final LongSupplier nanoTime;
    private final RuntimeJournal journal;
    private final Supplier<RouteTemplateResolver> routes;
    private final Predicate<String> panelEnabled;
    private final List<Observation> observations;
    private final InsightsStack stack;
    private final Supplier<List<RunSummary>> runs;
    private Cached cached;
    private long cachedAt;
    private RuntimeJournal.PollingBoundary cachedBoundary;
    private LogCoverage.PassiveWindow cachedLogWindow;
    private AgentEvidence.Read cachedPathsRead;
    private AgentEvidence.Read cachedInventoryRead;
    private long cachedCodeInventory;
    private long cachedCodePathsBoundary;
    private boolean cachedCodePathsVisible;
    private boolean cachedCodeInventoryVisible;
    private boolean cachedStructureVisible;
    private boolean cachedOpenOverflow;
    private long cachedCollectedUnclosed;
    private String cachedPropagationReason;
    private SecretCapture cachedSecretCapture;
    private volatile Function<String, Integer> poolSizes;
    private volatile Function<String, PoolFacts> poolFacts;
    private volatile Supplier<io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot> openConnections;
    private volatile ExposurePolicy exposure;
    private volatile Supplier<List<MappingDto>> declaredMappings;
    private volatile Supplier<JournalAggregates.RouteLabels> runRoutes;
    private volatile Supplier<SqlCapture> sqlCapture;
    private volatile Supplier<AppEventCapture> appEventCapture;
    private volatile Supplier<AuthorizationCapture> authorizationCapture;
    private volatile Supplier<CacheCapture> cacheCapture;
    private volatile Supplier<LogCoverage> logCoverage;
    private volatile Supplier<LogSecretMatcher.Values> logSecretValues;
    private volatile List<String> unrecordedWork = List.of();
    private volatile Function<String, String> panelUnavailable;
    private volatile LongSupplier codeInventoryFingerprint;
    private volatile LongSupplier codePathsFingerprint;
    private volatile LongSupplier codePathsBoundary;
    private volatile Supplier<AgentEvidence.Read> codePathsReads;
    private volatile Supplier<AgentEvidence.Read> codeInventoryReads;
    // The reads of the projection in progress, set and cleared by current() under this service's lock.
    private AgentEvidence.Read codePathsRead;
    private AgentEvidence.Read codeInventoryRead;
    private String previousRunOf;
    private RunSummary previousRun;
    private boolean assumeValidated;

    /**
     * @param journal the journal, or {@code null} when the adapter created none
     * @param routes the application's declared routes, or {@code null}
     * @param panelEnabled whether a panel, by its id, is enabled; {@code null} enables every panel
     * @param stack the stack serving the application, or {@code null} when unknown
     * @param runs the summaries of this application's runs kept in this JVM, newest first, such as
     *     {@code () -> RunHistory.shared().summaries(aggregates.application())}, so another application sharing the
     *     JVM is never its previous run, or {@code null}
     */
    public RuntimeInsightsService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled,
            InsightsStack stack,
            Supplier<List<RunSummary>> runs) {
        this(journal, routes, panelEnabled, stack, runs, AiUsageByRoute.DEFAULT_TOKEN_THRESHOLD);
    }

    /**
     * @param aiTokenThreshold the tokens of one model call above which {@code ai-usage-by-route} reports its route
     *     from that call alone
     */
    public RuntimeInsightsService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled,
            InsightsStack stack,
            Supplier<List<RunSummary>> runs,
            long aiTokenThreshold) {
        this(journal, routes, panelEnabled, stack, runs, defaultObservations(aiTokenThreshold));
    }

    RuntimeInsightsService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled,
            InsightsStack stack,
            Supplier<List<RunSummary>> runs,
            List<Observation> observations) {
        this(journal, routes, panelEnabled, stack, runs, observations, System::nanoTime);
    }

    RuntimeInsightsService(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled,
            InsightsStack stack,
            Supplier<List<RunSummary>> runs,
            List<Observation> observations,
            LongSupplier nanoTime) {
        this.journal = journal;
        this.routes = routes == null ? RouteTemplateResolver::empty : routes;
        this.panelEnabled = panelEnabled == null ? panel -> true : panelEnabled;
        this.stack = stack;
        this.runs = runs;
        this.observations = List.copyOf(observations);
        this.nanoTime = nanoTime;
    }

    /**
     * Lists every kind as if it had passed its external validation, so a test reads a kind's own listing rules
     * ({@code docs/PLAN-v2.md} M4-19) apart from the gate (M4-20).
     */
    synchronized void assumeValidated() {
        this.assumeValidated = true;
        this.cached = null;
    }

    /**
     * Installs the resolver of each application frame's proxy boundaries, which {@code proxy-bypass} reads
     * ({@code docs/PLAN-v2.md} §5.12); without one, it does not apply.
     */
    public synchronized void setProxyBoundaries(ProxyBoundaries boundaries) {
        for (Observation observation : observations) {
            if (observation instanceof ProxyBypass bypass) {
                bypass.setBoundaries(boundaries);
            }
        }
        this.cached = null;
    }

    /**
     * Installs why the BootUI agent does not propagate executor work for this application, {@code null} when it does,
     * which {@code work-after-response} needs ({@code docs/PLAN-v2.md} §5.17), and
     * {@code bootui.agent.executors.max-handoff}; without propagation, that observation does not apply.
     */
    public synchronized void setAgent(
            java.util.function.Supplier<String> propagationUnavailable, java.time.Duration maxHandoff) {
        for (Observation observation : observations) {
            if (observation instanceof WorkAfterResponse work) {
                work.setAgent(propagationUnavailable, maxHandoff);
            }
        }
        this.cached = null;
    }

    /**
     * Installs what Code Inventory reports about this run's changed methods, which {@code changed-code-not-executed}
     * reads ({@code docs/PLAN-v2.md} §5.17), such as {@code CodeInventoryService::changedCode}; without it, or while the
     * Code Inventory panel is disabled, that observation does not apply. A change in what it reports invalidates the
     * cached projection, since the agent's hit flags change without a journal event.
     */
    public synchronized void setCodeInventory(Supplier<CodeInventoryService.ChangedCode> changes) {
        setCodeInventory(changes, null);
    }

    /**
     * {@link #setCodeInventory(Supplier)}, with a cheap fingerprint of what {@code changes} would answer, such as
     * {@code CodeInventoryService::changesFingerprint}: a read compares it to decide whether its cached projection is
     * stale, instead of asking Code Inventory for its changes, which builds its whole view. Without it, the changes are
     * asked for on each read.
     */
    public synchronized void setCodeInventory(
            Supplier<CodeInventoryService.ChangedCode> changes, LongSupplier fingerprint) {
        this.codeInventoryFingerprint = changes == null || fingerprint == null
                ? null
                : () -> fingerprint.getAsLong() * 31 + (codeInventoryVisible() ? 1 : 0);
        for (Observation observation : observations) {
            if (observation instanceof ChangedCodeNotExecuted changed) {
                changed.setChanges(
                        changes == null
                                ? null
                                : () -> {
                                    CodeInventoryService.ChangedCode code = changes.get();
                                    if (code == null || code.unavailableReason() != null) {
                                        // Without the agent, its reason comes first, whatever the panel's state.
                                        return code;
                                    }
                                    return codeInventoryVisible()
                                            ? code
                                            : new CodeInventoryService.ChangedCode(
                                                    CODE_INVENTORY_DISABLED, false, null, List.of(), 0L, null, null);
                                });
            }
        }
        this.cached = null;
    }

    /**
     * Installs what Code Paths says about each route's handler ({@code docs/PLAN-v2.md} §5.14, M5-4b), such as
     * {@code CodePathsService::handlerMethods}, which {@code route-time-breakdown} splits the handler's work by, and a
     * cheap fingerprint of the route trees, such as {@code CodePathsService::routeTreesFingerprint}, since trees settle
     * without a journal event. While the Code Paths panel is disabled, nothing is split.
     */
    public synchronized void setCodePaths(
            java.util.function.Function<String, io.github.jdubois.bootui.engine.codepaths.HandlerMethods> handlers,
            LongSupplier fingerprint) {
        setCodePaths(handlers, fingerprint, null);
    }

    /**
     * Installs Code Paths as {@link #setCodePaths(java.util.function.Function, LongSupplier)} does, with how a
     * code-paths stamp's method id is named, such as {@code CodePathsService::methodKey}, which {@code repeated-selects}
     * names the method that issued a statement with (M5-4c). While the Code Paths panel is disabled, nothing is named.
     */
    public synchronized void setCodePaths(
            java.util.function.Function<String, io.github.jdubois.bootui.engine.codepaths.HandlerMethods> handlers,
            LongSupplier fingerprint,
            java.util.function.IntFunction<String> methodKeys) {
        setCodePaths(handlers, fingerprint, methodKeys, null);
    }

    /**
     * Installs Code Paths as {@link #setCodePaths(java.util.function.Function, LongSupplier,
     * java.util.function.IntFunction)} does, with how the method that issued a route's statements is found from a
     * stamp's method id, such as {@code CodePathsService::issuingMethod}, which looks past an application repository
     * method to the method that called it (M5-4c). While the Code Paths panel is disabled, nothing is named.
     */
    public synchronized void setCodePaths(
            java.util.function.Function<String, io.github.jdubois.bootui.engine.codepaths.HandlerMethods> handlers,
            LongSupplier fingerprint,
            java.util.function.IntFunction<String> methodKeys,
            java.util.function.BiFunction<String, Integer, io.github.jdubois.bootui.engine.codepaths.IssuingMethod>
                    issuingMethods) {
        this.codePathsFingerprint = handlers == null || fingerprint == null
                ? null
                : () -> codePathsVisible() ? fingerprint.getAsLong() * 31 + 1 : 0L;
        this.codePathsBoundary = null;
        for (Observation observation : observations) {
            if (observation instanceof RouteTimeBreakdown breakdown) {
                breakdown.setCodePaths(
                        handlers == null ? null : route -> codePathsVisible() ? handlers.apply(route) : null);
            }
            if (observation instanceof RepeatedSelects repeated) {
                repeated.setMethodKeys(
                        methodKeys == null ? null : id -> codePathsVisible() ? methodKeys.apply(id) : null);
                repeated.setIssuingMethods(
                        issuingMethods == null
                                ? null
                                : (route, id) -> codePathsVisible() ? issuingMethods.apply(route, id) : null);
            }
        }
        this.cached = null;
    }

    private boolean codePathsVisible() {
        AgentEvidence.Read read = codePathsRead;
        if (read != null) {
            // The projection's one read (M5-11).
            return read.shown();
        }
        try {
            return panelEnabled.test(BootUiPanels.CODE_PATHS);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private long codePathsFingerprint() {
        LongSupplier cheap = codePathsFingerprint;
        if (cheap == null) {
            return 0L;
        }
        try {
            return cheap.getAsLong();
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    /**
     * Installs the maximum size of each connection pool, by the data source name its connections carry, which
     * {@code transaction-across-remote-call} uses for its labelled estimate.
     */
    public synchronized void setPoolSizes(Function<String, Integer> poolSizes) {
        this.poolSizes = poolSizes;
        this.cached = null;
    }

    /** Installs secret-free connection-pool configuration and live-counter facts, keyed by datasource name. */
    public synchronized void setPoolFacts(Function<String, PoolFacts> poolFacts) {
        this.poolFacts = poolFacts;
        this.cached = null;
    }

    /** Installs a live supplier of unclosed JDBC connection checkouts for the running JVM. */
    public synchronized void setOpenConnections(
            Supplier<io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot> openConnections) {
        this.openConnections = openConnections;
        this.cached = null;
    }

    private io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot safeOpenConnections() {
        Supplier<io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot> supplier = openConnections;
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static long openConnectionsFingerprint(
            io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot snap) {
        if (snap == null) {
            return 0L;
        }
        long base = snap.collectedUnclosed() * 31L + snap.leases().size();
        if (snap.leases().isEmpty()) {
            return base;
        }
        // Advance every 50 ms while unclosed leases remain active so hold durations refresh promptly.
        return base * 1_000_003L + (snap.snapshotNanos() / 50_000_000L);
    }

    /**
     * Installs why a panel is off in this application, by its id, {@code null} when the user simply disabled it or it
     * is on. An observation whose evidence belongs to an unavailable panel is then reported as such, naming what would
     * make it available — Quarkus security events, say — rather than as a panel someone switched off. The panel's
     * evidence stays out of the projection either way, so an application firing an event a panel cannot serve never
     * sees it leak into a report.
     *
     * <p>A stack whose panel predicate already means "the user enabled it", as the Spring adapter's does, installs
     * nothing and every panel that is off reads as disabled.</p>
     */
    public synchronized void setPanelUnavailable(Function<String, String> panelUnavailable) {
        this.panelUnavailable = panelUnavailable;
        this.cached = null;
    }

    /**
     * Installs whether this application's SQL can be recorded at all ({@link SqlCapture}): without it, an observation
     * that reads the {@code sql} or {@code connection} source reports {@code UNAVAILABLE} with the reason, rather than
     * running over nothing, and one that only optionally reads them names what it cannot count. Without a supplier,
     * statements are assumed recordable.
     */
    public synchronized void setSqlCapture(Supplier<SqlCapture> sqlCapture) {
        this.sqlCapture = sqlCapture;
        this.cached = null;
    }

    /**
     * Installs whether this application's application events can be recorded at all ({@link AppEventCapture}):
     * without it, an observation that reads the {@code app-event} source reports {@code UNAVAILABLE} with the reason,
     * rather than running over nothing, one that only optionally reads it names what it cannot count, and the report
     * names the reason among its limitations. Without a supplier, application events are assumed recordable.
     */
    public synchronized void setAppEventCapture(Supplier<AppEventCapture> appEventCapture) {
        this.appEventCapture = appEventCapture;
        this.cached = null;
    }

    /**
     * Installs whether this application's request and method authorization decisions can be recorded at all
     * ({@link AuthorizationCapture}): without an active security integration, {@code anonymous-data-reach} and
     * {@code anonymous-success-on-restricted-route} report {@code UNAVAILABLE} with the reason rather than running over
     * nothing. Without a supplier, authorization decisions are assumed recordable.
     */
    public synchronized void setAuthorizationCapture(Supplier<AuthorizationCapture> authorizationCapture) {
        this.authorizationCapture = authorizationCapture;
        this.cached = null;
    }

    /**
     * Installs the live cache-absence proof, separately from retained evidence, journal selection and panel visibility.
     * Missing or discontinuous capture never establishes a proxy bypass.
     */
    public synchronized void setCacheCapture(Supplier<CacheCapture> cacheCapture) {
        this.cacheCapture = cacheCapture;
        this.cached = null;
    }

    /** Installs passive, already-created native coverage; a gap never hides retained log evidence. */
    public synchronized void setLogCoverage(Supplier<LogCoverage> logCoverage) {
        this.logCoverage = logCoverage;
        this.cached = null;
    }

    /**
     * Installs how many sensitive values the log capture looks for, which {@code secret-in-log} names when there is
     * none or some are left out. Without a supplier or an answer, no value is taken to be looked for.
     */
    public synchronized void setLogSecretValues(Supplier<LogSecretMatcher.Values> logSecretValues) {
        this.logSecretValues = logSecretValues;
        this.cached = null;
    }

    /** The Configuration panel owns the property names that {@code secret-in-log} shows. */
    private SecretCapture secretCapture(PanelVisibility visibility) {
        LogSecretMatcher.Values values;
        try {
            values = logSecretValues == null ? null : logSecretValues.get();
        } catch (RuntimeException ex) {
            values = null;
        }
        return new SecretCapture(values, visibility.enabled().getOrDefault(BootUiPanels.CONFIG, Boolean.FALSE));
    }

    /**
     * Installs what this application can run that the journal does not record ({@link UnrecordedWork}), which the
     * report names first among its limitations ({@code docs/PLAN-v2.md} M4-22).
     */
    public synchronized void setUnrecordedWork(List<String> unrecordedWork) {
        this.unrecordedWork = unrecordedWork == null ? List.of() : List.copyOf(unrecordedWork);
        this.cached = null;
    }

    /**
     * Installs the live exposure policy that insight sentences and evidence quote recorded log text and request paths
     * under ({@code PLAN-v2} §8). Without one they are quoted as {@link JournalTextExposure#masked()}. The cached
     * projection is keyed by the rule the policy prescribes, so a live change applies to the next read.
     */
    public synchronized void setExposure(ExposurePolicy exposure) {
        this.exposure = exposure;
        this.cached = null;
    }

    /**
     * The stable id of a finding: its kind and a hash of its key, such as {@code repeated-selects:3fa9c0e1b2}, the same
     * across refreshes and restarts, and safe in a URL path whatever its route holds.
     */
    public static String idOf(String kind, String key) {
        return kind + ":" + InsightText.stableHash(key);
    }

    /**
     * Projects the hot {@code journal} with the exact same source-panel visibility and unit-aware loss-horizon
     * filtering as {@link #report()}, for passive pool-sizing evaluation in {@code engine.datasource}.
     */
    public static InsightsSnapshot projectHotForPoolSizing(
            RuntimeJournal journal,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled,
            InsightsStack stack,
            Function<String, PoolFacts> poolFacts,
            io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot openConnections) {
        RuntimeInsightsService projector = new RuntimeInsightsService(journal, routes, panelEnabled, stack, null);
        PanelVisibility visibility = projector.panelVisibility();
        JournalEvidenceSnapshot evidence = JournalEvidenceSnapshot.hotForPolling(journal, true);
        VisibleEntries filtered = projector.visibleEntries(
                evidence,
                evidence.entries(),
                visibility,
                evidence.lossHorizonMillis(),
                evidence.lostRequestEndMillis(),
                evidence::lostARequestOn);
        Function<String, Integer> sizes = poolFacts == null
                ? null
                : name -> {
                    PoolFacts f = poolFacts.apply(name);
                    return f == null ? null : f.maximumPoolSize();
                };
        RouteTemplateResolver resolver = null;
        if (routes != null) {
            try {
                resolver = routes.get();
            } catch (RuntimeException ignored) {
                resolver = null;
            }
        }
        return InsightsSnapshot.of(
                        filtered.entries(),
                        evidence.status(),
                        resolver,
                        evidence::records,
                        visibility::visible,
                        stack,
                        null,
                        sizes,
                        evidence::evictedARequestOf)
                .withPoolFacts(poolFacts)
                .withOpenConnections(openConnections);
    }

    /**
     * Installs the application's declared routes and the route labels of every request this run completed, which
     * together list the routes no request reached, and name the routes mapped to a changed method that has not run.
     * Without them, the report lists none. {@code declaredMappings}
     * answers {@code null}, or throws, when the route inventory cannot be read, which the report then says rather than
     * implying that every route was exercised.
     */
    public synchronized void setDeclaredRoutes(
            Supplier<List<MappingDto>> declaredMappings, Supplier<JournalAggregates.RouteLabels> runRoutes) {
        this.declaredMappings = declaredMappings;
        this.runRoutes = runRoutes;
        for (Observation observation : observations) {
            if (observation instanceof ChangedCodeNotExecuted changed) {
                changed.setMappings(declaredMappings);
            }
        }
        this.cached = null;
    }

    /**
     * Installs the application's bean/route structure snapshot so {@code changed-code-not-executed} can suggest
     * declared routes whose controllers depend on a changed service or repository bean, gated on both the Beans and
     * Mappings panels being enabled.
     */
    public synchronized void setStructure(Supplier<io.github.jdubois.bootui.engine.model.StructureSnapshot> structure) {
        Supplier<io.github.jdubois.bootui.engine.model.StructureSnapshot> gated =
                structure == null ? null : () -> structureVisible() ? structure.get() : null;
        for (Observation observation : observations) {
            if (observation instanceof ChangedCodeNotExecuted changed) {
                changed.setStructure(gated);
            }
        }
        this.cached = null;
    }

    private boolean structureVisible() {
        try {
            return panelEnabled.test(BootUiPanels.BEANS) && panelEnabled.test(BootUiPanels.MAPPINGS);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** The observations of 2.0, in report order. */
    public static List<Observation> defaultObservations() {
        return defaultObservations(AiUsageByRoute.DEFAULT_TOKEN_THRESHOLD);
    }

    /** The observations of 2.0, in report order, with {@code ai-usage-by-route}'s token threshold. */
    public static List<Observation> defaultObservations(long aiTokenThreshold) {
        return List.of(
                new RouteTimeBreakdown(),
                new RouteLatencyOutliers(),
                new ExceptionHotspots(),
                new ErrorsBehind2xx(),
                new RepeatedSelects(),
                new ConnectionsPerRequest(),
                new PoolDemand(),
                new SafeMethodDml(),
                new ProxyBypass(),
                new AnonymousDataReach(),
                new AnonymousSuccessOnRestrictedRoute(),
                new SplitTransactionWrites(),
                new UnbatchedWriteLoop(),
                new TransactionalListenerSkipped(),
                new AfterCommitWrites(),
                new OrmAutoFlush(),
                new LargePersistenceContext(),
                new SlowFlush(),
                new ConnectionReacquisition(),
                new ReadOnlyCandidateTransaction(),
                new PagedWithoutOrder(),
                new LargeResultSet(),
                new TransactionAcrossRemoteCall(),
                new LazySqlAfterHandler(),
                new EventLoopBlocking(),
                new GcInflatedLatency(),
                new HeapGrowthAfterGc(),
                new AiUsageByRoute(aiTokenThreshold),
                new FrameworkWarningsByRoute(),
                new SecretInLog(),
                new WorkAfterResponse(),
                new ChangedCodeNotExecuted());
    }

    /** The current report, projected from the retained events. */
    public synchronized RuntimeInsightsReportDto report() {
        return current().report();
    }

    /** Projects an already-loaded bounded hot or durable evidence snapshot without consulting a store. */
    public synchronized RuntimeInsightsReportDto reportFrom(JournalEvidenceSnapshot evidence) {
        return projectionFrom(evidence).report();
    }

    /** The report and the existing loss limitation, if the projection excluded affected work. */
    public synchronized EvidenceReport evidenceReportFrom(JournalEvidenceSnapshot evidence) {
        Cached projected = projectionFrom(evidence);
        return new EvidenceReport(projected.report(), projected.excludedWorkLimitation());
    }

    public record EvidenceReport(RuntimeInsightsReportDto report, String excludedWorkLimitation) {}

    /** Projects one observation from an already-loaded bounded hot or durable evidence snapshot. */
    public synchronized RuntimeObservationDetailDto insightFrom(JournalEvidenceSnapshot evidence, String id) {
        return insight(projectionFrom(evidence), id);
    }

    private Cached projectionFrom(JournalEvidenceSnapshot evidence) {
        if (evidence == null) {
            throw new NullPointerException("evidence must not be null");
        }
        codePathsRead = resolve(codePathsReads);
        codeInventoryRead = resolve(codeInventoryReads);
        try {
            if (!evidence.status().enabled()) {
                return disabled();
            }
            PanelVisibility visibility = panelVisibility();
            SqlCapture capture = sqlCapture();
            SqlCaptureScopes.Snapshot sqlScope =
                    new SqlCaptureScopes.Snapshot(Set.of(), Set.of(), !evidence.sqlExecutionQualified());
            AppEventCapture appEvents = appEventCapture();
            AuthorizationCapture authCapture = authorizationCapture();
            JournalTextExposure text = JournalTextExposure.of(exposure);
            return project(
                    evidence,
                    evidence.status().lastSequence(),
                    evidence.status().evictedByCount() + evidence.status().evictedByBytes(),
                    visibility,
                    capture,
                    sqlScope,
                    logGaps(evidence.entries(), visibility),
                    appEvents,
                    authCapture,
                    CacheCapture.read(cacheCapture),
                    text,
                    null);
        } finally {
            codePathsRead = null;
            codeInventoryRead = null;
        }
    }

    private static final String UNKNOWN_OBSERVATION_PREFIX = "No observation ";
    private static final String UNKNOWN_OBSERVATION_SUFFIX =
            " in this run's retained events: it may have been evicted or cleared.";

    /**
     * Whether {@code detail} answers an observation id this run does not have, as opposed to Runtime Insights being
     * unavailable.
     */
    public static boolean unknownObservation(RuntimeObservationDetailDto detail) {
        String reason = detail.unavailableReason();
        return !detail.available()
                && detail.observation() == null
                && reason != null
                && reason.startsWith(UNKNOWN_OBSERVATION_PREFIX)
                && reason.endsWith(UNKNOWN_OBSERVATION_SUFFIX);
    }

    /** One observation by its stable id, with its evidence. */
    public synchronized RuntimeObservationDetailDto insight(String id) {
        return insight(current(), id);
    }

    private static RuntimeObservationDetailDto insight(Cached current, String id) {
        if (!current.report().available()) {
            return new RuntimeObservationDetailDto(
                    false, current.report().unavailableReason(), null, List.of(), List.of(), 0);
        }
        Detail detail = current.details().get(id);
        if (detail == null) {
            return new RuntimeObservationDetailDto(
                    false, UNKNOWN_OBSERVATION_PREFIX + id + UNKNOWN_OBSERVATION_SUFFIX, null, List.of(), List.of(), 0);
        }
        List<List<String>> rows = detail.finding().rows();
        return new RuntimeObservationDetailDto(
                true,
                null,
                detail.observation(),
                detail.finding().columns(),
                rows.subList(0, Math.min(rows.size(), MAX_EVIDENCE_ROWS)).stream()
                        .map(RuntimeObservationRowDto::new)
                        .toList(),
                Math.max(0, rows.size() - MAX_EVIDENCE_ROWS));
    }

    /**
     * {@link #currentUnderReads()} under one read of the panels owning the agent's evidence (M5-11), resolved here and
     * passed to every Code Paths and Code Inventory read of the projection, its cache key included, so a panel toggled
     * while it runs cannot hide one part and serve another.
     */
    private Cached current() {
        codePathsRead = resolve(codePathsReads);
        codeInventoryRead = resolve(codeInventoryReads);
        try {
            return currentUnderReads();
        } finally {
            codePathsRead = null;
            codeInventoryRead = null;
        }
    }

    private static AgentEvidence.Read resolve(Supplier<AgentEvidence.Read> reads) {
        if (reads == null) {
            return null;
        }
        try {
            return reads.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Installs Code Paths ({@code docs/PLAN-v2.md} §5.14) as {@link #setCodePaths(java.util.function.Function,
     * LongSupplier, java.util.function.IntFunction, java.util.function.BiFunction)} does, from the service itself, so
     * every read of one projection is given the same {@linkplain CodePathsService#read() read} of its panels (M5-11).
     */
    public synchronized void setCodePathsService(Supplier<CodePathsService> codePaths) {
        if (codePaths == null) {
            this.codePathsReads = null;
            setCodePaths(null, null, null, null);
            return;
        }
        this.codePathsReads = () -> {
            CodePathsService service = codePaths.get();
            return service == null ? null : service.read();
        };
        setCodePaths(
                route -> {
                    CodePathsService service = codePaths.get();
                    return service == null ? null : service.handlerMethods(codePathsRead(service), route);
                },
                () -> {
                    CodePathsService service = codePaths.get();
                    return service == null ? 0L : service.routeTreesFingerprint(codePathsRead(service));
                },
                id -> {
                    CodePathsService service = codePaths.get();
                    return service == null ? null : service.methodKey(codePathsRead(service), id);
                },
                (route, id) -> {
                    CodePathsService service = codePaths.get();
                    return service == null ? null : service.issuingMethod(codePathsRead(service), route, id);
                });
        this.codePathsBoundary = () -> {
            if (!codePathsVisible()) {
                return 0L;
            }
            CodePathsService service = codePaths.get();
            return service == null ? 0L : service.boundaryFingerprint(codePathsRead(service)) * 31 + 1;
        };
    }

    /**
     * Installs Code Inventory ({@code docs/PLAN-v2.md} §5.15) as {@link #setCodeInventory(Supplier, LongSupplier)}
     * does, from the service itself, so the changes and their fingerprint are read under the same
     * {@linkplain CodeInventoryService#read() read} of its panels (M5-11).
     */
    public synchronized void setCodeInventoryService(Supplier<CodeInventoryService> codeInventory) {
        if (codeInventory == null) {
            this.codeInventoryReads = null;
            setCodeInventory(null, null);
            return;
        }
        this.codeInventoryReads = () -> {
            CodeInventoryService service = codeInventory.get();
            return service == null ? null : service.read();
        };
        setCodeInventory(
                () -> {
                    CodeInventoryService service = codeInventory.get();
                    return service == null ? null : service.changedCode(codeInventoryRead(service));
                },
                () -> {
                    CodeInventoryService service = codeInventory.get();
                    return service == null ? 0L : service.changesFingerprint(codeInventoryRead(service));
                });
    }

    private AgentEvidence.Read codePathsRead(CodePathsService service) {
        AgentEvidence.Read read = codePathsRead;
        return read != null ? read : service.read();
    }

    private AgentEvidence.Read codeInventoryRead(CodeInventoryService service) {
        AgentEvidence.Read read = codeInventoryRead;
        return read != null ? read : service.read();
    }

    private Cached currentUnderReads() {
        if (journal == null || !journal.settings().enabled()) {
            return disabled();
        }
        RuntimeJournal.PollingBoundary boundary = journal.pollingBoundary();
        if (boundary.clears() < 0) {
            return disabled("The runtime journal is clearing its recording.");
        }
        long now = nanoTime.getAsLong();
        JournalStatus status = journal.status();
        long watermark = status.lastSequence();
        long evicted = status.evictedByCount() + status.evictedByBytes();
        // A panel disabled or re-enabled since the last read changes what may be shown, so it invalidates the cache.
        PanelVisibility visibility = panelVisibility();
        SqlCapture capture = sqlCapture();
        SqlCaptureScopes.Snapshot sqlScope = journal.sqlCaptureScope();
        boolean readLogs = journal.records(JournalSource.LOG) && visibility.visible(JournalSource.LOG);
        CacheCapture caches = CacheCapture.read(cacheCapture);
        AppEventCapture appEvents = appEventCapture();
        AuthorizationCapture authCapture = authorizationCapture();
        // So is a live change of the exposure policy, which changes what recorded text may be quoted (§8).
        JournalTextExposure text = JournalTextExposure.of(exposure);
        io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot liveOpen = safeOpenConnections();
        // And so is what Code Inventory reports, which the agent's hit flags change without any journal event.
        // And so are the Code Paths route trees, which settle a little after their requests' journal events, plus any
        // in-flight borrowed JDBC connections not yet published to the journal.
        long codeInventory = codeInventoryFingerprint();
        long codePaths = codePathsFingerprint();
        long pathsBoundary = codePathsBoundary != null ? codePathsBoundary.getAsLong() : codePaths;
        long inventory = (codeInventory * 1_000_003L + codePaths) * 1_000_003L + openConnectionsFingerprint(liveOpen);
        boolean pathsVisible = (codePathsFingerprint != null || codePathsRead != null) && codePathsVisible();
        boolean inventoryVisible =
                (codeInventoryFingerprint != null || codeInventoryRead != null) && codeInventoryVisible();
        boolean structVisible = structureVisible();
        boolean openOverflow = liveOpen != null && liveOpen.overflowed();
        long collectedUnclosed = liveOpen == null ? 0 : liveOpen.collectedUnclosed();
        String propagationReason = propagationReason();
        SecretCapture secretCapture = secretCapture(visibility);
        if (cached != null
                && boundary.equals(cachedBoundary)
                && cached.visibility().equals(visibility)
                && cached.sqlCapture().equals(capture)
                && cached.sqlScope().equals(sqlScope)
                && cached.appEventCapture().equals(appEvents)
                && cached.authorizationCapture().equals(authCapture)
                && cached.cacheCapture().equals(caches)
                && cached.unsampledRequests() == status.unsampledRequests()
                && (cached.report().window() != null
                        && cached.report().window().captureInterrupted() == captureInterrupted())
                && cached.dropped().equals(status.dropped())
                && text.equals(cached.exposure())
                && Objects.equals(cachedPathsRead, codePathsRead)
                && Objects.equals(cachedInventoryRead, codeInventoryRead)
                && cachedCodeInventory == codeInventory
                && cachedCodePathsBoundary == pathsBoundary
                && cachedCodePathsVisible == pathsVisible
                && cachedCodeInventoryVisible == inventoryVisible
                && cachedStructureVisible == structVisible
                && cachedOpenOverflow == openOverflow
                && cachedCollectedUnclosed == collectedUnclosed
                && Objects.equals(cachedPropagationReason, propagationReason)
                && secretCapture.equals(cachedSecretCapture)) {
            long advanced = watermark - cached.watermark();
            boolean exact = advanced == 0 && cached.evicted() == evicted && cached.inventory() == inventory;
            boolean coalesced = advanced >= CHURN_MIN_EVENTS && now - cachedAt < CHURN_WINDOW_NANOS;
            if ((exact || coalesced)
                    && sameLogCoverage(readLogs)
                    && boundary.equals(journal.pollingBoundary())
                    && text.equals(JournalTextExposure.of(exposure))) {
                return cached;
            }
        }
        JournalEvidenceSnapshot evidence = JournalEvidenceSnapshot.hotForPolling(journal, false);
        List<JournalEntry> retained = evidence.entries();
        Set<Long> starts = readLogs ? logStarts(retained, visibility) : Set.of();
        LogRead logRead = starts.isEmpty() ? null : readLogCoverage();
        Map<Long, Optional<String>> logGaps = logGaps(starts, logRead);
        if (!sqlScope.equals(journal.sqlCaptureScope())) {
            sqlScope = new SqlCaptureScopes.Snapshot(Set.of(), Set.of(), true);
        }
        LogCoverage.PassiveWindow logWindow = logRead == null ? null : logRead.window();
        if (logRead != null) {
            LogRead afterRead = readLogCoverage();
            Map<Long, Optional<String>> after =
                    logWindow != null && logWindow.equals(afterRead.window()) ? logGaps : logGaps(starts, afterRead);
            if (!logGaps.equals(after)) {
                Map<Long, Optional<String>> stable = new LinkedHashMap<>();
                logGaps.forEach((start, gap) -> stable.put(
                        start,
                        gap.equals(after.get(start))
                                ? gap
                                : Optional.of("Log capture coverage changed while retained events were read.")));
                logGaps = Map.copyOf(stable);
                logWindow = null;
            }
        }
        // Entries can be newer than status; their absence proof must remain stable while they are copied.
        CacheCapture afterEntries = CacheCapture.read(cacheCapture);
        CacheCapture stableCaches =
                caches.equals(afterEntries) ? caches : caches.withReason(CacheCapture.CHANGED_DURING_READ);
        JournalStatus projectedStatus = evidence.status();
        Cached projected = project(
                        evidence,
                        projectedStatus.lastSequence(),
                        projectedStatus.evictedByCount() + projectedStatus.evictedByBytes(),
                        visibility,
                        capture,
                        sqlScope,
                        logGaps,
                        appEvents,
                        authCapture,
                        stableCaches,
                        text,
                        liveOpen)
                .withInventory(inventory);
        RuntimeJournal.PollingBoundary afterBoundary = journal.pollingBoundary();
        if (!boundary.sameRecording(afterBoundary)
                || !text.equals(JournalTextExposure.of(exposure))
                || !Objects.equals(propagationReason, propagationReason())) {
            cached = null;
            return disabled("Runtime Insights evidence changed during this read. Refresh to try again.");
        }
        if (!boundary.equals(afterBoundary)) {
            cached = null;
            return projected;
        }
        cached = projected;
        cachedAt = now;
        cachedBoundary = boundary;
        cachedLogWindow = logWindow;
        cachedPathsRead = codePathsRead;
        cachedInventoryRead = codeInventoryRead;
        cachedCodeInventory = codeInventory;
        cachedCodePathsBoundary = pathsBoundary;
        cachedCodePathsVisible = pathsVisible;
        cachedCodeInventoryVisible = inventoryVisible;
        cachedStructureVisible = structVisible;
        cachedOpenOverflow = openOverflow;
        cachedCollectedUnclosed = collectedUnclosed;
        cachedPropagationReason = propagationReason;
        cachedSecretCapture = secretCapture;
        return cached;
    }

    private String propagationReason() {
        for (Observation observation : observations) {
            if (observation instanceof WorkAfterResponse work) {
                return work.propagationReason();
            }
        }
        return null;
    }

    private static Cached disabled() {
        return disabled(DISABLED);
    }

    private static Cached disabled(String reason) {
        return new Cached(
                -1,
                -1,
                0,
                new PanelVisibility(Map.of(), Map.of()),
                SqlCapture.capturing(),
                new SqlCaptureScopes.Snapshot(Set.of(), Set.of(), true),
                Map.of(),
                AppEventCapture.capturing(),
                AuthorizationCapture.capturing(),
                CacheCapture.capturing(),
                null,
                new RuntimeInsightsReportDto(
                        false, reason, null, List.of(), List.of(), List.of(), List.of(), List.of(), 0),
                null,
                Map.of(),
                0,
                Map.of(),
                0,
                0);
    }

    private boolean captureInterrupted() {
        return journal != null
                && (journal.paused()
                        || java.util.Arrays.stream(JournalSource.values())
                                .anyMatch(source -> journal.lostMillis(source) != null));
    }

    private boolean captureInterrupted(JournalEvidenceSnapshot evidence) {
        return (journal != null && journal.paused())
                || evidence.partial()
                || java.util.Arrays.stream(JournalSource.values())
                        .anyMatch(source -> evidence.lostMillis(source) != null);
    }

    private boolean codeInventoryVisible() {
        AgentEvidence.Read read = codeInventoryRead;
        if (read != null) {
            return read.shown();
        }
        try {
            return panelEnabled.test(CODE_INVENTORY_PANEL);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private long codeInventoryFingerprint() {
        LongSupplier cheap = codeInventoryFingerprint;
        if (cheap != null) {
            try {
                return cheap.getAsLong();
            } catch (RuntimeException ex) {
                return 0L;
            }
        }
        for (Observation observation : observations) {
            if (observation instanceof ChangedCodeNotExecuted changed) {
                CodeInventoryService.ChangedCode code = changed.current();
                if (code == null) {
                    return 0L;
                }
                return code.unavailableReason() != null
                        ? code.unavailableReason().hashCode()
                        : code.fingerprint() * 31 + (code.previousRun() ? 1 : 0);
            }
        }
        return 0L;
    }

    private SqlCapture sqlCapture() {
        Supplier<SqlCapture> supplier = sqlCapture;
        if (supplier == null) {
            return SqlCapture.capturing();
        }
        try {
            SqlCapture capture = supplier.get();
            return capture == null
                    ? SqlCapture.notRecorded("Whether this application's SQL is recorded is unavailable.")
                    : capture;
        } catch (RuntimeException ex) {
            return SqlCapture.notRecorded("Whether this application's SQL is recorded could not be read ("
                    + ex.getClass().getSimpleName() + "), so no statement is counted.");
        }
    }

    private AppEventCapture appEventCapture() {
        return AppEventCapture.read(appEventCapture);
    }

    private AuthorizationCapture authorizationCapture() {
        return AuthorizationCapture.read(authorizationCapture);
    }

    private boolean sameLogCoverage(boolean readLogs) {
        if (!readLogs || cached.logGaps().isEmpty()) {
            return cached.logGaps().isEmpty();
        }
        LogRead read = readLogCoverage();
        if (cachedLogWindow != null) {
            return cachedLogWindow.equals(read.window());
        }
        return cached.logGaps().equals(logGaps(cached.logGaps().keySet(), read));
    }

    private Map<Long, Optional<String>> logGaps(List<JournalEntry> retained, PanelVisibility visibility) {
        Set<Long> starts = logStarts(retained, visibility);
        return starts.isEmpty() ? Map.of() : logGaps(starts, readLogCoverage());
    }

    private static Set<Long> logStarts(List<JournalEntry> retained, PanelVisibility visibility) {
        Set<Long> starts = new LinkedHashSet<>();
        for (JournalEntry entry : retained) {
            RuntimeEvent event = entry.event();
            if (visibility.visible(event)
                    && (anchorsAUnitOfWork(event)
                            || (event.requestId() == null
                                    && event.executionId() == null
                                    && event.payload() instanceof LogPayload log
                                    && InsightsSnapshot.isError(log.level())))) {
                starts.add(event.epochMillis());
            }
        }
        return starts;
    }

    private LogRead readLogCoverage() {
        try {
            LogCoverage coverage = logCoverage == null ? null : logCoverage.get();
            LogCoverage nativeCoverage = coverage == null ? LogCoverage.UNREADABLE : coverage;
            return new LogRead(nativeCoverage, nativeCoverage.passiveWindow());
        } catch (RuntimeException | LinkageError ex) {
            String unavailable =
                    "Log capture coverage could not be read (" + ex.getClass().getSimpleName() + ").";
            return new LogRead(null, new LogCoverage.PassiveWindow(Long.MIN_VALUE, null, unavailable));
        }
    }

    private static Map<Long, Optional<String>> logGaps(Set<Long> starts, LogRead read) {
        if (starts.isEmpty()) {
            return Map.of();
        }
        long now = System.currentTimeMillis();
        Map<Long, Optional<String>> gaps = new LinkedHashMap<>();
        for (long start : starts) {
            String gap;
            if (read.window() != null) {
                gap = read.window().gap(start);
            } else {
                try {
                    gap = read.coverage().passiveGap(start, now);
                } catch (RuntimeException | LinkageError ex) {
                    gap = "Log capture coverage could not be read ("
                            + ex.getClass().getSimpleName() + ").";
                }
            }
            gaps.put(start, Optional.ofNullable(gap));
        }
        return Map.copyOf(gaps);
    }

    private record LogRead(LogCoverage coverage, LogCoverage.PassiveWindow window) {}

    /**
     * Reads every owning panel's state once, so one projection derives its cache key, the events it keeps, and the
     * reason it gives for a source it left out from the same answer. A panel toggled while a projection runs would
     * otherwise let it drop a source's events and then evaluate as though the source were visible, which reads as the
     * source having nothing to report.
     */
    private PanelVisibility panelVisibility() {
        Map<String, Boolean> enabled = new LinkedHashMap<>();
        Map<String, String> unavailable = new LinkedHashMap<>();
        Function<String, String> reasons = panelUnavailable;
        List<String> panels = new ArrayList<>(JournalSourcePanels.owningPanels());
        panels.add(BootUiPanels.CONFIG);
        for (String panel : panels) {
            boolean on;
            try {
                on = panelEnabled.test(panel);
            } catch (RuntimeException ex) {
                on = false;
            }
            enabled.put(panel, on);
            if (!on && reasons != null) {
                String reason;
                try {
                    reason = reasons.apply(panel);
                } catch (RuntimeException ex) {
                    reason = null;
                }
                if (reason != null && !reason.isBlank()) {
                    unavailable.put(panel, reason.trim());
                }
            }
        }
        return new PanelVisibility(Map.copyOf(enabled), Map.copyOf(unavailable));
    }

    /**
     * {@code entries} without the evidence of a disabled panel ({@code docs/PLAN-v2.md} §8, source-panel policy), so a
     * disabled panel's events are neither counted nor read by an observation.
     *
     * <p>A unit of work is left out whole when the panel owning the event that opens it is disabled: a request, a
     * scheduled run, a consumed message, and a WebSocket handler name their route, destination, and outcome, which is
     * the disabled panel's evidence, and keeping the opening event to carry its children would publish exactly that.
     * Every observation reading the source also reports {@code NOT_APPLICABLE}, naming the panel.
     */
    private VisibleEntries visibleEntries(
            JournalEvidenceSnapshot evidence,
            List<JournalEntry> entries,
            PanelVisibility visibility,
            Long lossHorizon,
            Long lostRequestEnd,
            Predicate<String> lostARequestOn) {
        Set<String> hidden = new HashSet<>();
        Set<String> incomplete = new HashSet<>();
        Map<ProjectedRequest.Kind, Integer> incompleteByKind = new EnumMap<>(ProjectedRequest.Kind.class);
        int aiCallsLeftOut = 0;
        int errorLogsLeftOut = 0;
        // Each thread's requests, by start, so an error logged after a request's id was gone finds the request it ran
        // on last, as framework-warnings-by-route does.
        Map<String, TreeMap<Long, RuntimeEvent>> requestsByThread = new HashMap<>();
        Map<ProjectedRequest.Kind, Set<String>> hiddenPanels = new EnumMap<>(ProjectedRequest.Kind.class);
        Set<String> anchoredUnits = new HashSet<>();
        AiCallOwners aiCallOwners = new AiCallOwners(evidence::evictedARequestOf);
        for (JournalEntry entry : entries) {
            RuntimeEvent event = entry.event();
            aiCallOwners.learn(event);
            if (anchorsAUnitOfWork(event)) {
                String anchored = unitOf(event);
                if (anchored != null) {
                    anchoredUnits.add(anchored);
                }
            }
            if (event.source() == JournalSource.HTTP
                    && event.requestId() != null
                    && event.thread() != null
                    && !event.thread().isBlank()) {
                requestsByThread
                        .computeIfAbsent(event.thread(), thread -> new TreeMap<>())
                        .put(event.epochMillis(), event);
            }
            if (anchorsAUnitOfWork(event) && visibility.visible(event) && beforeLoss(event, lossHorizon)) {
                // It started before an event the journal lost, which may have been its own: judging it would read a
                // missing transaction, cache access, or decision as one that never happened.
                if (incomplete.add(unitOf(event))) {
                    incompleteByKind.merge(kindOf(event), 1, Integer::sum);
                }
            }
            if (anchorsAUnitOfWork(event) && !visibility.visible(event)) {
                hidden.add(unitOf(event));
                ProjectedRequest.Kind kind = kindOf(event);
                hiddenPanels
                        .computeIfAbsent(kind, ignored -> new LinkedHashSet<>())
                        .add(JournalSourcePanels.panelOf(event));
            }
        }
        List<JournalEntry> visible = new ArrayList<>(entries.size());
        for (JournalEntry entry : entries) {
            RuntimeEvent event = entry.event();
            if (!visibility.visible(event)) {
                continue;
            }
            String unit = unitOf(event);
            if (unit != null && (hidden.contains(unit) || incomplete.contains(unit))) {
                continue;
            }
            if (event.source() == JournalSource.CONNECTION
                    && (beforeLoss(event, lossHorizon)
                            || (unit != null
                                    && lossHorizon != null
                                    && lossHorizon > 0
                                    && !anchoredUnits.contains(unit)))) {
                continue;
            }
            if (unit == null
                    && isErrorLog(event)
                    && ownedByLostWork(
                            event, lossHorizon, lostRequestEnd, lostARequestOn, requestsByThread, incomplete)) {
                // A container logs a request's failure once its id is gone; when the request was left out, the error
                // would otherwise read as one that no request owned.
                errorLogsLeftOut++;
                continue;
            }
            if (AiCallOwners.linksByTrace(event)) {
                if (beforeLoss(event, lossHorizon)) {
                    // Its request may be the one whose events were lost, so it is attributed to none.
                    aiCallsLeftOut++;
                    continue;
                }
                String owner = aiCallOwners.ownerOf(event);
                if (owner != null && (hidden.contains("request:" + owner) || incomplete.contains("request:" + owner))) {
                    continue;
                }
            }
            visible.add(entry);
        }
        Map<ProjectedRequest.Kind, List<String>> panelsByKind = new EnumMap<>(ProjectedRequest.Kind.class);
        hiddenPanels.forEach((kind, panels) -> panelsByKind.put(kind, List.copyOf(panels)));
        return new VisibleEntries(
                visible, Map.copyOf(panelsByKind), Map.copyOf(incompleteByKind), aiCallsLeftOut, errorLogsLeftOut);
    }

    private static boolean isErrorLog(RuntimeEvent event) {
        return event.traceId() == null
                && event.payload() instanceof LogPayload log
                && InsightsSnapshot.isError(log.level());
    }

    /**
     * Whether an {@code ERROR} log that carried no request id may belong to work the journal lost events of: written at
     * on a thread that ran a request the journal lost events of, at or before the loss horizon or within {@link
     * FrameworkWarningsByRoute#AFTER_REQUEST_MILLIS} after a request whose HTTP event was lost ended; or on the thread of
     * a request left out, before that thread served another and within that time after it ended.
     */
    private static boolean ownedByLostWork(
            RuntimeEvent log,
            Long lossHorizon,
            Long lostRequestEnd,
            Predicate<String> lostARequestOn,
            Map<String, TreeMap<Long, RuntimeEvent>> requestsByThread,
            Set<String> incomplete) {
        if (lossHorizon == null) {
            return false;
        }
        // Only on a thread that ran a lost request, or one that cannot be told apart: a startup error on main, or a
        // pool
        // thread's error with no request, stays its own however much later the ring lost events.
        boolean lostRequestThread = log.thread() == null || log.thread().isBlank() || lostARequestOn.test(log.thread());
        if (lostRequestThread
                && (beforeLoss(log, lossHorizon)
                        || (lostRequestEnd != null
                                && log.epochMillis()
                                        <= lostRequestEnd + FrameworkWarningsByRoute.AFTER_REQUEST_MILLIS))) {
            return true;
        }
        TreeMap<Long, RuntimeEvent> requests = log.thread() == null ? null : requestsByThread.get(log.thread());
        Map.Entry<Long, RuntimeEvent> last = requests == null ? null : requests.floorEntry(log.epochMillis());
        if (last == null || !incomplete.contains(unitOf(last.getValue()))) {
            return false;
        }
        RuntimeEvent request = last.getValue();
        long end = request.epochMillis() + Math.max(0, request.durationNanos()) / 1_000_000;
        return log.epochMillis() <= end + FrameworkWarningsByRoute.AFTER_REQUEST_MILLIS;
    }

    /** The kind of unit of work an anchoring event opens. */
    private static ProjectedRequest.Kind kindOf(RuntimeEvent event) {
        return event.requestId() != null
                ? ProjectedRequest.Kind.HTTP
                : event.payload() instanceof ScheduledPayload
                        ? ProjectedRequest.Kind.SCHEDULED
                        : ProjectedRequest.Kind.MESSAGE;
    }

    /**
     * The sentence naming the work left out because it started before an event the journal lost, or {@code null} when
     * none was.
     */
    static String leftOutBeforeLoss(int units, int aiCalls) {
        return leftOutBeforeLoss(units, aiCalls, 0);
    }

    /**
     * The sentence naming the work left out because it started before an event the journal lost, with the {@code ERROR}
     * logs without a request id that may have been that work's, or {@code null} when none was.
     */
    static String leftOutBeforeLoss(int units, int aiCalls, int errorLogs) {
        if (units + aiCalls + errorLogs == 0) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (units > 0) {
            parts.add(units == 1 ? "1 request or execution" : units + " requests or executions");
        }
        if (aiCalls > 0) {
            parts.add(aiCalls == 1 ? "1 AI call linked only by a trace" : aiCalls + " AI calls linked only by a trace");
        }
        if (errorLogs > 0) {
            parts.add(
                    errorLogs == 1
                            ? "1 ERROR log without a request id"
                            : errorLogs + " ERROR logs without a request id");
        }
        boolean one = units + aiCalls + errorLogs == 1;
        return String.join(" and ", parts) + " " + LEFT_OUT_BEFORE_LOSS + ", so "
                + (one ? "it is left out: some of its" : "they are left out: some of their")
                + " events may be missing.";
    }

    /** Whether {@code event} started early enough that its unit of work may have lost an event. */
    private static boolean beforeLoss(RuntimeEvent event, Long lossHorizon) {
        return lossHorizon != null && event.epochMillis() <= lossHorizon + LOSS_HORIZON_SLACK_MILLIS;
    }

    private static boolean anchorsAUnitOfWork(RuntimeEvent event) {
        return (event.source() == JournalSource.HTTP && event.requestId() != null)
                || InsightsSnapshot.opensExecution(event);
    }

    /** The request or execution an event belongs to, or {@code null} when it belongs to neither. */
    private static String unitOf(RuntimeEvent event) {
        if (event.requestId() != null) {
            return "request:" + event.requestId();
        }
        return event.executionId() == null ? null : "execution:" + event.executionId();
    }

    private Cached project(
            JournalEvidenceSnapshot evidence,
            long watermark,
            long evicted,
            PanelVisibility visibility,
            SqlCapture capture,
            SqlCaptureScopes.Snapshot sqlScope,
            Map<Long, Optional<String>> logGaps,
            AppEventCapture appEvents,
            AuthorizationCapture authCapture,
            CacheCapture caches,
            JournalTextExposure text,
            io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot preReadOpen) {
        JournalStatus status = evidence.status();
        List<JournalEntry> entries = evidence.entries();
        RouteTemplateResolver resolver;
        try {
            resolver = routes.get();
        } catch (RuntimeException ex) {
            resolver = RouteTemplateResolver.empty();
        }
        VisibleEntries projected = visibleEntries(
                evidence,
                entries,
                visibility,
                evidence.lossHorizonMillis(),
                evidence.lostRequestEndMillis(),
                evidence::lostARequestOn);
        boolean isLiveJournal = journal != null
                && status.runId() != null
                && status.runId().equals(journal.run().id());
        io.github.jdubois.bootui.engine.journal.OpenConnectionLease.Snapshot liveOpen = preReadOpen != null
                ? preReadOpen
                : (isLiveJournal && openConnections != null ? safeOpenConnections() : null);
        InsightsSnapshot snapshot = InsightsSnapshot.of(
                        projected.entries(),
                        status,
                        resolver == null ? RouteTemplateResolver.empty() : resolver,
                        evidence::records,
                        visibility::visible,
                        stack,
                        previousRun(status.runId()),
                        poolSizes,
                        evidence::evictedARequestOf)
                .withPoolFacts(poolFacts)
                .withOpenConnections(liveOpen)
                .withCacheCapture(caches)
                .withSqlCapture(capture, sqlScope)
                .withLogGaps(logGaps)
                .withSecretCapture(secretCapture(visibility))
                .withExposure(text);
        String logGap = snapshot.logGap();
        List<RuntimeInsightCheckDto> checks = new ArrayList<>();
        List<RuntimeObservationDto> rows = new ArrayList<>();
        Map<String, Detail> details = new LinkedHashMap<>();
        List<Evaluated> evaluated = new ArrayList<>();
        int repeatedAt = -1;
        for (Observation observation : observations) {
            List<String> hiddenPanels = projected.hiddenPanels(observation);
            String missing = missingSource(observation, snapshot, visibility, hiddenPanels);
            if (missing == null) {
                missing = observation.notApplicable(snapshot);
            }
            if (missing != null) {
                checks.add(check(observation, "NOT_APPLICABLE", 0, 0, missing));
                continue;
            }
            boolean sqlOnlyEventLoop = EventLoopBlocking.KIND.equals(observation.kind())
                    && (snapshot.stack() == InsightsStack.QUARKUS || !snapshot.available(JournalSource.REST_CLIENT));
            if (!capture.recorded()
                    && (readsSql(observation.reads()) || sqlOnlyEventLoop)
                    && snapshot.requests().stream()
                            .noneMatch(request -> (sqlOnlyEventLoop ? Set.of(JournalSource.SQL) : observation.reads())
                                    .stream()
                                            .filter(source ->
                                                    source == JournalSource.SQL || source == JournalSource.CONNECTION)
                                            .anyMatch(source ->
                                                    !request.children(source).isEmpty()))) {
                checks.add(check(observation, "UNAVAILABLE", 0, 0, capture.reason()));
                continue;
            }
            if (!appEvents.recorded() && observation.reads().contains(JournalSource.APP_EVENT)) {
                checks.add(check(observation, "UNAVAILABLE", 0, 0, appEvents.reason()));
                continue;
            }
            if (!authCapture.recorded()
                    && observation.reads().contains(JournalSource.AUTHORIZATION)
                    && snapshot.requests().stream()
                            .allMatch(request -> request.children(JournalSource.AUTHORIZATION)
                                    .isEmpty())) {
                checks.add(check(observation, "UNAVAILABLE", 0, 0, authCapture.reason()));
                continue;
            }
            String partial = partialReason(observation, snapshot);
            List<String> unseen = unseenSources(observation, snapshot, visibility, hiddenPanels);
            if (capture.reason() != null
                    && (snapshot.records(JournalSource.SQL) || snapshot.records(JournalSource.CONNECTION))
                    && (readsSql(observation.reads()) || readsSql(observation.optionalReads(snapshot)))) {
                unseen.add(
                        capture.recorded()
                                ? capture.reason()
                                : capture.reason() + " Retained SQL and connection evidence is still counted;"
                                        + " missing work is not assessed.");
            }
            if (logGap != null
                    && snapshot.available(JournalSource.LOG)
                    && (observation.reads().contains(JournalSource.LOG)
                            || observation.optionalReads(snapshot).contains(JournalSource.LOG))) {
                unseen.add("Log capture is not proven complete: " + logGap
                        + " Retained log events are still counted; missing logs are not assessed.");
            }
            if (!appEvents.recorded()
                    && snapshot.records(JournalSource.APP_EVENT)
                    && observation.optionalReads(snapshot).contains(JournalSource.APP_EVENT)) {
                unseen.add(appEvents.reason() + " Its application event evidence is not counted.");
            }
            Observation.Evaluation evaluation = observation.evaluate(snapshot);
            if (RepeatedSelects.KIND.equals(observation.kind())) {
                repeatedAt = checks.size();
            }
            // What it could not judge is the check's, while each finding names its own route's share.
            List<String> reasons = new ArrayList<>(unseen);
            if (partial != null) {
                reasons.add(0, partial);
            }
            if (evaluation.uncounted() != null) {
                reasons.add(evaluation.uncounted());
            }
            String leftOut = projected.leftOut(observation, snapshot);
            if (leftOut != null) {
                // What it did not judge, so an empty result is not read as nothing found.
                reasons.add(leftOut);
            }
            if (!evaluation.hasEligibleWork()) {
                reasons.add(0, "No eligible work was recorded for this check.");
            }
            checks.add(check(
                    observation,
                    !evaluation.hasEligibleWork() ? "INSUFFICIENT" : partial == null ? "EVALUATED" : "PARTIAL",
                    evaluation.eligibleRequests(),
                    evaluation.findings().size(),
                    reasons.isEmpty() ? null : String.join(" ", reasons)));
            evaluated.add(new Evaluated(observation, evaluation.findings(), partial, unseen));
        }
        leaveToLazySql(evaluated, checks, repeatedAt);
        for (Evaluated done : evaluated) {
            Observation observation = done.observation();
            String partial = done.partial();
            for (Finding found : done.findings()) {
                Finding finding = assumeValidated ? found : DefaultListing.apply(observation.kind(), found);
                String findingStatus =
                        !finding.sufficient() ? "INSUFFICIENT" : partial == null ? "OBSERVED" : "PARTIAL";
                List<String> limitations = new ArrayList<>(finding.limitations());
                limitations.addAll(touchedBy(snapshot.markers(), finding));
                limitations.addAll(done.unseen());
                if (partial != null) {
                    limitations.add(partial);
                }
                RuntimeObservationDto row = new RuntimeObservationDto(
                        idOf(observation.kind(), finding.key()),
                        observation.kind(),
                        finding.subject(),
                        findingStatus,
                        finding.sentence(),
                        finding.eligible(),
                        finding.affected(),
                        (finding.tier() != null ? finding.tier() : observation.minimumTier()).name(),
                        finding.whatToCheck(),
                        finding.exemplarRequestIds()
                                .subList(
                                        0,
                                        Math.min(
                                                MAX_EXEMPLARS,
                                                finding.exemplarRequestIds().size())),
                        Math.min(MAX_EVIDENCE_ROWS, finding.rows().size()),
                        limitations,
                        finding.listed(),
                        finding.unlisted());
                rows.add(row);
                details.put(row.id(), new Detail(row, finding));
            }
        }
        rows.sort(Comparator.comparing((RuntimeObservationDto row) -> "INSUFFICIENT".equals(row.status()))
                .thenComparing(Comparator.comparingLong(RuntimeObservationDto::affected)
                        .reversed())
                .thenComparing(RuntimeObservationDto::id));
        List<RuntimeInsightCoverageDto> coverage = new ArrayList<>();
        for (JournalSource source : JournalSource.values()) {
            long[] counts = snapshot.coverage().get(source);
            long dropped = snapshot.dropped(source);
            if (counts == null && (dropped <= 0 || !visibility.visible(source))) {
                continue;
            }
            long[] c = counts == null ? new long[4] : counts;
            coverage.add(new RuntimeInsightCoverageDto(
                    source.propertyName(), c[0] + c[1] + c[2] + c[3], c[0], c[1], c[3], c[2], dropped));
        }
        // What the journal cannot see at all comes first, before what this run's events miss (D39, M4-22).
        List<String> limitations = new ArrayList<>(upFront(capture));
        if (evidence.durableCaptureLoss() > 0) {
            limitations.add("The durable capture lost " + evidence.durableCaptureLoss()
                    + (evidence.durableCaptureLoss() == 1 ? " entry" : " entries")
                    + ", so this report is incomplete and absence must not be read as no event.");
        }
        if (evidence.partial()) {
            if (evidence.omittedEvents() > 0) {
                limitations.add("The bounded journal evidence read omitted " + evidence.omittedEvents()
                        + (evidence.omittedEvents() == 1
                                ? " entry, so this report may be incomplete."
                                : " entries, so this report may be incomplete."));
            }
        }
        String markers = markersDuring(snapshot.markers());
        if (markers != null) {
            limitations.add(markers);
        }
        if (evicted > 0) {
            limitations.add("The journal evicted " + evicted + " older events, so requests before "
                    + "the oldest retained event are not projected.");
        }
        if (status.unsampledRequests() > 0) {
            long totalConsidered = status.sampledRequests() + status.unsampledRequests();
            String threshold = status.samplingThresholdPerSecond() > 0
                    ? " above " + status.samplingThresholdPerSecond() + " requests/s"
                    : "";
            limitations.add("Adaptive sampling kept " + status.sampledRequests() + " of " + totalConsidered
                    + " routine requests" + threshold
                    + "; route counts, latency percentiles, errors, and slow requests cover all traffic.");
        }
        String leftOut =
                leftOutBeforeLoss(projected.incomplete(), projected.aiCallsLeftOut(), projected.errorLogsLeftOut());
        if (leftOut != null) {
            limitations.add(leftOut);
        }
        String nonHttp = nonHttpExecutions(snapshot);
        if (nonHttp != null) {
            limitations.add(nonHttp);
        }
        if (!appEvents.recorded() && snapshot.records(JournalSource.APP_EVENT)) {
            limitations.add(appEvents.reason());
        }
        List<String> notExercised = notExercised(snapshot, visibility, limitations);
        RuntimeInsightsReportDto report = new RuntimeInsightsReportDto(
                true,
                null,
                new RuntimeInsightsWindowDto(
                        status.runId(),
                        status.oldestRetainedEpochMillis(),
                        entries.isEmpty() ? null : newest(entries),
                        status.retainedEvents(),
                        snapshot.allHttpRequests().size(),
                        evicted,
                        status.droppedTotal(),
                        status.clears(),
                        captureInterrupted(evidence),
                        status.unsampledRequests()),
                coverage,
                checks,
                rows,
                limitations,
                notExercised.subList(0, Math.min(notExercised.size(), RuntimeInsightsReportDto.MAX_NOT_EXERCISED)),
                Math.max(0, notExercised.size() - RuntimeInsightsReportDto.MAX_NOT_EXERCISED),
                exercisedOwnerCounts(snapshot, visibility));
        return new Cached(
                watermark,
                evicted,
                status.offloadedEvents(),
                visibility,
                capture,
                sqlScope,
                logGaps,
                appEvents,
                authCapture,
                caches,
                text,
                report,
                leftOut,
                details,
                status.clears(),
                status.dropped(),
                0L,
                status.unsampledRequests());
    }

    /**
     * The limitations a reader needs before any observation: database access the journal cannot record, R2DBC
     * statements (D39), and work it does not record, such as Kafka Streams processing. An application without a
     * database at all gets no line, and SQL capture turned off stays with the checks it affects.
     */
    private List<String> upFront(SqlCapture capture) {
        List<String> lines = new ArrayList<>();
        String reason = capture.reason();
        if (SqlCapture.R2DBC_ONLY.equals(reason)
                || SqlCapture.R2DBC_NOT_RECORDED.equals(reason)
                || SqlCapture.R2DBC_WITH_PARENT_CONTEXT.equals(reason)) {
            lines.add(reason);
        }
        lines.addAll(unrecordedWork);
        return lines;
    }

    /**
     * Scheduled runs and consumed messages the window's {@code requests} field does not count, or {@code null} when
     * the retained events hold only HTTP exchanges. Present even when those executions produced no observation.
     */
    private static String nonHttpExecutions(InsightsSnapshot snapshot) {
        long scheduled = 0;
        long messages = 0;
        for (ProjectedRequest request : snapshot.requests()) {
            if (request.kind() == ProjectedRequest.Kind.SCHEDULED) {
                scheduled++;
            } else if (request.kind() == ProjectedRequest.Kind.MESSAGE) {
                messages++;
            }
        }
        if (scheduled == 0 && messages == 0) {
            return null;
        }
        return NON_HTTP_PREFIX + " " + InsightText.counted(scheduled, "scheduled run") + " and "
                + InsightText.counted(messages, "consumed message") + ".";
    }

    /**
     * The declared routes no request of this run reached. The run's aggregates count every request, retained or
     * evicted, so an evicted request still counts as reaching its route.
     *
     * <p>Which routes were reached is HTTP Exchanges evidence ({@code docs/PLAN-v2.md} §8): while that panel is off, or
     * the journal does not record HTTP, none is listed, and the report says why rather than reading hidden or
     * unrecorded requests as absence.</p>
     */
    private List<String> notExercised(InsightsSnapshot snapshot, PanelVisibility visibility, List<String> limitations) {
        Supplier<List<MappingDto>> mappings = declaredMappings;
        if (mappings == null) {
            return List.of();
        }
        if (!snapshot.records(JournalSource.HTTP)) {
            limitations.add(ROUTE_EXERCISE_UNRECORDED);
            return List.of();
        }
        if (!visibility.visible(JournalSource.HTTP)) {
            List<String> panels = JournalSourcePanels.panelsOf(JournalSource.HTTP);
            limitations.add(
                    visibility.disabled(JournalSource.HTTP).isEmpty()
                            ? panelsLabel(panels)
                                    + " is not available in this application, so the routes no request reached"
                                    + " are not listed: " + visibility.reasonsFor(panels)
                            : panelsLabel(panels) + " is disabled, so the routes no request reached are not listed.");
            return List.of();
        }
        String absenceReason = JournalCompleteness.absenceReason(journal, "declared routes");
        if (absenceReason != null) {
            limitations.add(absenceReason);
            return List.of();
        }
        try {
            Set<String> exercised = new HashSet<>(snapshot.allHttpByRoute().keySet());
            Supplier<JournalAggregates.RouteLabels> run = runRoutes;
            JournalAggregates.RouteLabels labels = run == null ? null : run.get();
            if (labels != null) {
                if (labels.incompleteReason() != null) {
                    limitations.add(labels.incompleteReason());
                    return List.of();
                }
                exercised.addAll(labels.labels());
                if (labels.overflowed()) {
                    limitations.add("This run reached more routes than its aggregates keep, so some routes listed as"
                            + " not exercised may have been reached.");
                }
            }
            List<MappingDto> declared = mappings.get();
            if (declared == null) {
                limitations.add(ROUTE_INVENTORY_UNAVAILABLE);
                return List.of();
            }
            return NotExercisedRoutes.of(declared, exercised);
        } catch (RuntimeException ex) {
            limitations.add(ROUTE_INVENTORY_UNAVAILABLE);
            return List.of();
        }
    }

    private static Long newest(List<JournalEntry> entries) {
        long newest = Long.MIN_VALUE;
        for (JournalEntry entry : entries) {
            newest = Math.max(newest, entry.event().epochMillis());
        }
        return newest;
    }

    private static Map<String, Long> exercisedOwnerCounts(InsightsSnapshot snapshot, PanelVisibility visibility) {
        Map<String, Long> counts = new java.util.TreeMap<>();
        for (Map.Entry<String, List<ProjectedRequest>> entry :
                snapshot.byRouteIncludingTailRescued().entrySet()) {
            String owner = entry.getKey();
            if (owner == null || owner.isBlank() || entry.getValue().isEmpty()) {
                continue;
            }
            if (entry.getValue().get(0).http() && !visibility.visible(JournalSource.HTTP)) {
                continue;
            }
            counts.merge(ownerDigest(owner), (long) entry.getValue().size(), Long::sum);
            if (counts.size() > RuntimeInsightsReportDto.MAX_EXERCISED_OWNERS) {
                return Map.of();
            }
            if (entry.getValue().get(0).http() && visibility.visible(JournalSource.SECURITY)) {
                long anonCount = 0;
                for (ProjectedRequest req : entry.getValue()) {
                    if (AnonymousAccess.provenAnonymous(AnonymousAccess.decisions(req))) {
                        anonCount++;
                    }
                }
                if (anonCount > 0) {
                    counts.merge(anonymousOwnerDigest(owner), anonCount, Long::sum);
                    if (counts.size() > RuntimeInsightsReportDto.MAX_EXERCISED_OWNERS) {
                        return Map.of();
                    }
                }
            }
        }
        if (visibility.visible(JournalSource.TRANSACTION)) {
            for (ProjectedRequest request : snapshot.requests()) {
                for (var event : request.children()) {
                    if (event.payload() instanceof io.github.jdubois.bootui.engine.journal.TransactionPayload tx
                            && tx.independent()
                            && !tx.nested()
                            && (tx.readOnly()
                                    || tx.ormStatements() > 0
                                    || tx.ormFlushes() > 0
                                    || tx.ormDirtyEntities() > 0)
                            && tx.method() != null
                            && !tx.method().isBlank()
                            && !"unknown".equals(tx.method())) {
                        counts.merge(ownerDigest(tx.method()), 1L, Long::sum);
                        if (counts.size() > RuntimeInsightsReportDto.MAX_EXERCISED_OWNERS) {
                            return Map.of();
                        }
                    }
                }
            }
        }
        return counts;
    }

    static String ownerDigest(String owner) {
        return sha256Prefixed("owner:", owner);
    }

    static String anonymousOwnerDigest(String owner) {
        return sha256Prefixed("anon-owner:", owner);
    }

    private static String sha256Prefixed(String prefix, String owner) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest((prefix + owner).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /** One check row. */
    private static RuntimeInsightCheckDto check(
            Observation observation, String status, long eligible, int findings, String reason) {
        return new RuntimeInsightCheckDto(observation.kind(), observation.title(), status, eligible, findings, reason);
    }

    /**
     * Leaves to {@code lazy-sql-after-handler} the {@code repeated-selects} findings it already reports with their cause
     * (M4-20's adjudication follow-up 1): the same statement on the same route, from a call site they share, by a lazy
     * SQL finding at least as sufficient. Repeated SELECTs no longer reports them, and its check's reason says how many.
     */
    private static void leaveToLazySql(List<Evaluated> evaluated, List<RuntimeInsightCheckDto> checks, int repeatedAt) {
        int repeated = -1;
        List<Finding> lazy = List.of();
        for (int i = 0; i < evaluated.size(); i++) {
            String kind = evaluated.get(i).observation().kind();
            if (RepeatedSelects.KIND.equals(kind)) {
                repeated = i;
            } else if (LazySqlAfterHandler.KIND.equals(kind)) {
                lazy = evaluated.get(i).findings();
            }
        }
        if (repeated < 0 || lazy.isEmpty() || repeatedAt < 0) {
            return;
        }
        Evaluated done = evaluated.get(repeated);
        List<Finding> kept = new ArrayList<>();
        for (Finding finding : done.findings()) {
            if (!LazySqlAfterHandler.reports(lazy, finding)) {
                kept.add(finding);
            }
        }
        int left = done.findings().size() - kept.size();
        if (left == 0) {
            return;
        }
        evaluated.set(repeated, new Evaluated(done.observation(), kept, done.partial(), done.unseen()));
        RuntimeInsightCheckDto check = checks.get(repeatedAt);
        String leftOut = JudgedWithoutFinding.leftToLazySql(left);
        checks.set(
                repeatedAt,
                new RuntimeInsightCheckDto(
                        check.kind(),
                        check.title(),
                        check.status(),
                        check.eligibleRequests(),
                        kept.size(),
                        check.reason() == null ? leftOut : check.reason() + " " + leftOut));
    }

    /**
     * The BootUI actions, availability changes, configuration refreshes, and shutdowns of the window, which explain a
     * discontinuity in what it counted (M4-7), or {@code null} when none happened.
     */
    static String markersDuring(List<RuntimeEvent> markers) {
        if (markers.isEmpty()) {
            return null;
        }
        List<String> named = new ArrayList<>();
        for (RuntimeEvent event : markers.subList(0, Math.min(MAX_NAMED_MARKERS, markers.size()))) {
            LifecyclePayload marker = (LifecyclePayload) event.payload();
            named.add(JournalActivityFeed.markerSummary(marker)
                    + (marker.target() == null ? "" : " (" + marker.target() + ")")
                    + " at " + Instant.ofEpochMilli(event.epochMillis()).truncatedTo(ChronoUnit.SECONDS));
        }
        return "During this window: " + String.join("; ", named)
                + (markers.size() > MAX_NAMED_MARKERS ? "; and " + (markers.size() - MAX_NAMED_MARKERS) + " more" : "")
                + ". What ran before and after such a change may differ.";
    }

    /** The BootUI actions that targeted a name this finding counts, such as the logger or cache it names. */
    static List<String> touchedBy(List<RuntimeEvent> markers, Finding finding) {
        List<String> touched = new ArrayList<>();
        for (RuntimeEvent event : markers) {
            LifecyclePayload marker = (LifecyclePayload) event.payload();
            String name = ControlMarkers.targetName(marker);
            if (name == null || !mentions(finding, name)) {
                continue;
            }
            touched.add("BootUI's action " + marker.target() + " at "
                    + Instant.ofEpochMilli(event.epochMillis()).truncatedTo(ChronoUnit.SECONDS)
                    + " targeted `" + name + "` during this window.");
        }
        return touched;
    }

    private static boolean mentions(Finding finding, String name) {
        if (finding.sentence().contains(name) || finding.subject().contains(name)) {
            return true;
        }
        for (List<String> row : finding.rows()) {
            for (String cell : row) {
                if (cell != null && cell.contains(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String missingSource(
            Observation observation, InsightsSnapshot snapshot, PanelVisibility visibility, List<String> hiddenPanels) {
        for (JournalSource source : observation.reads()) {
            if (!snapshot.records(source)) {
                return "The runtime journal does not record the " + source.propertyName()
                        + " source (bootui.runtime-journal.sources).";
            }
            if (!snapshot.visible(source)) {
                List<String> panels = JournalSourcePanels.panelsOf(source);
                List<String> disabled = visibility.disabled(source);
                if (disabled.isEmpty()) {
                    // Every panel owning this source is off because the application cannot serve it, which is not the
                    // same as the user having switched it off: say so, and name what would make it available.
                    return panelsLabel(panels) + ", whose evidence this reads, " + (panels.size() == 1 ? "is" : "are")
                            + " not available in this application: " + visibility.reasonsFor(panels);
                }
                return panelsLabel(panels) + ", whose evidence this reads, " + (panels.size() == 1 ? "is" : "are")
                        + " disabled.";
            }
        }
        if (!hiddenPanels.isEmpty()
                && snapshot.requests().stream()
                        .noneMatch(request -> observation.unitKinds().contains(request.kind()))) {
            return panelsLabel(hiddenPanels) + (hiddenPanels.size() == 1 ? " is" : " are")
                    + " disabled, so its unit-of-work evidence cannot be evaluated.";
        }
        return null;
    }

    private List<String> unseenSources(
            Observation observation, InsightsSnapshot snapshot, PanelVisibility visibility, List<String> hiddenPanels) {
        List<String> unseen = new ArrayList<>();
        if (!hiddenPanels.isEmpty()) {
            unseen.add(panelsLabel(hiddenPanels) + (hiddenPanels.size() == 1 ? " is" : " are")
                    + " disabled, so its request or execution units are not counted.");
        }
        for (JournalSource source : observation.optionalReads(snapshot)) {
            if (!snapshot.records(source)) {
                unseen.add("Without the " + source.propertyName() + " source, which the runtime journal does not"
                        + " record, its evidence is not counted.");
            } else {
                // A source several panels own, like messaging, loses a broker's evidence as soon as that broker's
                // panel is disabled, even while the others keep serving theirs.
                List<String> disabled = visibility.disabled(source);
                if (!disabled.isEmpty()) {
                    unseen.add(panelsLabel(disabled) + (disabled.size() == 1 ? " is" : " are")
                            + " disabled, so its evidence is not counted.");
                }
                List<String> unavailable = visibility.unavailable(source);
                if (!unavailable.isEmpty()) {
                    unseen.add(panelsLabel(unavailable) + (unavailable.size() == 1 ? " is" : " are")
                            + " not available in this application, so its evidence is not counted: "
                            + visibility.reasonsFor(unavailable));
                }
            }
        }
        return unseen;
    }

    private RunSummary previousRun(String runId) {
        if (runs == null) {
            return null;
        }
        if (runId.equals(previousRunOf) && previousRun != null) {
            return previousRun;
        }
        RunSummary found = null;
        try {
            for (RunSummary summary : runs.get()) {
                if (!summary.header().runId().equals(runId)) {
                    found = summary;
                    break;
                }
            }
        } catch (RuntimeException ex) {
            found = null;
        }
        previousRunOf = runId;
        previousRun = found;
        return found;
    }

    /** Whether {@code sources} holds one that only a traced JDBC {@code DataSource} records. */
    private static boolean readsSql(Set<JournalSource> sources) {
        return sources.contains(JournalSource.SQL) || sources.contains(JournalSource.CONNECTION);
    }

    private static String partialReason(Observation observation, InsightsSnapshot snapshot) {
        Set<JournalSource> sources = EnumSet.noneOf(JournalSource.class);
        sources.addAll(observation.reads());
        for (JournalSource source : observation.optionalReads(snapshot)) {
            if (snapshot.available(source)) {
                sources.add(source);
            }
        }
        if (observation.unitKinds().contains(ProjectedRequest.Kind.HTTP)) {
            addAnchor(sources, JournalSource.HTTP, snapshot);
        }
        if (observation.unitKinds().contains(ProjectedRequest.Kind.SCHEDULED)) {
            addAnchor(sources, JournalSource.SCHEDULED, snapshot);
        }
        if (observation.unitKinds().contains(ProjectedRequest.Kind.MESSAGE)) {
            addAnchor(sources, JournalSource.MESSAGING, snapshot);
            addAnchor(sources, JournalSource.WEBSOCKET, snapshot);
        }
        long dropped = sources.stream().mapToLong(snapshot::dropped).sum();
        return dropped == 0
                ? null
                : "The journal dropped " + dropped + " events this observation reads, so its findings are"
                        + " incomplete: a dropped event can hide a finding, or make one appear.";
    }

    private static void addAnchor(Set<JournalSource> sources, JournalSource source, InsightsSnapshot snapshot) {
        if (snapshot.available(source)) {
            sources.add(source);
        }
    }

    /** {@code The sql-trace panel}, or {@code The kafka, rabbitmq and jms panels} when several are named. */
    private static String panelsLabel(List<String> panels) {
        if (panels.size() == 1) {
            return "The " + panels.get(0) + " panel";
        }
        return "The " + String.join(", ", panels.subList(0, panels.size() - 1)) + " and "
                + panels.get(panels.size() - 1) + " panels";
    }

    private record Detail(RuntimeObservationDto observation, Finding finding) {}

    /** One observation's findings, kept until every observation ran, since listing one may depend on another's. */
    private record Evaluated(Observation observation, List<Finding> findings, String partial, List<String> unseen) {}

    /**
     * @param incompleteByKind the requests and executions left out, by kind, because they started before an event the
     *     journal lost
     * @param aiCallsLeftOut the AI calls linked only by a trace left out for the same reason
     * @param errorLogsLeftOut the {@code ERROR} logs without a request id that may have been that work's, left out
     */
    private record VisibleEntries(
            List<JournalEntry> entries,
            Map<ProjectedRequest.Kind, List<String>> panelsByKind,
            Map<ProjectedRequest.Kind, Integer> incompleteByKind,
            int aiCallsLeftOut,
            int errorLogsLeftOut) {

        int incomplete() {
            return incompleteByKind.values().stream()
                    .mapToInt(Integer::intValue)
                    .sum();
        }

        /** What {@code observation} would have examined but was left out, or {@code null}. */
        String leftOut(Observation observation, InsightsSnapshot snapshot) {
            int units = 0;
            for (ProjectedRequest.Kind kind : observation.unitKinds()) {
                units += incompleteByKind.getOrDefault(kind, 0);
            }
            boolean readsAi = observation.reads().contains(JournalSource.AI)
                    || observation.optionalReads(snapshot).contains(JournalSource.AI);
            boolean readsLogs = observation.reads().contains(JournalSource.LOG);
            return leftOutBeforeLoss(units, readsAi ? aiCallsLeftOut : 0, readsLogs ? errorLogsLeftOut : 0);
        }

        List<String> hiddenPanels(Observation observation) {
            Set<String> names = new LinkedHashSet<>();
            for (ProjectedRequest.Kind kind : ProjectedRequest.Kind.values()) {
                if (observation.unitKinds().contains(kind)) {
                    names.addAll(panelsByKind.getOrDefault(kind, List.of()));
                }
            }
            return List.copyOf(names);
        }
    }

    /**
     * Every owning panel's state as one projection read it, so the cache key, the events kept, and the reason given
     * for a source left out all answer from the same read. A panel this does not name is treated as disabled.
     */
    private record PanelVisibility(Map<String, Boolean> enabled, Map<String, String> unavailable) {

        /** Whether the panel publishing {@code event} is enabled, so its evidence may be projected. */
        boolean visible(RuntimeEvent event) {
            String panel = JournalSourcePanels.panelOf(event);
            return panel == null || enabled.getOrDefault(panel, Boolean.FALSE);
        }

        /** Whether no panel owns {@code source}, or at least one that does is enabled. */
        boolean visible(JournalSource source) {
            List<String> panels = JournalSourcePanels.panelsOf(source);
            if (panels.isEmpty()) {
                return true;
            }
            for (String panel : panels) {
                if (enabled.getOrDefault(panel, Boolean.FALSE)) {
                    return true;
                }
            }
            return false;
        }

        /** The panels owning {@code source} that are off because the user disabled them. */
        List<String> disabled(JournalSource source) {
            List<String> disabled = new ArrayList<>();
            for (String panel : off(source)) {
                if (!unavailable.containsKey(panel)) {
                    disabled.add(panel);
                }
            }
            return disabled;
        }

        /** The panels owning {@code source} that are off because this application cannot serve them. */
        List<String> unavailable(JournalSource source) {
            List<String> missing = new ArrayList<>();
            for (String panel : off(source)) {
                if (unavailable.containsKey(panel)) {
                    missing.add(panel);
                }
            }
            return missing;
        }

        /** Why {@code panels} are unavailable, each reason once, in the panels' order. */
        String reasonsFor(List<String> panels) {
            List<String> reasons = new ArrayList<>();
            for (String panel : panels) {
                String reason = unavailable.get(panel);
                if (reason != null && !reasons.contains(reason)) {
                    reasons.add(reason);
                }
            }
            return String.join(" ", reasons);
        }

        private List<String> off(JournalSource source) {
            List<String> off = new ArrayList<>();
            for (String panel : JournalSourcePanels.panelsOf(source)) {
                if (!enabled.getOrDefault(panel, Boolean.FALSE)) {
                    off.add(panel);
                }
            }
            return off;
        }
    }

    private record Cached(
            long watermark,
            long evicted,
            long offloaded,
            PanelVisibility visibility,
            SqlCapture sqlCapture,
            SqlCaptureScopes.Snapshot sqlScope,
            Map<Long, Optional<String>> logGaps,
            AppEventCapture appEventCapture,
            AuthorizationCapture authorizationCapture,
            CacheCapture cacheCapture,
            JournalTextExposure exposure,
            RuntimeInsightsReportDto report,
            String excludedWorkLimitation,
            Map<String, Detail> details,
            long clears,
            Map<JournalSource, Long> dropped,
            long inventory,
            long unsampledRequests) {

        Cached withInventory(long fingerprint) {
            return new Cached(
                    watermark,
                    evicted,
                    offloaded,
                    visibility,
                    sqlCapture,
                    sqlScope,
                    logGaps,
                    appEventCapture,
                    authorizationCapture,
                    cacheCapture,
                    exposure,
                    report,
                    excludedWorkLimitation,
                    details,
                    clears,
                    dropped,
                    fingerprint,
                    unsampledRequests);
        }
    }
}
