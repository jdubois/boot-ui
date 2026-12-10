package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Qualified memory-planning observations, starting heap bounds, and deployment notes for the JVM Tuning advisor.
 *
 * <p>Nullable byte fields remain {@code null} when an observation or target constraint is unavailable rather than
 * substituting {@code 0}. Reserved, committed, used, and cgroup-charged bytes are reported separately and never summed
 * across overlapping categories.</p>
 */
public record JvmMemoryPlanningNotesDto(
        boolean budgetFeasible,
        String infeasibilityReason,
        Long targetBudgetBytes,
        Long modeledReservedBytes,
        Long observedHeapUsedBytes,
        Long observedHeapCommittedBytes,
        Long observedHeapMaxBytes,
        Long observedMetaspaceUsedBytes,
        Long observedMetaspaceCommittedBytes,
        Long observedCodeCacheCommittedBytes,
        Long observedDirectBufferUsedBytes,
        Long cgroupLimitBytes,
        Long cgroupCurrentBytes,
        Long recommendedMinHeapBytes,
        Long recommendedMaxHeapBytes,
        String heapRangeBasis,
        String initialMaxHeapNote,
        String metaspaceCapNote,
        String kubernetesRequestsVsLimitsNote,
        List<String> accountingNotes,
        List<String> warnings) {

    public JvmMemoryPlanningNotesDto {
        accountingNotes = DtoCollections.immutableCopy(accountingNotes);
        warnings = DtoCollections.immutableCopy(warnings);
    }
}
