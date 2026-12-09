package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * One route's Baseline vs. Current deltas across two JFR <b>Profile resources</b> recordings.
 *
 * @param route the route label
 * @param status {@code GREW}, {@code SHRANK}, {@code UNCHANGED}, {@code NEW}, or {@code GONE}
 * @param baselineRequests requests sampled in the baseline recording
 * @param currentRequests requests sampled in the current recording
 * @param deltaRequests signed change in sampled requests
 * @param baselineCpuSamples CPU samples on this route in the baseline recording
 * @param currentCpuSamples CPU samples on this route in the current recording
 * @param deltaCpuSamples signed change in CPU samples
 * @param baselineCpuShare percentage share of joined request CPU samples in the baseline recording
 * @param currentCpuShare percentage share of joined request CPU samples in the current recording
 * @param deltaCpuShare signed percentage-point change in CPU sample share
 * @param baselineAllocatedBytes estimated allocated bytes on this route in the baseline recording
 * @param currentAllocatedBytes estimated allocated bytes on this route in the current recording
 * @param deltaAllocatedBytes signed change in estimated allocated bytes
 * @param baselinePinnedEvents virtual-thread pinned events on this route in the baseline recording
 * @param currentPinnedEvents virtual-thread pinned events on this route in the current recording
 * @param deltaPinnedEvents signed change in pinned events
 * @param baselinePinnedDurationMicros virtual-thread pinned duration, in microseconds, in the baseline recording
 * @param currentPinnedDurationMicros virtual-thread pinned duration, in microseconds, in the current recording
 * @param deltaPinnedDurationMicros signed change in pinned duration, in microseconds
 * @param frameChanges hot application frame changes ({@code GREW}, {@code SHRANK}, {@code NEW}, {@code GONE}), at most
 *     {@value #MAX_FRAME_CHANGES}
 */
public record RuntimeResourceProfileRouteDiffDto(
        String route,
        String status,
        long baselineRequests,
        long currentRequests,
        long deltaRequests,
        long baselineCpuSamples,
        long currentCpuSamples,
        long deltaCpuSamples,
        double baselineCpuShare,
        double currentCpuShare,
        double deltaCpuShare,
        long baselineAllocatedBytes,
        long currentAllocatedBytes,
        long deltaAllocatedBytes,
        long baselinePinnedEvents,
        long currentPinnedEvents,
        long deltaPinnedEvents,
        long baselinePinnedDurationMicros,
        long currentPinnedDurationMicros,
        long deltaPinnedDurationMicros,
        List<RuntimeResourceProfileFrameDiffDto> frameChanges) {

    /** The most hot-frame changes listed per route. */
    public static final int MAX_FRAME_CHANGES = 6;

    public RuntimeResourceProfileRouteDiffDto {
        frameChanges = DtoCollections.immutableCopy(frameChanges);
    }
}
