package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import io.github.jdubois.bootui.engine.journal.GcPayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalCompleteness;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LatencyHistogram;
import io.github.jdubois.bootui.engine.journal.RunJvmFacts;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.WorkloadWindowQualifier;
import io.github.jdubois.bootui.engine.resources.JfrProfiler;
import io.github.jdubois.bootui.engine.resources.ResourceTrack;
import io.github.jdubois.bootui.engine.support.Percentiles;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Collects passive, bounded JVM workload evidence without invoking safepoint thread dumps
 * ({@code ThreadDumpService}), heap class histograms ({@code GC.class_histogram}), or starting JFR recordings.
 */
public final class JvmWorkloadEvidenceCollector {

    /** Default warmup exclusion window after application readiness / journal start. */
    public static final long DEFAULT_WARMUP_MILLIS = 15_000L;

    private static final int MIN_PAUSES_FOR_P95 = 5;

    /** Lightweight thread-count observation avoiding any safepoint thread dump or deadlock scan. */
    public record ThreadCounts(int livePlatformThreads, int peakPlatformThreads) {
        public static ThreadCounts captureLive() {
            try {
                ThreadMXBean bean = ManagementFactory.getThreadMXBean();
                return new ThreadCounts(bean.getThreadCount(), bean.getPeakThreadCount());
            } catch (RuntimeException | LinkageError ex) {
                return new ThreadCounts(0, 0);
            }
        }
    }

    /** Lightweight active GC collector snapshot from MXBean names and runtime properties. */
    public record CollectorObservation(String collectorFamily, List<String> collectorBeanNames, boolean generational) {
        public CollectorObservation {
            collectorBeanNames = collectorBeanNames == null ? List.of() : List.copyOf(collectorBeanNames);
        }

        public static CollectorObservation captureLive() {
            List<String> names = new ArrayList<>();
            try {
                for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
                    if (bean != null && bean.getName() != null) {
                        names.add(bean.getName());
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty list.
            }
            List<String> rawArgs = List.of();
            try {
                List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
                if (args != null) {
                    rawArgs = args;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty list.
            }
            RunJvmFacts.CollectorShape shape = RunJvmFacts.classifyCollector(
                    names,
                    System.getProperty("java.vm.name"),
                    System.getProperty("org.graalvm.nativeimage.imagecode"),
                    rawArgs);
            return new CollectorObservation(shape.family(), names, shape.generational());
        }
    }

    private final RuntimeJournal journal;
    private final JournalAggregates aggregates;
    private final BootUiDiagnosticGcTracker diagnosticGcTracker;
    private final ContainerMemoryLimitDetector containerMemoryDetector;
    private final ContainerCpuDetector containerCpuDetector;
    private final Supplier<JfrProfiler.Snapshot> jfrSnapshotSupplier;
    private final Supplier<ThreadCounts> threadCountsSupplier;
    private final Supplier<CollectorObservation> collectorSupplier;
    private final LongSupplier clockMillis;
    private final long warmupMillis;

    public JvmWorkloadEvidenceCollector(RuntimeJournal journal, JournalAggregates aggregates) {
        this(
                journal,
                aggregates,
                BootUiDiagnosticGcTracker.SHARED,
                ContainerMemoryLimitDetector.standard(),
                ContainerCpuDetector.standard(),
                () -> JfrProfiler.shared().snapshot(),
                ThreadCounts::captureLive,
                CollectorObservation::captureLive,
                System::currentTimeMillis,
                DEFAULT_WARMUP_MILLIS);
    }

    public JvmWorkloadEvidenceCollector(
            RuntimeJournal journal,
            JournalAggregates aggregates,
            BootUiDiagnosticGcTracker diagnosticGcTracker,
            ContainerMemoryLimitDetector containerMemoryDetector,
            ContainerCpuDetector containerCpuDetector,
            Supplier<JfrProfiler.Snapshot> jfrSnapshotSupplier,
            Supplier<ThreadCounts> threadCountsSupplier,
            Supplier<CollectorObservation> collectorSupplier,
            LongSupplier clockMillis,
            long warmupMillis) {
        this.journal = journal;
        this.aggregates = aggregates;
        this.diagnosticGcTracker = diagnosticGcTracker;
        this.containerMemoryDetector = containerMemoryDetector;
        this.containerCpuDetector = containerCpuDetector;
        this.jfrSnapshotSupplier = jfrSnapshotSupplier;
        this.threadCountsSupplier = threadCountsSupplier;
        this.collectorSupplier = collectorSupplier;
        this.clockMillis = clockMillis;
        this.warmupMillis = Math.max(0L, warmupMillis);
    }

    public JvmWorkloadEvidenceDto collect() {
        ThreadCounts threads = threadCountsSupplier.get();
        CollectorObservation collector = collectorSupplier.get();
        ContainerMemoryLimitDetector.CgroupMemorySample cgroupMem = containerMemoryDetector == null
                ? ContainerMemoryLimitDetector.CgroupMemorySample.unavailable()
                : containerMemoryDetector.detect();
        ContainerCpuDetector.CgroupCpuSample cgroupCpu = containerCpuDetector == null
                ? ContainerCpuDetector.CgroupCpuSample.unavailable()
                : containerCpuDetector.detect();
        JfrProfiler.Snapshot jfr = jfrSnapshotSupplier == null ? null : safeJfrSnapshot();

        List<String> unavailableSignals = new ArrayList<>();
        List<String> limitations = new ArrayList<>();

        Double cgroupCpuQuotaCores =
                cgroupCpu.quotaCores().isPresent() ? cgroupCpu.quotaCores().getAsDouble() : null;
        Long cgroupCpuPeriods =
                cgroupCpu.periods().isPresent() ? cgroupCpu.periods().getAsLong() : null;
        Long cgroupCpuThrottledPeriods = cgroupCpu.throttledPeriods().isPresent()
                ? cgroupCpu.throttledPeriods().getAsLong()
                : null;
        Long cgroupCpuThrottledMillis = cgroupCpu.throttledMicros().isPresent()
                ? cgroupCpu.throttledMicros().getAsLong() / 1_000L
                : null;
        if (cgroupCpuQuotaCores == null && cgroupCpuPeriods == null) {
            unavailableSignals.add("cgroup v2 CPU quota and throttling counters (cpu.max / cpu.stat)");
        }
        if (cgroupMem.limit().isEmpty() && cgroupMem.current().isEmpty()) {
            unavailableSignals.add("cgroup container memory limit and current usage");
        }

        if (cgroupCpuThrottledPeriods != null || cgroupCpuPeriods != null) {
            limitations.add("Linux cgroup cpu.stat counters (nr_periods, nr_throttled, throttled_usec) are cumulative"
                    + " since container creation and include JVM startup CPU bursts.");
        }

        Long cgroupOomEvents = extractCgroupOomEvents(cgroupMem.events());

        long jfrRunFloorMillis =
                journal != null && journal.settings().enabled() ? journal.run().startedAtEpochMillis() : Long.MIN_VALUE;
        boolean jfrFromPreviousRun = jfr != null
                && jfr.state() == JfrProfiler.State.COMPLETED
                && jfr.startedAt() != null
                && jfr.startedAt().toEpochMilli() < jfrRunFloorMillis;
        boolean jfrCompleted = jfr != null && jfr.state() == JfrProfiler.State.COMPLETED && !jfrFromPreviousRun;
        // Analysis.cpuSamples() and Analysis.pinnedEvents() already include outside-request samples/events.
        Long jfrCpuSamples = jfrCompleted ? jfr.analysis().cpuSamples() : null;
        Long jfrAllocatedBytes = null;
        Long jfrPinnedEvents = null;
        if (jfrCompleted) {
            long alloc = 0L;
            for (JfrProfiler.RequestSamples samples : jfr.analysis().requests().values()) {
                alloc = saturatedAdd(alloc, Math.max(0L, samples.allocatedBytes()));
            }
            jfrAllocatedBytes = alloc;
            jfrPinnedEvents =
                    jfr.virtualThreadPinningSupported() ? jfr.analysis().pinnedEvents() : null;
            limitations.add("JFR allocated bytes sum request-segment allocation samples"
                    + (jfr.analysis().requestsTruncated() ? " (requests beyond the first 10,000 were truncated)" : "")
                    + " and exclude allocations outside request segments.");
        } else if (jfrFromPreviousRun) {
            unavailableSignals.add("opt-in JFR resource profile session (last completed session belongs to an earlier"
                    + " application run)");
        } else {
            unavailableSignals.add("opt-in JFR resource profile session (not yet run)");
        }

        boolean subMsCollector =
                "ZGC".equals(collector.collectorFamily()) || "SHENANDOAH".equals(collector.collectorFamily());
        boolean pauseQuantizationApplies = subMsCollector;

        if (journal == null || !journal.settings().enabled()) {
            unavailableSignals.add("runtime journal (disabled)");
            limitations.add("The runtime journal is disabled, so request latency, allocation rate, and GC pause"
                    + " history are unavailable.");
            limitations.add(
                    "Local observations do not establish representativeness of the target deployment" + " workload.");
            return new JvmWorkloadEvidenceDto(
                    false,
                    null,
                    null,
                    null,
                    warmupMillis,
                    false,
                    "Runtime journal is disabled (bootui.runtime-journal.enabled=false); passive MXBean and cgroup"
                            + " readings are shown without steady-state workload history.",
                    collector.collectorFamily(),
                    collector.collectorBeanNames(),
                    collector.generational(),
                    0L,
                    0L,
                    null,
                    null,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    pauseQuantizationApplies,
                    null,
                    "Runtime journal is disabled, so post-collection heap occupancy was not recorded.",
                    null,
                    0L,
                    0L,
                    null,
                    null,
                    null,
                    null,
                    0L,
                    threads.livePlatformThreads(),
                    threads.peakPlatformThreads(),
                    cgroupCpuQuotaCores,
                    cgroupCpuPeriods,
                    cgroupCpuThrottledPeriods,
                    cgroupCpuThrottledMillis,
                    cgroupOomEvents,
                    jfrCompleted,
                    jfrCpuSamples,
                    jfrAllocatedBytes,
                    jfrPinnedEvents,
                    unavailableSignals,
                    limitations);
        }

        if (!journal.records(JournalSource.GC)) {
            unavailableSignals.add("runtime journal gc source");
        }
        if (!journal.records(JournalSource.HTTP)) {
            unavailableSignals.add("runtime journal http source");
        }
        if (!journal.records(JournalSource.RESOURCES)) {
            unavailableSignals.add("runtime journal resources source");
        }

        JournalAggregates.AggregatesSnapshot aggSnap = aggregates != null ? aggregates.snapshot() : null;
        Long readyAt = aggregates != null ? aggregates.runReadyAtEpochMillis() : null;
        long runAnchor = readyAt != null ? readyAt : journal.run().startedAtEpochMillis();
        long clearAt = aggSnap != null ? JournalCompleteness.clearAt(aggSnap) : 0L;
        Long lossHorizonObj = journal.lossHorizonMillis();
        long lossHorizon = lossHorizonObj != null ? lossHorizonObj : 0L;

        // Separate warmup/clear qualification from EvidenceRing eviction so active ring turnover at nowMillis never
        // flips steadyStateReached back to false or discards retained post-warmup GC and ResourceTrack samples.
        OptionalLong postWarmupStartOpt =
                WorkloadWindowQualifier.steadyStateStartMillis(runAnchor, clearAt, warmupMillis);
        long nowMillis = clockMillis.getAsLong();
        boolean steadyStateReached = postWarmupStartOpt.isPresent() && nowMillis >= postWarmupStartOpt.getAsLong();
        Long postWarmupStart = postWarmupStartOpt.isPresent() ? postWarmupStartOpt.getAsLong() : null;
        long postLossFloor = lossHorizon > 0 ? saturatedAdd(lossHorizon, 1L) : 0L;
        Long httpWindowStart = steadyStateReached && postWarmupStart != null
                ? Math.max(postWarmupStart, Math.min(postLossFloor, nowMillis))
                : postWarmupStart;
        Long windowStart = steadyStateReached ? httpWindowStart : postWarmupStart;

        List<Long> organicStwDurationsMillis = new ArrayList<>();
        long organicStwCount = 0L;
        long organicStwTotalMillis = 0L;
        long organicStwMaxMillis = -1L;
        long concurrentCount = 0L;
        long concurrentTotalMillis = 0L;
        long diagnosticExcluded = 0L;
        long unknownOrigin = 0L;
        long allocationStalls = 0L;
        long maxReclaimingPostGcBytes = -1L;
        boolean sawMinorGc = false;
        boolean sawZeroMsStwPause = false;

        long steadyHttpCount = 0L;
        long steadyErrorCount = 0L;
        long gcOverlappingRequests = 0L;
        LatencyHistogram steadyHttpLatency = new LatencyHistogram();
        long latestObservedMillis = -1L;

        List<JournalEntry> entries = journal.entries();
        for (JournalEntry entry : entries) {
            RuntimeEvent event = entry.event();
            long epoch = event.epochMillis();
            latestObservedMillis = Math.max(latestObservedMillis, epoch);
            if (!steadyStateReached || postWarmupStart == null || epoch < postWarmupStart) {
                continue;
            }
            if (event.source() == JournalSource.GC && event.payload() instanceof GcPayload gc) {
                WorkloadWindowQualifier.GcOrigin origin = diagnosticGcTracker != null
                        ? WorkloadWindowQualifier.classifyGc(gc, diagnosticGcTracker::classifyGcOrigin)
                        : WorkloadWindowQualifier.classifyGc(gc);
                if (origin == WorkloadWindowQualifier.GcOrigin.DIAGNOSTIC) {
                    diagnosticExcluded++;
                    continue;
                }
                if (origin == WorkloadWindowQualifier.GcOrigin.UNKNOWN) {
                    unknownOrigin++;
                }
                long durationMs = Math.max(0L, event.durationNanos() / 1_000_000L);
                if (gc.pause()) {
                    organicStwCount++;
                    organicStwTotalMillis = saturatedAdd(organicStwTotalMillis, durationMs);
                    organicStwMaxMillis = Math.max(organicStwMaxMillis, durationMs);
                    organicStwDurationsMillis.add(durationMs);
                    if (durationMs == 0L) {
                        sawZeroMsStwPause = true;
                    }
                } else {
                    concurrentCount++;
                    concurrentTotalMillis = saturatedAdd(concurrentTotalMillis, durationMs);
                }
                if (isAllocationStallCause(gc.cause())) {
                    allocationStalls++;
                }
                if (WorkloadWindowQualifier.isMajorOrOldGenReclaimingGc(gc)) {
                    maxReclaimingPostGcBytes = Math.max(maxReclaimingPostGcBytes, gc.heapAfterBytes());
                } else if (isMinorOrYoungGc(gc)) {
                    sawMinorGc = true;
                }
            } else if (event.source() == JournalSource.HTTP && event.payload() instanceof HttpPayload http) {
                if (lossHorizon > 0 && epoch <= lossHorizon) {
                    continue;
                }
                steadyHttpCount++;
                if (http.status() >= 500) {
                    steadyErrorCount++;
                }
                if (event.durationNanos() >= 0) {
                    steadyHttpLatency.recordNanos(event.durationNanos());
                }
                if (http.resources() != null
                        && !http.resources().gcPauseRanges().isEmpty()) {
                    gcOverlappingRequests++;
                }
            }
        }

        if (steadyHttpCount == 0
                && aggSnap != null
                && steadyStateReached
                && lossHorizon > 0
                && !aggSnap.routes().isEmpty()) {
            limitations.add("Earlier HTTP events were evicted from the retained journal ring before this read, and no"
                    + " post-eviction HTTP requests remain in the ring; whole-run route aggregates are intentionally"
                    + " not substituted into steady-state throughput or percentiles because they include warmup"
                    + " traffic.");
        }

        pauseQuantizationApplies |= sawZeroMsStwPause;
        Long organicStwMaxDto = organicStwCount > 0 ? organicStwMaxMillis : null;
        Long organicStwP95Millis = computeP95Millis(organicStwDurationsMillis);

        Long windowEnd = steadyStateReached
                ? (latestObservedMillis >= 0 && windowStart != null && latestObservedMillis >= windowStart
                        ? Math.max(latestObservedMillis, nowMillis)
                        : nowMillis)
                : null;
        Double throughputPerSec = null;
        if (steadyStateReached && httpWindowStart != null && windowEnd != null && steadyHttpCount > 0) {
            long spanMillis = windowEnd - httpWindowStart;
            if (spanMillis >= 1_000L) {
                double rate = (steadyHttpCount * 1000.0) / spanMillis;
                if (Double.isFinite(rate)) {
                    throughputPerSec = rate;
                }
            }
        }

        Long allocationRateBytesPerSec = steadyStateReached ? computeSteadyAllocationRate(postWarmupStart) : null;

        Long liveSetEstimate = maxReclaimingPostGcBytes >= 0 ? maxReclaimingPostGcBytes : null;
        String liveSetBasis;
        if (liveSetEstimate != null) {
            liveSetBasis = collector.generational()
                    ? "Peak heap occupancy immediately after steady-state old-generation / full reclaiming GC"
                            + " collections (young-only evacuation collections excluded)."
                    : "Peak heap occupancy immediately after steady-state major concurrent GC cycles on this"
                            + " single-generation collector (oldGenAfterBytes is not applicable).";
        } else if (sawMinorGc) {
            liveSetBasis = "Only minor/young GC collections occurred in the steady-state window; young-GC post-heap"
                    + " occupancy includes uncollected old-generation objects and is not treated as a live set.";
        } else {
            liveSetBasis = "No reclaiming old-generation or major GC cycle occurred in the steady-state window.";
        }

        String windowNote = buildWindowQualificationNote(
                readyAt != null, steadyStateReached, warmupMillis, lossHorizon, steadyHttpCount, aggSnap);

        if (pauseQuantizationApplies) {
            limitations.add("HotSpot JMX GcInfo reports collection durations in whole milliseconds; sub-millisecond"
                    + " ZGC and Shenandoah pauses quantize to 0-1 ms unless measured with JFR or GC logs.");
        }
        if (concurrentCount > 0) {
            limitations.add("Concurrent GC cycle elapsed time ("
                    + concurrentTotalMillis
                    + " ms across "
                    + concurrentCount
                    + " cycles) runs alongside application threads and is neither stop-the-world pause time nor"
                    + " CPU time.");
        }
        if (unknownOrigin > 0) {
            limitations.add("Diagnostic GC attribution was incomplete for "
                    + unknownOrigin
                    + " collection(s) (diagnostic window history was truncated or reset), so self-inflicted GCs"
                    + " could not be ruled out for those events.");
        }
        if (gcOverlappingRequests > 0) {
            limitations.add("GC/request overlap ("
                    + gcOverlappingRequests
                    + " request(s)) records that a stop-the-world collection completed during the request's execution"
                    + " segment; overlap is a correlation, not proof that GC caused tail latency.");
        }
        if (aggSnap != null && hasJournalLoss(aggSnap)) {
            limitations.add("The runtime journal recorded dropped, missed, or cleared events during this run; inspect"
                    + " window completeness before drawing firm conclusions.");
        }
        limitations.add("Observations reflect the workload exercised against this JVM so far and are not automatically"
                + " representative of production traffic.");

        return new JvmWorkloadEvidenceDto(
                true,
                journal.run().id(),
                windowStart,
                windowEnd,
                warmupMillis,
                steadyStateReached,
                windowNote,
                collector.collectorFamily(),
                collector.collectorBeanNames(),
                collector.generational(),
                organicStwCount,
                organicStwTotalMillis,
                organicStwMaxDto,
                organicStwP95Millis,
                concurrentCount,
                concurrentTotalMillis,
                diagnosticExcluded,
                unknownOrigin,
                allocationStalls,
                pauseQuantizationApplies,
                liveSetEstimate,
                liveSetBasis,
                allocationRateBytesPerSec,
                steadyHttpCount,
                steadyErrorCount,
                throughputPerSec,
                steadyHttpLatency.percentileMicros(50),
                steadyHttpLatency.percentileMicros(95),
                steadyHttpLatency.percentileMicros(99),
                gcOverlappingRequests,
                threads.livePlatformThreads(),
                threads.peakPlatformThreads(),
                cgroupCpuQuotaCores,
                cgroupCpuPeriods,
                cgroupCpuThrottledPeriods,
                cgroupCpuThrottledMillis,
                cgroupOomEvents,
                jfrCompleted,
                jfrCpuSamples,
                jfrAllocatedBytes,
                jfrPinnedEvents,
                unavailableSignals,
                limitations);
    }

    private Long computeSteadyAllocationRate(Long windowStart) {
        if (aggregates == null) {
            return null;
        }
        ResourceTrack track = aggregates.resourceTrack();
        long totalBytes = 0L;
        long totalIntervalNanos = 0L;
        for (ResourceTrack.Point point : track.points()) {
            if (windowStart != null && point.epochMillis() < windowStart) {
                continue;
            }
            if (point.allocatedBytes() >= 0 && point.intervalNanos() > 0) {
                totalBytes = saturatedAdd(totalBytes, point.allocatedBytes());
                totalIntervalNanos = saturatedAdd(totalIntervalNanos, point.intervalNanos());
            }
        }
        if (totalIntervalNanos <= 0L) {
            return null;
        }
        double perSec = (totalBytes * 1_000_000_000.0) / totalIntervalNanos;
        if (!Double.isFinite(perSec) || perSec < 0.0) {
            return null;
        }
        return perSec >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.round(perSec);
    }

    private JfrProfiler.Snapshot safeJfrSnapshot() {
        try {
            return jfrSnapshotSupplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static Long extractCgroupOomEvents(MemoryContext.CgroupMemoryEvents events) {
        if (events == null) {
            return null;
        }
        Long oom = events.oom();
        Long oomKill = events.oomKill();
        if (oom == null && oomKill == null) {
            return null;
        }
        return Math.max(oom != null ? oom : 0L, oomKill != null ? oomKill : 0L);
    }

    private static boolean isAllocationStallCause(String cause) {
        if (cause == null || cause.isBlank()) {
            return false;
        }
        String lower = cause.toLowerCase(Locale.ROOT);
        return lower.contains("allocation stall")
                || lower.contains("to-space exhausted")
                || lower.contains("evacuation failure")
                || lower.contains("concurrent mode failure");
    }

    private static boolean isMinorOrYoungGc(GcPayload gc) {
        String collector = gc.collector() == null ? "" : gc.collector().toLowerCase(Locale.ROOT);
        String action = gc.action() == null ? "" : gc.action().toLowerCase(Locale.ROOT);
        return !collector.contains("pauses")
                && (action.contains("minor")
                        || collector.contains("minor")
                        || collector.contains("young")
                        || collector.equals("ps scavenge")
                        || collector.equals("copy"));
    }

    private static Long computeP95Millis(List<Long> values) {
        if (values.size() < MIN_PAUSES_FOR_P95) {
            return null;
        }
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = Percentiles.nearestRankIndex(sorted.size(), 95);
        return sorted.get(index);
    }

    private static String buildWindowQualificationNote(
            boolean readyKnown,
            boolean steadyStateReached,
            long warmupMillis,
            long lossHorizon,
            long steadyHttpCount,
            JournalAggregates.AggregatesSnapshot aggSnap) {
        StringBuilder sb = new StringBuilder();
        if (!steadyStateReached) {
            sb.append("Warmup exclusion window (")
                    .append(warmupMillis / 1_000L)
                    .append(" s) has not completed yet; wait for warmup to finish and exercise representative traffic"
                            + " before sizing or ranking collectors.");
        } else {
            sb.append("Steady-state window excludes the first ")
                    .append(warmupMillis / 1_000L)
                    .append(" s after ")
                    .append(readyKnown ? "application readiness" : "journal start (lifecycle readiness event absent)")
                    .append("; ")
                    .append(steadyHttpCount)
                    .append(" steady-state HTTP request(s) observed.");
        }
        if (lossHorizon > 0) {
            sb.append(" Events at or before epoch ")
                    .append(lossHorizon)
                    .append(" ms were evicted or cleared, so the steady-state window starts strictly after that"
                            + " horizon.");
        }
        if (aggSnap != null && aggSnap.overflowed().getOrDefault("routes", 0L) > 0) {
            sb.append(" Distinct route buckets reached the cardinality cap and overflowed into Other.");
        }
        return sb.toString();
    }

    private static boolean hasJournalLoss(JournalAggregates.AggregatesSnapshot snapshot) {
        if (JournalCompleteness.clears(snapshot) > 0) {
            return true;
        }
        for (JournalSource source : JournalSource.values()) {
            if (JournalCompleteness.dropped(snapshot, source) > 0
                    || JournalCompleteness.missed(snapshot, source) > 0
                    || JournalCompleteness.failed(snapshot, source) > 0) {
                return true;
            }
        }
        return false;
    }

    private static long saturatedAdd(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }
}
