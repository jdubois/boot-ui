package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Evidence-qualified maximum-pool-size assessment for one JDBC connection pool.
 *
 * <p>{@code status} is one of {@code INSUFFICIENT_EVIDENCE}, {@code NO_CHANGE_SUPPORTED},
 * {@code SHORTEN_HOLD_TIME_FIRST}, or {@code CANDIDATE_EXPERIMENT}. {@code candidateMaximumPoolSize} is populated only
 * for {@code CANDIDATE_EXPERIMENT}.</p>
 */
public record PoolSizingRecommendationDto(
        String beanName,
        String poolName,
        String canonicalDataSource,
        String implementation,
        Integer currentMaximumPoolSize,
        Integer currentMinimumIdle,
        Long connectionTimeoutMs,
        String status,
        Integer candidateMaximumPoolSize,
        Integer candidateRangeMin,
        Integer candidateRangeMax,
        boolean candidateIsLowerBound,
        String headline,
        String explanation,
        String runtimeInsightsObservationId,
        PoolSizingObservedDto observed,
        PoolSizingSimulatedDto simulated,
        PoolSizingFittedDto fitted,
        PoolSizingConfigurationDto configuration,
        List<String> limitations,
        List<String> validationSteps) {

    public PoolSizingRecommendationDto {
        limitations = DtoCollections.immutableCopy(limitations);
        validationSteps = DtoCollections.immutableCopy(validationSteps);
    }
}
