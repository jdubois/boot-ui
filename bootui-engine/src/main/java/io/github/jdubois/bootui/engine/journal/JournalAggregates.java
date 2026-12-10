package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.engine.correlation.ExecutionIds;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.model.EdgeDiff.EdgeRef;
import io.github.jdubois.bootui.engine.model.ObservedEdge;
import io.github.jdubois.bootui.engine.model.ObservedEdges;
import io.github.jdubois.bootui.engine.resources.GcPauseRange;
import io.github.jdubois.bootui.engine.resources.ResourceTrack;
import io.github.jdubois.bootui.engine.resources.ResourceUsage;
import io.github.jdubois.bootui.engine.sqltrace.RouteLabel;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.sqltrace.SqlShapes;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The incremental aggregates observations read ({@code docs/PLAN-v2.md} §5.2), maintained by the journal's dispatcher
 * from every accepted event, before any eviction: per route, per statement fingerprint, per exception group and route,
 * per transactional method, per thread family without a request, and per run. Each dimension has a cardinality cap and
 * a visible {@code Other} bucket.
 *
 * <p>A request's children usually complete before the request does, so the aggregates hold each open request's child
 * time, statement fingerprints, and exception groups until its HTTP event arrives, and then fold them into its route.
 * At most {@value #MAX_PENDING_REQUESTS} requests are held; beyond that, the oldest is dropped and counted as
 * unattributed, as is a request whose HTTP event never arrives.</p>
 *
 * <p>A request's GC pauses join the {@code GC} events by collector and id ({@code docs/PLAN-v2.md} §5.11). A collection
 * whose notification arrives after the request was folded waits, up to {@value #MAX_AWAITED_COLLECTIONS} of them, and
 * adds its pause to the request's route when it arrives.</p>
 *
 * <p>They also count the runtime model's observed edges ({@code docs/PLAN-v2.md} §5.8), named by
 * {@link ObservedEdges} as the model's projection names them, so the run summary keeps the whole run's edge set, and an
 * edge whose events the journal later evicts still counts. An execution's events usually arrive before it completes, so
 * their edges wait, up to {@value #MAX_EDGES_PER_EXECUTION} per execution, until the execution names its node; at most
 * {@value #MAX_PENDING_REQUESTS} executions wait, and an AI span exported after its request joins it by trace id.
 * Beyond {@value #MAX_EDGES} edges, an observation of a new edge is counted under {@value #EDGES} in
 * {@link AggregatesSnapshot#overflowed()}.</p>
 *
 * <p>The dispatcher updates the aggregates under their monitor, and readers take an immutable {@link #snapshot()}.</p>
 */
public final class JournalAggregates implements JournalListener {

    public static final int MAX_ROUTES = 500;
    public static final int MAX_FINGERPRINTS = 2_000;
    public static final int MAX_FINGERPRINTS_PER_ROUTE = 50;
    public static final int MAX_EXCEPTION_GROUPS = 500;
    public static final int MAX_ROUTES_PER_EXCEPTION_GROUP = 50;
    public static final int MAX_TRANSACTIONAL_METHODS = 500;
    public static final int MAX_THREAD_FAMILIES = 100;
    public static final int MAX_CALL_SITES = 20;
    public static final int MAX_PENDING_REQUESTS = 4_096;
    public static final int MAX_EDGES = 5_000;

    /** The {@link AggregatesSnapshot#overflowed()} key of the edge observations not counted beyond {@value #MAX_EDGES}. */
    public static final String EDGES = "edges";

    public static final String LEGACY_TABLE_EDGES = "legacy-table-edges";

    public static final String COMPLETED_REQUEST_ATTRIBUTIONS = "completedRequestAttributions";
    public static final String LATE_REQUEST_ATTRIBUTIONS = "lateRequestAttributions";
    public static final String ATTRIBUTION_TOMBSTONES = "attributionTombstones";
    public static final String TRACE_AI_ATTRIBUTIONS = "traceAiAttributions";
    public static final String OPEN_EXECUTIONS = "openExecutions";
    public static final String EXCEPTION_GROUP_ATTRIBUTIONS = "exceptionGroupAttributions";

    /**
     * The {@link AggregatesSnapshot#overflowed()} key of the trace-only AI calls that no request of their trace ever
     * spanned, so they have no route to attribute and their edges are not missing from any request.
     */
    public static final String TRACE_AI_UNOWNED = "traceAiUnowned";

    static final int MAX_EDGES_PER_EXECUTION = 64;
    static final int MAX_FINGERPRINTS_PER_REQUEST = 64;
    static final int MAX_GROUPS_PER_REQUEST = 16;
    static final int MAX_AWAITED_COLLECTIONS = 4_096;
    static final int MAX_RECENT_COLLECTIONS = 4_096;
    static final int MAX_JOINED_COLLECTIONS_PER_REQUEST = 64;

    private static final int SOURCES = JournalSource.values().length;

    private static final Logger log = Logger.getLogger(JournalAggregates.class.getName());

    private final CappedMap<Route> routes = new CappedMap<>(MAX_ROUTES, Route::new);
    private final CappedMap<Statement> statements = new CappedMap<>(MAX_FINGERPRINTS, Statement::new);
    private final CappedMap<ExceptionGroup> exceptionGroups =
            new CappedMap<>(MAX_EXCEPTION_GROUPS, ExceptionGroup::new);
    private final CappedMap<TransactionalMethod> transactionalMethods =
            new CappedMap<>(MAX_TRANSACTIONAL_METHODS, TransactionalMethod::new);
    private final CappedMap<ThreadFamily> threadFamilies = new CappedMap<>(MAX_THREAD_FAMILIES, ThreadFamily::new);
    private final LinkedHashMap<String, PendingRequest> pending = new LinkedHashMap<>();
    private final CappedMap<Route> executionStats = new CappedMap<>(MAX_ROUTES, Route::new);
    private final Map<String, JournalSource> executionSources = new LinkedHashMap<>();
    private final LinkedHashMap<String, PendingRequest> pendingExecutions = new LinkedHashMap<>();
    private final LinkedHashMap<String, Route> completedExecutions = new LinkedHashMap<>();
    private final LinkedHashMap<String, Boolean> expiredExecutionIds = new LinkedHashMap<>();
    private long unattributedExecutions;
    private long exceptionGroupAttributions;

    /** The most recently completed requests, including the state needed to apply exactly owned late events once. */
    private final LinkedHashMap<String, CompletedRequest> completed = new LinkedHashMap<>();

    private final LinkedHashMap<String, Boolean> expiredRequestIds = new LinkedHashMap<>();
    private final LinkedHashMap<String, Boolean> expiredTraces = new LinkedHashMap<>();
    private final AiCallOwners aiCallOwners = new AiCallOwners(traceId -> expiredTraces.containsKey(traceId));
    private final ArrayDeque<TraceAiCall> traceAiCalls = new ArrayDeque<>();
    private final Map<String, Integer> heldTraceAiCalls = new HashMap<>();

    /**
     * The trace-only AI edges settled under their one owner, by trace, and counted only when they leave this bounded
     * ledger, so that a request recorded before then whose time span also contains one retracts it, as its owner is
     * then unknown. At most {@value #MAX_PENDING_REQUESTS}.
     */
    private final LinkedHashMap<String, List<SettledClaim>> settledClaims = new LinkedHashMap<>();

    private int settledClaimCount;
    // Settled trace-only AI calls that no request of their trace spanned yet, kept so a late request can still own
    // them.
    private final LinkedHashMap<String, List<TraceAiCall>> unownedCalls = new LinkedHashMap<>();
    private int unownedCallCount;

    private final Map<String, Long> recentPauses = bounded(MAX_RECENT_COLLECTIONS);
    private final Map<String, List<String>> awaitedPauses = bounded(MAX_AWAITED_COLLECTIONS);
    private final ResourceTrack resourceTrack = new ResourceTrack();
    private final LinkedHashMap<EdgeRef, EdgeCount> edges = new LinkedHashMap<>();
    private final LinkedHashMap<String, PendingEdges> pendingEdges = new LinkedHashMap<>();
    private final Map<String, ObservedEdges.Execution> executions = bounded(MAX_PENDING_REQUESTS);
    private long edgeOverflow;
    private long completedAttributionExpiry;
    private long lateAttributionExpiry;
    private long attributionTombstoneOverflow;
    private long traceAiAttributionExpiry;
    private long traceAiUnowned;
    private final long[] runCounts = new long[SOURCES];
    private final long[] runNanos = new long[SOURCES];
    private long firstEpochMillis = Long.MAX_VALUE;
    private long lastEpochMillis = Long.MIN_VALUE;
    private long failedRequests;
    private long unattributedRequests;
    private volatile Supplier<RouteTemplateResolver> declaredRoutes = RouteTemplateResolver::empty;
    private volatile RunHistory history;
    private volatile RunIdentity run;
    private volatile RunBaselineFile baseline;
    private volatile String application;
    private volatile Supplier<RunSideEffects> sideEffects;
    private volatile Supplier<RunJvmFacts.Launch> jvmLaunchSupplier = RunJvmFacts.Launch::current;
    private volatile java.util.function.BiFunction<String, Long, WorkloadWindowQualifier.GcOrigin> gcOriginClassifier;
    private long stwGcPauseCount;
    private long stwGcPauseTotalNanos;
    private long stwGcPauseMaxNanos = -1L;
    private long concurrentGcCycleCount;
    private long concurrentGcCycleTotalNanos;
    private long diagnosticGcCount;
    private long unknownOriginGcCount;
    private long peakPostGcHeapBytes = -1L;
    private long peakHeapUsedBytes = -1L;
    private long lastRecordedGcEpochMillis = Long.MIN_VALUE;
    private long httpFirstEpochMillis = Long.MAX_VALUE;
    private long httpLastEpochMillis = Long.MIN_VALUE;
    private RunStart runStart;
    private Long runReadyAtEpochMillis;
    private RuntimeJournal journal;
    private boolean completenessVerified;
    private final long[] processedForCompleteness = new long[SOURCES];
    private long sqlPreparations;
    private long sqlUnknown;
    private long windowSqlPreparations;
    private long windowSqlUnknown;
    private long sqlUnscopedExecutions;
    private long windowSqlUnscopedExecutions;
    private long unsampledRequests;
    private long windowUnsampledRequests;
    private Map<JournalSource, Long> missedBeforeBinding = Map.of();
    private Map<JournalSource, Long> windowMissed = Map.of();
    private final long[] failedAggregations = new long[SOURCES];
    private final long[] windowFailedAggregations = new long[SOURCES];
    private RuntimeJournal.ClearBoundary clearBoundary = new RuntimeJournal.ClearBoundary(0, 0, Map.of());
    private final CappedMap<long[]> crossingRoutes = new CappedMap<>(MAX_ROUTES, () -> new long[2]);
    private final CappedMap<long[]> crossingExecutions = new CappedMap<>(MAX_ROUTES, () -> new long[1]);
    private final Map<String, Boolean> crossingOwners = bounded(MAX_PENDING_REQUESTS);

    synchronized void bind(RuntimeJournal journal, Map<JournalSource, Long> missed) {
        if (this.journal != null
                && clearBoundary.clears() != journal.clearBoundary().clears()) {
            reset();
            windowMissed = Map.of();
        }
        Map<JournalSource, Long> lifetime = new EnumMap<>(JournalSource.class);
        lifetime.putAll(missedBeforeBinding);
        Map<JournalSource, Long> window = new EnumMap<>(JournalSource.class);
        for (JournalSource source : JournalSource.values()) {
            long missing = Math.max(0, missed.getOrDefault(source, 0L) - processedForCompleteness[source.ordinal()]);
            if (missing > 0) {
                window.put(source, missing);
            }
            long additional = Math.max(0, missing - windowMissed.getOrDefault(source, 0L));
            if (additional > 0) {
                lifetime.merge(source, additional, Long::sum);
            }
        }
        this.journal = journal;
        this.completenessVerified = true;
        this.missedBeforeBinding = Map.copyOf(lifetime);
        this.windowMissed = Map.copyOf(window);
        this.clearBoundary = journal.clearBoundary();
    }

    synchronized void unbind(RuntimeJournal journal) {
        if (this.journal == journal) {
            completenessVerified = false;
        }
    }

    /** The id of the first request recorded on {@code route} in the current recording window, or {@code null}. */
    public synchronized String coldRequestId(String route) {
        if (route == null) {
            return null;
        }
        Route found = routes.entries().get(route);
        return found == null ? null : found.firstRequestId;
    }

    synchronized void failedEntries(List<JournalEntry> entries) {
        for (JournalEntry entry : entries) {
            int source = entry.event().source().ordinal();
            failedAggregations[source]++;
            windowFailedAggregations[source]++;
        }
    }

    /**
     * Installs the application's declared routes, which name a request's route when the framework recorded no
     * template, as on Quarkus.
     */
    public void setDeclaredRoutes(Supplier<RouteTemplateResolver> declaredRoutes) {
        this.declaredRoutes = declaredRoutes == null ? RouteTemplateResolver::empty : declaredRoutes;
    }

    /** The application's declared routes, as installed now, for views that name routes as the aggregates do. */
    public Supplier<RouteTemplateResolver> declaredRoutes() {
        return () -> declaredRoutes.get();
    }

    /**
     * Keeps the summary of {@code run} in {@code history} when the journal closes at the end of the run, so a later
     * run can be compared with it ({@code docs/PLAN-v2.md} §5.2, §5.8).
     */
    public void recordRunIn(RunHistory history, RunIdentity run) {
        recordRunIn(history, run, null);
    }

    /**
     * Keeps the summary of {@code run} in {@code history} when the journal closes, and writes it to {@code baseline}
     * when it is set, after reading that file into {@code history} as the previous run if {@code history} keeps none
     * ({@code docs/PLAN-v2.md} §5.8).
     */
    public void recordRunIn(RunHistory history, RunIdentity run, RunBaselineFile baseline) {
        recordRunIn(history, run, baseline, null);
    }

    /**
     * Keeps the summary of {@code run} of {@code application} in {@code history}, as
     * {@link #recordRunIn(RunHistory, RunIdentity, RunBaselineFile)} does, so it is compared only with runs of the same
     * application when several share the JVM.
     *
     * @param application the application, as {@link RunSummary#applicationKey} names it, or {@code null} when unknown
     */
    public void recordRunIn(RunHistory history, RunIdentity run, RunBaselineFile baseline, String application) {
        this.history = history;
        this.run = run;
        this.baseline = baseline;
        this.application = application;
        if (history != null) {
            history.loadBaseline(baseline, application);
        }
    }

    /**
     * The application whose run these aggregates record, as {@link RunSummary#applicationKey} names it, or {@code null}
     * when unknown: the kept runs it is compared with are its own.
     */
    public String application() {
        return application;
    }

    /**
     * Installs what the run did outside the JVM, read once when the journal closes into the run's summary, such as
     * {@code SideEffectsService::runSideEffects} ({@code docs/PLAN-v2.md} M5-7b); {@code null} keeps none.
     */
    public void setRunSideEffects(Supplier<RunSideEffects> sideEffects) {
        this.sideEffects = sideEffects;
    }

    /** Overrides the JVM launch-facts supplier (for deterministic unit tests). */
    public void setJvmLaunchSupplier(Supplier<RunJvmFacts.Launch> jvmLaunchSupplier) {
        this.jvmLaunchSupplier = jvmLaunchSupplier == null ? RunJvmFacts.Launch::current : jvmLaunchSupplier;
    }

    /** Overrides the live diagnostic GC classifier (defaults to {@link WorkloadWindowQualifier#classifyGc(GcPayload)}). */
    public void setGcOriginClassifier(
            java.util.function.BiFunction<String, Long, WorkloadWindowQualifier.GcOrigin> gcOriginClassifier) {
        this.gcOriginClassifier = gcOriginClassifier;
    }

    /** Snapshot of the current run's accumulated {@link RunJvmFacts} so far. */
    public synchronized RunJvmFacts jvmFactsSnapshot() {
        RunJvmFacts.Launch launch;
        try {
            launch = jvmLaunchSupplier.get();
        } catch (RuntimeException ex) {
            launch = RunJvmFacts.Launch.current();
        }
        ResourceTrack.Totals totals = resourceTrack.totals();
        long processCpu =
                totals.measuredProcessCpuSweeps() > 0 && totals.processCpuNanos() >= 0 ? totals.processCpuNanos() : -1L;
        long maxHeapUsed = Math.max(peakHeapUsedBytes, totals.peakHeapUsedBytes());
        return RunJvmFacts.of(
                launch,
                stwGcPauseCount,
                stwGcPauseTotalNanos,
                stwGcPauseMaxNanos,
                concurrentGcCycleCount,
                concurrentGcCycleTotalNanos,
                diagnosticGcCount,
                unknownOriginGcCount,
                peakPostGcHeapBytes,
                maxHeapUsed,
                processCpu,
                httpFirstEpochMillis == Long.MAX_VALUE ? -1L : httpFirstEpochMillis,
                httpLastEpochMillis == Long.MIN_VALUE ? -1L : httpLastEpochMillis);
    }

    @Override
    public void onClose() {
        RunHistory target = history;
        RunIdentity ended = run;
        if (target != null && ended != null) {
            RunSummary summary = RunSummary.of(
                    ended,
                    application,
                    snapshot(),
                    runStart(),
                    runSideEffects(),
                    jvmFactsSnapshot(),
                    System.currentTimeMillis());
            target.record(summary);
            RunBaselineFile file = baseline;
            if (file != null) {
                try {
                    file.write(summary);
                } catch (IOException | RuntimeException ex) {
                    log.log(Level.WARNING, "BootUI could not write the baseline file " + file.path(), ex);
                }
            }
        }
    }

    /** The run's side effects for its summary, or {@code null}; never throws. */
    private RunSideEffects runSideEffects() {
        Supplier<RunSideEffects> source = sideEffects;
        if (source == null) {
            return null;
        }
        try {
            return source.get();
        } catch (RuntimeException ex) {
            log.log(Level.WARNING, "BootUI could not read the run's side effects for its summary", ex);
            return null;
        }
    }

    @Override
    public synchronized void onEntries(List<JournalEntry> entries) {
        for (JournalEntry entry : entries) {
            accept(entry.event());
        }
    }

    private void accept(RuntimeEvent event) {
        int source = event.source().ordinal();
        processedForCompleteness[source]++;
        RuntimeEventPayload payload = event.payload();
        if (payload instanceof SqlPayload sql && !sql.executed()) {
            if (sql.provenance() == SqlPayload.Provenance.PREPARATION) {
                sqlPreparations++;
                windowSqlPreparations++;
            } else {
                sqlUnknown++;
                windowSqlUnknown++;
            }
            return;
        }
        if (payload instanceof SqlPayload sql && (journal == null || !journal.coversSqlExecution(sql.dataSource()))) {
            sqlUnscopedExecutions++;
            windowSqlUnscopedExecutions++;
        }
        if (payload instanceof ConnectionFailurePayload failure) {
            String failureOwner = ObservedEdges.ownerKey(event);
            if (failureOwner != null
                    && (crossingOwners.containsKey(failureOwner)
                            || (clearBoundary.clears() > 0 && event.epochMillis() <= clearBoundary.epochMillis()))) {
                return;
            }
            firstEpochMillis = Math.min(firstEpochMillis, event.epochMillis());
            lastEpochMillis = Math.max(lastEpochMillis, event.epochMillis());
            CompletedRequest completedRequest = event.requestId() == null ? null : completed.get(event.requestId());
            boolean expiredRequest = event.requestId() != null
                    && completedRequest == null
                    && expiredRequestIds.containsKey(event.requestId());
            if (expiredRequest) {
                lateAttributionExpiry++;
            }
            PendingRequest children = event.requestId() == null
                    ? executionChildren(event.executionId())
                    : completedRequest != null
                            ? completedRequest.children
                            : expiredRequest ? null : pendingFor(event.requestId());
            long wait = Math.max(0L, failure.waitNanos());
            if (children != null) {
                children.connectionWaitNanos += wait;
            }
            if (completedRequest != null) {
                completedRequest.route.connectionWaitNanos += wait;
            } else {
                Route completedExecution =
                        event.requestId() == null ? completedExecutions.get(event.executionId()) : null;
                if (completedExecution != null) {
                    completedExecution.connectionWaitNanos += wait;
                }
            }
            return;
        }
        firstEpochMillis = Math.min(firstEpochMillis, event.epochMillis());
        lastEpochMillis = Math.max(lastEpochMillis, event.epochMillis());
        runCounts[source]++;
        runNanos[source] += Math.max(0, event.durationNanos());
        if (payload instanceof GcPayload gc) {
            collected(gc, Math.max(0, event.durationNanos()), event.epochMillis());
            return;
        }
        if (payload instanceof LifecyclePayload lifecycle) {
            if (runStart == null && LifecyclePayload.RUN_STARTED.equals(lifecycle.kind())) {
                runStart = lifecycle.runStart();
                // The event lasts from the application's start until it was ready.
                long readyAt = event.epochMillis() + Math.max(0, event.durationNanos()) / 1_000_000L;
                if (runReadyAtEpochMillis == null && lastRecordedGcEpochMillis < readyAt) {
                    resetJvmGcCounters();
                }
                runReadyAtEpochMillis = readyAt;
            }
            return;
        }
        String label =
                event.source() == JournalSource.HTTP && payload instanceof HttpPayload http ? routeOf(http) : null;
        ObservedEdges.Execution root = ObservedEdges.execution(event, ignored -> label);
        String owner = ObservedEdges.ownerKey(event);
        if (clearBoundary.clears() > 0
                && (root != null || label != null)
                && (event.epochMillis() <= clearBoundary.epochMillis() || event.durationNanos() < 0)) {
            if (event.source() == JournalSource.HTTP && payload instanceof HttpPayload http) {
                long[] positive = crossingRoutes.get(label);
                positive[0]++;
                if (http.status() >= 500) {
                    positive[1]++;
                    failedRequests++;
                }
            } else {
                crossingExecutions.get(event.source().propertyName() + " " + root.key())[0]++;
            }
            if (owner != null) {
                crossingOwners.put(owner, Boolean.TRUE);
                pendingEdges.remove(owner);
                executions.remove(owner);
            }
            pending.remove(event.requestId());
            pendingExecutions.remove(event.executionId());
            if (event.source() == JournalSource.HTTP) {
                aiCallOwners.learn(event);
            }
            return;
        }
        if (owner != null
                && (crossingOwners.containsKey(owner)
                        || (clearBoundary.clears() > 0 && event.epochMillis() <= clearBoundary.epochMillis()))) {
            return;
        }
        observeEdges(event, label);
        // An event not observed on a thread, such as an AI call joined to its request by trace id or a message sent
        // from an I/O callback, belongs to no thread family rather than inflating an unknown one.
        if (event.requestId() == null && event.executionId() == null && event.thread() != null) {
            threadFamilies.get(ThreadFamilies.of(event.thread())).add(event);
        }
        if (event.source() == JournalSource.HTTP && payload instanceof HttpPayload http) {
            if (!http.childrenSampled()) {
                unsampledRequests++;
                windowUnsampledRequests++;
            }
            if (event.epochMillis() >= 0) {
                httpFirstEpochMillis = Math.min(httpFirstEpochMillis, event.epochMillis());
                httpLastEpochMillis = Math.max(httpLastEpochMillis, event.epochMillis());
            }
            if (http.status() >= 500) {
                failedRequests++;
            }
            Route route = routes.get(label);
            route.add(event, http.status(), http.childrenSampled());
            if (http.resources() != null) {
                route.resources(http.resources());
                joinPauses(http.resources(), label, route);
            }
            PendingRequest children = event.requestId() == null ? null : pending.remove(event.requestId());
            if (children == null) {
                children = new PendingRequest();
            }
            route.fold(children, label, http.status(), this);
            if (event.requestId() != null) {
                // Before an older request's eviction settles or finalizes claims that this request makes ambiguous.
                aiCallOwners.learn(event);
                retractClaimsContaining(event);
                rememberCompleted(
                        event.requestId(),
                        new CompletedRequest(
                                event.requestId(),
                                route,
                                label,
                                http.status(),
                                event.traceId(),
                                children,
                                ObservedEdges.execution(event, ignored -> label)));
                reclaimUnowned(event);
            }
            return;
        }
        ObservedEdges.Execution execution = ObservedEdges.execution(event, http -> null);
        if (event.requestId() == null && execution != null && !execution.request()) {
            String subject = event.source().propertyName() + " " + execution.key();
            Route stats = executionStats.get(subject);
            if (executionSources.containsKey(subject) || executionSources.size() < MAX_ROUTES) {
                executionSources.putIfAbsent(subject, event.source());
            }
            boolean failed = payload instanceof ScheduledPayload job && job.exceptionClass() != null
                    || payload instanceof MessagingPayload message && message.failed()
                    || payload instanceof WebSocketPayload socket && socket.failed();
            stats.add(event, failed ? 500 : 200, true);
            PendingRequest held = pendingExecutions.remove(event.executionId());
            if (held != null) {
                stats.fold(held, subject, failed ? 500 : 200, this);
            }
            rememberCompletedExecution(event.executionId(), stats);
            return;
        }
        CompletedRequest completedRequest = event.requestId() == null ? null : completed.get(event.requestId());
        boolean expiredRequest = event.requestId() != null
                && completedRequest == null
                && expiredRequestIds.containsKey(event.requestId());
        if (expiredRequest) {
            lateAttributionExpiry++;
        }
        PendingRequest children = event.requestId() == null
                ? executionChildren(event.executionId())
                : completedRequest != null
                        ? completedRequest.children
                        : expiredRequest ? null : pendingFor(event.requestId());
        if (children != null) {
            children.add(event);
        }
        if (completedRequest != null) {
            completedRequest.route.addChild(event);
        }
        Route completedExecution = event.requestId() == null ? completedExecutions.get(event.executionId()) : null;
        if (completedExecution != null) {
            completedExecution.addChild(event);
        }
        if (payload instanceof SqlPayload sql) {
            String fingerprint = SqlShapes.fingerprint(sql.sql());
            statements.get(fingerprint).add(event, sql);
            if (children != null) {
                String key = children.statement(fingerprint);
                if (completedRequest != null) {
                    completedRequest.route.statement(key);
                }
            } else if (completedExecution != null) {
                completedExecution.statement(fingerprint);
            }
        } else if (payload instanceof ExceptionPayload exception) {
            exceptionGroups.get(exception.groupId()).add(exception);
            boolean newGroup = children != null && children.exceptionGroup(exception.groupId());
            if (children != null && !newGroup && !children.exceptionGroups.contains(exception.groupId())) {
                exceptionGroupAttributions++;
            }
            if (completedRequest != null && newGroup) {
                exceptionGroups.get(exception.groupId()).routes.get(completedRequest.label)[0]++;
            }
        } else if (payload instanceof TransactionPayload transaction) {
            transactionalMethods.get(transaction.method()).add(event, transaction);
        } else if (payload instanceof ConnectionPayload connection) {
            if (children != null) {
                children.connectionWaitNanos += connection.waitNanos();
            }
            if (completedRequest != null) {
                completedRequest.route.connectionWaitNanos += connection.waitNanos();
            } else if (completedExecution != null) {
                completedExecution.connectionWaitNanos += connection.waitNanos();
            }
        } else if (payload instanceof CachePayload cache
                && children != null
                && "MISS".equalsIgnoreCase(cache.operation())) {
            children.cacheMisses++;
            if (completedRequest != null) {
                completedRequest.route.cacheMisses++;
            }
        } else if (payload instanceof AuthorizationPayload decision && children != null) {
            AuthorizationState before = children.authorizationState();
            children.authorization(decision);
            if (completedRequest != null) {
                completedRequest.route.reclassifyAuthorization(
                        before, children.authorizationState(), completedRequest.status);
            }
        } else if (payload instanceof OrmPayload orm && children != null) {
            OrmState before = children.ormState();
            children.orm(orm);
            if (completedRequest != null) {
                completedRequest.route.adjustOrm(before, children.ormState());
            }
        } else if (payload instanceof AiPayload ai && children != null) {
            long tokens = aiTokens(ai);
            children.aiTokens += tokens;
            if (completedRequest != null) {
                completedRequest.route.aiTokens += tokens;
            }
        }
    }

    private static long aiTokens(AiPayload ai) {
        return Math.max(0, ai.inputTokens() == null ? 0 : ai.inputTokens())
                + Math.max(0, ai.outputTokens() == null ? 0 : ai.outputTokens());
    }

    /**
     * Counts the edges {@code event} adds from the execution that owns it, or holds them until that execution
     * completes, and, when {@code event} completes an execution, counts the edges its earlier events held.
     */
    private void observeEdges(RuntimeEvent event, String routeLabel) {
        ObservedEdges.Execution execution = ObservedEdges.execution(event, http -> routeLabel);
        if (execution != null) {
            String key = ObservedEdges.executionKey(event, execution);
            executions.put(key, execution);
            PendingEdges held = pendingEdges.remove(key);
            if (held != null) {
                held.targets.forEach((target, count) -> count(execution.to(target), count));
            }
        }
        List<ObservedEdges.Target> targets = ObservedEdges.targets(event);
        if (ObservedEdges.ownedByTrace(event)) {
            rememberTraceAiCall(TraceAiCall.of(event, targets));
            return;
        }
        if (targets.isEmpty()) {
            return;
        }
        String owner = ObservedEdges.ownerKey(event);
        ObservedEdges.Execution completed = owner == null ? null : executions.get(owner);
        if (completed == null && event.requestId() != null) {
            CompletedRequest request = this.completed.get(event.requestId());
            completed = request == null ? null : request.execution;
        }
        long at = event.epochMillis();
        if (completed != null) {
            for (ObservedEdges.Target target : targets) {
                EdgeCount observed = new EdgeCount(at);
                count(completed.to(target), observed);
            }
        } else if (owner != null) {
            PendingEdges held = pendingEdges.get(owner);
            if (held == null) {
                if (pendingEdges.size() >= MAX_PENDING_REQUESTS) {
                    Iterator<String> oldest = pendingEdges.keySet().iterator();
                    oldest.next();
                    oldest.remove();
                }
                held = new PendingEdges();
                pendingEdges.put(owner, held);
            }
            for (ObservedEdges.Target target : targets) {
                held.add(target, at);
            }
        }
    }

    private void rememberTraceAiCall(TraceAiCall call) {
        if (traceAiCalls.size() >= MAX_PENDING_REQUESTS) {
            TraceAiCall oldest = traceAiCalls.removeFirst();
            released(oldest);
            settle(oldest);
        }
        traceAiCalls.addLast(call);
        heldTraceAiCalls.merge(call.traceId, 1, Integer::sum);
    }

    private void released(TraceAiCall call) {
        heldTraceAiCalls.computeIfPresent(call.traceId, (trace, held) -> held > 1 ? held - 1 : null);
    }

    /**
     * Settles every held trace-only AI edge of {@code traceId}, while the completed requests of that trace are still
     * known, before one of them leaves the bounded ledger.
     */
    private void settleHeld(String traceId) {
        if (!heldTraceAiCalls.containsKey(traceId)) {
            return;
        }
        heldTraceAiCalls.remove(traceId);
        for (Iterator<TraceAiCall> held = traceAiCalls.iterator(); held.hasNext(); ) {
            TraceAiCall call = held.next();
            if (call.traceId.equals(traceId)) {
                held.remove();
                settle(call);
            }
        }
    }

    /**
     * Counts a held trace-only AI edge when it leaves the bounded buffer or its trace's owners are about to expire: under
     * the one request whose window contains it, retractable while its claim is kept; as an unattributable call when
     * attribution for its trace expired or several of its requests span it; or as unowned when no request of its trace
     * spans it.
     */
    private void settle(TraceAiCall call) {
        CompletedRequest request = traceExpired(call) ? null : ownerOf(call);
        if (request != null) {
            List<EdgeRef> edges = new ArrayList<>(call.targets.size());
            for (ObservedEdges.Target target : call.targets) {
                edges.add(request.execution.to(target));
            }
            rememberClaim(call.traceId, new SettledClaim(request.requestId, request.route, call, edges));
        } else if (unowned(call)) {
            traceAiUnowned++;
            rememberUnowned(call);
        } else {
            traceAiAttributionExpiry++;
        }
    }

    private void rememberUnowned(TraceAiCall call) {
        unownedCalls.computeIfAbsent(call.traceId, trace -> new ArrayList<>(1)).add(call);
        unownedCallCount++;
        while (unownedCallCount > MAX_PENDING_REQUESTS) {
            // The oldest trace's calls stay counted as unowned for good.
            Iterator<List<TraceAiCall>> oldest = unownedCalls.values().iterator();
            unownedCallCount -= oldest.next().size();
            oldest.remove();
        }
    }

    /**
     * Settles again, now under {@code http}'s request, the kept unowned trace-only AI edges of its trace that its time
     * span contains, since that request arrived after they left the bounded buffer.
     */
    private void reclaimUnowned(RuntimeEvent http) {
        List<TraceAiCall> unowned = unownedCalls.get(http.traceId());
        if (unowned == null) {
            return;
        }
        List<TraceAiCall> reclaimed = new ArrayList<>();
        for (Iterator<TraceAiCall> kept = unowned.iterator(); kept.hasNext(); ) {
            TraceAiCall call = kept.next();
            if (AiCallOwners.windowContains(http, call.at)) {
                kept.remove();
                unownedCallCount--;
                traceAiUnowned--;
                reclaimed.add(call);
            }
        }
        if (unowned.isEmpty()) {
            unownedCalls.remove(http.traceId());
        }
        reclaimed.forEach(this::settle);
    }

    /** Whether no request of {@code call}'s trace spans it, while attribution for that trace is still known. */
    private boolean unowned(TraceAiCall call) {
        return !traceExpired(call) && aiCallOwners.unowned(call.traceId, call.at);
    }

    private void rememberClaim(String traceId, SettledClaim claim) {
        settledClaims.computeIfAbsent(traceId, trace -> new ArrayList<>(1)).add(claim);
        settledClaimCount++;
        while (settledClaimCount > MAX_PENDING_REQUESTS) {
            Iterator<List<SettledClaim>> oldest = settledClaims.values().iterator();
            List<SettledClaim> finalClaims = oldest.next();
            oldest.remove();
            settledClaimCount -= finalClaims.size();
            for (SettledClaim finalClaim : finalClaims) {
                finalClaim.route.addAi(finalClaim.call.nanos, finalClaim.call.tokens);
                for (EdgeRef edge : finalClaim.edges) {
                    count(edge, new EdgeCount(finalClaim.call.at));
                }
            }
        }
    }

    /**
     * Retracts every kept claim of a settled trace-only AI edge that the time span of {@code http}, another request of
     * the same trace, also contains, since which of the two made that call is then unknown.
     */
    private void retractClaimsContaining(RuntimeEvent http) {
        List<SettledClaim> claims = settledClaims.get(http.traceId());
        if (claims == null) {
            return;
        }
        for (Iterator<SettledClaim> kept = claims.iterator(); kept.hasNext(); ) {
            SettledClaim claim = kept.next();
            if (!claim.requestId.equals(http.requestId()) && AiCallOwners.windowContains(http, claim.call.at)) {
                kept.remove();
                settledClaimCount--;
                traceAiAttributionExpiry++;
            }
        }
        if (claims.isEmpty()) {
            settledClaims.remove(http.traceId());
        }
    }

    private CompletedRequest ownerOf(TraceAiCall call) {
        String owner = aiCallOwners.ownerOf(call.traceId, call.at);
        CompletedRequest request = owner == null ? null : completed.get(owner);
        return request == null || request.execution == null ? null : request;
    }

    private void count(EdgeRef edge, EdgeCount observed) {
        EdgeCount count = edges.get(edge);
        if (count != null) {
            count.merge(observed);
        } else if (edges.size() < MAX_EDGES) {
            edges.put(edge, observed.copy());
        } else {
            edgeOverflow += observed.count;
        }
    }

    /** Adds a collection's pause to the routes of the requests already folded that it completed during. */
    private void collected(GcPayload gc, long pauseNanos, long epochMillis) {
        if ((clearBoundary.clears() <= 0 || epochMillis > clearBoundary.epochMillis())
                && (runReadyAtEpochMillis == null || epochMillis >= runReadyAtEpochMillis)) {
            recordJvmGcFact(gc, pauseNanos, epochMillis);
        }
        if (!gc.pause() || gc.collector() == null) {
            return;
        }
        String key = collectionKey(gc.collector(), gc.gcId());
        recentPauses.put(key, pauseNanos);
        List<String> labels = awaitedPauses.remove(key);
        if (labels != null) {
            for (String label : labels) {
                routes.get(label).gcPauseNanos += pauseNanos;
            }
        }
    }

    private void recordJvmGcFact(GcPayload gc, long durationNanos, long epochMillis) {
        lastRecordedGcEpochMillis = Math.max(lastRecordedGcEpochMillis, epochMillis);
        var classifier = gcOriginClassifier;
        WorkloadWindowQualifier.GcOrigin origin = classifier != null
                ? WorkloadWindowQualifier.classifyGc(gc, classifier)
                : WorkloadWindowQualifier.classifyGc(gc);
        if (origin == WorkloadWindowQualifier.GcOrigin.DIAGNOSTIC) {
            diagnosticGcCount++;
            return;
        }
        if (origin == WorkloadWindowQualifier.GcOrigin.UNKNOWN) {
            unknownOriginGcCount++;
        }
        if (gc.heapBeforeBytes() >= 0) {
            peakHeapUsedBytes = Math.max(peakHeapUsedBytes, gc.heapBeforeBytes());
        }
        if (gc.heapAfterBytes() >= 0) {
            peakHeapUsedBytes = Math.max(peakHeapUsedBytes, gc.heapAfterBytes());
        }
        if (WorkloadWindowQualifier.isMajorOrOldGenReclaimingGc(gc)) {
            peakPostGcHeapBytes = Math.max(peakPostGcHeapBytes, gc.heapAfterBytes());
        }
        if (gc.pause()) {
            stwGcPauseCount++;
            stwGcPauseTotalNanos = stwGcPauseTotalNanos > Long.MAX_VALUE - durationNanos
                    ? Long.MAX_VALUE
                    : stwGcPauseTotalNanos + durationNanos;
            stwGcPauseMaxNanos = Math.max(stwGcPauseMaxNanos, durationNanos);
        } else {
            concurrentGcCycleCount++;
            concurrentGcCycleTotalNanos = concurrentGcCycleTotalNanos > Long.MAX_VALUE - durationNanos
                    ? Long.MAX_VALUE
                    : concurrentGcCycleTotalNanos + durationNanos;
        }
    }

    /**
     * Adds the pauses of the collections a request's segments saw complete to its route: now for the collections whose
     * events already arrived, and when they arrive for the others.
     */
    private void joinPauses(ResourceUsage usage, String label, Route route) {
        int joined = 0;
        for (GcPauseRange range : usage.gcPauseRanges()) {
            for (long id = range.afterId() + 1; id <= range.lastId(); id++) {
                if (joined++ >= MAX_JOINED_COLLECTIONS_PER_REQUEST) {
                    return;
                }
                String key = collectionKey(range.collector(), id);
                Long pauseNanos = recentPauses.get(key);
                if (pauseNanos != null) {
                    route.gcPauseNanos += pauseNanos;
                } else {
                    awaitedPauses
                            .computeIfAbsent(key, ignored -> new ArrayList<>(1))
                            .add(label);
                }
            }
        }
    }

    private static String collectionKey(String collector, long id) {
        return collector + '#' + id;
    }

    /** A map that keeps its {@code max} most recently inserted entries. */
    private static <V> Map<String, V> bounded(int max) {
        return new LinkedHashMap<>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > max;
            }
        };
    }

    /**
     * Records a completed routine HTTP request whose child events were skipped by rate-adaptive sampling, updating
     * whole-run route counts, status shares, and latency histograms without allocating a {@link RuntimeEvent}, while
     * draining any anomaly-rescued child events captured under {@code requestId}.
     */
    public void recordUnsampledHttp(
            String method,
            String path,
            String routeTemplate,
            String operation,
            int status,
            long epochMillis,
            long durationNanos,
            String requestId) {
        String label = routeOf(method, path, routeTemplate, operation);
        synchronized (this) {
            if (clearBoundary.clears() > 0 && (epochMillis <= clearBoundary.epochMillis() || durationNanos < 0)) {
                long[] positive = crossingRoutes.get(label);
                positive[0]++;
                if (status >= 500) {
                    positive[1]++;
                    failedRequests++;
                }
                if (requestId != null) {
                    String owner = "request:" + requestId;
                    crossingOwners.put(owner, Boolean.TRUE);
                    pendingEdges.remove(owner);
                    executions.remove(owner);
                    pending.remove(requestId);
                }
                return;
            }
            unsampledRequests++;
            windowUnsampledRequests++;
            firstEpochMillis = Math.min(firstEpochMillis, epochMillis);
            lastEpochMillis = Math.max(lastEpochMillis, epochMillis);
            if (epochMillis >= 0) {
                httpFirstEpochMillis = Math.min(httpFirstEpochMillis, epochMillis);
                httpLastEpochMillis = Math.max(httpLastEpochMillis, epochMillis);
            }
            int httpOrdinal = JournalSource.HTTP.ordinal();
            runCounts[httpOrdinal]++;
            runNanos[httpOrdinal] += Math.max(0, durationNanos);
            if (status >= 500) {
                failedRequests++;
            }
            Route route = routes.get(label);
            route.addUnsampled(requestId, Math.max(0, durationNanos), status);
            if (requestId != null) {
                if (!pending.isEmpty()) {
                    PendingRequest rescued = pending.remove(requestId);
                    if (rescued != null) {
                        route.fold(rescued, label, status, this);
                    }
                }
                if (!pendingEdges.isEmpty()) {
                    PendingEdges heldEdges = pendingEdges.remove("request:" + requestId);
                    if (heldEdges != null) {
                        ObservedEdges.Execution exec = new ObservedEdges.Execution(
                                io.github.jdubois.bootui.engine.model.NodeType.ROUTE, label);
                        heldEdges.targets.forEach((target, count) -> count(exec.to(target), count));
                    }
                }
            }
        }
    }

    /** The route label of a request, such as {@code GET /api/orders/{id}}, as HTTP route rankings name it. */
    private String routeOf(HttpPayload http) {
        return routeOf(http.method(), http.path(), http.routeTemplate(), http.operation());
    }

    private String routeOf(String method, String path, String routeTemplate, String operation) {
        RouteTemplateResolver declared;
        try {
            declared = declaredRoutes.get();
        } catch (RuntimeException ex) {
            declared = RouteTemplateResolver.empty();
        }
        return RouteLabel.of(method, path, routeTemplate, operation, declared).id();
    }

    private PendingRequest pendingFor(String requestId) {
        if (requestId == null) {
            return null;
        }
        PendingRequest children = pending.get(requestId);
        if (children == null) {
            if (pending.size() >= MAX_PENDING_REQUESTS) {
                Iterator<String> oldest = pending.keySet().iterator();
                oldest.next();
                oldest.remove();
                unattributedRequests++;
            }
            children = new PendingRequest();
            pending.put(requestId, children);
        }
        return children;
    }

    private void rememberCompleted(String requestId, CompletedRequest request) {
        CompletedRequest previous = completed.put(requestId, request);
        if (previous != null || completed.size() <= MAX_PENDING_REQUESTS) {
            return;
        }
        Iterator<Map.Entry<String, CompletedRequest>> oldest =
                completed.entrySet().iterator();
        Map.Entry<String, CompletedRequest> expired = oldest.next();
        CompletedRequest value = expired.getValue();
        if (value.traceId != null) {
            settleHeld(value.traceId);
        }
        oldest.remove();
        completedAttributionExpiry++;
        rememberExpiredRequest(expired.getKey());
        if (value.traceId != null) {
            aiCallOwners.forget(expired.getKey(), value.traceId);
            rememberExpiredTrace(value.traceId);
        }
    }

    private void rememberExpiredRequest(String requestId) {
        expiredRequestIds.put(requestId, Boolean.TRUE);
        if (expiredRequestIds.size() > MAX_PENDING_REQUESTS) {
            Iterator<String> oldest = expiredRequestIds.keySet().iterator();
            oldest.next();
            oldest.remove();
            attributionTombstoneOverflow++;
        }
    }

    private void rememberExpiredTrace(String traceId) {
        expiredTraces.put(traceId, Boolean.TRUE);
        if (expiredTraces.size() > MAX_PENDING_REQUESTS) {
            Iterator<String> oldest = expiredTraces.keySet().iterator();
            oldest.next();
            oldest.remove();
            attributionTombstoneOverflow++;
        }
    }

    private boolean traceExpired(TraceAiCall call) {
        return expiredTraces.containsKey(call.traceId);
    }

    private PendingRequest executionChildren(String id) {
        if (id == null
                || ExecutionIds.isAsync(id)
                || id.startsWith("task-")
                || completedExecutions.containsKey(id)
                || expiredExecutionIds.containsKey(id)) {
            return null;
        }
        PendingRequest children = pendingExecutions.get(id);
        if (children == null) {
            if (pendingExecutions.size() >= MAX_PENDING_REQUESTS) {
                Iterator<String> oldest = pendingExecutions.keySet().iterator();
                oldest.next();
                oldest.remove();
                unattributedExecutions++;
            }
            children = new PendingRequest();
            pendingExecutions.put(id, children);
        }
        return children;
    }

    private void rememberCompletedExecution(String id, Route route) {
        if (!completedExecutions.containsKey(id) && completedExecutions.size() >= MAX_PENDING_REQUESTS) {
            Iterator<String> oldest = completedExecutions.keySet().iterator();
            String expired = oldest.next();
            oldest.remove();
            expiredExecutionIds.put(expired, Boolean.TRUE);
            if (expiredExecutionIds.size() > MAX_PENDING_REQUESTS) {
                Iterator<String> expiredOldest = expiredExecutionIds.keySet().iterator();
                expiredOldest.next();
                expiredOldest.remove();
            }
        }
        completedExecutions.put(id, route);
    }

    /**
     * What the run recorded when it started, from its first {@link LifecyclePayload#RUN_STARTED} event, or {@code null}
     * before it. <b>Clear recording</b> keeps it, as it describes the run rather than its activity.
     */
    public synchronized RunStart runStart() {
        return runStart;
    }

    /**
     * When this run's application was ready, in epoch milliseconds, from its {@link LifecyclePayload#RUN_STARTED}
     * event, or {@code null} before it, or when the {@code lifecycle} source is off. Code Inventory tells startup from
     * later with it ({@code docs/PLAN-v2.md} §5.15).
     */
    public synchronized Long runReadyAtEpochMillis() {
        return runReadyAtEpochMillis;
    }

    /** The run's resource track and CPU ledger (§5.11), which the resource sampler fills. */
    public ResourceTrack resourceTrack() {
        return resourceTrack;
    }

    /**
     * Drops every aggregate when the journal clears its recording, in step with it, so no batch processed before the
     * clear is counted after it.
     */
    @Override
    public synchronized void onMemoryOffload() {
        reset();
        windowMissed = Map.of();
        completenessVerified = journal != null && journal.notifies(this);
        clearBoundary = journal == null
                ? new RuntimeJournal.ClearBoundary(clearBoundary.clears() + 1, System.currentTimeMillis(), Map.of())
                : journal.clearBoundary();
    }

    /** Drops every aggregate, for <b>Clear recording</b>. */
    public synchronized void clear() {
        reset();
        completenessVerified = false;
        clearBoundary =
                new RuntimeJournal.ClearBoundary(clearBoundary.clears() + 1, System.currentTimeMillis(), Map.of());
    }

    private void reset() {
        resourceTrack.clear();
        executionStats.clear();
        executionSources.clear();
        pendingExecutions.clear();
        completedExecutions.clear();
        expiredExecutionIds.clear();
        unattributedExecutions = 0;
        exceptionGroupAttributions = 0;
        routes.clear();
        statements.clear();
        exceptionGroups.clear();
        transactionalMethods.clear();
        threadFamilies.clear();
        pending.clear();
        completed.clear();
        expiredRequestIds.clear();
        expiredTraces.clear();
        aiCallOwners.clear();
        traceAiCalls.clear();
        heldTraceAiCalls.clear();
        settledClaims.clear();
        unownedCalls.clear();
        unownedCallCount = 0;
        settledClaimCount = 0;
        recentPauses.clear();
        awaitedPauses.clear();
        edges.clear();
        pendingEdges.clear();
        executions.clear();
        edgeOverflow = 0;
        completedAttributionExpiry = 0;
        lateAttributionExpiry = 0;
        attributionTombstoneOverflow = 0;
        traceAiAttributionExpiry = 0;
        traceAiUnowned = 0;
        Arrays.fill(runCounts, 0);
        Arrays.fill(processedForCompleteness, 0);
        windowSqlPreparations = 0;
        windowSqlUnknown = 0;
        windowSqlUnscopedExecutions = 0;
        windowUnsampledRequests = 0;
        Arrays.fill(runNanos, 0);
        firstEpochMillis = Long.MAX_VALUE;
        lastEpochMillis = Long.MIN_VALUE;
        failedRequests = 0;
        unattributedRequests = 0;
        crossingRoutes.clear();
        crossingExecutions.clear();
        crossingOwners.clear();
        Arrays.fill(windowFailedAggregations, 0);
        resetJvmGcCounters();
        httpFirstEpochMillis = Long.MAX_VALUE;
        httpLastEpochMillis = Long.MIN_VALUE;
    }

    private void resetJvmGcCounters() {
        stwGcPauseCount = 0;
        stwGcPauseTotalNanos = 0;
        stwGcPauseMaxNanos = -1L;
        concurrentGcCycleCount = 0;
        concurrentGcCycleTotalNanos = 0;
        diagnosticGcCount = 0;
        unknownOriginGcCount = 0;
        peakPostGcHeapBytes = -1L;
        peakHeapUsedBytes = -1L;
        lastRecordedGcEpochMillis = Long.MIN_VALUE;
    }

    /**
     * The route labels of the requests this run completed, such as {@code GET /api/orders/{id}}, without copying their
     * statistics, and whether more routes were seen than {@value #MAX_ROUTES} kept.
     */
    public synchronized RouteLabels routeLabels() {
        Set<String> labels = new LinkedHashSet<>(routes.entries().keySet());
        labels.addAll(crossingRoutes.entries().keySet());
        String incomplete = !completenessVerified
                        || windowMissed.getOrDefault(JournalSource.HTTP, 0L) > 0
                        || windowFailedAggregations[JournalSource.HTTP.ordinal()] > 0
                ? "HTTP aggregate completeness is unknown, so absent declared routes cannot be classified as not exercised."
                : null;
        return new RouteLabels(
                Set.copyOf(labels), routes.overflowed() > 0 || crossingRoutes.overflowed() > 0, incomplete);
    }

    /**
     * The route labels of a run.
     *
     * @param labels the labels kept
     * @param overflowed whether some routes were not kept
     * @param incompleteReason why aggregate capture cannot prove absence, or {@code null}
     */
    public record RouteLabels(Set<String> labels, boolean overflowed, String incompleteReason) {
        public RouteLabels(Set<String> labels, boolean overflowed) {
            this(labels, overflowed, null);
        }
    }

    /** An immutable copy of every aggregate. */
    public synchronized AggregatesSnapshot snapshot() {
        List<StatementStats> statementStats = new ArrayList<>();
        statements.entries().forEach((key, statement) -> statementStats.add(statement.stats(key)));
        List<ExceptionGroupStats> groupStats = new ArrayList<>();
        exceptionGroups.entries().forEach((key, group) -> groupStats.add(group.stats(key)));
        List<TransactionalMethodStats> methodStats = new ArrayList<>();
        transactionalMethods.entries().forEach((key, method) -> methodStats.add(method.stats(key)));
        List<ThreadFamilyStats> familyStats = new ArrayList<>();
        threadFamilies.entries().forEach((key, family) -> familyStats.add(family.stats(key)));
        RunStats run = new RunStats(
                bySource(runCounts),
                bySource(runNanos),
                firstEpochMillis == Long.MAX_VALUE ? null : firstEpochMillis,
                lastEpochMillis == Long.MIN_VALUE ? null : lastEpochMillis,
                runCounts[JournalSource.HTTP.ordinal()],
                failedRequests,
                unattributedRequests,
                pending.size());
        Map<String, Long> overflowed = new LinkedHashMap<>();
        overflowed.put("routes", routes.overflowed());
        overflowed.put("statements", statements.overflowed());
        overflowed.put("exceptionGroups", exceptionGroups.overflowed());
        overflowed.put(EXCEPTION_GROUP_ATTRIBUTIONS, exceptionGroupAttributions);
        overflowed.put("transactionalMethods", transactionalMethods.overflowed());
        overflowed.put("threadFamilies", threadFamilies.overflowed());
        overflowed.put(COMPLETED_REQUEST_ATTRIBUTIONS, completedAttributionExpiry);
        overflowed.put(LATE_REQUEST_ATTRIBUTIONS, lateAttributionExpiry);
        overflowed.put(ATTRIBUTION_TOMBSTONES, attributionTombstoneOverflow);
        LinkedHashMap<EdgeRef, EdgeCount> projectedEdges = new LinkedHashMap<>();
        edges.forEach((edge, count) -> projectedEdges.put(edge, count.copy()));
        long projectedEdgeOverflow = edgeOverflow;
        long projectedTraceExpiry = traceAiAttributionExpiry;
        long projectedUnowned = traceAiUnowned;
        Map<Route, AiRouteProjection> projectedAi = new HashMap<>();
        // In the order they will be counted: settled claims, then the held edges that settle after them.
        for (List<SettledClaim> claims : settledClaims.values()) {
            for (SettledClaim claim : claims) {
                projectedAi
                        .computeIfAbsent(claim.route, ignored -> new AiRouteProjection())
                        .add(claim.call);
                for (EdgeRef edge : claim.edges) {
                    if (!project(projectedEdges, edge, claim.call.at)) {
                        projectedEdgeOverflow++;
                    }
                }
            }
        }
        for (TraceAiCall traceCall : traceAiCalls) {
            if (traceExpired(traceCall)) {
                projectedTraceExpiry++;
                continue;
            }
            CompletedRequest request = ownerOf(traceCall);
            if (request == null) {
                if (unowned(traceCall)) {
                    projectedUnowned++;
                } else {
                    projectedTraceExpiry++;
                }
            } else {
                projectedAi
                        .computeIfAbsent(request.route, ignored -> new AiRouteProjection())
                        .add(traceCall);
                for (ObservedEdges.Target target : traceCall.targets) {
                    if (!project(projectedEdges, request.execution.to(target), traceCall.at)) {
                        projectedEdgeOverflow++;
                    }
                }
            }
        }
        List<RouteStats> routeStats = new ArrayList<>();
        routes.entries().forEach((key, route) -> {
            RouteStats stats = route.stats(key, projectedAi.get(route));
            routeStats.add(stats);
            long unsampledOnRoute = stats.requests() - stats.sampledRequests();
            if (unsampledOnRoute > 0) {
                overflowed.put(JournalCompleteness.UNSAMPLED_ROUTE + key, unsampledOnRoute);
            }
        });
        overflowed.put(TRACE_AI_ATTRIBUTIONS, projectedTraceExpiry);
        overflowed.put(TRACE_AI_UNOWNED, projectedUnowned);
        overflowed.put(EDGES, projectedEdgeOverflow);
        overflowed.put("executions", executionStats.overflowed());
        overflowed.put("unattributedExecutions", unattributedExecutions);
        overflowed.put(OPEN_EXECUTIONS, (long) pendingExecutions.size());
        if (journal != null && completenessVerified) {
            overflowed.put(JournalCompleteness.SQL_PROVENANCE, 1L);
            overflowed.put(JournalCompleteness.SQL_PREPARATIONS, sqlPreparations);
            overflowed.put(JournalCompleteness.SQL_UNKNOWN, sqlUnknown);
            overflowed.put(JournalCompleteness.SQL_WINDOW_PREPARATIONS, windowSqlPreparations);
            overflowed.put(JournalCompleteness.SQL_WINDOW_UNKNOWN, windowSqlUnknown);
            overflowed.put(JournalCompleteness.SQL_UNSCOPED, sqlUnscopedExecutions);
            overflowed.put(JournalCompleteness.SQL_WINDOW_UNSCOPED, windowSqlUnscopedExecutions);
            SqlCaptureScopes.Snapshot scope = journal.sqlCaptureScope();
            overflowed.put(JournalCompleteness.SQL_SCOPE_INCOMPLETE, scope.incomplete() ? 1L : 0L);
            String executions = scope.fingerprint(true);
            String preparations = scope.fingerprint(false);
            if (executions != null) {
                overflowed.put(JournalCompleteness.SQL_EXECUTION_SOURCE + executions, 1L);
            }
            if (preparations != null) {
                overflowed.put(JournalCompleteness.SQL_PREPARATION_SOURCE + preparations, 1L);
            }
            overflowed.put(
                    JournalCompleteness.SQL_EXECUTION_COVERAGE,
                    !scope.executions().isEmpty()
                                    && scope.preparations().isEmpty()
                                    && !scope.incomplete()
                                    && sqlPreparations == 0
                                    && sqlUnknown == 0
                                    && sqlUnscopedExecutions == 0
                            ? 1L
                            : 0L);
            overflowed.put(JournalCompleteness.VERIFIED, 1L);
            overflowed.put(JournalCompleteness.CLEARS, clearBoundary.clears());
            overflowed.put(JournalCompleteness.CLEAR_AT, clearBoundary.epochMillis());
            if (unsampledRequests > 0) {
                overflowed.put(JournalCompleteness.UNSAMPLED_REQUESTS, unsampledRequests);
            }
            if (windowUnsampledRequests > 0) {
                overflowed.put(JournalCompleteness.WINDOW_UNSAMPLED_REQUESTS, windowUnsampledRequests);
            }
            Map<JournalSource, Long> drops = journal.droppedCounts();
            for (JournalSource source : JournalSource.values()) {
                if (journal.records(source)) {
                    overflowed.put(JournalCompleteness.SOURCE + source.propertyName(), 1L);
                }
                long count = drops.getOrDefault(source, 0L);
                if (count > 0) {
                    overflowed.put(JournalCompleteness.DROPPED + source.propertyName(), count);
                }
                long window = count - clearBoundary.dropped().getOrDefault(source, 0L);
                if (window > 0) {
                    overflowed.put(JournalCompleteness.WINDOW_DROPPED + source.propertyName(), window);
                }
                long missed = missedBeforeBinding.getOrDefault(source, 0L);
                if (missed > 0) {
                    overflowed.put(JournalCompleteness.MISSED + source.propertyName(), missed);
                }
                long missedWindow = windowMissed.getOrDefault(source, 0L);
                if (missedWindow > 0) {
                    overflowed.put(JournalCompleteness.WINDOW_MISSED + source.propertyName(), missedWindow);
                }
                if (failedAggregations[source.ordinal()] > 0) {
                    overflowed.put(
                            JournalCompleteness.FAILED + source.propertyName(), failedAggregations[source.ordinal()]);
                }
                if (windowFailedAggregations[source.ordinal()] > 0) {
                    overflowed.put(
                            JournalCompleteness.WINDOW_FAILED + source.propertyName(),
                            windowFailedAggregations[source.ordinal()]);
                }
            }
        }
        crossingRoutes.entries().forEach((label, counts) -> {
            overflowed.put(JournalCompleteness.CROSSING_ROUTE + label, counts[0]);
            overflowed.put(JournalCompleteness.CROSSING_ERRORS + label, counts[1]);
        });
        crossingExecutions
                .entries()
                .forEach((label, counts) -> overflowed.put(JournalCompleteness.CROSSING_EXECUTION + label, counts[0]));
        long crossingOverflow = crossingRoutes.overflowed() + crossingExecutions.overflowed();
        if (crossingOverflow > 0) {
            overflowed.put(JournalCompleteness.CROSSING_OVERFLOW, crossingOverflow);
        }
        List<ExecutionStats> work = new ArrayList<>();
        executionStats
                .entries()
                .forEach((key, value) -> work.add(new ExecutionStats(executionSources.get(key), value.stats(key))));
        List<ObservedEdge> edgeStats = new ArrayList<>(projectedEdges.size());
        projectedEdges.forEach(
                (edge, count) -> edgeStats.add(new ObservedEdge(edge, count.count, count.first, count.last)));
        return new AggregatesSnapshot(
                routeStats,
                statementStats,
                groupStats,
                methodStats,
                familyStats,
                edgeStats,
                run,
                overflowed,
                work,
                true);
    }

    /** Adds one observation of {@code edge} to {@code projected}, and whether it was kept rather than overflowed. */
    private static boolean project(Map<EdgeRef, EdgeCount> projected, EdgeRef edge, long at) {
        EdgeCount count = projected.get(edge);
        if (count != null) {
            count.merge(new EdgeCount(at));
            return true;
        }
        if (projected.size() < MAX_EDGES) {
            projected.put(edge, new EdgeCount(at));
            return true;
        }
        return false;
    }

    private static Map<JournalSource, Long> bySource(long[] values) {
        Map<JournalSource, Long> map = new EnumMap<>(JournalSource.class);
        for (JournalSource source : JournalSource.values()) {
            if (values[source.ordinal()] != 0) {
                map.put(source, values[source.ordinal()]);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** An edge's observations: how many, and the first and last. */
    private static final class EdgeCount {

        private long count;
        private long first;
        private long last;

        EdgeCount(long at) {
            this(1, at, at);
        }

        private EdgeCount(long count, long first, long last) {
            this.count = count;
            this.first = first;
            this.last = last;
        }

        void merge(EdgeCount other) {
            count += other.count;
            first = Math.min(first, other.first);
            last = Math.max(last, other.last);
        }

        EdgeCount copy() {
            return new EdgeCount(count, first, last);
        }
    }

    /** The edges of an execution's events that arrived before it completed. */
    private final class PendingEdges {

        private final Map<ObservedEdges.Target, EdgeCount> targets = new LinkedHashMap<>();

        void add(ObservedEdges.Target target, long at) {
            EdgeCount count = targets.get(target);
            if (count != null) {
                count.merge(new EdgeCount(at));
            } else if (targets.size() < MAX_EDGES_PER_EXECUTION) {
                targets.put(target, new EdgeCount(at));
            } else {
                edgeOverflow++;
            }
        }
    }

    private record TraceAiCall(String traceId, long at, long nanos, long tokens, List<ObservedEdges.Target> targets) {

        static TraceAiCall of(RuntimeEvent event, List<ObservedEdges.Target> targets) {
            AiPayload ai = (AiPayload) event.payload();
            return new TraceAiCall(
                    event.traceId(),
                    event.epochMillis(),
                    Math.max(0, event.durationNanos()),
                    aiTokens(ai),
                    List.copyOf(targets));
        }
    }

    /** A held trace-only AI call settled under the request that owned it. */
    private record SettledClaim(String requestId, Route route, TraceAiCall call, List<EdgeRef> edges) {

        private SettledClaim {
            edges = List.copyOf(edges);
        }
    }

    private static final class AiRouteProjection {

        private long calls;
        private long nanos;
        private long tokens;

        void add(TraceAiCall call) {
            calls++;
            nanos += call.nanos;
            tokens += call.tokens;
        }
    }

    private record CompletedRequest(
            String requestId,
            Route route,
            String label,
            int status,
            String traceId,
            PendingRequest children,
            ObservedEdges.Execution execution) {}

    private record AuthorizationState(String authentication, boolean denied) {}

    private record OrmState(
            int sessions, long flushes, long autoFlushes, long nanos, boolean entitiesMeasured, long entities) {}

    private static final class PendingRequest {

        private final long[] counts = new long[SOURCES];
        private final long[] nanos = new long[SOURCES];
        private final Map<String, Long> statements = new LinkedHashMap<>();
        private final Set<String> exceptionGroups = new LinkedHashSet<>();
        private long connectionWaitNanos;
        private long cacheMisses;
        private long aiTokens;
        private int ormSessions;
        private long ormFlushes;
        private long ormAutoFlushes;
        private long ormNanos;
        private int ormEntities = -1;
        private String authentication;
        private boolean requestDecided;
        private boolean denied;

        void add(RuntimeEvent event) {
            counts[event.source().ordinal()]++;
            nanos[event.source().ordinal()] += Math.max(0, event.durationNanos());
        }

        /** The request's own decision names its authentication; a method's does only when the request has none. */
        void authorization(AuthorizationPayload decision) {
            if (!decision.granted()) {
                denied = true;
            }
            if (decision.request() && !requestDecided) {
                authentication = decision.authentication();
                requestDecided = true;
            } else if (authentication == null) {
                authentication = decision.authentication();
            }
        }

        /** One Hibernate session of the request (M4-9). */
        void orm(OrmPayload orm) {
            ormSessions++;
            ormFlushes += orm.flushes();
            ormAutoFlushes += orm.partialFlushes();
            ormNanos += orm.hibernateNanos() + Math.max(0, orm.statementNanos());
            ormEntities = Math.max(ormEntities, orm.entitiesInContext());
        }

        /** Counts {@code fingerprint} and returns the key it was counted under. */
        String statement(String fingerprint) {
            String key = statements.containsKey(fingerprint) || statements.size() < MAX_FINGERPRINTS_PER_REQUEST
                    ? fingerprint
                    : CappedMap.OTHER;
            statements.merge(key, 1L, Long::sum);
            return key;
        }

        boolean exceptionGroup(String groupId) {
            if (exceptionGroups.size() < MAX_GROUPS_PER_REQUEST) {
                return exceptionGroups.add(groupId);
            }
            return false;
        }

        AuthorizationState authorizationState() {
            return new AuthorizationState(authentication, denied);
        }

        OrmState ormState() {
            return new OrmState(
                    ormSessions, ormFlushes, ormAutoFlushes, ormNanos, ormEntities >= 0, Math.max(0, ormEntities));
        }
    }

    private static final class Route {

        private long samples;
        private long sampledSamples;
        private String firstRequestId;
        private final LatencyHistogram latency = new LatencyHistogram();
        private final LatencyHistogram warmLatency = new LatencyHistogram();
        private final long[] statusClasses = new long[5];
        private final long[] childCounts = new long[SOURCES];
        private final long[] childNanos = new long[SOURCES];
        private final CappedMap<long[]> statements = new CappedMap<>(MAX_FINGERPRINTS_PER_ROUTE, () -> new long[1]);
        private long connectionWaitNanos;
        private long measuredRequests;
        private long partialRequests;
        private long unmeasuredRequests;
        private long cpuNanos;
        private long allocatedBytes;
        private final LatencyHistogram allocation = new LatencyHistogram();
        private long gcPauses;
        private long requestsWithGcPause;
        private long gcPauseNanos;
        private long cacheMisses;
        private long aiTokens;
        private long ormRequests;
        private long ormFlushes;
        private long ormAutoFlushes;
        private long ormEntityRequests;
        private long ormEntities;
        private final LatencyHistogram ormTime = new LatencyHistogram();
        private final long[] authentications = new long[4];
        private long anonymousSuccesses;
        private long deniedRequests;

        void resources(ResourceUsage usage) {
            switch (usage.availability()) {
                case AVAILABLE -> {
                    measuredRequests++;
                    cpuNanos += usage.cpuNanos();
                    allocatedBytes += usage.allocatedBytes();
                    allocation.recordValue(usage.allocatedBytes());
                }
                case PARTIAL -> partialRequests++;
                case UNAVAILABLE -> unmeasuredRequests++;
            }
            gcPauses += usage.gcPauses();
            if (usage.gcPauses() > 0) {
                requestsWithGcPause++;
            }
        }

        void add(RuntimeEvent event, int status, boolean childrenSampled) {
            // A route's first request is its cold one, which loads classes and fills caches.
            if (samples++ == 0) {
                firstRequestId = event.requestId();
            } else {
                warmLatency.recordNanos(event.durationNanos());
            }
            if (childrenSampled) {
                sampledSamples++;
            }
            latency.recordNanos(event.durationNanos());
            if (status >= 100 && status < 600) {
                statusClasses[status / 100 - 1]++;
            }
        }

        void addUnsampled(String requestId, long durationNanos, int status) {
            if (samples++ == 0) {
                firstRequestId = requestId;
            } else {
                warmLatency.recordNanos(durationNanos);
            }
            latency.recordNanos(durationNanos);
            if (status >= 100 && status < 600) {
                statusClasses[status / 100 - 1]++;
            }
        }

        void addChild(RuntimeEvent event) {
            childCounts[event.source().ordinal()]++;
            childNanos[event.source().ordinal()] += Math.max(0, event.durationNanos());
        }

        void addAi(long nanos, long tokens) {
            childCounts[JournalSource.AI.ordinal()]++;
            childNanos[JournalSource.AI.ordinal()] += nanos;
            aiTokens += tokens;
        }

        void statement(String fingerprint) {
            statements.get(fingerprint)[0]++;
        }

        void reclassifyAuthorization(AuthorizationState before, AuthorizationState after, int status) {
            if (!Objects.equals(before.authentication, after.authentication)) {
                if (before.authentication != null) {
                    int oldIndex = authenticationIndex(before.authentication);
                    authentications[oldIndex]--;
                    if (oldIndex == 0 && status >= 200 && status < 300) {
                        anonymousSuccesses--;
                    }
                }
                if (after.authentication != null) {
                    int newIndex = authenticationIndex(after.authentication);
                    authentications[newIndex]++;
                    if (newIndex == 0 && status >= 200 && status < 300) {
                        anonymousSuccesses++;
                    }
                }
            }
            if (!before.denied && after.denied) {
                deniedRequests++;
            }
        }

        void adjustOrm(OrmState before, OrmState after) {
            if (before.sessions == 0 && after.sessions > 0) {
                ormRequests++;
                ormTime.recordNanos(after.nanos);
            } else if (before.sessions > 0 && after.sessions > 0) {
                ormTime.replaceNanos(before.nanos, after.nanos);
            }
            ormFlushes += after.flushes - before.flushes;
            ormAutoFlushes += after.autoFlushes - before.autoFlushes;
            if (!before.entitiesMeasured && after.entitiesMeasured) {
                ormEntityRequests++;
                ormEntities += after.entities;
            } else if (before.entitiesMeasured && after.entitiesMeasured) {
                ormEntities += after.entities - before.entities;
            }
        }

        void fold(PendingRequest children, String label, int status, JournalAggregates aggregates) {
            for (int i = 0; i < SOURCES; i++) {
                childCounts[i] += children.counts[i];
                childNanos[i] += children.nanos[i];
            }
            connectionWaitNanos += children.connectionWaitNanos;
            cacheMisses += children.cacheMisses;
            aiTokens += children.aiTokens;
            if (children.ormSessions > 0) {
                ormRequests++;
                ormFlushes += children.ormFlushes;
                ormAutoFlushes += children.ormAutoFlushes;
                ormTime.recordNanos(children.ormNanos);
                if (children.ormEntities >= 0) {
                    ormEntityRequests++;
                    ormEntities += children.ormEntities;
                }
            }
            if (children.authentication != null) {
                int index = authenticationIndex(children.authentication);
                authentications[index]++;
                if (index == 0 && status >= 200 && status < 300) {
                    anonymousSuccesses++;
                }
            }
            if (children.denied) {
                deniedRequests++;
            }
            children.statements.forEach((fingerprint, count) -> statements.get(fingerprint)[0] += count);
            for (String groupId : children.exceptionGroups) {
                aggregates.exceptionGroups.get(groupId).routes.get(label)[0]++;
            }
        }

        RouteStats stats(String route) {
            return stats(route, null);
        }

        RouteStats stats(String route, AiRouteProjection projectedAi) {
            Map<String, Long> statementCounts = new LinkedHashMap<>();
            statements.entries().forEach((fingerprint, count) -> statementCounts.put(fingerprint, count[0]));
            long projectedCalls = projectedAi == null ? 0 : projectedAi.calls;
            long projectedNanos = projectedAi == null ? 0 : projectedAi.nanos;
            long projectedTokens = projectedAi == null ? 0 : projectedAi.tokens;
            long[] projectedChildCounts = childCounts.clone();
            long[] projectedChildNanos = childNanos.clone();
            projectedChildCounts[JournalSource.AI.ordinal()] += projectedCalls;
            projectedChildNanos[JournalSource.AI.ordinal()] += projectedNanos;
            return new RouteStats(
                    route,
                    samples,
                    List.of(statusClasses[0], statusClasses[1], statusClasses[2], statusClasses[3], statusClasses[4]),
                    latency.copy(),
                    bySource(projectedChildCounts),
                    bySource(projectedChildNanos),
                    Collections.unmodifiableMap(statementCounts),
                    connectionWaitNanos,
                    new RouteResources(
                            measuredRequests,
                            partialRequests,
                            unmeasuredRequests,
                            cpuNanos,
                            allocatedBytes,
                            gcPauses,
                            requestsWithGcPause,
                            gcPauseNanos,
                            allocation.copy()),
                    warmLatency.copy(),
                    cacheMisses,
                    aiTokens + projectedTokens,
                    new RouteAuthorization(
                            authentications[0],
                            authentications[1],
                            authentications[2],
                            authentications[3],
                            anonymousSuccesses,
                            deniedRequests),
                    new RouteOrm(
                            ormRequests, ormFlushes, ormAutoFlushes, ormEntityRequests, ormEntities, ormTime.copy()),
                    sampledSamples);
        }
    }

    private static final class Statement {

        private final LatencyHistogram latency = new LatencyHistogram();
        private final CappedMap<long[]> callSites = new CappedMap<>(MAX_CALL_SITES, () -> new long[1]);
        private long failures;

        void add(RuntimeEvent event, SqlPayload sql) {
            latency.recordNanos(event.durationNanos());
            if (sql.failed()) {
                failures++;
            }
            if (sql.callSite() != null) {
                callSites.get(sql.callSite())[0]++;
            }
        }

        StatementStats stats(String fingerprint) {
            Map<String, Long> sites = new LinkedHashMap<>();
            callSites.entries().forEach((site, count) -> sites.put(site, count[0]));
            return new StatementStats(
                    fingerprint, latency.count(), failures, latency.copy(), Collections.unmodifiableMap(sites));
        }
    }

    private static final class ExceptionGroup {

        private final CappedMap<long[]> routes = new CappedMap<>(MAX_ROUTES_PER_EXCEPTION_GROUP, () -> new long[1]);
        private long count;
        private String exceptionClass;
        private String signature;

        void add(ExceptionPayload exception) {
            count++;
            if (exceptionClass == null) {
                exceptionClass = exception.exceptionClass();
            }
            if (signature == null) {
                signature = exception.signature();
            }
        }

        ExceptionGroupStats stats(String groupId) {
            Map<String, Long> byRoute = new LinkedHashMap<>();
            routes.entries().forEach((route, routeCount) -> byRoute.put(route, routeCount[0]));
            return new ExceptionGroupStats(
                    groupId, exceptionClass, signature, count, Collections.unmodifiableMap(byRoute));
        }
    }

    private static final class TransactionalMethod {

        private final LatencyHistogram latency = new LatencyHistogram();
        private long rollbacks;

        void add(RuntimeEvent event, TransactionPayload transaction) {
            latency.recordNanos(event.durationNanos());
            if (transaction.rolledBack()) {
                rollbacks++;
            }
        }

        TransactionalMethodStats stats(String method) {
            return new TransactionalMethodStats(method, latency.count(), rollbacks, latency.copy());
        }
    }

    private static final class ThreadFamily {

        private final long[] counts = new long[SOURCES];
        private final long[] nanos = new long[SOURCES];

        void add(RuntimeEvent event) {
            counts[event.source().ordinal()]++;
            nanos[event.source().ordinal()] += Math.max(0, event.durationNanos());
        }

        ThreadFamilyStats stats(String family) {
            return new ThreadFamilyStats(family, bySource(counts), bySource(nanos));
        }
    }

    /**
     * Every aggregate at one instant, the run's observed edges, and the events each dimension routed to its
     * {@code Other} bucket, or, under {@value #EDGES}, the edge observations not counted.
     */
    public record AggregatesSnapshot(
            List<RouteStats> routes,
            List<StatementStats> statements,
            List<ExceptionGroupStats> exceptionGroups,
            List<TransactionalMethodStats> transactionalMethods,
            List<ThreadFamilyStats> threadFamilies,
            List<ObservedEdge> edges,
            RunStats run,
            Map<String, Long> overflowed,
            List<ExecutionStats> executions,
            boolean executionsRecorded) {

        public AggregatesSnapshot {
            edges = List.copyOf(edges);
            routes = List.copyOf(routes);
            statements = List.copyOf(statements);
            exceptionGroups = List.copyOf(exceptionGroups);
            transactionalMethods = List.copyOf(transactionalMethods);
            threadFamilies = List.copyOf(threadFamilies);
            overflowed = Collections.unmodifiableMap(new LinkedHashMap<>(overflowed));
            executions = List.copyOf(executions);
        }

        public AggregatesSnapshot(
                List<RouteStats> routes,
                List<StatementStats> statements,
                List<ExceptionGroupStats> exceptionGroups,
                List<TransactionalMethodStats> transactionalMethods,
                List<ThreadFamilyStats> threadFamilies,
                List<ObservedEdge> edges,
                RunStats run,
                Map<String, Long> overflowed) {
            this(
                    routes,
                    statements,
                    exceptionGroups,
                    transactionalMethods,
                    threadFamilies,
                    edges,
                    run,
                    overflowed,
                    List.of(),
                    false);
        }
    }

    /** Scheduled jobs and consumed messages, with the same bounded work counters as routes, never HTTP statuses. */
    public record ExecutionStats(JournalSource source, RouteStats stats) {}

    /**
     * One route, keyed as {@code METHOD route}: its requests, status classes ({@code 1xx} to {@code 5xx}), latency, the count and time of its
     * requests' children per source, how many statements each fingerprint ran in it, and how long its requests waited
     * to obtain database connections. The time of its {@code CONNECTION} children is how long they held them.
     * {@code resources} is what its requests' segments measured (§5.11). {@code warmLatency} leaves out the route's
     * first, cold request, and {@code cacheMisses} and {@code aiTokens} sum its requests' cache misses and model
     * tokens, for the run comparison (§5.8).
     * After a clear these statistics exclude roots started before the clear; their positive completion counts remain
     * in the reserved completeness metadata for impact, never as zero-child comparison samples.
     */
    public record RouteStats(
            String route,
            long requests,
            List<Long> statusClasses,
            LatencyHistogram latency,
            Map<JournalSource, Long> childCounts,
            Map<JournalSource, Long> childNanos,
            Map<String, Long> statements,
            long connectionWaitNanos,
            RouteResources resources,
            LatencyHistogram warmLatency,
            long cacheMisses,
            long aiTokens,
            RouteAuthorization authorization,
            RouteOrm orm,
            long sampledRequests) {

        public RouteStats {
            resources = resources == null ? RouteResources.NONE : resources;
            warmLatency = warmLatency == null ? new LatencyHistogram() : warmLatency;
            authorization = authorization == null ? RouteAuthorization.NONE : authorization;
            orm = orm == null ? RouteOrm.none() : orm;
            sampledRequests = Math.max(0L, Math.min(requests, sampledRequests));
        }

        /** Compatibility constructor assuming 100 % of {@code requests} had sampled child capture. */
        public RouteStats(
                String route,
                long requests,
                List<Long> statusClasses,
                LatencyHistogram latency,
                Map<JournalSource, Long> childCounts,
                Map<JournalSource, Long> childNanos,
                Map<String, Long> statements,
                long connectionWaitNanos,
                RouteResources resources,
                LatencyHistogram warmLatency,
                long cacheMisses,
                long aiTokens,
                RouteAuthorization authorization,
                RouteOrm orm) {
            this(
                    route,
                    requests,
                    statusClasses,
                    latency,
                    childCounts,
                    childNanos,
                    statements,
                    connectionWaitNanos,
                    resources,
                    warmLatency,
                    cacheMisses,
                    aiTokens,
                    authorization,
                    orm,
                    requests);
        }

        /** A route without Hibernate sessions. */
        public RouteStats(
                String route,
                long requests,
                List<Long> statusClasses,
                LatencyHistogram latency,
                Map<JournalSource, Long> childCounts,
                Map<JournalSource, Long> childNanos,
                Map<String, Long> statements,
                long connectionWaitNanos,
                RouteResources resources,
                LatencyHistogram warmLatency,
                long cacheMisses,
                long aiTokens,
                RouteAuthorization authorization) {
            this(
                    route,
                    requests,
                    statusClasses,
                    latency,
                    childCounts,
                    childNanos,
                    statements,
                    connectionWaitNanos,
                    resources,
                    warmLatency,
                    cacheMisses,
                    aiTokens,
                    authorization,
                    null);
        }
    }

    /**
     * A route's Hibernate work ({@code docs/PLAN-v2.md} §5.18, M4-9), from the {@code orm} source: its requests that
     * opened a session, their full flushes and the auto-flushes that wrote, the most entities each request's context held
     * at a flush, summed over the requests that flushed, and each request's ORM time (flushes and statements), whose
     * median the histogram gives.
     */
    public record RouteOrm(
            long requests, long flushes, long autoFlushes, long entityRequests, long entities, LatencyHistogram time) {

        public RouteOrm {
            time = time == null ? new LatencyHistogram() : time;
        }

        /** A route with no Hibernate session recorded. */
        public static RouteOrm none() {
            return new RouteOrm(0, 0, 0, 0, 0, new LatencyHistogram());
        }
    }

    /**
     * How a route's requests were authorized ({@code docs/PLAN-v2.md} §5.18), from the {@code authorization} source:
     * its requests by how their caller was authenticated, those answered {@code 2xx} to an anonymous caller, and those
     * with at least one denied decision. A request with no recorded decision is counted in none of them.
     */
    public record RouteAuthorization(
            long anonymous, long authenticated, long none, long unknown, long anonymousSuccesses, long denied) {

        /** A route with no recorded decision, as when the {@code authorization} source is off. */
        public static final RouteAuthorization NONE = new RouteAuthorization(0, 0, 0, 0, 0, 0);

        /** The requests with a recorded decision. */
        public long decided() {
            return anonymous + authenticated + none + unknown;
        }
    }

    private static int authenticationIndex(String authentication) {
        return switch (authentication) {
            case AuthorizationPayload.ANONYMOUS -> 0;
            case AuthorizationPayload.AUTHENTICATED -> 1;
            case AuthorizationPayload.NONE -> 2;
            default -> 3;
        };
    }

    /**
     * What a route's requests' segments measured ({@code docs/PLAN-v2.md} §5.11). CPU time and allocated bytes sum only
     * the {@code measuredRequests}, whose every segment was measured, so their averages are exact; requests with some
     * or no segments measured, such as those on virtual threads, are counted, never summed as zero.
     *
     * @param measuredRequests requests whose every segment was measured
     * @param partialRequests requests with some segments the JVM did not measure
     * @param unmeasuredRequests requests with no measured segment
     * @param cpuNanos CPU time of the measured requests
     * @param allocatedBytes bytes allocated by the measured requests
     * @param gcPauses pause collections that completed during the route's requests
     * @param requestsWithGcPause requests during which at least one pause collection completed
     * @param gcPauseNanos the pauses of those collections, joined by id from the {@code GC} events received so far
     */
    public record RouteResources(
            long measuredRequests,
            long partialRequests,
            long unmeasuredRequests,
            long cpuNanos,
            long allocatedBytes,
            long gcPauses,
            long requestsWithGcPause,
            long gcPauseNanos,
            LatencyHistogram allocation) {

        /** Older summaries have no allocation histogram; their mean must not be read as a median. */
        public RouteResources(
                long measuredRequests,
                long partialRequests,
                long unmeasuredRequests,
                long cpuNanos,
                long allocatedBytes,
                long gcPauses,
                long requestsWithGcPause,
                long gcPauseNanos) {
            this(
                    measuredRequests,
                    partialRequests,
                    unmeasuredRequests,
                    cpuNanos,
                    allocatedBytes,
                    gcPauses,
                    requestsWithGcPause,
                    gcPauseNanos,
                    null);
        }

        /** A route whose requests carried no measurement, as when the {@code resources} source is off. */
        public static final RouteResources NONE = new RouteResources(0, 0, 0, 0, 0, 0, 0, 0);
    }

    /**
     * One statement grouping fingerprint, not a display or persistence form: its executions, failures, latency, and
     * executions per call site. {@link JournalTextExposure#displayShape} removes ambiguous quoted literals.
     */
    public record StatementStats(
            String fingerprint,
            long executions,
            long failures,
            LatencyHistogram latency,
            Map<String, Long> callSites) {}

    /**
     * One exception group: its exception class, its cross-run signature (or {@code null}), its occurrences, and its
     * occurrences per route.
     */
    public record ExceptionGroupStats(
            String groupId, String exceptionClass, String signature, long occurrences, Map<String, Long> routes) {}

    /** One transactional method: its transactions, rollbacks, and latency. */
    public record TransactionalMethodStats(
            String method, long transactions, long rollbacks, LatencyHistogram latency) {}

    /** One family of threads that ran work outside any request or execution: its events and time per source. */
    public record ThreadFamilyStats(String family, Map<JournalSource, Long> events, Map<JournalSource, Long> nanos) {}

    /**
     * The run: its events and time per source, its first and last event, its requests and failed ({@code 5xx})
     * requests, and the requests whose children could not be attributed to a route.
     */
    public record RunStats(
            Map<JournalSource, Long> events,
            Map<JournalSource, Long> nanos,
            Long firstEpochMillis,
            Long lastEpochMillis,
            long requests,
            long failedRequests,
            long unattributedRequests,
            long openRequests) {}
}
