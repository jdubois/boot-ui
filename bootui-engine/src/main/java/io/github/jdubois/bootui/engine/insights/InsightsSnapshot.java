package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.AiCallOwners;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.GcPayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.JournalStatus;
import io.github.jdubois.bootui.engine.journal.JournalTextExposure;
import io.github.jdubois.bootui.engine.journal.LifecyclePayload;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.MessagingPayload;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RunSummary;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.ScheduledPayload;
import io.github.jdubois.bootui.engine.journal.SqlCaptureScopes;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.journal.WebSocketPayload;
import io.github.jdubois.bootui.engine.sqltrace.RouteLabel;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.support.BlankStrings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The projection observations read ({@code docs/PLAN-v2.md} §5.4): the journal's retained events grouped into completed
 * requests with their children, by route, and the coverage of each source. It is built once per read and never on the
 * capture path.
 */
public final class InsightsSnapshot {

    private final List<ProjectedRequest> requests;
    private final List<ProjectedRequest> allRequests;
    private final List<RuntimeEvent> collections;
    private final List<RuntimeEvent> markers;
    private final List<RuntimeEvent> unownedLogs;
    private final List<RuntimeEvent> connectionEvents;
    private final Map<String, List<ProjectedRequest>> byRoute;
    private final Map<String, List<ProjectedRequest>> allByRoute;
    private final List<ProjectedRequest> httpRequests;
    private final List<ProjectedRequest> allHttpRequests;
    private final Map<String, List<ProjectedRequest>> httpByRoute;
    private final Map<JournalSource, long[]> coverage;
    private final JournalStatus status;
    private final Predicate<JournalSource> recorded;
    private final Predicate<JournalSource> visible;
    private final InsightsStack stack;
    private final RunSummary previousRun;
    private final Function<String, Integer> poolSizes;
    private Function<String, PoolFacts> poolFacts;
    private OpenConnectionLease.Snapshot openConnections = OpenConnectionLease.Snapshot.EMPTY;
    private JournalTextExposure exposure = JournalTextExposure.masked();
    private CacheCapture cacheCapture = CacheCapture.notRecorded(CacheCapture.NOT_RECORDED);
    private boolean declaredSqlZero;
    private java.util.Set<String> executionSources = java.util.Set.of();
    private Map<Long, Optional<String>> logGaps = Map.of();
    private SecretCapture secretCapture = new SecretCapture(null, false);

    private InsightsSnapshot(
            List<ProjectedRequest> requests,
            List<RuntimeEvent> collections,
            List<RuntimeEvent> markers,
            List<RuntimeEvent> unownedLogs,
            List<RuntimeEvent> connectionEvents,
            Map<JournalSource, long[]> coverage,
            JournalStatus status,
            Predicate<JournalSource> recorded,
            Predicate<JournalSource> visible,
            InsightsStack stack,
            RunSummary previousRun,
            Function<String, Integer> poolSizes) {
        this.allRequests = Collections.unmodifiableList(requests);
        List<ProjectedRequest> sampledRequests = new ArrayList<>(requests.size());
        Map<String, List<ProjectedRequest>> routes = new LinkedHashMap<>();
        Map<String, List<ProjectedRequest>> allRoutes = new LinkedHashMap<>();
        List<ProjectedRequest> http = new ArrayList<>();
        List<ProjectedRequest> allHttp = new ArrayList<>();
        Map<String, List<ProjectedRequest>> httpRoutes = new LinkedHashMap<>();
        for (ProjectedRequest request : requests) {
            allRoutes
                    .computeIfAbsent(request.route(), route -> new ArrayList<>())
                    .add(request);
            if (request.http()) {
                allHttp.add(request);
            }
            if (request.childrenSampled()) {
                sampledRequests.add(request);
                routes.computeIfAbsent(request.route(), route -> new ArrayList<>())
                        .add(request);
                if (request.http()) {
                    http.add(request);
                    httpRoutes
                            .computeIfAbsent(request.route(), route -> new ArrayList<>())
                            .add(request);
                }
            }
        }
        this.requests = Collections.unmodifiableList(sampledRequests);
        this.collections = Collections.unmodifiableList(collections);
        this.markers = Collections.unmodifiableList(markers);
        this.unownedLogs = Collections.unmodifiableList(unownedLogs);
        this.connectionEvents = Collections.unmodifiableList(connectionEvents);
        this.byRoute = Collections.unmodifiableMap(routes);
        this.allByRoute = Collections.unmodifiableMap(allRoutes);
        this.httpRequests = Collections.unmodifiableList(http);
        this.allHttpRequests = Collections.unmodifiableList(allHttp);
        this.httpByRoute = Collections.unmodifiableMap(httpRoutes);
        this.coverage = coverage;
        this.status = status;
        this.recorded = recorded;
        this.visible = visible;
        this.stack = stack;
        this.previousRun = previousRun;
        this.poolSizes = poolSizes;
    }

    /**
     * Projects {@code entries}, the journal's retained events in any order.
     *
     * @param recorded whether the journal records a source
     * @param visible whether a source's panel is enabled, so its events may be shown
     */
    public static InsightsSnapshot of(
            List<JournalEntry> entries,
            JournalStatus status,
            RouteTemplateResolver routes,
            Predicate<JournalSource> recorded,
            Predicate<JournalSource> visible) {
        return of(entries, status, routes, recorded, visible, null, null);
    }

    /**
     * Projects {@code entries} for {@code stack}, with the summary of the run before this one.
     *
     * @param stack the stack serving the application, or {@code null} when unknown
     * @param previousRun the previous run's summary, or {@code null} when none is kept
     */
    public static InsightsSnapshot of(
            List<JournalEntry> entries,
            JournalStatus status,
            RouteTemplateResolver routes,
            Predicate<JournalSource> recorded,
            Predicate<JournalSource> visible,
            InsightsStack stack,
            RunSummary previousRun) {
        return of(entries, status, routes, recorded, visible, stack, previousRun, null);
    }

    /**
     * Projects {@code entries} for {@code stack}, with the previous run's summary and the size of each connection pool.
     *
     * @param poolSizes the maximum size of a data source's connection pool, by the data source name its connections
     *     carry, or {@code null} when unknown
     */
    public static InsightsSnapshot of(
            List<JournalEntry> entries,
            JournalStatus status,
            RouteTemplateResolver routes,
            Predicate<JournalSource> recorded,
            Predicate<JournalSource> visible,
            InsightsStack stack,
            RunSummary previousRun,
            Function<String, Integer> poolSizes) {
        return of(entries, status, routes, recorded, visible, stack, previousRun, poolSizes, traceId -> false);
    }

    /**
     * Projects {@code entries} as {@link #of(List, JournalStatus, RouteTemplateResolver, Predicate, Predicate,
     * InsightsStack, RunSummary, Function)} does, with {@code evictedRequestTraces} naming the traces of requests the
     * journal evicted, whose AI calls linked only by trace belong to no request ({@link AiCallOwners}).
     */
    public static InsightsSnapshot of(
            List<JournalEntry> entries,
            JournalStatus status,
            RouteTemplateResolver routes,
            Predicate<JournalSource> recorded,
            Predicate<JournalSource> visible,
            InsightsStack stack,
            RunSummary previousRun,
            Function<String, Integer> poolSizes,
            Predicate<String> evictedRequestTraces) {
        List<JournalEntry> ordered = new ArrayList<>(entries);
        ordered.sort(Comparator.comparingLong(JournalEntry::sequence));
        Map<String, RuntimeEvent> http = new HashMap<>();
        Map<String, List<RuntimeEvent>> children = new HashMap<>();
        Map<String, RuntimeEvent> executions = new HashMap<>();
        Map<String, List<RuntimeEvent>> executionChildren = new HashMap<>();
        Map<JournalSource, long[]> coverage = new EnumMap<>(JournalSource.class);
        List<RuntimeEvent> traced = new ArrayList<>();
        List<RuntimeEvent> collections = new ArrayList<>();
        List<RuntimeEvent> markers = new ArrayList<>();
        List<RuntimeEvent> unownedLogs = new ArrayList<>();
        List<RuntimeEvent> connectionEvents = new ArrayList<>();
        AiCallOwners aiCallOwners = new AiCallOwners(evictedRequestTraces);
        for (JournalEntry entry : ordered) {
            RuntimeEvent event = entry.event();
            aiCallOwners.learn(event);
            if (event.source() == JournalSource.CONNECTION
                    && (event.payload() instanceof ConnectionPayload
                            || event.payload() instanceof ConnectionFailurePayload)) {
                connectionEvents.add(event);
            }
            long[] counts = coverage.computeIfAbsent(event.source(), source -> new long[4]);
            if (event.requestId() != null) {
                counts[0]++;
            } else if (event.executionId() != null) {
                counts[1]++;
            } else if (AiCallOwners.linksByTrace(event)) {
                // An AI span carries only its trace id, so it is linked to its request by its trace and time below.
                traced.add(event);
            } else {
                counts[2]++;
            }
            if (event.requestId() == null && event.executionId() != null) {
                if (opensExecution(event)) {
                    executions.put(event.executionId(), event);
                } else {
                    executionChildren
                            .computeIfAbsent(event.executionId(), id -> new ArrayList<>())
                            .add(event);
                }
                continue;
            }
            if (event.requestId() == null) {
                if (event.payload() instanceof GcPayload) {
                    collections.add(event);
                } else if (event.payload() instanceof LifecyclePayload lifecycle && lifecycle.marker()) {
                    markers.add(event);
                } else if (event.payload() instanceof LogPayload) {
                    unownedLogs.add(event);
                }
                continue;
            }
            if (event.source() == JournalSource.HTTP) {
                http.put(event.requestId(), event);
            } else {
                children.computeIfAbsent(event.requestId(), id -> new ArrayList<>())
                        .add(event);
            }
        }
        // Attributed as the feed and request profiles attribute it (AiCallOwners).
        traced.sort(Comparator.comparingLong(RuntimeEvent::epochMillis));
        for (RuntimeEvent event : traced) {
            String requestId = aiCallOwners.ownerOf(event);
            long[] counts = coverage.get(event.source());
            if (requestId == null) {
                counts[2]++;
            } else {
                counts[3]++;
                children.computeIfAbsent(requestId, id -> new ArrayList<>()).add(event);
            }
        }
        List<ProjectedRequest> requests = new ArrayList<>(http.size());
        for (Map.Entry<String, RuntimeEvent> request : http.entrySet()) {
            RuntimeEvent event = request.getValue();
            if (!(event.payload() instanceof HttpPayload payload)) {
                continue;
            }
            RouteLabel label = RouteLabel.of(
                    payload.method(), payload.path(), payload.routeTemplate(), payload.operation(), routes);
            requests.add(new ProjectedRequest(
                    request.getKey(),
                    label.id(),
                    payload.method(),
                    payload.path(),
                    payload.status(),
                    event.epochMillis(),
                    Math.max(0, event.durationNanos()),
                    children.getOrDefault(request.getKey(), List.of()),
                    payload.timing(),
                    payload.resources(),
                    event.traceId(),
                    event.thread(),
                    ProjectedRequest.Kind.HTTP,
                    payload.status() >= 500,
                    payload.childrenSampled()));
        }
        for (Map.Entry<String, RuntimeEvent> execution : executions.entrySet()) {
            RuntimeEvent event = execution.getValue();
            String name = executionName(event);
            if (name == null) {
                continue;
            }
            requests.add(new ProjectedRequest(
                    execution.getKey(),
                    name,
                    null,
                    null,
                    0,
                    event.epochMillis(),
                    Math.max(0, event.durationNanos()),
                    executionChildren.getOrDefault(execution.getKey(), List.of()),
                    null,
                    null,
                    event.traceId(),
                    event.thread(),
                    event.payload() instanceof ScheduledPayload
                            ? ProjectedRequest.Kind.SCHEDULED
                            : ProjectedRequest.Kind.MESSAGE,
                    executionFailed(event)));
        }
        requests.sort(
                Comparator.comparingLong(ProjectedRequest::startMillis).thenComparing(ProjectedRequest::requestId));
        return new InsightsSnapshot(
                requests,
                collections,
                markers,
                unownedLogs,
                connectionEvents,
                coverage,
                status,
                recorded,
                visible,
                stack,
                previousRun,
                poolSizes);
    }

    /**
     * Every retained {@link JournalSource#CONNECTION} checkout or failure event (including unowned background work and
     * children of still-running requests), in sequence order.
     */
    public List<RuntimeEvent> connectionEvents() {
        return connectionEvents;
    }

    /** Live unclosed connection leases captured at snapshot time, or {@link OpenConnectionLease.Snapshot#EMPTY}. */
    public OpenConnectionLease.Snapshot openConnections() {
        return openConnections;
    }

    InsightsSnapshot withPoolFacts(Function<String, PoolFacts> facts) {
        this.poolFacts = facts;
        return this;
    }

    InsightsSnapshot withOpenConnections(OpenConnectionLease.Snapshot open) {
        this.openConnections = open == null ? OpenConnectionLease.Snapshot.EMPTY : open;
        return this;
    }

    /** Every garbage collection retained, in the order the journal recorded them, each with a {@link GcPayload}. */
    public List<RuntimeEvent> collections() {
        return collections;
    }

    /**
     * The control and availability markers retained, in the order the journal recorded them, each with a {@link
     * LifecyclePayload} (M4-7).
     */
    public List<RuntimeEvent> markers() {
        return markers;
    }

    /**
     * The {@code ERROR} log events retained that no request or execution owned, such as a container's errors while
     * parsing a request or an error at startup, in the order the journal recorded them, each with a {@link LogPayload}
     * ({@code docs/PLAN-v2.md} M4-19).
     */
    public List<RuntimeEvent> unownedErrorLogs() {
        return unownedLogs.stream()
                .filter(event -> event.payload() instanceof LogPayload log && isError(log.level()))
                .toList();
    }

    /** The {@code WARN} and {@code ERROR} log events retained that no request or execution owned, in that order. */
    List<RuntimeEvent> unownedLogs() {
        return unownedLogs;
    }

    InsightsSnapshot withSecretCapture(SecretCapture capture) {
        this.secretCapture = capture;
        return this;
    }

    /** What the log capture looks for in an event's text. */
    SecretCapture secretCapture() {
        return secretCapture;
    }

    /** Whether a log level, as Logback or {@code java.util.logging} names it, is an error. */
    static boolean isError(String level) {
        return "ERROR".equals(level) || "SEVERE".equals(level) || "FATAL".equals(level);
    }

    /** Every completed request, scheduled run, and consumed message retained, oldest first. */
    public List<ProjectedRequest> requests() {
        return requests;
    }

    /**
     * The completed requests, scheduled runs, and consumed messages per route label or execution name, in first-seen
     * order, for the observations that read a unit of work's own children.
     */
    public Map<String, List<ProjectedRequest>> byRoute() {
        return byRoute;
    }

    /** Every completed HTTP request retained whose child events were sampled, oldest first. */
    public List<ProjectedRequest> httpRequests() {
        return httpRequests;
    }

    /** Every completed HTTP request retained, including tail-rescued unsampled requests, oldest first. */
    public List<ProjectedRequest> allHttpRequests() {
        return allHttpRequests;
    }

    /** Every completed unit retained, including tail-rescued unsampled requests, grouped by route or execution name. */
    public Map<String, List<ProjectedRequest>> byRouteIncludingTailRescued() {
        return allByRoute;
    }

    /** Every completed HTTP request retained, including tail-rescued unsampled requests, grouped by route. */
    public Map<String, List<ProjectedRequest>> allHttpByRoute() {
        Map<String, List<ProjectedRequest>> map = new LinkedHashMap<>();
        for (ProjectedRequest req : allHttpRequests) {
            map.computeIfAbsent(req.route(), ignored -> new ArrayList<>()).add(req);
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * The completed HTTP requests per route label, for the observations that read what only a request has: its status,
     * method, phases, authorization, or measured resources.
     */
    public Map<String, List<ProjectedRequest>> httpByRoute() {
        return httpByRoute;
    }

    /** Whether {@code event} opens an execution: a scheduled run or a consumed message, as the feed renders it. */
    static boolean opensExecution(RuntimeEvent event) {
        return event.payload() instanceof ScheduledPayload
                || (event.payload() instanceof MessagingPayload message && !message.sent())
                || (event.payload() instanceof WebSocketPayload webSocket && webSocket.opensExecution());
    }

    /** Whether an execution ended with an exception nothing caught: a failed scheduled run, message, or WebSocket handler. */
    static boolean executionFailed(RuntimeEvent event) {
        if (event.payload() instanceof ScheduledPayload job) {
            return job.exceptionClass() != null;
        }
        if (event.payload() instanceof MessagingPayload message) {
            return message.failed();
        }
        return event.payload() instanceof WebSocketPayload webSocket && webSocket.failed();
    }

    /** An execution's name, like a route's: {@code @Scheduled OrderJob.run} or {@code consume kafka:orders}. */
    static String executionName(RuntimeEvent event) {
        if (event.payload() instanceof ScheduledPayload job) {
            return job.task() == null ? null : "@Scheduled " + job.task();
        }
        if (event.payload() instanceof MessagingPayload message && message.destination() != null) {
            return "consume " + (message.broker() == null ? "" : message.broker() + ":") + message.destination();
        }
        if (event.payload() instanceof WebSocketPayload webSocket && webSocket.destination() != null) {
            // A WebSocket message handler runs like a listener, so it reads as one (M4-10).
            return "consume websocket:" + webSocket.destination();
        }
        return null;
    }

    /** The stack serving the application, or {@code null} when unknown. */
    public InsightsStack stack() {
        return stack;
    }

    /** The maximum size of {@code dataSource}'s connection pool, when known. */
    public Optional<Integer> poolSize(String dataSource) {
        Optional<PoolFacts> facts = poolFacts(dataSource);
        if (facts.isPresent() && facts.get().maximumPoolSize() != null) {
            return Optional.of(facts.get().maximumPoolSize());
        }
        if (poolSizes == null) {
            return Optional.empty();
        }
        try {
            Integer size = poolSizes.apply(dataSource);
            if ((size == null || size <= 0) && dataSource != null) {
                String canonical = PoolFacts.canonicalizeDataSourceName(dataSource);
                if (canonical != null && !canonical.equals(dataSource)) {
                    size = poolSizes.apply(canonical);
                } else if (PoolFacts.DEFAULT_DATASOURCE.equals(canonical)) {
                    size = poolSizes.apply(PoolFacts.QUARKUS_DEFAULT_TOKEN);
                }
            }
            return size == null || size <= 0 ? Optional.empty() : Optional.of(size);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** Configuration and live-counter metadata for {@code dataSource}'s connection pool, when known. */
    public Optional<PoolFacts> poolFacts(String dataSource) {
        if (dataSource == null) {
            return Optional.empty();
        }
        if (poolFacts != null) {
            try {
                PoolFacts resolved = poolFacts.apply(dataSource);
                if (resolved != null) {
                    return Optional.of(resolved);
                }
            } catch (RuntimeException ignored) {
                // Fall back to poolSizes when poolFacts lookup fails.
            }
        }
        if (poolSizes != null) {
            PoolFacts fallback = PoolFacts.fromProvider(null, poolSizes).apply(dataSource);
            if (fallback != null) {
                return Optional.of(fallback);
            }
        }
        return Optional.empty();
    }

    /** The summary of the run before this one in the same JVM, when one is kept. */
    public Optional<RunSummary> previousRun() {
        return Optional.ofNullable(previousRun);
    }

    /** The journal's status when the snapshot was taken. */
    public JournalStatus status() {
        return status;
    }

    /**
     * Whether each route's first retained request is the first it served in the run, so it is its cold request
     * ({@code docs/PLAN-v2.md} §5.5): nothing was evicted and the recording was not cleared.
     */
    public boolean firstRequestIsCold() {
        return status.evictedByCount() + status.evictedByBytes() == 0 && status.clears() == 0;
    }

    /** Whether the journal records {@code source}. */
    public boolean records(JournalSource source) {
        return recorded.test(source);
    }

    /** Whether {@code source}'s panel is enabled, so observations may show its evidence. */
    public boolean visible(JournalSource source) {
        return visible.test(source);
    }

    /**
     * Whether {@code source}'s retained evidence is available: the journal records it and its panel is visible.
     * This does not prove continuous capture for an inference from absent events.
     */
    public boolean available(JournalSource source) {
        return records(source) && visible(source);
    }

    /** Installs the cache-absence proof sampled once for this projection. */
    InsightsSnapshot withCacheCapture(CacheCapture capture) {
        this.cacheCapture = capture;
        return this;
    }

    CacheCapture cacheCapture() {
        return cacheCapture;
    }

    InsightsSnapshot withSqlCapture(SqlCapture capture, SqlCaptureScopes.Snapshot scope) {
        declaredSqlZero = capture.recorded()
                && !scope.executions().isEmpty()
                && scope.preparations().isEmpty()
                && !scope.incomplete();
        executionSources = scope.executions();
        return this;
    }

    /** Observed executions remain usable even when the current feeder scope cannot establish a zero. */
    boolean sqlExecutionEligible(ProjectedRequest request) {
        List<RuntimeEvent> sql = request.children(JournalSource.SQL);
        List<RuntimeEvent> connections = request.children(JournalSource.CONNECTION);
        return sql.stream().anyMatch(event -> event.payload() instanceof SqlPayload statement && statement.executed())
                || (sql.isEmpty()
                        && declaredSqlZero
                        && available(JournalSource.CONNECTION)
                        && !connections.isEmpty()
                        && connections.stream()
                                .allMatch(event -> event.payload() instanceof ConnectionPayload connection
                                        && connection.statements() == 0
                                        && connection.dataSource() != null
                                        && executionSources.contains(connection.dataSource())));
    }

    InsightsSnapshot withLogGaps(Map<Long, Optional<String>> gaps) {
        logGaps = Map.copyOf(gaps);
        return this;
    }

    String logGap(ProjectedRequest request) {
        return logGapAt(request.startMillis());
    }

    String logGap(RuntimeEvent event) {
        return logGapAt(event.epochMillis());
    }

    private String logGapAt(long start) {
        Optional<String> gap = logGaps.get(start);
        return gap == null ? "Log capture is not proven available for this work." : gap.orElse(null);
    }

    String logGap() {
        String reasons = logGaps.values().stream()
                .flatMap(Optional::stream)
                .map(BlankStrings::blankToNullTrimmed)
                .filter(reason -> reason != null)
                .map(reason ->
                        reason.endsWith(".") || reason.endsWith("!") || reason.endsWith("?") ? reason : reason + ".")
                .distinct()
                .sorted()
                .collect(java.util.stream.Collectors.joining(" "));
        return reasons.isEmpty() ? null : reasons;
    }

    /** Events the journal dropped from {@code source} in this run. */
    public long dropped(JournalSource source) {
        return status.dropped().getOrDefault(source, 0L);
    }

    /**
     * The retained events of each source: linked to a request by its id, to an execution only, to neither, and to a
     * request by its trace id.
     */
    public Map<JournalSource, long[]> coverage() {
        return Collections.unmodifiableMap(coverage);
    }

    /**
     * Sets the exposure rule the projection quotes recorded text under ({@code PLAN-v2} §8), before any observation reads
     * this snapshot. The snapshot is confined to the projection that built it.
     */
    InsightsSnapshot withExposure(JournalTextExposure exposure) {
        this.exposure = exposure == null ? JournalTextExposure.masked() : exposure;
        return this;
    }

    /** The exposure rule recorded text is quoted under: log messages and request paths. */
    public JournalTextExposure exposure() {
        return exposure;
    }
}
