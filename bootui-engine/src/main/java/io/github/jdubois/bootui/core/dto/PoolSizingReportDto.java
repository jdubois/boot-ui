package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Evidence-qualified connection-pool sizing report shared across the Database Connection Pools panel, REST API, MCP,
 * and CLI.
 *
 * @param poolLibraryPresent whether a supported connection-pool library is present
 * @param framework the active framework identifier ({@code spring-boot} or {@code quarkus})
 * @param runtimeInsightsAvailable whether Runtime Insights is enabled and available for detailed evidence inspection
 * @param total the number of pools evaluated
 * @param pools per-pool sizing assessments, in the same order as {@link HikariPoolsReport#pools()}
 */
public record PoolSizingReportDto(
        boolean poolLibraryPresent,
        String framework,
        boolean runtimeInsightsAvailable,
        int total,
        List<PoolSizingRecommendationDto> pools) {

    public PoolSizingReportDto {
        pools = DtoCollections.immutableCopy(pools);
    }
}
