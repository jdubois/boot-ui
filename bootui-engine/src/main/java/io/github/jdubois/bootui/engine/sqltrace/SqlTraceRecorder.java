package io.github.jdubois.bootui.engine.sqltrace;

import io.github.jdubois.bootui.core.dto.CaptureRetentionDto;
import io.github.jdubois.bootui.core.dto.SqlTraceEntryDto;
import io.github.jdubois.bootui.core.dto.SqlTraceGroupDto;
import io.github.jdubois.bootui.core.dto.SqlTraceReport;
import io.github.jdubois.bootui.core.dto.SqlTraceStatsDto;
import io.github.jdubois.bootui.engine.activity.BootUiJdbcCaptureGuard;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.CorrelationSource;
import io.github.jdubois.bootui.engine.correlation.ExecutionIds;
import io.github.jdubois.bootui.engine.correlation.RequestPhase;
import io.github.jdubois.bootui.engine.correlation.RequestPhases;
import io.github.jdubois.bootui.engine.correlation.ThreadKinds;
import io.github.jdubois.bootui.engine.javaagent.AgentCodePaths;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.javaagent.RequestInputSinks;
import io.github.jdubois.bootui.engine.journal.ApplicationFrames;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventPublisher;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.journal.SqlCaptureScopes;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.journal.SqlPayload.Provenance;
import io.github.jdubois.bootui.engine.retention.TieredCaptureBuffer;
import io.github.jdubois.bootui.engine.telemetry.SpanEnricher;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.CorrelationContextProvider;
import io.github.jdubois.bootui.spi.IdleReclaimable;
import io.github.jdubois.bootui.spi.MemoryOffloadable;
import io.github.jdubois.bootui.spi.ThreadKind;
import io.github.jdubois.bootui.spi.ThreadKindClassifier;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * In-memory, bounded buffer of recently executed JDBC statements.
 *
 * <p>This is the hand-written replacement for the listener/registry that a
 * third-party JDBC proxy library (such as datasource-proxy or p6spy) would
 * provide. It is thread-safe and capped at {@code maxEntries} so it never grows
 * unbounded. Retention is failure-preserving ({@link TieredCaptureBuffer}): a
 * bounded share of the capacity is reserved for failed and slow executions, so
 * routine executions are evicted first and a flood of fast queries cannot evict
 * the most recent failures.</p>
 *
 * <p>Recording can be paused and resumed at runtime without unwrapping the
 * {@code DataSource}: {@link #setRecording(boolean)} flips a flag that
 * {@link #record} honours. The recorder also tracks which {@code DataSource}
 * beans were actually wrapped, so the panel can distinguish "no data source"
 * from "tracing disabled".</p>
 */
public final class SqlTraceRecorder implements IdleReclaimable, RuntimeEventPublisher, MemoryOffloadable {

    static final int TOP_STATEMENTS_LIMIT = 20;

    /** Kind of JDBC statement the execution originated from. */
    public enum StatementType {
        STATEMENT,
        PREPARED,
        CALLABLE
    }

    /** Coarse SQL classification derived from the statement text. */
    public enum Category {
        SELECT,
        INSERT,
        UPDATE,
        DELETE,
        DDL,
        OTHER
    }

    /**
     * A single immutable captured execution. Parameter bindings are only retained
     * when capture is enabled; callers decide whether to expose them.
     *
     * <p>{@code durationMicros} is the exact recorded duration. Statements are timed in nanoseconds and
     * recorded in microseconds because an ordinary local-database statement finishes well inside one
     * millisecond; {@link #durationMillis()} is derived from it by rounding, for readers whose contract is
     * a whole-millisecond count.</p>
     */
    public record CapturedStatement(
            long id,
            long timestamp,
            String sql,
            StatementType statementType,
            Category category,
            long durationMicros,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread,
            String traceId,
            List<String> parameters,
            String callSite,
            String requestId,
            String executionId,
            String threadKind,
            String requestPhase,
            Provenance provenance) {
        /** A captured JDBC execution, preserving the original constructor's contract. */
        public CapturedStatement(
                long id,
                long timestamp,
                String sql,
                StatementType statementType,
                Category category,
                long durationMicros,
                boolean success,
                String errorMessage,
                Long affectedRows,
                int batchSize,
                String connectionId,
                String thread,
                String traceId,
                List<String> parameters,
                String callSite,
                String requestId,
                String executionId,
                String threadKind,
                String requestPhase) {
            this(
                    id,
                    timestamp,
                    sql,
                    statementType,
                    category,
                    durationMicros,
                    success,
                    errorMessage,
                    affectedRows,
                    batchSize,
                    connectionId,
                    thread,
                    traceId,
                    parameters,
                    callSite,
                    requestId,
                    executionId,
                    threadKind,
                    requestPhase,
                    Provenance.EXECUTION);
        }

        public boolean executed() {
            return provenance == Provenance.EXECUTION;
        }

        /** Without BootUI's execution identity. */
        public CapturedStatement(
                long id,
                long timestamp,
                String sql,
                StatementType statementType,
                Category category,
                long durationMicros,
                boolean success,
                String errorMessage,
                Long affectedRows,
                int batchSize,
                String connectionId,
                String thread,
                String traceId,
                List<String> parameters,
                String callSite,
                String requestId,
                String executionId,
                String threadKind) {
            this(
                    id,
                    timestamp,
                    sql,
                    statementType,
                    category,
                    durationMicros,
                    success,
                    errorMessage,
                    affectedRows,
                    batchSize,
                    connectionId,
                    thread,
                    traceId,
                    parameters,
                    callSite,
                    requestId,
                    executionId,
                    threadKind,
                    null);
        }

        /** Without the thread kind. */
        public CapturedStatement(
                long id,
                long timestamp,
                String sql,
                StatementType statementType,
                Category category,
                long durationMicros,
                boolean success,
                String errorMessage,
                Long affectedRows,
                int batchSize,
                String connectionId,
                String thread,
                String traceId,
                List<String> parameters,
                String callSite,
                String requestId,
                String executionId) {
            this(
                    id,
                    timestamp,
                    sql,
                    statementType,
                    category,
                    durationMicros,
                    success,
                    errorMessage,
                    affectedRows,
                    batchSize,
                    connectionId,
                    thread,
                    traceId,
                    parameters,
                    callSite,
                    requestId,
                    executionId,
                    null);
        }

        /** Without BootUI's execution identity. */
        public CapturedStatement(
                long id,
                long timestamp,
                String sql,
                StatementType statementType,
                Category category,
                long durationMicros,
                boolean success,
                String errorMessage,
                Long affectedRows,
                int batchSize,
                String connectionId,
                String thread,
                String traceId,
                List<String> parameters,
                String callSite,
                String requestId) {
            this(
                    id,
                    timestamp,
                    sql,
                    statementType,
                    category,
                    durationMicros,
                    success,
                    errorMessage,
                    affectedRows,
                    batchSize,
                    connectionId,
                    thread,
                    traceId,
                    parameters,
                    callSite,
                    requestId,
                    null);
        }

        public CapturedStatement {
            parameters = parameters == null ? List.of() : List.copyOf(parameters);
            provenance = provenance == null ? Provenance.UNKNOWN : provenance;
        }

        /** A captured execution without BootUI's request identity. */
        public CapturedStatement(
                long id,
                long timestamp,
                String sql,
                StatementType statementType,
                Category category,
                long durationMicros,
                boolean success,
                String errorMessage,
                Long affectedRows,
                int batchSize,
                String connectionId,
                String thread,
                String traceId,
                List<String> parameters,
                String callSite) {
            this(
                    id,
                    timestamp,
                    sql,
                    statementType,
                    category,
                    durationMicros,
                    success,
                    errorMessage,
                    affectedRows,
                    batchSize,
                    connectionId,
                    thread,
                    traceId,
                    parameters,
                    callSite,
                    null);
        }

        /** The exact duration rounded to whole milliseconds. */
        public long durationMillis() {
            return SqlDurations.roundedMillis(durationMicros);
        }
    }

    private final boolean enabled;
    private final boolean captureParameters;
    private final boolean captureCallSite;
    private final int maxEntries;
    private final long slowQueryThresholdMillis;
    private final long slowQueryThresholdMicros;
    private final int maxSqlLength;
    private final int maxParameterLength;
    private final int nPlusOneThreshold;

    private final TieredCaptureBuffer<CapturedStatement> buffer;
    // Guarded by the buffer. Never retain an evicted statement's text or keep a request past its last row.
    private final Map<String, RequestHead> requestHeads = new HashMap<>();

    private static final class RequestHead {
        long firstId = Long.MAX_VALUE;
        int retained;
        String evictedShape;
    }

    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong totalCaptured = new AtomicLong();
    private final AtomicBoolean recording;
    private volatile boolean idleSuspended = false;
    private final Set<String> dataSourceNames = new ConcurrentSkipListSet<>();
    private final SqlCaptureScopes sqlCaptureScopes = new SqlCaptureScopes();
    private final Object journalBindingLock = new Object();
    private static final int MAX_TRACKED_OPEN_CHECKOUTS = 4_096;

    private static final class CheckoutRef extends WeakReference<Object> {
        final ConnectionCheckout checkout;

        CheckoutRef(ConnectionCheckout checkout, Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.checkout = checkout;
        }
    }

    private long journalGeneration;
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final CorrelationSource correlation = new CorrelationSource();
    private final ThreadKinds threadKinds = new ThreadKinds();
    private final ReferenceQueue<Object> collectedCheckouts = new ReferenceQueue<>();
    private final ConcurrentHashMap<ConnectionCheckout, CheckoutRef> openCheckouts = new ConcurrentHashMap<>();
    private final AtomicInteger openCheckoutCount = new AtomicInteger();
    private final AtomicBoolean openCheckoutsOverflowed = new AtomicBoolean();
    private final AtomicLong collectedUnclosedCount = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicLong> collectedUnclosedByDataSource = new ConcurrentHashMap<>();
    private volatile RequestPhases requestPhases;
    private volatile SpanEnricher spanEnricher = SpanEnricher.NO_OP;
    private volatile RuntimeEventSink journal = RuntimeEventSink.NONE;

    /** A recorder reserving the default share of its buffer for failed and slow executions. */
    public SqlTraceRecorder(
            boolean enabled,
            boolean recording,
            boolean captureParameters,
            boolean captureCallSite,
            int maxEntries,
            long slowQueryThresholdMillis,
            int maxSqlLength,
            int maxParameterLength,
            int nPlusOneThreshold) {
        this(
                enabled,
                recording,
                captureParameters,
                captureCallSite,
                maxEntries,
                slowQueryThresholdMillis,
                maxSqlLength,
                maxParameterLength,
                nPlusOneThreshold,
                TieredCaptureBuffer.DEFAULT_RESERVED_SHARE_PERCENT);
    }

    /**
     * @param reservedSharePercent share of {@code maxEntries} reserved for failed and slow executions
     *     ({@code bootui.sql-trace.reserved-share-percent}); {@code 0} evicts strictly oldest first
     */
    public SqlTraceRecorder(
            boolean enabled,
            boolean recording,
            boolean captureParameters,
            boolean captureCallSite,
            int maxEntries,
            long slowQueryThresholdMillis,
            int maxSqlLength,
            int maxParameterLength,
            int nPlusOneThreshold,
            int reservedSharePercent) {
        this.enabled = enabled;
        this.recording = new AtomicBoolean(recording);
        this.captureParameters = captureParameters;
        this.captureCallSite = captureCallSite;
        this.maxEntries = Math.max(1, maxEntries);
        this.slowQueryThresholdMillis = Math.max(0, slowQueryThresholdMillis);
        // A threshold too large to express in microseconds cannot be reached by any recorded duration, so it
        // is held as 0 (never slow) instead of overflowing into a negative bound that would flag everything.
        this.slowQueryThresholdMicros =
                this.slowQueryThresholdMillis > Long.MAX_VALUE / 1_000L ? 0L : this.slowQueryThresholdMillis * 1_000L;
        this.maxSqlLength = Math.max(16, maxSqlLength);
        this.maxParameterLength = Math.max(8, maxParameterLength);
        this.nPlusOneThreshold = Math.max(2, nPlusOneThreshold);
        this.buffer = new TieredCaptureBuffer<>(this.maxEntries, reservedSharePercent);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isRecording() {
        return recording.get();
    }

    public void setRecording(boolean value) {
        boolean changed = recording.getAndSet(value) != value;
        if (changed) {
            notifyListeners();
        }
    }

    public boolean isCaptureParameters() {
        return captureParameters;
    }

    public boolean isCaptureCallSite() {
        return captureCallSite;
    }

    /**
     * Replaces the source of the request id stamped on each captured statement ({@code docs/PLAN-v2.md} §5.1).
     * Defaults to the thread's {@link BootUiCorrelation} scope. The Quarkus adapter installs a provider that also reads
     * the request's Vert.x context, because blocking SQL runs on a worker thread. Passing {@code null} restores the
     * default.
     */
    public void setCorrelationContextProvider(CorrelationContextProvider correlationProvider) {
        correlation.set(correlationProvider);
    }

    /**
     * Replaces the classifier of the thread kind stamped on each capture ({@code docs/PLAN-v2.md} §5.1): each adapter
     * installs one that knows its own threads. Defaults to classifying virtual threads only; {@code null} restores it.
     */
    /**
     * Installs the runtime journal ({@code docs/PLAN-v2.md} §5.2), which receives each recorded statement right after
     * the buffer does. {@code null} restores the default, which publishes nothing.
     */
    @Override
    public void setRuntimeEventSink(RuntimeEventSink journal) {
        RuntimeEventSink installed = journal == null ? RuntimeEventSink.NONE : journal;
        synchronized (journalBindingLock) {
            this.journal = installed;
            journalGeneration++;
        }
        SqlCaptureScopes.Snapshot scope = sqlCaptureScopes.snapshot();
        scope.executions().forEach(name -> installed.registerSqlCapture(name, Provenance.EXECUTION));
        scope.preparations().forEach(name -> installed.registerSqlCapture(name, Provenance.PREPARATION));
        if (scope.incomplete()) {
            installed.registerSqlCapture(null, Provenance.UNKNOWN);
        }
    }

    public void setThreadKindClassifier(ThreadKindClassifier classifier) {
        threadKinds.set(classifier);
    }

    /**
     * Installs the phase markers of recent requests ({@code docs/PLAN-v2.md} §5.1), so each statement records the phase
     * of its request it ran in, such as {@code RESPONSE} for lazy loading during body serialization. {@code null}, the
     * default, records no phase.
     */
    public void setRequestPhases(RequestPhases requestPhases) {
        this.requestPhases = requestPhases;
    }

    private RequestPhase requestPhase(String requestId, String executionId) {
        RequestPhases phases = requestPhases;
        // A task the agent propagated runs beside its request, so the request's phase says nothing about it: stamping
        // RESPONSE on its statements would report work after the response as lazy loading in the response.
        if (phases == null || requestId == null || ExecutionIds.isAsync(executionId)) {
            return null;
        }
        try {
            return phases.phaseOf(requestId);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Installs the {@link SpanEnricher} used to stamp {@code bootui.sql.*} depth attributes on the active
     * request span as statements are recorded. Defaults to {@link SpanEnricher#NO_OP}; each adapter installs
     * the OpenTelemetry-backed enricher only when OpenTelemetry tracing is present. Passing {@code null}
     * restores the no-op, so an adapter that never calls this is unaffected.
     */
    public void setSpanEnricher(SpanEnricher spanEnricher) {
        this.spanEnricher = spanEnricher == null ? SpanEnricher.NO_OP : spanEnricher;
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    public long getSlowQueryThresholdMillis() {
        return slowQueryThresholdMillis;
    }

    /** Executions of {@link #getMaxEntries()} reserved for failed and slow executions. */
    public int getReservedCapacity() {
        return buffer.reservedCapacity();
    }

    /**
     * Whether a duration exceeds the configured slow-query threshold. The threshold stays configured in
     * whole milliseconds ({@code bootui.sql-trace.slow-query-threshold-millis}); only the comparison unit is
     * microseconds, so the semantics of the property are unchanged.
     */
    public boolean isSlow(long durationMicros) {
        return slowQueryThresholdMicros > 0 && durationMicros >= slowQueryThresholdMicros;
    }

    /**
     * Whether an execution belongs in the reserved share: it failed, or it reached the slow-query threshold. The one
     * rule both this recorder and the Live Activity persistence capture apply.
     */
    public static boolean isFailedOrSlow(boolean success, boolean slow) {
        return !success || slow;
    }

    /** Remembers a {@code DataSource} bean that BootUI wrapped for tracing. */
    public void registerDataSource(String name) {
        if (name != null && !name.isBlank()) {
            dataSourceNames.add(name);
        }
    }

    /** Registers a successfully installed feeder, never a claim about SQL outside that feeder's scope. */
    public void registerCaptureSource(String name, Provenance provenance) {
        if (!enabled) {
            return;
        }
        if (sqlCaptureScopes.register(name, provenance)) {
            journal.registerSqlCapture(name, provenance);
        }
    }

    public List<String> dataSourceNames() {
        return List.copyOf(dataSourceNames);
    }

    public boolean hasWrappedDataSource() {
        return !dataSourceNames.isEmpty();
    }

    /**
     * Records one execution, truncating oversized SQL and evicting per the failure-preserving policy when full.
     * A failed statement or one at or above the slow-query threshold is eligible for the reserved share. The duration
     * is taken in microseconds so sub-millisecond statements — the normal case against a local database —
     * contribute their real cost to every aggregate instead of collapsing to zero.
     */
    public void record(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationMicros,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread) {
        recordNanos(
                statementType,
                category,
                sql,
                parameters,
                Math.max(0, durationMicros) * 1_000,
                success,
                errorMessage,
                affectedRows,
                batchSize,
                connectionId,
                thread);
    }

    /**
     * Records one execution timed in nanoseconds, as the JDBC proxy times it: the panel keeps microseconds, and the
     * runtime journal the nanoseconds ({@code docs/PLAN-v2.md} §5.2).
     */
    public void recordNanos(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationNanos,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread) {
        recordNanos(
                statementType,
                category,
                sql,
                parameters,
                durationNanos,
                success,
                errorMessage,
                affectedRows,
                batchSize,
                connectionId,
                thread,
                null);
    }

    public void recordNanos(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationNanos,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread,
            String dataSource) {
        // This overload predates the explicit batch flag: a batch size of zero was an ordinary execution.
        recordNanos(
                statementType,
                category,
                sql,
                parameters,
                durationNanos,
                success,
                errorMessage,
                affectedRows,
                batchSize,
                connectionId,
                thread,
                dataSource,
                batchSize > 0);
    }

    /**
     * Records one execution, stating whether it was a JDBC batch, which the runtime journal needs ({@link
     * SqlPayload#batchSize()}): an ordinary execution publishes a batch size of {@code 1}, a batch the number of
     * parameter sets it submitted, and a batch whose size the proxy did not track {@code 0}, unknown, never read as
     * unbatched. The panel keeps the {@code batchSize} given, {@code 0} for an ordinary execution.
     *
     * @param batch whether the execution was {@code executeBatch} or {@code executeLargeBatch}
     */
    public void recordNanos(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationNanos,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread,
            String dataSource,
            boolean batch) {
        capture(
                statementType,
                category,
                sql,
                parameters,
                durationNanos,
                success,
                errorMessage,
                affectedRows,
                batchSize,
                connectionId,
                thread,
                dataSource,
                Provenance.EXECUTION,
                batch ? Math.max(0, batchSize) : 1,
                null,
                false);
    }

    /**
     * Records JDBC execution with an observed row count. When {@code deferResultSet} is true, the returned handle
     * publishes the immutable event only after the result set reaches a terminal state.
     */
    public DeferredSqlEvent recordJdbcNanos(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationNanos,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread,
            String dataSource,
            boolean batch,
            Long rowCount,
            boolean deferResultSet) {
        return capture(
                statementType,
                category,
                sql,
                parameters,
                durationNanos,
                success,
                errorMessage,
                affectedRows,
                batchSize,
                connectionId,
                thread,
                dataSource,
                Provenance.EXECUTION,
                batch ? Math.max(0, batchSize) : 1,
                rowCount,
                deferResultSet);
    }

    /** Records only SQL inspection: no JDBC execution, outcome, or elapsed database time was observed. */
    public void recordPreparation(String sql, String dataSource) {
        registerCaptureSource(dataSource, Provenance.PREPARATION);
        capture(
                StatementType.PREPARED,
                SqlTracingProxies.categoryOf(sql),
                sql,
                List.of(),
                0,
                true,
                null,
                null,
                0,
                null,
                Thread.currentThread().getName(),
                dataSource,
                Provenance.PREPARATION,
                0,
                null,
                false);
    }

    private DeferredSqlEvent capture(
            StatementType statementType,
            Category category,
            String sql,
            List<String> parameters,
            long durationNanos,
            boolean success,
            String errorMessage,
            Long affectedRows,
            int batchSize,
            String connectionId,
            String thread,
            String dataSource,
            Provenance provenance,
            int journalBatchSize,
            Long rowCount,
            boolean deferJournalEvent) {
        if (!enabled || BootUiJdbcCaptureGuard.isSuppressed()) {
            return null;
        }
        CorrelationContext context = correlation.current();
        long nanos = Math.max(0, durationNanos);
        long micros = nanos / 1_000;
        boolean failedOrSlow = isFailedOrSlow(success, isSlow(micros));
        if (!context.sampled() && !failedOrSlow) {
            return null;
        }
        // Whether request input reached this statement's text, on the thread that issued it (docs/PLAN-v2.md §5.16,
        // M5-6b): only while request-value matching is on; never a value or the text kept.
        if (AgentRequestValues.enabled() && context.sampled()) {
            RequestInputSinks.sql(sql, context);
        }
        // A paused or idle-suspended panel skips its own buffer, listeners, and span enrichment, but the runtime
        // journal keeps recording whenever it records SQL (docs/PLAN-v2.md §5.2).
        boolean panel = capturesForPanel();
        JournalBinding binding = deferJournalEvent ? beginJournalCapture() : null;
        boolean toJournal = deferJournalEvent ? binding != null : journal.records(JournalSource.SQL);
        if (!panel && !toJournal) {
            return null;
        }
        ThreadKind threadKind = threadKinds.current();
        long completedNanos = System.nanoTime();
        long timestamp = System.currentTimeMillis();
        RequestPhase phase = requestPhase(context.requestId(), context.executionId());
        // The stack is walked only for what keeps it: the panel's call sites, or the journal's application frames.
        ApplicationFrames frames =
                ApplicationFrames.wanted(panel, captureCallSite, toJournal) ? ApplicationFrames.capture() : null;
        // The issuing thread's innermost instrumented method, when the BootUI agent records code paths (§5.14).
        long codePathStamp = toJournal ? AgentCodePaths.stamp() : 0L;
        String truncatedSql = truncate(sql, maxSqlLength);
        String traceId = resolveTraceId();
        if (panel) {
            // The panel's call site is the one frame formatted on this thread; the journal formats its frames on its
            // dispatcher (M4-18d).
            String callSite = captureCallSite && frames != null ? frames.callSite() : null;
            CapturedStatement entry = new CapturedStatement(
                    sequence.incrementAndGet(),
                    timestamp,
                    truncatedSql,
                    statementType == null ? StatementType.STATEMENT : statementType,
                    category == null ? Category.OTHER : category,
                    micros,
                    success,
                    errorMessage,
                    affectedRows,
                    Math.max(0, batchSize),
                    connectionId,
                    thread,
                    traceId,
                    captureParameters ? List.copyOf(parameters == null ? List.of() : parameters) : List.of(),
                    callSite,
                    context.requestId(),
                    context.executionId(),
                    threadKind.name(),
                    phase == null ? null : phase.name(),
                    provenance);
            retain(entry, failedOrSlow);
        }
        DeferredSqlEvent deferred = null;
        if (toJournal) {
            RuntimeEvent event = sqlEvent(
                    context,
                    traceId,
                    timestamp,
                    nanos,
                    thread,
                    threadKind,
                    failedOrSlow,
                    truncatedSql,
                    success,
                    frames,
                    phase,
                    completedNanos,
                    dataSource,
                    codePathStamp,
                    provenance,
                    journalBatchSize,
                    rowCount);
            if (deferJournalEvent) {
                deferred = new DeferredSqlEvent(this, binding, event);
            } else {
                publish(event);
            }
        }
        if (panel) {
            totalCaptured.incrementAndGet();
            notifyListeners();
            if (provenance == Provenance.EXECUTION) {
                enrichActiveSpan(traceId, context.requestId());
            }
        }
        return deferred;
    }

    /** Builds a statement event stamped when its JDBC execution completed; never throws. */
    private RuntimeEvent sqlEvent(
            CorrelationContext context,
            String traceId,
            long completedEpochMillis,
            long durationNanos,
            String thread,
            ThreadKind threadKind,
            boolean failedOrSlow,
            String sql,
            boolean success,
            ApplicationFrames frames,
            RequestPhase phase,
            long completedNanos,
            String dataSource,
            long codePathStamp,
            Provenance provenance,
            int batchSize,
            Long rowCount) {
        return RuntimeEvent.of(
                JournalSource.SQL,
                RuntimeEvent.startMillis(completedEpochMillis, durationNanos),
                durationNanos,
                context,
                traceId,
                thread,
                threadKind,
                failedOrSlow,
                new SqlPayload(
                        sql,
                        null,
                        dataSource == null ? context.dataSource() : dataSource,
                        !success,
                        frames,
                        phase,
                        completedNanos,
                        codePathStamp,
                        provenance,
                        batchSize,
                        rowCount));
    }

    /** Publishes an immediate statement event; never throws. */
    private void publish(RuntimeEvent event) {
        try {
            journal.offer(event);
        } catch (RuntimeException ex) {
            // Publishing never disturbs the statement it observes.
        }
    }

    private JournalBinding beginJournalCapture() {
        synchronized (journalBindingLock) {
            RuntimeEventSink sink = journal;
            RuntimeEventSink.DeferredCapture capture = sink.beginCapture(JournalSource.SQL);
            return capture == null ? null : new JournalBinding(sink, capture, journalGeneration);
        }
    }

    private void publishDeferred(JournalBinding binding, RuntimeEvent event) {
        synchronized (journalBindingLock) {
            try {
                if (journal != binding.sink() || journalGeneration != binding.generation()) {
                    binding.capture().discard(event);
                } else {
                    binding.capture().offer(event);
                }
            } catch (RuntimeException ex) {
                // Deferred publishing never disturbs result-set consumption.
            }
        }
    }

    private record JournalBinding(RuntimeEventSink sink, RuntimeEventSink.DeferredCapture capture, long generation) {}

    /** Completes one deferred SQL journal event once its result-set row count is known or unavailable. */
    public static final class DeferredSqlEvent {

        private final SqlTraceRecorder owner;
        private final JournalBinding binding;
        private final RuntimeEvent event;
        private final AtomicBoolean completed = new AtomicBoolean();

        private DeferredSqlEvent(SqlTraceRecorder owner, JournalBinding binding, RuntimeEvent event) {
            this.owner = owner;
            this.binding = binding;
            this.event = event;
        }

        /** Publishes the event with an exact row count, or {@code null} when the count could not be established. */
        public void complete(Long rowCount) {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            SqlPayload payload = (SqlPayload) event.payload();
            owner.publishDeferred(binding, event.withPayload(payload.withRowCount(rowCount)));
        }
    }

    /**
     * Whether the SQL Trace panel captures statements now: capture is installed, recording is on, and the panel is not
     * suspended while idle. The runtime journal may still record statements when this is {@code false}.
     */
    public boolean capturesForPanel() {
        return enabled && !idleSuspended && recording.get();
    }

    /** Whether an active runtime journal can retain JDBC row-count observations now. */
    public boolean recordsSqlRowCounts() {
        RuntimeEventSink sink = journal;
        return enabled
                && !BootUiJdbcCaptureGuard.isSuppressed()
                && !sink.paused()
                && sink.records(JournalSource.SQL)
                && correlation.current().sampled();
    }

    /**
     * Starts following a logical connection the application has just obtained ({@code docs/PLAN-v2.md} §5.2), or
     * returns {@code null} when nothing is recorded now, so the proxy keeps no state for it.
     *
     * @param dataSource the data source's name, or {@code null}
     * @param waitNanos how long obtaining the connection took
     */
    public ConnectionCheckout checkoutConnection(String dataSource, long waitNanos) {
        // Logical connections only feed the journal, so the panel's pause and idle state do not gate them.
        if (!enabled || BootUiJdbcCaptureGuard.isSuppressed() || !journal.records(JournalSource.CONNECTION)) {
            return null;
        }
        CorrelationContext context = correlation.current();
        long boundedWait = Math.max(0, waitNanos);
        if (!context.sampled() && !isSlow(boundedWait / 1_000)) {
            return null;
        }
        return new ConnectionCheckout(
                dataSource,
                System.currentTimeMillis(),
                System.nanoTime(),
                boundedWait,
                context,
                Thread.currentThread().getName(),
                threadKinds.current(),
                new AtomicInteger(),
                new AtomicBoolean());
    }

    /**
     * Registers an active borrowed connection against a weak reference to its returned proxy so live occupancy reads
     * see unclosed leases without pinning leaked {@code Connection} objects. Excludes BootUI's own work.
     */
    public void trackOpenCheckout(ConnectionCheckout checkout, Object proxyHandle) {
        if (checkout == null
                || proxyHandle == null
                || checkout.closing().get()
                || checkout.released().get()
                || (checkout.context() != null && checkout.context().bootUi())) {
            return;
        }
        drainCollectedCheckouts();
        while (true) {
            int current = openCheckoutCount.get();
            if (current >= MAX_TRACKED_OPEN_CHECKOUTS) {
                openCheckoutsOverflowed.set(true);
                return;
            }
            if (openCheckoutCount.compareAndSet(current, current + 1)) {
                break;
            }
        }
        CheckoutRef ref = new CheckoutRef(checkout, proxyHandle, collectedCheckouts);
        if (openCheckouts.put(checkout, ref) != null) {
            openCheckoutCount.decrementAndGet();
        }
        if ((checkout.closing().get() || checkout.released().get()) && openCheckouts.remove(checkout, ref)) {
            openCheckoutCount.decrementAndGet();
        }
    }

    /**
     * Snapshot of currently open, uncollected connection checkouts at the current monotonic instant.
     */
    public OpenConnectionLease.Snapshot openConnectionsSnapshot() {
        drainCollectedCheckouts();
        long snapshotNanos = System.nanoTime();
        if (openCheckouts.isEmpty()) {
            openCheckoutsOverflowed.set(false);
            return new OpenConnectionLease.Snapshot(
                    List.of(), snapshotNanos, false, collectedUnclosedCount.get(), snapshotCollectedUnclosedByDs());
        }
        List<OpenConnectionLease> active = new ArrayList<>(openCheckouts.size());
        for (Map.Entry<ConnectionCheckout, CheckoutRef> entry : openCheckouts.entrySet()) {
            ConnectionCheckout checkout = entry.getKey();
            CheckoutRef ref = entry.getValue();
            if (checkout.closing().get() || checkout.released().get()) {
                if (openCheckouts.remove(checkout, ref)) {
                    openCheckoutCount.decrementAndGet();
                }
                continue;
            }
            if (ref.get() == null) {
                if (openCheckouts.remove(checkout, ref)) {
                    openCheckoutCount.decrementAndGet();
                    if (!checkout.closing().get() && !checkout.released().get()) {
                        recordCollectedUnclosed(checkout);
                    }
                }
                continue;
            }
            CorrelationContext ctx = checkout.context();
            active.add(new OpenConnectionLease(
                    checkout.dataSource(),
                    checkout.epochMillis(),
                    checkout.obtainedNanos(),
                    checkout.waitNanos(),
                    ctx == null ? null : ctx.requestId(),
                    ctx == null ? null : ctx.executionId()));
        }
        if (active.size() < MAX_TRACKED_OPEN_CHECKOUTS) {
            openCheckoutsOverflowed.set(false);
        }
        return new OpenConnectionLease.Snapshot(
                active,
                snapshotNanos,
                openCheckoutsOverflowed.get(),
                collectedUnclosedCount.get(),
                snapshotCollectedUnclosedByDs());
    }

    private void drainCollectedCheckouts() {
        CheckoutRef ref;
        while ((ref = (CheckoutRef) collectedCheckouts.poll()) != null) {
            if (openCheckouts.remove(ref.checkout, ref)) {
                openCheckoutCount.decrementAndGet();
                if (!ref.checkout.closing().get() && !ref.checkout.released().get()) {
                    recordCollectedUnclosed(ref.checkout);
                }
            }
        }
    }

    private void recordCollectedUnclosed(ConnectionCheckout checkout) {
        collectedUnclosedCount.incrementAndGet();
        String ds = io.github.jdubois.bootui.engine.insights.PoolFacts.canonicalizeDataSourceName(
                checkout == null ? null : checkout.dataSource());
        if (ds != null
                && (collectedUnclosedByDataSource.containsKey(ds) || collectedUnclosedByDataSource.size() < 64)) {
            collectedUnclosedByDataSource
                    .computeIfAbsent(ds, k -> new AtomicLong())
                    .incrementAndGet();
        }
    }

    private Map<String, Long> snapshotCollectedUnclosedByDs() {
        if (collectedUnclosedByDataSource.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> copy = new java.util.LinkedHashMap<>();
        collectedUnclosedByDataSource.forEach((k, v) -> copy.put(k, v.get()));
        return Map.copyOf(copy);
    }

    /**
     * Publishes a failed {@code DataSource.getConnection} attempt to the runtime journal ({@code #1855}) with
     * {@code durationNanos = 0L} (no connection held) and {@code failedOrSlow = true} so timeouts survive routine
     * eviction. Never stores the exception message or arguments.
     */
    public void failConnectionCheckout(
            String dataSource, long attemptStartMillis, long startNanos, long waitNanos, Throwable failure) {
        if (!enabled || BootUiJdbcCaptureGuard.isSuppressed() || !journal.records(JournalSource.CONNECTION)) {
            return;
        }
        try {
            long boundedWait = Math.max(0L, waitNanos);
            long startEpoch = attemptStartMillis > 0L
                    ? attemptStartMillis
                    : Math.max(0L, System.currentTimeMillis() - boundedWait / 1_000_000L);
            String exceptionClass = failure == null ? null : failure.getClass().getName();
            String sqlState = extractSqlState(failure);
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    startEpoch,
                    0L,
                    correlation.current(),
                    Thread.currentThread().getName(),
                    threadKinds.current(),
                    true,
                    new ConnectionFailurePayload(dataSource, boundedWait, startNanos, exceptionClass, sqlState)));
        } catch (Throwable ignored) {
            // Publishing never disturbs the application's failed getConnection throwable.
        }
    }

    /** A driver's message may interpolate bind values, even when parameter recording is off. */
    static String failureSummary(Throwable failure) {
        String type = failure.getClass().getName();
        if (type.length() > 256) type = type.substring(0, 256);
        try {
            String state = extractSqlState(failure);
            return state == null ? type : type + " (SQLState " + state + ")";
        } catch (RuntimeException unavailable) {
            // A vendor exception's accessors must not replace the original JDBC failure.
            return type;
        }
    }

    private static String extractSqlState(Throwable failure) {
        if (failure == null) {
            return null;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> queue = new ArrayDeque<>();
        queue.add(failure);
        visited.add(failure);
        int inspected = 0;
        while (!queue.isEmpty() && inspected++ < 16) {
            Throwable current = queue.removeFirst();
            if (current instanceof SQLException sqlEx) {
                String state = ConnectionFailurePayload.sanitizeSqlState(sqlEx.getSQLState());
                if (state != null) {
                    return state;
                }
                SQLException next = sqlEx.getNextException();
                if (next != null && visited.add(next)) {
                    queue.addLast(next);
                }
            }
            Throwable cause = current.getCause();
            if (cause != null && visited.add(cause)) {
                queue.addLast(cause);
            }
        }
        return null;
    }

    /**
     * Marks a checkout as leaving application hold right before {@code Connection.close()} returns the pooled
     * connection to the pool, so another thread acquiring that physical connection inside {@code delegate.close()}
     * never overlaps this checkout in {@link #openConnectionsSnapshot()}.
     */
    public void beginReleaseConnection(ConnectionCheckout checkout, long releaseEndNanos) {
        if (checkout == null || !checkout.beginClose(releaseEndNanos)) {
            return;
        }
        if (openCheckouts.remove(checkout) != null) {
            openCheckoutCount.decrementAndGet();
        }
    }

    /**
     * Publishes a logical connection to the journal when the application releases it, with how long it waited for it
     * and held it, and the statements that ran on it. A connection held for at least the slow-query threshold is kept
     * with failed and slow events. A second release of the same connection is ignored.
     */
    public void releaseConnection(ConnectionCheckout checkout) {
        releaseConnection(checkout, System.nanoTime());
    }

    /**
     * Publishes a logical connection to the journal using the earliest {@code releaseEndNanos} captured immediately
     * before delegating {@code close()} to the underlying pool, avoiding microsecond handoff overlaps even when
     * concurrent threads invoke {@code close()} on the same wrapper.
     */
    public void releaseConnection(ConnectionCheckout checkout, long releaseEndNanos) {
        if (checkout == null || !checkout.release()) {
            return;
        }
        if (openCheckouts.remove(checkout) != null) {
            openCheckoutCount.decrementAndGet();
        }
        try {
            long closeNanos = checkout.effectiveCloseNanos(releaseEndNanos);
            long heldNanos = Math.max(0, closeNanos - checkout.obtainedNanos());
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    checkout.epochMillis(),
                    heldNanos,
                    checkout.context(),
                    checkout.thread(),
                    checkout.threadKind(),
                    isSlow(heldNanos / 1_000),
                    new ConnectionPayload(
                            checkout.dataSource(),
                            checkout.waitNanos(),
                            checkout.statements().get(),
                            checkout.obtainedNanos())));
        } catch (RuntimeException ex) {
            // Publishing never disturbs the connection's release.
        }
    }

    /**
     * Stamps SQL depth onto the active request span for the cross-service trace waterfall: increments the
     * per-request query count and, when the request's statements now suspect an N+1 pattern (same grouping
     * the panel shows), flags it. Gated behind {@link SpanEnricher#enabled()} so the no-op path pays nothing,
     * and the per-trace grouping is skipped when the statement has no trace correlation.
     */
    private void enrichActiveSpan(String traceId, String requestId) {
        SpanEnricher enricher = spanEnricher;
        if (!enricher.enabled()) {
            return;
        }
        // Supply the N+1 suspicion lazily: the enricher evaluates it only while the span is not yet flagged,
        // so the per-trace grouping scan is skipped once a request is already suspected (and when uncorrelated).
        enricher.onSqlStatement(() -> traceId != null && suspectsNPlusOne(traceId, requestId));
    }

    private boolean suspectsNPlusOne(String traceId, String requestId) {
        List<SqlTraceEntryDto> forTrace = recent().stream()
                .filter(CapturedStatement::executed)
                .filter(entry -> traceId.equals(entry.traceId()))
                .filter(entry -> java.util.Objects.equals(requestId, entry.requestId()))
                .map(entry -> toDto(entry, false))
                .toList();
        return SqlTraceGrouping.anySuspectedNPlusOne(forTrace, nPlusOneThreshold, evictedFirstShape(requestId));
    }

    private void retain(CapturedStatement entry, boolean failedOrSlow) {
        synchronized (buffer) {
            if (entry.executed() && entry.requestId() != null) {
                RequestHead head = requestHeads.computeIfAbsent(entry.requestId(), ignored -> new RequestHead());
                head.retained++;
                if (entry.id() < head.firstId) {
                    head.firstId = entry.id();
                    head.evictedShape = null;
                }
            }
            CapturedStatement lost = buffer.addAndGetEvicted(entry, failedOrSlow);
            if (lost == null || !lost.executed() || lost.requestId() == null) return;
            RequestHead head = requestHeads.get(lost.requestId());
            if (--head.retained == 0) {
                requestHeads.remove(lost.requestId());
            } else if (lost.id() == head.firstId) {
                String fingerprint = SqlStatementNormalizer.fingerprintOf(lost.sql());
                head.evictedShape = fingerprint.isBlank() ? "" : SqlStatementNormalizer.shapeId(fingerprint);
            }
        }
    }

    /** Opaque first-statement identity only when later executions outlive it in SQL Trace. */
    public String evictedFirstShape(String requestId) {
        synchronized (buffer) {
            RequestHead head = requestHeads.get(requestId);
            return head == null ? null : head.evictedShape;
        }
    }

    /** Returns the retained executions, most recent first, across both retention tiers. */
    public List<CapturedStatement> recent() {
        return new ArrayList<>(buffer.newestFirst());
    }

    public long totalCaptured() {
        return totalCaptured.get();
    }

    public long evicted() {
        return buffer.evicted();
    }

    /** The buffer's retention counts: capacity, reserved share, retained and reserved executions, and evictions. */
    public CaptureRetentionDto retention() {
        return buffer.snapshot().retention(slowQueryThresholdMillis);
    }

    @Override
    public String offloadId() {
        return "sql-trace";
    }

    @Override
    public String offloadLabel() {
        return "SQL Trace statements";
    }

    /** Drops what {@link #clear()} drops, for <b>Free BootUI memory</b>; recording settings are kept. */
    @Override
    public long offloadRetainedData() {
        long retained = recent().size();
        clear();
        return retained;
    }

    public void clear() {
        synchronized (buffer) {
            buffer.clear();
            requestHeads.clear();
        }
        notifyListeners();
    }

    @Override
    public void suspendForIdle() {
        idleSuspended = true;
        clear();
    }

    @Override
    public void resumeFromIdle() {
        idleSuspended = false;
    }

    /**
     * Registers a listener invoked (with no payload) whenever the trace changes, i.e. on a recorded
     * statement, a {@link #clear()}, or a recording pause/resume. Returns a handle that removes the
     * listener when run. Listener failures are isolated so they cannot disrupt query execution.
     */
    public Runnable subscribe(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // A misbehaving stream subscriber must never disrupt query execution.
            }
        }
    }

    /** Computes aggregate counters over the retained buffer. */
    public SqlTraceStatsDto stats() {
        return stats(buffer.snapshot());
    }

    private SqlTraceStatsDto stats(TieredCaptureBuffer.Snapshot<CapturedStatement> snapshot) {
        long total = 0;
        long totalDurationMicros = 0;
        long maxDurationMicros = 0;
        long slow = 0;
        long failed = 0;
        long batches = 0;
        long selects = 0;
        long inserts = 0;
        long updates = 0;
        long deletes = 0;
        long others = 0;
        for (CapturedStatement entry : snapshot.newestFirst()) {
            if (!entry.executed()) {
                continue;
            }
            total++;
            totalDurationMicros += entry.durationMicros();
            maxDurationMicros = Math.max(maxDurationMicros, entry.durationMicros());
            if (isSlow(entry.durationMicros())) {
                slow++;
            }
            if (!entry.success()) {
                failed++;
            }
            if (entry.batchSize() > 0) {
                batches++;
            }
            switch (entry.category()) {
                case SELECT -> selects++;
                case INSERT -> inserts++;
                case UPDATE -> updates++;
                case DELETE -> deletes++;
                default -> others++;
            }
        }
        double avg = total == 0 ? 0 : SqlDurations.millis((double) totalDurationMicros / total);
        return new SqlTraceStatsDto(
                total,
                SqlDurations.millis(totalDurationMicros),
                SqlDurations.millis(maxDurationMicros),
                avg,
                slow,
                failed,
                batches,
                selects,
                inserts,
                updates,
                deletes,
                others,
                snapshot.evicted());
    }

    /**
     * Groups buffered executions by exact statement text, ordered by execution count descending,
     * and flags repeated {@code SELECT}s that look like an N+1 access pattern. Each group's call
     * sites are aggregated newest-first (bounded to {@link SqlTraceGrouping#MAX_CALL_SITES_PER_GROUP})
     * by walking the snapshot most-recent-first before aggregating.
     */
    public List<SqlTraceGroupDto> topStatements() {
        return topStatements(buffer.snapshot());
    }

    private List<SqlTraceGroupDto> topStatements(TieredCaptureBuffer.Snapshot<CapturedStatement> snapshot) {
        Map<String, Aggregate> byStatement = new LinkedHashMap<>();
        for (CapturedStatement entry : snapshot.newestFirst()) {
            if (!entry.executed()) {
                continue;
            }
            String sql = entry.sql() == null ? "" : entry.sql();
            Aggregate aggregate = byStatement.computeIfAbsent(sql, key -> new Aggregate(key, entry.category()));
            aggregate.executions++;
            aggregate.totalDurationMicros += entry.durationMicros();
            aggregate.maxDurationMicros = Math.max(aggregate.maxDurationMicros, entry.durationMicros());
            aggregate.addCallSite(entry.callSite());
        }
        return byStatement.values().stream()
                .sorted(Comparator.comparingLong((Aggregate a) -> a.executions)
                        .reversed()
                        .thenComparing(a -> a.sql))
                .limit(TOP_STATEMENTS_LIMIT)
                .map(a -> new SqlTraceGroupDto(
                        a.sql,
                        a.category.name(),
                        a.executions,
                        SqlDurations.millis(a.totalDurationMicros),
                        SqlDurations.millis(a.maxDurationMicros),
                        a.category == Category.SELECT && a.executions >= nPlusOneThreshold,
                        a.callSites()))
                .toList();
    }

    String truncateParameter(String value) {
        return truncate(value, maxParameterLength);
    }

    /**
     * Assembles the immutable {@link SqlTraceReport} the panel renders, shared verbatim by the Spring and
     * Quarkus adapters so the wire is byte-identical regardless of capture mechanism. Bound parameter values
     * are surfaced only when {@code exposeParameters} is {@code true} (capture enabled and value exposure not
     * metadata-only); otherwise every entry's parameters collapse to an empty list. The adapter decides the
     * unavailable case (no data source / tracing off); this method covers the available, wrapped case.
     */
    public SqlTraceReport report(boolean exposeParameters) {
        // Preparation rows stay visible; execution statistics exclude them.
        TieredCaptureBuffer.Snapshot<CapturedStatement> snapshot = buffer.snapshot();
        return new SqlTraceReport(
                true,
                null,
                isRecording(),
                isCaptureParameters(),
                getMaxEntries(),
                totalCaptured(),
                getSlowQueryThresholdMillis(),
                dataSourceNames(),
                stats(snapshot),
                snapshot.newestFirst().stream()
                        .map(entry -> toDto(entry, exposeParameters))
                        .toList(),
                topStatements(snapshot),
                warnings(exposeParameters, snapshot),
                snapshot.retention(slowQueryThresholdMillis));
    }

    /**
     * The retained executions as DTOs, with bound parameters included only when {@code exposeParameters}
     * permits it. Exposed separately from {@link #report(boolean)} so a caller that only needs the
     * executions — such as ranking and route attribution — does not pay for the statistics and top-statement
     * aggregations it will not read.
     */
    public List<SqlTraceEntryDto> entries(boolean exposeParameters) {
        return recent().stream()
                .filter(CapturedStatement::executed)
                .map(entry -> toDto(entry, exposeParameters))
                .toList();
    }

    /** Capture declarations survive buffer eviction; an empty execution list cannot certify ORM execution timing. */
    public String executionCaptureLimitation() {
        SqlCaptureScopes.Snapshot scope = sqlCaptureScopes.snapshot();
        String preparation = scope.preparations().isEmpty()
                ? ""
                : "SQL preparation is not execution evidence; execution timing for inspected ORM statements is"
                        + " unavailable. Only confirmed JDBC executions are included.";
        String unknown = !scope.incomplete()
                ? ""
                : "SQL capture provenance or scope is unknown; execution timing for unverified statements is unavailable.";
        return preparation.isEmpty() && unknown.isEmpty()
                ? null
                : preparation.isEmpty() ? unknown : unknown.isEmpty() ? preparation : preparation + " " + unknown;
    }

    private List<String> warnings(boolean exposeParameters, TieredCaptureBuffer.Snapshot<CapturedStatement> snapshot) {
        List<String> warnings = new ArrayList<>();
        long preparations = snapshot.newestFirst().stream()
                .filter(entry -> entry.provenance() == Provenance.PREPARATION)
                .count();
        long unknown = snapshot.newestFirst().stream()
                .filter(entry -> entry.provenance() == Provenance.UNKNOWN)
                .count();
        if (preparations > 0) {
            warnings.add(preparations + " SQL capture(s) observed preparation only, not execution. These rows have no"
                    + " measured duration or outcome and are excluded from execution statistics and rankings.");
        }
        if (unknown > 0) {
            warnings.add(unknown + " SQL capture(s) have unknown execution provenance and are excluded from execution"
                    + " statistics and rankings; neither execution nor preparation is established.");
        }
        if (!isRecording()) {
            warnings.add("Recording is paused. Resume it to capture new queries.");
        }
        if (exposeParameters) {
            warnings.add("Bound parameter values are captured in clear text. "
                    + "Set bootui.sql-trace.capture-parameters=false to hide them.");
        }
        if (snapshot.evicted() > 0) {
            warnings.add(evictionWarning(snapshot));
        }
        return warnings;
    }

    private static String evictionWarning(TieredCaptureBuffer.Snapshot<CapturedStatement> snapshot) {
        String warning = "Older queries were dropped; the buffer keeps up to " + snapshot.capacity() + " executions";
        if (snapshot.reservedCapacity() == 0) {
            return warning + ", newest first.";
        }
        return warning + ", reserving " + snapshot.reservedCapacity()
                + " for the most recent failed or slow ones, so routine executions are dropped first.";
    }

    private SqlTraceEntryDto toDto(CapturedStatement entry, boolean exposeParameters) {
        return new SqlTraceEntryDto(
                entry.id(),
                entry.timestamp(),
                entry.sql(),
                entry.statementType().name(),
                entry.category().name(),
                entry.durationMicros(),
                entry.durationMillis(),
                entry.success(),
                entry.errorMessage(),
                entry.affectedRows(),
                entry.batchSize(),
                entry.connectionId(),
                entry.thread(),
                isSlow(entry.durationMicros()),
                exposeParameters ? entry.parameters() : List.of(),
                entry.traceId(),
                entry.callSite(),
                entry.requestId(),
                entry.executionId(),
                entry.threadKind(),
                entry.requestPhase());
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.length() <= max) {
            return stripped;
        }
        return stripped.substring(0, max) + "…";
    }

    /**
     * The trace id to stamp on the next captured statement, taken from the configured
     * correlation source and fully guarded so SQL execution is never disrupted by a missing or
     * misbehaving provider. Returns {@code null} (no correlation) when blank or on any failure.
     */
    private String resolveTraceId() {
        try {
            String traceId = correlation.traceId();
            return traceId == null || traceId.isBlank() ? null : traceId;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Bound on how many stack frames are inspected before giving up on finding an application frame. */
    private static final int MAX_CALL_SITE_FRAMES = 128;

    /**
     * Pure frame-selection logic factored out of {@link #currentCallSite()} so it can be unit-tested with
     * a synthetic frame stream, without depending on the ambient call stack of whatever happens to invoke
     * it (which, inside this codebase's own test suite, never contains a genuine application frame — every
     * frame belongs to BootUI itself, the JDK, JUnit, or the build tool). Package-private for tests.
     */
    static String selectCallSite(Stream<StackWalker.StackFrame> frames) {
        ApplicationFrames selected = ApplicationFrames.select(frames);
        return selected == null ? null : selected.callSite();
    }

    private static final class Aggregate {
        private final String sql;
        private final Category category;
        private long executions;
        private long totalDurationMicros;
        private long maxDurationMicros;
        private final Set<String> callSites = new LinkedHashSet<>();

        private Aggregate(String sql, Category category) {
            this.sql = sql;
            this.category = category;
        }

        private void addCallSite(String callSite) {
            if (callSite != null && callSites.size() < SqlTraceGrouping.MAX_CALL_SITES_PER_GROUP) {
                callSites.add(callSite);
            }
        }

        private List<String> callSites() {
            return List.copyOf(callSites);
        }
    }
}
