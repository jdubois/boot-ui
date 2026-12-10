package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Passive, bounded runtime and workload evidence for JVM memory and GC tuning.
 *
 * <p>Assembled from lightweight MXBean counters, cgroup files when readable, the runtime journal, and any already
 * completed opt-in JFR resource profile without triggering safepoint thread dumps, heap histograms, or recordings.</p>
 */
public record JvmWorkloadEvidenceDto(
        boolean journalEnabled,
        String runId,
        Long windowStartEpochMillis,
        Long windowEndEpochMillis,
        long warmupMillis,
        boolean steadyStateReached,
        String windowQualificationNote,
        String collectorFamily,
        List<String> collectorBeanNames,
        boolean generationalCollector,
        long organicStwGcCount,
        long organicStwGcTotalMillis,
        Long organicStwGcMaxMillis,
        Long organicStwGcP95Millis,
        long concurrentCycleCount,
        long concurrentCycleTotalMillis,
        long diagnosticGcExcludedCount,
        long unknownOriginGcCount,
        long allocationStallCount,
        boolean pauseQuantizationApplies,
        Long liveSetEstimateBytes,
        String liveSetBasis,
        Long allocationRateBytesPerSec,
        long steadyStateRequestCount,
        long steadyStateErrorCount,
        Double requestThroughputPerSec,
        Long requestLatencyP50Micros,
        Long requestLatencyP95Micros,
        Long requestLatencyP99Micros,
        long gcOverlappingRequestCount,
        int livePlatformThreads,
        int peakPlatformThreads,
        Double cgroupCpuQuotaCores,
        Long cgroupCpuPeriods,
        Long cgroupCpuThrottledPeriods,
        Long cgroupCpuThrottledMillis,
        Long cgroupMemoryOomEvents,
        boolean jfrSessionAvailable,
        Long jfrCpuSamples,
        Long jfrAllocatedBytes,
        Long jfrPinnedEvents,
        List<String> unavailableSignals,
        List<String> limitations) {

    public JvmWorkloadEvidenceDto {
        collectorBeanNames = DtoCollections.immutableCopy(collectorBeanNames);
        unavailableSignals = DtoCollections.immutableCopy(unavailableSignals);
        limitations = DtoCollections.immutableCopy(limitations);
        requestThroughputPerSec = requestThroughputPerSec != null && Double.isFinite(requestThroughputPerSec)
                ? requestThroughputPerSec
                : null;
        cgroupCpuQuotaCores =
                cgroupCpuQuotaCores != null && Double.isFinite(cgroupCpuQuotaCores) ? cgroupCpuQuotaCores : null;
    }
}
