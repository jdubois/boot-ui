package io.github.jdubois.bootui.engine.insights;

import io.github.jdubois.bootui.engine.journal.AiPayload;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.GcPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RestClientPayload;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.journal.WorkloadWindowQualifier;
import io.github.jdubois.bootui.engine.resources.GcPauseRange;
import io.github.jdubois.bootui.engine.web.CorrelationTier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@code pool-demand} (#1855, parent #1841): datasource-wide JDBC connection-pool occupancy, waiting-queue pressure,
 * failed-checkout classification, concurrency-aware FIFO trace replay, and gated Universal Scalability Law (USL)
 * lease-time analysis (Mihalcea &amp; Meza, ICASC 2026; Schwartz 2015, Eq. 6).
 *
 * <p>Reports measured and simulated counts, checks, and limitations without prescribing configuration patches or
 * severities ({@link Observation} contract). Stays silent when checkouts complete without exhaustion timeouts,
 * sustained queueing above {@value #WAIT_TARGET_MS} ms, or statistically established retrograde over-concurrency.</p>
 */
public final class PoolDemand implements Observation {

    public static final String KIND = "pool-demand";

    static final int MIN_CHECKOUTS = 12;
    static final long WAIT_TARGET_MS = 50L;
    static final long WAIT_TARGET_NANOS = WAIT_TARGET_MS * 1_000_000L;
    static final int MIN_USL_WINDOWS = 8;
    static final int MIN_USL_DOF = 5;
    static final double MIN_USL_R_SQUARED = 0.80;
    static final double MAX_USL_REL_RMSE = 0.05;
    static final double USL_ELASTICITY_TARGET = 0.10;
    static final double USL_PLATEAU_FRACTION = 0.99;
    static final double MAX_WINDOW_ROUTE_MIX_TV = 0.35;
    private static final int MAX_REPLAY_CANDIDATE = 512;

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public String title() {
        return "Connection pool demand";
    }

    @Override
    public CorrelationTier minimumTier() {
        return CorrelationTier.REQUEST_ID;
    }

    @Override
    public Set<JournalSource> reads() {
        return Set.of(JournalSource.CONNECTION);
    }

    @Override
    public Set<JournalSource> optionalReads() {
        return Set.of(
                JournalSource.SQL,
                JournalSource.TRANSACTION,
                JournalSource.REST_CLIENT,
                JournalSource.AI,
                JournalSource.GC,
                JournalSource.RESOURCES);
    }

    @Override
    public Evaluation evaluate(InsightsSnapshot snapshot) {
        CollectedEvents collected = collectEvents(snapshot);
        boolean hasAnyWork = !collected.byDataSource.isEmpty();
        List<Finding> findings = new ArrayList<>();
        long healthyDataSources = 0L;
        long unqualifiedDataSources = 0L;

        for (DataSourceEvents dsEvents : collected.byDataSource.values()) {
            DataSourceOutcome outcome = analyzeDataSource(dsEvents, snapshot, collected.openSnap);
            if (outcome.finding != null) {
                findings.add(outcome.finding);
            } else if (outcome.hadUnclassifiedOrMissingPoolMax) {
                unqualifiedDataSources++;
            } else {
                healthyDataSources++;
            }
        }

        String uncounted = buildUncounted(
                healthyDataSources, unqualifiedDataSources, collected.missingMonotonic, collected.missingDataSource);
        return new Evaluation(collected.touchedRequestIds.size(), findings, uncounted, hasAnyWork);
    }

    /**
     * Returns per-datasource measured, simulated, and fitted pool-demand quantities across {@code snapshot}, reusing
     * the exact sweep-line, failure-classification, hold-decomposition, USL, and FIFO replay pipeline without
     * duplicating logic in the recommendation layer.
     */
    public static Map<String, Measurement> measure(InsightsSnapshot snapshot) {
        if (snapshot == null) {
            return Map.of();
        }
        CollectedEvents collected = collectEvents(snapshot);
        if (collected.byDataSource.isEmpty()) {
            return Map.of();
        }
        Map<String, Measurement> measurements = new LinkedHashMap<>();
        for (DataSourceEvents dsEvents : collected.byDataSource.values()) {
            DataSourceOutcome outcome = analyzeDataSource(dsEvents, snapshot, collected.openSnap);
            if (outcome.measurement != null) {
                measurements.put(dsEvents.name, outcome.measurement);
            }
        }
        return Map.copyOf(measurements);
    }

    /** Structured per-datasource measurements, simulation, and USL fit produced by {@link #measure(InsightsSnapshot)}. */
    public record Measurement(
            String canonicalDataSource,
            boolean observationPresent,
            boolean sufficient,
            long completedCheckouts,
            int inFlightCheckouts,
            int poolTimeoutFailures,
            int connectionErrors,
            int unclassifiedFailures,
            int peakActiveConnections,
            int p99ActiveConnections,
            double meanActiveConnections,
            int peakQueuedWaiters,
            long p99QueueWaitNanos,
            Long maxTimeoutWaitNanos,
            long queueingWaitCount,
            long creationWaitCount,
            long decomposedHeldNanos,
            long sqlHeldNanos,
            long outboundHeldNanos,
            long nonSqlHeldNanos,
            String topNonSqlHoldRoute,
            long gcPausedLeases,
            int maxConcurrentConnectionsPerRequest,
            boolean sameThreadNestedOverlap,
            boolean sustainedQueuePressure,
            boolean retrogradeDetected,
            SimulatedReplay simulatedReplay,
            FittedUsl fittedUsl) {}

    /** Counterfactual FIFO arrival replay summary for one datasource. */
    public record SimulatedReplay(
            long targetQueueWaitP99Ms, int targetConnections, boolean targetMet, boolean lowerBound) {}

    /** Statistically fitted USL summary for one datasource. */
    public record FittedUsl(
            int steadyWindows,
            double rSquared,
            double sigma,
            double kappa,
            boolean kappaSignificantAt95,
            int littleFloor,
            int diminishingReturnsConnections,
            int plateau99Connections,
            Integer peakThroughputConnections,
            double minConcurrency,
            double maxConcurrency,
            double leaseAtMinConcurrencyMs,
            double leaseAtMaxConcurrencyMs,
            boolean retrogradeObserved,
            boolean coLocatedHostCpuConfounded) {}

    private record CollectedEvents(
            Map<String, DataSourceEvents> byDataSource,
            OpenConnectionLease.Snapshot openSnap,
            Set<String> touchedRequestIds,
            long missingMonotonic,
            long missingDataSource) {}

    private static CollectedEvents collectEvents(InsightsSnapshot snapshot) {
        Map<String, ProjectedRequest> requestsById = indexRequests(snapshot.requests());
        Set<String> stwPausedRequestIds = findStwPausedRequests(snapshot);

        Map<String, DataSourceEvents> byDataSource = new LinkedHashMap<>();
        long missingMonotonic = 0L;
        long missingDataSource = 0L;
        Set<String> touchedRequestIds = new LinkedHashSet<>();

        for (RuntimeEvent event : snapshot.connectionEvents()) {
            if (event.payload() instanceof ConnectionPayload conn) {
                String ds = PoolFacts.canonicalizeDataSourceName(conn.dataSource());
                if (ds == null) {
                    missingDataSource++;
                    continue;
                }
                if (conn.checkoutNanos() < 0L || event.durationNanos() < 0L) {
                    missingMonotonic++;
                    continue;
                }
                String ownerKey = ownerUnitKey(event);
                if (ownerKey != null && requestsById.containsKey(ownerKey)) {
                    touchedRequestIds.add(ownerKey);
                }
                DataSourceEvents dsEvents = byDataSource.computeIfAbsent(ds, DataSourceEvents::new);
                dsEvents.completedObtainedNanos.add(conn.checkoutNanos());
                dsEvents.leases.add(new CompletedLease(
                        conn.checkoutNanos(),
                        Math.max(0L, event.durationNanos()),
                        Math.max(0L, conn.waitNanos()),
                        conn.statements(),
                        ownerKey,
                        event.thread(),
                        event.threadKind(),
                        requestsById.get(ownerKey),
                        ownerKey != null && stwPausedRequestIds.contains(ownerKey)));
            } else if (event.payload() instanceof ConnectionFailurePayload fail) {
                String ds = PoolFacts.canonicalizeDataSourceName(fail.dataSource());
                if (ds == null) {
                    missingDataSource++;
                    continue;
                }
                if (fail.startNanos() < 0L) {
                    missingMonotonic++;
                    continue;
                }
                String ownerKey = ownerUnitKey(event);
                if (ownerKey != null && requestsById.containsKey(ownerKey)) {
                    touchedRequestIds.add(ownerKey);
                }
                byDataSource
                        .computeIfAbsent(ds, DataSourceEvents::new)
                        .failures
                        .add(new FailedAttempt(
                                fail.startNanos(),
                                Math.max(0L, fail.waitNanos()),
                                fail.exceptionClass(),
                                fail.sqlState(),
                                ownerKey,
                                event.thread(),
                                event.threadKind(),
                                requestsById.get(ownerKey)));
            }
        }

        OpenConnectionLease.Snapshot openSnap = snapshot.openConnections();
        if (openSnap != null && openSnap.snapshotNanos() >= 0L) {
            for (OpenConnectionLease lease : openSnap.leases()) {
                String ds = PoolFacts.canonicalizeDataSourceName(lease.dataSource());
                if (ds == null || lease.obtainedNanos() < 0L || openSnap.snapshotNanos() < lease.obtainedNanos()) {
                    continue;
                }
                DataSourceEvents dsEvents = byDataSource.computeIfAbsent(ds, DataSourceEvents::new);
                if (dsEvents.completedObtainedNanos.contains(lease.obtainedNanos())) {
                    // A lease open when openConnectionsSnapshot() ran and closed before the journal read is already in
                    // dsEvents.leases; skip it so occupancy, arrival count, and replay never double-count it.
                    continue;
                }
                dsEvents.openLeases.add(new OpenSpan(
                        lease.obtainedNanos(),
                        openSnap.snapshotNanos() - lease.obtainedNanos(),
                        lease.waitNanos(),
                        lease.requestId()));
            }
        }

        return new CollectedEvents(byDataSource, openSnap, touchedRequestIds, missingMonotonic, missingDataSource);
    }

    private record DataSourceOutcome(
            Finding finding, boolean hadUnclassifiedOrMissingPoolMax, Measurement measurement) {}

    private static DataSourceOutcome analyzeDataSource(
            DataSourceEvents ds, InsightsSnapshot snapshot, OpenConnectionLease.Snapshot openSnap) {
        int completedCount = ds.leases.size();
        int failureCount = ds.failures.size();
        int openCount = ds.openLeases.size();
        int totalAttempts = completedCount + failureCount + openCount;
        if (totalAttempts == 0) {
            return new DataSourceOutcome(null, false, null);
        }

        Optional<PoolFacts> factsOpt = snapshot.poolFacts(ds.name);
        Integer poolMax = factsOpt.map(PoolFacts::maximumPoolSize)
                .or(() -> snapshot.poolSize(ds.name))
                .orElse(null);
        Long timeoutMs = factsOpt.map(PoolFacts::connectionTimeoutMs).orElse(null);
        long timeoutNanos = timeoutMs != null && timeoutMs > 0L ? timeoutMs * 1_000_000L : -1L;

        // 1. Continuous-time hold occupancy sweep line (completed + currently open leases).
        int holdSpanCount = completedCount + openCount;
        long[] holdStarts = new long[holdSpanCount];
        long[] holdEnds = new long[holdSpanCount];
        long maxHoldNanos = 0L;
        int idx = 0;
        for (CompletedLease lease : ds.leases) {
            holdStarts[idx] = lease.obtainedNanos;
            holdEnds[idx] = saturatedAdd(lease.obtainedNanos, lease.heldNanos);
            maxHoldNanos = Math.max(maxHoldNanos, lease.heldNanos);
            idx++;
        }
        for (OpenSpan open : ds.openLeases) {
            holdStarts[idx] = open.obtainedNanos;
            holdEnds[idx] = saturatedAdd(open.obtainedNanos, open.heldNanos);
            maxHoldNanos = Math.max(maxHoldNanos, open.heldNanos);
            idx++;
        }
        SweepStats occupancy = sweepIntervals(holdStarts, holdEnds);

        // Right-edge censoring horizon when open leases were not captured (e.g. archived runs).
        boolean openLeasesAvailable = openSnap != null && openSnap.snapshotNanos() >= 0L;
        long maxObservedNano = occupancy.spanEnd;
        for (FailedAttempt fail : ds.failures) {
            maxObservedNano = Math.max(maxObservedNano, saturatedAdd(fail.startNanos, fail.waitNanos));
        }
        long censorHorizon = openLeasesAvailable
                ? Long.MAX_VALUE
                : maxObservedNano - Math.max(maxHoldNanos, Math.max(0L, timeoutNanos));

        // 2. Classify failed checkouts (using left-limit occupancy so an exact-tie release at failEnd still counts).
        int exhaustedFailures = 0;
        int connectErrors = 0;
        int unknownFailures = 0;
        long maxExhaustedWaitNanos = 0L;
        List<FailedAttempt> exhaustedAttempts = new ArrayList<>();
        Set<FailedAttempt> exhaustedSet = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (FailedAttempt fail : ds.failures) {
            long failEnd = saturatedAdd(fail.startNanos, fail.waitNanos);
            if (isConnectOrServerSqlState(fail.sqlState)) {
                connectErrors++;
                continue;
            }
            long leftInstant = failEnd > fail.startNanos ? failEnd - 1L : failEnd;
            int activeAtFail = Math.max(occupancy.concurrencyAt(failEnd), occupancy.concurrencyAt(leftInstant));
            boolean poolSaturated = poolMax != null && activeAtFail >= poolMax;
            boolean waitedFullTimeout = timeoutNanos <= 0L
                    ? fail.waitNanos >= WAIT_TARGET_NANOS
                    : fail.waitNanos >= (timeoutNanos * 4L) / 5L;
            if (fail.sqlState == null && poolSaturated && waitedFullTimeout) {
                exhaustedFailures++;
                maxExhaustedWaitNanos = Math.max(maxExhaustedWaitNanos, fail.waitNanos);
                exhaustedAttempts.add(fail);
                exhaustedSet.add(fail);
            } else if (!openLeasesAvailable && failEnd > censorHorizon) {
                unknownFailures++;
            } else if (poolMax != null && activeAtFail < poolMax && fail.waitNanos < WAIT_TARGET_NANOS) {
                connectErrors++;
            } else {
                unknownFailures++;
            }
        }

        // 3. Split successful waits (creation/validation while active < poolMax vs. queueing at saturation) and build
        // the continuous-time waiting-queue sweep line strictly from full-pool waits (excluding sub-capacity bag
        // spins).
        long[] queueOnlyWaits = new long[completedCount + exhaustedFailures];
        int queueSampleCount = 0;
        long queueingWaitCount = 0L;
        long creationWaitCount = 0L;
        long overTargetQueueWaits = 0L;
        long[] rawWaitStarts = new long[completedCount + openCount + exhaustedFailures];
        long[] rawWaitEnds = new long[completedCount + openCount + exhaustedFailures];
        int wIdx = 0;
        for (CompletedLease lease : ds.leases) {
            long startWait = Math.max(0L, lease.obtainedNanos - lease.waitNanos);
            int peakActiveDuringWait = occupancy.peakBetween(startWait, lease.obtainedNanos);
            boolean queuedAtFullPool = poolMax != null && peakActiveDuringWait >= poolMax;
            if (queuedAtFullPool) {
                queueOnlyWaits[queueSampleCount++] = lease.waitNanos;
                if (lease.waitNanos >= 1_000_000L) {
                    queueingWaitCount++;
                }
                if (lease.waitNanos > WAIT_TARGET_NANOS) {
                    overTargetQueueWaits++;
                }
                if (lease.waitNanos > 0L && lease.obtainedNanos >= lease.waitNanos) {
                    rawWaitStarts[wIdx] = startWait;
                    rawWaitEnds[wIdx] = lease.obtainedNanos;
                    wIdx++;
                }
            } else {
                // Non-saturated checkouts contribute 0 queueing wait to the pool-queueing distribution.
                queueOnlyWaits[queueSampleCount++] = 0L;
                if (poolMax != null && lease.waitNanos >= 1_000_000L) {
                    creationWaitCount++;
                } else if (poolMax == null && lease.waitNanos >= 1_000_000L && lease.obtainedNanos >= lease.waitNanos) {
                    rawWaitStarts[wIdx] = startWait;
                    rawWaitEnds[wIdx] = lease.obtainedNanos;
                    wIdx++;
                }
            }
        }
        for (OpenSpan open : ds.openLeases) {
            if (open.waitNanos > 0L && open.obtainedNanos >= open.waitNanos) {
                long startWait = open.obtainedNanos - open.waitNanos;
                boolean queuedAtFullPool = poolMax != null
                        ? occupancy.peakBetween(startWait, open.obtainedNanos) >= poolMax
                        : open.waitNanos >= 1_000_000L;
                if (queuedAtFullPool) {
                    rawWaitStarts[wIdx] = startWait;
                    rawWaitEnds[wIdx] = open.obtainedNanos;
                    wIdx++;
                }
            }
        }
        for (FailedAttempt ex : exhaustedAttempts) {
            queueOnlyWaits[queueSampleCount++] = ex.waitNanos;
            queueingWaitCount++;
            if (ex.waitNanos > WAIT_TARGET_NANOS) {
                overTargetQueueWaits++;
            }
            if (ex.waitNanos > 0L) {
                rawWaitStarts[wIdx] = ex.startNanos;
                rawWaitEnds[wIdx] = saturatedAdd(ex.startNanos, ex.waitNanos);
                wIdx++;
            }
        }
        SweepStats waitQueue = sweepIntervals(Arrays.copyOf(rawWaitStarts, wIdx), Arrays.copyOf(rawWaitEnds, wIdx));
        Arrays.sort(queueOnlyWaits, 0, queueSampleCount);
        long p99QueueWaitNanos = percentileSorted(queueOnlyWaits, queueSampleCount, 0.99);

        // 5. Hold-time decomposition (SQL execution vs. outbound REST/AI calls vs. other held-idle) + GC pause count.
        HoldBreakdown holdBreakdown = decomposeHoldTime(ds.name, ds.leases, snapshot.available(JournalSource.SQL));

        // 6. Gated USL lease-time fit over steady-state windows.
        UslAssessment usl = fitWindowedUsl(ds.leases, poolMax);

        boolean retrogradeDetected = usl != null
                && usl.fit.kappaSignificantAt95()
                && usl.nStar < Integer.MAX_VALUE
                && usl.maxWindowConcurrency > usl.nStar + 1.0
                && occupancy.peak > usl.nStar
                && usl.leaseAtMaxConcurrency >= usl.leaseAtMinConcurrency * 1.25;

        boolean sustainedQueuePressure = poolMax != null
                && p99QueueWaitNanos > WAIT_TARGET_NANOS
                && (overTargetQueueWaits >= 2L || queueSampleCount >= 100);

        int maxPerRequest = maxNestedConnections(ds, exhaustedAttempts, snapshot);
        boolean sameThreadNested = hasSameThreadNestedOverlap(ds, exhaustedAttempts);
        boolean coLocated = factsOpt.map(PoolFacts::coLocatedDatabase).orElse(false);
        FittedUsl fittedUsl = usl == null
                ? null
                : new FittedUsl(
                        usl.steadyWindows,
                        usl.fit.rSquared(),
                        usl.fit.model().sigma(),
                        usl.fit.model().kappa(),
                        usl.fit.kappaSignificantAt95(),
                        usl.littleFloor,
                        usl.diminishingReturns,
                        usl.plateau99,
                        usl.fit.kappaSignificantAt95() && usl.nStar < Integer.MAX_VALUE ? usl.nStar : null,
                        usl.fit.minConcurrency(),
                        usl.maxWindowConcurrency,
                        usl.leaseAtMinConcurrency * 1_000.0,
                        usl.leaseAtMaxConcurrency * 1_000.0,
                        retrogradeDetected,
                        coLocated);

        if (exhaustedFailures == 0 && !sustainedQueuePressure && !retrogradeDetected) {
            boolean healthySufficient = totalAttempts >= MIN_CHECKOUTS && unknownFailures == 0;
            Measurement healthyMeasurement = new Measurement(
                    ds.name,
                    false,
                    healthySufficient,
                    completedCount,
                    openCount,
                    exhaustedFailures,
                    connectErrors,
                    unknownFailures,
                    occupancy.peak,
                    occupancy.p99,
                    occupancy.mean,
                    waitQueue.peak,
                    p99QueueWaitNanos,
                    null,
                    queueingWaitCount,
                    creationWaitCount,
                    holdBreakdown.decomposedHeldNanos,
                    holdBreakdown.sqlHeldNanos,
                    holdBreakdown.outboundHeldNanos,
                    holdBreakdown.nonSqlHeldNanos,
                    holdBreakdown.topNonSqlHoldRoute,
                    holdBreakdown.gcPausedLeases,
                    maxPerRequest,
                    sameThreadNested,
                    false,
                    false,
                    null,
                    fittedUsl);
            return new DataSourceOutcome(
                    null, unknownFailures > 0 || (poolMax == null && !ds.failures.isEmpty()), healthyMeasurement);
        }

        boolean sufficient = exhaustedFailures > 0
                || retrogradeDetected
                || (totalAttempts >= MIN_CHECKOUTS && sustainedQueuePressure);

        // 7. Binary-searched FIFO trace replay when queueing or exhaustion occurred.
        ReplayResult replay = (exhaustedFailures > 0 || sustainedQueuePressure)
                ? runBinarySearchReplay(
                        ds.leases,
                        ds.openLeases,
                        exhaustedAttempts,
                        poolMax,
                        occupancy.peak,
                        waitQueue.peak,
                        usl,
                        holdBreakdown)
                : null;

        SimulatedReplay simulatedReplay = replay == null
                ? null
                : new SimulatedReplay(WAIT_TARGET_MS, replay.targetSize, replay.targetMet, replay.lowerBound);
        Measurement activeMeasurement = new Measurement(
                ds.name,
                true,
                sufficient,
                completedCount,
                openCount,
                exhaustedFailures,
                connectErrors,
                unknownFailures,
                occupancy.peak,
                occupancy.p99,
                occupancy.mean,
                waitQueue.peak,
                p99QueueWaitNanos,
                exhaustedFailures > 0 ? maxExhaustedWaitNanos : null,
                queueingWaitCount,
                creationWaitCount,
                holdBreakdown.decomposedHeldNanos,
                holdBreakdown.sqlHeldNanos,
                holdBreakdown.outboundHeldNanos,
                holdBreakdown.nonSqlHeldNanos,
                holdBreakdown.topNonSqlHoldRoute,
                holdBreakdown.gcPausedLeases,
                maxPerRequest,
                sameThreadNested,
                sustainedQueuePressure,
                retrogradeDetected,
                simulatedReplay,
                fittedUsl);

        return new DataSourceOutcome(
                buildFinding(
                        ds,
                        snapshot,
                        factsOpt.orElse(null),
                        openSnap,
                        poolMax,
                        occupancy,
                        waitQueue,
                        exhaustedFailures,
                        exhaustedSet,
                        connectErrors,
                        unknownFailures,
                        maxExhaustedWaitNanos,
                        p99QueueWaitNanos,
                        queueingWaitCount,
                        creationWaitCount,
                        holdBreakdown,
                        usl,
                        retrogradeDetected,
                        replay,
                        maxPerRequest,
                        sufficient),
                false,
                activeMeasurement);
    }

    private static Finding buildFinding(
            DataSourceEvents ds,
            InsightsSnapshot snapshot,
            PoolFacts facts,
            OpenConnectionLease.Snapshot openSnap,
            Integer poolMax,
            SweepStats occupancy,
            SweepStats waitQueue,
            int exhaustedFailures,
            Set<FailedAttempt> exhaustedSet,
            int connectErrors,
            int unknownFailures,
            long maxExhaustedWaitNanos,
            long p99QueueWaitNanos,
            long queueingWaitCount,
            long creationWaitCount,
            HoldBreakdown holdBreakdown,
            UslAssessment usl,
            boolean retrogradeDetected,
            ReplayResult replay,
            int maxPerRequest,
            boolean sufficient) {
        int totalAttempts = ds.leases.size() + ds.failures.size() + ds.openLeases.size();
        StringBuilder sentence = new StringBuilder("`").append(ds.name).append("`: ");

        if (exhaustedFailures > 0) {
            int inUse = poolMax != null ? poolMax : occupancy.peak;
            sentence.append(exhaustedFailures)
                    .append(" of ")
                    .append(InsightText.counted(totalAttempts, "checkout"))
                    .append(" timed out after up to ")
                    .append(InsightText.millis(maxExhaustedWaitNanos))
                    .append(
                            inUse == 1
                                    ? " ms while the 1 connection was in use"
                                    : " ms while all " + inUse + " connections were in use");
            if (replay != null && replay.targetMet && replay.targetSize > inUse) {
                sentence.append("; replaying the recorded arrivals needed at least ")
                        .append(InsightText.counted(replay.targetSize, "connection"))
                        .append(" to keep 99% of queueing waits under ")
                        .append(WAIT_TARGET_MS)
                        .append(" ms");
            }
            sentence.append('.');
        } else if (retrogradeDetected && usl != null) {
            sentence.append("active connections reached ")
                    .append(occupancy.peak)
                    .append(poolMax != null ? " of " + poolMax : "")
                    .append(" (99th percentile ")
                    .append(occupancy.p99)
                    .append(", 99.9th percentile ")
                    .append(occupancy.p999)
                    .append("), while mean lease time stretched from ")
                    .append(formatMs(usl.leaseAtMinConcurrency * 1_000.0))
                    .append(" ms at concurrency ")
                    .append(String.format(Locale.ROOT, "%.1f", usl.fit.minConcurrency()))
                    .append(" to ")
                    .append(formatMs(usl.leaseAtMaxConcurrency * 1_000.0))
                    .append(" ms at concurrency ")
                    .append(String.format(Locale.ROOT, "%.1f", usl.maxWindowConcurrency))
                    .append(" (USL fit R²=")
                    .append(String.format(Locale.ROOT, "%.2f", usl.fit.rSquared()))
                    .append(": peak throughput at ")
                    .append(InsightText.counted(usl.nStar, "connection"))
                    .append(", diminishing returns at ")
                    .append(usl.diminishingReturns)
                    .append(").");
        } else {
            double offeredLoad = occupancy.mean + waitQueue.mean;
            sentence.append("99th-percentile queueing wait reached ")
                    .append(InsightText.millis(p99QueueWaitNanos))
                    .append(" ms across ")
                    .append(InsightText.counted(totalAttempts, "checkout"))
                    .append(" (peak ")
                    .append(occupancy.peak)
                    .append(poolMax != null ? " of " + poolMax : "")
                    .append(" connections in use, peak queue ")
                    .append(waitQueue.peak)
                    .append(", mean offered load ")
                    .append(String.format(Locale.ROOT, "%.1f", offeredLoad))
                    .append(')');
            if (replay != null && replay.targetMet && replay.targetSize > 0) {
                sentence.append("; replaying the recorded arrivals needed ")
                        .append(replay.lowerBound ? "at least " : "")
                        .append(InsightText.counted(replay.targetSize, "connection"))
                        .append(" to keep 99% of queueing waits under ")
                        .append(WAIT_TARGET_MS)
                        .append(" ms");
            }
            sentence.append('.');
        }

        if (!sufficient) {
            sentence.append(" Reported as sufficient from ")
                    .append(MIN_CHECKOUTS)
                    .append(" checkouts.");
        }

        List<String> checks = new ArrayList<>();
        if (holdBreakdown.decomposedHeldNanos > 0L && holdBreakdown.nonSqlHeldNanos > holdBreakdown.sqlHeldNanos) {
            long nonSqlPct = Math.round(100.0 * holdBreakdown.nonSqlHeldNanos / holdBreakdown.decomposedHeldNanos);
            String topRouteClause = holdBreakdown.topNonSqlHoldRoute != null
                    ? "led by `" + holdBreakdown.topNonSqlHoldRoute + "`; "
                    : "";
            checks.add("Connections spent "
                    + nonSqlPct
                    + "% of their SQL-qualified hold time outside SQL execution ("
                    + topRouteClause
                    + (holdBreakdown.outboundHeldNanos > 0L ? "including outbound remote/AI calls; " : "")
                    + "check `transaction-across-remote-call` and the Transactions panel to shorten lease time before"
                    + " growing the pool).");
        }
        if (usl != null) {
            String peakClause;
            if (usl.nStar == Integer.MAX_VALUE) {
                peakClause = "";
            } else if (usl.nStar <= Math.ceil(usl.maxWindowConcurrency * 1.5)) {
                peakClause = ", USL peak (" + usl.nStar + ")";
            } else {
                peakClause = ", extrapolated USL peak (" + usl.nStar + ", unreached within observed concurrency)";
            }
            checks.add(String.format(
                    Locale.ROOT,
                    "Compare configured pool size against the uncontended Little's Law floor (%d), diminishing-returns"
                            + " size (%d, 99%% plateau start %d)%s, and the database server's connection limit"
                            + " (`DB-POOL-002`).",
                    usl.littleFloor,
                    usl.diminishingReturns,
                    usl.plateau99,
                    peakClause));
        } else {
            checks.add("Verify whether this workload and concurrency match expected traffic, and check `DB-POOL-002`"
                    + " before raising `maximumPoolSize` against the database server's connection limit.");
        }
        if (maxPerRequest >= 2) {
            checks.add("At least one request held "
                    + maxPerRequest
                    + " connections of `"
                    + ds.name
                    + "` simultaneously (`connections-per-request`); verify whether those checkouts were nested"
                    + " (which risks hold-and-wait deadlock unless `pool >= threads * ("
                    + (maxPerRequest - 1)
                    + ") + 1`) or independent parallel work.");
        }

        List<String> limitations = buildLimitations(
                snapshot,
                facts,
                poolMax,
                openSnap,
                connectErrors,
                unknownFailures,
                queueingWaitCount,
                creationWaitCount,
                holdBreakdown,
                usl);

        List<String> columns = List.of("Route or source", "Checkouts", "Timeouts", "p99 wait (ms)", "Median hold (ms)");
        List<List<String>> rows = buildRouteRows(ds, exhaustedSet);
        List<String> exemplars = selectExemplars(ds);

        long eligibleUnits = countDistinctRequestUnits(ds);
        long affectedUnits = countAffectedRequestUnits(ds, exhaustedSet);

        return new Finding(
                ds.name,
                ds.name,
                sufficient,
                sentence.toString(),
                Math.max(eligibleUnits, 1L),
                Math.max(affectedUnits, 1L),
                checks.subList(0, Math.min(3, checks.size())),
                exemplars,
                columns,
                rows,
                limitations);
    }

    private static List<String> buildLimitations(
            InsightsSnapshot snapshot,
            PoolFacts facts,
            Integer poolMax,
            OpenConnectionLease.Snapshot openSnap,
            int connectErrors,
            int unknownFailures,
            long queueingWaitCount,
            long creationWaitCount,
            HoldBreakdown holdBreakdown,
            UslAssessment usl) {
        List<String> limitations = new ArrayList<>();
        limitations.add("Counts only logical checkouts passing through BootUI's traced DataSource proxy; direct"
                + " driver or untraced pool borrowers, replica counts, and external poolers (such as PgBouncer) are"
                + " outside visibility.");
        limitations.add("Discrete-event FIFO replay approximates HikariCP's ConcurrentBag and Agroal's handoff; local"
                + " traffic may not represent production load.");
        if (poolMax == null) {
            limitations.add("The pool's configured maximum size is unknown, so checkout waits and failures could not"
                    + " be compared against full-pool saturation.");
        }
        if (facts != null && facts.coLocatedDatabase()) {
            limitations.add("The JDBC URL targets loopback or a local container, so the JVM and database share host"
                    + " CPUs and any fitted USL coherency term includes host-level CPU contention.");
        }
        if (connectErrors > 0 || unknownFailures > 0) {
            limitations.add("Excluded "
                    + connectErrors
                    + " connection/server errors and "
                    + unknownFailures
                    + " unclassified checkout failures from sizing.");
        }
        if (creationWaitCount > 0L) {
            limitations.add(creationWaitCount
                    + " waits (>= 1 ms) started while the pool was below capacity (connection creation or validation,"
                    + " vs. "
                    + queueingWaitCount
                    + " queueing waits at full pool).");
        }
        if (holdBreakdown.gcPausedLeases > 0L) {
            limitations.add(holdBreakdown.gcPausedLeases
                    + " leases ran inside requests that recorded a stop-the-world GC pause and were excluded from USL"
                    + " lease-time fitting.");
        }
        if (usl == null) {
            limitations.add("USL contention/coherency fitting required at least "
                    + MIN_USL_WINDOWS
                    + " homogeneous busy windows across distinct concurrency levels and was not applied.");
        }
        long evicted = snapshot.status().evictedByCount() + snapshot.status().evictedByBytes();
        if (evicted > 0L || snapshot.status().droppedTotal() > 0L) {
            limitations.add("The runtime journal evicted "
                    + evicted
                    + " routine events and dropped "
                    + snapshot.status().droppedTotal()
                    + " at admission; reserved timeout events survive longer than routine checkouts.");
        }
        if (openSnap != null && openSnap.overflowed()) {
            limitations.add("In-flight open-connection tracking reached its 4,096-lease cap; active concurrency is a"
                    + " lower bound.");
        }
        if (openSnap != null && openSnap.collectedUnclosed() > 0L) {
            limitations.add(openSnap.collectedUnclosed()
                    + " borrowed connections were garbage-collected without close(), so physical pool occupancy may"
                    + " exceed traced leases until leak detection reclaims them.");
        }
        return limitations;
    }

    private static UslAssessment fitWindowedUsl(List<CompletedLease> leases, Integer poolMax) {
        if (leases.size() < MIN_USL_WINDOWS * 3) {
            return null;
        }
        List<CompletedLease> clean =
                leases.stream().filter(l -> !l.gcPaused && l.heldNanos > 0L).toList();
        if (clean.size() < MIN_USL_WINDOWS * 3) {
            return null;
        }

        long cleanMinStart = Long.MAX_VALUE;
        long cleanMaxEnd = Long.MIN_VALUE;
        long[] holds = new long[clean.size()];
        for (int i = 0; i < clean.size(); i++) {
            CompletedLease l = clean.get(i);
            cleanMinStart = Math.min(cleanMinStart, l.obtainedNanos);
            cleanMaxEnd = Math.max(cleanMaxEnd, saturatedAdd(l.obtainedNanos, l.heldNanos));
            holds[i] = l.heldNanos;
        }
        Arrays.sort(holds);
        long medianHold = holds[holds.length / 2];
        long span = cleanMaxEnd - cleanMinStart;
        if (span <= 0L) {
            return null;
        }
        long baseWindow =
                Math.max(50_000_000L, Math.min(span / MIN_USL_WINDOWS, Math.max(100_000_000L, medianHold * 8L)));
        // Widen windowNanos so at most 128 windows cover the entire [cleanMinStart, cleanMaxEnd] span.
        long windowNanos = Math.max(baseWindow, (span + 127L) / 128L);
        if (windowNanos <= 0L || span / windowNanos < MIN_USL_WINDOWS) {
            return null;
        }
        int numWindows = (int) Math.min(128L, span / windowNanos);

        Map<String, Long> overallRouteMix = new HashMap<>();
        long[] activeOverlapByWindow = new long[numWindows];
        double[] fractionalCompletionsByWindow = new double[numWindows];
        List<Map<String, Long>> windowMixes = new ArrayList<>(numWindows);
        for (int i = 0; i < numWindows; i++) {
            windowMixes.add(new HashMap<>());
        }

        long gridEnd = cleanMinStart + numWindows * windowNanos;
        for (CompletedLease lease : clean) {
            String route = lease.unit != null ? lease.unit.route() : "<background>";
            overallRouteMix.merge(route, lease.heldNanos, Long::sum);
            long lStart = lease.obtainedNanos;
            long lEnd = saturatedAdd(lStart, lease.heldNanos);
            if (lEnd <= cleanMinStart || lStart >= gridEnd) {
                continue;
            }
            int wMin = Math.max(0, (int) ((Math.max(cleanMinStart, lStart) - cleanMinStart) / windowNanos));
            int wMax =
                    Math.min(numWindows - 1, (int) ((Math.min(gridEnd - 1L, lEnd - 1L) - cleanMinStart) / windowNanos));
            for (int w = wMin; w <= wMax; w++) {
                long wStart = cleanMinStart + w * windowNanos;
                long wEnd = wStart + windowNanos;
                long overlap = Math.min(wEnd, lEnd) - Math.max(wStart, lStart);
                if (overlap > 0L) {
                    activeOverlapByWindow[w] = saturatedAdd(activeOverlapByWindow[w], overlap);
                    fractionalCompletionsByWindow[w] += (double) overlap / lease.heldNanos;
                    windowMixes.get(w).merge(route, overlap, Long::sum);
                }
            }
        }

        List<Double> cList = new ArrayList<>();
        List<Double> wList = new ArrayList<>();
        List<Double> wtList = new ArrayList<>();
        double minCSeen = Double.POSITIVE_INFINITY;
        double maxCSeen = 0.0;
        double leaseAtMinC = 0.0;
        double leaseAtMaxC = 0.0;
        double sumBusyC = 0.0;
        double peakWindowThroughput = 0.0;
        double windowSeconds = windowNanos / 1_000_000_000.0;

        for (int w = 0; w < numWindows; w++) {
            double completions = fractionalCompletionsByWindow[w];
            if (completions < 3.0) {
                continue;
            }
            if (!WorkloadWindowQualifier.mixHomogeneous(overallRouteMix, windowMixes.get(w), MAX_WINDOW_ROUTE_MIX_TV)) {
                continue;
            }
            double meanC = (double) activeOverlapByWindow[w] / windowNanos;
            if (meanC < 1.0) {
                continue;
            }
            double throughput = completions / windowSeconds;
            if (!(throughput > 0.0)) {
                continue;
            }
            double meanLeaseSec = meanC / throughput;
            cList.add(meanC);
            wList.add(meanLeaseSec);
            wtList.add(Math.min(completions, 20.0));
            sumBusyC += meanC;
            if (meanC < minCSeen) {
                minCSeen = meanC;
                leaseAtMinC = meanLeaseSec;
            }
            if (meanC > maxCSeen) {
                maxCSeen = meanC;
                leaseAtMaxC = meanLeaseSec;
            }
            peakWindowThroughput = Math.max(peakWindowThroughput, throughput);
        }

        if (cList.size() < MIN_USL_WINDOWS) {
            return null;
        }
        double[] cArr = cList.stream().mapToDouble(Double::doubleValue).toArray();
        double[] wArr = wList.stream().mapToDouble(Double::doubleValue).toArray();
        double[] wtArr = wtList.stream().mapToDouble(Double::doubleValue).toArray();
        long distinctRounded =
                Arrays.stream(cArr).mapToLong(c -> Math.round(c)).distinct().count();
        if (distinctRounded < 4) {
            return null;
        }

        final LeaseTimeFitter.Fit fit;
        try {
            fit = LeaseTimeFitter.fit(cArr, wArr, wtArr);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        if (fit.degreesOfFreedom() < MIN_USL_DOF) {
            return null;
        }
        if (fit.rSquared() < MIN_USL_R_SQUARED && fit.relativeThroughputRmse() > MAX_USL_REL_RMSE) {
            return null;
        }
        if (fit.maxConcurrency() - fit.minConcurrency() < 2.0) {
            return null;
        }

        UslModel model = fit.model();
        int nStar = model.optimalPoolSize();
        int cap = poolMax != null ? Math.max(poolMax, (int) Math.ceil(maxCSeen)) : (int) Math.ceil(maxCSeen * 1.5);
        cap = Math.max(1, Math.min(MAX_REPLAY_CANDIDATE, cap));
        int diminishing = model.poolSizeAtElasticity(USL_ELASTICITY_TARGET, cap);
        int plateau99 = model.poolSizeAtFraction(USL_PLATEAU_FRACTION, cap);
        int littleFloor = Math.max(1, (int) Math.ceil(peakWindowThroughput * model.baseLeaseSeconds()));
        double busyMeanC = sumBusyC / cList.size();

        return new UslAssessment(
                fit,
                cList.size(),
                nStar,
                diminishing,
                plateau99,
                littleFloor,
                leaseAtMinC,
                leaseAtMaxC,
                maxCSeen,
                busyMeanC);
    }

    private static ReplayResult runBinarySearchReplay(
            List<CompletedLease> leases,
            List<OpenSpan> openLeases,
            List<FailedAttempt> exhaustedAttempts,
            Integer poolMax,
            int observedPeak,
            int waitQueuePeak,
            UslAssessment usl,
            HoldBreakdown holdBreakdown) {
        int total = leases.size() + openLeases.size() + exhaustedAttempts.size();
        if (total == 0) {
            return null;
        }

        // Compute median hold per route and overall for imputing exhausted/open checkout durations.
        Map<String, List<Long>> holdsByRoute = new HashMap<>();
        long[] allHolds = new long[Math.max(1, leases.size() + openLeases.size())];
        int hIdx = 0;
        for (CompletedLease lease : leases) {
            allHolds[hIdx++] = Math.max(100_000L, lease.heldNanos);
            if (lease.unit != null) {
                holdsByRoute
                        .computeIfAbsent(lease.unit.route(), r -> new ArrayList<>())
                        .add(Math.max(100_000L, lease.heldNanos));
            }
        }
        for (OpenSpan open : openLeases) {
            allHolds[hIdx++] = Math.max(100_000L, open.heldNanos);
        }
        long fallbackHold = hIdx > 0 ? medianOf(Arrays.copyOf(allHolds, hIdx)) : 10_000_000L;
        Map<String, Long> routeMedianHold = new HashMap<>();
        holdsByRoute.forEach((route, list) -> {
            long[] arr = list.stream().mapToLong(Long::longValue).toArray();
            routeMedianHold.put(route, medianOf(arr));
        });

        long[] arrivals = new long[total];
        long[] baseHolds = new long[total];
        Integer[] order = new Integer[total];
        int idx = 0;
        for (CompletedLease lease : leases) {
            long arrival = lease.obtainedNanos >= lease.waitNanos
                    ? lease.obtainedNanos - lease.waitNanos
                    : lease.obtainedNanos;
            arrivals[idx] = arrival;
            baseHolds[idx] = Math.max(1_000L, lease.heldNanos);
            order[idx] = idx;
            idx++;
        }
        for (OpenSpan open : openLeases) {
            long arrival =
                    open.obtainedNanos >= open.waitNanos ? open.obtainedNanos - open.waitNanos : open.obtainedNanos;
            arrivals[idx] = arrival;
            baseHolds[idx] = Math.max(1_000L, Math.max(open.heldNanos, fallbackHold));
            order[idx] = idx;
            idx++;
        }
        for (FailedAttempt fail : exhaustedAttempts) {
            arrivals[idx] = fail.startNanos;
            String route = fail.unit != null ? fail.unit.route() : null;
            baseHolds[idx] = route != null ? routeMedianHold.getOrDefault(route, fallbackHold) : fallbackHold;
            order[idx] = idx;
            idx++;
        }
        Arrays.sort(order, Comparator.comparingLong(i -> arrivals[i]));
        long[] sortedArrivals = new long[total];
        long[] sortedHolds = new long[total];
        for (int i = 0; i < total; i++) {
            sortedArrivals[i] = arrivals[order[i]];
            sortedHolds[i] = baseHolds[order[i]];
        }

        double sqlShare = holdBreakdown.decomposedHeldNanos > 0L
                ? Math.min(1.0, (double) holdBreakdown.sqlHeldNanos / holdBreakdown.decomposedHeldNanos)
                : 1.0;

        int demandPeak = observedPeak + Math.max(waitQueuePeak, exhaustedAttempts.size());
        int maxCandidate = Math.max(
                1,
                Math.min(
                        MAX_REPLAY_CANDIDATE,
                        Math.max(poolMax != null ? poolMax * 2 : 32, Math.max(demandPeak + 8, Math.min(total, 64)))));

        double maxDemandC = usl != null ? Math.max(usl.maxWindowConcurrency, demandPeak) : demandPeak;
        boolean lowerBound = !exhaustedAttempts.isEmpty() || !openLeases.isEmpty();

        long hiWait = simulateP99Wait(sortedArrivals, sortedHolds, maxCandidate, usl, sqlShare, maxDemandC);
        if (hiWait > WAIT_TARGET_NANOS) {
            return new ReplayResult(maxCandidate, false, true);
        }

        int lo = 1;
        int hi = maxCandidate;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            long p99 = simulateP99Wait(sortedArrivals, sortedHolds, mid, usl, sqlShare, maxDemandC);
            if (p99 <= WAIT_TARGET_NANOS) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return new ReplayResult(lo, true, lowerBound);
    }

    private static long simulateP99Wait(
            long[] arrivals,
            long[] baseHolds,
            int poolSize,
            UslAssessment usl,
            double sqlShare,
            double maxDemandConcurrency) {
        int n = arrivals.length;
        long[] heap = new long[poolSize];
        long[] waits = new long[n];
        double holdScale = 1.0;
        if (usl != null && usl.busyMeanConcurrency >= 1.0) {
            double simC =
                    Math.max(1.0, Math.min((double) poolSize, Math.max(usl.busyMeanConcurrency, maxDemandConcurrency)));
            if (usl.fit.kappaSignificantAt95() && usl.nStar < Integer.MAX_VALUE) {
                simC = Math.min(simC, Math.max(usl.maxWindowConcurrency, usl.nStar));
            }
            double wObs = usl.fit.model().leaseSecondsAt(Math.max(1.0, usl.busyMeanConcurrency));
            double wSim = usl.fit.model().leaseSecondsAt(simC);
            if (wObs > 0.0 && Double.isFinite(wSim)) {
                double dbRatio = Math.min(4.0, Math.max(0.25, wSim / wObs));
                holdScale = (1.0 - sqlShare) + sqlShare * dbRatio;
            }
        }

        for (int i = 0; i < n; i++) {
            long arrival = arrivals[i];
            long earliestFree = heap[0];
            long start = Math.max(arrival, earliestFree);
            waits[i] = start - arrival;
            long scaledHold = Math.max(1_000L, Math.round(baseHolds[i] * holdScale));
            heap[0] = saturatedAdd(start, scaledHold);
            siftDown(heap, poolSize);
        }
        Arrays.sort(waits);
        return percentileSorted(waits, n, 0.99);
    }

    private static void siftDown(long[] heap, int size) {
        int idx = 0;
        long value = heap[0];
        int half = size >>> 1;
        while (idx < half) {
            int child = (idx << 1) + 1;
            long cVal = heap[child];
            int right = child + 1;
            if (right < size && heap[right] < cVal) {
                child = right;
                cVal = heap[right];
            }
            if (value <= cVal) {
                break;
            }
            heap[idx] = cVal;
            idx = child;
        }
        heap[idx] = value;
    }

    private static SweepStats sweepIntervals(long[] starts, long[] ends) {
        int n = starts.length;
        if (n == 0) {
            return new SweepStats(0L, 0L, 0, 0, 0, 0.0, new long[0], new int[0]);
        }
        // Pack (timestamp, delta) where release (-1, low bit 0) sorts before acquire (+1, low bit 1) at equal instants.
        long[] packed = new long[2 * n];
        long minStart = Long.MAX_VALUE;
        long maxEnd = Long.MIN_VALUE;
        int edgeCount = 0;
        for (int i = 0; i < n; i++) {
            long s = Math.max(0L, starts[i]);
            long e = Math.max(s, ends[i]);
            minStart = Math.min(minStart, s);
            maxEnd = Math.max(maxEnd, e);
            if (e > s) {
                long cappedS = Math.min(s, Long.MAX_VALUE >>> 1);
                long cappedE = Math.min(e, Long.MAX_VALUE >>> 1);
                packed[edgeCount++] = (cappedS << 1) | 1L;
                packed[edgeCount++] = cappedE << 1;
            }
        }
        if (edgeCount == 0 || maxEnd <= minStart) {
            return new SweepStats(minStart, maxEnd, 1, 1, 1, 0.0, new long[0], new int[0]);
        }
        Arrays.sort(packed, 0, edgeCount);

        long[] stepTimes = new long[edgeCount];
        int[] stepValues = new int[edgeCount];
        int stepCount = 0;
        Map<Integer, Long> durationAtLevel = new HashMap<>();

        int open = 0;
        int peak = 0;
        long prevTime = packed[0] >>> 1;
        double weightedArea = 0.0;

        int i = 0;
        while (i < edgeCount) {
            long t = packed[i] >>> 1;
            if (t > prevTime) {
                long dt = t - prevTime;
                weightedArea += (double) open * dt;
                durationAtLevel.merge(open, dt, Long::sum);
                prevTime = t;
            }
            while (i < edgeCount && (packed[i] >>> 1) == t) {
                int delta = (packed[i] & 1L) != 0L ? 1 : -1;
                open += delta;
                if (delta > 0) {
                    peak = Math.max(peak, open);
                }
                i++;
            }
            peak = Math.max(peak, open);
            stepTimes[stepCount] = t;
            stepValues[stepCount] = open;
            stepCount++;
        }

        long totalSpan = maxEnd - minStart;
        double mean = totalSpan > 0L ? weightedArea / totalSpan : 0.0;
        int p99 = timeWeightedPercentile(durationAtLevel, totalSpan, 0.99);
        int p999 = timeWeightedPercentile(durationAtLevel, totalSpan, 0.999);

        return new SweepStats(
                minStart,
                maxEnd,
                peak,
                p99,
                p999,
                mean,
                Arrays.copyOf(stepTimes, stepCount),
                Arrays.copyOf(stepValues, stepCount));
    }

    private static int timeWeightedPercentile(Map<Integer, Long> durationAtLevel, long totalSpan, double quantile) {
        if (totalSpan <= 0L || durationAtLevel.isEmpty()) {
            return 0;
        }
        int[] levels = durationAtLevel.keySet().stream()
                .mapToInt(Integer::intValue)
                .sorted()
                .toArray();
        double target = totalSpan * quantile;
        long cumulative = 0L;
        for (int level : levels) {
            cumulative += durationAtLevel.getOrDefault(level, 0L);
            if (cumulative >= target) {
                return level;
            }
        }
        return levels[levels.length - 1];
    }

    private static HoldBreakdown decomposeHoldTime(
            String canonicalDs, List<CompletedLease> leases, boolean sqlAvailable) {
        long decomposedHeld = 0L;
        long sqlHeld = 0L;
        long outboundHeld = 0L;
        long gcPausedCount = 0L;

        Set<ProjectedRequest> overlappingRequests = findOverlappingLeaseRequests(leases);
        Map<ProjectedRequest, RequestChildSpans> childIndex = new java.util.IdentityHashMap<>();
        Map<String, Long> nonSqlByRoute = new HashMap<>();
        for (CompletedLease lease : leases) {
            if (lease.gcPaused) {
                gcPausedCount++;
            }
            if (!sqlAvailable
                    || lease.unit == null
                    || lease.heldNanos <= 0L
                    || overlappingRequests.contains(lease.unit)) {
                continue;
            }
            RequestChildSpans spans =
                    childIndex.computeIfAbsent(lease.unit, u -> indexRequestChildSpans(u, canonicalDs));
            long leaseStart = lease.obtainedNanos;
            long leaseEnd = saturatedAdd(leaseStart, lease.heldNanos);
            long reqSql = spans.overlapSql(leaseStart, leaseEnd);
            if (lease.statements > 0 && reqSql == 0L) {
                // Statements were counted on the connection without timed SqlPayload spans: leave out of SQL share.
                continue;
            }
            long reqOutbound = spans.overlapOutbound(leaseStart, leaseEnd);
            long cappedSql = Math.min(lease.heldNanos, reqSql);
            long cappedOut = Math.min(lease.heldNanos - cappedSql, reqOutbound);
            long leaseNonSql = Math.max(0L, lease.heldNanos - cappedSql);
            if (leaseNonSql > 0L
                    && lease.unit.route() != null
                    && !lease.unit.route().isBlank()) {
                nonSqlByRoute.merge(lease.unit.route(), leaseNonSql, PoolDemand::saturatedAdd);
            }
            decomposedHeld = saturatedAdd(decomposedHeld, lease.heldNanos);
            sqlHeld = saturatedAdd(sqlHeld, cappedSql);
            outboundHeld = saturatedAdd(outboundHeld, cappedOut);
        }
        String topNonSqlRoute = nonSqlByRoute.entrySet().stream()
                .max(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue)
                        .thenComparing(Map.Entry.<String, Long>comparingByKey().reversed()))
                .map(Map.Entry::getKey)
                .orElse(null);
        long nonSql = Math.max(0L, decomposedHeld - sqlHeld);
        return new HoldBreakdown(decomposedHeld, sqlHeld, outboundHeld, nonSql, topNonSqlRoute, gcPausedCount);
    }

    private static Set<ProjectedRequest> findOverlappingLeaseRequests(List<CompletedLease> leases) {
        Map<ProjectedRequest, List<CompletedLease>> byRequest = new java.util.IdentityHashMap<>();
        for (CompletedLease lease : leases) {
            if (lease.unit != null && lease.heldNanos > 0L) {
                byRequest.computeIfAbsent(lease.unit, k -> new ArrayList<>()).add(lease);
            }
        }
        Set<ProjectedRequest> overlapping = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        byRequest.forEach((req, reqLeases) -> {
            if (reqLeases.size() < 2) {
                return;
            }
            reqLeases.sort((a, b) -> Long.compare(a.obtainedNanos, b.obtainedNanos));
            long maxEnd = Long.MIN_VALUE;
            for (CompletedLease lease : reqLeases) {
                if (lease.obtainedNanos < maxEnd) {
                    overlapping.add(req);
                    return;
                }
                maxEnd = Math.max(maxEnd, saturatedAdd(lease.obtainedNanos, lease.heldNanos));
            }
        });
        return overlapping;
    }

    private static RequestChildSpans indexRequestChildSpans(ProjectedRequest unit, String canonicalDs) {
        List<long[]> sqlList = new ArrayList<>();
        List<long[]> outList = new ArrayList<>();
        for (RuntimeEvent child : unit.children()) {
            if (child.payload() instanceof SqlPayload sql && sql.executed() && sql.completedNanos() >= 0L) {
                String sqlDs = PoolFacts.canonicalizeDataSourceName(sql.dataSource());
                if (sqlDs == null || canonicalDs.equals(sqlDs)) {
                    long end = sql.completedNanos();
                    long start = Math.max(0L, end - Math.max(0L, child.durationNanos()));
                    if (end > start) {
                        sqlList.add(new long[] {start, end});
                    }
                }
            } else if (child.payload() instanceof RestClientPayload rest && rest.completedNanos() >= 0L) {
                long end = rest.completedNanos();
                long start = Math.max(0L, end - Math.max(0L, child.durationNanos()));
                if (end > start) {
                    outList.add(new long[] {start, end});
                }
            } else if (child.payload() instanceof AiPayload ai && ai.completedNanos() >= 0L) {
                long end = ai.completedNanos();
                long start = Math.max(0L, end - Math.max(0L, child.durationNanos()));
                if (end > start) {
                    outList.add(new long[] {start, end});
                }
            }
        }
        return new RequestChildSpans(mergeSpans(sqlList), mergeSpans(outList));
    }

    private static long[][] mergeSpans(List<long[]> raw) {
        if (raw.isEmpty()) {
            return new long[0][];
        }
        raw.sort(Comparator.comparingLong(s -> s[0]));
        List<long[]> merged = new ArrayList<>(raw.size());
        long[] cur = raw.get(0).clone();
        for (int i = 1; i < raw.size(); i++) {
            long[] next = raw.get(i);
            if (next[0] <= cur[1]) {
                cur[1] = Math.max(cur[1], next[1]);
            } else {
                merged.add(cur);
                cur = next.clone();
            }
        }
        merged.add(cur);
        return merged.toArray(long[][]::new);
    }

    private record RequestChildSpans(long[][] sqlSpans, long[][] outboundSpans) {
        long overlapSql(long from, long to) {
            return overlapMerged(sqlSpans, from, to);
        }

        long overlapOutbound(long from, long to) {
            return overlapMerged(outboundSpans, from, to);
        }

        private static long overlapMerged(long[][] spans, long from, long to) {
            if (spans.length == 0 || to <= from) {
                return 0L;
            }
            int lo = 0;
            int hi = spans.length - 1;
            int first = spans.length;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (spans[mid][1] > from) {
                    first = mid;
                    hi = mid - 1;
                } else {
                    lo = mid + 1;
                }
            }
            long sum = 0L;
            for (int i = first; i < spans.length && spans[i][0] < to; i++) {
                long s = Math.max(from, spans[i][0]);
                long e = Math.min(to, spans[i][1]);
                if (e > s) {
                    sum = saturatedAdd(sum, e - s);
                }
            }
            return sum;
        }
    }

    private static List<List<String>> buildRouteRows(DataSourceEvents ds, Set<FailedAttempt> exhaustedSet) {
        Map<String, RouteAgg> byRoute = new LinkedHashMap<>();
        for (CompletedLease lease : ds.leases) {
            String label = lease.unit != null ? lease.unit.route() : "Unattributed / background";
            RouteAgg agg = byRoute.computeIfAbsent(label, k -> new RouteAgg());
            agg.checkouts++;
            agg.waits.add(lease.waitNanos);
            agg.holds.add(lease.heldNanos);
        }
        for (FailedAttempt fail : ds.failures) {
            String label = fail.unit != null ? fail.unit.route() : "Unattributed / background";
            RouteAgg agg = byRoute.computeIfAbsent(label, k -> new RouteAgg());
            agg.checkouts++;
            if (exhaustedSet.contains(fail)) {
                agg.timeouts++;
                agg.waits.add(fail.waitNanos);
            }
        }
        return byRoute.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, RouteAgg>>comparingLong(e -> e.getValue().timeouts)
                        .reversed()
                        .thenComparing(Comparator.<Map.Entry<String, RouteAgg>>comparingLong(
                                        e -> e.getValue().p99Wait())
                                .reversed())
                        .thenComparing(Map.Entry::getKey))
                .limit(10)
                .map(e -> {
                    RouteAgg agg = e.getValue();
                    return List.of(
                            e.getKey(),
                            Long.toString(agg.checkouts),
                            Long.toString(agg.timeouts),
                            InsightText.millis(agg.p99Wait()),
                            agg.holds.isEmpty() ? "—" : InsightText.millis(agg.medianHold()));
                })
                .toList();
    }

    private static List<String> selectExemplars(DataSourceEvents ds) {
        Set<String> ids = new LinkedHashSet<>();
        ds.failures.stream()
                .filter(f -> f.unit != null && f.unit.http())
                .sorted(Comparator.comparingLong((FailedAttempt f) -> f.waitNanos)
                        .reversed())
                .map(f -> f.unit.requestId())
                .limit(2)
                .forEach(ids::add);
        if (ids.size() < 3) {
            ds.leases.stream()
                    .filter(l -> l.unit != null && l.unit.http())
                    .sorted(Comparator.comparingLong((CompletedLease l) -> l.waitNanos + l.heldNanos)
                            .reversed())
                    .map(l -> l.unit.requestId())
                    .limit(3 - ids.size())
                    .forEach(ids::add);
        }
        return List.copyOf(ids);
    }

    private static int maxNestedConnections(
            DataSourceEvents ds, List<FailedAttempt> exhaustedAttempts, InsightsSnapshot snapshot) {
        int max = 1;
        for (ProjectedRequest req : snapshot.requests()) {
            Map<String, Integer> held = ConnectionsPerRequest.maxHeldTogether(req);
            for (Map.Entry<String, Integer> entry : held.entrySet()) {
                if (ds.name.equals(PoolFacts.canonicalizeDataSourceName(entry.getKey()))) {
                    max = Math.max(max, entry.getValue());
                }
            }
        }
        // Also sweep per-owner intervals across completed leases, open leases, and timed-out attempts so a nested
        // REQUIRES_NEW checkout that timed out while the outer lease was still held is detected even on a size-1 pool.
        Map<String, List<long[]>> byOwner = new HashMap<>();
        for (CompletedLease lease : ds.leases) {
            if (lease.ownerKey != null && lease.heldNanos > 0L) {
                byOwner.computeIfAbsent(lease.ownerKey, k -> new ArrayList<>())
                        .add(new long[] {lease.obtainedNanos, saturatedAdd(lease.obtainedNanos, lease.heldNanos)});
            }
        }
        for (OpenSpan open : ds.openLeases) {
            if (open.requestId != null && open.heldNanos > 0L) {
                byOwner.computeIfAbsent("request:" + open.requestId, k -> new ArrayList<>())
                        .add(new long[] {open.obtainedNanos, saturatedAdd(open.obtainedNanos, open.heldNanos)});
            }
        }
        for (FailedAttempt fail : exhaustedAttempts) {
            if (fail.ownerKey != null && fail.waitNanos > 0L) {
                byOwner.computeIfAbsent(fail.ownerKey, k -> new ArrayList<>())
                        .add(new long[] {fail.startNanos, saturatedAdd(fail.startNanos, fail.waitNanos)});
            }
        }
        for (List<long[]> spans : byOwner.values()) {
            if (spans.size() < 2) {
                continue;
            }
            long[] starts = new long[spans.size()];
            long[] ends = new long[spans.size()];
            for (int i = 0; i < spans.size(); i++) {
                starts[i] = spans.get(i)[0];
                ends[i] = spans.get(i)[1];
            }
            max = Math.max(max, sweepIntervals(starts, ends).peak);
        }
        return max;
    }

    /**
     * Returns {@code true} only when a single named worker thread inside one request/execution holds an open connection
     * while simultaneously holding or awaiting a second connection on that exact same worker thread (such as a nested
     * {@code REQUIRES_NEW} checkout). Concurrent checkouts across distinct threads (parallel fan-out) or unnamed
     * virtual threads return {@code false} so parallel SQL is not misclassified as serial hold-and-wait nesting.
     */
    private static boolean hasSameThreadNestedOverlap(DataSourceEvents ds, List<FailedAttempt> exhaustedAttempts) {
        Map<String, List<long[]>> byOwnerAndThread = new HashMap<>();
        for (CompletedLease lease : ds.leases) {
            if (lease.ownerKey != null
                    && lease.heldNanos > 0L
                    && lease.threadKind == io.github.jdubois.bootui.spi.ThreadKind.WORKER
                    && lease.thread != null
                    && !lease.thread.isBlank()) {
                byOwnerAndThread
                        .computeIfAbsent(lease.ownerKey + "\0" + lease.thread, k -> new ArrayList<>())
                        .add(new long[] {lease.obtainedNanos, saturatedAdd(lease.obtainedNanos, lease.heldNanos)});
            }
        }
        for (FailedAttempt fail : exhaustedAttempts) {
            if (fail.ownerKey != null
                    && fail.waitNanos > 0L
                    && fail.threadKind == io.github.jdubois.bootui.spi.ThreadKind.WORKER
                    && fail.thread != null
                    && !fail.thread.isBlank()) {
                byOwnerAndThread
                        .computeIfAbsent(fail.ownerKey + "\0" + fail.thread, k -> new ArrayList<>())
                        .add(new long[] {fail.startNanos, saturatedAdd(fail.startNanos, fail.waitNanos)});
            }
        }
        for (List<long[]> spans : byOwnerAndThread.values()) {
            if (spans.size() < 2) {
                continue;
            }
            long[] starts = new long[spans.size()];
            long[] ends = new long[spans.size()];
            for (int i = 0; i < spans.size(); i++) {
                starts[i] = spans.get(i)[0];
                ends[i] = spans.get(i)[1];
            }
            if (sweepIntervals(starts, ends).peak >= 2) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, ProjectedRequest> indexRequests(List<ProjectedRequest> requests) {
        Map<String, ProjectedRequest> map = new HashMap<>(requests.size() * 2);
        for (ProjectedRequest req : requests) {
            String prefix = req.http() ? "request:" : "execution:";
            map.put(prefix + req.requestId(), req);
        }
        return map;
    }

    private static Set<String> findStwPausedRequests(InsightsSnapshot snapshot) {
        List<GcPayload> stwPauses = new ArrayList<>();
        for (RuntimeEvent event : snapshot.collections()) {
            if (event.payload() instanceof GcPayload gc && gc.pause() && gc.collector() != null) {
                stwPauses.add(gc);
            }
        }
        if (stwPauses.isEmpty()) {
            return Set.of();
        }
        Set<String> pausedUnits = new LinkedHashSet<>();
        for (ProjectedRequest req : snapshot.requests()) {
            if (req.resources() == null) {
                continue;
            }
            outer:
            for (GcPauseRange range : req.resources().gcPauseRanges()) {
                for (GcPayload gc : stwPauses) {
                    if (range.contains(gc.collector(), gc.gcId())) {
                        String prefix = req.http() ? "request:" : "execution:";
                        pausedUnits.add(prefix + req.requestId());
                        break outer;
                    }
                }
            }
        }
        return pausedUnits;
    }

    private static String ownerUnitKey(RuntimeEvent event) {
        if (event.requestId() != null) {
            return "request:" + event.requestId();
        }
        if (event.executionId() != null) {
            return "execution:" + event.executionId();
        }
        return null;
    }

    private static boolean isConnectOrServerSqlState(String sqlState) {
        if (sqlState == null || sqlState.isEmpty()) {
            return false;
        }
        String upper = sqlState.toUpperCase(Locale.ROOT);
        // 08*: connection exception; 28*: invalid auth; 3D*: invalid catalog; 53*: insufficient resources; 57P*:
        // operator intervention / server shutdown or recovery.
        return upper.startsWith("08")
                || upper.startsWith("28")
                || upper.startsWith("3D")
                || upper.startsWith("53")
                || upper.startsWith("57P");
    }

    private static long countDistinctRequestUnits(DataSourceEvents ds) {
        Set<String> units = new LinkedHashSet<>();
        for (CompletedLease l : ds.leases) {
            if (l.ownerKey != null) {
                units.add(l.ownerKey);
            }
        }
        for (FailedAttempt f : ds.failures) {
            if (f.ownerKey != null) {
                units.add(f.ownerKey);
            }
        }
        return units.size();
    }

    private static long countAffectedRequestUnits(DataSourceEvents ds, Set<FailedAttempt> exhaustedSet) {
        Set<String> units = new LinkedHashSet<>();
        for (FailedAttempt f : ds.failures) {
            if (f.ownerKey != null && exhaustedSet.contains(f)) {
                units.add(f.ownerKey);
            }
        }
        for (CompletedLease l : ds.leases) {
            if (l.ownerKey != null && l.waitNanos > WAIT_TARGET_NANOS) {
                units.add(l.ownerKey);
            }
        }
        return units.isEmpty() ? countDistinctRequestUnits(ds) : units.size();
    }

    private static String buildUncounted(
            long healthyDataSources, long unqualifiedDataSources, long missingMonotonic, long missingDataSource) {
        List<String> parts = new ArrayList<>();
        if (healthyDataSources > 0L) {
            parts.add(InsightText.counted(healthyDataSources, "data source")
                    + " had no pool-exhaustion timeouts, sustained full-pool queueing waits, or established retrograde"
                    + " lease-time stretching");
        }
        if (unqualifiedDataSources > 0L) {
            parts.add(InsightText.counted(unqualifiedDataSources, "data source")
                    + " recorded unclassified checkout failures or lacked configured pool maxima");
        }
        if (missingMonotonic > 0L) {
            parts.add(InsightText.counted(missingMonotonic, "connection event") + " lacked monotonic timestamps");
        }
        if (missingDataSource > 0L) {
            parts.add(InsightText.counted(missingDataSource, "connection event") + " had no data source name");
        }
        return parts.isEmpty() ? null : String.join("; ", parts) + ".";
    }

    private static long percentileSorted(long[] sorted, int count, double quantile) {
        if (count <= 0) {
            return 0L;
        }
        int idx = Math.min(count - 1, Math.max(0, (int) Math.ceil(count * quantile) - 1));
        return sorted[idx];
    }

    private static long medianOf(long[] values) {
        if (values.length == 0) {
            return 0L;
        }
        Arrays.sort(values);
        return values[values.length / 2];
    }

    private static String formatMs(double ms) {
        return ms < 10.0 ? String.format(Locale.ROOT, "%.1f", ms) : Long.toString(Math.round(ms));
    }

    private static long saturatedAdd(long left, long right) {
        if (right <= 0L) {
            return left;
        }
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static final class DataSourceEvents {
        final String name;
        final Set<Long> completedObtainedNanos = new java.util.HashSet<>();
        final List<CompletedLease> leases = new ArrayList<>();
        final List<FailedAttempt> failures = new ArrayList<>();
        final List<OpenSpan> openLeases = new ArrayList<>();

        DataSourceEvents(String name) {
            this.name = name;
        }
    }

    private record CompletedLease(
            long obtainedNanos,
            long heldNanos,
            long waitNanos,
            int statements,
            String ownerKey,
            String thread,
            io.github.jdubois.bootui.spi.ThreadKind threadKind,
            ProjectedRequest unit,
            boolean gcPaused) {}

    private record FailedAttempt(
            long startNanos,
            long waitNanos,
            String exceptionClass,
            String sqlState,
            String ownerKey,
            String thread,
            io.github.jdubois.bootui.spi.ThreadKind threadKind,
            ProjectedRequest unit) {}

    private record OpenSpan(long obtainedNanos, long heldNanos, long waitNanos, String requestId) {}

    private record SweepStats(
            long spanStart,
            long spanEnd,
            int peak,
            int p99,
            int p999,
            double mean,
            long[] stepTimes,
            int[] stepValues) {

        int concurrencyAt(long nanoTime) {
            if (stepTimes.length == 0 || nanoTime < stepTimes[0]) {
                return 0;
            }
            int idx = Arrays.binarySearch(stepTimes, nanoTime);
            if (idx >= 0) {
                return stepValues[idx];
            }
            int ins = -idx - 2;
            return ins >= 0 ? stepValues[ins] : 0;
        }

        int peakBetween(long startInclusive, long endExclusive) {
            int max = concurrencyAt(startInclusive);
            if (stepTimes.length == 0 || endExclusive <= startInclusive) {
                return max;
            }
            int idx = Arrays.binarySearch(stepTimes, startInclusive + 1L);
            int i = idx >= 0 ? idx : -idx - 1;
            while (i < stepTimes.length && stepTimes[i] < endExclusive) {
                max = Math.max(max, stepValues[i]);
                i++;
            }
            return max;
        }
    }

    private record HoldBreakdown(
            long decomposedHeldNanos,
            long sqlHeldNanos,
            long outboundHeldNanos,
            long nonSqlHeldNanos,
            String topNonSqlHoldRoute,
            long gcPausedLeases) {}

    private record UslAssessment(
            LeaseTimeFitter.Fit fit,
            int steadyWindows,
            int nStar,
            int diminishingReturns,
            int plateau99,
            int littleFloor,
            double leaseAtMinConcurrency,
            double leaseAtMaxConcurrency,
            double maxWindowConcurrency,
            double busyMeanConcurrency) {}

    private record ReplayResult(int targetSize, boolean targetMet, boolean lowerBound) {}

    private static final class RouteAgg {
        long checkouts;
        long timeouts;
        final List<Long> waits = new ArrayList<>();
        final List<Long> holds = new ArrayList<>();

        long p99Wait() {
            if (waits.isEmpty()) {
                return 0L;
            }
            long[] arr = waits.stream().mapToLong(Long::longValue).sorted().toArray();
            return percentileSorted(arr, arr.length, 0.99);
        }

        long medianHold() {
            long[] arr = holds.stream().mapToLong(Long::longValue).toArray();
            return medianOf(arr);
        }
    }
}
