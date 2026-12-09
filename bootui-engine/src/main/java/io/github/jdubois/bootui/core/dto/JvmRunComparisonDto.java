package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Controlled previous-versus-current application run comparison for evaluating JVM collector and heap changes.
 *
 * <p>A {@code recommendedWinner} is reported only when both runs pass workload and environment comparability checks
 * and objective measurements establish a clear improvement without material regressions.</p>
 */
public record JvmRunComparisonDto(
        String status,
        boolean comparable,
        String recommendedWinner,
        String summary,
        String baselineSource,
        String baselineNote,
        String previousRunId,
        String currentRunId,
        String previousCollector,
        String currentCollector,
        Long previousMaxHeapBytes,
        Long currentMaxHeapBytes,
        long previousUnits,
        long currentUnits,
        Double routeMixDistance,
        List<JvmRunMetricDeltaDto> metrics,
        List<String> incomparabilityReasons,
        List<String> limitations) {

    public JvmRunComparisonDto {
        metrics = DtoCollections.immutableCopy(metrics);
        incomparabilityReasons = DtoCollections.immutableCopy(incomparabilityReasons);
        limitations = DtoCollections.immutableCopy(limitations);
        routeMixDistance = routeMixDistance != null && Double.isFinite(routeMixDistance) ? routeMixDistance : null;
    }
}
