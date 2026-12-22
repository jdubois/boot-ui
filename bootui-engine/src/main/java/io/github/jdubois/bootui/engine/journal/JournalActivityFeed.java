package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.ActivityKpiDto;
import io.github.jdubois.bootui.engine.correlation.ExecutionIds;
import io.github.jdubois.bootui.engine.sqltrace.RouteLabel;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.sqltrace.SqlShapes;
import io.github.jdubois.bootui.engine.sqltrace.SqlStatementNormalizer;
import io.github.jdubois.bootui.engine.support.BlankStrings;
import io.github.jdubois.bootui.engine.support.Percentiles;
import io.github.jdubois.bootui.engine.web.RequestLatencyKpis;
import io.github.jdubois.bootui.engine.web.RequestSlowThreshold;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Renders Live Activity's feed and KPIs from the runtime journal's retained events ({@code docs/PLAN-v2.md} §5.3), the
 * same way on Spring MVC, Spring WebFlux, and Quarkus.
 *
 * <p>Every child nests by identity, never by thread or time: an event carrying a request id nests under that request's
 * {@code REQUEST} entry, and one carrying only an execution id under the {@code SCHEDULED} or consumed
 * {@code MESSAGING} entry of that execution. An {@code AI} call, which carries only the trace id of the span it came
 * from, nests under the one retained request with that trace id whose time span contains the call's start
 * ({@link AiCallOwners}). A child whose parent is not retained, such as a request still in flight, stays top-level
 * until its parent appears.</p>
 *
 * <p>Entries carry only what the journal records: templates, statements as retained, types, and classes, never bind
 * values, principals, or exception and log messages (§8). A {@code REQUEST} entry's id is its request id, which the
 * profile drill-down resolves; a scheduled run's or consumed message's id is its execution id; every other entry's id
 * is its journal event id. Logical connections and garbage
 * collections are not feed rows: they appear in the request profile and the resource views.</p>
 */
public final class JournalActivityFeed {

    public static final String TYPE_REQUEST = "REQUEST";
    public static final String TYPE_SQL = "SQL";
    public static final String TYPE_REST_CLIENT = "REST_CLIENT";
    public static final String TYPE_EXCEPTION = "EXCEPTION";
    public static final String TYPE_SECURITY = "SECURITY";
    public static final String TYPE_CACHE = "CACHE";
    public static final String TYPE_SCHEDULED = "SCHEDULED";
    public static final String TYPE_MESSAGING = "MESSAGING";
    public static final String TYPE_TRANSACTION = "TRANSACTION";
    public static final String TYPE_LOG = "LOG";
    public static final String TYPE_MAIL = "MAIL";
    public static final String TYPE_FAULT_TOLERANCE = "FAULT_TOLERANCE";
    public static final String TYPE_AI = "AI";
    public static final String TYPE_MARKER = "MARKER";
    public static final String TYPE_APP_EVENT = "APP_EVENT";
    public static final String TYPE_WEBSOCKET = "WEBSOCKET";
    public static final String TYPE_ORM = "ORM";
    public static final String TYPE_ASYNC = "ASYNC";

    static final String SEVERITY_OK = "OK";
    static final String SEVERITY_SLOW = "SLOW";
    static final String SEVERITY_WARN = "WARN";
    static final String SEVERITY_ERROR = "ERROR";

    /** Maximum characters of a statement or log template shown in a summary. */
    static final int MAX_SUMMARY = 160;

    static final int MAX_SELECTS_PER_REQUEST = 16;
    static final int MAX_SELECT_FINGERPRINT_LENGTH = 512;

    private final long requestSlowThresholdMs;
    private final int nPlusOneThreshold;
    private final Supplier<RouteTemplateResolver> declaredRoutes;
    private final Supplier<JournalTextExposure> exposure;

    /**
     * @param requestSlowThresholdMs {@code bootui.activity.request-slow-threshold-ms}; {@code 0} flags nothing slow
     * @param nPlusOneThreshold executions of one {@code SELECT} within a request at which it is flagged as an N+1
     * @param declaredRoutes the application's declared routes, which name a request's route when the framework recorded
     *     no template, as on Quarkus; {@code null} for none
     */
    public JournalActivityFeed(
            long requestSlowThresholdMs, int nPlusOneThreshold, Supplier<RouteTemplateResolver> declaredRoutes) {
        this(requestSlowThresholdMs, nPlusOneThreshold, declaredRoutes, null);
    }

    /**
     * A feed whose rows show SQL, log text, and request paths as the live {@code exposure} policy allows when each
     * render is read ({@code PLAN-v2} §8).
     *
     * @param exposure the live exposure policy; {@code null} renders as {@link JournalTextExposure#masked()}
     */
    public JournalActivityFeed(
            long requestSlowThresholdMs,
            int nPlusOneThreshold,
            Supplier<RouteTemplateResolver> declaredRoutes,
            ExposurePolicy exposure) {
        this.requestSlowThresholdMs = requestSlowThresholdMs;
        this.nPlusOneThreshold = nPlusOneThreshold;
        this.declaredRoutes = declaredRoutes == null ? RouteTemplateResolver::empty : declaredRoutes;
        this.exposure = exposure == null ? JournalTextExposure::masked : () -> JournalTextExposure.of(exposure);
    }

    /** The exposure rule the live policy prescribes right now, resolved once per read. */
    public JournalTextExposure exposure() {
        return exposure.get();
    }

    /**
     * Renders {@code entries}, the journal's retained events, into feed entries, newest first, keeping the first
     * {@code limit} that pass {@code filter}.
     *
     * @param eventId the journal's stable id of an entry, {@link RuntimeJournal#eventId}
     * @param runId the run the entries belong to, which a run filter must name
     */
    public Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit) {
        return render(entries, eventId, runId, filter, limit, JournalRowDetails.NONE);
    }

    /**
     * Renders as {@link #render(List, Function, String, Filter, int)} does, completing each row with the masked detail
     * {@code details} still holds (D27), for the live feed only.
     */
    public Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details) {
        return render(entries, eventId, runId, filter, limit, details, traceId -> false);
    }

    /**
     * Renders as {@link #render(List, Function, String, Filter, int, JournalRowDetails)} does, with
     * {@code evictedRequestTraces} naming the traces of requests the journal evicted, whose AI calls linked only by
     * trace nest under no request ({@link AiCallOwners}).
     */
    public Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details,
            Predicate<String> evictedRequestTraces) {
        return render(entries, eventId, runId, filter, limit, details, evictedRequestTraces, List.of());
    }

    /**
     * Renders as {@link #render(List, Function, String, Filter, int, JournalRowDetails, Predicate)} does, adding an
     * {@link #TYPE_ASYNC} entry, badged {@link ActivityEntryDto#BADGE_RUNNING}, for each task the BootUI agent propagated
     * that is still running for a request or execution the feed shows (M5-2).
     */
    public Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details,
            Predicate<String> evictedRequestTraces,
            List<RunningHandoffs.Running> running) {
        return render(entries, eventId, runId, filter, limit, details, evictedRequestTraces, running, exposure());
    }

    /**
     * Renders as {@link #render(List, Function, String, Filter, int, JournalRowDetails, Predicate, List)} does, under
     * {@code text}, an exposure rule the caller resolved once for its whole response.
     */
    public Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details,
            Predicate<String> evictedRequestTraces,
            List<RunningHandoffs.Running> running,
            JournalTextExposure text) {
        return render(entries, eventId, runId, filter, limit, details, evictedRequestTraces, running, text, null);
    }

    FeedWithKpis renderWithKpis(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details,
            Predicate<String> evictedRequestTraces,
            List<RunningHandoffs.Running> running,
            String healthStatus) {
        JournalTextExposure text = exposure();
        Kpis kpis = new Kpis(entries.size());
        Feed rendered =
                render(entries, eventId, runId, filter, limit, details, evictedRequestTraces, running, text, kpis);
        return new FeedWithKpis(rendered, kpis.finish(healthStatus, text, resolver()));
    }

    record FeedWithKpis(Feed feed, ActivityKpiDto kpis) {}

    private Feed render(
            List<JournalEntry> entries,
            Function<JournalEntry, String> eventId,
            String runId,
            Filter filter,
            int limit,
            JournalRowDetails details,
            Predicate<String> evictedRequestTraces,
            List<RunningHandoffs.Running> running,
            JournalTextExposure text,
            Kpis kpis) {
        JournalTextExposure rule = text == null ? JournalTextExposure.masked() : text;
        RouteTemplateResolver routes = resolver();
        JournalRowDetails rowDetails = details == null ? JournalRowDetails.NONE : details;
        Map<String, JournalEntry> requests = new HashMap<>();
        Map<String, String> executions = new HashMap<>();
        Map<String, RequestSelects> selectsByRequest = new HashMap<>();
        Map<String, Long> lastWorkEnds = new HashMap<>();
        AiCallOwners aiCallOwners = new AiCallOwners(evictedRequestTraces);
        for (JournalEntry entry : entries) {
            RuntimeEvent event = entry.event();
            if (event.source() == JournalSource.HTTP && event.requestId() != null) {
                requests.put(event.requestId(), entry);
                aiCallOwners.learn(event);
            } else if (opensExecution(event)) {
                executions.putIfAbsent(event.executionId(), event.executionId());
            }
            recordWorkEnd(lastWorkEnds, event);
        }

        Filter applied = filter == null ? Filter.NONE : filter;
        boolean matchesRun = applied.runId() == null || applied.runId().equals(runId);
        Set<String> routeRequests =
                !matchesRun || applied.route() == null ? null : requestsOnRoute(requests, applied.route(), routes);
        int cap = limit <= 0 ? Integer.MAX_VALUE : limit;
        PriorityQueue<Candidate> selected = new PriorityQueue<>(Candidate.ORDER);
        Map<String, Integer> typeCounts = new LinkedHashMap<>();
        long position = 0;
        for (JournalEntry entry : entries) {
            RuntimeEvent event = entry.event();
            if (kpis != null) {
                kpis.add(event);
            }
            String type = rowType(event.payload());
            if (type != null) {
                typeCounts.merge(type, 1, Integer::sum);
                if (matchesRun
                        && applied.acceptsMetadata(event.epochMillis(), type)
                        && (applied.severity() == null || applied.severity().equalsIgnoreCase(rowSeverity(event)))
                        && (!applied.filtersOwner(routeRequests)
                                || applied.acceptsOwner(aiCallOwners.ownerOf(event), routeRequests))) {
                    select(selected, cap, entry, null, null, event.epochMillis(), entry.sequence(), position);
                }
            }
            position++;
        }
        long syntheticSequence = Long.MAX_VALUE;
        for (RunningHandoffs.Running handoff : running == null ? List.<RunningHandoffs.Running>of() : running) {
            String parentId = handoff.requestId() != null && requests.containsKey(handoff.requestId())
                    ? handoff.requestId()
                    : handoff.requestId() == null && executions.containsKey(handoff.executionId())
                            ? handoff.executionId()
                            : null;
            if (parentId == null) {
                // Its request has not completed yet, or belongs to another application: nothing to nest it under.
                continue;
            }
            typeCounts.merge(TYPE_ASYNC, 1, Integer::sum);
            if (matchesRun
                    && applied.acceptsMetadata(handoff.startEpochMillis(), TYPE_ASYNC)
                    && (applied.severity() == null || applied.severity().equalsIgnoreCase(SEVERITY_WARN))
                    && applied.acceptsOwner(handoff.requestId(), routeRequests)) {
                select(selected, cap, null, handoff, parentId, handoff.startEpochMillis(), syntheticSequence, position);
            }
            syntheticSequence--;
            position++;
        }

        Set<String> selectedRequests = new HashSet<>();
        for (Candidate candidate : selected) {
            if (candidate.journal() != null
                    && candidate.journal().event().payload() instanceof HttpPayload
                    && candidate.journal().event().requestId() != null) {
                selectedRequests.add(candidate.journal().event().requestId());
            }
        }
        if (!selectedRequests.isEmpty()) {
            for (JournalEntry entry : entries) {
                RuntimeEvent event = entry.event();
                if (event.payload() instanceof SqlPayload sql
                        && sql.executed()
                        && selectedRequests.contains(event.requestId())) {
                    countSelect(selectsByRequest, event, sql);
                }
            }
        }

        List<Candidate> page = new ArrayList<>(selected);
        page.sort(Candidate.ORDER.reversed());
        List<ActivityEntryDto> visible = new ArrayList<>(page.size());
        for (Candidate candidate : page) {
            JournalEntry entry = candidate.journal();
            if (entry == null) {
                visible.add(renderRunning(candidate.handoff(), candidate.parentId(), requests));
            } else {
                ActivityEntryDto rendered = render(
                        entry,
                        eventId,
                        requests,
                        executions,
                        aiCallOwners,
                        selectsByRequest,
                        lastWorkEnds,
                        routes,
                        false,
                        rule);
                visible.add(rowDetails.apply(rendered, entry.event()));
            }
        }
        return new Feed(visible, typeCounts);
    }

    private static void select(
            PriorityQueue<Candidate> selected,
            int cap,
            JournalEntry entry,
            RunningHandoffs.Running handoff,
            String parentId,
            long timestamp,
            long sequence,
            long position) {
        if (selected.size() == cap) {
            Candidate worst = selected.element();
            if (Candidate.compare(timestamp, sequence, position, worst) <= 0) {
                return;
            }
            selected.remove();
        }
        selected.add(new Candidate(entry, handoff, parentId, timestamp, sequence, position));
    }

    private static ActivityEntryDto renderRunning(
            RunningHandoffs.Running handoff, String parentId, Map<String, JournalEntry> requests) {
        List<String> badges = new ArrayList<>(2);
        badges.add(ActivityEntryDto.BADGE_RUNNING);
        JournalEntry request = handoff.requestId() == null ? null : requests.get(handoff.requestId());
        if (request != null) {
            badges.add(ActivityEntryDto.BADGE_AFTER_RESPONSE);
        }
        return new ActivityEntryDto(
                // The handoffs of a scheduled run or consumed message share its execution id; the registry's key
                // tells them apart.
                "running:" + (handoff.id() == RunningHandoffs.NONE ? handoff.executionId() : handoff.id()),
                TYPE_ASYNC,
                handoff.startEpochMillis(),
                SEVERITY_WARN,
                asyncSummary(handoff.taskClass()),
                "still running · " + (handoff.hook() == null ? "executor" : handoff.hook()),
                null,
                handoff.traceId(),
                null,
                null,
                null,
                handoff.thread(),
                false,
                parentId,
                null,
                false,
                badges);
    }

    /**
     * The KPI strip over {@code entries}, the journal's retained events, computed as 1.x computes it over its buffers.
     *
     * @param healthStatus the application's health status, or {@code null}
     */
    public ActivityKpiDto kpis(List<JournalEntry> entries, String healthStatus) {
        return kpis(entries, healthStatus, exposure());
    }

    /** The KPI strip as {@link #kpis(List, String)} computes it, its slowest path shown under {@code text}. */
    public ActivityKpiDto kpis(List<JournalEntry> entries, String healthStatus, JournalTextExposure text) {
        JournalTextExposure rule = text == null ? JournalTextExposure.masked() : text;
        Kpis kpis = new Kpis(entries.size());
        for (JournalEntry entry : entries) {
            kpis.add(entry.event());
        }
        return kpis.finish(healthStatus, rule, resolver());
    }

    private static final class Kpis {
        private final long[] requestDurations;
        private int timedRequests;
        private RuntimeEvent slowest;
        private final TrafficRate requests = new TrafficRate();
        private long requestErrors;
        private final TrafficRate statements = new TrafficRate();
        private long slowestQueryNanos = -1;
        private final List<Long> restDurations = new ArrayList<>();
        private long restErrors;
        private final Set<String> exceptionGroups = new HashSet<>();
        private long cacheHits;
        private long cacheMisses;
        private int scheduledFailures;

        Kpis(int capacity) {
            requestDurations = new long[capacity];
        }

        void add(RuntimeEvent event) {
            RuntimeEventPayload payload = event.payload();
            if (payload instanceof HttpPayload http) {
                requests.add(event.epochMillis());
                if (http.status() >= 400) {
                    requestErrors++;
                }
                if (event.durationNanos() >= 0) {
                    long duration = event.durationNanos() / 1_000_000L;
                    requestDurations[timedRequests++] = duration;
                    if (slowest == null || slower(event, duration, slowest)) {
                        slowest = event;
                    }
                }
            } else if (payload instanceof SqlPayload sql && sql.executed()) {
                statements.add(event.epochMillis());
                slowestQueryNanos = Math.max(slowestQueryNanos, event.durationNanos());
            } else if (payload instanceof RestClientPayload rest) {
                restDurations.add(millis(event));
                if (rest.failed() || (rest.status() != null && rest.status() >= 400)) {
                    restErrors++;
                }
            } else if (payload instanceof ExceptionPayload exception && exception.groupId() != null) {
                exceptionGroups.add(exception.groupId());
            } else if (payload instanceof CachePayload cache) {
                if ("HIT".equalsIgnoreCase(cache.operation())) {
                    cacheHits++;
                } else if ("MISS".equalsIgnoreCase(cache.operation())) {
                    cacheMisses++;
                }
            } else if (payload instanceof ScheduledPayload scheduled && scheduled.exceptionClass() != null) {
                scheduledFailures++;
            }
        }

        ActivityKpiDto finish(String healthStatus, JournalTextExposure rule, RouteTemplateResolver routes) {
            RequestLatencyKpis latency = RequestLatencyKpis.empty();
            if (slowest != null && slowest.payload() instanceof HttpPayload http) {
                latency = RequestLatencyKpis.ofDurations(
                        requestDurations,
                        timedRequests,
                        rule.path(http.path()),
                        millis(slowest),
                        http.method(),
                        routeOf(http, routes));
            }
            Long heapUsed = null;
            Long heapMax = null;
            try {
                MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
                heapUsed = heap.getUsed();
                heapMax = heap.getMax() < 0 ? null : heap.getMax();
            } catch (RuntimeException ignored) {
                // Heap metrics are best-effort.
            }
            long cacheReads = cacheHits + cacheMisses;
            return new ActivityKpiDto(
                    round(requests.perMinute()),
                    requests.count == 0 ? 0 : round(100.0 * requestErrors / requests.count),
                    latency.p50Ms(),
                    latency.p95Ms(),
                    latency.slowestPath(),
                    latency.slowestMs(),
                    exceptionGroups.size(),
                    round(statements.perMinute()),
                    slowestQueryNanos < 0 ? null : slowestQueryNanos / 1_000_000L,
                    healthStatus,
                    heapUsed,
                    heapMax,
                    cacheReads == 0 ? null : round(100.0 * cacheHits / cacheReads),
                    scheduledFailures,
                    restDurations.isEmpty() ? null : round(100.0 * restErrors / restDurations.size()),
                    restDurations.isEmpty() ? null : Percentiles.of(restDurations, 95),
                    latency.sampleCount(),
                    latency.slowestRoute(),
                    latency.slowestRouteId(),
                    latency.slowestRouteSource());
        }
    }

    private static String rowType(RuntimeEventPayload payload) {
        if (payload instanceof HttpPayload) return TYPE_REQUEST;
        if (payload instanceof SqlPayload) return TYPE_SQL;
        if (payload instanceof RestClientPayload) return TYPE_REST_CLIENT;
        if (payload instanceof ExceptionPayload) return TYPE_EXCEPTION;
        if (payload instanceof SecurityPayload
                || payload instanceof AuthorizationPayload decision && !decision.granted()) return TYPE_SECURITY;
        if (payload instanceof CachePayload) return TYPE_CACHE;
        if (payload instanceof ScheduledPayload) return TYPE_SCHEDULED;
        if (payload instanceof AsyncHandoffPayload) return TYPE_ASYNC;
        if (payload instanceof MessagingPayload) return TYPE_MESSAGING;
        if (payload instanceof TransactionPayload) return TYPE_TRANSACTION;
        if (payload instanceof MailPayload) return TYPE_MAIL;
        if (payload instanceof FaultTolerancePayload) return TYPE_FAULT_TOLERANCE;
        if (payload instanceof AiPayload) return TYPE_AI;
        if (payload instanceof OrmPayload) return TYPE_ORM;
        if (payload instanceof WebSocketPayload) return TYPE_WEBSOCKET;
        if (payload instanceof AppEventPayload) return TYPE_APP_EVENT;
        if (payload instanceof LifecyclePayload lifecycle && lifecycle.marker()) return TYPE_MARKER;
        if (payload instanceof LogPayload) return TYPE_LOG;
        return null;
    }

    private String rowSeverity(RuntimeEvent event) {
        RuntimeEventPayload payload = event.payload();
        if (payload instanceof HttpPayload http) return requestSeverity(http.status(), millis(event));
        if (payload instanceof SqlPayload sql)
            return sql.failed() ? SEVERITY_ERROR : event.failedOrSlow() ? SEVERITY_SLOW : SEVERITY_OK;
        if (payload instanceof RestClientPayload rest) {
            Integer status = rest.status();
            return rest.failed() || status != null && status >= 500
                    ? SEVERITY_ERROR
                    : status != null && status >= 400
                            ? SEVERITY_WARN
                            : event.failedOrSlow() ? SEVERITY_SLOW : SEVERITY_OK;
        }
        if (payload instanceof ExceptionPayload) return SEVERITY_ERROR;
        if (payload instanceof SecurityPayload security)
            return SecurityPayload.isFailure(Objects.requireNonNullElse(security.type(), ""))
                    ? SEVERITY_WARN
                    : SEVERITY_OK;
        if (payload instanceof AuthorizationPayload) return SEVERITY_WARN;
        if (payload instanceof CachePayload cache)
            return "MISS".equalsIgnoreCase(cache.operation()) ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof ScheduledPayload scheduled)
            return scheduled.exceptionClass() != null ? SEVERITY_ERROR : slowSeverity(event);
        if (payload instanceof AsyncHandoffPayload handoff)
            return handoff.failed() ? SEVERITY_ERROR : handoff.capped() ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof MessagingPayload message) return message.failed() ? SEVERITY_ERROR : SEVERITY_OK;
        if (payload instanceof TransactionPayload transaction)
            return !transaction.begun() ? SEVERITY_ERROR : transaction.rolledBack() ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof MailPayload mail) return mail.sent() ? SEVERITY_OK : SEVERITY_WARN;
        if (payload instanceof FaultTolerancePayload ft)
            return ft.failure() ? SEVERITY_ERROR : ft.protective() ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof AiPayload ai)
            return ai.failed() ? SEVERITY_ERROR : ai.lengthLimited() ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof OrmPayload orm) return orm.partialFlushes() >= 3 ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof WebSocketPayload webSocket)
            return webSocket.failed() ? SEVERITY_ERROR : slowSeverity(event);
        if (payload instanceof AppEventPayload appEvent)
            return AppEventPayload.FAILED.equals(appEvent.outcome())
                    ? SEVERITY_ERROR
                    : AppEventPayload.SKIPPED_NO_TRANSACTION.equals(appEvent.outcome()) ? SEVERITY_WARN : SEVERITY_OK;
        if (payload instanceof LogPayload log)
            return "ERROR".equalsIgnoreCase(log.level()) ? SEVERITY_ERROR : SEVERITY_WARN;
        return SEVERITY_OK;
    }

    private String slowSeverity(RuntimeEvent event) {
        return RequestSlowThreshold.isSlow(millis(event), requestSlowThresholdMs) ? SEVERITY_SLOW : SEVERITY_OK;
    }

    private ActivityEntryDto render(
            JournalEntry journal,
            Function<JournalEntry, String> eventId,
            Map<String, JournalEntry> requests,
            Map<String, String> executions,
            AiCallOwners aiCallOwners,
            Map<String, RequestSelects> selectsByRequest,
            Map<String, Long> lastWorkEnds,
            RouteTemplateResolver routes,
            boolean byIdentity,
            JournalTextExposure text) {
        RuntimeEvent event = journal.event();
        RuntimeEventPayload payload = event.payload();
        String type = rowType(payload);
        if (type == null) {
            return null;
        }
        String severity = rowSeverity(event);
        // A scheduled run or consumed message is identified by its execution id, as a request is by its request id,
        // so its children can name it before it is recorded.
        String id = opensExecution(event) ? event.executionId() : eventId.apply(journal);
        String parentId = parentOf(event, requests, executions, aiCallOwners, byIdentity);
        Long durationMs = millis(event);
        if (payload instanceof HttpPayload http) {
            RequestSelects selects = selectsByRequest.get(event.requestId());
            boolean nPlusOne = selects != null && selects.suspected(nPlusOneThreshold);
            String maskedPath = text.path(http.path());
            String path = maskedPath == null ? "" : maskedPath;
            String summary = (http.method() == null ? "" : http.method() + " ") + path + " → " + http.status();
            return entry(
                    event.requestId() == null ? id : event.requestId(),
                    type,
                    event,
                    severity,
                    summary.trim(),
                    routeDetail(http, routes),
                    durationMs,
                    http.method(),
                    maskedPath,
                    http.status(),
                    event.requestId() != null,
                    null,
                    nPlusOne);
        }
        if (payload instanceof SqlPayload sql) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    truncate(text.sql(sql.sql())),
                    sql.executed()
                            ? sql.dataSource()
                            : sql.provenance() == SqlPayload.Provenance.PREPARATION
                                    ? "SQL preparation; execution not observed"
                                    : "SQL capture; execution unverified",
                    sql.executed() ? durationMs : null,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof RestClientPayload rest) {
            String outcome = rest.failed() || rest.status() == null ? "failed" : String.valueOf(rest.status());
            String restPath = text.path(rest.path());
            String summary = (rest.method() == null ? "" : rest.method() + " ")
                    + (rest.authority() == null ? "" : rest.authority())
                    + (restPath == null ? "" : restPath)
                    + " → " + outcome;
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    summary.trim(),
                    rest.clientType(),
                    durationMs,
                    rest.method(),
                    restPath,
                    rest.status(),
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof ExceptionPayload exception) {
            // As 1.x does, an exception names the request it was raised in.
            JournalEntry owner = event.requestId() == null ? null : requests.get(event.requestId());
            HttpPayload ownerHttp =
                    owner == null ? null : (HttpPayload) owner.event().payload();
            return entry(
                            id,
                            type,
                            event,
                            severity,
                            exception.exceptionClass() == null ? "Exception" : exception.exceptionClass(),
                            null,
                            null,
                            ownerHttp == null ? null : ownerHttp.method(),
                            ownerHttp == null ? null : text.path(ownerHttp.path()),
                            null,
                            false,
                            parentId,
                            false)
                    .withExceptionGroupId(exception.groupId());
        }
        if (payload instanceof SecurityPayload security) {
            String securityType = security.type() == null ? "" : security.type();
            return entry(id, type, event, severity, securityType, null, null, null, null, null, false, parentId, false);
        }
        if (payload instanceof AuthorizationPayload decision) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    authorizationSummary(decision),
                    authorizationDetail(decision, text),
                    event.durationNanos() <= 0 ? null : durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof CachePayload cache) {
            String operation = cache.operation() == null ? "" : cache.operation();
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    (operation + " " + (cache.cacheName() == null ? "" : cache.cacheName())).trim(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof ScheduledPayload scheduled) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    scheduled.task() == null ? "Scheduled task" : scheduled.task(),
                    scheduled.exceptionClass(),
                    durationMs,
                    null,
                    null,
                    null,
                    opensExecution(event),
                    parentId,
                    false);
        }
        if (payload instanceof AsyncHandoffPayload handoff) {
            List<String> badges = new ArrayList<>(2);
            JournalEntry request = event.requestId() == null ? null : requests.get(event.requestId());
            Boolean worked = handoff.workedAfterResponse(lastWorkEnd(lastWorkEnds, handoff));
            boolean afterResponse = worked != null
                    ? worked
                    : request != null
                            && event.epochMillis() + Math.max(0, event.durationNanos()) / 1_000_000L
                                    > request.event().epochMillis()
                                            + Math.max(0, request.event().durationNanos()) / 1_000_000L;
            if (afterResponse) {
                badges.add(ActivityEntryDto.BADGE_AFTER_RESPONSE);
            }
            if (handoff.capped()) {
                badges.add(ActivityEntryDto.BADGE_CAPPED);
            }
            StringBuilder detail = new StringBuilder(handoff.hook() == null ? "executor" : handoff.hook());
            detail.append(" · queued ")
                    .append(Math.max(0, handoff.queuedNanos()) / 1_000_000L)
                    .append(" ms");
            if (handoff.exceptionClass() != null) {
                detail.append(" · ").append(simpleName(handoff.exceptionClass()));
            }
            return new ActivityEntryDto(
                    id,
                    type,
                    event.epochMillis(),
                    severity,
                    asyncSummary(handoff.taskClass()),
                    detail.toString(),
                    durationMs,
                    event.traceId(),
                    null,
                    null,
                    null,
                    event.thread(),
                    false,
                    parentId,
                    null,
                    false,
                    badges);
        }
        if (payload instanceof MessagingPayload message) {
            String summary =
                    (message.sent() ? "→ " : "← ") + (message.destination() == null ? "" : message.destination());
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    summary.trim(),
                    message.broker(),
                    message.sent() ? null : durationMs,
                    null,
                    null,
                    null,
                    !message.sent() && event.requestId() == null && event.executionId() != null,
                    parentId,
                    false);
        }
        if (payload instanceof TransactionPayload transaction) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    transaction.method() == null ? "Transaction" : transaction.method(),
                    transactionDetail(transaction),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof MailPayload mail) {
            // The journal keeps no subject or address (§8), so the row names what it can count.
            String summary = "Email to " + mail.recipients() + (mail.recipients() == 1 ? " recipient" : " recipients");
            String detail = mail.attachments() == 0
                    ? null
                    : mail.attachments() + (mail.attachments() == 1 ? " attachment" : " attachments");
            if (!mail.sent()) {
                detail = (detail == null ? "" : detail + " · ") + "dev-trap: not sent";
            }
            return entry(id, type, event, severity, summary, detail, null, null, null, null, false, parentId, false);
        }
        if (payload instanceof FaultTolerancePayload ft) {
            StringBuilder summary = new StringBuilder(ft.outcome() == null ? "EVENT" : ft.outcome())
                    .append(' ')
                    .append(ft.policy());
            if (ft.policyType() != null && !ft.policyType().isBlank()) {
                summary.append(" (")
                        .append(ft.policyType().toLowerCase(Locale.ROOT).replace('_', ' '))
                        .append(')');
            }
            List<String> details = new ArrayList<>();
            if (ft.target() != null && !ft.target().isBlank()) {
                details.add(ft.target());
            }
            if (ft.attempt() != null) {
                details.add("attempt " + ft.attempt());
            }
            if (ft.state() != null && !ft.state().isBlank()) {
                details.add("state " + ft.state());
            }
            if (ft.failureCategory() != null && !ft.failureCategory().isBlank()) {
                details.add(ft.failureCategory());
            }
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    summary.toString(),
                    details.isEmpty() ? null : String.join(" · ", details),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof AiPayload ai) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    aiSummary(ai),
                    aiDetail(ai),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof OrmPayload orm) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    "Hibernate session" + (orm.persistenceUnit() == null ? "" : " " + orm.persistenceUnit()),
                    ormDetail(orm),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof WebSocketPayload webSocket) {
            String summary = (webSocket.inbound() ? "← " : "→ ")
                    + (webSocket.destination() == null ? webSocket.kind() : webSocket.destination());
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    summary,
                    webSocket.endpoint() == null ? "websocket" : "websocket " + webSocket.endpoint(),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof AppEventPayload appEvent) {
            boolean published = AppEventPayload.PUBLISHED.equals(appEvent.kind());
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    published
                            ? simpleName(appEvent.eventType()) + " published"
                            : (appEvent.listener() == null ? "listener" : appEvent.listener()),
                    published ? appEvent.listeners() + " listeners" : appEventDetail(appEvent),
                    durationMs,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        if (payload instanceof LifecyclePayload lifecycle && lifecycle.marker()) {
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    markerSummary(lifecycle),
                    lifecycle.target(),
                    null,
                    null,
                    null,
                    null,
                    false,
                    null,
                    false);
        }
        if (payload instanceof LogPayload log) {
            String detail = log.logger();
            if (log.exceptionClass() != null) {
                detail = (detail == null ? "" : detail + " · ") + log.exceptionClass();
            }
            return entry(
                    id,
                    type,
                    event,
                    severity,
                    truncate(Objects.requireNonNullElse(text.message(log.template()), "")),
                    detail,
                    null,
                    null,
                    null,
                    null,
                    false,
                    parentId,
                    false);
        }
        return null;
    }

    private ActivityEntryDto entry(
            String id,
            String type,
            RuntimeEvent event,
            String severity,
            String summary,
            String detail,
            Long durationMs,
            String method,
            String path,
            Integer status,
            boolean profileable,
            String parentId,
            boolean sqlNPlusOneSuspected) {
        return new ActivityEntryDto(
                id,
                type,
                event.epochMillis(),
                severity,
                summary,
                detail,
                durationMs,
                event.traceId(),
                method,
                path,
                status,
                event.thread(),
                profileable,
                parentId,
                null,
                sqlNPlusOneSuspected);
    }

    /** An AI call's summary: its operation, model, and provider, such as {@code chat gpt-4o (openai)}. */
    /** Keeps, per handoff execution, when the last SQL statement, REST call, or message recorded under it ended. */
    static void recordWorkEnd(Map<String, Long> lastWorkEnds, RuntimeEvent event) {
        if (!ExecutionIds.isAsync(event.executionId())
                || !(event.payload() instanceof SqlPayload sql && sql.executed()
                        || event.payload() instanceof RestClientPayload
                        || event.payload() instanceof MessagingPayload)) {
            return;
        }
        long end = event.epochMillis() * 1_000L + Math.max(0, event.durationNanos()) / 1_000L;
        lastWorkEnds.merge(event.executionId(), end, Math::max);
    }

    /** When the last work {@link #recordWorkEnd} kept for {@code handoff}'s execution ended, else Long.MIN_VALUE. */
    static long lastWorkEnd(Map<String, Long> lastWorkEnds, AsyncHandoffPayload handoff) {
        Long end = handoff.executionId() == null ? null : lastWorkEnds.get(handoff.executionId());
        return end == null ? Long.MIN_VALUE : end;
    }

    /**
     * A transaction's outcome and declared attributes, such as {@code rolled back (rollback-only) · read-only ·
     * REQUIRES_NEW · REPEATABLE_READ · UnexpectedRollbackException}.
     */
    static String transactionDetail(TransactionPayload transaction) {
        StringBuilder detail = new StringBuilder(
                !transaction.begun() ? "begin failed" : transaction.rolledBack() ? "rolled back" : "committed");
        if (transaction.rollbackOnly()) {
            detail.append(" (rollback-only)");
        }
        if (transaction.readOnly()) {
            detail.append(" · read-only");
        }
        if (!"REQUIRED".equals(transaction.propagation())) {
            detail.append(" · ").append(transaction.propagation());
        }
        if (transaction.isolation() != null) {
            detail.append(" · ").append(transaction.isolation());
        }
        if (transaction.failureClass() != null) {
            int dot = transaction.failureClass().lastIndexOf('.');
            detail.append(" · ").append(transaction.failureClass().substring(dot + 1));
        }
        return detail.toString();
    }

    /** A Hibernate session row's detail, such as {@code 12 statements · 3 flushes (2 auto) · 540 entities}. */
    static String ormDetail(OrmPayload orm) {
        StringBuilder detail = new StringBuilder()
                .append(orm.statements())
                .append(orm.statements() == 1 ? " statement" : " statements");
        int flushes = orm.flushes() + orm.partialFlushes();
        if (flushes > 0) {
            detail.append(" · ").append(flushes).append(flushes == 1 ? " flush" : " flushes");
            if (orm.partialFlushes() > 0) {
                detail.append(" (").append(orm.partialFlushes()).append(" auto)");
            }
        }
        if (orm.entitiesInContext() >= 0) {
            detail.append(" · ").append(orm.entitiesInContext()).append(" entities");
        }
        return detail.toString();
    }

    /** A listener row's detail, such as {@code OrderPlaced · AFTER_COMMIT · skipped, no transaction}. */
    static String appEventDetail(AppEventPayload event) {
        String outcome =
                switch (event.outcome() == null ? "" : event.outcome()) {
                    case AppEventPayload.SKIPPED_NO_TRANSACTION -> "skipped, no transaction";
                    case AppEventPayload.DEFERRED -> "deferred";
                    case AppEventPayload.FAILED ->
                        "failed" + (event.exceptionClass() == null ? "" : ": " + simpleName(event.exceptionClass()));
                    default -> "ran";
                };
        return simpleName(event.eventType()) + " · " + (event.phase() == null ? "IMMEDIATE" : event.phase()) + " · "
                + outcome;
    }

    /** An {@code ASYNC} entry's summary: the task's simple class name, such as {@code Async task OrderMailer}. */
    static String asyncSummary(String taskClass) {
        return "Async task" + (taskClass == null ? "" : " " + simpleName(taskClass));
    }

    /** An authorization decision's summary, such as {@code Request authorization denied}. */
    static String authorizationSummary(AuthorizationPayload decision) {
        String outcome = decision.granted() ? "granted" : "denied";
        if (decision.subject() != null && !decision.subject().isBlank()) {
            return "Method authorization " + outcome + ": " + decision.subject();
        }
        return (decision.request() ? "Request authorization " : "Method authorization ") + outcome;
    }

    /** An authorization decision's authentication state, authority count, and rule as {@code text} allows. */
    static String authorizationDetail(AuthorizationPayload decision, JournalTextExposure text) {
        JournalTextExposure exposure = text == null ? JournalTextExposure.masked() : text;
        StringBuilder detail = new StringBuilder(
                decision.authentication() == null ? AuthorizationPayload.UNKNOWN : decision.authentication());
        if (decision.authorities() > 0) {
            detail.append(" (")
                    .append(decision.authorities())
                    .append(decision.authorities() == 1 ? " authority)" : " authorities)");
        }
        String rule = exposure.authorizationRule(decision.rule());
        if (rule != null) {
            detail.append(" · ").append(rule);
        }
        return detail.toString();
    }

    private static String simpleName(String type) {
        if (type == null) {
            return "event";
        }
        int dot = type.lastIndexOf('.');
        return dot < 0 ? type : type.substring(dot + 1);
    }

    /** What a marker says on the time axis, such as {@code BootUI action} for a change made from a panel. */
    public static String markerSummary(LifecyclePayload marker) {
        return switch (marker.kind()) {
            case LifecyclePayload.ACTION -> "BootUI action";
            case LifecyclePayload.AVAILABILITY -> "Availability changed";
            case LifecyclePayload.CONFIG_REFRESH -> "Configuration refreshed";
            case LifecyclePayload.SHUTDOWN -> "Application shutting down";
            default -> marker.kind();
        };
    }

    private static String aiSummary(AiPayload ai) {
        StringBuilder summary = new StringBuilder(ai.operation() == null ? "AI call" : ai.operation());
        if (ai.model() != null && !ai.model().isBlank()) {
            summary.append(' ').append(ai.model());
        }
        if (ai.provider() != null && !ai.provider().isBlank()) {
            summary.append(" (").append(ai.provider()).append(')');
        }
        return summary.toString();
    }

    /** An AI call's tokens and finish reason, or {@code null} when it reported neither. */
    private static String aiDetail(AiPayload ai) {
        List<String> details = new ArrayList<>(3);
        if (ai.inputTokens() != null) {
            details.add(ai.inputTokens() + " input tokens");
        }
        if (ai.outputTokens() != null) {
            details.add(ai.outputTokens() + " output tokens");
        }
        if (ai.finishReason() != null && !ai.finishReason().isBlank()) {
            details.add("finish " + ai.finishReason());
        }
        return details.isEmpty() ? null : String.join(" · ", details);
    }

    /**
     * The id of the entry {@code event} nests under: its request's, else its execution's, else, for an AI call, the
     * request {@code aiCallOwners} attributes it to, else none. The live feed names only a parent it shows;
     * {@code byIdentity} names it whether or not it was recorded yet, for rows persisted as they are recorded.
     */
    private static String parentOf(
            RuntimeEvent event,
            Map<String, JournalEntry> requests,
            Map<String, String> executions,
            AiCallOwners aiCallOwners,
            boolean byIdentity) {
        if (event.source() == JournalSource.HTTP || opensExecution(event)) {
            return null;
        }
        if (event.requestId() != null) {
            return byIdentity || requests.containsKey(event.requestId()) ? event.requestId() : null;
        }
        if (event.executionId() != null) {
            return byIdentity || executions.containsKey(event.executionId()) ? event.executionId() : null;
        }
        String owner = aiCallOwners.ownerOf(event);
        return owner != null && (byIdentity || requests.containsKey(owner)) ? owner : null;
    }

    /**
     * Renders one batch of newly recorded events for persistence, newest first ({@code docs/PLAN-v2.md} §5.3). Each row
     * names its parent by identity, since a request or execution is recorded after its children. An AI call linked
     * to its request only by trace and time is written on its own, since a request recorded later could change that
     * inference and a written row is never revised. {@code pendingSelects} carries each open request's {@code SELECT}
     * counts from batch to batch, so its N+1 flag is set when it completes; the caller bounds it.
     */
    public List<ActivityEntryDto> renderForCapture(
            List<JournalEntry> batch,
            Function<JournalEntry, String> eventId,
            Map<String, RequestSelects> pendingSelects) {
        return renderForCapture(batch, eventId, pendingSelects, count -> {});
    }

    public List<ActivityEntryDto> renderForCapture(
            List<JournalEntry> batch,
            Function<JournalEntry, String> eventId,
            Map<String, RequestSelects> pendingSelects,
            LongConsumer overflow) {
        return renderForCapture(batch, eventId, pendingSelects, new HashMap<>(), overflow);
    }

    /**
     * Renders as {@link #renderForCapture(List, Function, Map, LongConsumer)} does, with {@code pendingWorkEnds}
     * carrying from batch to batch when the last I/O of each handoff not yet closed ended, since a handoff is recorded
     * once it closes, after its work: its after-response badge then sees I/O an earlier batch held. Each entry is
     * forgotten once its handoff renders; the caller bounds it.
     */
    public List<ActivityEntryDto> renderForCapture(
            List<JournalEntry> batch,
            Function<JournalEntry, String> eventId,
            Map<String, RequestSelects> pendingSelects,
            Map<String, Long> pendingWorkEnds,
            LongConsumer overflow) {
        return durableEvents(batch, eventId, pendingSelects, pendingWorkEnds, overflow).stream()
                .filter(DurableJournalEvent::projectionAvailable)
                .map(DurableJournalEvent::activity)
                .sorted(Comparator.comparingLong(ActivityEntryDto::timestamp).reversed())
                .toList();
    }

    /**
     * Pairs each original journal entry with the projection produced by the same capture rendering logic. Entries
     * with no Live Activity row carry a {@code null} projection so the durable event remains lossless.
     */
    public List<DurableJournalEvent> durableEvents(
            List<JournalEntry> batch,
            Function<JournalEntry, String> eventId,
            Map<String, RequestSelects> pendingSelects,
            Map<String, Long> pendingWorkEnds,
            LongConsumer overflow) {
        CaptureProjection projection =
                prepareCaptureProjection(batch, eventId, pendingSelects, pendingWorkEnds, overflow);
        List<DurableJournalEvent> durable = new ArrayList<>(batch.size());
        for (JournalEntry entry : batch) {
            durable.add(projection.renderEntry(entry));
            forgetCaptureOwner(entry, pendingSelects, pendingWorkEnds);
        }
        return List.copyOf(durable);
    }

    CaptureProjection prepareCaptureProjection(
            List<JournalEntry> batch,
            Function<JournalEntry, String> eventId,
            Map<String, RequestSelects> pendingSelects,
            Map<String, Long> pendingWorkEnds,
            LongConsumer overflow) {
        RouteTemplateResolver routes = resolver();
        for (JournalEntry entry : batch) {
            RuntimeEvent event = entry.event();
            recordWorkEnd(pendingWorkEnds, event);
            if (event.payload() instanceof SqlPayload sql
                    && sql.executed()
                    && event.requestId() != null
                    && !countSelect(pendingSelects, event, sql)) {
                overflow.accept(1);
            }
        }
        // Learns no request, so it infers no parent from a trace.
        AiCallOwners aiCallOwners = new AiCallOwners();
        return entry -> new DurableJournalEvent(
                entry,
                render(
                        JournalEntryDiskView.of(entry),
                        eventId,
                        Map.of(),
                        Map.of(),
                        aiCallOwners,
                        pendingSelects,
                        pendingWorkEnds,
                        routes,
                        true,
                        JournalTextExposure.masked()));
    }

    static void forgetCaptureOwner(
            JournalEntry entry, Map<String, RequestSelects> pendingSelects, Map<String, Long> pendingWorkEnds) {
        if (entry.event().source() == JournalSource.HTTP && entry.event().requestId() != null) {
            pendingSelects.remove(entry.event().requestId());
        }
        if (entry.event().payload() instanceof AsyncHandoffPayload handoff && handoff.executionId() != null) {
            pendingWorkEnds.remove(handoff.executionId());
        }
    }

    @FunctionalInterface
    interface CaptureProjection {
        DurableJournalEvent renderEntry(JournalEntry entry);
    }

    /** Whether {@code event} is the entry of an execution: a scheduled run or a consumed message. */
    private static boolean opensExecution(RuntimeEvent event) {
        if (event.executionId() == null || event.requestId() != null) {
            return false;
        }
        return event.payload() instanceof ScheduledPayload
                || (event.payload() instanceof MessagingPayload message && !message.sent())
                || (event.payload() instanceof WebSocketPayload webSocket && webSocket.opensExecution());
    }

    private String requestSeverity(int status, Long durationMs) {
        if (status >= 500) {
            return SEVERITY_ERROR;
        }
        if (status >= 400) {
            return SEVERITY_WARN;
        }
        return RequestSlowThreshold.isSlow(durationMs, requestSlowThresholdMs) ? SEVERITY_SLOW : SEVERITY_OK;
    }

    /** The route a request was grouped under, when it is a template rather than its own path. */
    private static String routeDetail(HttpPayload http, RouteTemplateResolver routes) {
        RouteLabel label = routeOf(http, routes);
        return label.source().isTemplate()
                        && label.route() != null
                        && !label.route().equals(http.path())
                ? label.route()
                : null;
    }

    private static RouteLabel routeOf(HttpPayload http, RouteTemplateResolver routes) {
        return RouteLabel.of(http.method(), http.path(), http.routeTemplate(), http.operation(), routes);
    }

    private static Set<String> requestsOnRoute(
            Map<String, JournalEntry> requests, String route, RouteTemplateResolver routes) {
        Set<String> matching = new HashSet<>();
        requests.forEach((requestId, entry) -> {
            RouteLabel label = routeOf((HttpPayload) entry.event().payload(), routes);
            if (route.equals(label.id()) || route.equals(label.route())) {
                matching.add(requestId);
            }
        });
        return matching;
    }

    private RouteTemplateResolver resolver() {
        try {
            RouteTemplateResolver resolver = declaredRoutes.get();
            return resolver == null ? RouteTemplateResolver.empty() : resolver;
        } catch (RuntimeException ex) {
            return RouteTemplateResolver.empty();
        }
    }

    public static final class RequestSelects {
        private final Map<String, Integer> counts = new HashMap<>();
        private String first;
        private long firstNanos;
        private long firstMillis;

        RequestSelects() {}

        RequestSelects(RequestSelects source) {
            counts.putAll(source.counts);
            first = source.first;
            firstNanos = source.firstNanos;
            firstMillis = source.firstMillis;
        }

        boolean suspected(int threshold) {
            return first != null
                    && !first.isBlank()
                    && counts.entrySet().stream()
                            .anyMatch(entry -> entry.getValue() >= threshold
                                    && !entry.getKey().equals(first));
        }

        int size() {
            return counts.size();
        }
    }

    /** Returns false when a fingerprint replaces another at the per-request cap. */
    private static boolean countSelect(Map<String, RequestSelects> byRequest, RuntimeEvent event, SqlPayload sql) {
        String fingerprint = SqlShapes.fingerprint(sql.sql());
        boolean select = SqlStatementNormalizer.isSelectFingerprint(fingerprint);
        if (fingerprint.length() > MAX_SELECT_FINGERPRINT_LENGTH) {
            try {
                fingerprint = HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256")
                                .digest(fingerprint.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 is required for bounded SELECT tracking", ex);
            }
        }
        RequestSelects request = byRequest.computeIfAbsent(event.requestId(), id -> new RequestSelects());
        long start = SqlPayload.startNanos(event);
        if (request.first == null
                || start < request.firstNanos
                || (start == request.firstNanos && event.epochMillis() < request.firstMillis)) {
            request.first = fingerprint;
            request.firstNanos = start;
            request.firstMillis = event.epochMillis();
        }
        if (!select) return true;
        Map<String, Integer> selects = request.counts;
        boolean overflow = false;
        if (!selects.containsKey(fingerprint) && selects.size() >= MAX_SELECTS_PER_REQUEST) {
            String leastFrequent = selects.entrySet().stream()
                    .min(Map.Entry.comparingByValue())
                    .orElseThrow()
                    .getKey();
            selects.remove(leastFrequent);
            overflow = true;
        }
        selects.merge(fingerprint, 1, Integer::sum);
        return !overflow;
    }

    private static Long millis(RuntimeEvent event) {
        return event.durationNanos() < 0 ? null : event.durationNanos() / 1_000_000L;
    }

    private static String truncate(String value) {
        return value.length() <= MAX_SUMMARY ? value : value.substring(0, MAX_SUMMARY) + "…";
    }

    private static boolean slower(RuntimeEvent event, long duration, RuntimeEvent other) {
        int byDuration = Long.compare(duration, other.durationNanos() / 1_000_000L);
        if (byDuration != 0) {
            return byDuration > 0;
        }
        if (event.epochMillis() != other.epochMillis()) {
            return event.epochMillis() > other.epochMillis();
        }
        return event.requestId() != null
                && (other.requestId() == null || event.requestId().compareTo(other.requestId()) < 0);
    }

    private static final class TrafficRate {
        private int count;
        private long min = Long.MAX_VALUE;
        private long max = Long.MIN_VALUE;

        void add(long timestamp) {
            count++;
            min = Math.min(min, timestamp);
            max = Math.max(max, timestamp);
        }

        double perMinute() {
            long spanMs = max - min;
            return count < 2 || spanMs <= 0 ? count : count / Math.max(spanMs / 60_000.0, 1.0 / 60);
        }
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record Candidate(
            JournalEntry journal,
            RunningHandoffs.Running handoff,
            String parentId,
            long timestamp,
            long sequence,
            long position) {

        static final Comparator<Candidate> ORDER =
                (left, right) -> compare(left.timestamp, left.sequence, left.position, right);

        static int compare(long timestamp, long sequence, long position, Candidate other) {
            int time = Long.compare(timestamp, other.timestamp);
            if (time != 0) {
                return time;
            }
            int seq = Long.compare(sequence, other.sequence);
            return seq != 0 ? seq : Long.compare(other.position, position);
        }
    }

    /** The rendered feed and its per-type counts over every rendered entry, before filtering. */
    public record Feed(List<ActivityEntryDto> entries, Map<String, Integer> typeCounts) {

        public Feed {
            entries = List.copyOf(entries);
            typeCounts = Map.copyOf(typeCounts);
        }
    }

    /**
     * Which entries the feed shows. Every field is optional.
     *
     * @param type an entry type, such as {@code SQL}
     * @param severity a severity, such as {@code ERROR}
     * @param since only entries strictly after this epoch millisecond
     * @param route a route, as {@code METHOD /template} or {@code /template}: its requests and their children
     * @param runId a run id; another run than the journal's shows nothing
     * @param requestId one request and its children
     * @param noRequest only work outside any request: executions, their children, and work on no request's thread
     */
    public record Filter(
            String type, String severity, long since, String route, String runId, String requestId, boolean noRequest) {

        public static final Filter NONE = new Filter(null, null, 0, null, null, null, false);

        public Filter {
            type = BlankStrings.blankToNullTrimmed(type);
            severity = BlankStrings.blankToNullTrimmed(severity);
            route = BlankStrings.blankToNullTrimmed(route);
            runId = BlankStrings.blankToNullTrimmed(runId);
            requestId = BlankStrings.blankToNullTrimmed(requestId);
        }

        boolean acceptsMetadata(long timestamp, String rowType) {
            return timestamp > since && (type == null || rowType.equalsIgnoreCase(type));
        }

        boolean filtersOwner(Set<String> routeRequests) {
            return requestId != null || routeRequests != null || noRequest;
        }

        boolean acceptsOwner(String request, Set<String> routeRequests) {
            if (requestId != null && !requestId.equals(request)) {
                return false;
            }
            if (routeRequests != null && (request == null || !routeRequests.contains(request))) {
                return false;
            }
            return !noRequest || request == null;
        }
    }
}
