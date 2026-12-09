package io.github.jdubois.bootui.core.dto;

/**
 * Statistically fitted response-time Universal Scalability Law (USL) quantities for one datasource across qualified
 * steady-state busy windows, kept distinct from directly observed and simulated replay quantities.
 */
public record PoolSizingFittedDto(
        String model,
        int steadyWindows,
        double rSquared,
        double contentionSigma,
        double coherencyKappa,
        boolean kappaSignificantAt95,
        int littleLawFloor,
        int diminishingReturnsConnections,
        int plateau99Connections,
        Integer estimatedPeakThroughputConnections,
        boolean retrogradeObserved,
        boolean coLocatedHostCpuConfounded) {}
