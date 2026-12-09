package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Differential comparison between the latest completed JFR <b>Profile resources</b> recording and a retained baseline
 * recording ({@code PINNED} or {@code PREVIOUS_RECORDING}).
 *
 * @param baselineSource {@code PINNED} or {@code PREVIOUS_RECORDING}
 * @param baselineSampler the CPU sampler of the baseline recording, or {@code null}
 * @param baselineStartedAt when the baseline recording started, in epoch milliseconds
 * @param baselineFinishedAt when the baseline recording finished, in epoch milliseconds
 * @param baselineCpuSamples total CPU samples in the baseline recording
 * @param deltaCpuSamples signed change in total CPU samples ({@code current - baseline})
 * @param baselineRequests requests joined in the baseline recording
 * @param deltaRequests signed change in joined requests ({@code current - baseline})
 * @param baselinePinnedEvents virtual-thread pinned events in the baseline recording
 * @param deltaPinnedEvents signed change in virtual-thread pinned events ({@code current - baseline})
 * @param baselinePinnedDurationMicros total virtual-thread pinned duration, in microseconds, in the baseline recording
 * @param deltaPinnedDurationMicros signed change in pinned duration, in microseconds ({@code current - baseline})
 * @param routes per-route deltas, ordered by largest change first, at most {@link RuntimeResourceProfileDto#MAX_ROUTES}
 * @param routesOmitted routes beyond {@link RuntimeResourceProfileDto#MAX_ROUTES}
 */
public record RuntimeResourceProfileComparisonDto(
        String baselineSource,
        String baselineSampler,
        long baselineStartedAt,
        long baselineFinishedAt,
        long baselineCpuSamples,
        long deltaCpuSamples,
        long baselineRequests,
        long deltaRequests,
        long baselinePinnedEvents,
        long deltaPinnedEvents,
        long baselinePinnedDurationMicros,
        long deltaPinnedDurationMicros,
        List<RuntimeResourceProfileRouteDiffDto> routes,
        int routesOmitted) {

    public RuntimeResourceProfileComparisonDto {
        routes = DtoCollections.immutableCopy(routes);
    }
}
